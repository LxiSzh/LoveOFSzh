#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 Center;       // 模型空间中心
uniform float Offset;      // 偏移量（视图空间XY）

out vec4 vertexColor;
out vec2 texCoord0;

void main() {
    vec4 viewPos = ModelViewMat * vec4(Position, 1.0);
    vec4 viewCenter = ModelViewMat * vec4(Center, 1.0);
    vec4 clipPos = ProjMat * viewPos;
    vec4 clipCenter = ProjMat * viewCenter;

    vec2 screenPos = clipPos.xy / max(abs(clipPos.w), 0.0001);
    vec2 screenCenter = clipCenter.xy / max(abs(clipCenter.w), 0.0001);
    vec2 radial = screenPos - screenCenter;
    float radialLength = length(radial);
    vec2 offsetDir = radialLength > 0.0001 ? radial / radialLength : vec2(0.0);

    // 在裁剪空间偏移，并乘 w 保持近似恒定的屏幕宽度。
    clipPos.xy += offsetDir * Offset * clipPos.w;
    gl_Position = clipPos;

    vertexColor = Color;
    texCoord0 = UV0;
}
