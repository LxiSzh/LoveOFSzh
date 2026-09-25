#version 150

uniform sampler2D Sampler0;

uniform vec4 ColorModulator;

in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

void main() {
    // 采样纹理，仅用于 alpha 裁剪形状
    vec4 texColor = texture(Sampler0, texCoord0);

    // smoothstep 软化边缘：alpha 在 0.1~0.4 之间渐变，减少锯齿（④）
    float edgeAlpha = smoothstep(0.1, 0.4, texColor.a);
    if (edgeAlpha < 0.01) {
        discard;
    }

    // RGB 完全使用顶点彩虹色，不乘纹理 RGB
    // alpha 来自纹理 smoothstep（裁形状 + 软边缘），颜色来自顶点（100% 彩虹）
    fragColor = vec4(vertexColor.rgb, vertexColor.a * edgeAlpha) * ColorModulator;
}

