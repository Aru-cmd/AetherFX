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

// Clean-room Aspect-Aware Elliptical Vignette (ADR-002, ADR-006)
// uParams[0] = (amount, midpoint, roundness, feather)
// uParams[1] = (color_r, color_g, color_b, 1.0)
void main() {
    vec4 pm = texture(uTex0, vUv);
    if (pm.a <= 1e-5) {
        fragColor = vec4(0.0);
        return;
    }

    vec3 rgb = pm.rgb / pm.a;
    float amount = clamp(uParams[0].x, -1.0, 1.0);
    float midpoint = clamp(uParams[0].y, 0.0, 1.0);
    float roundness = clamp(uParams[0].z, 0.0, 1.0);
    float feather = max(uParams[0].w, 0.01);
    vec3 vigColor = uParams[1].rgb;

    vec2 centered = (vUv - vec2(0.5)) * 2.0;
    float aspect = uResolution.x / max(uResolution.y, 1.0);
    vec2 circleCoord = vec2(centered.x * aspect, centered.y);
    vec2 shaped = mix(centered, circleCoord, roundness);
    float dist = length(shaped);

    float falloff = smoothstep(midpoint, midpoint + feather, dist);
    if (amount >= 0.0) {
        rgb = mix(rgb, vigColor, falloff * amount);
    } else {
        rgb = rgb + vec3(falloff * (-amount));
    }

    fragColor = vec4(max(rgb, vec3(0.0)) * pm.a, pm.a);
}
