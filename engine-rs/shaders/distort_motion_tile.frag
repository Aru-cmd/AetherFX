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

// Clean-room Motion Tile with Mirror Edges & Alternate-Column Phase Shift (ADR-002)
// uParams[0] = (tile_center_x, tile_center_y, output_width, output_height)
// uParams[1] = (mirror_edges, phase_deg, 0.0, 0.0)
vec2 mirrorWrap(vec2 uv) {
    return vec2(1.0) - abs(mod(uv, 2.0) - vec2(1.0));
}

void main() {
    vec2 center = uParams[0].xy;
    vec2 tileScale = max(uParams[0].zw, vec2(0.05));
    bool mirrorEdges = uParams[1].x > 0.5;
    float phaseTurns = uParams[1].y / 360.0;

    vec2 uv = (vUv - vec2(0.5)) * tileScale + center;
    if (abs(mod(floor(uv.x), 2.0)) > 0.5) {
        uv.y += phaseTurns;
    }

    vec2 wrapped = mirrorEdges ? mirrorWrap(uv) : fract(uv);
    fragColor = texture(uTex0, wrapped);
}
