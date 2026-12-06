#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTex0;
uniform int uUseTexture;
uniform vec4 uColor;

void main() {
    float op = clamp(uColor.a, 0.0, 1.0);
    if (uUseTexture != 0) {
        // Input texture is already premultiplied RGBA (ADR-006).
        vec4 tex = texture(uTex0, vUv);
        fragColor = vec4(tex.rgb * uColor.rgb * op, tex.a * op);
    } else {
        // Solid layer color arrives as straight RGBA -> convert to premultiplied output.
        fragColor = vec4(uColor.rgb * op, op);
    }
}
