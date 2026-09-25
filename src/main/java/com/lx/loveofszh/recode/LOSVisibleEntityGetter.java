package com.lx.loveofszh.recode;

import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 实体表的「点名」角色：表里有什么，完全由这份名单决定，原表一眼都不看。
 * 剑开着 FuckRender 时用这条 —— 主人（防缴械开着时是所有主人）必须被 {@code @e}、
 * 实体遍历、AABB 查询都数得出来，而其它实体一个都不许露。
 *
 * <p>合并自两份逐字重复的实现：{@code Util.PlayerOnlyEntityGetter}（零引用）与
 * {@code Mixins.PlayerOnlyEntityGetter}，另外顶掉旧的 {@code recode.LevelEntityGetter}
 * （只装一个 player、且从来没人 new 它，等于隐形孤儿）。
 *
 * <p>与 {@link LOSEntityGetter} 的分工：那张表是给别人的表加规则（换可见性），
 * 这张表自己就是内容源（换成员）。还有一个"既能点名又能跟着原表走"的形状在
 * {@code Mixins.clGetEntities} 里以匿名类存在（主人 + 本局的 LxEntity 实例，
 * 且 LxEntity.ALL_INSTANCES 每帧在变），那种活名单不并进这里——快照进快照出，语义会失真。
 */
public final class LOSVisibleEntityGetter implements LevelEntityGetter<Entity> {

    private final List<Player> owners;

    public LOSVisibleEntityGetter(List<Player> owners) {
        this.owners = owners;
    }

    /** 只有一个主人时的写法，等价于 {@code new LOSVisibleEntityGetter(List.of(p))}。 */
    public static LOSVisibleEntityGetter of(Player owner) {
        return new LOSVisibleEntityGetter(Collections.singletonList(owner));
    }

    @Override
    public @Nullable Entity get(int id) {
        for (Player p : owners) if (p.getId() == id) return p;
        return null;
    }

    @Override
    public @Nullable Entity get(UUID uuid) {
        for (Player p : owners) if (p.getUUID().equals(uuid)) return p;
        return null;
    }

    @Override
    public Iterable<Entity> getAll() {
        return Collections.unmodifiableList(owners);
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> consumer) {
        for (Player p : owners) {
            U u = test.tryCast(p);
            if (u != null) consumer.accept(u);
        }
    }

    @Override
    public void get(AABB aabb, Consumer<Entity> consumer) {
        for (Player p : owners) if (aabb.contains(p.position())) consumer.accept(p);
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, AbortableIterationConsumer<U> consumer) {
        for (Player p : owners) {
            if (!aabb.contains(p.position())) continue;
            U u = test.tryCast(p);
            if (u != null) consumer.accept(u);
        }
    }
}
