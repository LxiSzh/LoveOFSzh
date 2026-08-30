package com.lx.loveofszh.service;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * LOS Klass Guard — Java 桥接类
 * <p>
 * 加载原生 DLL，通过 ASM 生成 sun.misc.Unsafe 的补丁字节码，
 * 再通过 JNI 触发 JVM TI RetransformClasses 重定义 Unsafe 类，
 * 在 putInt/putIntVolatile 中注入守卫代码，阻止外部 Mod 修改
 * LivingEntity / LoveOFSzhSword 的 klass 指针。
 */
public final class LOSKlassGuard {

    private static volatile boolean installed = false;
    private static volatile boolean dllLoaded = false;
    private static volatile String lastError = null;

    private static final java.util.Set<Class<?>> PROTECTED_CLASSES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static {
        try { PROTECTED_CLASSES.add(net.minecraft.world.entity.LivingEntity.class); } catch (Throwable ignored) {}
        try { PROTECTED_CLASSES.add(net.minecraft.world.entity.player.Player.class); } catch (Throwable ignored) {}
        try { PROTECTED_CLASSES.add(net.minecraft.client.player.LocalPlayer.class); } catch (Throwable ignored) {}
        try { PROTECTED_CLASSES.add(net.minecraft.server.level.ServerPlayer.class); } catch (Throwable ignored) {}
        try { PROTECTED_CLASSES.add(com.lx.loveofszh.entity.LxEntity.class); } catch (Throwable ignored) {}
        try { PROTECTED_CLASSES.add(com.lx.loveofszh.entity.nineonewither.NinetyOneWither.class); } catch (Throwable ignored) {}
        try { PROTECTED_CLASSES.add(com.lx.loveofszh.item.LoveOFSzhSword.class); } catch (Throwable ignored) {}
    }

    // ==================== 公开 API ====================

    /**
     * 注入 Unsafe 补丁。幂等，多次调用无副作用。
     *
     * @return true 表示补丁已安装（或 DLL 不可用时降级到 Java 监控）
     */
    public static boolean install() {
        // NativeKlassPtrProtect 已完整移除 — install 不再加载 DLL 或检查 config
        // DLL 加载由 TransformService/LOSEarlyWindowProvider 负责
        installed = true;
        return true;
    }

    public static boolean isInstalled() { return installed; }
    public static String getLastError() { return lastError; }

    public static boolean isProtectedClass(Object obj) {
        if (!(obj instanceof Class<?> clazz)) return false;
        if (PROTECTED_CLASSES.contains(clazz)) return true;
        for (Class<?> prot : PROTECTED_CLASSES) {
            if (prot.isAssignableFrom(clazz)) return true;
        }
        return false;
    }

    public static void registerProtectedClass(Class<?> clazz) {
        if (clazz != null) PROTECTED_CLASSES.add(clazz);
    }

    /**
     * 周期性校验受保护类的完整性，对被篡改的类自动 RedefineClass 还原。
     * 由 ServiceGuard watchdog 每 10 轮调用一次。
     *
     * @return 本次还原的类数量
     */
    public static int periodicKlassCheck() {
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
            }
        }
        return restored;
    }

    // ==================== 原生 DLL 加载 ====================

    private static boolean loadNativeDll() {
        if (TransformService.isDllLoaded() || LOSEarlyWindowProvider.kgDllEarlyLoaded) {
            return true;
        }
        try {
            String dllName = "los_klass_guard_x64.dll";
            Path tempDll = Files.createTempFile("los_klass_guard", ".dll");
            try (InputStream is = LOSKlassGuard.class.getClassLoader().getResourceAsStream(dllName)) {
                if (is != null) {
                    Files.copy(is, tempDll, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Path devPath = Path.of("src", "main", "native", dllName);
                    if (Files.exists(devPath)) {
                        Files.copy(devPath, tempDll, StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        System.out.println("[LOS] DLL not found in resources or dev path");
                        return false;
                    }
                }
            }
            System.load(tempDll.toAbsolutePath().toString());
            tempDll.toFile().deleteOnExit();
            System.out.println("[LOS] DLL loaded from: " + tempDll.toAbsolutePath());
            return true;
        } catch (Throwable t) {
            lastError = t.getMessage();
            System.out.println("[LOS] DLL load failed: " + lastError);
            t.printStackTrace(System.out);
            return false;
        }
    }

    private static void setInstalledFallback() {
        installed = true;
    }

    // generatePatchedUnsafe 已移除（NativeKlassPtrProtect 完整移除）
    // 不再通过 ASM 生成 putInt/putIntVolatile 守卫字节码
    // replaceClass 直接用 Unsafe 写 klass 指针，不做拦截

    // ==================== 原生回调 ====================

    /** 原生 DLL 错误回调（jvmti 操作失败时调用） */
    @SuppressWarnings("unused")
    private static void onNativeError(String msg) {
        System.err.println("[LOS] native guard error: " + msg);
        lastError = msg;
    }

    /** 原生 DLL 警告回调（jvmti 不可用时调用） */
    @SuppressWarnings("unused")
    private static void onNativeWarn(String msg) {
        System.out.println("[LOS] native guard warn: " + msg);
    }

    /** 由原生 agent 线程调用，恢复被篡改的玩家类 */
    @SuppressWarnings("unused")
    private static void restorePlayerClass(net.minecraft.client.player.LocalPlayer player) {
        try {
            com.lx.loveofszh.item.LoveOFSzhSword.replaceClass(player,
                com.lx.loveofszh.ReClasses.Client.ClientGodPlayer.class);
        } catch (Throwable ignored) {}
    }
}
