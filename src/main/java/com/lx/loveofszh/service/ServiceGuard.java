package com.lx.loveofszh.service;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.NamedPath;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.invoke.VarHandle;
import java.lang.module.Configuration;
import java.lang.module.ResolvedModule;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 服务发现完整性守护。
 * <p>
 * 使用 VarHandle（MethodHandles）替代反射访问 ModDirTransformerDiscoverer.found
 * 和 ClasspathTransformerDiscoverer.found，绕过 native agent 的反射阻断。
 * <p>
 * 白名单策略：只允许已知信任的包（Forge/FML/LOS）注册 ITransformationService
 * 和 ILaunchPluginService，其余一律视为敌方并拦截。
 */
public final class ServiceGuard {

    private static volatile boolean ensured;

    /**
     * 已知信任的包前缀。只有这些包下的类才允许注册为
     * ITransformationService / ILaunchPluginService。
     * <p>
     * 匹配方式：类全限定名以任一前缀开头即视为可信。
     */
    private static final List<String> TRUSTED_PACKAGES = List.of(
            "cpw.mods.modlauncher.",
            "net.minecraftforge.",
            "com.lx.loveofszh.",
            "org.spongepowered.asm."
    );

    /**
     * 退化匹配：JAR 文件名特征黑名单。
     * 当无法读取 JAR 内的 service 文件时，回退到此规则。
     */
    private static final List<String> FALLBACK_HOSTILE_JAR_PATTERNS = List.of(
            "tool_musics_egg"
    );

    private static volatile VarHandle modDirFoundVarHandle;
    private static volatile boolean modDirFoundAttempted;

    private static volatile VarHandle classpathFoundVarHandle;
    private static volatile boolean classpathFoundAttempted;

    /** coremods.json 中 JSON key 的提取正则：匹配 "类名": 模式 */
    private static final Pattern COREMOD_KEY_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*:");

    // ==================== Authoritative Map / Property / ModuleLayer Guard ====================

    private static final AtomicBoolean AUTHORITATIVE_PRUNED = new AtomicBoolean(false);
    private static final AtomicBoolean PROPERTIES_NEUTRALIZED = new AtomicBoolean(false);
    private static final AtomicBoolean WATCHDOG_STARTED = new AtomicBoolean(false);

    /** Watchdog 线程引用，供 LOSThread/guardThread 互相监控使用 */
    private static volatile Thread watchdogThread;

    /** 在对方修剪 JPMS 模块层之前保存的快照，供看门狗恢复 */
    private static volatile Map<String, ResolvedModule> earlyModuleSnapshot;

    /** 外部守卫系统常用系统属性前缀 */
    private static final Set<String> FOREIGN_GUARD_PROPERTY_PREFIXES = Set.of(
            "tool.musics.egg.",
            "tool_guard.",
            "guardsystem.",
            "guard.system."
    );

    private ServiceGuard() {
    }

