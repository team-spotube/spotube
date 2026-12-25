//! DASH (`.mpd`) manifests for the desktop audio engine: on-demand audio described by
//! SegmentTemplate (numbered or timeline), SegmentList, SegmentBase (`sidx`) or a plain BaseURL.
//! Live, encrypted and multi-period presentations are refused with a clear error.

use roxmltree::{Document, Node};

use super::engine::CancelToken;
use super::source::{
    ByteRange, HlsResource, HlsSegment, HttpMediaSource, MAX_HLS_SEGMENTS, OpenedSource,
    fetch_resource_bytes, open_segments, resolve_url,
};

/// A segment index is a few KB; refuse to buffer more than this for one.
const MAX_INDEX_BYTES: u64 = 4 * 1024 * 1024;

/// How to read one Representation.
#[derive(Debug)]
enum DashMedia {
    Segments { segments: Vec<HlsSegment>, total_ms: u64 },
    /// One file with its own index (SegmentBase). [index] is where the manifest says that index is.
    Indexed { url: String, init: Option<ByteRange>, index: Option<ByteRange> },
    File { url: String },
}

pub(super) fn open_dash(
    manifest: &str,
    manifest_url: &str,
    start_ms: u64,
    cancel: &CancelToken,
) -> Result<OpenedSource, String> {
    let doc = Document::parse(manifest).map_err(|e| format!("Invalid DASH manifest: {e}"))?;
    let candidates = dash_candidates(doc.root_element(), manifest_url)?;
    // A representation that can't be opened (dead URL, addressing we can't read) must not hide the
    // others: go down the list and report the first problem if none works.
    let mut first_error = None;
    for candidate in candidates {
        if cancel.is_cancelled() {
            return Err("cancelled".into());
        }
        match candidate.and_then(|media| open_media(media, start_ms)) {
            Ok(opened) => return Ok(opened),
            Err(e) => {
                first_error.get_or_insert(e);
            }
        }
    }
    Err(first_error.unwrap_or_else(|| "DASH manifest has no playable audio representation".into()))
}

fn open_media(media: DashMedia, start_ms: u64) -> Result<OpenedSource, String> {
    let url = match media {
        DashMedia::Segments { segments, total_ms } => {
            return Ok(open_segments(&segments, total_ms, start_ms));
        }
        DashMedia::Indexed { url, init, index } => {
            // With the index at hand a seek is one request; the demuxer alone would walk every
            // fragment before the target. WebM (Cues) and unusual indexes are left to the demuxer.
            if let Some((segments, total_ms)) = index.and_then(|i| indexed_segments(&url, init, i)) {
                return Ok(open_segments(&segments, total_ms, start_ms));
            }
            url
        }
        DashMedia::File { url } => url,
    };
    Ok(OpenedSource {
        source: Box::new(HttpMediaSource::open(&url, 0)?),
        skip_ms: 0,
        duration_ms: None,
        start_handled: false,
    })
}

/// The playable audio representations, best first.
fn dash_candidates(
    root: Node<'_, '_>,
    manifest_url: &str,
) -> Result<Vec<Result<DashMedia, String>>, String> {
    if root.tag_name().name() != "MPD" {
        return Err("DASH manifest root is not MPD".into());
    }
    let mpd_duration_ms = root
        .attribute("mediaPresentationDuration")
        .and_then(parse_iso8601_duration_ms);
    if root.attribute("type") == Some("dynamic") && mpd_duration_ms.is_none() {
        return Err("Live DASH streams are not supported".into());
    }

    let mut skipped: Option<String> = None;
    let mut audio_periods = 0;
    let mut ranked: Vec<((bool, bool, std::cmp::Reverse<u64>), Node<'_, '_>)> = Vec::new();
    for period in children(root, "Period") {
        let before = ranked.len();
        for set in children(period, "AdaptationSet") {
            for rep in children(set, "Representation") {
                match classify(rep) {
                    Media::Audio { muxed } => {
                        let bandwidth = rep
                            .attribute("bandwidth")
                            .and_then(|v| v.parse::<u64>().ok())
                            .unwrap_or(0);
                        ranked.push(((muxed, is_secondary(set), std::cmp::Reverse(bandwidth)), rep));
                    }
                    Media::Unplayable(why) => {
                        skipped.get_or_insert(why);
                    }
                    Media::Other => {}
                }
            }
        }
        if ranked.len() > before {
            audio_periods += 1;
        }
    }
    if audio_periods > 1 {
        // Playing one of them would silently cut the track short.
        return Err("DASH manifests with several periods are not supported".into());
    }
    if !ranked.is_empty() {
        ranked.sort_by_key(|(rank, _)| *rank);
        return Ok(ranked
            .into_iter()
            .map(|(_, rep)| dash_media(rep, manifest_url, mpd_duration_ms))
            .collect());
    }
    if let Some(why) = skipped {
        return Err(why);
    }
    // A few minimal manifests have a BaseURL and no Representation element.
    let has_representation = root.descendants().any(|n| n.tag_name().name() == "Representation");
    match root.descendants().find(|n| n.tag_name().name() == "BaseURL") {
        Some(node) if !has_representation => {
            let (url, _) = dash_node_base(node.parent().unwrap_or(root), manifest_url)?;
            Ok(vec![Ok(DashMedia::File { url })])
        }
        _ => Err("DASH manifest has no audio representation".into()),
    }
}

