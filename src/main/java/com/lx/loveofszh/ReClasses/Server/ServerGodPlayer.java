package com.lx.loveofszh.ReClasses.Server;
import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
public class ServerGodPlayer extends ServerPlayer {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(ServerGodPlayer.class);
    }
    public ServerGodPlayer(MinecraftServer p_254143_, ServerLevel p_254435_, GameProfile p_253651_) {
        super(p_254143_, p_254435_, p_253651_);
    }
    @Override
    public void setHealth(float p_21154_) {
        super.setHealth(20.0f);
    }
    @Override
    public float getHealth() {
        return 20.0f;
    }
    @Override
    public float getMaxHealth() {
        return 20.0f;
    }
    @Override
    public @NotNull ItemStack getOffhandItem() {
        return ItemStack.EMPTY;
    }
    @Override
    public void setItemSlot(EquipmentSlot equipmentSlot, ItemStack itemStack) {
        if (itemStack.getItem() == com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get()) {
            super.setItemSlot(equipmentSlot, itemStack);
        }
    }
    @Override
    public @NotNull HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
    }
    @Override
    public InteractionHand getUsedItemHand() {
        return InteractionHand.MAIN_HAND;
    }
    @Override
    public void setRemoved(Entity.RemovalReason reason) {
    }
    @Override
    public void onRemovedFromWorld() {
    }
    @Override
    public void canUpdate(boolean flag) {
        super.canUpdate(true);
    }
}