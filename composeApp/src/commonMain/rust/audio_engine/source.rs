//! Stream sources for the desktop audio engine: local files, HTTP progressive streams (with
//! byte-range seeking through Spotube's stream proxy) and HLS/DASH manifests.

use std::collections::HashMap;
use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};
use std::path::PathBuf;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::{Duration, Instant};

use roxmltree::{Document, Node};
use symphonia::core::io::MediaSource;

use super::engine::CancelToken;

/// Shared client so connections (and TLS sessions) are reused across range reads, seeks and HLS
/// segments. Timeouts are per network operation only: no total-body limit, since a track streams
/// for minutes.
static HTTP_AGENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
    let config = ureq::Agent::config_builder()
        .timeout_resolve(Some(Duration::from_secs(10)))
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_recv_response(Some(Duration::from_secs(20)))
        .timeout_per_read(Some(Duration::from_secs(20)))
        .max_redirects(5)
        .save_redirect_history(true)
        .build();
    ureq::Agent::new_with_config(config)
});

const USER_AGENT: &str = "Spotube";
/// Manifests are tiny; refuse absurd bodies instead of downloading forever.
const MAX_MANIFEST_BYTES: usize = 16 * 1024 * 1024;
/// Init maps are cached while reading; cap both count and memory.
const MAX_MAP_BYTES: usize = 32 * 1024 * 1024;
const MAX_MAP_CACHE_BYTES: usize = 64 * 1024 * 1024;
const MAX_MAP_CACHE_ENTRIES: usize = 64;
const MAX_HLS_SEGMENTS: usize = 200_000;
const MAX_REOPENS: u32 = 3;
/// Overall budget for reading a manifest/init-map body (per-read timeouts alone can be reset
/// forever by a server trickling one byte just under the timeout).
const MAX_BODY_READ_DURATION: Duration = Duration::from_secs(60);

pub struct OpenedSource {
    pub source: Box<dyn MediaSource>,
    /// How much of the decoded audio to discard before playback should start (HLS/DASH segments
    /// start at a segment boundary rather than at the exact requested time).
    pub skip_ms: u64,
    pub duration_ms: Option<u64>,
    /// True when the source was already positioned at the requested start time (HLS/DASH pick the
    /// containing segment itself); false means the player must seek/discard to reach `start_ms`.
    pub start_handled: bool,
}

/// Opens [url] for [protocol] starting at [start_ms]. Blocking (network): call off the UI thread.
pub fn open_source(
    url: &str,
    protocol: &str,
    start_ms: u64,
    cancel: &CancelToken,
) -> Result<OpenedSource, String> {
    if cancel.is_cancelled() {
        return Err("cancelled".into());
    }
    if let Some(path) = file_url_to_path(url) {
        let file = File::open(&path).map_err(|e| format!("Cannot open {}: {e}", path.display()))?;
        return Ok(OpenedSource {
            source: Box::new(file),
            skip_ms: 0,
            duration_ms: None,
            start_handled: false,
        });
    }

    let protocol = protocol.to_ascii_uppercase();
    match protocol.as_str() {
        "HLS" => open_hls(url, start_ms, cancel),
        "DASH" => open_dash(url, start_ms, cancel),
        _ => {
            let source = HttpMediaSource::open(url, 0)?;
            Ok(OpenedSource {
                source: Box::new(source),
                skip_ms: 0,
                duration_ms: None,
                start_handled: false,
            })
        }
    }
}

fn file_url_to_path(url: &str) -> Option<PathBuf> {
    if url.starts_with("http://") || url.starts_with("https://") {
        return None;
    }
    if url.starts_with("file://") {
        return url::Url::parse(url).ok().and_then(|u| u.to_file_path().ok());
    }
    if url.starts_with("mms://") || url.starts_with("rtsp://") {
        return None;
    }
    // Local media paths reach the player as plain absolute paths (`C:\...` or `/...`).
    let path = PathBuf::from(url);
    if path.is_absolute() || url.contains('\\') || (url.len() >= 2 && url.as_bytes()[1] == b':') {
        Some(path)
    } else {
        None
    }
}

// ---------------------------------------------------------------------------------------------
// HTTP helpers
// ---------------------------------------------------------------------------------------------

/// Reject cloud-metadata / link-local targets reachable through untrusted manifest URLs. Loopback
/// stays allowed because Spotube's local stream proxy lives there; private LAN media servers are
/// also allowed for users who stream from their own network.
fn validate_http_url(url: &str) -> Result<(), String> {
    let parsed = url::Url::parse(url).map_err(|e| format!("Invalid URL {url}: {e}"))?;
    match parsed.scheme() {
        "http" | "https" => {}
        other => return Err(format!("Unsupported URL scheme: {other}")),
    }
    let host = parsed.host_str().unwrap_or("").trim_matches(['[', ']']);
    if host.is_empty() {
        return Err(format!("URL has no host: {url}"));
    }
    if let Ok(ip) = host.parse::<std::net::Ipv4Addr>() {
        if ip.is_link_local() || ip.is_unspecified() || ip.is_broadcast() || ip.is_multicast() {
            return Err(format!("Blocked network destination: {host}"));
        }
    } else if let Ok(ip) = host.parse::<std::net::Ipv6Addr>() {
        let first = ip.segments()[0];
        if ip.is_unspecified() || ip.is_multicast() || (first & 0xffc0) == 0xfe80 {
            return Err(format!("Blocked network destination: {host}"));
        }
    }
    Ok(())
}

fn http_get(
    url: &str,
    range: Option<String>,
) -> Result<ureq::http::Response<ureq::Body>, String> {
    validate_http_url(url)?;
    let mut request = HTTP_AGENT
        .get(url)
        .header("User-Agent", USER_AGENT)
        // Never let transparent gzip decompression break Range/Content-Range byte accounting.
        .header("Accept-Encoding", "identity");
    if let Some(range) = range {
        request = request.header("Range", range);
    }
    let response = request
        .call()
        .map_err(|e| format!("Request failed for {url}: {e}"))?;
    // Refuse an HTTPS→HTTP downgrade along the redirect chain.
    if url.starts_with("https://") {
        let final_uri = ureq::ResponseExt::get_uri(&response).to_string();
        if final_uri.starts_with("http://") {
            return Err(format!("Refusing HTTPS to HTTP redirect for {url}"));
        }
    }
    Ok(response)
}

fn effective_url(response: &ureq::http::Response<ureq::Body>, fallback: &str) -> String {
    let uri = ureq::ResponseExt::get_uri(response).to_string();
    if uri.is_empty() {
        fallback.to_string()
    } else {
        uri
    }
}

fn content_encoding_ok(response: &ureq::http::Response<ureq::Body>) -> bool {
    response
        .headers()
        .get("content-encoding")
        .and_then(|v| v.to_str().ok())
        .map(|v| v.trim().eq_ignore_ascii_case("identity"))
        .unwrap_or(true)
}

fn read_limited<R: Read>(
    mut reader: R,
    max_bytes: usize,
    cancel: Option<&CancelToken>,
) -> Result<Vec<u8>, String> {
    let started = Instant::now();
    let mut out = Vec::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        if cancel.is_some_and(|c| c.is_cancelled()) {
            return Err("cancelled".into());
        }
        if started.elapsed() > MAX_BODY_READ_DURATION {
            return Err("Response body took too long".into());
        }
        let n = reader
            .read(&mut buf)
            .map_err(|e| format!("Read failed: {e}"))?;
        if n == 0 {
            break;
        }
        if out.len().saturating_add(n) > max_bytes {
            return Err(format!("Response exceeds {max_bytes} byte limit"));
        }
        out.extend_from_slice(&buf[..n]);
    }
    Ok(out)
}

