package com.lx.loveofszh.client.render.cosmic;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
public class LOSBakedModelCosmic extends LOSBakedModelRenderer {
    private final ResourceLocation maskTexture;
    private volatile java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> cachedCosmicQuads;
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
        if (isGui) {
            LoveOFSzhSwordBGRender.render(poseStack, multiBufferSource, context);
        }
        boolean hasShader = LOSShaders.cosmicShader != null && LOSShaders.timeUniform != null && LOSShaders.cosmicuvsUniform != null
                && LOSShaders.opacityUniform != null && LOSShaders.yawUniform != null && LOSShaders.pitchUniform != null
                && LOSShaders.externalScaleUniform != null;
        if (hasShader) {
            float yaw = 0.0F;
            float pitch = 0.0F;
            float scale = 1.0F;
            if (LOSShaders.cosmicInventoryRender || context == ItemDisplayContext.GUI) {
                scale = 100.0F;
            } else if (mc.player != null) {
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
            if (isGui) {
                TextureAtlasSprite whiteSprite = LOSShaders.WHITE_SPRITE;
                if (whiteSprite == null) {
                    whiteSprite = mc.getTextureAtlas(InventoryMenu.BLOCK_ATLAS)
                            .apply(ResourceLocation.tryBuild("loveofszh", "misc/white"));
                }
                float u0 = whiteSprite.getU0();
                float v0 = whiteSprite.getV0();
                float u1 = whiteSprite.getU1();
                float v1 = whiteSprite.getV1();
                LOSShaders.opacityUniform.set(0.3F);
                LoveOFSzhSwordBGRender.renderCosmicPentagram(poseStack, multiBufferSource, u0, v0, u1, v1, packedLight);
            }
        }
        if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
            ((MultiBufferSource.BufferSource) multiBufferSource).endBatch(RenderType.gui());
        }
        if (isGui) {
            LoveOFSzhSwordBGRender.renderGlow(poseStack, multiBufferSource);
        }
        if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
            ((MultiBufferSource.BufferSource) multiBufferSource).endBatch(RenderType.gui());
        }
        for (BakedModel bakedModel : model.getRenderPasses(stack, true)) {
            for (RenderType renderType : bakedModel.getRenderTypes(stack, true)) {
                itemRenderer.renderModelLists(bakedModel, stack, packedLight, packedOverlay, poseStack, multiBufferSource.getBuffer(renderType));
                if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
                    ((MultiBufferSource.BufferSource) multiBufferSource).endBatch(renderType);
                }
            }
        }
        if (hasShader) {
            LOSShaders.opacityUniform.set(1.0F);
            TextureAtlasSprite maskSprite = textureAtlas.getSprite(this.maskTexture);
            java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> quads = cachedCosmicQuads;
            if (quads == null) {
                TextureAtlasSprite[] textureAtlasSprites = new TextureAtlasSprite[] { maskSprite };
                quads = LOSRenderUtils.bakeItem(textureAtlasSprites);
                cachedCosmicQuads = quads;
            }
            VertexConsumer vertexConsumer = multiBufferSource.getBuffer(LOSRenderTypes.COSMIC_RENDER_TYPE);
            itemRenderer.renderQuadList(poseStack, vertexConsumer, quads, stack, packedLight, packedOverlay);
            if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
                ((MultiBufferSource.BufferSource) multiBufferSource).endBatch(LOSRenderTypes.COSMIC_RENDER_TYPE);
            }
        }
    }
}