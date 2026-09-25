package com.lx.loveofszh.client.render.cosmic;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;

/** Renders the LOS sword's full-screen animated tooltip. */
public final class LOSSwordTooltipRenderer {
    private LOSSwordTooltipRenderer() {
    }

    public static void render(GuiGraphics graphics, ItemStack stack) {
        Minecraft mc = Minecraft.getInstance();
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        float partialTick = mc.getFrameTime();

        graphics.pose().pushPose();
        try {
            graphics.pose().translate(0.0F, 0.0F, 600.0F);
            drawBlackhole(graphics, width, height, mc, partialTick);

            graphics.pose().pushPose();
            graphics.pose().translate(width * 0.5F, height * 0.47F, 80.0F);
            graphics.pose().scale(72.0F, -72.0F, 72.0F);
            MultiBufferSource.BufferSource buffers = graphics.bufferSource();
            ItemRenderer renderer = mc.getItemRenderer();
            renderer.renderStatic(stack, ItemDisplayContext.GUI, 0xF000F0, OverlayTexture.NO_OVERLAY,
                    graphics.pose(), buffers, (Level) mc.level, 0);
            buffers.endBatch();
            graphics.pose().popPose();

        } finally {
            graphics.pose().popPose();
        }
    }

    private static void drawBlackhole(GuiGraphics graphics, int width, int height, Minecraft mc, float partialTick) {
        if (LOSShaders.blackholeShader == null) {
            graphics.fill(0, 0, width, height, 0xE8100818);
            return;
        }
        var gameTime = LOSShaders.blackholeShader.getUniform("GameTime");
        if (gameTime != null) {
            float ticks = (mc.level == null ? 0.0F : mc.level.getGameTime()) + partialTick;
            gameTime.set(ticks / 24000.0F);
        }
        RenderSystem.enableBlend();
        RenderSystem.disableCull();
        RenderSystem.disableDepthTest();
        RenderSystem.setShader(() -> LOSShaders.blackholeShader);
        Matrix4f matrix = graphics.pose().last().pose();
        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        float aspect = (float) width / (float) Math.max(1, height);
        float u0 = aspect < 1.0F ? (1.0F - aspect) * 0.5F : 0.0F;
        float u1 = aspect < 1.0F ? 1.0F - u0 : 1.0F;
        float v0 = aspect > 1.0F ? (1.0F - 1.0F / aspect) * 0.5F : 0.0F;
        float v1 = aspect > 1.0F ? 1.0F - v0 : 1.0F;
        buffer.vertex(matrix, 0.0F, 0.0F, 0.0F).uv(u0, v1).endVertex();
        buffer.vertex(matrix, 0.0F, height, 0.0F).uv(u0, v0).endVertex();
        buffer.vertex(matrix, width, height, 0.0F).uv(u1, v0).endVertex();
        buffer.vertex(matrix, width, 0.0F, 0.0F).uv(u1, v1).endVertex();
        BufferUploader.drawWithShader(buffer.end());
        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();
    }
}
