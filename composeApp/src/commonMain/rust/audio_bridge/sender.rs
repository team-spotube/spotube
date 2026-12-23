use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU64, Ordering};
use std::sync::{Arc, LazyLock};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use parking_lot::Mutex;
use socket2::{Domain, Protocol, Socket, Type};

use super::crypto::{AeadCipher, DIRECTION_R2S, DIRECTION_S2R, ReplayWindow, SessionKey};
use super::packet::{
    HEADER_LEN, PacketHeader, SeqCounter, TAG_LEN, payload_bytes_for_frame_ms,
};
use super::platform_capture;
use super::{AudioBridgeError, AudioBridgeSenderConfig, AudioBridgeSenderStats};

/// DSCP EF (46 << 2 = 0xB8) for WMM AC_VO low-latency voice/audio delivery over Wi-Fi.
pub const DSCP_WMM_EF: u32 = 0xB8;
/// Maximum time to wait for the receiver's authenticated UDP Ready probe before aborting.
pub const READY_PROBE_TIMEOUT: Duration = Duration::from_secs(8);
/// Transmit normal silent PCM frames for 500 ms before switching to SILENCE keepalives.
pub const SILENCE_TAIL_MS: u32 = 500;
/// Send a 0-byte payload SILENCE keepalive every 300 ms while silent so the receiver never hits its 3 s timeout.
pub const KEEPALIVE_INTERVAL_MS: u32 = 300;

struct RunningGuard(Arc<SenderSharedState>);

impl Drop for RunningGuard {
    fn drop(&mut self) {
        self.0.is_running.store(false, Ordering::Release);
    }
}

struct ActiveSender {
    stop_flag: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
}

pub(crate) struct SenderSharedState {
    pub is_running: AtomicBool,
    pub packets_sent: AtomicU64,
    pub audio_packets_sent: AtomicU64,
    pub silent_pcm_packets_sent: AtomicU64,
    pub keepalives_sent: AtomicU64,
    pub ping_echoes_sent: AtomicU64,
    pub capture_callbacks: AtomicU64,
    pub capture_timeouts: AtomicU64,
    pub capture_silent_flags: AtomicU64,
    pub ready_probe_received: AtomicBool,
    pub recent_peak_i16: AtomicU16,
    pub max_peak_i16: AtomicU16,
    pub bound_udp_port: AtomicU16,
    pub active_device_name: Mutex<Option<String>>,
    pub capture_format_info: Mutex<Option<String>>,
    pub last_error: Mutex<Option<String>>,
}

impl SenderSharedState {
    fn new() -> Self {
        Self {
            is_running: AtomicBool::new(false),
            packets_sent: AtomicU64::new(0),
            audio_packets_sent: AtomicU64::new(0),
            silent_pcm_packets_sent: AtomicU64::new(0),
            keepalives_sent: AtomicU64::new(0),
            ping_echoes_sent: AtomicU64::new(0),
            capture_callbacks: AtomicU64::new(0),
            capture_timeouts: AtomicU64::new(0),
            capture_silent_flags: AtomicU64::new(0),
            ready_probe_received: AtomicBool::new(false),
            recent_peak_i16: AtomicU16::new(0),
            max_peak_i16: AtomicU16::new(0),
            bound_udp_port: AtomicU16::new(0),
            active_device_name: Mutex::new(None),
            capture_format_info: Mutex::new(None),
            last_error: Mutex::new(None),
        }
    }

    fn reset_for_start(&self, bound_port: u16) {
        self.packets_sent.store(0, Ordering::Relaxed);
        self.audio_packets_sent.store(0, Ordering::Relaxed);
        self.silent_pcm_packets_sent.store(0, Ordering::Relaxed);
        self.keepalives_sent.store(0, Ordering::Relaxed);
        self.ping_echoes_sent.store(0, Ordering::Relaxed);
        self.capture_callbacks.store(0, Ordering::Relaxed);
        self.capture_timeouts.store(0, Ordering::Relaxed);
        self.capture_silent_flags.store(0, Ordering::Relaxed);
        self.ready_probe_received.store(false, Ordering::Relaxed);
        self.recent_peak_i16.store(0, Ordering::Relaxed);
        self.max_peak_i16.store(0, Ordering::Relaxed);
        self.bound_udp_port.store(bound_port, Ordering::Relaxed);
        *self.active_device_name.lock() = None;
        *self.capture_format_info.lock() = None;
        *self.last_error.lock() = None;
        self.is_running.store(true, Ordering::Release);
    }

    pub fn set_active_device_name(&self, name: Option<String>) {
        *self.active_device_name.lock() = name;
    }

    pub fn set_capture_format_info(&self, info: Option<String>) {
        *self.capture_format_info.lock() = info;
    }

    pub fn set_last_error(&self, err: String) {
        *self.last_error.lock() = Some(err);
    }

    pub fn clear_last_error(&self) {
        *self.last_error.lock() = None;
    }

    fn snapshot(&self) -> AudioBridgeSenderStats {
        let active_device_name = self.active_device_name.lock().clone();
        let mode = self
            .capture_format_info
            .lock()
            .clone()
            .unwrap_or_else(|| "pending".into());
        let dev = active_device_name.as_deref().unwrap_or("none");
        let ready = self.ready_probe_received.load(Ordering::Acquire);
        let pkts = self.packets_sent.load(Ordering::Relaxed);
        let aud = self.audio_packets_sent.load(Ordering::Relaxed);
        let sil_pcm = self.silent_pcm_packets_sent.load(Ordering::Relaxed);
        let ka = self.keepalives_sent.load(Ordering::Relaxed);
        let ping = self.ping_echoes_sent.load(Ordering::Relaxed);
        let cb = self.capture_callbacks.load(Ordering::Relaxed);
        let to = self.capture_timeouts.load(Ordering::Relaxed);
        let flag_sil = self.capture_silent_flags.load(Ordering::Relaxed);
        let peak = self.recent_peak_i16.load(Ordering::Relaxed);
        let max_peak = self.max_peak_i16.load(Ordering::Relaxed);
        let diagnostics = Some(format!(
            "dev='{dev}' mode={mode} ready={ready} pkts={pkts}(aud={aud},silPcm={sil_pcm},ka={ka},ping={ping}) cap(cb={cb},to={to},flagSil={flag_sil}) peak={peak}/32767(max={max_peak})"
        ));
        AudioBridgeSenderStats {
            is_running: self.is_running.load(Ordering::Acquire),
            packets_sent: pkts,
            keepalives_sent: ka,
            active_device_name,
            bound_udp_port: self.bound_udp_port.load(Ordering::Relaxed),
            last_error: self.last_error.lock().clone(),
            diagnostics,
        }
    }
}

