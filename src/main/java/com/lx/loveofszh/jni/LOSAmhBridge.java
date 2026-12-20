package com.lx.loveofszh.jni;

import java.util.Set;


public final class LOSAmhBridge {

    private static volatile boolean ENABLED = false;


    private static final String[] TRUSTED = {
            "com.lx.loveofszh.",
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

            System.out.println("[LOS] blocked by LOS AntiMethodHandle(bridge): " + cn);
            throw new SecurityException("blocked by LOS AntiMethodHandle");
        } catch (SecurityException se) {
            throw se;
        } catch (Throwable t) {

        }
    }

    private static boolean isTrusted(String cn) {
        for (int i = 0; i < TRUSTED.length; i++) {
            if (cn.startsWith(TRUSTED[i])) return true;
        }
        return false;
    }
}
