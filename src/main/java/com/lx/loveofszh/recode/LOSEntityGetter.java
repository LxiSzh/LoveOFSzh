package com.lx.loveofszh.recode;

import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.service.TransformService;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Consumer;
import com.lx.loveofszh.service.LOSTrace;

/**
 * 实体表的 Mixin 那条路：包一层原表，改它对外露出什么。
 * 全游戏 {@link LevelEntityGetter} 正常只有 {@code LevelEntityGetterAdapter} 一个实现，
 * 而 {@code Level#getEntities()} 是它的出口 —— 这里把出口换成本类，
 * 别人手里已经缓存的旧引用不受影响（那半边由 {@link LOSEntityGetterAdapter} 换 klass 负责）。
 *
 * <p>三条规矩：
 * <ol>
 *   <li>玩家该露面的一律露面 —— LOS 主人一定在；防缴械（{@code AntiUnarm}）开着时这台 level
 *       里的玩家全算。哪怕他被人从 byId / 区块表里摘掉，也照样出现在结果里；</li>
 *   <li>BanList 里的实体一律剔除，不出现也就不会被 {@code @e} 选中、不会被遍历打到；</li>
 *   <li>{@link LxEntity} 只要在 {@code ALL_INSTANCES} 里就始终在（在列表=没死）。</li>
 * </ol>
 *
 * <p>两条路的逻辑是故意各写一遍的：一份被改掉，另一份还在。
 * 本类带 level 与 delegate 两个字段，所以它<b>不能</b>被换 klass —— 那个角色由
 * {@link LOSEntityGetterAdapter} 顶。
 */
public final class LOSEntityGetter implements LevelEntityGetter<Entity> {

    static {
        TransformService.registerHiddenClass(LOSEntityGetter.class);
    }

    private final Level level;
    private final LevelEntityGetter<Entity> delegate;

    public LOSEntityGetter(Level level, LevelEntityGetter<Entity> delegate) {
        this.level = level;
        this.delegate = delegate;
    }

    public static LOSEntityGetter of(Level level, LevelEntityGetter<Entity> delegate) {
        return new LOSEntityGetter(level, delegate);
    }

    /**
     * 谁都不给看：死亡维度那条"表里没人"的隔离用这条。
     * 这不是实体表规矩的退化，是另一件事（维度本身不接待任何实体），
     * 所以 level 传 null —— {@link #mustShow()} 认这个 null，点名一律不生效。
     */
    public static LOSEntityGetter empty() {
        return new LOSEntityGetter(null, NOBODY);
    }

    /**
     * 空表底座，只给 {@link #empty()} 用
     */
    private static final LevelEntityGetter<Entity> NOBODY = new LevelEntityGetter<Entity>() {
        @Override
        public @Nullable Entity get(int id) {
            return null;
        }

        @Override
        public @Nullable Entity get(UUID uuid) {
            return null;
        }

        @Override
        public Iterable<Entity> getAll() {
            return List.of();
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> action) {
        }

        @Override
        public void get(AABB box, Consumer<Entity> action) {
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> action) {
        }
    };

    @Override
    public @Nullable Entity get(int id) {
        Entity found = delegate.get(id);
        if (found != null) return LoveOFSzhSword.isBanned(found) ? null : found;
        for (Entity must : mustShow()) if (must.getId() == id) return must;
        return null;
    }

    @Override
    public @Nullable Entity get(UUID uuid) {
        Entity found = delegate.get(uuid);
        if (found != null) return LoveOFSzhSword.isBanned(found) ? null : found;
        for (Entity must : mustShow()) if (must.getUUID().equals(uuid)) return must;
        return null;
    }

    /**
     * 聊天里 {@code say @e} 的候选表走这条
     */
    @Override
    public Iterable<Entity> getAll() {
        List<Entity> must = mustShow();
        if (must.isEmpty() && !LoveOFSzhSword.hasBans()) return delegate.getAll();
        List<Entity> out = new ArrayList<>();
        for (Entity entity : delegate.getAll()) {
            if (!LoveOFSzhSword.isBanned(entity)) out.add(entity);
        }
        out.addAll(must);
        return out;
    }

