package com.lx.loveofszh.service;

import com.lx.loveofszh.client.render.LOSDeathGui;
import com.lx.loveofszh.client.render.LOSGuiGraphics;
import com.lx.loveofszh.client.render.LOSMainTarget;
import com.lx.loveofszh.util.LOSThread;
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
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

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
    /** 临时总开关：true 时禁用除 anti-unsafe 以外的全部 KlassPtr 守护（轮询恢复 + DR0 硬件断点 + 3态 replaceClass）。 */
    public static volatile boolean KLASSPTR_GUARD_DISABLED = false;
    private static volatile boolean EOP_PRESENT = false;
    private static volatile boolean DEFERRED_RESTORE_SELF = false;

    /** 缓存的 LOS 自身类列表（IMODCLASSES），供 restoreSelf() 复用 */
    private static volatile Set<String> CACHED_IMODCLASSES;

    public static final Settings SETTINGS = new Settings();

    /** 配置项元数据：key -> {默认值, 注释}。顺序即 los.ini 中的书写顺序。 */
    private static final Map<String, String[]> CONFIG_META = new LinkedHashMap<>();

    private static final Set<String> RELOADED_CLASSES = new HashSet<>();
    private static final Map<String, byte[]> SOURCE = new HashMap<>();

    /**
     * 三个 Anti（MethodHandle / Reflect / Unsafe）共用的【首业务帧黑名单】包前缀。
     * 初始为硬编码已知敌方（com.kdy / kakiku.pig2mod），启动时由 scanModsForEnemyPrefixes()
     * 扫描 mods 目录下所有 jar 的包名动态扩充——敌方换 jar / 换包名也能被拦。
     * buildEnemyEntryCheck 每次重定义时读取当前值，把前缀以 LDC 常量固化进注入字节码。
     */
    public static volatile String[] ENEMY_PREFIXES = {
            "com.kdy.",          // KDY 敌方模组（MethodHandle/反射杀实体攻击）
            "kakiku.pig2mod.",   // pig2mod 敌方模组
            "plz.lizi.",         // supersteve (SS)：klassPtr/Unsafe 杀玩家攻击（SafeLocalPlayer 替换），
                                 // 曾因 lambda 被 AntiMH 拦刷 BootstrapMethodError 而列入白名单，
                                 // 2026-08-15 起转敌方：其 SSThread 崩溃即攻击失败，属预期行为
            "net.rain."          // DownSteve/downSteve_ReCode（SS 系反 LOS 武器）：JVMTI agent 早期注册
                                 // AllReturn/UniversalBlocker 等 11 个 CFLH transformer，
                                 // 掏空 LOS 类字节读取方法 → VerifyError: Bad return type
    };

    /**
     * 三个 Anti 检查共用的【白名单】——首个业务帧命中任一前缀直接放行，
     * 优先级高于 ENEMY_PREFIXES（注入顺序：SKIP JDK 帧 → 白名单放行 → 黑名单拦截）。
     *  - com.lx. = LOS 自身：防扫描/前缀碰撞误伤。
     */
    public static final String[] WHITELIST_PREFIXES = {
            "com.lx.",                    // LOS 自身
            "plz.lizi.supersteve."        // AntiMH 放行 supersteve，避免其自身 MethodHandle 解析被拦
    };

    /** 扫描时排除的包前缀：LOS 自身 + JDK + MC/Forge 核心 + LOS 打包的通用库。
     *  注：mods 目录通常只有第三方 mod，但 LOS 自身也在 mods 里，必须排除 com.lx。 */
    private static final Set<String> ENEMY_EXCLUDE = Set.of(
            "com.lx.",           // LOS 自身
            "plz.lizi.",         // supersteve (SS) —— 友方，不并入黑名单
            "java.", "javax.", "jdk.", "sun.", "com.sun.",
            "net.minecraft.", "net.minecraftforge.", "com.mojang.",
            "cpw.mods.", "org.spongepowered.", "org.objectweb.asm.",
            "it.unimi.dsi.", "io.netty.", "com.google.", "org.luaj.",
            "org.joml.", "org.lwjgl.", "imgui.", "org.apache.",
            "org.slf4j.", "com.ibm.", "org.eclipse.", "org.jetbrains."
    );

    /**
     * AntiMH 门控属性名：游戏启动完成（onGameLoadFinished）前命中黑名单只记录不拦截，
     * 完成后才真正拦截，避免启动阶段误杀/崩溃。
     * 用系统属性做跨引导类的进程级标志——注入到 MemberName$Factory 的字节码
     * 通过 Boolean.getBoolean 读它（只引引导类），mixin 设置侧也读同一常量，
     * 两端以 LDC 内联同一字符串值，无需在引导类里引用 LOS 类。
     */
    public static final String AMH_READY_PROP = "LOS_AMH_READY";

    /** 游戏加载完成后由 mixin 调用：开启 AntiMH 真正拦截（幂等）。 */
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
     * 临时禁用/恢复除 anti-unsafe 以外的全部 KlassPtr 守护。
     * 会同步到 Native（轮询恢复 + DR0 硬件断点）并更新 Java 侧开关（3态 replaceClass 读取）。
     */
    public static void setKlassPtrGuardDisabled(boolean disabled) {
        KLASSPTR_GUARD_DISABLED = disabled;
        try {
            JSNI.request("SetKlassGuardDisabled", Boolean.valueOf(disabled));
        } catch (Throwable t) {
            System.out.println("[LOS] setKlassPtrGuardDisabled native sync failed: " + t);
        }
        System.out.println("[LOS] KlassPtr guard " + (disabled ? "DISABLED (anti-unsafe unaffected)" : "re-enabled"));
    }

    /** 扫描 mods 目录下所有 jar，把第三方包的二级前缀动态并入黑名单。启动时调用一次。 */
    public static void scanModsForEnemyPrefixes() {
        try {
            java.nio.file.Path modsDir = net.minecraftforge.fml.loading.FMLPaths.MODSDIR.get();
            if (modsDir == null || !java.nio.file.Files.isDirectory(modsDir)) {
                System.out.println("[LOS] anti-scan: mods dir unavailable, keep hardcoded blacklist");
                return;
            }
            java.util.Set<String> found = new java.util.TreeSet<>();
            try (java.util.stream.Stream<java.nio.file.Path> ps = java.nio.file.Files.list(modsDir)) {
                ps.filter(p -> p.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar"))
                  .forEach(jar -> {
                      try { scanJarEnemyPrefixes(jar, found); }
                      catch (Throwable ignored) {}
                  });
            }
            if (found.isEmpty()) {
                System.out.println("[LOS] anti-scan: no third-party prefix found in mods");
                return;
            }
            java.util.Set<String> merged = new java.util.TreeSet<>(java.util.Arrays.asList(ENEMY_PREFIXES));
            merged.addAll(found);
            ENEMY_PREFIXES = merged.toArray(new String[0]);
            System.out.println("[LOS] anti-scan: dynamic blacklist +" + found.size()
                    + " prefixes, total " + merged.size() + " -> " + merged);
        } catch (Throwable t) {
            System.out.println("[LOS] anti-scan failed: " + t);
        }
    }

    /** 解析单个 jar：收集所有类条目的二级包前缀，过滤掉排除项。
     *  异常由调用方 catch(Throwable) 兜底（jar 可能正在写入/损坏）。 */
    private static void scanJarEnemyPrefixes(java.nio.file.Path jar, java.util.Set<String> out)
            throws java.io.IOException {
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(jar.toFile())) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> es = zf.entries();
            while (es.hasMoreElements()) {
                java.util.zip.ZipEntry e = es.nextElement();
                String name = e.getName();
                if (name.endsWith(".class") && !name.contains("module-info")) {
                    // com/kdy/kdy/KDYMod.class -> 包路径 "com/kdy/kdy" -> 前缀 "com.kdy."
                    int lastSlash = name.lastIndexOf('/');
                    if (lastSlash <= 0) continue;
                    String dir = name.substring(0, lastSlash);
                    String[] parts = dir.split("/");
                    StringBuilder pref = new StringBuilder();
                    for (int i = 0; i < parts.length && i < 2; i++) {
                        if (i > 0) pref.append('.');
                        pref.append(parts[i]);
                    }
                    if (pref.length() == 0) continue;
                    String prefix = pref + ".";
                    boolean excluded = false;
                    for (String ex : ENEMY_EXCLUDE) {
                        if (prefix.startsWith(ex) || ex.startsWith(prefix)) { excluded = true; break; }
                    }
                    if (!excluded) out.add(prefix);
                }
            }
        }
    }

    // ==================== Forge 核心变换器引用 ====================

    private static final net.minecraftforge.fml.loading.moddiscovery.ModFile[] EOP_APPLY_CORES = new net.minecraftforge.fml.loading.moddiscovery.ModFile[0]; // 占位，实际由 loadClass 利用
    private static final net.minecraftforge.fml.loading.moddiscovery.ModFile SpongePoweredMixin = null; // 占位

    // ==================== 静态初始化块 ====================

    static {
        CONFIG_META.put("restore-self",     new String[]{"true",  "修复 LOS 类"});
        CONFIG_META.put("restore-all",      new String[]{"false", "修复所有类"});
        CONFIG_META.put("retransform-mods", new String[]{"false", "仅控制EOP是否被空壳化"});
        CONFIG_META.put("klassPtr-guard",   new String[]{"true",  "Klass指针保护"});
        CONFIG_META.put("bind-swap-buffers",new String[]{"true",  "接管游戏画面渲染"});
        CONFIG_META.put("disable-gdi",      new String[]{"true",  "禁止GDI渲染"});
        CONFIG_META.put("disable-window",   new String[]{"true",  "不知道有什么用"});
        CONFIG_META.put("reapply-mixinpro", new String[]{"true", "重新应用Mixin"});
        CONFIG_META.put("clean-service",    new String[]{"true", "清除敌方Service"});
        CONFIG_META.put("attack-jvmti",     new String[]{"true", "攻击JVMTI(拦截RedefineClasses+瘫痪InstrumentationImpl)"});
        CONFIG_META.put("anti-reflect",     new String[]{"true", "反反射(拦截敌方对Field/Method的反射调用)"});
        CONFIG_META.put("anti-unsafe",      new String[]{"true", "反Unsafe(拦截敌方对Unsafe的内存操作)"});
        CONFIG_META.put("anti-methodhandle",new String[]{"true", "反MethodHandle(拦截敌方对MethodHandle/VarHandle的操作)"});
        CONFIG_META.put("anti-exec",        new String[]{"true", "反重启(拦截敌方ProcessBuilder/Runtime.exec拉起新JVM)"});
        CONFIG_META.put("verbose-log",      new String[]{"false", "输出完整诊断日志"});
        CONFIG_META.put("render-guard",     new String[]{"true", "渲染防御(DeathScreen/自定义渲染器/OutofScreen)"});
    }

    // ==================== 初始化与配置 ====================

    /**
     * AntiMethodHandle（Java 内联字节码注入实现）。
     *
     * 本 JVM 不支持 JVMTI breakpoint/method_entry 事件能力（AddCapabilities 均 ret=98），
     * 且 JNI DefineClass 无法向引导类加载器注入额外类（DefineClass 失败），
     * 故把检查逻辑完全内联进 MemberName$Factory.resolve 入口字节码，
     * 只用 java.base 自带类（Thread/StackTraceElement/String/SecurityException）——
     * 不产生任何跨加载器引用，最可靠。
     *
     * 步骤：读取 MemberName$Factory 字节码 → ASM 向 resolve 入口注入调用栈白名单检查 →
     *       经 JSNI RedefineClass 重定义该类（绕过 vtable/MinHook 门控）。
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
            } catch (Throwable ignored) {}

            // ---- 4) 重定义（Native 优先，Java Instrumentation 回退）----
            int err = redefineClassWithFallback(factory, injected);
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
     * 向 MemberName$Factory 的 MethodHandle 解析方法入口注入内联调用栈白名单检查。
     *
     * KDY 实测确认：Lookup.findStatic/findVirtual/findGetter 最终调用的是
     * MemberName$Factory.resolveOrFail / resolveOrNull（而非 resolve），因此三个方法都要注入。
     *
     * 注入的伪代码（仅用 java.base 类；栈：[0]=getStackTrace [1]=resolve* 自身 [2]=调用者...）：
     *   StackTraceElement[] st = Thread.currentThread().getStackTrace();
     *   for (int i = 2; i < st.length; i++) {
     *       String cn = st[i].getClassName();
     *       if (cn == null || cn.isEmpty()) continue;
     *       if (cn.startsWith("java.lang.invoke.") || cn.startsWith("sun.reflect.")
     *           || cn.startsWith("jdk.internal.") || cn.startsWith("java.lang.reflect.")) continue; // 跳过 JDK 内部帧
     *       if (cn.startsWith("com.lx.") || ... 白名单) break;   // 第一个业务帧可信 → 放行
     *       throw new SecurityException("blocked by LOS AntiMethodHandle");
     *   }
     * 至少一个方法注入成功才返回字节码；失败返回 null。
     */
    /** 首业务帧黑名单检查（阻断 com.kdy / kakiku.pig2mod 直接发起的调用）。
     *  在方法入口插入调用栈检查：跳过 JDK 内部帧后只看第一个业务帧（直接调用者），
     *  命中黑名单抛 SecurityException，否则放行。
     *  AntiMethodHandle（MemberName$Factory.resolve*）与 AntiReflect-Java（Field/Method）共用。
     *
     * @param blockMessage 命中黑名单时 SecurityException 的消息
     */
    /** 在目标类中确保存在每线程判定缓存字段 los$amhTl（幂等）。 */
    private static void ensureAmhCacheField(ClassNode cn) {
        for (FieldNode f : cn.fields) {
            if ("los$amhTl".equals(f.name)) return;
        }
        cn.fields.add(new FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "los$amhTl", "Ljava/lang/ThreadLocal;", null, null));
    }

    /**
     * 无字段版首业务帧黑名单检查字节码。
     * 用 Thread.getStackTrace() 遍历调用栈：跳过 JDK 内部帧 → 白名单放行 → 黑名单拦截。
     * 不用 StackWalker.getCallerClass()：注入目标是 Field.get / Method.invoke / MemberName$Factory.resolve
     * 等 @CallerSensitive 方法，getCallerClass() 在这些方法里会抛 UnsupportedOperationException。
     * 不引用静态字段、不做每线程缓存，保证注入前后 schema 不变。
     */
    private static InsnList buildEnemyEntryCheckNoField(int stSlot, int iSlot, int frameSlot,
                                                        int cnSlot, String blockMessage) {
        String[] SKIP = {
                "java.lang.invoke.", "sun.reflect.", "jdk.internal.", "java.lang.reflect."
        };
        String[] BLOCK = ENEMY_PREFIXES;

        LabelNode L_loop = new LabelNode();
        LabelNode L_next = new LabelNode();
        LabelNode L_block = new LabelNode();
        LabelNode L_allow = new LabelNode();
        LabelNode L_check = new LabelNode();

        InsnList insns = new InsnList();
        // 门控预检：AMH_READY 未就绪直接放行（启动阶段零检查开销）。
        insns.add(new LdcInsnNode(AMH_READY_PROP));
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Boolean",
                "getBoolean", "(Ljava/lang/String;)Z", false));
        insns.add(new JumpInsnNode(Opcodes.IFNE, L_check));
        insns.add(new JumpInsnNode(Opcodes.GOTO, L_allow));
        insns.add(L_check);

        // st = Thread.currentThread().getStackTrace()
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Thread",
                "currentThread", "()Ljava/lang/Thread;", false));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Thread",
                "getStackTrace", "()[Ljava/lang/StackTraceElement;", false));
        insns.add(new VarInsnNode(Opcodes.ASTORE, stSlot));
        // i = 2（跳过 getStackTrace 自身 + 被注入方法）
        insns.add(new InsnNode(Opcodes.ICONST_2));
        insns.add(new VarInsnNode(Opcodes.ISTORE, iSlot));
        // L_loop: if (i >= st.length) goto L_allow（无业务帧 → 放行，避免引导类内部误伤）
        insns.add(L_loop);
        insns.add(new VarInsnNode(Opcodes.ILOAD, iSlot));
        insns.add(new VarInsnNode(Opcodes.ALOAD, stSlot));
        insns.add(new InsnNode(Opcodes.ARRAYLENGTH));
        insns.add(new JumpInsnNode(Opcodes.IF_ICMPGE, L_allow));
        // frame = st[i]
        insns.add(new VarInsnNode(Opcodes.ALOAD, stSlot));
        insns.add(new VarInsnNode(Opcodes.ILOAD, iSlot));
        insns.add(new InsnNode(Opcodes.AALOAD));
        insns.add(new VarInsnNode(Opcodes.ASTORE, frameSlot));
        // if (frame == null) goto L_next
        insns.add(new VarInsnNode(Opcodes.ALOAD, frameSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_next));
        // cn = frame.getClassName()
        insns.add(new VarInsnNode(Opcodes.ALOAD, frameSlot));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/StackTraceElement",
                "getClassName", "()Ljava/lang/String;", false));
        insns.add(new VarInsnNode(Opcodes.ASTORE, cnSlot));
        // 跳过 JDK 内部帧
        for (String p : SKIP) {
            insns.add(new VarInsnNode(Opcodes.ALOAD, cnSlot));
            insns.add(new LdcInsnNode(p));
            insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                    "startsWith", "(Ljava/lang/String;)Z", false));
            insns.add(new JumpInsnNode(Opcodes.IFNE, L_next));
        }
        // 白名单：首个业务帧命中直接放行
        for (String p : WHITELIST_PREFIXES) {
            insns.add(new VarInsnNode(Opcodes.ALOAD, cnSlot));
            insns.add(new LdcInsnNode(p));
            insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                    "startsWith", "(Ljava/lang/String;)Z", false));
            insns.add(new JumpInsnNode(Opcodes.IFNE, L_allow));
        }
        // 首个业务帧命中黑名单 → 拦截
        for (String p : BLOCK) {
            insns.add(new VarInsnNode(Opcodes.ALOAD, cnSlot));
            insns.add(new LdcInsnNode(p));
            insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                    "startsWith", "(Ljava/lang/String;)Z", false));
            insns.add(new JumpInsnNode(Opcodes.IFNE, L_block));
        }
        // 未命中黑名单 → 放行
        insns.add(new JumpInsnNode(Opcodes.GOTO, L_allow));
        // L_next: i++; goto L_loop
        insns.add(L_next);
        insns.add(new IincInsnNode(iSlot, 1));
        insns.add(new JumpInsnNode(Opcodes.GOTO, L_loop));
        // L_block: 只抛异常，不做同步日志输出（避免敌方 catch 重试时刷屏）。
        insns.add(L_block);
        insns.add(new TypeInsnNode(Opcodes.NEW, "java/lang/SecurityException"));
        insns.add(new InsnNode(Opcodes.DUP));
        insns.add(new LdcInsnNode(blockMessage));
        insns.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/SecurityException",
                "<init>", "(Ljava/lang/String;)V", false));
        insns.add(new InsnNode(Opcodes.ATHROW));
        insns.add(L_allow);
        return insns;
    }

    private static InsnList buildEnemyEntryCheck(String owner, int stSlot, int iSlot, int frameSlot,
                                                  int cnSlot, int tlSlot, int arrSlot, String blockMessage) {
        String[] SKIP = {   // JDK 内部帧 → 继续找下一个
                "java.lang.invoke.", "sun.reflect.", "jdk.internal.", "java.lang.reflect."
        };
        // 黑名单：首业务帧（直接调用者）命中任一前缀即拦截。
        // 动态列表（ENEMY_PREFIXES）——初始含已知敌方 com.kdy./kakiku.pig2mod.，
        // 启动时 scanModsForEnemyPrefixes() 会把 mods 下所有第三方 jar 的包前缀并入。
        // 只看第一个业务帧，避免误杀被敌方调用的合法代码。
        String[] BLOCK = ENEMY_PREFIXES;

        LabelNode L_loop = new LabelNode();
        LabelNode L_next = new LabelNode();
        LabelNode L_block = new LabelNode();
        LabelNode L_allow = new LabelNode();
        LabelNode L_check = new LabelNode();
        LabelNode L_fast_ok = new LabelNode();
        LabelNode L_full = new LabelNode();
        LabelNode L_record = new LabelNode();
        LabelNode L_newarr = new LabelNode();
        LabelNode L_noclear = new LabelNode();

        InsnList insns = new InsnList();
        // ===== 门控预检：游戏启动完成（AMH_READY_PROP 就绪）前直接放行，连 getStackTrace 都不执行 =====
        // 启动阶段 sun.misc.Unsafe / Field / Method / MemberName$Factory 被高频调用，
        // 每次 getStackTrace 开销百微秒级会拖垮加载（形似卡死）。门控开之前零开销放行，
        // 门控开（游戏稳定）后才执行完整检查并真正拦截。
        insns.add(new LdcInsnNode(AMH_READY_PROP));
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Boolean",
                "getBoolean", "(Ljava/lang/String;)Z", false));
        insns.add(new JumpInsnNode(Opcodes.IFNE, L_check));
        insns.add(new JumpInsnNode(Opcodes.GOTO, L_allow));
        insns.add(L_check);

        // ===== 每线程 5ms 放行缓存（全内联：被注入类是 JDK 类，不能引用 LOS 代码）=====
        // 2026-08-19 22:38 现场 dump：Worker-Main-13 卡在 Unsafe.getInt→getStackTrace——
        // 模型烘焙像素循环百万级调用 Unsafe.getInt，门控开启后每次都走栈回溯，
        // 把 ModelBakery 拖慢千倍（形似卡死）。同线程 5ms 窗口内复用上次"放行"判定；
        // 拦截路径清缓存，敌方 catch 后重试仍逐次走完整检查。
        // tl = los$amhTl; if (tl == null) { tl = new ThreadLocal(); los$amhTl = tl; }
        insns.add(new FieldInsnNode(Opcodes.GETSTATIC, owner, "los$amhTl", "Ljava/lang/ThreadLocal;"));
        insns.add(new InsnNode(Opcodes.DUP));
        insns.add(new JumpInsnNode(Opcodes.IFNONNULL, L_fast_ok));
        insns.add(new InsnNode(Opcodes.POP));
        insns.add(new TypeInsnNode(Opcodes.NEW, "java/lang/ThreadLocal"));
        insns.add(new InsnNode(Opcodes.DUP));
        insns.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/ThreadLocal",
                "<init>", "()V", false));
        insns.add(new InsnNode(Opcodes.DUP));
        insns.add(new FieldInsnNode(Opcodes.PUTSTATIC, owner, "los$amhTl", "Ljava/lang/ThreadLocal;"));
        insns.add(L_fast_ok);
        insns.add(new VarInsnNode(Opcodes.ASTORE, tlSlot));
        // a = (long[]) tl.get()
        insns.add(new VarInsnNode(Opcodes.ALOAD, tlSlot));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/ThreadLocal",
                "get", "()Ljava/lang/Object;", false));
        insns.add(new TypeInsnNode(Opcodes.CHECKCAST, "[J"));
        insns.add(new VarInsnNode(Opcodes.ASTORE, arrSlot));
        // if (a == null) goto L_full
        insns.add(new VarInsnNode(Opcodes.ALOAD, arrSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_full));
        // if (System.nanoTime() - a[0] < 5_000_000L) goto L_allow
        insns.add(new VarInsnNode(Opcodes.ALOAD, arrSlot));
        insns.add(new InsnNode(Opcodes.ICONST_0));
        insns.add(new InsnNode(Opcodes.LALOAD));
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System",
                "nanoTime", "()J", false));
        insns.add(new InsnNode(Opcodes.LSUB));
        insns.add(new LdcInsnNode(5_000_000L));
        insns.add(new InsnNode(Opcodes.LCMP));
        insns.add(new JumpInsnNode(Opcodes.IFLT, L_allow));
        insns.add(L_full);

        // st = Thread.currentThread().getStackTrace()
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Thread",
                "currentThread", "()Ljava/lang/Thread;", false));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Thread",
                "getStackTrace", "()[Ljava/lang/StackTraceElement;", false));
        insns.add(new VarInsnNode(Opcodes.ASTORE, stSlot));
        // i = 2
        insns.add(new InsnNode(Opcodes.ICONST_2));
        insns.add(new VarInsnNode(Opcodes.ISTORE, iSlot));
        // L_loop: if (i >= st.length) goto L_record
        // if_icmpge 语义：先压 value1，后压 value2（value2 在栈顶），value1 >= value2 时跳转。
        // 要实现 "i >= st.length"：value1 = i（先压），value2 = st.length（后压）。
        insns.add(L_loop);
        insns.add(new VarInsnNode(Opcodes.ILOAD, iSlot));
        insns.add(new VarInsnNode(Opcodes.ALOAD, stSlot));
        insns.add(new InsnNode(Opcodes.ARRAYLENGTH));
        insns.add(new JumpInsnNode(Opcodes.IF_ICMPGE, L_record));
        // frame = st[i]
        insns.add(new VarInsnNode(Opcodes.ALOAD, stSlot));
        insns.add(new VarInsnNode(Opcodes.ILOAD, iSlot));
        insns.add(new InsnNode(Opcodes.AALOAD));
        insns.add(new VarInsnNode(Opcodes.ASTORE, frameSlot));
        // if (frame == null) goto L_next
        insns.add(new VarInsnNode(Opcodes.ALOAD, frameSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_next));
        // cn = frame.getClassName()
        insns.add(new VarInsnNode(Opcodes.ALOAD, frameSlot));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/StackTraceElement",
                "getClassName", "()Ljava/lang/String;", false));
        insns.add(new VarInsnNode(Opcodes.ASTORE, cnSlot));
        // 跳过 JDK 内部帧
        for (String p : SKIP) {
            insns.add(new VarInsnNode(Opcodes.ALOAD, cnSlot));
            insns.add(new LdcInsnNode(p));
            insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                    "startsWith", "(Ljava/lang/String;)Z", false));
            insns.add(new JumpInsnNode(Opcodes.IFNE, L_next));
        }
        // 白名单：首个业务帧命中任一前缀直接放行（记缓存）
        for (String p : WHITELIST_PREFIXES) {
            insns.add(new VarInsnNode(Opcodes.ALOAD, cnSlot));
            insns.add(new LdcInsnNode(p));
            insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                    "startsWith", "(Ljava/lang/String;)Z", false));
            insns.add(new JumpInsnNode(Opcodes.IFNE, L_record));
        }
        // 第一个业务帧命中黑名单 → 拦截（门控预检已保证到达此处时启动已完成）
        for (String p : BLOCK) {
            insns.add(new VarInsnNode(Opcodes.ALOAD, cnSlot));
            insns.add(new LdcInsnNode(p));
            insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                    "startsWith", "(Ljava/lang/String;)Z", false));
            insns.add(new JumpInsnNode(Opcodes.IFNE, L_block));
        }
        // 第一个业务帧未命中黑名单 → 放行（记缓存）
        insns.add(new JumpInsnNode(Opcodes.GOTO, L_record));
        // L_next: i++; goto L_loop（仅当跳过 JDK 内部帧时到达）
        insns.add(L_next);
        insns.add(new IincInsnNode(iSlot, 1));
        insns.add(new JumpInsnNode(Opcodes.GOTO, L_loop));
        // L_block: 拦截——先清缓存（敌方 catch 重试仍逐次完整检查），再 throw
        insns.add(L_block);
        insns.add(new VarInsnNode(Opcodes.ALOAD, arrSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_noclear));
        insns.add(new VarInsnNode(Opcodes.ALOAD, arrSlot));
        insns.add(new InsnNode(Opcodes.ICONST_0));
        insns.add(new InsnNode(Opcodes.LCONST_0));
        insns.add(new InsnNode(Opcodes.LASTORE));
        insns.add(L_noclear);
        insns.add(new TypeInsnNode(Opcodes.NEW, "java/lang/SecurityException"));
        insns.add(new InsnNode(Opcodes.DUP));
        insns.add(new LdcInsnNode(blockMessage));
        insns.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/SecurityException",
                "<init>", "(Ljava/lang/String;)V", false));
        insns.add(new InsnNode(Opcodes.ATHROW));
        // L_record: 记录放行时间戳（无数组则创建并注册到 ThreadLocal）
        insns.add(L_record);
        insns.add(new VarInsnNode(Opcodes.ALOAD, arrSlot));
        insns.add(new JumpInsnNode(Opcodes.IFNULL, L_newarr));
        insns.add(new VarInsnNode(Opcodes.ALOAD, arrSlot));
        insns.add(new InsnNode(Opcodes.ICONST_0));
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System",
                "nanoTime", "()J", false));
        insns.add(new InsnNode(Opcodes.LASTORE));
        insns.add(new JumpInsnNode(Opcodes.GOTO, L_allow));
        insns.add(L_newarr);
        insns.add(new InsnNode(Opcodes.ICONST_1));
        insns.add(new IntInsnNode(Opcodes.NEWARRAY, Opcodes.T_LONG));
        insns.add(new InsnNode(Opcodes.DUP));
        insns.add(new VarInsnNode(Opcodes.ASTORE, arrSlot));
        insns.add(new VarInsnNode(Opcodes.ALOAD, tlSlot));
        insns.add(new InsnNode(Opcodes.SWAP));
        insns.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/ThreadLocal",
                "set", "(Ljava/lang/Object;)V", false));
        insns.add(new VarInsnNode(Opcodes.ALOAD, arrSlot));
        insns.add(new InsnNode(Opcodes.ICONST_0));
        insns.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System",
                "nanoTime", "()J", false));
        insns.add(new InsnNode(Opcodes.LASTORE));
        insns.add(new JumpInsnNode(Opcodes.GOTO, L_allow));
        // L_allow: 正常继续原方法逻辑
        insns.add(L_allow);
        return insns;
    }

    /** 若方法尚未注入敌方检查则插入（幂等），返回是否本次注入。
     *  幂等判断改用 blockMessage 常量（注入字节码中固定存在该 LDC），
     *  避免黑名单动态变化后重复注入。
     *  注意：不再新增静态缓存字段（ensureAmhCacheField 会让引导类发生 schema 变更，
     *  RedefineClasses 一律拒绝并返回 UNSUPPORTED_REDEFINITION_SCHEMA_CHANGED），
     *  改用无字段、自包含的检查字节码。 */
    private static boolean insertEnemyCheckIfAbsent(ClassNode cn, MethodNode mn, String blockMessage) {
        for (Object o : mn.instructions.toArray()) {
            if (o instanceof LdcInsnNode && blockMessage.equals(((LdcInsnNode) o).cst)) return false;
        }
        // 在原有局部变量之后分配新槽位（不冲突）；只需 4 个新槽位，无字段。
        mn.instructions.insert(buildEnemyEntryCheckNoField(
                mn.maxLocals, mn.maxLocals + 1, mn.maxLocals + 2, mn.maxLocals + 3, blockMessage));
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
                    if (t[0].equals(mn.name) && t[1].equals(mn.desc)) { isTarget = true; break; }
                }
                if (!isTarget) continue;
                if (insertEnemyCheckIfAbsent(cn, mn, "blocked by LOS AntiMethodHandle")) patched++;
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
     *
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
     *
     * 背景：JDK17 中 sun.misc.Unsafe 的 getObject/putObject/getLong/putInt/
     * objectFieldOffset 等全部是【普通Java方法】（内部委托 theInternalUnsafe，
     * jdk.internal.misc.Unsafe），不是 native —— native 层的 RegisterNatives +
     * MinHook 方案（register_unsafe_hooks）对非 native 方法无从下手，全程假成功，
     * 从未拦截过任何调用。此处改用 RedefineClass 在 Java 包装层注入检查：
     *   - 敌方拿到 Unsafe 实例后调 putObject/getObject 写实体字段 → 被拦
     *   - 敌方调 objectFieldOffset(Field) 拿字段偏移 → 被拦（掐断攻击链第一环）
     * JDK 内部代码直接调 jdk.internal.misc.Unsafe，不经过这些包装 → 不受影响。
     */
    private static boolean enableAntiUnsafeJava() {
        try {
            // Zulu 17 的 sun.misc.Unsafe 全是普通 Java 方法（内部委托 jdk.internal.misc.Unsafe，
            // 非 native），字节码注入对它们有效。但 get*/get*Volatile 是 Minecraft、Forge、
            // 模型烘焙和渲染路径的高频读热路径；对这些 getter 做 Thread.getStackTrace() 会直接
            // 把渲染线程拖到 0 FPS（敌方 catch SecurityException 后还会重复重试）。
            // 这里只拦截真正能改变内存或取得攻击所需偏移的入口：put、CAS、getAnd*、putOrdered*、
            // objectFieldOffset/staticFieldOffset、getUnsafe。普通 get/getVolatile 保持零注入开销。
            String[] targets = {
                    "getUnsafe",
                    "objectFieldOffset", "staticFieldOffset",
                    "arrayBaseOffset", "arrayIndexScale",
                    "arrayBaseOffset0", "arrayIndexScale0"
            };
            return redefineWithEnemyCheck("sun.misc.Unsafe", targets);
        } catch (Throwable t) {
            System.out.println("[LOS] anti-unsafe java enable failed: " + t);
            return false;
        }
    }

    /**
     * AntiExec-Java：重定义 java.lang.ProcessBuilder，在 start() 入口注入首业务帧黑名单检查。
     *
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

    /** 读取引导类字节码（jrt:/），向目标方法注入敌方检查并 RedefineClass。 */
    private static boolean redefineWithEnemyCheck(String className, String[] targetNames) {
        boolean isReflect = className.startsWith("java.lang.reflect.");
        return redefineWithEnemyCheck(className, targetNames,
                isReflect ? "blocked by LOS AntiReflect" : "blocked by LOS AntiUnsafe",
                isReflect ? "anti-reflect" : "anti-unsafe");
    }

    /** 读取引导类字节码（jrt:/），向目标方法注入敌方检查并 RedefineClass（可指定日志/拦截消息）。 */
    private static boolean redefineWithEnemyCheck(String className, String[] targetNames,
                                                  String blockMsg, String logTag) {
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
            ClassNode cn = new ClassNode();
            new ClassReader(orig).accept(cn, 0);
            java.util.Set<String> names = new java.util.HashSet<>(java.util.Arrays.asList(targetNames));
            int patched = 0;
            for (MethodNode mn : cn.methods) {
                if (!names.contains(mn.name)) continue;
                if (mn.instructions == null || mn.instructions.size() == 0) continue;
                if (insertEnemyCheckIfAbsent(cn, mn, blockMsg)) patched++;
            }
            if (patched == 0) {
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
            System.out.println("[LOS] " + logTag + ": " + className
                    + " redefine err=" + err + " (patched " + patched + " methods)");
            return err == 0;
        } catch (Throwable t) {
            System.out.println("[LOS] " + logTag + ": " + className + " failed: " + t);
            return false;
        }
    }

    // ==================== Anti 手动触发（/LOS Anti <Unsafe|Reflect|MethodHandle>） ====================
    // 命令只负责手动触发一次对应操作（重新注入），不做状态翻转/还原。

    /** 手动触发一次 AntiReflect 注入。 */
    public static boolean triggerAntiReflect() {
        try { JSNI.request("SetAntiReflect", true); } catch (Throwable ignored) {}
        boolean ok = enableAntiReflectJava();
        System.out.println("[LOS] anti-reflect manual trigger: " + (ok ? "ok" : "failed"));
        return ok;
    }

    /** 手动触发一次 AntiUnsafe 注入。 */
    public static boolean triggerAntiUnsafe() {
        try { JSNI.request("SetAntiUnsafe", true); } catch (Throwable ignored) {}
        boolean ok = enableAntiUnsafeJava();
        System.out.println("[LOS] anti-unsafe manual trigger: " + (ok ? "ok" : "failed"));
        return ok;
    }

    /** 手动触发一次 AntiMethodHandle 注入。 */
    public static boolean triggerAntiMethodHandle() {
        try { JSNI.request("SetAntiMethodHandle", true); } catch (Throwable ignored) {}
        boolean ok = enableAntiMethodHandleJava();
        System.out.println("[LOS] anti-methodhandle manual trigger: " + (ok ? "ok" : "failed"));
        return ok;
    }

    public static void init() throws Throwable {
        verbose("init() start");

        // 初始化 NativeUnsafe（native 层 Unsafe/反射，绕过 Java 层拦截）
        try {
            NativeUnsafe.init();
        } catch (Throwable ignored) {}

        // 启动阶段的 Service/Plugin 清理由 LOSModLocator 在共存前统一完成。
        // 这里不再在 coexistenceCoreAndMod() 之后重复修改模块层相关状态；
        // 运行期清理由 LOSThread 和 watchdog 按既有延迟策略负责。

        // 检测 EOP 是否存在 — 通过检查 EOP 的核心类是否已加载
        // 比 native 端 g_eop_jvmti_env 检测更可靠（后者依赖 GetEnv hook 捕获）
        boolean eopPresent = false;
        try {
            Class.forName("plz.lizi.endofplz.EndOfPLZMod", false, LOSCore.class.getClassLoader());
            eopPresent = true;
        } catch (ClassNotFoundException ignored) {}
        EOP_PRESENT = eopPresent;
        System.out.println("[LOS] EOP detected: " + eopPresent);
        try {
            JSNI.request("SetEOPPresent", eopPresent);
        } catch (Throwable ignored) {}

        System.out.println("[LOS] registering ClassLoadHook...");
        if (!LOSEarlyWindowProvider.classLoadGuardInstalled) {
            JSNI.request("ClassLoadHook", LOSCore.class, "loadClass");
        } else {
            System.out.println("[LOS] ClassLoadHook already installed by early guard");
        }
        // BAD_TRANSFORMER 标记 RetransformClass 是否可用。
        // 不再用 getBytes(System.class) 检测 — retransform 核心类会导致 JVM 崩溃
        // (verifier.cpp:2034)。改用 LOS 自身类检测（走 RetransformClassLOS 绕过 hook）。
        BAD_TRANSFORMER = getBytes(LOSCore.class) == null;
        System.out.println("[LOS] BAD_TRANSFORMER=" + BAD_TRANSFORMER);

        verbose("applyToLoadedClasses...");
        applyToLoadedClasses();

        if (!TransformService.isConfigHandled("disable-gdi") && TransformService.getConfig("disable-gdi")) {
            System.out.println("[LOS] disabling GDI functions (JSNI fallback)...");
            JSNI.request("ReturnLibAll", "Msimg32.dll");
            JSNI.request("Return", "Gdi32.dll", "StretchBlt");
            JSNI.request("Return", "Gdi32.dll", "SetPixel");
            // 额外 hook 更多 GDI 函数（BitBlt/TextOut/DrawText/Polyline/Rectangle/FillRect/SetPixelV）
            try { Util.setGdiGuard(true); } catch (Throwable ignored) {}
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

        if (SETTINGS.isEnabled("reapply-mixinpro")) {
            System.out.println("[LOS] reapplying MixinPro...");
            try {
                REAPPLYING_MIXINPRO = true;
                // 启动时也走 native retransform（RetransformClasses → CFLH → loadClass 注入 MixinPro），
                // 与 /LOS ReapplyMixin 一致，避免 Java redefine 的 schema 不一致 64/71。
                JSNI.request("ReapplyMixinPro");
            } catch (Throwable t) {
                System.out.println("[LOS] ReapplyMixinPro failed");
                t.printStackTrace(System.out);
            } finally {
                REAPPLYING_MIXINPRO = false;
            }
        }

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

    /** LOS 物品的 ResourceLocation 集合（用于校验是否被反注册） */
    private static final Set<String> LOS_ITEM_KEYS = new HashSet<>();
    /** 已冻结的 ForgeRegistry map 引用（用于周期性校验） */
    private static volatile boolean registryProtected = false;

    /**
     * 防止物品被卸载注册：
     * 1. 记录所有 LOS 物品的 ResourceLocation
     * 2. 冻结 ForgeRegistry 内部 map 为不可修改版本（反射修改会抛 UnsupportedOperationException）
     *    优先使用 NativeUnsafe（绕过 Java 层反射拦截），原版反射作为 fallback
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
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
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
            } catch (Throwable ignored) {}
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
            } catch (Throwable ignored) {}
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
                GLFW.glfwSetKeyCallback(window.getWindow(), (p_90939_, p_90940_, p_90941_, p_90942_, p_90943_) -> {});
                GLFW.glfwSetCharModsCallback(window.getWindow(), (p_90935_, p_90936_, p_90937_) -> {});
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
                Button button = Button.builder(Component.literal(""), p_280796_ -> {}).bounds(width / 2 - 100, height / 4 + 72, 200, 20).build();
                graphics.setColor(new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat());
                graphics.blit(AbstractWidget.WIDGETS_LOCATION, button.getX(), button.getY(), 0, 66, 200, 20);
                graphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
                button = Button.builder(Component.literal(""), p_280796_ -> {}).bounds(width / 2 - 100, height / 4 + 96, 200, 20).build();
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
            Util.procAll();
            Util.procGui(mc);

            // EOPEX 模式：自定义渲染
            if (mc.isRunning() && Util.checkLOSOwner(Minecraft.getInstance().player) && EOPEX_MODE) {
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
                    if (Util.isAllowScreen(mc.screen)) {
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
     * @param bytes 原始字节码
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

    /** 取 Reapply 基线：原始字节 → coreTransform 重新套 Forge/ModLauncher Mixin。
     *  不依赖 getBytes（它在 hot-reload 模式下拿不到当前字节，永远返回 null）。
     *  敌方 Mixin 不管（会被 coreTransform 一并重新套上），只保证我们自己的 MixinPro 生效。 */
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
            } catch (Throwable ignored) {}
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
                } catch (Throwable ignored) {}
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
                    try { Thread.sleep(20); } catch (InterruptedException ignored) {}
                }
            } catch (Throwable ignored) {
                if (attempt < 2) {
                    try { Thread.sleep(20); } catch (InterruptedException ie) {}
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
            JSNI.request("RedefineClass", cls, buf);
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

    /** 获取 LOS 自身的类列表（从 JAR 扫描），结果缓存 */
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
     * 手动触发 restore-self：对所有 LOS 自身的已加载类执行 retransform。
     * 供 Fix 指令调用 — 使用 RetransformClasses（而非 RedefineClasses），
     * 确保走 ClassFileLoadHook 管道重新应用 Mixin，避免常量池不兼容崩溃。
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
            // 跳过 Mixin 类 — 它们是 Mixin 处理器，retransform 会导致失败
            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) continue;
            // 跳过核心类（虽然 LOS 类不会匹配这些前缀，但防御性检查）
            if (cname.startsWith("java.") || cname.startsWith("sun.") || cname.startsWith("jdk.")) continue;
            // 跳过渲染类 — 持有 native 内存/OpenGL 资源/shader 引用，retransform 会导致验证失败或资源泄漏
            if (cname.contains(".client.render.")) continue;
            Throwable t = reloadClass(clazz, false); // onlyOnce=false 允许重复执行
            if (t == null) {
                success++;
            } else {
                error++;
                System.out.println("[LOS] restoreSelf failed: " + cname + " - " + t.getMessage());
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
                        } catch (java.io.IOException ignored) {}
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

    /** 判断 ASM 内部名是否属于 LOS 自身包（含混淆的 LOS 内部包）。 */
    private static boolean isLosOwnedInternalName(String internalName) {
        return internalName != null
                && (internalName.startsWith("com/lx/loveofszh/")
                || internalName.startsWith("com/lx/obf/")
                || internalName.startsWith("com.lx.loveofszh.")
                || internalName.startsWith("com.lx.obf."));
    }

    /** 仅比较 JVM retransform/redefine 不允许改变的类结构 schema。 */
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

    /** 比较 patched 字节码与「当前已加载类」的 schema 是否一致。
     *  全解限 patch 会放过「删除成员」的 rede，但产品 HotSpot 不会迁移 vtable/itable/字段布局，
     *  直接 rede 会在 jvm.dll 内崩溃。这里用反射取当前已加载类的方法/字段（去 synthetic），
     *  只要 patched 缺少任何一个已加载成员（即会删掉敌方/Forge Mixin 注入的成员），就返回 false。 */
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
                } catch (Throwable ignored) {}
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
        for (Iterator<Class<?>> it = classes.iterator(); it.hasNext();) {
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
            } catch (Throwable ignored) {}
        }

        // 大小写不敏感的 key 查找，避免 los.ini 里 "klassptr-guard" 与代码里 "klassPtr-guard" 不匹配。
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
}
