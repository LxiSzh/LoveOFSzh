package com.lx.loveofszh.client.render.cosmic;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import org.joml.Matrix4f;

/**
 * 自定义悬停背景效果
 * 当鼠标悬停在LOS剑上时，渲染全屏扇形光束背景 + 中央散发光环/五角星 + 旋转剑模型 + 彩虹渐变文字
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
     * 渲染中央效果（不再绘制额外放大的剑模型和文字）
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

        // 2. 渲染中央散发效果（五角星+光环+星空，放大版）
        renderCenterAura(guiGraphics, mc, centerX, centerY, screenHeight, fadeIn);

        // 中央放大剑模型和附加文字不在 tooltip 中绘制，避免与背包内原始小图标重复。
    }

    /**
     * 渲染EOP风格星芒爆发光束：20条彩色光束从中心辐射，光束间留暗区形成星芒感，
     * 由中心向外逐渐变淡融入暗背景
     */
    private static void renderSectorBeams(GuiGraphics guiGraphics, float centerX, float centerY,
                                          int screenWidth, int screenHeight, float fadeIn, long elapsed) {
        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();

        Matrix4f matrix = poseStack.last().pose();
        VertexConsumer consumer = guiGraphics.bufferSource().getBuffer(LOSRenderTypes.SCREEN_OVERLAY);

        int beamCount = 20;
        // 每条光束只占角度范围的75%，留25%暗区形成星芒感
        float beamFillRatio = 0.75F;
        float beamLength = (float) Math.sqrt(screenWidth * screenWidth + screenHeight * screenHeight) * 0.6F;

        for (int i = 0; i < beamCount; i++) {
            float baseAngle = (float) (2.0 * Math.PI * i / beamCount);
            float beamWidth = (float) (2.0 * Math.PI / beamCount * beamFillRatio);
            float angle0 = baseAngle;
            float angle1 = baseAngle + beamWidth;

            float hue = (float) i / beamCount;
            hue = (hue + (elapsed % 20000L) / 20000.0F) % 1.0F;

            float[] rgb = hsbToRgb(hue, 0.7F, 1.0F);
            // 中心高alpha，边缘低alpha（由中心向外变淡）
            float centerAlpha = 0.5F * fadeIn;
            float edgeAlpha = 0.08F * fadeIn;

            float x0 = centerX + beamLength * (float) Math.cos(angle0);
            float y0 = centerY + beamLength * (float) Math.sin(angle0);
            float x1 = centerX + beamLength * (float) Math.cos(angle1);
            float y1 = centerY + beamLength * (float) Math.sin(angle1);

            consumer.vertex(matrix, centerX, centerY, 0).color(rgb[0], rgb[1], rgb[2], centerAlpha).endVertex();
            consumer.vertex(matrix, x0, y0, 0).color(rgb[0], rgb[1], rgb[2], edgeAlpha).endVertex();
            consumer.vertex(matrix, x1, y1, 0).color(rgb[0], rgb[1], rgb[2], edgeAlpha).endVertex();
        }

        guiGraphics.bufferSource().endBatch(LOSRenderTypes.SCREEN_OVERLAY);
        poseStack.popPose();
    }

    /**
     * 渲染中央散发效果（只保留光环，去掉五角星）
     */
    private static void renderCenterAura(GuiGraphics guiGraphics, Minecraft mc, float centerX, float centerY,
                                         int screenHeight, float fadeIn) {
        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();

        // 平移到屏幕中心
        poseStack.translate(centerX, centerY, 150.0F);

        // 缩放：放大圆盘光芒
        float scale = screenHeight / 4.4F;
        poseStack.scale(scale, scale, scale);

        // 抵消 LoveOFSzhSwordBGRender 内部的 translate(0.5, 0.5)
        poseStack.translate(-0.5F, -0.5F, 0.0F);

        // 只渲染圆盘光环（去掉五角星和五角星星空）
        LoveOFSzhSwordBGRender.renderGlow(poseStack, guiGraphics.bufferSource());

        // 刷新缓冲区
        guiGraphics.bufferSource().endBatch(LOSRenderTypes.GUI_NO_DEPTH);

        poseStack.popPose();
    }

    /**
     * 渲染中央旋转剑模型（原始BakedModel，横向360°旋转）+ 炫彩描边
     */
    private static void renderRotatingSword(GuiGraphics guiGraphics, Minecraft mc, float centerX, float centerY,
                                            float fadeIn, long elapsed, int screenHeight) {
        if (hoveredStack.isEmpty()) return;

        ItemRenderer itemRenderer = mc.getItemRenderer();
        BakedModel model = itemRenderer.getModel(hoveredStack, mc.level, mc.player, 0);

        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();

        // 平移到屏幕正中心
        poseStack.translate(centerX, centerY, 200.0F);

        // 横向360°旋转（4秒一圈）
        float rotation = (elapsed % 4000L) / 4000.0F * 360.0F;
        poseStack.mulPose(Axis.YP.rotationDegrees(rotation));

        // 大幅缩放：再放大4倍（screenHeight/2）
        // 翻转Y轴修正倒立
        float scale = screenHeight / 2.0F;
        poseStack.scale(scale, -scale, scale);

        // 应用模型变换（GUI上下文的translation/rotation/scale）
        model.getTransforms().getTransform(ItemDisplayContext.GUI).apply(false, poseStack);

        // 模型居中：顶点范围[0,1]，平移(-0.5,-0.5,-0.5)使中心在原点
        poseStack.translate(-0.5F, -0.5F, -0.5F);

        // 手动渲染模型（不调用renderStatic，避免重复应用变换）
        for (BakedModel passModel : model.getRenderPasses(hoveredStack, true)) {
            for (net.minecraft.client.renderer.RenderType renderType : passModel.getRenderTypes(hoveredStack, true)) {
                itemRenderer.renderModelLists(passModel, hoveredStack, 15728880, 0,
                        poseStack, guiGraphics.bufferSource().getBuffer(renderType));
            }
        }

        // endBatch所有缓冲区，确保模型先渲染到深度缓冲
        guiGraphics.bufferSource().endBatch();

        poseStack.popPose();
    }

    /**
     * 渲染大号彩虹渐变文字（"Love OF Szh"），位于剑下方
     */
    private static void renderRainbowText(GuiGraphics guiGraphics, Minecraft mc, float centerX, float centerY,
                                          int screenHeight, float fadeIn, long elapsed) {
        String text = "Love OF Szh";

        // 大号字体：用矩阵缩放放大文字（4倍）
        float textScale = 4.0F;
        int totalWidth = (int) (mc.font.width(text) * textScale);

        // 文字位置：屏幕中心下方（剑模型下方）
        int startX = (int) (centerX - totalWidth / 2.0F);
        int startY = (int) (centerY + screenHeight * 0.22F);

        // 彩虹基色随时间循环
        float hue = (elapsed % 3000L) / 3000.0F;

        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();
        poseStack.translate(startX, startY, 0);
        poseStack.scale(textScale, textScale, 1.0F);

        // 逐字符渲染，每个字符不同彩虹色（炫彩渐变）
        int charX = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            float charHue = (hue + (float) i / text.length()) % 1.0F;
            float[] rgb = hsbToRgb(charHue, 1.0F, 1.0F);
            int charColor = ((int) (255 * fadeIn) << 24)
                    | ((int) (255 * rgb[0]) << 16)
                    | ((int) (255 * rgb[1]) << 8)
                    | (int) (255 * rgb[2]);
            String charStr = String.valueOf(c);
            guiGraphics.drawString(mc.font, charStr, charX, 0, charColor, false);
            charX += mc.font.width(charStr);
        }

        poseStack.popPose();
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
                case 0:
                    r = brightness;
                    g = t;
                    b = p;
                    break;
                case 1:
                    r = q;
                    g = brightness;
                    b = p;
                    break;
                case 2:
                    r = p;
                    g = brightness;
                    b = t;
                    break;
                case 3:
                    r = p;
                    g = q;
                    b = brightness;
                    break;
                case 4:
                    r = t;
                    g = p;
                    b = brightness;
                    break;
                default:
                    r = brightness;
                    g = p;
                    b = q;
                    break;
            }
        }
        return new float[]{r, g, b};
    }
}
