package com.lx.loveofszh.nativebridge;

import java.util.Set;

/**
 * LOS AntiMethodHandle 桥接类（自包含，仅引用 java.base 类）。
 * <p>
 * 由 Unsafe.defineClass(loader=null) 定义进引导类加载器，从而能被引导加载器
 * 中的 java.lang.invoke.MemberName$Factory 直接引用（跨加载器常量池解析）。
 * <p>
 * LOS 端把 invokestatic LOSAmhBridge.checkCaller()V 注入到 MemberName$Factory.resolve
 * 方法入口；每次敌方 MethodHandle 解析都会触发本方法，按调用栈白名单放行/拦截。
 * <p>
 * 注意：本类不得引用任何其他 com.lx 类（否则引导加载器无法解析）。
 */
public final class LOSAmhBridge {

    private static volatile boolean ENABLED = false;

    /**
     * 调用栈白名单前缀（与 native g_reflectWhitelist 保持一致）。
     */
    private static final String[] TRUSTED = {
            "com.lx.loveofszh.",
            "plz.lizi.supersteve.",
            "net.minecraftforge.",
            "cpw.mods.modlauncher.",
            "cpw.mods.gross.",
            "org.spongepowered.asm.",
            "org.spongepowered.mixin.",
            "java.lang.reflect.",
            "java.",
            "sun.",
            "jdk.",
            "com.mojang.",
            "net.minecraft.",
            "org.lwjgl.",
            "com.google.gson.",
            "com.google.common.",
            "org.slf4j.",
            "org.apache.logging.log4j.",
            "kotlin."
    };

    private LOSAmhBridge() {
    }

    public static void setEnabled(boolean v) {
        ENABLED = v;
    }

    private static final StackWalker WALKER =
            StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE));

    /**
     * 由 MemberName$Factory.resolve 入口调用。
     * StackWalker 惰性遍历（本类不得引用其他 com.lx 类，故内联实现）：
     * walk 起点为 checkCaller 自身，skip(2) 跳过自身与 resolve 注入帧，
     * 首个可见帧即直接业务调用者：命中白名单 → 放行；否则抛 SecurityException 阻断。
     */
    public static void checkCaller() {
        if (!ENABLED) return;
        try {
            String cn = WALKER.walk(s -> s.skip(2).limit(64)
                    .map(StackWalker.StackFrame::getDeclaringClass)
                    .map(Class::getName)
                    .filter(n -> n != null && !n.isEmpty())
                    .findFirst().orElse(null));
            if (cn == null) return;
            if (isTrusted(cn)) return;
            // 拦截即打印；异常照抛，敌方自己 catch 后静默失败
            System.out.println("[LOS] blocked by LOS AntiMethodHandle(bridge): " + cn);
            throw new SecurityException("blocked by LOS AntiMethodHandle");
        } catch (SecurityException se) {
            throw se;
        } catch (Throwable t) {
            // walker 故障放行，避免打断正常 MethodHandle 解析
        }
    }

    private static boolean isTrusted(String cn) {
        for (int i = 0; i < TRUSTED.length; i++) {
            if (cn.startsWith(TRUSTED[i])) return true;
        }
        return false;
    }
}
