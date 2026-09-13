package com.lx.loveofszh.client.render.cosmic;

import com.lx.loveofszh.client.render.postprocess.LOSMaskRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;

import java.util.List;

public class LoveOFSzhSwordBGRender {
    private static final float STAR_RADIUS = 1.1F;
    private static final float LINE_WIDTH = 0.088F;
    private static final long ROTATION_PERIOD_MS = 6667L;
    private static final long COLOR_CYCLE_MS = 5000L;
    private static final float ALPHA = 0.45F;
    private static final int GLOW_SEGMENTS = 128;
    private static final float GLOW_RADIUS = 0.85F;
    private static final float GLOW_ALPHA_CENTER = 0.35F;
    private static final long GLOW_ROTATION_PERIOD_MS = 3000L;
    private static final int GLOW_RINGS = 8;
    private static final float EFFECT_Z = 0.55F;

    public static boolean render(PoseStack poseStack, MultiBufferSource bufferSource, ItemDisplayContext context) {
        if (context != ItemDisplayContext.FIXED && context != ItemDisplayContext.GUI) {
            return false;
        }
        long time = System.currentTimeMillis();
        float rotationAngle = (time % ROTATION_PERIOD_MS) / (float) ROTATION_PERIOD_MS * 360.0F;
        float hue = (time % COLOR_CYCLE_MS) / (float) COLOR_CYCLE_MS;
        poseStack.pushPose();
        try {
            poseStack.translate(0.5F, 0.5F, EFFECT_Z);
            poseStack.mulPose(Axis.ZP.rotationDegrees(rotationAngle));
            VertexConsumer consumer = bufferSource.getBuffer(LOSRenderTypes.GUI_NO_DEPTH);
            Matrix4f matrix = poseStack.last().pose();
            List<LOSMaskRenderer.ColorVertex> quadSource = LOSMaskRenderer.colorVertices();
            List<LOSMaskRenderer.ColorVertex> triangleSource = LOSMaskRenderer.colorVertices();
            drawPentagramOutline(consumer, quadSource, triangleSource, matrix, STAR_RADIUS, LINE_WIDTH, hue);
            LOSMaskRenderer.recordColor(VertexFormat.Mode.QUADS, quadSource, matrix);
            LOSMaskRenderer.recordColor(VertexFormat.Mode.TRIANGLES, triangleSource, matrix);
        } finally {
            poseStack.popPose();
        }
        return true;
    }

    public static void renderGlow(PoseStack poseStack, MultiBufferSource bufferSource) {
        long time = System.currentTimeMillis();
        float hue = (time % COLOR_CYCLE_MS) / (float) COLOR_CYCLE_MS;
        List<LOSMaskRenderer.ColorVertex> sourceVertices = LOSMaskRenderer.colorVertices();
        drawGlowOutline(bufferSource, poseStack, hue, sourceVertices);
    }

    public static void renderCosmicPentagram(PoseStack poseStack, MultiBufferSource bufferSource,
                                             float u0, float v0, float u1, float v1, int light) {
        long time = System.currentTimeMillis();
        float rotationAngle = (time % ROTATION_PERIOD_MS) / (float) ROTATION_PERIOD_MS * 360.0F;
        poseStack.pushPose();
        try {
            poseStack.translate(0.5F, 0.5F, EFFECT_Z);
            poseStack.mulPose(Axis.ZP.rotationDegrees(rotationAngle));
            VertexConsumer consumer = bufferSource.getBuffer(LOSRenderTypes.COSMIC_PENTAGRAM_TYPE);
            Matrix4f mat = poseStack.last().pose();
            drawPentagramCosmic(consumer, mat, STAR_RADIUS, LINE_WIDTH, u0, v0, u1, v1, light);
        } finally {
            poseStack.popPose();
        }
    }

