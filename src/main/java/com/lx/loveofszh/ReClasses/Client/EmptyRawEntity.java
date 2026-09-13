package com.lx.loveofszh.ReClasses.Client;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

public class EmptyRawEntity extends Entity {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(EmptyRawEntity.class);
    }

    public EmptyRawEntity(EntityType<?> type, Level level) {
        super(type, level);
        this.noCulling = false;
    }

    @Override
    public boolean isAlive() {
        return false;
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
    public void tick() {
    }

    @Override
    public void baseTick() {
    }

    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    public void defineSynchedData() {
    }

    @Override
    public void readAdditionalSaveData(@NotNull CompoundTag tag) {
    }

    @Override
    public void addAdditionalSaveData(@NotNull CompoundTag tag) {
    }
}