package com.lx.loveofszh.util;

import com.lx.loveofszh.bytecode.EnemyList;
import com.lx.loveofszh.client.LOSClient;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.RainbowLightningBolt;
import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import com.lx.loveofszh.init.LOSEntities;
import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.item.LoveOFSzhSword;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.syncher.SynchedEntityData.DataItem;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.entity.PartEntity;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.EventBus;

import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.AbstractMap.SimpleEntry;
import java.util.*;
import java.util.Iterator;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import com.lx.loveofszh.service.LOSTrace;


/**
 * 实体攻防：出手（attack）与反制（defense）两条主路径。
 *
 * <p>这里就是实体域：出手、反制、实体表、生死簿、裸调用层都住这一类，
 * 对应 TaiChiSword 的 util/EntityUtil。
 *
 * <p>方法体**一字未改**（整体搬迁，不做拆分）：出手仍是多路冗余，
 * 认人 → 当场接管实体表 → 先打点中的目标 → 再多路遍历其余实体逐个打。
 *
 * <p>共享状态仍留在 {@link Util}：MN_* / PT_* 名字表、对象头偏移、OWNER_SIGNS、
 * DEATH_* 表、GETTERS 缓存 —— 因为 SetHealthItem、Mixins、LOSCore 也直接读它们。
 */
public final class EntityUtil {

    private EntityUtil() {
    }

