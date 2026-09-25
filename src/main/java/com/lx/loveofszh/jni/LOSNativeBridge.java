package com.lx.loveofszh.jni;

import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.TransformService;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * LOS 专用引导类（明文入口，体积小 → 混淆脚本对它做全套强混淆）。
 * <p>
 * 职责：把「加载 native DLL + 类字节解密」这两个入口功能收拢到这一个类里，
 * 让入口明文面最小化，其余真正的业务逻辑（TransformService 等）也能得到更强的混淆。
 * <p>
 * 注意：本类必须保持可被提前加载（加载 native 的类不能加密），
 * 但因其只包含极少的声明与加载逻辑，可被整套静态混淆（字符串/数字/垃圾/不透明谓词）
 * 而不影响启动。
 */
public final class LOSNativeBridge {

    private static volatile boolean dllLoaded = false;

    /**
     * 类字节解密（算法/密钥内置 DLL）。Service 层读取伪目录密文后调用。
     */
    public static native byte[] nativeDecrypt(String className, byte[] encrypted);

    /**
     * 加载 native DLL（los_klass_guard_x64.dll）。
     * 幂等：重复调用直接返回。失败返回 false（调用方自行处理）。
     */
    public static synchronized boolean ensureLoaded() {
        if (dllLoaded) return true;
        synchronized (System.getProperties()) {
            String sharedPath = System.getProperty("los.native.loaded.path");
            if (sharedPath != null && !sharedPath.isEmpty()) return false;
            // EarlyWindowProvider / TransformService 可能已经加载过同一 native.
            // 不要再次从资源解压到新临时路径后 System.load，避免同 JVM 多份 DLL 实例。
            if (TransformService.isDllLoaded() || LOSEarlyWindowProvider.kgDllEarlyLoaded) {
                dllLoaded = true;
                return true;
            }
            try {
                String dllName = "los_klass_guard_x64.dll";
                Path tempDll = Files.createTempFile("los_klass_guard", ".dll");
                try (InputStream is = LOSNativeBridge.class.getClassLoader().getResourceAsStream(dllName)) {
                    if (is != null) {
                        Files.copy(is, tempDll, StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        Path devPath = Paths.get("src", "main", "native", dllName);
                        if (Files.exists(devPath)) {
                            Files.copy(devPath, tempDll, StandardCopyOption.REPLACE_EXISTING);
                        } else {
                            return false;
                        }
                    }
                }
                System.load(tempDll.toAbsolutePath().toString());
                System.setProperty("los.native.loaded.path", tempDll.toAbsolutePath().toString());
                tempDll.toFile().deleteOnExit();
                dllLoaded = true;
                return true;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    public static boolean isLoaded() {
        return dllLoaded;
    }

    public static void markLoaded() {
        dllLoaded = true;
    }
}
