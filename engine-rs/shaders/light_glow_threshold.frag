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

// Clean-room Glow Pass 1: Soft Luminance Threshold Extraction (ADR-002, ADR-006)
// uParams[0] = (threshold, knee, 0.0, 0.0)
void main() {
    vec4 pm = texture(uTex0, vUv);
    if (pm.a <= 1e-5) {
        fragColor = vec4(0.0);
        return;
    }

    vec3 rgb = pm.rgb / pm.a;
    float threshold = clamp(uParams[0].x, 0.0, 1.0);
    float knee = max(uParams[0].y, 0.01);
    float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
    float mask = smoothstep(threshold, threshold + knee, luma);

    fragColor = vec4(rgb * mask * pm.a, pm.a * mask);
}
