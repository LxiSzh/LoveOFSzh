package com.lx.loveofszh.service;

import com.lx.loveofszh.service.LOSTrace;

import cpw.mods.modlauncher.Launcher;
import java.lang.instrument.Instrumentation;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.NamedPath;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;
import com.lx.loveofszh.core.LOSCore;
import org.spongepowered.asm.service.ServiceNotAvailableError;
import com.lx.loveofszh.bytecode.EnemyBytecode;


/**
 * 敌方驻留清除：ModLauncher 服务层（serviceLookup / serviceList / launchPlugins /
 * transformer store）、敌方线程、Instrumentation 与 JVMTI 通路，以及整轮清除的编排入口。
 *
 * <p>自 {@link LOSEarlyWindowProvider} 整族搬入（未改逻辑）。与 {@code ServiceGuard} 的分工：
 * 本类负责【清除】，{@code ServiceGuard} 负责【自愈与监控】；黑名单数据在 {@code LosBlacklist}，
 * 本类一律消费它的扫描结果，不自行硬编码敌方条目。
 *
 * <p>类初始化刻意不碰 MC 类：本类会在启动屏障期被 IWP 调用，静态块里引用 MC 类等于把
 * 类加载提前到启动头一分钟（详见 ServiceGuard.ensureProtectedClasses 的同一条教训）。
 */
public final class EnemyPurge {

    private EnemyPurge() {
    }

    private static void log(String msg) {
        LOSTrace.log(msg);
    }

    private static void log(String msg, Throwable t) {
        LOSTrace.log(msg, t);
    }

    // ==== 自 LOSEarlyWindowProvider 搬入（未改逻辑） ====

    public static final Set<String> FOREIGN_GUARD_PROPERTY_PREFIXES = Set.of(
            "tool.musics.egg.",
            "tool_guard.",
            "guardsystem.",
            "guard.system."
    );

    public static final AtomicBoolean AUTHORITATIVE_PRUNED = new AtomicBoolean(false);

    public static final AtomicBoolean PROPERTIES_NEUTRALIZED = new AtomicBoolean(false);

    public static volatile Instrumentation cachedInstrumentation;

    public static volatile boolean classLoadGuardInstalled;

    /**
     * 清除 Mixin 配置中的敌方条目。
     * 目标：MixinEnvironment 的 processors、configs、global.properties 中敌方条目；
     *       MixinConnector/launcher.handler 中的 mixin 资源配置。
     * 通用判定：类名不在 TRUSTED_PACKAGES 中即移除。
     */
    /**
     * MixinEnvironment 已损坏标志：一旦 <clinit> 失败，该类永久 errored，不再重试
     */
    private static volatile boolean mixinEnvironmentBroken = false;

    // native 层 vtable hook 是否启用（通过 JSNI 命令同步到 native）
    public static volatile boolean nativeAttackJvmtiActive = false;

    public static int pruneHostileTransformers() {
        int totalRemoved = 0;

        List<NamedPath> modDirList = Helper.getModDirFoundList();
        if (modDirList != null) {
            int r = EnemyPurge.pruneFromFoundList(modDirList, "ModDirTransformerDiscoverer.found");
            totalRemoved += r;
        }

        List<NamedPath> classpathList = Helper.getClasspathFoundList();
        if (classpathList != null) {
            int r = EnemyPurge.pruneFromFoundList(classpathList, "ClasspathTransformerDiscoverer.found");
            totalRemoved += r;
        }

        if (totalRemoved > 0) {
            log("Total pruned: " + totalRemoved + " hostile transformer(s) from all discoverer lists");
        }
        return totalRemoved;
    }

    public static int pruneFromFoundList(List<NamedPath> foundList, String listName) {
        int removed = 0;
        if (foundList.isEmpty()) return 0;

        List<NamedPath> snapshot = new ArrayList<>(foundList);

        for (NamedPath np : snapshot) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0) continue;