    /**
     * Forge 的实体表与不限定位置的 {@code @e} 走这条
     */
    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> action) {
        delegate.get(test, skipBanned(action));
        offer(test, action, null);
    }

    @Override
    public void get(AABB box, Consumer<Entity> action) {
        List<Entity> must = mustShow();
        if (must.isEmpty() && !LoveOFSzhSword.hasBans()) {
            delegate.get(box, action);
            return;
        }
        Set<Integer> missing = watchIds(must);
        delegate.get(box, entity -> {
            if (LoveOFSzhSword.isBanned(entity)) return;
            missing.remove(entity.getId());
            action.accept(entity);
        });
        for (Entity entity : must) {
            if (missing.contains(entity.getId()) && entity.getBoundingBox().intersects(box)) action.accept(entity);
        }
    }

    /**
     * {@code @e} 带位置限定时走这条
     */
    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> action) {
        List<Entity> must = mustShow();
        if (must.isEmpty() && !LoveOFSzhSword.hasBans()) {
            delegate.get(test, box, action);
            return;
        }
        Set<Integer> missing = watchIds(must);
        delegate.get(test, box, candidate -> {
            if (LoveOFSzhSword.isBanned(candidate)) return AbortableIterationConsumer.Continuation.CONTINUE;
            missing.remove(candidate.getId());
            return action.accept(candidate);
        });
        for (Entity entity : must) {
            if (!missing.contains(entity.getId())) continue;
            if (!entity.getBoundingBox().intersects(box)) continue;
            U cast = test.tryCast(entity);
            if (cast != null && action.accept(cast) == AbortableIterationConsumer.Continuation.ABORT) return;
        }
    }

    /**
     * 该露面、但原表里已经没有的：本 level 里够格玩家 + 还活着的 LxEntity
     */
    private List<Entity> mustShow() {
        List<Entity> out = new ArrayList<>(2);
        for (Player player : LoveOFSzhSword.mustShowPlayers(level)) {
            if (delegate.get(player.getUUID()) == player) continue;
            out.add(player);
        }
        for (LxEntity lx : LxEntity.mustShowIn(level)) {
            if (delegate.get(lx.getUUID()) == lx) continue;
            out.add(lx);
        }
        return out;
    }

    private <U extends Entity> void offer(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> action, AABB box) {
        for (Entity must : mustShow()) {
            if (box != null && !must.getBoundingBox().intersects(box)) continue;
            U cast = test.tryCast(must);
            if (cast != null && action.accept(cast) == AbortableIterationConsumer.Continuation.ABORT) return;
        }
    }

    /**
     * 人可能从 byId 被摘了但区块表里还在，那样 delegate 自己就会交出来 —— 记一笔免得重复
     */
    private static Set<Integer> watchIds(List<Entity> must) {
        Set<Integer> ids = new HashSet<>(must.size());
        for (Entity entity : must) ids.add(entity.getId());
        return ids;
    }

    /**
     * 把这台 server level 的实体表整个换成空表（死亡维度那种"谁也看不见"）。
     * 归位说明：原先这是剑里的 replaceEntityGetter + 一个内嵌 EntityGetter 空壳类 ——
     * 同一个"表该露出什么"的判断散在物品类里。现在统一在本类：{@link #empty()} 是唯一空态表示。
     */
    public static void installEmpty(net.minecraft.world.level.Level world) {
        if (!(world instanceof net.minecraft.server.level.ServerLevel serverLevel)) return;
        try {
            java.lang.reflect.Field entityManagerField = com.lx.loveofszh.util.ClassTool.findFieldByType(
                    net.minecraft.server.level.ServerLevel.class,
                    net.minecraft.world.level.entity.PersistentEntitySectionManager.class);
            Object entityManager = entityManagerField.get(serverLevel);
            java.lang.reflect.Field getterField = com.lx.loveofszh.util.ClassTool.findFieldByType(
                    net.minecraft.world.level.entity.PersistentEntitySectionManager.class,
                    net.minecraft.world.level.entity.LevelEntityGetter.class);
            getterField.set(entityManager, empty());
        } catch (Exception e) {
            System.err.println("[*] entity getter error");
            e.printStackTrace();
        }
    }

    private static <U extends Entity> AbortableIterationConsumer<U> skipBanned(AbortableIterationConsumer<U> inner) {
        return candidate -> LoveOFSzhSword.isBanned(candidate)
                ? AbortableIterationConsumer.Continuation.CONTINUE
                : inner.accept(candidate);
    }

    /**
     * 本 level 的玩家名单：Server 走 players()，Client 走 players()；其它 level 一律空表
     */
    public static List<? extends Player> playersOf(Level level) {
        try {
            if (level instanceof ServerLevel serverLevel) return serverLevel.players();
            if (level instanceof net.minecraft.client.multiplayer.ClientLevel clientLevel) return clientLevel.players();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSEntityGetter.skipBanned", ignored);
        }
        return List.of();
    }
}
