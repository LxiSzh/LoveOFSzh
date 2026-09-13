package com.lx.loveofszh.ReClasses.Client;

import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

public class EmptyMonster extends Monster {
    private static final NonNullList<ItemStack> EMPTY_ARMOR = NonNullList.withSize(4, ItemStack.EMPTY);

    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(EmptyMonster.class);
    }

    public EmptyMonster(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        this.dead = true;
        this.setHealth(0.0F);
        this.noCulling = false;
    }

    @Override
    public boolean isAlive() {
        return false;
    }

    @Override
    public boolean isDeadOrDying() {
        return true;
    }

    @Override
    public float getHealth() {
        return 0.0F;
    }

    @Override
    public float getMaxHealth() {
        return 0.0F;
    }

    @Override
    public void setHealth(float health) {
        super.setHealth(0.0F);
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean isAttackable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean canCollideWith(Entity e) {
        return false;
    }

    @Override
    public void push(Entity entity) {
    }

    @Override
    public @NotNull Iterable<ItemStack> getArmorSlots() {
        return EMPTY_ARMOR;
    }

    @Override
    public @NotNull ItemStack getItemBySlot(EquipmentSlot s) {
        return ItemStack.EMPTY;
    }

    @Override
    public void setItemSlot(EquipmentSlot s, ItemStack i) {
    }

    @Override
    public @NotNull HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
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
    public void tick() {
    }

    @Override
    public void aiStep() {
    }

    @Override
    public void baseTick() {
        this.dead = true;
    }

    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    public void checkDespawn() {
    }

    @Override
    public void readAdditionalSaveData(@NotNull CompoundTag tag) {
    }

    @Override
    public void addAdditionalSaveData(@NotNull CompoundTag tag) {
    }
}