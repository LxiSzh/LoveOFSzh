package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.ClassBytes;
import com.lx.loveofszh.service.LosBlacklist;
import com.lx.loveofszh.service.LOSConfig;
import com.lx.loveofszh.jni.LOSNative;
import com.lx.loveofszh.client.LOSClient;
import com.lx.loveofszh.bytecode.ClassStruct;
import com.lx.loveofszh.bytecode.EnemyCheckInjector;
import com.lx.loveofszh.bytecode.FastStack;
import com.lx.loveofszh.bytecode.MixinNext;
import com.lx.loveofszh.client.render.LOSDeathGui;
import com.lx.loveofszh.client.render.LOSGuiGraphics;
import com.lx.loveofszh.client.render.LOSMainTarget;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.TransformService;
import com.lx.loveofszh.util.EntityUtil;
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
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.EnemyPurge;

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
    /**
     * 临时总开关：true 时禁用除 anti-unsafe 以外的全部 KlassPtr 守护（轮询恢复 + DR0 硬件断点 + 3态 replaceClass）。
     */
    static volatile boolean EOP_PRESENT = false;
    private static volatile boolean STARTUP_REWRITES_SCHEDULED = false;
    private static volatile boolean STARTUP_REWRITES_STARTED = false;

    /**
     * 缓存的 LOS 自身类列表（IMODCLASSES），供 restoreSelf() 复用
     */

    private static final Map<String, byte[]> SOURCE = new HashMap<>();



    /**
     * AntiMH 门控属性名：游戏启动完成（onGameLoadFinished）前命中黑名单只记录不拦截，
     * 完成后才真正拦截，避免启动阶段误杀/崩溃。
     * 用系统属性做跨引导类的进程级标志——注入到 MemberName$Factory 的字节码
     * 通过 Boolean.getBoolean 读它（只引引导类），mixin 设置侧也读同一常量，
     * 两端以 LDC 内联同一字符串值，无需在引导类里引用 LOS 类。
     */
    public static final String AMH_READY_PROP = "LOS_AMH_READY";



    // ==================== Forge 核心变换器引用 ====================

    static final net.minecraftforge.fml.loading.moddiscovery.ModFile[] EOP_APPLY_CORES = new net.minecraftforge.fml.loading.moddiscovery.ModFile[0]; // 占位，实际由 loadClass 利用
    static final net.minecraftforge.fml.loading.moddiscovery.ModFile SpongePoweredMixin = null; // 占位

    // ==================== 初始化与配置 ====================


    public static void init() throws Throwable {
        verbose("init() start");

        // 初始化 NativeUnsafe（native 层 Unsafe/反射，绕过 Java 层拦截）
        try {
            NativeUnsafe.init();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSCore.init", ignored);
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
            LOSTrace.swallowed("LOSCore.init", ignored);
        }
        EOP_PRESENT = eopPresent;
        System.out.println("[LOS] EOP detected: " + eopPresent);
        try {
            JSNI.request("SetEOPPresent", eopPresent);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSCore.init", ignored);
        }

        System.out.println("[LOS] registering ClassLoadHook...");
        if (!EnemyPurge.classLoadGuardInstalled) {
            JSNI.request("ClassLoadHook", LOSCore.class, "loadClass");
        } else {
            System.out.println("[LOS] ClassLoadHook already installed by early guard");
        }

        // ASM 守卫：黑名单取自敌对 jar 扫描结果（isHostileJar/HOSTILE_JAR_PATHS），
        // 不硬编码包名；被拉黑 mod 的类加载回调普遍 catch(Throwable) 返回原字节码，
        // 守卫抛出的异常会被其自身吞掉，不会穿透到 JVMTI 事件层。
        // 安装器在 bytecode/EnemyCheckInjector（刻意不碰 LOSCore，好让它能在
        // launch-plugin 阶段就装）。这里只是幂等重试——首选安装点已挪到
        // TransformService.initialize()。
        if (LOSConfig.isEnabled("asm-guard")) {
            try {
                EnemyCheckInjector.installAsmGuard();
            } catch (Throwable t) {
                System.out.println("[LOS] ASM guard install failed: " + t);
            }
        }

        // BAD_TRANSFORMER 标记 RetransformClass 是否可用。
        // 不再用 getBytes(System.class) 检测 — retransform 核心类会导致 JVM 崩溃
        // (verifier.cpp:2034)。改用 LOS 自身类检测（走 RetransformClassLOS 绕过 hook）。
        BAD_TRANSFORMER = ClassBytes.getBytes(LOSCore.class) == null;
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
                LOSTrace.swallowed("LOSCore.init", ignored);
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
            EnemyPurge.attackJvmti();
            System.out.println("[LOS] attack-jvmti: " + (LOSEarlyWindowProvider.attackJvmtiEnabled ? "enabled" : "disabled"));
        } catch (Throwable t) {
            System.out.println("[LOS] attack-jvmti init failed");
            t.printStackTrace(System.out);
        }

        // 反反射 + 反 Unsafe + 反 MethodHandle + 反 Exec（受 anti-reflect / anti-unsafe / anti-methodhandle / anti-exec 开关控制）
        // 先扫描 mods 目录动态扩充黑名单（敌方换 jar/包名也能被拦），再注入几个 Anti
        LOSBootstrap.scanModsForEnemyPrefixes();
        try {
            // anti-inject 是总闸：关掉则下面三项全关。
            // anti-reflect / anti-unsafe / anti-methodhandle 默认不在 los.ini 里出现，
            // 需要单独关某项做排障时手写一行即可（默认值 true，见 LOSConfig.LEGACY_DEFAULTS）。
            // anti-exec 不受总闸约束——native 直接按字面读 los.ini 的 anti-exec 行，
            // 让它跟总闸走会造成 Java 关了、native 还开着的不一致。
            boolean antiInject = LOSConfig.isEnabled("anti-inject");
            boolean antiReflect = antiInject && LOSConfig.isEnabled("anti-reflect");
            boolean antiUnsafe = antiInject && LOSConfig.isEnabled("anti-unsafe");
            boolean antiMethodHandle = antiInject && LOSConfig.isEnabled("anti-methodhandle");
            boolean antiExec = LOSConfig.isEnabled("anti-exec");
            JSNI.request("SetAntiReflect", antiReflect);
            JSNI.request("SetAntiUnsafe", antiUnsafe);
            // native 端 hook CreateProcessW/CreateProcessA 拦截敌方带参重启
            JSNI.request("SetAntiExec", antiExec);
            // AntiMethodHandle：本 JVM 不支持 JVMTI breakpoint/method_entry 事件能力
            // （AddCapabilities ret=98），native 事件方案不可行，改走 Java 字节码注入。
            if (antiMethodHandle) {
                try {
                    boolean ok = AntiInjector.enableAntiMethodHandleJava();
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
                    boolean ok = AntiInjector.enableAntiReflectJava();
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
                    boolean ok = AntiInjector.enableAntiUnsafeJava();
                    System.out.println("[LOS] anti-unsafe-java: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-unsafe-java enable failed: " + t);
                }
            }
            // AntiExec-Java：重定义 ProcessBuilder.start 注入黑名单检查，拦敌方 ProcessBuilder 重启
            if (antiExec) {
                try {
                    boolean ok = AntiInjector.enableAntiExecJava();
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
            RegistryGuard.protectItemRegistry();
        } catch (Throwable t) {
            System.out.println("[LOS] protectItemRegistry failed");
            t.printStackTrace(System.out);
        }

        System.out.println("[LOS] initialized");
    }


    // ==================== 配置（唯一读取点是 LOSConfig）====================


    // ==================== ClassLoadHook 回调 ====================

    /**
     * 由 JSNI ClassLoadHook 调用，在 JVM 加载每个类时执行。
     * 对应 EOPCore.loadClass()
     */
    public static byte[] loadClass(ClassLoader loader, String vmName, Class<?> classBeingRedefined,
                                   ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        String className = vmName.replace("/", ".").replace("+", "/");

        Set<String> hostile = LosBlacklist.HOSTILE_SERVICE_CLASSES;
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
                    LOSTrace.swallowed("LOSCore.loadSettings", ignored);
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
            if (LOSConfig.isEnabled("restore-all")
                    && !REAPPLYING_MIXINPRO
                    && !isHiddenClass
                    && Objects.equals(loader, TransformService.getModLoader())) {
                byte[] source = getClassBytes(className, loader);
                if (source != null && source.length > 0) {
                    byte[] core = coreTransform(source, EOP_APPLY_CORES);
                    // restore-all=true 用 modloaderTransform / restore-all=mixin 用 MixinNext
                    byte[] now = LOSConfig.get("restore-all").equals("true")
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









    // ==================== restoreDiffMethod ====================

    /**
     * 对比 core（仅 Forge 核心变换）和 now（完整管道变换）的差异，提取被其他 mod 修改的方法。
     * 返回的 Map 中是未受其他 mod 污染的"纯净"方法字节码。
     * — — 用于篡改跟踪：检测篡改并提取原始方法（原注释称"LOS 的 ClassFixer 用途"，
     * 该类已删，活实现在 TransformService.initClassFixer）。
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
            LOSTrace.swallowed("LOSCore.methodsEqual", t);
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



    // ==================== 私有辅助方法 ====================

    /**
     * 判断已加载 Class 是否属于 LOS。不能只依赖类名：LxEntity/NinetyOneWither
     * 会通过 TransformService.setClassName 伪装成 Minecraft 类（例如 Cat）。
     */
    static boolean isLosOwnedClass(Class<?> cls) {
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
                StartupRewrites.applyToLoadedClasses();
                if (LOSConfig.isEnabled("reapply-mixinpro")) {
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


    // ==================== 内部类 ====================

    public static void verbose(String message) {
        if (LOSConfig.isEnabled("verbose-log")) {
            System.out.println("[LOS] " + message);
        }
    }

    // ============================================================
    // 让 native 重走一遍 MixinPro 注入
    // ============================================================

}