enum Media {
    /// [muxed] files carry video too: playable, but only worth it when there is nothing else.
    Audio { muxed: bool },
    /// Audio this engine can't decode or decrypt.
    Unplayable(String),
    /// Video, subtitles, thumbnails.
    Other,
}

fn classify(rep: Node<'_, '_>) -> Media {
    let mime = attr_on_chain(rep, "mimeType").unwrap_or("").to_ascii_lowercase();
    let content_type = attr_on_chain(rep, "contentType").unwrap_or("").to_ascii_lowercase();
    let codecs = attr_on_chain(rep, "codecs").unwrap_or("").to_ascii_lowercase();
    let kinds: Vec<CodecKind> = codecs
        .split(',')
        .map(str::trim)
        .filter(|c| !c.is_empty())
        .map(codec_kind)
        .collect();
    let declared_audio = mime.starts_with("audio/") || content_type == "audio";
    let declared_other = !declared_audio && !(mime.is_empty() && content_type.is_empty());

    let has_audio = kinds.contains(&CodecKind::Audio);
    if !has_audio {
        if declared_audio && !kinds.is_empty() {
            return Media::Unplayable(format!("Unsupported DASH audio codec: {codecs}"));
        }
        if kinds.contains(&CodecKind::UnsupportedAudio) {
            return Media::Unplayable(format!("Unsupported DASH audio codec: {codecs}"));
        }
        if !kinds.is_empty() || declared_other {
            return Media::Other;
        }
    }
    if rep.ancestors().any(|n| children(n, "ContentProtection").next().is_some()) {
        return Media::Unplayable("Encrypted DASH streams are not supported".into());
    }
    Media::Audio { muxed: kinds.contains(&CodecKind::Other) || (declared_other && mime.starts_with("video/")) }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum CodecKind {
    Audio,
    UnsupportedAudio,
    Other,
}

/// Sorts an RFC 6381 codec string (lowercase) by what the engine's decoders can do with it.
fn codec_kind(codec: &str) -> CodecKind {
    match codec {
        // AAC-LC, HE-AAC, HE-AAC v2 and the MPEG-2/MP3 object types. Not xHE-AAC (40.42).
        "mp4a" | "mp4a.40" | "mp4a.40.2" | "mp4a.40.02" | "mp4a.40.5" | "mp4a.40.05"
        | "mp4a.40.29" | "mp4a.40.34" | "mp4a.67" | "mp4a.69" | "mp4a.6b" | "aac" | "mp3"
        | "opus" | "vorbis" | "flac" | "alac" => CodecKind::Audio,
        _ if ["mp4a", "ac-3", "ec-3", "ac-4", "dts", "mha", "mhm", "iamf"]
            .iter()
            .any(|p| codec.starts_with(p)) =>
        {
            CodecKind::UnsupportedAudio
        }
        _ => CodecKind::Other,
    }
}

/// Dubs, commentary and the like: declared with a Role other than "main".
fn is_secondary(set: Node<'_, '_>) -> bool {
    let mut roles = children(set, "Role").filter_map(|r| r.attribute("value")).peekable();
    roles.peek().is_some() && !roles.any(|r| r.eq_ignore_ascii_case("main"))
}

fn dash_media(
    rep: Node<'_, '_>,
    manifest_url: &str,
    mpd_duration_ms: Option<u64>,
) -> Result<DashMedia, String> {
    let (base, saw_base) = dash_node_base(rep, manifest_url)?;
    let period_ms = rep
        .ancestors()
        .find(|n| n.tag_name().name() == "Period")
        .and_then(|p| p.attribute("duration"))
        .and_then(parse_iso8601_duration_ms)
        .or(mpd_duration_ms);

    // The closest level that describes segments decides how; outer levels of the same kind only
    // supply what it leaves out.
    let kind = rep.ancestors().find_map(|level| {
        ["SegmentTemplate", "SegmentList", "SegmentBase"]
            .into_iter()
            .find(|tag| children(level, tag).next().is_some())
    });
    match kind {
        Some("SegmentTemplate") => {
            template_segments(rep, &SegmentInfo::new(rep, "SegmentTemplate"), &base, period_ms)
        }
        Some("SegmentList") => list_segments(&SegmentInfo::new(rep, "SegmentList"), &base, period_ms),
        Some(_) if saw_base => {
            let info = SegmentInfo::new(rep, "SegmentBase");
            Ok(DashMedia::Indexed {
                url: base,
                init: info
                    .child("Initialization")
                    .and_then(|n| n.attribute("range"))
                    .map(parse_range)
                    .transpose()?,
                index: info.attr("indexRange").map(parse_range).transpose()?,
            })
        }
        None if saw_base => Ok(DashMedia::File { url: base }),
        _ => Err("DASH representation has no BaseURL or segments".into()),
    }
}

/// One kind of segment element as declared on the Representation, AdaptationSet and Period, closest
/// first. Attributes and children are inherited from the outer levels.
struct SegmentInfo<'a, 'input> {
    levels: Vec<Node<'a, 'input>>,
}

impl<'a, 'input> SegmentInfo<'a, 'input> {
    fn new(rep: Node<'a, 'input>, tag: &'static str) -> Self {
        Self { levels: rep.ancestors().filter_map(|n| children(n, tag).next()).collect() }
    }

    fn attr(&self, name: &str) -> Option<&'a str> {
        self.levels.iter().find_map(|n| n.attribute(name))
    }

    fn number(&self, name: &str) -> Result<Option<u64>, String> {
        self.attr(name)
            .map(|v| v.trim().parse::<u64>().map_err(|_| format!("Invalid DASH {name}={v}")))
            .transpose()
    }

    fn child(&self, tag: &'static str) -> Option<Node<'a, 'input>> {
        self.levels.iter().find_map(|n| children(*n, tag).next())
    }

    fn timescale(&self) -> Result<u64, String> {
        Ok(self.number("timescale")?.filter(|v| *v > 0).unwrap_or(1))
    }

    /// `<Initialization sourceURL range>`; without a sourceURL it is a range of the BaseURL file.
    fn initialization(&self, base: &str) -> Result<Option<HlsResource>, String> {
        let Some(node) = self.child("Initialization") else {
            return Ok(None);
        };
        let range = node.attribute("range").map(parse_range).transpose()?;
        match node.attribute("sourceURL").map(str::trim).filter(|u| !u.is_empty()) {
            Some(url) => Ok(Some(HlsResource { uri: resolve_url(base, url), range })),
            None if range.is_some() => Ok(Some(HlsResource { uri: base.to_string(), range })),
            None => Ok(None),
        }
    }

    /// The SegmentTimeline as (start, duration) ticks, if there is one.
    fn timeline(&self, period_ms: Option<u64>) -> Result<Option<Vec<(u64, u64)>>, String> {
        let Some(node) = self.child("SegmentTimeline") else {
            return Ok(None);
        };
        let timescale = self.timescale()?;
        let offset = self.number("presentationTimeOffset")?.unwrap_or(0);
        let period_end = period_ms.map(|ms| offset.saturating_add(ms_to_ticks(ms, timescale)));
        parse_dash_timeline(node, period_end).map(Some)
    }
}

