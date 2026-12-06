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

// Clean-room Photographic Exposure / Offset / Gamma (ADR-002, ADR-006)
// uParams[0] = (exposure_ev, offset, gamma, 0.0)
void main() {
    vec4 pm = texture(uTex0, vUv);
    if (pm.a <= 1e-5) {
        fragColor = vec4(0.0);
        return;
    }

    vec3 rgb = pm.rgb / pm.a;
    float exposureEv = uParams[0].x;
    float offset = uParams[0].y;
    float gamma = max(uParams[0].z, 0.05);

    rgb = max(rgb * exp2(exposureEv) + vec3(offset), vec3(0.0));
    rgb = pow(rgb, vec3(1.0 / gamma));

    fragColor = vec4(rgb * pm.a, pm.a);
}
