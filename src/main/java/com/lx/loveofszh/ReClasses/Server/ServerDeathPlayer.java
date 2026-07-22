package com.lx.loveofszh.ReClasses.Server;
import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
public class ServerDeathPlayer extends ServerPlayer {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(ServerDeathPlayer.class);
    }
    public ServerDeathPlayer(MinecraftServer p_254143_, ServerLevel p_254435_, GameProfile p_253651_) {
        super(p_254143_, p_254435_, p_253651_);
    }
    @Override
    public boolean isAlive() {
        return false;
    }
    @Override
    public float getHealth() {
        return 0.0f;
    }
    @Override
    public float getMaxHealth() {
        return 0.0f;
    }
    @Override
    public @NotNull ItemStack getMainHandItem() {
        return ItemStack.EMPTY;
    }
    @Override
    public @NotNull ItemStack getOffhandItem() {
        return ItemStack.EMPTY;
    }
    @Override
    public Iterable<ItemStack> getArmorSlots() {
        return java.util.Collections.emptyList();
    }
    @Override
    public @NotNull ItemStack getItemBySlot(EquipmentSlot equipmentSlot) {
        return ItemStack.EMPTY;
    }
    @Override
    public void setItemSlot(EquipmentSlot equipmentSlot, ItemStack itemStack) {
    }
    @Override
    public @NotNull HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
    }
    @Override
    public InteractionHand getUsedItemHand() {
        return InteractionHand.MAIN_HAND;
    }
}