fn template_segments(
    rep: Node<'_, '_>,
    info: &SegmentInfo<'_, '_>,
    base: &str,
    period_ms: Option<u64>,
) -> Result<DashMedia, String> {
    let media = info
        .attr("media")
        .filter(|m| !m.trim().is_empty())
        .ok_or("DASH SegmentTemplate has no media attribute")?;
    let rep_id = rep.attribute("id").unwrap_or("");
    let bandwidth = rep.attribute("bandwidth").and_then(|v| v.parse().ok()).unwrap_or(0);
    let timescale = info.timescale()?;
    let start_number = info.number("startNumber")?.unwrap_or(1);

    let timings = match info.timeline(period_ms)? {
        Some(timings) => timings,
        None => {
            let duration = info
                .number("duration")?
                .filter(|v| *v > 0)
                .ok_or("DASH SegmentTemplate has neither a duration nor a timeline")?;
            let count = match (info.number("endNumber")?, period_ms) {
                (Some(end), _) => end.saturating_sub(start_number).saturating_add(1),
                (None, Some(ms)) => (ms as u128 * timescale as u128)
                    .div_ceil(duration as u128 * 1000)
                    .clamp(1, u64::MAX as u128) as u64,
                (None, None) => return Err("DASH manifest doesn't say how long the track is".into()),
            };
            if count > MAX_HLS_SEGMENTS as u64 {
                return Err("DASH manifest has too many segments".into());
            }
            (0..count).map(|i| (i.saturating_mul(duration), duration)).collect()
        }
    };

    let init = match info.attr("initialization") {
        Some(template) => Some(HlsResource {
            uri: resolve_url(base, &expand_dash_template(template, rep_id, bandwidth, 0, 0)?),
            range: None,
        }),
        None => info.initialization(base)?,
    };
    let resources = timings
        .iter()
        .enumerate()
        .map(|(index, (time, _))| {
            let number = start_number.saturating_add(index as u64);
            Ok(HlsResource {
                uri: resolve_url(base, &expand_dash_template(media, rep_id, bandwidth, number, *time)?),
                range: None,
            })
        })
        .collect::<Result<Vec<_>, String>>()?;
    let durations: Vec<u64> = timings.iter().map(|(_, d)| *d).collect();
    build_segments(resources, &durations, timescale, init, period_ms)
}

