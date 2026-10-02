package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.ClassBytes;
import com.lx.loveofszh.bytecode.ClassStruct;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSConfig;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.TransformService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.List;
import java.util.Set;

/**
 * 启动期批量重写的工作方法（S7 自 LOSCore 拆出）。
 * 依赖 LOSCore 绑定面（getJarPath/getClassBytes/coreTransform/restoreDiffMethod/
 * verbose/EOP_PRESENT/RestoreService），单向调用；
 * LOSCore.scheduleStartupRewrites（绑定壳）调用本类，构成裁决容忍的对。
 */
public final class StartupRewrites {

    private StartupRewrites() {
    }

    public static void applyToLoadedClasses() {
        Set<String> SUCCESSES = new HashSet<>();
        Map<String, Throwable> ERRORS = new HashMap<>();

        Class<?>[] ALL_CLASSES = ClassBytes.getAllLoadedClasses();
        if (ALL_CLASSES == null || ALL_CLASSES.length == 0) {
            System.out.println("[LOS] getAllLoadedClasses returned empty, skip applyToLoadedClasses");
            return;
        }
        LOSCore.verbose("GetClassInstances returned " + ALL_CLASSES.length + " classes");

        // 收集 LOS 自己的类
        Set<String> IMODCLASSES = RestoreService.getImodClasses();
        LOSCore.verbose("IMODCLASSES: " + IMODCLASSES.size() + " classes from " + LOSCore.getJarPath());

        // 收集需要 restore-all 修复的类
        // 只在 restore-all 开启时才执行 diff 计算 — 避免不必要的扫描开销
        Set<String> MODIFY_CLASSES = new HashSet<>();
        boolean restoreAllReloadAll = LOSConfig.get("restore-all").equals("true");
        if (LOSConfig.isEnabled("restore-all")) {
            if (restoreAllReloadAll) {
                for (Class<?> clazz : ALL_CLASSES) {
                    String cname = clazz.getName();
                    if (cname.startsWith("java.")
                            || cname.startsWith("sun.")
                            || cname.startsWith("jdk.")
                            || cname.startsWith("org.objectweb.asm.")
                            || cname.startsWith("com.sun.")
                            || cname.startsWith("javax.")
                            || cname.startsWith("org.lwjgl.")
                            || cname.startsWith("com.mojang.")) {
                        continue;
                    }
                    if (!IMODCLASSES.contains(cname)
                            && Objects.equals(clazz.getClassLoader(), TransformService.getModLoader())) {
                        MODIFY_CLASSES.add(cname);
                    }
                }
                LOSCore.verbose("MODIFY_CLASSES: " + MODIFY_CLASSES.size() + " classes (restore-all=true, skip diff)");
            } else {
                long diffStart = System.currentTimeMillis();
                int scanned = 0;
                int skippedCore = 0;
                for (Class<?> clazz : ALL_CLASSES) {
                    String cname = clazz.getName();
                    if (cname.startsWith("java.")
                            || cname.startsWith("sun.")
                            || cname.startsWith("jdk.")
                            || cname.startsWith("org.objectweb.asm.")
                            || cname.startsWith("com.sun.")
                            || cname.startsWith("javax.")
                            || cname.startsWith("org.lwjgl.")
                            || cname.startsWith("com.mojang.")) {
                        skippedCore++;
                        continue;
                    }
                    if (!IMODCLASSES.contains(cname)
                            && Objects.equals(clazz.getClassLoader(), TransformService.getModLoader())) {
                        byte[] source = LOSCore.getClassBytes(clazz, false);
                        if (source != null) {
                            byte[] core = LOSCore.coreTransform(source, LOSCore.EOP_APPLY_CORES);
                            byte[] now = LOSCore.coreTransform(core, LOSCore.SpongePoweredMixin);
                            if (core != now) {
                                if (!LOSCore.restoreDiffMethod(new ClassStruct(core), new ClassStruct(now)).isEmpty()) {
                                    MODIFY_CLASSES.add(cname);
                                }
                            }
                            scanned++;
                        }
                    }
                }
                long diffTime = System.currentTimeMillis() - diffStart;
                LOSCore.verbose("MODIFY_CLASSES: " + MODIFY_CLASSES.size() + " classes need restore"
                        + " (scanned=" + scanned + ", skippedCore=" + skippedCore + ", " + diffTime + "ms)");
            }
        } else {
            LOSCore.verbose("MODIFY_CLASSES: skipped (restore-all=false)");
        }

        // 遍历已加载类，对需要重定义的类执行 reload
        // 分开关控制：
        //   restore-self   = retransform LOS 自己的类 (IMODCLASSES)
        //   restore-all    = retransform 被篡改的类 (MODIFY_CLASSES)
        boolean restoreSelf = LOSConfig.isEnabled("restore-self");
        boolean restoreAll = LOSConfig.isEnabled("restore-all");
        if (restoreSelf && LOSCore.EOP_PRESENT) {
            RestoreService.DEFERRED_RESTORE_SELF = true;
            restoreSelf = false;
        }
        LOSCore.verbose("reload flags: restore-self=" + restoreSelf + " restore-all=" + restoreAll);

        long reloadStart = System.currentTimeMillis();

        // 批量收集 LOS 自身类（restore-self），稍后一次性 retransform
        // 这样可以把 71 次自旋等待 + JVMTI 调用合并为 1 次，大幅减少开销
        List<Class<?>> losBatch = new ArrayList<>();
        // 非 LOS 类（restore-all）仍逐个处理
        for (Class<?> clazz : ALL_CLASSES) {
            String cname = clazz.getName();
            // 跳过核心 JDK/ASM 类 — retransform 这些类会失败或破坏 JVM
            if (cname.startsWith("java.")
                    || cname.startsWith("sun.")
                    || cname.startsWith("jdk.")
                    || cname.startsWith("org.objectweb.asm.")
                    || cname.startsWith("com.sun.")
                    || cname.startsWith("javax.")
                    || cname.startsWith("org.lwjgl.")
                    || cname.startsWith("com.mojang.")) {
                continue;
            }
            // 跳过 Mixin 类 — 它们是 Mixin 处理器，retransform 会导致失败
            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) {
                continue;
            }
            // 跳过渲染类 — 持有 native 内存/OpenGL 资源/shader 引用，retransform 会导致验证失败或资源泄漏
            if (cname.contains(".client.render.")) {
                continue;
            }
            boolean shouldReload = false;
            if (restoreSelf && IMODCLASSES.contains(cname)) {
                // 跳过 LOSCore 自身 — 正在执行的 init() 栈帧用的字节码若被替换，
                // 后续代码（ReapplyMixinPro 等）会按篡改版本执行（可能直接 return）。
                // LOSCore 自身会在 init() 完成后单独 retransform。
                if (cname.equals(LOSCore.class.getName())) {
                    shouldReload = false;
                } else {
                    losBatch.add(clazz);
                    continue;
                }
            } else if (restoreAll && MODIFY_CLASSES.contains(cname)) {
                shouldReload = true;
            }
            if (shouldReload) {
                Throwable t = RestoreService.reloadClass(clazz, true);
                if (t == null) {
                    SUCCESSES.add(cname);
                } else {
                    ERRORS.put(cname, t);
                }
            }
        }

        // 逐个 RedefineClass LOS 自身类（jar 原始字节码，不经过其他 Transformer）
        if (!losBatch.isEmpty()) {
            long batchStart = System.currentTimeMillis();
            for (Class<?> cls : losBatch) {
                Throwable t = RestoreService.reloadClass(cls, true);
                if (t == null) {
                    SUCCESSES.add(cls.getName());
                } else {
                    ERRORS.put(cls.getName(), t);
                }
            }
            long batchTime = System.currentTimeMillis() - batchStart;
            LOSCore.verbose("LOS redefine: " + losBatch.size() + " classes (" + batchTime + "ms)");
        }

        long reloadTime = System.currentTimeMillis() - reloadStart;
        System.out.println("[LOS] applyToLoadedClasses done: " + SUCCESSES.size() + " success, " + ERRORS.size() + " errors (" + reloadTime + "ms)");
        // 只打印前 20 个失败的类，避免日志过长
        int errPrinted = 0;
        for (String name : ERRORS.keySet()) {
            if (errPrinted++ >= 20) {
                System.out.println("[LOS] ... " + (ERRORS.size() - 20) + " more errors");
                break;
            }
            System.out.println("[LOS] reload failed: " + name);
        }
    }
}