static SHARED_STATE: LazyLock<Arc<SenderSharedState>> =
    LazyLock::new(|| Arc::new(SenderSharedState::new()));
static ACTIVE_SENDER: LazyLock<Mutex<Option<ActiveSender>>> = LazyLock::new(|| Mutex::new(None));

/// Validates the target IP address (must be a unicast non-unspecified, non-multicast, non-broadcast IP).
pub fn parse_and_validate_target_ip(ip_str: &str) -> Result<IpAddr, AudioBridgeError> {
    let trimmed = ip_str.trim().trim_start_matches('[').trim_end_matches(']');
    let ip: IpAddr = trimmed.parse().map_err(|e| {
        AudioBridgeError::InvalidInput(format!("Invalid target_ip '{ip_str}': {e}"))
    })?;
    if ip.is_unspecified() || ip.is_multicast() {
        return Err(AudioBridgeError::InvalidInput(format!(
            "Target IP '{ip}' must be a unicast address"
        )));
    }
    if let IpAddr::V4(v4) = ip
        && v4.is_broadcast()
    {
        return Err(AudioBridgeError::InvalidInput(format!(
            "Target IP '{ip}' cannot be a broadcast address"
        )));
    }
    Ok(ip)
}

/// Binds a UDP socket within `range_start..=range_end` (falling back to port 0) and applies DSCP/WMM QoS `0xB8`.
pub fn bind_qos_udp_socket(
    target_ip: IpAddr,
    range_start: u16,
    range_end: u16,
) -> Result<(UdpSocket, u16), AudioBridgeError> {
    let domain = match target_ip {
        IpAddr::V4(_) => Domain::IPV4,
        IpAddr::V6(_) => Domain::IPV6,
    };
    let bind_addr = |port: u16| -> SocketAddr {
        match target_ip {
            IpAddr::V4(_) => SocketAddr::new(IpAddr::V4(Ipv4Addr::UNSPECIFIED), port),
            IpAddr::V6(_) => SocketAddr::new(IpAddr::V6(Ipv6Addr::UNSPECIFIED), port),
        }
    };

    let try_bind = |port: u16| -> std::io::Result<Socket> {
        let sock = Socket::new(domain, Type::DGRAM, Some(Protocol::UDP))?;
        let _ = sock.set_reuse_address(false);
        sock.bind(&bind_addr(port).into())?;
        Ok(sock)
    };

    let mut bound_socket: Option<Socket> = None;
    if range_start > 0 && range_end >= range_start {
        for port in range_start..=range_end {
            if let Ok(sock) = try_bind(port) {
                bound_socket = Some(sock);
                break;
            }
        }
    }

    let sock = match bound_socket {
        Some(s) => s,
        None => try_bind(0).map_err(|e| {
            AudioBridgeError::NetworkError(format!("Failed to bind UDP sender socket: {e}"))
        })?,
    };

    // Apply DSCP EF (0xB8) for WMM AC_VO prioritization (best-effort; OS QoS policy may restrict it).
    match target_ip {
        IpAddr::V4(_) => {
            if let Err(e) = sock.set_tos_v4(DSCP_WMM_EF) {
                log::debug!("audio_bridge: IPv4 IP_TOS(0xB8) not applied: {e}");
            }
        }
        IpAddr::V6(_) => {
            #[cfg(any(target_os = "linux", target_os = "android", target_os = "macos"))]
            if let Err(e) = sock.set_tclass_v6(DSCP_WMM_EF) {
                log::debug!("audio_bridge: IPv6 IPV6_TCLASS(0xB8) not applied: {e}");
            }
        }
    }

    let std_socket: UdpSocket = sock.into();
    let local_port = std_socket
        .local_addr()
        .map_err(|e| AudioBridgeError::NetworkError(format!("Failed to read bound port: {e}")))?
        .port();

    Ok((std_socket, local_port))
}

/// Waits for 1 authenticated UDP `Ready` probe from `target_ip` (`direction = 0x02`, `FLAG_SILENCE`,
/// valid `session_id`, valid Poly1305 tag) up to `timeout`.
pub fn wait_for_ready_probe(
    socket: &UdpSocket,
    cipher: &AeadCipher,
    target_ip: IpAddr,
    session_id: u32,
    stop_flag: &AtomicBool,
    timeout: Duration,
) -> Result<(), AudioBridgeError> {
    let _ = socket.set_read_timeout(Some(Duration::from_millis(100)));
    let deadline = Instant::now() + timeout;
    let mut buf = [0u8; HEADER_LEN + TAG_LEN + 64];

    while !stop_flag.load(Ordering::Acquire) {
        if Instant::now() >= deadline {
            return Err(AudioBridgeError::NetworkError(
                "Timed out waiting for authenticated UDP Ready probe from receiver".into(),
            ));
        }

        match socket.recv_from(&mut buf) {
            Ok((len, src)) => {
                if !ips_match(src.ip(), target_ip) {
                    continue;
                }
                if len < HEADER_LEN + TAG_LEN {
                    continue;
                }
                match cipher.decrypt_packet(&buf[..len], DIRECTION_R2S, 0, session_id) {
                    Ok((header, _payload)) if header.is_silence() => {
                        log::info!(
                            "audio_bridge: received authenticated UDP Ready probe from {}",
                            src
                        );
                        return Ok(());
                    }
                    _ => continue,
                }
            }
            Err(e)
                if e.kind() == std::io::ErrorKind::WouldBlock
                    || e.kind() == std::io::ErrorKind::TimedOut =>
            {
                continue;
            }
            Err(e) => {
                return Err(AudioBridgeError::NetworkError(format!(
                    "UDP Ready probe recv error: {e}"
                )));
            }
        }
    }

    Err(AudioBridgeError::NetworkError(
        "Sender stopped while waiting for UDP Ready probe".into(),
    ))
}

