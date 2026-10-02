package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.EnemyCheckInjector;
import com.lx.loveofszh.bytecode.FastStack;
import com.lx.loveofszh.service.TransformService;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.LOSTrace;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Anti 注入族（S7 自 LOSCore 拆出）：AntiMethodHandle/Reflect/Unsafe/Exec 的
 * Java 字节码内联注入 + Klass 写守卫构建 + Instrumentation 双通道重定义。
 * 经 LOSCore.init 与 /LOS 命令触发；无 native 名字绑定。
 */
public final class AntiInjector {

    private AntiInjector() {
    }

    /**
     * AntiMethodHandle（Java 内联字节码注入实现）。
     * <p>
     * 本 JVM 不支持 JVMTI breakpoint/method_entry 事件能力（AddCapabilities 均 ret=98），
     * 且 JNI DefineClass 无法向引导类加载器注入额外类（DefineClass 失败），
     * 故把检查逻辑完全内联进 MemberName$Factory.resolve 入口字节码，
     * 只用 java.base 自带类（Thread/StackTraceElement/String/SecurityException）——
     * 不产生任何跨加载器引用，最可靠。
     * <p>
     * 步骤：读取 MemberName$Factory 字节码 → ASM 向 resolve 入口注入调用栈白名单检查 →
     * 经 JSNI RedefineClass 重定义该类（绕过 vtable/MinHook 门控）。
     */
    public static boolean enableAntiMethodHandleJava() {
        try {
            // ---- 1) 读取 MemberName$Factory 字节码 ----
            Class<?> factory = Class.forName("java.lang.invoke.MemberName$Factory", false, null);
            byte[] orig;
            try (java.io.InputStream in = factory.getResourceAsStream(
                    "/java/lang/invoke/MemberName$Factory.class")) {
                if (in != null) {
                    orig = in.readAllBytes();
                } else {
                    // 回退：从运行时镜像 jrt:/java.base/... 读取引导模块类字节码
                    java.nio.file.Path p = java.nio.file.Paths.get(java.net.URI.create(
                            "jrt:/java.base/java/lang/invoke/MemberName$Factory.class"));
                    orig = java.nio.file.Files.readAllBytes(p);
                }
            }

            // ---- 2) ASM 内联注入 ----
            byte[] injected = injectResolveCall(orig);
            if (injected == null) return false;

            // ---- 3) 诊断：引导类是否可重定义 ----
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

            // ---- 4) 重定义（Native 优先，Java Instrumentation 回退）----
            int err = redefineClassWithFallback(factory, injected);
            if (err == 0) {
                FastStack.registerGuard("amh", 1,
                        FastStack.newGuard(1, "blocked by LOS AntiMethodHandle"));
            }
            System.out.println("[LOS] anti-methodhandle: redefine err=" + err);
            // 诊断：native 读回运行时字节码长度（判断重定义是否生效）
            try {
                TransformService.nativeDumpResolveBytecode(factory);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("AntiInjector.enableAntiMethodHandleJava", ignored);
            }
            // 注意：此处不再跑自检探针——启动期 AMH 门控未开，探针永远误报
            // NOT_BLOCKED。权威探针在 setAmhReady()（门控开启后）异步执行。
            return err == 0;
        } catch (Throwable t) {
            System.out.println("[LOS] anti-methodhandle java enable failed: " + t);
            return false;
        }
    }

