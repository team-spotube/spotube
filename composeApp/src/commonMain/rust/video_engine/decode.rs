//! Unified pure-Rust video decoder dispatching to `rust_h264`, `rust_h265`, `rusty_vp9`, and `rav1d-safe`.

use rav1d_safe::{Decoder as Av1Decoder, PixelLayout, Planes};
use rust_h264::decoder::{
    ChromaFormat as H264Chroma, Frame as H264Frame, OrderedDecoder as H264Decoder,
};
use rust_h265::{Decoder as H265Decoder, Frame as H265Frame, PixelData};
use rusty_vp9::{DecodedFrame as Vp9Frame, Error as Vp9Error, Vp9Decoder};

use super::demux::{CodecConfig, VideoCodec};
use super::yuv::{ChromaSubsampling, yuv8_to_bgra, yuv16_to_bgra, yuv16le_bytes_to_bgra};

/// One decoded video frame in tightly packed BGRA8888 (`width * height * 4` bytes).
pub struct DecodedBgra {
    pub width: u32,
    pub height: u32,
    pub bgra: Vec<u8>,
}

/// Pure-Rust decoder backend for a single video stream.
pub enum VideoDecoder {
    H264 {
        decoder: Box<H264Decoder>,
        avcc_length_size: Option<usize>,
    },
    Hevc {
        decoder: Box<H265Decoder>,
        hvcc_length_size: Option<u8>,
    },
    Vp9 {
        decoder: Box<Vp9Decoder>,
    },
    Av1 {
        decoder: Box<Av1Decoder>,
    },
}

impl VideoDecoder {
    pub fn new(codec: VideoCodec, config: &CodecConfig) -> Result<Self, String> {
        match codec {
            VideoCodec::H264 => {
                let mut decoder = H264Decoder::new();
                let avcc_length_size = match config {
                    CodecConfig::H264Avcc {
                        length_size,
                        param_nals,
                    } => {
                        for raw_nal in param_nals {
                            let mut annex_b = Vec::with_capacity(4 + raw_nal.len());
                            annex_b.extend_from_slice(&[0, 0, 0, 1]);
                            annex_b.extend_from_slice(raw_nal);
                            for nal in rust_h264::nal::parse_annex_b(&annex_b) {
                                let _ = decoder.decode_nal(&nal);
                            }
                        }
                        Some(*length_size)
                    }
                    _ => None,
                };
                Ok(VideoDecoder::H264 {
                    decoder: Box::new(decoder),
                    avcc_length_size,
                })
            }
            VideoCodec::Hevc => {
                let mut decoder = H265Decoder::new().with_display_order();
                let hvcc_length_size = match config {
                    CodecConfig::HevcHvcc {
                        length_size,
                        param_nals,
                    } => {
                        for raw_nal in param_nals {
                            if let Some(nal) = rust_h265::parse_nal(raw_nal) {
                                let _ = decoder.decode_nal(&nal);
                            }
                        }
                        Some(*length_size)
                    }
                    _ => None,
                };
                Ok(VideoDecoder::Hevc {
                    decoder: Box::new(decoder),
                    hvcc_length_size,
                })
            }
            VideoCodec::Vp9 => Ok(VideoDecoder::Vp9 {
                decoder: Box::new(Vp9Decoder::new()),
            }),
            VideoCodec::Av1 => {
                let decoder = Av1Decoder::new().map_err(|e| format!("av1 init: {e}"))?;
                Ok(VideoDecoder::Av1 {
                    decoder: Box::new(decoder),
                })
            }
        }
    }

    /// Feeds one demuxed packet and returns any newly available frames in display order.
    pub fn decode_packet(&mut self, data: &[u8], pts_ms: i64) -> Result<Vec<DecodedBgra>, String> {
        match self {
            VideoDecoder::H264 {
                decoder,
                avcc_length_size,
            } => {
                let nals = match avcc_length_size {
                    Some(len_sz) => rust_h264::nal::parse_avcc(data, *len_sz),
                    None => rust_h264::nal::parse_annex_b(data),
                };
                let mut out = Vec::new();
                for nal in &nals {
                    let frames = decoder
                        .decode_nal(nal)
                        .map_err(|e| format!("h264 decode: {e}"))?;
                    for frame in frames {
                        out.push(h264_frame_to_bgra(&frame));
                    }
                }
                Ok(out)
            }
            VideoDecoder::Hevc {
                decoder,
                hvcc_length_size,
            } => {
                let nals = match hvcc_length_size {
                    Some(len_sz) => rust_h265::parse_hvcc(data, *len_sz),
                    None => rust_h265::parse_annex_b(data),
                };
                let mut out = Vec::new();
                for nal in &nals {
                    if let Some(frame) = decoder
                        .decode_nal(nal)
                        .map_err(|e| format!("hevc decode: {e}"))?
                    {
                        out.push(h265_frame_to_bgra(&frame));
                    }
                    while let Some(frame) = decoder.next_output() {
                        out.push(h265_frame_to_bgra(&frame));
                    }
                }
                Ok(out)
            }
            VideoDecoder::Vp9 { decoder } => {
                decoder
                    .push(data, Some(pts_ms))
                    .map_err(|e| format!("vp9 push: {e:?}"))?;
                let mut out = Vec::new();
                loop {
                    match decoder.next_frame() {
                        Ok(frame) => out.push(vp9_frame_to_bgra(&frame)),
                        Err(Vp9Error::Again) => break,
                        Err(e) => return Err(format!("vp9 decode: {e:?}")),
                    }
                }
                Ok(out)
            }
            VideoDecoder::Av1 { decoder } => {
                let mut out = Vec::new();
                if let Some(frame) = decoder
                    .decode(data)
                    .map_err(|e| format!("av1 decode: {e}"))?
                {
                    out.push(av1_frame_to_bgra(&frame));
                }
                Ok(out)
            }
        }
    }

