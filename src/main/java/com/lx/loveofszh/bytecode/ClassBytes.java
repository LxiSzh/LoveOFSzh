package com.lx.loveofszh.bytecode;

import com.lx.loveofszh.core.LOSCore;

import java.lang.reflect.Field;
import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSTrace;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;

/**
 * 类字节获取与已加载类枚举（S7 自 LOSCore 拆出）。
 * getBytes 读 LOSCore.CLASS_FILE_CACHE（绑定面字段），单向依赖；
 * LOSCore.getJarPath / LOSCore.getClassBytes(String,...) 两个 LOSCore.loadClass 链锁工具留在 LOSCore。
 */
public final class ClassBytes {

    private ClassBytes() {
    }

    public static byte[] getBytes(Class<?> cls) {
        if (cls == null || cls.isArray() || cls.isPrimitive()
                || cls.getName().contains("..Lambda.")
                || cls.getName().startsWith("java.lang.invoke.LambdaForm")) {
            return null;
        }
        String name = cls.getName();
        // 安全检查：跳过核心 JDK 类 — retransform 这些类会导致 JVM 崩溃
        // (verifier.cpp:2034 guarantee(cp->cache() == NULL) failed: not rewritten yet)
        if (name.startsWith("java.")
                || name.startsWith("sun.")
                || name.startsWith("jdk.")
                || name.startsWith("com.sun.")
                || name.startsWith("javax.")) {
            return null;
        }
        // LOS 自身类：native classFileLoadHook 命中 g_class_originals 时直接返回原始字节码，
        // 不调用 Java LOSCore.loadClass，因此 LOSCore.CLASS_FILE_CACHE 不会被写入，getBytes 永远返回 null。
        // 但 retransform 实际可用（native hook 接管），直接从 jar 读原始字节码作为成功标志。
        if (name.startsWith("com.lx.")) {
            try {
                return LOSCore.getClassBytes(LOSCore.getJarPath(), name);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ClassBytes.getBytes", ignored);
                return null;
            }
        }
        LOSCore.CLASS_FILE_CACHE.putIfAbsent(name, null);
        try {
            Object r = JSNI.request("RetransformClass", cls);
            System.out.println("[LOS] getBytes retransform " + name + " -> " + r
                    + " cache=" + (LOSCore.CLASS_FILE_CACHE.get(name) != null ? "yes," + LOSCore.CLASS_FILE_CACHE.get(name).length : "no"));
        } catch (Throwable t) {
            System.out.println("[LOS] getBytes retransform " + name + " threw " + t);
        }
        byte[] cached = LOSCore.CLASS_FILE_CACHE.remove(name);
        return cached;
    }
    /**
     * 非 JVMTI 备选：遍历 ClassLoader 获取已加载类。
     * 当 GetClassInstances（JVMTI GetLoadedClasses）被 hook 或不可用时使用。
     * 优先使用 NativeUnsafe 读取 ClassLoader.classes，原版反射作为 fallback。
     */
    private static Class<?>[] getLoadedClassesFallback() {
        Set<Class<?>> result = new HashSet<>();
        Set<ClassLoader> loaders = new HashSet<>();
        // 收集所有层级 ClassLoader：ContextClassLoader / LOS ClassLoader / SystemClassLoader
        // 同时遍历所有线程的 ContextClassLoader，覆盖更多 ClassLoader 实例
        ClassLoader[] roots = {
                Thread.currentThread().getContextClassLoader(),
                LOSCore.class.getClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        for (ClassLoader root : roots) {
            for (ClassLoader cl = root; cl != null && !loaders.contains(cl); cl = cl.getParent()) {
                loaders.add(cl);
            }
        }
        // 额外收集所有线程的 ContextClassLoader（可能存在不同的 ClassLoader 实例）
        for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
            try {
                ClassLoader cl = t.getContextClassLoader();
                while (cl != null && !loaders.contains(cl)) {
                    loaders.add(cl);
                    cl = cl.getParent();
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ClassBytes.getBytes", ignored);
            }
        }

        System.out.println("[LOS] getLoadedClassesFallback: collectors=" + loaders.size()
                + ", NativeUnsafe=" + NativeUnsafe.isAvailable());

        // 读取每个 ClassLoader 的 classes 字段（Vector<Class<?>>）
        // 同时尝试多种可能的字段名，兼容 TransformingClassLoader 等子类
        int successCount = 0;
        for (ClassLoader loader : loaders) {
            boolean found = false;
            // 尝试 ClassLoader.classes（标准字段）+ 子类可能的字段名
            for (String fieldName : new String[]{"classes", "classesVector"}) {
                try {
                    Object classesObj;
                    if (NativeUnsafe.isAvailable()) {
                        classesObj = NativeUnsafe.getObjectField(loader, fieldName);
                    } else {
                        Field classesField;
                        try {
                            classesField = loader.getClass().getDeclaredField(fieldName);
                        } catch (NoSuchFieldException nsfe) {
                            classesField = ClassLoader.class.getDeclaredField(fieldName);
                        }
                        classesField.setAccessible(true);
                        classesObj = classesField.get(loader);
                    }
                    if (classesObj instanceof java.util.Vector) {
                        @SuppressWarnings("unchecked")
                        java.util.Vector<Class<?>> classes = (java.util.Vector<Class<?>>) classesObj;
                        synchronized (classes) {
                            result.addAll(classes);
                        }
                        found = true;
                        successCount++;
                    } else if (classesObj instanceof java.util.Collection) {
                        synchronized (classesObj) {
                            result.addAll((java.util.Collection<Class<?>>) classesObj);
                        }
                        found = true;
                        successCount++;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ClassBytes.getBytes", ignored);
                }
                if (found) break;
            }
        }
        System.out.println("[LOS] getLoadedClassesFallback: success=" + successCount
                + "/" + loaders.size() + ", total classes=" + result.size());
        return result.toArray(new Class<?>[0]);
    }
    /**
     * 获取所有已加载类（优先 JVMTI GetClassInstances，失败则 Java 层遍历 ClassLoader）。
     * 非 JVMTI 备选路径：当 attack-jvmti 拦截了 GetLoadedClasses 或 JVMTI 不可用时自动降级。
     */
    public static Class<?>[] getAllLoadedClasses() {
        // 重试机制：DLL 双重加载时存在两个 poller 线程，使用不同的 jvmti 环境。
        // 第一个 poller 可能使用被 hook 的 jvmti 环境返回 0 个类，
        // 重试让另一个 poller（使用正常 jvmti 环境）有机会处理。
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Class<?>[] classes = (Class<?>[]) JSNI.request("GetClassInstances", Class.class);
                if (classes != null && classes.length > 0) {
                    return classes;
                }
                // 返回 0 个类 — 可能是被 hook 的 jvmti 环境，短暂等待后重试
                if (attempt < 2) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ignored) {
                        LOSTrace.swallowed("ClassBytes.getBytes", ignored);
                    }
                }
            } catch (Throwable ignored) {
                if (attempt < 2) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ie) {
                        LOSTrace.swallowed("ClassBytes.getBytes", ie);
                    }
                }
            }
        }
        LOSCore.verbose("GetClassInstances unavailable, using ClassLoader fallback");
        return getLoadedClassesFallback();
    }
    public static List<String> getResNamesFromJar(String jarPath, String suffix, boolean noSuffix) {
        List<String> names = new ArrayList<>();
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath)) {
            java.util.Enumeration<java.util.jar.JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                String entryName = entries.nextElement().getName();
                if (noSuffix && entryName.endsWith(suffix)) {
                    names.add(entryName.substring(0, entryName.length() - suffix.length()));
                }
            }
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        return names;
    }
}
