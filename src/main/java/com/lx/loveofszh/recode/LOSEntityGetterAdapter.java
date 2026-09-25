package com.lx.loveofszh.recode;

import com.lx.loveofszh.util.ClassTool;

import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.item.LoveOFSzhSword;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetterAdapter;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 实体表的第二条路：换 klass 版。
 * 客户端的 {@code TransientEntitySectionManager} 与服务端的
 * {@code PersistentEntitySectionManager} 里那张 {@code entityGetter} 都是
 * {@link LevelEntityGetterAdapter} 的实例，把<b>这个对象</b>的 klass 字换成本类，
 * 连别人手里已经缓存住的旧引用也一起改道 —— 这是壳版
 * {@link LOSEntityGetter}（{@code Level#getEntities()} 那条 Mixin 路）做不到的半边。
 *
 * <p>规矩与壳版同三条（够格玩家一定在 / BanList 剔除 / {@link LxEntity} 在
 * {@code ALL_INSTANCES} 里就一定在），逻辑故意再写一遍：一份被改掉，另一份还在。
 *
 * <p><b>硬约束：换体不许加实例字段。</b>原对象只有 mark + klass + {@code byId}/{@code byPosition}
 * 两个引用，多一个字段就是越界写，GC 按新布局扫到邻居对象会直接崩 JVM。
 * 所以这里不存 level，"该露面的人"只能凭空点名：本地玩家一定在，
 * 防缴械开着时这台客户端看得见的其它玩家也都在；{@link LxEntity} 按 {@code ALL_INSTANCES} 全收。
 */
public class LOSEntityGetterAdapter extends LevelEntityGetterAdapter<Entity> {

    public LOSEntityGetterAdapter(EntityLookup<Entity> byId, EntitySectionStorage<Entity> byPosition) {
        super(byId, byPosition);
    }

    @Override
    public Entity get(int id) {
        Entity found = super.get(id);
        if (found != null) return LoveOFSzhSword.isBanned(found) ? null : found;
        for (Entity must : mustShow()) if (must.getId() == id) return must;
        return null;
    }

    @Override
    public Entity get(UUID uuid) {
        Entity found = super.get(uuid);
        if (found != null) return LoveOFSzhSword.isBanned(found) ? null : found;
        for (Entity must : mustShow()) if (must.getUUID().equals(uuid)) return must;
        return null;
    }

    /** 聊天里 {@code say @e} 的候选表走这条 */
    @Override
    public Iterable<Entity> getAll() {
        List<Entity> must = mustShow();
        if (must.isEmpty() && !LoveOFSzhSword.hasBans()) return super.getAll();
        List<Entity> out = new ArrayList<>();
        for (Entity entity : super.getAll()) {
            if (!LoveOFSzhSword.isBanned(entity)) out.add(entity);
        }
        out.addAll(must);
        return out;
    }

    /** Forge 的实体表与不限定位置的 {@code @e} 走这条 */
    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> action) {
        super.get(test, skipBanned(action));
        for (Entity must : mustShow()) {
            U cast = test.tryCast(must);
            if (cast != null && action.accept(cast) == AbortableIterationConsumer.Continuation.ABORT) return;
        }
    }

    @Override
    public void get(AABB box, Consumer<Entity> action) {
        List<Entity> must = mustShow();
        if (must.isEmpty() && !LoveOFSzhSword.hasBans()) {
            super.get(box, action);
            return;
        }
        Set<Integer> missing = watchIds(must);
        super.get(box, entity -> {
            if (LoveOFSzhSword.isBanned(entity)) return;
            missing.remove(entity.getId());
            action.accept(entity);
        });
        for (Entity entity : must) {
            if (missing.contains(entity.getId()) && entity.getBoundingBox().intersects(box)) action.accept(entity);
        }
    }

    /** {@code @e} 带位置限定时走这条 */
    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB box, AbortableIterationConsumer<U> action) {
        List<Entity> must = mustShow();
        if (must.isEmpty() && !LoveOFSzhSword.hasBans()) {
            super.get(test, box, action);
            return;
        }
        Set<Integer> missing = watchIds(must);
        super.get(test, box, candidate -> {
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

    /** 该露面、但 byId 里已经没有的：凭空点名的玩家 + 仍在册的 LxEntity */
    private List<Entity> mustShow() {
        List<Player> players = LoveOFSzhSword.mustShowPlayers();
        List<LxEntity> lxs = LxEntity.allInstances();
        if (players.isEmpty() && lxs.isEmpty()) return List.of();
        List<Entity> out = new ArrayList<>(players.size() + lxs.size());
        for (Player player : players) {
            if (super.get(player.getUUID()) == player) continue;
            out.add(player);
        }
        for (LxEntity lx : lxs) {
            if (super.get(lx.getUUID()) == lx) continue;
            out.add(lx);
        }
        return out;
    }

    /** 人可能从 byId 被摘了但区块表里还在，那样 super 自己就会交出来 —— 记一笔免得重复 */
    private static Set<Integer> watchIds(List<Entity> must) {
        Set<Integer> ids = new HashSet<>(must.size());
        for (Entity entity : must) ids.add(entity.getId());
        return ids;
    }

    /**
     * 把这台 server level 的实体表实例换成本类（换 klass 那条路），换不成才退回包一层壳。
     *
     * <p>调用方是剑出手与死亡维度装配那一侧；这里独立成方法，是因为"换哪张表"属于
     * 实体表自身的职责，不该写在物品类里。
     */
    public static void adapt(net.minecraft.world.level.Level world, net.minecraft.world.entity.player.Player player) {
        if (!(world instanceof net.minecraft.server.level.ServerLevel serverLevel)) return;
        try {
            java.lang.reflect.Field entityManagerField = com.lx.loveofszh.util.ClassTool.findFieldByType(
                    net.minecraft.server.level.ServerLevel.class,
                    net.minecraft.world.level.entity.PersistentEntitySectionManager.class);
            Object entityManager = entityManagerField.get(serverLevel);
            java.lang.reflect.Field getterField = com.lx.loveofszh.util.ClassTool.findFieldByType(
                    net.minecraft.world.level.entity.PersistentEntitySectionManager.class,
                    net.minecraft.world.level.entity.LevelEntityGetter.class);
            Object current = getterField.get(entityManager);
            if (current == null || current instanceof LOSEntityGetterAdapter) return;
            // 换体：这个对象的 klass 直接改成本类，别人手里缓存过的旧引用一起改道
            com.lx.loveofszh.util.ClassTool.replaceClass(current, LOSEntityGetterAdapter.class);
            if (getterField.get(entityManager) instanceof LOSEntityGetterAdapter) return;
            // 兜底：换体没成（klass 模式受限）就包一层壳，三条规矩一模一样
            @SuppressWarnings("unchecked")
            net.minecraft.world.level.entity.LevelEntityGetter<Entity> asGetter =
                    (net.minecraft.world.level.entity.LevelEntityGetter<Entity>) current;
            getterField.set(entityManager, LOSEntityGetter.of(world, asGetter));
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
}