fn ips_match(src: IpAddr, target: IpAddr) -> bool {
    if src == target {
        return true;
    }
    match (src, target) {
        (IpAddr::V6(v6), IpAddr::V4(v4)) => v6.to_ipv4_mapped() == Some(v4),
        (IpAddr::V4(v4), IpAddr::V6(v6)) => v6.to_ipv4_mapped() == Some(v4),
        _ => false,
    }
}

/// Sink abstraction allowing unit tests to inspect emitted UDP datagrams without sockets.
pub(crate) trait PacketTransport {
    fn send_packet(&mut self, bytes: &[u8]) -> Result<(), AudioBridgeError>;

    /// Non-blocking poll for authenticated receiver-to-sender RTT ping packets.
    /// Returns the `timestamp_ms` of the latest valid `FLAG_PING` datagram if any arrived.
    fn poll_ping_timestamp(&mut self, _cipher: &AeadCipher, _session_id: u32) -> Option<u32> {
        None
    }
}

pub(crate) struct UdpPacketTransport {
    socket: UdpSocket,
    target_addr: SocketAddr,
    nonblocking: bool,
    ping_replay: ReplayWindow,
}

impl UdpPacketTransport {
    pub fn new(socket: UdpSocket, target_addr: SocketAddr, nonblocking: bool) -> Self {
        Self {
            socket,
            target_addr,
            nonblocking,
            ping_replay: ReplayWindow::new(),
        }
    }
}

impl PacketTransport for UdpPacketTransport {
    fn send_packet(&mut self, bytes: &[u8]) -> Result<(), AudioBridgeError> {
        match self.socket.send_to(bytes, self.target_addr) {
            Ok(_) => Ok(()),
            Err(e)
                if matches!(
                    e.kind(),
                    std::io::ErrorKind::WouldBlock
                        | std::io::ErrorKind::Interrupted
                        | std::io::ErrorKind::ConnectionReset
                        | std::io::ErrorKind::ConnectionRefused
                        | std::io::ErrorKind::NetworkUnreachable
                        | std::io::ErrorKind::HostUnreachable
                ) || matches!(e.raw_os_error(), Some(105 | 10055)) =>
            {
                log::debug!("audio_bridge: transient UDP send_to error ({e}); dropping single datagram");
                Ok(())
            }
            Err(e) => Err(AudioBridgeError::NetworkError(format!(
                "UDP send_to failed: {e}"
            ))),
        }
    }

    fn poll_ping_timestamp(&mut self, cipher: &AeadCipher, session_id: u32) -> Option<u32> {
        if !self.nonblocking {
            return None;
        }
        const MAX_DRAIN_PER_POLL: usize = 8;
        let mut buf = [0u8; HEADER_LEN + TAG_LEN + 64];
        let mut latest_ts: Option<u32> = None;

        for _ in 0..MAX_DRAIN_PER_POLL {
            match self.socket.recv_from(&mut buf) {
                Ok((len, src)) => {
                    if !ips_match(src.ip(), self.target_addr.ip()) || len < HEADER_LEN + TAG_LEN {
                        continue;
                    }
                    if let Ok((header, _payload)) = cipher.decrypt_packet_with_replay_check(
                        &buf[..len],
                        DIRECTION_R2S,
                        0,
                        session_id,
                        &mut self.ping_replay,
                    ) && header.is_ping()
                    {
                        latest_ts = Some(header.timestamp_ms);
                    }
                }
                Err(e)
                    if e.kind() == std::io::ErrorKind::WouldBlock
                        || e.kind() == std::io::ErrorKind::TimedOut =>
                {
                    break;
                }
                Err(e)
                    if e.kind() == std::io::ErrorKind::ConnectionReset
                        || e.raw_os_error() == Some(10040) =>
                {
                    // Windows UDP sockets report ICMP Port Unreachable as WSAECONNRESET (10054)
                    // and oversized stray datagrams as WSAEMSGSIZE (10040); skip and keep draining.
                    continue;
                }
                Err(_) => break,
            }
        }

        latest_ts
    }
}

/// Packetizer, silence state machine, and encrypted frame dispatcher shared by Windows and Linux capture.
///
/// - Buffers 48 kHz stereo S16LE PCM into exact 5 ms (960 B) or 7 ms (1344 B) frames.
/// - On a 10 ms OS capture callback (1920 B) with 5 ms framing, sends 2x5 ms frames back-to-back.
/// - On silence or capture timeout: transmits silent PCM for 500 ms (`SILENCE_TAIL_MS`), then
///   switches to 0-byte `FLAG_SILENCE` keepalive packets every 300 ms (`KEEPALIVE_INTERVAL_MS`).
/// - On `discontinuity`: re-anchors `timestamp_ms` to elapsed wall clock and clears partial frames.
pub(crate) struct PcmFrameDispatcher<T: PacketTransport> {
    transport: T,
    cipher: AeadCipher,
    session_id: u32,
    frame_duration_ms: u8,
    frame_bytes: usize,
    seq_counter: SeqCounter,
    session_start: Instant,
    next_timestamp_ms: u32,
    pcm_accum: Vec<u8>,
    silence_elapsed_ms: u32,
    in_keepalive_mode: bool,
    keepalive_accum_ms: u32,
    interval_peak_i16: u16,
    interval_peak_reset: Instant,
    shared: Arc<SenderSharedState>,
}

