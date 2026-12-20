package com.lx.loveofszh.client.render.cosmic;

import com.lx.loveofszh.client.render.postprocess.LOSMaskRenderer;
import com.lx.loveofszh.client.render.postprocess.LOSTrailRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

public class LOSBakedModelCosmic extends LOSBakedModelRenderer {


    private static final float OUTLINE_OFFSET = 0.015F;


    private static final long OUTLINE_HUE_CYCLE_MS = 5000L;


    private static final float OUTLINE_ALPHA = 1.0F;


    private static final float OUTLINE_SATURATION = 0.85F;


    private static final float OUTLINE_BRIGHTNESS = 1.0F;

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


        if (!isGui) {
            LOSTrailRenderer.recordPose(poseStack.last().pose());
            LOSTrailRenderer.renderTrail(poseStack, multiBufferSource, stack, packedLight, packedOverlay, itemRenderer, mc, isGui, maskTexture);
        }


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


                LOSShaders.opacityUniform.set(0.5F);
                LoveOFSzhSwordBGRender.renderCosmicPentagram(poseStack, multiBufferSource, u0, v0, u1, v1, packedLight);
                if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
                    ((MultiBufferSource.BufferSource) multiBufferSource).endBatch(LOSRenderTypes.COSMIC_PENTAGRAM_TYPE);
                }
                LOSShaders.opacityUniform.set(1.0F);
            }
        }


        for (BakedModel passModel : model.getRenderPasses(stack, true)) {
            for (RenderType renderType : passModel.getRenderTypes(stack, true)) {
                itemRenderer.renderModelLists(passModel, stack, packedLight, packedOverlay, poseStack, multiBufferSource.getBuffer(renderType));
            }
        }


        if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
            ((MultiBufferSource.BufferSource) multiBufferSource).endBatch();
        }


        if (!isGui) {
            renderRainbowOutline(poseStack, multiBufferSource, model, stack, mc, packedLight, packedOverlay, itemRenderer);
        }


        if (hasShader && !isGui) {
            LOSShaders.opacityUniform.set(1.0F);

            TextureAtlasSprite maskSprite = textureAtlas.getSprite(this.maskTexture);
            TextureAtlasSprite[] textureAtlasSprites = new TextureAtlasSprite[]{maskSprite};

            VertexConsumer vertexConsumer = multiBufferSource.getBuffer(LOSRenderTypes.COSMIC_RENDER_TYPE);
            itemRenderer.renderQuadList(poseStack, vertexConsumer, LOSRenderUtils.bakeItem(textureAtlasSprites), stack, packedLight, packedOverlay);

            if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
                ((MultiBufferSource.BufferSource) multiBufferSource).endBatch();
            }
        }
    }


    private void renderRainbowOutline(PoseStack poseStack, MultiBufferSource multiBufferSource,
                                      BakedModel model, ItemStack stack, Minecraft mc,
                                      int packedLight, int packedOverlay, ItemRenderer itemRenderer) {

        List<BakedQuad> allQuads = new ArrayList<>();
        RandomSource random = RandomSource.create();
        for (BakedModel passModel : model.getRenderPasses(stack, true)) {
            for (Direction dir : Direction.values()) {
                random.setSeed(42L);
                allQuads.addAll(passModel.getQuads(null, dir, random));
            }
            random.setSeed(42L);
            allQuads.addAll(passModel.getQuads(null, null, random));
        }
        if (allQuads.isEmpty()) return;


        if (LOSShaders.rainbowOutlineShader == null) return;


        if (multiBufferSource instanceof MultiBufferSource.BufferSource bs) {
            bs.endBatch();
        }


        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (BakedQuad quad : allQuads) {
            int[] vertices = quad.getVertices();
            int vertexSize = 8;
            int vertexCount = vertices.length / vertexSize;
            for (int i = 0; i < vertexCount; i++) {
                float x = Float.intBitsToFloat(vertices[i * vertexSize + 0]);
                float y = Float.intBitsToFloat(vertices[i * vertexSize + 1]);
                float z = Float.intBitsToFloat(vertices[i * vertexSize + 2]);
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                if (z < minZ) minZ = z;
                if (z > maxZ) maxZ = z;
            }
        }
        float cx = (minX + maxX) * 0.5F;
        float cy = (minY + maxY) * 0.5F;
        float cz = (minZ + maxZ) * 0.5F;


        float modelLength = maxY - minY;
        float modelWidth = maxX - minX;


        long time = System.currentTimeMillis();
        float hueOffset = (time % OUTLINE_HUE_CYCLE_MS) / (float) OUTLINE_HUE_CYCLE_MS;


        Tesselator tesselator = Tesselator.getInstance();
        BufferBuilder buffer = tesselator.getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);


        buffer.unsetDefaultColor();

        for (BakedQuad quad : allQuads) {
            int[] vertices = quad.getVertices();
            int vertexSize = 8;
            int vertexCount = vertices.length / vertexSize;
            if (vertexCount < 3) continue;

            for (int i = 0; i < vertexCount; i++) {
                float x = Float.intBitsToFloat(vertices[i * vertexSize + 0]);
                float y = Float.intBitsToFloat(vertices[i * vertexSize + 1]);
                float z = Float.intBitsToFloat(vertices[i * vertexSize + 2]);

                float u = Float.intBitsToFloat(vertices[i * vertexSize + 4]);
                float v = Float.intBitsToFloat(vertices[i * vertexSize + 5]);


                int normalPacked = vertices[i * vertexSize + 7];
                float nx = ((byte) (normalPacked & 0xFF)) / 127.0F;
                float ny = ((byte) ((normalPacked >> 8) & 0xFF)) / 127.0F;
                float nz = ((byte) ((normalPacked >> 16) & 0xFF)) / 127.0F;


                float normalizedLength = (y - minY) / (modelLength + 0.001F);
                float normalizedWidth = (x - minX) / (modelWidth + 0.001F);
                float hue = (hueOffset + normalizedLength * 0.9F + normalizedWidth * 0.1F) % 1.0F;
                if (hue < 0) hue += 1.0F;
                float[] rgb = hsbToRgb(hue, OUTLINE_SATURATION, OUTLINE_BRIGHTNESS);


                buffer.vertex(x, y, z)
                        .color(rgb[0], rgb[1], rgb[2], OUTLINE_ALPHA)
                        .uv(u, v)
                        .overlayCoords(0, 10)
                        .uv2(240, 240)
                        .normal(nx, ny, nz)
                        .endVertex();
            }
        }

        LOSMaskRenderer.recordOutline(allQuads, poseStack.last().pose(),
                RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix(),
                RenderSystem.getVertexSorting(), cx, cy, cz, OUTLINE_OFFSET, hueOffset,
                minX, minY, minZ, modelLength, modelWidth);


        RenderSystem.getModelViewStack().pushPose();
        RenderSystem.getModelViewStack().setIdentity();
        RenderSystem.getModelViewStack().last().pose().mul(poseStack.last().pose());
        RenderSystem.applyModelViewMatrix();

        RenderSystem.setShader(() -> LOSShaders.rainbowOutlineShader);
        RenderSystem.setShaderTexture(0, InventoryMenu.BLOCK_ATLAS);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);


        if (LOSShaders.centerUniform != null) {
            LOSShaders.centerUniform.set(cx, cy, cz);
        }
        if (LOSShaders.offsetUniform != null) {
            LOSShaders.offsetUniform.set(OUTLINE_OFFSET);
        }

        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
        RenderSystem.depthMask(false);
        RenderSystem.enableCull();
        org.lwjgl.opengl.GL11.glCullFace(org.lwjgl.opengl.GL11.GL_FRONT);

        tesselator.end();


        org.lwjgl.opengl.GL11.glCullFace(org.lwjgl.opengl.GL11.GL_BACK);
        RenderSystem.disableCull();
        RenderSystem.depthMask(true);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.disableBlend();


        RenderSystem.getModelViewStack().popPose();
        RenderSystem.applyModelViewMatrix();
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