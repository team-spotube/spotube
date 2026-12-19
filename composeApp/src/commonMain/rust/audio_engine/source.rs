//! Stream sources for the desktop audio engine: local files, HTTP progressive streams (with
//! byte-range seeking through Spotube's stream proxy) and HLS/DASH manifests.

use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};
use std::path::PathBuf;
use std::sync::{LazyLock, Mutex};
use std::time::Duration;

use symphonia::core::io::MediaSource;

/// Shared client so connections (and TLS sessions) are reused across range reads, seeks and HLS
/// segments. Timeouts are per network operation only: no total-body limit, since a track streams
/// for minutes. Connect/header stalls and stalled reads still fail promptly when a track is skipped.
static HTTP_AGENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
    let config = ureq::Agent::config_builder()
        .timeout_resolve(Some(Duration::from_secs(10)))
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_recv_response(Some(Duration::from_secs(20)))
        .timeout_per_read(Some(Duration::from_secs(20)))
        .build();
    ureq::Agent::new_with_config(config)
});

const USER_AGENT: &str = "Spotube";

pub struct OpenedSource {
    pub source: Box<dyn MediaSource>,
    /// How much of the decoded audio to discard before playback should start (HLS segments start
    /// at a segment boundary rather than at the exact requested time).
    pub skip_ms: u64,
    pub duration_ms: Option<u64>,
    /// True when the source was already positioned at the requested start time (HLS picks the
    /// containing segment itself); false means the player must seek/discard to reach `start_ms`.
    pub start_handled: bool,
}

/// Opens [url] for [protocol] starting at [start_ms]. Blocking (network): call off the UI thread.
pub fn open_source(url: &str, protocol: &str, start_ms: u64) -> Result<OpenedSource, String> {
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
        "HLS" => open_hls(url, start_ms),
        "DASH" => open_dash(url, start_ms),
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
        if inner.pos >= inner.len.unwrap_or(u64::MAX) {
            return Ok(0);
        }
        let Some(reader) = inner.reader.as_mut() else {
            return Ok(0);
        };
        let read = reader.read(buf)?;
        if read > 0 {
            inner.pos += read as u64;
            return Ok(read);
        }
        // A server may cap a 206 response to a subset of the requested open-ended range. If the
        // body ends before the known total length, request the next range instead of reporting EOF.
        if inner.seekable && inner.len.is_some_and(|len| inner.pos < len) {
            let pos = inner.pos;
            inner.reader = None;
            self.reopen(&mut inner, pos)?;
            let Some(reader) = inner.reader.as_mut() else {
                return Ok(0);
            };
            let read = reader.read(buf)?;
            inner.pos += read as u64;
            return Ok(read);
        }
        Ok(0)
    }
}

impl Seek for HttpMediaSource {
    fn seek(&mut self, style: SeekFrom) -> io::Result<u64> {
        let mut inner = self
            .inner
            .lock()
            .map_err(|_| io::Error::new(io::ErrorKind::Other, "lock poisoned"))?;
        if !inner.seekable {
            return Err(io::Error::new(io::ErrorKind::Other, "the stream is not seekable"));
        }
        let target = match style {
            SeekFrom::Start(p) => p,
            SeekFrom::Current(delta) => {
                if delta >= 0 {
                    inner.pos.saturating_add(delta as u64)
                } else {
                    inner.pos.saturating_sub(delta.unsigned_abs())
                }
            }
            SeekFrom::End(delta) => {
                let len = inner
                    .len
                    .ok_or_else(|| io::Error::new(io::ErrorKind::Other, "stream length unknown"))?;
                if delta >= 0 {
                    len.saturating_add(delta as u64)
                } else {
                    len.saturating_sub(delta.unsigned_abs())
                }
            }
        };
        if target == inner.pos && inner.reader.is_some() {
            return Ok(target);
        }
        if let Some(len) = inner.len {
            if target > len {
                return Err(io::Error::new(io::ErrorKind::InvalidInput, "seek past end"));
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

fn http_get(url: &str, range: Option<String>) -> Result<ureq::http::Response<ureq::Body>, String> {
    let mut request = HTTP_AGENT.get(url).header("User-Agent", USER_AGENT);
    if let Some(range) = range {
        request = request.header("Range", range);
    }
    request.call().map_err(|e| format!("Request failed for {url}: {e}"))
}

/// Issues a ranged GET starting at [start]. Returns the body reader, total length, whether range
/// requests work, and the actual starting byte.
fn http_open_range(url: &str, start: u64) -> Result<(Box<dyn Read + Send>, Option<u64>, bool, u64), String> {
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
            let (first, total) = parse_content_range(content_range.as_deref())
                .ok_or_else(|| format!("Malformed Content-Range for {url}"))?;
            (total, true, first)
        }
        200 => (content_length, false, 0),
        other => return Err(format!("HTTP {other} opening {url}")),
    };
    let reader = response.into_body().into_reader();
    Ok((Box::new(reader), len, seekable, pos))
}

/// Parses `bytes <start>-<end>/<total>` (or `*` total).
fn parse_content_range(value: Option<&str>) -> Option<(u64, Option<u64>)> {
    let rest = value?.trim().strip_prefix("bytes ")?.trim();
    let (range, total) = rest.split_once('/')?;
    let (start, _end) = range.split_once('-')?;
    let start = start.trim().parse::<u64>().ok()?;
    let total = if total.trim() == "*" {
        None
    } else {
        Some(total.trim().parse::<u64>().ok()?)
    };
    Some((start, total))
}

fn fetch_text(url: &str) -> Result<String, String> {
    let response = http_get(url, None)?;
    let status = response.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(format!("HTTP {status} fetching {url}"));
    }
    response
        .into_body()
        .read_to_vec()
        .map(|bytes| String::from_utf8_lossy(&bytes).into_owned())
        .map_err(|e| format!("Cannot read {url}: {e}"))
}

fn fetch_bytes(url: &str) -> Result<Vec<u8>, String> {
    let response = http_get(url, None)?;
    let status = response.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(format!("HTTP {status} fetching {url}"));
    }
    response
        .into_body()
        .read_to_vec()
        .map_err(|e| format!("Cannot read {url}: {e}"))
}