impl<T: PacketTransport> PcmFrameDispatcher<T> {
    pub fn new(
        transport: T,
        cipher: AeadCipher,
        session_id: u32,
        frame_duration_ms: u8,
        shared: Arc<SenderSharedState>,
    ) -> Result<Self, AudioBridgeError> {
        let frame_bytes = payload_bytes_for_frame_ms(frame_duration_ms)?;
        Ok(Self {
            transport,
            cipher,
            session_id,
            frame_duration_ms,
            frame_bytes,
            seq_counter: SeqCounter::new(),
            session_start: Instant::now(),
            next_timestamp_ms: 0,
            pcm_accum: Vec::with_capacity(frame_bytes * 4),
            silence_elapsed_ms: 0,
            in_keepalive_mode: false,
            keepalive_accum_ms: 0,
            interval_peak_i16: 0,
            interval_peak_reset: Instant::now(),
            shared,
        })
    }

    fn wall_timestamp_ms(&self) -> u32 {
        self.session_start.elapsed().as_millis() as u32
    }

    fn update_peak(&mut self, pcm_bytes: &[u8]) {
        let mut frame_peak: u16 = 0;
        for chunk in pcm_bytes.chunks_exact(2) {
            let sample = i16::from_le_bytes([chunk[0], chunk[1]]);
            let mag = sample.unsigned_abs().min(32_767);
            if mag > frame_peak {
                frame_peak = mag;
            }
        }
        if frame_peak > self.interval_peak_i16 {
            self.interval_peak_i16 = frame_peak;
        }
        if frame_peak > 0 {
            self.shared.max_peak_i16.fetch_max(frame_peak, Ordering::Relaxed);
        }
        if self.interval_peak_reset.elapsed() >= Duration::from_secs(1) {
            self.shared
                .recent_peak_i16
                .store(self.interval_peak_i16, Ordering::Relaxed);
            self.interval_peak_i16 = 0;
            self.interval_peak_reset = Instant::now();
        } else if frame_peak > self.shared.recent_peak_i16.load(Ordering::Relaxed) {
            self.shared
                .recent_peak_i16
                .store(frame_peak, Ordering::Relaxed);
        }
    }

    fn roll_peak_if_elapsed(&mut self) {
        if self.interval_peak_reset.elapsed() >= Duration::from_secs(1) {
            self.shared
                .recent_peak_i16
                .store(self.interval_peak_i16, Ordering::Relaxed);
            self.interval_peak_i16 = 0;
            self.interval_peak_reset = Instant::now();
        }
    }

    pub fn poll_and_echo_pings(&mut self) -> Result<(), AudioBridgeError> {
        if let Some(client_ts_ms) = self
            .transport
            .poll_ping_timestamp(&self.cipher, self.session_id)
        {
            let seq = self.seq_counter.next()?;
            let header = PacketHeader::new_ping_echo(self.session_id, seq, client_ts_ms);
            let packet = self.cipher.encrypt_packet(&header, DIRECTION_S2R, 0, &[])?;
            self.transport.send_packet(&packet)?;
            self.shared.packets_sent.fetch_add(1, Ordering::Relaxed);
            self.shared.ping_echoes_sent.fetch_add(1, Ordering::Relaxed);
        }
        Ok(())
    }

    pub fn on_pcm_48k_s16le(
        &mut self,
        pcm_bytes: &[u8],
        is_silent: bool,
        discontinuity: bool,
    ) -> Result<(), AudioBridgeError> {
        if discontinuity {
            self.pcm_accum.clear();
            self.next_timestamp_ms = self.wall_timestamp_ms();
        }

        if !is_silent {
            self.update_peak(pcm_bytes);
        } else {
            self.roll_peak_if_elapsed();
        }

        if is_silent || pcm_bytes.iter().all(|&b| b == 0) {
            // Convert byte count into duration at 48 kHz * 2 ch * 2 B = 192 B/ms.
            let elapsed_ms = ((pcm_bytes.len() as u64) / 192).max(1) as u32;
            self.handle_silence(elapsed_ms)?;
            return self.poll_and_echo_pings();
        }

        // Transitioning back from keepalive mode: re-anchor timestamp to monotonic wall clock.
        if self.in_keepalive_mode {
            self.in_keepalive_mode = false;
            self.keepalive_accum_ms = 0;
            self.pcm_accum.clear();
            self.next_timestamp_ms = self.wall_timestamp_ms();
        }
        self.silence_elapsed_ms = 0;

        self.pcm_accum.extend_from_slice(pcm_bytes);
        self.flush_complete_frames(false)?;
        self.poll_and_echo_pings()
    }

    pub fn on_timeout_no_audio(&mut self, elapsed_ms: u32) -> Result<(), AudioBridgeError> {
        self.roll_peak_if_elapsed();
        self.handle_silence(elapsed_ms)?;
        self.poll_and_echo_pings()
    }

    fn handle_silence(&mut self, elapsed_ms: u32) -> Result<(), AudioBridgeError> {
        if !self.in_keepalive_mode {
            self.silence_elapsed_ms = self.silence_elapsed_ms.saturating_add(elapsed_ms);

            // Emit silent PCM frames during the 500 ms silence tail.
            let zero_bytes = (elapsed_ms as usize) * 192;
            let start_len = self.pcm_accum.len();
            self.pcm_accum.resize(start_len + zero_bytes, 0);
            self.flush_complete_frames(true)?;

            if self.silence_elapsed_ms >= SILENCE_TAIL_MS {
                self.in_keepalive_mode = true;
                self.keepalive_accum_ms = 0;
                self.pcm_accum.clear();
                self.send_silence_keepalive()?;
            }
            return Ok(());
        }

        self.keepalive_accum_ms = self.keepalive_accum_ms.saturating_add(elapsed_ms);
        if self.keepalive_accum_ms >= KEEPALIVE_INTERVAL_MS {
            self.keepalive_accum_ms %= KEEPALIVE_INTERVAL_MS;
            self.send_silence_keepalive()?;
        }
        Ok(())
    }

