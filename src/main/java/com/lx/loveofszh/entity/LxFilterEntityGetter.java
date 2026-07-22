package com.lx.loveofszh.entity;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
public class LxFilterEntityGetter implements LevelEntityGetter<Entity> {
    private final LevelEntityGetter<Entity> delegate;
    public LxFilterEntityGetter(LevelEntityGetter<Entity> delegate) {
        this.delegate = delegate;
    }
    @Override
    public @Nullable Entity get(int id) {
        Entity e = delegate.get(id);
        return (e instanceof LxEntity) ? null : e;
    }
    @Override
    public @Nullable Entity get(UUID uuid) {
        Entity e = delegate.get(uuid);
        return (e instanceof LxEntity) ? null : e;
    }
    @Override
    public Iterable<Entity> getAll() {
        List<Entity> filtered = new ArrayList<>();
        for (Entity e : delegate.getAll()) {
            if (!(e instanceof LxEntity)) {
                filtered.add(e);
            }
        }
        return filtered;
    }
    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, final AbortableIterationConsumer<U> consumer) {
        delegate.get(test, u -> {
            if (u instanceof LxEntity)
                return AbortableIterationConsumer.Continuation.CONTINUE;
            return consumer.accept(u);
        });
    }
    @Override
    public void get(AABB aabb, Consumer<Entity> consumer) {
        delegate.get(aabb, e -> {
            if (!(e instanceof LxEntity))
                consumer.accept(e);
        });
    }
    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, final AbortableIterationConsumer<U> consumer) {
        delegate.get(test, aabb, new AbortableIterationConsumer<U>() {
            @Override
            public AbortableIterationConsumer.Continuation accept(U u) {
                if (u instanceof LxEntity)
                    return AbortableIterationConsumer.Continuation.CONTINUE;
                return consumer.accept(u);
            }
        });
    }
}
