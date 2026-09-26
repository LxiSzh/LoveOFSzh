package com.lx.loveofszh.core;

import com.lx.loveofszh.jni.LOSNative;
import com.lx.loveofszh.client.LOSClient;
import com.lx.loveofszh.bytecode.ClassStruct;
import com.lx.loveofszh.bytecode.FastStack;
import com.lx.loveofszh.bytecode.LOSAsmGuard;
import com.lx.loveofszh.bytecode.MixinNext;
import com.lx.loveofszh.client.render.LOSDeathGui;
import com.lx.loveofszh.client.render.LOSGuiGraphics;
import com.lx.loveofszh.client.render.LOSMainTarget;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.TransformService;
import com.lx.loveofszh.util.EntityUtil;
import com.lx.loveofszh.util.Util;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.fml.loading.FMLPaths;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.*;

/**
 * LOS 核心 — 对标 EOP 的完整运行时控制。
 *
 * <p>关键能力:
 * <ul>
 *   <li>ClassLoadHook — JVM 级类加载回调</li>
 *   <li>BindSwapBuffers — swapBuffers 帧缓冲接管</li>
 *   <li>GDI 禁用 — 阻止 Windows API 截图</li>
 *   <li>运行时类重定义 — 绕过 Instrumentation 封锁</li>
 *   <li>loadClass — 类加载时的字节码修复</li>
 * </ul>
 */
public class LOSCore {

    // ==================== 静态字段/常量 ====================

    public static final Map<String, byte[]> CLASS_FILE_CACHE = new HashMap<>();
    public static volatile boolean EOPEX_MODE = false;
    public static volatile boolean BAD_TRANSFORMER = false;
    public static final boolean[] LOS_DEATH = new boolean[2];
    public static volatile boolean REAPPLYING_MIXINPRO = false;
    private static final java.util.concurrent.atomic.AtomicBoolean REAPPLY_MIXINPRO_RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile int LAST_REAPPLY_MIXINPRO_COUNT = 0;
    /**
     * 临时总开关：true 时禁用除 anti-unsafe 以外的全部 KlassPtr 守护（轮询恢复 + DR0 硬件断点 + 3态 replaceClass）。
     */
    private static volatile boolean EOP_PRESENT = false;
    private static volatile boolean DEFERRED_RESTORE_SELF = false;
    private static volatile boolean STARTUP_REWRITES_SCHEDULED = false;
    private static volatile boolean STARTUP_REWRITES_STARTED = false;

    /**
     * 缓存的 LOS 自身类列表（IMODCLASSES），供 restoreSelf() 复用
     */
    private static volatile Set<String> CACHED_IMODCLASSES;

    public static final Settings SETTINGS = new Settings();

    /**
     * 配置项元数据：key -> {默认值, 注释}。顺序即 los.ini 中的书写顺序。
     */
    private static final Map<String, String[]> CONFIG_META = new LinkedHashMap<>();

    private static final Set<String> RELOADED_CLASSES = new HashSet<>();
    private static final Map<String, byte[]> SOURCE = new HashMap<>();

    /**
     * 三个 Anti（MethodHandle / Reflect / Unsafe）共用的【首业务帧黑名单】包前缀。
     * 不硬编码任何敌方条目——由统一 jar 扫描（LOSEarlyWindowProvider.scanBlacklist，
     * 无条件执行）从非豁免 jar 的包名动态生成；本字段只是共享视图。
     * buildEnemyEntryCheck 每次重定义时读取当前值，把前缀以 LDC 常量固化进注入字节码。
     */
    public static volatile String[] ENEMY_PREFIXES = new String[0];

    /**
     * 三个 Anti 检查共用的【白名单】——首个业务帧命中任一前缀直接放行，
     * 优先级高于 ENEMY_PREFIXES（注入顺序：SKIP JDK 帧 → 白名单放行 → 黑名单拦截）。
     * - 必须精确到 LOS 自己的包：宽前缀 com.lx. 会把敌方伪装包（com.lx.endoflx.**，
     * 其 LocalGodPlayer klass 替换攻击）一起放行——klass 写守卫静默通过、不留日志。
     */
    public static final String[] WHITELIST_PREFIXES = {
            "com.lx.loveofszh.",          // LOS 自身（主 mod）
            "com.lx.obf.",                // LOS 自身（混淆守卫类 LOSGuard/LOSIntegrity）
            "plz.lizi.supersteve."        // AntiMH 放行 supersteve，避免其自身 MethodHandle 解析被拦
    };

    /**
     * AntiMH 门控属性名：游戏启动完成（onGameLoadFinished）前命中黑名单只记录不拦截，
     * 完成后才真正拦截，避免启动阶段误杀/崩溃。
     * 用系统属性做跨引导类的进程级标志——注入到 MemberName$Factory 的字节码
     * 通过 Boolean.getBoolean 读它（只引引导类），mixin 设置侧也读同一常量，
     * 两端以 LDC 内联同一字符串值，无需在引导类里引用 LOS 类。
     */
    public static final String AMH_READY_PROP = "LOS_AMH_READY";

    /**
     * 游戏加载完成后由 mixin 调用：开启 AntiMH 真正拦截（幂等）。
     */
    public static void setAmhReady() {
        if (!"true".equals(System.getProperty(AMH_READY_PROP))) {
            System.setProperty(AMH_READY_PROP, "true");
            System.out.println("[LOS] AMH gate: game load finished, AntiMH now active");
            // 门控开启后重跑自检探针：启动期跑探针时门控未开（注入检查直接放行），
            // 永远误报 NOT_BLOCKED；只有门控开启后探针结果才有意义。
            // 探针必须异步跑：它触发注入检查抛 SecurityException，异常穿过 JVM
            // 方法句柄链接层（linkMethodHandleConstant），在渲染线程 tick 内同步抛出
            // 曾导致加载阶段偶发整体卡死（13:26 局复现）。改为守护线程 + 2s 延迟，
            // 即使探针出问题也只影响探针线程，不会卡住渲染线程/加载流程。
            Thread probeThread = new Thread(() -> {
                try {
                    Thread.sleep(2000);
                    Class.forName("amhprobe.AmhProbe").getMethod("probe").invoke(null);
                } catch (Throwable ignored) {
                }
            }, "LOS-AMH-Probe");
            probeThread.setDaemon(true);
            probeThread.start();
        }
    }

    /**
     * 三个 Anti 的黑名单刷新：复用全局统一 jar 扫描（LOSEarlyWindowProvider.scanBlacklist，
     * 无条件执行，以豁免名单为唯一白名单），不自行扫描、不硬编码。
     */
    public static void scanModsForEnemyPrefixes() {
        try {
            LOSEarlyWindowProvider.scanBlacklist();
        } catch (Throwable t) {
            System.out.println("[LOS] anti-scan failed: " + t);
        }
        ENEMY_PREFIXES = LOSEarlyWindowProvider.BLACKLIST_PREFIXES;
        System.out.println("[LOS] anti-scan: blacklist prefixes (" + ENEMY_PREFIXES.length + ") -> "
                + java.util.Arrays.toString(ENEMY_PREFIXES));
    }

    // ==================== Forge 核心变换器引用 ====================

    private static final net.minecraftforge.fml.loading.moddiscovery.ModFile[] EOP_APPLY_CORES = new net.minecraftforge.fml.loading.moddiscovery.ModFile[0]; // 占位，实际由 loadClass 利用
    private static final net.minecraftforge.fml.loading.moddiscovery.ModFile SpongePoweredMixin = null; // 占位

    // ==================== 静态初始化块 ====================

    static {
        // ==== 自修复 ====
        CONFIG_META.put("restore-self", new String[]{"true", "修复 LOS 自身的类（被篡改时用 JAR 原字节重定义）"});
        CONFIG_META.put("restore-all", new String[]{"false", "修复被其他 mod 篡改的 Minecraft 类（mixin=推荐, true=兼容模式）"});
        CONFIG_META.put("reapply-mixinpro", new String[]{"true", "重新注入 LOS 补丁（MixinPro）"});
        CONFIG_META.put("retransform-mods", new String[]{"false", "空壳化敌方 mod（关闭则敌方类保持原样）"});
        // ==== 服务层防护 ====
        CONFIG_META.put("clean-service", new String[]{"true", "清除敌方 Service/Transformer"});
        CONFIG_META.put("attack-jvmti", new String[]{"true", "拦截敌方 RedefineClasses + 瘫痪 InstrumentationImpl"});
        // ==== 反敌方注入 ====
        CONFIG_META.put("anti-reflect", new String[]{"true", "拦截敌方反射（Field/Method）"});
        CONFIG_META.put("anti-unsafe", new String[]{"true", "拦截敌方 Unsafe 内存操作"});
        CONFIG_META.put("anti-methodhandle", new String[]{"true", "拦截敌方 MethodHandle/VarHandle"});
        CONFIG_META.put("anti-exec", new String[]{"true", "拦截敌方拉起新 JVM（ProcessBuilder/Runtime.exec）"});
        CONFIG_META.put("asm-guard", new String[]{"true", "拒绝敌方调用 ASM 转换基础设施"});
        // ==== 渲染/窗口 ====
        CONFIG_META.put("bind-swap-buffers", new String[]{"true", "接管游戏画面渲染（关闭后死亡画面失效）"});
        CONFIG_META.put("disable-gdi", new String[]{"true", "禁止 GDI 渲染（防外部截图/覆盖）"});
        CONFIG_META.put("disable-window", new String[]{"true", "阻止外部操纵游戏窗口"});
        CONFIG_META.put("render-guard", new String[]{"true", "渲染防御（DeathScreen/自定义渲染器/OutofScreen）"});
        // ==== 诊断 ====
        CONFIG_META.put("verbose-log", new String[]{"false", "输出完整诊断日志"});
    }

