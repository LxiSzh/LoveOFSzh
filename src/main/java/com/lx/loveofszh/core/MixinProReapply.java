package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.ClassBytes;
import com.lx.loveofszh.bytecode.MixinNext;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.TransformService;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.*;


public final class MixinProReapply {

    private MixinProReapply() {
    }

    static final java.util.concurrent.atomic.AtomicBoolean REAPPLY_MIXINPRO_RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile int LAST_REAPPLY_MIXINPRO_COUNT = 0;

    public static byte[] reapplyMixinPro(byte[] bytes, String vmName) {
        if (bytes == null || bytes.length == 0) return null;
        try {
            ClassReader cr = new ClassReader(bytes);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, 0);


            if ((cn.access & Opcodes.ACC_INTERFACE) != 0) return null;


            MixinNext mixin = TransformService.getMixin();
            if (mixin == null) return null;
            int applied = mixin.accept(cn);
            if (applied <= 0) return null;


            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
                @Override
                protected String getCommonSuperClass(String type1, String type2) {
                    try {
                        return super.getCommonSuperClass(type1, type2);
                    } catch (Throwable t) {
                        return "java/lang/Object";
                    }
                }
            };
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOS] mixin reapply error");
            return null;
        }
    }

    private static byte[] getOriginalClassBytesForReapply(Class<?> cls) {
        if (cls == null) return null;
        byte[] raw = LOSCore.getClassBytes(cls, false);
        if (raw == null || raw.length == 0) return null;
        return LOSCore.coreTransform(raw);
    }

    private static boolean sameClassSchema(ClassNode baseline, ClassNode patched) {
        if (baseline == null || patched == null
                || !Objects.equals(baseline.name, patched.name)
                || !Objects.equals(baseline.superName, patched.superName)
                || !Objects.equals(baseline.interfaces, patched.interfaces)) {
            return false;
        }
        if (baseline.fields.size() != patched.fields.size()
                || baseline.methods.size() != patched.methods.size()) return false;
        for (int i = 0; i < baseline.fields.size(); i++) {
            FieldNode a = baseline.fields.get(i);
            FieldNode b = patched.fields.get(i);
            if (!Objects.equals(a.name, b.name) || !Objects.equals(a.desc, b.desc)
                    || a.access != b.access) return false;
        }
        for (int i = 0; i < baseline.methods.size(); i++) {
            MethodNode a = baseline.methods.get(i);
            MethodNode b = patched.methods.get(i);
            if (!Objects.equals(a.name, b.name) || !Objects.equals(a.desc, b.desc)
                    || a.access != b.access) return false;
        }
        return true;
    }

    private static boolean matchesLoadedSchema(Class<?> cls, ClassNode patched) {
        if (cls == null || patched == null) return false;
        try {
            String loadedSuper = cls.getSuperclass() != null ? cls.getSuperclass().getName().replace('.', '/') : null;
            if (!Objects.equals(loadedSuper, patched.superName)) return false;

            java.util.Set<String> loadedMethods = new java.util.HashSet<>();
            for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
                if (m.isSynthetic()) continue;
                loadedMethods.add(m.getName() + org.objectweb.asm.Type.getMethodDescriptor(m));
            }
            java.util.Set<String> patchedMethods = new java.util.HashSet<>();
            for (MethodNode mn : patched.methods) {
                if ((mn.access & Opcodes.ACC_SYNTHETIC) != 0) continue;
                patchedMethods.add(mn.name + mn.desc);
            }
            if (!patchedMethods.containsAll(loadedMethods)) return false;

            java.util.Set<String> loadedFields = new java.util.HashSet<>();
            for (java.lang.reflect.Field f : cls.getDeclaredFields()) {
                if (f.isSynthetic()) continue;
                loadedFields.add(f.getName() + org.objectweb.asm.Type.getDescriptor(f.getType()));
            }
            java.util.Set<String> patchedFields = new java.util.HashSet<>();
            for (FieldNode fn : patched.fields) {
                if ((fn.access & Opcodes.ACC_SYNTHETIC) != 0) continue;
                patchedFields.add(fn.name + fn.desc);
            }
            if (!patchedFields.containsAll(loadedFields)) return false;

            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int reapplyMixinProSelective() {
        MixinNext mixin = TransformService.getMixin();
        if (mixin == null) {
            System.out.println("[LOS] MixinPro: MixinNext not initialized, skip");
            return 0;
        }

        Set<String> targetClassNames = mixin.getTargetClassNames();
        LOSCore.verbose("MixinPro targets: " + targetClassNames.size() + " unique classes");


        Set<Class<?>> targetClasses = new HashSet<>();
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        for (String name : targetClassNames) {
            for (ClassLoader loader : new ClassLoader[]{contextLoader, LOSCore.class.getClassLoader(), ClassLoader.getSystemClassLoader()}) {
                if (loader == null) continue;
                try {
                    targetClasses.add(Class.forName(name, false, loader));
                    break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("MixinProReapply.reapplyMixinProSelective", ignored);
                }
            }
        }
        LOSCore.verbose("MixinPro targets loaded: " + targetClasses.size() + " classes");


        Class<?>[] allClasses = ClassBytes.getAllLoadedClasses();
        for (Class<?> cls : allClasses) {
            if (targetClassNames.contains(cls.getName())) targetClasses.add(cls);
        }


        int skippedOwned = 0;
        Set<Class<?>> matched = new HashSet<>();
        for (Class<?> cls : allClasses) {
            if (LOSCore.isLosOwnedClass(cls)) {
                skippedOwned++;
                continue;
            }
            for (Class<?> target : targetClasses) {
                if (target.isAssignableFrom(cls)) {
                    matched.add(cls);
                    break;
                }
            }
        }
        System.out.println("[LOS] MixinPro: " + matched.size() + " classes matched (from " + allClasses.length
                + " loaded, skippedOwned=" + skippedOwned + ")");

        List<Class<?>> classes = new ArrayList<>(matched);
        int filtered = 0;
        for (Iterator<Class<?>> it = classes.iterator(); it.hasNext(); ) {
            Class<?> cls = it.next();
            if (cls.isArray() || cls.isPrimitive() || cls.isHidden()) {
                it.remove();
                filtered++;
            }
        }
        classes.sort(Comparator.comparing(Class::getName));
        int[] counts = new int[2];
        int schemaSkipped = 0;
        Map<Integer, Integer> resultCodes = new TreeMap<>();
        long start = System.currentTimeMillis();
        for (Class<?> cls : classes) {
            try {

                byte[] source = getOriginalClassBytesForReapply(cls);
                if (source == null || source.length == 0) {
                    counts[1]++;
                    resultCodes.merge(-2, 1, Integer::sum);
                    continue;
                }
                ClassNode baseline = new ClassNode(Opcodes.ASM9);
                new ClassReader(source).accept(baseline, ClassReader.SKIP_DEBUG);
                byte[] patched = reapplyMixinPro(source, cls.getName().replace('.', '/'));
                if (patched == null || patched.length == 0) {
                    counts[1]++;
                    resultCodes.merge(-3, 1, Integer::sum);
                    continue;
                }
                ClassNode patchedNode = new ClassNode(Opcodes.ASM9);
                new ClassReader(patched).accept(patchedNode, ClassReader.SKIP_DEBUG);

                if (!sameClassSchema(baseline, patchedNode)) {
                    schemaSkipped++;
                    resultCodes.merge(-4, 1, Integer::sum);
                    LOSCore.verbose("MixinPro schema changed, skip: " + cls.getName());
                    continue;
                }


                if (!matchesLoadedSchema(cls, patchedNode)) {
                    schemaSkipped++;
                    resultCodes.merge(-5, 1, Integer::sum);
                    LOSCore.verbose("MixinPro loaded-schema mismatch, skip: " + cls.getName());
                    continue;
                }
                Object result = JSNI.request("RedefineClass", cls, patched);
                int code = result instanceof Integer ? (Integer) result : -1;
                resultCodes.merge(code, 1, Integer::sum);
                if (code == 0) {
                    counts[0]++;
                } else {
                    counts[1]++;
                    LOSCore.verbose("MixinPro redefine failed: " + cls.getName() + " (err=" + result + ")");
                }
            } catch (Throwable t) {
                counts[1]++;
                resultCodes.merge(-1, 1, Integer::sum);
                LOSCore.verbose("MixinPro redefine failed: " + cls.getName() + " (" + t + ")");
            }
        }
        long time = System.currentTimeMillis() - start;
        System.out.println("[LOS] MixinPro done: " + counts[0] + " success, " + counts[1] + " errors"
                + " (skippedOwned=" + skippedOwned + ", filtered=" + filtered
                + ", schemaSkipped=" + schemaSkipped + ", resultCodes=" + resultCodes + ", " + time + "ms)");
        return counts[0];
    }

    public static boolean startReapplyMixinProAsync() {
        if (!REAPPLY_MIXINPRO_RUNNING.compareAndSet(false, true)) return false;
        Thread worker = new Thread(() -> {
            System.out.println("[LOS] ReapplyMixinPro: async retransform phase started");
            try {

                LOSCore.REAPPLYING_MIXINPRO = true;
                Object result = JSNI.requestWithTimeout("ReapplyMixinPro", 300_000L);
                LAST_REAPPLY_MIXINPRO_COUNT = result instanceof Integer ? (Integer) result : 0;
                System.out.println("[LOS] ReapplyMixinPro: async complete count=" + LAST_REAPPLY_MIXINPRO_COUNT
                        + (result instanceof Integer ? "" : " (native error: " + result + ")"));
            } catch (Throwable t) {
                LAST_REAPPLY_MIXINPRO_COUNT = 0;
                System.out.println("[LOS] ReapplyMixinPro: async failed: " + t);
            } finally {
                LOSCore.REAPPLYING_MIXINPRO = false;
                REAPPLY_MIXINPRO_RUNNING.set(false);
            }
        }, "LOS-ReapplyMixinPro");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    public static boolean isReapplyMixinProRunning() {
        return REAPPLY_MIXINPRO_RUNNING.get();
    }

    public static int getLastReapplyMixinProCount() {
        return LAST_REAPPLY_MIXINPRO_COUNT;
    }
}
