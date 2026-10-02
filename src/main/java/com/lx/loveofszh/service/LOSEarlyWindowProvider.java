package com.lx.loveofszh.service;

import com.lx.loveofszh.service.LOSTrace;

import com.lx.loveofszh.bytecode.FastStack;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.NamedPath;
import net.minecraftforge.fml.loading.ImmediateWindowProvider;
import org.lwjgl.glfw.GLFW;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.service.ServiceNotAvailableError;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import joptsimple.OptionParser;
import net.minecraftforge.fml.earlydisplay.ColourScheme;
import net.minecraftforge.fml.earlydisplay.DisplayWindow;
import net.minecraftforge.fml.earlydisplay.PerformanceInfo;
import net.minecraftforge.fml.loading.FMLConfig;
import net.minecraftforge.fml.loading.progress.StartupNotificationManager;
import org.lwjgl.glfw.GLFW;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import com.lx.loveofszh.bytecode.EnemyBytecode;

public class LOSEarlyWindowProvider implements ImmediateWindowProvider {

    // ==================== 云端更新检查（<clinit> 第一件事） ====================
    //
    // Java 静态初始化按【文本顺序】执行：本块放在类体最顶端，因此比下方一切字段
    // 初始化器（含 los.ini 读取的 bootAndGet）、以及主 static 块（klass guard DLL /
    // ensureLosInit / FMLConfig 检查）都更早运行 —— 更新检查由此获得 IWP 内最高优先级。
    //
    // checkOnStartup 不依赖本类任何字段，且会幂等自举 LOSConfig 读 update-check 开关；
    // 其内部已吞一切异常，这层 try 仍是最后的保险：<clinit> 绝不能因更新检查进入
    // errored 状态（类会永久不可用）。
    static {
        try {
            LOSUpdateChecker.checkOnStartup();
            if (LOSUpdateChecker.updateAvailable) {
                String tag = LOSUpdateChecker.forcedUpdate ? "（强制更新）" : "";
                StartupNotificationManager.modLoaderConsumer().ifPresent(
                        c -> c.accept("LoveOFSzh 有新版本 " + LOSUpdateChecker.remoteVersion + tag));
            }
        } catch (Throwable t) {
            System.out.println("[LOS] update: crashed: " + t);
        }
    }

    static final AtomicBoolean WATCHDOG_STARTED = new AtomicBoolean(false);

    public static volatile boolean kgDllEarlyLoaded = false;

    private static volatile boolean startupCleanupBarrierComplete;

    // 这两个字段的初始化器就是 los.ini 的读取时机：本类是 ImmediateWindowProvider，
    // 比任何 mod 的 transformation service 都早；LOSConfig.bootAndGet 会在这里完成
    // 唯一一次文件解析，此后全仓（LOSCore / LOSThread / Mixins / MixinNext / TransformService）
    // 都读那份快照，不再各自打开文件。
    public static volatile boolean cleanServiceEnabled = LOSConfig.bootAndGet("clean-service");
    // attack-jvmti 开关：控制攻击 JVMTI（拦截 RedefineClasses + 瘫痪 InstrumentationImpl）
    // 完全独立于 clean-service，默认 true
    public static volatile boolean attackJvmtiEnabled = LOSConfig.bootAndGet("attack-jvmti");

    static volatile boolean processExitGuardInstalled;

    /**
     * 服务层冻结标志：置位后禁止任何 class 再进入服务层（发现/注册/添加），一次性生效
     */

    private static volatile boolean losInitDone = false;

    private final long windowHandle = 0L;

    /**
     * 真正干活的渲染窗口。加载画面的窗口创建、渲染、tick 全由它承担；
     * 本类只是它的外壳，负责在 {@code start()} 之前把配置值塞进去。
     *
     * <p>必须早于任何 setSuperField 调用建出来——DisplayWindow 那几个字段
     * （winWidth / winHeight / fbScale / colourScheme / maximized / performanceInfo）
     * 全是 private 且没有 setter，只能反射写。
     */
    private static volatile DisplayWindow displayWindow;

    static {
        earlyLoadKlassGuardDll();
        ensureLosInit();
        try {
            String picked = FMLConfig.getConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_PROVIDER);
            if (!"loveofszh_earlywindow".equals(picked)) {
                System.out.println("[LOS] earlywindow: 未被选中！fml.toml 的 earlyWindowProvider="
                        + picked + "，需要改成 \"loveofszh_earlywindow\"，否则跑的是 Forge 原版加载画面");
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSEarlyWindowProvider.isBlacklisted", ignored);
        }
    }

    @Override
    public String name() {
        return "loveofszh_earlywindow";
    }