fn fetch_text(url: &str, cancel: &CancelToken) -> Result<(String, String), String> {
    if cancel.is_cancelled() {
        return Err("cancelled".into());
    }
    let response = http_get(url, None)?;
    let effective = effective_url(&response, url);
    let status = response.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(format!("HTTP {status} fetching {url}"));
    }
    let bytes = read_limited(
        response.into_body().into_reader(),
        MAX_MANIFEST_BYTES,
        Some(cancel),
    )?;
    let text = String::from_utf8_lossy(&bytes).into_owned();
    Ok((strip_bom(&text).to_string(), effective))
}

fn strip_bom(text: &str) -> &str {
    text.strip_prefix('\u{feff}').unwrap_or(text)
}

struct HttpInner {
    reader: Option<Box<dyn Read + Send>>,
    pos: u64,
    len: Option<u64>,
    seekable: bool,
}

/// An HTTP source reading from a byte range; seeking re-requests the new range (Spotube's stream
/// proxy and most music CDNs support `Range`).
pub struct HttpMediaSource {
    url: String,
    inner: Mutex<HttpInner>,
}

impl HttpMediaSource {
    pub fn open(url: &str, start: u64) -> Result<Self, String> {
        let (reader, len, seekable, pos) = http_open_range(url, start)?;
        Ok(Self {
            url: url.to_string(),
            inner: Mutex::new(HttpInner {
                reader: Some(reader),
                pos,
                len,
                seekable,
            }),
        })
    }

    fn reopen(&self, inner: &mut HttpInner, pos: u64) -> io::Result<()> {
        let (reader, len, seekable, actual_pos) = http_open_range(&self.url, pos)
            .map_err(|e| io::Error::new(io::ErrorKind::Other, e))?;
        if actual_pos != pos || !seekable {
            return Err(io::Error::new(
                io::ErrorKind::Other,
                "the stream does not support seeking",
            ));
        }
        inner.reader = Some(reader);
        inner.pos = actual_pos;
        if len.is_some() {
            inner.len = len;
        }
        inner.seekable = true;
        Ok(())
    }
}

impl Read for HttpMediaSource {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        let mut inner = self
            .inner
            .lock()
            .map_err(|_| io::Error::new(io::ErrorKind::Other, "lock poisoned"))?;
        let mut reopens = 0u32;
        loop {
            if inner.pos >= inner.len.unwrap_or(u64::MAX) {
                return Ok(0);
            }
            let known_len = inner.len;
            let at_known_end = known_len.is_some_and(|len| inner.pos >= len);
            if inner.reader.is_none() {
                if inner.seekable && !at_known_end && reopens < MAX_REOPENS {
                    let pos = inner.pos;
                    match self.reopen(&mut inner, pos) {
                        Ok(()) => {
                            reopens += 1;
                            continue;
                        }
                        Err(err) => {
                            // For a 206 with unknown total, a 416 at EOF is the only way to know
                            // we reached the end; other failures must surface as errors.
                            if known_len.is_none() && err.to_string().contains("HTTP 416") {
                                return Ok(0);
                            }
                            return Err(err);
                        }
                    }
                }
                if known_len.is_some_and(|len| inner.pos < len) {
                    return Err(io::Error::new(
                        io::ErrorKind::UnexpectedEof,
                        "stream ended before its known length",
                    ));
                }
                return Ok(0);
            }

            let read_result = {
                let reader = inner.reader.as_mut().unwrap();
                reader.read(buf)
            };
            match read_result {
                Ok(n) if n > 0 => {
                    inner.pos += n as u64;
                    return Ok(n);
                }
                Ok(_) => {
                    // Body ended. If there is still content left in the known length (or the
                    // total was unknown and the server capped this 206), reopen at the current
                    // offset and keep reading.
                    inner.reader = None;
                    if at_known_end {
                        return Ok(0);
                    }
                    if inner.seekable && reopens < MAX_REOPENS {
                        let pos = inner.pos;
                        match self.reopen(&mut inner, pos) {
                            Ok(()) => {
                                reopens += 1;
                                continue;
                            }
                            Err(err) => {
                                if known_len.is_none() && err.to_string().contains("HTTP 416") {
                                    return Ok(0);
                                }
                                return Err(err);
                            }
                        }
                    }
                    if known_len.is_some_and(|len| inner.pos < len) {
                        return Err(io::Error::new(
                            io::ErrorKind::UnexpectedEof,
                            "stream ended before its known length",
                        ));
                    }
                    return Ok(0);
                }
                Err(err) => {
                    // A single read error (e.g. the proxy/CDN closed an idle connection during a
                    // long pause) is retried by reopening from the current position.
                    inner.reader = None;
                    if inner.seekable && !at_known_end && reopens < MAX_REOPENS {
                        let pos = inner.pos;
                        if self.reopen(&mut inner, pos).is_ok() {
                            reopens += 1;
                            continue;
                        }
                    }
                    return Err(err);
                }
            }
        }
    }
}

impl Seek for HttpMediaSource {
    fn seek(&mut self, style: SeekFrom) -> io::Result<u64> {
        let mut inner = self
            .inner
            .lock()
            .map_err(|_| io::Error::new(io::ErrorKind::Other, "lock poisoned"))?;
        if !inner.seekable {
            return Err(io::Error::new(
                io::ErrorKind::Other,
                "the stream is not seekable",
            ));
        }
        let invalid = |msg: &str| io::Error::new(io::ErrorKind::InvalidInput, msg.to_string());
        let target = match style {
            SeekFrom::Start(p) => p,
            SeekFrom::Current(delta) => {
                if delta >= 0 {
                    inner
                        .pos
                        .checked_add(delta as u64)
                        .ok_or_else(|| invalid("seek overflow"))?
                } else {
                    inner
                        .pos
                        .checked_sub(delta.unsigned_abs())
                        .ok_or_else(|| invalid("seek before start"))?
                }
            }
            SeekFrom::End(delta) => {
                let len = inner
                    .len
                    .ok_or_else(|| io::Error::new(io::ErrorKind::Other, "stream length unknown"))?;
                if delta >= 0 {
                    len.checked_add(delta as u64)
                        .ok_or_else(|| invalid("seek overflow"))?
                } else {
                    len.checked_sub(delta.unsigned_abs())
                        .ok_or_else(|| invalid("seek before start"))?
                }
            }
        };
        if target == inner.pos && inner.reader.is_some() {
            return Ok(target);
        }
        if let Some(len) = inner.len {
            if target > len {
                return Err(invalid("seek past end"));
            }
            // At the end there is nothing to request: an HTTP range starting exactly at the
            // content length is invalid and servers (e.g. googlevideo) answer 416. Represent EOF
            // with no reader; reading returns 0 until a seek reopens the stream.
            if target == len {
                inner.reader = None;
                inner.pos = target;
                return Ok(target);
            }
        }
        self.reopen(&mut inner, target)?;
        Ok(target)
    }
}

impl MediaSource for HttpMediaSource {
    fn is_seekable(&self) -> bool {
        self.inner.lock().map(|i| i.seekable).unwrap_or(false)
    }

