package com.lx.loveofszh.bytecode;

import com.lx.loveofszh.jni.JSNI;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.EnemyPurge;

/**
 * 敌方检查的字节码注入器 + ASM 守卫安装器。
 *
 * <p><b>本类刻意不引用 {@code LOSCore}，也不引用任何 MC 类。</b>
 *
 * <p>原因：这些东西原先住在 {@code LOSCore} 里，而 {@code LOSCore} 的方法签名引用了
 * {@code com.mojang.blaze3d.pipeline.RenderTarget}（swapBuffers）。JVM 要链接
 * {@code LOSCore} 就必须先加载 RenderTarget —— 而在 ModLauncher 的 service /
 * launch-plugin 阶段 MC 类还不可解析，于是
 * {@code NoClassDefFoundError: com/mojang/blaze3d/pipeline/RenderTarget}。
 * 结果就是 ASM 守卫只能在 mod 构造期（LOSCore.init）才装得上，那时 MC 类早已加载完毕，
 * 敌方的 ASM 改动早就做完了 —— 守卫形同虚设。
 *
 * <p>搬到这里之后，安装器可以在 {@code TransformService.initialize()}（launch-plugin 阶段）
 * 就跑起来，远早于任何 MC 类加载。
 *
 * <p>约束（改动本类时必须遵守）：
 * <ul>
 *   <li>不要 import {@code net.minecraft.*}</li>
 *   <li>不要引用 {@code com.lx.loveofszh.core.LOSCore} 的任何非编译期常量成员</li>
 * </ul>
 */
public final class EnemyCheckInjector {

    private EnemyCheckInjector() {
    }

    // ==================== ASM 守卫 ====================

    /**
     * 安装 ASM 守卫：往 ASM 的三个关键入口注入首业务帧黑名单检查。
     * 幂等（LDC 常量标记），可重复调用。
     *
     * <p>用 {@code activeBeforeAmhReady=true}：敌方改类全发生在游戏加载完成之前，
     * 挂 AMH 门控等于把整个威胁窗口放过去。
     */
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

    /**
     * 非引导类版注入：ASM 在 SERVICE 层，{@code Class.forName(name, false, null)} 拿不到，
     * 字节码要从它自己的 code source 读；重定义走 JSNI（native JVMTI）。
     *
     * <p>刻意不复用 {@code LOSCore.redefineClassWithFallback}——那条路会碰
     * {@code EnemyPurge.cachedInstrumentation}，而 instrumentation 已全废弃
     * （恒为 null），绕开还能少一层依赖。
     */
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
            // 不带 SKIP_FRAMES：保留 StackMapTable。注入只加"头部提前 return / 头部前缀"，
            // 落回原代码时栈形态不变，原帧仍然有效，COMPUTE_MAXS 即可（更快也更稳）。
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
                    // 幂等重触发：标记已在类里 → 重注册守卫即可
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
            // 失败必打全栈：三个目标里只要有一个失败，就需要知道是哪一环
            // 还在拉 MC 类（比如 RedefineClass 触发 ClassFileLoadHook →
            // LOSCore.loadClass → 某处解析到未就绪的类）。
            System.out.println("[LOS] " + logTag + ": " + className + " failed: " + t);
            t.printStackTrace(System.out);
            return false;
        }
    }

    /**
     * native 重定义。err=0 表示成功。
     */
    public static int redefineViaJsni(Class<?> cls, byte[] bytes) {
        try {
            Object result = JSNI.request("RedefineClass", cls, bytes);
            return (result instanceof Integer) ? (Integer) result : -999;
        } catch (Throwable t) {
            return -998;
        }
    }

    /**
     * 读非引导类字节码：自身 code source → 本类 loader → 系统加载器。
     */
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

    // ==================== 注入原语（从 LOSCore 搬来，供两边共用） ====================

    /**
     * 构造"首业务帧敌方检查"的字节码片段。
     *
     * <p>只引用 java.base（System.getProperties / java.util.function.Function /
     * SecurityException），注入到 SERVICE 层的 ASM 类里也不会有跨层解析问题——
     * 这正是当初 {@code INVOKESTATIC LOSAsmGuard.guard()V} 方案必然
     * {@code NoClassDefFoundError} 的根因。
     *
     * @param silentReturnType 为 null 时拦截抛 SecurityException（旧模式，敌方无 catch 会穿透
     *                         vanilla tick 帧炸掉线程）；传返回类型时改为【静默失败】——
     *                         直接返回类型默认值，vanilla 调用方完全无感知。
     */
    public static InsnList buildEnemyEntryCheck(String propKey, int fnSlot, int rSlot, Type silentReturnType) {
        LabelNode L_allow = new LabelNode();
        InsnList insns = new InsnList();
        // f = (Function) System.getProperties().get(KEY)
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System",
                "getProperties", "()Ljava/util/Properties;", false));
        insns.add(new LdcInsnNode(propKey));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Properties",
                "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        insns.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/util/function/Function"));
        insns.add(new VarInsnNode(Opcodes.ASTORE, fnSlot));
        // if (f == null) goto allow（守卫未注册 → 放行）
        insns.add(new VarInsnNode(Opcodes.ALOAD, fnSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_allow));
        // r = f.apply(null)
        insns.add(new VarInsnNode(Opcodes.ALOAD, fnSlot));
        insns.add(new InsnNode(Opcodes.ACONST_NULL));
        insns.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function",
                "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        insns.add(new VarInsnNode(Opcodes.ASTORE, rSlot));
        // if (r == null) goto allow
        insns.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_allow));
        if (silentReturnType == null) {
            // throw new SecurityException((String) r)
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
                    break; // 直接落入 RETURN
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
                default: // int/boolean/byte/short/char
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

    /**
     * 若方法尚未注入敌方检查则插入（幂等：propKey LDC 常量标记），需要 2 个新局部槽位。
     */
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

    /**
     * 类里是否已存在指定 LDC 常量（注入幂等标记）。
     */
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
