package com.lx.loveofszh.client.render.cosmic;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

public class LOSBakedModelCosmic extends LOSBakedModelRenderer {

    private final ResourceLocation maskTexture;

    public LOSBakedModelCosmic(BakedModel bakedModel, ResourceLocation maskTexture) {
        super(bakedModel);
        this.maskTexture = maskTexture;
    }

    @Override
    public void render(ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack poseStack, MultiBufferSource multiBufferSource, int packedLight, int packedOverlay, BakedModel model) {
        Minecraft mc = Minecraft.getInstance();
        ItemRenderer itemRenderer = mc.getItemRenderer();
        TextureAtlas textureAtlas = mc.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS);

        boolean isGui = context == ItemDisplayContext.GUI || context == ItemDisplayContext.FIXED;

        boolean hasShader = LOSShaders.cosmicShader != null && LOSShaders.timeUniform != null && LOSShaders.cosmicuvsUniform != null
                && LOSShaders.opacityUniform != null && LOSShaders.yawUniform != null && LOSShaders.pitchUniform != null
                && LOSShaders.externalScaleUniform != null;

        // 设置 cosmic shader uniforms
        if (hasShader) {
            float yaw = 0.0F;
            float pitch = 0.0F;
            float scale = 1.0F;

            if (LOSShaders.cosmicInventoryRender || context == ItemDisplayContext.GUI) {
                scale = 100.0F;
            } else {
                yaw = (float) ((mc.player.getYRot() * 2.0F) * Math.PI / 360.0D);
                pitch = -((float) ((mc.player.getXRot() * 2.0F) * Math.PI / 360.0D));
            }

            if (mc.level != null) {
                LOSShaders.timeUniform.set(mc.level.getGameTime() % Integer.MAX_VALUE);
            }
            LOSShaders.yawUniform.set(yaw);
            LOSShaders.pitchUniform.set(pitch);
            LOSShaders.externalScaleUniform.set(scale);
            LOSShaders.opacityUniform.set(1.0F);
            LOSShaders.cosmicuvsUniform.set(LOSShaders.COSMIC_UVS);
        }