    fn byte_len(&self) -> Option<u64> {
        self.inner.lock().ok().and_then(|i| i.len)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct ContentRange {
    start: u64,
    end: u64,
    total: Option<u64>,
}

/// Issues a ranged GET starting at [start]. Returns the body reader, total length, whether range
/// requests work, and the actual starting byte.
fn http_open_range(
    url: &str,
    start: u64,
) -> Result<(Box<dyn Read + Send>, Option<u64>, bool, u64), String> {
    let response = http_get(url, Some(format!("bytes={start}-")))?;
    let status = response.status().as_u16();
    let content_range = response
        .headers()
        .get("content-range")
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);
    let content_length = response
        .headers()
        .get("content-length")
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.parse::<u64>().ok());

    let (len, seekable, pos) = match status {
        206 => {
            if !content_encoding_ok(&response) {
                return Err(format!("Encoded partial response for {url}"));
            }
            let range = parse_content_range(content_range.as_deref())
                .ok_or_else(|| format!("Malformed Content-Range for {url}"))?;
            if range.start != start {
                return Err(format!(
                    "Requested byte {start} for {url} but server returned {}",
                    range.start
                ));
            }
            if let Some(total) = range.total {
                if total <= range.end {
                    return Err(format!("Invalid Content-Range total for {url}"));
                }
            }
            (range.total, true, range.start)
        }
        200 => (content_length, false, 0),
        other => return Err(format!("HTTP {other} opening {url}")),
    };
    let reader = response.into_body().into_reader();
    Ok((Box::new(reader), len, seekable, pos))
}

/// Parses `bytes <start>-<end>/<total>` (or `*` total), validating start <= end and total > end.
fn parse_content_range(value: Option<&str>) -> Option<ContentRange> {
    let rest = value?.trim().strip_prefix("bytes ")?.trim();
    let (range, total) = rest.split_once('/')?;
    let (start, end) = range.split_once('-')?;
    let start = start.trim().parse::<u64>().ok()?;
    let end = end.trim().parse::<u64>().ok()?;
    if start > end {
        return None;
    }
    let total = if total.trim() == "*" {
        None
    } else {
        let total = total.trim().parse::<u64>().ok()?;
        if total <= end {
            return None;
        }
        Some(total)
    };
    Some(ContentRange { start, end, total })
}

