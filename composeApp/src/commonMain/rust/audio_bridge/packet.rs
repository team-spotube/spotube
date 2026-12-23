use super::AudioBridgeError;

pub const PACKET_MAGIC: u16 = 0x5342; // "SB"
pub const PACKET_VERSION: u8 = 1;
pub const HEADER_LEN: usize = 16;
pub const TAG_LEN: usize = 16;

pub const CODEC_PCM_S16LE: u8 = 0;
pub const CODEC_MASK: u8 = 0x0F;
pub const FLAG_SILENCE: u8 = 0x10;
pub const FLAG_PING: u8 = 0x20;

pub const SAMPLE_RATE_HZ: u32 = 48_000;
pub const CHANNELS: u16 = 2;
pub const BYTES_PER_SAMPLE: usize = 2;
pub const BYTES_PER_FRAME: usize = (CHANNELS as usize) * BYTES_PER_SAMPLE; // 4 bytes

pub const PAYLOAD_BYTES_5MS: usize = 960; // 240 frames * 4 bytes
pub const PAYLOAD_BYTES_7MS: usize = 1_344; // 336 frames * 4 bytes

/// Sender must stop or rekey strictly before `seq == 0xFFFF_FFFE` to prevent nonce reuse.
pub const MAX_SAFE_SEQ: u32 = 0xFFFF_FFFE;

/// 16-byte big-endian UDP audio packet header.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PacketHeader {
    pub magic: u16,
    pub version: u8,
    pub codec_flags: u8,
    pub session_id: u32,
    pub seq: u32,
    pub timestamp_ms: u32,
}

impl PacketHeader {
    pub fn new_pcm(session_id: u32, seq: u32, timestamp_ms: u32) -> Self {
        Self {
            magic: PACKET_MAGIC,
            version: PACKET_VERSION,
            codec_flags: CODEC_PCM_S16LE,
            session_id,
            seq,
            timestamp_ms,
        }
    }

    pub fn new_silence(session_id: u32, seq: u32, timestamp_ms: u32) -> Self {
        Self {
            magic: PACKET_MAGIC,
            version: PACKET_VERSION,
            codec_flags: CODEC_PCM_S16LE | FLAG_SILENCE,
            session_id,
            seq,
            timestamp_ms,
        }
    }

    pub fn new_ping_echo(session_id: u32, seq: u32, timestamp_ms: u32) -> Self {
        Self {
            magic: PACKET_MAGIC,
            version: PACKET_VERSION,
            codec_flags: CODEC_PCM_S16LE | FLAG_SILENCE | FLAG_PING,
            session_id,
            seq,
            timestamp_ms,
        }
    }

    pub fn codec(&self) -> u8 {
        self.codec_flags & CODEC_MASK
    }

    pub fn is_silence(&self) -> bool {
        (self.codec_flags & FLAG_SILENCE) != 0
    }

    pub fn is_ping(&self) -> bool {
        (self.codec_flags & FLAG_PING) != 0
    }

    pub fn encode(&self) -> [u8; HEADER_LEN] {
        let mut buf = [0u8; HEADER_LEN];
        buf[0..2].copy_from_slice(&self.magic.to_be_bytes());
        buf[2] = self.version;
        buf[3] = self.codec_flags;
        buf[4..8].copy_from_slice(&self.session_id.to_be_bytes());
        buf[8..12].copy_from_slice(&self.seq.to_be_bytes());
        buf[12..16].copy_from_slice(&self.timestamp_ms.to_be_bytes());
        buf
    }

    pub fn decode(buf: &[u8]) -> Result<Self, AudioBridgeError> {
        if buf.len() < HEADER_LEN {
            return Err(AudioBridgeError::InvalidInput(format!(
                "Header buffer too short: {} bytes",
                buf.len()
            )));
        }
        let magic = u16::from_be_bytes([buf[0], buf[1]]);
        if magic != PACKET_MAGIC {
            return Err(AudioBridgeError::InvalidInput(format!(
                "Invalid packet magic: 0x{magic:04X}"
            )));
        }
        let version = buf[2];
        if version != PACKET_VERSION {
            return Err(AudioBridgeError::InvalidInput(format!(
                "Unsupported packet version: {version}"
            )));
        }
        let codec_flags = buf[3];
        let session_id = u32::from_be_bytes([buf[4], buf[5], buf[6], buf[7]]);
        if session_id == 0 {
            return Err(AudioBridgeError::InvalidInput(
                "Zero session_id is not allowed".into(),
            ));
        }
        let seq = u32::from_be_bytes([buf[8], buf[9], buf[10], buf[11]]);
        let timestamp_ms = u32::from_be_bytes([buf[12], buf[13], buf[14], buf[15]]);
        Ok(Self {
            magic,
            version,
            codec_flags,
            session_id,
            seq,
            timestamp_ms,
        })
    }
}

