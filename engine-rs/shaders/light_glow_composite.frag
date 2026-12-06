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

// Clean-room Glow Pass 3: Vertical Gaussian Blur + Additive Tint Composite (ADR-002, ADR-006)
// uTex0 = horizontally blurred bright pass, uTex1 = crisp pre-glow original layer
// uParams[0] = (scaled_radius_px, intensity, 0.0, 1.0)
// uParams[1] = (tint_r, tint_g, tint_b, tint_a)
void main() {
    vec4 orig = texture(uTex1, vUv);
    float radius = max(uParams[0].x, 0.0);
    float intensity = max(uParams[0].y, 0.0);
    vec4 tint = uParams[1];

    vec2 invRes = vec2(1.0) / max(uResolution, vec2(1.0));
    vec2 halfTexel = 0.5 * invRes;

    vec4 blurred;
    if (radius < 0.05) {
        blurred = texture(uTex0, vUv);
    } else {
        float sigma = max(radius * 0.45, 0.5);
        float invTwoSigmaSq = 1.0 / (2.0 * sigma * sigma);
        float stepPx = max(radius / 12.0, 0.25);

        vec4 accum = texture(uTex0, vUv);
        float totalWeight = 1.0;
        for (int i = 1; i <= 12; ++i) {
            float offsetPx = float(i) * stepPx;
            float w = exp(-(offsetPx * offsetPx) * invTwoSigmaSq);
            vec2 deltaUv = vec2(0.0, offsetPx * invRes.y);
            accum += texture(uTex0, clamp(vUv + deltaUv, halfTexel, vec2(1.0) - halfTexel)) * w;
            accum += texture(uTex0, clamp(vUv - deltaUv, halfTexel, vec2(1.0) - halfTexel)) * w;
            totalWeight += 2.0 * w;
        }
        blurred = accum / max(totalWeight, 1e-5);
    }

    vec3 glowRgb = blurred.rgb * tint.rgb * intensity;
    float glowAlpha = blurred.a * tint.a * clamp(intensity, 0.0, 1.0);
    float outA = clamp(orig.a + glowAlpha * (1.0 - orig.a), 0.0, 1.0);
    vec3 outRgb = orig.rgb + glowRgb;

    fragColor = vec4(outRgb, outA);
}
