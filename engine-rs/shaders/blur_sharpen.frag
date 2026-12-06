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

// Clean-room 5-Tap Unsharp Mask Sharpen (ADR-002, ADR-006)
// uParams[0] = (amount, scaled_radius_px, 0.0, 0.0)
vec3 safeUnpremul(vec4 pm) {
    return pm.a > 1e-5 ? pm.rgb / pm.a : vec3(0.0);
}

void main() {
    vec4 centerPm = texture(uTex0, vUv);
    if (centerPm.a <= 1e-5) {
        fragColor = vec4(0.0);
        return;
    }

    float amount = max(uParams[0].x, 0.0);
    float radiusPx = max(uParams[0].y, 0.25);
    vec2 stepUv = vec2(radiusPx) / max(uResolution, vec2(1.0));

    vec3 c = safeUnpremul(centerPm);
    vec3 n = safeUnpremul(texture(uTex0, clamp(vUv + vec2(0.0, stepUv.y), vec2(0.0), vec2(1.0))));
    vec3 s = safeUnpremul(texture(uTex0, clamp(vUv - vec2(0.0, stepUv.y), vec2(0.0), vec2(1.0))));
    vec3 e = safeUnpremul(texture(uTex0, clamp(vUv + vec2(stepUv.x, 0.0), vec2(0.0), vec2(1.0))));
    vec3 w = safeUnpremul(texture(uTex0, clamp(vUv - vec2(stepUv.x, 0.0), vec2(0.0), vec2(1.0))));

    vec3 blur = 0.25 * (n + s + e + w);
    vec3 sharp = max(c + amount * (c - blur), vec3(0.0));

    fragColor = vec4(sharp * centerPm.a, centerPm.a);
}
