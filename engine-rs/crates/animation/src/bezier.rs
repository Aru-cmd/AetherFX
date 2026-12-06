/// Solves `B_x(u) = t_norm` for `u` in `[0.0, 1.0]` given Cubic Bezier X control points.
/// Uses Newton-Raphson (up to 8 iterations, tolerance `1e-6`) with a guaranteed
/// 20-iteration Bisection fallback when the derivative approaches zero or steps out of bounds.
pub fn solve_cubic_bezier_u(x1: f64, x2: f64, t_norm: f64) -> f64 {
    if t_norm <= 0.0 {
        return 0.0;
    }
    if t_norm >= 1.0 {
        return 1.0;
    }

    let x1 = x1.clamp(0.0, 1.0);
    let x2 = x2.clamp(0.0, 1.0);

    let cx = 3.0 * x1;
    let bx = 3.0 * (x2 - x1) - cx;
    let ax = 1.0 - cx - bx;

    let sample_x = |u: f64| ((ax * u + bx) * u + cx) * u;
    let sample_dx = |u: f64| (3.0 * ax * u + 2.0 * bx) * u + cx;

    // Fast path: Newton-Raphson (max 8 iterations)
    let mut u = t_norm;
    for _ in 0..8 {
        let err = sample_x(u) - t_norm;
        if err.abs() < 1e-6 {
            return u;
        }
        let deriv = sample_dx(u);
        if deriv.abs() < 1e-6 {
            break;
        }
        let u_next = u - err / deriv;
        if !(0.0..=1.0).contains(&u_next) {
            break;
        }
        u = u_next;
    }
    if (sample_x(u) - t_norm).abs() < 1e-6 {
        return u;
    }

    // Guaranteed monotonic fallback: Bisection (20 iterations -> accuracy < 1e-6)
    let mut lo = 0.0;
    let mut hi = 1.0;
    u = 0.5;
    for _ in 0..20 {
        let x = sample_x(u);
        if (x - t_norm).abs() < 1e-7 {
            break;
        }
        if x < t_norm {
            lo = u;
        } else {
            hi = u;
        }
        u = 0.5 * (lo + hi);
    }
    u
}

/// Evaluates 1D cubic Bezier polynomial with `P0 = 0`, `P1 = p1`, `P2 = p2`, `P3 = 1`.
#[inline]
pub fn sample_cubic_bezier_1d(p1: f64, p2: f64, u: f64) -> f64 {
    let c = 3.0 * p1;
    let b = 3.0 * (p2 - p1) - c;
    let a = 1.0 - c - b;
    ((a * u + b) * u + c) * u
}

/// Evaluates normalized Cubic Bezier progress `y = B_y(u)` where `B_x(u) = t_norm`.
/// `out_y` and `in_y` are intentionally unbounded to support overshoot (`y < 0` or `y > 1`).
pub fn eval_cubic_bezier(out_x: f64, out_y: f64, in_x: f64, in_y: f64, t_norm: f64) -> f64 {
    if t_norm <= 0.0 {
        return 0.0;
    }
    if t_norm >= 1.0 {
        return 1.0;
    }
    let u = solve_cubic_bezier_u(out_x, in_x, t_norm);
    sample_cubic_bezier_1d(out_y, in_y, u)
}

/// Converts After Effects Temporal Ease `(out_speed, out_influence, in_speed, in_influence)`
/// into normalized Cubic Bezier control points for non-zero value delta `dv`.
pub fn eval_ae_temporal_ease(
    out_speed: f64,
    out_influence: f64,
    in_speed: f64,
    in_influence: f64,
    dt_sec: f64,
    dv: f64,
    t_norm: f64,
) -> f64 {
    let p1_x = (out_influence / 100.0).clamp(0.001, 1.0);
    let p2_x = 1.0 - (in_influence / 100.0).clamp(0.001, 1.0);
    let p1_y = (out_speed * dt_sec * p1_x) / dv;
    let p2_y = 1.0 - (in_speed * dt_sec * (1.0 - p2_x)) / dv;
    eval_cubic_bezier(p1_x, p1_y, p2_x, p2_y, t_norm)
}

/// Evaluates After Effects Temporal Ease directly as a 1D Hermite/Bezier value curve
/// when `|dv| < 1e-7`, avoiding divide-by-zero / `NaN` while honoring endpoint slopes.
pub fn eval_ae_zero_delta_hermite(
    v0: f64,
    out_speed: f64,
    out_influence: f64,
    in_speed: f64,
    in_influence: f64,
    dt_sec: f64,
    t_norm: f64,
) -> f64 {
    if t_norm <= 0.0 || t_norm >= 1.0 {
        return v0;
    }
    let p1_x = (out_influence / 100.0).clamp(0.001, 1.0);
    let p2_x = 1.0 - (in_influence / 100.0).clamp(0.001, 1.0);
    let u = solve_cubic_bezier_u(p1_x, p2_x, t_norm);
    let out_offset = out_speed * dt_sec * p1_x;
    let in_offset = in_speed * dt_sec * (1.0 - p2_x);
    let inv = 1.0 - u;
    v0 + 3.0 * inv * inv * u * out_offset - 3.0 * inv * u * u * in_offset
}
