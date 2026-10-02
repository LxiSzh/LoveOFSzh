package com.lx.loveofszh.bytecode;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.NamedPath;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.LOSConfig;
import com.lx.loveofszh.service.LosBlacklist;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.TransformService;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.service.ServiceNotAvailableError;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.net.URLDecoder;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.service.EnemyPurge;
import java.lang.System;
import java.lang.Thread;
import java.util.ServiceLoader;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 敌方字节码处置：清 ModLauncher / TransformingClassLoader / ServiceLoader 各层缓存里的敌方
 * transformer，把已加载的敌方类重定义成空壳，以及生成这些空壳字节码。
 *
 * <p>从原 ClassFixer 类拆出（未改逻辑）：该类只管"LOS 自身与受保护类的
 * 篡改跟踪 + 还原"（活实现在 TransformService.initClassFixer 与 ServiceGuard，
 * 原类 2026-10-02 已作为死代码删除），本类只管"敌方的类怎么从运行期抹掉"。
 * 两件事共用一份 jar 读取实现。
 *
 * <p>黑名单数据一律消费 {@code LosBlacklist} 的扫描结果，本类不硬编码敌方条目。
 */
public final class EnemyBytecode {

    private EnemyBytecode() {
    }

    // retransform 去重记录（原在 IWP）
    static volatile Set<String> RETRANSFORMED_HOSTILE_CLASSES = new HashSet<>();

    // ==== 自原 ClassFixer 类搬入（未改逻辑；原类已删） ====

