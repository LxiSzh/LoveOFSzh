package com.lx.loveofszh.recode;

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

import java.util.*;
import java.util.function.Consumer;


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


    private static Set<Integer> watchIds(List<Entity> must) {
        Set<Integer> ids = new HashSet<>(must.size());
        for (Entity entity : must) ids.add(entity.getId());
        return ids;
    }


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

            com.lx.loveofszh.util.ClassTool.replaceClass(current, LOSEntityGetterAdapter.class);
            if (getterField.get(entityManager) instanceof LOSEntityGetterAdapter) return;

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
