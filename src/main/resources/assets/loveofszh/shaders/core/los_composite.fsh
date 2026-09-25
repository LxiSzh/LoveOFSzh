#version 150

// Bloom 合成 pass：输出 bloom*Intensity，ADD blend 叠加到 mainTarget
// MC 后续 blitToScreen 会显示 mainTarget（含 bloom）

uniform sampler2D BloomSampler;    // 模糊后的 bloom 纹理
uniform float Intensity;           // bloom 强度
uniform vec4 ColorModulator;

in vec2 texCoord0;
out vec4 fragColor;

void main() {
    vec4 bloomColor = texture(BloomSampler, texCoord0);
    fragColor = bloomColor * Intensity * ColorModulator;
}