    /**
     * 注入的首业务帧检查（最终形态，仅 java.base 引用、schema 零变化）：
     * Function f = (Function) System.getProperties().get(KEY);
     * if (f == null) goto allow;
     * Object r = f.apply(null);
     * if (r != null) throw new SecurityException((String) r);
     * <p>
     * 栈遍历/AMH 门控/每线程 5ms 放行缓存全部在 FastStack.newGuard 创建的
     * Function 实现里（StackWalker 惰性遍历，亚微秒级）——接口方法派发到我们
     * 类加载器的 lambda（与 Thread.run 派发应用代码同一机制），不再内联
     * Thread.getStackTrace() 全量数组（百微秒级，曾把渲染线程拖到 0 FPS）。
     * propKey 同时是幂等标记（LDC 常量固定存在于注入字节码中）。
     * <p>
     * silentBlock: 为 null 时拦截抛 SecurityException（旧模式——敌方不 catch 会穿透
     * vanilla tick 帧炸掉服务端线程，实测 com.lx.endoflx replaceClass）；传 returnType
     * 时拦截改为【静默失败】——直接返回类型默认值（写方法变 no-op），vanilla 调用方
     * 完全无感知，敌方以为写成功实际什么都没发生。
     */
    private static byte[] injectResolveCall(byte[] orig) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(orig).accept(cn, 0);
            String[][] TARGETS = {
                    // resolve：indy/常量池路径（兜底）
                    {"resolve", "(BLjava/lang/invoke/MemberName;Ljava/lang/Class;IZ)Ljava/lang/invoke/MemberName;"},
                    // resolveOrFail/resolveOrNull：Lookup.find* 实际路径（KDY 命中）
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
                // 静默失败：resolve 返回 null → resolveOrNull 原生处理 null，
                // resolveOrFail 抛出查找失败（普通 java.lang.invoke 异常）——
                // 比抛 SecurityException 温和，不会以我方异常穿透敌方/vanilla 帧。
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

    /**
     * AntiReflect-Java：重定义 java.lang.reflect.Field / Method，
     * 在 get、set、invoke 等入口注入首业务帧黑名单检查（与 AntiMethodHandle 同一模式）。
     * <p>
     * 背景：原 Field/Method 的 $$los_check_reflect 注入已废弃（RetransformClasses 不能加方法），
     * native 层改靠 Unsafe hook 覆盖 —— 但 JDK17 对 jdk.internal.misc.Unsafe 的
     * RegisterNatives 失败（平台 native 方法重注册假成功），而 Field 访问器
     * （UnsafeFieldAccessorImpl）内部用的正是 jdk.internal.misc.Unsafe，
     * 导致 Field.get 实际从未被拦截。此处用已验证可行的 RedefineClass 路线补上。
     */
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

    /**
     * AntiUnsafe-Java：重定义 sun.misc.Unsafe 的 Java 包装方法，注入首业务帧黑名单检查。
     * <p>
     * 背景：JDK17 中 sun.misc.Unsafe 的 getObject/putObject/getLong/putInt/
     * objectFieldOffset 等全部是【普通Java方法】（内部委托 theInternalUnsafe，
     * jdk.internal.misc.Unsafe），不是 native —— native 层的 RegisterNatives +
     * MinHook 方案（register_unsafe_hooks）对非 native 方法无从下手，全程假成功，
     * 从未拦截过任何调用。此处改用 RedefineClass 在 Java 包装层注入检查：
     * - 敌方拿到 Unsafe 实例后调 putObject/getObject 写实体字段 → 被拦
     * - 敌方调 objectFieldOffset(Field) 拿字段偏移 → 被拦（掐断攻击链第一环）
     * JDK 内部代码直接调 jdk.internal.misc.Unsafe，不经过这些包装 → 不受影响。
     */
    public static boolean enableAntiUnsafeJava() {
        try {
            // Zulu 17 的 sun.misc.Unsafe 全是普通 Java 方法（内部委托 jdk.internal.misc.Unsafe，
            // 非 native），字节码注入对它们有效。
            // 写咽喉点：只注入 klass 写检查（offset==8 静默 no-op）。
            // 不再注入 getUnsafe/objectFieldOffset 等入口——静默模式下写被 no-op，
            // 敌方拿到真偏移也无意义；而入口拦截在静默模式下要么返回危险默认值
            // （objectFieldOffset→0 会诱导写 mark word），要么在敌方无 catch 时炸 vanilla tick
            // （实测 com.lx.endoflx replaceClass → Inventory.tick → Server 线程炸）。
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

    /**
     * AntiUnsafe-JdkInternal（当前禁用）。
     * <p>
     * 实测结论（2026-09-06）：rename+wrapper 方案在运行时 Redefine 下不可行——
     * native 方法的 JNI 实现按 类名+方法名 解析（Java_jdk_internal_misc_Unsafe_putInt），
     * 改名 $$lo_putInt 后 JVM 按新名找符号必然 UnsatisfiedLinkError，所有 Unsafe 写
     * （Netty/JNA/JOML/SHA…）当场炸掉。RegisterNatives 补绑也不行：JDK17 对平台
     * native 方法是假成功（返回 JNI_OK 但改的是别的 Method*）。
     * <p>
     * 正确方案（待实现）：native 侧先用 _native_function 偏移捕获原 fn 指针 →
     * 把一个含 native stub 的绑定类经 nativeDefineBootClass 定义进 bootstrap →
     * native 对【我们自己的类】RegisterNatives 绑到捕获的 fn 指针（自有类不受平台保护）→
     * jdk.internal 的 putInt 改成非 native wrapper：offset==8 走 FastStack 守卫，
     * 否则调绑定类（java.base 需 implAddReads 到该类所在模块/或绑进同一 loader）。
     */
    private static boolean enableAntiUnsafeJdkInternal() {
        System.out.println("[LOS] anti-unsafe-jdk: disabled (renamed natives cannot re-bind by JNI name; see $$lo_ UnsatisfiedLinkError)");
        return false;
    }



    /**
     * AntiExec-Java：重定义 java.lang.ProcessBuilder，在 start() 入口注入首业务帧黑名单检查。
     * <p>
     * 背景：pig2mod 的 MyCheckB.f03() 用 ProcessBuilder 重建整套启动命令（含 -javaagent）
     * 拉起全新 Minecraft JVM，从而在启动初期拿到 Instrumentation，绕过 LOS 的自 attach 防御。
     * 所有 Runtime.exec 最终都走 ProcessBuilder.start()，只注入这一处即可全拦。
     * 直接调用者是 kakiku.pig2mod. 时抛 SecurityException 阻断重启。
     */
    public static boolean enableAntiExecJava() {
        try {
            return redefineWithEnemyCheck("java.lang.ProcessBuilder",
                    new String[]{"start"}, "blocked by LOS AntiExec", "anti-exec");
        } catch (Throwable t) {
            System.out.println("[LOS] anti-exec java enable failed: " + t);
            return false;
        }
    }

    /**
     * 重定义已加载类的字节码：优先 native JSNI RedefineClass（绕过 transformer、
     * attack-jvmti 下也有效），失败/不可用时回退纯 Java Instrumentation.redefineClasses
     * （不依赖 DLL，通过 jdk.internal.misc.VM.getInstrumentation() 无参获取实例）。
     *
     * @return 0 = 成功；其他 = 失败
     */
    private static int redefineClassWithFallback(Class<?> cls, byte[] bytes) {
        // 1) Native：JSNI RedefineClass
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
        // 2) Java：Instrumentation.redefineClasses —— 已弃用所有 agent 路径
        // （-javaagent/自 attach/偷敌方实例均放弃），EnemyPurge.cachedInstrumentation 恒为 null，
        // 此分支只保留日志，重定义能力全部走 1) native JSNI RedefineClass。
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


    /**
     * 读取引导类字节码（jrt:/），向目标方法注入敌方检查并 RedefineClass。
     */
    private static boolean redefineWithEnemyCheck(String className, String[] targetNames) {
        boolean isReflect = className.startsWith("java.lang.reflect.");
        return redefineWithEnemyCheck(className, targetNames,
                isReflect ? "blocked by LOS AntiReflect" : "blocked by LOS AntiUnsafe",
                isReflect ? "anti-reflect" : "anti-unsafe");
    }

    /**
     * 读取引导类字节码（jrt:/），向目标方法注入敌方检查并 RedefineClass（可指定日志/拦截消息，静默失败）。
     */
    private static boolean redefineWithEnemyCheck(String className, String[] targetNames,
                                                  String blockMsg, String logTag) {
        return redefineWithEnemyCheck(className, targetNames, new String[0], blockMsg, logTag, true);
    }

    /**
     * 读取引导类字节码（jrt:/），一次 RedefineClass 同时注入两组检查：
     * entry 组 — 方法入口无条件调 f.apply(null)（取偏移/getUnsafe 等低频入口）；
     * write 组 — 方法入口先比较 offset==8（klass 字段），命中才调 f.apply(Long.valueOf(offset))
     * （put/CAS 热路径：非 klass 写两次 long 比较直接放行，零栈遍历）。
     * 两组共用一次类替换，避免第二次 Redefine 覆盖第一次的注入。
     * <p>
     * silentBlock=true：拦截不抛 SecurityException，直接返回方法默认值（写变 no-op）。
     * 抛异常模式实测会被敌方在 vanilla tick 路径里的无 catch 调用穿透
     * （com.lx.endoflx replaceClass → Inventory.tick → Server 线程炸），静默模式
     * 对 vanilla 帧零扰动，敌方以为写成功实际什么都没发生。
     */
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
                    // fallback：按类所在模块取 jrt 资源（如 sun.misc.Unsafe 在 jdk.unsupported）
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
                        // 写检查要求 (Object, long, ...) 参数布局（offset 在 slots 2-3）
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
                // 两类标记都已在类里 → 上次注入成功过的幂等重触发，按成功处理并重注册守卫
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

    /**
     * ASM 守卫（Java 内联注入版）。
     * <p>
     * 旧实现（LOSAsmGuard.patch）往 {@code ClassReader.accept} 头部插
     * {@code INVOKESTATIC com/lx/loveofszh/bytecode/LOSAsmGuard.guard()V} ——
     * ASM 9.9 在 SERVICE 层，它的类加载器解析不了 MOD 层的 LOSAsmGuard，
     * 结果每次 {@code accept} 都抛 NoClassDefFoundError、被调用方
     * {@code catch(Throwable)} 吞掉：守卫零保护，日志刷 {@code [LOS] class load error}。
     * <p>
     * 改用与 Anti-Reflect / Anti-Unsafe / Anti-Exec 同一套机制
     * {@link #insertEnemyCheckIfAbsent}：注入的检查只引 java.base
     * （System.getProperties + java.util.function.Function + SecurityException），
     * 守卫 Function 由 LOS 运行期经 System properties 注册，栈检查走
     * {@link FastStack#newGuard}（白名单放行 → 黑名单拦截，AMH 门控 + 每线程 5ms 缓存）。
     * 目标类不在 bootstrap loader（ASM 在 SERVICE 层），字节码从它自己的 code source 读，
     * Redefined 仍走同一 JSNI 通道。
     */
    private static InsnList buildKlassWriteCheck(String propKey, int fnSlot, int rSlot,
                                                 org.objectweb.asm.Type retType) {
        LabelNode L_call = new LabelNode();
        LabelNode L_allow = new LabelNode();
        InsnList insns = new InsnList();
        // if (offset == 8) goto call; else goto allow
        insns.add(new VarInsnNode(Opcodes.LLOAD, 2));
        insns.add(new LdcInsnNode((long) 8));
        insns.add(new InsnNode(Opcodes.LCMP));
        insns.add(new JumpInsnNode(Opcodes.IFNE, L_allow));
        insns.add(L_call);
        // f = (Function) System.getProperties().get(KEY)
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System",
                "getProperties", "()Ljava/util/Properties;", false));
        insns.add(new LdcInsnNode(propKey));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Properties",
                "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        insns.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/util/function/Function"));
        insns.add(new VarInsnNode(Opcodes.ASTORE, fnSlot));
        // if (f == null) goto allow
        insns.add(new VarInsnNode(Opcodes.ALOAD, fnSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_allow));
        // r = f.apply(Long.valueOf(offset))
        insns.add(new VarInsnNode(Opcodes.ALOAD, fnSlot));
        insns.add(new VarInsnNode(Opcodes.LLOAD, 2));
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Long",
                "valueOf", "(J)Ljava/lang/Long;", false));
        insns.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function",
                "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        insns.add(new VarInsnNode(Opcodes.ASTORE, rSlot));
        // if (r == null) goto allow
        insns.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_allow));
        // 静默失败：返回类型默认值（写被跳过，调用方无感知）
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
            default: // int/boolean/byte/short/char
                insns.add(new InsnNode(Opcodes.ICONST_0));
                insns.add(new InsnNode(Opcodes.IRETURN));
                break;
        }
        insns.add(L_allow);
        return insns;
    }

    /**
     * klass 写检查注入（幂等：propKey LDC 常量标记），需要 2 个新局部槽位。
     */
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

    // ==================== Anti 手动触发（/LOS Anti <Unsafe|Reflect|MethodHandle>） ====================
    // 命令只负责手动触发一次对应操作（重新注入），不做状态翻转/还原。

    /**
     * 手动触发一次 AntiReflect 注入。
     */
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

    /**
     * 手动触发一次 AntiUnsafe 注入。
     */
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

    /**
     * 手动触发一次 AntiMethodHandle 注入。
     */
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