// ---------------------------------------------------------------------------------------------
// HLS
// ---------------------------------------------------------------------------------------------

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct ByteRange {
    offset: u64,
    length: u64,
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct HlsResource {
    uri: String,
    range: Option<ByteRange>,
}

impl HlsResource {
    fn cache_key(&self) -> (String, Option<(u64, u64)>) {
        (self.uri.clone(), self.range.as_ref().map(|r| (r.offset, r.length)))
    }
}

#[derive(Clone)]
struct HlsSegment {
    uri: String,
    range: Option<ByteRange>,
    /// Init (EXT-X-MAP) segment active for this media segment.
    map: Option<HlsResource>,
    duration_ms: u64,
}

struct HlsPlaylist {
    segments: Vec<HlsSegment>,
    total_ms: u64,
}

fn resolve_url(base: &str, relative: &str) -> String {
    if relative.starts_with("http://") || relative.starts_with("https://") {
        return relative.to_string();
    }
    match url::Url::parse(base) {
        Ok(base_url) => base_url
            .join(relative)
            .map(|u| u.to_string())
            .unwrap_or_else(|_| relative.to_string()),
        Err(_) => relative.to_string(),
    }
}

fn hls_segment_at(segments: &[HlsSegment], start_ms: u64) -> (usize, u64) {
    let mut elapsed = 0u64;
    let mut selected = segments.len().saturating_sub(1);
    let mut selected_start = 0u64;
    for (index, segment) in segments.iter().enumerate() {
        if start_ms <= elapsed || start_ms < elapsed.saturating_add(segment.duration_ms) {
            return (index, elapsed);
        }
        selected = index;
        selected_start = elapsed;
        elapsed = elapsed.saturating_add(segment.duration_ms);
    }
    (selected, selected_start)
}

fn parse_byte_range(attr: &str, implied_from: Option<(u64, u64)>) -> Result<ByteRange, String> {
    let attr = attr.trim();
    let (length_part, offset_part) = match attr.split_once('@') {
        Some((len, off)) => (len.trim(), Some(off.trim())),
        None => (attr, None),
    };
    let length = length_part
        .parse::<u64>()
        .map_err(|_| format!("Invalid HLS byte range: {attr}"))?;
    if length == 0 {
        return Err("HLS byte range length is zero".into());
    }
    let offset = match offset_part {
        Some(off) => off
            .parse::<u64>()
            .map_err(|_| format!("Invalid HLS byte range offset: {attr}"))?,
        None => implied_from
            .map(|(off, len)| off.saturating_add(len))
            .unwrap_or(0),
    };
    Ok(ByteRange { offset, length })
}

fn open_hls(url: &str, start_ms: u64, cancel: &CancelToken) -> Result<OpenedSource, String> {
    let playlist = load_hls_playlist(url, 0, cancel)?;
    if playlist.segments.is_empty() {
        return Err("HLS playlist has no segments".into());
    }
    let duration_ms = playlist.total_ms;
    let (selected, selected_start) = hls_segment_at(&playlist.segments, start_ms);
    let skip_ms = start_ms.saturating_sub(selected_start);
    let source = HlsSource::new(&playlist.segments[selected..]);
    Ok(OpenedSource {
        source: Box::new(source),
        skip_ms,
        duration_ms: Some(duration_ms),
        start_handled: true,
    })
}

fn load_hls_playlist(
    url: &str,
    depth: u32,
    cancel: &CancelToken,
) -> Result<HlsPlaylist, String> {
    let (text, effective_base) = fetch_text(url, cancel)?;
    let mut lines = text.lines().map(str::trim).filter(|line| !line.is_empty());
    match lines.next() {
        Some(first) if first.eq_ignore_ascii_case("#EXTM3U") => {}
        _ => return Err("HLS playlist missing #EXTM3U header".into()),
    }

    let mut segments = Vec::new();
    let mut total_ms = 0u64;
    let mut pending_duration_ms: Option<u64> = None;
    let mut pending_range: Option<(u64, Option<u64>)> = None;
    let mut current_map: Option<HlsResource> = None;
    let mut last_range_end: Option<(String, u64)> = None;
    let mut variant: Option<(u64, String, String)> = None; // bandwidth, codecs, audio group
    let mut best_variant: Option<(u64, String, Option<String>)> = None;
    let mut audio_renditions: HashMap<String, String> = HashMap::new();
    let mut saw_stream_inf = false;
    let mut has_endlist = false;

    for line in lines {
        if cancel.is_cancelled() {
            return Err("cancelled".into());
        }
        if line.starts_with("#EXT-X-KEY:") || line.starts_with("#EXT-X-SESSION-KEY:") {
            if let Some(method) = attribute(line, "METHOD") {
                if !method.eq_ignore_ascii_case("NONE") {
                    return Err("Encrypted HLS streams are not supported".into());
                }
            }
            continue;
        }
        if line.starts_with("#EXT-X-MAP:") {
            let uri = attribute(line, "URI")
                .filter(|u| !u.trim().is_empty())
                .ok_or_else(|| "EXT-X-MAP has an empty URI".to_string())?;
            let range = match attribute(line, "BYTERANGE") {
                Some(value) if !value.trim().is_empty() => Some(parse_byte_range(&value, None)?),
                _ => None,
            };
            current_map = Some(HlsResource {
                uri: resolve_url(&effective_base, &uri),
                range,
            });
            continue;
        }
        if line.starts_with("#EXT-X-MEDIA:") {
            if attribute(line, "TYPE").as_deref() == Some("AUDIO") {
                if let (Some(group), Some(uri)) = (attribute(line, "GROUP-ID"), attribute(line, "URI")) {
                    if !uri.trim().is_empty() {
                        let entry = audio_renditions
                            .entry(group)
                            .or_insert_with(|| resolve_url(&effective_base, &uri));
                        let _ = entry;
                    }
                }
            }
            continue;
        }
        if line.starts_with("#EXT-X-STREAM-INF:") {
            saw_stream_inf = true;
            let bandwidth = attribute(line, "BANDWIDTH")
                .and_then(|v| v.parse::<u64>().ok())
                .unwrap_or(0);
            let codecs = attribute(line, "CODECS").unwrap_or_default();
            let audio_group = attribute(line, "AUDIO");
            variant = Some((bandwidth, codecs, audio_group.unwrap_or_default()));
            continue;
        }
        if line.starts_with("#EXTINF:") {
            let raw = line
                .trim_start_matches("#EXTINF:")
                .split(',')
                .next()
                .unwrap_or("")
                .trim();
            let secs = raw
                .parse::<f64>()
                .ok()
                .filter(|v| v.is_finite() && *v >= 0.0 && *v <= 86_400.0)
                .ok_or_else(|| format!("Invalid EXTINF duration: {raw}"))?;
            pending_duration_ms = Some((secs * 1000.0).round() as u64);
            continue;
        }
        if line.starts_with("#EXT-X-BYTERANGE:") {
            let value = line.trim_start_matches("#EXT-X-BYTERANGE:").trim();
            let (length_part, offset_part) = match value.split_once('@') {
                Some((len, off)) => (len.trim(), Some(off.trim())),
                None => (value, None),
            };
            let length = length_part
                .parse::<u64>()
                .ok()
                .filter(|v| *v > 0)
                .ok_or_else(|| format!("Invalid EXT-X-BYTERANGE: {value}"))?;
            let offset = offset_part
                .map(|v| {
                    v.parse::<u64>()
                        .map_err(|_| format!("Invalid EXT-X-BYTERANGE offset: {value}"))
                })
                .transpose()?;
            pending_range = Some((length, offset));
            continue;
        }
        if line == "#EXT-X-ENDLIST" {
            has_endlist = true;
            continue;
        }
        if line.starts_with('#') {
            continue;
        }

        if saw_stream_inf || variant.is_some() {
            let (bandwidth, codecs, audio_group) = variant.take().unwrap_or((0, String::new(), String::new()));
            let resolved = resolve_url(&effective_base, line);
            let audio_ok = codecs.is_empty()
                || !is_video_only_codecs(&codecs)
                || audio_renditions.contains_key(&audio_group);
            if audio_ok {
                let audio_uri = if audio_group.is_empty() {
                    None
                } else {
                    audio_renditions.get(&audio_group).cloned()
                };
                let better = best_variant
                    .as_ref()
                    .map(|(best, _, _)| bandwidth > *best)
                    .unwrap_or(true);
                if better {
                    best_variant = Some((bandwidth, resolved, audio_uri));
                }
            }
            continue;
        }

        let duration_ms = pending_duration_ms
            .take()
            .ok_or_else(|| "HLS segment without EXTINF duration".to_string())?;
        let resolved = resolve_url(&effective_base, line);
        let range = match pending_range.take() {
            Some((length, Some(offset))) => Some(ByteRange { offset, length }),
            Some((length, None)) => {
                let offset = last_range_end
                    .as_ref()
                    .filter(|(uri, _)| uri == &resolved)
                    .map(|(_, end)| *end)
                    .unwrap_or(0);
                Some(ByteRange { offset, length })
            }
            None => None,
        };
        if let Some(r) = range {
            last_range_end = Some((resolved.clone(), r.offset.saturating_add(r.length)));
        } else {
            last_range_end = None;
        }
        total_ms = total_ms
            .checked_add(duration_ms)
            .ok_or_else(|| "HLS playlist duration overflow".to_string())?;
        segments.push(HlsSegment {
            uri: resolved,
            range,
            map: current_map.clone(),
            duration_ms,
        });
        if segments.len() > MAX_HLS_SEGMENTS {
            return Err("HLS playlist has too many segments".into());
        }
    }

    if saw_stream_inf || best_variant.is_some() {
        if depth >= 2 {
            return Err("HLS master playlist nested too deeply".into());
        }
        let (_, variant_url, audio_uri) =
            best_variant.ok_or_else(|| "HLS master playlist has no playable variants".to_string())?;
        let target = audio_uri.unwrap_or(variant_url);
        return load_hls_playlist(&target, depth + 1, cancel);
    }
    if !has_endlist {
        return Err("Live HLS playlists are not supported".into());
    }
    Ok(HlsPlaylist {
        segments,
        total_ms,
    })
}

fn is_video_only_codecs(codecs: &str) -> bool {
    let lower = codecs.to_ascii_lowercase();
    let has_video = lower.contains("avc")
        || lower.contains("hvc")
        || lower.contains("hev")
        || lower.contains("vp8")
        || lower.contains("vp9")
        || lower.contains("av01")
        || lower.contains("mp4v");
    let has_audio = lower.contains("mp4a")
        || lower.contains("ac-3")
        || lower.contains("ec-3")
        || lower.contains("opus")
        || lower.contains("vorbis")
        || lower.contains("flac")
        || lower.contains("mp3")
        || lower.contains("aac");
    has_video && !has_audio
}

/// Extracts `NAME=value` or `NAME="value"` from an attribute list.
fn attribute(line: &str, name: &str) -> Option<String> {
    let colon = line.find(':')?;
    let attrs = &line[colon + 1..];
    let mut offset = 0usize;
    while offset < attrs.len() {
        let rest = &attrs[offset..];
        let eq = rest.find('=')?;
        let key = rest[..eq].trim().trim_start_matches(',');
        let after_eq = &rest[eq + 1..];
        let (value, consumed) = if let Some(quoted) = after_eq.strip_prefix('"') {
            let end = quoted.find('"')?;
            (quoted[..end].to_string(), eq + 1 + end + 2)
        } else {
            let end = after_eq.find(',').unwrap_or(after_eq.len());
            (after_eq[..end].trim().to_string(), eq + 1 + end)
        };
        if key == name {
            return Some(value);
        }
        offset += consumed;
        while attrs[offset..].starts_with(',') {
            offset += 1;
        }
    }
    None
}

#[derive(Clone)]
enum HlsItem {
    Map(HlsResource),
    Segment(HlsResource),
}

struct HlsState {
    items: Vec<HlsItem>,
    index: usize,
    current: Option<Arc<Vec<u8>>>,
    pos_in_item: usize,
    reader: Option<Box<dyn Read + Send>>,
    /// Bytes of the current segment already delivered (used to resume after a read error).
    segment_pos: u64,
    map_cache: HashMap<(String, Option<(u64, u64)>), Arc<Vec<u8>>>,
    map_cache_bytes: usize,
}

/// Reads a run of HLS/DASH segments as one continuous byte stream (init map, then segments).
pub struct HlsSource {
    state: Mutex<HlsState>,
}

impl HlsSource {
    fn new(segments: &[HlsSegment]) -> Self {
        let mut items = Vec::new();
        let mut last_map: Option<HlsResource> = None;
        for segment in segments {
            match &segment.map {
                Some(map) => {
                    if last_map.as_ref() != Some(map) {
                        items.push(HlsItem::Map(map.clone()));
                        last_map = Some(map.clone());
                    }
                }
                None => last_map = None,
            }
            items.push(HlsItem::Segment(HlsResource {
                uri: segment.uri.clone(),
                range: segment.range.clone(),
            }));
        }
        Self {
            state: Mutex::new(HlsState {
                items,
                index: 0,
                current: None,
                pos_in_item: 0,
                reader: None,
                segment_pos: 0,
                map_cache: HashMap::new(),
                map_cache_bytes: 0,
            }),
        }
    }
}

fn open_resource_reader(
    resource: &HlsResource,
    offset: u64,
) -> Result<Box<dyn Read + Send>, String> {
    let (range_header, absolute_start, expected_len) = if let Some(r) = &resource.range {
        if offset >= r.length {
            return Ok(Box::new(io::empty()));
        }
        let start = r.offset.saturating_add(offset);
        let end = r.offset.saturating_add(r.length).saturating_sub(1);
        (
            Some(format!("bytes={start}-{end}")),
            start,
            Some(r.length - offset),
        )
    } else if offset > 0 {
        (Some(format!("bytes={offset}-")), offset, None)
    } else {
        (None, 0, None)
    };
    let response = http_get(&resource.uri, range_header)?;
    let status = response.status().as_u16();
    match status {
        206 => {
            if !content_encoding_ok(&response) {
                return Err("Encoded partial segment response".into());
            }
            let cr = response
                .headers()
                .get("content-range")
                .and_then(|v| v.to_str().ok())
                .and_then(|v| parse_content_range(Some(v)))
                .ok_or_else(|| "Malformed Content-Range for segment".to_string())?;
            if cr.start != absolute_start {
                return Err(format!(
                    "Requested segment byte {absolute_start} but got {}",
                    cr.start
                ));
            }
            let reader = response.into_body().into_reader();
            match expected_len {
                Some(len) => Ok(Box::new(reader.take(len))),
                None => Ok(Box::new(reader)),
            }
        }
        200 => {
            let mut reader = response.into_body().into_reader();
            if absolute_start > 0 || expected_len.is_some() {
                // Server ignored Range: skip to the requested offset and bound any requested span.
                let mut remaining = absolute_start;
                let mut buf = [0u8; 8192];
                while remaining > 0 {
                    let want = remaining.min(buf.len() as u64) as usize;
                    let n = reader
                        .read(&mut buf[..want])
                        .map_err(|e| format!("Read failed skipping segment offset: {e}"))?;
                    if n == 0 {
                        return Err("Segment ended before requested byte range".into());
                    }
                    remaining -= n as u64;
                }
                match expected_len {
                    Some(len) => Ok(Box::new(reader.take(len))),
                    None => Ok(Box::new(reader)),
                }
            } else {
                Ok(Box::new(reader))
            }
        }
        other => Err(format!("HTTP {other} fetching segment {}", resource.uri)),
    }
}

fn fetch_resource_bytes(resource: &HlsResource) -> Result<Vec<u8>, String> {
    let reader = open_resource_reader(resource, 0)?;
    read_limited(reader, MAX_MAP_BYTES, None)
}

impl Read for HlsSource {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        let mut state = self
            .state
            .lock()
            .map_err(|_| io::Error::new(io::ErrorKind::Other, "lock poisoned"))?;
        let mut retries = 0u32;
        loop {
            if let Some(current) = state.current.clone() {
                if state.pos_in_item < current.len() {
                    let available = &current[state.pos_in_item..];
                    let count = available.len().min(buf.len());
                    buf[..count].copy_from_slice(&available[..count]);
                    state.pos_in_item += count;
                    return Ok(count);
                }
                state.current = None;
                state.pos_in_item = 0;
                state.index += 1;
            }
            if state.index >= state.items.len() {
                return Ok(0);
            }
            let item = state.items[state.index].clone();
            match item {
                HlsItem::Map(resource) => {
                    let key = resource.cache_key();
                    let bytes = if let Some(cached) = state.map_cache.get(&key) {
                        cached.clone()
                    } else {
                        let data = fetch_resource_bytes(&resource)
                            .map_err(|e| io::Error::new(io::ErrorKind::Other, e))?;
                        if data.len() <= MAX_MAP_CACHE_BYTES
                            && state.map_cache_bytes.saturating_add(data.len()) <= MAX_MAP_CACHE_BYTES
                            && state.map_cache.len() < MAX_MAP_CACHE_ENTRIES
                        {
                            let arc = Arc::new(data);
                            state.map_cache_bytes += arc.len();
                            state.map_cache.insert(key, arc.clone());
                            arc
                        } else {
                            Arc::new(data)
                        }
                    };
                    state.current = Some(bytes);
                    state.pos_in_item = 0;
                }
                HlsItem::Segment(resource) => {
                    if state.reader.is_none() {
                        match open_resource_reader(&resource, state.segment_pos) {
                            Ok(reader) => {
                                state.reader = Some(reader);
                                retries = 0;
                            }
                            Err(err) => {
                                retries += 1;
                                if retries >= 3 {
                                    return Err(io::Error::new(io::ErrorKind::Other, err));
                                }
                                continue;
                            }
                        }
                    }
                    let read_result = state.reader.as_mut().unwrap().read(buf);
                    match read_result {
                        Ok(0) => {
                            state.reader = None;
                            state.segment_pos = 0;
                            state.index += 1;
                        }
                        Ok(n) => {
                            state.segment_pos = state.segment_pos.saturating_add(n as u64);
                            return Ok(n);
                        }
                        Err(err) => {
                            // Drop the broken reader; the next loop iteration reopens the
                            // remainder of the segment from the byte we reached.
                            state.reader = None;
                            retries += 1;
                            if retries >= 3 {
                                return Err(err);
                            }
                        }
                    }
                }
            }
        }
    }
}

