use base64::Engine;
use base64::engine::general_purpose::STANDARD;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{ChaCha20Poly1305, Nonce};
use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use rand::RngCore;
use rand::rngs::OsRng;
use sha2::{Digest, Sha256};
use x25519_dalek::{PublicKey, StaticSecret};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use super::packet::{HEADER_LEN, PacketHeader, TAG_LEN};
use super::{AudioBridgeDerivedKeys, AudioBridgeError, AudioBridgeKeyPair};

pub const DIRECTION_S2R: u8 = 0x01;
pub const DIRECTION_R2S: u8 = 0x02;
pub const AEAD_KEY_LEN: usize = 32;
pub const AEAD_NONCE_LEN: usize = 12;
pub const REPLAY_WINDOW_SIZE: u32 = 256;

const HKDF_INFO_S2R_KEY: &[u8] = b"spotube-bridge-v1-s2r-key";
const HKDF_INFO_CONTROL_KEY: &[u8] = b"spotube-bridge-v1-control-key";
const HKDF_INFO_AUTH_KEY: &[u8] = b"spotube-bridge-v1-auth";
const HKDF_INFO_SAS: &[u8] = b"spotube-bridge-v1-sas";

const MAX_RANDOM_BYTES: u32 = 1024 * 1024;

type HmacSha256 = Hmac<Sha256>;

/// Symmetric session key that automatically zeroizes its bytes on drop.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct SessionKey {
    bytes: [u8; AEAD_KEY_LEN],
}

impl SessionKey {
    pub fn from_slice(slice: &[u8]) -> Result<Self, AudioBridgeError> {
        if slice.len() != AEAD_KEY_LEN {
            return Err(AudioBridgeError::InvalidKey(format!(
                "Expected {AEAD_KEY_LEN}-byte key, got {} bytes",
                slice.len()
            )));
        }
        let mut bytes = [0u8; AEAD_KEY_LEN];
        bytes.copy_from_slice(slice);
        Ok(Self { bytes })
    }

    pub fn as_bytes(&self) -> &[u8; AEAD_KEY_LEN] {
        &self.bytes
    }
}

/// ChaCha20-Poly1305 packet cipher retaining a zeroizing session key.
pub struct AeadCipher {
    key: SessionKey,
    cipher: ChaCha20Poly1305,
}

impl AeadCipher {
    pub fn new(key: SessionKey) -> Self {
        let cipher = ChaCha20Poly1305::new(key.as_bytes().into());
        Self { key, cipher }
    }

    pub fn encrypt_packet(
        &self,
        header: &PacketHeader,
        direction: u8,
        epoch: u32,
        plaintext: &[u8],
    ) -> Result<Vec<u8>, AudioBridgeError> {
        let header_bytes = header.encode();
        let nonce_bytes = build_nonce(header.session_id, direction, epoch, header.seq);
        let nonce = Nonce::from_slice(&nonce_bytes);
        let ciphertext_and_tag = self
            .cipher
            .encrypt(
                nonce,
                Payload {
                    msg: plaintext,
                    aad: &header_bytes,
                },
            )
            .map_err(|_| AudioBridgeError::NetworkError("AEAD encryption failed".into()))?;

        let mut out = Vec::with_capacity(HEADER_LEN + ciphertext_and_tag.len());
        out.extend_from_slice(&header_bytes);
        out.extend_from_slice(&ciphertext_and_tag);
        Ok(out)
    }

