package com.lx.loveofszh.client.render.cosmic;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import org.joml.Matrix4f;

/**
 * 自定义悬停背景效果
 * 当鼠标悬停在LOS剑上时，渲染全屏扇形光束背景 + 中央旋转剑模型 + 彩虹渐变文字
 */
public class LOSScreenEffect {

    private static boolean active = false;
    private static long startTime = 0;
    private static ItemStack hoveredStack = ItemStack.EMPTY;

    public static void setActive(boolean active) {
        if (active && !LOSScreenEffect.active) {
            startTime = System.currentTimeMillis();
        }
        LOSScreenEffect.active = active;
    }

    public static void setHoveredStack(ItemStack stack) {
        hoveredStack = stack != null ? stack : ItemStack.EMPTY;
    }

    public static boolean isActive() {
        return active;
    }

    /**
     * 渲染全屏特效
     */
    public static void render(GuiGraphics guiGraphics, int screenWidth, int screenHeight) {
        if (!active) return;

        Minecraft mc = Minecraft.getInstance();
        long elapsed = System.currentTimeMillis() - startTime;
        float fadeIn = Math.min(1.0F, elapsed / 300.0F);

        float centerX = screenWidth / 2.0F;
        float centerY = screenHeight / 2.0F;

        // 1. 渲染扇形光束背景
        renderSectorBeams(guiGraphics, centerX, centerY, screenWidth, screenHeight, fadeIn, elapsed);

        // 2. 渲染中央旋转剑模型
        renderRotatingSword(guiGraphics, mc, centerX, centerY, fadeIn, elapsed, screenHeight);

        // 3. 渲染彩虹渐变文字
        renderRainbowText(guiGraphics, mc, centerX, centerY, fadeIn, elapsed);
    }

    /**
     * 渲染扇形光束背景：14条彩色三角形光束从中心辐射，填满全屏
     */
    private static void renderSectorBeams(GuiGraphics guiGraphics, float centerX, float centerY,
                                           int screenWidth, int screenHeight, float fadeIn, long elapsed) {
        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();

        Matrix4f matrix = poseStack.last().pose();
        VertexConsumer consumer = guiGraphics.bufferSource().getBuffer(LOSRenderTypes.SCREEN_OVERLAY);

        int beamCount = 14;
        // 光束长度取屏幕对角线的一半，确保填满全屏
        float beamLength = (float) Math.sqrt(screenWidth * screenWidth + screenHeight * screenHeight) * 0.6F;

        for (int i = 0; i < beamCount; i++) {
            float angle0 = (float) (2.0 * Math.PI * i / beamCount);
            float angle1 = (float) (2.0 * Math.PI * (i + 1) / beamCount);

            // 每条光束一个彩虹色（围绕色环分布）
            float hue = (float) i / beamCount;
            // 随时间整体缓慢旋转色相
            hue = (hue + (elapsed % 20000L) / 20000.0F) % 1.0F;

            float[] rgb = hsbToRgb(hue, 0.6F, 0.9F);
            float alpha = 0.35F * fadeIn;

            // 三角形：中心点 + 两个远端点
            float x0 = centerX + beamLength * (float) Math.cos(angle0);
            float y0 = centerY + beamLength * (float) Math.sin(angle0);
            float x1 = centerX + beamLength * (float) Math.cos(angle1);
            float y1 = centerY + beamLength * (float) Math.sin(angle1);

            consumer.vertex(matrix, centerX, centerY, 0).color(rgb[0], rgb[1], rgb[2], alpha).endVertex();
            consumer.vertex(matrix, x0, y0, 0).color(rgb[0], rgb[1], rgb[2], alpha * 0.6F).endVertex();
            consumer.vertex(matrix, x1, y1, 0).color(rgb[0], rgb[1], rgb[2], alpha * 0.6F).endVertex();
        }

        guiGraphics.bufferSource().endBatch(LOSRenderTypes.SCREEN_OVERLAY);
        poseStack.popPose();
    }

    /**
     * 渲染中央旋转剑模型（原始BakedModel，横向360°旋转）
     */
    private static void renderRotatingSword(GuiGraphics guiGraphics, Minecraft mc, float centerX, float centerY,
                                             float fadeIn, long elapsed, int screenHeight) {
        if (hoveredStack.isEmpty()) return;

        ItemRenderer itemRenderer = mc.getItemRenderer();

        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();

        // 平移到屏幕中心偏上位置
        poseStack.translate(centerX, centerY - screenHeight * 0.08F, 200.0F);

        // 横向360°旋转（4秒一圈）
        float rotation = (elapsed % 4000L) / 4000.0F * 360.0F;
        poseStack.mulPose(Axis.YP.rotationDegrees(rotation));

        // 大尺寸缩放：剑模型占屏幕高度约1/3
        // 标准物品渲染是16x16像素，放大到 screenHeight/3 约需 scale = screenHeight / 48
        float scale = screenHeight / 48.0F;
        poseStack.scale(scale, scale, scale);

        // 渲染物品模型
        itemRenderer.renderStatic(hoveredStack, ItemDisplayContext.GUI, 15728880, 0,
                poseStack, guiGraphics.bufferSource(), mc.level, 0);

        poseStack.popPose();
    }

    /**
     * 渲染大号彩虹渐变文字（"Love OF Szh"）
     */
    private static void renderRainbowText(GuiGraphics guiGraphics, Minecraft mc, float centerX, float centerY,
                                           float fadeIn, long elapsed) {
        String text = "Love OF Szh";
        int textWidth = mc.font.width(text);

        int x = (int) centerX - textWidth / 2;
        int y = (int) centerY + 60;

        // 彩虹色随时间循环
        float hue = (elapsed % 3000L) / 3000.0F;
        float[] rgb = hsbToRgb(hue, 1.0F, 1.0F);
        int color = ((int) (255 * fadeIn) << 24)
                | ((int) (255 * rgb[0]) << 16)
                | ((int) (255 * rgb[1]) << 8)
                | (int) (255 * rgb[2]);

        // 多层阴影模拟发光
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                if (dx == 0 && dy == 0) continue;
                float shadowAlpha = 0.3F * fadeIn;
                int shadowColor = ((int) (255 * shadowAlpha) << 24)
                        | ((int) (255 * rgb[0]) << 16)
                        | ((int) (255 * rgb[1]) << 8)
                        | (int) (255 * rgb[2]);
                guiGraphics.drawString(mc.font, text, x + dx, y + dy, shadowColor, false);
            }
        }

        // 主文字
        guiGraphics.drawString(mc.font, text, x, y, color, false);

        // 白色高光
        int highlightColor = ((int) (255 * fadeIn * 0.4F) << 24) | 0xFFFFFF;
        guiGraphics.drawString(mc.font, text, x, y, highlightColor, false);
    }

    private static float[] hsbToRgb(float hue, float saturation, float brightness) {
        float r, g, b;
        if (saturation == 0) {
            r = g = b = brightness;
        } else {
            float h = (hue - (float) Math.floor(hue)) * 6.0F;
            float f = h - (float) Math.floor(h);
            float p = brightness * (1.0F - saturation);
            float q = brightness * (1.0F - saturation * f);
            float t = brightness * (1.0F - saturation * (1.0F - f));
            switch ((int) h) {
                case 0: r = brightness; g = t; b = p; break;
                case 1: r = q; g = brightness; b = p; break;
                case 2: r = p; g = brightness; b = t; break;
                case 3: r = p; g = q; b = brightness; break;
                case 4: r = t; g = p; b = brightness; break;
                default: r = brightness; g = p; b = q; break;
            }
        }
        return new float[]{r, g, b};
    }
}
