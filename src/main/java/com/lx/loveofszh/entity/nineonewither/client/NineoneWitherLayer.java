package com.lx.loveofszh.entity.nineonewither.client;

import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.EnergySwirlLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public class NineoneWitherLayer extends EnergySwirlLayer<NinetyOneWither, NineoneWitherModel<NinetyOneWither>> {
    private static final ResourceLocation WITHER_ARMOR_LOCATION = new ResourceLocation("textures/entity/wither/wither_armor.png");
    private final NineoneWitherModel<NinetyOneWither> model;

    public NineoneWitherLayer(RenderLayerParent<NinetyOneWither, NineoneWitherModel<NinetyOneWither>> parent, EntityModelSet modelSet) {
        super(parent);
        this.model = new NineoneWitherModel<>(modelSet.bakeLayer(ModelLayers.WITHER_ARMOR));
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, int packedLight,
                       NinetyOneWither entity, float limbSwing, float limbSwingAmount,
                       float partialTick, float ageInTicks, float netHeadYaw, float headPitch) {
        VertexConsumer vertexConsumer = bufferSource.getBuffer(RenderType.entityTranslucentEmissive(
                new ResourceLocation("textures/misc/white.png")));
        NineoneWitherModel<NinetyOneWither> model = this.getParentModel();
        model.prepareMobModel(entity, limbSwing, limbSwingAmount, partialTick);
        model.setupAnim(entity, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);
        float time = (entity.tickCount + partialTick) * 0.1F;
        poseStack.pushPose();
        float alpha = 0.6F + 0.3F * Mth.sin(time * 1.2F);
        float red = 0.2F;
        float green = 0.5F + 0.3F * Mth.sin(time * 2.0F);
        float blue = 1.0F;
        model.renderToBuffer(poseStack, vertexConsumer, packedLight, OverlayTexture.NO_OVERLAY, red, green, blue, alpha);
        poseStack.popPose();
        poseStack.pushPose();
        float pulse = 0.5F + 0.5F * Mth.sin(time * 2.5F);
        model.renderToBuffer(poseStack, vertexConsumer, packedLight, OverlayTexture.NO_OVERLAY,
                0.4F * pulse, 0.6F + 0.4F * pulse, 1.0F, 0.3F * pulse);
        poseStack.popPose();
        poseStack.pushPose();
        poseStack.scale(1.02F, 1.02F, 1.02F);
        model.renderToBuffer(poseStack, vertexConsumer, packedLight, OverlayTexture.NO_OVERLAY,
                0.2F, 0.8F, 1.0F, 0.15F);
        poseStack.popPose();
        poseStack.pushPose();
        float rotateAngle = Mth.sin(time * 0.3F) * 0.03F;
        poseStack.mulPose(com.mojang.math.Axis.YP.rotation(rotateAngle));
        model.renderToBuffer(poseStack, vertexConsumer, packedLight, OverlayTexture.NO_OVERLAY,
                0.3F, 0.7F, 1.0F, 0.2F);
        poseStack.popPose();
    }

    @Override
    public float xOffset(float tickCount) {
        return Mth.cos(tickCount * 0.02F) * 3.0F;
    }

    @Override
    public ResourceLocation getTextureLocation() {
        return WITHER_ARMOR_LOCATION;
    }

    @Override
    public EntityModel<NinetyOneWither> model() {
        return this.model;
    }
}