fn list_segments(
    info: &SegmentInfo<'_, '_>,
    base: &str,
    period_ms: Option<u64>,
) -> Result<DashMedia, String> {
    let owner = info
        .levels
        .iter()
        .find(|n| children(**n, "SegmentURL").next().is_some())
        .ok_or("DASH SegmentList has no SegmentURL entries")?;
    let resources = children(*owner, "SegmentURL")
        .map(|node| {
            let range = node.attribute("mediaRange").map(parse_range).transpose()?;
            match node.attribute("media").map(str::trim).filter(|u| !u.is_empty()) {
                Some(url) => Ok(HlsResource { uri: resolve_url(base, url), range }),
                None if range.is_some() => Ok(HlsResource { uri: base.to_string(), range }),
                None => Err("DASH SegmentURL has neither media nor mediaRange".to_string()),
            }
        })
        .collect::<Result<Vec<_>, String>>()?;
    if resources.len() > MAX_HLS_SEGMENTS {
        return Err("DASH manifest has too many segments".into());
    }
    let mut timescale = info.timescale()?;
    let count = resources.len();
    let durations = match info.timeline(period_ms)? {
        Some(timings) => timings.iter().map(|(_, d)| *d).collect(),
        None => {
            let duration = match (info.number("duration")?.filter(|v| *v > 0), period_ms) {
                (Some(duration), _) => duration,
                (None, Some(ms)) => {
                    // Split evenly in ticks of 1/count ms: whole ticks of the declared timescale
                    // (1 s by default) would round short segments down to nothing.
                    timescale = 1000 * count as u64;
                    ms
                }
                (None, None) => return Err("DASH manifest doesn't say how long the track is".into()),
            };
            vec![duration; count]
        }
    };
    build_segments(resources, &durations, timescale, info.initialization(base)?, period_ms)
}

/// Pairs [resources] with their durations. Milliseconds are derived from the running total of
/// ticks: rounding each segment on its own would shift seeks in long tracks.
fn build_segments(
    resources: Vec<HlsResource>,
    ticks: &[u64],
    timescale: u64,
    init: Option<HlsResource>,
    period_ms: Option<u64>,
) -> Result<DashMedia, String> {
    if resources.is_empty() {
        return Err("DASH representation has no segments".into());
    }
    let mut elapsed_ticks = 0u128;
    let mut elapsed_ms = 0u64;
    let mut segments = Vec::with_capacity(resources.len());
    for (index, resource) in resources.into_iter().enumerate() {
        elapsed_ticks += ticks.get(index).copied().unwrap_or(0) as u128;
        let end_ms = u64::try_from(elapsed_ticks * 1000 / timescale as u128)
            .map_err(|_| "DASH duration overflow".to_string())?;
        segments.push(HlsSegment {
            uri: resource.uri,
            range: resource.range,
            map: init.clone(),
            duration_ms: end_ms - elapsed_ms,
        });
        elapsed_ms = end_ms;
    }
    // The last segment is usually shorter than its nominal duration.
    let total_ms = period_ms.filter(|ms| *ms > 0).map_or(elapsed_ms, |ms| ms.min(elapsed_ms));
    Ok(DashMedia::Segments { segments, total_ms })
}

