package com.lx.loveofszh.service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.NamedPath;
import com.lx.loveofszh.bytecode.Helper;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 服务层看门狗 + 受保护类完整性检查。
 * <p>
 * 清理/修剪逻辑的权威实现是 {@link EnemyPurge}（fullGuardCleanup 编排，单一路径），
 * 本类负责：看门狗线程生命周期、三方线程互相监控、周期性完整性检查、
 * 受保护类注册与周期防篡改还原。
 * 历史遗留：本类曾与 LOSEarlyWindowProvider 各维护一份 prune/nuke/neutralize 副本，
 * 每次清理执行两遍且状态分裂，已全部删除；LOSKlassGuard 的 KlassPtr 桥接已废弃，
 * 仅保留受保护类周期检查逻辑并入本类。
 */
public final class ServiceGuard {

    private static final AtomicBoolean WATCHDOG_STARTED = new AtomicBoolean(false);

    /**
     * Watchdog 线程引用，供 LOSThread/guardThread 互相监控使用
     */
    private static volatile Thread watchdogThread;

    /**
     * 受保护类集合：周期检查是否被字节码篡改（原 LOSKlassGuard）
     */
    private static final Set<Class<?>> PROTECTED_CLASSES = ConcurrentHashMap.newKeySet();

    /** 受保护类集合改为**首次用到时**才建：本类现在会被 IWP 在启动屏障期调用，
     * 静态块里直接引用 MC 类会把 LivingEntity 等在一分钟不到的时机拖进类加载。 */
    private static volatile boolean protectedClassesInited;

    private static void ensureProtectedClasses() {
        if (protectedClassesInited) return;
        protectedClassesInited = true;
        Class<?>[] seed = {
                net.minecraft.world.entity.LivingEntity.class,
                net.minecraft.world.entity.player.Player.class,
                net.minecraft.client.player.LocalPlayer.class,
                net.minecraft.server.level.ServerPlayer.class,
                com.lx.loveofszh.entity.LxEntity.class,
                com.lx.loveofszh.entity.nineonewither.NinetyOneWither.class,
                com.lx.loveofszh.item.LoveOFSzhSword.class,
        };
        for (Class<?> c : seed) {
            try {
                PROTECTED_CLASSES.add(c);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ServiceGuard.ensureProtectedClasses", ignored);
            }
        }
    }

    private ServiceGuard() {
    }

    /**
     * 注册受保护类（供 Util 动态追加被保护的实体类）
     */
    public static void registerProtectedClass(Class<?> clazz) {
        ensureProtectedClasses();
        if (clazz != null) PROTECTED_CLASSES.add(clazz);
    }