    /**
     * 清除全局 ServiceLoader 缓存。
     * 目标：java.util.ServiceLoader$LazyClassPathLookup / LazyClassPathLookup 的缓存（providers map）
     * ServiceLoader 内部有一个全局缓存，强制下次重新加载。
     * 通用判定：类名不在 TRUSTED_PACKAGES 中即移除。
     */
    @SuppressWarnings("unchecked")
    public static boolean nukeGlobalServiceLoaderCache() {
        boolean any = false;
        try {
            // JDK 17 ServiceLoader 内部缓存：
            //   - ServiceLoader.LazyClassPathLookup.cache (instance field, Map)
            //   - 每个 ServiceLoader 实例的 providers 缓存
            // 通过遍历所有已加载类中的 ServiceLoader 类型的静态字段，清除缓存

            Class<?>[] allClasses;
            try {
                allClasses = ClassBytes.getAllLoadedClasses();
            } catch (Throwable t) {
                return false;
            }
            if (allClasses == null) return false;

            for (Class<?> cls : allClasses) {
                if (cls == null) continue;  // getAllLoadedClasses 可能返回含 null 的数组
                String clsName = cls.getName();
                // 只扫描 com.lx, cpw.mods, net.minecraftforge, org.spongepowered 等可信类中的 ServiceLoader 缓存
                // 避免扫描太多类
                if (!clsName.startsWith("com.lx.")
                        && !clsName.startsWith("cpw.mods.modlauncher.")
                        && !clsName.startsWith("net.minecraftforge.")
                        && !clsName.startsWith("org.spongepowered.")) {
                    continue;
                }
                try {
                    for (java.lang.reflect.Field f : cls.getDeclaredFields()) {
                        int mods = f.getModifiers();
                        if (!java.lang.reflect.Modifier.isStatic(mods)) continue;
                        Class<?> ft = f.getType();
                        // 检查是否是 ServiceLoader 类型
                        if (!ServiceLoader.class.isAssignableFrom(ft)) continue;
                        // 优先用 NativeUnsafe 读取静态字段，避免 setAccessible 被拦截
                        ServiceLoader<?> sl;
                        if (NativeUnsafe.isAvailable()) {
                            sl = (ServiceLoader<?>) NativeUnsafe.getObjectStaticField(cls, f.getName());
                        } else {
                            f.setAccessible(true);
                            sl = (ServiceLoader<?>) f.get(null);
                        }
                        if (sl == null) continue;
                        try {
                            sl.reload(); // 清除缓存
                            LOSTrace.log("Nuked ServiceLoader cache on " + clsName + "." + f.getName());
                            any = true;
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EnemyBytecode.nukeGlobalServiceLoaderCache", ignored);
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeGlobalServiceLoaderCache", ignored);
                }
            }

            // 清除 ModLauncher TransformationServicesHandler.serviceLookup 中敌方 ServiceLoader 缓存
            // （这个已经在 nukeServiceLookup 处理，这里补充清除 ServiceLoaderUtils 缓存）
            try {
                Object launcher = null;
                if (NativeUnsafe.isAvailable()) {
                    try {
                        launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EnemyBytecode.nukeGlobalServiceLoaderCache", ignored);
                    }
                }
                if (launcher == null) {
                    VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                    if (launcherVH != null) launcher = launcherVH.get();
                }
                if (launcher != null) {
                    Object tsh;
                    if (NativeUnsafe.isAvailable()) {
                        tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
                    } else {
                        VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                        tsh = (tshVH != null) ? tshVH.get(launcher) : null;
                    }
                    if (tsh != null) {
                        // ServiceLoaderUtils 没有实例字段，是工具类，无缓存
                        // 但 TransformationServicesHandler 可能有 serviceLookup（已处理）
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EnemyBytecode.nukeGlobalServiceLoaderCache", ignored);
            }
        } catch (Throwable t) {
            LOSTrace.log("nukeGlobalServiceLoaderCache failed", t);
        }
        return any;
    }

    /**
     * 清除 TransformingClassLoader.classCache。
     * 目标：TransformingClassLoader 的 classCache（缓存变换后的类），强制重新加载被敌方篡改的类。
     * 通用判定：清除所有非 LOS 类的缓存（让 ModLauncher 重新走 transform 管道）。
     */
    @SuppressWarnings("unchecked")
    public static boolean nukeTransformingClassLoaderCache() {
        boolean any = false;
        try {
            // 遍历所有线程的 ContextClassLoader，找到 TransformingClassLoader
            java.util.Set<ClassLoader> seen = new java.util.HashSet<>();
            java.util.List<ClassLoader> tcls = new java.util.ArrayList<>();

            // 从当前线程和所有线程收集 ClassLoader
            for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                try {
                    ClassLoader cl = t.getContextClassLoader();
                    if (cl != null) {
                        ClassLoader cur = cl;
                        while (cur != null && seen.add(cur)) {
                            String cn = cur.getClass().getName();
                            if (cn.contains("TransformingClassLoader") || cn.contains("ModuleClassLoader")) {
                                tcls.add(cur);
                            }
                            cur = cur.getParent();
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeTransformingClassLoaderCache", ignored);
                }
            }
            // 加上 LOS 自己的 ClassLoader
            ClassLoader losCl = LOSEarlyWindowProvider.class.getClassLoader();
            ClassLoader cur = losCl;
            while (cur != null && seen.add(cur)) {
                String cn = cur.getClass().getName();
                if (cn.contains("TransformingClassLoader") || cn.contains("ModuleClassLoader")) {
                    tcls.add(cur);
                }
                cur = cur.getParent();
            }

            for (ClassLoader cl : tcls) {
                try {
                    // TransformingClassLoader 有多个可能的缓存字段：
                    // - classCache (Map<String, Class<?>>)
                    // - packageCache (Map)
                    // - resourceCache (Map)
                    for (String fieldName : new String[]{"classCache", "cache", "resourceCache", "packageCache"}) {
                        try {
                            Object raw;
                            if (NativeUnsafe.isAvailable()) {
                                raw = NativeUnsafe.getObjectField(cl, fieldName);
                            } else {
                                java.lang.reflect.Field f = cl.getClass().getDeclaredField(fieldName);
                                f.setAccessible(true);
                                raw = f.get(cl);
                            }
                            if (raw instanceof Map) {
                                Map<String, ?> cache = (Map<String, ?>) raw;
                                int sizeBefore = cache.size();
                                if (sizeBefore > 0) {
                                    // 保留 LOS + Mixin 修改过的类（net.minecraft./org.spongepowered./cpw.mods.），
                                    // 清除其他（敌方注入的类缓存）
                                    cache.entrySet().removeIf(e -> !EnemyPurge.isCacheKeySafe(String.valueOf(e.getKey())));
                                    int sizeAfter = cache.size();
                                    if (sizeAfter < sizeBefore) {
                                        LOSTrace.log("Nuked " + cl.getClass().getSimpleName() + "." + fieldName
                                                + ": " + (sizeBefore - sizeAfter) + " entries removed");
                                        any = true;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EnemyBytecode.nukeTransformingClassLoaderCache", ignored);
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeTransformingClassLoaderCache", ignored);
                }
            }
        } catch (Throwable t) {
            LOSTrace.log("nukeTransformingClassLoaderCache failed", t);
        }
        return any;
    }

    /**
     * 清除 ModLauncher TransformerCache。
     * 目标：TransformerCache 的 cache 字段（缓存变换后的字节码），强制重新变换被敌方篡改的类。
     * 通用判定：清除所有非 com.lx. 开头的缓存条目。
     */
    @SuppressWarnings("unchecked")
    public static boolean nukeModLauncherTransformerCache() {
        boolean any = false;
        try {
            // 优先用 NativeUnsafe 读取静态字段 Launcher.INSTANCE
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeModLauncherTransformerCache", ignored);
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH == null) return false;
                launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            // TransformerCache 存储在 TransformingClassLoader 中（transformerCache 字段）
            // 或在 Launcher.transformerCache 字段
            java.util.List<Object> targets = new java.util.ArrayList<>();

            // 1. Launcher.transformerCache
            try {
                Object tc;
                if (NativeUnsafe.isAvailable()) {
                    tc = NativeUnsafe.getObjectField(launcher, "transformerCache");
                } else {
                    VarHandle vh = Helper.getVarHandle(Launcher.class, "transformerCache", Object.class);
                    tc = (vh != null) ? vh.get(launcher) : null;
                }
                if (tc != null) targets.add(tc);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EnemyBytecode.nukeModLauncherTransformerCache", ignored);
            }

            // 2. TransformingClassLoader.transformerCache
            try {
                ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
                while (cl != null) {
                    if (cl.getClass().getName().contains("TransformingClassLoader")) {
                        try {
                            Object tc;
                            if (NativeUnsafe.isAvailable()) {
                                tc = NativeUnsafe.getObjectField(cl, "transformerCache");
                            } else {
                                java.lang.reflect.Field f = cl.getClass().getDeclaredField("transformerCache");
                                f.setAccessible(true);
                                tc = f.get(cl);
                            }
                            if (tc != null) targets.add(tc);
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EnemyBytecode.nukeModLauncherTransformerCache", ignored);
                        }
                    }
                    cl = cl.getParent();
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EnemyBytecode.nukeModLauncherTransformerCache", ignored);
            }

            for (Object tc : targets) {
                try {
                    // TransformerCache 有一个 cache 字段（Map<String, byte[]>）
                    for (String fieldName : new String[]{"cache", "classCache", "transformerCache"}) {
                        try {
                            Object raw;
                            if (NativeUnsafe.isAvailable()) {
                                raw = NativeUnsafe.getObjectField(tc, fieldName);
                            } else {
                                java.lang.reflect.Field f = tc.getClass().getDeclaredField(fieldName);
                                f.setAccessible(true);
                                raw = f.get(tc);
                            }
                            if (raw instanceof Map) {
                                Map<String, ?> cache = (Map<String, ?>) raw;
                                int sizeBefore = cache.size();
                                if (sizeBefore > 0) {
                                    // 保留 LOS + Mixin 修改过的类，清除其他
                                    cache.entrySet().removeIf(e -> !EnemyPurge.isCacheKeySafe(String.valueOf(e.getKey())));
                                    int sizeAfter = cache.size();
                                    if (sizeAfter < sizeBefore) {
                                        LOSTrace.log("Nuked TransformerCache." + fieldName
                                                + ": " + (sizeBefore - sizeAfter) + " entries removed");
                                        any = true;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("EnemyBytecode.nukeModLauncherTransformerCache", ignored);
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeModLauncherTransformerCache", ignored);
                }
            }
        } catch (Throwable t) {
            LOSTrace.log("nukeModLauncherTransformerCache failed", t);
        }
        return any;
    }

    @SuppressWarnings("unchecked")
    public static boolean nukeModLauncherTransformers() {
        boolean any = false;

        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return false;
            Object launcher = launcherVH.get();
            if (launcher == null) return false;

            any |= nukeLaunchPluginHandler(launcher);
            any |= nukeClassTransformerPlugins(launcher);
            any |= nukeTransformStore(launcher);
        } catch (Throwable t) {
            LOSTrace.log("nukeModLauncherTransformers failed", t);
        }

        return any;
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeLaunchPluginHandler(Object launcher) {
        try {
            Object lpObj = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        lpObj = NativeUnsafe.getObjectField(launcher, fieldName);
                    } else {
                        VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                        if (vh != null) lpObj = vh.get(launcher);
                    }
                    if (lpObj != null) break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeLaunchPluginHandler", ignored);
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

            boolean removed = false;
            for (Object key : new ArrayList<>(plugins.keySet())) {
                Object instance = plugins.get(key);
                if (instance == null) continue;

                String className = instance.getClass().getName();
                String keyStr = key.toString().toLowerCase(Locale.ROOT).trim();

                if (keyStr.startsWith("0_loveofszh") || keyStr.startsWith("mixin")
                        || keyStr.startsWith("eventbus") || keyStr.startsWith("slf4jfixer")
                        || keyStr.startsWith("object_holder_definalize") || keyStr.startsWith("runtime_enum_extender")
                        || keyStr.startsWith("capability_token_subclass") || keyStr.startsWith("accesstransformer")
                        || keyStr.startsWith("runtimedistcleaner") || keyStr.startsWith("fml")) {
                    continue;
                }

                // 保留 Mixin 相关 launch plugin（类名含 Mixin 或以 org.spongepowered. 开头）
                if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }

                plugins.remove(key);
                removed = true;
                LOSTrace.log("Nuked LaunchPluginHandler.plugins: removed " + className + " (key=" + key + ")");
            }

            return removed;
        } catch (Throwable t) {
            LOSTrace.log("nukeLaunchPluginHandler failed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeClassTransformerPlugins(Object launcher) {
        try {
            // 优先用 NativeUnsafe 读取 classTransformer 字段，不需要预先获取 Field 对象
            boolean useReflect = !NativeUnsafe.isAvailable();
            java.lang.reflect.Field classTransformerField = null;
            if (useReflect) {
                try {
                    Class<?> tclClass = Class.forName("cpw.mods.modlauncher.TransformingClassLoader");
                    classTransformerField = tclClass.getDeclaredField("classTransformer");
                    classTransformerField.setAccessible(true);
                } catch (Throwable t) {
                    LOSTrace.log("nukeClassTransformerPlugins: cannot find TransformingClassLoader.classTransformer field", t);
                    return false;
                }
            }

            Object classTransformer = null;

            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            while (cl != null) {
                try {
                    Object ct;
                    if (useReflect) {
                        ct = classTransformerField.get(cl);
                    } else {
                        ct = NativeUnsafe.getObjectField(cl, "classTransformer");
                    }
                    if (ct != null) {
                        classTransformer = ct;
                        break;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeClassTransformerPlugins", ignored);
                }
                cl = cl.getParent();
            }

            if (classTransformer == null) {
                try {
                    ClassLoader launcherCL;
                    if (NativeUnsafe.isAvailable()) {
                        launcherCL = (ClassLoader) NativeUnsafe.getObjectField(launcher, "classLoader");
                    } else {
                        VarHandle tclVH = Helper.getVarHandle(Launcher.class, "classLoader", ClassLoader.class);
                        launcherCL = (tclVH != null) ? (ClassLoader) tclVH.get(launcher) : null;
                    }
                    if (launcherCL != null) {
                        if (useReflect) {
                            classTransformer = classTransformerField.get(launcherCL);
                        } else {
                            classTransformer = NativeUnsafe.getObjectField(launcherCL, "classTransformer");
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeClassTransformerPlugins", ignored);
                }
            }

            if (classTransformer == null) {
                LOSTrace.log("nukeClassTransformerPlugins: ClassTransformer instance not found");
                return false;
            }

            return nukeClassTransformerInternals(classTransformer);
        } catch (Throwable t) {
            LOSTrace.log("nukeClassTransformerPlugins failed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeClassTransformerInternals(Object classTransformer) {
        boolean any = false;

        try {
            Object pluginHandler = null;
            for (String fieldName : new String[]{"pluginHandler", "launchPluginHandler"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        pluginHandler = NativeUnsafe.getObjectField(classTransformer, fieldName);
                    } else {
                        java.lang.reflect.Field f = classTransformer.getClass().getDeclaredField(fieldName);
                        f.setAccessible(true);
                        pluginHandler = f.get(classTransformer);
                    }
                    if (pluginHandler != null) break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeClassTransformerInternals", ignored);
                }
            }

            if (pluginHandler != null) {
                Object rawPlugins;
                if (NativeUnsafe.isAvailable()) {
                    rawPlugins = NativeUnsafe.getObjectField(pluginHandler, "plugins");
                } else {
                    java.lang.reflect.Field pluginsField = pluginHandler.getClass().getDeclaredField("plugins");
                    pluginsField.setAccessible(true);
                    rawPlugins = pluginsField.get(pluginHandler);
                }
                if (rawPlugins instanceof Map) {
                    Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;
                    boolean removed = false;
                    for (Object key : new ArrayList<>(plugins.keySet())) {
                        Object instance = plugins.get(key);
                        if (instance == null) continue;

                        String className = instance.getClass().getName();
                        String keyStr = key.toString().toLowerCase(Locale.ROOT).trim();

                        if (keyStr.startsWith("0_loveofszh") || keyStr.startsWith("mixin")
                                || keyStr.startsWith("eventbus") || keyStr.startsWith("slf4jfixer")
                                || keyStr.startsWith("object_holder_definalize") || keyStr.startsWith("runtime_enum_extender")
                                || keyStr.startsWith("capability_token_subclass") || keyStr.startsWith("accesstransformer")
                                || keyStr.startsWith("runtimedistcleaner") || keyStr.startsWith("fml")) {
                            continue;
                        }

                        if (!LosBlacklist.isFromTrustedPackage(className)) {
                            plugins.remove(key);
                            removed = true;
                            LOSTrace.log("Nuked ClassTransformer.pluginHandler.plugins: removed " + className + " (key=" + key + ")");
                        }
                    }
                    any |= removed;
                }
            }
        } catch (Throwable t) {
            LOSTrace.log("nukeClassTransformerInternals: pluginHandler cleanup failed", t);
        }

        try {
            for (String fieldName : new String[]{"transformers", "wrappers"}) {
                try {
                    Object rawList;
                    if (NativeUnsafe.isAvailable()) {
                        rawList = NativeUnsafe.getObjectField(classTransformer, fieldName);
                    } else {
                        java.lang.reflect.Field listField = classTransformer.getClass().getDeclaredField(fieldName);
                        listField.setAccessible(true);
                        rawList = listField.get(classTransformer);
                    }
                    if (rawList instanceof List) {
                        List<Object> list = (List<Object>) rawList;
                        boolean removed = false;
                        for (int i = list.size() - 1; i >= 0; i--) {
                            Object entry = list.get(i);
                            if (entry == null) continue;
                            String className = entry.getClass().getName();
                            // 关键：保留 Mixin 相关 transformer（org.spongepowered.asm.mixin.*）
                            // 即使 TRUSTED_PACKAGES 漏匹配，类名包含 Mixin 也跳过
                            if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                                    || className.startsWith("org.spongepowered.")) {
                                continue;
                            }
                            list.remove(i);
                            removed = true;
                            LOSTrace.log("Nuked ClassTransformer." + fieldName + "[" + i + "]: removed " + className);
                        }
                        any |= removed;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeClassTransformerInternals", ignored);
                }
            }
        } catch (Throwable t) {
            LOSTrace.log("nukeClassTransformerInternals: transformer list cleanup failed", t);
        }

        return any;
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeTransformStore(Object launcher) {
        try {
            Object tsh;
            if (NativeUnsafe.isAvailable()) {
                tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
            } else {
                VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                tsh = (tshVH != null) ? tshVH.get(launcher) : null;
            }
            if (tsh == null) return false;

            Object transformStore = null;
            for (String fieldName : new String[]{"transformStore", "store"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        transformStore = NativeUnsafe.getObjectField(tsh, fieldName);
                    } else {
                        java.lang.reflect.Field tsField = tsh.getClass().getDeclaredField(fieldName);
                        tsField.setAccessible(true);
                        transformStore = tsField.get(tsh);
                    }
                    if (transformStore != null) break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.nukeTransformStore", ignored);
                }
            }
            if (transformStore == null) return false;

            boolean any = false;

            try {
                Object rawSet;
                if (NativeUnsafe.isAvailable()) {
                    rawSet = NativeUnsafe.getObjectField(transformStore, "classNeedsTransforming");
                } else {
                    java.lang.reflect.Field cntField = transformStore.getClass().getDeclaredField("classNeedsTransforming");
                    cntField.setAccessible(true);
                    rawSet = cntField.get(transformStore);
                }
                if (rawSet instanceof Set) {
                    Set<Object> classNeedsTransforming = (Set<Object>) rawSet;
                    int before = classNeedsTransforming.size();
                    classNeedsTransforming.removeIf(entry -> {
                        if (entry == null) return false;
                        String str = entry.toString();
                        return str.contains("pig2") || str.contains("kakiku") || str.contains("net.star");
                    });
                    if (classNeedsTransforming.size() < before) {
                        any = true;
                        LOSTrace.log("Nuked TransformStore.classNeedsTransforming: removed " + (before - classNeedsTransforming.size()) + " hostile entries");
                    }
                }
            } catch (Throwable t) {
                LOSTrace.log("nukeTransformStore: classNeedsTransforming cleanup failed", t);
            }

            try {
                for (String fieldName : new String[]{"transformers", "transformerMap"}) {
                    try {
                        Object rawMap;
                        if (NativeUnsafe.isAvailable()) {
                            rawMap = NativeUnsafe.getObjectField(transformStore, fieldName);
                        } else {
                            java.lang.reflect.Field mapField = transformStore.getClass().getDeclaredField(fieldName);
                            mapField.setAccessible(true);
                            rawMap = mapField.get(transformStore);
                        }
                        if (rawMap instanceof Map) {
                            Map<Object, Object> map = (Map<Object, Object>) rawMap;
                            boolean removed = false;
                            for (Object key : new ArrayList<>(map.keySet())) {
                                String keyStr = key.toString().toLowerCase(Locale.ROOT);
                                if (keyStr.contains("pig2") || keyStr.contains("kakiku") || keyStr.contains("net.star")) {
                                    map.remove(key);
                                    removed = true;
                                    LOSTrace.log("Nuked TransformStore." + fieldName + ": removed key=" + key);
                                }
                            }
                            any |= removed;
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EnemyBytecode.nukeTransformStore", ignored);
                    }
                }
            } catch (Throwable t) {
                LOSTrace.log("nukeTransformStore: transformer map cleanup failed", t);
            }

            return any;
        } catch (Throwable t) {
            LOSTrace.log("nukeTransformStore failed", t);
            return false;
        }
    }

    public static int retransformAlreadyLoadedHostileClasses() {
        Set<String> hostile = LosBlacklist.HOSTILE_SERVICE_CLASSES;
        if (hostile.isEmpty()) return 0;

        if (RETRANSFORMED_HOSTILE_CLASSES == null) {
            RETRANSFORMED_HOSTILE_CLASSES = new HashSet<>();
        }

        int redefined = 0;
        ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();

        for (String vmName : hostile) {
            String dotName = vmName.replace('/', '.');
            try {
                if (RETRANSFORMED_HOSTILE_CLASSES.contains(vmName)) {
                    continue;
                }

                Class<?> cls = Helper.findLoadedClass(cl, dotName);
                if (cls == null) {
                    continue;
                }

                LOSTrace.log("Hostile class already loaded: " + dotName + " — attempting RetransformClass via JVMTI");

                try {
                    JSNI.request("RetransformClass", cls);
                    RETRANSFORMED_HOSTILE_CLASSES.add(vmName);
                    LOSTrace.log("RetransformClass triggered for " + dotName + " — ClassFileLoadHook will strip it");
                    redefined++;
                } catch (Throwable t) {
                    LOSTrace.log("RetransformClass failed for " + dotName + ": " + t.getMessage() + " — trying RedefineClass fallback");
                    redefined += retransformViaRedefineClass(cls, vmName, dotName);
                }
            } catch (Throwable t) {
                LOSTrace.log("RetransformClass failed for " + dotName, t);
            }
        }

        if (redefined > 0) {
            LOSTrace.log("RetransformClass: " + redefined + "/" + hostile.size() + " hostile classes neutralized");
        }
        return redefined;
    }

    private static int retransformViaRedefineClass(Class<?> cls, String vmName, String dotName) {
        try {
            byte[] originalBytes = readClassBytesFromHostileJar(vmName);
            if (originalBytes == null) {
                LOSTrace.log("Cannot read original bytes for " + dotName + " — skipping RedefineClass");
                return 0;
            }

            byte[] strippedBytes = generateStrippedBytecode(originalBytes);
            if (strippedBytes != null) {
                try {
                    JSNI.request("RedefineClass", cls, strippedBytes);
                    RETRANSFORMED_HOSTILE_CLASSES.add(vmName);
                    LOSTrace.log("RedefineClass (stripped) succeeded for " + dotName);
                    return 1;
                } catch (Throwable t) {
                    LOSTrace.log("RedefineClass (stripped) JVM rejected for " + dotName + ": " + t.getMessage());
                }
            }
        } catch (Throwable t) {
            LOSTrace.log("RedefineClass fallback failed for " + dotName, t);
        }
        return 0;
    }

    public static byte[] readClassBytesFromHostileJar(String vmName) {
        String entryPath = vmName + ".class";

        for (Path jarPath : LosBlacklist.HOSTILE_JAR_PATHS.values()) {
            if (jarPath == null || !java.nio.file.Files.exists(jarPath)) continue;
            try (ZipFile zf = new ZipFile(jarPath.toFile())) {
                ZipEntry entry = zf.getEntry(entryPath);
                if (entry != null) {
                    byte[] result;
                    try (InputStream is = zf.getInputStream(entry)) {
                        result = is.readAllBytes();
                    }
                    LOSTrace.log("Read class bytes for " + vmName + " from saved hostile JAR: " + jarPath.getFileName());
                    return result;
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EnemyBytecode.readClassBytesFromHostileJar", ignored);
            }
        }

        String gameDir = System.getProperty("minecraft.gameDir", System.getProperty("gameDir", "."));
        Path modsDir = java.nio.file.Paths.get(gameDir, "mods");
        if (java.nio.file.Files.isDirectory(modsDir)) {
            try (java.util.stream.Stream<Path> stream = java.nio.file.Files.list(modsDir)) {
                for (Path jarPath : stream.toList()) {
                    String name = jarPath.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!name.endsWith(".jar")) continue;
                    if (!LosBlacklist.isHostileJar(jarPath)) continue;
                    try (ZipFile zf = new ZipFile(jarPath.toFile())) {
                        ZipEntry entry = zf.getEntry(entryPath);
                        if (entry != null) {
                            byte[] result;
                            try (InputStream is = zf.getInputStream(entry)) {
                                result = is.readAllBytes();
                            }
                            LOSTrace.log("Read class bytes for " + vmName + " from mods dir JAR: " + jarPath.getFileName());
                            return result;
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("EnemyBytecode.readClassBytesFromHostileJar", ignored);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EnemyBytecode.readClassBytesFromHostileJar", ignored);
            }
        }

        List<NamedPath> modDirList = Helper.getModDirFoundList();
        if (modDirList != null) {
            byte[] result = findClassInFoundList(modDirList, entryPath);
            if (result != null) return result;
        }
        List<NamedPath> classpathList = Helper.getClasspathFoundList();
        if (classpathList != null) {
            byte[] result = findClassInFoundList(classpathList, entryPath);
            return result;
        }
        return null;
    }

    public static byte[] findClassInFoundList(List<NamedPath> foundList, String entryPath) {
        for (NamedPath np : foundList) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0) continue;
            Path jarPath = paths[0];
            if (jarPath == null || !jarPath.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
            if (!LosBlacklist.isHostileJar(jarPath)) continue;

            try (ZipFile zf = new ZipFile(jarPath.toFile())) {
                ZipEntry entry = zf.getEntry(entryPath);
                if (entry != null) {
                    try (InputStream is = zf.getInputStream(entry)) {
                        return is.readAllBytes();
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EnemyBytecode.findClassInFoundList", ignored);
            }
        }
        return null;
    }

    public static byte[] generateStrippedBytecode(byte[] originalBytes) {
        try {
            org.objectweb.asm.ClassReader cr = new org.objectweb.asm.ClassReader(originalBytes);
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(cr, org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
            org.objectweb.asm.ClassVisitor cv = new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, cw) {
                @Override
                public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String descriptor,
                                                                   String signature, String[] exceptions) {
                    if ("<clinit>".equals(name)) {
                        org.objectweb.asm.MethodVisitor mv = cw.visitMethod(access, name, descriptor, signature, exceptions);
                        mv.visitCode();
                        mv.visitInsn(Opcodes.RETURN);
                        mv.visitMaxs(0, 0);
                        mv.visitEnd();
                        return null;
                    }
                    org.objectweb.asm.MethodVisitor mv = cw.visitMethod(access, name, descriptor, signature, exceptions);
                    mv.visitCode();
                    org.objectweb.asm.Type returnType = org.objectweb.asm.Type.getReturnType(descriptor);
                    switch (returnType.getSort()) {
                        case org.objectweb.asm.Type.VOID:
                            mv.visitInsn(Opcodes.RETURN);
                            break;
                        case org.objectweb.asm.Type.BOOLEAN:
                        case org.objectweb.asm.Type.BYTE:
                        case org.objectweb.asm.Type.CHAR:
                        case org.objectweb.asm.Type.SHORT:
                        case org.objectweb.asm.Type.INT:
                            mv.visitInsn(Opcodes.ICONST_0);
                            mv.visitInsn(Opcodes.IRETURN);
                            break;
                        case org.objectweb.asm.Type.LONG:
                            mv.visitInsn(Opcodes.LCONST_0);
                            mv.visitInsn(Opcodes.LRETURN);
                            break;
                        case org.objectweb.asm.Type.FLOAT:
                            mv.visitInsn(Opcodes.FCONST_0);
                            mv.visitInsn(Opcodes.FRETURN);
                            break;
                        case org.objectweb.asm.Type.DOUBLE:
                            mv.visitInsn(Opcodes.DCONST_0);
                            mv.visitInsn(Opcodes.DRETURN);
                            break;
                        case org.objectweb.asm.Type.ARRAY:
                            mv.visitInsn(Opcodes.ACONST_NULL);
                            mv.visitInsn(Opcodes.ARETURN);
                            break;
                        case org.objectweb.asm.Type.OBJECT:
                        case org.objectweb.asm.Type.METHOD:
                            mv.visitInsn(Opcodes.ACONST_NULL);
                            mv.visitInsn(Opcodes.ARETURN);
                            break;
                        default:
                            mv.visitInsn(Opcodes.ACONST_NULL);
                            mv.visitInsn(Opcodes.ARETURN);
                            break;
                    }
                    mv.visitMaxs(0, 0);
                    mv.visitEnd();
                    return null;
                }
            };
            cr.accept(cv, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
            return cw.toByteArray();
        } catch (Throwable t) {
            LOSTrace.log("generateStrippedBytecode failed", t);
            return null;
        }
    }

    public static byte[] generateCompatibleNopBytecode(Class<?> cls) {
        try {
            String internalName = cls.getName().replace('.', '/');
            Class<?> superclass = cls.getSuperclass();
            String superInternal = superclass != null ? superclass.getName().replace('.', '/') : "java/lang/Object";

            java.util.LinkedHashSet<String> interfaces = new java.util.LinkedHashSet<>();
            collectInterfaceNames(cls, interfaces);
            String[] ifaceArray = interfaces.toArray(new String[0]);

            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, superInternal, ifaceArray);

            {
                MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>", "()V", false);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
                mv.visitEnd();
            }

            java.lang.reflect.Method[] methods = cls.getMethods();
            for (java.lang.reflect.Method m : methods) {
                String name = m.getName();
                String desc = org.objectweb.asm.Type.getMethodDescriptor(m);
                if ("<init>".equals(name) || "<clinit>".equals(name)) continue;
                if (m.getDeclaringClass() == Object.class) continue;

                MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
                mv.visitCode();
                Class<?> retType = m.getReturnType();
                if (retType == void.class) {
                    mv.visitInsn(Opcodes.RETURN);
                } else if (retType == boolean.class || retType == int.class || retType == short.class
                        || retType == byte.class || retType == char.class) {
                    mv.visitInsn(Opcodes.ICONST_0);
                    mv.visitInsn(Opcodes.IRETURN);
                } else if (retType == long.class) {
                    mv.visitInsn(Opcodes.LCONST_0);
                    mv.visitInsn(Opcodes.LRETURN);
                } else if (retType == float.class) {
                    mv.visitInsn(Opcodes.FCONST_0);
                    mv.visitInsn(Opcodes.FRETURN);
                } else if (retType == double.class) {
                    mv.visitInsn(Opcodes.DCONST_0);
                    mv.visitInsn(Opcodes.DRETURN);
                } else {
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    mv.visitInsn(Opcodes.ARETURN);
                }
                mv.visitMaxs(0, 0);
                mv.visitEnd();
            }

            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            LOSTrace.log("generateCompatibleNopBytecode failed for " + cls.getName(), t);
            return null;
        }
    }

    public static void collectInterfaceNames(Class<?> cls, java.util.LinkedHashSet<String> out) {
        for (Class<?> iface : cls.getInterfaces()) {
            out.add(iface.getName().replace('.', '/'));
            collectInterfaceNames(iface, out);
        }
        Class<?> sup = cls.getSuperclass();
        if (sup != null && sup != Object.class) {
            collectInterfaceNames(sup, out);
        }
    }

    public static byte[] generateNopServiceBytecode(String vmName) {
        try {
            ClassWriter cw = new ClassWriter(0);
            cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC,
                    vmName, null, "java/lang/Object", null);

            cw.visitSource(null, null);

            {
                MethodVisitor mv = cw.visitMethod(
                        Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL,
                        "java/lang/Object", "<init>", "()V", false);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(1, 1);
                mv.visitEnd();
            }

            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            LOSTrace.log("Failed to generate nop bytecode for: " + vmName, t);
            return new byte[]{
                    (byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE,
                    0x00, 0x00, 0x00, 0x3D,
                    0x00, 0x01, 0x07, 0x00, 0x01,
                    0x01, 0x00, 0x10, 0x6A, 0x61, 0x76, 0x61,
                    0x2F, 0x6C, 0x61, 0x6E, 0x67, 0x2F, 0x4F, 0x62,
                    0x6A, 0x65, 0x63, 0x74
            };
        }
    }

    public static int restoreTamperedClasses() {
        Instrumentation inst = EnemyPurge.cachedInstrumentation;
        if (inst == null || !inst.isRedefineClassesSupported()) return 0;

        int restored = 0;
        List<ClassDefinition> defs = new ArrayList<>();

        for (Map.Entry<String, byte[]> e : LOSEarlyWindowProvider.originalBytecodes.entrySet()) {
            String className = e.getKey();
            byte[] originalBytes = e.getValue();

            try {
                Class<?> clazz = Class.forName(className, false,
                        LOSEarlyWindowProvider.class.getClassLoader());

                byte[] currentBytes = readClassBytes(clazz, className);
                if (currentBytes != null && currentBytes.length == originalBytes.length) {
                    continue;
                }
                defs.add(new ClassDefinition(clazz, originalBytes));
            } catch (Throwable t) {
                LOSTrace.swallowed("EnemyBytecode.restoreTamperedClasses", t);

            }
        }

        if (!defs.isEmpty()) {
            try {
                inst.redefineClasses(defs.toArray(new ClassDefinition[0]));
                restored = defs.size();
            } catch (Throwable t) {
                LOSTrace.swallowed("EnemyBytecode.restoreTamperedClasses", t);
            }
        }

        return restored;
    }

    public static byte[] readClassBytes(Class<?> clazz, String className) {
        try {
            String resourceName = "/" + className.replace('.', '/') + ".class";
            try (InputStream is = clazz.getResourceAsStream(resourceName)) {
                if (is == null) return null;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    public static void preloadCriticalClasses() {
        ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
        if (cl == null) return;

        String jarPath;
        try {
            jarPath = Helper.getJarPath(LOSEarlyWindowProvider.class);
        } catch (Throwable t) {
            return;
        }

        int total = 0;
        int loaded = 0;

        Map<String, List<String>> failures = new LinkedHashMap<>();

        try (JarFile jar = new JarFile(jarPath)) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("com/lx/loveofszh/") || !name.endsWith(".class")) {
                    continue;
                }

                String simpleName = name.substring(name.lastIndexOf('/') + 1);
                if (simpleName.matches(".*\\$\\d+.*")) {
                    continue;
                }

                String className = name.substring(0, name.length() - 6).replace('/', '.');
                total++;

                try {
                    byte[] bytes = readJarEntry(jar, entry);
                    if (bytes != null && bytes.length > 0) {
                        LOSEarlyWindowProvider.originalBytecodes.put(className, bytes);
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("EnemyBytecode.preloadCriticalClasses", ignored);
                }

                try {

                    Class.forName(className, false, cl);
                    loaded++;
                } catch (Throwable t) {
                    String errType = t.getClass().getSimpleName();
                    failures.computeIfAbsent(errType, k -> new ArrayList<>()).add(className);
                }
            }
        } catch (Throwable t) {
            LOSTrace.swallowed("EnemyBytecode.preloadCriticalClasses", t);
        }
    }

    /**
     * 读 jar 内一个条目的原始字节，失败返回 null 并播报一次。
     * 全仓唯一实现（S6/R3 合并后）：TransformService.readClassBytes / readEntry
     * 已改为委托本方法的薄壳；原 ClassFixer.readEntry 也曾委托到这里（该类已删）。
     */
    public static byte[] readJarEntry(JarFile jar, JarEntry entry) {
        try (InputStream is = jar.getInputStream(entry);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            LOSTrace.log("readJarEntry failed: " + entry.getName(), t);
            return null;
        }
    }
}