    /// Drains any buffered frames at end-of-stream.
    pub fn flush(&mut self) -> Result<Vec<DecodedBgra>, String> {
        match self {
            VideoDecoder::H264 { decoder, .. } => {
                Ok(decoder.flush().iter().map(h264_frame_to_bgra).collect())
            }
            VideoDecoder::Hevc { decoder, .. } => {
                let mut out = Vec::new();
                while let Some(frame) = decoder.flush() {
                    out.push(h265_frame_to_bgra(&frame));
                }
                while let Some(frame) = decoder.next_output() {
                    out.push(h265_frame_to_bgra(&frame));
                }
                Ok(out)
            }
            VideoDecoder::Vp9 { decoder } => {
                decoder.flush();
                let mut out = Vec::new();
                while let Ok(frame) = decoder.next_frame() {
                    out.push(vp9_frame_to_bgra(&frame));
                }
                Ok(out)
            }
            VideoDecoder::Av1 { decoder } => {
                let frames = decoder.flush().map_err(|e| format!("av1 flush: {e}"))?;
                Ok(frames.iter().map(av1_frame_to_bgra).collect())
            }
        }
    }
}

fn h264_frame_to_bgra(frame: &H264Frame) -> DecodedBgra {
    let w = frame.width as usize;
    let h = frame.height as usize;
    let cw = frame.chroma_width() as usize;
    let sub = match frame.chroma_format {
        H264Chroma::Yuv420 => ChromaSubsampling::Yuv420,
        H264Chroma::Yuv422 => ChromaSubsampling::Yuv422,
    };
    let bgra = if frame.bit_depth <= 8 {
        yuv8_to_bgra(w, h, &frame.y, w, &frame.u, cw, &frame.v, cw, sub)
    } else {
        yuv16le_bytes_to_bgra(
            w,
            h,
            frame.bit_depth,
            &frame.y,
            w * 2,
            &frame.u,
            cw * 2,
            &frame.v,
            cw * 2,
            sub,
        )
    };
    DecodedBgra {
        width: frame.width,
        height: frame.height,
        bgra,
    }
}

fn h265_frame_to_bgra(frame: &H265Frame) -> DecodedBgra {
    let w = frame.width as usize;
    let h = frame.height as usize;
    let (sub, cw) = match frame.chroma_format_idc {
        0 => (ChromaSubsampling::Monochrome, 0),
        1 => (ChromaSubsampling::Yuv420, w.div_ceil(2)),
        2 => (ChromaSubsampling::Yuv422, w.div_ceil(2)),
        _ => (ChromaSubsampling::Yuv444, w),
    };
    let bgra = match (&frame.y, &frame.u, &frame.v) {
        (PixelData::U8(y), PixelData::U8(u), PixelData::U8(v)) => {
            yuv8_to_bgra(w, h, y, w, u, cw, v, cw, sub)
        }
        (PixelData::U16(y), PixelData::U16(u), PixelData::U16(v)) => {
            yuv16_to_bgra(w, h, frame.bit_depth, y, w, u, cw, v, cw, sub)
        }
        _ => vec![0u8; w * h * 4],
    };
    DecodedBgra {
        width: frame.width,
        height: frame.height,
        bgra,
    }
}

fn vp9_frame_to_bgra(frame: &Vp9Frame) -> DecodedBgra {
    let w = frame.width as usize;
    let h = frame.height as usize;
    let sub = match (frame.subsampling_x, frame.subsampling_y) {
        (1, 1) => ChromaSubsampling::Yuv420,
        (1, 0) => ChromaSubsampling::Yuv422,
        _ => ChromaSubsampling::Yuv444,
    };
    let y = frame.planes.first().map(Vec::as_slice).unwrap_or(&[]);
    let u = frame.planes.get(1).map(Vec::as_slice).unwrap_or(&[]);
    let v = frame.planes.get(2).map(Vec::as_slice).unwrap_or(&[]);
    let ys = frame.strides.first().copied().unwrap_or(w);
    let us = frame.strides.get(1).copied().unwrap_or(0);
    let vs = frame.strides.get(2).copied().unwrap_or(0);
    let bgra = if frame.bit_depth <= 8 {
        yuv8_to_bgra(w, h, y, ys, u, us, v, vs, sub)
    } else {
        yuv16le_bytes_to_bgra(w, h, frame.bit_depth as u8, y, ys, u, us, v, vs, sub)
    };
    DecodedBgra {
        width: frame.width,
        height: frame.height,
        bgra,
    }
}

