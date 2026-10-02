package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.ClassBytes;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSTrace;

import java.util.HashSet;
import java.util.Set;

/**
 * 类重定义高层操作与 restore-self 族（S7 自 LOSCore 拆出）。
 * 依赖 LOSCore 的绑定面（loadClass/getClassBytes/getJarPath/getResNamesFromJar/
 * getAllLoadedClasses），单向调用；LOSCore.applyToLoadedClasses 反向调用本类，
 * 构成裁决容忍的 LOSCore↔RestoreService 对。
 */
public final class RestoreService {

    private RestoreService() {
    }

    public static volatile boolean DEFERRED_RESTORE_SELF = false;
    private static volatile Set<String> CACHED_IMODCLASSES;
    private static final Set<String> RELOADED_CLASSES = new HashSet<>();

    public static Throwable reloadClass(Class<?> cls, boolean onlyOnce) {
        if (cls == null || cls.isPrimitive() || cls.isArray()) return null;
        if (onlyOnce && RELOADED_CLASSES.contains(cls.getName())) return null;
        if (cls.getName().contains("..Lambda.")) return null;

        try {
            // 统一走 RedefineClass，字节码由我们掌控，不经过其他 Transformer：
            //   - LOS 自身类：jar 原始字节码（避免 EOP/ClassLoader 篡改导致 NO_SOURCE）
            //   - 其他类：ClassLoader resource 字节码
            // 再经 LOS 自己的 loadClass 重新应用 Mixin，最后直接 RedefineClass 替换。
            byte[] buf = cls.getName().startsWith("com.lx.")
                    ? LOSCore.getClassBytes(cls, true)
                    : LOSCore.getClassBytes(cls, false);
            if (buf == null || buf.length <= 0) {
                return new NullPointerException("NO_SOURCE");
            }
            buf = LOSCore.loadClass(cls.getClassLoader(), cls.getName(), cls, cls.getProtectionDomain(), buf);
            Object result = JSNI.request("RedefineClass", cls, buf);
            if (!(result instanceof Integer) || ((Integer) result) != 0) {
                return new RuntimeException("RedefineClass failed: " + String.valueOf(result));
            }
        } catch (Throwable e) {
            return new RuntimeException(e.getMessage());
        }

        if (onlyOnce) {
            RELOADED_CLASSES.add(cls.getName());
        }
        return null;
    }

    public static boolean redefineFromJar(Class<?> cls) {
        if (cls == null || cls.isHidden()) return false;
        try {
            byte[] bytes = LOSCore.getClassBytes(cls, true);
            if (bytes == null || bytes.length == 0) return false;
            Object result = JSNI.request("RedefineClass", cls, bytes);
            return result instanceof Integer && (Integer) result == 0;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("RestoreService.redefineFromJar", ignored);
            return false;
        }
    }

    /**
     * 获取 LOS 自身的类列表（从 JAR 扫描），结果缓存
     */
    public static Set<String> getImodClasses() {
        if (CACHED_IMODCLASSES != null) return CACHED_IMODCLASSES;
        Set<String> imod = new HashSet<>();
        String jarPath = LOSCore.getJarPath();
        for (String className : ClassBytes.getResNamesFromJar(jarPath, ".class", true)) {
            imod.add(className.replace("/", "."));
        }
        CACHED_IMODCLASSES = imod;
        return imod;
    }

    /**
     * 手动触发 restore-self：对所有 LOS 自身的已加载类使用 JAR 原始字节直接重定义。
     * 供 Fix 指令调用 — 不经过 LOSCore.loadClass() 的运行时变换。
     *
     * @return {成功数, 失败数}
     */
    public static int[] runDeferredRestoreSelf() {
        if (!DEFERRED_RESTORE_SELF) return new int[]{0, 0};
        DEFERRED_RESTORE_SELF = false;
        return restoreSelf();
    }

    public static int[] restoreSelf() {
        System.out.println("[LOS] restoreSelf() manual trigger");
        Class<?>[] allClasses = ClassBytes.getAllLoadedClasses();

        Set<String> imod = getImodClasses();
        int success = 0, error = 0;
        long start = System.currentTimeMillis();
        for (Class<?> clazz : allClasses) {
            String cname = clazz.getName();
            if (!imod.contains(cname)) continue;
            if (clazz.isPrimitive() || clazz.isArray() || clazz.isHidden()
                    || cname.contains("..Lambda.")) continue;
            // 跳过 Mixin 类 — 它们是 Mixin 处理器，直接重定义可能导致失败
            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) continue;
            // 跳过核心类（虽然 LOS 类不会匹配这些前缀，但保留防御性检查）
            if (cname.startsWith("java.") || cname.startsWith("sun.") || cname.startsWith("jdk.")) continue;
            // 跳过渲染类 — 持有 native 内存/OpenGL 资源/shader 引用，重定义可能导致验证失败或资源泄漏
            if (cname.contains(".client.render.")) continue;

            try {
                // restoreSelf 使用 JAR 内原始字节码直接 RedefineClass，
                // 不经过 reloadClass()/LOSCore.loadClass() 的运行时变换。
                boolean redefined = redefineFromJar(clazz);
                if (redefined) {
                    success++;
                } else {
                    error++;
                    System.out.println("[LOS] restoreSelf failed: " + cname + " (RedefineClass returned non-zero)");
                }
            } catch (Throwable t) {
                error++;
                System.out.println("[LOS] restoreSelf failed: " + cname + " - " + t);
            }
        }
        long time = System.currentTimeMillis() - start;
        System.out.println("[LOS] restoreSelf done: " + success + " success, " + error + " errors (" + time + "ms)");
        return new int[]{success, error};
    }
}
