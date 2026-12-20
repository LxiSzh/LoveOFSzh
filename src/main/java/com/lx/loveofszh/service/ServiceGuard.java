package com.lx.loveofszh.service;

import com.lx.loveofszh.bytecode.Helper;
import cpw.mods.modlauncher.api.NamedPath;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;


public final class ServiceGuard {

    private static final AtomicBoolean WATCHDOG_STARTED = new AtomicBoolean(false);


    private static volatile Thread watchdogThread;


    private static final Set<Class<?>> PROTECTED_CLASSES = ConcurrentHashMap.newKeySet();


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


    public static void registerProtectedClass(Class<?> clazz) {
        ensureProtectedClasses();
        if (clazz != null) PROTECTED_CLASSES.add(clazz);
    }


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


    public static void startWatchdog() {
        if (!WATCHDOG_STARTED.compareAndSet(false, true)) {
            return;
        }
        watchdogThread = newWatchdogThread();
        watchdogThread.start();
        log("Watchdog: started");
    }


    public static boolean isWatchdogAlive() {
        return watchdogThread != null && watchdogThread.isAlive();
    }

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
                Thread.currentThread().interrupt();
            } catch (Throwable t) {

            }
        }
    }

    static void log(String msg) {
        LOSTrace.log(msg);
    }

    static void log(String msg, Throwable t) {
        LOSTrace.log(msg, t);
    }


    public static volatile boolean SERVICE_REGISTRY_FROZEN = false;
    public static volatile boolean ensured;


    public static void freezeServiceRegistry() {
        if (SERVICE_REGISTRY_FROZEN) return;
        synchronized (LOSEarlyWindowProvider.class) {
            if (SERVICE_REGISTRY_FROZEN) return;
            try {

                for (List<NamedPath> list : new List[]{Helper.getModDirFoundList(), Helper.getClasspathFoundList()}) {
                    if (list != null) {
                        synchronized (list) {
                            list.clear();
                        }
                    }
                }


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


    public static boolean detectTampering() {
        if (!LOSEarlyWindowProvider.cleanServiceEnabled) return false;
        boolean tampered = false;
        try {
            Object launcher = Helper.resolveLauncher();
            if (launcher == null) return false;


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


            if (!tampered) {
                try {
                    for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                        Object lpObj = Helper.readField(launcher, fieldName);
                        if (lpObj == null) continue;

                        String lpClassName = lpObj.getClass().getName();
                        if (!lpClassName.equals("cpw.mods.modlauncher.LaunchPluginHandler")
                                && !lpClassName.startsWith("java.")
                                && !lpClassName.startsWith("com.sun.")
                                && !LosBlacklist.isFromTrustedPackage(lpClassName)) {
                            tampered = true;
                            log("Tampering detected: LaunchPluginHandler replaced with " + lpClassName);
                            break;
                        }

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

            if (tampered) {
                EnemyPurge.fullGuardCleanup(false);
            }
        } catch (Throwable t) {
            log("detectAndNukeEnemyThread failed", t);
        }
        return any;
    }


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
    }
}
