package com.lx.loveofszh.ReClasses;

import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.UUID;
import java.util.function.Consumer;

public class LevelEntityGetter implements net.minecraft.world.level.entity.LevelEntityGetter<Entity> {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(LevelEntityGetter.class);
    }

    private final Entity player;

    public LevelEntityGetter(Entity player) {
        this.player = player;
    }

    @Override
    public @Nullable Entity get(int i) {
        return player.getId() == i ? player : null;
    }

    @Override
    public @Nullable Entity get(UUID uuid) {
        return player.getUUID().equals(uuid) ? player : null;
    }

    @Override
    public Iterable<Entity> getAll() {
        return Collections.singletonList(player);
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> entityTypeTest, AbortableIterationConsumer<U> abortableIterationConsumer) {
        U u = entityTypeTest.tryCast(player);
        if (u != null) {
            abortableIterationConsumer.accept(u);
        }
    }

    @Override
    public void get(AABB aabb, Consumer<Entity> consumer) {
        if (aabb.contains(player.position())) {
            consumer.accept(player);
        }
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> entityTypeTest, AABB aabb, AbortableIterationConsumer<U> abortableIterationConsumer) {
        if (aabb.contains(player.position())) {
            U u = entityTypeTest.tryCast(player);
            if (u != null) {
                abortableIterationConsumer.accept(u);
            }
        }
    }
}