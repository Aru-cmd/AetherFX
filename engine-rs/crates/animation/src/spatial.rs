pub const SPATIAL_LUT_SEGMENTS: usize = 32;

/// Returns `true` if either spatial tangent offset has meaningful length (`> 1e-6`).
#[inline]
pub fn has_spatial_curve(out_tangent: Option<[f32; 3]>, in_tangent: Option<[f32; 3]>) -> bool {
    let len_sq = |t: Option<[f32; 3]>| match t {
        Some([x, y, z]) => {
            let fx = f64::from(x);
            let fy = f64::from(y);
            let fz = f64::from(z);
            fx * fx + fy * fy + fz * fz
        }
        None => 0.0,
    };
    len_sq(out_tangent) > 1e-12 || len_sq(in_tangent) > 1e-12
}

/// Evaluates a 3D cubic Bezier curve `P(s)` for control points `(p0, c1, c2, p3)`.
#[inline]
pub fn eval_cubic_bezier_3d(
    p0: [f32; 3],
    c1: [f32; 3],
    c2: [f32; 3],
    p3: [f32; 3],
    s: f64,
) -> [f32; 3] {
    let inv = 1.0 - s;
    let b0 = inv * inv * inv;
    let b1 = 3.0 * inv * inv * s;
    let b2 = 3.0 * inv * s * s;
    let b3 = s * s * s;

    let eval_axis = |i: usize| -> f32 {
        (b0 * f64::from(p0[i])
            + b1 * f64::from(c1[i])
            + b2 * f64::from(c2[i])
            + b3 * f64::from(p3[i])) as f32
    };

    [eval_axis(0), eval_axis(1), eval_axis(2)]
}

/// Builds a stack-allocated 32-segment cumulative arc-length table for a 3D cubic Bezier.
pub fn build_arc_length_lut(
    p0: [f32; 3],
    c1: [f32; 3],
    c2: [f32; 3],
    p3: [f32; 3],
) -> [f64; SPATIAL_LUT_SEGMENTS + 1] {
    let mut lut = [0.0f64; SPATIAL_LUT_SEGMENTS + 1];
    let mut prev = p0;
    for i in 1..=SPATIAL_LUT_SEGMENTS {
        let s = i as f64 / SPATIAL_LUT_SEGMENTS as f64;
        let curr = eval_cubic_bezier_3d(p0, c1, c2, p3, s);
        let dx = f64::from(curr[0]) - f64::from(prev[0]);
        let dy = f64::from(curr[1]) - f64::from(prev[1]);
        let dz = f64::from(curr[2]) - f64::from(prev[2]);
        lut[i] = lut[i - 1] + (dx * dx + dy * dy + dz * dz).sqrt();
        prev = curr;
    }
    lut
}

/// Maps normalized arc-length progress `eased_progress` into Bezier parameter `s`.
/// Values outside `[0.0, 1.0]` extrapolate smoothly for overshoot curves.
pub fn arc_length_to_param(lut: &[f64; SPATIAL_LUT_SEGMENTS + 1], eased_progress: f64) -> f64 {
    let total_len = lut[SPATIAL_LUT_SEGMENTS];
    if total_len < 1e-7 || !(0.0..=1.0).contains(&eased_progress) {
        return eased_progress;
    }
    let target = eased_progress * total_len;
    let mut lo = 0usize;
    let mut hi = SPATIAL_LUT_SEGMENTS;
    while lo + 1 < hi {
        let mid = (lo + hi) / 2;
        if lut[mid] <= target {
            lo = mid;
        } else {
            hi = mid;
        }
    }
    let seg_len = lut[lo + 1] - lut[lo];
    let frac = if seg_len > 1e-9 {
        (target - lut[lo]) / seg_len
    } else {
        0.0
    };
    (lo as f64 + frac) / SPATIAL_LUT_SEGMENTS as f64
}
