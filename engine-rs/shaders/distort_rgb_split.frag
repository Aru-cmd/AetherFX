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

// Clean-room Chromatic Aberration / RGB Split (ADR-002, ADR-006)
// uParams[0] = (scaled_strength_px, angle_rad, radial_falloff, 0.0)
void main() {
    float strengthPx = uParams[0].x;
    float angleRad = uParams[0].y;
    float radialFalloff = clamp(uParams[0].z, 0.0, 1.0);

    vec2 invRes = vec2(1.0) / max(uResolution, vec2(1.0));
    float radialWeight = mix(1.0, length(vUv - vec2(0.5)) * 2.0, radialFalloff);
    vec2 offset = vec2(cos(angleRad), sin(angleRad)) * (strengthPx * radialWeight) * invRes;

    vec4 rSample = texture(uTex0, clamp(vUv + offset, vec2(0.0), vec2(1.0)));
    vec4 gSample = texture(uTex0, vUv);
    vec4 bSample = texture(uTex0, clamp(vUv - offset, vec2(0.0), vec2(1.0)));

    float outA = max(gSample.a, max(rSample.a, bSample.a));
    fragColor = vec4(rSample.r, gSample.g, bSample.b, outA);
}