pub fn payload_bytes_for_frame_ms(frame_duration_ms: u8) -> Result<usize, AudioBridgeError> {
    match frame_duration_ms {
        5 => Ok(PAYLOAD_BYTES_5MS),
        7 => Ok(PAYLOAD_BYTES_7MS),
        other => Err(AudioBridgeError::InvalidInput(format!(
            "Unsupported frame_duration_ms={other}; only 5 ms and 7 ms are valid"
        ))),
    }
}

/// Monotonic packet sequence counter enforcing the RFC 8439 nonce-reuse stop ceiling.
#[derive(Debug, Clone)]
pub struct SeqCounter {
    next_seq: u32,
}

impl SeqCounter {
    pub fn new() -> Self {
        Self { next_seq: 0 }
    }

    #[cfg(test)]
    pub fn starting_at(start: u32) -> Self {
        Self { next_seq: start }
    }

    /// Returns the next sequence number, or errors strictly before `seq == 0xFFFF_FFFE`.
    pub fn next(&mut self) -> Result<u32, AudioBridgeError> {
        if self.next_seq >= MAX_SAFE_SEQ {
            return Err(AudioBridgeError::NetworkError(
                "Sequence number ceiling reached (0xFFFF_FFFE); rekey required".into(),
            ));
        }
        let seq = self.next_seq;
        self.next_seq += 1;
        Ok(seq)
    }
}

impl Default for SeqCounter {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn header_encode_decode_pcm_and_silence() {
        let pcm = PacketHeader::new_pcm(0xAABB_CCDD, 42, 210);
        let raw = pcm.encode();
        assert_eq!(&raw[0..2], b"SB");
        assert_eq!(raw[2], 1);
        assert_eq!(raw[3], 0x00);
        let decoded = PacketHeader::decode(&raw).unwrap();
        assert_eq!(decoded, pcm);
        assert_eq!(decoded.codec(), CODEC_PCM_S16LE);
        assert!(!decoded.is_silence());
        assert!(!decoded.is_ping());

        let silence = PacketHeader::new_silence(0xAABB_CCDD, 43, 510);
        let raw_s = silence.encode();
        assert_eq!(raw_s[3], FLAG_SILENCE);
        let decoded_s = PacketHeader::decode(&raw_s).unwrap();
        assert_eq!(decoded_s, silence);
        assert_eq!(decoded_s.codec(), CODEC_PCM_S16LE);
        assert!(decoded_s.is_silence());
        assert!(!decoded_s.is_ping());
    }

    #[test]
    fn header_encode_decode_ping_echo() {
        let ping = PacketHeader::new_ping_echo(0x1122_3344, 99, 123_456);
        let raw = ping.encode();
        assert_eq!(&raw[0..2], b"SB");
        assert_eq!(raw[2], PACKET_VERSION);
        assert_eq!(raw[3], CODEC_PCM_S16LE | FLAG_SILENCE | FLAG_PING);
        let decoded = PacketHeader::decode(&raw).unwrap();
        assert_eq!(decoded, ping);
        assert_eq!(decoded.codec(), CODEC_PCM_S16LE);
        assert!(decoded.is_silence());
        assert!(decoded.is_ping());
        assert_eq!(decoded.timestamp_ms, 123_456);
    }

    #[test]
    fn header_rejects_bad_magic_version_or_zero_session() {
        let mut bad_magic = PacketHeader::new_pcm(1, 0, 0).encode();
        bad_magic[0] = 0x00;
        assert!(PacketHeader::decode(&bad_magic).is_err());

        let mut bad_version = PacketHeader::new_pcm(1, 0, 0).encode();
        bad_version[2] = 2;
        assert!(PacketHeader::decode(&bad_version).is_err());

        let mut zero_session = PacketHeader::new_pcm(1, 0, 0).encode();
        zero_session[4..8].copy_from_slice(&0u32.to_be_bytes());
        assert!(PacketHeader::decode(&zero_session).is_err());

        assert!(PacketHeader::decode(&[0u8; 15]).is_err());
    }

    #[test]
    fn frame_payload_sizes_match_spec() {
        assert_eq!(payload_bytes_for_frame_ms(5).unwrap(), 960);
        assert_eq!(payload_bytes_for_frame_ms(7).unwrap(), 1_344);
        assert!(payload_bytes_for_frame_ms(10).is_err());
        assert!(payload_bytes_for_frame_ms(0).is_err());
    }

    #[test]
    fn seq_counter_stops_before_wrap_ceiling() {
        let mut counter = SeqCounter::starting_at(MAX_SAFE_SEQ - 2);
        assert_eq!(counter.next().unwrap(), MAX_SAFE_SEQ - 2);
        assert_eq!(counter.next().unwrap(), MAX_SAFE_SEQ - 1);
        assert!(matches!(
            counter.next(),
            Err(AudioBridgeError::NetworkError(_))
        ));
    }
}
