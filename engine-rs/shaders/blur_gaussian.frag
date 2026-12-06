#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTex0;
uniform sampler2D uTex1;
uniform vec2 uResolution;
uniform float uTime;
uniform float uProgress;
uniform vec4 uParams[4];

// Clean-room 1D Separable Gaussian Blur in premultiplied RGBA space (ADR-002, ADR-006)
// uParams[0] = (scaled_radius_px, repeat_edge, dir_x, dir_y)
vec4 sampleLayer(vec2 uv, bool repeatEdge, vec2 halfTexel) {
    if (repeatEdge) {
        vec2 clamped = clamp(uv, halfTexel, vec2(1.0) - halfTexel);
        return texture(uTex0, clamped);
    }
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        return vec4(0.0);
    }
    return texture(uTex0, uv);
}

void main() {
    float radius = max(uParams[0].x, 0.0);
    if (radius < 0.05) {
        fragColor = texture(uTex0, vUv);
        return;
    }

    bool repeatEdge = uParams[0].y > 0.5;
    vec2 dir = uParams[0].zw;
    vec2 invRes = vec2(1.0) / max(uResolution, vec2(1.0));
    vec2 halfTexel = 0.5 * invRes;

    float sigma = max(radius * 0.45, 0.5);
    float invTwoSigmaSq = 1.0 / (2.0 * sigma * sigma);
    float stepPx = max(radius / 12.0, 0.25);

    vec4 accum = texture(uTex0, vUv);
    float totalWeight = 1.0;

    for (int i = 1; i <= 12; ++i) {
        float offsetPx = float(i) * stepPx;
        float w = exp(-(offsetPx * offsetPx) * invTwoSigmaSq);
        vec2 deltaUv = dir * (offsetPx * invRes);
        accum += sampleLayer(vUv + deltaUv, repeatEdge, halfTexel) * w;
        accum += sampleLayer(vUv - deltaUv, repeatEdge, halfTexel) * w;
        totalWeight += 2.0 * w;
    }

    fragColor = accum / max(totalWeight, 1e-5);
}
