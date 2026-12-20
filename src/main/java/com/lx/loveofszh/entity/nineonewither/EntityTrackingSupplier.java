package com.lx.loveofszh.entity.nineonewither;

import net.minecraft.world.entity.Entity;

import java.util.function.Supplier;


public class EntityTrackingSupplier implements Supplier<Entity> {
    private final Object entity;

    public EntityTrackingSupplier(Object entity) {
        this.entity = entity;
    }

    @Override
    public Entity get() {
        return (Entity) entity;
    }
}
