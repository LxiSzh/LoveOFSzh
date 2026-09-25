package com.lx.loveofszh.bytecode;

import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.Set;

/**
 * ASM 守卫：在 ASM 关键入口（ClassReader.accept / ClassWriter.toByteArray /
 * ClassNode.accept）检查调用栈，拒绝黑名单 mod（由 LOSEarlyWindowProvider 的
 * 敌对 jar 扫描动态判定，不硬编码任何包名）对 ASM 转换基础设施的调用。
 * <p>
 * 快速 getCaller 自实现：StackWalker(RETAIN_CLASS_REFERENCE) 惰性遍历，
 * 命中黑名单立即终止；只在类加载/转换频率执行（非指令级），开销微秒级。
 * 敌对方的类加载回调普遍整体 catch(Throwable) 并返回原字节码（如 EOP 的
 * loadClass），因此守卫抛出的 SecurityException 会被其自身吞掉，
 * 不会穿透到 JVMTI 事件层。
 */
public final class LOSAsmGuard {

    private static volatile boolean enabled = true;
    private static volatile boolean installed = false;

    /**
     * 敌对 jar 内全部类名（点分），精确匹配用
     */
    private static volatile Set<String> denyClassNames = Set.of();

    /**
     * 敌对 jar 全部类的最长公共包前缀（如 "plz.lizi."），无公共前缀则不生成
     */
    private static volatile String[] denyPrefixes = new String[0];

    private static final String GUARD_OWNER = "com/lx/loveofszh/bytecode/LOSAsmGuard";

    private LOSAsmGuard() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    /**
     * 从全局统一扫描结果刷新本地视图（LOSEarlyWindowProvider.scanBlacklist 无条件执行，
     * 以 EXEMPT_PACKAGES 为唯一豁免；本类不做任何自行判定/硬编码）。
     */
    public static synchronized void refreshDenyList() {
        try {
            denyClassNames = Set.copyOf(LOSEarlyWindowProvider.BLACKLIST_CLASS_NAMES);
            denyPrefixes = LOSEarlyWindowProvider.BLACKLIST_PREFIXES.clone();
        } catch (Throwable t) {
            System.out.println("[LOS] ASM guard: refresh deny list failed: " + t);
        }
        if (denyClassNames.size() > 0 || denyPrefixes.length > 0) {
            System.out.println("[LOS] ASM guard deny list: " + denyClassNames.size()
                    + " classes, prefixes=" + java.util.Arrays.toString(denyPrefixes));
        }
    }


    /**
     * 注入到 ASM 入口方法头部的守卫。仅在被黑名单 mod 调用时抛异常；
     * 不打印日志（处于类加载热路径）。
     * 栈获取统一走 FastStack（StackWalker 惰性遍历，skip=1 跳过 guard 自身帧）。
     */
    public static void guard() {
        if (!enabled) return;
        try {
            Class<?> denied = FastStack.firstCaller(1, 48, LOSAsmGuard::isDenied);
            if (denied != null) {
                // 拦截即打印（类加载/转换频率，正常启动零触发）；
                // 异常照抛，敌方 loadClass 整体 catch(Throwable) 后静默失败
                System.out.println("[LOS] ASM guard: denied transform by " + denied.getName());
                throw new SecurityException("[LOS] ASM guard: denied transform by " + denied.getName());
            }
        } catch (SecurityException se) {
            throw se;
        } catch (Throwable ignored) {
            // walker 自身故障必须 fail-open，否则会打断正常类加载
        }
    }

    private static boolean isDenied(Class<?> caller) {
        String name = caller.getName();
        if (denyClassNames.contains(name)) return true;
        for (String prefix : denyPrefixes) {
            if (name.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * 向 ASM 关键入口注入守卫调用（幂等：已注入则跳过）。
     * 必须在 JSNI native 可用后调用；对每个入口单独提交 RedefineClass。
     */
    public static synchronized void install() {
        if (installed) return;
        installed = true;

        refreshDenyList();
        // 预热：初始化 StackWalker，避免首次 guard() 发生在任意线程的类加载路径上
        guard();

        String[][] targets = {
                {"org.objectweb.asm.ClassReader", "accept", "(Lorg/objectweb/asm/ClassVisitor;I)V"},
                {"org.objectweb.asm.ClassWriter", "toByteArray", "()[B"},
                {"org.objectweb.asm.tree.ClassNode", "accept", "(Lorg/objectweb/asm/ClassVisitor;)V"},
        };
        for (String[] t : targets) {
            patch(t[0], t[1], t[2]);
        }
    }

    private static void patch(String className, String methodName, String methodDesc) {
        try {
            Class<?> clazz = Class.forName(className, false, LOSCore.class.getClassLoader());
            byte[] original = readClassBytes(clazz);
            if (original == null) {
                System.out.println("[LOS] ASM guard: no bytes for " + className);
                return;
            }
            // 不带 SKIP_FRAMES 读取，保留 StackMapTable 对应的 FrameNode；
            // 头部插入无栈效应的静态调用后原帧内容仍然有效。
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            new ClassReader(original).accept(cn, 0);

            MethodNode target = null;
            for (MethodNode mn : cn.methods) {
                if (mn.name.equals(methodName) && mn.desc.equals(methodDesc)) {
                    target = mn;
                    break;
                }
            }
            if (target == null || target.instructions == null || target.instructions.size() == 0) {
                System.out.println("[LOS] ASM guard: method not found " + className + "#" + methodName + methodDesc);
                return;
            }
            if (hasGuardCall(target)) {
                System.out.println("[LOS] ASM guard: already installed " + className + "#" + methodName);
                return;
            }
            target.instructions.insertBefore(target.instructions.getFirst(),
                    new MethodInsnNode(Opcodes.INVOKESTATIC, GUARD_OWNER, "guard", "()V", false));

            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            Object result = JSNI.request("RedefineClass", clazz, cw.toByteArray());
            boolean ok = result instanceof Integer && (Integer) result == 0;
            System.out.println("[LOS] ASM guard: " + className + "#" + methodName
                    + " -> " + result + (ok ? "" : " (failed)"));
        } catch (Throwable t) {
            System.out.println("[LOS] ASM guard: patch " + className + "#" + methodName + " failed: " + t);
        }
    }

    /**
     * 幂等检测：目标方法是否已含 guard() 调用
     */
    private static boolean hasGuardCall(MethodNode mn) {
        for (AbstractInsnNode insn : mn.instructions) {
            if (insn instanceof MethodInsnNode
                    && ((MethodInsnNode) insn).owner.equals(GUARD_OWNER)
                    && ((MethodInsnNode) insn).name.equals("guard")) {
                return true;
            }
        }
        return false;
    }

    private static byte[] readClassBytes(Class<?> clazz) {
        String resource = clazz.getName().replace('.', '/') + ".class";
        ClassLoader[] loaders = {
                clazz.getClassLoader(),
                LOSCore.class.getClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        for (ClassLoader cl : loaders) {
            if (cl == null) continue;
            try (java.io.InputStream is = cl.getResourceAsStream(resource)) {
                if (is != null) return is.readAllBytes();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}
