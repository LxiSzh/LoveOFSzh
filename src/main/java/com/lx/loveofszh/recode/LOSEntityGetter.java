package com.lx.loveofszh.recode;

import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.service.TransformService;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 实体表的「包装」角色：手里拿着一张真表，只改它对外露出什么。
 * 合并自原先三个各写一遍同样六个方法的类
 * （{@code LevelEntityGetter1} / {@code entity.LxFilterEntityGetter} / {@code EmptyLevelEntityGetter}）。
 *
 * <p>三种看法，按 {@link View} 分流：
 * <ul>
 *   <li>{@link View#FILTER} —— 只放行 {@link LxEntity} 与 {@link Player}（在玩家列表里=没死），
 *       其余从 byId / byUuid / 类型表 / AABB 全部消失；</li>
 *   <li>{@link View#PASSTHROUGH} —— 原样转发。死亡维度里主人还在原表时用这条。
 *       旧 {@code LevelEntityGetter1} 的构造器收了 {@code player} 参数却从没读过它，
 *       所以它的真实行为就是纯转发；这里不再摆一个用不上的参数骗人。</li>
 *   <li>{@link View#EMPTY} —— 谁都看不见（delegate 为 null 即此义）。</li>
 * </ul>
 *
 * <p>另一个角色见 {@link LOSVisibleEntityGetter}：那张表自己就是内容源（只数点得到的人），
 * 这张表只是给别人的表加规则 —— 两者的区别就是「换表」与「包表」。
 */
public final class LOSEntityGetter implements LevelEntityGetter<Entity> {

    static {
        TransformService.registerHiddenClass(LOSEntityGetter.class);
    }

    public enum View { FILTER, PASSTHROUGH, EMPTY }

    private final LevelEntityGetter<Entity> delegate;
    private final View view;

    private LOSEntityGetter(LevelEntityGetter<Entity> delegate, View view) {
        this.delegate = delegate;
        this.view = view;
    }

    /** 只放行 LxEntity 与 Player；等价于旧的 {@code new LxFilterEntityGetter(real)}，
     *  这个形状的构造器要留着——LxEntity 按它做 hidden class 拷贝。 */
    public LOSEntityGetter(LevelEntityGetter<Entity> real) {
        this(real, View.FILTER);
    }

    public static LOSEntityGetter filter(LevelEntityGetter<Entity> real) {
        return new LOSEntityGetter(real, View.FILTER);
    }

    public static LOSEntityGetter passthrough(LevelEntityGetter<Entity> real) {
        return new LOSEntityGetter(real, View.PASSTHROUGH);
    }

    public static LOSEntityGetter empty() {
        return new LOSEntityGetter(null, View.EMPTY);
    }

    public View view() {
        return view;
    }

    /** 过滤规则与旧 {@code LxFilterEntityGetter.isHidden} 逐条一致：null 不可见，
     *  LxEntity（在列表=没死）与玩家放行，其余一律排除。 */
    private static boolean visible(Entity entity) {
        if (entity == null) return false;
        return entity instanceof LxEntity || entity instanceof Player;
    }

    private boolean hides(Entity entity) {
        return view == View.FILTER && !visible(entity);
    }

    @Override
    public @Nullable Entity get(int id) {
        if (delegate == null) return null;
        Entity found = delegate.get(id);
        return hides(found) ? null : found;
    }

    @Override
    public @Nullable Entity get(UUID uuid) {
        if (delegate == null) return null;
        Entity found = delegate.get(uuid);
        return hides(found) ? null : found;
    }

    @Override
    public Iterable<Entity> getAll() {
        if (delegate == null) return List.of();
        if (view == View.PASSTHROUGH) return delegate.getAll();
        List<Entity> out = new ArrayList<>();
        for (Entity e : delegate.getAll()) {
            if (!hides(e)) out.add(e);
        }
        return out;
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> consumer) {
        if (delegate == null) return;
        if (view == View.PASSTHROUGH) {
            delegate.get(test, consumer);
            return;
        }
        delegate.get(test, u -> hides(u)
                ? AbortableIterationConsumer.Continuation.CONTINUE
                : consumer.accept(u));
    }

    @Override
    public void get(AABB aabb, Consumer<Entity> consumer) {
        if (delegate == null) return;
        if (view == View.PASSTHROUGH) {
            delegate.get(aabb, consumer);
            return;
        }
        delegate.get(aabb, e -> {
            if (!hides(e)) consumer.accept(e);
        });
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, AbortableIterationConsumer<U> consumer) {
        if (delegate == null) return;
        if (view == View.PASSTHROUGH) {
            delegate.get(test, aabb, consumer);
            return;
        }
        delegate.get(test, aabb, u -> hides(u)
                ? AbortableIterationConsumer.Continuation.CONTINUE
                : consumer.accept(u));
    }
}
