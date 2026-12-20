package com.lx.loveofszh.bytecode;

import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSTrace;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;


public final class EnemyCheckInjector {

    private EnemyCheckInjector() {
    }


    public static boolean installAsmGuard() {
        String[][] targets = {
                {"org.objectweb.asm.ClassReader", "accept"},
                {"org.objectweb.asm.ClassWriter", "toByteArray"},
                {"org.objectweb.asm.tree.ClassNode", "accept"},
        };
        boolean any = false;
        for (String[] t : targets) {
            any |= redefineNonBootstrapWithEnemyCheck(
                    t[0], new String[]{t[1]}, "blocked by LOS ASM guard", "asm-guard", true);
        }
        return any;
    }


    private static boolean redefineNonBootstrapWithEnemyCheck(String className, String[] entryTargets,
                                                              String blockMsg, String logTag,
                                                              boolean activeBeforeAmhReady) {
        try {
            Class<?> cls = Class.forName(className, false, EnemyCheckInjector.class.getClassLoader());
            byte[] orig = readNonBootstrapClassBytes(cls);
            if (orig == null) {
                System.out.println("[LOS] " + logTag + ": no bytes for " + className);
                return false;
            }
            String entryKey = FastStack.GUARD_KEY_PREFIX + logTag;
            ClassNode cn = new ClassNode();


            new ClassReader(orig).accept(cn, 0);
            Set<String> names = new HashSet<>(Arrays.asList(entryTargets));
            int patched = 0;
            for (MethodNode mn : cn.methods) {
                if (mn.instructions == null || mn.instructions.size() == 0) continue;
                if (!names.contains(mn.name)) continue;
                if (insertEnemyCheckIfAbsent(cn, mn, entryKey, Type.getReturnType(mn.desc))) patched++;
            }
            if (patched == 0) {
                if (hasLdcConstant(cn, entryKey)) {

                    FastStack.registerGuard(logTag, 1, FastStack.newGuard(1, blockMsg, activeBeforeAmhReady, false));
                    System.out.println("[LOS] " + logTag + ": " + className + " already patched (guard re-registered)");
                    return true;
                }
                System.out.println("[LOS] " + logTag + ": no target method patched in " + className);
                return false;
            }
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS) {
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
            int err = redefineViaJsni(cls, cw.toByteArray());
            if (err == 0) {
                FastStack.registerGuard(logTag, 1, FastStack.newGuard(1, blockMsg, activeBeforeAmhReady, false));
            }
            System.out.println("[LOS] " + logTag + ": " + className
                    + " redefine err=" + err + " (patched " + patched + " methods)");
            return err == 0;
        } catch (Throwable t) {


            System.out.println("[LOS] " + logTag + ": " + className + " failed: " + t);
            t.printStackTrace(System.out);
            return false;
        }
    }


    public static int redefineViaJsni(Class<?> cls, byte[] bytes) {
        try {
            Object result = JSNI.request("RedefineClass", cls, bytes);
            return (result instanceof Integer) ? (Integer) result : -999;
        } catch (Throwable t) {
            return -998;
        }
    }


    private static byte[] readNonBootstrapClassBytes(Class<?> clazz) {
        String resource = clazz.getName().replace('.', '/') + ".class";
        ClassLoader[] loaders = {
                clazz.getClassLoader(),
                EnemyCheckInjector.class.getClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        for (ClassLoader cl : loaders) {
            if (cl == null) continue;
            try (java.io.InputStream is = cl.getResourceAsStream(resource)) {
                if (is != null) return is.readAllBytes();
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EnemyCheckInjector.readNonBootstrapClassBytes", ignored);
            }
        }
        return null;
    }


    public static InsnList buildEnemyEntryCheck(String propKey, int fnSlot, int rSlot, Type silentReturnType) {
        LabelNode L_allow = new LabelNode();
        InsnList insns = new InsnList();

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
        insns.add(new InsnNode(Opcodes.ACONST_NULL));
        insns.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function",
                "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        insns.add(new VarInsnNode(Opcodes.ASTORE, rSlot));

        insns.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_allow));
        if (silentReturnType == null) {

            insns.add(new TypeInsnNode(Opcodes.NEW, "java/lang/SecurityException"));
            insns.add(new InsnNode(Opcodes.DUP));
            insns.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
            insns.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/lang/String"));
            insns.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/SecurityException",
                    "<init>", "(Ljava/lang/String;)V", false));
            insns.add(new InsnNode(Opcodes.ATHROW));
        } else {
            switch (silentReturnType.getSort()) {
                case Type.VOID:
                    break;
                case Type.LONG:
                    insns.add(new InsnNode(Opcodes.LCONST_0));
                    insns.add(new InsnNode(Opcodes.LRETURN));
                    break;
                case Type.FLOAT:
                    insns.add(new InsnNode(Opcodes.FCONST_0));
                    insns.add(new InsnNode(Opcodes.FRETURN));
                    break;
                case Type.DOUBLE:
                    insns.add(new InsnNode(Opcodes.DCONST_0));
                    insns.add(new InsnNode(Opcodes.DRETURN));
                    break;
                case Type.ARRAY:
                case Type.OBJECT:
                    insns.add(new InsnNode(Opcodes.ACONST_NULL));
                    insns.add(new InsnNode(Opcodes.ARETURN));
                    break;
                default:
                    insns.add(new InsnNode(Opcodes.ICONST_0));
                    insns.add(new InsnNode(Opcodes.IRETURN));
                    break;
            }
            if (silentReturnType.getSort() == Type.VOID) {
                insns.add(new InsnNode(Opcodes.RETURN));
            }
        }
        insns.add(L_allow);
        return insns;
    }


    public static boolean insertEnemyCheckIfAbsent(ClassNode cn, MethodNode mn, String propKey) {
        return insertEnemyCheckIfAbsent(cn, mn, propKey, null);
    }

    public static boolean insertEnemyCheckIfAbsent(ClassNode cn, MethodNode mn, String propKey,
                                                   Type silentReturnType) {
        for (Object o : mn.instructions.toArray()) {
            if (o instanceof LdcInsnNode && propKey.equals(((LdcInsnNode) o).cst)) return false;
        }
        int fnSlot = mn.maxLocals;
        int rSlot = mn.maxLocals + 1;
        mn.maxLocals += 2;
        mn.instructions.insert(buildEnemyEntryCheck(propKey, fnSlot, rSlot, silentReturnType));
        return true;
    }


    public static boolean hasLdcConstant(ClassNode cn, String value) {
        for (MethodNode mn : cn.methods) {
            if (mn.instructions == null) continue;
            for (Object o : mn.instructions.toArray()) {
                if (o instanceof LdcInsnNode && value.equals(((LdcInsnNode) o).cst)) return true;
            }
        }
        return false;
    }
}
