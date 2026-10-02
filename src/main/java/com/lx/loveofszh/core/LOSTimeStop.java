package com.lx.loveofszh.core;

import com.lx.loveofszh.service.LOSTrace;

import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.util.EntityUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 时间冻结：把 level 的 dayTime/gameTime/timeOfDay 钉在玩家按下右键的那一刻。
 *
 * <p>三条路各拦一处 —— {@code Level#getDayTime} 管渲染交替、{@code Level#getGameTime}
 * 管钟表/信标、{@link #freezeLevelData()} 直接改 ServerLevelData 的字段；
 * {@link #syncInterpolationFields} 补的是实体渲染插值（ xo/xo 那组旧值），
 * 时间停了但人还在按旧值插值的话，画面就是抖的。
 *
 * <p>开关与快照值（TimeStopEnabled / TimeStop*Time）仍然住在剑上，这里只读不写。
 */
public final class LOSTimeStop {

    private LOSTimeStop() {
    }

    public static boolean shouldFreeze(net.minecraft.world.entity.Entity entity) {
        return LoveOFSzhSword.TimeStopEnabled && entity != null && !EntityUtil.checkLOSOwner(entity);
    }
    public static volatile java.lang.reflect.Field cachedDayTimeField = null;
    public static void cacheDayTimeField(net.minecraft.world.level.Level level) {
        if (cachedDayTimeField != null && cachedDayTimeField.getDeclaringClass() == level.getClass()) return;
        try {
            long gameTime = LoveOFSzhSword.TimeStopGameTime;
            long dayTime = LoveOFSzhSword.TimeStopDayTime;
            Class<?> cls = level.getClass();
            java.util.List<java.lang.reflect.Field> dayTimeCandidates = new java.util.ArrayList<>();
            java.util.List<java.lang.reflect.Field> gameTimeCandidates = new java.util.ArrayList<>();
            while (cls != null && cls != Object.class) {
                // 字段枚举/签名/读值 native 优先（getLongField），反射兜底
                for (String fieldName : EntityUtil.enumFieldNames(cls)) {
                    try {
                        if (!"J".equals(EntityUtil.fieldSig(cls, fieldName))) continue;
                        long val;
                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                            try {
                                val = com.lx.loveofszh.jni.NativeUnsafe.getLongField(level, fieldName);
                            } catch (Throwable ignoredNative) {
                                continue;
                            }
                        } else {
                            Field f = cls.getDeclaredField(fieldName);
                            f.setAccessible(true);
                            if (Modifier.isStatic(f.getModifiers())) continue;
                            val = f.getLong(level);
                        }
                        Field f = cls.getDeclaredField(fieldName);
                        if (val == dayTime) dayTimeCandidates.add(f);
                        if (val == gameTime) gameTimeCandidates.add(f);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LOSTimeStop.cacheDayTimeField", ignored);
                    }
                }
                cls = cls.getSuperclass();
            }
            dayTimeCandidates.removeAll(gameTimeCandidates);
            if (!dayTimeCandidates.isEmpty()) {
                cachedDayTimeField = dayTimeCandidates.get(0);
                System.out.println("[LOS] cacheDayTimeField FOUND: " + cachedDayTimeField.getDeclaringClass().getName() + "." + cachedDayTimeField.getName() + " (dayTimeCandidates=" + dayTimeCandidates.size() + " gameTimeCandidates=" + gameTimeCandidates.size() + ")");
            } else {
                for (java.lang.reflect.Field f : gameTimeCandidates) {
                    String name = f.getName();
                    if (name.contains("dayTime") || name.contains("DayTime") || name.contains("m_46468")) {
                        cachedDayTimeField = f;
                        System.out.println("[LOS] cacheDayTimeField FOUND by name fallback: " + f.getDeclaringClass().getName() + "." + name);
                        return;
                    }
                }
                System.out.println("[LOS] cacheDayTimeField NOT FOUND: dayTime=" + dayTime + " gameTime=" + gameTime + " levelClass=" + level.getClass().getName() + " dayCands=" + dayTimeCandidates.size() + " gameCands=" + gameTimeCandidates.size());
            }
        } catch (Exception e) {
            System.out.println("[LOS] cacheDayTimeField ERROR: " + e);
        }
    }
    public static void freezeLevelDayTime() {
        if (!LoveOFSzhSword.TimeStopEnabled) return;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.level == null) return;
            if (cachedDayTimeField == null || cachedDayTimeField.getDeclaringClass() != mc.level.getClass()) {
                cacheDayTimeField(mc.level);
            }
            if (cachedDayTimeField != null) {
                cachedDayTimeField.setLong(mc.level, LoveOFSzhSword.TimeStopDayTime);
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("LOSTimeStop.freezeLevelDayTime", ignored);
        }
    }
    public static volatile java.lang.reflect.Field cachedLevelDataDayTimeField = null;
    public static volatile java.lang.reflect.Field cachedLevelDataGameTimeField = null;
    public static volatile Class<?> cachedLevelDataClass = null;
    public static boolean freezeLevelDataDiag = false;
    /**
     * 每帧反射写回 levelData.dayTime/gameTime，从源头冻结时间。
     * 不依赖 getDayTime Mixin / LxMixinPlus，避免 refmap 缺失或动态注入失败时日月抖动。
     * 服务器持续发 ClientboundSetTimePacket 更新 levelData，此方法在 renderSky 每帧覆盖写回。
     */
    public static void freezeLevelData() {
        if (!LoveOFSzhSword.TimeStopEnabled) return;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.level == null) return;
            net.minecraft.world.level.storage.LevelData levelData = mc.level.getLevelData();
            if (levelData == null) return;
            Class<?> ldc = levelData.getClass();
            if (cachedLevelDataClass != ldc || cachedLevelDataDayTimeField == null) {
                cachedLevelDataClass = ldc;
                cachedLevelDataDayTimeField = null;
                cachedLevelDataGameTimeField = null;
                long dayTime = LoveOFSzhSword.TimeStopDayTime;
                long gameTime = LoveOFSzhSword.TimeStopGameTime;
                java.util.List<java.lang.reflect.Field> dayCands = new java.util.ArrayList<>();
                java.util.List<java.lang.reflect.Field> gameCands = new java.util.ArrayList<>();
                Class<?> cls = ldc;
                while (cls != null && cls != Object.class) {
                    for (java.lang.reflect.Field f : cls.getDeclaredFields()) {
                        if (f.getType() != long.class || Modifier.isStatic(f.getModifiers())) continue;
                        try {
                            f.setAccessible(true);
                            long val = f.getLong(levelData);
                            if (val == dayTime) dayCands.add(f);
                            if (val == gameTime) gameCands.add(f);
                        } catch (Exception ignored) {
                            LOSTrace.swallowed("LOSTimeStop.freezeLevelData", ignored);
                        }
                    }
                    cls = cls.getSuperclass();
                }
                dayCands.removeAll(gameCands);
                if (!dayCands.isEmpty()) {
                    cachedLevelDataDayTimeField = dayCands.get(0);
                } else {
                    for (java.lang.reflect.Field f : gameCands) {
                        String n = f.getName();
                        if (n.contains("dayTime") || n.contains("DayTime") || n.contains("m_46468")) {
                            cachedLevelDataDayTimeField = f;
                            break;
                        }
                    }
                }
                for (java.lang.reflect.Field f : gameCands) {
                    String n = f.getName();
                    if (n.contains("gameTime") || n.contains("GameTime") || n.contains("m_46467")) {
                        cachedLevelDataGameTimeField = f;
                        break;
                    }
                }
                if (cachedLevelDataGameTimeField == null) {
                    for (java.lang.reflect.Field f : gameCands) {
                        if (f != cachedLevelDataDayTimeField) {
                            cachedLevelDataGameTimeField = f;
                            break;
                        }
                    }
                }
                if (!freezeLevelDataDiag) {
                    freezeLevelDataDiag = true;
                    System.out.println("[LOS] freezeLevelData cache: dayField="
                            + (cachedLevelDataDayTimeField != null ? cachedLevelDataDayTimeField.getDeclaringClass().getName() + "." + cachedLevelDataDayTimeField.getName() : "null")
                            + " gameField="
                            + (cachedLevelDataGameTimeField != null ? cachedLevelDataGameTimeField.getDeclaringClass().getName() + "." + cachedLevelDataGameTimeField.getName() : "null")
                            + " levelDataClass=" + ldc.getName()
                            + " dayTime=" + dayTime + " gameTime=" + gameTime
                            + " dayCands=" + dayCands.size() + " gameCands=" + gameCands.size());
                }
            }
            if (cachedLevelDataDayTimeField != null) {
                cachedLevelDataDayTimeField.setLong(levelData, LoveOFSzhSword.TimeStopDayTime);
            }
            if (cachedLevelDataGameTimeField != null) {
                cachedLevelDataGameTimeField.setLong(levelData, LoveOFSzhSword.TimeStopGameTime);
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("LOSTimeStop.freezeLevelData", ignored);
        }
    }
    public static void syncInterpolationFields(net.minecraft.world.entity.Entity entity) {
        entity.xOld = entity.getX();
        entity.yOld = entity.getY();
        entity.zOld = entity.getZ();
        entity.yRotO = entity.getYRot();
        entity.xRotO = entity.getXRot();
        if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
            living.yBodyRotO = living.yBodyRot;
            living.yHeadRotO = living.yHeadRot;
            living.oAttackAnim = living.attackAnim;

            try {
                // walkAnimation 内部字段 native 优先写 float，反射兜底
                Object walkAnimation = living.walkAnimation;
                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(walkAnimation, "position", 0.0F);
                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(walkAnimation, "speed", 0.0F);
                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(walkAnimation, "speedOld", 0.0F);
                } else {
                    Class<?> cls = living.walkAnimation.getClass();
                    Field posField = cls.getDeclaredField("position");
                    posField.setAccessible(true);
                    posField.setFloat(living.walkAnimation, 0.0F);
                    Field speedField = cls.getDeclaredField("speed");
                    speedField.setAccessible(true);
                    speedField.setFloat(living.walkAnimation, 0.0F);
                    Field speedOldField = cls.getDeclaredField("speedOld");
                    speedOldField.setAccessible(true);
                    speedOldField.setFloat(living.walkAnimation, 0.0F);
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("LOSTimeStop.syncInterpolationFields", ignored);
            }

            try {
                // 读值 native 优先（getFloatField），写入走 setFieldUnsafe
                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                    float runVal = com.lx.loveofszh.jni.NativeUnsafe.getFloatField(living, "run");
                    EntityUtil.setFieldUnsafe(living, "oRun", runVal);
                    float animStepVal = com.lx.loveofszh.jni.NativeUnsafe.getFloatField(living, "animStep");
                    EntityUtil.setFieldUnsafe(living, "animStepO", animStepVal);
                    float swimVal = com.lx.loveofszh.jni.NativeUnsafe.getFloatField(living, "swimAmount");
                    EntityUtil.setFieldUnsafe(living, "swimAmountO", swimVal);
                } else {
                    Class<?> lc = net.minecraft.world.entity.LivingEntity.class;

                    Field runField = lc.getDeclaredField("run");
                    runField.setAccessible(true);
                    EntityUtil.setFieldUnsafe(living, "oRun", runField.getFloat(living));

                    Field animStepField = lc.getDeclaredField("animStep");
                    animStepField.setAccessible(true);
                    EntityUtil.setFieldUnsafe(living, "animStepO", animStepField.getFloat(living));

                    Field swimField = lc.getDeclaredField("swimAmount");
                    swimField.setAccessible(true);
                    Field swimOField = lc.getDeclaredField("swimAmountO");
                    swimOField.setAccessible(true);
                    swimOField.setFloat(living, swimField.getFloat(living));
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("LOSTimeStop.syncInterpolationFields", ignored);
            }
        }
    }
}
