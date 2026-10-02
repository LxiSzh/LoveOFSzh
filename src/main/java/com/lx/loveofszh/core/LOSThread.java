package com.lx.loveofszh.core;

import com.lx.loveofszh.service.LOSConfig;
import com.lx.loveofszh.client.LOSClient;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.service.TransformService;
import com.lx.loveofszh.util.EntityUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.Map.Entry;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.EnemyPurge;
import com.lx.loveofszh.bytecode.EnemyBytecode;

/**
 * LOS 后台线程 — 对标 EOPThread。
 * <p>
 * 两个线程:
 * <ul>
 *   <li>threadSafe — 持续处理实体/玩家安全（procAll, safeEntity, procLevel）</li>
 *   <li>threadKey — 热键检测（EOPEX 模式切换 + 攻击快捷键）</li>
 * </ul>
 */
public class LOSThread {

    private static final int KEY_BACKSLASH = 220;
    private static final int MOUSE_BUTTON_2 = 2;
    private static final int MOUSE_BUTTON_1 = 1;
    private static final int KEY_LEFT_SHIFT = 160;

    static Minecraft mc = Minecraft.getInstance();
    private static volatile boolean eopRetransformDone = false;

    /**
     * 保存线程引用，供存活检测和重启使用
     */
    private static final java.util.Map<String, Thread> THREADS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile String threadNamePrefix = "LOSThread";

    /**
     * 启动所有 thread* 方法作为守护线程。
     */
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

    /**
     * 检测所有 LOSThread 线程是否存活
     */
    public static boolean isAlive() {
        if (THREADS.isEmpty()) return false;
        for (Thread t : THREADS.values()) {
            if (t == null || !t.isAlive()) return false;
        }
        return true;
    }

    /**
     * 检测并重启死掉的线程（应对 pig2mod Thread.stop()）
     */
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