/// Turns the `sidx` box at [index] into byte-range segments of [url]. None when it isn't a plain
/// one-level MP4 index.
fn indexed_segments(
    url: &str,
    init: Option<ByteRange>,
    index: ByteRange,
) -> Option<(Vec<HlsSegment>, u64)> {
    if index.length > MAX_INDEX_BYTES {
        return None;
    }
    let bytes =
        fetch_resource_bytes(&HlsResource { uri: url.to_string(), range: Some(index) }).ok()?;
    let (timescale, entries) = parse_sidx(&bytes, index.offset)?;
    // Everything before the index (ftyp, moov) unless the manifest is more precise.
    let init = init.or((index.offset > 0).then_some(ByteRange { offset: 0, length: index.offset }))?;
    let (ranges, ticks): (Vec<ByteRange>, Vec<u64>) = entries.into_iter().unzip();
    let resources = ranges
        .into_iter()
        .map(|range| HlsResource { uri: url.to_string(), range: Some(range) })
        .collect();
    let init = Some(HlsResource { uri: url.to_string(), range: Some(init) });
    match build_segments(resources, &ticks, timescale, init, None).ok()? {
        DashMedia::Segments { segments, total_ms } => Some((segments, total_ms)),
        _ => None,
    }
}

/// Parses a `sidx` box found at [box_offset] into its timescale and (byte range, ticks) entries.
fn parse_sidx(data: &[u8], box_offset: u64) -> Option<(u64, Vec<(ByteRange, u64)>)> {
    let u16_at = |at: usize| Some(u16::from_be_bytes(data.get(at..at + 2)?.try_into().ok()?));
    let u32_at = |at: usize| Some(u32::from_be_bytes(data.get(at..at + 4)?.try_into().ok()?) as u64);
    let u64_at = |at: usize| Some(u64::from_be_bytes(data.get(at..at + 8)?.try_into().ok()?));

    let box_size = u32_at(0)?;
    if data.get(4..8)? != b"sidx" || box_size < 32 {
        return None;
    }
    let version = *data.get(8)?;
    let timescale = u32_at(16)?;
    let (first_offset, mut at) =
        if version == 0 { (u32_at(24)?, 28) } else { (u64_at(28)?, 36) };
    let count = u16_at(at + 2)?;
    at += 4;
    let mut offset = box_offset.checked_add(box_size)?.checked_add(first_offset)?;
    let mut entries = Vec::with_capacity(count as usize);
    for _ in 0..count {
        let reference = u32_at(at)?;
        let length = reference & 0x7fff_ffff;
        // The top bit marks a reference to another index instead of media.
        if reference != length || length == 0 {
            return None;
        }
        entries.push((ByteRange { offset, length }, u32_at(at + 4)?));
        offset = offset.checked_add(length)?;
        at += 12;
    }
    (timescale > 0 && !entries.is_empty()).then_some((timescale, entries))
}

fn ms_to_ticks(ms: u64, timescale: u64) -> u64 {
    u64::try_from(ms as u128 * timescale as u128 / 1000).unwrap_or(u64::MAX)
}

fn children<'a, 'input>(
    node: Node<'a, 'input>,
    tag: &'static str,
) -> impl Iterator<Item = Node<'a, 'input>> {
    node.children().filter(move |c| c.is_element() && c.tag_name().name() == tag)
}

fn attr_on_chain<'a>(node: Node<'a, '_>, name: &str) -> Option<&'a str> {
    node.ancestors().find_map(|n| n.attribute(name))
}