impl Seek for HlsSource {
    fn seek(&mut self, _style: SeekFrom) -> io::Result<u64> {
        Err(io::Error::new(
            io::ErrorKind::Unsupported,
            "HLS streams are seeked by reopening at a segment boundary",
        ))
    }
}

impl MediaSource for HlsSource {
    fn is_seekable(&self) -> bool {
        false
    }

    fn byte_len(&self) -> Option<u64> {
        None
    }
}

// ---------------------------------------------------------------------------------------------
// DASH (VOD audio: BaseURL, SegmentTemplate, SegmentList; SegmentBase is rejected clearly)
// ---------------------------------------------------------------------------------------------

fn open_dash(url: &str, start_ms: u64, cancel: &CancelToken) -> Result<OpenedSource, String> {
    let (manifest, effective_url) = fetch_text(url, cancel)?;
    if cancel.is_cancelled() {
        return Err("cancelled".into());
    }
    let doc = Document::parse(&manifest).map_err(|e| format!("Invalid DASH manifest: {e}"))?;
    let root = doc.root_element();
    if root.tag_name().name() != "MPD" {
        return Err("DASH manifest root is not MPD".into());
    }
    let mpd_duration_ms = root
        .attribute("mediaPresentationDuration")
        .and_then(parse_iso8601_duration_ms);

    let mut best: Option<(u64, OpenedSource)> = None;
    for rep in doc
        .descendants()
        .filter(|n| n.is_element() && n.tag_name().name() == "Representation")
    {
        if cancel.is_cancelled() {
            return Err("cancelled".into());
        }
        let mime = attr_on_chain(rep, "mimeType").unwrap_or_default().to_ascii_lowercase();
        let content_type = attr_on_chain(rep, "contentType")
            .unwrap_or_default()
            .to_ascii_lowercase();
        let codecs = attr_on_chain(rep, "codecs").unwrap_or_default();
        let video_only = (mime.starts_with("video/") || content_type == "video")
            && is_video_only_codecs(&codecs);
        if video_only {
            continue;
        }
        let is_audio = content_type == "audio"
            || mime.starts_with("audio/")
            || (!codecs.is_empty() && !is_video_only_codecs(&codecs))
            || (mime.is_empty() && content_type.is_empty());
        if !is_audio {
            continue;
        }
        let bandwidth = rep
            .attribute("bandwidth")
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(0);
        if best.as_ref().is_some_and(|(b, _)| bandwidth <= *b) {
            continue;
        }
        let (base, saw_base) = dash_node_base(rep, &effective_url)?;
        let rep_id = rep.attribute("id").unwrap_or("").to_string();
        let template = find_dash_child(rep, "SegmentTemplate")
            .or_else(|| rep.parent().and_then(|p| find_dash_child(p, "SegmentTemplate")));
        let list = find_dash_child(rep, "SegmentList")
            .or_else(|| rep.parent().and_then(|p| find_dash_child(p, "SegmentList")));
        let opened = if let Some(template) = template {
            let (segments, total_ms) =
                build_dash_segment_template(rep, template, &base, &rep_id, bandwidth, mpd_duration_ms)?;
            if segments.is_empty() {
                return Err("DASH SegmentTemplate produced no segments".into());
            }
            let (selected, selected_start) = hls_segment_at(&segments, start_ms);
            let skip_ms = start_ms.saturating_sub(selected_start);
            OpenedSource {
                source: Box::new(HlsSource::new(&segments[selected..])),
                skip_ms,
                duration_ms: Some(total_ms),
                start_handled: true,
            }
        } else if let Some(list) = list {
            let (segments, total_ms) =
                build_dash_segment_list(rep, list, &base, &rep_id, bandwidth, mpd_duration_ms)?;
            if segments.is_empty() {
                return Err("DASH SegmentList produced no segments".into());
            }
            let (selected, selected_start) = hls_segment_at(&segments, start_ms);
            let skip_ms = start_ms.saturating_sub(selected_start);
            OpenedSource {
                source: Box::new(HlsSource::new(&segments[selected..])),
                skip_ms,
                duration_ms: Some(total_ms),
                start_handled: true,
            }
        } else if rep.children().any(|c| c.is_element() && c.tag_name().name() == "SegmentBase") {
            return Err("DASH SegmentBase manifests are not supported".into());
        } else if saw_base {
            let source = HttpMediaSource::open(&base, 0)?;
            OpenedSource {
                source: Box::new(source),
                skip_ms: 0,
                duration_ms: None,
                start_handled: false,
            }
        } else {
            return Err("DASH representation has no BaseURL or supported segment list".into());
        };
        best = Some((bandwidth, opened));
    }

    if let Some((_, opened)) = best {
        return Ok(opened);
    }

    // A few minimal manifests have a single MPD-level BaseURL and no Representation element.
    if let Some(base_url) = doc
        .descendants()
        .find(|n| n.is_element() && n.tag_name().name() == "BaseURL")
    {
        let text = base_url.text().unwrap_or("").trim();
        if text.is_empty() {
            return Err("DASH BaseURL is empty".into());
        }
        let resolved = resolve_url(&effective_url, text);
        let source = HttpMediaSource::open(&resolved, 0)?;
        return Ok(OpenedSource {
            source: Box::new(source),
            skip_ms: 0,
            duration_ms: None,
            start_handled: false,
        });
    }
    Err("DASH manifest has no playable audio representation".into())
}

