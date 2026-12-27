//! Fast planar YUV (8/10/12-bit, 4:2:0 / 4:2:2 / 4:4:4 / 4:0:0) to BGRA8888 conversion.

/// Chroma subsampling shifts: `(shift_x, shift_y)` where chroma coordinate is `(x >> shift_x, y >> shift_y)`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChromaSubsampling {
    /// 4:0:0 monochrome (no U/V planes).
    Monochrome,
    /// 4:2:0 (half width, half height).
    Yuv420,
    /// 4:2:2 (half width, full height).
    Yuv422,
    /// 4:4:4 (full width, full height).
    Yuv444,
}

impl ChromaSubsampling {
    #[inline]
    fn shifts(self) -> (u32, u32) {
        match self {
            ChromaSubsampling::Monochrome => (0, 0),
            ChromaSubsampling::Yuv420 => (1, 1),
            ChromaSubsampling::Yuv422 => (1, 0),
            ChromaSubsampling::Yuv444 => (0, 0),
        }
    }
}

/// Converts 8-bit planar YUV (BT.709 limited range) to tightly packed BGRA8888 (`width * height * 4` bytes).
#[allow(clippy::too_many_arguments)]
pub fn yuv8_to_bgra(
    width: usize,
    height: usize,
    y_plane: &[u8],
    y_stride: usize,
    u_plane: &[u8],
    u_stride: usize,
    v_plane: &[u8],
    v_stride: usize,
    subsampling: ChromaSubsampling,
) -> Vec<u8> {
    let mut out = vec![0u8; width * height * 4];
    if width == 0 || height == 0 {
        return out;
    }
    if subsampling == ChromaSubsampling::Monochrome || u_plane.is_empty() || v_plane.is_empty() {
        for row in 0..height {
            let y_row = &y_plane[row * y_stride..row * y_stride + width];
            let dst = &mut out[row * width * 4..(row + 1) * width * 4];
            for (x, &yv) in y_row.iter().enumerate() {
                let c = ((yv as i32 - 16) * 298 + 128) >> 8;
                let g = c.clamp(0, 255) as u8;
                let o = x * 4;
                dst[o] = g;
                dst[o + 1] = g;
                dst[o + 2] = g;
                dst[o + 3] = 255;
            }
        }
        return out;
    }

    let (sx, sy) = subsampling.shifts();
    // BT.709 limited-range integer coefficients (scaled by 256):
    // R = (298 * (Y - 16) + 459 * (V - 128) + 128) >> 8
    // G = (298 * (Y - 16) - 55 * (U - 128) - 136 * (V - 128) + 128) >> 8
    // B = (298 * (Y - 16) + 541 * (U - 128) + 128) >> 8
    for row in 0..height {
        let y_base = row * y_stride;
        let c_row = row >> sy;
        let u_base = c_row * u_stride;
        let v_base = c_row * v_stride;
        let dst = &mut out[row * width * 4..(row + 1) * width * 4];
        for x in 0..width {
            let yv = y_plane[y_base + x] as i32 - 16;
            let cx = x >> sx;
            let uv = u_plane[u_base + cx] as i32 - 128;
            let vv = v_plane[v_base + cx] as i32 - 128;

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
    out
}

/// Converts 10-bit or 12-bit planar YUV (`u16` samples) to tightly packed BGRA8888.
#[allow(clippy::too_many_arguments)]
pub fn yuv16_to_bgra(
    width: usize,
    height: usize,
    bit_depth: u8,
    y_plane: &[u16],
    y_stride: usize,
    u_plane: &[u16],
    u_stride: usize,
    v_plane: &[u16],
    v_stride: usize,
    subsampling: ChromaSubsampling,
) -> Vec<u8> {
    let shift = bit_depth.saturating_sub(8) as u32;
    let mut out = vec![0u8; width * height * 4];
    if width == 0 || height == 0 {
        return out;
    }
    if subsampling == ChromaSubsampling::Monochrome || u_plane.is_empty() || v_plane.is_empty() {
        for row in 0..height {
            let y_row = &y_plane[row * y_stride..row * y_stride + width];
            let dst = &mut out[row * width * 4..(row + 1) * width * 4];
            for (x, &sample) in y_row.iter().enumerate() {
                let yv = (sample >> shift) as i32;
                let g = (((yv - 16) * 298 + 128) >> 8).clamp(0, 255) as u8;
                let o = x * 4;
                dst[o] = g;
                dst[o + 1] = g;
                dst[o + 2] = g;
                dst[o + 3] = 255;
            }
        }
        return out;
    }

    let (sx, sy) = subsampling.shifts();
    for row in 0..height {
        let y_base = row * y_stride;
        let c_row = row >> sy;
        let u_base = c_row * u_stride;
        let v_base = c_row * v_stride;
        let dst = &mut out[row * width * 4..(row + 1) * width * 4];
        for x in 0..width {
            let yv = (y_plane[y_base + x] >> shift) as i32 - 16;
            let cx = x >> sx;
            let uv = (u_plane[u_base + cx] >> shift) as i32 - 128;
            let vv = (v_plane[v_base + cx] >> shift) as i32 - 128;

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
    out
}

/// Converts little-endian 16-bit byte slices (`yuv420p10le`, etc.) to BGRA8888.
#[allow(clippy::too_many_arguments)]
pub fn yuv16le_bytes_to_bgra(
    width: usize,
    height: usize,
    bit_depth: u8,
    y_bytes: &[u8],
    y_stride_bytes: usize,
    u_bytes: &[u8],
    u_stride_bytes: usize,
    v_bytes: &[u8],
    v_stride_bytes: usize,
    subsampling: ChromaSubsampling,
) -> Vec<u8> {
    let shift = bit_depth.saturating_sub(8) as u32;
    let mut out = vec![0u8; width * height * 4];
    if width == 0 || height == 0 {
        return out;
    }
    let read_u16 = |buf: &[u8], byte_offset: usize| -> i32 {
        (u16::from_le_bytes([buf[byte_offset], buf[byte_offset + 1]]) >> shift) as i32
    };
    if subsampling == ChromaSubsampling::Monochrome || u_bytes.is_empty() || v_bytes.is_empty() {
        for row in 0..height {
            let y_base = row * y_stride_bytes;
            let dst = &mut out[row * width * 4..(row + 1) * width * 4];
            for x in 0..width {
                let yv = read_u16(y_bytes, y_base + x * 2);
                let g = (((yv - 16) * 298 + 128) >> 8).clamp(0, 255) as u8;
                let o = x * 4;
                dst[o] = g;
                dst[o + 1] = g;
                dst[o + 2] = g;
                dst[o + 3] = 255;
            }
        }
        return out;
    }

    let (sx, sy) = subsampling.shifts();
    for row in 0..height {
        let y_base = row * y_stride_bytes;
        let c_row = row >> sy;
        let u_base = c_row * u_stride_bytes;
        let v_base = c_row * v_stride_bytes;
        let dst = &mut out[row * width * 4..(row + 1) * width * 4];
        for x in 0..width {
            let yv = read_u16(y_bytes, y_base + x * 2) - 16;
            let cx = x >> sx;
            let uv = read_u16(u_bytes, u_base + cx * 2) - 128;
            let vv = read_u16(v_bytes, v_base + cx * 2) - 128;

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
    out
}
