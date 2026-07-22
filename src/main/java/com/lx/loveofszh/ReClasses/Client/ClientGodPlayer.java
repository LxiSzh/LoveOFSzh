package com.lx.loveofszh.ReClasses.Client;
import net.minecraft.client.ClientRecipeBook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.stats.StatsCounter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
public class ClientGodPlayer extends LocalPlayer {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(ClientGodPlayer.class);
    }
    public ClientGodPlayer(Minecraft p_108621_, ClientLevel p_108622_, ClientPacketListener p_108623_, StatsCounter p_108624_, ClientRecipeBook p_108625_, boolean p_108626_, boolean p_108627_) {
        super(p_108621_, p_108622_, p_108623_, p_108624_, p_108625_, p_108626_, p_108627_);
    }
    @Override
    public void setShowDeathScreen(boolean p_108712_) {
    }
    @Override
    public boolean shouldShowDeathScreen() {
        return false;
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
    public void onClientRemoval() {
    }
    @Override
    public void canUpdate(boolean flag) {
        super.canUpdate(true);
    }
}