#version 300 es
#extension GL_OES_EGL_image_external_essl3 : enable
precision highp float;

in vec2 vUv;
out vec4 fragColor;

// Unit 0: software-decoded RGBA texture (or Mesa llvmpipe pixel test input)
uniform sampler2D uTex0;
// Unit 2: Android AMediaCodec zero-copy SurfaceTexture external OES image
#ifdef GL_OES_EGL_image_external_essl3
uniform samplerExternalOES uTexOes;
#else
uniform sampler2D uTexOes;
#endif

uniform int uUseOes;
uniform mat4 uStMatrix;
uniform vec4 uColor;
// uParams[0].x = color_space (0=BT.709, 1=BT.601, 2=BT.2020)
// uParams[0].y = transfer_func (0=SDR, 1=PQ HDR10, 2=HLG)
uniform vec4 uParams[4];

// Clean-room SMPTE ST 2084 (PQ) inverse EOTF normalized to SDR diffuse white (203 nits, ITU-R BT.2408).
vec3 decodePqToSdrLinear(vec3 pq) {
    const float m1 = 2610.0 / 16384.0;
    const float m2 = 2523.0 / 32.0;
    const float c1 = 3424.0 / 4096.0;
    const float c2 = 2413.0 / 128.0;
    const float c3 = 2392.0 / 128.0;

    vec3 p = pow(clamp(pq, 0.0, 1.0), vec3(1.0 / m2));
    vec3 num = max(p - c1, vec3(0.0));
    vec3 den = max(c2 - c3 * p, vec3(1e-5));
    vec3 norm = pow(num / den, vec3(1.0 / m1));
    return norm * (10000.0 / 203.0);
}

// Clean-room ITU-R BT.2100 HLG inverse OETF + nominal 1000-nit OOTF normalized to 203-nit diffuse white.
vec3 decodeHlgToSdrLinear(vec3 hlg) {
    const float a = 0.17883277;
    const float b = 1.0 - 4.0 * a;
    const float c = 0.5 - a * log(4.0 * a);

    vec3 x = clamp(hlg, 0.0, 1.0);
    vec3 low = (x * x) / 3.0;
    vec3 high = (exp((x - c) / a) + b) / 12.0;
    vec3 scene = mix(low, high, step(vec3(0.5), x));
    float y = max(dot(scene, vec3(0.2627, 0.6780, 0.0593)), 1e-6);
    float ootfGain = pow(y, 0.2);
    return scene * ootfGain * (1000.0 / 203.0);
}

// Published CIE 1931 ITU-R BT.2020 linear -> BT.709/sRGB linear gamut conversion matrix (column-major).
vec3 bt2020ToBt709(vec3 rgb2020) {
    const mat3 m = mat3(
         1.6605, -0.1246, -0.0182,
        -0.5876,  1.1329, -0.1006,
        -0.0728, -0.0083,  1.1187
    );
    return max(m * rgb2020, vec3(0.0));
}

// Narkowicz public-domain ACES Filmic curve for highlight roll-off without harsh clipping.
vec3 acesFilmic(vec3 x) {
    const float a = 2.51;
    const float b = 0.03;
    const float c = 2.43;
    const float d = 0.59;
    const float e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

void main() {
    float op = clamp(uColor.a, 0.0, 1.0);
    vec4 src;
    if (uUseOes != 0) {
        // Layer quad puts vUv=(0,0) at top-left; Android SurfaceTexture stMatrix uses bottom-left GL UV.
        vec2 glUv = vec2(vUv.x, 1.0 - vUv.y);
        vec2 oesUv = (uStMatrix * vec4(glUv, 0.0, 1.0)).xy;
        src = texture(uTexOes, oesUv);
    } else {
        src = texture(uTex0, vUv);
    }

    float colorSpace = uParams[0].x;
    float transferFunc = uParams[0].y;
    vec3 rgb = src.rgb;

    if (transferFunc > 0.5 || colorSpace > 1.5) {
        vec3 lin;
        if (transferFunc > 1.5) {
            lin = decodeHlgToSdrLinear(rgb);
        } else if (transferFunc > 0.5) {
            lin = decodePqToSdrLinear(rgb);
        } else {
            lin = pow(max(rgb, vec3(0.0)), vec3(2.2));
        }

        if (colorSpace > 1.5) {
            lin = bt2020ToBt709(lin);
        }

        if (transferFunc > 0.5) {
            // Expose gently so 1.0 SDR reference white sits cleanly around ~0.82 while highlights roll off smoothly.
            lin = acesFilmic(lin * 0.65);
        }
        rgb = pow(clamp(lin, 0.0, 1.0), vec3(1.0 / 2.2));
    } else {
        rgb = clamp(rgb, 0.0, 1.0);
    }

    float outA = clamp(src.a, 0.0, 1.0) * op;
    fragColor = vec4(rgb * uColor.rgb * outA, outA);
}
