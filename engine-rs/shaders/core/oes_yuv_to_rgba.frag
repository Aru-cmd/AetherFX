#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform samplerExternalOES uExternalTex;
uniform mat4 uStMatrix;
uniform vec4 uColor;

void main() {
    vec2 transformedUv = (uStMatrix * vec4(vUv, 0.0, 1.0)).xy;
    vec4 tex = texture(uExternalTex, transformedUv);
    fragColor = tex * uColor;
}