fn av1_frame_to_bgra(frame: &rav1d_safe::Frame) -> DecodedBgra {
    let w = frame.width() as usize;
    let h = frame.height() as usize;
    let sub = match frame.pixel_layout() {
        PixelLayout::I400 => ChromaSubsampling::Monochrome,
        PixelLayout::I420 => ChromaSubsampling::Yuv420,
        PixelLayout::I422 => ChromaSubsampling::Yuv422,
        PixelLayout::I444 => ChromaSubsampling::Yuv444,
    };
    let bgra = match frame.planes() {
        Planes::Depth8(planes) => {
            let y_view = planes.y();
            let mut out = vec![0u8; w * h * 4];
            if let (Some(u_view), Some(v_view)) = (planes.u(), planes.v())
                && sub != ChromaSubsampling::Monochrome
            {
                let (sx, sy) = match sub {
                    ChromaSubsampling::Yuv420 => (1, 1),
                    ChromaSubsampling::Yuv422 => (1, 0),
                    _ => (0, 0),
                };
                for row in 0..h {
                    let y_row = y_view.row(row);
                    let u_row = u_view.row(row >> sy);
                    let v_row = v_view.row(row >> sy);
                    let dst = &mut out[row * w * 4..(row + 1) * w * 4];
                    for (x, &y_sample) in y_row.iter().enumerate().take(w) {
                        let yv = y_sample as i32 - 16;
                        let cx = x >> sx;
                        let uv = u_row[cx] as i32 - 128;
                        let vv = v_row[cx] as i32 - 128;
                        let y298 = 298 * yv + 128;
                        let r = ((y298 + 459 * vv) >> 8).clamp(0, 255) as u8;
                        let g = ((y298 - 55 * uv - 136 * vv) >> 8).clamp(0, 255) as u8;
                        let b = ((y298 + 541 * uv) >> 8).clamp(0, 255) as u8;
                        let o = x * 4;
                        dst[o] = b;
                        dst[o + 1] = g;
                        dst[o + 2] = r;
                        dst[o + 3] = 255;
                    }
                }
            } else {
                for row in 0..h {
                    let y_row = y_view.row(row);
                    let dst = &mut out[row * w * 4..(row + 1) * w * 4];
                    for (x, &yv) in y_row.iter().take(w).enumerate() {
                        let g = (((yv as i32 - 16) * 298 + 128) >> 8).clamp(0, 255) as u8;
                        let o = x * 4;
                        dst[o] = g;
                        dst[o + 1] = g;
                        dst[o + 2] = g;
                        dst[o + 3] = 255;
                    }
                }
            }
            out
        }
        Planes::Depth16(planes) => {
            let shift = frame.bit_depth().saturating_sub(8) as u32;
            let y_view = planes.y();
            let mut out = vec![0u8; w * h * 4];
            if let (Some(u_view), Some(v_view)) = (planes.u(), planes.v())
                && sub != ChromaSubsampling::Monochrome
            {
                let (sx, sy) = match sub {
                    ChromaSubsampling::Yuv420 => (1, 1),
                    ChromaSubsampling::Yuv422 => (1, 0),
                    _ => (0, 0),
                };
                for row in 0..h {
                    let y_row = y_view.row(row);
                    let u_row = u_view.row(row >> sy);
                    let v_row = v_view.row(row >> sy);
                    let dst = &mut out[row * w * 4..(row + 1) * w * 4];
                    for (x, &y_sample) in y_row.iter().enumerate().take(w) {
                        let yv = (y_sample >> shift) as i32 - 16;
                        let cx = x >> sx;
                        let uv = (u_row[cx] >> shift) as i32 - 128;
                        let vv = (v_row[cx] >> shift) as i32 - 128;
                        let y298 = 298 * yv + 128;
                        let r = ((y298 + 459 * vv) >> 8).clamp(0, 255) as u8;
                        let g = ((y298 - 55 * uv - 136 * vv) >> 8).clamp(0, 255) as u8;
                        let b = ((y298 + 541 * uv) >> 8).clamp(0, 255) as u8;
                        let o = x * 4;
                        dst[o] = b;
                        dst[o + 1] = g;
                        dst[o + 2] = r;
                        dst[o + 3] = 255;
                    }
                }
            } else {
                for row in 0..h {
                    let y_row = y_view.row(row);
                    let dst = &mut out[row * w * 4..(row + 1) * w * 4];
                    for (x, &sample) in y_row.iter().take(w).enumerate() {
                        let yv = (sample >> shift) as i32;
                        let g = (((yv - 16) * 298 + 128) >> 8).clamp(0, 255) as u8;
                        let o = x * 4;
                        dst[o] = g;
                        dst[o + 1] = g;
                        dst[o + 2] = g;
                        dst[o + 3] = 255;
                    }
                }
            }
            out
        }
    };
    DecodedBgra {
        width: frame.width(),
        height: frame.height(),
        bgra,
    }
}
