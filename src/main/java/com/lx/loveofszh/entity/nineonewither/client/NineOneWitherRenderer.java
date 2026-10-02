package com.lx.loveofszh.entity.nineonewither.client;

import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * 91凋灵渲染器——保留原 mod 的渲染逻辑（含头顶金字塔特效（原 ff3，现 WitherPyramidRenderer））。
 */
public class NineOneWitherRenderer extends MobRenderer<NinetyOneWither, NineoneWitherModel<NinetyOneWither>> {
    private static final ResourceLocation WITHER_INVULNERABLE_LOCATION = new ResourceLocation("textures/entity/wither/wither_invulnerable.png");

    public NineOneWitherRenderer(EntityRendererProvider.Context p_174445_) {
        super(p_174445_, new NineoneWitherModel<>(p_174445_.bakeLayer(ModelLayers.WITHER)), 1.0F);
        this.addLayer(new NineoneWitherLayer(this, p_174445_.getModelSet()));
    }

    @Override
    public void scale(NinetyOneWither p_116439_, PoseStack p_116440_, float p_116441_) {
        float $$3 = 45.0F;
        int $$4 = p_116439_.getInvulnerableTicks();
        if ($$4 > 0) {
            $$3 -= ((float) $$4 - p_116441_) / 220.0F * 0.5F;
        }

        p_116440_.scale($$3, $$3, $$3);
    }

    public void render(NinetyOneWither entity, float entityYaw, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int p_115460_) {
        super.render(entity, entityYaw, partialTicks, poseStack, buffer, p_115460_);
        poseStack.pushPose();
        poseStack.translate(0.0, 0.25, 0.0);
        poseStack.scale(0.5F, 0.5F, 0.5F);
        float rotation = (entity.tickCount + partialTicks) * 2.0F;
        poseStack.mulPose(com.mojang.math.Axis.YP.rotationDegrees(rotation));
        WitherPyramidRenderer effectRenderer = new WitherPyramidRenderer();
        poseStack.pushPose();
        poseStack.translate(0, entity.getBbHeight() / 2 + 70, 0);
        effectRenderer.rendereffect(poseStack, buffer, partialTicks, entity.tickCount, 0.25f);
        poseStack.popPose();
        poseStack.popPose();

    }

    public ResourceLocation getTextureLocation(NinetyOneWither p_116437_) {
        return WITHER_INVULNERABLE_LOCATION;
    }

    @Override
    public void renderNameTag(NinetyOneWither p_114498_, Component p_114499_, PoseStack p_114500_, MultiBufferSource p_114501_, int p_114502_) {
        super.renderNameTag(p_114498_, p_114499_, p_114500_, p_114501_, p_114502_);
    }
}