/// The URL that [node]'s relative URLs resolve against, and whether any BaseURL took part in it.
fn dash_node_base(node: Node<'_, '_>, manifest_url: &str) -> Result<(String, bool), String> {
    let mut chain: Vec<Node<'_, '_>> = node.ancestors().collect();
    chain.reverse();
    let mut base = manifest_url.to_string();
    let mut saw = false;
    for level in chain {
        if let Some(entry) = children(level, "BaseURL").next() {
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

/// Parses an inclusive `first-last` byte range.
fn parse_range(value: &str) -> Result<ByteRange, String> {
    let invalid = || format!("Invalid DASH byte range: {value}");
    let (first, last) = value.trim().split_once('-').ok_or_else(invalid)?;
    let first = first.trim().parse::<u64>().map_err(|_| invalid())?;
    let last = last.trim().parse::<u64>().map_err(|_| invalid())?;
    let length = last.checked_sub(first).and_then(|v| v.checked_add(1)).ok_or_else(invalid)?;
    Ok(ByteRange { offset: first, length })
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
                // Years/months have no fixed length, but packagers write `P0Y0M0DT3M30S`.
                ('Y' | 'M', false) if value == 0.0 => {}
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
    let unsupported = || format!("Unsupported DASH number format %{spec}");
    let width = spec.trim().strip_suffix('d').ok_or_else(unsupported)?;
    let width = width.strip_prefix('0').unwrap_or(width);
    if width.is_empty() {
        return Ok(value.to_string());
    }
    // Bounded: the width comes from an untrusted manifest and allocates that many characters.
    let width = width.parse::<usize>().ok().filter(|w| *w <= 64).ok_or_else(unsupported)?;
    Ok(format!("{value:0width$}"))
}

/// Expands a SegmentTimeline. A negative repeat count runs up to the next entry's start or, for
/// the last one, to [period_end].
fn parse_dash_timeline(
    node: Node<'_, '_>,
    period_end: Option<u64>,
) -> Result<Vec<(u64, u64)>, String> {
    let parse = |s: Node<'_, '_>, name: &str| {
        s.attribute(name)
            .map(|v| v.parse::<u64>().map_err(|_| format!("Invalid DASH timeline {name}={v}")))
            .transpose()
    };
    let entries: Vec<Node<'_, '_>> = children(node, "S").collect();
    let mut out = Vec::new();
    let mut time = 0u64;
    for (index, s) in entries.iter().enumerate() {
        time = parse(*s, "t")?.unwrap_or(time);
        let d = parse(*s, "d")?
            .filter(|v| *v > 0)
            .ok_or("Invalid DASH timeline d attribute")?;
        let repeat = match s.attribute("r") {
            Some(v) => v.parse::<i64>().map_err(|_| format!("Invalid DASH timeline r={v}"))?,
            None => 0,
        };
        let count = if repeat >= 0 {
            (repeat as u64).saturating_add(1)
        } else {
            let end = match entries.get(index + 1) {
                Some(next) => parse(*next, "t")?,
                None => period_end,
            }
            .ok_or("DASH timeline repeats without an end")?;
            end.saturating_sub(time).div_ceil(d).max(1)
        };
        if count > (MAX_HLS_SEGMENTS - out.len()) as u64 {
            return Err("DASH manifest has too many segments".into());
        }
        for _ in 0..count {
            out.push((time, d));
            time = time.checked_add(d).ok_or("DASH timeline overflow")?;
        }
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    const URL: &str = "http://host/dir/a.mpd";

    fn mpd(attrs: &str, body: &str) -> String {
        format!(r#"<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" {attrs}>{body}</MPD>"#)
    }

    /// Wraps [body] in one period with one AAC adaptation set.
    fn aac(body: &str) -> String {
        mpd(
            r#"mediaPresentationDuration="PT10S""#,
            &format!(r#"<Period><AdaptationSet mimeType="audio/mp4" codecs="mp4a.40.2">{body}</AdaptationSet></Period>"#),
        )
    }

    fn candidates(manifest: &str) -> Result<Vec<Result<DashMedia, String>>, String> {
        let doc = Document::parse(manifest).unwrap();
        dash_candidates(doc.root_element(), URL)
    }

    fn best(manifest: &str) -> DashMedia {
        candidates(manifest).unwrap().remove(0).unwrap()
    }

    fn segments(manifest: &str) -> (Vec<HlsSegment>, u64) {
        match best(manifest) {
            DashMedia::Segments { segments, total_ms } => (segments, total_ms),
            other => panic!("expected segments, got {other:?}"),
        }
    }

    fn uris(segments: &[HlsSegment]) -> Vec<&str> {
        segments.iter().map(|s| s.uri.as_str()).collect()
    }

    #[test]
    fn segment_info_is_inherited_from_outer_levels() {
        let (segs, total) = segments(&aac(
            r#"<SegmentTemplate timescale="1000" initialization="$RepresentationID$/i" media="$RepresentationID$/$Time$"/>
               <Representation id="r" bandwidth="1"><SegmentTemplate>
                 <SegmentTimeline><S t="0" d="4000" r="1"/><S d="1500"/></SegmentTimeline>
               </SegmentTemplate></Representation>"#,
        ));
        assert_eq!(
            uris(&segs),
            ["http://host/dir/r/0", "http://host/dir/r/4000", "http://host/dir/r/8000"]
        );
        assert_eq!(segs[0].map.as_ref().unwrap().uri, "http://host/dir/r/i");
        assert_eq!(total, 9500);
    }

    #[test]
    fn open_ended_timeline_runs_to_the_next_entry_and_the_period_end() {
        let (segs, total) = segments(&aac(
            r#"<Representation id="r"><SegmentTemplate timescale="10" presentationTimeOffset="100" media="$Time$">
                 <SegmentTimeline><S t="100" d="20" r="-1"/><S t="160" d="15" r="-1"/></SegmentTimeline>
               </SegmentTemplate></Representation>"#,
        ));
        assert_eq!(
            uris(&segs).iter().map(|u| u.rsplit('/').next().unwrap()).collect::<Vec<_>>(),
            ["100", "120", "140", "160", "175", "190"]
        );
        assert_eq!(total, 10_000);
    }

    #[test]
    fn numbered_template_covers_the_whole_duration() {
        let (segs, total) = segments(&aac(
            r#"<Representation id="r"><SegmentTemplate duration="4" startNumber="0" media="s$Number%03d$"/></Representation>"#,
        ));
        assert_eq!(
            uris(&segs),
            ["http://host/dir/s000", "http://host/dir/s001", "http://host/dir/s002"]
        );
        // Not the 12 s the three nominal durations add up to.
        assert_eq!(total, 10_000);
    }

    #[test]
    fn segment_durations_do_not_drift() {
        let (segs, _) = segments(&mpd(
            r#"mediaPresentationDuration="PT1H""#,
            r#"<Period><AdaptationSet mimeType="audio/mp4"><Representation id="r">
                 <SegmentTemplate timescale="44100" media="$Number$"><SegmentTimeline><S d="88064" r="999"/></SegmentTimeline></SegmentTemplate>
               </Representation></AdaptationSet></Period>"#,
        ));
        assert_eq!(segs.iter().map(|s| s.duration_ms).sum::<u64>(), 88_064 * 1000 * 1000 / 44_100);
    }

    #[test]
    fn segment_list_reads_byte_ranges_of_the_base_url() {
        let (segs, _) = segments(&aac(
            r#"<Representation id="r"><BaseURL>a.mp4</BaseURL><SegmentList duration="5">
                 <Initialization range="0-99"/><SegmentURL mediaRange="100-199"/><SegmentURL mediaRange="200-249"/>
               </SegmentList></Representation>"#,
        ));
        assert_eq!(segs[1].uri, "http://host/dir/a.mp4");
        assert_eq!(segs[1].range, Some(ByteRange { offset: 200, length: 50 }));
        assert_eq!(
            segs[0].map.as_ref().unwrap().range,
            Some(ByteRange { offset: 0, length: 100 })
        );
    }

    #[test]
    fn segment_list_without_durations_splits_the_period_evenly() {
        let urls = r#"<SegmentURL media="s"/>"#.repeat(30);
        let (segs, total) = segments(&aac(&format!(
            r#"<Representation id="r"><SegmentList>{urls}</SegmentList></Representation>"#
        )));
        assert_eq!(total, 10_000);
        assert_eq!(segs.iter().map(|s| s.duration_ms).sum::<u64>(), 10_000);
        assert!(segs.iter().all(|s| (333..=334).contains(&s.duration_ms)));
    }

    #[test]
    fn segment_base_is_an_indexed_file() {
        let media = best(&aac(
            r#"<Representation id="r"><BaseURL>http://cdn/a.mp4?x=1&amp;y=2</BaseURL>
                 <SegmentBase indexRange="700-799"><Initialization range="0-699"/></SegmentBase></Representation>"#,
        ));
        match media {
            DashMedia::Indexed { url, init, index } => {
                assert_eq!(url, "http://cdn/a.mp4?x=1&y=2");
                assert_eq!(init, Some(ByteRange { offset: 0, length: 700 }));
                assert_eq!(index, Some(ByteRange { offset: 700, length: 100 }));
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn picks_the_best_audio_it_can_decode() {
        let rep = |set: &str, id: &str, bandwidth: u32| {
            format!(r#"<AdaptationSet {set}><Representation id="{id}" bandwidth="{bandwidth}"><BaseURL>{id}</BaseURL></Representation></AdaptationSet>"#)
        };
        let sets = [
            rep(r#"mimeType="video/webm" codecs="vp09.00.10.08""#, "vp9", 9_000_000),
            rep(r#"mimeType="video/mp4" codecs="avc1.4d401e,mp4a.40.2""#, "muxed", 8_000_000),
            rep(r#"mimeType="application/mp4" codecs="stpp""#, "subs", 7_000_000),
            rep(r#"mimeType="audio/mp4" codecs="ec-3""#, "dolby", 768_000),
            rep(r#"mimeType="audio/mp4" codecs="mp4a.40.2""#, "aac", 128_000),
            rep(r#"mimeType="audio/webm" codecs="opus""#, "opus", 160_000),
        ]
        .concat();
        let order: Vec<String> = candidates(&mpd("", &format!("<Period>{sets}</Period>")))
            .unwrap()
            .into_iter()
            .map(|c| match c.unwrap() {
                DashMedia::File { url } => url.rsplit('/').next().unwrap().to_string(),
                other => panic!("unexpected {other:?}"),
            })
            .collect();
        assert_eq!(order, ["opus", "aac", "muxed"]);
    }

    #[test]
    fn prefers_the_main_role_over_dubs() {
        let set = |role: &str, bandwidth: u32| {
            format!(r#"<AdaptationSet mimeType="audio/mp4"><Role schemeIdUri="urn:mpeg:dash:role:2011" value="{role}"/>
                <Representation id="{role}" bandwidth="{bandwidth}"><BaseURL>{role}</BaseURL></Representation></AdaptationSet>"#)
        };
        let manifest = mpd("", &format!("<Period>{}{}</Period>", set("dub", 200), set("main", 100)));
        assert!(matches!(best(&manifest), DashMedia::File { url } if url.ends_with("/main")));
    }

    #[test]
    fn refuses_what_it_cannot_play_with_a_reason() {
        let rep = r#"<Representation id="r"><BaseURL>a</BaseURL></Representation>"#;
        let error = |manifest: &str| candidates(manifest).unwrap_err();
        assert!(error(&aac(&format!("<ContentProtection/>{rep}"))).contains("Encrypted"));
        assert!(error(&aac(r#"<Representation codecs="ec-3"/>"#)).contains("ec-3"));
        assert!(error(r#"<MPD type="dynamic"/>"#).contains("Live"));
        let period = format!(r#"<Period><AdaptationSet mimeType="audio/mp4">{rep}</AdaptationSet></Period>"#);
        assert!(error(&mpd("", &format!("{period}{period}"))).contains("several periods"));
    }

    #[test]
    fn parses_sidx_boxes() {
        let mut sidx = Vec::new();
        sidx.extend_from_slice(&56u32.to_be_bytes());
        sidx.extend_from_slice(b"sidx");
        for value in [0u32, 1, 1000, 0, 4, 2] {
            sidx.extend_from_slice(&value.to_be_bytes());
        }
        for (size, ticks) in [(500u32, 4000u32), (300, 2000)] {
            for value in [size, ticks, 0x9000_0000] {
                sidx.extend_from_slice(&value.to_be_bytes());
            }
        }
        let (timescale, entries) = parse_sidx(&sidx, 1000).unwrap();
        assert_eq!(timescale, 1000);
        assert_eq!(
            entries,
            [
                (ByteRange { offset: 1060, length: 500 }, 4000),
                (ByteRange { offset: 1560, length: 300 }, 2000)
            ]
        );
        assert!(parse_sidx(&sidx[..40], 1000).is_none());
        assert!(parse_sidx(b"\x1a\x45\xdf\xa3 webm, not mp4 at all......", 0).is_none());
    }

    #[test]
    fn parses_iso8601_durations() {
        assert_eq!(parse_iso8601_duration_ms("PT1H2M3.5S"), Some(3_723_500));
        assert_eq!(parse_iso8601_duration_ms("PT30S"), Some(30_000));
        assert_eq!(parse_iso8601_duration_ms("P0Y0M0DT0H3M30.000S"), Some(210_000));
        assert!(parse_iso8601_duration_ms("P1Y").is_none());
    }

    #[test]
    fn expands_dash_templates_and_formats_numbers() {
        assert_eq!(
            expand_dash_template("$RepresentationID$/seg-$Number%05d$-$Time$.m4s", "a1", 128000, 7, 1234)
                .unwrap(),
            "a1/seg-00007-1234.m4s"
        );
        assert_eq!(expand_dash_template("$Bandwidth$/$$x", "a", 9, 1, 1).unwrap(), "9/$x");
        assert!(expand_dash_template("$Number%099999999999d$", "a", 1, 1, 1).is_err());
    }
}