fn attr_on_chain(node: Node<'_, '_>, name: &str) -> Option<String> {
    let mut current = Some(node);
    while let Some(n) = current {
        if let Some(value) = n.attribute(name) {
            return Some(value.to_string());
        }
        current = n.parent();
    }
    None
}

fn find_dash_child<'a, 'input>(
    node: Node<'a, 'input>,
    tag: &str,
) -> Option<Node<'a, 'input>> {
    node.children()
        .find(|c| c.is_element() && c.tag_name().name() == tag)
}

fn dash_node_base(
    node: Node<'_, '_>,
    manifest_url: &str,
) -> Result<(String, bool), String> {
    let mut chain: Vec<Node<'_, '_>> = node.ancestors().filter(|n| n.is_element()).collect();
    chain.reverse();
    let mut base = manifest_url.to_string();
    let mut saw = false;
    for current in chain {
        if let Some(entry) = current
            .children()
            .find(|c| c.is_element() && c.tag_name().name() == "BaseURL")
        {
            let text = entry.text().unwrap_or("").trim();
            if text.is_empty() {
                return Err("DASH BaseURL is empty".into());
            }
            base = resolve_url(&base, text);
            saw = true;
        }
    }
    Ok((base, saw))
}

fn parse_iso8601_duration_ms(text: &str) -> Option<u64> {
    let rest = text.trim().strip_prefix('P')?;
    let mut ms = 0.0f64;
    let mut in_time = false;
    let mut number = String::new();
    let mut saw_unit = false;
    for ch in rest.chars() {
        if ch == 'T' {
            in_time = true;
            number.clear();
        } else if ch.is_ascii_digit() || ch == '.' {
            number.push(ch);
        } else {
            let value = number.parse::<f64>().ok()?;
            number.clear();
            match (ch, in_time) {
                ('D', false) => ms += value * 86_400_000.0,
                ('H', true) => ms += value * 3_600_000.0,
                ('M', true) => ms += value * 60_000.0,
                ('S', true) => ms += value * 1_000.0,
                ('W', false) => ms += value * 7.0 * 86_400_000.0,
                // Years/months are not precise enough for media durations.
                ('Y' | 'M', false) => return None,
                _ => return None,
            }
            saw_unit = true;
        }
    }
    if !number.is_empty() || !saw_unit || !ms.is_finite() || ms < 0.0 {
        return None;
    }
    Some(ms.round() as u64)
}

fn expand_dash_template(
    template: &str,
    rep_id: &str,
    bandwidth: u64,
    number: u64,
    time: u64,
) -> Result<String, String> {
    let mut out = String::with_capacity(template.len() + 16);
    let mut rest = template;
    while let Some(index) = rest.find('$') {
        out.push_str(&rest[..index]);
        let after = &rest[index + 1..];
        if let Some(stripped) = after.strip_prefix('$') {
            out.push('$');
            rest = stripped;
            continue;
        }
        let Some(end) = after.find('$') else {
            return Err(format!("Unterminated DASH template variable in {template}"));
        };
        let expr = &after[..end];
        let (name, format) = match expr.split_once('%') {
            Some((name, fmt)) => (name, Some(fmt)),
            None => (expr, None),
        };
        let value = match name {
            "RepresentationID" => rep_id.to_string(),
            "Bandwidth" => format_dash_number(bandwidth, format)?,
            "Number" => format_dash_number(number, format)?,
            "Time" => format_dash_number(time, format)?,
            other => return Err(format!("Unsupported DASH template variable ${other}$")),
        };
        out.push_str(&value);
        rest = &after[end + 1..];
    }
    out.push_str(rest);
    Ok(out)
}