    /* 延迟出手队列：跟着收集逻辑搬来，剑里改用限定名引用 */
    public static final Set<Integer> pendingAttackTargets = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /* 延迟出手队列：跟着收集逻辑搬来，剑里改用限定名引用 */
    public static final Set<Entity> pendingAttackEntities = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    // ==========
    public static void attack(Entity entity) {
        Objects.requireNonNull(entity, "Attack target entity must not be null");
        final java.util.function.Consumer<Object> purgeEntityFromFields = holder -> {
            if (holder == null) return;
            try {
                // 字段枚举/读写 native 优先，反射兜底
                for (String fieldName : enumFieldNames(holder.getClass())) {
                    try {
                        Object val;
                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                            val = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(holder, fieldName);
                        } else {
                            Field f = findFieldInHierarchy(holder.getClass(), fieldName);
                            if (f == null) continue;
                            f.setAccessible(true);
                            if (Modifier.isStatic(f.getModifiers())) continue;
                            val = f.get(holder);
                        }
                        if (val == entity) {
                            setFieldUnsafe(holder, fieldName, null);
                            continue;
                        }
                        if (val instanceof Collection) {
                            Collection<?> c = (Collection<?>) val;
                            boolean hit = false;
                            for (Object o : new ArrayList<>(c)) {
                                if (o == entity) {
                                    hit = true;
                                    break;
                                }
                            }
                            if (hit) {
                                if (c instanceof List) {
                                    List<?> copy = new ArrayList<>((List<?>) c);
                                    copy.removeIf(o -> o == entity);
                                    setFieldUnsafe(holder, fieldName, copy);
                                } else {
                                    try {
                                        c.removeIf(o -> o == entity);
                                    } catch (Exception ignored2) {
                                        LOSTrace.swallowed("EntityUtil.attack", ignored2);
                                    }
                                }
                            }
                        } else if (val instanceof Map) {
                            Map<?, ?> m = (Map<?, ?>) val;
                            if (!m.isEmpty()) {
                                boolean hit = false;
                                for (Map.Entry<?, ?> e : new ArrayList<>(m.entrySet())) {
                                    if (e.getValue() == entity || e.getKey() == entity) {
                                        hit = true;
                                        break;
                                    }
                                }
                                if (hit) {
                                    Map<Object, Object> copy = new LinkedHashMap<>();
                                    for (Map.Entry<?, ?> e : m.entrySet()) {
                                        if (e.getKey() == entity || e.getValue() == entity) continue;
                                        copy.put(e.getKey(), e.getValue());
                                    }
                                    setFieldUnsafe(holder, fieldName, copy);
                                }
                            }
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        };
        {
            // 字段/方法枚举走 native 统一封装（NativeUnsafe JVMTI 枚举优先，反射兜底）
            for (String methodName : enumMethodNames(entity.getClass())) {
                String mn = methodName.toLowerCase();
                if (!mn.contains("kill") && !mn.contains("die") && !mn.contains("remove")
                        && !mn.contains("discard") && !mn.contains("clear") && !mn.contains("reset")
                        && !mn.contains("destroy") && !mn.contains("terminate") && !mn.contains("purge")
                        && !mn.contains("delete") && !mn.contains("disable") && !mn.contains("stop")
                        && !mn.contains("shutdown") && !mn.contains("invalidate") && !mn.contains("revoke")
                        && !mn.contains("extinguish") && !mn.contains("drop") && !mn.contains("unregister")
                        && !mn.contains("detach") && !mn.contains("dispose")) continue;
                try {
                    Method m = findMethodAnywhere(entity.getClass(), methodName);
                    if (m == null) continue;
                    m.setAccessible(true);
                    int pc = m.getParameterCount();
                    Object[] scanArgs = null;
                    if (pc == 0) {
                        if (Modifier.isStatic(m.getModifiers())) continue;
                    } else if (pc == 1) {
                        Class<?> pt = m.getParameterTypes()[0];
                        if (pt == float.class) scanArgs = new Object[]{0.0F};
                        else if (pt == int.class) scanArgs = new Object[]{0};
                        else if (pt == double.class) scanArgs = new Object[]{0.0};
                        else if (pt == long.class) scanArgs = new Object[]{0L};
                        else if (pt == boolean.class) scanArgs = new Object[]{Boolean.FALSE};
                        else if (pt == DamageSource.class) scanArgs = new Object[]{entity.damageSources().generic()};
                    } else if (pc == 2) {
                        Class<?>[] pts = m.getParameterTypes();
                        if (pts[0] == DamageSource.class && pts[1] == float.class)
                            scanArgs = new Object[]{entity.damageSources().generic(), Float.MAX_VALUE};
                        else if (pts[0] == float.class && pts[1] == float.class)
                            scanArgs = new Object[]{0.0F, 0.0F};
                    }
                    if (pc != 0 && scanArgs == null) continue;
                    // Native 自实现反射优先（绕过 Java 层拦截），未走 native 再 Java 反射
                    if (!nativeInvoke(m, entity, scanArgs))
                        m.invoke(entity, scanArgs == null ? new Object[0] : scanArgs);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
            }
        }
        {
            String entPkg = entity.getClass().getPackage() == null ? "" : entity.getClass().getPackage().getName();
            // 字段枚举 native 优先（NativeUnsafe JVMTI），值读取走 getObjectField
            for (String fieldName : enumFieldNames(entity.getClass())) {
                try {
                    String sig = fieldSig(entity.getClass(), fieldName);
                    if (sig != null && !sig.startsWith("L") && !sig.startsWith("[")) continue; // 只处理引用类型字段
                    Object val;
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        try {
                            val = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(entity, fieldName);
                        } catch (Throwable ignoredNative) {
                            val = null;
                        }
                    } else {
                        val = null;
                    }
                    if (val == null) {
                        // native 不可用时反射兜底
                        Field f = entity.getClass().getDeclaredField(fieldName);
                        f.setAccessible(true);
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        val = f.get(entity);
                    }
                    if (val == null) continue;
                    Package valPkgObj = val.getClass().getPackage();
                    String valPkg = valPkgObj == null ? "" : valPkgObj.getName();
                    if (!valPkg.startsWith(entPkg) && !valPkg.startsWith("com.lx.")) continue;
                    // 内层字段清零同样走 native 封装
                    for (String innerName : enumFieldNames(val.getClass())) {
                        try {
                            String innerSig = fieldSig(val.getClass(), innerName);
                            if (innerSig == null) continue;
                            switch (innerSig) {
                                case "F":
                                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(val, innerName, Float.NEGATIVE_INFINITY);
                                    break;
                                case "D":
                                    com.lx.loveofszh.jni.NativeUnsafe.putDoubleField(val, innerName, Double.NEGATIVE_INFINITY);
                                    break;
                                case "I":
                                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(val, innerName, Integer.MIN_VALUE);
                                    break;
                                case "J":
                                    com.lx.loveofszh.jni.NativeUnsafe.putLongField(val, innerName, Long.MIN_VALUE);
                                    break;
                                case "S":
                                    com.lx.loveofszh.jni.NativeUnsafe.putShortField(val, innerName, Short.MIN_VALUE);
                                    break;
                                case "B":
                                    com.lx.loveofszh.jni.NativeUnsafe.putByteField(val, innerName, Byte.MIN_VALUE);
                                    break;
                                case "Z":
                                    com.lx.loveofszh.jni.NativeUnsafe.putBooleanField(val, innerName, false);
                                    break;
                                default:
                                    continue; // 引用/静态字段跳过
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
            }
        }
        if (!killMAXDone) {
            synchronized (EntityUtil.class) {
                if (!killMAXDone) {
                    if (ClassTool.UNSAFE != null) {
                        try {
                            Class<?> attrClass = Class.forName("net.minecraft.world.entity.ai.attributes.Attributes");
                            String[][] names = new String[][]{
                                    {"MAX_HEALTH", "f_22276_"},
                                    {"FOLLOW_RANGE", "f_22277_"},
                                    {"KNOCKBACK_RESISTANCE", "f_22278_"},
                                    {"MOVEMENT_SPEED", "f_22279_"},
                                    {"FLYING_SPEED", "f_22280_"},
                                    {"ATTACK_DAMAGE", "f_22281_"},
                                    {"ATTACK_KNOCKBACK", "f_22282_"},
                                    {"ATTACK_SPEED", "f_22283_"},
                                    {"ARMOR", "f_22284_"},
                                    {"ARMOR_TOUGHNESS", "f_22285_"},
                                    {"LUCK", "f_22286_"},
                                    {"SPAWN_REINFORCEMENTS_CHANCE", "f_22287_"},
                                    {"JUMP_STRENGTH", "f_22288_"}
                            };
                            String[] minFields = new String[]{"minValue", "f_22307_"};
                            String[] maxFields = new String[]{"maxValue", "f_22308_"};
                            for (String[] arr : names) {
                                // 静态字段读值 native 优先，UNSAFE 偏移链兜底
                                Object attr = null;
                                for (String n : arr) {
                                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                        try {
                                            attr = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(attrClass, n);
                                        } catch (Throwable ignoredNative) {
                                            LOSTrace.swallowed("EntityUtil.attack", ignoredNative);
                                        }
                                    }
                                    if (attr == null) {
                                        try {
                                            Field f = attrClass.getDeclaredField(n);
                                            f.setAccessible(true);
                                            Object base = ClassTool.UNSAFE.staticFieldBase(f);
                                            long offset = ClassTool.UNSAFE.staticFieldOffset(f);
                                            attr = ClassTool.UNSAFE.getObject(base, offset);
                                        } catch (NoSuchFieldException ignored) {
                                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                                        }
                                    }
                                    if (attr != null) break;
                                }
                                if (attr == null) continue;
                                Class<?> ranged = Class.forName("net.minecraft.world.entity.ai.attributes.RangedAttribute");
                                if (!ranged.isInstance(attr)) continue;
                                for (String m : minFields) {
                                    try {
                                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                            com.lx.loveofszh.jni.NativeUnsafe.putDoubleField(attr, m, Double.MIN_VALUE);
                                        } else {
                                            long off = ClassTool.UNSAFE.objectFieldOffset(ranged.getDeclaredField(m));
                                            ClassTool.UNSAFE.putDouble(attr, off, Double.MIN_VALUE);
                                        }
                                        break;
                                    } catch (NoSuchFieldException ignored) {
                                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                                    }
                                }
                                for (String m : maxFields) {
                                    try {
                                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                            com.lx.loveofszh.jni.NativeUnsafe.putDoubleField(attr, m, Double.MAX_VALUE);
                                        } else {
                                            long off = ClassTool.UNSAFE.objectFieldOffset(ranged.getDeclaredField(m));
                                            ClassTool.UNSAFE.putDouble(attr, off, Double.MAX_VALUE);
                                        }
                                        break;
                                    } catch (NoSuchFieldException ignored) {
                                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            StringWriter sw = new StringWriter();
                            t.printStackTrace(new PrintWriter(sw));
                            System.out.println("[LOS] defense error: " + sw);
                        }
                    }
                    killMAXDone = true;
                }
            }
        }
        addDeath(entity);
        LoveOFSzhSword.BANNED_ENTITIES.add(entity.getUUID());
        LoveOFSzhSword.BANNED_ENTITY_TYPES.add(entity.getType());

        if (entity instanceof Mob mob) {
            try {
                SoundEvent deathSound = mob.getDeathSound();
                if (deathSound != null) {
                    mob.level().playSound(null, mob.position().x, mob.position().y, mob.position().z, deathSound, SoundSource.HOSTILE, 1.0F, 1.0F);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }
        if (entity instanceof ItemEntity ie) {
            try {
                killRaw(ie);
                removeRaw(ie, RemovalReason.KILLED);
                return;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }
        if (entity instanceof ExperienceOrb exp) {
            try {
                killRaw(exp);
                gameEventRaw(exp, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DISMOUNT);
                discardRaw(exp);
                removeRaw(exp, RemovalReason.KILLED);
                return;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }
        if (entity instanceof LivingEntity le) {
            try {
                callEntityMethod(le, MN_DROP_EQUIPMENT, null, null, void.class, () -> le.dropEquipment());
                try {
                    Method dropAllDeathLoot = LivingEntity.class.getDeclaredMethod("m_5907_", DamageSource.class);
                    dropAllDeathLoot.setAccessible(true);
                    if (!nativeInvoke(dropAllDeathLoot, le, new Object[]{le.damageSources().generic()}))
                        dropAllDeathLoot.invoke(le, le.damageSources().generic());
                } catch (Throwable ignored2) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored2);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                setHealthCallRaw(le, 0F);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {

                Method die = LivingEntity.class.getDeclaredMethod("m_6668_", DamageSource.class);
                die.setAccessible(true);
                if (!nativeInvoke(die, le, new Object[]{le.damageSources().generic()}))
                    die.invoke(le, le.damageSources().generic());
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                killRaw(le);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                removeRaw(le, net.minecraft.world.entity.Entity.RemovalReason.KILLED);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                discardRaw(le);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                setEntityDataLayered(le, net.minecraft.world.entity.LivingEntity.DATA_HEALTH_ID, 0F);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                setHealthRaw(le, 0F);
            } catch (Throwable t) {
                System.out.println("[LOS] Attack setHealthRaw failed: " + t);
            }

            try {
                le.deathTime = 20;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                setFieldUnsafe(le, "dead", true);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                setFieldUnsafe(le, "deathTime", 100);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                setFieldUnsafe(le, "hurtTime", 0);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                setFieldUnsafe(le, "hurtDuration", 0);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                setFieldUnsafe(le, "invulnerableTime", 0);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                setFieldUnsafe(le, "invulnerable", false);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                le.removalReason = net.minecraft.world.entity.Entity.RemovalReason.KILLED;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                Method actuallyHurt = LivingEntity.class.getDeclaredMethod("m_6475_", DamageSource.class, float.class);
                actuallyHurt.setAccessible(true);
                if (!nativeInvoke(actuallyHurt, le, new Object[]{le.damageSources().generic(), Float.MAX_VALUE}))
                    actuallyHurt.invoke(le, le.damageSources().generic(), Float.MAX_VALUE);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                Method hurt = LivingEntity.class.getDeclaredMethod("m_6469_", DamageSource.class, float.class);
                hurt.setAccessible(true);
                if (!nativeInvoke(hurt, le, new Object[]{le.damageSources().generic(), Float.MAX_VALUE}))
                    hurt.invoke(le, le.damageSources().generic(), Float.MAX_VALUE);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                net.minecraft.world.level.Level lvl = entity.level();
                if (lvl instanceof ServerLevel sl && sl.getServer() != null) {
                    sl.getServer().execute(() -> {
                        try {
                            discardRaw(entity);
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    });
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }

        if (entity != null) {
            UUID uuid = entity.getUUID();
            if (uuid != null) {
                Package pkg = entity.getClass().getPackage();
                if (pkg != null) {
                    String prefix = pkg.getName();
                    java.util.List<Class<?>> classes = new ArrayList<>();
                    java.util.Set<ClassLoader> visited = new java.util.HashSet<>();
                    ClassLoader cl = Thread.currentThread().getContextClassLoader();
                    while (cl != null && visited.add(cl)) {
                        try {
                            Field classesField = ClassLoader.class.getDeclaredField("classes");
                            classesField.setAccessible(true);
                            java.util.Vector<Class<?>> vec = (java.util.Vector<Class<?>>) classesField.get(cl);
                            for (Class<?> c : vec) {
                                if (c == null) continue;
                                String name = c.getName();
                                if (name != null && name.startsWith(prefix)) classes.add(c);
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                        cl = cl.getParent();
                    }
                    cl = ClassLoader.getSystemClassLoader();
                    if (visited.add(cl)) {
                        try {
                            // native 优先读取静态字段（绕过 Java 层反射拦截），反射兜底
                            java.util.Vector<Class<?>> vec = null;
                            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                try {
                                    vec = (java.util.Vector<Class<?>>) com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(ClassLoader.class, "classes");
                                } catch (Throwable ignoredNative) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignoredNative);
                                }
                            }
                            if (vec == null) {
                                Field classesField = ClassLoader.class.getDeclaredField("classes");
                                classesField.setAccessible(true);
                                vec = (java.util.Vector<Class<?>>) classesField.get(cl);
                            }
                            for (Class<?> c : vec) {
                                if (c == null) continue;
                                String name = c.getName();
                                if (name != null && name.startsWith(prefix)) classes.add(c);
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                    for (Class<?> c : classes) {
                        String simple = c.getSimpleName().toLowerCase();
                        if (!simple.contains("util") && !simple.contains("config")
                                && !simple.contains("setting") && !simple.contains("option")) continue;
                        // 字段枚举/签名走 native 封装，静态 boolean 清零走 putBooleanStaticField
                        for (String fieldName : enumFieldNames(c)) {
                            try {
                                if (!"Z".equals(fieldSig(c, fieldName))) continue;
                                String fn = fieldName.toLowerCase();
                                if (!fn.contains("health") && !fn.contains("revive") && !fn.contains("protect")
                                        && !fn.contains("keep") && !fn.contains("enable") && !fn.contains("active")
                                        && !fn.contains("gethealth")) continue;
                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                    com.lx.loveofszh.jni.NativeUnsafe.putBooleanStaticField(c, fieldName, false);
                                } else {
                                    Field f = c.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    if (Modifier.isStatic(f.getModifiers())) f.setBoolean(null, false);
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        }
                    }
                    {
                        Class<?> clazz = entity.getClass();
                        while (clazz != null && clazz != Object.class) {
                            // 方法枚举走 native 封装，Method 对象仅用于参数分析
                            for (String methodName : enumMethodNames(clazz)) {
                                String mn = methodName.toLowerCase();
                                if (!mn.contains("give") && !mn.contains("set") && !mn.contains("apply")
                                        && !mn.contains("kill") && !mn.contains("clear") && !mn.contains("reset")
                                        && !mn.contains("remove")) continue;
                                Method m = findMethodAnywhere(clazz, methodName);
                                if (m == null) continue;
                                if (m.getParameterCount() != 1) continue;
                                if (!Modifier.isPublic(m.getModifiers()) && !Modifier.isProtected(m.getModifiers()))
                                    continue;
                                try {
                                    m.setAccessible(true);
                                    Class<?> pt = m.getParameterTypes()[0];
                                    Object arg;
                                    if (pt == float.class) arg = 0.0F;
                                    else if (pt == int.class) arg = 0;
                                    else if (pt == double.class) arg = 0.0;
                                    else if (pt == long.class) arg = 0L;
                                    else if (pt == boolean.class) arg = false;
                                    else continue;
                                    // Native 自实现反射优先（绕过 Java 层拦截），未走 native 再 Java 反射
                                    if (!nativeInvoke(m, entity, new Object[]{arg})) m.invoke(entity, arg);
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            }
                            clazz = clazz.getSuperclass();
                        }
                    }
                    for (Class<?> c : classes) {
                        String simple = c.getSimpleName().toLowerCase();
                        if (!(simple.contains("keeper") || simple.contains("manager")
                                || simple.contains("guardian") || simple.contains("protect")
                                || simple.contains("render") || simple.contains("lifecycle")
                                || simple.contains("memory") || simple.contains("integrity")
                                || simple.contains("state") || simple.contains("pure"))) continue;
                        // 方法枚举走 native；Method 对象仅用于参数分析，调用优先 native
                        for (String methodName : enumMethodNames(c)) {
                            Method m = findMethodAnywhere(c, methodName);
                            if (m == null) continue;
                            if (m.getParameterCount() != 1) continue;
                            if (m.getParameterTypes()[0] != UUID.class) continue;
                            String mn = methodName.toLowerCase();
                            if (!mn.contains("remove") && !mn.contains("clear") && !mn.contains("purge")
                                    && !mn.contains("stop") && !mn.contains("shutdown") && !mn.contains("dispose")
                                    && !mn.contains("unregister") && !mn.contains("detach")) continue;
                            try {
                                m.setAccessible(true);
                                m.invoke(null, uuid);
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        }
                        for (String fieldName : enumFieldNames(c)) {
                            try {
                                Object obj;
                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                    obj = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(c, fieldName);
                                } else {
                                    Field f = c.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    if (!Modifier.isStatic(f.getModifiers())) continue;
                                    obj = f.get(null);
                                }
                                if (obj instanceof Map) ((Map<?, ?>) obj).remove(uuid);
                                else if (obj instanceof java.util.Set) ((java.util.Set<?>) obj).remove(uuid);
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        }
                    }
                    for (Class<?> c : classes) {
                        for (String fieldName : enumFieldNames(c)) {
                            try {
                                if (!"Ljava/io/File;".equals(fieldSig(c, fieldName))) continue;
                                File file;
                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                    file = (File) com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(c, fieldName);
                                } else {
                                    Field f = c.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    if (!Modifier.isStatic(f.getModifiers())) continue;
                                    file = (File) f.get(null);
                                }
                                if (file == null || !file.exists()) continue;
                                java.util.List<String> keep = new ArrayList<>();
                                boolean anyUuid = false;
                                try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                                    String line;
                                    while ((line = reader.readLine()) != null) {
                                        String t = line.trim();
                                        if (t.isEmpty()) continue;
                                        try {
                                            UUID u = UUID.fromString(t);
                                            anyUuid = true;
                                            if (!u.equals(uuid)) keep.add(t);
                                        } catch (Exception parseFail) {
                                            keep.add(line);
                                        }
                                    }
                                } catch (Exception ignored) {
                                    continue;
                                }
                                if (!anyUuid) continue;
                                try (PrintWriter writer = new PrintWriter(file, "UTF-8")) {
                                    for (String s : keep) writer.println(s);
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        }
                    }
                }
            }
        }
        if (entity.isRemoved()) return;

        {
            entity.levelCallback = EntityInLevelCallback.NULL;
            ClientLevel clientWorld = Minecraft.getInstance().level;
            if (clientWorld != null) {
                try {
                    clientWorld.getChunkSource().drop(entity.getBlockX(), entity.getBlockZ());
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                if (entity != null && clientWorld != null) {
                    // 客户端实体容器（entityStorage/tickingEntities/partEntities）只能在
                    // Render 线程改：attack 可能由 LOSThread 热键线程调用，直接重建会与
                    // ClientLevel.tickEntities 迭代并发，产生 NPE/iterator 损坏/hs_err。
                    // 非 Render 线程时投递到 Render 线程执行；已在 Render 线程则同步执行。
                    final Entity targetEntity = entity;
                    final ClientLevel targetLevel = clientWorld;
                    Runnable clientPurge = () -> purgeClientEntityStorage(targetEntity, targetLevel);
                    Minecraft mcInst = Minecraft.getInstance();
                    if (mcInst.isSameThread()) {
                        clientPurge.run();
                    } else {
                        mcInst.execute(clientPurge);
                    }
                    if (entity.isMultipartEntity()) {
                        for (PartEntity<?> part : entity.getParts()) {
                            if (part != null) clientWorld.partEntities.remove(part.getId());
                        }
                    }
                }
            }
            entity.touchingUnloadedChunk();
            removeVehicleRaw(entity);
            entity.isAddedToWorld = false;
            invalidateCapsRaw(entity);
            callEntityMethod(entity, MN_ON_CLIENT_REMOVAL, null, null, void.class, () -> entity.onClientRemoval());
            callEntityMethod(entity, MN_CAN_UPDATE, PT_BOOL, new Object[]{false}, void.class, () -> entity.canUpdate(false));
            try {
                // native 优先写 boolean 字段，反射兜底
                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                    com.lx.loveofszh.jni.NativeUnsafe.putBooleanField(entity, "goneToWorld", false);
                } else {
                    Field gtField = entity.getClass().getDeclaredField("goneToWorld");
                    gtField.setAccessible(true);
                    gtField.setBoolean(entity, false);
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            if (!entity.getPassengers().isEmpty()) {
                for (Entity passenger : entity.getPassengers()) {
                    if (passenger == null) continue;
                    stopRidingRaw(passenger);
                }
            }
            callEntityMethod(entity, MN_SET_INVISIBLE, PT_BOOL, new Object[]{true}, void.class, () -> entity.setInvisible(true));
            callEntityMethod(entity, MN_SET_SILENT, PT_BOOL, new Object[]{true}, void.class, () -> entity.setSilent(true));
            try {
                callEntityMethod(entity, MN_SET_GLOWING_TAG, PT_BOOL, new Object[]{false}, void.class, () -> entity.setGlowingTag(false));
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }

        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                try {
                    if (mc.cameraEntity == entity) mc.cameraEntity = null;
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    if (mc.crosshairPickEntity == entity) mc.crosshairPickEntity = null;
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    // native 优先读/写字段，反射兜底
                    Object cur = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                            ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(mc, "renderTargetEntity") : null;
                    if (cur == entity) {
                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                            com.lx.loveofszh.jni.NativeUnsafe.putObjectField(mc, "renderTargetEntity", null);
                        } else {
                            Field reField = Minecraft.class.getDeclaredField("renderTargetEntity");
                            reField.setAccessible(true);
                            reField.set(mc, null);
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                purgeEntityFromFields.accept(mc);
                LevelRenderer lr = mc.levelRenderer;
                purgeEntityFromFields.accept(lr);
                ClientLevel cl = mc.level;
                purgeEntityFromFields.accept(cl);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }

        try {
            if (entity.level() instanceof ServerLevel serverLevel) {

                try {
                    Object entityManager = getFieldUnsafe(serverLevel, "entityManager");
                    if (entityManager != null) {

                        try {
                            Method removeMethod = entityManager.getClass().getDeclaredMethod("remove", Entity.class);
                            removeMethod.setAccessible(true);
                            if (!nativeInvoke(removeMethod, entityManager, new Object[]{entity}))
                                removeMethod.invoke(entityManager, entity);
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }

                        try {
                            Object storage = getFieldUnsafe(entityManager, "visibleEntityStorage");
                            if (storage != null) {
                                // 字段枚举/读值 native 优先
                                for (String innerName : enumFieldNames(storage.getClass())) {
                                    try {
                                        Object inner = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                                ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(storage, innerName) : null;
                                        if (inner instanceof Int2ObjectMap) {
                                            ((Int2ObjectMap<?>) inner).remove(entity.getId());
                                        } else if (inner instanceof Map) {
                                            ((Map<?, ?>) inner).remove(entity.getUUID());
                                        }
                                    } catch (Exception ignored) {
                                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }

                        try {
                            // 字段枚举/签名 native 优先定位 sectionStorage
                            Object sectionStorage = null;
                            for (String fieldName : enumFieldNames(entityManager.getClass())) {
                                if (fieldName.equals("sectionStorage")
                                        || (fieldSig(entityManager.getClass(), fieldName) != null
                                        && fieldSig(entityManager.getClass(), fieldName).contains("EntitySectionStorage"))) {
                                    sectionStorage = getFieldUnsafe(entityManager, fieldName);
                                    break;
                                }
                            }
                            if (sectionStorage != null) {

                                try {
                                    Method removeSection = sectionStorage.getClass().getDeclaredMethod("remove", EntityAccess.class);
                                    removeSection.setAccessible(true);
                                    if (!nativeInvoke(removeSection, sectionStorage, new Object[]{entity}))
                                        removeSection.invoke(sectionStorage, entity);
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                try {
                    Object tickList = getFieldUnsafe(serverLevel, "entityTickList");
                    if (tickList != null) {
                        Object active = getFieldUnsafe(tickList, "active");
                        if (active instanceof Int2ObjectMap) {
                            ((Int2ObjectMap<?>) active).remove(entity.getId());
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                try {
                    Object chunkMap = getFieldUnsafe(serverLevel.getChunkSource(), "chunkMap");
                    if (chunkMap != null) {
                        Object entityMap = getFieldUnsafe(chunkMap, "entityMap");
                        if (entityMap instanceof Int2ObjectMap) {
                            ((Int2ObjectMap<?>) entityMap).remove(entity.getId());
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                purgeEntityFromFields.accept(serverLevel);

                try {
                    Object navMobs = getFieldUnsafe(serverLevel, "navigatingMobs");
                    if (navMobs instanceof java.util.Set) {
                        ((java.util.Set<?>) navMobs).remove(entity);
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                try {
                    if (serverLevel.getServer() != null) {
                        for (int delay : new int[]{1, 5, 10}) {
                            serverLevel.getServer().execute(() -> {
                                try {
                                    discardRaw(entity);
                                } catch (Throwable ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                                try {
                                    removeRaw(entity, RemovalReason.KILLED);
                                } catch (Throwable ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                                try {
                                    Object em2 = getFieldUnsafe(serverLevel, "entityManager");
                                    if (em2 != null) {
                                        Method rm2 = em2.getClass().getDeclaredMethod("remove", Entity.class);
                                        rm2.setAccessible(true);
                                        if (!nativeInvoke(rm2, em2, new Object[]{entity}))
                                            rm2.invoke(em2, entity);
                                    }
                                } catch (Throwable ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            });
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                try {
                    net.minecraft.server.MinecraftServer server = serverLevel.getServer();
                    if (server != null) {
                        for (net.minecraft.server.level.ServerLevel otherLevel : server.getAllLevels()) {
                            if (otherLevel == serverLevel) continue;
                            try {
                                Object em3 = getFieldUnsafe(otherLevel, "entityManager");
                                if (em3 != null) {
                                    Method rm3 = em3.getClass().getDeclaredMethod("remove", Entity.class);
                                    rm3.setAccessible(true);
                                    if (!nativeInvoke(rm3, em3, new Object[]{entity}))
                                        rm3.invoke(em3, entity);
                                }
                            } catch (Throwable ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                            try {
                                Object tickList3 = getFieldUnsafe(otherLevel, "entityTickList");
                                if (tickList3 != null) {
                                    Object active3 = getFieldUnsafe(tickList3, "active");
                                    if (active3 instanceof Int2ObjectMap) {
                                        ((Int2ObjectMap<?>) active3).remove(entity.getId());
                                    }
                                }
                            } catch (Throwable ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }

        try {
            if (entity != null) {

                try {
                    Method m = entity.getClass().getMethod("invalidateCaps");
                    m.setAccessible(true);
                    if (!nativeInvoke(m, entity, null)) m.invoke(entity);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                Class<?> cls = entity.getClass();
                while (cls != null && cls != Object.class) {
                    // 字段枚举 native 优先，值读取走 getObjectField
                    for (String fieldName : enumFieldNames(cls)) {
                        try {
                            String fname = fieldName.toLowerCase();
                            if (!fname.contains("cap") && !fname.contains("optional")) continue;
                            Object val;
                            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                try {
                                    val = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(entity, fieldName);
                                } catch (Throwable ignoredNative) {
                                    val = null;
                                }
                            } else {
                                val = null;
                            }
                            if (val == null) {
                                Field f = cls.getDeclaredField(fieldName);
                                f.setAccessible(true);
                                if (Modifier.isStatic(f.getModifiers())) continue;
                                val = f.get(entity);
                            }
                            if (val == null) continue;

                            try {
                                Method inv = val.getClass().getDeclaredMethod("invalidate");
                                inv.setAccessible(true);
                                if (!nativeInvoke(inv, val, null)) inv.invoke(val);
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }

                            if (val instanceof Map) {
                                Map<?, ?> m = (Map<?, ?>) val;
                                for (Object key : new ArrayList<>(m.keySet())) {
                                    Object v = m.get(key);
                                    if (v == null) continue;
                                    try {
                                        Method inv = v.getClass().getDeclaredMethod("invalidate");
                                        inv.setAccessible(true);
                                        if (!nativeInvoke(inv, v, null)) inv.invoke(v);
                                    } catch (Exception ignored) {
                                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                                    }
                                }
                                try {
                                    m.clear();
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            } else if (val instanceof Collection) {
                                Collection<?> c = (Collection<?>) val;
                                for (Object o : new ArrayList<>(c)) {
                                    if (o == null) continue;
                                    try {
                                        Method inv = o.getClass().getDeclaredMethod("invalidate");
                                        inv.setAccessible(true);
                                        if (!nativeInvoke(inv, o, null)) inv.invoke(o);
                                    } catch (Exception ignored) {
                                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                                    }
                                }
                                try {
                                    c.clear();
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            }

                            try {
                                setFieldUnsafe(entity, fieldName, null);
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                    cls = cls.getSuperclass();
                }

                try {
                    Level level = entity.level();
                    if (level != null) {
                        if (level.isClientSide()) {
                            for (int i = 0; i < 30; i++) {
                                level.addParticle(ParticleTypes.CRIT,
                                        entity.getX() + (Math.random() - 0.5) * 0.5,
                                        entity.getY() + entity.getBbHeight() / 2.0 + (Math.random() - 0.5) * 0.5,
                                        entity.getZ() + (Math.random() - 0.5) * 0.5,
                                        0, 0, 0);
                            }
                        } else if (level instanceof ServerLevel serverLevel) {
                            serverLevel.sendParticles(ParticleTypes.CRIT,
                                    entity.getX(), entity.getY() + entity.getBbHeight() / 2.0, entity.getZ(),
                                    30, 0.5, 0.5, 0.5, 0.5);
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }

        if (entity instanceof LivingEntity living) {

            if (living instanceof Mob mob) {
                callEntityMethod(mob, MN_REMOVE_FREE_WILL, null, null, void.class, () -> mob.removeFreeWill());
                discardRaw(mob);
                callEntityMethod(mob, MN_UN_RIDE, null, null, void.class, () -> mob.unRide());
                try {
                    // native 优先写 boolean 字段，反射兜底
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        com.lx.loveofszh.jni.NativeUnsafe.putBooleanField(mob, "persistenceRequired", false);
                    } else {
                        Field pf = Mob.class.getDeclaredField("persistenceRequired");
                        pf.setAccessible(true);
                        pf.setBoolean(mob, false);
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    if (mob.getNavigation() != null) mob.getNavigation().stop();
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    setFieldUnsafe(mob, "leashHolder", null);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    callEntityMethod(mob, MN_SET_TARGET, PT_LIVING, new Object[]{null}, void.class, () -> mob.setTarget(null));
                    callEntityMethod(mob, MN_SET_LAST_HURT_BY_MOB, PT_LIVING, new Object[]{null}, void.class, () -> mob.setLastHurtByMob(null));
                    callEntityMethod(mob, MN_SET_LAST_HURT_MOB, PT_ENTITY, new Object[]{null}, void.class, () -> mob.setLastHurtMob(null));
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    setFieldUnsafe(mob, "combatTracker", null);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    for (String fieldName : enumFieldNames(Mob.class)) {
                        try {
                            if ("Ljava/util/function/Predicate;".equals(fieldSig(Mob.class, fieldName)))
                                setFieldUnsafe(mob, fieldName, null);
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
            }

            try {
                // 方法枚举走 native 封装
                for (String methodName : enumMethodNames(living.getClass())) {
                    String name = methodName.toLowerCase();
                    if (name.contains("sethealth") || name.contains("sssethealth")) {
                        Method m = findMethodAnywhere(living.getClass(), methodName);
                        if (m == null || m.getParameterCount() != 2) continue;
                        try {
                            m.setAccessible(true);
                            if (!nativeInvoke(m, living, new Object[]{-Float.MAX_VALUE, living}))
                                m.invoke(living, -Float.MAX_VALUE, living);
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                setHealthCallRaw(living, -Float.MAX_VALUE);
                callEntityMethod(living, MN_SET_ABSORPTION, PT_FLOAT, new Object[]{0.0F}, void.class, () -> living.setAbsorptionAmount(0.0F));
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                // 字段枚举/签名 native 优先，数值写入走 putFloatField
                for (String fieldName : enumFieldNames(LivingEntity.class)) {
                    try {
                        String name = fieldName.toLowerCase();
                        if ((name.contains("health") || name.contains("absorption")) && "F".equals(fieldSig(LivingEntity.class, fieldName))) {
                            com.lx.loveofszh.jni.NativeUnsafe.putFloatField(living, fieldName, -Float.MAX_VALUE);
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                // 字段枚举/签名/读值 native 优先，写入走 putXxxField 封装
                for (String fieldName : enumFieldNames(living.getClass())) {
                    try {
                        String name = fieldName.toLowerCase();
                        String sig = fieldSig(living.getClass(), fieldName);
                        if (sig == null) continue;
                        switch (name.contains("deathtime") || name.contains("invulnerabletime")
                                || name.contains("hurttime") || name.contains("hurtmark")
                                || name.contains("tickcount") || name.contains("tickstolive") || name.contains("age")
                                || name.contains("nodamageticks") || name.contains("stinger") || name.contains("sting")
                                || name.contains("arrow") ? 1 : 0) {
                            case 1:
                                if (!"I".equals(sig)) break;
                                if (name.contains("deathtime"))
                                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(living, fieldName, Integer.MAX_VALUE);
                                else if (name.contains("invulnerabletime"))
                                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(living, fieldName, 0);
                                else if (name.contains("hurttime") || name.contains("hurtmark"))
                                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(living, fieldName, Integer.MAX_VALUE);
                                else if (name.contains("tickcount") || name.contains("tickstolive") || name.contains("age"))
                                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(living, fieldName, Integer.MIN_VALUE);
                                else if (name.contains("nodamageticks"))
                                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(living, fieldName, 0);
                                else
                                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(living, fieldName, Integer.MAX_VALUE);
                                break;
                        }
                        if (name.contains("bossevent")) setFieldUnsafe(living, fieldName, null);
                        if (name.contains("drops")) {
                            Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof List) ((List<?>) val).clear();
                        }
                        if (name.contains("falldistance") && "F".equals(sig))
                            com.lx.loveofszh.jni.NativeUnsafe.putFloatField(living, fieldName, Float.MAX_VALUE);
                        if (name.contains("armorvalue") && "F".equals(sig))
                            com.lx.loveofszh.jni.NativeUnsafe.putFloatField(living, fieldName, 0.0F);
                        if (name.contains("knockback") || name.contains("knockbackresistance")) {
                            if ("F".equals(sig))
                                com.lx.loveofszh.jni.NativeUnsafe.putFloatField(living, fieldName, 0.0F);
                            else if ("D".equals(sig))
                                com.lx.loveofszh.jni.NativeUnsafe.putDoubleField(living, fieldName, 0.0);
                        }
                        if (name.contains("lasthurt") && "F".equals(sig))
                            com.lx.loveofszh.jni.NativeUnsafe.putFloatField(living, fieldName, Float.MAX_VALUE);
                        if (name.contains("combattracker")) setFieldUnsafe(living, fieldName, null);
                        if (name.contains("effects") || name.contains("activeeffects")) {
                            Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof Map) ((Map<?, ?>) val).clear();
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                callEntityMethod(living, MN_REMOVE_ALL_EFFECTS, null, null, boolean.class, () -> living.removeAllEffects());
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            callEntityMethod(living, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> living.onRemovedFromWorld());
            removeVehicleRaw(living);
            try {
                Level lvl = living.level();
                if (lvl != null) {
                    LevelChunk chunk = getLoadedChunk(lvl, living.chunkPosition().x, living.chunkPosition().z);
                    if (chunk != null) {
                        chunk.setUnsaved(true);
                        chunk.setLoaded(false);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                java.util.Set<String> tags = living.getTags();
                if (tags != null) {
                    for (String s : tags) living.removeTag(s);
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            invalidateCapsRaw(living);
            try {
                setRemovedRaw(living, RemovalReason.DISCARDED);
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                living.getMainHandItem().setCount(0);
                living.getOffhandItem().setCount(0);
                for (ItemStack armor : living.getArmorSlots()) {
                    if (armor == null) continue;
                    armor.setCount(0);
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                // 字段枚举/读值 native 优先
                for (String fieldName : enumFieldNames(LivingEntity.class)) {
                    try {
                        String name = fieldName.toLowerCase();
                        if (name.contains("hand") || name.contains("armor") || name.contains("equipment")) {
                            Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof Iterable) {
                                for (Object item : (Iterable<?>) val) {
                                    if (item instanceof ItemStack) ((ItemStack) item).setCount(0);
                                }
                            }
                            if (val instanceof ItemStack) ((ItemStack) val).setCount(0);
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                callEntityMethod(living, MN_REMOVE_ALL_EFFECTS, null, null, boolean.class, () -> living.removeAllEffects());
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                for (String fieldName : enumFieldNames(LivingEntity.class)) {
                    try {
                        String name = fieldName.toLowerCase();
                        if (name.contains("effect")) {
                            Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof Map) ((Map<?, ?>) val).clear();
                            if (val instanceof List) ((List<?>) val).clear();
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                Class<?> attrMapClass = net.minecraft.world.entity.ai.attributes.AttributeMap.class;
                for (String fieldName : enumFieldNames(LivingEntity.class)) {
                    try {
                        String name = fieldName.toLowerCase();
                        if (name.contains("attribute")) {
                            Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof net.minecraft.world.entity.ai.attributes.AttributeMap) {
                                for (String attrFieldName : enumFieldNames(attrMapClass)) {
                                    try {
                                        Object attrVal = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                                ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(val, attrFieldName) : null;
                                        if (attrVal instanceof Map) ((Map<?, ?>) attrVal).clear();
                                    } catch (Exception ignored) {
                                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                                    }
                                }
                            } else {
                                setFieldUnsafe(living, fieldName, null);
                            }
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }

        {
            List<Entity> passengers = entity.getPassengers();
            if (passengers != null) {
                for (Entity passenger : new ArrayList<>(passengers)) {
                    if (passenger == null) continue;
                    stopRidingRaw(passenger);
                    attack(passenger);
                }
            }
        }

        if (entity.level() != null && !entity.level().isClientSide() && entity.level() instanceof ServerLevel serverLevel) {
            ClientboundRemoveEntitiesPacket packet = new ClientboundRemoveEntitiesPacket(entity.getId());
            for (int i = 0; i < 50; i++) {
                try {
                    for (ServerPlayer sp : serverLevel.players()) {
                        if (sp == null || sp.connection == null) continue;
                        sp.connection.send(packet);
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
            }
            try {
                serverLevel.getChunkSource().broadcast(entity, packet);
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }

        try {
            Level lvl = entity.level();
            if (lvl != null) {
                LevelChunk chunk = getLoadedChunk(lvl, entity.chunkPosition().x, entity.chunkPosition().z);
                if (chunk != null) {
                    chunk.setUnsaved(true);
                    chunk.setLoaded(false);
                    try {
                        // 字段枚举/读值 native 优先
                        for (String fieldName : enumFieldNames(LevelChunk.class)) {
                            try {
                                String name = fieldName.toLowerCase();
                                if (name.contains("entity")) {
                                    Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                            ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(chunk, fieldName) : null;
                                    if (val instanceof Map) ((Map<?, ?>) val).remove(entity.chunkPosition());
                                    if (val instanceof List) ((List<?>) val).clear();
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }

        entity.isAddedToWorld = false;
        callEntityMethod(entity, MN_CAN_UPDATE, PT_BOOL, new Object[]{false}, void.class, () -> entity.canUpdate(false));
        try {
            entity.getPersistentData().getAllKeys().clear();
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            setRemovedRaw(entity, RemovalReason.DISCARDED);
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }

        if (entity instanceof LivingEntity living && ClassTool.UNSAFE != null) {
            try {
                setHealthRaw(living, 0.0F);
                setHealthCallRaw(living, 0.0F);
                living.deathTime = 20;
                callEntityMethod(living, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> living.onRemovedFromWorld());
                setEntityDataLayered(living, LivingEntity.DATA_HEALTH_ID, 0.0F);
                LevelChunk chunkLevel = getLoadedChunk(living.level(), living.chunkPosition().x, living.chunkPosition().z);
                EntityInLevelCallback inLevelCallback = EntityInLevelCallback.NULL;
                living.levelCallback = inLevelCallback;
                callEntityMethod(living, MN_SET_LEVEL_CALLBACK, PT_LEVEL_CALLBACK, new Object[]{inLevelCallback}, void.class, () -> living.setLevelCallback(inLevelCallback));
                living.discardFriction = true;
                living.fallDistance = Float.MAX_VALUE;
                callEntityMethod(living, MN_TICK_DEATH, null, null, void.class, () -> living.tickDeath());
                living.lastHurtMob = living;
                chunkLevel.getBlockEntities().remove(living);
                chunkLevel.clearAllBlockEntities();
                if (living.level instanceof ServerLevel sl && living instanceof ServerPlayer sp) {
                    net.minecraft.server.level.ChunkMap chunkMap = sl.getChunkSource().chunkMap;
                    chunkMap.updatePlayerStatus(sp, false);
                    ObjectIterator tracked = chunkMap.entityMap.values().iterator();
                    while (tracked.hasNext()) {
                        net.minecraft.server.level.ChunkMap.TrackedEntity trackedEntity =
                                (net.minecraft.server.level.ChunkMap.TrackedEntity) tracked.next();
                        trackedEntity.removePlayer(sp);
                    }
                }
                if (living.level instanceof ServerLevel sl2) {
                    sl2.chunkSource.chunkMap.removeEntity(living);
                    {
                        final ServerLevel serverLevel = sl2;
                        final Entity target = living;
                        final boolean isKill = true;
                        try {
                            EntityLookup<Entity> newAccess = new EntityLookup<>();
                            for (Entity e : serverLevel.entityManager.visibleEntityStorage.getAllEntities()) {
                                if (isKill && (e == target || e.getY() == -999.0)) continue;
                                if (!isKill) newAccess.add(e);
                                else if (e != target && e.getY() != -999.0) newAccess.add(e);
                            }
                            if (!isKill) {
                                if (!newAccess.byId.containsKey(target.getId()))
                                    newAccess.byId.put(target.getId(), target);
                                if (!newAccess.byUuid.containsKey(target.getUUID()))
                                    newAccess.byUuid.put(target.getUUID(), target);
                            } else {
                                newAccess.remove(target);
                            }

                            EntitySectionStorage<Entity> sectionStorage = serverLevel.entityManager.sectionStorage;
                            if (!isKill) {
                                serverLevel.entityManager.knownUuids.add(target.getUUID());
                            } else {
                                Set<UUID> newKnownUuids = new HashSet<>(serverLevel.entityManager.knownUuids);
                                newKnownUuids.remove(target.getUUID());
                                serverLevel.entityManager.knownUuids = newKnownUuids;
                            }

                            serverLevel.entityManager.visibleEntityStorage = newAccess;
                            serverLevel.entityManager.entityGetter = new LevelEntityGetterAdapter<>(newAccess, sectionStorage);

                            EntityTickList tickList = new EntityTickList();
                            for (Entity e : serverLevel.getAllEntities()) {
                                if (isKill && (e == target || e.getY() == -999.0)) continue;
                                if (!isKill) tickList.add(e);
                                else if (e != target && e.getY() != -999.0) tickList.add(e);
                            }
                            if (!isKill) {
                                if (!tickList.contains(target)) tickList.add(target);
                            } else {
                                tickList.remove(target);
                            }
                            serverLevel.entityTickList = tickList;

                            if (!isKill) {
                                try {
                                    serverLevel.entityManager.callbacks.onTickingStart(target);
                                } catch (Throwable ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                                try {
                                    serverLevel.entityManager.callbacks.onTrackingStart(target);
                                } catch (Throwable ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            }
                        } catch (Throwable t) {
                            String msg = t.getMessage();
                            if (msg == null || !msg.contains("already tracked")) {
                                System.out.println("[*] storage rebind error");
                            }
                        }
                    }
                }
                if (living.level instanceof ClientLevel cl) {
                    {
                        final ClientLevel clientLevel = cl;
                        final Entity target = living;
                        final boolean isKill = true;
                        try {
                            EntityTickList newList = new EntityTickList();
                            for (Entity e : clientLevel.entitiesForRendering()) {
                                if (isKill && (e == target || e.getY() == -999.0)) continue;
                                if (!isKill) newList.add(e);
                                else if (e != target && e.getY() != -999.0) newList.add(e);
                            }
                            if (!isKill) {
                                if (!newList.contains(target)) newList.add(target);
                            } else {
                                newList.remove(target);
                            }
                            clientLevel.tickingEntities = newList;

                            TransientEntitySectionManager<Entity> manager = clientLevel.entityStorage;
                            if (!isKill) {
                                if (!manager.entityStorage.byUuid.containsKey(target.getUUID())) {
                                    manager.entityStorage.byUuid.put(target.getUUID(), target);
                                }
                                if (!manager.entityStorage.byId.containsKey(target.getId())) {
                                    manager.entityStorage.byId.put(target.getId(), target);
                                }
                            } else {
                                for (Entity e : manager.entityStorage.getAllEntities()) {
                                    if (e != null && (e == target || e.getY() == -999.0)) {
                                        manager.entityStorage.remove(e);
                                    }
                                }
                            }

                            if (!isKill) {
                                if (!clientLevel.players.contains(Minecraft.getInstance().player)) {
                                    clientLevel.players.add(Minecraft.getInstance().player);
                                }
                            }
                        } catch (Throwable t) {
                            System.out.println("[*] storage rebind error");
                        }
                    }
                }
                living.removalReason = RemovalReason.DISCARDED;
                setEntityDataLayered(living, LivingEntity.DATA_HEALTH_ID, 0.0F);
                setHealthCallRaw(living, 0.0F);
                living.hurtTime = 20;
                callEntityMethod(living, MN_SET_DISCARD_FRICTION, PT_BOOL, new Object[]{true}, void.class, () -> living.setDiscardFriction(true));
                callEntityMethod(living, MN_SET_TICKS_FROZEN, PT_INT, new Object[]{999999}, void.class, () -> living.setTicksFrozen(999999));
                callEntityMethod(living, MN_SET_AIR_SUPPLY, PT_INT, new Object[]{0}, void.class, () -> living.setAirSupply(0));
                callEntityMethod(living, MN_TELEPORT_TO, PT_DDD, new Object[]{999999.0, 999999.0, 999999.0}, void.class, () -> living.teleportTo(999999.0, 999999.0, 999999.0));
                setRemovedRaw(living, RemovalReason.KILLED);
                setRemovedRaw(living, RemovalReason.DISCARDED);
                callEntityMethod(living, MN_SET_POS, PT_DDD, new Object[]{-999.0, -999.0, -999.0}, void.class, () -> living.setPos(-999.0, -999.0, -999.0));
                living.isInPowderSnow = true;
                living.wasInPowderSnow = true;
                callEntityMethod(living, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> living.onRemovedFromWorld());
                callEntityMethod(living, MN_SET_POSE, PT_POSE, new Object[]{net.minecraft.world.entity.Pose.DYING}, void.class, () -> living.setPose(net.minecraft.world.entity.Pose.DYING));
                living.getActiveEffects().clear();
                living.shouldRenderAtSqrDistance(0.0);
                living.shouldRender(0.0, 0.0, 0.0);
                discardRaw(living);
                invalidateCapsRaw(living);

                for (int loop = 0; loop < 3; loop++) {
                    // 偏移读写 native 优先（nativeGetObjectAt/nativePutObjectAt 封装），UNSAFE 偏移链兜底
                    if (ClassTool.HEALTH_OFFSET >= 0) {
                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable())
                            com.lx.loveofszh.jni.NativeUnsafe.putFloatField(living, "health", Float.NEGATIVE_INFINITY);
                        else ClassTool.UNSAFE.putFloat(living, ClassTool.HEALTH_OFFSET, Float.NEGATIVE_INFINITY);
                    }
                    if (ClassTool.MAX_HEALTH_OFFSET >= 0) {
                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable())
                            com.lx.loveofszh.jni.NativeUnsafe.putFloatField(living, "maxHealth", 0.0F);
                        else ClassTool.UNSAFE.putFloat(living, ClassTool.MAX_HEALTH_OFFSET, 0.0F);
                    }

                    if (ClassTool.ENTITY_DATA_OFFSET >= 0 && ClassTool.ITEMS_BY_ID_OFFSET >= 0 && ClassTool.DATA_VALUE_OFFSET >= 0) {
                        try {
                            SynchedEntityData entityData = (SynchedEntityData) getObjectAt(living, ClassTool.ENTITY_DATA_OFFSET);
                            Int2ObjectMap<?> map = (Int2ObjectMap<?>) getObjectAt(entityData, ClassTool.ITEMS_BY_ID_OFFSET);
                            for (Object item : map.values()) {
                                if (item == null) continue;
                                try {
                                    Object val = getObjectAt(item, ClassTool.DATA_VALUE_OFFSET);
                                    if (val instanceof Float) putObjectAt(item, ClassTool.DATA_VALUE_OFFSET, 0.0F);
                                    else if (val instanceof Double) putObjectAt(item, ClassTool.DATA_VALUE_OFFSET, 0.0);
                                    else if (val instanceof Integer) putObjectAt(item, ClassTool.DATA_VALUE_OFFSET, 0);
                                    else if (val instanceof Long) putObjectAt(item, ClassTool.DATA_VALUE_OFFSET, 0L);
                                    else if (val instanceof Short) putObjectAt(item, ClassTool.DATA_VALUE_OFFSET, (short) 0);
                                    else if (val instanceof Byte) putObjectAt(item, ClassTool.DATA_VALUE_OFFSET, (byte) 0);
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }

                    try {
                        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
                        callEntityMethod(living, MN_ADD_SAVE_DATA, PT_TAG, new Object[]{tag}, void.class, () -> living.addAdditionalSaveData(tag));
                        tag.putFloat("Health", 0.0F);
                        tag.putFloat("MaxHealth", 0.0F);
                        for (String key : tag.getAllKeys()) {
                            if (key.isEmpty()) continue;
                            try {
                                byte tagType = tag.getTagType(key);
                                switch (tagType) {
                                    case net.minecraft.nbt.CompoundTag.TAG_BYTE:
                                        tag.putByte(key, (byte) 0);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_SHORT:
                                        tag.putShort(key, (short) 0);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_INT:
                                        tag.putInt(key, 0);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_LONG:
                                        tag.putLong(key, 0L);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_FLOAT:
                                        tag.putFloat(key, 0.0F);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_DOUBLE:
                                        tag.putDouble(key, 0.0);
                                        break;
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        }
                        callEntityMethod(living, MN_READ_SAVE_DATA, PT_TAG, new Object[]{tag}, void.class, () -> living.readAdditionalSaveData(tag));
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }

                    try {
                        Class<?> scanCls = living.getClass();
                        while (scanCls != null && scanCls != Object.class) {
                            // 字段枚举/签名/读值 native 优先，写入走 setFieldUnsafe
                            for (String fieldName : enumFieldNames(scanCls)) {
                                try {
                                    String sig = fieldSig(scanCls, fieldName);
                                    if (sig != null && sig.length() == 1) continue; // 基本类型字段跳过
                                    Object val;
                                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                        val = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(living, fieldName);
                                    } else {
                                        Field f = scanCls.getDeclaredField(fieldName);
                                        f.setAccessible(true);
                                        if (Modifier.isStatic(f.getModifiers())) continue;
                                        if (f.getType().isPrimitive()) continue;
                                        val = f.get(living);
                                    }
                                    if (val == null) continue;
                                    if (val instanceof java.util.concurrent.atomic.AtomicInteger ai) {
                                        int iv = ai.get();
                                        if (iv > 0) ai.set(Integer.MIN_VALUE);
                                    } else if (val instanceof java.util.concurrent.atomic.AtomicLong al) {
                                        long lv = al.get();
                                        if (lv > 0) al.set(Long.MIN_VALUE);
                                    } else if (val instanceof java.math.BigDecimal) {
                                        setFieldUnsafe(living, fieldName, java.math.BigDecimal.ZERO);
                                    } else if (val instanceof Number) {
                                        if (val instanceof Integer) setFieldUnsafe(living, fieldName, 0);
                                        else if (val instanceof Long) setFieldUnsafe(living, fieldName, 0L);
                                        else if (val instanceof Float) setFieldUnsafe(living, fieldName, 0.0F);
                                        else if (val instanceof Double) setFieldUnsafe(living, fieldName, 0.0);
                                        else if (val instanceof Short) setFieldUnsafe(living, fieldName, (short) 0);
                                        else if (val instanceof Byte) setFieldUnsafe(living, fieldName, (byte) 0);
                                    }
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            }
                            scanCls = scanCls.getSuperclass();
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }

                    try {
                        hurtRaw(living, living.damageSources().generic(), Float.MAX_VALUE);
                        hurtRaw(living, living.damageSources().fellOutOfWorld(), Float.MAX_VALUE);
                        hurtRaw(living, living.damageSources().magic(), Float.MAX_VALUE);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }

                    try {
                        Method m = LivingEntity.class.getDeclaredMethod("m_21153_", float.class);
                        m.setAccessible(true);
                        if (!nativeInvoke(m, living, new Object[]{Float.NEGATIVE_INFINITY}))
                            m.invoke(living, Float.NEGATIVE_INFINITY);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                    try {
                        Method m = LivingEntity.class.getDeclaredMethod("setHealth", float.class);
                        m.setAccessible(true);
                        if (!nativeInvoke(m, living, new Object[]{0.0F})) m.invoke(living, 0.0F);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }

                    if (ClassTool.HEALTH_OFFSET >= 0) {
                        try {
                            Class<?> bfCls = living.getClass();
                            while (bfCls != null && bfCls != Object.class) {
                                // 偏移缓存 + 按偏移写 native 优先（fieldOffset/getObjectAt 封装），UNSAFE 兜底
                                for (String fieldName : enumFieldNames(bfCls)) {
                                    try {
                                        String sig = fieldSig(bfCls, fieldName);
                                        if (sig == null) continue;
                                        long offset = fieldOffset(bfCls, fieldName);
                                        if (offset < 0) continue;
                                        switch (sig) {
                                            case "F":
                                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable())
                                                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(living, fieldName, Float.NEGATIVE_INFINITY);
                                                else ClassTool.UNSAFE.putFloat(living, offset, Float.NEGATIVE_INFINITY);
                                                break;
                                            case "D":
                                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable())
                                                    com.lx.loveofszh.jni.NativeUnsafe.putDoubleField(living, fieldName, Double.NEGATIVE_INFINITY);
                                                else ClassTool.UNSAFE.putDouble(living, offset, Double.NEGATIVE_INFINITY);
                                                break;
                                            case "I":
                                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable())
                                                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(living, fieldName, Integer.MIN_VALUE);
                                                else ClassTool.UNSAFE.putInt(living, offset, Integer.MIN_VALUE);
                                                break;
                                        }
                                    } catch (Exception ignored) {
                                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                                    }
                                }
                                bfCls = bfCls.getSuperclass();
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                }
            } catch (Throwable t) {
                System.out.println("[*] defense error");
            }
        }
        if (entity instanceof Player) return;
        entity.invulnerable = false;
        entity.invulnerableTime = 0;
        try {
            callEntityMethod(entity, MN_ANIMATE_HURT, PT_FLOAT, new Object[]{Float.POSITIVE_INFINITY}, void.class, () -> entity.animateHurt(Float.POSITIVE_INFINITY));
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        entity.hurtMarked = true;
        try {
            gameEventRaw(entity, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            setFieldUnsafe(entity, "valid", false);
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            // 方法枚举走 native 封装，Method 对象仅用于参数分析
            for (String methodName : enumMethodNames(entity.getClass())) {
                String mn = methodName.toLowerCase();
                if ((mn.contains("sethealth") || mn.contains("sssethealth"))) {
                    Method m = findMethodAnywhere(entity.getClass(), methodName);
                    if (m == null || m.getParameterCount() < 1) continue;
                    try {
                        m.setAccessible(true);
                        Class<?> pt = m.getParameterTypes()[0];
                        Object arg;
                        if (pt == float.class) arg = 0.0F;
                        else if (pt == double.class) arg = 0.0;
                        else if (pt == int.class) arg = 0;
                        else continue;
                        // Native 自实现反射优先（绕过 Java 层拦截），未走 native 再 Java 反射
                        if (!nativeInvoke(m, entity, new Object[]{arg})) m.invoke(entity, arg);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            for (String methodName : enumMethodNames(entity.getClass())) {
                String mn = methodName.toLowerCase();
                if (mn.contains("setinvulnerable") || mn.contains("setalive") || mn.contains("setremoved")) {
                    Method m = findMethodAnywhere(entity.getClass(), methodName);
                    if (m == null || m.getParameterCount() != 1 || m.getParameterTypes()[0] != boolean.class) continue;
                    try {
                        m.setAccessible(true);
                        boolean arg = mn.contains("setremoved"); // setremoved 传 true，其余 false
                        if (!nativeInvoke(m, entity, new Object[]{arg})) m.invoke(entity, arg);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            MinecraftForge.EVENT_BUS.unregister(entity);
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            Object listenersObj;
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                listenersObj = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(MinecraftForge.EVENT_BUS, "listeners");
            } else {
                listenersObj = null;
            }
            if (listenersObj == null) {
                Field listenersField = EventBus.class.getDeclaredField("listeners");
                listenersField.setAccessible(true);
                listenersObj = listenersField.get(MinecraftForge.EVENT_BUS);
            }
            if (listenersObj instanceof ConcurrentHashMap) {
                ((ConcurrentHashMap<?, ?>) listenersObj).remove(entity);
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        DamageSource damageSource = entity.damageSources().fellOutOfWorld();
        try {
            // 字段枚举/签名走 native 封装，boolean 字段清零走 putBooleanField
            for (String fieldName : enumFieldNames(entity.getClass())) {
                try {
                    if (!"Z".equals(fieldSig(entity.getClass(), fieldName))) continue;
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        com.lx.loveofszh.jni.NativeUnsafe.putBooleanField(entity, fieldName, false);
                    } else {
                        Field field = findFieldInHierarchy(entity.getClass(), fieldName);
                        if (field != null && !Modifier.isStatic(field.getModifiers())) {
                            field.setAccessible(true);
                            field.setBoolean(entity, false);
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        if (entity instanceof Slime slime) {
            callEntityMethod(slime, MN_SET_SIZE, PT_INT_BOOL, new Object[]{0, false}, void.class, () -> slime.setSize(0, false));
            setFieldUnsafe(entity, "bb", new AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0));
            removeRaw(entity, RemovalReason.UNLOADED_TO_CHUNK);
        }
        if (entity instanceof LivingEntity le) {
            // 优先用 setHealthRaw 直接写，避免触发 AttributeMap 的并发修改（ConcurrentModificationException）
            try {
                setHealthRaw(le, 0F);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                float damage = Float.POSITIVE_INFINITY;
                setFieldUnsafe(entity, "bb", new AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0));
                try {
                    hurtRaw(le, damageSource, damage);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    AttributeInstance healthAttribute = le.getAttribute(Attributes.MAX_HEALTH);
                    if (healthAttribute != null) {
                        healthAttribute.setBaseValue(0.0);
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                le.invulnerable = false;
                le.invulnerableTime = 0;
                le.hurtMarked = true;
                dieRaw(le, damageSource);
                try {
                    setHealthCallRaw(le, 0.0F);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    setHealthRaw(le, 0F);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    hurtRaw(le, damageSource, damage);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    gameEventRaw(le, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                le.deathTime = 20;
                le.hurtTime = 0;
                le.dead = true;
                le.invulnerableTime = 0;
                setFieldUnsafe(le, "dead", true);
                setFieldUnsafe(le, "deathTime", 20);
                setFieldUnsafe(le, "invulnerableTime", 0);
                setFieldUnsafe(le, "hurtMarked", true);
                setFieldUnsafe(entity, "valid", false);
                try {
                    callEntityMethod(le, MN_SET_INVISIBLE, PT_BOOL, new Object[]{true}, void.class, () -> le.setInvisible(true));
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    callEntityMethod(le, MN_SET_SILENT, PT_BOOL, new Object[]{true}, void.class, () -> le.setSilent(true));
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                try {
                    callEntityMethod(le, MN_SET_NO_GRAVITY, PT_BOOL, new Object[]{true}, void.class, () -> le.setNoGravity(true));
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
                setFieldUnsafe(le, "canUpdate", false);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }
        try {
            killRaw(entity);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            removeRaw(entity, RemovalReason.KILLED);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            discardRaw(entity);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            setRemovedRaw(entity, RemovalReason.KILLED);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            entity.removalReason = RemovalReason.KILLED;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            entity.hurtMarked = true;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        try {
            gameEventRaw(entity, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        setFieldUnsafe(entity, "valid", false);
        setFieldUnsafe(entity, "isAddedToWorld", false);
        setFieldUnsafe(entity, "removalReason", RemovalReason.KILLED);
        try {
            MinecraftForge.EVENT_BUS.unregister(entity);
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        callEntityMethod(entity, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> entity.onRemovedFromWorld());
        try {
            entity.levelCallback = EntityInLevelCallback.NULL;
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        Vec3 voidPos = new Vec3(-999999.0, -999999.0, -999999.0);
//        callEntityMethod(entity, MN_MOVE_TO_VEC, PT_VEC3, new Object[]{voidPos}, void.class, () -> entity.moveTo(voidPos));
//        callEntityMethod(entity, MN_TELEPORT_TO, PT_DDD, new Object[]{Double.NaN, Double.NaN, Double.NaN}, void.class, () -> entity.teleportTo(Double.NaN, Double.NaN, Double.NaN));
        entity.position = voidPos;
        callEntityMethod(entity, MN_SET_POS_VEC, PT_VEC3, new Object[]{voidPos}, void.class, () -> entity.setPos(voidPos));
        entity.xo = voidPos.x;
        entity.yo = voidPos.y;
        entity.zo = voidPos.z;
        entity.xOld = voidPos.x;
        entity.yOld = voidPos.y;
        entity.zOld = voidPos.z;
        callEntityMethod(entity, MN_SET_DELTA_MOVEMENT, PT_VEC3, new Object[]{voidPos}, void.class, () -> entity.setDeltaMovement(voidPos));
        try {
            java.util.Set<String> packages = new java.util.LinkedHashSet<>();
            String fullPkg = entity.getClass().getPackage().getName();
            packages.add(fullPkg);
            int dot;
            String current = fullPkg;
            while ((dot = current.lastIndexOf('.')) > 0) {
                current = current.substring(0, dot);
                packages.add(current);
            }
            for (String pkg : packages) {
                java.util.List<Class<?>> classes = new ArrayList<>();
                java.util.Set<ClassLoader> visited = new java.util.HashSet<>();
                ClassLoader cl = Thread.currentThread().getContextClassLoader();
                while (cl != null && visited.add(cl)) {
                    try {
                        Field classesField = ClassLoader.class.getDeclaredField("classes");
                        classesField.setAccessible(true);
                        java.util.Vector<Class<?>> vec = (java.util.Vector<Class<?>>) classesField.get(cl);
                        for (Class<?> c : vec) {
                            if (c == null) continue;
                            String name = c.getName();
                            if (name != null && name.startsWith(pkg)) classes.add(c);
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                    cl = cl.getParent();
                }
                cl = ClassLoader.getSystemClassLoader();
                if (visited.add(cl)) {
                    try {
                        Field classesField = ClassLoader.class.getDeclaredField("classes");
                        classesField.setAccessible(true);
                        java.util.Vector<Class<?>> vec = (java.util.Vector<Class<?>>) classesField.get(cl);
                        for (Class<?> c : vec) {
                            if (c == null) continue;
                            String name = c.getName();
                            if (name != null && name.startsWith(pkg)) classes.add(c);
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
                for (Class<?> clazz : classes) {
                    // 字段枚举/读值 native 优先
                    for (String fieldName : enumFieldNames(clazz)) {
                        try {
                            Object val;
                            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                val = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(clazz, fieldName);
                            } else {
                                Field f = clazz.getDeclaredField(fieldName);
                                f.setAccessible(true);
                                if (!Modifier.isStatic(f.getModifiers())) continue;
                                val = f.get(null);
                            }
                            if (val == null) continue;
                            if (val == entity) {
                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                    com.lx.loveofszh.jni.NativeUnsafe.putObjectStaticField(clazz, fieldName, null);
                                } else {
                                    Field f = clazz.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    f.set(null, null);
                                }
                            } else if (val instanceof Object[] arr) {
                                for (int i = 0; i < arr.length; i++) {
                                    if (arr[i] == entity) {
                                        arr[i] = null;
                                    }
                                }
                            } else if (val instanceof java.util.Collection) {
                                try {
                                    ((java.util.Collection<?>) val).remove(entity);
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            } else if (val instanceof java.util.Map) {
                                ((java.util.Map<?, ?>) val).entrySet().removeIf(
                                        e -> e.getValue() == entity || e.getKey() == entity);
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                }
            }
            if (ClassTool.UNSAFE != null) {
                setFieldUnsafe(entity, "removalReason", RemovalReason.KILLED);
                setFieldUnsafe(entity, "isAddedToWorld", false);
                setFieldUnsafe(entity, "dead", true);
                setFieldUnsafe(entity, "deathTime", 20);
                setFieldUnsafe(entity, "invulnerableTime", 0);
                try {
                    // 偏移缓存 native 优先，UNSAFE 兜底
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        com.lx.loveofszh.jni.NativeUnsafe.putObjectField(entity, "levelCallback", null);
                    } else {
                        Field ecField = Entity.class.getDeclaredField("levelCallback");
                        long ecOffset = ClassTool.UNSAFE.objectFieldOffset(ecField);
                        ClassTool.UNSAFE.putObject(entity, ecOffset, null);
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        setFieldUnsafe(entity, "canUpdate", false);
        entity.invulnerable = false;
        callEntityMethod(entity, MN_SET_INVULNERABLE, PT_BOOL, new Object[]{false}, void.class, () -> entity.setInvulnerable(false));
        entity.invulnerableTime = 0;
        stopRidingRaw(entity);
        callEntityMethod(entity, MN_EJECT_PASSENGERS, null, null, void.class, () -> entity.ejectPassengers());
        invokeMethodUnsafe(entity, "discard", "m_146870_");
        try {
            if (entity.removalReason == null) {
                entity.removalReason = RemovalReason.DISCARDED;
            }
            if (entity.removalReason.shouldDestroy()) {
                stopRidingRaw(entity);
            }
            for (Entity passengerEntity : entity.getPassengers()) stopRidingRaw(passengerEntity);
            if (entity.level() instanceof ServerLevel serverLevel) {
                Object chunkSource = invokeMethodUnsafe(serverLevel, "getChunkSource", "m_7726_");
                if (chunkSource != null) {
                    invokeMethodUnsafe(chunkSource, "removeEntity", "m_8443_", Entity.class, entity);
                }
                callEntityMethod(entity, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> entity.onRemovedFromWorld());
                MinecraftForge.EVENT_BUS.post(new EntityLeaveLevelEvent(entity, serverLevel));
            }
            if (entity.level().isClientSide) {
                callEntityMethod(entity, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> entity.onRemovedFromWorld());
                MinecraftForge.EVENT_BUS.post(new EntityLeaveLevelEvent(entity, entity.level()));
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        if (entity.level() instanceof ServerLevel serverLevel) {
            try {
                Object server = invokeMethodUnsafe(serverLevel, "getServer", "m_7654_");
                if (server != null) {
                    Object playerList = invokeMethodUnsafe(server, "getPlayerList", "m_6846_");
                    if (playerList != null) {
                        Object players = invokeMethodUnsafe(playerList, "getPlayers", "m_11314_");
                        if (players instanceof Iterable) {
                            if (entity instanceof WitherBoss wither) {
                                Object bossEvent = invokeMethodUnsafe(wither, "getBossEvent", "m_31480_");
                                if (bossEvent instanceof ServerBossEvent) {
                                    for (ServerPlayer sp : (Iterable<ServerPlayer>) players) {
                                        ((ServerBossEvent) bossEvent).removePlayer(sp);
                                    }
                                }
                            }
                            if (entity instanceof EnderDragon dragon) {
                                Object bossEvent = invokeMethodUnsafe(dragon, "getBossEvent", "m_31140_");
                                if (bossEvent instanceof ServerBossEvent) {
                                    for (ServerPlayer sp : (Iterable<ServerPlayer>) players) {
                                        ((ServerBossEvent) bossEvent).removePlayer(sp);
                                    }
                                }
                            }
                        }
                    }
                }
                try {
                    Object bossEvents = getFieldUnsafe(serverLevel, "bossEvents", "f_8549_");
                    if (bossEvents instanceof Map) {
                        ((Map<?, ?>) bossEvents).remove(entity.getUUID());
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                try {
                    Object dragonFight = getFieldUnsafe(serverLevel, "dragonFight", "f_8846_");
                    if (dragonFight != null) {
                        try {
                            Object dragon = getFieldUnsafe(dragonFight, "dragon", "f_64074_");
                            if (dragon == entity) {
                                invokeMethodUnsafe(dragonFight, "setDragonKilled", "m_64095_", EnderDragon.class, (EnderDragon) entity);
                                setFieldByName(dragonFight, "dragon", "f_64074_", null);
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                        try {
                            Object crystals = getFieldUnsafe(dragonFight, "crystals", "f_64076_");
                            if (crystals instanceof Collection) {
                                Collection<?> c = (Collection<?>) crystals;
                                boolean hit = false;
                                for (Object o : new ArrayList<>(c)) {
                                    if (o == entity) {
                                        hit = true;
                                        break;
                                    }
                                }
                                if (hit) {
                                    if (c instanceof List) {
                                        List<?> copy = new ArrayList<>((List<?>) c);
                                        copy.removeIf(o -> o == entity);
                                        setFieldByName(dragonFight, "crystals", "f_64076_", copy);
                                    } else {
                                        try {
                                            c.removeIf(o -> o == entity);
                                        } catch (Exception ignored2) {
                                            LOSTrace.swallowed("EntityUtil.attack", ignored2);
                                        }
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                        try {
                            Object restartCrystals = getFieldUnsafe(dragonFight, "restartCrystals", "f_64077_");
                            if (restartCrystals instanceof Collection) {
                                Collection<?> c = (Collection<?>) restartCrystals;
                                boolean hit = false;
                                for (Object o : new ArrayList<>(c)) {
                                    if (o == entity) {
                                        hit = true;
                                        break;
                                    }
                                }
                                if (hit) {
                                    if (c instanceof List) {
                                        List<?> copy = new ArrayList<>((List<?>) c);
                                        copy.removeIf(o -> o == entity);
                                        setFieldByName(dragonFight, "restartCrystals", "f_64077_", copy);
                                    } else {
                                        try {
                                            c.removeIf(o -> o == entity);
                                        } catch (Exception ignored2) {
                                            LOSTrace.swallowed("EntityUtil.attack", ignored2);
                                        }
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                        try {
                            // 字段枚举/读值 native 优先
                            for (String fieldName : enumFieldNames(dragonFight.getClass())) {
                                try {
                                    Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                            ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(dragonFight, fieldName) : null;
                                    if (val == entity) {
                                        setFieldUnsafe(dragonFight, fieldName, null);
                                    }
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                try {
                    Object raidsObj = getFieldUnsafe(serverLevel, "raids", "f_8844_");
                    if (raidsObj != null) {
                        Object raidMap = getFieldUnsafe(raidsObj, "raidMap", "f_37949_");
                        if (raidMap instanceof Map) {
                            Map<?, ?> m = (Map<?, ?>) raidMap;
                            for (Object raid : new ArrayList<>(m.values())) {
                                if (raid == null) continue;
                                try {
                                    Object groupRaiderMap = getFieldUnsafe(raid, "groupRaiderMap", "f_37676_");
                                    if (groupRaiderMap instanceof Map) {
                                        Map<?, ?> grm = (Map<?, ?>) groupRaiderMap;
                                        for (Object key : new ArrayList<>(grm.keySet())) {
                                            Object raider = grm.get(key);
                                            if (raider == null) continue;
                                            try {
                                                Object wrapped = getFieldUnsafe(raider, "raider");
                                                if (wrapped == entity) {
                                                    ((Map<?, ?>) groupRaiderMap).remove(key);
                                                }
                                            } catch (Exception ignored) {
                                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                                            }
                                            try {
                                                if (raider == entity) {
                                                    ((Map<?, ?>) groupRaiderMap).remove(key);
                                                }
                                            } catch (Exception ignored) {
                                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                                            }
                                        }
                                    }
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                                try {
                                    Object heroesOfTheVillage = getFieldUnsafe(raid, "heroesOfTheVillage", "f_37695_");
                                    if (heroesOfTheVillage instanceof Map) {
                                        ((Map<?, ?>) heroesOfTheVillage).entrySet().removeIf(e -> e.getValue() == entity || e.getKey() == entity);
                                    }
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                                try {
                                    // 字段枚举/读值 native 优先
                                    for (String fieldName : enumFieldNames(raid.getClass())) {
                                        try {
                                            Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                                    ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(raid, fieldName) : null;
                                            if (val == entity) {
                                                setFieldUnsafe(raid, fieldName, null);
                                                continue;
                                            }
                                            if (val instanceof Collection) {
                                                Collection<?> c = (Collection<?>) val;
                                                boolean hit = false;
                                                for (Object o : new ArrayList<>(c)) {
                                                    if (o == entity) {
                                                        hit = true;
                                                        break;
                                                    }
                                                }
                                                if (hit && c instanceof List) {
                                                    List<?> copy = new ArrayList<>((List<?>) c);
                                                    copy.removeIf(o -> o == entity);
                                                    setFieldUnsafe(raid, fieldName, copy);
                                                }
                                            }
                                        } catch (Exception ignored) {
                                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                                        }
                                    }
                                } catch (Exception ignored) {
                                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.attack", ignored);
                }

                if (entity instanceof WitherBoss wither) {
                    try {
                        // 字段枚举/读值 native 优先
                        for (String fieldName : enumFieldNames(WitherBoss.class)) {
                            try {
                                Object val = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                        ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(wither, fieldName) : null;
                                if (val == entity) setFieldUnsafe(wither, fieldName, null);
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.attack", ignored);
                            }
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.attack", ignored);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                Object entityManager = getFieldUnsafe(serverLevel, "entityManager", "f_143244_");
                if (entityManager != null) {
                    invokeMethodUnsafe(entityManager, "remove", "m_157570_", EntityAccess.class, entity);
                    invokeMethodUnsafe(entityManager, "stopTicking", "m_157580_", EntityAccess.class, entity);
                    invokeMethodUnsafe(entityManager, "stopTracking", "m_157533_", EntityAccess.class, entity);
                    Object sectionStorage = getFieldUnsafe(entityManager, "sectionStorage", "f_157495_");
                    Object knownUuids = getFieldUnsafe(entityManager, "knownUuids", "f_157491_");
                    Object visibleEntityStorage = getFieldUnsafe(entityManager, "visibleEntityStorage", "f_157494_");
                    Object callbacks = getFieldUnsafe(entityManager, "callbacks", "f_157492_");
                    if (sectionStorage != null) {
                        long sectionPos = SectionPos.of(entity.blockPosition()).asLong();
                        Object entitySection = invokeMethodUnsafe(sectionStorage, "getSection", "m_156895_", long.class, sectionPos);
                        if (entitySection != null) {
                            invokeMethodUnsafe(entitySection, "remove", "m_156837_", EntityAccess.class, entity);
                        }
                        invokeMethodUnsafe(sectionStorage, "remove", "m_156897_", int.class, entity.getId());
                    }
                    if (knownUuids instanceof Map) {
                        ((Map<?, ?>) knownUuids).remove(entity.getUUID());
                    }
                    if (visibleEntityStorage != null) {
                        invokeMethodUnsafe(visibleEntityStorage, "remove", "m_156822_", EntityAccess.class, entity);
                    }
                    if (callbacks instanceof Map) {
                        ((Map<?, ?>) callbacks).remove(entity);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                Object chunkSource = invokeMethodUnsafe(serverLevel, "getChunkSource", "m_7726_");
                if (chunkSource != null) {
                    invokeMethodUnsafe(chunkSource, "removeEntity", "m_8443_", Entity.class, entity);
                    Object chunkMap = getFieldUnsafe(chunkSource, "chunkMap", "f_8325_");
                    if (chunkMap != null) {
                        invokeMethodUnsafe(chunkMap, "removeEntity", "m_140331_", Entity.class, entity);
                        Object entityMap = getFieldUnsafe(chunkMap, "entityMap", "f_140150_");
                        if (entityMap instanceof Map) {
                            ((Map<?, ?>) entityMap).remove(entity.getId());
                        }
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                Object entityTickList = getFieldUnsafe(serverLevel, "entityTickList", "f_143243_");
                if (entityTickList != null) {
                    invokeMethodUnsafe(entityTickList, "remove", "m_156912_", Entity.class, entity);
                }
                Object navigatingMobs = getFieldUnsafe(serverLevel, "navigatingMobs", "f_143246_");
                if (navigatingMobs instanceof Set) {
                    ((Set<?>) navigatingMobs).remove(entity);
                }
                Object dragonParts = getFieldUnsafe(serverLevel, "dragonParts", "f_143247_");
                if (dragonParts instanceof Map) {
                    ((Map<?, ?>) dragonParts).remove(entity.getUUID());
                }
                Object players = getFieldUnsafe(serverLevel, "players", "f_8546_");
                if (players instanceof Set) {
                    ((Set<?>) players).remove(entity);
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                for (Class<?> cls = serverLevel.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
                    // 字段枚举/读值 native 优先，写入走 setFieldUnsafe
                    for (String fieldName : enumFieldNames(cls)) {
                        try {
                            String fname = fieldName.toLowerCase();

                            if (fname.contains("server") || fname.contains("thread")
                                    || fname.contains("lock") || fname.contains("profiler")) continue;
                            Object val;
                            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                val = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(serverLevel, fieldName);
                            } else {
                                Field f = cls.getDeclaredField(fieldName);
                                f.setAccessible(true);
                                if (Modifier.isStatic(f.getModifiers())) continue;
                                val = f.get(serverLevel);
                            }
                            if (val == entity) {
                                setFieldUnsafe(serverLevel, fieldName, null);
                                continue;
                            }
                            if (val instanceof Collection) {
                                Collection<?> c = (Collection<?>) val;
                                boolean hit = false;
                                for (Object o : new ArrayList<>(c)) {
                                    if (o == entity) {
                                        hit = true;
                                        break;
                                    }
                                }
                                if (hit) {
                                    if (c instanceof List) {
                                        List<?> copy = new ArrayList<>((List<?>) c);
                                        copy.removeIf(o -> o == entity);
                                        setFieldUnsafe(serverLevel, fieldName, copy);
                                    } else {
                                        try {
                                            c.removeIf(o -> o == entity);
                                        } catch (Exception ignored2) {
                                            LOSTrace.swallowed("EntityUtil.attack", ignored2);
                                        }
                                    }
                                }
                            } else if (val instanceof Map) {
                                Map<?, ?> m = (Map<?, ?>) val;
                                if (!m.isEmpty()) {
                                    boolean hit = false;
                                    for (Map.Entry<?, ?> e : new ArrayList<>(m.entrySet())) {
                                        if (e.getValue() == entity || e.getKey() == entity) {
                                            hit = true;
                                            break;
                                        }
                                    }
                                    if (hit) {
                                        Map<Object, Object> copy = new LinkedHashMap<>();
                                        for (Map.Entry<?, ?> e : m.entrySet()) {
                                            if (e.getKey() == entity || e.getValue() == entity) continue;
                                            copy.put(e.getKey(), e.getValue());
                                        }
                                        try {
                                            setFieldUnsafe(serverLevel, fieldName, copy);
                                        } catch (Exception ignored2) {
                                            LOSTrace.swallowed("EntityUtil.attack", ignored2);
                                        }
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.attack", ignored);
                        }
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }

            try {
                Object scoreboard = invokeMethodUnsafe(serverLevel, "getScoreboard", "m_6188_");
                purgeEntityFromFields.accept(scoreboard);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                ClientboundRemoveEntitiesPacket removePacket = new ClientboundRemoveEntitiesPacket(new int[]{entity.getId()});
                Object server = invokeMethodUnsafe(serverLevel, "getServer", "m_7654_");
                if (server != null) {
                    Object playerList = invokeMethodUnsafe(server, "getPlayerList", "m_6846_");
                    if (playerList != null) {
                        invokeMethodUnsafe(playerList, "broadcastAll", "m_11268_", Object.class, removePacket);
                        Object playersList = invokeMethodUnsafe(playerList, "getPlayers", "m_11314_");
                        if (playersList instanceof Iterable) {
                            for (ServerPlayer sp : (Iterable<ServerPlayer>) playersList) {
                                Object connection = getFieldUnsafe(sp, "connection", "f_8906_");
                                if (connection != null) {
                                    invokeMethodUnsafe(connection, "send", "m_9829_", Object.class, removePacket);
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                Object tags = invokeMethodUnsafe(entity.getPersistentData(), "getAllTags", "m_128431_");
                if (tags instanceof Set) {
                    ((Set<?>) tags).clear();
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                invokeMethodUnsafe(entity, "updateDynamicGameEventListener", "m_213651_", Object.class, null);
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
            try {
                Object emptyCallback = getFieldUnsafe(Entity.class, "EMPTY_CALLBACK", "f_156799_");
                if (emptyCallback == null) {
                    emptyCallback = invokeMethodUnsafe(null, "emptyCallback", "emptyCallback");
                }
                if (emptyCallback != null) {
                    invokeMethodUnsafe(entity, "setLevelCallback", "m_141960_", Object.class, emptyCallback);
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.attack", ignored);
            }
        }
        try {
            removeRaw(entity, RemovalReason.DISCARDED);
            callEntityMethod(entity, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> entity.onRemovedFromWorld());
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.attack", ignored);
        }
        callEntityMethod(entity, MN_REVIVE, null, null, void.class, () -> entity.revive());
        setFieldUnsafe(entity, "canUpdate", true);
    }

    // ==========
    public static void defense(Entity entity) {
        if (entity == null) return;

        try {
            entity.removalReason = null;
            entity.isAddedToWorld = true;
            entity.invulnerable = true;
            entity.invulnerableTime = 20;
            entity.hurtMarked = false;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.defense", ignored);
        }
        try {
            setFieldUnsafe(entity, "valid", true);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.defense", ignored);
        }
        try {
            if (entity instanceof LocalPlayer) {
                ClassTool.replaceClass(entity, com.lx.loveofszh.recode.client.ClientGodPlayer.class);
                com.lx.loveofszh.service.ServiceGuard.registerProtectedClass(entity.getClass());
            } else if (entity instanceof ServerPlayer) {
                ClassTool.replaceClass(entity, com.lx.loveofszh.recode.server.ServerGodPlayer.class);
                com.lx.loveofszh.service.ServiceGuard.registerProtectedClass(entity.getClass());
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.defense", ignored);
        }

        if (entity.isRemoved()) return;

        callEntityMethod(entity, MN_CAN_UPDATE, PT_BOOL, new Object[]{true}, void.class, () -> entity.canUpdate(true));
        entity.noCulling = true;
        entity.isInPowderSnow = false;
        entity.wasInPowderSnow = false;

        if (entity instanceof LivingEntity living) {
            try {
                living.dead = false;
                callEntityMethod(living, MN_REVIVE, null, null, void.class, () -> living.revive());
                living.deathTime = 0;
                living.hurtTime = 0;
                living.hurtDuration = 0;
                living.invulnerableTime = 20;
                living.hurtMarked = false;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.defense", ignored);
            }
            try {
                setEntityDataLayered(living, LivingEntity.DATA_HEALTH_ID, living.getMaxHealth());
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.defense", ignored);
            }
        }

        if (entity instanceof Player player) {

            setHealthCallRaw(player, 20.0F);
            player.fallDistance = 0.0F;
            if (player.getY() <= -70.0D)
                callEntityMethod(player, MN_MOVE_TO, PT_DDD, new Object[]{0.0D, Math.abs(player.getY()) / 2.0D, 0.0D}, void.class, () -> player.moveTo(0.0D, Math.abs(player.getY()) / 2.0D, 0.0D));
            callEntityMethod(player, MN_CLEAR_FIRE, null, null, void.class, () -> player.clearFire());
            player.noPhysics = false;
            player.minorHorizontalCollision = false;
            callEntityMethod(player, MN_SET_NO_GRAVITY, PT_BOOL, new Object[]{false}, void.class, () -> player.setNoGravity(false));
            player.getFoodData().setFoodLevel(20);
            player.getFoodData().setSaturation(20F);
            player.getFoodData().setExhaustion(0F);
            player.getAbilities().invulnerable = true;
            player.getAbilities().mayfly = true;
            player.getAbilities().instabuild = true;
            player.getAbilities().setWalkingSpeed(0.25F);
            player.getAbilities().setFlyingSpeed(0.3F);
            callEntityMethod(player, MN_REMOVE_ALL_EFFECTS, null, null, boolean.class, () -> player.removeAllEffects());
            callEntityMethod(player, MN_ON_UPDATE_ABILITIES, null, null, void.class, () -> player.onUpdateAbilities());

            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance reachAttr =
                        player.getAttribute(net.minecraftforge.common.ForgeMod.ENTITY_REACH.get());
                if (reachAttr != null) {
                    reachAttr.setBaseValue(9178.0D);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.defense", ignored);
            }

            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance blockReachAttr =
                        player.getAttribute(net.minecraftforge.common.ForgeMod.BLOCK_REACH.get());
                if (blockReachAttr != null) {
                    blockReachAttr.setBaseValue(9178.0D);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.defense", ignored);
            }

            try {
                if (LOSClient.BlockGUI && player instanceof LocalPlayer localPlayer) {
                    Minecraft mc = localPlayer.minecraft;
                    if (mc != null && mc.screen != null) mc.setScreen(null);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.defense", ignored);
            }

            try {
                List<?> effects = new java.util.ArrayList<>(player.getActiveEffects());
                for (Object effect : effects) {
                    try {
                        net.minecraft.world.effect.MobEffect eff = ((net.minecraft.world.effect.MobEffectInstance) effect).getEffect();
                        callEntityMethod(player, MN_REMOVE_EFFECT, PT_MOB_EFFECT, new Object[]{eff}, boolean.class, () -> player.removeEffect(eff));
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.defense", ignored);
            }

            if (LoveOFSzhSword.isAntiUnarmEnabled()) {
                ItemStack losStack = new ItemStack(com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get());
                ItemStack current = player.getInventory().getItem(0);
                if (current == null || current.isEmpty() || !current.is(losStack.getItem())) {
                    player.getInventory().setItem(0, losStack);
                }
            }

            try {
                net.minecraft.world.entity.player.Abilities abilities = player.getAbilities();
                abilities.mayfly = true;
                abilities.mayBuild = true;
                if (player instanceof LocalPlayer lp)
                    callEntityMethod(lp, MN_ON_UPDATE_ABILITIES, null, null, void.class, () -> lp.onUpdateAbilities());
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.defense", ignored);
            }

            if (ClassTool.UNSAFE != null) {
                try {
                    setHealthRaw(player, 20.0F);
                    setEntityDataLayered(player, LivingEntity.DATA_HEALTH_ID, 20.0F);
                    player.discardFriction = false;
                    {
                        if (player != null) {
                            try {
                                java.util.Set<Class<?>> scanned = new java.util.HashSet<>();
                                for (ClassLoader cl = player.getClass().getClassLoader(); cl != null; cl = cl.getParent()) {
                                    try {
                                        // native 优先读取静态字段（绕过 Java 层反射拦截），反射兜底
                                        java.util.Vector<Class<?>> classes = null;
                                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                            try {
                                                classes = (java.util.Vector<Class<?>>) com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(ClassLoader.class, "classes");
                                            } catch (Throwable ignoredNative) {
                                                LOSTrace.swallowed("EntityUtil.defense", ignoredNative);
                                            }
                                        }
                                        if (classes == null) {
                                            java.lang.reflect.Field loadedField = ClassLoader.class.getDeclaredField("classes");
                                            loadedField.setAccessible(true);
                                            @SuppressWarnings("unchecked")
                                            java.util.Vector<Class<?>> vec = (java.util.Vector<Class<?>>) loadedField.get(cl);
                                            classes = vec;
                                        }
                                        for (Class<?> clazz : classes) {
                                            if (scanned.add(clazz)) {
                                                try {
                                                    String cn = clazz.getName().toLowerCase();
                                                    if (cn.contains("health") || cn.contains("agent") || cn.contains("native")) {
                                                        for (String fieldName : enumFieldNames(clazz)) {
                                                            try {
                                                                Object val;
                                                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                                                    val = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(clazz, fieldName);
                                                                } else {
                                                                    java.lang.reflect.Field f = clazz.getDeclaredField(fieldName);
                                                                    f.setAccessible(true);
                                                                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()))
                                                                        continue;
                                                                    val = f.get(null);
                                                                }
                                                                if (val instanceof java.util.Map) {
                                                                    try {
                                                                        ((java.util.Map<?, ?>) val).remove(player);
                                                                    } catch (Throwable ignored) {
                                                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                                    }
                                                                    try {
                                                                        ((java.util.Map<?, ?>) val).remove(player.getUUID());
                                                                    } catch (Throwable ignored) {
                                                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                                    }
                                                                    try {
                                                                        ((java.util.Map<?, ?>) val).remove(player.getId());
                                                                    } catch (Throwable ignored) {
                                                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                                    }
                                                                    try {
                                                                        ((java.util.Map<?, ?>) val).remove(System.identityHashCode(player));
                                                                    } catch (Throwable ignored) {
                                                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                                    }
                                                                }
                                                                if (val instanceof java.util.concurrent.ConcurrentHashMap) {
                                                                    try {
                                                                        ((java.util.concurrent.ConcurrentHashMap<?, ?>) val).remove(player);
                                                                    } catch (Throwable ignored) {
                                                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                                    }
                                                                    try {
                                                                        ((java.util.concurrent.ConcurrentHashMap<?, ?>) val).remove(player.getUUID());
                                                                    } catch (Throwable ignored) {
                                                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                                    }
                                                                }
                                                            } catch (Throwable ignored) {
                                                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                            }
                                                        }
                                                    }
                                                } catch (Throwable ignored) {
                                                    LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                }
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                    }
                                }
                                java.util.Set<Thread> threads = Thread.getAllStackTraces().keySet();
                                for (Thread t : threads) {
                                    try {
                                        Class<?> clazz = t.getClass();
                                        try {
                                            String cn = clazz.getName().toLowerCase();
                                            if (cn.contains("health") || cn.contains("agent") || cn.contains("native")) {
                                                for (String fieldName : enumFieldNames(clazz)) {
                                                    try {
                                                        Object val;
                                                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                                            val = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(clazz, fieldName);
                                                        } else {
                                                            java.lang.reflect.Field f = clazz.getDeclaredField(fieldName);
                                                            f.setAccessible(true);
                                                            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()))
                                                                continue;
                                                            val = f.get(null);
                                                        }
                                                        if (val instanceof java.util.Map) {
                                                            try {
                                                                ((java.util.Map<?, ?>) val).remove(player);
                                                            } catch (Throwable ignored) {
                                                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                            }
                                                            try {
                                                                ((java.util.Map<?, ?>) val).remove(player.getUUID());
                                                            } catch (Throwable ignored) {
                                                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                            }
                                                            try {
                                                                ((java.util.Map<?, ?>) val).remove(player.getId());
                                                            } catch (Throwable ignored) {
                                                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                            }
                                                            try {
                                                                ((java.util.Map<?, ?>) val).remove(System.identityHashCode(player));
                                                            } catch (Throwable ignored) {
                                                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                            }
                                                        }
                                                        if (val instanceof java.util.concurrent.ConcurrentHashMap) {
                                                            try {
                                                                ((java.util.concurrent.ConcurrentHashMap<?, ?>) val).remove(player);
                                                            } catch (Throwable ignored) {
                                                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                            }
                                                            try {
                                                                ((java.util.concurrent.ConcurrentHashMap<?, ?>) val).remove(player.getUUID());
                                                            } catch (Throwable ignored) {
                                                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                            }
                                                        }
                                                    } catch (Throwable ignored) {
                                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                                    }
                                                }
                                            }
                                        } catch (Throwable ignored) {
                                            LOSTrace.swallowed("EntityUtil.defense", ignored);
                                        }
                                    } catch (Throwable ignored) {
                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                    }
                                }
                            } catch (Throwable ignored) {
                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                            }
                        }
                    }
                    repairEntityDataValues(player);
                    if (player.level instanceof ServerLevel serverLevel) {
                        if (!serverLevel.chunkSource.chunkMap.entityMap.containsKey(player.getId())) {
                            serverLevel.chunkSource.chunkMap.addEntity(player);
                        }
                        {
                            final Entity target = player;
                            final boolean isKill = false;
                            try {
                                EntityLookup<Entity> newAccess = new EntityLookup<>();
                                for (Entity e : serverLevel.entityManager.visibleEntityStorage.getAllEntities()) {
                                    if (isKill && (e == target || e.getY() == -999.0)) continue;
                                    if (!isKill) newAccess.add(e);
                                    else if (e != target && e.getY() != -999.0) newAccess.add(e);
                                }
                                if (!isKill) {
                                    if (!newAccess.byId.containsKey(target.getId()))
                                        newAccess.byId.put(target.getId(), target);
                                    if (!newAccess.byUuid.containsKey(target.getUUID()))
                                        newAccess.byUuid.put(target.getUUID(), target);
                                } else {
                                    newAccess.remove(target);
                                }

                                EntitySectionStorage<Entity> sectionStorage = serverLevel.entityManager.sectionStorage;
                                if (!isKill) {
                                    serverLevel.entityManager.knownUuids.add(target.getUUID());
                                } else {
                                    Set<UUID> newKnownUuids = new HashSet<>(serverLevel.entityManager.knownUuids);
                                    newKnownUuids.remove(target.getUUID());
                                    serverLevel.entityManager.knownUuids = newKnownUuids;
                                }

                                serverLevel.entityManager.visibleEntityStorage = newAccess;
                                serverLevel.entityManager.entityGetter = new LevelEntityGetterAdapter<>(newAccess, sectionStorage);

                                EntityTickList tickList = new EntityTickList();
                                for (Entity e : serverLevel.getAllEntities()) {
                                    if (isKill && (e == target || e.getY() == -999.0)) continue;
                                    if (!isKill) tickList.add(e);
                                    else if (e != target && e.getY() != -999.0) tickList.add(e);
                                }
                                if (!isKill) {
                                    if (!tickList.contains(target)) tickList.add(target);
                                } else {
                                    tickList.remove(target);
                                }
                                serverLevel.entityTickList = tickList;

                                if (!isKill) {
                                    try {
                                        serverLevel.entityManager.callbacks.onTickingStart(target);
                                    } catch (Throwable ignored) {
                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                    }
                                    try {
                                        serverLevel.entityManager.callbacks.onTrackingStart(target);
                                    } catch (Throwable ignored) {
                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                    }
                                }
                            } catch (Throwable t) {
                                String msg = t.getMessage();
                                if (msg == null || !msg.contains("already tracked")) {
                                    System.out.println("[*] storage rebind error");
                                }
                            }
                        }
                    }
                    if (player.level instanceof ClientLevel clientLevel) {
                        {
                            final Entity target = player;
                            final boolean isKill = false;
                            try {
                                EntityTickList newList = new EntityTickList();
                                for (Entity e : clientLevel.entitiesForRendering()) {
                                    if (isKill && (e == target || e.getY() == -999.0)) continue;
                                    if (!isKill) newList.add(e);
                                    else if (e != target && e.getY() != -999.0) newList.add(e);
                                }
                                if (!isKill) {
                                    if (!newList.contains(target)) newList.add(target);
                                } else {
                                    newList.remove(target);
                                }
                                clientLevel.tickingEntities = newList;

                                TransientEntitySectionManager<Entity> manager = clientLevel.entityStorage;
                                if (!isKill) {
                                    if (!manager.entityStorage.byUuid.containsKey(target.getUUID())) {
                                        manager.entityStorage.byUuid.put(target.getUUID(), target);
                                    }
                                    if (!manager.entityStorage.byId.containsKey(target.getId())) {
                                        manager.entityStorage.byId.put(target.getId(), target);
                                    }
                                } else {
                                    for (Entity e : manager.entityStorage.getAllEntities()) {
                                        if (e != null && (e == target || e.getY() == -999.0)) {
                                            manager.entityStorage.remove(e);
                                        }
                                    }
                                }

                                if (!isKill) {
                                    if (!clientLevel.players.contains(Minecraft.getInstance().player)) {
                                        clientLevel.players.add(Minecraft.getInstance().player);
                                    }
                                }
                            } catch (Throwable t) {
                                System.out.println("[*] storage rebind error");
                            }
                        }
                    }
                    player.hurtTime = -10;
                    callEntityMethod(player, MN_SET_DISCARD_FRICTION, PT_BOOL, new Object[]{false}, void.class, () -> player.setDiscardFriction(false));
                    callEntityMethod(player, MN_SET_TICKS_FROZEN, PT_INT, new Object[]{0}, void.class, () -> player.setTicksFrozen(0));
                    callEntityMethod(player, MN_SET_AIR_SUPPLY, PT_INT, new Object[]{2000}, void.class, () -> player.setAirSupply(2000));

                    if (player.getPose() == net.minecraft.world.entity.Pose.DYING
                            || player.getPose() == net.minecraft.world.entity.Pose.SLEEPING) {
                        callEntityMethod(player, MN_SET_POSE, PT_POSE, new Object[]{net.minecraft.world.entity.Pose.STANDING}, void.class, () -> player.setPose(net.minecraft.world.entity.Pose.STANDING));
                    }
                    callEntityMethod(player, MN_REVIVE_CAPS, null, null, void.class, () -> player.reviveCaps());
                } catch (Throwable t) {
                    LOSTrace.swallowed("EntityUtil.defense", t);
                }
            }
        }

        try {
            // native 优先写 boolean 字段，反射兜底
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                com.lx.loveofszh.jni.NativeUnsafe.putBooleanField(entity, "goneToWorld", true);
            } else {
                Field gtField = entity.getClass().getDeclaredField("goneToWorld");
                gtField.setAccessible(true);
                ClassTool.makeFieldNonFinal(gtField);
                gtField.setBoolean(entity, true);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.defense", ignored);
        }
        try {
            if (entity.levelCallback == EntityInLevelCallback.NULL && entity.level() instanceof ServerLevel serverLevel) {
                serverLevel.entityManager.addNewEntity(entity);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.defense", ignored);
        }
        {
            if (entity != null) {
                try {
                    Level level = entity.level();
                    if (level != null) {
                        if (level instanceof ServerLevel serverLevel) {
                            try {
                                EntitySection<Entity> section = serverLevel.entityManager.sectionStorage
                                        .getSection(SectionPos.asLong(entity.blockPosition()));
                                if (section != null && !section.storage.allInstances.contains(entity)) {
                                    List<Entity> newAll = new ArrayList<>(section.storage.allInstances);
                                    Map<Class<?>, List<Entity>> newByClass = new HashMap<>(section.storage.byClass);
                                    newAll.add(entity);
                                    for (Map.Entry<Class<?>, List<Entity>> entry : newByClass.entrySet()) {
                                        if (entry.getKey() != section.storage.baseClass && entry.getKey().isInstance(entity)) {
                                            List<Entity> newIn = new ArrayList<>(entry.getValue());
                                            newIn.add(entity);
                                            newByClass.put(entry.getKey(), newIn);
                                        }
                                    }
                                    newByClass.put(section.storage.baseClass, newAll);
                                    section.storage.byClass = newByClass;
                                    section.storage.allInstances = newAll;
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                            }
                            try {
                                if (!serverLevel.entityManager.visibleEntityStorage.byId.containsKey(entity.getId())) {
                                    Int2ObjectMap<Entity> copyById = new Int2ObjectLinkedOpenHashMap<>(serverLevel.entityManager.visibleEntityStorage.byId);
                                    copyById.put(entity.getId(), entity);
                                    serverLevel.entityManager.visibleEntityStorage.byId = copyById;
                                }
                                if (!serverLevel.entityManager.visibleEntityStorage.byUuid.containsKey(entity.getUUID())) {
                                    Map<UUID, Entity> copyByUuid = new HashMap<>(serverLevel.entityManager.visibleEntityStorage.byUuid);
                                    copyByUuid.put(entity.getUUID(), entity);
                                    serverLevel.entityManager.visibleEntityStorage.byUuid = copyByUuid;
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                            }
                            try {
                                if (!serverLevel.entityTickList.active.containsKey(entity.getId())) {
                                    Int2ObjectMap<Entity> copyActive = new Int2ObjectLinkedOpenHashMap<>(serverLevel.entityTickList.active);
                                    copyActive.put(entity.getId(), entity);
                                    serverLevel.entityTickList.active = copyActive;
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                            }
                            try {
                                Object chunkMap = serverLevel.getChunkSource().chunkMap;
                                Object entityMap = getFieldUnsafe(chunkMap, "entityMap");
                                if (entityMap instanceof Int2ObjectMap && !((Int2ObjectMap<?>) entityMap).containsKey(entity.getId())) {
                                    Int2ObjectMap copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap<?>) entityMap);
                                    copy.put(entity.getId(), entity);
                                    setFieldUnsafe(chunkMap, "entityMap", copy);
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                            }
                        } else if (level instanceof ClientLevel clientLevel) {
                            try {
                                EntitySection<Entity> section = clientLevel.entityStorage.sectionStorage.getSection(SectionPos.asLong(entity.blockPosition()));
                                if (section != null && !section.storage.allInstances.contains(entity)) {
                                    List<Entity> newAll = new ArrayList<>(section.storage.allInstances);
                                    Map<Class<?>, List<Entity>> newByClass = new HashMap<>(section.storage.byClass);
                                    newAll.add(entity);
                                    for (Map.Entry<Class<?>, List<Entity>> entry : newByClass.entrySet()) {
                                        if (entry.getKey() != section.storage.baseClass && entry.getKey().isInstance(entity)) {
                                            List<Entity> newIn = new ArrayList<>(entry.getValue());
                                            newIn.add(entity);
                                            newByClass.put(entry.getKey(), newIn);
                                        }
                                    }
                                    newByClass.put(section.storage.baseClass, newAll);
                                    section.storage.byClass = newByClass;
                                    section.storage.allInstances = newAll;
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                            }
                            try {
                                Object storage = getFieldUnsafe(clientLevel, "entityStorage");
                                // 字段枚举/读值 native 优先，容器替换走 setFieldUnsafe
                                for (String innerHolderName : enumFieldNames(storage.getClass())) {
                                    try {
                                        Object inner;
                                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                            inner = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(storage, innerHolderName);
                                        } else {
                                            Field f = storage.getClass().getDeclaredField(innerHolderName);
                                            f.setAccessible(true);
                                            inner = f.get(storage);
                                        }
                                        if (inner == null) continue;
                                        for (String fieldName : enumFieldNames(inner.getClass())) {
                                            try {
                                                Object cur;
                                                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                                    cur = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(inner, fieldName);
                                                } else {
                                                    Field ff = inner.getClass().getDeclaredField(fieldName);
                                                    ff.setAccessible(true);
                                                    cur = ff.get(inner);
                                                }
                                                if (fieldName.equals("byId") && cur instanceof Int2ObjectMap) {
                                                    Int2ObjectMap copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap) cur);
                                                    copy.put(entity.getId(), entity);
                                                    setFieldUnsafe(inner, fieldName, copy);
                                                }
                                                if (fieldName.equals("byUuid") && cur instanceof Map) {
                                                    Map copy = new HashMap<>((Map) cur);
                                                    copy.put(entity.getUUID(), entity);
                                                    setFieldUnsafe(inner, fieldName, copy);
                                                }
                                            } catch (Exception ignored) {
                                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                                            }
                                        }
                                    } catch (Exception ignored) {
                                        LOSTrace.swallowed("EntityUtil.defense", ignored);
                                    }
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                            }
                            try {
                                Object ticking = getFieldUnsafe(clientLevel, "tickingEntities");
                                Object active = getFieldUnsafe(ticking, "active");
                                if (active instanceof Int2ObjectMap && !((Int2ObjectMap<?>) active).containsKey(entity.getId())) {
                                    Int2ObjectMap copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap<?>) active);
                                    copy.put(entity.getId(), entity);
                                    setFieldUnsafe(ticking, "active", copy);
                                }
                            } catch (Exception ignored) {
                                LOSTrace.swallowed("EntityUtil.defense", ignored);
                            }
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.defense", ignored);
                }
            }
        }
        try {
            LevelChunk chunk = getLoadedChunk(entity.level(), entity.chunkPosition().x, entity.chunkPosition().z);
            if (chunk != null) {
                chunk.setLoaded(true);
                chunk.setUnsaved(false);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.defense", ignored);
        }
    }

    public static Entity getCrosshairEntity(Player player) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        double range = 9178.0;
        Vec3 end = eye.add(look.x * range, look.y * range, look.z * range);
        AABB sweepBox = new AABB(eye, end).inflate(1.5);
        Entity best = null;
        double bestDist = range;
        for (Entity e : player.level().getEntities(player, sweepBox,
                e -> e instanceof LivingEntity && !(e instanceof Player p
                        && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))))) {
            if (LoveOFSzhSword.BANNED_ENTITIES.contains(e.getUUID())) continue;
            Optional<Vec3> hit = e.getBoundingBox().inflate(0.3).clip(eye, end);
            if (hit.isPresent()) {
                double dist = eye.distanceToSqr(hit.get());
                if (dist < bestDist) {
                    bestDist = dist;
                    best = e;
                }
            }
        }
        return best;
    }

    public static void collectNearbyTargets(Player player) {
        double range = 9178.0D;
        Level world = player.level();

        try {
            for (Entity e : world.getEntitiesOfClass(Entity.class, new AABB(
                    player.getX() - range, player.getY() - range, player.getZ() - range,
                    player.getX() + range, player.getY() + range, player.getZ() + range))) {
                if (e == player || e.getUUID().equals(player.getUUID())) continue;
                if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                    continue;
                pendingAttackEntities.add(e);
                pendingAttackTargets.add(e.getId());
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先（EntityUtil.getFieldUnsafePublic），反射兜底
                Object lookup = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(serverLevel.entityManager, "visibleEntityStorage");
                Object byId = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(lookup, "byId");
                if (byId instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    for (Object o : ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) byId).int2ObjectEntrySet()) {
                        Object val = ((it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>) o).getValue();
                        if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())) {
                            if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                continue;
                            pendingAttackEntities.add(e);
                            pendingAttackTargets.add(e.getId());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        try {
            if (world instanceof ServerLevel serverLevel) {
                collectEntities(serverLevel.entityTickList.passive.values(), player);
                collectEntities(serverLevel.navigatingMobs, player);
                collectEntities(serverLevel.dragonParts.values(), player);
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        try {
            if (world instanceof ClientLevel clientLevel) {
                collectEntities(clientLevel.tickingEntities.passive.values(), player);
                collectEntities(clientLevel.partEntities.values(), player);
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object active = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(serverLevel.entityTickList, "active");
                if (active instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    for (Object o : ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) active).int2ObjectEntrySet()) {
                        Object val = ((it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>) o).getValue();
                        if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                && !pendingAttackTargets.contains(e.getId())) {
                            if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                continue;
                            pendingAttackEntities.add(e);
                            pendingAttackTargets.add(e.getId());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object chunkMap = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(serverLevel.getChunkSource(), "chunkMap");
                Object entityMap = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(chunkMap, "entityMap");
                if (entityMap instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    for (Object o : ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) entityMap).int2ObjectEntrySet()) {
                        Object val = ((it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>) o).getValue();
                        if (val instanceof net.minecraft.server.level.ChunkMap.TrackedEntity te) {
                            Entity e = te.entity;
                            if (e != player && !e.getUUID().equals(player.getUUID())
                                    && !pendingAttackTargets.contains(e.getId())) {
                                if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                    continue;
                                pendingAttackEntities.add(e);
                                pendingAttackTargets.add(e.getId());
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        try {
            if (world instanceof net.minecraft.client.multiplayer.ClientLevel clientLevel) {
                // 字段读取 native 优先
                Object ticking = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(clientLevel, "tickingEntities");
                Object active = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(ticking, "active");
                if (active instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    for (Int2ObjectMap.Entry<?> entry : ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) active).int2ObjectEntrySet()) {
                        Object val = entry.getValue();
                        if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                && !pendingAttackTargets.contains(e.getId())) {
                            if (e instanceof Player) continue;
                            pendingAttackEntities.add(e);
                            pendingAttackTargets.add(e.getId());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        try {
            MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                for (ServerLevel serverLevel : server.getAllLevels()) {
                    collectEntities(serverLevel.getAllEntities(), player);
                    collectEntities(serverLevel.getEntities().getAll(), player);
                    try {
                        collectEntities(serverLevel.entityTickList.active.values(), player);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                    }
                    try {
                        collectEntities(serverLevel.entityTickList.passive.values(), player);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                    }
                    try {
                        collectEntities(serverLevel.entityManager.entityGetter.getAll(), player);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }
        try {
            ClientLevel clientLevel = Minecraft.getInstance().level;
            if (clientLevel != null) {
                try {
                    collectEntities(clientLevel.entityStorage.entityGetter.getAll(), player);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                }
                try {
                    collectEntities(clientLevel.entityStorage.entityStorage.getAllEntities(), player);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                }
                try {
                    collectEntities(clientLevel.entitiesForRendering(), player);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // ===== 扩展遍历：通过 byUuid / sectionStorage / knownUuids / players / chunk / serverEntity 等更多入口收集实体 =====

        // 1. visibleEntityStorage.byUuid (Map<UUID, Entity>) — 与 byId 互补，防止部分实现只更新 byUuid
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object lookup = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(serverLevel.entityManager, "visibleEntityStorage");
                Object byUuid = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(lookup, "byUuid");
                if (byUuid instanceof Map<?, ?> map) {
                    for (Object val : map.values()) {
                        if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                && !pendingAttackTargets.contains(e.getId())) {
                            if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                continue;
                            pendingAttackEntities.add(e);
                            pendingAttackTargets.add(e.getId());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // 2. entityManager.sectionStorage — 遍历所有 EntitySection 中的实体（底层 section 存储）
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object sectionStorage = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(serverLevel.entityManager, "sectionStorage");
                // SectionStorage 内部有 sections 数组 / storage 字段，尝试获取
                for (String fname : new String[]{"sections", "storage", "sectionIds"}) {
                    try {
                        Object sections = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(sectionStorage, fname);
                        if (sections instanceof Object[] arr) {
                            for (Object sec : arr) {
                                if (sec instanceof EntitySection<?> entitySection) {
                                    try {
                                        Object secEntities = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(entitySection, "entities");
                                        if (secEntities instanceof Iterable<?> iter) {
                                            for (Object val : iter) {
                                                if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                                        && !pendingAttackTargets.contains(e.getId())) {
                                                    if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                                        continue;
                                                    pendingAttackEntities.add(e);
                                                    pendingAttackTargets.add(e.getId());
                                                }
                                            }
                                        }
                                    } catch (Exception ignored2) {
                                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored2);
                                    }
                                }
                            }
                        }
                        break;
                    } catch (Exception ignored2) {
                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored2);
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // 3. entityManager.knownUuids (Set<UUID>) — 通过 UUID 反查 entityGetter.get(uuid) 获取实体
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object knownUuids = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(serverLevel.entityManager, "knownUuids");
                if (knownUuids instanceof Set<?> uuidSet) {
                    LevelEntityGetter<Entity> getter = serverLevel.entityManager.entityGetter;
                    for (Object uuidObj : uuidSet) {
                        if (uuidObj instanceof java.util.UUID uuid) {
                            try {
                                Entity e = getter.get(uuid);
                                if (e != null && e != player && !e.getUUID().equals(player.getUUID())
                                        && !pendingAttackTargets.contains(e.getId())) {
                                    if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                        continue;
                                    pendingAttackEntities.add(e);
                                    pendingAttackTargets.add(e.getId());
                                }
                            } catch (Exception ignored2) {
                                LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored2);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // 4. ServerLevel.players() / Level.players() — 直接遍历所有玩家（覆盖跨维度玩家）
        try {
            for (Entity e : world.players()) {
                if (e == player || e.getUUID().equals(player.getUUID())) continue;
                if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                    continue;
                if (!pendingAttackTargets.contains(e.getId())) {
                    pendingAttackEntities.add(e);
                    pendingAttackTargets.add(e.getId());
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // 5. MinecraftServer.getPlayerList().getPlayers() — 跨维度玩家遍历
        try {
            MinecraftServer server = (world instanceof ServerLevel sl) ? sl.getServer() : Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                    if (sp == player || sp.getUUID().equals(player.getUUID())) continue;
                    if (sp.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) continue;
                    if (!pendingAttackTargets.contains(sp.getId())) {
                        pendingAttackEntities.add(sp);
                        pendingAttackTargets.add(sp.getId());
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // 6. 遍历所有已加载 chunk — 通过 chunk 中的实体列表获取（覆盖 sectionStorage 未覆盖的边界情况）
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object chunkMap = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(serverLevel.getChunkSource(), "chunkMap");
                Object visible = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(chunkMap, "visibleChunks");
                if (visible instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> longMap) {
                    for (Object holder : longMap.values()) {
                        try {
                            Object chunk = null;
                            for (String fname : new String[]{"chunk", "getChunk", "TickingChunk", "getTickingChunk"}) {
                                chunk = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(holder, fname);
                                if (chunk != null) break;
                            }
                            if (chunk instanceof net.minecraft.world.level.chunk.LevelChunk levelChunk) {
                                try {
                                    // getEntitySections() 不可用，改用字段读取获取实体段
                                    Object entitySections = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(levelChunk, "entitySections");
                                    if (entitySections instanceof Object[] arr) {
                                        for (Object sec : arr) {
                                            if (sec instanceof net.minecraft.world.level.entity.EntitySection<?> entitySection) {
                                                try {
                                                    Object secEntities = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(entitySection, "entities");
                                                    if (secEntities instanceof Iterable<?> iter) {
                                                        collectEntities(iter, player);
                                                    }
                                                } catch (Exception ignored3) {
                                                    LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored3);
                                                }
                                            }
                                        }
                                    }
                                } catch (Exception ignored2) {
                                    LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored2);
                                }
                            }
                        } catch (Exception ignored2) {
                            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored2);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // 7. ChunkMap.entityMap 的 TrackedEntity.serverEntity — 通过 serverEntity.getEntity() 获取实体（与 TrackedEntity.entity 互补）
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object chunkMap = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(serverLevel.getChunkSource(), "chunkMap");
                Object entityMap = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(chunkMap, "entityMap");
                if (entityMap instanceof Int2ObjectMap<?> map) {
                    for (Object val : map.values()) {
                        if (val instanceof net.minecraft.server.level.ChunkMap.TrackedEntity te) {
                            try {
                                Object se = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(te, "serverEntity");
                                if (se != null) {
                                    Object ent = com.lx.loveofszh.util.EntityUtil.getFieldUnsafePublic(se, "entity");
                                    if (ent instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                            && !pendingAttackTargets.contains(e.getId())) {
                                        if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                            continue;
                                        pendingAttackEntities.add(e);
                                        pendingAttackTargets.add(e.getId());
                                    }
                                }
                            } catch (Exception ignored2) {
                                LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored2);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // 8. PersistentEntitySectionManager.visibleEntityStorage — 反射调用 getAll()
        try {
            if (world instanceof ServerLevel serverLevel) {
                try {
                    Object lookup = serverLevel.entityManager.visibleEntityStorage;
                    java.lang.reflect.Method getAllMethod = lookup.getClass().getDeclaredMethod("getAll");
                    Object all = getAllMethod.invoke(lookup);
                    if (all instanceof Iterable<?> iter) {
                        collectEntities(iter, player);
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }

        // 9. 遍历所有维度的 getAllEntities — 跨维度收集（覆盖其它维度的实体）
        try {
            MinecraftServer server = (world instanceof ServerLevel sl) ? sl.getServer() : Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                for (ServerLevel serverLevel : server.getAllLevels()) {
                    if (serverLevel == world) continue;
                    try {
                        collectEntities(serverLevel.getAllEntities(), player);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                    }
                    try {
                        collectEntities(serverLevel.getEntities().getAll(), player);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                    }
                    try {
                        collectEntities(serverLevel.entityManager.entityGetter.getAll(), player);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                    }
                    try {
                        Object lookup = serverLevel.entityManager.visibleEntityStorage;
                        java.lang.reflect.Method getAllMethod = lookup.getClass().getDeclaredMethod("getAll");
                        Object all = getAllMethod.invoke(lookup);
                        if (all instanceof Iterable<?> iter) {
                            collectEntities(iter, player);
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
                    }
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.collectNearbyTargets", ignored);
        }
    }

    public static void collectEntities(Iterable<?> entities, Player player) {
        for (Object obj : entities) {
            if (!(obj instanceof Entity e)) continue;
            if (e == player || e.getUUID().equals(player.getUUID())) continue;
            if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) continue;
            pendingAttackEntities.add(e);
            pendingAttackTargets.add(e.getId());
        }
    }

    // ============================================================
    // 裸调用层：SRG/官方名两试 + native 兜底
    // 名字表和偏移都只服务于实体，跟 TaiChiSword 一样住在这
    // ============================================================

    public static EntityDataAccessor<Float> getHealthKey() {
        EntityDataAccessor<Float> hk = HEALTH_KEY;
        if (hk != null) return hk;
        synchronized (EntityUtil.class) {
            if (HEALTH_KEY != null) return HEALTH_KEY;
            String[] names = new String[]{"DATA_HEALTH_ID", "f_20961_"};
            // 静态字段读值 native 优先，UNSAFE 偏移链兜底
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                for (String name : names) {
                    try {
                        Object key = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(LivingEntity.class, name);
                        if (key != null) {
                            HEALTH_KEY = (EntityDataAccessor<Float>) key;
                            return HEALTH_KEY;
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.getHealthKey", ignored);
                    }
                }
            }
            for (String name : names) {
                try {
                    Field f = LivingEntity.class.getDeclaredField(name);
                    long off = ClassTool.UNSAFE.staticFieldOffset(f);
                    Object base = ClassTool.UNSAFE.staticFieldBase(f);
                    HEALTH_KEY = (EntityDataAccessor<Float>) ClassTool.UNSAFE.getObject(base, off);
                    break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.getHealthKey", ignored);
                }
            }
        }
        return HEALTH_KEY;
    }
    public static void setHealthRaw(LivingEntity target, float health) {
        if (target == null) return;
        EntityDataAccessor<Float> healthKey = getHealthKey();
        if (healthKey == null) return;

        // 优先用 NativeUnsafe（按字段名，绕过 Java 层 Unsafe 拦截）
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                Object entityData = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(target, "entityData");
                if (entityData != null) {
                    Object map = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(entityData, "itemsById");
                    if (map != null) {
                        Object item = com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(
                                map, "get",
                                com.lx.loveofszh.jni.NativeUnsafe.sig(Object.class, int.class),
                                new Object[]{healthKey.getId()});
                        if (item != null) {
                            com.lx.loveofszh.jni.NativeUnsafe.putObjectField(item, "value", health);
                            return;
                        }
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.setHealthRaw", ignored);
            }
        }

        // fallback: UNSAFE 偏移方式
        if (ClassTool.UNSAFE == null || ClassTool.ENTITY_DATA_OFFSET < 0 || ClassTool.ITEMS_BY_ID_OFFSET < 0 || ClassTool.DATA_VALUE_OFFSET < 0)
            return;
        SynchedEntityData entityData = (SynchedEntityData) ClassTool.UNSAFE.getObject(target, ClassTool.ENTITY_DATA_OFFSET);
        if (entityData == null) return;
        Int2ObjectMap<?> map = (Int2ObjectMap<?>) ClassTool.UNSAFE.getObject(entityData, ClassTool.ITEMS_BY_ID_OFFSET);
        if (map == null) return;
        DataItem<?> item = (DataItem<?>) map.get(healthKey.getId());
        if (item != null) {
            ClassTool.UNSAFE.putObject(item, ClassTool.DATA_VALUE_OFFSET, health);
        }
    }
    public static final String[] MN_KILL = {"kill", "m_6074_"};
    public static final String[] MN_DISCARD = {"discard", "m_146870_"};
    public static final String[] MN_REMOVE = {"remove", "m_142687_"};
    public static final String[] MN_SET_REMOVED = {"setRemoved", "m_142467_"};
    public static final String[] MN_SET_HEALTH = {"setHealth", "m_21153_"};
    public static final String[] MN_HURT = {"hurt", "m_6469_"};
    public static final String[] MN_DIE = {"die", "m_6667_"};
    public static final String[] MN_GAME_EVENT = {"gameEvent", "m_146850_"};
    public static final String[] MN_DROP_EQUIPMENT = {"dropEquipment", "m_5907_"};
    public static final String[] MN_REMOVE_ALL_EFFECTS = {"removeAllEffects", "m_21219_"};
    public static final String[] MN_REMOVE_EFFECT = {"removeEffect", "m_21195_"};
    public static final String[] MN_TICK_DEATH = {"tickDeath", "m_6153_"};
    public static final String[] MN_REVIVE = {"revive"};
    public static final String[] MN_REVIVE_CAPS = {"reviveCaps"};
    public static final String[] MN_INVALIDATE_CAPS = {"invalidateCaps"};
    public static final String[] MN_ON_REMOVED_FROM_WORLD = {"onRemovedFromWorld"};
    public static final String[] MN_ON_CLIENT_REMOVAL = {"onClientRemoval"};
    public static final String[] MN_CAN_UPDATE = {"canUpdate"};
    public static final String[] MN_ON_UPDATE_ABILITIES = {"onUpdateAbilities", "m_6885_"};
    public static final String[] MN_SET_LEVEL_CALLBACK = {"setLevelCallback", "m_141960_"};
    public static final String[] MN_STOP_RIDING = {"stopRiding", "m_8127_"};
    public static final String[] MN_REMOVE_VEHICLE = {"removeVehicle", "m_6038_"};
    public static final String[] MN_UN_RIDE = {"unRide", "m_19877_"};
    public static final String[] MN_REMOVE_FREE_WILL = {"removeFreeWill", "m_147272_"};
    public static final String[] MN_SET_TARGET = {"setTarget", "m_6710_"};
    public static final String[] MN_SET_LAST_HURT_BY_MOB = {"setLastHurtByMob", "m_6703_"};
    public static final String[] MN_SET_LAST_HURT_MOB = {"setLastHurtMob", "m_21335_"};
    public static final String[] MN_SET_INVISIBLE = {"setInvisible", "m_6842_"};
    public static final String[] MN_SET_SILENT = {"setSilent", "m_20225_"};
    public static final String[] MN_SET_NO_GRAVITY = {"setNoGravity", "m_20242_"};
    public static final String[] MN_SET_GLOWING_TAG = {"setGlowingTag", "m_146915_"};
    public static final String[] MN_SET_POSE = {"setPose", "m_20124_"};
    public static final String[] MN_SET_AIR_SUPPLY = {"setAirSupply", "m_20301_"};
    public static final String[] MN_SET_TICKS_FROZEN = {"setTicksFrozen", "m_146917_"};
    public static final String[] MN_SET_DISCARD_FRICTION = {"setDiscardFriction", "m_147244_"};
    public static final String[] MN_SET_ABSORPTION = {"setAbsorptionAmount", "m_7911_"};
    public static final String[] MN_ANIMATE_HURT = {"animateHurt", "m_6053_"};
    public static final String[] MN_SET_INVULNERABLE = {"setInvulnerable", "m_20331_"};
    public static final String[] MN_EJECT_PASSENGERS = {"ejectPassengers", "m_20153_"};
    public static final String[] MN_MOVE_TO = {"moveTo", "m_6027_"};
    public static final String[] MN_MOVE_TO_VEC = {"moveTo", "m_20219_"};
    public static final String[] MN_TELEPORT_TO = {"teleportTo", "m_6021_"};
    public static final String[] MN_SET_POS = {"setPos", "m_6034_"};
    public static final String[] MN_SET_POS_VEC = {"setPos", "m_146884_"};
    public static final String[] MN_SET_DELTA_MOVEMENT = {"setDeltaMovement", "m_20256_"};
    public static final String[] MN_CLEAR_FIRE = {"clearFire", "m_20095_"};
    public static final String[] MN_SET_REMAINING_FIRE_TICKS = {"setRemainingFireTicks", "m_7311_"};
    public static final String[] MN_ADD_SAVE_DATA = {"addAdditionalSaveData", "m_7380_"};
    public static final String[] MN_READ_SAVE_DATA = {"readAdditionalSaveData", "m_7378_"};
    public static final String[] MN_SET_SIZE = {"setSize"};
    public static final Class<?>[] PT_FLOAT = {float.class};
    public static final Class<?>[] PT_INT = {int.class};
    public static final Class<?>[] PT_BOOL = {boolean.class};
    public static final Class<?>[] PT_INT_BOOL = {int.class, boolean.class};
    public static final Class<?>[] PT_DDD = {double.class, double.class, double.class};
    public static final Class<?>[] PT_DS = {DamageSource.class};
    public static final Class<?>[] PT_DS_FLOAT = {DamageSource.class, float.class};
    public static final Class<?>[] PT_REASON = {RemovalReason.class};
    public static final Class<?>[] PT_GAME_EVENT = {net.minecraft.world.level.gameevent.GameEvent.class};
    public static final Class<?>[] PT_POSE = {net.minecraft.world.entity.Pose.class};
    public static final Class<?>[] PT_VEC3 = {Vec3.class};
    public static final Class<?>[] PT_LIVING = {LivingEntity.class};
    public static final Class<?>[] PT_ENTITY = {Entity.class};
    public static final Class<?>[] PT_MOB_EFFECT = {net.minecraft.world.effect.MobEffect.class};
    public static final Class<?>[] PT_TAG = {net.minecraft.nbt.CompoundTag.class};
    public static final Class<?>[] PT_LEVEL_CALLBACK = {EntityInLevelCallback.class};
    /**
     * 方法是否存在（搜索类层次）— native invokeMethod 失败不抛异常，用这个校验是否真的调用到
     */
    public static boolean methodExistsUpHierarchy(Class<?> start, String name, Class<?>[] paramTypes) {
        for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                c.getDeclaredMethod(name, paramTypes);
                return true;
            } catch (NoSuchMethodException ignored) {
                LOSTrace.swallowed("EntityUtil.methodExistsUpHierarchy", ignored);
            } catch (Throwable ignored2) {
                LOSTrace.swallowed("EntityUtil.methodExistsUpHierarchy", ignored2);
            }
        }
        return false;
    }
    /**
     * 分层调用实体方法：第 1 层 Native 自实现反射（JNI，绕过 Java 层 Unsafe/反射拦截；
     * native 失败时静默返回默认值，用方法是否存在校验），第 2 层 Java 反射。
     *
     * @return true 表示某一层已成功发出调用
     */
    public static boolean invokeEntityMethodLayered(Object target, String[] names, Class<?>[] paramTypes,
                                                    Object[] args, Class<?> returnType) {
        if (target == null || names == null) return false;
        if (paramTypes == null) paramTypes = new Class<?>[0];
        Object[] jargs = (args == null || args.length == 0) ? null : args;
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            String sig = com.lx.loveofszh.jni.NativeUnsafe.sig(
                    returnType == null ? void.class : returnType, paramTypes);
            for (String name : names) {
                if (name == null) continue;
                try {
                    com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(target, name, sig, jargs);
                    if (methodExistsUpHierarchy(target.getClass(), name, paramTypes)) return true;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.methodExistsUpHierarchy", ignored);
                }
            }
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (String name : names) {
                if (name == null) continue;
                try {
                    Method m = c.getDeclaredMethod(name, paramTypes);
                    m.setAccessible(true);
                    m.invoke(target, args == null || args.length == 0 ? new Object[0] : args);
                    return true;
                } catch (NoSuchMethodException ignored) {
                    LOSTrace.swallowed("EntityUtil.methodExistsUpHierarchy", ignored);
                } catch (Throwable ignored2) {
                    LOSTrace.swallowed("EntityUtil.methodExistsUpHierarchy", ignored2);
                }
            }
        }
        return false;
    }
    /**
     * 分层调用 + 直接调用兜底：Native → Java 反射 → 直接调用（兜底即原实现的直接调用）
     */
    public static void callEntityMethod(Object target, String[] names, Class<?>[] paramTypes,
                                        Object[] args, Class<?> returnType, Runnable directFallback) {
        if (target == null) return;
        if (!invokeEntityMethodLayered(target, names, paramTypes, args, returnType) && directFallback != null) {
            try {
                directFallback.run();
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.methodExistsUpHierarchy", ignored);
            }
        }
    }
    /**
     * 已解析到 Method 时的 Native 优先调用（方法存在性由 getDeclaredMethod 保证）；true 表示已走 native
     */
    public static boolean nativeInvoke(Method m, Object target, Object[] args) {
        if (m == null || target == null || !com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) return false;
        try {
            com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(target, m.getName(),
                    com.lx.loveofszh.jni.NativeUnsafe.sig(m.getReturnType(), m.getParameterTypes()),
                    args == null || args.length == 0 ? null : args);
            return true;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.nativeInvoke", ignored);
            return false;
        }
    }
    public static void killRaw(Entity e) {
        callEntityMethod(e, MN_KILL, null, null, void.class, () -> e.kill());
    }
    public static void discardRaw(Entity e) {
        callEntityMethod(e, MN_DISCARD, null, null, void.class, () -> e.discard());
    }
    public static void removeRaw(Entity e, RemovalReason reason) {
        callEntityMethod(e, MN_REMOVE, PT_REASON, new Object[]{reason}, void.class, () -> e.remove(reason));
    }
    public static void setRemovedRaw(Entity e, RemovalReason reason) {
        callEntityMethod(e, MN_SET_REMOVED, PT_REASON, new Object[]{reason}, void.class, () -> e.setRemoved(reason));
    }
    /**
     * setHealthCallRaw 分层调用 setHealth 方法（setHealthRaw 是 Unsafe 直接写血量字段）
     */
    public static void setHealthCallRaw(LivingEntity e, float health) {
        callEntityMethod(e, MN_SET_HEALTH, PT_FLOAT, new Object[]{health}, void.class, () -> e.setHealth(health));
    }
    public static void hurtRaw(LivingEntity e, DamageSource source, float amount) {
        callEntityMethod(e, MN_HURT, PT_DS_FLOAT, new Object[]{source, amount}, boolean.class, () -> e.hurt(source, amount));
    }
    public static void dieRaw(LivingEntity e, DamageSource source) {
        callEntityMethod(e, MN_DIE, PT_DS, new Object[]{source}, void.class, () -> e.die(source));
    }
    public static void gameEventRaw(Entity e, net.minecraft.world.level.gameevent.GameEvent event) {
        callEntityMethod(e, MN_GAME_EVENT, PT_GAME_EVENT, new Object[]{event}, void.class, () -> e.gameEvent(event));
    }
    public static void invalidateCapsRaw(Entity e) {
        callEntityMethod(e, MN_INVALIDATE_CAPS, null, null, void.class, () -> e.invalidateCaps());
    }
    public static void stopRidingRaw(Entity e) {
        callEntityMethod(e, MN_STOP_RIDING, null, null, void.class, () -> e.stopRiding());
    }
    public static void removeVehicleRaw(Entity e) {
        callEntityMethod(e, MN_REMOVE_VEHICLE, null, null, void.class, () -> e.removeVehicle());
    }
    /**
     * 分层写实体同步数据（如 DATA_HEALTH_ID）：Native 改 DataItem.value → Native 调
     * SynchedEntityData.set → 直接调用（set 幂等，重复设置无害）。
     */
    public static void setEntityDataLayered(Entity target, EntityDataAccessor<Float> key, float value) {
        if (target == null || key == null) return;
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                Object entityData = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(target, "entityData");
                if (entityData != null) {
                    Object map = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(entityData, "itemsById");
                    Object item = null;
                    if (map != null) {
                        item = com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(map, "get",
                                com.lx.loveofszh.jni.NativeUnsafe.sig(Object.class, int.class),
                                new Object[]{key.getId()});
                    }
                    if (item != null) {
                        com.lx.loveofszh.jni.NativeUnsafe.putObjectField(item, "value", value);
                        return;
                    }
                    try {
                        com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(entityData, "set",
                                com.lx.loveofszh.jni.NativeUnsafe.sig(void.class, EntityDataAccessor.class, Object.class),
                                new Object[]{key, value});
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.setEntityDataLayered", ignored);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.setEntityDataLayered", ignored);
            }
        }
        try {
            target.getEntityData().set(key, value);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.setEntityDataLayered", ignored);
        }
    }
    public static void repairEntityDataValues(LivingEntity entity) {
        if (entity == null) return;
        try {
            // 偏移读写 native 优先（getObjectAt/putObjectAt 封装），UNSAFE 兜底
            SynchedEntityData entityData;
            Int2ObjectMap<?> map;
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                entityData = (SynchedEntityData) com.lx.loveofszh.jni.NativeUnsafe.getObjectField(entity, "entityData");
                if (entityData == null) return;
                map = (Int2ObjectMap<?>) com.lx.loveofszh.jni.NativeUnsafe.getObjectField(entityData, "itemsById");
            } else {
                if (ClassTool.UNSAFE == null || ClassTool.ENTITY_DATA_OFFSET < 0 || ClassTool.ITEMS_BY_ID_OFFSET < 0 || ClassTool.DATA_VALUE_OFFSET < 0) return;
                entityData = (SynchedEntityData) ClassTool.UNSAFE.getObject(entity, ClassTool.ENTITY_DATA_OFFSET);
                if (entityData == null) return;
                map = (Int2ObjectMap<?>) ClassTool.UNSAFE.getObject(entityData, ClassTool.ITEMS_BY_ID_OFFSET);
            }
            if (map == null) return;
            EntityDataAccessor<Float> healthKey = getHealthKey();
            if (healthKey == null) return;
            DataItem<?> healthItem = (DataItem<?>) map.get(healthKey.getId());
            if (healthItem != null) {
                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                    Object currentVal = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(healthItem, "value");
                    if (currentVal instanceof Float && ((Float) currentVal) < 20.0F) {
                        com.lx.loveofszh.jni.NativeUnsafe.putObjectField(healthItem, "value", 20.0F);
                    }
                } else {
                    Object currentVal = ClassTool.UNSAFE.getObject(healthItem, ClassTool.DATA_VALUE_OFFSET);
                    if (currentVal instanceof Float && ((Float) currentVal) < 20.0F) {
                        ClassTool.UNSAFE.putObject(healthItem, ClassTool.DATA_VALUE_OFFSET, 20.0F);
                    }
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.repairEntityDataValues", ignored);
        }
    }
    public static Object getFieldUnsafe(Object obj, String... fieldNames) {
        if (obj == null) return null;
        // Native 优先：getObjectField（实例）/getObjectStaticField（Class 目标）
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            for (String fieldName : fieldNames) {
                try {
                    if (obj instanceof Class<?> targetClass) {
                        Object v = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(targetClass, fieldName);
                        if (v != null) return v;
                    } else {
                        Object v = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(obj, fieldName);
                        if (v != null) return v;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.getFieldUnsafe", ignored);
                }
            }
        }
        for (Class<?> clazz = obj instanceof Class ? (Class<?>) obj : obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String fieldName : fieldNames) {
                try {
                    Field field = clazz.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    return field.get(obj instanceof Class ? null : obj);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.getFieldUnsafe", ignored);
                }
            }
        }
        return null;
    }
    /**
     * getFieldUnsafe 的公开版本，供其他类（SetHealthItem 等）走统一 native 优先封装。
     */
    public static Object getFieldUnsafePublic(Object obj, String... fieldNames) {
        return getFieldUnsafe(obj, fieldNames);
    }
    /**
     * 枚举类（含父类链）全部字段名。native 失败回退 getDeclaredFields。
     */
    public static java.util.List<String> enumFieldNames(Class<?> targetClass) {
        if (targetClass == null) return java.util.Collections.emptyList();
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                String[] names = com.lx.loveofszh.jni.NativeUnsafe.nativeGetDeclaredFieldNames(targetClass);
                if (names != null && names.length > 0) {
                    return java.util.Arrays.asList(names);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.enumFieldNames", ignored);
            }
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) out.add(f.getName());
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.enumFieldNames", ignored);
            }
        }
        return out;
    }
    /**
     * 查询字段签名（JNI 形式）。native 失败回退 Field.getType().descriptorString() 风格。
     */
    public static String fieldSig(Class<?> targetClass, String fieldName) {
        if (targetClass == null || fieldName == null) return null;
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                String sig = com.lx.loveofszh.jni.NativeUnsafe.nativeGetFieldSig(targetClass, fieldName);
                if (sig != null) return sig;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.fieldSig", ignored);
            }
        }
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                return com.lx.loveofszh.jni.NativeUnsafe.sig(f.getType());
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.fieldSig", ignored);
            }
        }
        return null;
    }
    /**
     * 枚举类（含父类链）全部方法名（去重）。native 失败回退 getDeclaredMethods。
     */
    public static java.util.List<String> enumMethodNames(Class<?> targetClass) {
        if (targetClass == null) return java.util.Collections.emptyList();
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                String[] names = com.lx.loveofszh.jni.NativeUnsafe.nativeGetDeclaredMethodNames(targetClass);
                if (names != null && names.length > 0) {
                    return java.util.Arrays.asList(names);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.enumMethodNames", ignored);
            }
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    if (!out.contains(m.getName())) out.add(m.getName());
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.enumMethodNames", ignored);
            }
        }
        return out;
    }
    /**
     * 查询字段偏移（native 缓存优先）。失败返回 -1。
     */
    public static long fieldOffset(Class<?> targetClass, String fieldName) {
        if (targetClass == null || fieldName == null) return -1;
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                return com.lx.loveofszh.jni.NativeUnsafe.nativeFieldOffset(targetClass, fieldName);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.fieldOffset", ignored);
            }
        }
        try {
            Field f = targetClass.getDeclaredField(fieldName);
            f.setAccessible(true);
            return ClassTool.UNSAFE.objectFieldOffset(f);
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.fieldOffset", ignored);
            return -1;
        }
    }
    /**
     * 按名查 Field（含父类链）。
     */
    public static Field findFieldInHierarchy(Class<?> targetClass, String fieldName) {
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(fieldName);
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.findFieldInHierarchy", ignored);
            }
        }
        return null;
    }
    /**
     * 按名查 Method（含父类链；native 枚举确认存在后用反射拿 Method 对象做参数分析）。
     */
    public static Method findMethodAnywhere(Class<?> targetClass, String methodName) {
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(methodName)) return m;
            }
        }
        return null;
    }
    public static void setFieldUnsafe(Object obj, String fieldName, Object value) {
        if (obj == null) return;
        // 优先用 NativeUnsafe（绕过 Java 层反射拦截）
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                if (value instanceof Boolean) {
                    com.lx.loveofszh.jni.NativeUnsafe.putBooleanField(obj, fieldName, (Boolean) value);
                    return;
                } else if (value instanceof Integer) {
                    com.lx.loveofszh.jni.NativeUnsafe.putIntField(obj, fieldName, (Integer) value);
                    return;
                } else if (value instanceof Long) {
                    com.lx.loveofszh.jni.NativeUnsafe.putLongField(obj, fieldName, (Long) value);
                    return;
                } else if (value instanceof Float) {
                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(obj, fieldName, (Float) value);
                    return;
                } else if (value instanceof Double) {
                    com.lx.loveofszh.jni.NativeUnsafe.putDoubleField(obj, fieldName, (Double) value);
                    return;
                } else {
                    com.lx.loveofszh.jni.NativeUnsafe.putObjectField(obj, fieldName, value);
                    return;
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.setFieldUnsafe", ignored);
            }
        }
        // fallback: 反射
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            try {
                Field field = clazz.getDeclaredField(fieldName);
                field.setAccessible(true);
                field.set(obj, value);
                return;
            } catch (Exception ignored) {
                LOSTrace.swallowed("EntityUtil.setFieldUnsafe", ignored);
            }
        }
    }
    public static void setFieldByName(Object obj, String fieldName1, String fieldName2, Object value) {
        if (obj == null) return;
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String name : new String[]{fieldName1, fieldName2}) {
                if (name == null) continue;
                try {
                    Field field = clazz.getDeclaredField(name);
                    field.setAccessible(true);
                    field.set(obj, value);
                    return;
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.setFieldByName", ignored);
                }
            }
        }
    }

    // ============================================================
    // 实体生死簿：终止/摘索引/换绑/隔离/标记/主人登记/死亡名单
    // 
    // ============================================================

    public static volatile boolean killMAXDone = false;
    public static volatile boolean ATTACKING = false;
    public static volatile boolean MS_Attack = false;
    public static final java.util.concurrent.ConcurrentHashMap<String, net.minecraft.world.phys.Vec3> ENTITY_DEATH_POS = new java.util.concurrent.ConcurrentHashMap<>();
    public static final java.util.concurrent.ConcurrentHashMap<String, Float> ENTITY_DEATH_RANGE = new java.util.concurrent.ConcurrentHashMap<>();
    public static final Set<String> EOP_DEATH = new java.util.HashSet<>();
    public static final Map<Entity, Boolean> lifeLockedEntities = new java.util.WeakHashMap<>();
    public static final java.util.WeakHashMap<Object, Boolean> superSetHealthEntities = new java.util.WeakHashMap<>();
    public static boolean superSetHealth_DX = false;
    public static final Set<SynchedEntityData> MODIFIED_ENTITIES_DX = new HashSet<>();
    public static final Map<String, SimpleEntry<Float, Set<Vec3>>> srLock = new HashMap<>();
    public static final Map<LivingEntity, Long> fallingEntities = new ConcurrentHashMap<>();

    /**
     * 下落实体收尾（S8 自 LOSThread 迁入）：gravity/invulnerable 恢复 + DISCARDED，
     * 并清 fallingEntities。原 updateEntityStates；entitiesToRemove 半边经裁决删除
     * （全仓无写入方，死逻辑）。
     */
    public static void tickFalling() {
        long currentTime = System.currentTimeMillis();
        Iterator<Entry<LivingEntity, Long>> iterator = fallingEntities.entrySet().iterator();
        while (iterator.hasNext()) {
            Entry<LivingEntity, Long> entry = iterator.next();
            LivingEntity entity = entry.getKey();
            long startTime = entry.getValue();
            if (entity.isAlive() && !entity.isRemoved()) {
                if (currentTime - startTime >= 1000L) {
                    callEntityMethod(entity, MN_SET_NO_GRAVITY, PT_BOOL, new Object[]{false}, void.class, () -> entity.setNoGravity(false));
                    callEntityMethod(entity, MN_SET_INVULNERABLE, PT_BOOL, new Object[]{false}, void.class, () -> entity.setInvulnerable(false));
                    removeRaw(entity, RemovalReason.DISCARDED);
                    iterator.remove();
                }
            } else {
                iterator.remove();
            }
        }
        fallingEntities.keySet().removeIf(entity -> !entity.isAlive() || entity.isRemoved());
    }
    public static final Set<String> OWNER_SIGNS = ConcurrentHashMap.newKeySet();
    /**
     * 独立 owner 标记（volatile String，与 OWNER_SIGNS 的 Set 类型不同）。
     * checkLOSOwner 第四路兜底：反射清空 OWNER_SIGNS 不影响此字段。
     */
    static volatile String OWNER_UUID_FLAG = null;
    /**
     * owner 识别兜底 UUID（S8 自 LoveOFSzhSword 迁入；原字段名 UUID，
     * 因与 EntityUtil 内 java.util.UUID 类型用法冲突随迁改名）。
     */
    public static volatile String OWNER_UUID_FALLBACK = Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getUUID().toString() : null;
    public static final Set<LocalPlayer> CLIENT_OWNERS = ConcurrentHashMap.newKeySet();
    public static final Set<ServerPlayer> SERVER_OWNERS = ConcurrentHashMap.newKeySet();
    public static final Map<String, Entity> DEATH_ENTITIES = new ConcurrentHashMap<>();
    public static final Map<Entity, Integer> DEATH_ANIM_TICKS = new ConcurrentHashMap<>();
    public static float deathAnimPartialTick = 0;
    public static final Map<Integer, Set<LevelEntityGetterAdapter<Entity>>> GETTERS = Map.of(
            0, new HashSet<>(),
            1, new HashSet<>(),
            2, new HashSet<>()
    );
    public static final int SC_CLIENT = 0;
    public static final int SC_SERVER = 1;
    public static final int SC_UNKNOW = 2;
    public static volatile Object[] SC_STEVE = new Object[2];
    public static final Set<UUID> LOS_TERMINATED_UUIDS = ConcurrentHashMap.newKeySet();
    public static final Set<Integer> LOS_TERMINATED_IDS = ConcurrentHashMap.newKeySet();
    public static final Set<Entity> LOS_TERMINATED_OBJECTS = Collections.newSetFromMap(new WeakHashMap<>());
    public static final Object LOS_TERMINATED_LOCK = new Object();
    public static volatile boolean blockSpawning = false;
    public static volatile boolean animHookReady = false;
    public static final Set<UUID> markedEntities_DX = new HashSet<>();
    /**
     * 客户端实体容器清除（必须在 Render 线程执行）：
     * 从 entityStorage 的 byId/byUuid 与 tickingEntities.active 中移除目标实体。
     * 由 attack 投递（非 Render 线程时经 Minecraft.execute 排队）。
     */
    public static void purgeClientEntityStorage(Entity entity, ClientLevel clientWorld) {
        if (entity == null || clientWorld == null) return;
        try {
            Object storage = EntityUtil.getFieldUnsafe(clientWorld, "entityStorage");
            // 字段枚举 native 优先；byId/byUuid 容器替换走 putObjectField
            for (String innerHolderName : EntityUtil.enumFieldNames(storage.getClass())) {
                try {
                    Object inner;
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        inner = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(storage, innerHolderName);
                    } else {
                        Field f = storage.getClass().getDeclaredField(innerHolderName);
                        f.setAccessible(true);
                        inner = f.get(storage);
                    }
                    if (inner == null) continue;
                    for (String fieldName : EntityUtil.enumFieldNames(inner.getClass())) {
                        try {
                            Object cur;
                            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                cur = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(inner, fieldName);
                            } else {
                                Field ff = inner.getClass().getDeclaredField(fieldName);
                                ff.setAccessible(true);
                                cur = ff.get(inner);
                            }
                            if (fieldName.equals("byId") && cur instanceof Int2ObjectMap) {
                                Int2ObjectMap<?> copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap<?>) cur);
                                copy.remove(entity.getId());
                                EntityUtil.setFieldUnsafe(inner, fieldName, copy);
                            }
                            if (fieldName.equals("byUuid") && cur instanceof Map) {
                                Map<UUID, ?> copy = new HashMap<>((Map<UUID, ?>) cur);
                                copy.remove(entity.getUUID());
                                EntityUtil.setFieldUnsafe(inner, fieldName, copy);
                            }
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("EntityUtil.purgeClientEntityStorage", ignored);
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.purgeClientEntityStorage", ignored);
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.purgeClientEntityStorage", ignored);
        }
        try {
            Object ticking = EntityUtil.getFieldUnsafe(clientWorld, "tickingEntities");
            Object active = EntityUtil.getFieldUnsafe(ticking, "active");
            if (active instanceof Int2ObjectMap) {
                Int2ObjectMap<?> copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap<?>) active);
                copy.remove(entity.getId());
                EntityUtil.setFieldUnsafe(ticking, "active", copy);
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EntityUtil.purgeClientEntityStorage", ignored);
        }
    }
    public static Object nativeForceKill(Entity entity) {
        try {
            return com.lx.loveofszh.jni.JSNI.request("NativeForceKill", entity);
        } catch (Throwable t) {
            System.out.println("[LOS] nativeForceKill failed: " + t);
            return null;
        }
    }
    public static int heapScanKillEntities() {
        try {
            Object result = com.lx.loveofszh.jni.JSNI.request("HeapScanKillEntities");
            if (result instanceof Integer) {
                return (Integer) result;
            }
        } catch (Throwable t) {
            System.out.println("[LOS] heapScanKillEntities failed: " + t);
        }
        return 0;
    }
    public static int stopEntityTick(Class<?> entityClass) {
        if (entityClass == null) return -1;
        try {
            byte[] bytecode = generateEmptyTickBytecode(entityClass);
            if (bytecode == null) return -2;
            Object result = com.lx.loveofszh.jni.JSNI.request("RedefineClass", entityClass, bytecode);
            if (result instanceof Integer) {
                return (Integer) result;
            }
        } catch (Throwable t) {
            System.out.println("[LOS] stopEntityTick failed: " + t);
        }
        return -3;
    }
    public static byte[] generateEmptyTickBytecode(Class<?> entityClass) {
        try {
            org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(entityClass.getName());
            org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(reader, 0);
            org.objectweb.asm.ClassVisitor visitor = new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, writer) {
                @Override
                public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {

                    if ("tick".equals(name) && "()V".equals(descriptor)) {
                        org.objectweb.asm.MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                        mv.visitCode();
                        mv.visitInsn(org.objectweb.asm.Opcodes.RETURN);
                        mv.visitMaxs(0, 1);
                        mv.visitEnd();
                        return null;
                    }
                    return super.visitMethod(access, name, descriptor, signature, exceptions);
                }
            };
            reader.accept(visitor, 0);
            return writer.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOS] generateEmptyTickBytecode failed: " + t);
            return null;
        }
    }
    public static void procLevel(net.minecraft.world.level.Level level) {
        if (level == null) return;
        try {
            if (level instanceof ServerLevel serverLevel) {
                for (Entity entityIn : getServerEntities(serverLevel)) {
                    try {
                        checkOwner(entityIn);
                        if (shouldDeath(entityIn)) {
                            EntityUtil.attack(entityIn);
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.procLevel", ignored);
                    }
                }
            } else if (level instanceof ClientLevel clientLevel) {
                for (Entity entityIn : getClientEntities(clientLevel)) {
                    try {
                        checkOwner(entityIn);
                        if (shouldDeath(entityIn)) {
                            EntityUtil.attack(entityIn);
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.procLevel", ignored);
                    }
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }

        try {
            if (com.lx.loveofszh.item.LoveOFSzhSword.FuckRender) {
                if (level instanceof ClientLevel) {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc.gui != null) {
                        try {
                            Object bossOverlay = EntityUtil.getFieldUnsafe(mc.gui, "bossOverlay");
                            if (bossOverlay != null) {
                                Object events = EntityUtil.getFieldUnsafe(bossOverlay, "events");
                                if (events instanceof Map<?, ?> map) map.clear();
                            }
                        } catch (Throwable ignored2) {
                            LOSTrace.swallowed("EntityUtil.procLevel", ignored2);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.procLevel", ignored);
        }
    }
    public static void procAll() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.player != null && checkLOSOwner(mc.player)) {
                safeEntity(mc.player);
                LOSClient.procGui(mc);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.procAll", ignored);
        }
    }
    public static void safeEntity(net.minecraft.world.entity.Entity entity) {
        if (entity instanceof net.minecraft.world.entity.LivingEntity le) {
            try {
                if (le.getHealth() <= 0F || le.isDeadOrDying()) {
                    try {
                        EntityUtil.setHealthRaw(le, 20F);
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }
                    try {
                        EntityUtil.setHealthCallRaw(le, 20F);
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }
                    try {
                        EntityUtil.callEntityMethod(le, EntityUtil.MN_REMOVE_ALL_EFFECTS, null, null, boolean.class, () -> le.removeAllEffects());
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }
                    try {
                        EntityUtil.callEntityMethod(le, EntityUtil.MN_CLEAR_FIRE, null, null, void.class, () -> le.clearFire());
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }
                    try {
                        EntityUtil.callEntityMethod(le, EntityUtil.MN_SET_AIR_SUPPLY, EntityUtil.PT_INT, new Object[]{le.getMaxAirSupply()}, void.class, () -> le.setAirSupply(le.getMaxAirSupply()));
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }
                    try {
                        EntityUtil.callEntityMethod(le, EntityUtil.MN_SET_REMAINING_FIRE_TICKS, EntityUtil.PT_INT, new Object[]{0}, void.class, () -> le.setRemainingFireTicks(0));
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }
                    try {
                        EntityUtil.callEntityMethod(le, EntityUtil.MN_SET_TICKS_FROZEN, EntityUtil.PT_INT, new Object[]{0}, void.class, () -> le.setTicksFrozen(0));
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }
                    try {
                        EntityUtil.setEntityDataLayered(le, net.minecraft.world.entity.LivingEntity.DATA_HEALTH_ID, 20F);
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }
                    try {
                        EntityUtil.setHealthRaw(le, 20F);
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }

                    try {
                        le.deathTime = 0;
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                    }

                    if (le instanceof net.minecraft.world.entity.player.Player player) {
                        try {
                            // native 优先写 boolean 字段，反射兜底
                            boolean done = false;
                            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                                for (String fieldName : new String[]{"f_20890_", "dead", "f_36406_"}) {
                                    try {
                                        com.lx.loveofszh.jni.NativeUnsafe.putBooleanField(le, fieldName, false);
                                        done = true;
                                        break;
                                    } catch (Throwable ignored2) {
                                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored2);
                                    }
                                }
                            }
                            if (!done) {
                                for (String fieldName : new String[]{"f_20890_", "dead", "f_36406_"}) {
                                    try {
                                        Field deadField = LivingEntity.class.getDeclaredField(fieldName);
                                        deadField.setAccessible(true);
                                        deadField.setBoolean(le, false);
                                        break;
                                    } catch (NoSuchFieldException ignored2) {
                                        LOSTrace.swallowed("EntityUtil.safeEntity", ignored2);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                        }

                        try {
                            EntityUtil.setFieldUnsafe(le, "dead", false);
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                        }
                        try {
                            EntityUtil.setFieldUnsafe(le, "deathTime", 0);
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                        }
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
            }

            if (le instanceof net.minecraft.client.player.LocalPlayer) {
                try {
                    net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                    if (mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
                        System.out.println("[LOS] safeEntity: closing DeathScreen (health=" + le.getHealth() + ")");
                        mc.setScreen(null);
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
                }
            }
            try {
                net.minecraft.world.food.FoodData fd = le instanceof net.minecraft.world.entity.player.Player p ? p.getFoodData() : null;
                if (fd != null && fd.getFoodLevel() < 20) {
                    fd.setFoodLevel(20);
                    fd.setSaturation(20F);
                    fd.setExhaustion(0F);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.safeEntity", ignored);
            }
        }
    }
    public static void clearDeath() {
        EOP_DEATH.clear();
        LOSCore.LOS_DEATH[0] = false;
        LOSCore.LOS_DEATH[1] = false;
    }
    public static Set<net.minecraft.world.entity.Entity> getClientEntities() {
        Set<net.minecraft.world.entity.Entity> entities = new java.util.HashSet<>();
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level != null) {
            for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
                entities.add(e);
            }
        }
        return entities;
    }
    public static Set<net.minecraft.world.entity.Entity> getServerEntities() {
        Set<net.minecraft.world.entity.Entity> entities = new java.util.HashSet<>();
        net.minecraft.server.MinecraftServer server = getServer();
        if (server != null) {
            for (net.minecraft.server.level.ServerLevel sl : server.getAllLevels()) {
                entities.addAll(getServerEntities(sl));
            }
        }
        return entities;
    }
    public static boolean isEntitySpawningBlocked() {
        return blockSpawning;
    }
    public static boolean toggleEntitySpawnBlocking() {
        blockSpawning = !blockSpawning;
        return blockSpawning;
    }
    public static boolean isSpawnBlocked(Entity entity) {
        if (!blockSpawning) return false;
        if (entity == null) return false;
        if (entity instanceof Player) return false;

        boolean isOwnerOwned = entity instanceof LxEntity
                || entity instanceof NinetyOneWither
                || entity instanceof RainbowLightningBolt;
        if (!isOwnerOwned && entity instanceof Projectile proj) {
            Entity owner = proj.getOwner();
            if (owner instanceof Player player && checkLOSOwner(player)) {
                isOwnerOwned = true;
            }
        }
        if (isOwnerOwned) {
            return LoveOFSzhSword.isBanned(entity)
                    || LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType());
        }

        return true;
    }
    public static boolean isSpawnBlocked(EntityAccess entityAccess) {
        if (!blockSpawning) return false;
        if (entityAccess instanceof Entity entity) {
            return isSpawnBlocked(entity);
        }
        return false;
    }
    /**
     * BANNED 实体判断：被 LOS 攻击过的实体（按 UUID 或 EntityType 过滤）。
     */
    public static boolean isBannedEntity(Entity entity) {
        if (entity == null) return false;
        return isLOSTerminated(entity)
                || LoveOFSzhSword.isBanned(entity)
                || LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType());
    }
    /**
     * EntityAccess 版 BANNED 判断：EntityLookup 存的是 EntityAccess，非 Entity 只能按 UUID 过滤。
     */
    public static boolean isBannedEntityAccess(net.minecraft.world.level.entity.EntityAccess access) {
        if (access == null) return false;
        if (access instanceof Entity entity) {
            return isBannedEntity(entity);
        }
        return LoveOFSzhSword.isBanned(access.getUUID());
    }
    public static boolean isLOSTerminated(Object value) {
        if (!(value instanceof Entity entity)) return false;
        UUID uuid;
        try {
            uuid = entity.getUUID();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.isLOSTerminated", ignored);
            uuid = null;
        }
        if (uuid != null && LOS_TERMINATED_UUIDS.contains(uuid)) return true;
        if (LOS_TERMINATED_IDS.contains(entity.getId())) return true;
        synchronized (LOS_TERMINATED_LOCK) {
            return LOS_TERMINATED_OBJECTS.contains(entity);
        }
    }
    public static boolean isTerminatedEntity(Object value) {
        return isLOSTerminated(value);
    }
    public static void removeEntityFromIndexes(Object container, Entity entity) {
        if (container == null || entity == null) return;
        try {
            Object byId = EntityUtil.getFieldUnsafe(container, "byId", "f_156807_");
            if (byId instanceof Map<?, ?> map) {
                ((Map<?, ?>) map).remove(entity.getId());
            }
            if (byId instanceof Int2ObjectMap<?> map) {
                map.remove(entity.getId());
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.removeEntityFromIndexes", ignored);
        }
        try {
            Object byUuid = EntityUtil.getFieldUnsafe(container, "byUuid", "f_156808_");
            if (byUuid instanceof Map<?, ?> map) {
                ((Map<?, ?>) map).remove(entity.getUUID());
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.removeEntityFromIndexes", ignored);
        }
    }
    public static void purgeTerminatedServerIndexes(ServerLevel level, Entity entity) {
        if (level == null || entity == null) return;
        try {
            Object manager = level.entityManager;
            Object visible = EntityUtil.getFieldUnsafe(manager, "visibleEntityStorage");
            removeEntityFromIndexes(visible, entity);
            Object known = EntityUtil.getFieldUnsafe(manager, "knownUuids");
            if (known instanceof Set<?> set) ((Set<?>) set).remove(entity.getUUID());
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.purgeTerminatedServerIndexes", ignored);
        }
        try {
            Object active = EntityUtil.getFieldUnsafe(level.entityTickList, "active", "f_156903_");
            if (active instanceof Int2ObjectMap<?> map) map.remove(entity.getId());
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.purgeTerminatedServerIndexes", ignored);
        }
        try {
            Object chunkMap = EntityUtil.getFieldUnsafe(level.getChunkSource(), "chunkMap", "f_9546_");
            Object entityMap = EntityUtil.getFieldUnsafe(chunkMap, "entityMap", "f_8414_", "f_8244_");
            if (entityMap instanceof Int2ObjectMap<?> map) map.remove(entity.getId());
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.purgeTerminatedServerIndexes", ignored);
        }
        try {
            MinecraftServer server = level.getServer();
            if (server != null) {
                ClientboundRemoveEntitiesPacket packet = new ClientboundRemoveEntitiesPacket(entity.getId());
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    player.connection.send(packet);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.purgeTerminatedServerIndexes", ignored);
        }
    }
    public static void purgeTerminatedClientIndexes(ClientLevel level, Entity entity) {
        if (level == null || entity == null) return;
        try {
            Object manager = level.entityStorage;
            Object storage = EntityUtil.getFieldUnsafe(manager, "entityStorage");
            removeEntityFromIndexes(storage, entity);
            removeEntityFromIndexes(manager, entity);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.purgeTerminatedClientIndexes", ignored);
        }
        try {
            Object active = EntityUtil.getFieldUnsafe(level.tickingEntities, "active", "f_156903_");
            if (active instanceof Int2ObjectMap<?> map) map.remove(entity.getId());
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.purgeTerminatedClientIndexes", ignored);
        }
    }
    public static void invalidateTerminatedReferences() {
        synchronized (LOS_TERMINATED_LOCK) {
            LOS_TERMINATED_OBJECTS.removeIf(Objects::isNull);
        }
        try {
            Class<?> eopUtil = Class.forName("plz.lizi.endofplz.util.EOPUtil", false, Thread.currentThread().getContextClassLoader());
            // native 优先读取静态字段（绕过 Java 层反射拦截），失败回退反射
            Object value = null;
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                try {
                    value = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(eopUtil, "SC_STEVE");
                } catch (Throwable ignoredNative) {
                    LOSTrace.swallowed("EntityUtil.invalidateTerminatedReferences", ignoredNative);
                }
            }
            if (value == null) {
                Field field = eopUtil.getDeclaredField("SC_STEVE");
                field.setAccessible(true);
                value = field.get(null);
            }
            if (value instanceof Object[] array) {
                for (int i = 0; i < array.length; i++) {
                    if (array[i] instanceof Entity entity && isLOSTerminated(entity)) array[i] = null;
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.invalidateTerminatedReferences", ignored);
        }
    }
    public static void purgeTerminatedEntityIndexes() {
        Set<Entity> snapshot;
        synchronized (LOS_TERMINATED_LOCK) {
            snapshot = new HashSet<>(LOS_TERMINATED_OBJECTS);
        }
        for (Entity entity : snapshot) {
            if (entity == null) continue;
            try {
                if (entity.level() instanceof ServerLevel serverLevel) {
                    purgeTerminatedServerIndexes(serverLevel, entity);
                } else if (entity.level() instanceof ClientLevel clientLevel) {
                    purgeTerminatedClientIndexes(clientLevel, entity);
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.purgeTerminatedEntityIndexes", ignored);
            }
        }
        invalidateTerminatedReferences();
    }
    public static void terminateEntity(Entity entity) {
        if (entity == null || checkLOSOwner(entity)) return;
        UUID uuid = null;
        try {
            uuid = entity.getUUID();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        if (uuid != null) LOS_TERMINATED_UUIDS.add(uuid);
        try {
            LOS_TERMINATED_IDS.add(entity.getId());
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        synchronized (LOS_TERMINATED_LOCK) {
            LOS_TERMINATED_OBJECTS.add(entity);
        }
        try {
            LoveOFSzhSword.BANNED_ENTITIES.add(entity.getUUID());
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        try {
            LoveOFSzhSword.BANNED_ENTITY_TYPES.add(entity.getType());
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        try {
            entity.removalReason = RemovalReason.KILLED;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        try {
            entity.isAddedToWorld = false;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        try {
            entity.levelCallback = EntityInLevelCallback.NULL;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        try {
            entity.hurtMarked = true;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        try {
            EntityUtil.setFieldUnsafe(entity, "valid", false);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        try {
            EntityUtil.setFieldUnsafe(entity, "canUpdate", false);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        if (entity instanceof LivingEntity living) {
            try {
                living.dead = true;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
            }
            try {
                living.deathTime = 100;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
            }
            try {
                living.hurtTime = 0;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
            }
            try {
                living.hurtDuration = 0;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
            }
            try {
                living.invulnerableTime = 0;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
            }
            try {
                EntityUtil.setHealthRaw(living, 0.0F);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
            }
            try {
                living.getEntityData().set(LivingEntity.DATA_HEALTH_ID, 0.0F);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
            }
        }
        try {
            if (entity.level() instanceof ServerLevel serverLevel) {
                purgeTerminatedServerIndexes(serverLevel, entity);
            } else if (entity.level() instanceof ClientLevel clientLevel) {
                purgeTerminatedClientIndexes(clientLevel, entity);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.terminateEntity", ignored);
        }
        invalidateTerminatedReferences();
    }
    /**
     * 过滤实体查询结果，剔除 BANNED 实体（补 forge entity list 等 getAll 查询路径）。
     */
    public static <T extends net.minecraft.world.level.entity.EntityAccess> java.util.List<T> filterBannedAccess(Iterable<T> entities) {
        java.util.List<T> filtered = new java.util.ArrayList<>();
        for (T e : entities) {
            if (!isBannedEntityAccess(e)) filtered.add(e);
        }
        return filtered;
    }
    /**
     * 读 EntityLookup.byId（服务端实体 ID 索引），MCP + SRG 双名。
     */
    public static it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> getEntityLookupById(Object lookup) {
        Object v = EntityUtil.getFieldUnsafe(lookup, "byId", "f_156807_");
        return v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap ? (it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) v : null;
    }
    /**
     * 读 EntityLookup.byUuid（服务端实体 UUID 索引），MCP + SRG 双名。
     */
    public static java.util.Map<?, ?> getEntityLookupByUuid(Object lookup) {
        Object v = EntityUtil.getFieldUnsafe(lookup, "byUuid", "f_156808_");
        return v instanceof java.util.Map ? (java.util.Map<?, ?>) v : null;
    }
    /**
     * 读 EntityTickList.active（服务端 tick 实体表），MCP + SRG 双名。
     */
    public static it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> getEntityTickListActive(Object tickList) {
        Object v = EntityUtil.getFieldUnsafe(tickList, "active", "f_156903_");
        return v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap ? (it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) v : null;
    }
    /**
     * 写 EntityTickList.iterated（迭代保护字段），MCP + SRG 双名。
     */
    public static void setEntityTickListIterated(Object tickList, Object iterated) {
        EntityUtil.setFieldByName(tickList, "iterated", "f_156905_", iterated);
    }
    public static Set<Entity> getServerEntities(ServerLevel serverLevel) {
        Set<Entity> entities = new HashSet<>();
        try {
            serverLevel.getEntities().getAll().forEach(entities::add);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.getServerEntities", ignored);
        }
        try {
            Object em = serverLevel.entityManager;
            if (em != null) {
                try {
                    Object vis = EntityUtil.getFieldUnsafe(em, "visibleEntityStorage");
                    if (vis != null) {
                        Map<?, ?> byUuid = (Map<?, ?>) EntityUtil.getFieldUnsafe(vis, "byUuid");
                        if (byUuid != null) {
                            for (Object e : byUuid.values()) {
                                if (e instanceof Entity entity) entities.add(entity);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.getServerEntities", ignored);
                }
                try {
                    Object sectionStorage = EntityUtil.getFieldUnsafe(em, "sectionStorage");
                    if (sectionStorage != null) {
                        Object sections = EntityUtil.getFieldUnsafe(sectionStorage, "sections");
                        if (sections instanceof Iterable<?> iterable) {
                            for (Object section : iterable) {
                                if (section != null) {
                                    try {
                                        java.lang.reflect.Method getEntities = section.getClass().getMethod("getEntities", Consumer.class);
                                        getEntities.invoke(section, (Consumer<Entity>) entities::add);
                                    } catch (Throwable ignored2) {
                                        LOSTrace.swallowed("EntityUtil.getServerEntities", ignored2);
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.getServerEntities", ignored);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.getServerEntities", ignored);
        }
        try {
            for (ServerPlayer sp : SERVER_OWNERS) {
                if (sp != null) entities.add(sp);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.getServerEntities", ignored);
        }
        return entities;
    }
    public static Set<Entity> getClientEntities(ClientLevel clientLevel) {
        Set<Entity> entities = new HashSet<>();
        try {
            clientLevel.getEntities().getAll().forEach(entities::add);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.getClientEntities", ignored);
        }
        try {
            Object es = clientLevel.entityStorage;
            if (es != null) {
                try {
                    Object sectionStorage = EntityUtil.getFieldUnsafe(es, "sectionStorage");
                    if (sectionStorage != null) {
                        Object sections = EntityUtil.getFieldUnsafe(sectionStorage, "sections");
                        if (sections instanceof Iterable<?> iterable) {
                            for (Object section : iterable) {
                                if (section != null) {
                                    try {
                                        java.lang.reflect.Method getEntities = section.getClass().getMethod("getEntities", Consumer.class);
                                        getEntities.invoke(section, (Consumer<Entity>) entities::add);
                                    } catch (Throwable ignored2) {
                                        LOSTrace.swallowed("EntityUtil.getClientEntities", ignored2);
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.getClientEntities", ignored);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.getClientEntities", ignored);
        }
        try {
            for (LocalPlayer lp : CLIENT_OWNERS) {
                if (lp != null) entities.add(lp);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.getClientEntities", ignored);
        }
        return entities;
    }
    public static String getEntitySign(Object base) {
        if (base instanceof Player player) {
            return player.getUUID().toString();
        }
        if (base instanceof Entity entity) {
            return entity.getClass().getName() + "@" + entity.getId();
        }
        return null;
    }
    public static Set<String> getSigns() {
        return java.util.Collections.unmodifiableSet(OWNER_SIGNS);
    }
    public static boolean isProtectedEntity(Object base) {
        return base instanceof LxEntity || base instanceof NinetyOneWither;
    }
    /**
     * Sponge Mixin 处理体不能直接引用 NinetyOneWither：
     * 其实例构造时会 setClassName 伪装成 net.minecraft.world.entity.animal.Cat，
     * 改名后 Mixin 预处理器按原名 forName 会 ClassNotFound
     * （2026-08-19 22:55 生产实测：world join 时 EntitySectionMixin 应用崩溃）。
     * mixin 体统一改走这两个助手（Util 本身永不改名）。
     */
    public static boolean isNinetyOneWither(Object o) {
        return o instanceof com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
    }
    public static boolean isNinetyOneWitherProtected(Object o) {
        return o instanceof com.lx.loveofszh.entity.nineonewither.NinetyOneWither w && !w.canForceRemove();
    }
    public static boolean checkLOSOwner(Object base) {
        if (base instanceof com.lx.loveofszh.entity.LxEntity) return true;
        if (base instanceof Player player) {
            String sign = player.getUUID().toString();
            // 路1：硬编码 UUID 兜底（OWNER_UUID_FALLBACK，服务端 registerOwner 时补齐）
            try {
                if (OWNER_UUID_FALLBACK != null
                        && !OWNER_UUID_FALLBACK.isEmpty()
                        && OWNER_UUID_FALLBACK.equals(sign)) {
                    refreshOwnerCaches(sign);
                    return true;
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.checkLOSOwner", ignored);
            }
            // 路2：OWNER_SIGNS 缓存
            if (OWNER_SIGNS.contains(sign)) return true;
            // 路4：独立标记 OWNER_UUID_FLAG（volatile String，与 Set 类型不同）
            if (OWNER_UUID_FLAG != null && OWNER_UUID_FLAG.equals(sign)) {
                refreshOwnerCaches(sign);
                return true;
            }
            // 路3：物品实时检测（不依赖任何缓存，反射无法清空）。
            // 必须只读 Inventory 的底层列表：getOffhandItem/getItem/getItemBySlot 都可能被
            // MixinPro 注入，而这些处理器会回调 shouldDeath/checkLOSOwner，不能在 owner 判断
            // 内再次调用它们，否则会形成 shouldDeath -> checkLOSOwner -> getOffhandItem -> ... 递归。
            net.minecraft.world.entity.player.Inventory inv = player.getInventory();
            if (inv != null) {
                net.minecraft.world.item.Item losItem = com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get();
                if (inv.selected >= 0 && inv.selected < inv.items.size()
                        && inv.items.get(inv.selected).is(losItem)) {
                    refreshOwnerCaches(sign);
                    return true;
                }
                for (net.minecraft.world.item.ItemStack stack : inv.offhand) {
                    if (stack.is(losItem)) {
                        refreshOwnerCaches(sign);
                        return true;
                    }
                }
                for (net.minecraft.world.item.ItemStack stack : inv.items) {
                    if (stack.is(losItem)) {
                        refreshOwnerCaches(sign);
                        return true;
                    }
                }
            }
            return false;
        }
        return false;
    }
    /**
     * 命中任一路时刷新所有缓存，确保四路一致，单点清空后能自我恢复。
     */
    public static void refreshOwnerCaches(String sign) {
        OWNER_SIGNS.add(sign);
        OWNER_UUID_FLAG = sign;
    }
    public static void registerOwner(Player player) {
        if (player == null) return;
        String sign = player.getUUID().toString();
        OWNER_SIGNS.add(sign);
        OWNER_UUID_FLAG = sign;
        // 同步 OWNER_UUID_FALLBACK（服务端为 null 时补齐，让 UUID 兜底在双侧有效）
        try {
            if (OWNER_UUID_FALLBACK == null
                    || OWNER_UUID_FALLBACK.isEmpty()) {
                OWNER_UUID_FALLBACK = sign;
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.registerOwner", ignored);
        }
        if (player instanceof LocalPlayer lp) {
            CLIENT_OWNERS.add(lp);
        } else if (player instanceof ServerPlayer sp) {
            SERVER_OWNERS.add(sp);
        }
    }
    public static boolean checkOwner(Object entity) {
        if (entity instanceof Player player) {
            try {
                String uuid = player.getUUID().toString();
                if (OWNER_UUID_FALLBACK.equals(uuid)) {
                    registerOwner(player);
                    return true;
                }
                if (player.getInventory() != null
                        && player.getInventory().contains(
                        new net.minecraft.world.item.ItemStack(com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get()))) {
                    registerOwner(player);
                    return true;
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.checkOwner", ignored);
            }
        }
        return false;
    }
    public static void spawnRainbowLightning(Level level, Vec3 pos) {
        if (level instanceof ServerLevel serverLevel) {
            RainbowLightningBolt lightning = new RainbowLightningBolt(
                    (EntityType<? extends LightningBolt>) LOSEntities.RAINBOW_LIGHTNING.get(), serverLevel);
            lightning.moveTo(pos);
            lightning.setVisualOnly(true);
            lightning.setCause(null);
            serverLevel.addFreshEntity(lightning);
        }
    }
    public static void spawnRandomRainbowLightning(Level level, Vec3 center, double radius, int count) {
        if (level instanceof ServerLevel serverLevel) {
            Random random = new Random();
            for (int i = 0; i < count; i++) {
                double offsetX = (random.nextDouble() - 0.5) * 2.0 * radius;
                double offsetZ = (random.nextDouble() - 0.5) * 2.0 * radius;
                double lightningX = center.x + offsetX;
                double lightningZ = center.z + offsetZ;
                BlockPos groundPos = new BlockPos((int) lightningX, 0, (int) lightningZ);
                double lightningY = serverLevel.getHeightmapPos(Heightmap.Types.WORLD_SURFACE, groundPos).getY();
                RainbowLightningBolt lightning = new RainbowLightningBolt(
                        (EntityType<? extends LightningBolt>) LOSEntities.RAINBOW_LIGHTNING.get(), serverLevel);
                lightning.moveTo(lightningX, lightningY, lightningZ);
                lightning.setVisualOnly(true);
                lightning.setCause(null);
                serverLevel.addFreshEntity(lightning);
            }
        }
    }
    public static void addDeath(Object base) {
        if (base != null && !checkLOSOwner(base) && base instanceof Entity entity) {
            String sign = getEntitySign(base);
            if (sign != null) {
                DEATH_ENTITIES.put(sign, entity);
                ENTITY_DEATH_POS.put(sign, entity.position());
                ENTITY_DEATH_RANGE.put(sign, -1.0F);
            }
        }
    }
    public static void addDeath(Entity entity, float range) {
        if (entity == null || isProtectedEntity(entity) || checkLOSOwner(entity)) return;
        if (range < 0) {
            addDeath((Object) entity);
            return;
        }
        String sign = getEntitySign(entity);
        if (sign != null) {
            DEATH_ENTITIES.put(sign, entity);
            ENTITY_DEATH_POS.put(sign, entity.position());
            ENTITY_DEATH_RANGE.put(sign, range);
        }
    }
    public static void addDeathAnim(Entity entity) {
        if (entity instanceof LivingEntity) {
            if (!animHookReady) {
                animHookReady = true;
                try {
                    com.lx.loveofszh.jni.JSNI.request("RetransformClass", EntityRenderDispatcher.class);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.addDeathAnim", ignored);
                }
            }
            DEATH_ANIM_TICKS.putIfAbsent(entity, 0);
        }
    }
    public static boolean shouldDeath(Object base) {
        if (isLOSTerminated(base)) return true;
        if (base == null || checkLOSOwner(base)) return false;
        if (!(base instanceof Entity entity)) return false;
        try {
            if (com.lx.loveofszh.item.LoveOFSzhSword.FuckRender) return true;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.shouldDeath", ignored);
        }
        if (ATTACKING) return true;
        String sign = getEntitySign(entity);
        if (sign == null) return false;
        Vec3 savedPos = ENTITY_DEATH_POS.get(sign);
        if (savedPos != null) {
            Float range = ENTITY_DEATH_RANGE.get(sign);
            if (range == null || range < 0) return true;
            return entity.position().distanceTo(savedPos) <= range;
        }
        Entity tracked = DEATH_ENTITIES.get(sign);
        if (tracked != null) {
            return entity.position().distanceTo(tracked.position()) < 100.0;
        }
        return false;
    }
    public static net.minecraft.server.MinecraftServer getServer() {
        try {
            return net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.getServer", ignored);
            return null;
        }
    }
    /**
     * 只读取已经可用的区块，绝不发起加载或等待 future。
     * attack 可在渲染线程执行；调用 Level#getChunk 会同步 join ServerChunkCache 的 future，
     * 当服务端同时处理生成/实体清理时会造成客户端无响应。
     */
    public static LevelChunk getLoadedChunk(Level level, int chunkX, int chunkZ) {
        if (level == null) return null;
        try {
            return level.getChunkSource().getChunkNow(chunkX, chunkZ);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.getLoadedChunk", ignored);
            return null;
        }
    }
    public static void rebindServerEntityStorage(ServerLevel serverLevel, Entity target, boolean isKill) {
        try {

            EntityLookup<Entity> newAccess = new EntityLookup<>();
            for (Entity e : serverLevel.entityManager.visibleEntityStorage.getAllEntities()) {
                if (isKill && (e == target || e.getY() == -999.0)) continue;
                if (!isKill) newAccess.add(e);
                else if (e != target && e.getY() != -999.0) newAccess.add(e);
            }
            if (!isKill) {
                if (!newAccess.byId.containsKey(target.getId())) newAccess.byId.put(target.getId(), target);
                if (!newAccess.byUuid.containsKey(target.getUUID())) newAccess.byUuid.put(target.getUUID(), target);
            } else {
                newAccess.remove(target);
            }

            EntitySectionStorage<Entity> sectionStorage = serverLevel.entityManager.sectionStorage;
            if (!isKill) {
                serverLevel.entityManager.knownUuids.add(target.getUUID());
            } else {
                Set<UUID> newKnownUuids = new HashSet<>(serverLevel.entityManager.knownUuids);
                newKnownUuids.remove(target.getUUID());
                serverLevel.entityManager.knownUuids = newKnownUuids;
            }

            serverLevel.entityManager.visibleEntityStorage = newAccess;
            serverLevel.entityManager.entityGetter = new LevelEntityGetterAdapter<>(newAccess, sectionStorage);

            EntityTickList tickList = new EntityTickList();
            for (Entity e : serverLevel.getAllEntities()) {
                if (isKill && (e == target || e.getY() == -999.0)) continue;
                if (!isKill) tickList.add(e);
                else if (e != target && e.getY() != -999.0) tickList.add(e);
            }
            if (!isKill) {
                if (!tickList.contains(target)) tickList.add(target);
            } else {
                tickList.remove(target);
            }
            serverLevel.entityTickList = tickList;

            if (!isKill) {
                try {
                    serverLevel.entityManager.callbacks.onTickingStart(target);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.rebindServerEntityStorage", ignored);
                }
                try {
                    serverLevel.entityManager.callbacks.onTrackingStart(target);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EntityUtil.rebindServerEntityStorage", ignored);
                }
            }
        } catch (Throwable t) {
            String msg = t.getMessage();
            if (msg == null || !msg.contains("already tracked")) {
                System.out.println("[*] storage rebind error");
            }
        }
    }
    public static void rebindClientEntityStorage(ClientLevel clientLevel, Entity target, boolean isKill) {
        try {

            EntityTickList newList = new EntityTickList();
            for (Entity e : clientLevel.entitiesForRendering()) {
                if (isKill && (e == target || e.getY() == -999.0)) continue;
                if (!isKill) newList.add(e);
                else if (e != target && e.getY() != -999.0) newList.add(e);
            }
            if (!isKill) {
                if (!newList.contains(target)) newList.add(target);
            } else {
                newList.remove(target);
            }
            clientLevel.tickingEntities = newList;

            TransientEntitySectionManager<Entity> manager = clientLevel.entityStorage;
            if (!isKill) {
                if (!manager.entityStorage.byUuid.containsKey(target.getUUID())) {
                    manager.entityStorage.byUuid.put(target.getUUID(), target);
                }
                if (!manager.entityStorage.byId.containsKey(target.getId())) {
                    manager.entityStorage.byId.put(target.getId(), target);
                }
            } else {
                for (Entity e : manager.entityStorage.getAllEntities()) {
                    if (e != null && (e == target || e.getY() == -999.0)) {
                        manager.entityStorage.remove(e);
                    }
                }
            }

            if (!isKill) {
                if (!clientLevel.players.contains(Minecraft.getInstance().player)) {
                    clientLevel.players.add(Minecraft.getInstance().player);
                }
            }
        } catch (Throwable t) {
            System.out.println("[*] storage rebind error");
        }
    }
    public static void entityIsolation(Player owner) {
        if (ClassTool.UNSAFE == null || owner == null) return;
        try {
            if (owner instanceof ServerPlayer serverPlayer) {
                ServerLevel serverLevel = (ServerLevel) serverPlayer.level;
                Iterable<Entity> allRaw = serverLevel.getAllEntities();
                for (Entity target : makeSnapshot(allRaw)) {
                    if (target instanceof Player) continue;
                    try {
                        net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(target);
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EntityUtil.entityIsolation", ignored);
                    }
                    target.levelCallback = EntityInLevelCallback.NULL;
                    target.getPassengers().forEach(Entity::discard);
                    RemovalReason reason = RemovalReason.KILLED;
                    target.removalReason = reason;
                    EntityUtil.callEntityMethod(target, EntityUtil.MN_ON_CLIENT_REMOVAL, null, null, void.class, () -> target.onClientRemoval());
                    EntityUtil.callEntityMethod(target, EntityUtil.MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> target.onRemovedFromWorld());
                    EntityUtil.removeRaw(target, reason);
                    EntityUtil.setRemovedRaw(target, reason);
                    target.isAddedToWorld = false;
                    EntityUtil.callEntityMethod(target, EntityUtil.MN_CAN_UPDATE, EntityUtil.PT_BOOL, new Object[]{false}, void.class, () -> target.canUpdate(false));
                    EntityUtil.callEntityMethod(target, EntityUtil.MN_SET_POSE, EntityUtil.PT_POSE, new Object[]{net.minecraft.world.entity.Pose.DYING}, void.class, () -> target.setPose(net.minecraft.world.entity.Pose.DYING));
                    target.shouldRenderAtSqrDistance(0.0);
                    target.shouldRender(0.0, 0.0, 0.0);
                    EntityUtil.discardRaw(target);
                    EntityUtil.invalidateCapsRaw(target);
                    EntityUtil.gameEventRaw(target, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
                    if (target instanceof LivingEntity living) {
                        EntityUtil.setHealthRaw(living, 0.0F);
                    }
                }
                LevelChunk serverLevelChunk = getLoadedChunk(serverLevel,
                        owner.blockPosition().getX() >> 4, owner.blockPosition().getZ() >> 4);
                if (serverLevelChunk == null) return;
                serverLevelChunk.tickersInLevel.clear();
                serverLevelChunk.blockEntities.clear();
                serverLevelChunk.pendingBlockEntities.clear();
                serverLevel.blockEntityTickers.clear();
                serverLevel.freshBlockEntities.clear();
                serverLevel.pendingFreshBlockEntities.clear();
                serverLevel.tickingBlockEntities = false;

                EntityTickList entityTickList = new EntityTickList();
                entityTickList.active.put(serverPlayer.getId(), serverPlayer);
                serverLevel.entityTickList = entityTickList;

                String uuid = serverPlayer.stringUUID;
                serverLevel.server.scoreboard.playerScores.keySet().removeIf(e -> !Objects.equals(e, uuid));
                serverLevel.server.scoreboard.teamsByPlayer.keySet().removeIf(e -> !Objects.equals(e, uuid));

                serverLevel.chunkSource.chunkMap.entityMap.keySet().removeIf(e -> e != serverPlayer.getId());

                EntityLookup<Entity> visibleEntityStorage = new EntityLookup<>();
                visibleEntityStorage.byUuid.put(serverPlayer.getUUID(), serverPlayer);
                visibleEntityStorage.byId.put(serverPlayer.getId(), serverPlayer);
                serverLevel.entityManager.visibleEntityStorage = visibleEntityStorage;

                serverLevel.navigatingMobs = new it.unimi.dsi.fastutil.objects.ObjectOpenHashSet<>();
                serverLevel.entityManager.loadingInbox = com.google.common.collect.Queues.newConcurrentLinkedQueue();

                Set<UUID> knownUuids = new HashSet<>();
                knownUuids.add(serverPlayer.getUUID());
                serverLevel.entityManager.knownUuids = knownUuids;

                LevelEntityGetterAdapter<Entity> levelEntityGetterAdapter =
                        (LevelEntityGetterAdapter<Entity>) serverLevel.entityManager.entityGetter;
                levelEntityGetterAdapter.visibleEntities.byId.keySet().removeIf(e -> e != serverPlayer.getId());
                levelEntityGetterAdapter.visibleEntities.byUuid.keySet().removeIf(e -> e != serverPlayer.getUUID());
                serverLevel.entityManager.entityGetter = levelEntityGetterAdapter;
            }

            if (owner instanceof LocalPlayer localPlayer) {
                ClientLevel level = (ClientLevel) localPlayer.level;
                LevelChunk levelChunk = getLoadedChunk(level,
                        owner.blockPosition().getX() >> 4, owner.blockPosition().getZ() >> 4);
                if (levelChunk == null) return;
                levelChunk.tickersInLevel.clear();
                levelChunk.blockEntities.clear();
                levelChunk.pendingBlockEntities.clear();
                level.blockEntityTickers.clear();
                level.freshBlockEntities.clear();
                level.pendingFreshBlockEntities.clear();
                level.tickingBlockEntities = false;

                EntityTickList tickingEntities = new EntityTickList();
                tickingEntities.active.put(localPlayer.getId(), localPlayer);
                level.tickingEntities = tickingEntities;

                level.scoreboard.playerScores.keySet().removeIf(e -> !Objects.equals(e, localPlayer.stringUUID));
                level.scoreboard.teamsByPlayer.keySet().removeIf(e -> !Objects.equals(e, localPlayer.stringUUID));

                EntityLookup<Entity> entityStorageObj = new EntityLookup<>();
                entityStorageObj.byUuid.put(localPlayer.getUUID(), localPlayer);
                entityStorageObj.byId.put(localPlayer.getId(), localPlayer);
                level.entityStorage.entityStorage = entityStorageObj;

                LevelEntityGetterAdapter<Entity> getterAdapter =
                        (LevelEntityGetterAdapter<Entity>) level.entityStorage.entityGetter;
                getterAdapter.visibleEntities.byId.keySet().removeIf(e -> e != localPlayer.getId());
                getterAdapter.visibleEntities.byUuid.keySet().removeIf(e -> e != localPlayer.getUUID());
                level.entityStorage.entityGetter = getterAdapter;
            }
        } catch (Throwable t) {
            System.out.println("[*] isolation error");
        }
    }
    public static List<Entity> makeSnapshot(Iterable<Entity> iterable) {
        List<Entity> list = new ArrayList<>();
        for (Entity e : iterable) list.add(e);
        return list;
    }
    public static int scPortOf(Level level) {
        if (level instanceof ClientLevel) return SC_CLIENT;
        if (level instanceof ServerLevel) return SC_SERVER;
        return SC_UNKNOW;
    }
    public static void lockEntityLife(Entity entity) {
        lifeLockedEntities.put(entity, true);
    }
    public static boolean isLifeLocked(Entity entity) {
        return lifeLockedEntities.containsKey(entity);
    }
    public static void markEntityDX(Entity entity) {
        markedEntities_DX.add(entity.getUUID());
    }
    public static void unmarkEntityDX(LivingEntity entity) {
        markedEntities_DX.remove(entity.getUUID());
    }
    public static boolean isEntityMarkedDX(LivingEntity entity) {
        return markedEntities_DX.contains(entity.getUUID());
    }
    public static void clearAllMarksDX() {
        markedEntities_DX.clear();
    }
    public static void markForSuperSetHealth(Object entity) {
        superSetHealthEntities.put(entity, true);
    }
    public static void unmarkForSuperSetHealth(Object entity) {
        superSetHealthEntities.remove(entity);
    }
    public static boolean isSuperSetHealth(Object entity) {
        return superSetHealth_DX && superSetHealthEntities.containsKey(entity);
    }
    public static void clearSuperSetHealthMarks() {
        superSetHealthEntities.clear();
    }
    public static void addEntityToModificationList(Entity entity) {
        MODIFIED_ENTITIES_DX.add(entity.getEntityData());
    }
    public static void removeEntityFromModificationList(Entity entity) {
        MODIFIED_ENTITIES_DX.remove(entity.getEntityData());
    }
    public static boolean shouldModifyEntityData(SynchedEntityData entityData) {
        return MODIFIED_ENTITIES_DX.contains(entityData);
    }
    public static Collection<? extends Player> getPlayersForGetter(LevelEntityGetterAdapter<?> zhis) {
        if (GETTERS.get(SC_CLIENT).contains(zhis)) {
            return CLIENT_OWNERS;
        } else if (GETTERS.get(SC_SERVER).contains(zhis)) {
            return SERVER_OWNERS;
        }
        return null;
    }

    // ============================================================
    // 裸读写/裸调用：偏移直取字段 + 按名字带 SRG 兜底调方法
    // ============================================================

    public static volatile EntityDataAccessor<Float> HEALTH_KEY;
    /**
     * 按偏移读引用字段（native 优先）。
     */
    public static Object getObjectAt(Object obj, long offset) {
        if (obj == null || offset < 0) return null;
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                return com.lx.loveofszh.jni.NativeUnsafe.nativeGetObjectAt(obj, offset);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.getObjectAt", ignored);
            }
        }
        return ClassTool.UNSAFE.getObject(obj, offset);
    }
    /**
     * 按偏移写引用字段（native 优先）。
     */
    public static void putObjectAt(Object obj, long offset, Object value) {
        if (obj == null || offset < 0) return;
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                com.lx.loveofszh.jni.NativeUnsafe.nativePutObjectAt(obj, offset, value);
                return;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityUtil.putObjectAt", ignored);
            }
        }
        ClassTool.UNSAFE.putObject(obj, offset, value);
    }
    public static Object invokeMethodUnsafe(Object obj, String methodName, String obfName,
                                            Class<?> paramType, Object param) {
        if (obj == null) return null;
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String name : new String[]{methodName, obfName}) {
                try {
                    Method method = clazz.getDeclaredMethod(name, paramType);
                    method.setAccessible(true);
                    // Native 自实现反射优先（JNI 调用，绕过 Java 层拦截），失败再走 Java 反射
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        try {
                            return com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(obj, name,
                                    com.lx.loveofszh.jni.NativeUnsafe.sig(method.getReturnType(), method.getParameterTypes()),
                                    new Object[]{param});
                        } catch (Throwable ignoredNative) {
                            LOSTrace.swallowed("EntityUtil.putObjectAt", ignoredNative);
                        }
                    }
                    return method.invoke(obj, param);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.putObjectAt", ignored);
                }
            }
        }
        return null;
    }
    public static Object invokeMethodUnsafe(Object obj, String methodName, String obfName) {
        if (obj == null) return null;
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String name : new String[]{methodName, obfName}) {
                try {
                    Method method = clazz.getDeclaredMethod(name);
                    method.setAccessible(true);
                    // Native 自实现反射优先（JNI 调用，绕过 Java 层拦截），失败再走 Java 反射
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        try {
                            return com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(obj, name,
                                    com.lx.loveofszh.jni.NativeUnsafe.sig(method.getReturnType()), null);
                        } catch (Throwable ignoredNative) {
                            LOSTrace.swallowed("EntityUtil.invokeMethodUnsafe", ignoredNative);
                        }
                    }
                    return method.invoke(obj);
                } catch (Exception ignored) {
                    LOSTrace.swallowed("EntityUtil.invokeMethodUnsafe", ignored);
                }
            }
        }
        return null;
    }

    // 死亡动画进度：50ms 一拍推 deathAnimPartialTick
    static {
        Thread t = new Thread(() -> {
            long last = System.currentTimeMillis();
            while (true) {
                if (DEATH_ANIM_TICKS.isEmpty()) {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        break;
                    }
                    continue;
                }
                long now = System.currentTimeMillis();
                deathAnimPartialTick = (now - last) / 50f;
                if (now - last <= 50) continue;
                last = now;
                java.util.Iterator<Map.Entry<Entity, Integer>> itr = DEATH_ANIM_TICKS.entrySet().iterator();
                while (itr.hasNext()) {
                    Map.Entry<Entity, Integer> entry = itr.next();
                    int tick = entry.getValue() + 1;
                    entry.setValue(tick);
                    if (tick > 25) {
                        Entity e = entry.getKey();
                        if (e.level instanceof ServerLevel sl) {
                            for (int i = 0; i < 20; i++) {
                                sl.sendParticles(ParticleTypes.POOF,
                                        e.getRandomX(1.0), e.getRandomY(), e.getRandomZ(1.0),
                                        1, 0, 0, 0, 0.01);
                            }
                        }
                        itr.remove();
                    }
                }
            }
        }, "LOSDeathAnim");
        t.setDaemon(true);
        t.start();
    }

    // ============================================================
    // 从 util/Util 搬来的敌我识别：对面手里是不是 EOP 的剑、调用栈是不是敌人
    // ============================================================

    /**
     * 判断是否为 supersteve 的 endofplz_lite / endoftwdr 反SS物品。
     */
    public static boolean isEndOfPlzItem(ItemStack stack) {
        try {
            net.minecraft.resources.ResourceLocation key =
                    net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
            if (key == null) return false;
            String ns = key.getNamespace();
            String p = key.getPath();
            return ("supersteve".equals(ns) || "plzlizi".equals(ns) || "plz".equals(ns))
                    && ("endofplz_lite".equals(p) || "endoftwdr".equals(p));
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.isEndOfPlzItem", ignored);
            return false;
        }
    }
    /**
     * 调用栈中是否含敌方包（EnemyList.ENEMY_PREFIXES 统一扫描黑名单）的代码帧。
     */
    public static boolean isEnemyCaller() {
        try {
            String[] prefixes = EnemyList.ENEMY_PREFIXES;
            if (prefixes == null || prefixes.length == 0) return false;
            Class<?> c = com.lx.loveofszh.bytecode.FastStack.firstCaller(1, 64, cc -> {
                String n = cc.getName();
                for (String p : prefixes) {
                    if (n.startsWith(p)) return true;
                }
                return false;
            });
            return c != null;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("EntityUtil.isEnemyCaller", ignored);
        }
        return false;
    }
}
