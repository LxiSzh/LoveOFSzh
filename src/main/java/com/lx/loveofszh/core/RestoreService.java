package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.ClassBytes;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSTrace;

import java.util.HashSet;
import java.util.Set;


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

            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) continue;

            if (cname.startsWith("java.") || cname.startsWith("sun.") || cname.startsWith("jdk.")) continue;

            if (cname.contains(".client.render.")) continue;

            try {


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