    pub fn decrypt_packet(
        &self,
        packet: &[u8],
        direction: u8,
        epoch: u32,
        expected_session_id: u32,
    ) -> Result<(PacketHeader, Vec<u8>), AudioBridgeError> {
        if packet.len() < HEADER_LEN + TAG_LEN {
            return Err(AudioBridgeError::InvalidInput(format!(
                "Packet too short: {} bytes",
                packet.len()
            )));
        }
        let header = PacketHeader::decode(&packet[..HEADER_LEN])?;
        if header.session_id != expected_session_id {
            return Err(AudioBridgeError::InvalidInput(format!(
                "Session ID mismatch: expected {}, got {}",
                expected_session_id, header.session_id
            )));
        }

        let nonce_bytes = build_nonce(header.session_id, direction, epoch, header.seq);
        let nonce = Nonce::from_slice(&nonce_bytes);
        let plaintext = self
            .cipher
            .decrypt(
                nonce,
                Payload {
                    msg: &packet[HEADER_LEN..],
                    aad: &packet[..HEADER_LEN],
                },
            )
            .map_err(|_| AudioBridgeError::InvalidKey("AEAD authentication tag mismatch".into()))?;

        Ok((header, plaintext))
    }

    /// Decrypts a packet using a verify-before-advance 256-packet replay window.
    ///
    /// A forged or tampered high-`seq` packet is rejected before mutating the replay window,
    /// preventing denial-of-service stalls.
    pub fn decrypt_packet_with_replay_check(
        &self,
        packet: &[u8],
        direction: u8,
        epoch: u32,
        expected_session_id: u32,
        replay_window: &mut ReplayWindow,
    ) -> Result<(PacketHeader, Vec<u8>), AudioBridgeError> {
        if packet.len() < HEADER_LEN + TAG_LEN {
            return Err(AudioBridgeError::InvalidInput(format!(
                "Packet too short: {} bytes",
                packet.len()
            )));
        }
        let header = PacketHeader::decode(&packet[..HEADER_LEN])?;
        if header.session_id != expected_session_id {
            return Err(AudioBridgeError::InvalidInput(format!(
                "Session ID mismatch: expected {}, got {}",
                expected_session_id, header.session_id
            )));
        }
        if !replay_window.check_only(header.seq) {
            return Err(AudioBridgeError::InvalidInput(format!(
                "Replayed or stale sequence number: {}",
                header.seq
            )));
        }

        let nonce_bytes = build_nonce(header.session_id, direction, epoch, header.seq);
        let nonce = Nonce::from_slice(&nonce_bytes);
        let plaintext = self
            .cipher
            .decrypt(
                nonce,
                Payload {
                    msg: &packet[HEADER_LEN..],
                    aad: &packet[..HEADER_LEN],
                },
            )
            .map_err(|_| AudioBridgeError::InvalidKey("AEAD authentication tag mismatch".into()))?;

        // Advance replay state ONLY after Poly1305 tag verification succeeds.
        replay_window.advance(header.seq);
        Ok((header, plaintext))
    }
}

impl Drop for AeadCipher {
    fn drop(&mut self) {
        self.key.zeroize();
    }
}

/// Builds the 96-bit big-endian ChaCha20-Poly1305 nonce:
/// `[session_id (4B BE) || direction (1B) || epoch (3B BE) || seq (4B BE)]`.
pub fn build_nonce(session_id: u32, direction: u8, epoch: u32, seq: u32) -> [u8; AEAD_NONCE_LEN] {
    let mut nonce = [0u8; AEAD_NONCE_LEN];
    nonce[0..4].copy_from_slice(&session_id.to_be_bytes());
    nonce[4] = direction;
    let epoch_be = epoch.to_be_bytes();
    nonce[5..8].copy_from_slice(&epoch_be[1..4]);
    nonce[8..12].copy_from_slice(&seq.to_be_bytes());
    nonce
}

/// 256-packet sliding anti-replay bitmap window (RFC 6479 style) with split read-only check
/// (`check_only`) and post-authentication commit (`advance`).
#[derive(Debug, Clone, Default)]
pub struct ReplayWindow {
    initialized: bool,
    max_seq: u32,
    bitmap: [u64; 4],
}

impl ReplayWindow {
    pub fn new() -> Self {
        Self::default()
    }

