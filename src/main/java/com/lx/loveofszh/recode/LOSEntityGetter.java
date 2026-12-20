package com.lx.loveofszh.recode;

import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.service.LOSTrace;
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


    public static LOSEntityGetter empty() {
        return new LOSEntityGetter(null, NOBODY);
    }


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


    private static Set<Integer> watchIds(List<Entity> must) {
        Set<Integer> ids = new HashSet<>(must.size());
        for (Entity entity : must) ids.add(entity.getId());
        return ids;
    }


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