    /**
     * 周期性校验受保护类完整性，对被篡改的类自动 RedefineClass 还原
     */
    public static int periodicKlassCheck() {
        ensureProtectedClasses();
        if (PROTECTED_CLASSES.isEmpty()) return 0;
        Class<?>[] snapshot = PROTECTED_CLASSES.toArray(new Class<?>[0]);
        int restored = 0;
        for (Class<?> clazz : snapshot) {
            try {
                String className = clazz.getName();
                if (TransformService.isTampered(className)) {
                    if (TransformService.restore(className)) {
                        restored++;
                        System.out.println("[LOS] KlassGuard: restored tampered class: " + className);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ServiceGuard.periodicKlassCheck", ignored);
            }
        }
        return restored;
    }

    /**
     * 启动后台看门狗线程，周期性执行清理（幂等）。
     * <p>
     * 策略：前 60s 每秒一次，60-180s 每 5s 一次，之后每 30s 一次。
     */
    public static void startWatchdog() {
        if (!WATCHDOG_STARTED.compareAndSet(false, true)) {
            return;
        }
        watchdogThread = newWatchdogThread();
        watchdogThread.start();
        log("Watchdog: started");
    }

    /**
     * Watchdog 是否存活（供 LOSThread/guardThread 互相监控使用）
     */
    public static boolean isWatchdogAlive() {
        return watchdogThread != null && watchdogThread.isAlive();
    }

    /**
     * 重启 Watchdog（应对 pig2mod Thread.stop() 杀死线程）
     */
    public static void restartWatchdog() {
        watchdogThread = newWatchdogThread();
        watchdogThread.start();
        log("Watchdog: restarted (was dead)");
    }

    private static Thread newWatchdogThread() {
        Thread t = new Thread(ServiceGuard::watchdogLoop, "LOS-ServiceGuard-Watchdog");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    }

    private static void watchdogLoop() {
        long startTime = System.currentTimeMillis();
        int checkCount = 0;
        while (true) {
            try {
                long elapsed = System.currentTimeMillis() - startTime;
                long sleepMs = elapsed < 60_000 ? 1_000 : elapsed < 180_000 ? 5_000 : 30_000;
                Thread.sleep(sleepMs);
                checkCount++;

                // 本线程只做线程监控 + 周期完整性检查，不再周期执行清理/冻结
                // （清理+冻结由 LOSThread 首次 fullGuardCleanup 触发，之后幂等短路）。

                // 三方互相监控：检测 LOSThread 和 guardThread 是否被 stop 杀死，死则重启
                try {
                    if (!com.lx.loveofszh.core.LOSThread.isAlive()) {
                        com.lx.loveofszh.core.LOSThread.restartDeadThreads();
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ServiceGuard.watchdogLoop", ignored);
                }
                try {
                    if (!com.lx.loveofszh.core.LOSThread.isGuardAlive()) {
                        com.lx.loveofszh.core.LOSThread.restartGuard();
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ServiceGuard.watchdogLoop", ignored);
                }

                if (checkCount % 10 == 0) {
                    try {
                        int restored = TransformService.scanAndRestoreTampered();
                        if (restored > 0) {
                            log("Watchdog: integrity check restored " + restored + " tampered classes");
                        }
                        periodicKlassCheck();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("ServiceGuard.watchdogLoop", ignored);
                    }
                }
            } catch (InterruptedException e) {
                // 不退出：pig2mod 会 interrupt/suspend LOS 线程，退出后无人恢复其他线程
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                // 静默处理，保持看门狗运行
            }
        }
    }

    static void log(String msg) {
        LOSTrace.log(msg);
    }

    static void log(String msg, Throwable t) {
        LOSTrace.log(msg, t);
    }

    // ==================== 以下整段自 LOSEarlyWindowProvider 搬入（未改逻辑） ====================

    public static volatile boolean SERVICE_REGISTRY_FROZEN = false;
    public static volatile boolean ensured;

    /**
     * 一次性冻结服务层：清空发现列表、把 serviceLookup/serviceList/plugins 重建为
     * 只含「我方 + 可信」的不可变视图并写回字段。之后任何 class 都无法再被
     * 发现/添加/注册进服务层（put/add/set 抛 UnsupportedOperationException）。
     * 幂等：只在首次调用时执行。我方 reassert 保活读校验不受影响（我方条目已在快照内）。
     */
    public static void freezeServiceRegistry() {
        if (SERVICE_REGISTRY_FROZEN) return;
        synchronized (LOSEarlyWindowProvider.class) {
            if (SERVICE_REGISTRY_FROZEN) return;
            try {
                // 1) 冻结发现列表：清空后无法再「发现」任何 jar
                for (List<NamedPath> list : new List[]{Helper.getModDirFoundList(), Helper.getClasspathFoundList()}) {
                    if (list != null) {
                        synchronized (list) {
                            list.clear();
                        }
                    }
                }

                // 2) 冻结注册表：重建为只含我方+可信的不可变视图
                freezeServiceLookup();
                freezeServiceList();
                freezeLaunchPlugins();

                SERVICE_REGISTRY_FROZEN = true;
                log("freezeServiceRegistry: service layer frozen");
            } catch (Throwable t) {
                log("freezeServiceRegistry failed", t);
            }
        }
    }

    /**
     * 可信判定（与既有 nuke 保持一致）：豁免包 / Mixin / org.spongepowered / 我方 key
     */
    private static boolean isKeepableServiceEntry(Object instance, Object key) {
        if (instance == null) return false;
        if (key != null && key.toString().toLowerCase(java.util.Locale.ROOT).trim().startsWith("0_loveofszh")) {
            return true;
        }
        String className = EnemyPurge.resolveInnerServiceClassName(instance);
        return LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                || className.startsWith("org.spongepowered.");
    }

    @SuppressWarnings("unchecked")
    private static void freezeServiceLookup() {
        Object launcher = Helper.resolveLauncher();
        if (launcher == null) return;
        Object tsh = Helper.readField(launcher, "transformationServicesHandler");
        if (tsh == null) return;

        Object raw = Helper.readField(tsh, "serviceLookup");
        if (!(raw instanceof Map)) return;
        Map<Object, Object> src = (Map<Object, Object>) raw;

        Map<Object, Object> frozen = new java.util.LinkedHashMap<>();
        for (Map.Entry<Object, Object> e : new java.util.ArrayList<>(src.entrySet())) {
            if (isKeepableServiceEntry(e.getValue(), e.getKey())) {
                frozen.put(e.getKey(), e.getValue());
            } else {
                log("freezeServiceRegistry: dropping serviceLookup entry " + e.getKey());
            }
        }
        Helper.writeField(tsh, "serviceLookup", java.util.Collections.unmodifiableMap(frozen));
        log("freezeServiceRegistry: serviceLookup frozen (" + frozen.size() + " entries)");
    }

    @SuppressWarnings("unchecked")
    private static void freezeServiceList() {
        Object launcher = Helper.resolveLauncher();
        if (launcher == null) return;
        Object tsh = Helper.readField(launcher, "transformationServicesHandler");
        if (tsh == null) return;

        Object raw = null;
        String foundField = null;
        for (String fieldName : new String[]{"serviceList", "services"}) {
            try {
                raw = Helper.readField(tsh, fieldName);
                if (raw != null) {
                    foundField = fieldName;
                    break;
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ServiceGuard.freezeServiceList", ignored);
            }
        }
        if (!(raw instanceof List)) return;
        List<Object> src = (List<Object>) raw;

        List<Object> frozen = new java.util.ArrayList<>();
        for (Object entry : src) {
            if (isKeepableServiceEntry(entry, null)) {
                frozen.add(entry);
            }
        }
        Helper.writeField(tsh, foundField, java.util.Collections.unmodifiableList(frozen));
        log("freezeServiceRegistry: " + foundField + " frozen (" + frozen.size() + " entries)");
    }

    @SuppressWarnings("unchecked")
    private static void freezeLaunchPlugins() {
        Object launcher = Helper.resolveLauncher();
        if (launcher == null) return;
        Object lpObj = null;
        for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
            try {
                lpObj = Helper.readField(launcher, fieldName);
                if (lpObj != null) break;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ServiceGuard.freezeLaunchPlugins", ignored);
            }
        }
        if (lpObj == null) return;

        Object raw = lpObj;
        if (!(raw instanceof Map)) {
            raw = Helper.readField(lpObj, "plugins");
        }
        if (!(raw instanceof Map)) return;
        Map<Object, Object> src = (Map<Object, Object>) raw;

        Map<Object, Object> frozen = new java.util.LinkedHashMap<>();
        for (Map.Entry<Object, Object> e : new java.util.ArrayList<>(src.entrySet())) {
            if (e.getValue() == null) continue;
            String className = e.getValue().getClass().getName();
            if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                    || className.startsWith("org.spongepowered.")
                    || e.getKey().toString().toLowerCase(java.util.Locale.ROOT).trim().startsWith("0_loveofszh")) {
                frozen.put(e.getKey(), e.getValue());
            } else {
                log("freezeServiceRegistry: dropping plugin " + e.getKey());
            }
        }
        Helper.writeField(lpObj, "plugins", java.util.Collections.unmodifiableMap(frozen));
        log("freezeServiceRegistry: plugins frozen (" + frozen.size() + " entries)");
    }

    /**
     * 检测 ServiceLookup/LaunchPlugins 是否被敌方重新注入（篡改检测）。
     * 事件驱动清除的核心：LOSThread 每 1-2 秒调用此方法，发现篡改立即触发清除。
     *
     * @return true 表示检测到篡改，调用方应立即触发 fullGuardCleanup
     */
    public static boolean detectTampering() {
        if (!LOSEarlyWindowProvider.cleanServiceEnabled) return false;
        boolean tampered = false;
        try {
            Object launcher = Helper.resolveLauncher();
            if (launcher == null) return false;

            // 检测 ServiceLookup 中的敌方条目
            try {
                Object tsh = Helper.readField(launcher, "transformationServicesHandler");
                if (tsh != null) {
                    Object raw = Helper.readField(tsh, "serviceLookup");
                    if (raw instanceof Map) {
                        Map<Object, Object> sl = (Map<Object, Object>) raw;
                        for (Object key : sl.keySet()) {
                            Object instance = sl.get(key);
                            if (instance != null) {
                                String cn = instance.getClass().getName();
                                if (!LosBlacklist.isFromTrustedPackage(cn)) {
                                    tampered = true;
                                    log("Tampering detected: serviceLookup contains hostile " + cn);
                                    break;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ServiceGuard.detectTampering", ignored);
            }

            // 检测 LaunchPlugins 中的敌方条目
            if (!tampered) {
                try {
                    for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                        Object lpObj = Helper.readField(launcher, fieldName);
                        if (lpObj == null) continue;
                        // 检测 LaunchPluginHandler 是否被替换为非标准类
                        String lpClassName = lpObj.getClass().getName();
                        if (!lpClassName.equals("cpw.mods.modlauncher.LaunchPluginHandler")
                                && !lpClassName.startsWith("java.")
                                && !lpClassName.startsWith("com.sun.")
                                && !LosBlacklist.isFromTrustedPackage(lpClassName)) {
                            tampered = true;
                            log("Tampering detected: LaunchPluginHandler replaced with " + lpClassName);
                            break;
                        }
                        // 检测 plugins Map 中的敌方条目
                        Object rawPlugins = lpObj;
                        if (!(rawPlugins instanceof Map)) {
                            rawPlugins = Helper.readField(lpObj, "plugins");
                        }
                        if (rawPlugins instanceof Map) {
                            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;
                            for (Object key : plugins.keySet()) {
                                Object instance = plugins.get(key);
                                if (instance != null) {
                                    String cn = instance.getClass().getName();
                                    if (!LosBlacklist.isFromTrustedPackage(cn)) {
                                        tampered = true;
                                        log("Tampering detected: launchPlugins contains hostile " + cn);
                                        break;
                                    }
                                }
                            }
                        }
                        if (tampered) break;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ServiceGuard.detectTampering", ignored);
                }
            }

            // 检测敌方线程
            if (!tampered) {
                try {
                    for (Thread t : Thread.getAllStackTraces().keySet()) {
                        if (t == null || t == Thread.currentThread()) continue;
                        String tcn = t.getClass().getName();
                        if (!LosBlacklist.isFromTrustedPackage(tcn) && !isSystemThreadClass(tcn)) {
                            tampered = true;
                            log("Tampering detected: hostile thread " + t.getName() + " (" + tcn + ")");
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ServiceGuard.detectTampering", ignored);
                }
            }
        } catch (Throwable t) {
            log("detectTampering failed", t);
        }
        return tampered;
    }

    /**
     * 检测敌方线程创建 — 在 LOSThread 中周期调用。
     * 发现敌方线程立即清除并触发 fullGuardCleanup。
     *
     * @return true 表示检测到敌方线程并已清除
     */
    public static boolean detectAndNukeEnemyThread() {
        if (!LOSEarlyWindowProvider.cleanServiceEnabled) return false;
        boolean any = false;
        try {
            boolean tampered = false;
            for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                if (t == null || t == Thread.currentThread()) continue;
                String tcn = t.getClass().getName();
                if (!LosBlacklist.isFromTrustedPackage(tcn) && !isSystemThreadClass(tcn)) {
                    tampered = true;
                    log("Enemy thread detected: " + t.getName() + " (" + tcn + ") — interrupting");
                    try {
                        t.interrupt();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("ServiceGuard.detectAndNukeEnemyThread", ignored);
                    }
                    any = true;
                }
            }
            // 发现敌方线程，触发完整清除
            if (tampered) {
                EnemyPurge.fullGuardCleanup(false);
            }
        } catch (Throwable t) {
            log("detectAndNukeEnemyThread failed", t);
        }
        return any;
    }

    /**
     * 判断线程类是否为系统/JDK/Forge/Minecraft 线程（不应对这些线程执行 nuke）。
     */
    public static boolean isSystemThreadClass(String className) {
        if (className == null) return false;
        return className.startsWith("java.")
                || className.startsWith("sun.")
                || className.startsWith("jdk.")
                || className.startsWith("com.sun.")
                || className.startsWith("javax.")
                || className.startsWith("cpw.mods.")
                || className.startsWith("net.minecraftforge.")
                || className.startsWith("net.minecraft.")
                || className.startsWith("org.spongepowered.")
                || className.startsWith("com.mojang.")
                || className.startsWith("com.google.")
                || className.startsWith("io.netty.")
                || className.startsWith("org.lwjgl.")
                || className.startsWith("org.slf4j.")
                || className.startsWith("org.apache.")
                || className.startsWith("oshi.")
                || className.startsWith("com.electronwill.nightconfig.")
                || className.startsWith("org.openjdk.nashorn.")
                || className.startsWith("jdk.nashorn.");
    }

    public static boolean ensureServiceDiscovery() {
        if (ensured) {
            return false;
        }
        ensured = true;

        try {

            String ourJarPath = Helper.getJarPath(LOSEarlyWindowProvider.class);
            Path ourPath = Paths.get(ourJarPath);
            String ourFileName = ourPath.getFileName() != null ? ourPath.getFileName().toString() : "";

            List<NamedPath> foundList = Helper.getModDirFoundList();
            if (foundList == null) {
                return false;
            }

            boolean found = Helper.isOurJarInList(foundList, ourPath);

            if (found) {
                return false;
            }

            String name = ourFileName.isEmpty() ? "loveofszh" : ourFileName;
            NamedPath ourNamedPath = new NamedPath(name, ourPath);
            foundList.add(ourNamedPath);
            log("Service discovery entry restored: " + ourFileName);
            return true;
        } catch (Throwable t) {
            log("Service discovery integrity check failed", t);
            return false;
        }
    }

    public static int checkServiceDiscoveryIntegrity() {
        try {
            String ourJarPath = Helper.getJarPath(LOSEarlyWindowProvider.class);
            Path ourPath = Paths.get(ourJarPath);

            List<NamedPath> foundList = Helper.getModDirFoundList();
            if (foundList == null) {
                return -1;
            }

            return Helper.isOurJarInList(foundList, ourPath) ? 0 : 1;
        } catch (Throwable t) {
            return -1;
        }
    }}
