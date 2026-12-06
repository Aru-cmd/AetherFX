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

// Clean-room ITU-R BT.601 CbCr Chroma Key with Spill Suppression (ADR-002, ADR-006)
// uParams[0] = (key_r, key_g, key_b, similarity)
// uParams[1] = (smoothness, spill_suppress, 0.0, 0.0)
vec2 rgbToCbCr(vec3 c) {
    float cb = -0.168736 * c.r - 0.331264 * c.g + 0.500000 * c.b;
    float cr =  0.500000 * c.r - 0.418688 * c.g - 0.081312 * c.b;
    return vec2(cb, cr);
}

void main() {
    vec4 pm = texture(uTex0, vUv);
    if (pm.a <= 1e-5) {
        fragColor = vec4(0.0);
        return;
    }

    vec3 rgb = pm.rgb / pm.a;
    vec3 keyRgb = uParams[0].xyz;
    float similarity = max(uParams[0].w, 0.0);
    float smoothness = max(uParams[1].x, 1e-4);
    float spillSuppress = clamp(uParams[1].y, 0.0, 1.0);

    float chromaDist = distance(rgbToCbCr(rgb), rgbToCbCr(keyRgb));
    float mask = smoothstep(similarity, similarity + smoothness, chromaDist);

    // Desaturate residual key color cast near keyed border
    float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
    float spillFactor = smoothstep(similarity, similarity + smoothness * 2.5, chromaDist);
    vec3 despill = mix(vec3(luma), rgb, mix(1.0 - spillSuppress, 1.0, spillFactor));

    float outA = pm.a * mask;
    fragColor = vec4(despill * outA, outA);
}
