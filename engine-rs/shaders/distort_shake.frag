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

// Clean-room Procedural Camera Shake with 2-Octave Smooth Value Noise (ADR-002)
// uParams[0] = (scaled_amp_x_px, scaled_amp_y_px, freq_hz, seed)
// uParams[1] = (motion_tile_mirror, 0.0, 0.0, 0.0)
float hash11(float n, float seed) {
    return fract(sin(n * 127.1 + seed * 311.7) * 43758.5453123);
}

float smoothNoise1D(float x, float seed) {
    float i = floor(x);
    float f = fract(x);
    float u = f * f * (3.0 - 2.0 * f);
    float a = hash11(i, seed) * 2.0 - 1.0;
    float b = hash11(i + 1.0, seed) * 2.0 - 1.0;
    return mix(a, b, u);
}

float fbm1D(float x, float seed) {
    return 0.7 * smoothNoise1D(x, seed) + 0.3 * smoothNoise1D(x * 2.03 + 17.3, seed + 13.7);
}

vec2 mirrorWrap(vec2 uv) {
    return vec2(1.0) - abs(mod(uv, 2.0) - vec2(1.0));
}

void main() {
    vec2 ampPx = uParams[0].xy;
    float freqHz = max(uParams[0].z, 0.0);
    float seed = uParams[0].w;
    bool mirrorEdges = uParams[1].x > 0.5;

    float phase = uTime * freqHz;
    vec2 dispPx = vec2(fbm1D(phase, seed), fbm1D(phase + 41.2, seed + 97.1)) * ampPx;
    vec2 uv = vUv + dispPx / max(uResolution, vec2(1.0));

    if (mirrorEdges) {
        fragColor = texture(uTex0, mirrorWrap(uv));
    } else if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        fragColor = vec4(0.0);
    } else {
        fragColor = texture(uTex0, uv);
    }
}
