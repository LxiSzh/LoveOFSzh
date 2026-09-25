package com.lx.loveofszh.entity.nineonewither;

import net.minecraft.world.entity.Entity;

import java.util.function.Supplier;

/**
 * PacketDistributor.TRACKING_ENTITY 用的 Supplier，保持与原 mod 一致的封装。
 */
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