    /**
     * 确保本项目的服务在 ModLauncher 的 Transformer 发现列表中正确注册。
     * 幂等操作，多次调用只执行一次。
     *
     * @return true 如果执行了修复操作
     */
    public static boolean ensureServiceDiscovery() {
        if (ensured) {
            return false;
        }
        ensured = true;

        try {

            String ourJarPath = Helper.getJarPath(ServiceGuard.class);
            Path ourPath = Paths.get(ourJarPath);
            String ourFileName = ourPath.getFileName() != null ? ourPath.getFileName().toString() : "";

            List<NamedPath> foundList = getModDirFoundList();
            if (foundList == null) {
                return false;
            }

            boolean found = isOurJarInList(foundList, ourPath);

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

    /**
     * 检查服务发现列表的完整性，返回缺失的条目数。
     */
    public static int checkServiceDiscoveryIntegrity() {
        try {
            String ourJarPath = Helper.getJarPath(ServiceGuard.class);
            Path ourPath = Paths.get(ourJarPath);

            List<NamedPath> foundList = getModDirFoundList();
            if (foundList == null) {
                return -1;
            }

            return isOurJarInList(foundList, ourPath) ? 0 : 1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 从所有已知的 ModLauncher 发现列表中移除敌方 Transformer 条目。
     * 在 TransformService.&lt;clinit&gt; 中抢先调用，阻止敌方 Transformer 被加载。
     * <p>
     * 清理策略（白名单）：
     * <ol>
     *   <li>打开每个 JAR，读取其 SPI service 文件（ITransformationService / ILaunchPluginService）</li>
     *   <li>若其中注册了非白名单包下的类，标记该 JAR 为敌方</li>
     *   <li>若无法读取 service 文件，回退到 JAR 文件名黑名单匹配</li>
     *   <li>从 ModDirTransformerDiscoverer.found 和 ClasspathTransformerDiscoverer.found 中移除</li>
     * </ol>
     *
     * @return 被移除的条目总数
     */
    public static int pruneHostileTransformers() {
        int totalRemoved = 0;

        List<NamedPath> modDirList = getModDirFoundList();
        if (modDirList != null) {
            int r = pruneFromFoundList(modDirList, "ModDirTransformerDiscoverer.found");
            totalRemoved += r;
        }

        List<NamedPath> classpathList = getClasspathFoundList();
        if (classpathList != null) {
            int r = pruneFromFoundList(classpathList, "ClasspathTransformerDiscoverer.found");
            totalRemoved += r;
        }

        if (totalRemoved > 0) {
            log("Total pruned: " + totalRemoved + " hostile transformer(s) from all discoverer lists");
        }
        return totalRemoved;
    }

    /**
     * 从 authoritative serviceLookup Map 中移除非白名单条目。
     * <p>
     * 某些外部守卫系统通过直接替换 ModLauncher 的 transformationServicesHandler.serviceLookup
     * Map 来移除非白名单条目并重新插入自身。此方法检查每个条目的实现类包名，
     * 移除非 TRUSTED_PACKAGES 来源的条目，确保只保留可信服务。
     *
     * @return true 如果有移除操作
     */
    @SuppressWarnings("unchecked")
    public static boolean pruneAuthoritativeServiceLookup() {
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return false;
            Object launcher = launcherVH.get();
            if (launcher == null) return false;

            VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
            if (tshVH == null) return false;
            Object tsh = tshVH.get(launcher);
            if (tsh == null) return false;

            java.lang.reflect.Field slField = tsh.getClass().getDeclaredField("serviceLookup");
            slField.setAccessible(true);
            Object raw = slField.get(tsh);
            if (!(raw instanceof Map)) return false;

            Map<Object, Object> serviceLookup = (Map<Object, Object>) raw;

            // 移除非白名单类包来源的条目
            boolean removed = false;
            for (Object key : new ArrayList<>(serviceLookup.keySet())) {
                Object instance = serviceLookup.get(key);
                if (instance != null) {
                    String className = instance.getClass().getName();
                    // 保留 Mixin 相关 transformation service（org.spongepowered.asm.* 或类名含 Mixin）
                    if (isFromTrustedPackage(className) || className.contains("Mixin")
                            || className.startsWith("org.spongepowered.")) {
                        continue;
                    }
                    serviceLookup.remove(key);
                    removed = true;
                    log("Authoritative: removed non-whitelisted transform service: "
                            + className + " (key=" + key + ")");
                }
            }

            // 确保自身存在
            boolean hasOurs = false;
            for (Object key : serviceLookup.keySet()) {
                String keyStr = key.toString().toLowerCase(Locale.ROOT).trim();
                if (keyStr.startsWith("0_loveofszh")) {
                    hasOurs = true;
                    break;
                }
            }
            if (!hasOurs) {
                try {
                    Class<?> tsClass = Class.forName("com.lx.loveofszh.service.TransformService");
                    java.lang.reflect.Constructor<?> ctor = tsClass.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    Object ourInstance = ctor.newInstance();
                    serviceLookup.put("0_loveofszh", ourInstance);
                    log("Authoritative: re-inserted 0_loveofszh into serviceLookup");
                } catch (Throwable ignored) {
                }
            }

            AUTHORITATIVE_PRUNED.set(true);
            if (removed) {
                log("Authoritative: serviceLookup pruned (" + serviceLookup.size() + " entries remaining)");
            }
            return removed;
        } catch (Throwable t) {
            log("Authoritative: serviceLookup prune failed", t);
            return false;
        }
    }

    /**
     * 从 authoritative launch plugins Map 中移除非白名单条目。
     * <p>
     * 同时处理 Launcher.launchPlugins.plugins 和 Launcher.launchPluginHandler.plugins。
     */
    @SuppressWarnings("unchecked")
    public static boolean pruneAuthoritativeLaunchPlugins() {
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return false;
            Object launcher = launcherVH.get();
            if (launcher == null) return false;

            Object lpObj = null;
            String lpFieldName = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                    if (vh != null) {
                        lpObj = vh.get(launcher);
                        if (lpObj != null) {
                            lpFieldName = fieldName;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            if (lpObj == null) return false;

            Object rawPlugins = lpObj;
            java.lang.reflect.Field pluginsField = null;
            if (!(rawPlugins instanceof Map)) {
                pluginsField = lpObj.getClass().getDeclaredField("plugins");
                pluginsField.setAccessible(true);
                rawPlugins = pluginsField.get(lpObj);
            }

            if (!(rawPlugins instanceof Map)) return false;
            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;

            // 移除非白名单类包来源的 launch plugin 条目
            boolean removed = false;
            for (Object key : new ArrayList<>(plugins.keySet())) {
                Object instance = plugins.get(key);
                if (instance != null) {
                    String className = instance.getClass().getName();
                    // 保留 Mixin 相关 launch plugin（org.spongepowered.asm.* 或类名含 Mixin）
                    if (isFromTrustedPackage(className) || className.contains("Mixin")
                            || className.startsWith("org.spongepowered.")) {
                        continue;
                    }
                    plugins.remove(key);
                    removed = true;
                    log("Authoritative: removed non-whitelisted launch plugin: "
                            + className + " (key=" + key + ")");
                }
            }

            if (removed) {
                log("Authoritative: launch plugins pruned (" + plugins.size()
                        + " entries remaining, source=" + lpFieldName + ")");
            }
            return removed;
        } catch (Throwable t) {
            log("Authoritative: launch plugins prune failed", t);
            return false;
        }
    }

    /**
     * 扫描并清除外部守卫系统注入的系统属性。
     * <p>
     * 外部系统可能通过系统属性控制激进行为（fail-closed 终止、display-only shell、
     * transformer 修剪等）。此方法清除所有匹配已知外部守卫前缀的系统属性，
     * 阻止这些配置生效。同时清除 Java 启动层面的注入检测相关属性。
     */
    public static void neutralizeForeignSystemProperties() {
        if (!PROPERTIES_NEUTRALIZED.compareAndSet(false, true)) {
            return;
        }

        // 清除所有匹配外部守卫前缀的系统属性
        System.getProperties().stringPropertyNames().stream()
                .filter(key -> {
                    for (String prefix : FOREIGN_GUARD_PROPERTY_PREFIXES) {
                        if (key.startsWith(prefix)) return true;
                    }
                    return false;
                })
                .forEach(key -> System.setProperty(key, ""));

        // 确保关键防护属性被禁用
        for (String prefix : FOREIGN_GUARD_PROPERTY_PREFIXES) {
            System.setProperty(prefix + "jdk.fail.closed", "0");
            System.setProperty(prefix + "stage0.prune.transformers", "0");
            System.setProperty(prefix + "stage0.prune.transformers.aggressive", "0");
            System.setProperty(prefix + "guard.early_service_gate", "0");
            System.setProperty(prefix + "guard.risk_archive.enabled", "0");
            System.setProperty(prefix + "guard.risk_archive.ready", "0");
            System.setProperty(prefix + "startup.trust.state", "");
            System.setProperty(prefix + "startup.trust.reasons", "");
            System.setProperty(prefix + "startup.boot_ownership.state", "");
        }

        log("Guard: neutralized foreign system properties");
    }

    /**
     * 对抗 ModuleLayer 修剪——如果我们的模块被外部守卫系统从
     * SERVICE/PLUGIN 层配置中移除，将其添加回去。
     *
     * @param snapshot 早期保存的配置快照（可为 null，此时不做恢复）
     */
    @SuppressWarnings("unchecked")
    public static void neutralizeModuleLayerPruning(Map<String, ResolvedModule> snapshot) {
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return;
            Object launcher = launcherVH.get();
            if (launcher == null) return;

            VarHandle mlhVH = Helper.getVarHandle(Launcher.class, "moduleLayerHandler", Object.class);
            if (mlhVH == null) return;
            Object mlh = mlhVH.get(launcher);
            if (mlh == null) return;

            java.lang.reflect.Field clField = mlh.getClass().getDeclaredField("completedLayers");
            clField.setAccessible(true);
            Object raw = clField.get(mlh);
            if (!(raw instanceof Map)) return;
            Map<?, ?> completedLayers = (Map<?, ?>) raw;

            for (Object layerInfo : completedLayers.values()) {
                if (layerInfo == null) continue;

                java.lang.reflect.Field layerField = layerInfo.getClass().getDeclaredField("layer");
                layerField.setAccessible(true);
                Object layerObj = layerField.get(layerInfo);
                if (!(layerObj instanceof ModuleLayer)) continue;
                ModuleLayer layer = (ModuleLayer) layerObj;

                Configuration cfg = layer.configuration();
                if (cfg == null) continue;

                java.lang.reflect.Field modulesField = Configuration.class.getDeclaredField("modules");
                modulesField.setAccessible(true);
                java.lang.reflect.Field nameToModuleField = Configuration.class.getDeclaredField("nameToModule");
                nameToModuleField.setAccessible(true);

                Set<ResolvedModule> currentModules = (Set<ResolvedModule>) modulesField.get(cfg);
                Map<String, ResolvedModule> currentNameToModule = (Map<String, ResolvedModule>) nameToModuleField.get(cfg);

                boolean modified = false;
                Set<ResolvedModule> newModules = new HashSet<>(currentModules);
                Map<String, ResolvedModule> newNameToModule = new HashMap<>(currentNameToModule);

                String ourModuleName = ServiceGuard.class.getModule().getName();
                if (!newNameToModule.containsKey(ourModuleName)) {
                    if (snapshot != null) {
                        ResolvedModule saved = snapshot.get(ourModuleName);
                        if (saved != null) {
                            newModules.add(saved);
                            newNameToModule.put(ourModuleName, saved);
                            modified = true;
                            log("Guard: restored module " + ourModuleName + " to layer config");
                        }
                    }
                }

                if (snapshot != null) {
                    for (Map.Entry<String, ResolvedModule> entry : snapshot.entrySet()) {
                        String name = entry.getKey();
                        if ((name.contains("loveofszh") || name.contains("lx"))
                                && !newNameToModule.containsKey(name)) {
                            newModules.add(entry.getValue());
                            newNameToModule.put(name, entry.getValue());
                            modified = true;
                            log("Guard: restored module " + name + " to layer config");
                        }
                    }
                }

                if (modified) {
                    modulesField.set(cfg, newModules);
                    nameToModuleField.set(cfg, newNameToModule);
                    try {
                        java.lang.reflect.Field allCfgField = Configuration.class.getDeclaredField("allConfigurations");
                        allCfgField.setAccessible(true);
                        allCfgField.set(cfg, null);
                    } catch (Throwable ignored) {
                    }
                    log("Guard: layer config repaired (" + newModules.size() + " modules)");
                }
            }
        } catch (Throwable t) {
            log("Guard: module layer repair failed", t);
        }
    }

    /**
     * 保存当前 SERVICE/PLUGIN 层配置快照，供后续 neutralizeModuleLayerPruning 使用。
     * 应在外部守卫系统的 LayerFix 运行之前调用。
     *
     * @return 模块名到 ResolvedModule 的快照 Map，若无法获取返回空 Map
     */
    @SuppressWarnings("unchecked")
    public static Map<String, ResolvedModule> snapshotModuleLayerConfigs() {
        Map<String, ResolvedModule> snapshot = new HashMap<>();
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return snapshot;
            Object launcher = launcherVH.get();
            if (launcher == null) return snapshot;

            VarHandle mlhVH = Helper.getVarHandle(Launcher.class, "moduleLayerHandler", Object.class);
            if (mlhVH == null) return snapshot;
            Object mlh = mlhVH.get(launcher);
            if (mlh == null) return snapshot;

            Map<?, ?> layers = null;
            for (String fieldName : new String[]{"layers", "completedLayers"}) {
                try {
                    java.lang.reflect.Field f = mlh.getClass().getDeclaredField(fieldName);
                    f.setAccessible(true);
                    Object raw = f.get(mlh);
                    if (raw instanceof Map) {
                        layers = (Map<?, ?>) raw;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }

            if (layers == null) return snapshot;

            for (Object layerInfo : layers.values()) {
                if (layerInfo == null) continue;

                ModuleLayer lyr = null;
                try {
                    java.lang.reflect.Field lf = layerInfo.getClass().getDeclaredField("layer");
                    lf.setAccessible(true);
                    Object lo = lf.get(layerInfo);
                    if (lo instanceof ModuleLayer) {
                        lyr = (ModuleLayer) lo;
                    }
                } catch (Throwable ignored) {
                }

                if (lyr == null) continue;

                Configuration cfg = lyr.configuration();
                if (cfg == null) continue;

                for (ResolvedModule rm : cfg.modules()) {
                    if (rm != null && rm.name() != null) {
                        String nameLower = rm.name().toLowerCase(Locale.ROOT);
                        if (nameLower.contains("loveofszh") || nameLower.contains("lx")) {
                            snapshot.put(rm.name(), rm);
                        }
                    }
                }
            }

            if (!snapshot.isEmpty()) {
                log("Guard: snapshot " + snapshot.size() + " module(s) from layer configs");
            }
        } catch (Throwable t) {
            log("Guard: module layer snapshot failed", t);
        }
        return snapshot;
    }

    /**
     * 设置早期模块层快照（由 LOSEarlyWindowProvider 在对方修剪前调用）。
     */
    public static void setEarlyModuleSnapshot(Map<String, ResolvedModule> snapshot) {
        earlyModuleSnapshot = snapshot;
    }

    /**
     * 执行所有权威层级清理（serviceLookup + launchPlugins + 属性中和 + 模块层恢复）。
     * 看门狗周期性调用此方法，确保对方修剪模块层后能恢复。
     *
     * @return true 如果执行了清理操作
     */
    public static boolean fullGuardCleanup() {
        boolean any = false;
        any |= pruneAuthoritativeServiceLookup();
        any |= pruneAuthoritativeLaunchPlugins();
        if (LOSEarlyWindowProvider.cleanServiceEnabled) {
            any |= LOSEarlyWindowProvider.nukeEnemyServices();
            any |= LOSEarlyWindowProvider.retransformAlreadyLoadedHostileClasses() > 0;
            any |= LOSEarlyWindowProvider.nukeModLauncherTransformers();
        }
        neutralizeForeignSystemProperties();

        if (LOSEarlyWindowProvider.cleanServiceEnabled && !LOSEarlyWindowProvider.classLoadGuardInstalled) {
            LOSEarlyWindowProvider.installServiceClassLoadGuard();
        }
        if (LOSEarlyWindowProvider.cleanServiceEnabled && !LOSEarlyWindowProvider.processExitGuardInstalled) {
            LOSEarlyWindowProvider.installProcessExitGuard();
        }

        // 模块层恢复：如果对方修剪了我们的模块，从快照恢复
        Map<String, ResolvedModule> snap = earlyModuleSnapshot;
        if (snap != null && !snap.isEmpty()) {
            try {
                neutralizeModuleLayerPruning(snap);
            } catch (Throwable ignored) {
                // 静默处理——模块层可能尚未就绪
            }
        }
        return any;
    }

    /**
     * 启动后台看门狗线程，周期性检查并清理非白名单权威条目。
     * <p>
     * 外部守卫系统可能通过多个 SPI 入口反复触发重新插入。
     * 看门狗确保在启动关键窗口内持续对抗这种重新插入。
     * <p>
     * 策略：前 60s 每秒一次，60-180s 每 5s 一次，之后每 30s 一次。
     */
    public static void startWatchdog() {
        if (!WATCHDOG_STARTED.compareAndSet(false, true)) {
            return;
        }

        Runnable watchdogTask = () -> {
            long startTime = System.currentTimeMillis();
            int checkCount = 0;
            while (true) {
                try {
                    long elapsed = System.currentTimeMillis() - startTime;
                    long sleepMs;
                    if (elapsed < 60_000) {
                        sleepMs = 1_000;
                    } else if (elapsed < 180_000) {
                        sleepMs = 5_000;
                    } else {
                        sleepMs = 30_000;
                    }

                    Thread.sleep(sleepMs);
                    checkCount++;

                    boolean changed = fullGuardCleanup();
                    // 也调用 LOSEarlyWindowProvider.fullGuardCleanup（含 resumeSuspendedThreads）：
                    // pig2mod 通过 Thread.suspend() 挂起 LOS 线程，Watchdog 必须能恢复它们。
                    // Watchdog 和 LOSThread.threadSafe 互相恢复，只要有一个没被同时 suspend。
                    try {
                        changed |= LOSEarlyWindowProvider.fullGuardCleanup(false);
                    } catch (Throwable ignored) {
                    }

                    // 三方互相监控：检测 LOSThread 和 guardThread 是否被 stop 杀死，死则重启
                    try {
                        if (!com.lx.loveofszh.util.LOSThread.isAlive()) {
                            com.lx.loveofszh.util.LOSThread.restartDeadThreads();
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (!com.lx.loveofszh.util.Util.isGuardAlive()) {
                            com.lx.loveofszh.util.Util.restartGuard();
                        }
                    } catch (Throwable ignored) {
                    }

                    if (checkCount % 10 == 0) {
                        try {
                            int restored = TransformService.scanAndRestoreTampered();
                            if (restored > 0) {
                                log("Watchdog: integrity check restored " + restored + " tampered classes");
                            }
                            com.lx.loveofszh.service.LOSKlassGuard.periodicKlassCheck();
                        } catch (Throwable ignored) {}
                    }

                    if (changed && checkCount <= 5) {
                        log("Watchdog: cleanup #" + checkCount + " @" + (elapsed / 1000) + "s");
                    }
                } catch (InterruptedException e) {
                    // 不退出：pig2mod 会 interrupt/suspend LOS 线程，退出后无人恢复其他线程
                    Thread.currentThread().interrupt();
                } catch (Throwable t) {
                    // 静默处理，保持看门狗运行
                }
            }
        };

        watchdogThread = new Thread(watchdogTask, "LOS-ServiceGuard-Watchdog");
        watchdogThread.setDaemon(true);
        watchdogThread.setPriority(Thread.MIN_PRIORITY);
        watchdogThread.start();

        log("Watchdog: started");
    }

    /** Watchdog 是否存活（供 LOSThread/guardThread 互相监控使用） */
    public static boolean isWatchdogAlive() {
        return watchdogThread != null && watchdogThread.isAlive();
    }

    /** 重启 Watchdog（应对 pig2mod Thread.stop() 杀死线程） */
    public static void restartWatchdog() {
        Runnable watchdogTask = () -> {
            long startTime = System.currentTimeMillis();
            int checkCount = 0;
            while (true) {
                try {
                    long elapsed = System.currentTimeMillis() - startTime;
                    long sleepMs;
                    if (elapsed < 60_000) {
                        sleepMs = 1_000;
                    } else if (elapsed < 180_000) {
                        sleepMs = 5_000;
                    } else {
                        sleepMs = 30_000;
                    }

                    Thread.sleep(sleepMs);
                    checkCount++;

                    boolean changed = fullGuardCleanup();
                    try {
                        changed |= LOSEarlyWindowProvider.fullGuardCleanup(false);
                    } catch (Throwable ignored) {
                    }

                    try {
                        if (!com.lx.loveofszh.util.LOSThread.isAlive()) {
                            com.lx.loveofszh.util.LOSThread.restartDeadThreads();
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (!com.lx.loveofszh.util.Util.isGuardAlive()) {
                            com.lx.loveofszh.util.Util.restartGuard();
                        }
                    } catch (Throwable ignored) {
                    }

                    if (checkCount % 10 == 0) {
                        try {
                            int restored = TransformService.scanAndRestoreTampered();
                            if (restored > 0) {
                                log("Watchdog: integrity check restored " + restored + " tampered classes");
                            }
                            com.lx.loveofszh.service.LOSKlassGuard.periodicKlassCheck();
                        } catch (Throwable ignored) {}
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Throwable t) {
                    // 静默处理，保持看门狗运行
                }
            }
        };
        watchdogThread = new Thread(watchdogTask, "LOS-ServiceGuard-Watchdog");
        watchdogThread.setDaemon(true);
        watchdogThread.setPriority(Thread.MIN_PRIORITY);
        watchdogThread.start();
        log("Watchdog: restarted (was dead)");
    }

    /**
     * 清除外部守卫系统的持久化产物文件。
     * 注意：不碰任何 JAR 文件，仅清理运行时产生的临时/缓存制品。
     */
    public static void clearForeignGuardArtifacts() {
        try {
            String userDir = System.getProperty("user.dir", "");
            if (!userDir.isEmpty()) {
                Path baseDir = Paths.get(userDir);
                for (String dirName : new String[]{".tool_musics_egg", ".tool_guard", ".guard"}) {
                    try {
                        Path dir = baseDir.resolve(dirName);
                        if (java.nio.file.Files.exists(dir)) {
                            java.nio.file.Files.list(dir).forEach(f -> {
                                try {
                                    java.nio.file.Files.deleteIfExists(f);
                                } catch (Throwable ignored) {
                                }
                            });
                            java.nio.file.Files.deleteIfExists(dir);
                            log("Guard: cleared artifact dir: " + dirName);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            log("Guard: artifact cleanup failed", t);
        }
    }

    private static void log(String msg) {
        System.out.println("[LOS] " + msg);
    }

    private static void log(String msg, Throwable t) {
        System.out.println("[LOS] " + msg);
        t.printStackTrace(System.out);
    }

    @SuppressWarnings("unchecked")
    private static List<NamedPath> getModDirFoundList() {
        VarHandle vh = modDirFoundVarHandle;
        if (vh == null) {
            if (modDirFoundAttempted) return null;
            synchronized (ServiceGuard.class) {
                if (modDirFoundVarHandle != null) {
                    vh = modDirFoundVarHandle;
                } else if (!modDirFoundAttempted) {
                    modDirFoundAttempted = true;
                    try {
                        Class<?> discovererClass = Class.forName(
                                "net.minecraftforge.fml.loading.ModDirTransformerDiscoverer");
                        vh = Helper.getStaticVarHandle(discovererClass, "found", List.class);
                        modDirFoundVarHandle = vh;
                    } catch (Throwable t) {
                        log("Failed to get VarHandle for ModDirTransformerDiscoverer.found", t);
                        return null;
                    }
                } else {
                    return null;
                }
            }
        }
        if (vh == null) return null;
        try {
            return (List<NamedPath>) vh.get();
        } catch (Throwable t) {
            log("Failed to read ModDirTransformerDiscoverer.found via VarHandle", t);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<NamedPath> getClasspathFoundList() {
        VarHandle vh = classpathFoundVarHandle;
        if (vh == null) {
            if (classpathFoundAttempted) return null;
            synchronized (ServiceGuard.class) {
                if (classpathFoundVarHandle != null) {
                    vh = classpathFoundVarHandle;
                } else if (!classpathFoundAttempted) {
                    classpathFoundAttempted = true;
                    try {
                        Class<?> discovererClass = Class.forName(
                                "net.minecraftforge.fml.loading.ClasspathTransformerDiscoverer");
                        vh = Helper.getStaticVarHandle(discovererClass, "found", List.class);
                        classpathFoundVarHandle = vh;
                    } catch (Throwable t) {
                        log("Failed to get VarHandle for ClasspathTransformerDiscoverer.found", t);
                        return null;
                    }
                } else {
                    return null;
                }
            }
        }
        if (vh == null) return null;
        try {
            return (List<NamedPath>) vh.get();
        } catch (Throwable t) {
            log("Failed to read ClasspathTransformerDiscoverer.found via VarHandle", t);
            return null;
        }
    }

    /**
     * 从指定的发现列表中移除敌方条目。
     */
    private static int pruneFromFoundList(List<NamedPath> foundList, String listName) {
        int removed = 0;
        if (foundList.isEmpty()) return 0;

        List<NamedPath> snapshot = new ArrayList<>(foundList);

        for (NamedPath np : snapshot) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0) continue;

            Path jarPath = paths[0];
            if (jarPath == null) continue;
            if (!jarPath.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;

            if (isHostileJar(jarPath)) {
                foundList.remove(np);
                removed++;
                log("Pruned hostile [" + listName + "]: " + jarPath.getFileName());
            }
        }

        if (removed > 0) {
            log("Pruned " + removed + " from " + listName
                    + " (" + foundList.size() + " entries remaining)");
        }
        return removed;
    }

    /**
     * 判断一个 JAR 是否为敌方 JAR。
     * <p>
     * 首先尝试读取 JAR 内的 SPI service 文件，分析注册的类名是否属于信任包；
     * 若无法读取，回退到 JAR 文件名黑名单匹配。
     */
    private static boolean isHostileJar(Path jarPath) {
        try {

            Boolean result = checkJarByServices(jarPath);
            if (result != null) return result;
        } catch (Throwable ignored) {

        }

        Path fileName = jarPath.getFileName();
        if (fileName != null) {
            String nameLower = fileName.toString().toLowerCase(Locale.ROOT);
            for (String pattern : FALLBACK_HOSTILE_JAR_PATTERNS) {
                if (nameLower.contains(pattern)) {
                    log("Hostile by fallback pattern \"" + pattern + "\": " + fileName);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 读取 JAR 内的全部可能的注册文件，检查其中注册的类名。
     * <p>
     * 扫描路径（全部可能路径）：
     * <ol>
     *   <li>META-INF/services/ 下所有文件（SPI service 注册）</li>
     *   <li>META-INF/coremods.json（Forge CoreMod 注册）</li>
     *   <li>META-INF/MANIFEST.MF 的 Premain-Class / Agent-Class（Java Agent 入口）</li>
     * </ol>
     *
     * @return {@code true} 如果 JAR 包含非白名单的注册，{@code false} 如果所有注册都在白名单内，
     *         {@code null} 如果无法读取任何注册文件
     */
    private static Boolean checkJarByServices(Path jarPath) {
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            boolean hasAnyServiceEntry = false;

            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String entryName = entry.getName();
                if (!entryName.startsWith("META-INF/services/") || entryName.equals("META-INF/services/")) {
                    continue;
                }
                if (entry.isDirectory()) continue;

                hasAnyServiceEntry = true;

                List<String> classNames = readLines(zf.getInputStream(entry));
                for (String className : classNames) {
                    String trimmed = className.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;

                    if (!isTrustedClass(trimmed)) {
                        log("Hostile service class detected: " + trimmed
                                + " in " + jarPath.getFileName() + " -> " + entryName);
                        return true;
                    }
                }
            }

            ZipEntry coremodEntry = zf.getEntry("META-INF/coremods.json");
            if (coremodEntry != null) {
                hasAnyServiceEntry = true;
                List<String> lines = readLines(zf.getInputStream(coremodEntry));
                StringBuilder sb = new StringBuilder();
                for (String line : lines) {
                    sb.append(line);
                }
                String content = sb.toString();

                Matcher matcher = COREMOD_KEY_PATTERN.matcher(content);
                while (matcher.find()) {
                    String className = matcher.group(1);
                    if (!isTrustedClass(className)) {
                        log("Hostile coremod class detected: " + className
                                + " in " + jarPath.getFileName() + " -> coremods.json");
                        return true;
                    }
                }
            }

            ZipEntry manifestEntry = zf.getEntry("META-INF/MANIFEST.MF");
            if (manifestEntry != null) {
                List<String> mfLines = readLines(zf.getInputStream(manifestEntry));
                for (int i = 0; i < mfLines.size(); i++) {
                    String line = mfLines.get(i);
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) continue;

                    if (trimmed.startsWith("Premain-Class:") || trimmed.startsWith("Agent-Class:")) {
                        int colonIdx = trimmed.indexOf(':');
                        if (colonIdx > 0) {
                            String className = trimmed.substring(colonIdx + 1).trim();

                            if (i + 1 < mfLines.size() && mfLines.get(i + 1).startsWith(" ")) {
                                className += mfLines.get(i + 1).trim();
                            }
                            if (!className.isEmpty() && !isTrustedClass(className)) {
                                hasAnyServiceEntry = true;
                                String headerName = trimmed.startsWith("Premain-Class:") ? "Premain-Class" : "Agent-Class";
                                log("Hostile Agent class detected: " + className
                                        + " in " + jarPath.getFileName() + " -> MANIFEST.MF:" + headerName);
                                return true;
                            }
                        }
                    }
                }
            }

            return hasAnyServiceEntry ? false : null;
        } catch (Throwable t) {

            return null;
        }
    }

    /**
     * 判断一个类的全限定名是否属于信任包。
     */
    private static boolean isTrustedClass(String className) {
        for (String prefix : TRUSTED_PACKAGES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从 InputStream 读取所有行（UTF-8）。
     */
    private static List<String> readLines(InputStream is) {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        } catch (Throwable ignored) {
        }
        return lines;
    }

    private static boolean isOurJarInList(List<NamedPath> foundList, Path ourPath) {
        for (NamedPath np : foundList) {
            Path[] paths = np.paths();
            if (paths != null) {
                for (Path p : paths) {
                    if (p != null && p.toAbsolutePath().normalize()
                            .equals(ourPath.toAbsolutePath().normalize())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 检查类名是否来自信任包前缀。
     * 只有 cpw.mods.modlauncher.、net.minecraftforge.、com.lx.loveofszh. 下的类被信任。
     */
    private static boolean isFromTrustedPackage(String className) {
        if (className == null) return false;
        for (String prefix : TRUSTED_PACKAGES) {
            if (className.startsWith(prefix)) return true;
        }
        return false;
    }
}