    /// Read-only check performed before AEAD decryption. Returns `true` if `seq` is fresh.
    pub fn check_only(&self, seq: u32) -> bool {
        if !self.initialized {
            return true;
        }
        if seq > self.max_seq {
            return true;
        }
        let diff = self.max_seq - seq;
        if diff >= REPLAY_WINDOW_SIZE {
            return false;
        }
        let word = (diff / 64) as usize;
        let bit = diff % 64;
        ((self.bitmap[word] >> bit) & 1) == 0
    }

    /// Records `seq` in the window. Call ONLY after AEAD tag authentication has passed.
    pub fn advance(&mut self, seq: u32) {
        if !self.initialized {
            self.initialized = true;
            self.max_seq = seq;
            self.bitmap = [1, 0, 0, 0];
            return;
        }
        if seq > self.max_seq {
            let shift = seq - self.max_seq;
            self.shift_left(shift);
            self.bitmap[0] |= 1;
            self.max_seq = seq;
        } else {
            let diff = self.max_seq - seq;
            if diff < REPLAY_WINDOW_SIZE {
                let word = (diff / 64) as usize;
                let bit = diff % 64;
                self.bitmap[word] |= 1u64 << bit;
            }
        }
    }

    pub fn max_seq(&self) -> Option<u32> {
        self.initialized.then_some(self.max_seq)
    }

    fn shift_left(&mut self, shift: u32) {
        if shift >= REPLAY_WINDOW_SIZE {
            self.bitmap = [0; 4];
            return;
        }
        let word_shift = (shift / 64) as usize;
        let bit_shift = shift % 64;
        let mut next = [0u64; 4];

        for idx in (0..4).rev() {
            if idx < word_shift {
                continue;
            }
            let src = idx - word_shift;
            let mut val = self.bitmap[src] << bit_shift;
            if bit_shift > 0 && src > 0 {
                val |= self.bitmap[src - 1] >> (64 - bit_shift);
            }
            next[idx] = val;
        }
        self.bitmap = next;
    }
}

pub fn random_bytes(length: u32) -> Result<Vec<u8>, AudioBridgeError> {
    if length > MAX_RANDOM_BYTES {
        return Err(AudioBridgeError::InvalidInput(format!(
            "Requested random length {length} exceeds maximum {MAX_RANDOM_BYTES}"
        )));
    }
    let mut buf = vec![0u8; length as usize];
    OsRng.fill_bytes(&mut buf);
    Ok(buf)
}

pub fn generate_ed25519_keypair() -> Result<AudioBridgeKeyPair, AudioBridgeError> {
    let signing_key = SigningKey::generate(&mut OsRng);
    let verifying_key = signing_key.verifying_key();
    let priv_bytes = Zeroizing::new(signing_key.to_bytes());
    let pub_bytes = verifying_key.to_bytes();
    Ok(AudioBridgeKeyPair {
        public_b64: STANDARD.encode(pub_bytes),
        private_b64: STANDARD.encode(&*priv_bytes),
    })
}

pub fn generate_x25519_keypair() -> Result<AudioBridgeKeyPair, AudioBridgeError> {
    let secret = StaticSecret::random_from_rng(OsRng);
    let public = PublicKey::from(&secret);
    let priv_bytes = Zeroizing::new(secret.to_bytes());
    let pub_bytes = public.to_bytes();
    Ok(AudioBridgeKeyPair {
        public_b64: STANDARD.encode(pub_bytes),
        private_b64: STANDARD.encode(&*priv_bytes),
    })
}

