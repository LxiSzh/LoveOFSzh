#version 150

// Bloom separable 高斯模糊 pass
// 通过 Direction uniform 切换水平 (1,0) / 垂直 (0,1)，两个 pass 完成二维模糊
// 9-tap 高斯（中心 + 两侧各 4 tap），权重按高斯分布

uniform sampler2D DiffuseSampler;
uniform vec2 Direction;   // 模糊方向：(1.0, 0.0) 水平 / (0.0, 1.0) 垂直
uniform vec2 TexelSize;   // 单像素 UV 步长 (1/width, 1/height)
uniform vec4 ColorModulator;

in vec2 texCoord0;
out vec4 fragColor;

void main() {
    // 9-tap 高斯权重（对称，中心 + 4 对）
    float w0 = 0.227027;
    float w1 = 0.1945946;
    float w2 = 0.1216216;
    float w3 = 0.054054;
    float w4 = 0.016216;

    vec4 sum = texture(DiffuseSampler, texCoord0) * w0;
    for (int i = 1; i <= 4; i++) {
        vec2 offset = Direction * TexelSize * float(i);
        float w = (i == 1) ? w1 : (i == 2) ? w2 : (i == 3) ? w3 : w4;
        sum += texture(DiffuseSampler, texCoord0 + offset) * w;
        sum += texture(DiffuseSampler, texCoord0 - offset) * w;
    }

    fragColor = sum * ColorModulator;
}
