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

// Clean-room Brightness / Contrast / Saturation / Vibrance (ADR-002, ADR-006)
// uParams[0] = (brightness, contrast, saturation, vibrance)
void main() {
    vec4 pm = texture(uTex0, vUv);
    if (pm.a <= 1e-5) {
        fragColor = vec4(0.0);
        return;
    }

    vec3 rgb = pm.rgb / pm.a;
    float brightness = uParams[0].x;
    float contrast = uParams[0].y;
    float saturation = max(uParams[0].z, 0.0);
    float vibrance = uParams[0].w;

    rgb += vec3(brightness);
    float cFactor = pow(max(1.0 + contrast, 0.0), 2.0);
    rgb = (rgb - vec3(0.5)) * cFactor + vec3(0.5);

    float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
    float maxC = max(rgb.r, max(rgb.g, rgb.b));
    float minC = min(rgb.r, min(rgb.g, rgb.b));
    float chromaSpan = clamp(maxC - minC, 0.0, 1.0);
    float vibScale = max(1.0 + vibrance * (1.0 - chromaSpan), 0.0);

    rgb = mix(vec3(luma), rgb, max(saturation * vibScale, 0.0));
    rgb = max(rgb, vec3(0.0));

    fragColor = vec4(rgb * pm.a, pm.a);
}