    @Override
    public Runnable initialize(String[] arguments) {
        // DLL 已由静态块里的 earlyLoadKlassGuardDll() 装好，这里补一次 init 才能点亮
        // NativeUnsafe.available。LOSCore.init() 里那次比本方法晚，
        // 不补的话下面 setSuperField 的 native 分支永远是死路、只能退反射。
        // init() 幂等（initialized 标志），晚些再调不会有副作用。
        NativeUnsafe.init();

        final OptionParser parser = new OptionParser();
        var mcversionopt = parser.accepts("fml.mcVersion").withRequiredArg().ofType(String.class);
        var forgeversionopt = parser.accepts("fml.forgeVersion").withRequiredArg().ofType(String.class);
        var widthopt = parser.accepts("width")
                .withRequiredArg().ofType(Integer.class)
                .defaultsTo(FMLConfig.getIntConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_WIDTH));
        var heightopt = parser.accepts("height")
                .withRequiredArg().ofType(Integer.class)
                .defaultsTo(FMLConfig.getIntConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_HEIGHT));
        var maximizedopt = parser.accepts("earlywindow.maximized");
        parser.allowsUnrecognizedOptions();
        var parsed = parser.parse(arguments);
        setSuperField("winWidth", parsed.valueOf(widthopt));
        setSuperField("winHeight", parsed.valueOf(heightopt));
        FMLConfig.updateConfig(FMLConfig.ConfigValue.EARLY_WINDOW_WIDTH, parsed.valueOf(widthopt));
        FMLConfig.updateConfig(FMLConfig.ConfigValue.EARLY_WINDOW_HEIGHT, parsed.valueOf(heightopt));
        setSuperField("fbScale", FMLConfig.getIntConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_FBSCALE));

        // 强制暗色启动屏（原生走 FML_EARLY_WINDOW_DARK 环境变量 / options.txt 判断）
        setSuperField("colourScheme", ColourScheme.BLACK);

        setSuperField("maximized", parsed.has(maximizedopt) || FMLConfig.getBoolConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_MAXIMIZED));

        // 自检：把 colourScheme 读回来。native 静默 no-op、模块 setAccessible 被拒，
        // 这两种失败都不会抛异常，只能读回来才知道。画面是不是黑的看这一行日志就够了。
        System.out.println("[LOS] earlywindow: colourScheme=" + getSuperField("colourScheme")
                + " (期望 BLACK), native=" + NativeUnsafe.isAvailable());

        var forgeVersion = parsed.valueOf(forgeversionopt);
        StartupNotificationManager.modLoaderConsumer().ifPresent(c -> c.accept("LoveOFSzh loading " + forgeVersion));
        setSuperField("performanceInfo", newPerformanceInfo());
        final Runnable tick = start(parsed.valueOf(mcversionopt), forgeVersion);
        return () -> {
            if (windowHandle != 0L) {
                GLFW.glfwPollEvents();
            }
            // 必须跑 DisplayWindow 的 tick：原样返回只 poll 事件的 Runnable 会让
            // 加载画面停在首帧不再重绘（windowHandle 恒为 0，那个分支也不会进）
            if (tick != null) {
                tick.run();
            }
        };
    }

    /**
     * 往 {@link DisplayWindow} 的私有字段写值。
     * 这些字段（winWidth / winHeight / fbScale / colourScheme / maximized / performanceInfo）
     * 全是 private 且没有 setter，而我们要在 {@code start()} 之前改掉默认配色与尺寸。
     * 走 {@code NativeUnsafe} 自实现优先、Java 反射兜底（项目统一顺序）。
     */
    private static void setSuperField(String name, Object value) {
        try {
            if (displayWindow == null) {
                displayWindow = new DisplayWindow();
            }
            // native 自实现优先（绕过 Java 层反射拦截），按值类型分派，
            // 与 EntityUtil.setFieldUnsafe 同一套顺序；native 不可用再退反射。
            if (NativeUnsafe.isAvailable()) {
                try {
                    if (value instanceof Boolean) {
                        NativeUnsafe.putBooleanField(displayWindow, name, (Boolean) value);
                    } else if (value instanceof Integer) {
                        NativeUnsafe.putIntField(displayWindow, name, (Integer) value);
                    } else if (value instanceof Long) {
                        NativeUnsafe.putLongField(displayWindow, name, (Long) value);
                    } else if (value instanceof Float) {
                        NativeUnsafe.putFloatField(displayWindow, name, (Float) value);
                    } else if (value instanceof Double) {
                        NativeUnsafe.putDoubleField(displayWindow, name, (Double) value);
                    } else {
                        NativeUnsafe.putObjectField(displayWindow, name, value);
                    }
                    // 写后必须读回验证：native 可能静默 no-op（字段找不到时不见得抛异常），
                    // 不验证就会以为写成功了、然后 return 掉，反射兜底永远不跑。
                    // 读不回（模块 setAccessible 被拒）说明反射这条路本来就废，只能信 native。
                    if (matches(displayWindow, name, value)) {
                        return;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.setSuperField", ignored);
                    // 落到下面的反射兜底
                }
            }
            Field f = DisplayWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            f.set(displayWindow, value);
        } catch (Throwable t) {
            System.out.println("[LOS] earlywindow: set " + name + " failed: " + t);
        }
    }

    /**
     * 读回 {@link DisplayWindow} 的私有字段，供 {@link #setSuperField} 自检。
     * native 优先、反射兜底，与写入同一套顺序。
     */
    private static Object getSuperField(String name) {
        try {
            if (displayWindow == null) return null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    return NativeUnsafe.getObjectField(displayWindow, name);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.getSuperField", ignored);
                }
            }
            Field f = DisplayWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(displayWindow);
        } catch (Throwable t) {
            return "(read failed: " + t + ")";
        }
    }

    /**
     * 写后校验：用反射读（不走 native——若 native 写是静默 no-op，native 读大概率同样不可信）。
     * 反射这条路被模块封锁读不到时返回 true，即"无法验证，只能信 native"。
     */
    private static boolean matches(Object target, String name, Object value) {
        try {
            Field f = DisplayWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            Object cur = f.get(target);
            return cur == value || (cur != null && cur.equals(value));
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 构造 {@link PerformanceInfo}。它的构造器是包级私有，外部包只能反射。
     * 这个对象不能为 null——DisplayWindow 起渲染线程时会
     * {@code scheduleAtFixedRate(performanceInfo::update)}，null 直接 NPE。
     */
    private static PerformanceInfo newPerformanceInfo() {
        // native 自实现优先：allocateInstance 直接分配对象，不过 Java 层构造器/反射。
        // 代价是构造器不执行——showCPUUsage 恒为 false、osBean 恒为 null，
        // 于是 update() 走"不显示 CPU"那支，功能正常（只是加载画面不显示 CPU 占用）。
        if (NativeUnsafe.isAvailable()) {
            try {
                Object o = NativeUnsafe.allocateInstance(PerformanceInfo.class);
                if (o instanceof PerformanceInfo) {
                    return (PerformanceInfo) o;
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.newPerformanceInfo", ignored);
                // 落到下面的反射兜底
            }
        }
        // 兜底：反射调包级私有构造器（会正常初始化 showCPUUsage / osBean）
        try {
            Constructor<PerformanceInfo> ctor = PerformanceInfo.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Throwable t) {
            System.out.println("[LOS] earlywindow: PerformanceInfo create failed: " + t);
            return null;
        }
    }

    /**
     * 建窗口并起渲染线程，返回每帧 tick。语义同 Forge 原版 {@code DisplayWindow#start}，
     * 这里多一层空值兜底——失败时返回 null，调用方已判空，不会把启动流程带崩。
     */
    public static final ConcurrentHashMap<String, byte[]> originalBytecodes = new ConcurrentHashMap<>();

    private static Runnable start(String mcVersion, String forgeVersion) {
        try {
            if (displayWindow == null) {
                displayWindow = new DisplayWindow();
            }
            return displayWindow.start(mcVersion, forgeVersion);
        } catch (Throwable t) {
            System.out.println("[LOS] earlywindow: start failed: " + t);
            return null;
        }
    }

    private static synchronized void ensureLosInit() {
        if (losInitDone) {
            return;
        }

        try {
            earlyLoadKlassGuardDll();

            TransformService.earlyInitFromEarlyWindow();

            EnemyBytecode.preloadCriticalClasses();

            acquireInstrumentation();

            // 统一黑名单扫描无条件进行；clean-service 仅控制破坏性动作
            // （系统属性中和 / transformer 剪枝）。实际 Service/Plugin 清理仍由
            // LOSModLocator 在共存前统一执行。
            LosBlacklist.scanBlacklist();

            // ASM 守卫【不在这里装】。结构性装不上：注入用的 RedefineClass 会触发
            // ClassFileLoadHook → LOSCore.loadClass → 解析 ForgeRegistries.ITEMS →
            // 级联加载 MC 注册表类，而此刻 TransformingClassLoader 还没建出来，
            // MC 类（如 com.mojang.blaze3d.pipeline.RenderTarget）在 LOS 的加载器上
            // 不可解析 → 必然 NoClassDefFoundError。
            // 改挂 TransformService.initialize()（比 LOSCore.init 早，且类加载器已存在），
            // LOSCore.init 再幂等重试一次。

            if (cleanServiceEnabled) {
                EnemyPurge.neutralizeForeignSystemProperties();
                EnemyPurge.pruneHostileTransformers();
            }

            // attack-jvmti 早期生效：在敌方 agent 初始化前就激活 GetEnv 拒绝，
            // 敌方连 JVMTI env 都拿不到（含 EOP）。失败不阻塞启动，后续 LOSThread 周期重试。
            if (attackJvmtiEnabled) {
                try {
                    Object r = JSNI.request("SetAttackJvmti", Boolean.TRUE);
                    if (r instanceof Boolean && (Boolean) r) {
                        EnemyPurge.nativeAttackJvmtiActive = true;
                        log("attack-jvmti: activated early (GetEnv denial active)");
                    }
                } catch (Throwable t) {
                    log("attack-jvmti: early activation deferred: " + t);
                }
            }

            startWatchdog();

            ServiceGuard.ensureServiceDiscovery();
            losInitDone = true;

        } catch (Throwable t) {
            System.out.println("[LOS] guard init failed");
        }
    }

    /**
     * 在共存模块元数据修改前完成一次启动清理，避免清理线程与 coexistenceCoreAndMod 交错。
     * 该入口只在 LOSModLocator 的同步初始化路径调用；失败不锁死，后续调用可重试。
     */
    static synchronized boolean finishStartupCleanupBeforeCoexistence() {
        if (startupCleanupBarrierComplete) return true;
        if (!cleanServiceEnabled) {
            startupCleanupBarrierComplete = true;
            return true;
        }
        boolean complete = true;
        System.out.println("[LOS] startup cleanup barrier: begin");
        try {
            LosBlacklist.scanBlacklist();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: blacklist scan failed", t);
        }
        try {
            EnemyPurge.pruneHostileTransformers();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: prune transformers failed", t);
        }
        try {
            TransformService.cleanupRegisteredTransformers();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: instrumentation purge failed", t);
        }
        try {
            EnemyPurge.installServiceClassLoadGuard();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: class-load guard failed", t);
        }
        try {
            EnemyPurge.pruneAuthoritativeServiceLookup();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: service lookup prune failed", t);
        }
        try {
            EnemyPurge.pruneAuthoritativeLaunchPlugins();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: launch plugin prune failed", t);
        }
        try {
            EnemyPurge.nukeEnemyServices();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: enemy service cleanup failed", t);
        }
        try {
            EnemyPurge.nukeInstrumentationTransformers();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: instrumentation cleanup failed", t);
        }
        try {
            installProcessExitGuard();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: process guard failed", t);
        }
        try {
            ServiceGuard.ensureServiceDiscovery();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: service discovery restore failed", t);
        }
        if (complete) {
            startupCleanupBarrierComplete = true;
            System.out.println("[LOS] startup cleanup barrier: complete");
        } else {
            System.out.println("[LOS] startup cleanup barrier: incomplete (will retry)");
        }
        return complete;
    }

    private static synchronized void earlyLoadKlassGuardDll() {
        if (kgDllEarlyLoaded) return;
        synchronized (System.getProperties()) {
            String sharedPath = System.getProperty("los.native.loaded.path");
            if (sharedPath != null && !sharedPath.isEmpty()) return;
            // 另一路已经完成加载时不再创建第二份临时 DLL。
            if (TransformService.isDllLoaded()) {
                kgDllEarlyLoaded = true;
                return;
            }

            try {
                String dllName = "los_klass_guard_x64.dll";
                ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
                if (cl == null) {
                    return;
                }

                java.nio.file.Path tempDll = java.nio.file.Files.createTempFile("los_klass_guard", ".dll");

                try (InputStream is = cl.getResourceAsStream(dllName)) {
                    if (is != null) {
                        java.nio.file.Files.copy(is, tempDll,
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        java.nio.file.Path devPath = Paths.get("src", "main", "native", dllName);
                        if (java.nio.file.Files.exists(devPath)) {
                            java.nio.file.Files.copy(devPath, tempDll,
                                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        } else {
                            return;
                        }
                    }
                }

                if (TransformService.isDllLoaded()) {
                    kgDllEarlyLoaded = true;
                    return;
                }

                System.load(tempDll.toAbsolutePath().toString());
                System.setProperty("los.native.loaded.path", tempDll.toAbsolutePath().toString());
                tempDll.toFile().deleteOnExit();
                kgDllEarlyLoaded = true;
                TransformService.markDllLoaded();
            } catch (UnsatisfiedLinkError ule) {
                String msg = ule.getMessage();
                if (msg != null && msg.contains("already loaded")) {
                    kgDllEarlyLoaded = true;
                    TransformService.markDllLoaded();
                }
            } catch (Throwable t) {
                System.out.println("[LOS] guard DLL load failed");
            }
        }
    }

    /**
     * 弃用所有 agent 路径（-javaagent / 自 attach / 偷敌方实例 / Unsafe 克隆全部放弃），
     * 不再获取 Java Instrumentation——重定义能力由 native JVMTI（JSNI RedefineClass）全权承担。
     * 保留本方法空壳：EnemyPurge.cachedInstrumentation 既有读取点恒得 null，各调用方自行降级。
     */
    private static void acquireInstrumentation() {
        if (EnemyPurge.cachedInstrumentation != null) return;
        System.out.println("[LOS] instrumentation acquisition disabled (agent paths abandoned, native JVMTI only)");
    }

    // ==================== 事件驱动清除：检测篡改 ====================

    // ==================== 扩展清除：Mixin 配置 / ServiceLoader 缓存 / TransformerCache ====================

    // ==================== 除根：对已加载敌方类执行 RetransformClass 热替换 ====================

    // ==================== 清除 ModLauncher 层面的敌方 Transformer ====================

    // ==================== 除根：敌方 Service 类拦截 ====================

    public static byte[] loadClassGuard(ClassLoader loader, String vmName, Class<?> classBeingRedefined,
                                        ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (vmName == null) return classfileBuffer;

        Set<String> hostile = LosBlacklist.HOSTILE_SERVICE_CLASSES;
        if (hostile.isEmpty()) return classfileBuffer;

        boolean isHostile = hostile.contains(vmName);
        if (!isHostile) {
            String dotName = vmName.replace('/', '.');
            for (String prefix : hostile) {
                if (dotName.startsWith(prefix) || vmName.startsWith(prefix)) {
                    isHostile = true;
                    break;
                }
            }
        }

        if (!isHostile) return classfileBuffer;

        log("ClassLoadGuard: BLOCKING hostile service class: " + vmName
                + (classBeingRedefined != null ? " (retransform)" : " (initial load)"));

        if (classfileBuffer != null && classfileBuffer.length > 4) {
            byte[] stripped = EnemyBytecode.generateStrippedBytecode(classfileBuffer);
            if (stripped != null) {
                log("ClassLoadGuard: stripped bytecode generated for " + vmName + " (" + stripped.length + " bytes)");
                return stripped;
            }
        }

        byte[] jarBytes = EnemyBytecode.readClassBytesFromHostileJar(vmName);
        if (jarBytes != null) {
            byte[] stripped = EnemyBytecode.generateStrippedBytecode(jarBytes);
            if (stripped != null) {
                log("ClassLoadGuard: stripped bytecode from JAR for " + vmName + " (" + stripped.length + " bytes)");
                return stripped;
            }
        }

        log("ClassLoadGuard: falling back to nop bytecode for " + vmName);
        return EnemyBytecode.generateNopServiceBytecode(vmName);
    }

    // ==================== 除根：阻止敌方杀进程/启动新进程 ====================

    static void installProcessExitGuard() {
        if (processExitGuardInstalled) return;

        try {
            SecurityManager previous = System.getSecurityManager();

            final SecurityManager guard = new SecurityManager() {
                private boolean isHostileServiceCaller() {
                    Class<?>[] context = getClassContext();
                    for (Class<?> cls : context) {
                        String name = cls.getName();
                        if (LosBlacklist.HOSTILE_SERVICE_CLASSES.contains(name.replace('.', '/'))) {
                            return true;
                        }
                        if (name.startsWith("kakiku.pig2mod.") || name.startsWith("net.star.")) {
                            return true;
                        }
                    }
                    return false;
                }

                private String findNonSystemCaller() {
                    Class<?>[] context = getClassContext();
                    for (Class<?> cls : context) {
                        String name = cls.getName();
                        if (!name.startsWith("java.") && !name.startsWith("javax.")
                                && !name.startsWith("sun.") && !name.startsWith("jdk.")
                                && !name.equals(this.getClass().getName())) {
                            return name;
                        }
                    }
                    return "unknown";
                }

                @Override
                public void checkExit(int status) {
                    if (isHostileServiceCaller()) {
                        String caller = findNonSystemCaller();
                        log("ProcessExitGuard: BLOCKED exit(" + status + ") from hostile " + caller);
                        // 抛异常阻止 Java 层 exit 调用
                        // Native 层已 hook ExitProcess/TerminateProcess，防止敌方绕过 SecurityManager
                        throw new InternalError("LOS: hostile service terminated");
                    }
                    if (previous != null) previous.checkExit(status);
                }

                @Override
                public void checkExec(String cmd) {
                    if (isHostileServiceCaller()) {
                        String lowerCmd = cmd.toLowerCase(Locale.ROOT);
                        if (lowerCmd.contains("java") || lowerCmd.contains("javaw")
                                || lowerCmd.contains("cmd") || lowerCmd.contains("taskkill")
                                || lowerCmd.contains("powershell")) {
                            String caller = findNonSystemCaller();
                            log("ProcessExitGuard: BLOCKED exec(" + cmd + ") from hostile " + caller);
                            throw new InternalError("LOS: hostile service terminated");
                        }
                    }
                    if (previous != null) previous.checkExec(cmd);
                }

                @Override
                public void checkPermission(java.security.Permission perm) {
                    String permName = perm.getName();
                    String permClass = perm.getClass().getName();

                    if ("attachVirtualMachine".equals(permName)
                            || "createAttachProvider".equals(permName)
                            || permClass.contains("AttachPermission")
                            || permClass.contains("Attach")) {
                        if (isHostileServiceCaller()) {
                            String caller = findNonSystemCaller();
                            log("ProcessExitGuard: BLOCKED attach permission (" + permName + ") from hostile " + caller);
                            throw new InternalError("LOS: hostile service terminated");
                        }
                    }

                    // 无 agent 反射/MethodHandle 防线（纯 Java，不依赖 Instrumentation/JVMTI）：
                    // JDK 自身在 Field/Method.setAccessible（suppressAccessChecks）、
                    // MethodHandles.lookup/privateLookupIn（suppressAccessChecks）、
                    // Lookup.find*(跨包非公开成员，accessDeclaredMembers) 路径上都会回调
                    // SecurityManager——对敌方 caller 直接抛错即可掐断其攻击入口。
                    // 已验证 JDK17 源码：AccessibleObject.checkPermission、
                    // MethodHandles.lookup/privateLookupIn/checkSecurityManager。
                    if ("suppressAccessChecks".equals(permName)
                            || "accessDeclaredMembers".equals(permName)) {
                        if (isHostileServiceCaller()) {
                            String caller = findNonSystemCaller();
                            log("ProcessExitGuard: BLOCKED reflect permission (" + permName + ") from hostile " + caller);
                            throw new InternalError("LOS: hostile reflect access blocked");
                        }
                    }

                    if (previous != null) {
                        previous.checkPermission(perm);
                    }
                }

                @Override
                public void checkPermission(java.security.Permission perm, Object context) {
                    String permName = perm.getName();
                    String permClass = perm.getClass().getName();

                    if ("attachVirtualMachine".equals(permName)
                            || "createAttachProvider".equals(permName)
                            || permClass.contains("AttachPermission")
                            || permClass.contains("Attach")) {
                        if (isHostileServiceCaller()) {
                            log("ProcessExitGuard: BLOCKED attach permission (" + permName + ") from hostile");
                            throw new InternalError("LOS: hostile service terminated");
                        }
                    }

                    // 同 1 参版本：无 agent 反射/MethodHandle 防线（doPrivileged 路径也会经过这里）
                    if ("suppressAccessChecks".equals(permName)
                            || "accessDeclaredMembers".equals(permName)) {
                        if (isHostileServiceCaller()) {
                            log("ProcessExitGuard: BLOCKED reflect permission (" + permName + ") from hostile");
                            throw new InternalError("LOS: hostile reflect access blocked");
                        }
                    }

                    if (previous != null) {
                        previous.checkPermission(perm, context);
                    }
                }
            };

            // 必须在 setSecurityManager 之前做，见方法注释
            warmUpSecurityManager(guard);

            System.setSecurityManager(guard);

            processExitGuardInstalled = true;
            log("ProcessExitGuard installed (targeted hostile-only mode)");
        } catch (Throwable t) {
            log("ProcessExitGuard install via SecurityManager failed, trying alternative", t);
            installProcessExitGuardAlternative();
        }
    }

    /**
     * 装 SecurityManager【之前】必须固化两处惰性加载，否则首次权限回调即自锁：
     * java.lang.ClassLoader$1 是 ClassLoader.checkPackageAccess 里的匿名 PrivilegedAction
     * （JDK17 ClassLoader.java:693，全类唯一一处 new X(){}），它只在 SM 存在时才会被用到，
     * 于是"第一次加载它"必然发生在首次 SM 回调的调用链内部；本进程 LOS 与敌方都挂着
     * ClassFileLoadHook，钩子里再要一次同类 → ClassCircularityError: java/lang/ClassLoader$1，
     * 此后每一条走 checkPermission 的 JDK 路径（ClassLoader.getSystemClassLoader /
     * System.getProperty）全部永久刷屏，attack-jvmti 的 nuke 流程再也跑不完。
     * 顺带趁没有 SM 直接调一遍钩子，把该子类常量池里的方法引用先解析掉。
     */
    private static void warmUpSecurityManager(SecurityManager guard) {
        Helper.systemLoader();
        try {
            Class.forName("java.lang.ClassLoader$1", true, null);
        } catch (Throwable t) {
            log("warm-up SecurityManager deps failed: " + t);
        }
        try {
            java.security.Permission getClassLoader = new java.lang.RuntimePermission("getClassLoader");
            java.security.Permission suppress = new java.lang.RuntimePermission("suppressAccessChecks");
            guard.checkPermission(getClassLoader);
            guard.checkPermission(suppress);
            guard.checkPermission(suppress, null);
            guard.checkExec("los-warmup");
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSEarlyWindowProvider.warmUpSecurityManager", ignored);
        }
    }

    private static void installProcessExitGuardAlternative() {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                log("ProcessExitGuard: shutdown hook triggered — possible hostile exit attempt");
            }, "LOS-ExitWatch"));
            processExitGuardInstalled = true;
            log("ProcessExitGuard: alternative guard registered (shutdown hook watch)");
        } catch (Throwable t) {
            log("ProcessExitGuard alternative also failed", t);
        }
    }

    public static void startWatchdog() {
        if (!WATCHDOG_STARTED.compareAndSet(false, true)) {
            return;
        }

        // 捕获创建线程的 ClassLoader，显式设置到 watchdog 线程
        // 否则 watchdog 线程可能继承错误的 ContextClassLoader，导致 MixinEnvironment.<clinit>
        // 在错误的 classloader 下触发（找不到 ModLauncher 服务），永久性使 MixinEnvironment 类进入 errored 状态
        final ClassLoader watchdogLoader = LOSEarlyWindowProvider.class.getClassLoader();

        Thread watchdog = new Thread(() -> {
            long startTime = System.currentTimeMillis();
            int checkCount = 0;
            while (true) {
                try {
                    long elapsed = System.currentTimeMillis() - startTime;
                    long sleepMs;
                    if (elapsed < 60_000) {
                        sleepMs = 1_000;
                    } else if (elapsed < 180_000) {
                        sleepMs = 5_000;
                    } else {
                        sleepMs = 30_000;
                    }

                    Thread.sleep(sleepMs);
                    checkCount++;

                    if (elapsed < 60_000) {
                        continue;
                    }

                    boolean changed = EnemyPurge.fullGuardCleanup(false);

                    // AMH 门控兜底：正常由 GameLoadFinishedMixin 的 tick 首帧开启（1s 级），
                    // 但该 mixin 是 require=0 静默失败型——若未应用，门控永不开、三个 Anti
                    // 拦截层全部失效。watchdog 每轮补开（setAmhReady 幂等，已开则直接返回）。
                    try {
                        com.lx.loveofszh.core.LOSBootstrap.setAmhReady();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSEarlyWindowProvider.startWatchdog", ignored);
                    }

                    if (changed && checkCount <= 5) {
                        log("Watchdog: cleanup #" + checkCount + " @" + (elapsed / 1000) + "s");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable t) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.startWatchdog", t);

                }
            }
        }, "LOS-ServiceGuard-Watchdog");
        watchdog.setDaemon(true);
        watchdog.setPriority(Thread.MIN_PRIORITY);
        watchdog.setContextClassLoader(watchdogLoader);
        watchdog.start();

        log("Watchdog: started");
    }

    static void log(String msg) {
        LOSTrace.log(msg);
    }

    static void log(String msg, Throwable t) {
        LOSTrace.log(msg, t);
    }

    /**
     * 以下四个方法【必须全部委托给 displayWindow】，一个都不能留空壳：
     *
     * <p>{@code setupMinecraftWindow} 最关键 —— Minecraft 的 {@code Window.<init>}
     * 会调 {@code GL.createCapabilities()}，它要求当前线程已持有 GL 上下文，
     * 而这个上下文正是这里 {@code glfwMakeContextCurrent(window)} 给的。
     * 以前 provider 没被选中、跑的是 Forge 自家的 DisplayWindow，所以桩函数没事；
     * 一旦被选中，返回 0 = 从没建过上下文 →
     * {@code IllegalStateException: There is no OpenGL context current in the current thread}
     * 必崩（实测 2026-09-30 17:00 Initializing game）。
     */
    @Override
    public void updateFramebufferSize(IntConsumer width, IntConsumer height) {
        if (displayWindow != null) {
            try {
                displayWindow.updateFramebufferSize(width, height);
            } catch (Throwable t) {
                System.out.println("[LOS] earlywindow: updateFramebufferSize failed: " + t);
            }
        }
    }

    @Override
    public long setupMinecraftWindow(IntSupplier width, IntSupplier height,
                                     Supplier<String> title, LongSupplier monitor) {
        if (displayWindow == null) {
            System.out.println("[LOS] earlywindow: setupMinecraftWindow called before initialize/start");
            return 0L;
        }
        try {
            return displayWindow.setupMinecraftWindow(width, height, title, monitor);
        } catch (Throwable t) {
            System.out.println("[LOS] earlywindow: setupMinecraftWindow failed: " + t);
            return 0L;
        }
    }

    @Override
    public boolean positionWindow(Optional<Object> monitor, IntConsumer widthSetter,
                                  IntConsumer heightSetter, IntConsumer xSetter, IntConsumer ySetter) {
        if (displayWindow == null) return false;
        try {
            return displayWindow.positionWindow(monitor, widthSetter, heightSetter, xSetter, ySetter);
        } catch (Throwable t) {
            System.out.println("[LOS] earlywindow: positionWindow failed: " + t);
            return false;
        }
    }

    /**
     * 优先走 displayWindow：它在 {@code updateModuleReads} 里已经把
     * LoadingOverlay 的 Constructor/Method 解析好并存下来了（那时 GAME 层已可用）。
     *
     * <p>不能像旧实现那样在本类里裸 {@code Class.forName("net.minecraft...")} ——
     * 本类活在 <b>LAYER SERVICE</b> 层，{@code Class.forName} 默认用【调用方的】
     * 类加载器，而 MC 在 GAME 层，那个加载器根本看不见 →
     * {@code ClassNotFoundException}（实测 2026-09-30 17:07 崩在这里）。
     * 这与当初 LOSAsmGuard 往 ASM 里注跨层 INVOKESTATIC 是同一类问题。
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> Supplier<T> loadingOverlay(Supplier<?> mc, Supplier<?> ri,
                                          Consumer<Optional<Throwable>> ex, boolean fade) {
        if (displayWindow != null) {
            try {
                return displayWindow.loadingOverlay(mc, ri, ex, fade);
            } catch (Throwable t) {
                System.out.println("[LOS] earlywindow: loadingOverlay delegate failed: " + t);
            }
        }
        return () -> {
            try {
                return (T) createLoadingOverlay(mc.get(), ri.get(), ex, fade);
            } catch (Exception e) {
                throw new RuntimeException("Failed to create LoadingOverlay", e);
            }
        };
    }

    /**
     * 兜底：解析 LoadingOverlay 时必须用【能看见 GAME 层的加载器】——
     * 这里取 Minecraft 实例自己的类加载器（它就是从 GAME 层来的）。
     */
    private static Object createLoadingOverlay(Object minecraft, Object reloadInstance,
                                               Consumer<Optional<Throwable>> onFinish, boolean fade) throws Exception {
        Class<?> minecraftClass = minecraft.getClass();
        ClassLoader gameLoader = minecraftClass.getClassLoader();
        Class<?> overlayClass = Class.forName("net.minecraft.client.gui.screens.LoadingOverlay", false, gameLoader);
        Class<?> riClass = Class.forName("net.minecraft.server.packs.resources.ReloadInstance", false, gameLoader);
        Constructor<?> ctor = overlayClass.getConstructor(minecraftClass, riClass, Consumer.class, boolean.class);
        return ctor.newInstance(minecraft, reloadInstance, onFinish, fade);
    }

    @Override
    public void updateModuleReads(ModuleLayer layer) {
        if (displayWindow != null) {
            try {
                displayWindow.updateModuleReads(layer);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.updateModuleReads", ignored);
            }
        }
    }

    @Override
    public void periodicTick() {
        // displayWindow 的 periodicTick 才是真正驱动加载画面重绘/事件泵的
        if (displayWindow != null) {
            try {
                displayWindow.periodicTick();
                return;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.periodicTick", ignored);
            }
        }
        if (windowHandle != 0L) {
            GLFW.glfwPollEvents();
        }
    }

    @Override
    public String getGLVersion() {
        // 委托：DisplayWindow 的 glVersion 来自 earlywindow.glVersion 参数/FMLConfig，
        // 写死 "4.6" 会和实际创建的上下文不一致
        if (displayWindow != null) {
            try {
                String v = displayWindow.getGLVersion();
                if (v != null && !v.isEmpty()) return v;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.getGLVersion", ignored);
            }
        }
        return "4.6";
    }

    /**
     * 原生层 ExitGuard 的回调：判断当前退出调用栈是否来自敌对服务。
     * 原生 hook_JVM_Halt/hook_JVM_Exit 会回调此方法决定是拦截还是放行，
     * 从而只阻止敌对退出、允许游戏正常退出（避免退出线程挂起）。
     * 首业务帧语义（FastStack 惰性遍历）：跳过 JDK 关机链帧看退出发起方——
     * 敌方发起（命中统一黑名单/service 敌对类）→ 拦；游戏自身 → 放。
     */
    public static boolean nativeQueryHostileExit() {
        try {
            Class<?> initiator = FastStack.firstCaller(1, 48, c -> !FastStack.isJdkInternal(c));
            if (initiator == null) return false;
            String dotted = initiator.getName();
            if (LosBlacklist.isBlacklisted(dotted)) return true;
            return LosBlacklist.HOSTILE_SERVICE_CLASSES.contains(dotted.replace('.', '/'));
        } catch (Throwable t) {
            // 判定失败默认放行，避免退出挂起
        }
        return false;
    }

    /**
     * Native 层解锁退出守卫 — 仅供 LOS 自己正常退出时调用
     * 恢复原始 ExitProcess 并执行真正的退出
     */
    public static native void nativeAllowExit(int code);
}