package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.EnemyCheckInjector;
import com.lx.loveofszh.bytecode.FastStack;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.TransformService;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;


public final class AntiInjector {

    private AntiInjector() {
    }


    public static boolean enableAntiMethodHandleJava() {
        try {

            Class<?> factory = Class.forName("java.lang.invoke.MemberName$Factory", false, null);
            byte[] orig;
            try (java.io.InputStream in = factory.getResourceAsStream(
                    "/java/lang/invoke/MemberName$Factory.class")) {
                if (in != null) {
                    orig = in.readAllBytes();
                } else {

                    java.nio.file.Path p = java.nio.file.Paths.get(java.net.URI.create(
                            "jrt:/java.base/java/lang/invoke/MemberName$Factory.class"));
                    orig = java.nio.file.Files.readAllBytes(p);
                }
            }


            byte[] injected = injectResolveCall(orig);
            if (injected == null) return false;


            try {
                java.lang.instrument.Instrumentation inst =
                        com.lx.loveofszh.service.EnemyPurge.cachedInstrumentation;
                if (inst != null) {
                    System.out.println("[LOS] anti-methodhandle: isModifiableClass(factory)="
                            + inst.isModifiableClass(factory)
                            + " isRedefineSupported=" + inst.isRedefineClassesSupported());
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("AntiInjector.enableAntiMethodHandleJava", ignored);
            }


            int err = redefineClassWithFallback(factory, injected);
            if (err == 0) {
                FastStack.registerGuard("amh", 1,
                        FastStack.newGuard(1, "blocked by LOS AntiMethodHandle"));
            }
            System.out.println("[LOS] anti-methodhandle: redefine err=" + err);

            try {
                TransformService.nativeDumpResolveBytecode(factory);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("AntiInjector.enableAntiMethodHandleJava", ignored);
            }


            return err == 0;
        } catch (Throwable t) {
            System.out.println("[LOS] anti-methodhandle java enable failed: " + t);
            return false;
        }
    }


    private static byte[] injectResolveCall(byte[] orig) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(orig).accept(cn, 0);
            String[][] TARGETS = {

                    {"resolve", "(BLjava/lang/invoke/MemberName;Ljava/lang/Class;IZ)Ljava/lang/invoke/MemberName;"},

                    {"resolveOrFail", "(BLjava/lang/invoke/MemberName;Ljava/lang/Class;ILjava/lang/Class;)Ljava/lang/invoke/MemberName;"},
                    {"resolveOrNull", "(BLjava/lang/invoke/MemberName;Ljava/lang/Class;I)Ljava/lang/invoke/MemberName;"}
            };
            int patched = 0;
            for (MethodNode mn : cn.methods) {
                boolean isTarget = false;
                for (String[] t : TARGETS) {
                    if (t[0].equals(mn.name) && t[1].equals(mn.desc)) {
                        isTarget = true;
                        break;
                    }
                }
                if (!isTarget) continue;


                if (EnemyCheckInjector.insertEnemyCheckIfAbsent(cn, mn, FastStack.GUARD_KEY_PREFIX + "amh",
                        org.objectweb.asm.Type.getReturnType(mn.desc))) patched++;
            }
            if (patched == 0) {
                System.out.println("[LOS] anti-methodhandle: no target method found in MemberName$Factory");
                return null;
            }
            System.out.println("[LOS] anti-methodhandle: injected into " + patched + " resolve method(s)");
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
            System.out.println("[LOS] anti-methodhandle: ASM inject failed: " + t);
            return null;
        }
    }


    public static boolean enableAntiReflectJava() {
        try {
            String[] fieldTargets = {"get", "set",
                    "getBoolean", "getByte", "getChar", "getShort", "getInt", "getLong", "getFloat", "getDouble",
                    "setBoolean", "setByte", "setChar", "setShort", "setInt", "setLong", "setFloat", "setDouble"};
            String[] methodTargets = {"invoke"};
            boolean fieldOk = redefineWithEnemyCheck("java.lang.reflect.Field", fieldTargets);
            boolean methodOk = redefineWithEnemyCheck("java.lang.reflect.Method", methodTargets);
            return fieldOk || methodOk;
        } catch (Throwable t) {
            System.out.println("[LOS] anti-reflect java enable failed: " + t);
            return false;
        }
    }


    public static boolean enableAntiUnsafeJava() {
        try {


            String[] writeTargets = {
                    "putInt", "putIntVolatile", "putOrderedInt", "putIntRelease",
                    "putLong", "putLongVolatile", "putOrderedLong", "putLongRelease",
                    "getAndSetInt", "getAndAddInt", "getAndSetLong", "getAndAddLong",
                    "compareAndSetInt", "compareAndSwapInt",
                    "compareAndSetLong", "compareAndSwapLong",
                    "compareAndExchangeInt", "compareAndExchangeLong"
            };
            return redefineWithEnemyCheck("sun.misc.Unsafe", new String[0], writeTargets,
                    "blocked by LOS AntiUnsafe", "anti-unsafe", true)
                    | enableAntiUnsafeJdkInternal();
        } catch (Throwable t) {
            System.out.println("[LOS] anti-unsafe java enable failed: " + t);
            return false;
        }
    }


    private static boolean enableAntiUnsafeJdkInternal() {
        System.out.println("[LOS] anti-unsafe-jdk: disabled (renamed natives cannot re-bind by JNI name; see $$lo_ UnsatisfiedLinkError)");
        return false;
    }


    public static boolean enableAntiExecJava() {
        try {
            return redefineWithEnemyCheck("java.lang.ProcessBuilder",
                    new String[]{"start"}, "blocked by LOS AntiExec", "anti-exec");
        } catch (Throwable t) {
            System.out.println("[LOS] anti-exec java enable failed: " + t);
            return false;
        }
    }


    private static int redefineClassWithFallback(Class<?> cls, byte[] bytes) {

        try {
            Object result = JSNI.request("RedefineClass", cls, bytes);
            int err = (result instanceof Integer) ? (Integer) result : -999;
            if (err == 0) return 0;
            System.out.println("[LOS] redefine: native err=" + err + " for " + cls.getName()
                    + ", falling back to Java Instrumentation");
        } catch (Throwable t) {
            System.out.println("[LOS] redefine: native unavailable (" + t + ") for " + cls.getName()
                    + ", falling back to Java Instrumentation");
        }


        try {
            java.lang.instrument.Instrumentation inst =
                    com.lx.loveofszh.service.EnemyPurge.cachedInstrumentation;
            if (inst != null && inst.isRedefineClassesSupported()) {
                inst.redefineClasses(new java.lang.instrument.ClassDefinition(cls, bytes));
                System.out.println("[LOS] redefine: java Instrumentation OK for " + cls.getName());
                return 0;
            }
            System.out.println("[LOS] redefine: java Instrumentation unavailable or unsupported for " + cls.getName());
        } catch (Throwable t) {
            System.out.println("[LOS] redefine: java Instrumentation failed for " + cls.getName() + ": " + t);
        }
        return -1;
    }


    private static boolean redefineWithEnemyCheck(String className, String[] targetNames) {
        boolean isReflect = className.startsWith("java.lang.reflect.");
        return redefineWithEnemyCheck(className, targetNames,
                isReflect ? "blocked by LOS AntiReflect" : "blocked by LOS AntiUnsafe",
                isReflect ? "anti-reflect" : "anti-unsafe");
    }


    private static boolean redefineWithEnemyCheck(String className, String[] targetNames,
                                                  String blockMsg, String logTag) {
        return redefineWithEnemyCheck(className, targetNames, new String[0], blockMsg, logTag, true);
    }


    private static boolean redefineWithEnemyCheck(String className, String[] entryTargets,
                                                  String[] writeTargets,
                                                  String blockMsg, String logTag,
                                                  boolean silentBlock) {
        try {
            Class<?> cls = Class.forName(className, false, null);
            byte[] orig;
            try (java.io.InputStream in = cls.getResourceAsStream("/" + className.replace('.', '/') + ".class")) {
                if (in != null) {
                    orig = in.readAllBytes();
                } else {

                    String module = cls.getModule().getName();
                    if (module == null) module = "java.base";
                    java.nio.file.Path p = java.nio.file.Paths.get(java.net.URI.create(
                            "jrt:/" + module + "/" + className.replace('.', '/') + ".class"));
                    orig = java.nio.file.Files.readAllBytes(p);
                }
            }
            String entryKey = FastStack.GUARD_KEY_PREFIX + logTag;
            String writeKey = FastStack.GUARD_KEY_PREFIX + logTag + "-klass";
            ClassNode cn = new ClassNode();
            new ClassReader(orig).accept(cn, 0);
            java.util.Set<String> entryNames = new java.util.HashSet<>(java.util.Arrays.asList(entryTargets));
            java.util.Set<String> writeNames = new java.util.HashSet<>(java.util.Arrays.asList(writeTargets));
            int patched = 0;
            for (MethodNode mn : cn.methods) {
                if (mn.instructions == null || mn.instructions.size() == 0) continue;
                boolean isEntry = entryNames.contains(mn.name);
                boolean isWrite = writeNames.contains(mn.name)

                        && mn.desc.startsWith("(Ljava/lang/Object;J");
                if (!isEntry && !isWrite) continue;
                if (isEntry) {
                    if (EnemyCheckInjector.insertEnemyCheckIfAbsent(cn, mn, entryKey,
                            silentBlock ? org.objectweb.asm.Type.getReturnType(mn.desc) : null)) patched++;
                }
                if (isWrite) {
                    if (insertKlassWriteCheckIfAbsent(cn, mn, writeKey,
                            org.objectweb.asm.Type.getReturnType(mn.desc))) patched++;
                }
            }
            if (patched == 0) {

                boolean already = EnemyCheckInjector.hasLdcConstant(cn, entryKey) || EnemyCheckInjector.hasLdcConstant(cn, writeKey);
                if (already) {
                    FastStack.registerGuard(logTag, 1, FastStack.newGuard(1, blockMsg));
                    FastStack.registerGuard(logTag + "-klass", 1, FastStack.newKlassWriteGuard(1));
                    System.out.println("[LOS] " + logTag + ": " + className + " already patched (guards re-registered)");
                    return true;
                }
                System.out.println("[LOS] " + logTag + ": no target method patched in " + className);
                return false;
            }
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
            int err = redefineClassWithFallback(cls, cw.toByteArray());
            if (err == 0) {
                FastStack.registerGuard(logTag, 1, FastStack.newGuard(1, blockMsg));
                FastStack.registerGuard(logTag + "-klass", 1, FastStack.newKlassWriteGuard(1));
            }
            System.out.println("[LOS] " + logTag + ": " + className
                    + " redefine err=" + err + " (patched " + patched + " methods)");
            return err == 0;
        } catch (Throwable t) {
            System.out.println("[LOS] " + logTag + ": " + className + " failed: " + t);
            return false;
        }
    }


    private static InsnList buildKlassWriteCheck(String propKey, int fnSlot, int rSlot,
                                                 org.objectweb.asm.Type retType) {
        LabelNode L_call = new LabelNode();
        LabelNode L_allow = new LabelNode();
        InsnList insns = new InsnList();

        insns.add(new VarInsnNode(Opcodes.LLOAD, 2));
        insns.add(new LdcInsnNode((long) 8));
        insns.add(new InsnNode(Opcodes.LCMP));
        insns.add(new JumpInsnNode(Opcodes.IFNE, L_allow));
        insns.add(L_call);

        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System",
                "getProperties", "()Ljava/util/Properties;", false));
        insns.add(new LdcInsnNode(propKey));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Properties",
                "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        insns.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/util/function/Function"));
        insns.add(new VarInsnNode(Opcodes.ASTORE, fnSlot));

        insns.add(new VarInsnNode(Opcodes.ALOAD, fnSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_allow));

        insns.add(new VarInsnNode(Opcodes.ALOAD, fnSlot));
        insns.add(new VarInsnNode(Opcodes.LLOAD, 2));
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Long",
                "valueOf", "(J)Ljava/lang/Long;", false));
        insns.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function",
                "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        insns.add(new VarInsnNode(Opcodes.ASTORE, rSlot));

        insns.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_allow));

        switch (retType.getSort()) {
            case org.objectweb.asm.Type.VOID:
                insns.add(new InsnNode(Opcodes.RETURN));
                break;
            case org.objectweb.asm.Type.LONG:
                insns.add(new InsnNode(Opcodes.LCONST_0));
                insns.add(new InsnNode(Opcodes.LRETURN));
                break;
            case org.objectweb.asm.Type.FLOAT:
                insns.add(new InsnNode(Opcodes.FCONST_0));
                insns.add(new InsnNode(Opcodes.FRETURN));
                break;
            case org.objectweb.asm.Type.DOUBLE:
                insns.add(new InsnNode(Opcodes.DCONST_0));
                insns.add(new InsnNode(Opcodes.DRETURN));
                break;
            case org.objectweb.asm.Type.ARRAY:
            case org.objectweb.asm.Type.OBJECT:
                insns.add(new InsnNode(Opcodes.ACONST_NULL));
                insns.add(new InsnNode(Opcodes.ARETURN));
                break;
            default:
                insns.add(new InsnNode(Opcodes.ICONST_0));
                insns.add(new InsnNode(Opcodes.IRETURN));
                break;
        }
        insns.add(L_allow);
        return insns;
    }


    private static boolean insertKlassWriteCheckIfAbsent(ClassNode cn, MethodNode mn, String propKey,
                                                         org.objectweb.asm.Type retType) {
        for (Object o : mn.instructions.toArray()) {
            if (o instanceof LdcInsnNode && propKey.equals(((LdcInsnNode) o).cst)) return false;
        }
        int fnSlot = mn.maxLocals;
        int rSlot = mn.maxLocals + 1;
        mn.maxLocals += 2;
        mn.instructions.insert(buildKlassWriteCheck(propKey, fnSlot, rSlot, retType));
        return true;
    }


    public static boolean triggerAntiReflect() {
        try {
            JSNI.request("SetAntiReflect", true);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("AntiInjector.triggerAntiReflect", ignored);
        }
        boolean ok = enableAntiReflectJava();
        System.out.println("[LOS] anti-reflect manual trigger: " + (ok ? "ok" : "failed"));
        return ok;
    }


    public static boolean triggerAntiUnsafe() {
        try {
            JSNI.request("SetAntiUnsafe", true);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("AntiInjector.triggerAntiUnsafe", ignored);
        }
        boolean ok = enableAntiUnsafeJava();
        System.out.println("[LOS] anti-unsafe manual trigger: " + (ok ? "ok" : "failed"));
        return ok;
    }


    public static boolean triggerAntiMethodHandle() {
        try {
            JSNI.request("SetAntiMethodHandle", true);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("AntiInjector.triggerAntiMethodHandle", ignored);
        }
        boolean ok = enableAntiMethodHandleJava();
        System.out.println("[LOS] anti-methodhandle manual trigger: " + (ok ? "ok" : "failed"));
        return ok;
    }
}