        // GUI 特效层：五角星 → 光芒 → cosmic pentagram
        if (isGui) {
            LoveOFSzhSwordBGRender.render(poseStack, multiBufferSource, context);
            LoveOFSzhSwordBGRender.renderGlow(poseStack, multiBufferSource);

            if (hasShader) {
                TextureAtlasSprite whiteSprite = LOSShaders.WHITE_SPRITE;
                if (whiteSprite == null) {
                    whiteSprite = mc.getTextureAtlas(InventoryMenu.BLOCK_ATLAS)
                            .apply(ResourceLocation.tryBuild("loveofszh", "misc/white"));
                }
                float u0 = whiteSprite.getU0();
                float v0 = whiteSprite.getV0();
                float u1 = whiteSprite.getU1();
                float v1 = whiteSprite.getV1();

                // 彩色50%星空50%
                LOSShaders.opacityUniform.set(0.5F);
                LoveOFSzhSwordBGRender.renderCosmicPentagram(poseStack, multiBufferSource, u0, v0, u1, v1, packedLight);
                if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
                    ((MultiBufferSource.BufferSource) multiBufferSource).endBatch(LOSRenderTypes.COSMIC_PENTAGRAM_TYPE);
                }
                LOSShaders.opacityUniform.set(1.0F);
            }
        }

        // 剑模型
        for (BakedModel passModel : model.getRenderPasses(stack, true)) {
            for (RenderType renderType : passModel.getRenderTypes(stack, true)) {
                itemRenderer.renderModelLists(passModel, stack, packedLight, packedOverlay, poseStack, multiBufferSource.getBuffer(renderType));
            }
        }

        // 刷新剑模型缓冲区
        if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
            ((MultiBufferSource.BufferSource) multiBufferSource).endBatch();
        }

        // 剑身彩虹描边（仅第一人称/第三人称，不在GUI中显示）
        if (!isGui) {
            renderRainbowOutline(poseStack, multiBufferSource, model, mc);
        }

        // cosmic 覆盖层
        if (hasShader) {
            LOSShaders.opacityUniform.set(1.0F);

            TextureAtlasSprite maskSprite = textureAtlas.getSprite(this.maskTexture);
            TextureAtlasSprite[] textureAtlasSprites = new TextureAtlasSprite[] { maskSprite };

            VertexConsumer vertexConsumer = multiBufferSource.getBuffer(LOSRenderTypes.COSMIC_RENDER_TYPE);
            itemRenderer.renderQuadList(poseStack, vertexConsumer, LOSRenderUtils.bakeItem(textureAtlasSprites), stack, packedLight, packedOverlay);

            if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
                ((MultiBufferSource.BufferSource) multiBufferSource).endBatch();
            }
        }
    }

    /**
     * 渲染剑身彩虹渐变描边（使用 OUTLINE_TRIANGLES RenderType，忽略深度）
     */
    private void renderRainbowOutline(PoseStack poseStack, MultiBufferSource multiBufferSource, BakedModel model, Minecraft mc) {
        // 收集所有 quads
        List<BakedQuad> allQuads = new ArrayList<>();
        RandomSource random = RandomSource.create();
        for (Direction dir : Direction.values()) {
            allQuads.addAll(model.getQuads(null, dir, random));
        }
        allQuads.addAll(model.getQuads(null, null, random));

        if (allQuads.isEmpty()) return;

        VertexConsumer consumer = multiBufferSource.getBuffer(LOSRenderTypes.OUTLINE_TRIANGLES);
        PoseStack.Pose pose = poseStack.last();
        Matrix4f matrix = pose.pose();

        long time = System.currentTimeMillis();
        float hueBase = (time % 5000L) / 5000.0F;
        float outlineWidth = 0.02F;

        // 遍历每个 quad，绘制描边
        for (BakedQuad quad : allQuads) {
            int[] vertices = quad.getVertices();
            int vertexSize = 9;
            int vertexCount = vertices.length / vertexSize;

            if (vertexCount < 4) continue;

            // 提取顶点位置
            float[][] positions = new float[vertexCount][3];
            for (int i = 0; i < vertexCount; i++) {
                positions[i][0] = Float.intBitsToFloat(vertices[i * vertexSize + 0]);
                positions[i][1] = Float.intBitsToFloat(vertices[i * vertexSize + 1]);
                positions[i][2] = Float.intBitsToFloat(vertices[i * vertexSize + 2]);
            }

            // 绘制4条边的描边
            for (int i = 0; i < 4; i++) {
                float[] a = positions[i % vertexCount];
                float[] b = positions[(i + 1) % vertexCount];

                // 计算边方向
                float dx = b[0] - a[0];
                float dy = b[1] - a[1];
                float dz = b[2] - a[2];
                float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (len < 0.0001F) continue;

                // 计算垂直于边的法向量（向外偏移）
                float nx = -dy / len * outlineWidth;
                float ny = dx / len * outlineWidth;
                float nz = 0.0F;

                // 彩虹渐变色
                float hue = (hueBase + (i / 4.0F)) % 1.0F;
                float[] rgb = hsbToRgb(hue, 1.0F, 1.0F);

                // 外边缘顶点
                float ax1 = a[0] + nx, ay1 = a[1] + ny, az1 = a[2] + nz;
                float ax2 = a[0] - nx, ay2 = a[1] - ny, az2 = a[2] - nz;
                float bx1 = b[0] + nx, by1 = b[1] + ny, bz1 = b[2] + nz;
                float bx2 = b[0] - nx, by2 = b[1] - ny, bz2 = b[2] - nz;

                // 三角形1: a内 → a外 → b外
                consumer.vertex(matrix, ax2, ay2, az2).color(rgb[0], rgb[1], rgb[2], 1.0F).endVertex();
                consumer.vertex(matrix, ax1, ay1, az1).color(rgb[0], rgb[1], rgb[2], 1.0F).endVertex();
                consumer.vertex(matrix, bx1, by1, bz1).color(rgb[0], rgb[1], rgb[2], 1.0F).endVertex();

                // 三角形2: a内 → b外 → b内
                consumer.vertex(matrix, ax2, ay2, az2).color(rgb[0], rgb[1], rgb[2], 1.0F).endVertex();
                consumer.vertex(matrix, bx1, by1, bz1).color(rgb[0], rgb[1], rgb[2], 1.0F).endVertex();
                consumer.vertex(matrix, bx2, by2, bz2).color(rgb[0], rgb[1], rgb[2], 1.0F).endVertex();
            }
        }

        if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
            ((MultiBufferSource.BufferSource) multiBufferSource).endBatch(LOSRenderTypes.OUTLINE_TRIANGLES);
        }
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
