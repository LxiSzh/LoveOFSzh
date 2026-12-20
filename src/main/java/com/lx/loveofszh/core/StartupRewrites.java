package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.ClassBytes;
import com.lx.loveofszh.bytecode.ClassStruct;
import com.lx.loveofszh.service.LOSConfig;
import com.lx.loveofszh.service.TransformService;

import java.util.*;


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


        Set<String> IMODCLASSES = RestoreService.getImodClasses();
        LOSCore.verbose("IMODCLASSES: " + IMODCLASSES.size() + " classes from " + LOSCore.getJarPath());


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


        boolean restoreSelf = LOSConfig.isEnabled("restore-self");
        boolean restoreAll = LOSConfig.isEnabled("restore-all");
        LOSCore.verbose("reload flags: restore-self=" + restoreSelf + " restore-all=" + restoreAll);

        long reloadStart = System.currentTimeMillis();


        List<Class<?>> losBatch = new ArrayList<>();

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

            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) {
                continue;
            }

            if (cname.contains(".client.render.")) {
                continue;
            }
            boolean shouldReload = false;
            if (restoreSelf && IMODCLASSES.contains(cname)) {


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
