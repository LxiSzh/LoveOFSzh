package com.lx.loveofszh.jni;

import com.lx.loveofszh.service.TransformService;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.util.Set;

/**
 * 资源解密层辅助类（自包含，仅引用 java.base）。
 * <p>
 * 由 native DefineClass(loader=null) 定义进引导类加载器，供被重定义的
 * java.lang.ClassLoader.getResourceAsStream 直接引用（跨加载器常量池解析）。
 * <p>
 * 安全设计（2026-08-15 加固）：
 * - 密钥与算法【不在 Java 层】：dec 是 native 方法（JNI 导出
 * Java_com_lx_loveofszh_nativebridge_LosResDec_dec），实现在 DLL 内，
 * 离线解包 jar 只能拿到密文，拿不到密钥材料。
 * - openDecrypted 带调用方校验：仅当直接调用者是 java.lang.ClassLoader
 * .getResourceAsStream（重定义注入点）时才解密；敌方直接调用本方法
 * 拿到的是 null（拿到密文也没用，无密钥）。
 * - getResourceAsStream 注入点另有调用方白名单（见 TransformService），
 * 白名单外的调用者（敌方）读到的仍是密文。
 */
public final class LosResDec {

    private LosResDec() {
    }

    /**
     * native 解密：实现于 los_klass_guard.dll（los_decrypt，SHA-256 密钥流）。
     */
    private static native byte[] dec(String internalName, byte[] enc);

    private static final StackWalker WALKER =
            StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE));

    /**
     * 读取并解密 com/lx 类资源。明文类（解密头不是 CAFEBABE）返回 null，
     * 由原始 getResourceAsStream 逻辑直读。解密失败/资源不存在也返回 null。
     */
    public static InputStream openDecrypted(ClassLoader cl, String name) {
        if (cl == null || name == null) return null;
        // 调用方校验（StackWalker.getCallerClass，非 @CallerSensitive 环境安全）：
        // 直接调用者必须是注入点 ClassLoader.getResourceAsStream，其他调用者一律拒绝。
        try {
            Class<?> caller = WALKER.getCallerClass();
            if (caller == null || !"java.lang.ClassLoader".equals(caller.getName())) return null;
        } catch (Throwable t) {
            return null;
        }
        try {
            URL url = cl.getResource(name); // 虚调用：分派到各 loader 自己的实现（不递归）
            if (url == null) return null;
            byte[] enc;
            try (InputStream is = url.openStream()) {
                if (is == null) return null;
                enc = is.readAllBytes();
            }
            String internal = name.substring(0, name.length() - 6);
            byte[] out = dec(internal, enc);
            if (out != null && out.length >= 4
                    && (out[0] & 0xFF) == 0xCA && (out[1] & 0xFF) == 0xFE
                    && (out[2] & 0xFF) == 0xBA && (out[3] & 0xFF) == 0xBE) {
                return new ByteArrayInputStream(out);
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }
}
