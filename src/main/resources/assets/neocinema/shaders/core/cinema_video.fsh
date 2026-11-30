#version 150

#moj_import <fog.glsl>

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

vec4 sampleVideo(vec2 uv) {
    // In source texture coordinates, these two vectors span a framebuffer pixel.
    vec2 horizontal = dFdx(uv);
    vec2 vertical = dFdy(uv);
    vec2 videoSize = vec2(textureSize(Sampler0, 0));
    vec2 footprint = vec2(length(horizontal * videoSize), length(vertical * videoSize));
    ivec2 taps = ivec2(clamp(ceil(footprint), vec2(1.0), vec2(4.0)));
    vec2 edge = 0.5 / videoSize;
    vec4 sum = vec4(0.0);

    // Subsample along both projected axes, including the uneven footprint of a screen viewed from the side.
    for (int y = 0; y < taps.y; ++y) {
        for (int x = 0; x < taps.x; ++x) {
            vec2 offset = (vec2(x, y) + 0.5) / vec2(taps) - 0.5;
            vec2 sampleUv = clamp(uv + offset.x * horizontal + offset.y * vertical, edge, 1.0 - edge);
            sum += textureGrad(Sampler0, sampleUv, horizontal, vertical);
        }
    }

    return sum / float(taps.x * taps.y);
}

void main() {
    fragColor = sampleVideo(texCoord0) * vertexColor * ColorModulator * linear_fog_fade(vertexDistance, FogStart, FogEnd);
}
