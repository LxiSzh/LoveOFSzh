package com.lx.loveofszh.util;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.UseAnim;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import org.jetbrains.annotations.Nullable;

public class UseAnimExtension
        implements IClientItemExtensions {
    @Override
    @Nullable
    public HumanoidModel.ArmPose getArmPose(LivingEntity entityLiving, InteractionHand hand, ItemStack itemStack) {
        if (entityLiving.isUsingItem() && itemStack.getUseAnimation() == UseAnim.BLOCK) {
            return HumanoidModel.ArmPose.BLOCK;
        }
        return null;
    }

    @Override
    public boolean applyForgeHandTransform(PoseStack poseStack, LocalPlayer player, HumanoidArm arm, ItemStack itemInHand, float partialTick, float equipProcess, float swingProcess) {
        if (player.isUsingItem() && itemInHand.getUseAnimation() == UseAnim.BLOCK) {
            int horizontal = arm == HumanoidArm.RIGHT ? 1 : -1;
            poseStack.translate((float) horizontal * 0.56f, -0.52f + equipProcess * -0.6f, -0.72f);
            poseStack.translate((float) horizontal * -0.14142136f, 0.08f, 0.14142136f);
            poseStack.mulPose(Axis.XP.rotationDegrees(-102.25f));
            poseStack.mulPose(Axis.YP.rotationDegrees((float) horizontal * 13.365f));
            poseStack.mulPose(Axis.ZP.rotationDegrees((float) horizontal * 78.05f));
            float f1 = (float) Math.sin(Math.sqrt(swingProcess) * Math.PI);
            poseStack.mulPose(Axis.YP.rotationDegrees((float) Math.sin((double) (swingProcess * swingProcess) * Math.PI) * -20.0f));
            poseStack.mulPose(Axis.ZP.rotationDegrees(f1 * -20.0f));
            poseStack.mulPose(Axis.XP.rotationDegrees(f1 * -80.0f));
            return true;
        }
        return false;
    }
}
