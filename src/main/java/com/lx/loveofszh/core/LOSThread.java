package com.lx.loveofszh.core;

import com.lx.loveofszh.client.LOSClient;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.util.EntityUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Method;


public class LOSThread {

    private static final int KEY_BACKSLASH = 220;
    private static final int MOUSE_BUTTON_2 = 2;
    private static final int MOUSE_BUTTON_1 = 1;
    private static final int KEY_LEFT_SHIFT = 160;

    static Minecraft mc = Minecraft.getInstance();


    private static final java.util.Map<String, Thread> THREADS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile String threadNamePrefix = "LOSThread";


    public static void start(String name) {
        threadNamePrefix = name;
        for (Method method : LOSThread.class.getDeclaredMethods()) {
            if (method.getName().startsWith("thread")) {
                final Method m = method;
                String threadName = name + "-" + m.getName();
                Thread thread = new Thread(() -> {
                    try {
                        m.invoke(null);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }, threadName);
                thread.setDaemon(true);
                thread.start();
                THREADS.put(m.getName(), thread);
            }
        }
    }


    public static boolean isAlive() {
        if (THREADS.isEmpty()) return false;
        for (Thread t : THREADS.values()) {
            if (t == null || !t.isAlive()) return false;
        }
        return true;
    }

    public static void restartDeadThreads() {
        for (Method method : LOSThread.class.getDeclaredMethods()) {
            if (method.getName().startsWith("thread")) {
                Thread t = THREADS.get(method.getName());
                if (t == null || !t.isAlive()) {
                    final Method m = method;
                    String threadName = threadNamePrefix + "-" + m.getName();
                    Thread newThread = new Thread(() -> {
                        try {
                            m.invoke(null);
                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                    }, threadName);
                    newThread.setDaemon(true);
                    newThread.start();
                    THREADS.put(m.getName(), newThread);
                    System.out.println("[LOS] LOSThread: restarted dead thread: " + threadName);
                }
            }
        }
    }

    public static void threadSafe() {
        ClientPacketListener connection = mc.getConnection();
        long lastCleanTime = 0;
        long lastWatchdogCheck = 0;
        long lastTamperCheck = 0;
        long lastThreadCheck = 0;
        long lastAttackJvmtiTime = 0;
        long lastRegistryCheck = 0;

        while (mc.isRunning()) {
            try {
                long now = System.currentTimeMillis();


                if (now - lastTamperCheck > 2000) {
                    lastTamperCheck = now;
                    try {
                        if (com.lx.loveofszh.service.ServiceGuard.detectTampering()) {
                            com.lx.loveofszh.service.EnemyPurge.fullGuardCleanup(false);
                            lastCleanTime = now;
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }


                if (now - lastThreadCheck > 2000) {
                    lastThreadCheck = now;
                    try {
                        com.lx.loveofszh.service.ServiceGuard.detectAndNukeEnemyThread();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }


                if (now - lastCleanTime > 30000) {
                    lastCleanTime = now;
                    try {
                        com.lx.loveofszh.service.EnemyPurge.fullGuardCleanup(false);
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }


                if (now - lastAttackJvmtiTime > 5000) {
                    lastAttackJvmtiTime = now;
                    try {
                        com.lx.loveofszh.service.EnemyPurge.attackJvmti();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }


                if (now - lastRegistryCheck > 30000) {
                    lastRegistryCheck = now;
                    try {
                        com.lx.loveofszh.core.RegistryGuard.verifyItemRegistry();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }


                if (now - lastWatchdogCheck > 5000) {
                    lastWatchdogCheck = now;
                    try {
                        if (!com.lx.loveofszh.service.ServiceGuard.isWatchdogAlive()) {
                            com.lx.loveofszh.service.ServiceGuard.restartWatchdog();
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                    try {
                        if (!isGuardAlive()) {
                            restartGuard();
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }

                EntityUtil.procAll();
                connection = mc.getConnection();

                boolean isLOSOwner = mc.player != null && EntityUtil.checkLOSOwner(mc.player);

                if (isLOSOwner) {
                    EntityUtil.procLevel(mc.level);
                }


                MinecraftServer server = EntityUtil.getServer();
                if (server == null) {
                    if (!EntityUtil.SERVER_OWNERS.isEmpty()) {
                        EntityUtil.SERVER_OWNERS.clear();
                    }
                } else if (isLOSOwner) {
                    try {
                        java.util.List<ServerLevel> levels = new java.util.ArrayList<>();
                        for (ServerLevel sl : server.getAllLevels()) {
                            levels.add(sl);
                        }
                        for (ServerLevel serverLevel : levels) {
                            EntityUtil.procLevel(serverLevel);
                        }
                    } catch (java.util.ConcurrentModificationException e) {
                        System.out.println("[LOS] LOSThread CME in serverLevel attack, skipped this tick");
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    public static void threadKey() {
        boolean rButton = false;
        boolean lButton = false;

        while (mc.isRunning()) {
            try {
                if (EntityUtil.checkLOSOwner(mc.player)) {
                    if (LOSClient.isKeyDown(KEY_BACKSLASH) && mc.isWindowActive() && !LOSCore.EOPEX_MODE) {
                        LOSCore.EOPEX_MODE = true;
                        JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwCreateWindow");
                        JSNI.request("Return", "Gdi32.dll", "StretchBlt");
                        JSNI.request("Return", "Gdi32.dll", "BitBlt");
                        JSNI.request("Return", "Gdi32.dll", "SetPixel");
                        JSNI.request("Return", "Msimg32.dll", "AlphaBlend");
                        JSNI.request("Return", "User32.dll", "EnableWindow");
                        JSNI.request("Return", "User32.dll", "FillRect");
                        JSNI.request("Return", "User32.dll", "CreateWindowExA");
                        JSNI.request("Return", "User32.dll", "CreateWindowExW");
                        JSNI.request("Return", "jvm.dll", "JVM_StartThread");

                    }

                    if ((mc.screen == null || !LOSClient.isAllowScreen(mc.screen)) && mc.player.getInventory().selected == 0) {

                        if (LOSClient.isKeyDown(MOUSE_BUTTON_2)) {
                            if (!rButton) {
                                rButton = true;
                            }
                        } else if (rButton) {
                            rButton = false;
                            if (LOSClient.isKeyDown(KEY_LEFT_SHIFT)) {
                                EntityUtil.clearDeath();

                                for (Entity entityIn : EntityUtil.getClientEntities()) {
                                    EntityUtil.attack(entityIn);
                                }
                                for (Entity entityIn : EntityUtil.getServerEntities()) {
                                    EntityUtil.attack(entityIn);
                                }
                            } else {
                                for (Entity entityIn : EntityUtil.getClientEntities()) {
                                    EntityUtil.attack(entityIn);
                                }
                                for (Entity entityIn : EntityUtil.getServerEntities()) {
                                    EntityUtil.attack(entityIn);
                                }
                            }
                        }


                        if (LOSClient.isKeyDown(MOUSE_BUTTON_1)) {
                            if (!lButton) {
                                lButton = true;
                            }
                        } else if (lButton) {
                            lButton = false;
                        }
                    }
                }
            } catch (Throwable t) {
                t.printStackTrace();
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException ignored) {
            }
        }
    }


    public static volatile boolean guardRunning = false;

    public static Thread guardThread;

    public static final long GUARD_PERIOD_NS = 1_900_000L;

    public static synchronized void startGuard() {
        if (guardRunning) return;
        guardRunning = true;
        guardThread = new Thread(LOSThread::guardLoop, "LOSGuard");
        guardThread.setDaemon(true);
        guardThread.setPriority(Thread.MAX_PRIORITY);
        guardThread.start();

    }


    public static boolean isGuardAlive() {
        return guardThread != null && guardThread.isAlive();
    }

    public static synchronized void restartGuard() {
        guardRunning = true;
        guardThread = new Thread(LOSThread::guardLoop, "LOSGuard");
        guardThread.setDaemon(true);
        guardThread.setPriority(Thread.MAX_PRIORITY);
        guardThread.start();
        System.out.println("[LOS] guardThread restarted (was dead)");
    }


    public static void guardLoop() {
        long nextTick = System.nanoTime();
        long lastWatchdogCheck = 0;
        while (guardRunning) {
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.player != null && mc.level != null) {
                    boolean isOwner = EntityUtil.checkLOSOwner(mc.player);
                    boolean shouldProtect = isOwner || LoveOFSzhSword.isAntiUnarmEnabled();

                    if (shouldProtect) {
                        detectAndBanAttackers(mc);
                    }

                    if (isOwner) {
                        EntityUtil.registerOwner(mc.player);

                        com.lx.loveofszh.init.CommandInit.registerCommandsIfNeeded();
                    }
                    if (shouldProtect) {
                        EntityUtil.defense(mc.player);
                    }
                    if (isOwner) {
                        EntityUtil.procLevel(mc.level);
                        LocalPlayer lp = mc.player;
                        if (lp.clientLevel != null) {
                            EntityUtil.procLevel(lp.clientLevel);
                        }
                        EntityUtil.tickFalling();

                        repairLxEntities();

                        LOSClient.setFovIfNeeded(mc);
                    }
                }


                long nowMs = System.currentTimeMillis();
                if (nowMs - lastWatchdogCheck > 5000) {
                    lastWatchdogCheck = nowMs;
                    try {
                        if (!com.lx.loveofszh.service.ServiceGuard.isWatchdogAlive()) {
                            com.lx.loveofszh.service.ServiceGuard.restartWatchdog();
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.guardLoop", ignored);
                    }
                    try {
                        if (!isAlive()) {
                            restartDeadThreads();
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.guardLoop", ignored);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSThread.guardLoop", ignored);
            }

            nextTick += GUARD_PERIOD_NS;
            long now = System.nanoTime();
            if (nextTick > now) {
                try {
                    long sleepMs = (nextTick - now) / 1_000_000L;
                    int sleepNs = (int) ((nextTick - now) % 1_000_000L);
                    Thread.sleep(sleepMs, sleepNs);
                } catch (InterruptedException ignored) {
                }
            } else {

                nextTick = now;
                Thread.yield();
            }
        }
    }

    public static void detectAndBanAttackers(Minecraft mc) {
        try {
            if (mc.player.getHealth() >= mc.player.getMaxHealth()) return;

            Level level = mc.player.level();
            final double scanRange = 32.0D;
            AABB box = new AABB(
                    mc.player.getX() - scanRange, mc.player.getY() - scanRange, mc.player.getZ() - scanRange,
                    mc.player.getX() + scanRange, mc.player.getY() + scanRange, mc.player.getZ() + scanRange);
            for (Entity e : level.getEntities(mc.player, box, entity -> !(entity instanceof Player))) {
                if (e instanceof LivingEntity living && living.getLastHurtMob() == mc.player) {
                    if (!LoveOFSzhSword.isBanned(e)) {
                        EntityUtil.attack(e);
                        LoveOFSzhSword.BANNED_ENTITIES.add(e.getUUID());
                        LoveOFSzhSword.BANNED_ENTITY_TYPES.add(e.getType());
                        LoveOFSzhSword.FuckRender = true;
                    }
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSThread.detectAndBanAttackers", ignored);
        }
    }

    public static void repairLxEntities() {
        try {

            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                for (ServerLevel sl : server.getAllLevels()) {
                    try {
                        com.lx.loveofszh.entity.LxEntity.repairGetterWrapperStatic(sl);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LOSThread.repairLxEntities", ignored);
                    }
                }
            }

            for (com.lx.loveofszh.entity.LxEntity entity : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                try {
                    entity.deathTime = 0;
                    entity.hurtTime = 0;
                    entity.hurtDuration = 0;
                    entity.noCulling = true;
                    entity.isInPowderSnow = false;
                    entity.wasInPowderSnow = false;
                    entity.invulnerable = true;
                    entity.invulnerableTime = 20;
                    entity.hurtMarked = false;
                    entity.dead = false;
                    entity.deathTime = 0;
                    entity.setOnGround(true);
                    try {
                        EntityUtil.setFieldUnsafe(entity, "valid", true);
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LOSThread.repairLxEntities", ignored);
                    }
                    try {
                        EntityUtil.callEntityMethod(entity, EntityUtil.MN_SET_POSE, EntityUtil.PT_POSE, new Object[]{net.minecraft.world.entity.Pose.STANDING}, void.class, () -> entity.setPose(net.minecraft.world.entity.Pose.STANDING));
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LOSThread.repairLxEntities", ignored);
                    }
                    try {
                        EntityUtil.setEntityDataLayered(entity, LivingEntity.DATA_HEALTH_ID, entity.getMaxHealth());
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LOSThread.repairLxEntities", ignored);
                    }
                    EntityUtil.setHealthRaw(entity, 20.0F);
                    EntityUtil.repairEntityDataValues(entity);
                    try {

                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                            if (com.lx.loveofszh.jni.NativeUnsafe.getObjectField(entity, "removalReason") != null)
                                com.lx.loveofszh.jni.NativeUnsafe.putObjectField(entity, "removalReason", null);
                        } else {
                            Field rrField = Entity.class.getDeclaredField("removalReason");
                            rrField.setAccessible(true);
                            if (rrField.get(entity) != null) rrField.set(entity, null);
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LOSThread.repairLxEntities", ignored);
                    }
                    try {
                        Object curCallback = com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                ? com.lx.loveofszh.jni.NativeUnsafe.getObjectField(entity, "levelCallback") : null;
                        if (curCallback == null) {
                            Class<?> eilcClass = Class.forName("net.minecraft.world.level.entity.EntityInLevelCallback");

                            for (String methodName : EntityUtil.enumMethodNames(eilcClass)) {
                                if (methodName.contains("create")) {
                                    Method m = EntityUtil.findMethodAnywhere(eilcClass, methodName);
                                    if (m == null || m.getParameterCount() != 2) continue;
                                    m.setAccessible(true);
                                    EntityUtil.setFieldUnsafe(entity, "levelCallback", m.invoke(null, entity.level(), entity));
                                    break;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LOSThread.repairLxEntities", ignored);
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
                    LOSTrace.swallowed("LOSThread.repairLxEntities", ignored);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSThread.repairLxEntities", ignored);
        }
    }
}
