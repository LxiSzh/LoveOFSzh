package com.lx.loveofszh.ReClasses;

import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.function.Consumer;

public class LevelEntityGetter1 implements LevelEntityGetter<Entity> {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(LevelEntityGetter1.class);
    }

    private final LevelEntityGetter<Entity> realGetter;

    public LevelEntityGetter1(Entity player, LevelEntityGetter<Entity> realGetter) {
        this.realGetter = realGetter;
    }

    @Override
    public @Nullable Entity get(int i) {
        return realGetter.get(i);
    }

    @Override
    public @Nullable Entity get(UUID uuid) {
        return realGetter.get(uuid);
    }

    @Override
    public Iterable<Entity> getAll() {
        return realGetter.getAll();
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> t, AbortableIterationConsumer<U> c) {
        realGetter.get(t, c);
    }

    @Override
    public void get(AABB bb, Consumer<Entity> c) {
        realGetter.get(bb, c);
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> t, AABB bb, AbortableIterationConsumer<U> c) {
        realGetter.get(t, bb, c);
    }
}