fn format_dash_number(value: u64, format: Option<&str>) -> Result<String, String> {
    let Some(spec) = format else {
        return Ok(value.to_string());
    };
    let spec = spec.trim();
    if let Some(width_part) = spec.strip_suffix('d') {
        let width_part = width_part.strip_prefix('0').unwrap_or(width_part);
        if width_part.is_empty() {
            return Ok(value.to_string());
        }
        let width = width_part
            .parse::<usize>()
            .map_err(|_| format!("Unsupported DASH number format %{spec}"))?;
        return Ok(format!("{value:0width$}", width = width));
    }
    Err(format!("Unsupported DASH number format %{spec}"))
}

fn dash_template_resource(
    base: &str,
    template: Option<&str>,
    rep_id: &str,
    bandwidth: u64,
    number: u64,
    time: u64,
) -> Result<Option<HlsResource>, String> {
    let Some(template) = template else {
        return Ok(None);
    };
    if template.trim().is_empty() {
        return Err("Empty DASH segment template".into());
    }
    let expanded = expand_dash_template(template, rep_id, bandwidth, number, time)?;
    Ok(Some(HlsResource {
        uri: resolve_url(base, &expanded),
        range: None,
    }))
}

fn parse_dash_timeline(
    node: Node<'_, '_>,
) -> Result<Vec<(u64, u64)>, String> {
    let mut out = Vec::new();
    let mut current_time = 0u64;
    for s in node
        .children()
        .filter(|c| c.is_element() && c.tag_name().name() == "S")
    {
        if let Some(t) = s.attribute("t") {
            current_time = t
                .parse::<u64>()
                .map_err(|_| format!("Invalid DASH timeline t={t}"))?;
        }
        let d = s
            .attribute("d")
            .and_then(|v| v.parse::<u64>().ok())
            .filter(|v| *v > 0)
            .ok_or_else(|| "Invalid DASH timeline d attribute".to_string())?;
        let repeat = s
            .attribute("r")
            .map(|v| v.parse::<i64>().map_err(|_| format!("Invalid DASH timeline r={v}")))
            .transpose()?
            .unwrap_or(0);
        if repeat < 0 || repeat > 100_000 {
            return Err("Unsupported DASH timeline repeat count".into());
        }
        for _ in 0..=repeat {
            out.push((current_time, d));
            current_time = current_time
                .checked_add(d)
                .ok_or_else(|| "DASH timeline overflow".to_string())?;
            if out.len() > MAX_HLS_SEGMENTS {
                return Err("DASH manifest has too many segments".into());
            }
        }
    }
    Ok(out)
}

fn build_dash_segment_template(
    rep: Node<'_, '_>,
    template: Node<'_, '_>,
    base: &str,
    rep_id: &str,
    bandwidth: u64,
    mpd_duration_ms: Option<u64>,
) -> Result<(Vec<HlsSegment>, u64), String> {
    let media_template = template
        .attribute("media")
        .ok_or_else(|| "DASH SegmentTemplate without media attribute".to_string())?;
    let init_template = template.attribute("initialization");
    let start_number = template
        .attribute("startNumber")
        .map(|v| v.parse::<u64>().map_err(|_| format!("Invalid DASH startNumber={v}")))
        .transpose()?
        .unwrap_or(1);
    let timescale = template
        .attribute("timescale")
        .map(|v| v.parse::<u64>().map_err(|_| format!("Invalid DASH timescale={v}")))
        .transpose()?
        .filter(|v| *v > 0)
        .unwrap_or(1);
    let segment_duration = template
        .attribute("duration")
        .map(|v| v.parse::<u64>().map_err(|_| format!("Invalid DASH duration={v}")))
        .transpose()?
        .filter(|v| *v > 0);

    let timings: Vec<(u64, u64)> = if let Some(timeline) =
        find_dash_child(template, "SegmentTimeline")
            .or_else(|| find_dash_child(rep, "SegmentTimeline"))
    {
        parse_dash_timeline(timeline)?
    } else {
        let duration = segment_duration
            .ok_or_else(|| "DASH SegmentTemplate lacks duration/timeline".to_string())?;
        let period_ms = dash_period_duration_ms(rep).or(mpd_duration_ms).ok_or_else(|| {
            "DASH SegmentTemplate without duration cannot determine VOD length".to_string()
        })?;
        let count = period_ms
            .saturating_mul(timescale)
            .div_ceil(duration.saturating_mul(1000))
            .max(1);
        if count > MAX_HLS_SEGMENTS as u64 {
            return Err("DASH segment count exceeds limit".into());
        }
        (0..count)
            .map(|i| (i.saturating_mul(duration), duration))
            .collect()
    };

    let init = dash_template_resource(base, init_template, rep_id, bandwidth, 0, 0)?;
    let mut segments = Vec::with_capacity(timings.len());
    let mut total_ms = 0u64;
    for (index, (time, ticks)) in timings.into_iter().enumerate() {
        let number = start_number.saturating_add(index as u64);
        let media = dash_template_resource(
            base,
            Some(media_template),
            rep_id,
            bandwidth,
            number,
            time,
        )?
        .ok_or_else(|| "DASH media template missing".to_string())?;
        let duration_ms = ticks
            .checked_mul(1000)
            .map(|v| v / timescale)
            .ok_or_else(|| "DASH duration overflow".to_string())?;
        total_ms = total_ms
            .checked_add(duration_ms)
            .ok_or_else(|| "DASH total duration overflow".to_string())?;
        segments.push(HlsSegment {
            uri: media.uri,
            range: media.range,
            map: init.clone(),
            duration_ms,
        });
    }
    Ok((segments, total_ms))
}

