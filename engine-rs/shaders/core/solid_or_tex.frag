#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTex0;
uniform int uUseTexture;
uniform vec4 uColor;
uniform vec4 uParams[4];

void main() {
    if (uUseTexture != 0) {
        vec4 tex = texture(uTex0, vUv);
        fragColor = tex * uColor;
    } else {
        // Subtle animated gradient on solid test quad when uParams[0].x > 0
        float t = uParams[0].x;
        float glow = 0.85 + 0.15 * sin(t * 2.0 + vUv.x * 3.14159);
        fragColor = vec4(uColor.rgb * glow, uColor.a);
    }
}