    // ==================== 初始化与配置 ====================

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
    private static boolean enableAntiMethodHandleJava() {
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
                        com.lx.loveofszh.service.LOSEarlyWindowProvider.cachedInstrumentation;
                if (inst != null) {
                    System.out.println("[LOS] anti-methodhandle: isModifiableClass(factory)="
                            + inst.isModifiableClass(factory)
                            + " isRedefineSupported=" + inst.isRedefineClassesSupported());
                }
            } catch (Throwable ignored) {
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
    private static InsnList buildEnemyEntryCheck(String propKey, int fnSlot, int rSlot,
                                                 org.objectweb.asm.Type silentReturnType) {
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
            // 静默失败：返回类型默认值（vanilla 帧零扰动）
            switch (silentReturnType.getSort()) {
                case org.objectweb.asm.Type.VOID:
                    break; // 直接落入 RETURN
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
            if (silentReturnType.getSort() == org.objectweb.asm.Type.VOID) {
                insns.add(new InsnNode(Opcodes.RETURN));
            }
        }
        insns.add(L_allow);
        return insns;
    }

    /**
     * 若方法尚未注入敌方检查则插入（幂等：propKey LDC 常量标记），需要 2 个新局部槽位。
     */
    private static boolean insertEnemyCheckIfAbsent(ClassNode cn, MethodNode mn, String propKey) {
        return insertEnemyCheckIfAbsent(cn, mn, propKey, null);
    }

    private static boolean insertEnemyCheckIfAbsent(ClassNode cn, MethodNode mn, String propKey,
                                                    org.objectweb.asm.Type silentReturnType) {
        for (Object o : mn.instructions.toArray()) {
            if (o instanceof LdcInsnNode && propKey.equals(((LdcInsnNode) o).cst)) return false;
        }
        int fnSlot = mn.maxLocals;
        int rSlot = mn.maxLocals + 1;
        mn.maxLocals += 2;
        mn.instructions.insert(buildEnemyEntryCheck(propKey, fnSlot, rSlot, silentReturnType));
        return true;
    }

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
                if (insertEnemyCheckIfAbsent(cn, mn, FastStack.GUARD_KEY_PREFIX + "amh",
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
    private static boolean enableAntiReflectJava() {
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
    private static boolean enableAntiUnsafeJava() {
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

    @SuppressWarnings("unused")
    private static boolean enableAntiUnsafeJdkInternalRenamedDisabled() {
        try {
            Class<?> cls = Class.forName("jdk.internal.misc.Unsafe", false, null);
            byte[] orig;
            String module = cls.getModule().getName();
            if (module == null) module = "java.base";
            java.nio.file.Path p = java.nio.file.Paths.get(java.net.URI.create(
                    "jrt:/" + module + "/" + cls.getName().replace('.', '/') + ".class"));
            orig = java.nio.file.Files.readAllBytes(p);

            String writeKey = FastStack.GUARD_KEY_PREFIX + "anti-unsafe-jdk";
            ClassNode cn = new ClassNode();
            new ClassReader(orig).accept(cn, 0);
            int wrapped = 0;
            for (int i = 0; i < cn.methods.size(); i++) {
                MethodNode mn = cn.methods.get(i);
                // native 方法字节码为空是常态——rename+wrapper 正是为此设计，
                // 绝不能按 instructions.size()==0 过滤（会把所有 native 方法跳过）
                if ((mn.access & Opcodes.ACC_NATIVE) == 0) continue;
                if (!mn.desc.startsWith("(Ljava/lang/Object;J")) continue;
                if (mn.name.startsWith("$$lo_")) continue;
                // 只处理写/CAS/交换族——klass 替换只能是原始值写；getObject 系（引用写）不注入
                if (!isJdkUnsafeWriteMethod(mn.name)) continue;

                // wrapper：同名同签名，去 native
                MethodNode wrapper = new MethodNode(Opcodes.ASM9,
                        mn.access & ~(Opcodes.ACC_NATIVE | Opcodes.ACC_STRICT),
                        mn.name, mn.desc, mn.signature,
                        mn.exceptions == null ? new String[0] : mn.exceptions.toArray(new String[0]));
                int slots = 1;
                for (org.objectweb.asm.Type t : org.objectweb.asm.Type.getArgumentTypes(mn.desc)) slots += t.getSize();
                wrapper.maxLocals = slots + 2;
                wrapper.maxStack = Math.max(mn.maxStack, 8) + 2;
                // 入口：klass 写检查（offset==8 时静默失败）
                wrapper.instructions.add(buildKlassWriteCheck(writeKey, slots, slots + 1,
                        org.objectweb.asm.Type.getReturnType(mn.desc)));
                // 尾部：调 $$lo_ 原生实现并返回
                wrapper.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                int argSlot = 1;
                for (org.objectweb.asm.Type t : org.objectweb.asm.Type.getArgumentTypes(mn.desc)) {
                    wrapper.instructions.add(new VarInsnNode(t.getOpcode(Opcodes.ILOAD), argSlot));
                    argSlot += t.getSize();
                }
                String owner = cn.name.replace('.', '/');
                wrapper.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, owner,
                        "$$lo_" + mn.name, mn.desc, false));
                org.objectweb.asm.Type ret = org.objectweb.asm.Type.getReturnType(mn.desc);
                wrapper.instructions.add(new InsnNode(ret.getOpcode(Opcodes.IRETURN)));
                cn.methods.add(wrapper);

                // 原 native 方法改名保留（$$lo_ 前缀），调用方常量池现在绑到 wrapper。
                // 保留原访问级别（public）：私有实例方法在 class file 61+ 需要
                // INVOKESPECIAL/nestmates 语义，保留 public 走 INVOKEVIRTUAL 最稳。
                mn.name = "$$lo_" + mn.name;
                wrapped++;
            }
            if (wrapped == 0) {
                boolean already = hasLdcConstant(cn, writeKey);
                if (already) {
                    FastStack.registerGuard("anti-unsafe-jdk", 1, FastStack.newKlassWriteGuard(1));
                    System.out.println("[LOS] anti-unsafe-jdk: jdk.internal.misc.Unsafe already patched");
                    return true;
                }
                System.out.println("[LOS] anti-unsafe-jdk: no writable native method found");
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
                FastStack.registerGuard("anti-unsafe-jdk", 1, FastStack.newKlassWriteGuard(1));
            }
            System.out.println("[LOS] anti-unsafe-jdk: jdk.internal.misc.Unsafe redefine err=" + err
                    + " (wrapped " + wrapped + " methods)");
            return err == 0;
        } catch (Throwable t) {
            System.out.println("[LOS] anti-unsafe-jdk failed: " + t);
            return false;
        }
    }

    /**
     * jdk.internal.misc.Unsafe 中能写 klass 的方法名（原始值写/CAS/交换；引用写不注入）。
     */
    private static boolean isJdkUnsafeWriteMethod(String name) {
        switch (name) {
            case "putInt":
            case "putIntVolatile":
            case "putOrderedInt":
            case "putIntRelease":
            case "putLong":
            case "putLongVolatile":
            case "putOrderedLong":
            case "putLongRelease":
            case "getAndSetInt":
            case "getAndAddInt":
            case "getAndSetLong":
            case "getAndAddLong":
            case "compareAndSetInt":
            case "compareAndSwapInt":
            case "compareAndSetLong":
            case "compareAndSwapLong":
            case "compareAndExchangeInt":
            case "compareAndExchangeLong":
                return true;
            default:
                return false;
        }
    }

    /**
     * AntiExec-Java：重定义 java.lang.ProcessBuilder，在 start() 入口注入首业务帧黑名单检查。
     * <p>
     * 背景：pig2mod 的 MyCheckB.f03() 用 ProcessBuilder 重建整套启动命令（含 -javaagent）
     * 拉起全新 Minecraft JVM，从而在启动初期拿到 Instrumentation，绕过 LOS 的自 attach 防御。
     * 所有 Runtime.exec 最终都走 ProcessBuilder.start()，只注入这一处即可全拦。
     * 直接调用者是 kakiku.pig2mod. 时抛 SecurityException 阻断重启。
     */
    private static boolean enableAntiExecJava() {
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
        // （-javaagent/自 attach/偷敌方实例均放弃），cachedInstrumentation 恒为 null，
        // 此分支只保留日志，重定义能力全部走 1) native JSNI RedefineClass。
        try {
            java.lang.instrument.Instrumentation inst =
                    com.lx.loveofszh.service.LOSEarlyWindowProvider.cachedInstrumentation;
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
     * 无参获取 Instrumentation。
     * 注意：jdk.internal.misc.VM 没有 getInstrumentation()，sun.instrument.InstrumentationImpl
     * 也没有静态 instrumentation 字段（JDK 9+）——反射那两处必然失败。
     * Forge 1.20.1 无 -javaagent，ModLauncher 10 也不持有 inst（源码零引用），
     * 从 Launcher 抢必然落空。真正的来源是 LOSEarlyWindowProvider.cachedInstrumentation
     * （早期窗口多路获取：敌方缓存扫描 + 自 attach 路5 造实例）。
     * 这里先返回 cachedInstrumentation，再兜底历史兼容的 Launcher 字段探测。
     */
    private static java.lang.instrument.Instrumentation getInstrumentationViaJava() {
        java.lang.instrument.Instrumentation cached =
                com.lx.loveofszh.service.LOSEarlyWindowProvider.cachedInstrumentation;
        if (cached != null) return cached;
        // 兜底：从 ModLauncher.Launcher / ClassTransformer 反射抢（ModLauncher 以 -javaagent 启动持有 inst）
        try {
            Class<?> launcherClass = Class.forName("cpw.mods.modlauncher.Launcher");
            for (String fn : new String[]{"instrumentation", "INST", "theInstrumentation"}) {
                try {
                    java.lang.reflect.Field f = launcherClass.getDeclaredField(fn);
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof java.lang.instrument.Instrumentation) {
                        return (java.lang.instrument.Instrumentation) v;
                    }
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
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
                    if (insertEnemyCheckIfAbsent(cn, mn, entryKey,
                            silentBlock ? org.objectweb.asm.Type.getReturnType(mn.desc) : null)) patched++;
                }
                if (isWrite) {
                    if (insertKlassWriteCheckIfAbsent(cn, mn, writeKey,
                            org.objectweb.asm.Type.getReturnType(mn.desc))) patched++;
                }
            }
            if (patched == 0) {
                // 两类标记都已在类里 → 上次注入成功过的幂等重触发，按成功处理并重注册守卫
                boolean already = hasLdcConstant(cn, entryKey) || hasLdcConstant(cn, writeKey);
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
     * 类里是否已存在指定 LDC 常量（注入幂等标记）。
     */
    private static boolean hasLdcConstant(ClassNode cn, String value) {
        for (MethodNode mn : cn.methods) {
            if (mn.instructions == null) continue;
            for (Object o : mn.instructions.toArray()) {
                if (o instanceof LdcInsnNode && value.equals(((LdcInsnNode) o).cst)) return true;
            }
        }
        return false;
    }

    /**
     * klass 写检查：仅当 offset（slots 2-3 的 long 参数）== 8（klass 字段在 oop+8，
     * 压缩/非压缩 oop 通用——mark word 恒为 8 字节）时才调守卫 Function 并传入
     * Long.valueOf(offset)（8 在 Long 缓存内，零分配）；其余写直接放行。
     * 注意不能用 12：压缩布局下 12 是第一个实例字段（如 AtomicLong.value），会误拦合法写。
     * 守卫未注册时同样放行。拦截=静默失败：直接返回 retType 默认值（写变 no-op），
     * 不抛异常——抛 SecurityException 会穿透 vanilla tick 帧炸掉调用线程（实测）。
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
        }
        boolean ok = enableAntiMethodHandleJava();
        System.out.println("[LOS] anti-methodhandle manual trigger: " + (ok ? "ok" : "failed"));
        return ok;
    }

    public static void init() throws Throwable {
        verbose("init() start");

        // 初始化 NativeUnsafe（native 层 Unsafe/反射，绕过 Java 层拦截）
        try {
            NativeUnsafe.init();
        } catch (Throwable ignored) {
        }

        // 启动阶段的 Service/Plugin 清理由 LOSModLocator 在共存前统一完成。
        // 这里不再在 coexistenceCoreAndMod() 之后重复修改模块层相关状态；
        // 运行期清理由 LOSThread 和 watchdog 按既有延迟策略负责。

        // 检测 EOP 是否存在 — 通过检查 EOP 的核心类是否已加载
        // 比 native 端 g_eop_jvmti_env 检测更可靠（后者依赖 GetEnv hook 捕获）
        boolean eopPresent = false;
        try {
            Class.forName("plz.lizi.endofplz.EndOfPLZMod", false, LOSCore.class.getClassLoader());
            eopPresent = true;
        } catch (ClassNotFoundException ignored) {
        }
        EOP_PRESENT = eopPresent;
        System.out.println("[LOS] EOP detected: " + eopPresent);
        try {
            JSNI.request("SetEOPPresent", eopPresent);
        } catch (Throwable ignored) {
        }

        System.out.println("[LOS] registering ClassLoadHook...");
        if (!LOSEarlyWindowProvider.classLoadGuardInstalled) {
            JSNI.request("ClassLoadHook", LOSCore.class, "loadClass");
        } else {
            System.out.println("[LOS] ClassLoadHook already installed by early guard");
        }

        // ASM 守卫：黑名单取自敌对 jar 扫描结果（isHostileJar/HOSTILE_JAR_PATHS），
        // 不硬编码包名；被拉黑 mod 的类加载回调普遍 catch(Throwable) 返回原字节码，
        // 守卫抛出的异常会被其自身吞掉，不会穿透到 JVMTI 事件层。
        if (TransformService.getConfig("asm-guard")) {
            try {
                LOSAsmGuard.install();
            } catch (Throwable t) {
                System.out.println("[LOS] ASM guard install failed: " + t);
            }
        }

        // BAD_TRANSFORMER 标记 RetransformClass 是否可用。
        // 不再用 getBytes(System.class) 检测 — retransform 核心类会导致 JVM 崩溃
        // (verifier.cpp:2034)。改用 LOS 自身类检测（走 RetransformClassLOS 绕过 hook）。
        BAD_TRANSFORMER = getBytes(LOSCore.class) == null;
        System.out.println("[LOS] BAD_TRANSFORMER=" + BAD_TRANSFORMER);

        if (!TransformService.isConfigHandled("disable-gdi") && TransformService.getConfig("disable-gdi")) {
            System.out.println("[LOS] disabling GDI functions (JSNI fallback)...");
            JSNI.request("ReturnLibAll", "Msimg32.dll");
            JSNI.request("Return", "Gdi32.dll", "StretchBlt");
            JSNI.request("Return", "Gdi32.dll", "SetPixel");
            // 额外 hook 更多 GDI 函数（BitBlt/TextOut/DrawText/Polyline/Rectangle/FillRect/SetPixelV）
            try {
                LOSNative.setGdiGuard(true);
            } catch (Throwable ignored) {
            }
        }

        if (!TransformService.isConfigHandled("disable-window") && TransformService.getConfig("disable-window")) {
            System.out.println("[LOS] disabling Window functions (JSNI fallback)...");
            JSNI.request("Return", "User32.dll", "EnableWindow");
            JSNI.request("Return", "User32.dll", "FillRect");
            JSNI.request("Return", "User32.dll", "SetWindowLongPtrW");
            JSNI.request("Return", "User32.dll", "SetWindowLongPtrA");
        }

        LOSThread.start("LOSThread");
        System.out.println("[LOS] LOSThread started");

        // 激活 attack-jvmti（独立于 clean-service，受 attack-jvmti 开关控制）
        try {
            LOSEarlyWindowProvider.attackJvmti();
            System.out.println("[LOS] attack-jvmti: " + (LOSEarlyWindowProvider.attackJvmtiEnabled ? "enabled" : "disabled"));
        } catch (Throwable t) {
            System.out.println("[LOS] attack-jvmti init failed");
            t.printStackTrace(System.out);
        }

        // 反反射 + 反 Unsafe + 反 MethodHandle + 反 Exec（受 anti-reflect / anti-unsafe / anti-methodhandle / anti-exec 开关控制）
        // 先扫描 mods 目录动态扩充黑名单（敌方换 jar/包名也能被拦），再注入几个 Anti
        scanModsForEnemyPrefixes();
        try {
            boolean antiReflect = SETTINGS.isEnabled("anti-reflect");
            boolean antiUnsafe = SETTINGS.isEnabled("anti-unsafe");
            boolean antiMethodHandle = SETTINGS.isEnabled("anti-methodhandle");
            boolean antiExec = SETTINGS.isEnabled("anti-exec");
            JSNI.request("SetAntiReflect", antiReflect);
            JSNI.request("SetAntiUnsafe", antiUnsafe);
            // native 端 hook CreateProcessW/CreateProcessA 拦截敌方带参重启
            JSNI.request("SetAntiExec", antiExec);
            // AntiMethodHandle：本 JVM 不支持 JVMTI breakpoint/method_entry 事件能力
            // （AddCapabilities ret=98），native 事件方案不可行，改走 Java 字节码注入。
            if (antiMethodHandle) {
                try {
                    boolean ok = enableAntiMethodHandleJava();
                    System.out.println("[LOS] anti-methodhandle: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-methodhandle enable failed: " + t);
                }
            } else {
                System.out.println("[LOS] anti-methodhandle: disabled");
            }
            // AntiReflect-Java：native Unsafe hook 在 jdk.internal.misc.Unsafe 上注册失败，
            // Field.get 实际未被覆盖 → 用同样的 RedefineClass 注入补上（首业务帧黑名单）
            if (antiReflect) {
                try {
                    boolean ok = enableAntiReflectJava();
                    System.out.println("[LOS] anti-reflect-java: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-reflect-java enable failed: " + t);
                }
            }
            // AntiUnsafe-Java：JDK17 的 sun.misc.Unsafe get/put/objectFieldOffset 是普通
            // Java 方法（非 native），native RegisterNatives/MinHook 全程假成功从未生效 →
            // 改用 RedefineClass 在 Java 包装层注入（首业务帧黑名单）
            if (antiUnsafe) {
                try {
                    boolean ok = enableAntiUnsafeJava();
                    System.out.println("[LOS] anti-unsafe-java: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-unsafe-java enable failed: " + t);
                }
            }
            // AntiExec-Java：重定义 ProcessBuilder.start 注入黑名单检查，拦敌方 ProcessBuilder 重启
            if (antiExec) {
                try {
                    boolean ok = enableAntiExecJava();
                    System.out.println("[LOS] anti-exec-java: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-exec-java enable failed: " + t);
                }
            }
            System.out.println("[LOS] anti-reflect: " + (antiReflect ? "enabled" : "disabled")
                    + ", anti-unsafe: " + (antiUnsafe ? "enabled" : "disabled")
                    + ", anti-exec: " + (antiExec ? "enabled" : "disabled"));
        } catch (Throwable t) {
            System.out.println("[LOS] anti-reflect/anti-unsafe/anti-methodhandle/anti-exec init failed");
            t.printStackTrace(System.out);
        }

        if (TransformService.getConfig("bind-swap-buffers")) {
            System.out.println("[LOS] binding swapBuffers...");
            JSNI.request("BindSwapBuffers", LOSCore.class, "swapBuffers");
        }

        // 启动阶段的批量 restore/reapply 不在 Forge Mod 构造线程中同步执行；
        // 由 FMLCommonSetupEvent（CONSTRUCT 完成后）触发后台任务。
        System.out.println("[LOS] startup redefine skipped: deferred until FMLCommonSetupEvent");

        // 防止物品被卸载注册：冻结 ForgeRegistries.ITEMS 的内部 map
        try {
            protectItemRegistry();
        } catch (Throwable t) {
            System.out.println("[LOS] protectItemRegistry failed");
            t.printStackTrace(System.out);
        }

        System.out.println("[LOS] initialized");
    }

    // ==================== 注册表保护 ====================

    /**
     * LOS 物品的 ResourceLocation 集合（用于校验是否被反注册）
     */
    private static final Set<String> LOS_ITEM_KEYS = new HashSet<>();
    /**
     * 已冻结的 ForgeRegistry map 引用（用于周期性校验）
     */
    private static volatile boolean registryProtected = false;

    /**
     * 防止物品被卸载注册：
     * 1. 记录所有 LOS 物品的 ResourceLocation
     * 2. 冻结 ForgeRegistry 内部 map 为不可修改版本（反射修改会抛 UnsupportedOperationException）
     * 优先使用 NativeUnsafe（绕过 Java 层反射拦截），原版反射作为 fallback
     * 3. 周期性校验（由 LOSThread 调用 verifyItemRegistry）
     */
    private static void protectItemRegistry() {
        // 1. 记录 LOS 物品 key
        LOS_ITEM_KEYS.add("loveofszh:loveofszh");
        LOS_ITEM_KEYS.add("loveofszh:deathitem");
        LOS_ITEM_KEYS.add("loveofszh:deathitem1");
        LOS_ITEM_KEYS.add("loveofszh:deathitem2");
        LOS_ITEM_KEYS.add("loveofszh:set_health_item");
        LOS_ITEM_KEYS.add("loveofszh:test_attack_item");
        LOS_ITEM_KEYS.add("loveofszh:lx_entity_spawn_egg");

        // 2. 冻结 ForgeRegistry 内部 map（仅保护非 BiMap 字段，避免破坏 BiMap 契约）
        try {
            Object forgeReg = net.minecraftforge.registries.ForgeRegistries.ITEMS;
            boolean usedNative = false;

            // 优先 NativeUnsafe（绕过 Java 层反射拦截）
            if (NativeUnsafe.isAvailable()) {
                try {
                    for (String fieldName : new String[]{"ids", "idToKey", "keyToId"}) {
                        try {
                            Object map = NativeUnsafe.getObjectField(forgeReg, fieldName);
                            if (map instanceof Map && !(map instanceof com.google.common.collect.BiMap)) {
                                @SuppressWarnings("unchecked")
                                Map<Object, Object> orig = (Map<Object, Object>) map;
                                NativeUnsafe.putObjectField(forgeReg, fieldName, java.util.Collections.unmodifiableMap(orig));
                            }
                        } catch (Throwable ignored) {
                            // 字段名可能在不同 Forge 版本不同，跳过
                        }
                    }
                    registryProtected = true;
                    usedNative = true;
                    System.out.println("[LOS] item registry protected via NativeUnsafe (LOS_ITEM_KEYS=" + LOS_ITEM_KEYS.size() + ")");
                } catch (Throwable t) {
                    System.out.println("[LOS] protectItemRegistry: NativeUnsafe freeze failed, fallback to reflect");
                    t.printStackTrace(System.out);
                }
            }

            // Fallback: 原版反射
            if (!usedNative) {
                Class<?> forgeRegClass = forgeReg.getClass();
                for (String fieldName : new String[]{"ids", "idToKey", "keyToId"}) {
                    try {
                        Field f = forgeRegClass.getDeclaredField(fieldName);
                        f.setAccessible(true);
                        Object map = f.get(forgeReg);
                        if (map instanceof Map && !(map instanceof com.google.common.collect.BiMap)) {
                            @SuppressWarnings("unchecked")
                            Map<Object, Object> orig = (Map<Object, Object>) map;
                            f.set(forgeReg, java.util.Collections.unmodifiableMap(orig));
                        }
                    } catch (NoSuchFieldException ignored) {
                    }
                }
                registryProtected = true;
                System.out.println("[LOS] item registry protected via reflect fallback (LOS_ITEM_KEYS=" + LOS_ITEM_KEYS.size() + ")");
            }
        } catch (Throwable t) {
            System.out.println("[LOS] protectItemRegistry: freeze failed");
            t.printStackTrace(System.out);
        }
    }

    /**
     * 周期性校验物品注册表：检查 LOS 物品是否被反注册。
     * 由 LOSThread 每 30 秒调用一次。
     * 优先使用 NativeUnsafe 读字段，原版反射作为 fallback。
     */
    public static void verifyItemRegistry() {
        if (!registryProtected) return;
        try {
            // 检查 LOSItems 中所有 RegistryObject 的 get() 是否返回 null
            Field[] fields = com.lx.loveofszh.init.LOSItems.class.getDeclaredFields();
            for (Field f : fields) {
                try {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    if (!f.getType().getName().contains("RegistryObject")) continue;

                    // 读取静态字段值
                    Object regObj;
                    if (NativeUnsafe.isAvailable()) {
                        // NativeUnsafe 不支持读静态字段，用反射 fallback
                        f.setAccessible(true);
                        regObj = f.get(null);
                    } else {
                        f.setAccessible(true);
                        regObj = f.get(null);
                    }
                    if (regObj == null) continue;

                    // RegistryObject.get() 应该返回非 null
                    try {
                        Object value = ((java.util.function.Supplier<?>) regObj).get();
                        if (value == null) {
                            System.out.println("[LOS] verifyItemRegistry: " + f.getName() + " returned null — registry may be tampered");
                        }
                    } catch (Throwable t) {
                        System.out.println("[LOS] verifyItemRegistry: " + f.getName() + " get() failed — registry tampered");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ==================== SETTINGS ====================

    /**
     * 加载 los.ini 配置（位于游戏根目录）。
     * 若文件不存在，则按 CONFIG_META 中的默认值与注释创建一份。
     * 必须在 LOSCore.init() 之前调用，否则所有 SETTINGS 驱动的开关均取默认值。
     */
    public static void loadSettings() {
        java.io.File configFile = new java.io.File(FMLPaths.GAMEDIR.get().toFile(), "los.ini");
        System.out.println("[LOS] loading config: " + configFile.getAbsolutePath());

        Map<String, String> defaults = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : CONFIG_META.entrySet()) {
            defaults.put(e.getKey(), e.getValue()[0]);
        }

        // 先填默认值，再用文件覆盖（Settings.load 内部逻辑）
        SETTINGS.load(configFile, "LOS config", defaults);

        // 文件不存在则按模板创建
        if (!configFile.exists()) {
            System.out.println("[LOS] config not found, creating with defaults...");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(configFile)) {
                StringBuilder sb = new StringBuilder();
                sb.append("# LOS (LoveOFSzh) 配置文件\r\n");
                sb.append("# 修改后需重启游戏生效\r\n\r\n");
                for (Map.Entry<String, String[]> e : CONFIG_META.entrySet()) {
                    sb.append("# ").append(e.getValue()[1]).append("\r\n");
                    sb.append(e.getKey()).append(" = ").append(e.getValue()[0]).append("\r\n\r\n");
                }
                fos.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
            }
        } else {
            // 文件存在：检查 CONFIG_META 中是否有缺失项，缺失则追加（保留用户已改值 + 多余项）
            try {
                Properties existing = new Properties();
                try (java.io.FileInputStream fis = new java.io.FileInputStream(configFile)) {
                    existing.load(fis);
                }
                java.util.Set<String> existingKeysLower = new java.util.HashSet<>();
                for (String k : existing.stringPropertyNames()) {
                    existingKeysLower.add(k.toLowerCase(java.util.Locale.ROOT));
                }
                java.util.List<Map.Entry<String, String[]>> missing = new java.util.ArrayList<>();
                for (Map.Entry<String, String[]> e : CONFIG_META.entrySet()) {
                    if (!existingKeysLower.contains(e.getKey().toLowerCase(java.util.Locale.ROOT))) {
                        missing.add(e);
                    }
                }
                if (!missing.isEmpty()) {
                    System.out.println("[LOS] config missing " + missing.size() + " keys, appending...");
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(configFile, true)) {
                        StringBuilder sb = new StringBuilder();
                        sb.append("\r\n# ==== 以下为新增配置项（自动追加）====\r\n\r\n");
                        for (Map.Entry<String, String[]> e : missing) {
                            sb.append("# ").append(e.getValue()[1]).append("\r\n");
                            sb.append(e.getKey()).append(" = ").append(e.getValue()[0]).append("\r\n\r\n");
                        }
                        fos.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (SETTINGS.isEnabled("verbose-log")) {
            for (String key : CONFIG_META.keySet()) {
                System.out.println("[LOS] config " + key + " = " + SETTINGS.getValue(key));
            }
        }

        LOSEarlyWindowProvider.cleanServiceEnabled = SETTINGS.isEnabled("clean-service");
        // attack-jvmti：从 SETTINGS 同步（覆盖早期读取的值）
        LOSEarlyWindowProvider.attackJvmtiEnabled = SETTINGS.isEnabled("attack-jvmti");
    }

    // ==================== ClassLoadHook 回调 ====================

    /**
     * 由 JSNI ClassLoadHook 调用，在 JVM 加载每个类时执行。
     * 对应 EOPCore.loadClass()
     */
    public static byte[] loadClass(ClassLoader loader, String vmName, Class<?> classBeingRedefined,
                                   ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        String className = vmName.replace("/", ".").replace("+", "/");

        Set<String> hostile = LOSEarlyWindowProvider.HOSTILE_SERVICE_CLASSES;
        if (LOSEarlyWindowProvider.cleanServiceEnabled && !hostile.isEmpty() && hostile.contains(vmName)) {
            System.out.println("[LOS] ClassLoadHook: BLOCKING hostile service class: " + vmName);
            return LOSEarlyWindowProvider.loadClassGuard(loader, vmName, classBeingRedefined, protectionDomain, classfileBuffer);
        }

        if (className.startsWith("com.lx.loveofszh.")) {
            if (!SOURCE.containsKey(vmName)) {
                try {
                    byte[] jarBytes = getClassBytes(getJarPath(), className);
                    if (jarBytes != null && jarBytes.length > 0) {
                        SOURCE.put(vmName, jarBytes);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        // 缓存原始字节码
        if (CLASS_FILE_CACHE.containsKey(className) && CLASS_FILE_CACHE.get(className) == null) {
            CLASS_FILE_CACHE.put(className, classfileBuffer);
            return classfileBuffer;
        }

        // 跳过内部类/Lambda/ASM/核心类
        // 注意：不跳过隐藏类（/0x 后缀），它们需要通过 MixinPro 注入
        if (className.contains("..Lambda.")
                || className.startsWith("org.objectweb.asm")
                || className.startsWith("java.lang.ClassCircularityError")
                || className.startsWith("java.lang.Throwable")) {
            return classfileBuffer;
        }

        // 检测是否为隐藏类（Java 15+ Lookup.defineHiddenClass 创建的类）
        // 隐藏类不可 retransform/redefine，但可在初始加载时通过 classFileLoadHook 修改
        boolean isHiddenClass = vmName.contains("/0x");

        try {
            byte[] sourceBytes = SOURCE.get(vmName);
            if (sourceBytes != null && sourceBytes.length > 0 && classBeingRedefined != null
                    && className.startsWith("com.lx.loveofszh.") && !java.util.Arrays.equals(classfileBuffer, sourceBytes)) {
                return sourceBytes;
            }

            ClassReader cr = new ClassReader(classfileBuffer);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, ClassReader.SKIP_DEBUG);

            // 跳过接口
            if ((cn.access & Opcodes.ACC_INTERFACE) != 0) {
                return classfileBuffer;
            }

            // restore-all 差异修复
            // 只在 restore-all 开启时才执行 diff 计算 — 避免每个类加载都触发解析
            // ReapplyMixinPro 阶段跳过（只需重注入 MixinPro）
            // 隐藏类跳过（不可 retransform，getClassBytes 也找不到）
            Map<String, MethodNode> modifyCache = new HashMap<>();
            if (SETTINGS.isEnabled("restore-all")
                    && !REAPPLYING_MIXINPRO
                    && !isHiddenClass
                    && Objects.equals(loader, TransformService.getModLoader())) {
                byte[] source = getClassBytes(className, loader);
                if (source != null && source.length > 0) {
                    byte[] core = coreTransform(source, EOP_APPLY_CORES);
                    // restore-all=true 用 modloaderTransform / restore-all=mixin 用 MixinNext
                    byte[] now = SETTINGS.getValue("restore-all").equals("true")
                            ? modloaderTransform(core)
                            : coreTransform(core, SpongePoweredMixin);
                    // 优化: 如果 core 和 now 是同一个引用（no-op 变换），跳过 diff 检查
                    if (core != now) {
                        modifyCache.putAll(restoreDiffMethod(new ClassStruct(core), new ClassStruct(now)));
                    }
                }
            }

            // 应用 restore-class 修复
            // 关键修复：只有当 cmn 有实际的指令（instructions 非 null 且非空）时才替换方法体，
            // 否则跳过 — 避免用空/无效的 instructions 覆盖原方法导致 ClassFormatError
            if (!modifyCache.isEmpty()) {
                boolean appliedAny = false;
                for (MethodNode mn : cn.methods) {
                    MethodNode cmn = modifyCache.get(mn.name + mn.desc);
                    if (cmn == null) continue;
                    // cmn 必须有实际的指令才能替换
                    if (cmn.instructions == null || cmn.instructions.size() == 0) continue;
                    mn.instructions.clear();
                    mn.instructions.insert(cmn.instructions);
                    if (cmn.tryCatchBlocks != null) {
                        mn.tryCatchBlocks = new ArrayList<>(cmn.tryCatchBlocks);
                    }
                    if (cmn.localVariables != null) {
                        mn.localVariables = new ArrayList<>(cmn.localVariables);
                    }
                    appliedAny = true;
                }
                // 如果没有任何方法被实际替换，清空 modifyCache 以便后续返回原始字节码
                if (!appliedAny) {
                    modifyCache.clear();
                }
            }

            // 在 ReapplyMixinPro 阶段重新应用 LOS MixinPro（反制 EOP ClassLoadHook）
            // 普通的 RedefineClass/RetransformClass 不触发（避免双重注入）
            // 隐藏类在初始加载时也需要应用 MixinPro（它们不可 retransform，只有一次注入机会）
            boolean mixinProApplied = false;
            if ((classBeingRedefined != null && REAPPLYING_MIXINPRO) || isHiddenClass) {
                MixinNext mixin = TransformService.getMixin();
                // LOS 自身类只跳过 MixinPro；不要提前 return，以免影响原始字节缓存/解密。
                boolean losOwned = isLosOwnedClass(classBeingRedefined)
                        || isLosOwnedInternalName(cn.name);
                if (!losOwned && mixin != null && mixin.accept(cn) > 0) {
                    mixinProApplied = true;
                    ClassWriter cw2 = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                    cn.accept(cw2);
                    return cw2.toByteArray();
                }
            }

            // 如果没有修改（modifyCache 为空且未应用 MixinPro），直接返回原始字节码
            // 避免 ClassWriter.COMPUTE_MAXS 不必要地重建字节码导致 RedefineClasses 崩溃
            if (modifyCache.isEmpty() && !mixinProApplied) {
                return classfileBuffer;
            }

            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable e) {
            System.out.println("[LOS] class load error");
            e.printStackTrace(System.out);
            return classfileBuffer;
        }
    }

    // ==================== swapBuffers 帧缓冲接管 ====================

    /**
     * 由 JSNI BindSwapBuffers 调用，在每次 swapBuffers 前执行。
     * 对应 EOPCore.swapBuffers()
     */
    public static void swapBuffers() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.isRunning() && LOS_DEATH[0]) {
                Window window = mc.getWindow();
                // === 释放鼠标并禁用输入 ===
                MouseHandler mh = mc.mouseHandler;
                mh.mouseGrabbed = false;
                mh.xpos = mh.minecraft.getWindow().getScreenWidth() / 2;
                mh.ypos = mh.minecraft.getWindow().getScreenHeight() / 2;
                GLFW.glfwSetCursorPos(mh.minecraft.getWindow().getWindow(), mh.xpos, mh.ypos);
                GLFW.glfwSetInputMode(mh.minecraft.getWindow().getWindow(), 208897, 212993);
                GLFW.glfwSetKeyCallback(window.getWindow(), (p_90939_, p_90940_, p_90941_, p_90942_, p_90943_) -> {
                });
                GLFW.glfwSetCharModsCallback(window.getWindow(), (p_90935_, p_90936_, p_90937_) -> {
                });
                KeyMapping.releaseAll();
                if (!LOS_DEATH[1]) {
                    LOS_DEATH[1] = true;
                    JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwSetCursorPos");
                    JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwSetInputMode");
                    JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwSetKeyCallback");
                    JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwSetCharModsCallback");
                    JSNI.request("DisableWindow");
                }

                GL11C.glDrawBuffer(1028);
                RenderSystem.clear(16640, Minecraft.ON_OSX);
                RenderTarget renderTarget = new LOSMainTarget(mc.getWindow().getWidth(), mc.getWindow().getHeight());
                renderTarget.bindWrite(true);
                net.minecraft.client.renderer.FogRenderer.setupNoFog();
                RenderSystem.enableCull();
                RenderSystem.viewport(0, 0, mc.getWindow().getWidth(), mc.getWindow().getHeight());
                mc.gameRenderer.renderLevel(1.0F, 0L, new PoseStack());
                renderTarget.bindWrite(true);
                RenderSystem.clear(256, Minecraft.ON_OSX);
                Matrix4f matrix4f = new Matrix4f()
                        .setOrtho(
                                0.0F,
                                (float) (window.getWidth() / window.getGuiScale()),
                                (float) (window.getHeight() / window.getGuiScale()),
                                0.0F,
                                1000.0F,
                                ForgeHooksClient.getGuiFarPlane()
                        );
                RenderSystem.setProjectionMatrix(matrix4f, VertexSorting.ORTHOGRAPHIC_Z);
                PoseStack posestack = RenderSystem.getModelViewStack();
                posestack.pushPose();
                posestack.setIdentity();
                posestack.translate(0.0, 0.0, 1000.0F - ForgeHooksClient.getGuiFarPlane());
                RenderSystem.applyModelViewMatrix();
                Lighting.setupFor3DItems();
                GuiGraphics graphics = new LOSGuiGraphics(mc, mc.renderBuffers.bufferSource());
                graphics.pose().pushPose();
                RenderSystem.clear(256, Minecraft.ON_OSX);
                graphics.pose().popPose();
                int width = mc.window.getGuiScaledWidth();
                int height = mc.window.getGuiScaledHeight();
                Method m = Gui.class.getDeclaredMethod("m_93066_");
                if (System.currentTimeMillis() - LOSDeathGui.lastTickTime > 50L) {
                    LOSDeathGui.lastTickTime = System.currentTimeMillis();
                    m.setAccessible(true);
                    m.invoke(mc.gui);
                }

                LOSDeathGui gui = new LOSDeathGui(mc.gui);
                gui.renderHotbar(mc.getFrameTime(), graphics);
                gui.tick(false);
                gui.renderHealth(width, height, graphics);
                graphics.pose().pushPose();
                graphics.fillGradient(0, 0, width, height, new Random().nextInt() * 10, new Random().nextInt() * 10);
                graphics.pose().popPose();
                graphics.pose().pushPose();
                graphics.pose().scale(3.0F, 3.0F, 3.0F);
                int omiga = 300;
                double x = Math.cos((double) System.currentTimeMillis() / omiga) * 7.0;
                double y = Math.sin((double) System.currentTimeMillis() / omiga) * 5.0;
                graphics.drawCenteredString(mc.font, Component.literal("- THE END OF YOU -"), (int) (width / 2 / 3 + x), (int) (18.0 + y), new Random().nextInt() * 10);
                graphics.pose().popPose();
                graphics.pose().pushPose();
                Button button = Button.builder(Component.literal(""), p_280796_ -> {
                }).bounds(width / 2 - 100, height / 4 + 72, 200, 20).build();
                graphics.setColor(new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat());
                graphics.blit(AbstractWidget.WIDGETS_LOCATION, button.getX(), button.getY(), 0, 66, 200, 20);
                graphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
                button = Button.builder(Component.literal(""), p_280796_ -> {
                }).bounds(width / 2 - 100, height / 4 + 96, 200, 20).build();
                graphics.setColor(new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat());
                graphics.blit(AbstractWidget.WIDGETS_LOCATION, button.getX(), button.getY(), 0, 66, 200, 20);
                graphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
                graphics.pose().popPose();
                graphics.flush();
                graphics.flush();
                posestack.popPose();
                RenderSystem.applyModelViewMatrix();
                renderTarget.unbindWrite();
                GL11C.glDrawBuffer(1029);
                GL11C.glDrawBuffer(1028);
                renderTarget.blitToScreen(mc.getWindow().getWidth(), mc.getWindow().getHeight());
                GL30C.glBindFramebuffer(36008, renderTarget.frameBufferId);
                GL30C.glBindFramebuffer(36009, 0);
                GL30C.glBlitFramebuffer(0, 0, mc.getMainRenderTarget().viewWidth, mc.getMainRenderTarget().viewHeight, 0, 0, mc.getMainRenderTarget().viewWidth, mc.getMainRenderTarget().viewHeight, 16640, 9728);
                GL11C.glFinish();
                renderTarget.destroyBuffers();
            }

            // procAll + procGui (EOP 后台逻辑)
            EntityUtil.procAll();
            LOSClient.procGui(mc);

            // EOPEX 模式：自定义渲染
            if (mc.isRunning() && EntityUtil.checkLOSOwner(Minecraft.getInstance().player) && EOPEX_MODE) {
                GL11C.glDrawBuffer(1028);
                RenderSystem.clear(16640, Minecraft.ON_OSX);
                MainTarget renderTarget = new LOSMainTarget(mc.getMainRenderTarget());
                renderTarget.bindWrite(true);
                net.minecraft.client.renderer.FogRenderer.setupNoFog();
                RenderSystem.enableCull();
                RenderSystem.viewport(0, 0, mc.getWindow().getWidth(), mc.getWindow().getHeight());
                if (mc.level != null) {
                    mc.gameRenderer.renderLevel(mc.getFrameTime(), 0L, new PoseStack());
                } else {
                    EOPEX_MODE = false;
                }

                renderTarget.bindWrite(true);
                Window window = mc.getWindow();
                RenderSystem.clear(256, Minecraft.ON_OSX);
                Matrix4f matrix4f = new Matrix4f()
                        .setOrtho(
                                0.0F,
                                (float) (window.getWidth() / window.getGuiScale()),
                                (float) (window.getHeight() / window.getGuiScale()),
                                0.0F,
                                1000.0F,
                                ForgeHooksClient.getGuiFarPlane()
                        );
                RenderSystem.setProjectionMatrix(matrix4f, VertexSorting.ORTHOGRAPHIC_Z);
                PoseStack posestack = RenderSystem.getModelViewStack();
                posestack.pushPose();
                posestack.setIdentity();
                posestack.translate(0.0, 0.0, 1000.0F - ForgeHooksClient.getGuiFarPlane());
                RenderSystem.applyModelViewMatrix();
                Lighting.setupFor3DItems();
                GuiGraphics guigraphics = new GuiGraphics(mc, mc.renderBuffers().bufferSource());
                guigraphics.pose().pushPose();
                RenderSystem.clear(256, Minecraft.ON_OSX);
                guigraphics.pose().popPose();
                if (mc.screen != null) {
                    String screenName = mc.screen.getClass().getName();
                    if (LOSClient.isAllowScreen(mc.screen)) {
                        int i = (int) (mc.mouseHandler.xpos() * mc.getWindow().getGuiScaledWidth() / mc.getWindow().getScreenWidth());
                        int j = (int) (mc.mouseHandler.ypos() * mc.getWindow().getGuiScaledHeight() / mc.getWindow().getScreenHeight());
                        mc.screen.renderWithTooltip(guigraphics, i, j, mc.getDeltaFrameTime());
                    }
                }

                guigraphics.flush();
                posestack.popPose();
                RenderSystem.applyModelViewMatrix();
                renderTarget.unbindWrite();
                GL11C.glDrawBuffer(1029);
                renderTarget.blitToScreen(mc.getWindow().getWidth(), mc.getWindow().getHeight());
                GL11C.glDrawBuffer(1028);
                GL30C.glBindFramebuffer(36008, renderTarget.frameBufferId);
                GL30C.glBindFramebuffer(36009, 0);
                GL30C.glBlitFramebuffer(0, 0, mc.getMainRenderTarget().viewWidth, mc.getMainRenderTarget().viewHeight, 0, 0, mc.getMainRenderTarget().viewWidth, mc.getMainRenderTarget().viewHeight, 16640, 9728);
                GL11C.glFinish();
                renderTarget.destroyBuffers();
            }
        } catch (Throwable e) {
            System.out.println("[LOS] render error");
            e.printStackTrace(System.out);
        }
    }

    // ==================== 辅助方法 ====================

    /**
     * 在 Java 端对指定字节码应用 MixinPro，返回修改后的字节码。
     * 不依赖 ClassFileLoadHook — 直接在传入的字节码上应用 MixinPro。
     * 用于 RetransformEOP（修改 EOP 的 SOURCE 后用 RetransformClass 触发重载）。
     *
     * @param bytes  原始字节码
     * @param vmName 类的内部名（如 "plz/lizi/endofplz/util/EOPUtil"）
     * @return 修改后的字节码，如果不需要修改则返回 null
     */
    public static byte[] reapplyMixinPro(byte[] bytes, String vmName) {
        if (bytes == null || bytes.length == 0) return null;
        try {
            ClassReader cr = new ClassReader(bytes);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, 0);

            // 跳过接口
            if ((cn.access & Opcodes.ACC_INTERFACE) != 0) return null;

            // 应用 MixinPro
            MixinNext mixin = TransformService.getMixin();
            if (mixin == null) return null;
            int applied = mixin.accept(cn);
            if (applied <= 0) return null;

            // 序列化 — MixinPro 会改方法体控制流，必须重算 StackMapFrame，
            // 否则全解限关闭验证后，rede 进去的字节码会在解释器/JIT 执行时崩溃。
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

    public static byte[] reapplyMixinPro(Class<?> cls) {
        if (cls == null) return null;
        try {
            // 基线 = 原始字节 + coreTransform（重新套 Forge Mixin），再叠我们自己的 MixinPro。
            byte[] bytes = getOriginalClassBytesForReapply(cls);
            if (bytes == null || bytes.length == 0) return null;
            return reapplyMixinPro(bytes, cls.getName().replace(".", "/"));
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] getEopSourceBytes(Class<?> cls) {
        if (cls == null || !cls.getName().startsWith("plz.lizi.")) return null;
        try {
            Class<?> eopUtil = null;
            for (Class<?> loaded : getAllLoadedClasses()) {
                if (loaded != null && "plz.lizi.endofplz.util.EOPUtil".equals(loaded.getName())) {
                    eopUtil = loaded;
                    break;
                }
            }
            if (eopUtil == null) return null;
            Field sourceField = eopUtil.getDeclaredField("SOURCE");
            sourceField.setAccessible(true);
            Object value = sourceField.get(null);
            if (!(value instanceof Map<?, ?> source)) return null;
            Object bytes = source.get(cls.getName().replace('.', '/'));
            return bytes instanceof byte[] data ? data.clone() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 取 Reapply 基线：原始字节 → coreTransform 重新套 Forge/ModLauncher Mixin。
     * 不依赖 getBytes（它在 hot-reload 模式下拿不到当前字节，永远返回 null）。
     * 敌方 Mixin 不管（会被 coreTransform 一并重新套上），只保证我们自己的 MixinPro 生效。
     */
    private static byte[] getOriginalClassBytesForReapply(Class<?> cls) {
        if (cls == null) return null;
        byte[] bytes = getEopSourceBytes(cls);
        if (bytes != null && bytes.length > 0) return bytes;
        byte[] raw = getClassBytes(cls, false);
        if (raw == null || raw.length == 0) return null;
        return coreTransform(raw);
    }

    public static byte[] getBytes(Class<?> cls) {
        if (cls == null || cls.isArray() || cls.isPrimitive()
                || cls.getName().contains("..Lambda.")
                || cls.getName().startsWith("java.lang.invoke.LambdaForm")) {
            return null;
        }
        String name = cls.getName();
        // 安全检查：跳过核心 JDK 类 — retransform 这些类会导致 JVM 崩溃
        // (verifier.cpp:2034 guarantee(cp->cache() == NULL) failed: not rewritten yet)
        if (name.startsWith("java.")
                || name.startsWith("sun.")
                || name.startsWith("jdk.")
                || name.startsWith("com.sun.")
                || name.startsWith("javax.")) {
            return null;
        }
        // LOS 自身类：native classFileLoadHook 命中 g_class_originals 时直接返回原始字节码，
        // 不调用 Java loadClass，因此 CLASS_FILE_CACHE 不会被写入，getBytes 永远返回 null。
        // 但 retransform 实际可用（native hook 接管），直接从 jar 读原始字节码作为成功标志。
        if (name.startsWith("com.lx.")) {
            try {
                return getClassBytes(getJarPath(), name);
            } catch (Throwable ignored) {
                return null;
            }
        }
        CLASS_FILE_CACHE.putIfAbsent(name, null);
        try {
            Object r = JSNI.request("RetransformClass", cls);
            System.out.println("[LOS] getBytes retransform " + name + " -> " + r
                    + " cache=" + (CLASS_FILE_CACHE.get(name) != null ? "yes," + CLASS_FILE_CACHE.get(name).length : "no"));
        } catch (Throwable t) {
            System.out.println("[LOS] getBytes retransform " + name + " threw " + t);
        }
        byte[] cached = CLASS_FILE_CACHE.remove(name);
        return cached;
    }

    /**
     * 非 JVMTI 备选：遍历 ClassLoader 获取已加载类。
     * 当 GetClassInstances（JVMTI GetLoadedClasses）被 hook 或不可用时使用。
     * 优先使用 NativeUnsafe 读取 ClassLoader.classes，原版反射作为 fallback。
     */
    private static Class<?>[] getLoadedClassesFallback() {
        Set<Class<?>> result = new HashSet<>();
        Set<ClassLoader> loaders = new HashSet<>();
        // 收集所有层级 ClassLoader：ContextClassLoader / LOS ClassLoader / SystemClassLoader
        // 同时遍历所有线程的 ContextClassLoader，覆盖更多 ClassLoader 实例
        ClassLoader[] roots = {
                Thread.currentThread().getContextClassLoader(),
                LOSCore.class.getClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        for (ClassLoader root : roots) {
            for (ClassLoader cl = root; cl != null && !loaders.contains(cl); cl = cl.getParent()) {
                loaders.add(cl);
            }
        }
        // 额外收集所有线程的 ContextClassLoader（可能存在不同的 ClassLoader 实例）
        for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
            try {
                ClassLoader cl = t.getContextClassLoader();
                while (cl != null && !loaders.contains(cl)) {
                    loaders.add(cl);
                    cl = cl.getParent();
                }
            } catch (Throwable ignored) {
            }
        }

        System.out.println("[LOS] getLoadedClassesFallback: collectors=" + loaders.size()
                + ", NativeUnsafe=" + NativeUnsafe.isAvailable());

        // 读取每个 ClassLoader 的 classes 字段（Vector<Class<?>>）
        // 同时尝试多种可能的字段名，兼容 TransformingClassLoader 等子类
        int successCount = 0;
        for (ClassLoader loader : loaders) {
            boolean found = false;
            // 尝试 ClassLoader.classes（标准字段）+ 子类可能的字段名
            for (String fieldName : new String[]{"classes", "classesVector"}) {
                try {
                    Object classesObj;
                    if (NativeUnsafe.isAvailable()) {
                        classesObj = NativeUnsafe.getObjectField(loader, fieldName);
                    } else {
                        Field classesField;
                        try {
                            classesField = loader.getClass().getDeclaredField(fieldName);
                        } catch (NoSuchFieldException nsfe) {
                            classesField = ClassLoader.class.getDeclaredField(fieldName);
                        }
                        classesField.setAccessible(true);
                        classesObj = classesField.get(loader);
                    }
                    if (classesObj instanceof java.util.Vector) {
                        @SuppressWarnings("unchecked")
                        java.util.Vector<Class<?>> classes = (java.util.Vector<Class<?>>) classesObj;
                        synchronized (classes) {
                            result.addAll(classes);
                        }
                        found = true;
                        successCount++;
                    } else if (classesObj instanceof java.util.Collection) {
                        synchronized (classesObj) {
                            result.addAll((java.util.Collection<Class<?>>) classesObj);
                        }
                        found = true;
                        successCount++;
                    }
                } catch (Throwable ignored) {
                }
                if (found) break;
            }
        }
        System.out.println("[LOS] getLoadedClassesFallback: success=" + successCount
                + "/" + loaders.size() + ", total classes=" + result.size());
        return result.toArray(new Class<?>[0]);
    }

    /**
     * 获取所有已加载类（优先 JVMTI GetClassInstances，失败则 Java 层遍历 ClassLoader）。
     * 非 JVMTI 备选路径：当 attack-jvmti 拦截了 GetLoadedClasses 或 JVMTI 不可用时自动降级。
     */
    public static Class<?>[] getAllLoadedClasses() {
        // 重试机制：DLL 双重加载时存在两个 poller 线程，使用不同的 jvmti 环境。
        // 第一个 poller 可能使用被 hook 的 jvmti 环境返回 0 个类，
        // 重试让另一个 poller（使用正常 jvmti 环境）有机会处理。
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Class<?>[] classes = (Class<?>[]) JSNI.request("GetClassInstances", Class.class);
                if (classes != null && classes.length > 0) {
                    return classes;
                }
                // 返回 0 个类 — 可能是被 hook 的 jvmti 环境，短暂等待后重试
                if (attempt < 2) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ignored) {
                    }
                }
            } catch (Throwable ignored) {
                if (attempt < 2) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ie) {
                    }
                }
            }
        }
        verbose("GetClassInstances unavailable, using ClassLoader fallback");
        return getLoadedClassesFallback();
    }

    public static Throwable reloadClass(Class<?> cls, boolean onlyOnce) {
        if (cls == null || cls.isPrimitive() || cls.isArray()) return null;
        if (onlyOnce && RELOADED_CLASSES.contains(cls.getName())) return null;
        if (cls.getName().contains("..Lambda.")) return null;

        try {
            // 统一走 RedefineClass，字节码由我们掌控，不经过其他 Transformer：
            //   - LOS 自身类：jar 原始字节码（避免 EOP/ClassLoader 篡改导致 NO_SOURCE）
            //   - 其他类：ClassLoader resource 字节码
            // 再经 LOS 自己的 loadClass 重新应用 Mixin，最后直接 RedefineClass 替换。
            byte[] buf = cls.getName().startsWith("com.lx.")
                    ? getClassBytes(cls, true)
                    : getClassBytes(cls, false);
            if (buf == null || buf.length <= 0) {
                return new NullPointerException("NO_SOURCE");
            }
            buf = loadClass(cls.getClassLoader(), cls.getName(), cls, cls.getProtectionDomain(), buf);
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
            byte[] bytes = getClassBytes(cls, true);
            if (bytes == null || bytes.length == 0) return false;
            Object result = JSNI.request("RedefineClass", cls, bytes);
            return result instanceof Integer && (Integer) result == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 获取 LOS 自身的类列表（从 JAR 扫描），结果缓存
     */
    public static Set<String> getImodClasses() {
        if (CACHED_IMODCLASSES != null) return CACHED_IMODCLASSES;
        Set<String> imod = new HashSet<>();
        String jarPath = getJarPath();
        for (String className : getResNamesFromJar(jarPath, ".class", true)) {
            imod.add(className.replace("/", "."));
        }
        CACHED_IMODCLASSES = imod;
        return imod;
    }

    /**
     * 手动触发 restore-self：对所有 LOS 自身的已加载类使用 JAR 原始字节直接重定义。
     * 供 Fix 指令调用 — 不经过 LOSCore.loadClass() 的运行时变换。
     *
     * @return {成功数, 失败数}
     */
    public static int[] runDeferredRestoreSelf() {
        if (!DEFERRED_RESTORE_SELF) return new int[]{0, 0};
        DEFERRED_RESTORE_SELF = false;
        return restoreSelf();
    }

    public static int[] restoreSelf() {
        System.out.println("[LOS] restoreSelf() manual trigger");
        Class<?>[] allClasses = getAllLoadedClasses();

        Set<String> imod = getImodClasses();
        int success = 0, error = 0;
        long start = System.currentTimeMillis();
        for (Class<?> clazz : allClasses) {
            String cname = clazz.getName();
            if (!imod.contains(cname)) continue;
            if (clazz.isPrimitive() || clazz.isArray() || clazz.isHidden()
                    || cname.contains("..Lambda.")) continue;
            // 跳过 Mixin 类 — 它们是 Mixin 处理器，直接重定义可能导致失败
            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) continue;
            // 跳过核心类（虽然 LOS 类不会匹配这些前缀，但保留防御性检查）
            if (cname.startsWith("java.") || cname.startsWith("sun.") || cname.startsWith("jdk.")) continue;
            // 跳过渲染类 — 持有 native 内存/OpenGL 资源/shader 引用，重定义可能导致验证失败或资源泄漏
            if (cname.contains(".client.render.")) continue;

            try {
                // restoreSelf 使用 JAR 内原始字节码直接 RedefineClass，
                // 不经过 reloadClass()/LOSCore.loadClass() 的运行时变换。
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

    // ==================== restoreDiffMethod ====================

    /**
     * 对比 core（仅 Forge 核心变换）和 now（完整管道变换）的差异，提取被其他 mod 修改的方法。
     * 返回的 Map 中是未受其他 mod 污染的"纯净"方法字节码。
     * — — 改造为 LOS 的 ClassFixer 用途：检测篡改并提取原始方法。
     */
    public static Map<String, MethodNode> restoreDiffMethod(ClassStruct core, ClassStruct now) {
        Map<String, MethodNode> diff = new HashMap<>();
        if (core == null || now == null) return diff;

        for (MethodNode coreMn : core.getMethods()) {
            MethodNode nowMn = now.getMethod(coreMn.name, coreMn.desc);
            if (nowMn == null) continue;

            // 关键修复：如果任一方的 instructions 为 null/空（如 ClassStruct 用 SKIP_CODE 读取），
            // 无法比较方法体，跳过 — 否则会误判为 diff，导致 modifyCache 非空，
            // 进而触发 ClassWriter.COMPUTE_MAXS 重新序列化，破坏字节码
            int coreSize = (coreMn.instructions != null) ? coreMn.instructions.size() : 0;
            int nowSize = (nowMn.instructions != null) ? nowMn.instructions.size() : 0;
            if (coreSize == 0 || nowSize == 0) {
                continue;
            }

            // 如果 core 和 now 的方法不一样，说明被其他 mod 篡改了
            // 保留 core 版本（未受污染的版本）
            if (!methodsEqual(coreMn, nowMn)) {
                diff.put(coreMn.name + coreMn.desc, coreMn);
            }
        }
        return diff;
    }

    private static boolean methodsEqual(MethodNode a, MethodNode b) {
        // 快速比较：指令数量不同则一定不同
        int aSize = (a.instructions != null) ? a.instructions.size() : 0;
        int bSize = (b.instructions != null) ? b.instructions.size() : 0;
        if (aSize != bSize) return false;
        if (aSize == 0) return true; // 两者都空 → 视为相等
        // 精确比较：指令列表的字符串表示
        try {
            String aStr = a.instructions.toString();
            String bStr = b.instructions.toString();
            return aStr.equals(bStr);
        } catch (Throwable t) {
            return false;
        }
    }

    // ==================== 字节码变换管道 ====================

    public static byte[] coreTransform(byte[] classBytes, net.minecraftforge.fml.loading.moddiscovery.ModFile... modFiles) {
        try {
            ClassReader cr = new ClassReader(classBytes);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, ClassReader.SKIP_DEBUG);

            Field instField = Class.forName("cpw.mods.modlauncher.Launcher").getDeclaredField("INSTANCE");
            instField.setAccessible(true);
            Object launcher = instField.get(null);
            if (launcher != null) {
                Method getTransformStore = launcher.getClass().getMethod("getTransformStore");
                Object transformStore = getTransformStore.invoke(launcher);
                if (transformStore != null) {
                    org.objectweb.asm.Type classType = org.objectweb.asm.Type.getObjectType(cn.name);
                    Method transform = transformStore.getClass().getMethod("transform", ClassNode.class, org.objectweb.asm.Type.class);
                    transform.invoke(transformStore, cn, classType);
                }
            }

            if (modFiles != null && modFiles.length == 1 && modFiles[0] == null) {
                MixinNext mixin = TransformService.getMixin();
                // coreTransform 可能处理 LOS 自身类；直接按内部名排除，避免污染 LOS 字节码。
                if (mixin != null && !isLosOwnedInternalName(cn.name)) {
                    mixin.accept(cn);
                }
            }

            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            return classBytes;
        }
    }

    public static byte[] modloaderTransform(byte[] classBytes) {
        return coreTransform(classBytes, SpongePoweredMixin);
    }

    // ==================== 工具方法 ====================

    public static String getJarPath() {
        try {
            String decoded = java.net.URLDecoder.decode(
                    LOSCore.class.getProtectionDomain().getCodeSource().getLocation().getPath(),
                    java.nio.charset.StandardCharsets.UTF_8
            );
            int jarIdx = decoded.lastIndexOf(".jar");
            if (jarIdx < 0) {
                // dev 环境：codeSource 是目录而非 jar，直接返回目录路径
                return new java.io.File(decoded).getAbsolutePath();
            }
            return new java.io.File(decoded.substring(0, jarIdx + 4)).getAbsolutePath();
        } catch (Throwable t) {
            return "";
        }
    }

    public static List<String> getResNamesFromJar(String jarPath, String suffix, boolean noSuffix) {
        List<String> names = new ArrayList<>();
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath)) {
            java.util.Enumeration<java.util.jar.JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                String entryName = entries.nextElement().getName();
                if (noSuffix && entryName.endsWith(suffix)) {
                    names.add(entryName.substring(0, entryName.length() - suffix.length()));
                }
            }
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        return names;
    }

    public static Map<String, byte[]> getResBytesFromJar(String jarPath, String suffix) {
        Map<String, byte[]> result = new HashMap<>();
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath)) {
            jar.stream()
                    .filter(ex -> ex.getName().endsWith(suffix) && !ex.isDirectory())
                    .forEach(ex -> {
                        try (java.io.InputStream is = jar.getInputStream(jar.getEntry(ex.getName()))) {
                            result.put(
                                    ex.getName().replace(suffix, ""),
                                    is.readAllBytes()
                            );
                        } catch (java.io.IOException ignored) {
                        }
                    });
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        return result;
    }

    public static List<String> getFilesInDir(String folderPath, String extension, int deep) {
        List<String> filePaths = new ArrayList<>();
        java.io.File folder = new java.io.File(folderPath);
        if (folder.exists() && folder.isDirectory()) {
            String suffix = extension.startsWith(".") ? extension : "." + extension;
            suffix = suffix.toLowerCase();
            java.io.File[] files = folder.listFiles();
            if (files != null) {
                deep = deep == -1 ? -1 : Math.max(0, deep - 1);
                for (java.io.File file : files) {
                    if (file.isDirectory() && (deep == -1 || deep > 0)) {
                        filePaths.addAll(getFilesInDir(file.getAbsolutePath(), extension, deep));
                    } else if (file.getName().toLowerCase().endsWith(suffix)) {
                        filePaths.add(file.getAbsolutePath());
                    }
                }
            }
        }
        return filePaths;
    }

    public static String simpleClassName(String name) {
        int lastDot = name.lastIndexOf('.');
        return lastDot >= 0 ? name.substring(lastDot + 1) : name;
    }

    public static byte[] getClassBytes(Class<?> clazz, boolean fromSource) {
        if (clazz == null) return null;
        try {
            if (fromSource) {
                return getClassBytes(getJarPath(), clazz.getName());
            } else {
                return getClassBytes(clazz.getName(), clazz.getClassLoader());
            }
        } catch (Throwable t) {
            return null;
        }
    }

    public static byte[] getClassBytes(String className, ClassLoader loader) {
        if (loader == null) return null;
        String path = className.replace(".", "/") + ".class";
        try (java.io.InputStream is = loader.getResourceAsStream(path)) {
            if (is == null) return null;
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int len;
            while ((len = is.read(buf)) != -1) {
                baos.write(buf, 0, len);
            }
            return baos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    public static byte[] getClassBytes(String jarPath, String className) throws Exception {
        if (jarPath.isEmpty()) return null;
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath)) {
            String classPath = className.replace('.', '/') + ".class";
            java.util.jar.JarEntry entry = jar.getJarEntry(classPath);
            if (entry == null) return null;
            try (java.io.InputStream is = jar.getInputStream(entry)) {
                return is.readAllBytes();
            }
        }
    }

    // ==================== 表格输出辅助 ====================

    private static String padRight(String s, int n) {
        if (s.length() >= n) return s;
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < n) sb.append(' ');
        return sb.toString();
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(c);
        return sb.toString();
    }

    // ==================== 私有辅助方法 ====================

    /**
     * 判断已加载 Class 是否属于 LOS。不能只依赖类名：LxEntity/NinetyOneWither
     * 会通过 TransformService.setClassName 伪装成 Minecraft 类（例如 Cat）。
     */
    private static boolean isLosOwnedClass(Class<?> cls) {
        if (cls == null) return false;
        String name = cls.getName();
        return name.startsWith("com.lx.")
                || cls == com.lx.loveofszh.entity.LxEntity.class
                || cls == com.lx.loveofszh.entity.nineonewither.NinetyOneWither.class;
    }

    /**
     * 判断 ASM 内部名是否属于 LOS 自身包（含混淆的 LOS 内部包）。
     */
    private static boolean isLosOwnedInternalName(String internalName) {
        return internalName != null
                && (internalName.startsWith("com/lx/loveofszh/")
                || internalName.startsWith("com/lx/obf/")
                || internalName.startsWith("com.lx.loveofszh.")
                || internalName.startsWith("com.lx.obf."));
    }

    /**
     * 仅比较 JVM retransform/redefine 不允许改变的类结构 schema。
     */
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

    /**
     * 比较 patched 字节码与「当前已加载类」的 schema 是否一致。
     * 全解限 patch 会放过「删除成员」的 rede，但产品 HotSpot 不会迁移 vtable/itable/字段布局，
     * 直接 rede 会在 jvm.dll 内崩溃。这里用反射取当前已加载类的方法/字段（去 synthetic），
     * 只要 patched 缺少任何一个已加载成员（即会删掉敌方/Forge Mixin 注入的成员），就返回 false。
     */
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

    /**
     * 选择性重新应用 MixinPro — 只处理匹配 MixinPro 目标的已加载类。
     *
     * @return 成功重定义的类数量
     */
    private static int reapplyMixinProSelective() {
        MixinNext mixin = TransformService.getMixin();
        if (mixin == null) {
            System.out.println("[LOS] MixinPro: MixinNext not initialized, skip");
            return 0;
        }

        Set<String> targetClassNames = mixin.getTargetClassNames();
        verbose("MixinPro targets: " + targetClassNames.size() + " unique classes");

        // 加载目标类（Class.forName），用于后续 isAssignableFrom 检查
        Set<Class<?>> targetClasses = new HashSet<>();
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        for (String name : targetClassNames) {
            for (ClassLoader loader : new ClassLoader[]{contextLoader, LOSCore.class.getClassLoader(), ClassLoader.getSystemClassLoader()}) {
                if (loader == null) continue;
                try {
                    targetClasses.add(Class.forName(name, false, loader));
                    break;
                } catch (Throwable ignored) {
                }
            }
        }
        verbose("MixinPro targets loaded: " + targetClasses.size() + " classes");

        // 获取所有已加载类（优先 JVMTI，失败则 Java 层遍历 ClassLoader）
        Class<?>[] allClasses = getAllLoadedClasses();
        for (Class<?> cls : allClasses) {
            if (targetClassNames.contains(cls.getName())) targetClasses.add(cls);
        }

        // 预筛选前先排除 LOS-owned 类：类名可能伪装成 Minecraft Cat，必须用对象身份判断。
        int skippedOwned = 0;
        Set<Class<?>> matched = new HashSet<>();
        for (Class<?> cls : allClasses) {
            if (isLosOwnedClass(cls)) {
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
            if (cls.isArray() || cls.isPrimitive() || cls.isHidden()
                    || (!SETTINGS.isEnabled("retransform-mods")
                    && cls.getName().startsWith("plz.lizi.endofplz."))) {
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
                // 基线 = 原始字节 + coreTransform（重新套 Forge Mixin），再叠我们自己的 MixinPro。
                byte[] source = getOriginalClassBytesForReapply(cls);
                if (source == null || source.length == 0) {
                    counts[1]++;
                    resultCodes.merge(-2, 1, Integer::sum); // NO_SOURCE
                    continue;
                }
                ClassNode baseline = new ClassNode(Opcodes.ASM9);
                new ClassReader(source).accept(baseline, ClassReader.SKIP_DEBUG);
                byte[] patched = reapplyMixinPro(source, cls.getName().replace('.', '/'));
                if (patched == null || patched.length == 0) {
                    counts[1]++;
                    resultCodes.merge(-3, 1, Integer::sum); // NO_PATCH
                    continue;
                }
                ClassNode patchedNode = new ClassNode(Opcodes.ASM9);
                new ClassReader(patched).accept(patchedNode, ClassReader.SKIP_DEBUG);
                // 第三方/Minecraft 类走 RedefineClass 前保持 baseline schema，避免非法增删成员。
                if (!sameClassSchema(baseline, patchedNode)) {
                    schemaSkipped++;
                    resultCodes.merge(-4, 1, Integer::sum); // SCHEMA_CHANGED
                    verbose("MixinPro schema changed, skip: " + cls.getName());
                    continue;
                }
                // 关键：patched 必须与「当前已加载类」schema 一致。
                // 原始字节 + 我们的 MixinPro 缺少敌方/Forge Mixin 注入的成员时，直接 rede 会删成员，
                // 全解限放过校验后 jvm.dll 崩溃。此时跳过，不能硬 rede。
                if (!matchesLoadedSchema(cls, patchedNode)) {
                    schemaSkipped++;
                    resultCodes.merge(-5, 1, Integer::sum); // LOADED_SCHEMA_MISMATCH
                    verbose("MixinPro loaded-schema mismatch, skip: " + cls.getName());
                    continue;
                }
                // 仅在 schema 校验通过后提交 EOP SOURCE，schema 变化的 patched 不得污染缓存。
                putEopSourceBytes(cls, patched);
                Object result = JSNI.request("RedefineClass", cls, patched);
                int code = result instanceof Integer ? (Integer) result : -1;
                resultCodes.merge(code, 1, Integer::sum);
                if (code == 0) {
                    counts[0]++;
                } else {
                    counts[1]++;
                    verbose("MixinPro redefine failed: " + cls.getName() + " (err=" + result + ")");
                }
            } catch (Throwable t) {
                counts[1]++;
                resultCodes.merge(-1, 1, Integer::sum); // EXCEPTION
                verbose("MixinPro redefine failed: " + cls.getName() + " (" + t + ")");
            }
        }
        long time = System.currentTimeMillis() - start;
        System.out.println("[LOS] MixinPro done: " + counts[0] + " success, " + counts[1] + " errors"
                + " (skippedOwned=" + skippedOwned + ", filtered=" + filtered
                + ", schemaSkipped=" + schemaSkipped + ", resultCodes=" + resultCodes + ", " + time + "ms)");
        return counts[0];
    }

    private static void putEopSourceBytes(Class<?> cls, byte[] bytes) {
        if (cls == null || bytes == null || !cls.getName().startsWith("plz.lizi.")) return;
        try {
            Class<?> eopUtil = null;
            for (Class<?> loaded : getAllLoadedClasses()) {
                if (loaded != null && "plz.lizi.endofplz.util.EOPUtil".equals(loaded.getName())) {
                    eopUtil = loaded;
                    break;
                }
            }
            if (eopUtil == null) return;
            Field sourceField = eopUtil.getDeclaredField("SOURCE");
            sourceField.setAccessible(true);
            Object value = sourceField.get(null);
            if (value instanceof Map source) {
                source.put(cls.getName().replace('.', '/'), bytes.clone());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 手动触发选择性 ReapplyMixinPro（/LOS ReapplyMixin 指令用）。
     *
     * @return 成功重定义的类数量
     */
    public static int reapplyMixinProManual() {
        REAPPLYING_MIXINPRO = true;
        try {
            return reapplyMixinProSelective();
        } catch (Throwable t) {
            System.out.println("[LOS] ReapplyMixinPro (manual) failed");
            t.printStackTrace(System.out);
            return 0;
        } finally {
            REAPPLYING_MIXINPRO = false;
        }
    }

    public static boolean startReapplyMixinProAsync() {
        if (!REAPPLY_MIXINPRO_RUNNING.compareAndSet(false, true)) return false;
        Thread worker = new Thread(() -> {
            System.out.println("[LOS] ReapplyMixinPro: async retransform phase started");
            try {
                // 直接走 native retransform（RetransformClasses → CFLH → loadClass 注入 MixinPro）。
                // native 侧只筛 net/minecraft/ 类、分批执行，并在期间临时关闭 EOP 的
                // ClassFileLoadHook，避免我们的字节在事件链中被 EOP 叠改；返回成功类数。
                REAPPLYING_MIXINPRO = true;
                Object result = JSNI.requestWithTimeout("ReapplyMixinPro", 300_000L);
                LAST_REAPPLY_MIXINPRO_COUNT = result instanceof Integer ? (Integer) result : 0;
                System.out.println("[LOS] ReapplyMixinPro: async complete count=" + LAST_REAPPLY_MIXINPRO_COUNT
                        + (result instanceof Integer ? "" : " (native error: " + result + ")"));
            } catch (Throwable t) {
                LAST_REAPPLY_MIXINPRO_COUNT = 0;
                System.out.println("[LOS] ReapplyMixinPro: async failed: " + t);
            } finally {
                REAPPLYING_MIXINPRO = false;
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

    /**
     * 延后启动期的大批量类重写，避免在 Forge CONSTRUCT 构造线程中同步执行 JVMTI。
     * 只调度一次；失败由日志记录，不阻塞 ModLoading 生命周期。
     */
    public static void scheduleStartupRewrites() {
        if (STARTUP_REWRITES_SCHEDULED) return;
        synchronized (LOSCore.class) {
            if (STARTUP_REWRITES_SCHEDULED) return;
            STARTUP_REWRITES_SCHEDULED = true;
        }
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(15_000L);
                if (STARTUP_REWRITES_STARTED) return;
                STARTUP_REWRITES_STARTED = true;
                long start = System.currentTimeMillis();
                System.out.println("[LOS] startup redefine phase: begin");
                applyToLoadedClasses();
                if (SETTINGS.isEnabled("reapply-mixinpro")) {
                    System.out.println("[LOS] reapplying MixinPro (deferred)...");
                    REAPPLYING_MIXINPRO = true;
                    try {
                        Object result = JSNI.request("ReapplyMixinPro");
                        System.out.println("[LOS] ReapplyMixinPro (deferred) result=" + String.valueOf(result));
                    } finally {
                        REAPPLYING_MIXINPRO = false;
                    }
                }
                System.out.println("[LOS] startup redefine phase: complete elapsed="
                        + (System.currentTimeMillis() - start) + "ms");
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                System.out.println("[LOS] startup redefine phase failed");
                t.printStackTrace(System.out);
            }
        }, "LOS-Deferred-Startup-Rewrites");
        worker.setDaemon(true);
        worker.start();
    }

    private static void applyToLoadedClasses() {
        Set<String> SUCCESSES = new HashSet<>();
        Map<String, Throwable> ERRORS = new HashMap<>();

        Class<?>[] ALL_CLASSES = getAllLoadedClasses();
        if (ALL_CLASSES == null || ALL_CLASSES.length == 0) {
            System.out.println("[LOS] getAllLoadedClasses returned empty, skip applyToLoadedClasses");
            return;
        }
        verbose("GetClassInstances returned " + ALL_CLASSES.length + " classes");

        // 收集 LOS 自己的类
        Set<String> IMODCLASSES = getImodClasses();
        verbose("IMODCLASSES: " + IMODCLASSES.size() + " classes from " + getJarPath());

        // 收集需要 restore-all 修复的类
        // 只在 restore-all 开启时才执行 diff 计算 — 避免不必要的扫描开销
        Set<String> MODIFY_CLASSES = new HashSet<>();
        boolean restoreAllReloadAll = SETTINGS.getValue("restore-all").equals("true");
        if (SETTINGS.isEnabled("restore-all")) {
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
                verbose("MODIFY_CLASSES: " + MODIFY_CLASSES.size() + " classes (restore-all=true, skip diff)");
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
                        byte[] source = getClassBytes(clazz, false);
                        if (source != null) {
                            byte[] core = coreTransform(source, EOP_APPLY_CORES);
                            byte[] now = coreTransform(core, SpongePoweredMixin);
                            if (core != now) {
                                if (!restoreDiffMethod(new ClassStruct(core), new ClassStruct(now)).isEmpty()) {
                                    MODIFY_CLASSES.add(cname);
                                }
                            }
                            scanned++;
                        }
                    }
                }
                long diffTime = System.currentTimeMillis() - diffStart;
                verbose("MODIFY_CLASSES: " + MODIFY_CLASSES.size() + " classes need restore"
                        + " (scanned=" + scanned + ", skippedCore=" + skippedCore + ", " + diffTime + "ms)");
            }
        } else {
            verbose("MODIFY_CLASSES: skipped (restore-all=false)");
        }

        // 遍历已加载类，对需要重定义的类执行 reload
        // 分开关控制：
        //   restore-self   = retransform LOS 自己的类 (IMODCLASSES)
        //   restore-all    = retransform 被篡改的类 (MODIFY_CLASSES)
        boolean restoreSelf = SETTINGS.isEnabled("restore-self");
        boolean restoreAll = SETTINGS.isEnabled("restore-all");
        if (restoreSelf && EOP_PRESENT) {
            DEFERRED_RESTORE_SELF = true;
            restoreSelf = false;
        }
        verbose("reload flags: restore-self=" + restoreSelf + " restore-all=" + restoreAll);

        long reloadStart = System.currentTimeMillis();

        // 批量收集 LOS 自身类（restore-self），稍后一次性 retransform
        // 这样可以把 71 次自旋等待 + JVMTI 调用合并为 1 次，大幅减少开销
        List<Class<?>> losBatch = new ArrayList<>();
        // 非 LOS 类（restore-all）仍逐个处理
        for (Class<?> clazz : ALL_CLASSES) {
            String cname = clazz.getName();
            // 跳过核心 JDK/ASM 类 — retransform 这些类会失败或破坏 JVM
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
            // 跳过 Mixin 类 — 它们是 Mixin 处理器，retransform 会导致失败
            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) {
                continue;
            }
            // 跳过渲染类 — 持有 native 内存/OpenGL 资源/shader 引用，retransform 会导致验证失败或资源泄漏
            if (cname.contains(".client.render.")) {
                continue;
            }
            boolean shouldReload = false;
            if (restoreSelf && IMODCLASSES.contains(cname)) {
                // 跳过 LOSCore 自身 — 正在执行的 init() 栈帧用的字节码若被替换，
                // 后续代码（ReapplyMixinPro 等）会按篡改版本执行（可能直接 return）。
                // LOSCore 自身会在 init() 完成后单独 retransform。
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
                Throwable t = reloadClass(clazz, true);
                if (t == null) {
                    SUCCESSES.add(cname);
                } else {
                    ERRORS.put(cname, t);
                }
            }
        }

        // 逐个 RedefineClass LOS 自身类（jar 原始字节码，不经过其他 Transformer）
        if (!losBatch.isEmpty()) {
            long batchStart = System.currentTimeMillis();
            for (Class<?> cls : losBatch) {
                Throwable t = reloadClass(cls, true);
                if (t == null) {
                    SUCCESSES.add(cls.getName());
                } else {
                    ERRORS.put(cls.getName(), t);
                }
            }
            long batchTime = System.currentTimeMillis() - batchStart;
            verbose("LOS redefine: " + losBatch.size() + " classes (" + batchTime + "ms)");
        }

        long reloadTime = System.currentTimeMillis() - reloadStart;
        System.out.println("[LOS] applyToLoadedClasses done: " + SUCCESSES.size() + " success, " + ERRORS.size() + " errors (" + reloadTime + "ms)");
        // 只打印前 20 个失败的类，避免日志过长
        int errPrinted = 0;
        for (String name : ERRORS.keySet()) {
            if (errPrinted++ >= 20) {
                System.out.println("[LOS] ... " + (ERRORS.size() - 20) + " more errors");
                break;
            }
            System.out.println("[LOS] reload failed: " + name);
        }
    }

    // ==================== 内部类 ====================

    public static class Settings {
        private final Map<String, String> values = new HashMap<>();

        public void load(java.io.File file, String comment, Map<String, String> defaults) {
            values.putAll(defaults);
            try {
                if (file.exists()) {
                    Properties props = new Properties();
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                        props.load(fis);
                    }
                    for (String key : props.stringPropertyNames()) {
                        String val = props.getProperty(key);
                        // 大小写不敏感覆盖：如果已有大小写不同的 key，覆盖它而不是新增
                        String existingKey = null;
                        String lower = key.toLowerCase(java.util.Locale.ROOT);
                        for (String k : values.keySet()) {
                            if (k.toLowerCase(java.util.Locale.ROOT).equals(lower)) {
                                existingKey = k;
                                break;
                            }
                        }
                        if (existingKey != null) {
                            values.put(existingKey, val); // 覆盖已有的（大小写不同的）key
                        } else {
                            values.put(key, val);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 大小写不敏感的 key 查找，容忍 los.ini 手写时的键名大小写差异。
        private String findCI(String key) {
            String exact = values.get(key);
            if (exact != null) return exact;
            String lower = key.toLowerCase(java.util.Locale.ROOT);
            for (Map.Entry<String, String> e : values.entrySet()) {
                if (e.getKey().toLowerCase(java.util.Locale.ROOT).equals(lower)) {
                    return e.getValue();
                }
            }
            return null;
        }

        public boolean isEnabled(String key) {
            String v = findCI(key);
            return v != null && (v.equals("true") || v.equals("mixin"));
        }

        public String getValue(String key) {
            String v = findCI(key);
            return v != null ? v : "";
        }
    }

    public static void verbose(String message) {
        if (SETTINGS.isEnabled("verbose-log")) {
            System.out.println("[LOS] " + message);
        }
    }

    // ============================================================
    // 从 util/Util 搬来：让 native 重走一遍 MixinPro 注入
    // ============================================================

    public static Object reapplyMixinPro() {
        try {
            // 回到 native retransform：置 REAPPLYING_MIXINPRO=true，调 native ReapplyMixinPro。
            // 由 RetransformClasses → ClassFileLoadHook → loadClass 重新注入 MixinPro，
            // 不再走 Java redefine（coreTransform/RedefineClass 会产生 schema 不一致 64/71）。
            com.lx.loveofszh.core.LOSCore.REAPPLYING_MIXINPRO = true;
            try {
                return com.lx.loveofszh.jni.JSNI.request("ReapplyMixinPro");
            } finally {
                com.lx.loveofszh.core.LOSCore.REAPPLYING_MIXINPRO = false;
            }
        } catch (Throwable t) {
            System.out.println("[LOS] reapplyMixinPro failed: " + t);
            return null;
        }
    }
}
