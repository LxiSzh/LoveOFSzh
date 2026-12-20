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


    public static void render(GuiGraphics guiGraphics, int screenWidth, int screenHeight) {
        if (!active) return;

        Minecraft mc = Minecraft.getInstance();
        long elapsed = System.currentTimeMillis() - startTime;
        float fadeIn = Math.min(1.0F, elapsed / 300.0F);

        float centerX = screenWidth / 2.0F;
        float centerY = screenHeight / 2.0F;


        renderSectorBeams(guiGraphics, centerX, centerY, screenWidth, screenHeight, fadeIn, elapsed);


        renderCenterAura(guiGraphics, mc, centerX, centerY, screenHeight, fadeIn);


    }


    private static void renderSectorBeams(GuiGraphics guiGraphics, float centerX, float centerY,
                                          int screenWidth, int screenHeight, float fadeIn, long elapsed) {
        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();

        Matrix4f matrix = poseStack.last().pose();
        VertexConsumer consumer = guiGraphics.bufferSource().getBuffer(LOSRenderTypes.SCREEN_OVERLAY);

        int beamCount = 20;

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


    private static void renderCenterAura(GuiGraphics guiGraphics, Minecraft mc, float centerX, float centerY,
                                         int screenHeight, float fadeIn) {
        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();


        poseStack.translate(centerX, centerY, 150.0F);


        float scale = screenHeight / 4.4F;
        poseStack.scale(scale, scale, scale);


        poseStack.translate(-0.5F, -0.5F, 0.0F);


        LoveOFSzhSwordBGRender.renderGlow(poseStack, guiGraphics.bufferSource());


        guiGraphics.bufferSource().endBatch(LOSRenderTypes.GUI_NO_DEPTH);

        poseStack.popPose();
    }


    private static void renderRotatingSword(GuiGraphics guiGraphics, Minecraft mc, float centerX, float centerY,
                                            float fadeIn, long elapsed, int screenHeight) {
        if (hoveredStack.isEmpty()) return;

        ItemRenderer itemRenderer = mc.getItemRenderer();
        BakedModel model = itemRenderer.getModel(hoveredStack, mc.level, mc.player, 0);

        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();


        poseStack.translate(centerX, centerY, 200.0F);


        float rotation = (elapsed % 4000L) / 4000.0F * 360.0F;
        poseStack.mulPose(Axis.YP.rotationDegrees(rotation));


        float scale = screenHeight / 2.0F;
        poseStack.scale(scale, -scale, scale);


        model.getTransforms().getTransform(ItemDisplayContext.GUI).apply(false, poseStack);


        poseStack.translate(-0.5F, -0.5F, -0.5F);


        for (BakedModel passModel : model.getRenderPasses(hoveredStack, true)) {
            for (net.minecraft.client.renderer.RenderType renderType : passModel.getRenderTypes(hoveredStack, true)) {
                itemRenderer.renderModelLists(passModel, hoveredStack, 15728880, 0,
                        poseStack, guiGraphics.bufferSource().getBuffer(renderType));
            }
        }


        guiGraphics.bufferSource().endBatch();

        poseStack.popPose();
    }


    private static void renderRainbowText(GuiGraphics guiGraphics, Minecraft mc, float centerX, float centerY,
                                          int screenHeight, float fadeIn, long elapsed) {
        String text = "Love OF Szh";


        float textScale = 4.0F;
        int totalWidth = (int) (mc.font.width(text) * textScale);


        int startX = (int) (centerX - totalWidth / 2.0F);
        int startY = (int) (centerY + screenHeight * 0.22F);


        float hue = (elapsed % 3000L) / 3000.0F;

        PoseStack poseStack = guiGraphics.pose();
        poseStack.pushPose();
        poseStack.translate(startX, startY, 0);
        poseStack.scale(textScale, textScale, 1.0F);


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