            Path jarPath = paths[0];
            if (jarPath == null) continue;
            if (!jarPath.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;

            if (LosBlacklist.isHostileJar(jarPath)) {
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

    @SuppressWarnings("unchecked")
    public static boolean pruneAuthoritativeServiceLookup() {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.pruneAuthoritativeServiceLookup", ignored);
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH != null) launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            Object tsh;
            if (NativeUnsafe.isAvailable()) {
                tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
            } else {
                VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                tsh = (tshVH != null) ? tshVH.get(launcher) : null;
            }
            if (tsh == null) return false;

            Object raw;
            if (NativeUnsafe.isAvailable()) {
                raw = NativeUnsafe.getObjectField(tsh, "serviceLookup");
            } else {
                java.lang.reflect.Field slField = tsh.getClass().getDeclaredField("serviceLookup");
                slField.setAccessible(true);
                raw = slField.get(tsh);
            }
            if (!(raw instanceof Map)) return false;

            Map<Object, Object> serviceLookup = (Map<Object, Object>) raw;

            // 【禁止原地改】这个 Map 会被主线程在 TransformingClassLoader 构造期
            // serviceLookup.values().forEach 迭代（computeModPatchingTransformerSources）。
            // 本方法有 4 个调用点，其中 TransformService 的 initialize/后台路径不在主线程——
            // 原地 remove/put 与主线程迭代竞争，必然 ConcurrentModificationException
            // （实测 TransformationServicesHandler.java:96，HashMap$Values.forEach）。
            // 改成复制-改-原子写回：迭代者要么看到旧 Map 要么看到新 Map，永远不会撞上中间态。
            Map<Object, Object> replacement = new LinkedHashMap<>(serviceLookup);

            boolean removed = false;
            for (Object key : new ArrayList<>(replacement.keySet())) {
                Object instance = replacement.get(key);
                if (instance != null) {
                    // 修复：TransformationServiceDecorator 的类名恒为 cpw.mods.*（可信），
                    // 必须解析其内部的真实 service 类名（net.rain.* 等敌方服务）。
                    String className = EnemyPurge.resolveInnerServiceClassName(instance);
                    String keyStr = String.valueOf(key).toLowerCase(Locale.ROOT).trim();
                    boolean keyHostile = keyStr.startsWith("!") || keyStr.contains("rain_glow")
                            || keyStr.contains("rain_loader") || keyStr.contains("down_steve");
                    if (keyHostile || !LosBlacklist.isFromTrustedPackage(className)) {
                        replacement.remove(key);
                        removed = true;
                        log("Authoritative: removed non-whitelisted transform service: "
                                + className + " (key=" + key + ")");
                    }
                }
            }

            boolean hasOurs = false;
            for (Object key : replacement.keySet()) {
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
                    replacement.put("0_loveofszh", ctor.newInstance());
                    log("Authoritative: re-inserted 0_loveofszh into serviceLookup");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.pruneAuthoritativeServiceLookup", ignored);
                }
            }

            // 原子写回。内容没变化就不动字段，避免无谓的引用替换。
            if (removed || replacement.size() != serviceLookup.size()) {
                Helper.writeField(tsh, "serviceLookup", java.util.Collections.unmodifiableMap(replacement));
            }

            EnemyPurge.AUTHORITATIVE_PRUNED.set(true);
            if (removed) {
                log("Authoritative: serviceLookup pruned (" + replacement.size() + " entries remaining)");
            }
            return removed;
        } catch (Throwable t) {
            log("Authoritative: serviceLookup prune failed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    public static boolean pruneAuthoritativeLaunchPlugins() {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.pruneAuthoritativeLaunchPlugins", ignored);
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH != null) launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            Object lpObj = null;
            String lpFieldName = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        lpObj = NativeUnsafe.getObjectField(launcher, fieldName);
                    } else {
                        VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                        if (vh != null) lpObj = vh.get(launcher);
                    }
                    if (lpObj != null) {
                        lpFieldName = fieldName;
                        break;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.pruneAuthoritativeLaunchPlugins", ignored);
                }
            }

            if (lpObj == null) return false;

            Object rawPlugins = lpObj;
            if (!(rawPlugins instanceof Map)) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        rawPlugins = NativeUnsafe.getObjectField(lpObj, "plugins");
                    } else {
                        java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                        pluginsField.setAccessible(true);
                        rawPlugins = pluginsField.get(lpObj);
                    }
                } catch (Throwable t) {
                    return false;
                }
            }

            if (!(rawPlugins instanceof Map)) return false;
            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;

            // 【禁止原地改】与 pruneAuthoritativeServiceLookup 同理：这个 Map 会被
            // 主线程在 TransformingClassLoader 构造期迭代，而本方法可能在后台线程跑，
            // 原地 remove 是 ConcurrentModificationException 的直接来源。
            // 复制-改-原子写回。
            Map<Object, Object> replacement = new LinkedHashMap<>(plugins);

            boolean removed = false;
            for (Object key : new ArrayList<>(replacement.keySet())) {
                Object instance = replacement.get(key);
                if (instance != null) {
                    String className = instance.getClass().getName();
                    // 保留 Mixin 相关 launch plugin（org.spongepowered.asm.* 或类名含 Mixin）
                    if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                            || className.startsWith("org.spongepowered.")) {
                        continue;
                    }
                    replacement.remove(key);
                    removed = true;
                    log("Authoritative: removed non-whitelisted launch plugin: "
                            + className + " (key=" + key + ")");
                }
            }

            if (removed) {
                // 写回正确的宿主：plugins 可能就是 launcher 的字段，也可能是 lpObj 的 "plugins" 字段
                if (rawPlugins == lpObj) {
                    Helper.writeField(launcher, lpFieldName, java.util.Collections.unmodifiableMap(replacement));
                } else {
                    Helper.writeField(lpObj, "plugins", java.util.Collections.unmodifiableMap(replacement));
                }
                log("Authoritative: launch plugins pruned (" + replacement.size()
                        + " entries remaining, source=" + lpFieldName + ")");
            }
            return removed;
        } catch (Throwable t) {
            log("Authoritative: launch plugins prune failed", t);
            return false;
        }
    }

    public static void neutralizeForeignSystemProperties() {
        if (!EnemyPurge.PROPERTIES_NEUTRALIZED.compareAndSet(false, true)) {
            return;
        }

        System.getProperties().stringPropertyNames().stream()
                .filter(key -> {
                    for (String prefix : EnemyPurge.FOREIGN_GUARD_PROPERTY_PREFIXES) {
                        if (key.startsWith(prefix)) return true;
                    }
                    return false;
                })
                .forEach(key -> System.setProperty(key, ""));

        for (String prefix : EnemyPurge.FOREIGN_GUARD_PROPERTY_PREFIXES) {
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

    public static boolean fullGuardCleanup() {
        return EnemyPurge.fullGuardCleanup(true);
    }

    public static boolean fullGuardCleanup(boolean aggressiveCleanup) {
        boolean any = false;
        // 所有"清除其他 Service"的操作统一受 LOSEarlyWindowProvider.cleanServiceEnabled 开关控制
        if (LOSEarlyWindowProvider.cleanServiceEnabled) {
            ServiceGuard.freezeServiceRegistry();
            any |= EnemyPurge.pruneAuthoritativeServiceLookup();
            any |= EnemyPurge.pruneAuthoritativeLaunchPlugins();
            any |= EnemyPurge.nukeEnemyServices();
            any |= EnemyPurge.pruneMixinConfig();
            any |= EnemyBytecode.nukeGlobalServiceLoaderCache();
            any |= EnemyBytecode.nukeTransformingClassLoaderCache();
            any |= EnemyBytecode.nukeModLauncherTransformerCache();
            any |= EnemyPurge.nukeInstrumentationTransformers();
            any |= EnemyBytecode.retransformAlreadyLoadedHostileClasses() > 0;
            EnemyPurge.neutralizeForeignSystemProperties();

            if (!EnemyPurge.classLoadGuardInstalled) {
                EnemyPurge.installServiceClassLoadGuard();
            }
            if (!LOSEarlyWindowProvider.processExitGuardInstalled) {
                LOSEarlyWindowProvider.installProcessExitGuard();
            }
        }
        // attack-jvmti 完全独立于 clean-service
        if (LOSEarlyWindowProvider.attackJvmtiEnabled) {
            any |= EnemyPurge.nukeInstrumentationImpl();
        }

        // EnemyBytecode.restoreTamperedClasses 仅还原 LOS 自身被篡改的类，属于自防御，不受 clean-service 控制
        if (aggressiveCleanup) {
            int restored = EnemyBytecode.restoreTamperedClasses();
            if (restored > 0) {
                any = true;
            }
        }
        return any;
    }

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
                                    LOSTrace.swallowed("LOSEarlyWindowProvider.clearForeignGuardArtifacts", ignored);
                                }
                            });
                            java.nio.file.Files.deleteIfExists(dir);
                            log("Guard: cleared artifact dir: " + dirName);
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSEarlyWindowProvider.clearForeignGuardArtifacts", ignored);
                    }
                }
            }
        } catch (Throwable t) {
            log("Guard: artifact cleanup failed", t);
        }
    }

    @SuppressWarnings("unchecked")
    public static boolean nukeEnemyServices() {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        boolean any = false;

        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeEnemyServices", ignored);
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH != null) launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            any |= EnemyPurge.nukeServiceLookup(launcher);
            any |= EnemyPurge.nukeLaunchPlugins(launcher);
            any |= EnemyPurge.nukeServiceList(launcher);
            any |= EnemyPurge.nukeInstrumentationTransformers();
            any |= EnemyPurge.nukeEnemyThreads();
        } catch (Throwable t) {
            log("nukeEnemyServices failed", t);
        }

        return any;
    }

    /**
     * 清除 Instrumentation 中非可信的 ClassFileTransformer（如敌方 mod 通过自我 attach 注册的 JVM 级 transformer）。
     * 通用判定：transformer 类不在 TRUSTED_PACKAGES 中即移除。
     */
    public static boolean nukeInstrumentationTransformers() {
        boolean any = false;
        try {
            java.lang.instrument.Instrumentation inst = EnemyPurge.getInstrumentationViaVM();
            if (inst == null) {
                inst = EnemyPurge.getInstrumentationFromEnemyCache();
            }
            if (inst == null) return false;

            Class<?> instImplClass = Class.forName("sun.instrument.InstrumentationImpl");
            // 攻击 JVMTI：清除两个 TransformerManager
            // mRetransfomableTransformerManager — 可 retransform 的 transformer
            // mTransformerManager — 普通 transformer（pig2mod 可能注册到这里）
            for (String managerFieldName : new String[]{"mRetransfomableTransformerManager", "mTransformerManager"}) {
                try {
                    Object manager;
                    if (NativeUnsafe.isAvailable()) {
                        manager = NativeUnsafe.getObjectField(inst, managerFieldName);
                    } else {
                        java.lang.reflect.Field managerField = instImplClass.getDeclaredField(managerFieldName);
                        managerField.setAccessible(true);
                        manager = managerField.get(inst);
                    }
                    if (manager == null) continue;

                    Object[] list;
                    if (NativeUnsafe.isAvailable()) {
                        list = (Object[]) NativeUnsafe.getObjectField(manager, "mTransformerList");
                    } else {
                        java.lang.reflect.Field listField = manager.getClass().getDeclaredField("mTransformerList");
                        listField.setAccessible(true);
                        list = (Object[]) listField.get(manager);
                    }
                    if (list == null) continue;

                    for (Object info : list) {
                        java.lang.instrument.ClassFileTransformer tf;
                        if (NativeUnsafe.isAvailable()) {
                            tf = (java.lang.instrument.ClassFileTransformer) NativeUnsafe.getObjectField(info, "mTransformer");
                        } else {
                            Class<?> transformerInfoClass = Class.forName("sun.instrument.TransformerManager$TransformerInfo");
                            java.lang.reflect.Field tfField = transformerInfoClass.getDeclaredField("mTransformer");
                            tfField.setAccessible(true);
                            tf = (java.lang.instrument.ClassFileTransformer) tfField.get(info);
                        }
                        if (tf == null) continue;
                        String className = tf.getClass().getName();
                        // 保留 Mixin 相关 ClassFileTransformer（org.spongepowered.asm.* 或类名含 Mixin）
                        if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                                || className.startsWith("org.spongepowered.")) {
                            continue;
                        }
                        boolean removed = inst.removeTransformer(tf);
                        if (removed) {
                            any = true;
                            log("Nuked Instrumentation [" + managerFieldName + "]: removed ClassFileTransformer " + className);
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeInstrumentationTransformers", ignored);
                }
            }
            // 兜底：复用 TransformService 的通用清除器——扫描
            // sun.instrument.InstrumentationImpl 静态实例表 + RainEarlyBootstrap.INST 等所有源，
            // 覆盖本方法 EnemyPurge.getInstrumentationViaVM() 拿不到敌方 agent 实例的情况
            // （downSteve_ReCode 的 11 个 CFLH transformer 即经此路径清除）。
            any |= TransformService.cleanupRegisteredTransformers();
        } catch (Throwable t) {
            log("nukeInstrumentationTransformers failed", t);
        }
        return any;
    }

    /**
     * 攻击 JVMTI：彻底瘫痪 InstrumentationImpl。
     * 直接置空 mTransformerManager 和 mRetransfomableTransformerManager 字段，
     * 让 pig2mod 的 addTransformer/retransformClasses/redefineClasses 调用全部失败。
     * LOS 不依赖 Instrumentation（直接用 JVMTI），所以这是安全的。
     * 受 attack-jvmti 开关控制（独立于 clean-service）。
     */
    public static boolean nukeInstrumentationImpl() {
        if (!LOSEarlyWindowProvider.attackJvmtiEnabled) return false;
        boolean any = false;
        try {
            java.lang.instrument.Instrumentation inst = EnemyPurge.getInstrumentationViaVM();
            if (inst == null) {
                inst = EnemyPurge.getInstrumentationFromEnemyCache();
            }
            if (inst == null) return false;

            Class<?> instImplClass = Class.forName("sun.instrument.InstrumentationImpl");
            // 直接置空两个 TransformerManager
            // 优先 NativeUnsafe（绕过 Java 层反射拦截），原版反射作为 fallback
            for (String fieldName : new String[]{"mTransformerManager", "mRetransfomableTransformerManager"}) {
                try {
                    Object current;
                    if (NativeUnsafe.isAvailable()) {
                        current = NativeUnsafe.getObjectField(inst, fieldName);
                    } else {
                        java.lang.reflect.Field f = instImplClass.getDeclaredField(fieldName);
                        f.setAccessible(true);
                        current = f.get(inst);
                    }
                    if (current != null) {
                        if (NativeUnsafe.isAvailable()) {
                            NativeUnsafe.putObjectField(inst, fieldName, null);
                        } else {
                            java.lang.reflect.Field f = instImplClass.getDeclaredField(fieldName);
                            f.setAccessible(true);
                            f.set(inst, null);
                        }
                        any = true;
                        log("Nuked InstrumentationImpl." + fieldName + " = null");
                    }
                } catch (NoSuchFieldException ignored) {
                    LOSTrace.swallowed("EnemyPurge.nukeInstrumentationImpl", ignored);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeInstrumentationImpl", ignored);
                }
            }
        } catch (Throwable t) {
            log("nukeInstrumentationImpl failed", t);
        }
        return any;
    }

    /**
     * 攻击 JVMTI 入口：执行所有 attack-jvmti 相关操作。
     * 独立于 clean-service，受 attack-jvmti 开关控制。
     * 包括：瘫痪 InstrumentationImpl + 同步 native vtable hook 开关。
     */
    public static boolean attackJvmti() {
        if (!LOSEarlyWindowProvider.attackJvmtiEnabled) return false;
        boolean any = false;
        try {
            // 1. Java 层：瘫痪 InstrumentationImpl
            any |= EnemyPurge.nukeInstrumentationImpl();
            // 2. Native 层：同步 vtable hook 开关（确保 hook 已安装）
            if (!EnemyPurge.nativeAttackJvmtiActive) {
                try {
                    Object r = JSNI.request("SetAttackJvmti", Boolean.TRUE);
                    if (r instanceof Boolean && (Boolean) r) {
                        EnemyPurge.nativeAttackJvmtiActive = true;
                        any = true;
                        log("attack-jvmti: native vtable hook activated");
                    }
                } catch (Throwable t) {
                    log("attack-jvmti: failed to activate native hook", t);
                }
            }
        } catch (Throwable t) {
            log("attackJvmti failed", t);
        }
        return any;
    }

    /**
     * 从敌方 mod 的静态字段中读取 Instrumentation（敌方可能通过自我 attach 获取）。
     * 通用扫描：遍历已加载类，查找 Instrumentation 类型的静态字段。
     */
    /**
     * 从敌方 agent 缓存读取 Instrumentation。
     * 已知目标（实测本环境）：
     * - kakiku.pig2mod 系：gKeisou / gKeisouAgentMain / gInstrumentation / instrumentation
     * - supersteve 系（SSAgt）：plz.lizi.supersteve.power.Agt 的 private static
     * volatile Instrumentation INST（javap 实测字段名，随 6.8.10sp 发行）
     * <p>
     * 跨加载器：敌方 mod 在 TRANSFORMER 层独立 ModuleClassLoader，LOS 按名不可见——
     * 遍历所有线程的类加载器（敌方线程的类由敌方加载器定义）逐个尝试。
     * 用途：仅供 attack-jvmti 的 nuke 流程定位敌方实例（瘫痪用），不再用于
     * 获取自用 Instrumentation（agent 路径已整体弃用）。
     */
    private static java.lang.instrument.Instrumentation getInstrumentationFromEnemyCache() {
        // 类名 -> 候选字段名（字段优先，不执行敌方代码）
        // 注意：本扫描的消费者是 attack-jvmti 的 nuke 流程（瘫痪敌方 Instrumentation）。
        // supersteve（plz.lizi）已转友方，绝不能出现在这里——否则 nuke 会误瘫痪 SS 的 agent。
        // 早期"偷敌方实例"路线已随 agent 路径整体弃用，此列表只保留真敌方。
        String[][] knownHolders = {
                {"kakiku.pig2mod.xform.MyLib2", "gKeisou", "gKeisouAgentMain", "gInstrumentation", "instrumentation"},
                {"kakiku.MyAgent", "gKeisou", "gKeisouAgentMain", "gInstrumentation", "instrumentation"},
        };
        java.util.Set<ClassLoader> tried = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        // 1) 自身/系统/引导加载器直扫
        for (ClassLoader cl : new ClassLoader[]{
                LOSEarlyWindowProvider.class.getClassLoader(),
                Helper.systemLoader(),
                null}) {
            if (cl != null && !tried.add(cl)) continue;
            java.lang.instrument.Instrumentation found = EnemyPurge.scanHolders(knownHolders, cl);
            if (found != null) return found;
        }
        // 2) 跨加载器：遍历所有线程的类加载器（SSThread 等敌方线程的类由敌方加载器定义）
        try {
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                ClassLoader cl = t.getClass().getClassLoader();
                if (cl == null || !tried.add(cl)) continue;
                java.lang.instrument.Instrumentation found = EnemyPurge.scanHolders(knownHolders, cl);
                if (found != null) return found;
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSEarlyWindowProvider.getInstrumentationFromEnemyCache", ignored);
        }
        return null;
    }

    /**
     * 在指定类加载器上扫描已知敌方 holder 类，读取 Instrumentation 静态字段。
     */
    private static java.lang.instrument.Instrumentation scanHolders(String[][] knownHolders, ClassLoader cl) {
        for (String[] row : knownHolders) {
            try {
                Class<?> cls = Class.forName(row[0], false, cl);
                for (int i = 1; i < row.length; i++) {
                    try {
                        // 静态字段读值 native 优先，反射兜底
                        Object val = null;
                        if (NativeUnsafe.isAvailable()) {
                            val = NativeUnsafe.getObjectStaticField(cls, row[i]);
                        }
                        if (val == null) {
                            java.lang.reflect.Field f = cls.getDeclaredField(row[i]);
                            f.setAccessible(true);
                            val = f.get(null);
                        }
                        if (val instanceof java.lang.instrument.Instrumentation) {
                            return (java.lang.instrument.Instrumentation) val;
                        }
                    } catch (NoSuchFieldException ignored) {
                        LOSTrace.swallowed("EnemyPurge.scanHolders", ignored);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.scanHolders", ignored);
            }
        }
        return null;
    }

    private static java.lang.instrument.Instrumentation getInstrumentationViaVM() {
        try {
            Class<?> vmClass = Class.forName("jdk.internal.misc.VM");
            java.lang.reflect.Method m = vmClass.getDeclaredMethod("getInstrumentation");
            m.setAccessible(true);
            Object inst = m.invoke(null);
            if (inst instanceof java.lang.instrument.Instrumentation) {
                return (java.lang.instrument.Instrumentation) inst;
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSEarlyWindowProvider.getInstrumentationViaVM", ignored);
        }
        return null;
    }

    /**
     * 终止敌方 mod 的线程（包括 killer 线程、EventBus 攻击线程等）。
     * 通用判定：线程类或栈帧类不在 TRUSTED_PACKAGES 中即视为敌方线程。
     * 同时 resume 被敌方 suspend 的线程。
     *
     * <p>注意：只使用 interrupt()，不使用 stop()（stop 会导致锁未释放、状态不一致）。
     * 只针对线程类本身属于敌方的线程（避免误杀 Forge/Minecraft 工作线程）。
     */
    public static boolean nukeEnemyThreads() {
        boolean any = false;
        try {
            // 遍历所有线程，只针对线程类本身属于敌方的线程
            for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                if (t == null || t == Thread.currentThread()) continue;
                String tclassName = t.getClass().getName();
                // 可信线程类 — 跳过
                if (LosBlacklist.isFromTrustedPackage(tclassName)) continue;
                if (ServiceGuard.isSystemThreadClass(tclassName)) continue;

                // 线程类本身属于敌方 — interrupt（不 stop）
                log("Nuking enemy thread: " + t.getName() + " (" + tclassName + ")");
                try {
                    t.interrupt();
                    any = true;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeEnemyThreads", ignored);
                }
            }

            // resume 被敌方 suspend 的线程
            any |= EnemyPurge.resumeSuspendedThreads();
        } catch (Throwable t) {
            log("nukeEnemyThreads failed", t);
        }
        return any;
    }

    /**
     * 通用扫描：查找敌方 mod 中存储被 suspend 线程 ID 的 Set 字段，并 resume 这些线程。
     * 已知的敌方字段名：gStoppedThreadIDs, stoppedThreads, suspendedThreads 等。
     */
    @SuppressWarnings("unchecked")
    private static boolean resumeSuspendedThreads() {
        boolean any = false;
        try {
            String[] suspectClasses = {"kakiku.pig2mod.xform.MyLib2"};
            String[] suspectFields = {"gStoppedThreadIDs", "stoppedThreads", "suspendedThreads"};
            for (String clsName : suspectClasses) {
                try {
                    Class<?> cls = Class.forName(clsName, false, LOSEarlyWindowProvider.class.getClassLoader());
                    for (String fieldName : suspectFields) {
                        try {
                            java.lang.reflect.Field f = cls.getDeclaredField(fieldName);
                            f.setAccessible(true);
                            Object val = f.get(null);
                            if (val instanceof Set) {
                                Set<Object> stoppedIds = (Set<Object>) val;
                                if (stoppedIds.isEmpty()) continue;
                                int resumed = 0;
                                for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                                    if (stoppedIds.contains(t.getId()) || stoppedIds.contains(t)) {
                                        try {
                                            t.resume();
                                            resumed++;
                                        } catch (Throwable ignored) {
                                            LOSTrace.swallowed("LOSEarlyWindowProvider.resumeSuspendedThreads", ignored);
                                        }
                                    }
                                }
                                stoppedIds.clear();
                                if (resumed > 0) {
                                    log("Resumed " + resumed + " threads from " + clsName + "." + fieldName);
                                    any = true;
                                }
                            }
                        } catch (NoSuchFieldException ignored) {
                            LOSTrace.swallowed("EnemyPurge.resumeSuspendedThreads", ignored);
                        }
                    }
                } catch (ClassNotFoundException ignored) {
                    LOSTrace.swallowed("EnemyPurge.resumeSuspendedThreads", ignored);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSEarlyWindowProvider.resumeSuspendedThreads", ignored);
        }
        return any;
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeServiceLookup(Object launcher) {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object tsh;
            if (NativeUnsafe.isAvailable()) {
                tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
            } else {
                VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                tsh = (tshVH != null) ? tshVH.get(launcher) : null;
            }
            if (tsh == null) return false;

            Object raw;
            if (NativeUnsafe.isAvailable()) {
                raw = NativeUnsafe.getObjectField(tsh, "serviceLookup");
            } else {
                java.lang.reflect.Field slField = tsh.getClass().getDeclaredField("serviceLookup");
                slField.setAccessible(true);
                raw = slField.get(tsh);
            }
            if (!(raw instanceof Map)) return false;

            Map<Object, Object> serviceLookup = (Map<Object, Object>) raw;

            boolean removed = false;
            for (Object key : new ArrayList<>(serviceLookup.keySet())) {
                Object instance = serviceLookup.get(key);
                if (instance == null) continue;

                String className = EnemyPurge.resolveInnerServiceClassName(instance);
                // 保留 Mixin 相关 transformation service（org.spongepowered.asm.* 或类名含 Mixin）
                if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                Object noOp = EnemyPurge.createNoOpServiceProxy(className);
                if (noOp != null) {
                    serviceLookup.put(key, noOp);
                    log("Nuked serviceLookup: replaced " + className + " (key=" + key + ") with no-op proxy");
                } else {
                    serviceLookup.remove(key);
                    log("Nuked serviceLookup: removed " + className + " (key=" + key + ")");
                }
                removed = true;
            }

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
                    log("Nuked serviceLookup: re-inserted 0_loveofszh");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeServiceLookup", ignored);
                }
            }

            return removed;
        } catch (Throwable t) {
            log("nukeServiceLookup failed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeLaunchPlugins(Object launcher) {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object lpObj = null;
            VarHandle lpVH = null;
            String lpFieldName = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        lpObj = NativeUnsafe.getObjectField(launcher, fieldName);
                    } else {
                        VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                        if (vh != null) lpObj = vh.get(launcher);
                    }
                    if (lpObj != null) {
                        lpFieldName = fieldName;
                        if (!NativeUnsafe.isAvailable()) {
                            lpVH = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                        }
                        break;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeLaunchPlugins", ignored);
                }
            }

            if (lpObj == null) return false;

            // 检测 launchPlugins 是否被替换为非标准 LaunchPluginHandler 子类（如 pig2mod MyLaunchPluginHandler）
            // 如果是，需要替换回标准 LaunchPluginHandler，否则 pig2mod 会在每次调用时重新注入 pig2xform
            Class<?> lpClass = lpObj.getClass();
            String lpClassName = lpClass.getName();
            boolean isReplacedHandler = !lpClassName.equals("cpw.mods.modlauncher.LaunchPluginHandler")
                    && !lpClassName.startsWith("java.")
                    && !lpClassName.startsWith("com.sun.")
                    && !LosBlacklist.isFromTrustedPackage(lpClassName);

            if (isReplacedHandler) {
                log("Nuked launchPlugins: detected replaced LaunchPluginHandler: " + lpClassName
                        + " — replacing with standard LaunchPluginHandler");
                try {
                    // 尝试创建标准 LaunchPluginHandler 实例
                    Class<?> lphClass = Class.forName("cpw.mods.modlauncher.LaunchPluginHandler");
                    Object newLph = null;
                    try {
                        newLph = sun.misc.Unsafe.class.getDeclaredField("theUnsafe") != null
                                ? EnemyPurge.unsafeAllocateInstance(lphClass)
                                : null;
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSEarlyWindowProvider.nukeLaunchPlugins", ignored);
                    }

                    if (newLph != null) {
                        // 从原 handler 复制 plugins Map（过滤掉非可信的）
                        Object oldPlugins;
                        if (NativeUnsafe.isAvailable()) {
                            oldPlugins = NativeUnsafe.getObjectField(lpObj, "plugins");
                        } else {
                            java.lang.reflect.Field oldPluginsField = lpClass.getDeclaredField("plugins");
                            oldPluginsField.setAccessible(true);
                            oldPlugins = oldPluginsField.get(lpObj);
                        }

                        Map<Object, Object> newPlugins = new java.util.HashMap<>();
                        if (oldPlugins instanceof Map) {
                            for (Object key : ((Map<Object, Object>) oldPlugins).keySet()) {
                                Object instance = ((Map<Object, Object>) oldPlugins).get(key);
                                if (instance == null) continue;
                                String className = instance.getClass().getName();
                                if (LosBlacklist.isFromTrustedPackage(className) || className.startsWith("com.sun.")) {
                                    newPlugins.put(key, instance);
                                } else {
                                    log("Nuked launchPlugins: dropped " + className + " (key=" + key + ") during handler replacement");
                                }
                            }
                        }
                        // 写入 newLph.plugins
                        if (NativeUnsafe.isAvailable()) {
                            NativeUnsafe.putObjectField(newLph, "plugins", newPlugins);
                        } else {
                            java.lang.reflect.Field newPluginsField = lphClass.getDeclaredField("plugins");
                            newPluginsField.setAccessible(true);
                            newPluginsField.set(newLph, newPlugins);
                        }

                        // 替换 Launcher.launchPlugins
                        if (NativeUnsafe.isAvailable()) {
                            NativeUnsafe.putObjectField(launcher, lpFieldName, newLph);
                        } else {
                            lpVH.set(launcher, newLph);
                        }
                        log("Nuked launchPlugins: replaced " + lpClassName + " with standard LaunchPluginHandler"
                                + " (plugins=" + newPlugins.size() + " entries)");
                        return true;
                    }
                } catch (Throwable t) {
                    log("Nuked launchPlugins: handler replacement failed, falling back to map cleanup", t);
                }
            }

            Object rawPlugins = lpObj;
            if (!(rawPlugins instanceof Map)) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        rawPlugins = NativeUnsafe.getObjectField(lpObj, "plugins");
                    } else {
                        java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                        pluginsField.setAccessible(true);
                        rawPlugins = pluginsField.get(lpObj);
                    }
                } catch (Throwable t) {
                    return false;
                }
            }

            if (!(rawPlugins instanceof Map)) return false;
            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;

            boolean removed = false;
            for (Object key : new ArrayList<>(plugins.keySet())) {
                Object instance = plugins.get(key);
                if (instance == null) continue;

                String className = instance.getClass().getName();
                // 关键：保留 Mixin 相关 launch plugin（org.spongepowered.asm.* 或类名含 Mixin）
                if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                {
                    // 直接 remove，不用 put（pig2mod MyLaunchPluginsMap.put 会拒绝我方 proxy）
                    // 用 HashMap.remove 方法绕过 MyLaunchPluginsMap 的 put 拦截
                    try {
                        plugins.remove(key);
                        log("Nuked launchPlugins: removed " + className + " (key=" + key + ")");
                        removed = true;
                    } catch (Throwable t) {
                        // 如果 remove 失败，用反射清空 value
                        try {
                            Map<Object, Object> innerMap;
                            if (NativeUnsafe.isAvailable()) {
                                innerMap = (Map<Object, Object>) NativeUnsafe.getObjectField(lpObj, "plugins");
                            } else {
                                java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                                pluginsField.setAccessible(true);
                                innerMap = (Map<Object, Object>) pluginsField.get(lpObj);
                            }
                            if (innerMap instanceof java.util.HashMap) {
                                // 直接操作底层 HashMap
                                java.lang.reflect.Method removeMethod = java.util.HashMap.class.getDeclaredMethod("remove", Object.class);
                                removeMethod.invoke(innerMap, key);
                                log("Nuked launchPlugins: force-removed " + className + " (key=" + key + ") via HashMap.remove");
                                removed = true;
                            }
                        } catch (Throwable t2) {
                            log("Nuked launchPlugins: failed to remove " + className, t2);
                        }
                    }
                }
            }

            return removed;
        } catch (Throwable t) {
            log("nukeLaunchPlugins failed", t);
            return false;
        }
    }

    /**
     * 通过 Unsafe.allocateInstance 创建实例（跳过构造函数）。
     */
    private static Object unsafeAllocateInstance(Class<?> clazz) throws Throwable {
        // 走共享入口：native 优先取 theUnsafe，其次 trusted VarHandle，全仓复用同一份缓存。
        // 这里原先每次现用 Java 反射取 —— 那正是对方 hook setAccessible 就能拦到的面。
        sun.misc.Unsafe unsafe = com.lx.loveofszh.bytecode.Helper.getUnsafeInstance();
        if (unsafe == null) throw new IllegalStateException("Unsafe unavailable");
        return unsafe.allocateInstance(clazz);
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeServiceList(Object launcher) {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object tsh;
            if (NativeUnsafe.isAvailable()) {
                tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
            } else {
                VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                tsh = (tshVH != null) ? tshVH.get(launcher) : null;
            }
            if (tsh == null) return false;

            Object raw = null;
            for (String fieldName : new String[]{"serviceList", "services"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        raw = NativeUnsafe.getObjectField(tsh, fieldName);
                    } else {
                        java.lang.reflect.Field slField = tsh.getClass().getDeclaredField(fieldName);
                        slField.setAccessible(true);
                        raw = slField.get(tsh);
                    }
                    if (raw != null) break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeServiceList", ignored);
                }
            }
            if (!(raw instanceof List)) return false;

            List<Object> serviceList = (List<Object>) raw;
            boolean removed = false;

            for (int i = 0; i < serviceList.size(); i++) {
                Object entry = serviceList.get(i);
                if (entry == null) continue;

                String className = entry.getClass().getName();
                // 保留 Mixin 相关 transformation service（org.spongepowered.asm.* 或类名含 Mixin）
                if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                Object noOp = EnemyPurge.createNoOpServiceProxy(className);
                if (noOp != null) {
                    serviceList.set(i, noOp);
                    log("Nuked serviceList[" + i + "]: replaced " + className + " with no-op proxy");
                } else {
                    serviceList.set(i, EnemyPurge.createStubService());
                    log("Nuked serviceList[" + i + "]: stubbed " + className);
                }
                removed = true;
            }

            return removed;
        } catch (Throwable t) {
            log("nukeServiceList failed", t);
            return false;
        }
    }

    private static Object createNoOpServiceProxy(String originalClassName) {
        try {
            Class<?> serviceInterface = Class.forName("cpw.mods.modlauncher.api.ITransformationService");
            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            return java.lang.reflect.Proxy.newProxyInstance(cl,
                    new Class[]{serviceInterface},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "name":
                                return "0_nuked_" + originalClassName.replace('.', '_');
                            case "initialize":
                                return null;
                            case "onLoad":
                                return null;
                            case "transformers":
                                return java.util.Collections.emptyList();
                            default:
                                return null;
                        }
                    });
        } catch (Throwable t) {
            log("createNoOpServiceProxy failed for " + originalClassName, t);
            return null;
        }
    }

    private static Object createNoOpLaunchPluginProxy(String originalClassName) {
        try {
            Class<?> pluginInterface = Class.forName("cpw.mods.modlauncher.serviceapi.ILaunchPluginService");
            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            return java.lang.reflect.Proxy.newProxyInstance(cl,
                    new Class[]{pluginInterface},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "name":
                                return "0_nuked_" + originalClassName.replace('.', '_');
                            case "handlesClass":
                                return java.util.EnumSet.noneOf(
                                        (Class<Enum>) Class.forName("cpw.mods.modlauncher.serviceapi.ILaunchPluginService$Phase"));
                            case "processClassWithFlags":
                                return 0;
                            default:
                                return null;
                        }
                    });
        } catch (Throwable t) {
            log("createNoOpLaunchPluginProxy failed for " + originalClassName, t);
            return null;
        }
    }

    private static Object createStubService() {
        try {
            Class<?> serviceInterface = Class.forName("cpw.mods.modlauncher.api.ITransformationService");
            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            return java.lang.reflect.Proxy.newProxyInstance(cl,
                    new Class[]{serviceInterface},
                    (proxy, method, args) -> {
                        if ("name".equals(method.getName())) return "0_stub";
                        if ("transformers".equals(method.getName())) return java.util.Collections.emptyList();
                        return null;
                    });
        } catch (Throwable t) {
            return null;
        }
    }

    public static void installServiceClassLoadGuard() {
        if (EnemyPurge.classLoadGuardInstalled) return;
        if (!LOSEarlyWindowProvider.kgDllEarlyLoaded) {
            log("DLL not loaded, cannot install ClassLoadGuard (will retry later)");
            return;
        }

        try {
            JSNI.request("ClassLoadHook", LOSCore.class, "loadClass");
            EnemyPurge.classLoadGuardInstalled = true;
            log("ClassLoadGuard installed via LOSCore.loadClass for " + LosBlacklist.HOSTILE_SERVICE_CLASSES.size() + " hostile service classes");
        } catch (Throwable t) {
            log("ClassLoadGuard install failed", t);
        }
    }

    /**
     * 解析 ModLauncher TransformationServiceDecorator 内部的真实 service 类名。
     * 装饰器类名恒为 cpw.mods.modlauncher.TransformationServiceDecorator（可信），
     * 直接按装饰器类名判定会放过 net.rain.* 等敌方 transformation service。
     */
    public static String resolveInnerServiceClassName(Object instance) {
        if (instance == null) return null;
        if (instance instanceof cpw.mods.modlauncher.api.ITransformationService) {
            return instance.getClass().getName();
        }
        String[] fieldNames = {"service", "delegate", "target", "wrapped"};
        for (String fn : fieldNames) {
            try {
                if (NativeUnsafe.isAvailable()) {
                    Object inner = NativeUnsafe.getObjectField(instance, fn);
                    if (inner != null) return inner.getClass().getName();
                } else {
                    sun.misc.Unsafe u = Helper.getUnsafeInstance();
                    if (u != null) {
                        java.lang.reflect.Field f = instance.getClass().getDeclaredField(fn);
                        Object inner = u.getObject(instance, u.objectFieldOffset(f));
                        if (inner != null) return inner.getClass().getName();
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.resolveInnerServiceClassName", ignored);
            }
        }
        return instance.getClass().getName();
    }

    /**
     * 判断缓存 key 是否安全（应保留，不清除）。
     * 保留 LOS + Mixin 修改过的类（net.minecraft. + org.spongepowered. + cpw.mods.），
     * 避免清除这些类缓存后 Mixin 钩子丢失。
     */
    public static boolean isCacheKeySafe(String k) {
        if (k == null) return false;
        return k.startsWith("com.lx.") || k.startsWith("com/lx/")
                || k.startsWith("net.minecraft.") || k.startsWith("net/minecraft/")
                || k.startsWith("org.spongepowered.") || k.startsWith("org/spongepowered/")
                || k.startsWith("cpw.mods.") || k.startsWith("cpw/mods/");
    }

    /**
     * 判断 Mixin 配置是否为已知的敌方配置。
     * 安全策略：只移除明确已知的敌方 Mixin 配置，保留所有其他配置（包括 Forge/其他 mod 的）。
     * 避免移除非敌方配置导致 Mixin 框架状态混乱、已应用的 Mixin 钩子丢失。
     */
    private static boolean isHostileMixinConfig(String configName, String configPackage) {
        if (configName == null && configPackage == null) return false;
        String name = configName != null ? configName.toLowerCase(Locale.ROOT) : "";
        String pkg = configPackage != null ? configPackage.toLowerCase(Locale.ROOT) : "";
        // 已知的敌方 Mixin 配置名/包名关键词
        return name.contains("pig2") || name.contains("kakiku")
                || name.contains("eop") || name.contains("endofplz")
                || name.contains("tool_musics_egg") || name.contains("tool_guard")
                || name.contains("rain") || name.contains("down_steve")
                || pkg.contains("pig2") || pkg.contains("kakiku")
                || pkg.contains("eop") || pkg.contains("endofplz")
                || pkg.contains("tool_musics_egg") || pkg.contains("tool_guard")
                || pkg.contains("rain") || pkg.contains("down_steve");
    }

    @SuppressWarnings("unchecked")
    public static boolean pruneMixinConfig() {
        // 防护 1：MixinEnvironment 类已进入 errored 状态（<clinit> 曾失败），任何访问都会抛 NoClassDefFoundError
        if (EnemyPurge.mixinEnvironmentBroken) return false;
        // 防护 2：用 Unsafe.shouldBeInitialized 检查 MixinEnvironment 是否已被主线程成功初始化
        // 如果尚未初始化（返回 true），绝对不能调用 getCurrentEnvironment() — 否则会在当前线程
        // （可能是后台 watchdog/LOSThread 线程）首次触发 <clinit>，此时 Mixin 服务可能未就绪，
        // 导致 <clinit> 抛 ServiceNotAvailableError，永久性破坏 MixinEnvironment 类（JVM 规范：
        // <clinit> 抛 Error 后类进入 errored 状态，不可恢复）
        try {
            Class<?> envClass = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment", false,
                    LOSEarlyWindowProvider.class.getClassLoader());
            // 获取 Unsafe 实例（LOS 白名单内，不会被 anti-unsafe 拦截）
            java.lang.reflect.Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
            if (unsafe.shouldBeInitialized(envClass)) {
                // MixinEnvironment 尚未被主线程初始化 — 跳过，等待主线程在正确时机安全初始化
                return false;
            }
        } catch (Throwable t) {
            // 无法判断初始化状态，安全起见跳过
            return false;
        }
        boolean any = false;
        try {
            // 1. 清除 MixinEnvironment 的 processors（如果存在敌方 IMixinProcessor）
            try {
                Class<?> envClass = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment", false,
                        LOSEarlyWindowProvider.class.getClassLoader());
                Object env;
                // 优先 NativeUnsafe 调用静态方法，原版反射作为 fallback
                if (NativeUnsafe.isAvailable()) {
                    env = NativeUnsafe.invokeStatic(envClass, "getCurrentEnvironment",
                            NativeUnsafe.sig(envClass), null);
                } else {
                    java.lang.reflect.Method me = envClass.getDeclaredMethod("getCurrentEnvironment");
                    me.setAccessible(true);
                    env = me.invoke(null);
                }
                if (env != null) {
                    // 获取 processors 字段（List<IMixinProcessor>）
                    try {
                        Object procsObj;
                        if (NativeUnsafe.isAvailable()) {
                            procsObj = NativeUnsafe.getObjectField(env, "processors");
                        } else {
                            java.lang.reflect.Field pField = envClass.getDeclaredField("processors");
                            pField.setAccessible(true);
                            procsObj = pField.get(env);
                        }
                        @SuppressWarnings("unchecked")
                        List<Object> procs = (List<Object>) procsObj;
                        if (procs != null) {
                            for (int i = procs.size() - 1; i >= 0; i--) {
                                Object p = procs.get(i);
                                if (p == null) continue;
                                String cn = p.getClass().getName();
                                if (!LosBlacklist.isFromTrustedPackage(cn) && !cn.startsWith("org.spongepowered.")) {
                                    procs.remove(i);
                                    log("Nuked Mixin processor: " + cn);
                                    any = true;
                                }
                            }
                        }
                    } catch (NoSuchFieldException ignored) {
                        LOSTrace.swallowed("EnemyPurge.pruneMixinConfig", ignored);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
            }

            // 2. 清除 MixinProcessor 的 configs 和 pendingConfigs（List<MixinConfig>）
            // 访问链路: MixinEnvironment.getCurrentEnvironment() -> getActiveTransformer()
            //          -> MixinTransformer.processor -> MixinProcessor.configs/pendingConfigs
            try {
                Class<?> envClass = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment", false,
                        LOSEarlyWindowProvider.class.getClassLoader());
                Object env;
                if (NativeUnsafe.isAvailable()) {
                    env = NativeUnsafe.invokeStatic(envClass, "getCurrentEnvironment",
                            NativeUnsafe.sig(envClass), null);
                } else {
                    java.lang.reflect.Method me = envClass.getDeclaredMethod("getCurrentEnvironment");
                    me.setAccessible(true);
                    env = me.invoke(null);
                }
                if (env != null) {
                    // getActiveTransformer() 返回 MixinTransformer 实例
                    Object transformer;
                    if (NativeUnsafe.isAvailable()) {
                        transformer = NativeUnsafe.invokeMethod(env, "getActiveTransformer",
                                NativeUnsafe.sig(envClass), null);
                    } else {
                        java.lang.reflect.Method getTransformer = envClass.getDeclaredMethod("getActiveTransformer");
                        getTransformer.setAccessible(true);
                        transformer = getTransformer.invoke(env);
                    }
                    if (transformer != null) {
                        Class<?> transformerClass = transformer.getClass(); // MixinTransformer
                        try {
                            Object processor;
                            if (NativeUnsafe.isAvailable()) {
                                processor = NativeUnsafe.getObjectField(transformer, "processor");
                            } else {
                                java.lang.reflect.Field procField = transformerClass.getDeclaredField("processor");
                                procField.setAccessible(true);
                                processor = procField.get(transformer);
                            }
                            if (processor != null) {
                                Class<?> processorClass = processor.getClass(); // MixinProcessor
                                // 清除 configs 和 pendingConfigs 中的敌方配置
                                for (String listFieldName : new String[]{"configs", "pendingConfigs"}) {
                                    try {
                                        Object configsObj;
                                        if (NativeUnsafe.isAvailable()) {
                                            configsObj = NativeUnsafe.getObjectField(processor, listFieldName);
                                        } else {
                                            java.lang.reflect.Field listField = processorClass.getDeclaredField(listFieldName);
                                            listField.setAccessible(true);
                                            configsObj = listField.get(processor);
                                        }
                                        @SuppressWarnings("unchecked")
                                        List<Object> configs = (List<Object>) configsObj;
                                        if (configs != null) {
                                            for (int i = configs.size() - 1; i >= 0; i--) {
                                                Object c = configs.get(i);
                                                if (c == null) continue;
                                                // 用 getName() 获取配置文件名（IMixinConfig 接口方法）
                                                String configName = null;
                                                try {
                                                    if (NativeUnsafe.isAvailable()) {
                                                        configName = (String) NativeUnsafe.invokeMethod(c, "getName",
                                                                NativeUnsafe.sig(String.class), null);
                                                    } else {
                                                        java.lang.reflect.Method getName = c.getClass().getMethod("getName");
                                                        configName = (String) getName.invoke(c);
                                                    }
                                                } catch (Throwable ignored2) {
                                                    LOSTrace.swallowed("EnemyPurge.pruneMixinConfig", ignored2);
                                                }
                                                // 冗余检查：读取配置的 package 字段（MixinConfig.getMixinPackage()）
                                                String configPackage = null;
                                                try {
                                                    if (NativeUnsafe.isAvailable()) {
                                                        configPackage = (String) NativeUnsafe.invokeMethod(c, "getMixinPackage",
                                                                NativeUnsafe.sig(String.class), null);
                                                    } else {
                                                        java.lang.reflect.Method getPackage = c.getClass().getMethod("getMixinPackage");
                                                        configPackage = (String) getPackage.invoke(c);
                                                    }
                                                } catch (Throwable ignored2) {
                                                    LOSTrace.swallowed("EnemyPurge.pruneMixinConfig", ignored2);
                                                }
                                                // 安全策略：只移除已知的敌方 Mixin 配置，保留所有其他配置
                                                // 之前"只保留 LOS 自己的配置"策略会移除 Forge/其他 mod 的 Mixin 配置，
                                                // 导致 Mixin 框架状态混乱，已应用的 Mixin 钩子（包括 LOS 自己的）丢失
                                                boolean isHostile = EnemyPurge.isHostileMixinConfig(configName, configPackage);
                                                if (isHostile) {
                                                    configs.remove(i);
                                                    log("Nuked Mixin config (hostile): " + (configName != null ? configName : c.getClass().getName()));
                                                    any = true;
                                                }
                                            }
                                        }
                                    } catch (NoSuchFieldException ignored2) {
                                        LOSTrace.swallowed("EnemyPurge.pruneMixinConfig", ignored2);
                                    }
                                }
                            }
                        } catch (NoSuchFieldException ignored2) {
                            LOSTrace.swallowed("EnemyPurge.pruneMixinConfig", ignored2);
                        }
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
            }

            // 3. 清除 MixinConnector 注册（通过 launcher.handler）
            try {
                Object launcher = null;
                if (NativeUnsafe.isAvailable()) {
                    try {
                        launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
                    }
                }
                if (launcher == null) {
                    VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                    if (launcherVH != null) launcher = launcherVH.get();
                }
                if (launcher != null) {
                    // 查找 mixerConnectorHandler / mixinHandler 字段
                    for (String fieldName : new String[]{"mixinHandler", "mixerConnectorHandler", "mixinConnectorHandler"}) {
                        try {
                            Object handler = null;
                            if (NativeUnsafe.isAvailable()) {
                                handler = NativeUnsafe.getObjectField(launcher, fieldName);
                            } else {
                                VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                                if (vh != null) handler = vh.get(launcher);
                            }
                            if (handler == null) continue;
                            // 查找 connectors 字段（通常是 List<Map.Entry<String, ?>>）
                            try {
                                Object rawConns;
                                if (NativeUnsafe.isAvailable()) {
                                    rawConns = NativeUnsafe.getObjectField(handler, "connectors");
                                } else {
                                    java.lang.reflect.Field connField = handler.getClass().getDeclaredField("connectors");
                                    connField.setAccessible(true);
                                    rawConns = connField.get(handler);
                                }
                                if (rawConns instanceof List) {
                                    List<Object> conns = (List<Object>) rawConns;
                                    for (int i = conns.size() - 1; i >= 0; i--) {
                                        Object conn = conns.get(i);
                                        if (conn == null) continue;
                                        String cn = conn.getClass().getName();
                                        if (!LosBlacklist.isFromTrustedPackage(cn) && !cn.startsWith("cpw.mods.")
                                                && !cn.startsWith("org.spongepowered.")) {
                                            conns.remove(i);
                                            log("Nuked Mixin connector: " + cn);
                                            any = true;
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {
                                LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
                        }
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
            }
        } catch (Throwable t) {
            // 防护 3：MixinEnvironment.<clinit> 失败会导致该类永久 errored（JVM 规范）
            // 一旦发生，设置标志位避免后续重试（重试只会重复抛 NoClassDefFoundError）
            if (t instanceof ServiceNotAvailableError
                    || t instanceof NoClassDefFoundError
                    || (t.getCause() instanceof ServiceNotAvailableError)
                    || (t.getCause() instanceof NoClassDefFoundError)) {
                EnemyPurge.mixinEnvironmentBroken = true;
                log("pruneMixinConfig: MixinEnvironment <clinit> failed, marked as broken — Mixin not ready yet, will skip future attempts");
            } else {
                log("pruneMixinConfig failed", t);
            }
        }
        return any;
    }
}