pub fn derive_session_keys(
    my_private_b64: &str,
    peer_public_b64: &str,
    transcript: &[u8],
) -> Result<AudioBridgeDerivedKeys, AudioBridgeError> {
    let my_priv = decode_exact_32(my_private_b64, "X25519 private key")?;
    let peer_pub = decode_exact_32(peer_public_b64, "X25519 public key")?;

    let secret = StaticSecret::from(*my_priv);
    let peer_key = PublicKey::from(*peer_pub);
    let shared = secret.diffie_hellman(&peer_key);

    // RFC 7748 §6.1 contributory check: reject low-order points yielding an all-zero shared secret.
    if !shared.was_contributory() || constant_time_is_all_zero(shared.as_bytes()) {
        return Err(AudioBridgeError::WeakSharedSecret);
    }

    let salt = Sha256::digest(transcript);
    let hk = Hkdf::<Sha256>::new(Some(&salt), shared.as_bytes());

    let mut s2r_key = Zeroizing::new([0u8; 32]);
    let mut control_key = Zeroizing::new([0u8; 32]);
    let mut auth_key = Zeroizing::new([0u8; 32]);
    let mut sas_bytes = [0u8; 4];

    hk.expand(HKDF_INFO_S2R_KEY, &mut *s2r_key)
        .map_err(|_| AudioBridgeError::InvalidInput("HKDF expand failed for s2r_key".into()))?;
    hk.expand(HKDF_INFO_CONTROL_KEY, &mut *control_key)
        .map_err(|_| AudioBridgeError::InvalidInput("HKDF expand failed for control_key".into()))?;
    hk.expand(HKDF_INFO_AUTH_KEY, &mut *auth_key)
        .map_err(|_| AudioBridgeError::InvalidInput("HKDF expand failed for auth_key".into()))?;
    hk.expand(HKDF_INFO_SAS, &mut sas_bytes)
        .map_err(|_| AudioBridgeError::InvalidInput("HKDF expand failed for sas_code".into()))?;

    let sas_num = u32::from_be_bytes(sas_bytes) % 1_000_000;
    let sas_code = format!("{sas_num:06}");

    Ok(AudioBridgeDerivedKeys {
        s2r_key: s2r_key.to_vec(),
        control_key: control_key.to_vec(),
        auth_key: auth_key.to_vec(),
        sas_code,
    })
}

pub fn sign_ed25519(private_b64: &str, message: &[u8]) -> Result<String, AudioBridgeError> {
    let priv_bytes = decode_exact_32(private_b64, "Ed25519 private key")?;
    let signing_key = SigningKey::from_bytes(&priv_bytes);
    let signature = signing_key.sign(message);
    Ok(STANDARD.encode(signature.to_bytes()))
}

pub fn verify_ed25519(
    public_b64: &str,
    message: &[u8],
    signature_b64: &str,
) -> Result<bool, AudioBridgeError> {
    let pub_bytes = decode_exact_32(public_b64, "Ed25519 public key")?;
    let verifying_key = VerifyingKey::from_bytes(&pub_bytes)
        .map_err(|e| AudioBridgeError::InvalidKey(format!("Invalid Ed25519 public key: {e}")))?;

    let sig_raw = match STANDARD.decode(signature_b64.trim()) {
        Ok(raw) => raw,
        Err(_) => return Ok(false),
    };
    let sig_arr: [u8; 64] = match sig_raw.try_into() {
        Ok(arr) => arr,
        Err(_) => return Ok(false),
    };
    let signature = Signature::from_bytes(&sig_arr);
    Ok(verifying_key.verify_strict(message, &signature).is_ok())
}

pub fn hmac_sha256(key: &[u8], message: &[u8]) -> Result<Vec<u8>, AudioBridgeError> {
    let mut mac = <HmacSha256 as Mac>::new_from_slice(key)
        .map_err(|e| AudioBridgeError::InvalidKey(format!("Invalid HMAC key: {e}")))?;
    mac.update(message);
    Ok(mac.finalize().into_bytes().to_vec())
}

pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff: u8 = 0;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    std::hint::black_box(diff) == 0
}

fn constant_time_is_all_zero(bytes: &[u8]) -> bool {
    let mut acc: u8 = 0;
    for &b in bytes {
        acc |= b;
    }
    std::hint::black_box(acc) == 0
}

