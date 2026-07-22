package com.lx.loveofszh.ReClasses.Client;
import net.minecraft.client.ClientRecipeBook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.stats.StatsCounter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
public class ClientDeathPlayer extends LocalPlayer {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(ClientDeathPlayer.class);
    }
    public ClientDeathPlayer(Minecraft p_108621_, ClientLevel p_108622_, ClientPacketListener p_108623_, StatsCounter p_108624_, ClientRecipeBook p_108625_, boolean p_108626_, boolean p_108627_) {
        super(p_108621_, p_108622_, p_108623_, p_108624_, p_108625_, p_108626_, p_108627_);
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