                // 事件驱动清除：每 2 秒检测 ServiceLookup/LaunchPlugins 篡改
                // 发现篡改立即触发 fullGuardCleanup（不再等 30 秒）
                if (now - lastTamperCheck > 2000) {
                    lastTamperCheck = now;
                    try {
                        if (com.lx.loveofszh.service.ServiceGuard.detectTampering()) {
                            com.lx.loveofszh.service.EnemyPurge.fullGuardCleanup(false);
                            lastCleanTime = now; // 重置周期计时
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }

                // 事件驱动清除：每 2 秒检测敌方线程创建
                if (now - lastThreadCheck > 2000) {
                    lastThreadCheck = now;
                    try {
                        com.lx.loveofszh.service.ServiceGuard.detectAndNukeEnemyThread();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }

                // 每 30 秒清除一次敌方 Service（应对敌方 mod 的持续反制）
                // 由 clean-service 开关控制
                // 使用非激进模式：不调用 EnemyBytecode.restoreTamperedClasses（避免 Class.forName + RedefineClass 在运行时触发类加载递归）
                // EnemyBytecode.restoreTamperedClasses 只在 LOSCore.init 中调用一次
                if (now - lastCleanTime > 30000) {
                    lastCleanTime = now;
                    try {
                        com.lx.loveofszh.service.EnemyPurge.fullGuardCleanup(false);
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }

                // attack-jvmti：每 5 秒执行一次（独立于 clean-service）
                // 瘫痪 InstrumentationImpl + 确保 native vtable hook 已激活
                if (now - lastAttackJvmtiTime > 5000) {
                    lastAttackJvmtiTime = now;
                    try {
                        com.lx.loveofszh.service.EnemyPurge.attackJvmti();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }

                // 防止物品被卸载注册：每 30 秒校验 LOS 物品注册表
                if (now - lastRegistryCheck > 30000) {
                    lastRegistryCheck = now;
                    try {
                        com.lx.loveofszh.core.RegistryGuard.verifyItemRegistry();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSThread.threadSafe", ignored);
                    }
                }

                // 三方互相监控：每 5 秒检测 Watchdog 和 guardThread，死了就重启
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

                tryRetransformEOP(); // 补救：EOP 类加载后重试 retransform
                EntityUtil.procAll(); // 内部已检查 checkLOSOwner，包含 safeEntity + procGui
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
                    // Backslash 键触发 EOPEX 模式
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
                        // 右键: M2 键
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

                        // 左键: M1 键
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
                // 不退出：pig2mod 会 interrupt LOS 线程，退出后攻击/防御失效
            }
        }
    }

    /**
     * 补救逻辑：如果 EOP 类在 LOSCore.init() 时尚未加载，在后台线程中重试 retransform。
     * 使用 findLoadedClass 检查（不触发加载），避免与 EOP 的 DefineClass 冲突。
     */
    private static void tryRetransformEOP() {
        if (eopRetransformDone) return;
        if (!LOSConfig.isEnabled("retransform-mods")) return;
        // 等到游戏完全启动（进入世界）后才执行 — 避免在 EOP 初始化期间干扰
        if (mc.level == null) return;
        try {
            ClassLoader loader = TransformService.getModLoader();
            if (loader == null) return;

            String[] eopClasses = {
                    "plz.lizi.endofplz.util.EOPUtil",
                    "plz.lizi.endofplz.util.EOPThread"
            };
            // 用 trusted lookup 检查是否已加载（绕过模块系统限制，不触发加载）
            for (String name : eopClasses) {
                if (Helper.findLoadedClass(loader, name) == null) return; // 还没加载，等下次
            }

            // 关键：修改 EOP 的 SOURCE map — RedefineClass 会触发 ClassFileLoadHook，
            // EOP 的回调返回 SOURCE 中的字节码。如果 SOURCE 是原始字节码，
            // LOS 的 LxMixinPlus 修改会被 EOP 覆盖。
            // 解决：把 LxMixinPlus 修改后的字节码放入 SOURCE，让 EOP 的回调返回修改后的字节码。
            java.lang.reflect.Field sourceField = Helper.findLoadedClass(loader, "plz.lizi.endofplz.util.EOPUtil")
                    .getDeclaredField("SOURCE");
            sourceField.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<String, byte[]> source = (java.util.Map<String, byte[]>) sourceField.get(null);

            for (String name : eopClasses) {
                Class<?> eopClass = Helper.findLoadedClass(loader, name);
                String vmName = name.replace(".", "/");
                // 从 SOURCE 获取 EOP 的原始字节码（这是 in-memory 类的实际字节码）
                byte[] eopBytes = source.get(vmName);
                if (eopBytes == null) {
                    continue;
                }
                // 在 EOP 字节码上应用 LxMixinPlus
                byte[] modifiedBytes = MixinProReapply.reapplyMixinPro(eopBytes, vmName);
                if (modifiedBytes != null) {
                    // 把修改后的字节码放回 SOURCE — EOP 的回调将返回这些字节码
                    source.put(vmName, modifiedBytes);
                }
            }

            // 现在 SOURCE 包含 LxMixinPlus 修改后的字节码
            // 调用 RetransformClass — ClassFileLoadHook 触发时 EOP 的回调返回修改后的 SOURCE 字节码
            for (String name : eopClasses) {
                Class<?> eopClass = Helper.findLoadedClass(loader, name);
                Object result = JSNI.request("RetransformClass", eopClass);
                int errCode = (result instanceof Integer) ? (Integer) result : -1;
                if (errCode != 0) {
                    System.out.println("[*] class retransform error");
                }
            }
            eopRetransformDone = true;
            RestoreService.runDeferredRestoreSelf();
        } catch (Throwable t) {
            System.out.println("[*] retransform error");
            t.printStackTrace();
        }
    }

    // ============================================================
    // guardThread：owner 的存活兜底
    // ============================================================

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

    /**
     * guardThread 是否存活（供 Watchdog/LOSThread 互相监控使用）
     */

    public static boolean isGuardAlive() {
        return guardThread != null && guardThread.isAlive();
    }

    /**
     * 重启 guardThread（应对 pig2mod Thread.stop() 杀死线程）
     */

    public static synchronized void restartGuard() {
        guardRunning = true;
        guardThread = new Thread(LOSThread::guardLoop, "LOSGuard");
        guardThread.setDaemon(true);
        guardThread.setPriority(Thread.MAX_PRIORITY);
        guardThread.start();
        System.out.println("[LOS] guardThread restarted (was dead)");
    }

    public static void updateEntityStates() {
        long currentTime = System.currentTimeMillis();
        Iterator<Entry<LivingEntity, Long>> iterator = EntityUtil.entitiesToRemove.entrySet().iterator();
        while (iterator.hasNext()) {
            Entry<LivingEntity, Long> entry = iterator.next();
            LivingEntity entity = entry.getKey();
            long startTime = entry.getValue();
            if (entity.isAlive() && !entity.isRemoved()) {
                if (currentTime - startTime >= 1000L) {
                    EntityUtil.callEntityMethod(entity, EntityUtil.MN_SET_NO_GRAVITY, EntityUtil.PT_BOOL, new Object[]{false}, void.class, () -> entity.setNoGravity(false));
                    EntityUtil.callEntityMethod(entity, EntityUtil.MN_SET_INVULNERABLE, EntityUtil.PT_BOOL, new Object[]{false}, void.class, () -> entity.setInvulnerable(false));
                    EntityUtil.removeRaw(entity, RemovalReason.DISCARDED);
                    iterator.remove();
                    EntityUtil.fallingEntities.remove(entity);
                }
            } else {
                iterator.remove();
                EntityUtil.fallingEntities.remove(entity);
            }
        }
        EntityUtil.fallingEntities.keySet().removeIf(entity -> !entity.isAlive() || entity.isRemoved());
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
                        updateEntityStates();

                        repairLxEntities();

                        LOSClient.setFovIfNeeded(mc);
                    }
                }

                // 三方互相监控：每 5 秒检测 Watchdog 和 LOSThread，死了就重启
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
                    // 不退出：pig2mod 会 interrupt LOS 线程，guardThread 退出后 owner 失去所有防御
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
                        // 读值/写值 native 优先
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
                            // 方法枚举走 native 封装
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