fn build_dash_segment_list(
    rep: Node<'_, '_>,
    list: Node<'_, '_>,
    base: &str,
    rep_id: &str,
    bandwidth: u64,
    mpd_duration_ms: Option<u64>,
) -> Result<(Vec<HlsSegment>, u64), String> {
    let init = if let Some(init_node) = find_dash_child(list, "Initialization") {
        match init_node.attribute("sourceURL") {
            Some(url) if !url.trim().is_empty() => Some(HlsResource {
                uri: resolve_url(base, url),
                range: None,
            }),
            _ => None,
        }
    } else {
        None
    };
    let media_urls: Vec<String> = list
        .children()
        .filter(|c| c.is_element() && c.tag_name().name() == "SegmentURL")
        .map(|c| {
            c.attribute("media")
                .map(str::trim)
                .filter(|url| !url.is_empty())
                .map(str::to_string)
                .ok_or_else(|| "DASH SegmentURL missing media attribute".to_string())
        })
        .collect::<Result<_, _>>()?;
    if media_urls.is_empty() {
        return Err("DASH SegmentList has no SegmentURL entries".into());
    }
    let timescale = list
        .attribute("timescale")
        .map(|v| v.parse::<u64>().map_err(|_| format!("Invalid DASH timescale={v}")))
        .transpose()?
        .filter(|v| *v > 0)
        .unwrap_or(1);
    let timings: Vec<(u64, u64)> = if let Some(timeline) = find_dash_child(list, "SegmentTimeline") {
        parse_dash_timeline(timeline)?
    } else {
        let duration = list
            .attribute("duration")
            .and_then(|v| v.parse::<u64>().ok())
            .filter(|v| *v > 0)
            .or_else(|| {
                let period_ms = dash_period_duration_ms(rep).or(mpd_duration_ms)?;
                let count = media_urls.len() as u64;
                Some(period_ms.saturating_mul(timescale) / count.max(1))
            })
            .unwrap_or(0);
        (0..media_urls.len() as u64)
            .map(|i| (i.saturating_mul(duration), duration))
            .collect()
    };
    let mut segments = Vec::with_capacity(media_urls.len());
    let mut total_ms = 0u64;
    for (index, url) in media_urls.into_iter().enumerate() {
        let (_, ticks) = timings.get(index).copied().unwrap_or((0, 0));
        let duration_ms = if timescale > 0 {
            ticks.saturating_mul(1000) / timescale
        } else {
            0
        };
        total_ms = total_ms
            .checked_add(duration_ms)
            .ok_or_else(|| "DASH total duration overflow".to_string())?;
        segments.push(HlsSegment {
            uri: resolve_url(base, &url),
            range: None,
            map: init.clone(),
            duration_ms,
        });
    }
    // `base`, `rep_id` and `bandwidth` are only needed for template expansion; keep list
    // resolution simple and rooted at the representation base.
    let _ = (rep_id, bandwidth);
    Ok((segments, total_ms))
}

fn dash_period_duration_ms(rep: Node<'_, '_>) -> Option<u64> {
    let mut current = Some(rep);
    while let Some(node) = current {
        if node.is_element() && node.tag_name().name() == "Period" {
            if let Some(duration) = node.attribute("duration") {
                return parse_iso8601_duration_ms(duration);
            }
            return None;
        }
        current = node.parent();
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn segment(duration_ms: u64) -> HlsSegment {
        HlsSegment {
            uri: "https://example.com/seg.ts".to_string(),
            range: None,
            map: None,
            duration_ms,
        }
    }

    fn cancel_token() -> Arc<CancelToken> {
        CancelToken::new()
    }

    #[test]
    fn hls_segment_selection_handles_past_end() {
        let segments = vec![segment(1000), segment(2000)];
        assert_eq!(hls_segment_at(&segments, 0), (0, 0));
        assert_eq!(hls_segment_at(&segments, 1500), (1, 1000));
        assert_eq!(hls_segment_at(&segments, 3000), (1, 1000));
        assert_eq!(hls_segment_at(&segments, 4500), (1, 1000));
    }

    #[test]
    fn hls_segment_selection_handles_zero_duration_first() {
        let segments = vec![segment(0), segment(2000)];
        assert_eq!(hls_segment_at(&segments, 0), (0, 0));
        assert_eq!(hls_segment_at(&segments, 1000), (1, 0));
    }

    #[test]
    fn http_source_reopens_bounded_range_responses() {
        use std::io::Write;
        use std::net::TcpListener;

        let data: Vec<u8> = (0..16_000u32).map(|i| (i % 251) as u8).collect();
        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let addr = listener.local_addr().unwrap();
        let payload = data.clone();
        let server = std::thread::spawn(move || {
            for _ in 0..2 {
                let (mut stream, _) = listener.accept().unwrap();
                let mut req_buf = [0u8; 2048];
                let n = stream.read(&mut req_buf).unwrap();
                let req = String::from_utf8_lossy(&req_buf[..n]);
                let start = req
                    .lines()
                    .find_map(|line| {
                        let lower = line.to_ascii_lowercase();
                        lower
                            .strip_prefix("range: bytes=")
                            .and_then(|v| v.strip_suffix('-'))
                            .and_then(|v| v.trim().parse::<usize>().ok())
                    })
                    .unwrap_or(0);
                let end = (start + 8192).min(payload.len());
                let body = &payload[start..end];
                let headers = format!(
                    "HTTP/1.1 206 Partial Content\r\nContent-Length: {}\r\nContent-Range: bytes {}-{}/{}\r\nConnection: close\r\n\r\n",
                    body.len(),
                    start,
                    end - 1,
                    payload.len()
                );
                stream.write_all(headers.as_bytes()).unwrap();
                stream.write_all(body).unwrap();
            }
        });

        let mut source = HttpMediaSource::open(&format!("http://{addr}/audio"), 0).unwrap();
        let mut out = Vec::new();
        source.read_to_end(&mut out).unwrap();
        server.join().unwrap();
        assert_eq!(out, data);
    }

    #[test]
    fn parses_ext_x_map_uri() {
        assert_eq!(
            attribute("#EXT-X-MAP:URI=\"init.mp4\"", "URI"),
            Some("init.mp4".to_string())
        );
        assert_eq!(
            attribute("#EXT-X-MAP:URI=\"https://cdn.example.com/init.mp4\"", "URI"),
            Some("https://cdn.example.com/init.mp4".to_string())
        );
    }

    #[test]
    fn parses_stream_inf_attributes() {
        let line = "#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"mp4a.40.2\"";
        assert_eq!(attribute(line, "BANDWIDTH"), Some("128000".to_string()));
        assert_eq!(attribute(line, "CODECS"), Some("mp4a.40.2".to_string()));
    }

    #[test]
    fn content_range_requires_valid_bounds() {
        assert_eq!(
            parse_content_range(Some("bytes 0-99/1000")),
            Some(ContentRange {
                start: 0,
                end: 99,
                total: Some(1000)
            })
        );
        assert!(parse_content_range(Some("bytes 100-50/20")).is_none());
        assert!(parse_content_range(Some("bytes 0-99/20")).is_none());
        assert_eq!(
            parse_content_range(Some("bytes 10-19/*")),
            Some(ContentRange {
                start: 10,
                end: 19,
                total: None
            })
        );
    }

    #[test]
    fn parses_iso8601_durations() {
        assert_eq!(parse_iso8601_duration_ms("PT1H2M3.5S"), Some(3_723_500));
        assert_eq!(parse_iso8601_duration_ms("PT30S"), Some(30_000));
        assert!(parse_iso8601_duration_ms("P1Y").is_none());
    }

    #[test]
    fn expands_dash_templates_and_formats_numbers() {
        assert_eq!(
            expand_dash_template("$RepresentationID$/seg-$Number%05d$-$Time$.m4s", "a1", 128000, 7, 1234)
                .unwrap(),
            "a1/seg-00007-1234.m4s"
        );
        assert!(expand_dash_template("$Bandwidth$/x", "a", 1, 1, 1).is_ok());
    }

    #[test]
    fn byte_range_parses_implied_offset() {
        let parsed = parse_byte_range("100@200", None).unwrap();
        assert_eq!(parsed, ByteRange { offset: 200, length: 100 });
        let implied = parse_byte_range("50", Some((200, 100))).unwrap();
        assert_eq!(implied, ByteRange { offset: 300, length: 50 });
        assert!(parse_byte_range("0@1", None).is_err());
    }

    #[test]
    fn cancel_token_starts_uncancelled() {
        let token = cancel_token();
        assert!(!token.is_cancelled());
        token.cancel();
        assert!(token.is_cancelled());
    }
}
