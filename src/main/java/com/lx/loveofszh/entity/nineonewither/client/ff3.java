package com.lx.loveofszh.entity.nineonewither.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Unique;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 91凋灵头顶金字塔特效渲染——保留原 mod 的 ff3 实现。
 */
public class ff3 {
    // 存储每个锥体的独立状态
    private static List<PyramidState> states = null;

    private static class PyramidState {
        float widthBase;               // 基础宽度（未除以scale）
        float lengthSpeed;             // 长度变化角速度（弧度/秒），已变慢
        float lengthPhaseOffset;       // 长度变化相位偏移
        float colorPhaseOffset;        // 蓝绿循环的相位偏移（弧度）

        PyramidState(Random random) {
            this.widthBase = random.nextFloat() * 2.0f + 1.0f;   // 原始随机宽度 [1,3]
            // 长度变化周期从 1.5~4 秒 增加到 3~8 秒（速度减半）
            this.lengthSpeed = (float) (Math.PI * 2 / (3.0 + random.nextDouble() * 5.0));
            this.lengthPhaseOffset = (float) (random.nextDouble() * Math.PI * 2);
            // 颜色相位偏移随机，使各锥体颜色变化不同步但都很慢
            this.colorPhaseOffset = (float) (random.nextDouble() * Math.PI * 2);
        }
    }

    // 根据时间因子计算当前颜色（蓝 <-> 绿 正弦插值）
    private static float[] getCurrentColor(float timeSec, float phaseOffset) {
        // 完整蓝->绿->蓝循环周期 8 秒
        double omega = 2 * Math.PI / 8.0;  // 0.785 rad/s
        double blend = (Math.sin(omega * timeSec + phaseOffset) + 1) / 2.0;
        float r = 0;
        float g = (float) blend;
        float b = (float) (1.0 - blend);
        return new float[]{r, g, b};
    }

    public void rendereffect(PoseStack poseStack, MultiBufferSource buffer, float partialTicks, int tickCount, float scale) {
        if (states == null) {
            states = new ArrayList<>(30);
            Random rand = new Random(432L);
            for (int i = 0; i < 30; i++) {
                states.add(new PyramidState(rand));
            }
        }

        poseStack.pushPose();
        VertexConsumer vertexConsumer = buffer.getBuffer(RenderType.lightning());
        float timeSec = (tickCount + partialTicks) / 20.0f;

        for (int i = 0; i < 30; ++i) {
            PyramidState state = states.get(i);

            poseStack.pushPose();
            float speed = (i + 1) * 0.1f * 0.3f;
            float offsetX = i * 50.0f;
            float offsetY = i * 80.0f;
            float offsetZ = i * 30.0f;
            float angleX = (timeSec * 20 * speed + offsetX) % 360.0f;
            float angleY = (timeSec * 20 * speed + offsetY) % 360.0f;
            float angleZ = (timeSec * 20 * speed + offsetZ) % 360.0f;
            poseStack.mulPose(Axis.XP.rotationDegrees(angleX));
            poseStack.mulPose(Axis.YP.rotationDegrees(angleY));
            poseStack.mulPose(Axis.ZP.rotationDegrees(angleZ));
            float baseMinLen = 5.0f;
            float baseMaxLen = 25.0f;
            float lenFactor = (float) ((Math.sin(timeSec * state.lengthSpeed + state.lengthPhaseOffset) + 1) / 2.0);
            float baseLength = baseMinLen + (baseMaxLen - baseMinLen) * lenFactor;
            float length = baseLength / scale;

            // 宽度使用存储的随机基础值
            float width = state.widthBase / scale;

            // ----- 动态颜色：蓝 <-> 绿 正弦循环，每个锥体独立相位偏移，速度慢（周期8秒）-----
            float[] color = getCurrentColor(timeSec, state.colorPhaseOffset);
            float r = color[0], g = color[1], b = color[2];

            Matrix4f matrix = poseStack.last().pose();

            // 绘制金字塔（传入四个相同的颜色）
            drawPyramid(vertexConsumer, matrix, length, width,
                    r, g, b,
                    r, g, b,
                    r, g, b,
                    r, g, b);

            poseStack.popPose();
        }

        poseStack.popPose();
    }

    @Unique
    private static void drawPyramid(VertexConsumer consumer, Matrix4f matrix, float length, float width,
                                    float r1, float g1, float b1,
                                    float r2, float g2, float b2,
                                    float r3, float g3, float b3,
                                    float r4, float g4, float b4) {
        float halfWidth = width * 0.5f;
        float tipAlpha = 0.8f;
        float baseAlpha = 0.1f;

        // 锥尖到四个底边顶点的四个三角形面
        addVertex(consumer, matrix, 0, 0, 0, r1, g1, b1, tipAlpha);
        addVertex(consumer, matrix, -halfWidth, length, -halfWidth, r2, g2, b2, baseAlpha);
        addVertex(consumer, matrix, halfWidth, length, -halfWidth, r3, g3, b3, baseAlpha);

        addVertex(consumer, matrix, 0, 0, 0, r1, g1, b1, tipAlpha);
        addVertex(consumer, matrix, halfWidth, length, -halfWidth, r3, g3, b3, baseAlpha);
        addVertex(consumer, matrix, halfWidth, length, halfWidth, r4, g4, b4, baseAlpha);

        addVertex(consumer, matrix, 0, 0, 0, r1, g1, b1, tipAlpha);
        addVertex(consumer, matrix, halfWidth, length, halfWidth, r4, g4, b4, baseAlpha);
        addVertex(consumer, matrix, -halfWidth, length, halfWidth, r2, g2, b2, baseAlpha);

        addVertex(consumer, matrix, 0, 0, 0, r1, g1, b1, tipAlpha);
        addVertex(consumer, matrix, -halfWidth, length, halfWidth, r2, g2, b2, baseAlpha);
        addVertex(consumer, matrix, -halfWidth, length, -halfWidth, r3, g3, b3, baseAlpha);

        // 底面两个三角形
        addVertex(consumer, matrix, -halfWidth, length, -halfWidth, r2, g2, b2, baseAlpha);
        addVertex(consumer, matrix, halfWidth, length, halfWidth, r4, g4, b4, baseAlpha);
        addVertex(consumer, matrix, halfWidth, length, -halfWidth, r3, g3, b3, baseAlpha);

        addVertex(consumer, matrix, -halfWidth, length, -halfWidth, r2, g2, b2, baseAlpha);
        addVertex(consumer, matrix, -halfWidth, length, halfWidth, r3, g3, b3, baseAlpha);
        addVertex(consumer, matrix, halfWidth, length, halfWidth, r4, g4, b4, baseAlpha);
    }

    @Unique
    private static void addVertex(VertexConsumer consumer, Matrix4f matrix, float x, float y, float z,
                                  float r, float g, float b, float a) {
        consumer.vertex(matrix, x, y, z).color(r, g, b, a).endVertex();
    }
}