    fn flush_complete_frames(&mut self, is_silent_pcm: bool) -> Result<(), AudioBridgeError> {
        let mut offset = 0usize;
        while self.pcm_accum.len() - offset >= self.frame_bytes {
            let seq = self.seq_counter.next()?;
            let ts = if seq == 0 { 0 } else { self.next_timestamp_ms };
            let header = PacketHeader::new_pcm(self.session_id, seq, ts);
            let frame = &self.pcm_accum[offset..offset + self.frame_bytes];
            let packet = self
                .cipher
                .encrypt_packet(&header, DIRECTION_S2R, 0, frame)?;
            self.transport.send_packet(&packet)?;
            self.shared.packets_sent.fetch_add(1, Ordering::Relaxed);
            if is_silent_pcm {
                self.shared
                    .silent_pcm_packets_sent
                    .fetch_add(1, Ordering::Relaxed);
            } else {
                self.shared
                    .audio_packets_sent
                    .fetch_add(1, Ordering::Relaxed);
            }
            self.next_timestamp_ms = ts.wrapping_add(self.frame_duration_ms as u32);
            offset += self.frame_bytes;
        }
        if offset > 0 {
            self.pcm_accum.drain(..offset);
        }
        Ok(())
    }

    fn send_silence_keepalive(&mut self) -> Result<(), AudioBridgeError> {
        let seq = self.seq_counter.next()?;
        let ts = if seq == 0 {
            0
        } else {
            self.wall_timestamp_ms()
        };
        let header = PacketHeader::new_silence(self.session_id, seq, ts);
        let packet = self.cipher.encrypt_packet(&header, DIRECTION_S2R, 0, &[])?;
        self.transport.send_packet(&packet)?;
        self.shared.packets_sent.fetch_add(1, Ordering::Relaxed);
        self.shared.keepalives_sent.fetch_add(1, Ordering::Relaxed);
        self.next_timestamp_ms = ts;
        Ok(())
    }
}

pub fn start_sender(config: AudioBridgeSenderConfig) -> Result<u16, AudioBridgeError> {
    if !platform_capture::is_supported() {
        return Err(AudioBridgeError::UnsupportedPlatform);
    }

    let mut guard = ACTIVE_SENDER.lock();
    if let Some(existing) = guard.as_ref() {
        if !existing.stop_flag.load(Ordering::Acquire)
            && SHARED_STATE.is_running.load(Ordering::Acquire)
        {
            return Err(AudioBridgeError::AlreadyRunning);
        }
        // Clean up finished stale handle before starting a new session.
        if let Some(mut stale) = guard.take() {
            stale.stop_flag.store(true, Ordering::Release);
            if let Some(handle) = stale.worker.take() {
                let _ = handle.join();
            }
        }
    }

    if config.session_id == 0 {
        return Err(AudioBridgeError::InvalidInput(
            "session_id must be non-zero".into(),
        ));
    }
    if config.target_port < 1024 {
        return Err(AudioBridgeError::InvalidInput(format!(
            "target_port {} must be in 1024..=65535",
            config.target_port
        )));
    }
    let _ = payload_bytes_for_frame_ms(config.frame_duration_ms)?;
    let target_ip = parse_and_validate_target_ip(&config.target_ip)?;
    let session_key = SessionKey::from_slice(&config.s2r_key)?;

    // Validate Linux virtual sink access up-front if requested? Capture worker handles setup
    // and reports typed errors via startup channel so VirtualSinkDenied propagates synchronously!
    let (socket, bound_port) = bind_qos_udp_socket(
        target_ip,
        config.udp_port_range_start,
        config.udp_port_range_end,
    )?;
    let target_addr = SocketAddr::new(target_ip, config.target_port);

    let stop_flag = Arc::new(AtomicBool::new(false));
    let worker_stop = stop_flag.clone();
    let shared = SHARED_STATE.clone();
    shared.reset_for_start(bound_port);

    let (ready_tx, ready_rx) = std::sync::mpsc::sync_channel::<Result<(), AudioBridgeError>>(1);
    let session_id = config.session_id;
    let frame_duration_ms = config.frame_duration_ms;

    let worker = thread::Builder::new()
        .name("audio-bridge-sender".into())
        .spawn(move || {
            let _running_guard = RunningGuard(shared.clone());
            let cipher = AeadCipher::new(session_key);

            // Prepare platform capture resources before signaling startup success so platform errors
            // (e.g., Linux VirtualSinkDenied or missing output device) return synchronously.
            let capture_session = match platform_capture::prepare_capture(&config, &shared) {
                Ok(cap) => {
                    let _ = ready_tx.send(Ok(()));
                    cap
                }
                Err(err) => {
                    shared.set_last_error(err.to_string());
                    shared.is_running.store(false, Ordering::Release);
                    let _ = ready_tx.send(Err(err));
                    return;
                }
            };

            // Wait for 1 authenticated UDP Ready probe from target_ip before transmitting PCM.
            eprintln!(
                "[AudioBridge/Rust] Sender started target={target_addr} bound_port={bound_port} session_id={session_id} frame_ms={frame_duration_ms}"
            );
            if let Err(err) = wait_for_ready_probe(
                &socket,
                &cipher,
                target_ip,
                session_id,
                &worker_stop,
                READY_PROBE_TIMEOUT,
            ) {
                if !worker_stop.load(Ordering::Acquire) {
                    eprintln!("[AudioBridge/Rust] Ready probe failed: {err}");
                    log::warn!("audio_bridge: {err}");
                    shared.set_last_error(err.to_string());
                }
                drop(capture_session);
                shared.is_running.store(false, Ordering::Release);
                return;
            }
            shared.ready_probe_received.store(true, Ordering::Release);
            eprintln!("[AudioBridge/Rust] Ready probe received from {target_ip}; starting capture loop");

            // Switch UDP socket to non-blocking so capture callbacks can poll R2S RTT pings without stalling.
            // Only clear the read timeout and enable ping polling if set_nonblocking(true) succeeded.
            let nonblocking = match socket.set_nonblocking(true) {
                Ok(()) => {
                    let _ = socket.set_read_timeout(None);
                    true
                }
                Err(e) => {
                    log::debug!("audio_bridge: failed to set UDP socket nonblocking: {e}");
                    false
                }
            };

            let transport = UdpPacketTransport::new(socket, target_addr, nonblocking);
            let mut dispatcher = match PcmFrameDispatcher::new(
                transport,
                cipher,
                session_id,
                frame_duration_ms,
                shared.clone(),
            ) {
                Ok(d) => d,
                Err(err) => {
                    shared.set_last_error(err.to_string());
                    drop(capture_session);
                    shared.is_running.store(false, Ordering::Release);
                    return;
                }
            };

            if let Err(err) = platform_capture::run_capture_loop(
                capture_session,
                &worker_stop,
                &shared,
                &mut dispatcher,
            ) && !worker_stop.load(Ordering::Acquire)
            {
                eprintln!("[AudioBridge/Rust] Capture loop exited with error: {err}");
                log::warn!("audio_bridge: capture loop exited with error: {err}");
                shared.set_last_error(err.to_string());
            } else {
                eprintln!("[AudioBridge/Rust] Capture loop exited cleanly");
            }

            shared.is_running.store(false, Ordering::Release);
        })
        .map_err(|e| AudioBridgeError::CaptureError(format!("Failed to spawn sender thread: {e}")))?;

    match ready_rx.recv() {
        Ok(Ok(())) => {
            *guard = Some(ActiveSender {
                stop_flag,
                worker: Some(worker),
            });
            Ok(bound_port)
        }
        Ok(Err(err)) => {
            let _ = worker.join();
            Err(err)
        }
        Err(_) => {
            let _ = worker.join();
            Err(AudioBridgeError::CaptureError(
                "Audio bridge sender thread terminated during startup".into(),
            ))
        }
    }
}

