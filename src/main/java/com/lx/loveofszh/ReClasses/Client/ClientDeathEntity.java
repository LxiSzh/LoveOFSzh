package com.lx.loveofszh.ReClasses.Client;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

public class ClientDeathEntity extends LivingEntity {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(ClientDeathEntity.class);
    }

    public ClientDeathEntity(EntityType<? extends LivingEntity> p_20966_, Level p_20967_) {
        super(p_20966_, p_20967_);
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
