package com.lx.loveofszh.entity;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.lang.reflect.Field;

public final class LxEntityGuard {
    private LxEntityGuard() {
    }

    public static void register() {
        MinecraftForge.EVENT_BUS.register(LxEntityGuard.class);
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        for (ServerLevel level : server.getAllLevels()) {
            try {
                LxEntity.repairGetterWrapperStatic(level);
            } catch (Exception ignored) {
            }
        }
        for (LxEntity entity : LxEntity.ALL_INSTANCES) {
            try {
                entity.deathTime = 0;
                entity.hurtTime = 0;
                entity.hurtDuration = 0;
                entity.noCulling = true;
                entity.isInPowderSnow = false;
                entity.wasInPowderSnow = false;
                entity.setOnGround(true);
                try {
                    entity.setPose(net.minecraft.world.entity.Pose.STANDING);
                } catch (Exception ignored) {
                }
                try {
                    entity.getEntityData().set(LivingEntity.DATA_HEALTH_ID, entity.getMaxHealth());
                } catch (Exception ignored) {
                }
                try {
                    Field rrField = Entity.class.getDeclaredField("removalReason");
                    rrField.setAccessible(true);
                    Object rr = rrField.get(entity);
                    if (rr != null) rrField.set(entity, null);
                } catch (Exception ignored) {
                }
                try {
                    Field lcField = Entity.class.getDeclaredField("levelCallback");
                    lcField.setAccessible(true);
                    Object lc = lcField.get(entity);
                    if (lc == null) {
                        Class<?> eilcClass = Class.forName("net.minecraft.world.level.entity.EntityInLevelCallback");
                        for (java.lang.reflect.Method m : eilcClass.getDeclaredMethods()) {
                            if (m.getName().contains("create") && m.getParameterCount() == 2) {
                                m.setAccessible(true);
                                lcField.set(entity, m.invoke(null, entity.level(), entity));
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
                if (entity.level() instanceof ServerLevel serverLevel) {
                    entity.deepRepairStorage(serverLevel);
                    entity.xo = 0.0;
                    entity.yo = -60.0;
                    entity.zo = 0.0;
                    entity.xRotO = 0.0F;
                    entity.yRotO = 0.0F;
                    entity.yHeadRotO = 0.0F;
                }
            } catch (Exception ignored) {
            }
        }
    }
}