fn decode_exact_32(b64: &str, label: &str) -> Result<Zeroizing<[u8; 32]>, AudioBridgeError> {
    let decoded = Zeroizing::new(
        STANDARD
            .decode(b64.trim())
            .map_err(|e| AudioBridgeError::InvalidKey(format!("Invalid Base64 for {label}: {e}")))?,
    );
    if decoded.len() != 32 {
        return Err(AudioBridgeError::InvalidKey(format!(
            "{label} must decode to exactly 32 raw bytes, got {} bytes",
            decoded.len()
        )));
    }
    let mut arr = Zeroizing::new([0u8; 32]);
    arr.copy_from_slice(&decoded);
    Ok(arr)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn random_bytes_produces_requested_length() {
        let a = random_bytes(32).unwrap();
        let b = random_bytes(32).unwrap();
        assert_eq!(a.len(), 32);
        assert_eq!(b.len(), 32);
        assert_ne!(a, b);
        assert!(matches!(
            random_bytes(MAX_RANDOM_BYTES + 1),
            Err(AudioBridgeError::InvalidInput(_))
        ));
    }

    #[test]
    fn x25519_hkdf_derives_matching_keys_and_sas() {
        let server = generate_x25519_keypair().unwrap();
        let client = generate_x25519_keypair().unwrap();
        let transcript = b"spotube-v1-test-transcript-bytes";

        let server_keys =
            derive_session_keys(&server.private_b64, &client.public_b64, transcript).unwrap();
        let client_keys =
            derive_session_keys(&client.private_b64, &server.public_b64, transcript).unwrap();

        assert_eq!(server_keys, client_keys);
        assert_eq!(server_keys.s2r_key.len(), 32);
        assert_eq!(server_keys.control_key.len(), 32);
        assert_eq!(server_keys.auth_key.len(), 32);
        assert_eq!(server_keys.sas_code.len(), 6);
        assert!(server_keys.sas_code.chars().all(|c| c.is_ascii_digit()));
        // Distinct HKDF labels must yield distinct keys.
        assert_ne!(server_keys.s2r_key, server_keys.control_key);
        assert_ne!(server_keys.s2r_key, server_keys.auth_key);
        assert_ne!(server_keys.control_key, server_keys.auth_key);

        // Changing transcript must change all derived outputs.
        let other_keys =
            derive_session_keys(&server.private_b64, &client.public_b64, b"different").unwrap();
        assert_ne!(server_keys.s2r_key, other_keys.s2r_key);
        assert_ne!(server_keys.auth_key, other_keys.auth_key);
    }

    #[test]
    fn x25519_rejects_invalid_key_lengths() {
        let server = generate_x25519_keypair().unwrap();
        let short_pub = STANDARD.encode([1u8; 31]);
        let long_pub = STANDARD.encode([1u8; 33]);

        assert!(matches!(
            derive_session_keys(&server.private_b64, &short_pub, b"t"),
            Err(AudioBridgeError::InvalidKey(_))
        ));
        assert!(matches!(
            derive_session_keys(&server.private_b64, &long_pub, b"t"),
            Err(AudioBridgeError::InvalidKey(_))
        ));
        assert!(matches!(
            derive_session_keys(&short_pub, &server.public_b64, b"t"),
            Err(AudioBridgeError::InvalidKey(_))
        ));
    }

    #[test]
    fn x25519_rejects_rfc7748_low_order_all_zero_shared_secret() {
        let server = generate_x25519_keypair().unwrap();
        // Low-order Curve25519 points from RFC 7748 §6.1 that yield an all-zero shared secret.
        let all_zero_point = STANDARD.encode([0u8; 32]);
        let mut order_two_point = [0u8; 32];
        order_two_point[0] = 1;
        let order_two_b64 = STANDARD.encode(order_two_point);

        assert!(matches!(
            derive_session_keys(&server.private_b64, &all_zero_point, b"transcript"),
            Err(AudioBridgeError::WeakSharedSecret)
        ));
        assert!(matches!(
            derive_session_keys(&server.private_b64, &order_two_b64, b"transcript"),
            Err(AudioBridgeError::WeakSharedSecret)
        ));
    }

    #[test]
    fn ed25519_sign_and_verify_roundtrip() {
        let kp = generate_ed25519_keypair().unwrap();
        let msg = b"handshake-transcript-payload";
        let sig = sign_ed25519(&kp.private_b64, msg).unwrap();

        assert!(verify_ed25519(&kp.public_b64, msg, &sig).unwrap());
        assert!(!verify_ed25519(&kp.public_b64, b"tampered", &sig).unwrap());

        let other_kp = generate_ed25519_keypair().unwrap();
        assert!(!verify_ed25519(&other_kp.public_b64, msg, &sig).unwrap());
        assert!(!verify_ed25519(&kp.public_b64, msg, "not-valid-base64!").unwrap());
    }

    #[test]
    fn hmac_sha256_and_constant_time_eq_work() {
        let key = b"super-secret-control-key";
        let msg = b"control-frame-json";
        let mac1 = hmac_sha256(key, msg).unwrap();
        let mac2 = hmac_sha256(key, msg).unwrap();
        let mac3 = hmac_sha256(key, b"other-frame").unwrap();

        assert_eq!(mac1.len(), 32);
        assert!(constant_time_eq(&mac1, &mac2));
        assert!(!constant_time_eq(&mac1, &mac3));
        assert!(!constant_time_eq(&mac1, &mac1[..31]));
    }

    #[test]
    fn aead_roundtrip_and_tamper_rejection() {
        let key = SessionKey::from_slice(&[0x42u8; 32]).unwrap();
        let cipher = AeadCipher::new(key);
        let header = PacketHeader::new_pcm(0xDEAD_BEEF, 7, 35);
        let payload = vec![0xABu8; 960];

        let pkt = cipher
            .encrypt_packet(&header, DIRECTION_S2R, 0, &payload)
            .unwrap();
        assert_eq!(pkt.len(), HEADER_LEN + 960 + TAG_LEN);

        let (dec_header, dec_payload) = cipher
            .decrypt_packet(&pkt, DIRECTION_S2R, 0, 0xDEAD_BEEF)
            .unwrap();
        assert_eq!(dec_header, header);
        assert_eq!(dec_payload, payload);

        // Wrong direction must fail authentication.
        assert!(
            cipher
                .decrypt_packet(&pkt, DIRECTION_R2S, 0, 0xDEAD_BEEF)
                .is_err()
        );

        // Tampered AAD (header timestamp byte) must fail authentication.
        let mut tampered_aad = pkt.clone();
        tampered_aad[15] ^= 0x01;
        assert!(
            cipher
                .decrypt_packet(&tampered_aad, DIRECTION_S2R, 0, 0xDEAD_BEEF)
                .is_err()
        );

        // Tampered ciphertext must fail authentication.
        let mut tampered_body = pkt.clone();
        tampered_body[HEADER_LEN + 10] ^= 0x80;
        assert!(
            cipher
                .decrypt_packet(&tampered_body, DIRECTION_S2R, 0, 0xDEAD_BEEF)
                .is_err()
        );

        // Tampered Poly1305 tag must fail authentication.
        let mut tampered_tag = pkt.clone();
        let last = tampered_tag.len() - 1;
        tampered_tag[last] ^= 0x01;
        assert!(
            cipher
                .decrypt_packet(&tampered_tag, DIRECTION_S2R, 0, 0xDEAD_BEEF)
                .is_err()
        );
    }

    #[test]
    fn replay_window_256_verify_before_advance_blocks_spoofed_high_seq() {
        let key = SessionKey::from_slice(&[0x11u8; 32]).unwrap();
        let cipher = AeadCipher::new(key);
        let mut window = ReplayWindow::new();
        let session_id = 0x1234_5678;

        // Legitimate packet seq=10 passes and advances window.
        let pkt10 = cipher
            .encrypt_packet(&PacketHeader::new_pcm(session_id, 10, 50), DIRECTION_S2R, 0, &[1, 2, 3, 4])
            .unwrap();
        cipher
            .decrypt_packet_with_replay_check(&pkt10, DIRECTION_S2R, 0, session_id, &mut window)
            .unwrap();
        assert_eq!(window.max_seq(), Some(10));

        // Duplicate seq=10 is rejected.
        assert!(
            cipher
                .decrypt_packet_with_replay_check(&pkt10, DIRECTION_S2R, 0, session_id, &mut window)
                .is_err()
        );

        // Spoofed high-seq packet (seq=999_999) with forged tag MUST NOT advance window!
        let mut forged = cipher
            .encrypt_packet(
                &PacketHeader::new_pcm(session_id, 999_999, 5000),
                DIRECTION_S2R,
                0,
                &[0u8; 4],
            )
            .unwrap();
        let end = forged.len() - 1;
        forged[end] ^= 0xFF;
        assert!(
            cipher
                .decrypt_packet_with_replay_check(&forged, DIRECTION_S2R, 0, session_id, &mut window)
                .is_err()
        );
        assert_eq!(window.max_seq(), Some(10));

        // Legitimate packet seq=11 still succeeds (window was not poisoned!).
        let pkt11 = cipher
            .encrypt_packet(&PacketHeader::new_pcm(session_id, 11, 55), DIRECTION_S2R, 0, &[5, 6, 7, 8])
            .unwrap();
        cipher
            .decrypt_packet_with_replay_check(&pkt11, DIRECTION_S2R, 0, session_id, &mut window)
            .unwrap();
        assert_eq!(window.max_seq(), Some(11));

        // Out-of-order packets within 256-packet window are accepted once, then rejected on replay.
        let pkt300 = cipher
            .encrypt_packet(&PacketHeader::new_pcm(session_id, 300, 1500), DIRECTION_S2R, 0, &[9; 4])
            .unwrap();
        cipher
            .decrypt_packet_with_replay_check(&pkt300, DIRECTION_S2R, 0, session_id, &mut window)
            .unwrap();
        assert_eq!(window.max_seq(), Some(300));

        // seq = 300 - 255 = 45 is the oldest valid slot inside a 256-packet window.
        let pkt45 = cipher
            .encrypt_packet(&PacketHeader::new_pcm(session_id, 45, 225), DIRECTION_S2R, 0, &[7; 4])
            .unwrap();
        cipher
            .decrypt_packet_with_replay_check(&pkt45, DIRECTION_S2R, 0, session_id, &mut window)
            .unwrap();
        // Replaying seq=45 fails.
        assert!(
            cipher
                .decrypt_packet_with_replay_check(&pkt45, DIRECTION_S2R, 0, session_id, &mut window)
                .is_err()
        );
        // seq = 300 - 256 = 44 is outside the 256-packet window and must be rejected.
        let pkt44 = cipher
            .encrypt_packet(&PacketHeader::new_pcm(session_id, 44, 220), DIRECTION_S2R, 0, &[8; 4])
            .unwrap();
        assert!(
            cipher
                .decrypt_packet_with_replay_check(&pkt44, DIRECTION_S2R, 0, session_id, &mut window)
                .is_err()
        );
    }

    #[test]
    fn nonce_layout_is_big_endian_per_spec() {
        let nonce = build_nonce(0x0102_0304, DIRECTION_S2R, 0x00AA_BBCC, 0x1122_3344);
        assert_eq!(
            nonce,
            [
                0x01, 0x02, 0x03, 0x04, // session_id
                0x01, // direction S2R
                0xAA, 0xBB, 0xCC, // epoch (3B BE)
                0x11, 0x22, 0x33, 0x44, // seq
            ]
        );
    }
}