pub fn stop_sender() {
    let active = ACTIVE_SENDER.lock().take();
    if let Some(mut sender) = active {
        eprintln!("[AudioBridge/Rust] stop_sender called");
        sender.stop_flag.store(true, Ordering::Release);
        if let Some(handle) = sender.worker.take() {
            let _ = handle.join();
        }
    }
    SHARED_STATE.is_running.store(false, Ordering::Release);
}

pub fn sender_stats() -> AudioBridgeSenderStats {
    SHARED_STATE.snapshot()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::audio_bridge::packet::{PAYLOAD_BYTES_5MS, PAYLOAD_BYTES_7MS};

    struct VecTransport {
        packets: Vec<Vec<u8>>,
    }

    impl VecTransport {
        fn new() -> Self {
            Self {
                packets: Vec::new(),
            }
        }
    }

    impl PacketTransport for VecTransport {
        fn send_packet(&mut self, bytes: &[u8]) -> Result<(), AudioBridgeError> {
            self.packets.push(bytes.to_vec());
            Ok(())
        }
    }

    #[test]
    fn target_ip_validation_rejects_unspecified_multicast_broadcast() {
        assert!(parse_and_validate_target_ip("192.168.1.42").is_ok());
        assert!(parse_and_validate_target_ip("[fe80::1]").is_ok());
        assert!(parse_and_validate_target_ip("0.0.0.0").is_err());
        assert!(parse_and_validate_target_ip("::").is_err());
        assert!(parse_and_validate_target_ip("255.255.255.255").is_err());
        assert!(parse_and_validate_target_ip("224.0.0.1").is_err());
        assert!(parse_and_validate_target_ip("ff02::1").is_err());
    }

    #[test]
    fn dispatcher_sends_paired_2x5ms_frames_per_10ms_callback() {
        let key = SessionKey::from_slice(&[0x33u8; 32]).unwrap();
        let recv_cipher = AeadCipher::new(key.clone());
        let shared = Arc::new(SenderSharedState::new());
        let mut dispatcher =
            PcmFrameDispatcher::new(VecTransport::new(), AeadCipher::new(key), 77, 5, shared.clone())
                .unwrap();

        // 10 ms at 48 kHz stereo S16LE = 1920 bytes -> exactly 2x 960 B frames back-to-back.
        let audio_10ms = vec![0x2Au8; PAYLOAD_BYTES_5MS * 2];
        dispatcher
            .on_pcm_48k_s16le(&audio_10ms, false, false)
            .unwrap();

        assert_eq!(dispatcher.transport.packets.len(), 2);
        assert_eq!(shared.packets_sent.load(Ordering::Relaxed), 2);
        assert_eq!(shared.keepalives_sent.load(Ordering::Relaxed), 0);

        let (h0, p0) = recv_cipher
            .decrypt_packet(&dispatcher.transport.packets[0], DIRECTION_S2R, 0, 77)
            .unwrap();
        let (h1, p1) = recv_cipher
            .decrypt_packet(&dispatcher.transport.packets[1], DIRECTION_S2R, 0, 77)
            .unwrap();
        assert_eq!(h0.seq, 0);
        assert_eq!(h0.timestamp_ms, 0);
        assert!(!h0.is_silence());
        assert_eq!(p0.len(), PAYLOAD_BYTES_5MS);

        assert_eq!(h1.seq, 1);
        assert_eq!(h1.timestamp_ms, 5);
        assert!(!h1.is_silence());
        assert_eq!(p1.len(), PAYLOAD_BYTES_5MS);
    }

    #[test]
    fn dispatcher_supports_7ms_framing() {
        let key = SessionKey::from_slice(&[0x55u8; 32]).unwrap();
        let recv_cipher = AeadCipher::new(key.clone());
        let shared = Arc::new(SenderSharedState::new());
        let mut dispatcher =
            PcmFrameDispatcher::new(VecTransport::new(), AeadCipher::new(key), 88, 7, shared)
                .unwrap();

        let audio = vec![0x7Fu8; PAYLOAD_BYTES_7MS];
        dispatcher.on_pcm_48k_s16le(&audio, false, false).unwrap();
        assert_eq!(dispatcher.transport.packets.len(), 1);
        let (h, p) = recv_cipher
            .decrypt_packet(&dispatcher.transport.packets[0], DIRECTION_S2R, 0, 88)
            .unwrap();
        assert_eq!(h.seq, 0);
        assert_eq!(p.len(), PAYLOAD_BYTES_7MS);
    }

    #[test]
    fn silence_state_machine_emits_500ms_pcm_then_300ms_keepalives() {
        let key = SessionKey::from_slice(&[0x66u8; 32]).unwrap();
        let recv_cipher = AeadCipher::new(key.clone());
        let shared = Arc::new(SenderSharedState::new());
        let mut dispatcher =
            PcmFrameDispatcher::new(VecTransport::new(), AeadCipher::new(key), 99, 5, shared.clone())
                .unwrap();

        // Feed 15 ms timeouts up to 500 ms -> silent PCM frames only, then 1st keepalive at >=500 ms.
        for _ in 0..33 {
            dispatcher.on_timeout_no_audio(15).unwrap(); // 33 * 15 = 495 ms
        }
        assert_eq!(shared.keepalives_sent.load(Ordering::Relaxed), 0);
        let pcm_count_before_ka = dispatcher.transport.packets.len();
        assert!(pcm_count_before_ka >= 99);

        // Next 15 ms crosses 500 ms -> enters keepalive mode and emits 1st 0-byte SILENCE keepalive.
        dispatcher.on_timeout_no_audio(15).unwrap();
        assert_eq!(shared.keepalives_sent.load(Ordering::Relaxed), 1);

        let ka1 = dispatcher.transport.packets.last().unwrap();
        let (h_ka, p_ka) = recv_cipher
            .decrypt_packet(ka1, DIRECTION_S2R, 0, 99)
            .unwrap();
        assert!(h_ka.is_silence());
        assert!(p_ka.is_empty());

        // Another 300 ms of silence -> exactly 1 more keepalive (no PCM frames).
        for _ in 0..20 {
            dispatcher.on_timeout_no_audio(15).unwrap(); // 300 ms
        }
        assert_eq!(shared.keepalives_sent.load(Ordering::Relaxed), 2);
    }

    #[test]
    fn ready_probe_accepts_valid_authenticated_r2s_silence_and_ignores_invalid() {
        let key = SessionKey::from_slice(&[0x77u8; 32]).unwrap();
        let sender_cipher = AeadCipher::new(key.clone());
        let receiver_cipher = AeadCipher::new(key);
        let session_id = 0xCAFE_BABE;

        let (sender_sock, sender_port) =
            bind_qos_udp_socket(IpAddr::V4(Ipv4Addr::LOCALHOST), 0, 0).unwrap();
        let receiver_sock = UdpSocket::bind("127.0.0.1:0").unwrap();
        let sender_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), sender_port);

        // Send a bad (wrong direction) packet first, then a valid R2S SILENCE probe.
        let bad_probe = receiver_cipher
            .encrypt_packet(&PacketHeader::new_silence(session_id, 0, 0), DIRECTION_S2R, 0, &[])
            .unwrap();
        let good_probe = receiver_cipher
            .encrypt_packet(&PacketHeader::new_silence(session_id, 0, 0), DIRECTION_R2S, 0, &[])
            .unwrap();

        let client_handle = thread::spawn(move || {
            thread::sleep(Duration::from_millis(20));
            let _ = receiver_sock.send_to(&bad_probe, sender_addr);
            thread::sleep(Duration::from_millis(20));
            let _ = receiver_sock.send_to(&good_probe, sender_addr);
        });

        let stop = AtomicBool::new(false);
        let res = wait_for_ready_probe(
            &sender_sock,
            &sender_cipher,
            IpAddr::V4(Ipv4Addr::LOCALHOST),
            session_id,
            &stop,
            Duration::from_secs(2),
        );
        client_handle.join().unwrap();
        assert!(res.is_ok());
    }

    #[test]
    fn udp_ping_echo_roundtrip_authenticates_r2s_and_echoes_latest_s2r() {
        let key = SessionKey::from_slice(&[0x88u8; 32]).unwrap();
        let sender_cipher = AeadCipher::new(key.clone());
        let receiver_cipher = AeadCipher::new(key);
        let session_id = 0x1357_2468;

        let (sender_sock, sender_port) =
            bind_qos_udp_socket(IpAddr::V4(Ipv4Addr::LOCALHOST), 0, 0).unwrap();
        sender_sock.set_nonblocking(true).unwrap();

        let receiver_sock = UdpSocket::bind("127.0.0.1:0").unwrap();
        receiver_sock
            .set_read_timeout(Some(Duration::from_secs(2)))
            .unwrap();
        let receiver_addr = receiver_sock.local_addr().unwrap();
        let sender_addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), sender_port);

        let shared = Arc::new(SenderSharedState::new());
        let transport = UdpPacketTransport::new(sender_sock, receiver_addr, true);
        let mut dispatcher =
            PcmFrameDispatcher::new(transport, sender_cipher, session_id, 5, shared.clone())
                .unwrap();

        // Noise / invalid packets must be ignored: wrong direction, non-ping silence, tampered tag, wrong session.
        let wrong_dir = receiver_cipher
            .encrypt_packet(
                &PacketHeader::new_ping_echo(session_id, 1, 1111),
                DIRECTION_S2R,
                0,
                &[],
            )
            .unwrap();
        let plain_silence = receiver_cipher
            .encrypt_packet(
                &PacketHeader::new_silence(session_id, 2, 2222),
                DIRECTION_R2S,
                0,
                &[],
            )
            .unwrap();
        let mut tampered_ping = receiver_cipher
            .encrypt_packet(
                &PacketHeader::new_ping_echo(session_id, 3, 3333),
                DIRECTION_R2S,
                0,
                &[],
            )
            .unwrap();
        let last = tampered_ping.len() - 1;
        tampered_ping[last] ^= 0xFF;
        let wrong_session = receiver_cipher
            .encrypt_packet(
                &PacketHeader::new_ping_echo(session_id ^ 1, 4, 4444),
                DIRECTION_R2S,
                0,
                &[],
            )
            .unwrap();

        // Two valid R2S pings queued back-to-back -> dispatcher echoes the latest timestamp (98765).
        let older_ping = receiver_cipher
            .encrypt_packet(
                &PacketHeader::new_ping_echo(session_id, 5, 55555),
                DIRECTION_R2S,
                0,
                &[],
            )
            .unwrap();
        let latest_ping = receiver_cipher
            .encrypt_packet(
                &PacketHeader::new_ping_echo(session_id, 6, 98765),
                DIRECTION_R2S,
                0,
                &[],
            )
            .unwrap();

        for pkt in [
            &wrong_dir,
            &plain_silence,
            &tampered_ping,
            &wrong_session,
            &older_ping,
            &latest_ping,
        ] {
            receiver_sock.send_to(pkt, sender_addr).unwrap();
        }
        // Give loopback socket a brief moment to queue all datagrams.
        thread::sleep(Duration::from_millis(10));

        dispatcher.poll_and_echo_pings().unwrap();
        assert_eq!(shared.ping_echoes_sent.load(Ordering::Relaxed), 1);
        assert_eq!(shared.packets_sent.load(Ordering::Relaxed), 1);

        let mut recv_buf = [0u8; HEADER_LEN + PAYLOAD_BYTES_5MS + TAG_LEN + 64];
        let (n, _) = receiver_sock.recv_from(&mut recv_buf).unwrap();
        let (echo_hdr, echo_payload) = receiver_cipher
            .decrypt_packet(&recv_buf[..n], DIRECTION_S2R, 0, session_id)
            .unwrap();
        assert!(echo_hdr.is_ping());
        assert!(echo_hdr.is_silence());
        assert_eq!(echo_hdr.timestamp_ms, 98765);
        assert!(echo_payload.is_empty());

        // Calling on_pcm_48k_s16le also polls and echoes a newly arrived ping.
        let ping_during_pcm = receiver_cipher
            .encrypt_packet(
                &PacketHeader::new_ping_echo(session_id, 7, 111_222),
                DIRECTION_R2S,
                0,
                &[],
            )
            .unwrap();
        receiver_sock
            .send_to(&ping_during_pcm, sender_addr)
            .unwrap();
        thread::sleep(Duration::from_millis(10));

        let audio_5ms = vec![0x1Au8; PAYLOAD_BYTES_5MS];
        dispatcher.on_pcm_48k_s16le(&audio_5ms, false, false).unwrap();
        assert_eq!(shared.ping_echoes_sent.load(Ordering::Relaxed), 2);

        let mut saw_pcm_echo = false;
        for _ in 0..2 {
            let (len, _) = receiver_sock.recv_from(&mut recv_buf).unwrap();
            let (hdr, payload) = receiver_cipher
                .decrypt_packet(&recv_buf[..len], DIRECTION_S2R, 0, session_id)
                .unwrap();
            if hdr.is_ping() {
                assert!(hdr.is_silence());
                assert_eq!(hdr.timestamp_ms, 111_222);
                assert!(payload.is_empty());
                saw_pcm_echo = true;
            }
        }
        assert!(saw_pcm_echo);

        // Calling on_timeout_no_audio also polls and echoes a newly arrived ping.
        let ping_during_timeout = receiver_cipher
            .encrypt_packet(
                &PacketHeader::new_ping_echo(session_id, 8, 123_456),
                DIRECTION_R2S,
                0,
                &[],
            )
            .unwrap();
        receiver_sock
            .send_to(&ping_during_timeout, sender_addr)
            .unwrap();
        thread::sleep(Duration::from_millis(10));

        dispatcher.on_timeout_no_audio(15).unwrap();
        assert_eq!(shared.ping_echoes_sent.load(Ordering::Relaxed), 3);

        // Drain the 3 silent PCM frames emitted for 15 ms, then verify the echoed ping packet.
        let mut saw_echo = false;
        for _ in 0..4 {
            let (len, _) = receiver_sock.recv_from(&mut recv_buf).unwrap();
            let (hdr, payload) = receiver_cipher
                .decrypt_packet(&recv_buf[..len], DIRECTION_S2R, 0, session_id)
                .unwrap();
            if hdr.is_ping() {
                assert!(hdr.is_silence());
                assert_eq!(hdr.timestamp_ms, 123_456);
                assert!(payload.is_empty());
                saw_echo = true;
            }
        }
        assert!(saw_echo);

        let diag = shared.snapshot().diagnostics.unwrap();
        assert!(
            diag.contains("ping=3"),
            "Expected ping=3 in diagnostics, got: {diag}"
        );
    }
}