    private static void drawPentagramCosmic(VertexConsumer consumer, Matrix4f matrix, float r, float lineWidth,
                                            float u0, float v0, float u1, float v1, int light) {
        float[][] outerPoints = new float[5][2];
        for (int i = 0; i < 5; i++) {
            float angle = (float) (2.0 * Math.PI * i / 5.0 - Math.PI / 2.0);
            outerPoints[i] = new float[]{
                    r * (float) Math.cos(angle),
                    r * (float) Math.sin(angle)
            };
        }
        int[][] edges = {{0, 2}, {2, 4}, {4, 1}, {1, 3}, {3, 0}};
        for (int e = 0; e < edges.length; e++) {
            float[] a = outerPoints[edges[e][0]];
            float[] b = outerPoints[edges[e][1]];
            float dx = b[0] - a[0];
            float dy = b[1] - a[1];
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len < 0.0001F) continue;
            float nx = -dy / len * lineWidth;
            float ny = dx / len * lineWidth;
            consumer.vertex(matrix, a[0] + nx, a[1] + ny, 0.0F).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v0).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
            consumer.vertex(matrix, a[0] - nx, a[1] - ny, 0.0F).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v0).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
            consumer.vertex(matrix, b[0] - nx, b[1] - ny, 0.0F).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v1).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
            consumer.vertex(matrix, b[0] + nx, b[1] + ny, 0.0F).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v1).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
        }
        // 在每个尖角处绘制圆形，使尖角圆滑
        for (int i = 0; i < 5; i++) {
            float[] p = outerPoints[i];
            int segments = 12;
            for (int s = 0; s < segments; s++) {
                float a0 = (float) (2.0 * Math.PI * s / segments);
                float a1 = (float) (2.0 * Math.PI * (s + 1) / segments);
                consumer.vertex(matrix, p[0], p[1], 0.0F).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v0).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
                consumer.vertex(matrix, p[0] + lineWidth * (float) Math.cos(a0), p[1] + lineWidth * (float) Math.sin(a0), 0.0F).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v0).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
                consumer.vertex(matrix, p[0] + lineWidth * (float) Math.cos(a1), p[1] + lineWidth * (float) Math.sin(a1), 0.0F).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v1).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
            }
        }
    }

    private static void drawPentagramOutline(VertexConsumer consumer,
                                             List<LOSMaskRenderer.ColorVertex> quadSource,
                                             List<LOSMaskRenderer.ColorVertex> triangleSource,
                                             Matrix4f matrix, float r, float lineWidth, float hue) {
        float[][] outerPoints = new float[5][2];
        for (int i = 0; i < 5; i++) {
            float angle = (float) (2.0 * Math.PI * i / 5.0 - Math.PI / 2.0);
            outerPoints[i] = new float[]{
                    r * (float) Math.cos(angle),
                    r * (float) Math.sin(angle)
            };
        }
        int[][] edges = {{0, 2}, {2, 4}, {4, 1}, {1, 3}, {3, 0}};
        float[] rainbowHues = {0.0F, 0.14F, 0.28F, 0.43F, 0.57F, 0.71F, 0.86F};
        for (int e = 0; e < edges.length; e++) {
            float[] a = outerPoints[edges[e][0]];
            float[] b = outerPoints[edges[e][1]];
            float dx = b[0] - a[0];
            float dy = b[1] - a[1];
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len < 0.0001F) continue;
            float nx = -dy / len * lineWidth;
            float ny = dx / len * lineWidth;
            float hueStart = (hue + rainbowHues[e]) % 1.0F;
            float hueEnd = (hue + rainbowHues[e + 1]) % 1.0F;
            float[] rgbStart = hsbToRgb(hueStart, 1.0F, 1.0F);
            float[] rgbEnd = hsbToRgb(hueEnd, 1.0F, 1.0F);
            emitColor(consumer, quadSource, matrix, a[0] + nx, a[1] + ny, 0.0F, rgbStart, ALPHA);
            emitColor(consumer, quadSource, matrix, a[0] - nx, a[1] - ny, 0.0F, rgbStart, ALPHA);
            emitColor(consumer, quadSource, matrix, b[0] - nx, b[1] - ny, 0.0F, rgbEnd, ALPHA);
            emitColor(consumer, quadSource, matrix, b[0] + nx, b[1] + ny, 0.0F, rgbEnd, ALPHA);
        }
        // 在每个尖角处绘制圆形，使尖角圆滑
        for (int i = 0; i < 5; i++) {
            float[] p = outerPoints[i];
            float capHue = (hue + rainbowHues[i]) % 1.0F;
            float[] capRgb = hsbToRgb(capHue, 1.0F, 1.0F);
            int segments = 12;
            for (int s = 0; s < segments; s++) {
                float a0 = (float) (2.0 * Math.PI * s / segments);
                float a1 = (float) (2.0 * Math.PI * (s + 1) / segments);
                emitColor(consumer, triangleSource, matrix, p[0], p[1], 0.0F, capRgb, ALPHA);
                emitColor(consumer, triangleSource, matrix, p[0] + lineWidth * (float) Math.cos(a0), p[1] + lineWidth * (float) Math.sin(a0), 0.0F, capRgb, ALPHA);
                emitColor(consumer, triangleSource, matrix, p[0] + lineWidth * (float) Math.cos(a1), p[1] + lineWidth * (float) Math.sin(a1), 0.0F, capRgb, ALPHA);
            }
        }
    }

    private static void emitColor(VertexConsumer consumer, List<LOSMaskRenderer.ColorVertex> sourceVertices,
                                  Matrix4f matrix, float x, float y, float z, float[] rgb, float alpha) {
        consumer.vertex(matrix, x, y, z).color(rgb[0], rgb[1], rgb[2], alpha).endVertex();
        LOSMaskRenderer.addColorVertex(sourceVertices, x, y, z, rgb[0], rgb[1], rgb[2], alpha);
    }

    private static float[] hsbToRgb(float hue, float saturation, float brightness) {
        int r = 0, g = 0, b = 0;
        if (saturation == 0) {
            r = g = b = (int) (brightness * 255.0F + 0.5F);
        } else {
            float h = (hue - (float) Math.floor(hue)) * 6.0F;
            float f = h - (float) Math.floor(h);
            float p = brightness * (1.0F - saturation);
            float q = brightness * (1.0F - saturation * f);
            float t = brightness * (1.0F - saturation * (1.0F - f));
            switch ((int) h) {
                case 0:
                    r = (int) (brightness * 255.0F + 0.5F);
                    g = (int) (t * 255.0F + 0.5F);
                    b = (int) (p * 255.0F + 0.5F);
                    break;
                case 1:
                    r = (int) (q * 255.0F + 0.5F);
                    g = (int) (brightness * 255.0F + 0.5F);
                    b = (int) (p * 255.0F + 0.5F);
                    break;
                case 2:
                    r = (int) (p * 255.0F + 0.5F);
                    g = (int) (brightness * 255.0F + 0.5F);
                    b = (int) (t * 255.0F + 0.5F);
                    break;
                case 3:
                    r = (int) (p * 255.0F + 0.5F);
                    g = (int) (q * 255.0F + 0.5F);
                    b = (int) (brightness * 255.0F + 0.5F);
                    break;
                case 4:
                    r = (int) (t * 255.0F + 0.5F);
                    g = (int) (p * 255.0F + 0.5F);
                    b = (int) (brightness * 255.0F + 0.5F);
                    break;
                case 5:
                    r = (int) (brightness * 255.0F + 0.5F);
                    g = (int) (p * 255.0F + 0.5F);
                    b = (int) (q * 255.0F + 0.5F);
                    break;
            }
        }
        return new float[]{r / 255.0F, g / 255.0F, b / 255.0F};
    }

    private static void drawGlowOutline(MultiBufferSource bufferSource, PoseStack poseStack, float hue,
                                        List<LOSMaskRenderer.ColorVertex> sourceVertices) {
        long time = System.currentTimeMillis();
        float rotOffset = (time % GLOW_ROTATION_PERIOD_MS) / (float) GLOW_ROTATION_PERIOD_MS * 360.0F;
        poseStack.pushPose();
        try {
            poseStack.translate(0.5F, 0.5F, EFFECT_Z);
            poseStack.mulPose(Axis.ZP.rotationDegrees(rotOffset));
            VertexConsumer consumer = bufferSource.getBuffer(LOSRenderTypes.GUI_NO_DEPTH);
            Matrix4f matrix = poseStack.last().pose();
            float[] ringAlphas = new float[GLOW_RINGS + 1];
            float[] ringRadii = new float[GLOW_RINGS + 1];
            for (int r = 0; r <= GLOW_RINGS; r++) {
                float t = (float) r / GLOW_RINGS;
                ringRadii[r] = GLOW_RADIUS * t;
                ringAlphas[r] = GLOW_ALPHA_CENTER * (float) Math.cos(t * Math.PI / 2.0);
            }
            for (int r = 0; r < GLOW_RINGS; r++) {
                float rIn = ringRadii[r];
                float rOut = ringRadii[r + 1];
                float aIn = ringAlphas[r];
                float aOut = ringAlphas[r + 1];
                for (int i = 0; i < GLOW_SEGMENTS; i++) {
                    float a0 = (float) (2.0 * Math.PI * i / GLOW_SEGMENTS);
                    float a1 = (float) (2.0 * Math.PI * (i + 1) / GLOW_SEGMENTS);
                    float hue0 = (hue + (float) i / GLOW_SEGMENTS) % 1.0F;
                    float hue1 = (hue + (float) (i + 1) / GLOW_SEGMENTS) % 1.0F;
                    float[] rgb0 = hsbToRgb(hue0, 1.0F, 1.0F);
                    float[] rgb1 = hsbToRgb(hue1, 1.0F, 1.0F);
                    float ix0 = rIn * (float) Math.cos(a0);
                    float iy0 = rIn * (float) Math.sin(a0);
                    float ix1 = rIn * (float) Math.cos(a1);
                    float iy1 = rIn * (float) Math.sin(a1);
                    float ox0 = rOut * (float) Math.cos(a0);
                    float oy0 = rOut * (float) Math.sin(a0);
                    float ox1 = rOut * (float) Math.cos(a1);
                    float oy1 = rOut * (float) Math.sin(a1);
                    emitColor(consumer, sourceVertices, matrix, ix0, iy0, 0.0F, rgb0, aIn);
                    emitColor(consumer, sourceVertices, matrix, ox0, oy0, 0.0F, rgb0, aOut);
                    emitColor(consumer, sourceVertices, matrix, ox1, oy1, 0.0F, rgb1, aOut);
                    emitColor(consumer, sourceVertices, matrix, ix1, iy1, 0.0F, rgb1, aIn);
                }
            }
            LOSMaskRenderer.recordColor(VertexFormat.Mode.QUADS, sourceVertices, matrix);
        } finally {
            poseStack.popPose();
        }
    }
}