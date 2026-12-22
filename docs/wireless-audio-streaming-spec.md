# Technical Specification: Wireless Audio Streaming (LAN Audio Bridge)

## 1. Overview and goals

This feature streams all OS system audio from a laptop or tablet to an Android phone in real time over a local Wi-Fi network. The phone acts as a low-latency wireless earphone receiver so audio stays in sync with video (for example, watching YouTube on a laptop while exercising with the phone in a pocket).

### Design decisions

| Aspect | Decision |
| :--- | :--- |
| Streaming model | Real-Time System Audio Pipe (Wireless Speaker), not HTTP file casting or multi-room sync. |
| Platform phases | Phase 1 (v1): Windows/Linux laptop to Android phone. Phase 2 (v2): add Android tablet as a sender via `MediaProjection`. |
| Transport and audio format | UDP + Raw PCM 48 kHz, 16-bit signed little-endian, stereo (~1.59 Mbps UDP payload; ~1.63 Mbps IPv4; ~1.66 Mbps IPv6; lossless, 0 ms codec latency, no `libopus` dependency). |
| Laptop speaker handling | Output device picker in UI + virtual sink support (automatic via PipeWire/PulseAudio on Linux; compatible with VB-Cable or an unused output on Windows without shipping a custom kernel driver). |
| Discovery, pairing, security | Automatic mDNS (reusing Spotube's `_spotube-ctrl._tcp`) + manual IP/QR fallback + authenticated pairing (`Allow` + 6-digit SAS, QR HMAC PSK, `Allow Always` with pinned Ed25519 keys in a separate `allowedAudioBridgeDevices` store) + ChaCha20-Poly1305 UDP encryption. |
| Phone controls and pocket UX | Full audio receiver + Android Foreground Service (`PARTIAL_WAKE_LOCK` and `WifiLock` with screen-off 802.11 PSM mitigations), persistent notification (Disconnect/Resume, status/latency info), buffer presets (Low Latency / Balanced / Stable), auto-pause of local Spotube playback and full Audio Focus management, no laptop OS media-key remote control in v1. |
| Connection topology | 1-to-1 (one sender to one active receiver at a time). |
| UI placement | Integrated into `DevicesScreen`; active status shown in `ConnectStatusBanner` (small-screen `HomeScreen`) and `AppSidebar` (desktop/large screens). |

### Spotube repository architectural realities

Spotube's existing playback stack (`vlcj`, `ExoPlayer`, `LocalServer` stream proxy, and `RemoteControlHandler`) only handles media playback inside Spotube and cannot capture OS system audio.

Reusable repository components:
- mDNS device discovery in [DeviceDiscoveryService.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/discovery/DeviceDiscoveryService.kt) and local IP selection in [AdvertiseAddress.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/discovery/AdvertiseAddress.kt).
- Embedded HTTP/WebSocket server in [LocalServer.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/server/LocalServer.kt).
- Rust + UniFFI pipeline via Gobley in [Cargo.toml](file:///e:/Media/Music/spotube_fork/composeApp/Cargo.toml), [lib.rs](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/rust/lib.rs), and [build.gradle.kts](file:///e:/Media/Music/spotube_fork/composeApp/build.gradle.kts).
- Compose Multiplatform UI in [DevicesScreen.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/modules/devices/DevicesScreen.kt), [ConnectStatusBanner.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/modules/shell/ConnectStatusBanner.kt), and [AppSidebar.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/modules/shell/AppSidebar.kt).

Platform constraints to account for:
- `allowedAudioBridgeDevices` must be kept separate from `allowedRemoteDevices` ([RemoteControlHandler.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/remote/RemoteControlHandler.kt)) so Spotube remote-control permission never escalates into a whole-OS system audio tap.
- `WifiManager.WIFI_MODE_FULL_LOW_LATENCY` only takes effect while the app is in the foreground with the screen on (and requires API 29+, while the repo targets `android-minSdk = 28`). When the phone screen turns off in a pocket, the Wi-Fi radio enters 802.11 PSM, so network mitigations and adaptive jitter-buffer expansion are required (see §6).

## 2. Scope and release phases

### Phase 1 (v1)
- Windows desktop sender using the `wasapi` crate directly (WASAPI Loopback).
- Linux desktop sender using `libpulse-binding` (PipeWire/PulseAudio monitor with low `fragsize` and user-space virtual null-sink management).
- Android phone receiver with 1-to-1 connection, ChaCha20-Poly1305 encrypted UDP Raw PCM (Conscrypt JCA + `AudioTrack` Fast Track), and a screen-off resilient Foreground Service.
- UI integration in `DevicesScreen`, `ConnectStatusBanner` (small screens), and `AppSidebar` (large screens).

### Phase 2 (v2)
- Android tablet sender using `MediaProjection` and `AudioPlaybackCaptureConfiguration` (Android 10+).

### Out of scope for v1 (Non-goals)
- Opus codec (the `codec` field is reserved in the UDP packet header for future expansion).
- Remote control of laptop OS media keys from the phone (Play/Pause/Volume for YouTube from the phone).
- 1-to-many topology (fan-out to multiple simultaneous receivers).
- macOS and iOS senders.
- Bundling a custom Windows kernel virtual audio driver, to avoid EV Code Signing certificate requirements and Microsoft WHQL/attestation signing.
- Protection against post-handshake TCP RST DoS attacks on a shared LAN.

### Post-v1 enhancement options (v1.1+)
- Opus codec at 10 to 20 ms (~160 B/packet) if field testing shows 143 to 200 pps / 1.59 Mbps Raw PCM is prone to drops on congested Wi-Fi networks.
- Moving the entire Android receiver data path (UDP socket, AEAD, jitter buffer, adaptive resampler, and AAudio/Oboe callback output) into the Rust NDK crate already built by Gobley to eliminate GC pauses and lower output latency to ~10 to 20 ms.
- Windows Process Loopback (`PROCESS_LOOPBACK_MODE_EXCLUDE_TARGET_PROCESS_TREE`) to exclude specific processes without a virtual cable.
- Native client-bound PipeWire virtual sink on Linux so the daemon automatically removes the sink if the process crashes.

## 3. System architecture and repository mapping

```mermaid
flowchart LR
    A["OS Audio Capture (Rust)\nwasapi / libpulse-binding"] --> B["Resampler 48 kHz S16LE\n& Chunker 5 ms / 7 ms"]
    B --> C["ChaCha20-Poly1305\nAEAD Encrypt"]
    C --> D["UDP Socket\n(DSCP/WMM QoS)"]
    D --> E["Wi-Fi LAN"]
    E --> F["Android DatagramSocket\n(connect + pre-allocated)"]
    F --> G["Conscrypt JCA\nChaCha20-Poly1305 Decrypt"]
    G --> H["Adaptive Jitter Buffer\n(anti-replay + PLC)"]
    H --> I["Adaptive PI Resampler\n(to native rate)"]
    I --> J["AudioTrack\n(Fast Track verified)"]
```

### Rust core (`composeApp/src/commonMain/rust/audio_bridge/`)
Exported via [lib.rs](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/rust/lib.rs) with target-gated crates in [Cargo.toml](file:///e:/Media/Music/spotube_fork/composeApp/Cargo.toml), because Gobley compiles this single crate for desktop, Android, and iOS:
- Windows dependencies under `[target.'cfg(windows)'.dependencies]`: use the `wasapi` crate directly (not `cpal`, which hides silence/discontinuity flags and `AUDCLNT_E_DEVICE_INVALIDATED` recovery).
- Linux dependencies under `[target.'cfg(target_os = "linux")'.dependencies]`: use `libpulse-binding` (not `cpal`, which cannot configure low `pa_buffer_attr.fragsize` or manage `module-null-sink`).
- Android, iOS, and macOS targets: gate capture modules with `#[cfg(windows)]` and `#[cfg(target_os = "linux")]` and provide unsupported stubs so `uniffi::setup_scaffolding!()` compiles cleanly across all targets.
- Shared UniFFI surface (JVM and Android): once-per-session handshake cryptography (`x25519-dalek`, `hkdf`, `sha2`, `ed25519-dalek`, key zeroization via `zeroize`). Per-packet UniFFI calls (200 pps) are forbidden on Android.
- Desktop-only UniFFI surface (JVM): output device enumeration, starting/stopping the high-priority UDP sender thread, session stats, AEAD encryption (`chacha20poly1305`), and Linux virtual sink creation/removal.
- Audio normalization and resampling: convert samples to 48 kHz, 2-channel, 16-bit signed little-endian (`PCM_S16LE`). On Windows, use WASAPI's built-in resampler (`AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY`). On Linux, use `rubato` (short-chunk sinc with pre-allocated buffers, ~1 to 3 ms) or `speexdsp-resampler` (quality 3 to 5, <1 ms) with a resampler latency budget of <=3 ms.

### Linux CI and packaging
- Add `libpulse-dev` to both `build-linux` and `build-linux-arm64` jobs in [spotube-release-binary.yml](file:///e:/Media/Music/spotube_fork/.github/workflows/spotube-release-binary.yml).
- Declare runtime dependencies: `libpulse0` in `debDepends` and `pulseaudio-libs` in `rpmRequires` in [build.gradle.kts](file:///e:/Media/Music/spotube_fork/composeApp/build.gradle.kts), and `libpulse` in [PKGBUILD.mustache](file:///e:/Media/Music/spotube_fork/packaging/aur/PKGBUILD.mustache).
- The Flatpak manifest ([org.spotube.spotube.yml.mustache](file:///e:/Media/Music/spotube_fork/packaging/flatpak/org.spotube.spotube.yml.mustache)) already includes `--socket=pulseaudio`, but the PulseAudio proxy may restrict loading `module-null-sink` or changing the default sink. Handle such failures with a clear UI fallback instructing the user to select another output or configure a virtual sink on the host.

### Common KMP (`composeApp/src/commonMain/kotlin/org/spotube/spotube/core/audiobridge/`)
- `AudioBridgeProtocol.kt`: WebSocket control-channel JSON schemas, protocol version constants, and QR URI parser.
- `AudioBridgeSessionManager.kt`: 1-to-1 session state machine, authenticated handshake/pairing negotiation, `allowedAudioBridgeDevices` management, and `HeartbeatStats` liveness timeout.

### Server, discovery, QR, and deep link
- [LocalServer.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/server/LocalServer.kt): bind `0.0.0.0` when `allowRemoteControl || audioBridgeHostingEnabled`. Keep route gates strictly independent: `/control` only accepts connections when `allowRemoteControl == true`, and `/audio-bridge` only accepts connections when `audioBridgeHostingEnabled == true`. Whenever `LocalServer` binds `0.0.0.0`, restrict all `StreamProxy` HTTP routes (`/stream`, `/manifest`, `/segment`) to loopback peers (`127.0.0.1` and `::1`).
- [RemoteControlService.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/remote/RemoteControlService.kt): advertise `_spotube-ctrl._tcp` when `allowRemoteControl || audioBridgeHostingEnabled`, and forward `audioBridge` and `platform` TXT records to `DeviceDiscoveryService.createService(...)`.
- [DeviceDiscoveryService.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/discovery/DeviceDiscoveryService.kt): extend `DiscoveredDevice` with `audioBridge: Boolean = false` and `platform: String? = null` (or `txt: Map<String, String>`), parse `audioBridge=1` and `platform=windows|linux|android` in `discover()`, and use `preferredAdvertiseAddress()` from [AdvertiseAddress.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/discovery/AdvertiseAddress.kt) for the host IP in QR payloads.
- QR payload and deep link:
  `spotube-bridge://connect?host=<ip>&port=<port>&token=<token>&deviceId=<id>`
  Pin dependencies in [libs.versions.toml](file:///e:/Media/Music/spotube_fork/gradle/libs.versions.toml): a pure-Kotlin/JVM QR encoder for the desktop sender, and an Android scanner behind `expect/actual` (CameraX + ZXing or ML Kit). Declare `android.permission.CAMERA` as optional (falling back to manual IP entry if denied). Register `spotube-bridge://` as a deep link in [AndroidManifest.xml](file:///e:/Media/Music/spotube_fork/composeApp/src/androidMain/AndroidManifest.xml) and handle it via `ExternalUriHandler` in [MainActivity.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/androidMain/kotlin/org/spotube/spotube/MainActivity.kt).

### Android receiver (`composeApp/src/androidMain/kotlin/org/spotube/spotube/core/audiobridge/`)
- `AudioBridgeReceiverService.kt`: Foreground Service (`foregroundServiceType="mediaPlayback"`) separate from [PlaybackService.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/androidMain/kotlin/org/spotube/spotube/media/PlaybackService.kt) with its own notification channel ID and notification ID so its lifecycle does not collide with Media3's `MediaLibraryService`. Holds `PowerManager.PARTIAL_WAKE_LOCK` and `WifiManager.WifiLock` (API 29+ guard for `WIFI_MODE_FULL_LOW_LATENCY`, falling back to `WIFI_MODE_FULL_HIGH_PERF` on API 28).
- Android lifecycle rules:
  - Request runtime `POST_NOTIFICATIONS` permission on Android 13+ before starting the receiver.
  - Call `startForegroundService` only from an explicit user foreground action; wrap `startForeground` in `try/catch` for Android 15+ safety, and create the notification channel asynchronously without `runBlocking { getString(...) }` in `onCreate`.
  - Coordinate `PlaybackService.onTaskRemoved` so it does not call `Process.killProcess(Process.myPid())` while `AudioBridgeReceiverService` is active (or cleanly shuts down the audio bridge session first).
  - Handle notification `Disconnect` and `Resume` buttons via `PendingIntent` + `onStartCommand`.
- `AudioBridgePlaybackEngine.kt`: v1 Kotlin data path using a `connect()`-ed `DatagramSocket` with pre-allocated `ByteArray` buffers, decryption via Conscrypt JCA `Cipher.getInstance("ChaCha20-Poly1305")` (alias `ChaCha20/Poly1305/NoPadding`, native since API 28), once-per-session X25519/HKDF/Ed25519 handshake via Rust UniFFI, adaptive ring/jitter buffer, zero-allocation pure-Kotlin 4-point cubic Hermite adaptive PI resampler (`AdaptivePcmResampler.kt`, <0.2 ms latency, avoiding per-packet UniFFI calls) targeting `AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE` when it differs from 48 kHz, and `AudioTrack` (`PERFORMANCE_MODE_LOW_LATENCY`, `USAGE_MEDIA`, buffer sized as a multiple of `PROPERTY_OUTPUT_FRAMES_PER_BUFFER`). Run receiver/audio threads at `THREAD_PRIORITY_URGENT_AUDIO` and verify `audioTrack.performanceMode == PERFORMANCE_MODE_LOW_LATENCY` at startup (surface a normal-mode indicator if fallback occurs).
- Manifest ([AndroidManifest.xml](file:///e:/Media/Music/spotube_fork/composeApp/src/androidMain/AndroidManifest.xml)): add `android.permission.WAKE_LOCK`, optional `android.permission.CAMERA`, the `spotube-bridge` deep-link intent filter, and the `AudioBridgeReceiverService` declaration.

### Settings (`SettingsModels.kt`), Koin DI (`Modules.kt`), and UI
- Add defaulted `@Serializable` fields to `UserSettings` in [SettingsModels.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/modules/settings/SettingsModels.kt) (`SettingsRepository` already decodes with `ignoreUnknownKeys = true`):
  - `audioBridgeHostingEnabled: Boolean = false`
  - `audioBridgeBufferPreset: AudioBridgeBufferPreset = AudioBridgeBufferPreset.BALANCED`
  - `audioBridgeVirtualSinkEnabled: Boolean = false`
  - `audioBridgeOutputDeviceId: String? = null`
  - `allowedAudioBridgeDevices: List<TrustedAudioBridgeDevice> = emptyList()` (storing `deviceId`, `deviceName`, `pinnedPublicKey`, `pairedAt`)
  - `audioBridgeUplinkKeepAwakeEnabled: Boolean = false`
- Register in [Modules.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/di/Modules.kt): `AudioBridgeSessionManager`, a dedicated Wireless Audio ViewModel, and platform-specific sender/receiver bindings.
- Follow `AGENTS.md` UI rules: all state and logic live in ViewModels, all user-facing strings come from `composeApp/src/commonMain/composeResources/values/strings.xml`, and dialogs use `AdaptiveDialogBottomSheet` / `AdaptiveDropdownBottomSheet`.
- Keep the Audio Bridge permission dialog separate from [ConnectionRequestDialog.kt](file:///e:/Media/Music/spotube_fork/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/remote/ConnectionRequestDialog.kt) (which is bound to `RemoteControlHandler`). `AudioBridgeSessionManager` exposes its own `incomingConnectionRequests` flow, displays the 6-digit SAS during interactive pairing, and provides a trusted-devices list with a Revoke button in `DevicesScreen`.
- `DevicesScreen.kt` lives in `commonMain` (shared with iOS); gate sender/receiver controls by platform capability so iOS hides unsupported controls while compiling cleanly.
- Update `ConnectStatusViewModel` (`ConnectStatusUiState`) and add a live Wireless Audio status row with a navigation callback in both `ConnectStatusBanner.kt` (small-screen `HomeScreen`) and `AppSidebar.kt` (desktop/large screens).

## 4. Laptop speaker handling and virtual audio sink

### Windows (WASAPI Loopback)
- Whether loopback taps pre-volume or post-volume/mute depends on the endpoint driver/APO and Windows' `AUDCLNT_STREAMOPTIONS_POST_VOLUME_LOOPBACK` option. Because many laptop drivers capture post-volume/mute, muting Windows master volume can send silence to the phone. For v1, expose an output endpoint picker in the UI, detect installed virtual devices (such as VB-Cable), and show brief guidance to route Windows output to VB-Cable or an unused HDMI/monitor output when the user wants the laptop's internal speakers silent.
- Initialize capture via `IAudioClient::Initialize` with flags:
  `AUDCLNT_STREAMFLAGS_LOOPBACK | AUDCLNT_STREAMFLAGS_EVENTCALLBACK | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY`
  Do not use `IAudioClient3::InitializeSharedAudioStream`, which does not support loopback mode. If `GetMixFormat()` returns multichannel (`WAVEFORMATEXTENSIBLE`, e.g., 5.1/7.1) and driver autoconversion is rejected, explicitly downmix to stereo before packetizing.
- Silence behavior: WASAPI Loopback stops firing events and delivers 0 buffers when no application is playing audio (for example, pausing YouTube for >3 seconds). Wait on the capture event with a 10 to 20 ms timeout; on `AUDCLNT_BUFFERFLAGS_SILENT` or timeout, transmit silence frames for ~500 ms and then switch to `SILENCE` keepalive packets every 250 to 500 ms so the receiver does not trigger its 3-second Rebuffering timeout.
- Error recovery: re-anchor `timestamp_ms` when `AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY` is set. Register an `IMMNotificationClient` to handle default endpoint changes/removals and recover automatically from `AUDCLNT_E_DEVICE_INVALIDATED`.

### Linux (PipeWire / PulseAudio)
- Recording via `libpulse-binding` must set `pa_buffer_attr { maxlength: u32::MAX, fragsize: pa_usec_to_bytes(5_000..10_000) }` and pass `PA_STREAM_ADJUST_LATENCY` to `pa_stream_connect_record` (without this, PulseAudio defaults to ~2 seconds `fragsize`, breaking lip-sync). Verify actual capture latency via `pa_stream_get_latency()`.
- User-space virtual null-sink: provide a toggle that creates a null-sink with the deterministic name `spotube_audio_bridge_null` without admin privileges.
- Stream migration and crash recovery:
  1. Before changing the default sink, persist `{previousDefaultSink, sinkName, moduleIndex}` to disk.
  2. After switching the default sink to `spotube_audio_bridge_null`, move active unpinned `sink-inputs` to it so an already-playing YouTube tab migrates immediately, then capture from `spotube_audio_bridge_null.monitor`.
  3. On session stop or shutdown hooks (`SIGINT`/`SIGTERM`), move `sink-inputs` back, restore `previousDefaultSink`, and unload the null-sink module.
  4. On app startup, scan for any orphan sink named `spotube_audio_bridge_null` (by name, not by saved module index, since indices shift across daemon restarts), remove it, and restore `previousDefaultSink` from the state file.

## 5. Network protocol and security specification

### WebSocket `/audio-bridge` endpoint hardening
- Close connections with `1008 Policy Violation` whenever `audioBridgeHostingEnabled == false`.
- Reject any upgrade request carrying a non-empty HTTP `Origin` header with `403 Forbidden` to prevent Cross-Site WebSocket Hijacking from the laptop's browser.
- Reject missing or invalid `X-Device-Id`; ignore any client-supplied `X-Request-Id` and generate request IDs server-side with CSPRNG.
- Cap control text frames at 4 KB and reject binary frames on the control channel.
- Enforce a 5-second handshake timeout and a 30-second permission-dialog timeout. Use a bounded permission-request queue (never overwrite a single pending slot) and per-IP cooldown after `Deny`.

### QR token lifecycle and URI validation
- Never transmit a raw `X-Pairing-Token` in HTTP Upgrade headers or JSON frames over `ws://`.
- QR tokens must come from a CSPRNG with >=128 bits of entropy (base64url, >=22 chars), be single-use, expire after 120 seconds (TTL), invalidate immediately on first successful handshake, hosting stop, or QR regeneration, and be compared in constant time.
- QR pairing authorizes one session unless the user explicitly chooses "Remember device". For manual `IP:port` entry without scanning a QR, do not ask the user to type a token; use the interactive `Allow` + 6-digit SAS dialog.
- Receiver QR URI parser validation: enforce scheme `spotube-bridge`, host `connect`, `port in 1024..65535`, and `host` strictly a private or link-local LAN IP literal (RFC 1918, RFC 4193, or `fe80::`; bracket IPv6 literals; reject public IPs and hostnames). Verify `serverDeviceId` in `SessionAccepted` matches the QR `deviceId`.

### CSPRNG, authenticated X25519 handshake, and HKDF-SHA256
- Generate all `deviceId`, `sessionId`, `clientNonce`, `serverNonce`, QR tokens, and keypairs using CSPRNG (`OsRng` in Rust / `SecureRandom` on JVM & Android), never `kotlin.random.Random`.
- Ephemeral X25519 public key encoding: Base64 of 32 raw bytes (reject any length != 32). Enforce RFC 7748 §6.1 contributory check and reject all-zero shared secrets.
- Derive keys via HKDF-SHA256 with `salt = SHA-256(transcript)` and distinct `info` labels:
  - `transcript` = `protocolVersion || serverDeviceId || clientDeviceId || serverPublicKey || clientPublicKey || serverNonce || clientNonce || sessionId || selectedCodec || frameDurationMs`
  - `s2r_key` (32 B): `info = "spotube-bridge-v1-s2r-key"` (server-to-receiver UDP encryption)
  - `control_key` (32 B): `info = "spotube-bridge-v1-control-key"` (post-handshake control HMAC)
  - `auth_key` (32 B): `info = "spotube-bridge-v1-auth"` (handshake key confirmation)
  - `sas_code` (6 decimal digits): 32-bit output of `info = "spotube-bridge-v1-sas"` modulo `1_000_000`
- Transcript authentication paths (handshake ordering `ServerHello` -> `ClientHello` -> `WaitingForPermission` / `SessionAccepted`):
  - Immediately on WebSocket accept, the host emits `ServerHello` carrying `serverDeviceId`, `serverPublicKey`, `serverNonce` (16 B), `sessionId`, `supportedCodecs`, and `frameDurationMs`. Receiving `ServerHello` first allows the client to compute the canonical `transcript`, sign `identitySignature` with Ed25519, and derive `sas_code` locally before host approval.
  - QR path: `ClientHello` carries `clientNonce` (16 B), `rememberDevice`, and `tokenProof = HMAC-SHA256(qrToken, "spotube-bridge-v1-client" || serverDeviceId || clientDeviceId || clientPublicKey || clientNonce)`. `SessionAccepted` returns `serverUdpPort` and `serverProof = HMAC-SHA256(auth_key, SHA-256(transcript))`.
  - First-time mDNS / manual-IP pairing: both laptop and phone derive and display the same 6-digit `sas_code` locally (`WaitingForPermission` carries no plaintext `sasCode` on the wire so a MITM cannot spoof it) for visual verification before the user clicks `Allow` or `Allow Always`.
  - `Allow Always` reconnect: the receiver signs the handshake transcript with its per-install Ed25519 private key (`identitySignature`); the sender verifies it against the pinned public key in `allowedAudioBridgeDevices`, rather than matching `X-Device-Id` strings.
- Zeroize (`zeroize`) ephemeral private keys, shared secrets, and derived keys when a session ends.

### Control JSON messages and 1-to-1 liveness
- `ServerHello`: sent immediately on WebSocket accept with `protocolVersion: 1`, `serverDeviceId`, `serverPublicKey`, `serverNonce`, `sessionId`, `supportedCodecs: [0]`, `frameDurationMs: 5 | 7`.
- `ClientHello`: `protocolVersion: 1`, `supportedCodecs: [0]`, `clientDeviceId`, `clientDeviceName`, `clientPublicKey`, `clientNonce`, `udpPort`, `bufferPreset`, `rememberDevice`, optional `tokenProof` (QR path) or `identitySignature` + `identityPublicKey` (pairing/reconnect).
- `WaitingForPermission`: notifies the receiver that host approval is pending (`message` only; `sas_code` is derived locally on both sides and never sent on the wire).
- `SessionAccepted`: `protocolVersion: 1`, `sessionId`, `serverDeviceId`, `serverUdpPort`, `serverProof`, `sampleRate: 48000`, `channels: 2`, `bitDepth: 16`, `frameDurationMs: 5 | 7`, `codec: 0`.
- `Busy`: rejects a different second client while a 1-to-1 session is active.
- `HeartbeatStats`: sent every 2 to 5 seconds containing `packetLossPct`, `jitterMs`, `bufferDepthMs`, plus a monotonic counter and HMAC-SHA256 tag (`control_key`).
- `Stop`: explicit session teardown from either side (with monotonic counter + HMAC-SHA256 tag).
- `Error`: negotiation or capture failure notice (with monotonic counter + HMAC-SHA256 tag post-handshake).

Liveness and takeover rules:
- The server enforces a 10-second `HeartbeatStats` timeout: if no heartbeat arrives within 10 seconds, the stale session is closed immediately and UDP transmission stops (without waiting for Ktor's 60 to 90 second WebSocket ping timeout).
- Authenticated takeover: if a device with the same verified Ed25519 identity completes a valid new handshake while its previous session is still recorded as active (e.g., phone reconnecting after a Wi-Fi drop), the server replaces the old session instead of returning `Busy`.

### Return-routability and UDP source filtering
- The sender validates `ClientHello.udpPort in 1024..65535` and sends UDP exclusively to the WebSocket TCP peer IP (reject unspecified, multicast, and broadcast addresses).
- The sender waits for one authenticated UDP `Ready` probe from the receiver (or halts UDP output if no valid `HeartbeatStats` arrives within 6 to 10 seconds) to prevent UDP flooding/amplification against an unlistened port.
- The receiver calls `DatagramSocket.connect(serverIp, serverUdpPort)`, validates `magic`, `version`, `session_id`, and packet length before AEAD decryption, and rate-limits authentication failure logs.

### Audio data channel (binary UDP)
- Canonical format: 48,000 Hz, 2 channels, 16-bit signed little-endian (`PCM_S16LE`).
- Framing and MTU strategy:
  - Default `5 ms`: 240 samples/ch x 2 ch x 2 B = 960 B PCM + 16 B header + 16 B tag = 992 B UDP (200 packets/sec). To benefit from 802.11 A-MPDU aggregation on 10 ms OS capture callbacks, the sender may transmit two 5 ms frames back-to-back per callback.
  - Optional `7 ms` (negotiated via `frameDurationMs`): 336 samples/ch = 1,344 B PCM + 32 B overhead = 1,376 B UDP (~143 packets/sec).
  - Raw `10 ms` PCM (1,952 B UDP) is not used because it exceeds the standard 1,500 B MTU and triggers IP fragmentation.
- Safe MTU range: 1,280 bytes (IPv6 minimum MTU, RFC 8200 §5) to 1,500 bytes (standard Ethernet/Wi-Fi MTU). Default 992 B packets stay below both bounds; 7 ms frames (1,376 B) stay below 1,500 B.
- Default bandwidth (5 ms): 200 pps x 992 B = 198,400 B/s = ~1.59 Mbps UDP payload (~1.63 Mbps IPv4 / ~1.66 Mbps IPv6).

UDP packet layout (big-endian header):

| Offset (bytes) | Size | Field | Description |
| :--- | :--- | :--- | :--- |
| 0..1 | 2 bytes | `magic` | `0x53 0x42` (`"SB"`) |
| 2 | 1 byte | `version` | `1` |
| 3 | 1 byte | `codec_flags` | Bits 0..3: codec (`0 = PCM_S16LE`, `1 = OPUS` reserved). Bit 4: `SILENCE` keepalive (payload may be 0 B). |
| 4..7 | 4 bytes | `session_id` | Non-zero `uint32` CSPRNG |
| 8..11 | 4 bytes | `seq` | `uint32`, increments by 1 per packet |
| 12..15 | 4 bytes | `timestamp_ms` | `uint32` milliseconds since session start (`0` at `seq = 0`, unsigned wrapping deltas) |
| 16..(16+N-1) | `N` bytes | `payload` | ChaCha20-Poly1305 encrypted PCM (`N = 960` for 5 ms, `1344` for 7 ms, `0` for `SILENCE` keepalive) |
| (16+N)..(31+N) | 16 bytes | `tag` | Poly1305 authentication tag |

AEAD and anti-replay parameters (RFC 8439 §2.8 and RFC 6479):
- Associated Data (AAD): 16-byte header (offsets `0..15`).
- 96-bit big-endian nonce: `[session_id (4B BE) || direction (1B: 0x01=S2R, 0x02=R2S) || epoch (3B BE) || seq (4B BE)]`.
- Nonce reuse prohibition: `seq` must never wrap to 0; the sender must stop or rekey before `seq == 0xFFFF_FFFE`. Every WebSocket reconnect must perform a fresh X25519 handshake with a new `session_id`.
- Anti-replay: the receiver maintains a 128- or 256-packet sliding bitmap window. Check the window read-only before AEAD decryption, and advance it only after the Poly1305 authentication tag validates, so a single spoofed high-`seq` packet cannot permanently stall playback.

## 6. Latency management, jitter buffer, and Android pocket UX

### Jitter buffer presets and realistic latency budget (wired earphones, screen on)

| Preset | Target jitter buffer | Estimated glass-to-glass latency |
| :--- | :--- | :--- |
| Low Latency | 20 ms (4 frames @5 ms) | ~55 to 95 ms |
| Balanced (default) | 40 ms (8 frames @5 ms) | ~75 to 115 ms |
| Stable | 80 ms (16 frames @5 ms) | ~115 to 155 ms |

Component breakdown outside the jitter buffer (~35 to 75 ms total):
- OS shared capture period: ~10 ms (Windows WASAPI) or 10 to 20 ms (Linux).
- Resampling: 1 to 3 ms.
- Wi-Fi LAN transit (screen on): 2 to 10 ms.
- Android `AudioTrack` Fast Track + HAL/DAC: 20 to 45 ms.

The ITU-R BT.1359 lip-sync threshold is roughly ~90 to 125 ms for lagging audio. Screen-off 802.11 PSM and Bluetooth A2DP earphones (~150 to 300 ms extra latency) push total latency well above the table above.

### Jitter buffer mechanics, PLC, and clock drift
- Playout pre-roll: hold initial playout until `bufferDepth >= target`.
- Late packets and upper cap: discard packets with `seq < nextPlaySeq` using modular wrapping `u32` comparison. Cap maximum buffer depth at `target + 100 ms` (dropping oldest excess frames with a short crossfade).
- Packet Loss Concealment (PLC): do not repeat a static 5 ms frame consecutively, which produces a 200 Hz metallic buzz. For 1 to 2 missing frames, use WSOLA or mirrored-tail repetition with a 2 ms overlap-add crossfade. For >=3 consecutive missing frames, apply an exponential decay to silence over ~40 ms.
- Clock drift: laptop and phone crystal oscillators typically skew by 20 to 100 ppm (1.2 to 6 ms/min). Use continuous software adaptive resampling driven by a damped PI controller over an EWMA of buffer depth (rate adjustments within +-0.01% to +-0.1%, below pitch-perception thresholds). Never call `AudioTrack.setPlaybackRate()` or `setPlaybackParams()`, as both disqualify Android's Fast Track. Reserve discrete frame drops/inserts (with 2 to 5 ms crossfade) strictly for large error recovery (>+-80 to 100 ms).

### Screen-off resilience, 802.11 PSM, and Android audio routing
- `WifiLock` guard: use `WIFI_MODE_FULL_LOW_LATENCY` on API 29+ and fall back to `WIFI_MODE_FULL_HIGH_PERF` on API 28. Because this lock only applies while the app is foregrounded with the screen on, add 802.11 PSM mitigations for pocket use:
  - Set DSCP/WMM QoS on both sender and receiver UDP sockets (`setTrafficClass(0xB8)` or `0x88`).
  - Provide an optional toggle for a lightweight uplink keep-awake probe (authenticated 16-byte UDP packet every 25 to 50 ms while the screen is off), with a battery-impact note in the UI.
  - Allow the adaptive jitter buffer to expand automatically up to 150 to 250 ms when PSM bursts are detected, and shrink gradually once arrival jitter stabilizes.
- Full Audio Focus handling: when the receiver session starts, defensively call `audioPlayer.pause()` and request `AUDIOFOCUS_GAIN` (`USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`) with a dedicated `OnAudioFocusChangeListener`:
  - `AUDIOFOCUS_LOSS_TRANSIENT`: mute/pause local output while focus is lost and resume on `AUDIOFOCUS_GAIN`.
  - `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`: apply software ducking to PCM before writing to `AudioTrack`.
  - `AUDIOFOCUS_LOSS`: stop the session and release focus.
  - Call `abandonAudioFocusRequest()` in `onDestroy` or on stop.
- Routing changes and Bluetooth: monitor output changes via `AudioDeviceCallback` / `AudioTrack.addOnRoutingChangedListener`. Recreate `AudioTrack` if the native sample rate or route changes, and show a non-blocking lip-sync warning when connected to `TYPE_BLUETOOTH_A2DP` or BLE Audio.
- Unplugging earphones (`ACTION_AUDIO_BECOMING_NOISY`): register the broadcast receiver dynamically with `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` (required on Android 14+). Single behavior: pause/mute local output on the phone, expose `Resume` and `Disconnect` actions in the notification, and auto-disconnect after 60 seconds paused.
- Timeouts and recovery: if no audio or `SILENCE` keepalive packet arrives for 3 seconds, enter Rebuffering. If the WebSocket drops, attempt reconnect (with a new X25519 handshake and `session_id`) using backoff for up to ~15 seconds, then stop the service automatically to avoid draining battery in a pocket.
- Include a help note in the UI explaining how to exempt Spotube from OEM battery optimization (MIUI, OneUI, ColorOS).

## 7. Phase 2 plan: Android tablet sender (`MediaProjection`)

- Reuses 100% of the v1 `/audio-bridge` WebSocket control protocol and binary UDP packet format.
- Required permissions: `FOREGROUND_SERVICE_MEDIA_PROJECTION` plus manifest and runtime `RECORD_AUDIO` (without `RECORD_AUDIO`, `setAudioPlaybackCaptureConfig()` throws `UnsupportedOperationException`).
- Mandatory Android 14+ (`targetSdk = 37`) lifecycle sequence:
  1. Obtain user consent intent from the `MediaProjection` system dialog (single-use token; must be requested per session).
  2. Call `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)`.
  3. Call `MediaProjectionManager.getMediaProjection()`.
  4. Register `MediaProjection.Callback.onStop()` before starting capture.
  5. Start `AudioRecord` with `AudioPlaybackCaptureConfiguration`.
- OS content restrictions: only `USAGE_MEDIA`, `USAGE_GAME`, and `USAGE_UNKNOWN` within the same user profile can be captured. Widevine DRM streams and apps opting out via `allowAudioPlaybackCapture="false"` produce silence without throwing an error.

## 8. Edge cases, technical risks, and verification plan

### Edge cases and risks
- Laptop output endpoint not running at 48 kHz (e.g., 44.1 kHz or 96 kHz), handled by WASAPI `AUTOCONVERTPCM` on Windows, `rubato` (<=3 ms) on Linux, and the pure-Kotlin 4-point cubic Hermite adaptive PI resampler (`AdaptivePcmResampler.kt`, <0.2 ms) on Android.
- Default output device changed or unplugged on the laptop mid-stream (handled via `IMMNotificationClient` / `AUDCLNT_E_DEVICE_INVALIDATED` on Windows and PulseAudio event monitoring on Linux).
- Windows Defender Firewall blocking TCP/WebSocket or UDP ports: use a documented/fixed UDP port range, display first-run firewall prompt guidance in the UI, and optionally add a firewall rule in the Windows installer.
- Failure to restore the Linux default sink after an abnormal crash (handled by orphan detection of `spotube_audio_bridge_null` and state-file recovery at startup).
- GraalVM native image metadata: run `:composeApp:runWithNativeAgent`, exercise the desktop sender, and close the app cleanly so new `uniffi.compose_app.*` bindings merge into [reachability-metadata.json](file:///e:/Media/Music/spotube_fork/composeApp/graalvm/reachability-metadata.json). Android receiver code is outside GraalVM scope.

### Verification plan
1. Rust unit tests (`cargo test` in `composeApp/`):
   - Serialization and deserialization of the 16-byte binary header including the `SILENCE` flag.
   - X25519 handshake (including rejecting invalid key lengths and RFC 7748 §6.1 all-zero shared secrets), HKDF derivation, Ed25519 signature verification, ChaCha20-Poly1305 roundtrip, and rejection of tampered or replayed packets under the 128/256-packet sliding window (verify-before-advance).
   - 44.1 kHz to 48 kHz resampler output and processing latency.
   - Ring/jitter buffer behavior during pre-roll, out-of-order/late packets, 1-2 vs >=3 lost frames (PLC), and PI-controller clock drift.
2. KMP unit tests (`commonTest` and `jvmTest`, run via `:composeApp:jvmTest`):
   - 1-to-1 session state machine (including `Busy` rejection, 10-second `HeartbeatStats` timeout, and authenticated same-device takeover).
   - QR URI parser (reject public IPs, hostnames, out-of-range ports; support bracketed IPv6).
   - `DiscoveredDevice` TXT parsing (`audioBridge`, `platform`).
   - Backward-compatible `UserSettings` decoding for new fields.
   - `LocalServer` binding isolation (`allowRemoteControl = false, audioBridgeHostingEnabled = true`: `/audio-bridge` active, `/control` rejected, `StreamProxy` rejects non-loopback peers).
3. End-to-end field tests (Windows/Linux laptop to Android phone):
   - YouTube A/V lip-sync check with wired earphones across all three buffer presets.
   - 30-minute walk test with the phone screen locked in a pocket, measuring 802.11 PSM jitter with and without the keep-awake probe.
   - Pausing and resuming YouTube for >5 seconds on Windows to verify no false Rebuffering or `DATA_DISCONTINUITY` timestamp jumps.
   - Silencing laptop speakers via virtual sink (Linux, including `SIGKILL` crash and restart recovery) and VB-Cable (Windows).
   - Temporary Wi-Fi disconnect/reconnect to verify rekeyed reconnect, Rebuffering, and auto-stop timeouts.
   - Unplugging earphones (`ACTION_AUDIO_BECOMING_NOISY`), swiping the app from Android recents while Audio Bridge is active, and incoming phone calls (transient Audio Focus loss).