// ---------------------------------------------------------------------------------------------
// HLS
// ---------------------------------------------------------------------------------------------

#[derive(Clone)]
struct HlsSegment {
    uri: String,
    /// Init (EXT-X-MAP) segment active for this media segment.
    map_uri: Option<String>,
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
        if start_ms < elapsed.saturating_add(segment.duration_ms) {
            return (index, elapsed);
        }
        selected = index;
        selected_start = elapsed;
        elapsed = elapsed.saturating_add(segment.duration_ms);
    }
    (selected, selected_start)
}

fn open_hls(url: &str, start_ms: u64) -> Result<OpenedSource, String> {
    let playlist = load_hls_playlist(url, 0)?;
    if playlist.segments.is_empty() {
        return Err("HLS playlist has no segments".into());
    }
    let duration_ms = playlist.total_ms;
    let (selected, selected_start) = hls_segment_at(&playlist.segments, start_ms);
    let skip_ms = start_ms.saturating_sub(selected_start);
    let source = HlsSource::new(&playlist.segments[selected..])?;
    Ok(OpenedSource {
        source: Box::new(source),
        skip_ms,
        duration_ms: Some(duration_ms),
        start_handled: true,
    })
}

fn load_hls_playlist(url: &str, depth: u32) -> Result<HlsPlaylist, String> {
    let text = fetch_text(url)?;
    let mut segments = Vec::new();
    let mut total_ms = 0u64;
    let mut pending_duration_ms: Option<u64> = None;
    let mut current_map: Option<String> = None;
    let mut is_master = false;
    let mut best_variant: Option<(u64, String)> = None;
    let mut pending_bandwidth: Option<u64> = None;

    for raw_line in text.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        if line.starts_with("#EXT-X-MAP:") {
            if let Some(uri) = attribute(line, "URI") {
                current_map = Some(resolve_url(url, &uri));
            }
            continue;
        }
        if line.starts_with("#EXT-X-STREAM-INF:") {
            is_master = true;
            pending_bandwidth = attribute(line, "BANDWIDTH").and_then(|v| v.parse::<u64>().ok());
            continue;
        }
        if line.starts_with("#EXTINF:") {
            let duration_secs = line
                .trim_start_matches("#EXTINF:")
                .split(',')
                .next()
                .and_then(|v| v.trim().parse::<f64>().ok())
                .unwrap_or(0.0);
            pending_duration_ms = Some((duration_secs * 1000.0).round() as u64);
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        if is_master {
            let bandwidth = pending_bandwidth.take().unwrap_or(0);
            let resolved = resolve_url(url, line);
            if best_variant
                .as_ref()
                .map(|(best, _)| bandwidth > *best)
                .unwrap_or(true)
            {
                best_variant = Some((bandwidth, resolved));
            }
            continue;
        }
        let duration_ms = pending_duration_ms.take().unwrap_or(0);
        total_ms += duration_ms;
        segments.push(HlsSegment {
            uri: resolve_url(url, line),
            map_uri: current_map.clone(),
            duration_ms,
        });
    }

    if is_master {
        if depth >= 2 {
            return Err("HLS master playlist nested too deeply".into());
        }
        let (_, variant_url) =
            best_variant.ok_or_else(|| "HLS master playlist has no variants".to_string())?;
        return load_hls_playlist(&variant_url, depth + 1);
    }
    Ok(HlsPlaylist {
        segments,
        total_ms,
    })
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

enum HlsItem {
    Bytes(Vec<u8>),
    Http {
        url: String,
        reader: Option<Box<dyn Read + Send>>,
    },
}

struct HlsState {
    items: Vec<HlsItem>,
    index: usize,
    pos_in_item: usize,
    current: Vec<u8>,
}

/// Reads a run of HLS segments as one continuous byte stream (init map, then segments).
pub struct HlsSource {
    state: Mutex<HlsState>,
}

impl HlsSource {
    fn new(segments: &[HlsSegment]) -> Result<Self, String> {
        let mut items = Vec::new();
        let mut last_map: Option<String> = None;
        for segment in segments {
            if let Some(map) = segment.map_uri.as_deref() {
                if last_map.as_deref() != Some(map) {
                    let bytes = fetch_bytes(map)?;
                    items.push(HlsItem::Bytes(bytes));
                    last_map = Some(map.to_string());
                }
            }
            items.push(HlsItem::Http {
                url: segment.uri.clone(),
                reader: None,
            });
        }
        Ok(Self {
            state: Mutex::new(HlsState {
                items,
                index: 0,
                pos_in_item: 0,
                current: Vec::new(),
            }),
        })
    }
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
        loop {
            if state.pos_in_item < state.current.len() {
                let available = &state.current[state.pos_in_item..];
                let count = available.len().min(buf.len());
                buf[..count].copy_from_slice(&available[..count]);
                state.pos_in_item += count;
                return Ok(count);
            }
            if state.index >= state.items.len() {
                return Ok(0);
            }
            let item_index = state.index;
            match &mut state.items[item_index] {
                HlsItem::Bytes(bytes) => {
                    state.current = bytes.clone();
                    state.pos_in_item = 0;
                    state.index += 1;
                }
                HlsItem::Http { url, reader } => {
                    if reader.is_none() {
                        let response =
                            http_get(url, None).map_err(|e| io::Error::new(io::ErrorKind::Other, e))?;
                        let status = response.status().as_u16();
                        if !(200..300).contains(&status) {
                            return Err(io::Error::new(
                                io::ErrorKind::Other,
                                format!("HTTP {status} segment"),
                            ));
                        }
                        *reader = Some(Box::new(response.into_body().into_reader()));
                    }
                    let n = reader.as_mut().unwrap().read(buf)?;
                    if n == 0 {
                        *reader = None;
                        state.index += 1;
                        state.current.clear();
                        state.pos_in_item = 0;
                        continue;
                    }
                    return Ok(n);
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
// DASH (best effort: the stream proxy rewrites BaseURL/SegmentURL to proxied segment URLs)
// ---------------------------------------------------------------------------------------------

fn open_dash(url: &str, _start_ms: u64) -> Result<OpenedSource, String> {
    let manifest = fetch_text(url)?;
    let base = xml_tag_text(&manifest, "BaseURL")
        .map(|text| resolve_url(url, &decode_xml_entities(&text)))
        .ok_or_else(|| "DASH manifest without a BaseURL is not supported".to_string())?;
    let source = HttpMediaSource::open(&base, 0)?;
    Ok(OpenedSource {
        source: Box::new(source),
        skip_ms: 0,
        duration_ms: None,
        start_handled: false,
    })
}

fn xml_tag_text(xml: &str, tag: &str) -> Option<String> {
    let open = format!("<{tag}>");
    let close = format!("</{tag}>");
    let start = xml.find(&open)? + open.len();
    let end = xml[start..].find(&close)? + start;
    Some(xml[start..end].trim().to_string())
}

fn decode_xml_entities(text: &str) -> String {
    text.replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn segment(duration_ms: u64) -> HlsSegment {
        HlsSegment {
            uri: "https://example.com/seg.ts".to_string(),
            map_uri: None,
            duration_ms,
        }
    }

    #[test]
    fn hls_segment_selection_handles_past_end() {
        let segments = vec![segment(1000), segment(2000)];
        assert_eq!(hls_segment_at(&segments, 1500), (1, 1000));
        assert_eq!(hls_segment_at(&segments, 3000), (1, 1000));
        assert_eq!(hls_segment_at(&segments, 4500), (1, 1000));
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
}
