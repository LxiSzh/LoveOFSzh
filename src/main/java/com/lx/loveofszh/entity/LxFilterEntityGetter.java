package com.lx.loveofszh.entity;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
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
    private static boolean isHidden(Entity entity) {
        if (entity == null) return true;
        // 始终添加 LxEntity（在列表=没死）
        if (entity instanceof LxEntity) return false;
        // 玩家放行（自己与其他玩家）
        if (entity instanceof Player) return false;
        // 排除自己与玩家以外的所有实体
        return true;
    }

    @Override
    public @Nullable Entity get(int id) {
        Entity e = delegate.get(id);
        return isHidden(e) ? null : e;
    }
    @Override
    public @Nullable Entity get(UUID uuid) {
        Entity e = delegate.get(uuid);
        return isHidden(e) ? null : e;
    }
    @Override
    public Iterable<Entity> getAll() {
        List<Entity> filtered = new ArrayList<>();
        for (Entity e : delegate.getAll()) {
            if (!isHidden(e)) {
                filtered.add(e);
            }
        }
        return filtered;
    }
    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, final AbortableIterationConsumer<U> consumer) {
        delegate.get(test, u -> {
            if (isHidden(u))
                return AbortableIterationConsumer.Continuation.CONTINUE;
            return consumer.accept(u);
        });
    }
    @Override
    public void get(AABB aabb, Consumer<Entity> consumer) {
        delegate.get(aabb, e -> {
            if (!isHidden(e))
                consumer.accept(e);
        });
    }
    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, final AbortableIterationConsumer<U> consumer) {
        delegate.get(test, aabb, new AbortableIterationConsumer<U>() {
            @Override
            public AbortableIterationConsumer.Continuation accept(U u) {
                if (isHidden(u))
                    return AbortableIterationConsumer.Continuation.CONTINUE;
                return consumer.accept(u);
            }
        });
    }
}
