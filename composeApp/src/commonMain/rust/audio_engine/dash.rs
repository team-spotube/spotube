//! Plays the audio of DASH manifests (parsed in `dash_manifest`) in the desktop audio engine.

use roxmltree::Document;

use super::engine::CancelToken;
use super::source::{HttpMediaSource, OpenedSource, fetch_resource_bytes, open_segments};
use crate::dash_manifest::{
    ByteRange, DashMedia, HlsResource, HlsSegment, build_segments, dash_candidates,
};

/// A segment index is a few KB; refuse to buffer more than this for one.
const MAX_INDEX_BYTES: u64 = 4 * 1024 * 1024;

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

#[cfg(test)]
mod tests {
    use super::*;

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
}
