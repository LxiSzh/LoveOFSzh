package com.lx.loveofszh.service;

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

public class LOSEarlyWindowProvider implements ImmediateWindowProvider {

    /**
     * 全局唯一【豁免名单】——命中任一前缀的类不进黑名单；其余一切包名由
     * jar 扫描动态生成黑名单（scanBlacklist → BLACKLIST_* / HOSTILE_JAR_PATHS）。
     * 所有需要黑名单的功能（三个 Anti / ASM 守卫 / 类加载守卫 / service 剥离 / 剪枝）
     * 一律消费扫描结果，不得自行硬编码敌方条目。
     * SuperSteve（plz.lizi.supersteve.**）友方豁免；EOP 框架本体（plz.lizi.endofplz.**）不豁免。
     */
    static final List<String> EXEMPT_PACKAGES = List.of(
            // LOS 自身（必须精确：宽前缀 com.lx. 会把敌方伪装包 com.lx.endoflx.** 一并豁免，
            // 导致其 klass 替换攻击既进不了黑名单、又过 Anti 白名单）
            "com.lx.loveofszh.", "com.lx.obf.",
            // 运行时核心
            "cpw.mods.", "net.minecraftforge.", "org.spongepowered.asm.",
            "org.objectweb.asm.", "net.minecraft.", "com.mojang.",
            // JDK
            "java.", "javax.", "jdk.", "sun.", "com.sun.",
            // 常见通用库
            "it.unimi.dsi.", "io.netty.", "com.google.", "org.luaj.",
            "org.joml.", "org.lwjgl.", "imgui.", "org.apache.",
            "org.slf4j.", "com.ibm.", "org.eclipse.", "org.jetbrains.",
            // SuperSteve (SS) —— 友方
            "plz.lizi.supersteve."
    );

    static final Pattern COREMOD_KEY_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*:");

    static final AtomicBoolean AUTHORITATIVE_PRUNED = new AtomicBoolean(false);
    static final AtomicBoolean PROPERTIES_NEUTRALIZED = new AtomicBoolean(false);
    static final AtomicBoolean WATCHDOG_STARTED = new AtomicBoolean(false);

    static final ConcurrentHashMap<String, byte[]> originalBytecodes = new ConcurrentHashMap<>();

    static final Set<String> FOREIGN_GUARD_PROPERTY_PREFIXES = Set.of(
            "tool.musics.egg.",
            "tool_guard.",
            "guardsystem.",
            "guard.system."
    );

    static volatile boolean ensured;

    static volatile VarHandle modDirFoundVarHandle;
    static volatile boolean modDirFoundAttempted;

    static volatile VarHandle classpathFoundVarHandle;
    static volatile boolean classpathFoundAttempted;

    public static volatile Instrumentation cachedInstrumentation;

    public static volatile boolean kgDllEarlyLoaded = false;

    public static volatile Set<String> HOSTILE_SERVICE_CLASSES = new HashSet<>();

    static volatile Map<String, Path> HOSTILE_JAR_PATHS = new HashMap<>();

    /**
     * 统一黑名单：非豁免 jar 内的全部类名（点分精确名）。所有黑名单消费方共用。
     */
    public static volatile Set<String> BLACKLIST_CLASS_NAMES = new HashSet<>();

    /**
     * 统一黑名单：非豁免 jar 推导出的包前缀（点分、含尾点；与豁免名单碰撞时跳过该前缀）。
     * 三个 Anti（首业务帧检查）与 ASM 守卫（调用栈检查）共用。
     */
    public static volatile String[] BLACKLIST_PREFIXES = new String[0];

    /**
     * 统一黑名单判定入口：精确类名或包前缀命中即黑名单。
     */
    public static boolean isBlacklisted(String dottedClassName) {
        if (dottedClassName == null) return false;
        if (BLACKLIST_CLASS_NAMES.contains(dottedClassName)) return true;
        for (String prefix : BLACKLIST_PREFIXES) {
            if (dottedClassName.startsWith(prefix)) return true;
        }
        return false;
    }

    public static volatile boolean classLoadGuardInstalled;
    private static volatile boolean startupCleanupBarrierComplete;

    // 这两个字段的初始化器就是 los.ini 的读取时机：本类是 ImmediateWindowProvider，
    // 比任何 mod 的 transformation service 都早；LOSConfig.bootAndGet 会在这里完成
    // 唯一一次文件解析，此后全仓（LOSCore / LOSThread / Mixins / MixinNext / TransformService）
    // 都读那份快照，不再各自打开文件。
    public static volatile boolean cleanServiceEnabled = LOSConfig.bootAndGet("clean-service");
    // attack-jvmti 开关：控制攻击 JVMTI（拦截 RedefineClasses + 瘫痪 InstrumentationImpl）
    // 完全独立于 clean-service，默认 true
    public static volatile boolean attackJvmtiEnabled = LOSConfig.bootAndGet("attack-jvmti");
    // native 层 vtable hook 是否启用（通过 JSNI 命令同步到 native）
    static volatile boolean nativeAttackJvmtiActive = false;

    static volatile boolean processExitGuardInstalled;

    /**
     * 服务层冻结标志：置位后禁止任何 class 再进入服务层（发现/注册/添加），一次性生效
     */
    private static volatile boolean SERVICE_REGISTRY_FROZEN = false;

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
        // 本类被 ServiceLoader 实例化不代表被选中——Forge 按 fml.toml 的
        // earlyWindowProvider 名字挑，不匹配时照样会把我们 new 出来再跳过，
        // 然后用 Forge 原版 DisplayWindow（红底 / "Forge loading"）。
        // 在这里把话说死，省得再对着截图猜"为什么没效果"。
        try {
            String picked = FMLConfig.getConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_PROVIDER);
            if (!"loveofszh_earlywindow".equals(picked)) {
                System.out.println("[LOS] earlywindow: 未被选中！fml.toml 的 earlyWindowProvider="
                        + picked + "，需要改成 \"loveofszh_earlywindow\"，否则跑的是 Forge 原版加载画面");
            }
        } catch (Throwable ignored) {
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

            preloadCriticalClasses();

            acquireInstrumentation();

            // 统一黑名单扫描无条件进行；clean-service 仅控制破坏性动作
            // （系统属性中和 / transformer 剪枝）。实际 Service/Plugin 清理仍由
            // LOSModLocator 在共存前统一执行。
            scanBlacklist();

            // ASM 守卫尽早落地：敌方用 ASM 改 LOS/MC 类全发生在启动期，越早越好。
            // 黑名单（ENEMY_PREFIXES）刚由上面的 scanBlacklist 填好，此刻挂上正好。
            // 此时 JSNI 可能尚未就绪，失败不打紧——LOSCore.init() 会再调一次，
            // 注入有 LDC 幂等标记，重复调用只会重注册守卫。
            if (LOSConfig.isEnabled("asm-guard")) {
                try {
                    if (LOSCore.enableAsmGuardJava()) {
                        log("asm-guard: installed early (before mod construct)");
                    }
                } catch (Throwable t) {
                    log("asm-guard: early install failed (will retry at LOSCore.init): " + t);
                }
            }

            if (cleanServiceEnabled) {
                neutralizeForeignSystemProperties();
                pruneHostileTransformers();
            }

            // attack-jvmti 早期生效：在敌方 agent 初始化前就激活 GetEnv 拒绝，
            // 敌方连 JVMTI env 都拿不到（含 EOP）。失败不阻塞启动，后续 LOSThread 周期重试。
            if (attackJvmtiEnabled) {
                try {
                    Object r = JSNI.request("SetAttackJvmti", Boolean.TRUE);
                    if (r instanceof Boolean && (Boolean) r) {
                        nativeAttackJvmtiActive = true;
                        log("attack-jvmti: activated early (GetEnv denial active)");
                    }
                } catch (Throwable t) {
                    log("attack-jvmti: early activation deferred: " + t);
                }
            }

            startWatchdog();

            ensureServiceDiscovery();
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
            scanBlacklist();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: blacklist scan failed", t);
        }
        try {
            pruneHostileTransformers();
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
            installServiceClassLoadGuard();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: class-load guard failed", t);
        }
        try {
            pruneAuthoritativeServiceLookup();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: service lookup prune failed", t);
        }
        try {
            pruneAuthoritativeLaunchPlugins();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: launch plugin prune failed", t);
        }
        try {
            nukeEnemyServices();
        } catch (Throwable t) {
            complete = false;
            log("startup cleanup: enemy service cleanup failed", t);
        }
        try {
            nukeInstrumentationTransformers();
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
            ensureServiceDiscovery();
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

    private static void preloadCriticalClasses() {
        ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
        if (cl == null) return;

        String jarPath;
        try {
            jarPath = Helper.getJarPath(LOSEarlyWindowProvider.class);
        } catch (Throwable t) {
            return;
        }

        int total = 0;
        int loaded = 0;

        Map<String, List<String>> failures = new LinkedHashMap<>();

        try (JarFile jar = new JarFile(jarPath)) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("com/lx/loveofszh/") || !name.endsWith(".class")) {
                    continue;
                }


                String simpleName = name.substring(name.lastIndexOf('/') + 1);
                if (simpleName.matches(".*\\$\\d+.*")) {
                    continue;
                }

                String className = name.substring(0, name.length() - 6).replace('/', '.');
                total++;


                try {
                    byte[] bytes = readJarEntry(jar, entry);
                    if (bytes != null && bytes.length > 0) {
                        originalBytecodes.put(className, bytes);
                    }
                } catch (Throwable ignored) {
                }

                try {

                    Class.forName(className, false, cl);
                    loaded++;
                } catch (Throwable t) {
                    String errType = t.getClass().getSimpleName();
                    failures.computeIfAbsent(errType, k -> new ArrayList<>()).add(className);
                }
            }
        } catch (Throwable t) {
        }
    }

    private static byte[] readJarEntry(JarFile jar, JarEntry entry) {
        try (InputStream is = jar.getInputStream(entry);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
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
     * 保留本方法空壳：cachedInstrumentation 既有读取点恒得 null，各调用方自行降级。
     */
    private static void acquireInstrumentation() {
        if (cachedInstrumentation != null) return;
        System.out.println("[LOS] instrumentation acquisition disabled (agent paths abandoned, native JVMTI only)");
    }


    static int restoreTamperedClasses() {
        Instrumentation inst = cachedInstrumentation;
        if (inst == null || !inst.isRedefineClassesSupported()) return 0;

        int restored = 0;
        List<ClassDefinition> defs = new ArrayList<>();

        for (Map.Entry<String, byte[]> e : originalBytecodes.entrySet()) {
            String className = e.getKey();
            byte[] originalBytes = e.getValue();

            try {
                Class<?> clazz = Class.forName(className, false,
                        LOSEarlyWindowProvider.class.getClassLoader());

                byte[] currentBytes = readClassBytes(clazz, className);
                if (currentBytes != null && currentBytes.length == originalBytes.length) {
                    continue;
                }
                defs.add(new ClassDefinition(clazz, originalBytes));
            } catch (Throwable t) {

            }
        }

        if (!defs.isEmpty()) {
            try {
                inst.redefineClasses(defs.toArray(new ClassDefinition[0]));
                restored = defs.size();
            } catch (Throwable t) {
            }
        }

        return restored;
    }

    private static byte[] readClassBytes(Class<?> clazz, String className) {
        try {
            String resourceName = "/" + className.replace('.', '/') + ".class";
            try (InputStream is = clazz.getResourceAsStream(resourceName)) {
                if (is == null) return null;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    public static int pruneHostileTransformers() {
        int totalRemoved = 0;

        List<NamedPath> modDirList = getModDirFoundList();
        if (modDirList != null) {
            int r = pruneFromFoundList(modDirList, "ModDirTransformerDiscoverer.found");
            totalRemoved += r;
        }

        List<NamedPath> classpathList = getClasspathFoundList();
        if (classpathList != null) {
            int r = pruneFromFoundList(classpathList, "ClasspathTransformerDiscoverer.found");
            totalRemoved += r;
        }

        if (totalRemoved > 0) {
            log("Total pruned: " + totalRemoved + " hostile transformer(s) from all discoverer lists");
        }
        return totalRemoved;
    }

    static int pruneFromFoundList(List<NamedPath> foundList, String listName) {
        int removed = 0;
        if (foundList.isEmpty()) return 0;

        List<NamedPath> snapshot = new ArrayList<>(foundList);

        for (NamedPath np : snapshot) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0) continue;

            Path jarPath = paths[0];
            if (jarPath == null) continue;
            if (!jarPath.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;

            if (isHostileJar(jarPath)) {
                foundList.remove(np);
                removed++;
                log("Pruned hostile [" + listName + "]: " + jarPath.getFileName());
            }
        }

        if (removed > 0) {
            log("Pruned " + removed + " from " + listName
                    + " (" + foundList.size() + " entries remaining)");
        }
        return removed;
    }

    @SuppressWarnings("unchecked")
    public static boolean pruneAuthoritativeServiceLookup() {
        if (SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH != null) launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            Object tsh;
            if (NativeUnsafe.isAvailable()) {
                tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
            } else {
                VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                tsh = (tshVH != null) ? tshVH.get(launcher) : null;
            }
            if (tsh == null) return false;

            Object raw;
            if (NativeUnsafe.isAvailable()) {
                raw = NativeUnsafe.getObjectField(tsh, "serviceLookup");
            } else {
                java.lang.reflect.Field slField = tsh.getClass().getDeclaredField("serviceLookup");
                slField.setAccessible(true);
                raw = slField.get(tsh);
            }
            if (!(raw instanceof Map)) return false;

            Map<Object, Object> serviceLookup = (Map<Object, Object>) raw;

            // 【禁止原地改】这个 Map 会被主线程在 TransformingClassLoader 构造期
            // serviceLookup.values().forEach 迭代（computeModPatchingTransformerSources）。
            // 本方法有 4 个调用点，其中 TransformService 的 initialize/后台路径不在主线程——
            // 原地 remove/put 与主线程迭代竞争，必然 ConcurrentModificationException
            // （实测 TransformationServicesHandler.java:96，HashMap$Values.forEach）。
            // 改成复制-改-原子写回：迭代者要么看到旧 Map 要么看到新 Map，永远不会撞上中间态。
            Map<Object, Object> replacement = new LinkedHashMap<>(serviceLookup);

            boolean removed = false;
            for (Object key : new ArrayList<>(replacement.keySet())) {
                Object instance = replacement.get(key);
                if (instance != null) {
                    // 修复：TransformationServiceDecorator 的类名恒为 cpw.mods.*（可信），
                    // 必须解析其内部的真实 service 类名（net.rain.* 等敌方服务）。
                    String className = resolveInnerServiceClassName(instance);
                    String keyStr = String.valueOf(key).toLowerCase(Locale.ROOT).trim();
                    boolean keyHostile = keyStr.startsWith("!") || keyStr.contains("rain_glow")
                            || keyStr.contains("rain_loader") || keyStr.contains("down_steve");
                    if (keyHostile || !isFromTrustedPackage(className)) {
                        replacement.remove(key);
                        removed = true;
                        log("Authoritative: removed non-whitelisted transform service: "
                                + className + " (key=" + key + ")");
                    }
                }
            }


            boolean hasOurs = false;
            for (Object key : replacement.keySet()) {
                String keyStr = key.toString().toLowerCase(Locale.ROOT).trim();
                if (keyStr.startsWith("0_loveofszh")) {
                    hasOurs = true;
                    break;
                }
            }
            if (!hasOurs) {
                try {
                    Class<?> tsClass = Class.forName("com.lx.loveofszh.service.TransformService");
                    java.lang.reflect.Constructor<?> ctor = tsClass.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    replacement.put("0_loveofszh", ctor.newInstance());
                    log("Authoritative: re-inserted 0_loveofszh into serviceLookup");
                } catch (Throwable ignored) {
                }
            }

            // 原子写回。内容没变化就不动字段，避免无谓的引用替换。
            if (removed || replacement.size() != serviceLookup.size()) {
                writeField(tsh, "serviceLookup", java.util.Collections.unmodifiableMap(replacement));
            }

            AUTHORITATIVE_PRUNED.set(true);
            if (removed) {
                log("Authoritative: serviceLookup pruned (" + replacement.size() + " entries remaining)");
            }
            return removed;
        } catch (Throwable t) {
            log("Authoritative: serviceLookup prune failed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    public static boolean pruneAuthoritativeLaunchPlugins() {
        if (SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH != null) launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            Object lpObj = null;
            String lpFieldName = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        lpObj = NativeUnsafe.getObjectField(launcher, fieldName);
                    } else {
                        VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                        if (vh != null) lpObj = vh.get(launcher);
                    }
                    if (lpObj != null) {
                        lpFieldName = fieldName;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }

            if (lpObj == null) return false;

            Object rawPlugins = lpObj;
            if (!(rawPlugins instanceof Map)) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        rawPlugins = NativeUnsafe.getObjectField(lpObj, "plugins");
                    } else {
                        java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                        pluginsField.setAccessible(true);
                        rawPlugins = pluginsField.get(lpObj);
                    }
                } catch (Throwable t) {
                    return false;
                }
            }

            if (!(rawPlugins instanceof Map)) return false;
            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;

            // 【禁止原地改】与 pruneAuthoritativeServiceLookup 同理：这个 Map 会被
            // 主线程在 TransformingClassLoader 构造期迭代，而本方法可能在后台线程跑，
            // 原地 remove 是 ConcurrentModificationException 的直接来源。
            // 复制-改-原子写回。
            Map<Object, Object> replacement = new LinkedHashMap<>(plugins);

            boolean removed = false;
            for (Object key : new ArrayList<>(replacement.keySet())) {
                Object instance = replacement.get(key);
                if (instance != null) {
                    String className = instance.getClass().getName();
                    // 保留 Mixin 相关 launch plugin（org.spongepowered.asm.* 或类名含 Mixin）
                    if (isFromTrustedPackage(className) || className.contains("Mixin")
                            || className.startsWith("org.spongepowered.")) {
                        continue;
                    }
                    replacement.remove(key);
                    removed = true;
                    log("Authoritative: removed non-whitelisted launch plugin: "
                            + className + " (key=" + key + ")");
                }
            }

            if (removed) {
                // 写回正确的宿主：plugins 可能就是 launcher 的字段，也可能是 lpObj 的 "plugins" 字段
                if (rawPlugins == lpObj) {
                    writeField(launcher, lpFieldName, java.util.Collections.unmodifiableMap(replacement));
                } else {
                    writeField(lpObj, "plugins", java.util.Collections.unmodifiableMap(replacement));
                }
                log("Authoritative: launch plugins pruned (" + replacement.size()
                        + " entries remaining, source=" + lpFieldName + ")");
            }
            return removed;
        } catch (Throwable t) {
            log("Authoritative: launch plugins prune failed", t);
            return false;
        }
    }

    public static void neutralizeForeignSystemProperties() {
        if (!PROPERTIES_NEUTRALIZED.compareAndSet(false, true)) {
            return;
        }


        System.getProperties().stringPropertyNames().stream()
                .filter(key -> {
                    for (String prefix : FOREIGN_GUARD_PROPERTY_PREFIXES) {
                        if (key.startsWith(prefix)) return true;
                    }
                    return false;
                })
                .forEach(key -> System.setProperty(key, ""));


        for (String prefix : FOREIGN_GUARD_PROPERTY_PREFIXES) {
            System.setProperty(prefix + "jdk.fail.closed", "0");
            System.setProperty(prefix + "stage0.prune.transformers", "0");
            System.setProperty(prefix + "stage0.prune.transformers.aggressive", "0");
            System.setProperty(prefix + "guard.early_service_gate", "0");
            System.setProperty(prefix + "guard.risk_archive.enabled", "0");
            System.setProperty(prefix + "guard.risk_archive.ready", "0");
            System.setProperty(prefix + "startup.trust.state", "");
            System.setProperty(prefix + "startup.trust.reasons", "");
            System.setProperty(prefix + "startup.boot_ownership.state", "");
        }

        log("Guard: neutralized foreign system properties");
    }

    public static boolean fullGuardCleanup() {
        return fullGuardCleanup(true);
    }

    /**
     * 一次性冻结服务层：清空发现列表、把 serviceLookup/serviceList/plugins 重建为
     * 只含「我方 + 可信」的不可变视图并写回字段。之后任何 class 都无法再被
     * 发现/添加/注册进服务层（put/add/set 抛 UnsupportedOperationException）。
     * 幂等：只在首次调用时执行。我方 reassert 保活读校验不受影响（我方条目已在快照内）。
     */
    private static void freezeServiceRegistry() {
        if (SERVICE_REGISTRY_FROZEN) return;
        synchronized (LOSEarlyWindowProvider.class) {
            if (SERVICE_REGISTRY_FROZEN) return;
            try {
                // 1) 冻结发现列表：清空后无法再「发现」任何 jar
                for (List<NamedPath> list : new List[]{getModDirFoundList(), getClasspathFoundList()}) {
                    if (list != null) {
                        synchronized (list) {
                            list.clear();
                        }
                    }
                }

                // 2) 冻结注册表：重建为只含我方+可信的不可变视图
                freezeServiceLookup();
                freezeServiceList();
                freezeLaunchPlugins();

                SERVICE_REGISTRY_FROZEN = true;
                log("freezeServiceRegistry: service layer frozen");
            } catch (Throwable t) {
                log("freezeServiceRegistry failed", t);
            }
        }
    }

    /**
     * 可信判定（与既有 nuke 保持一致）：豁免包 / Mixin / org.spongepowered / 我方 key
     */
    private static boolean isKeepableServiceEntry(Object instance, Object key) {
        if (instance == null) return false;
        if (key != null && key.toString().toLowerCase(java.util.Locale.ROOT).trim().startsWith("0_loveofszh")) {
            return true;
        }
        String className = resolveInnerServiceClassName(instance);
        return isFromTrustedPackage(className) || className.contains("Mixin")
                || className.startsWith("org.spongepowered.");
    }

    @SuppressWarnings("unchecked")
    private static void freezeServiceLookup() {
        Object launcher = resolveLauncher();
        if (launcher == null) return;
        Object tsh;
        try {
            tsh = NativeUnsafe.isAvailable()
                    ? NativeUnsafe.getObjectField(launcher, "transformationServicesHandler")
                    : Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class) != null
                      ? Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class).get(launcher) : null;
        } catch (Throwable t) {
            tsh = null;
        }
        if (tsh == null) return;

        Object raw = readField(tsh, "serviceLookup");
        if (!(raw instanceof Map)) return;
        Map<Object, Object> src = (Map<Object, Object>) raw;

        Map<Object, Object> frozen = new java.util.LinkedHashMap<>();
        for (Map.Entry<Object, Object> e : new java.util.ArrayList<>(src.entrySet())) {
            if (isKeepableServiceEntry(e.getValue(), e.getKey())) {
                frozen.put(e.getKey(), e.getValue());
            } else {
                log("freezeServiceRegistry: dropping serviceLookup entry " + e.getKey());
            }
        }
        writeField(tsh, "serviceLookup", java.util.Collections.unmodifiableMap(frozen));
        log("freezeServiceRegistry: serviceLookup frozen (" + frozen.size() + " entries)");
    }

    @SuppressWarnings("unchecked")
    private static void freezeServiceList() {
        Object launcher = resolveLauncher();
        if (launcher == null) return;
        Object tsh;
        try {
            tsh = NativeUnsafe.isAvailable()
                    ? NativeUnsafe.getObjectField(launcher, "transformationServicesHandler")
                    : Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class) != null
                      ? Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class).get(launcher) : null;
        } catch (Throwable t) {
            tsh = null;
        }
        if (tsh == null) return;

        Object raw = null;
        String foundField = null;
        for (String fieldName : new String[]{"serviceList", "services"}) {
            try {
                raw = readField(tsh, fieldName);
                if (raw != null) {
                    foundField = fieldName;
                    break;
                }
            } catch (Throwable ignored) {
            }
        }
        if (!(raw instanceof List)) return;
        List<Object> src = (List<Object>) raw;

        List<Object> frozen = new java.util.ArrayList<>();
        for (Object entry : src) {
            if (isKeepableServiceEntry(entry, null)) {
                frozen.add(entry);
            }
        }
        writeField(tsh, foundField, java.util.Collections.unmodifiableList(frozen));
        log("freezeServiceRegistry: " + foundField + " frozen (" + frozen.size() + " entries)");
    }

    @SuppressWarnings("unchecked")
    private static void freezeLaunchPlugins() {
        Object launcher = resolveLauncher();
        if (launcher == null) return;
        Object lpObj = null;
        for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
            try {
                lpObj = NativeUnsafe.isAvailable()
                        ? NativeUnsafe.getObjectField(launcher, fieldName)
                        : (Helper.getVarHandle(Launcher.class, fieldName, Object.class) != null
                           ? Helper.getVarHandle(Launcher.class, fieldName, Object.class).get(launcher) : null);
                if (lpObj != null) break;
            } catch (Throwable ignored) {
            }
        }
        if (lpObj == null) return;

        Object raw = lpObj;
        if (!(raw instanceof Map)) {
            raw = readField(lpObj, "plugins");
        }
        if (!(raw instanceof Map)) return;
        Map<Object, Object> src = (Map<Object, Object>) raw;

        Map<Object, Object> frozen = new java.util.LinkedHashMap<>();
        for (Map.Entry<Object, Object> e : new java.util.ArrayList<>(src.entrySet())) {
            if (e.getValue() == null) continue;
            String className = e.getValue().getClass().getName();
            if (isFromTrustedPackage(className) || className.contains("Mixin")
                    || className.startsWith("org.spongepowered.")
                    || e.getKey().toString().toLowerCase(java.util.Locale.ROOT).trim().startsWith("0_loveofszh")) {
                frozen.put(e.getKey(), e.getValue());
            } else {
                log("freezeServiceRegistry: dropping plugin " + e.getKey());
            }
        }
        writeField(lpObj, "plugins", java.util.Collections.unmodifiableMap(frozen));
        log("freezeServiceRegistry: plugins frozen (" + frozen.size() + " entries)");
    }

    private static Object resolveLauncher() {
        try {
            if (NativeUnsafe.isAvailable()) {
                return NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
            }
            VarHandle vh = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            return vh != null ? vh.get() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object readField(Object target, String fieldName) {
        try {
            if (NativeUnsafe.isAvailable()) {
                return NativeUnsafe.getObjectField(target, fieldName);
            }
            java.lang.reflect.Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            return f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeField(Object target, String fieldName, Object value) {
        try {
            if (NativeUnsafe.isAvailable()) {
                NativeUnsafe.putObjectField(target, fieldName, value);
                return;
            }
            java.lang.reflect.Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable t) {
            log("freezeServiceRegistry: writeField " + fieldName + " failed", t);
        }
    }

    public static boolean fullGuardCleanup(boolean aggressiveCleanup) {
        boolean any = false;
        // 所有"清除其他 Service"的操作统一受 cleanServiceEnabled 开关控制
        if (cleanServiceEnabled) {
            freezeServiceRegistry();
            any |= pruneAuthoritativeServiceLookup();
            any |= pruneAuthoritativeLaunchPlugins();
            any |= nukeEnemyServices();
            any |= pruneMixinConfig();
            any |= nukeGlobalServiceLoaderCache();
            any |= nukeTransformingClassLoaderCache();
            any |= nukeModLauncherTransformerCache();
            any |= nukeInstrumentationTransformers();
            any |= retransformAlreadyLoadedHostileClasses() > 0;
            neutralizeForeignSystemProperties();

            if (!classLoadGuardInstalled) {
                installServiceClassLoadGuard();
            }
            if (!processExitGuardInstalled) {
                installProcessExitGuard();
            }
        }
        // attack-jvmti 完全独立于 clean-service
        if (attackJvmtiEnabled) {
            any |= nukeInstrumentationImpl();
        }

        // restoreTamperedClasses 仅还原 LOS 自身被篡改的类，属于自防御，不受 clean-service 控制
        if (aggressiveCleanup) {
            int restored = restoreTamperedClasses();
            if (restored > 0) {
                any = true;
            }
        }
        return any;
    }

    public static void clearForeignGuardArtifacts() {
        try {
            String userDir = System.getProperty("user.dir", "");
            if (!userDir.isEmpty()) {
                Path baseDir = Paths.get(userDir);
                for (String dirName : new String[]{".tool_musics_egg", ".tool_guard", ".guard"}) {
                    try {
                        Path dir = baseDir.resolve(dirName);
                        if (java.nio.file.Files.exists(dir)) {
                            java.nio.file.Files.list(dir).forEach(f -> {
                                try {
                                    java.nio.file.Files.deleteIfExists(f);
                                } catch (Throwable ignored) {
                                }
                            });
                            java.nio.file.Files.deleteIfExists(dir);
                            log("Guard: cleared artifact dir: " + dirName);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            log("Guard: artifact cleanup failed", t);
        }
    }

    @SuppressWarnings("unchecked")
    static boolean nukeEnemyServices() {
        if (SERVICE_REGISTRY_FROZEN) return false;
        boolean any = false;

        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH != null) launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            any |= nukeServiceLookup(launcher);
            any |= nukeLaunchPlugins(launcher);
            any |= nukeServiceList(launcher);
            any |= nukeInstrumentationTransformers();
            any |= nukeEnemyThreads();
        } catch (Throwable t) {
            log("nukeEnemyServices failed", t);
        }

        return any;
    }

    /**
     * 清除 Instrumentation 中非可信的 ClassFileTransformer（如敌方 mod 通过自我 attach 注册的 JVM 级 transformer）。
     * 通用判定：transformer 类不在 TRUSTED_PACKAGES 中即移除。
     */
    static boolean nukeInstrumentationTransformers() {
        boolean any = false;
        try {
            java.lang.instrument.Instrumentation inst = getInstrumentationViaVM();
            if (inst == null) {
                inst = getInstrumentationFromEnemyCache();
            }
            if (inst == null) return false;

            Class<?> instImplClass = Class.forName("sun.instrument.InstrumentationImpl");
            // 攻击 JVMTI：清除两个 TransformerManager
            // mRetransfomableTransformerManager — 可 retransform 的 transformer
            // mTransformerManager — 普通 transformer（pig2mod 可能注册到这里）
            for (String managerFieldName : new String[]{"mRetransfomableTransformerManager", "mTransformerManager"}) {
                try {
                    Object manager;
                    if (NativeUnsafe.isAvailable()) {
                        manager = NativeUnsafe.getObjectField(inst, managerFieldName);
                    } else {
                        java.lang.reflect.Field managerField = instImplClass.getDeclaredField(managerFieldName);
                        managerField.setAccessible(true);
                        manager = managerField.get(inst);
                    }
                    if (manager == null) continue;

                    Object[] list;
                    if (NativeUnsafe.isAvailable()) {
                        list = (Object[]) NativeUnsafe.getObjectField(manager, "mTransformerList");
                    } else {
                        java.lang.reflect.Field listField = manager.getClass().getDeclaredField("mTransformerList");
                        listField.setAccessible(true);
                        list = (Object[]) listField.get(manager);
                    }
                    if (list == null) continue;

                    for (Object info : list) {
                        java.lang.instrument.ClassFileTransformer tf;
                        if (NativeUnsafe.isAvailable()) {
                            tf = (java.lang.instrument.ClassFileTransformer) NativeUnsafe.getObjectField(info, "mTransformer");
                        } else {
                            Class<?> transformerInfoClass = Class.forName("sun.instrument.TransformerManager$TransformerInfo");
                            java.lang.reflect.Field tfField = transformerInfoClass.getDeclaredField("mTransformer");
                            tfField.setAccessible(true);
                            tf = (java.lang.instrument.ClassFileTransformer) tfField.get(info);
                        }
                        if (tf == null) continue;
                        String className = tf.getClass().getName();
                        // 保留 Mixin 相关 ClassFileTransformer（org.spongepowered.asm.* 或类名含 Mixin）
                        if (isFromTrustedPackage(className) || className.contains("Mixin")
                                || className.startsWith("org.spongepowered.")) {
                            continue;
                        }
                        boolean removed = inst.removeTransformer(tf);
                        if (removed) {
                            any = true;
                            log("Nuked Instrumentation [" + managerFieldName + "]: removed ClassFileTransformer " + className);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            // 兜底：复用 TransformService 的通用清除器——扫描
            // sun.instrument.InstrumentationImpl 静态实例表 + RainEarlyBootstrap.INST 等所有源，
            // 覆盖本方法 getInstrumentationViaVM() 拿不到敌方 agent 实例的情况
            // （downSteve_ReCode 的 11 个 CFLH transformer 即经此路径清除）。
            any |= TransformService.cleanupRegisteredTransformers();
        } catch (Throwable t) {
            log("nukeInstrumentationTransformers failed", t);
        }
        return any;
    }

    /**
     * 攻击 JVMTI：彻底瘫痪 InstrumentationImpl。
     * 直接置空 mTransformerManager 和 mRetransfomableTransformerManager 字段，
     * 让 pig2mod 的 addTransformer/retransformClasses/redefineClasses 调用全部失败。
     * LOS 不依赖 Instrumentation（直接用 JVMTI），所以这是安全的。
     * 受 attack-jvmti 开关控制（独立于 clean-service）。
     */
    static boolean nukeInstrumentationImpl() {
        if (!attackJvmtiEnabled) return false;
        boolean any = false;
        try {
            java.lang.instrument.Instrumentation inst = getInstrumentationViaVM();
            if (inst == null) {
                inst = getInstrumentationFromEnemyCache();
            }
            if (inst == null) return false;

            Class<?> instImplClass = Class.forName("sun.instrument.InstrumentationImpl");
            // 直接置空两个 TransformerManager
            // 优先 NativeUnsafe（绕过 Java 层反射拦截），原版反射作为 fallback
            for (String fieldName : new String[]{"mTransformerManager", "mRetransfomableTransformerManager"}) {
                try {
                    Object current;
                    if (NativeUnsafe.isAvailable()) {
                        current = NativeUnsafe.getObjectField(inst, fieldName);
                    } else {
                        java.lang.reflect.Field f = instImplClass.getDeclaredField(fieldName);
                        f.setAccessible(true);
                        current = f.get(inst);
                    }
                    if (current != null) {
                        if (NativeUnsafe.isAvailable()) {
                            NativeUnsafe.putObjectField(inst, fieldName, null);
                        } else {
                            java.lang.reflect.Field f = instImplClass.getDeclaredField(fieldName);
                            f.setAccessible(true);
                            f.set(inst, null);
                        }
                        any = true;
                        log("Nuked InstrumentationImpl." + fieldName + " = null");
                    }
                } catch (NoSuchFieldException ignored) {
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("nukeInstrumentationImpl failed", t);
        }
        return any;
    }

    /**
     * 攻击 JVMTI 入口：执行所有 attack-jvmti 相关操作。
     * 独立于 clean-service，受 attack-jvmti 开关控制。
     * 包括：瘫痪 InstrumentationImpl + 同步 native vtable hook 开关。
     */
    public static boolean attackJvmti() {
        if (!attackJvmtiEnabled) return false;
        boolean any = false;
        try {
            // 1. Java 层：瘫痪 InstrumentationImpl
            any |= nukeInstrumentationImpl();
            // 2. Native 层：同步 vtable hook 开关（确保 hook 已安装）
            if (!nativeAttackJvmtiActive) {
                try {
                    Object r = JSNI.request("SetAttackJvmti", Boolean.TRUE);
                    if (r instanceof Boolean && (Boolean) r) {
                        nativeAttackJvmtiActive = true;
                        any = true;
                        log("attack-jvmti: native vtable hook activated");
                    }
                } catch (Throwable t) {
                    log("attack-jvmti: failed to activate native hook", t);
                }
            }
        } catch (Throwable t) {
            log("attackJvmti failed", t);
        }
        return any;
    }

    /**
     * 从敌方 mod 的静态字段中读取 Instrumentation（敌方可能通过自我 attach 获取）。
     * 通用扫描：遍历已加载类，查找 Instrumentation 类型的静态字段。
     */
    /**
     * 从敌方 agent 缓存读取 Instrumentation。
     * 已知目标（实测本环境）：
     * - kakiku.pig2mod 系：gKeisou / gKeisouAgentMain / gInstrumentation / instrumentation
     * - supersteve 系（SSAgt）：plz.lizi.supersteve.power.Agt 的 private static
     * volatile Instrumentation INST（javap 实测字段名，随 6.8.10sp 发行）
     * <p>
     * 跨加载器：敌方 mod 在 TRANSFORMER 层独立 ModuleClassLoader，LOS 按名不可见——
     * 遍历所有线程的类加载器（敌方线程的类由敌方加载器定义）逐个尝试。
     * 用途：仅供 attack-jvmti 的 nuke 流程定位敌方实例（瘫痪用），不再用于
     * 获取自用 Instrumentation（agent 路径已整体弃用）。
     */
    private static java.lang.instrument.Instrumentation getInstrumentationFromEnemyCache() {
        // 类名 -> 候选字段名（字段优先，不执行敌方代码）
        // 注意：本扫描的消费者是 attack-jvmti 的 nuke 流程（瘫痪敌方 Instrumentation）。
        // supersteve（plz.lizi）已转友方，绝不能出现在这里——否则 nuke 会误瘫痪 SS 的 agent。
        // 早期"偷敌方实例"路线已随 agent 路径整体弃用，此列表只保留真敌方。
        String[][] knownHolders = {
                {"kakiku.pig2mod.xform.MyLib2", "gKeisou", "gKeisouAgentMain", "gInstrumentation", "instrumentation"},
                {"kakiku.MyAgent", "gKeisou", "gKeisouAgentMain", "gInstrumentation", "instrumentation"},
        };
        java.util.Set<ClassLoader> tried = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        // 1) 自身/系统/引导加载器直扫
        for (ClassLoader cl : new ClassLoader[]{
                LOSEarlyWindowProvider.class.getClassLoader(),
                ClassLoader.getSystemClassLoader(),
                null}) {
            if (cl != null && !tried.add(cl)) continue;
            java.lang.instrument.Instrumentation found = scanHolders(knownHolders, cl);
            if (found != null) return found;
        }
        // 2) 跨加载器：遍历所有线程的类加载器（SSThread 等敌方线程的类由敌方加载器定义）
        try {
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                ClassLoader cl = t.getClass().getClassLoader();
                if (cl == null || !tried.add(cl)) continue;
                java.lang.instrument.Instrumentation found = scanHolders(knownHolders, cl);
                if (found != null) return found;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 在指定类加载器上扫描已知敌方 holder 类，读取 Instrumentation 静态字段。
     */
    private static java.lang.instrument.Instrumentation scanHolders(String[][] knownHolders, ClassLoader cl) {
        for (String[] row : knownHolders) {
            try {
                Class<?> cls = Class.forName(row[0], false, cl);
                for (int i = 1; i < row.length; i++) {
                    try {
                        // 静态字段读值 native 优先，反射兜底
                        Object val = null;
                        if (NativeUnsafe.isAvailable()) {
                            val = NativeUnsafe.getObjectStaticField(cls, row[i]);
                        }
                        if (val == null) {
                            java.lang.reflect.Field f = cls.getDeclaredField(row[i]);
                            f.setAccessible(true);
                            val = f.get(null);
                        }
                        if (val instanceof java.lang.instrument.Instrumentation) {
                            return (java.lang.instrument.Instrumentation) val;
                        }
                    } catch (NoSuchFieldException ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }


    private static java.lang.instrument.Instrumentation getInstrumentationViaVM() {
        try {
            Class<?> vmClass = Class.forName("jdk.internal.misc.VM");
            java.lang.reflect.Method m = vmClass.getDeclaredMethod("getInstrumentation");
            m.setAccessible(true);
            Object inst = m.invoke(null);
            if (inst instanceof java.lang.instrument.Instrumentation) {
                return (java.lang.instrument.Instrumentation) inst;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 终止敌方 mod 的线程（包括 killer 线程、EventBus 攻击线程等）。
     * 通用判定：线程类或栈帧类不在 TRUSTED_PACKAGES 中即视为敌方线程。
     * 同时 resume 被敌方 suspend 的线程。
     *
     * <p>注意：只使用 interrupt()，不使用 stop()（stop 会导致锁未释放、状态不一致）。
     * 只针对线程类本身属于敌方的线程（避免误杀 Forge/Minecraft 工作线程）。
     */
    static boolean nukeEnemyThreads() {
        boolean any = false;
        try {
            // 遍历所有线程，只针对线程类本身属于敌方的线程
            for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                if (t == null || t == Thread.currentThread()) continue;
                String tclassName = t.getClass().getName();
                // 可信线程类 — 跳过
                if (isFromTrustedPackage(tclassName)) continue;
                if (isSystemThreadClass(tclassName)) continue;

                // 线程类本身属于敌方 — interrupt（不 stop）
                log("Nuking enemy thread: " + t.getName() + " (" + tclassName + ")");
                try {
                    t.interrupt();
                    any = true;
                } catch (Throwable ignored) {
                }
            }

            // resume 被敌方 suspend 的线程
            any |= resumeSuspendedThreads();
        } catch (Throwable t) {
            log("nukeEnemyThreads failed", t);
        }
        return any;
    }

    /**
     * 判断线程类是否为系统/JDK/Forge/Minecraft 线程（不应对这些线程执行 nuke）。
     */
    private static boolean isSystemThreadClass(String className) {
        if (className == null) return false;
        return className.startsWith("java.")
                || className.startsWith("sun.")
                || className.startsWith("jdk.")
                || className.startsWith("com.sun.")
                || className.startsWith("javax.")
                || className.startsWith("cpw.mods.")
                || className.startsWith("net.minecraftforge.")
                || className.startsWith("net.minecraft.")
                || className.startsWith("org.spongepowered.")
                || className.startsWith("com.mojang.")
                || className.startsWith("com.google.")
                || className.startsWith("io.netty.")
                || className.startsWith("org.lwjgl.")
                || className.startsWith("org.slf4j.")
                || className.startsWith("org.apache.")
                || className.startsWith("oshi.")
                || className.startsWith("com.electronwill.nightconfig.")
                || className.startsWith("org.openjdk.nashorn.")
                || className.startsWith("jdk.nashorn.");
    }

    /**
     * 通用扫描：查找敌方 mod 中存储被 suspend 线程 ID 的 Set 字段，并 resume 这些线程。
     * 已知的敌方字段名：gStoppedThreadIDs, stoppedThreads, suspendedThreads 等。
     */
    @SuppressWarnings("unchecked")
    private static boolean resumeSuspendedThreads() {
        boolean any = false;
        try {
            String[] suspectClasses = {"kakiku.pig2mod.xform.MyLib2"};
            String[] suspectFields = {"gStoppedThreadIDs", "stoppedThreads", "suspendedThreads"};
            for (String clsName : suspectClasses) {
                try {
                    Class<?> cls = Class.forName(clsName, false, LOSEarlyWindowProvider.class.getClassLoader());
                    for (String fieldName : suspectFields) {
                        try {
                            java.lang.reflect.Field f = cls.getDeclaredField(fieldName);
                            f.setAccessible(true);
                            Object val = f.get(null);
                            if (val instanceof Set) {
                                Set<Object> stoppedIds = (Set<Object>) val;
                                if (stoppedIds.isEmpty()) continue;
                                int resumed = 0;
                                for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                                    if (stoppedIds.contains(t.getId()) || stoppedIds.contains(t)) {
                                        try {
                                            t.resume();
                                            resumed++;
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                                stoppedIds.clear();
                                if (resumed > 0) {
                                    log("Resumed " + resumed + " threads from " + clsName + "." + fieldName);
                                    any = true;
                                }
                            }
                        } catch (NoSuchFieldException ignored) {
                        }
                    }
                } catch (ClassNotFoundException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return any;
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeServiceLookup(Object launcher) {
        if (SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object tsh;
            if (NativeUnsafe.isAvailable()) {
                tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
            } else {
                VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                tsh = (tshVH != null) ? tshVH.get(launcher) : null;
            }
            if (tsh == null) return false;

            Object raw;
            if (NativeUnsafe.isAvailable()) {
                raw = NativeUnsafe.getObjectField(tsh, "serviceLookup");
            } else {
                java.lang.reflect.Field slField = tsh.getClass().getDeclaredField("serviceLookup");
                slField.setAccessible(true);
                raw = slField.get(tsh);
            }
            if (!(raw instanceof Map)) return false;

            Map<Object, Object> serviceLookup = (Map<Object, Object>) raw;

            boolean removed = false;
            for (Object key : new ArrayList<>(serviceLookup.keySet())) {
                Object instance = serviceLookup.get(key);
                if (instance == null) continue;

                String className = resolveInnerServiceClassName(instance);
                // 保留 Mixin 相关 transformation service（org.spongepowered.asm.* 或类名含 Mixin）
                if (isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                Object noOp = createNoOpServiceProxy(className);
                if (noOp != null) {
                    serviceLookup.put(key, noOp);
                    log("Nuked serviceLookup: replaced " + className + " (key=" + key + ") with no-op proxy");
                } else {
                    serviceLookup.remove(key);
                    log("Nuked serviceLookup: removed " + className + " (key=" + key + ")");
                }
                removed = true;
            }

            boolean hasOurs = false;
            for (Object key : serviceLookup.keySet()) {
                String keyStr = key.toString().toLowerCase(Locale.ROOT).trim();
                if (keyStr.startsWith("0_loveofszh")) {
                    hasOurs = true;
                    break;
                }
            }
            if (!hasOurs) {
                try {
                    Class<?> tsClass = Class.forName("com.lx.loveofszh.service.TransformService");
                    java.lang.reflect.Constructor<?> ctor = tsClass.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    Object ourInstance = ctor.newInstance();
                    serviceLookup.put("0_loveofszh", ourInstance);
                    log("Nuked serviceLookup: re-inserted 0_loveofszh");
                } catch (Throwable ignored) {
                }
            }

            return removed;
        } catch (Throwable t) {
            log("nukeServiceLookup failed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeLaunchPlugins(Object launcher) {
        if (SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object lpObj = null;
            VarHandle lpVH = null;
            String lpFieldName = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        lpObj = NativeUnsafe.getObjectField(launcher, fieldName);
                    } else {
                        VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                        if (vh != null) lpObj = vh.get(launcher);
                    }
                    if (lpObj != null) {
                        lpFieldName = fieldName;
                        if (!NativeUnsafe.isAvailable()) {
                            lpVH = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                        }
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }

            if (lpObj == null) return false;

            // 检测 launchPlugins 是否被替换为非标准 LaunchPluginHandler 子类（如 pig2mod MyLaunchPluginHandler）
            // 如果是，需要替换回标准 LaunchPluginHandler，否则 pig2mod 会在每次调用时重新注入 pig2xform
            Class<?> lpClass = lpObj.getClass();
            String lpClassName = lpClass.getName();
            boolean isReplacedHandler = !lpClassName.equals("cpw.mods.modlauncher.LaunchPluginHandler")
                    && !lpClassName.startsWith("java.")
                    && !lpClassName.startsWith("com.sun.")
                    && !isFromTrustedPackage(lpClassName);

            if (isReplacedHandler) {
                log("Nuked launchPlugins: detected replaced LaunchPluginHandler: " + lpClassName
                        + " — replacing with standard LaunchPluginHandler");
                try {
                    // 尝试创建标准 LaunchPluginHandler 实例
                    Class<?> lphClass = Class.forName("cpw.mods.modlauncher.LaunchPluginHandler");
                    Object newLph = null;
                    try {
                        newLph = sun.misc.Unsafe.class.getDeclaredField("theUnsafe") != null
                                ? unsafeAllocateInstance(lphClass)
                                : null;
                    } catch (Throwable ignored) {
                    }

                    if (newLph != null) {
                        // 从原 handler 复制 plugins Map（过滤掉非可信的）
                        Object oldPlugins;
                        if (NativeUnsafe.isAvailable()) {
                            oldPlugins = NativeUnsafe.getObjectField(lpObj, "plugins");
                        } else {
                            java.lang.reflect.Field oldPluginsField = lpClass.getDeclaredField("plugins");
                            oldPluginsField.setAccessible(true);
                            oldPlugins = oldPluginsField.get(lpObj);
                        }

                        Map<Object, Object> newPlugins = new java.util.HashMap<>();
                        if (oldPlugins instanceof Map) {
                            for (Object key : ((Map<Object, Object>) oldPlugins).keySet()) {
                                Object instance = ((Map<Object, Object>) oldPlugins).get(key);
                                if (instance == null) continue;
                                String className = instance.getClass().getName();
                                if (isFromTrustedPackage(className) || className.startsWith("com.sun.")) {
                                    newPlugins.put(key, instance);
                                } else {
                                    log("Nuked launchPlugins: dropped " + className + " (key=" + key + ") during handler replacement");
                                }
                            }
                        }
                        // 写入 newLph.plugins
                        if (NativeUnsafe.isAvailable()) {
                            NativeUnsafe.putObjectField(newLph, "plugins", newPlugins);
                        } else {
                            java.lang.reflect.Field newPluginsField = lphClass.getDeclaredField("plugins");
                            newPluginsField.setAccessible(true);
                            newPluginsField.set(newLph, newPlugins);
                        }

                        // 替换 Launcher.launchPlugins
                        if (NativeUnsafe.isAvailable()) {
                            NativeUnsafe.putObjectField(launcher, lpFieldName, newLph);
                        } else {
                            lpVH.set(launcher, newLph);
                        }
                        log("Nuked launchPlugins: replaced " + lpClassName + " with standard LaunchPluginHandler"
                                + " (plugins=" + newPlugins.size() + " entries)");
                        return true;
                    }
                } catch (Throwable t) {
                    log("Nuked launchPlugins: handler replacement failed, falling back to map cleanup", t);
                }
            }

            Object rawPlugins = lpObj;
            if (!(rawPlugins instanceof Map)) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        rawPlugins = NativeUnsafe.getObjectField(lpObj, "plugins");
                    } else {
                        java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                        pluginsField.setAccessible(true);
                        rawPlugins = pluginsField.get(lpObj);
                    }
                } catch (Throwable t) {
                    return false;
                }
            }

            if (!(rawPlugins instanceof Map)) return false;
            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;

            boolean removed = false;
            for (Object key : new ArrayList<>(plugins.keySet())) {
                Object instance = plugins.get(key);
                if (instance == null) continue;

                String className = instance.getClass().getName();
                // 关键：保留 Mixin 相关 launch plugin（org.spongepowered.asm.* 或类名含 Mixin）
                if (isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                {
                    // 直接 remove，不用 put（pig2mod MyLaunchPluginsMap.put 会拒绝我方 proxy）
                    // 用 HashMap.remove 方法绕过 MyLaunchPluginsMap 的 put 拦截
                    try {
                        plugins.remove(key);
                        log("Nuked launchPlugins: removed " + className + " (key=" + key + ")");
                        removed = true;
                    } catch (Throwable t) {
                        // 如果 remove 失败，用反射清空 value
                        try {
                            Map<Object, Object> innerMap;
                            if (NativeUnsafe.isAvailable()) {
                                innerMap = (Map<Object, Object>) NativeUnsafe.getObjectField(lpObj, "plugins");
                            } else {
                                java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                                pluginsField.setAccessible(true);
                                innerMap = (Map<Object, Object>) pluginsField.get(lpObj);
                            }
                            if (innerMap instanceof java.util.HashMap) {
                                // 直接操作底层 HashMap
                                java.lang.reflect.Method removeMethod = java.util.HashMap.class.getDeclaredMethod("remove", Object.class);
                                removeMethod.invoke(innerMap, key);
                                log("Nuked launchPlugins: force-removed " + className + " (key=" + key + ") via HashMap.remove");
                                removed = true;
                            }
                        } catch (Throwable t2) {
                            log("Nuked launchPlugins: failed to remove " + className, t2);
                        }
                    }
                }
            }

            return removed;
        } catch (Throwable t) {
            log("nukeLaunchPlugins failed", t);
            return false;
        }
    }

    /**
     * 通过 Unsafe.allocateInstance 创建实例（跳过构造函数）。
     */
    private static Object unsafeAllocateInstance(Class<?> clazz) throws Throwable {
        // 走共享入口：native 优先取 theUnsafe，其次 trusted VarHandle，全仓复用同一份缓存。
        // 这里原先每次现用 Java 反射取 —— 那正是对方 hook setAccessible 就能拦到的面。
        sun.misc.Unsafe unsafe = com.lx.loveofszh.bytecode.Helper.getUnsafeInstance();
        if (unsafe == null) throw new IllegalStateException("Unsafe unavailable");
        return unsafe.allocateInstance(clazz);
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeServiceList(Object launcher) {
        if (SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object tsh;
            if (NativeUnsafe.isAvailable()) {
                tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
            } else {
                VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                tsh = (tshVH != null) ? tshVH.get(launcher) : null;
            }
            if (tsh == null) return false;

            Object raw = null;
            for (String fieldName : new String[]{"serviceList", "services"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        raw = NativeUnsafe.getObjectField(tsh, fieldName);
                    } else {
                        java.lang.reflect.Field slField = tsh.getClass().getDeclaredField(fieldName);
                        slField.setAccessible(true);
                        raw = slField.get(tsh);
                    }
                    if (raw != null) break;
                } catch (Throwable ignored) {
                }
            }
            if (!(raw instanceof List)) return false;

            List<Object> serviceList = (List<Object>) raw;
            boolean removed = false;

            for (int i = 0; i < serviceList.size(); i++) {
                Object entry = serviceList.get(i);
                if (entry == null) continue;

                String className = entry.getClass().getName();
                // 保留 Mixin 相关 transformation service（org.spongepowered.asm.* 或类名含 Mixin）
                if (isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                Object noOp = createNoOpServiceProxy(className);
                if (noOp != null) {
                    serviceList.set(i, noOp);
                    log("Nuked serviceList[" + i + "]: replaced " + className + " with no-op proxy");
                } else {
                    serviceList.set(i, createStubService());
                    log("Nuked serviceList[" + i + "]: stubbed " + className);
                }
                removed = true;
            }

            return removed;
        } catch (Throwable t) {
            log("nukeServiceList failed", t);
            return false;
        }
    }

    private static Object createNoOpServiceProxy(String originalClassName) {
        try {
            Class<?> serviceInterface = Class.forName("cpw.mods.modlauncher.api.ITransformationService");
            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            return java.lang.reflect.Proxy.newProxyInstance(cl,
                    new Class[]{serviceInterface},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "name":
                                return "0_nuked_" + originalClassName.replace('.', '_');
                            case "initialize":
                                return null;
                            case "onLoad":
                                return null;
                            case "transformers":
                                return java.util.Collections.emptyList();
                            default:
                                return null;
                        }
                    });
        } catch (Throwable t) {
            log("createNoOpServiceProxy failed for " + originalClassName, t);
            return null;
        }
    }

    private static Object createNoOpLaunchPluginProxy(String originalClassName) {
        try {
            Class<?> pluginInterface = Class.forName("cpw.mods.modlauncher.serviceapi.ILaunchPluginService");
            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            return java.lang.reflect.Proxy.newProxyInstance(cl,
                    new Class[]{pluginInterface},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "name":
                                return "0_nuked_" + originalClassName.replace('.', '_');
                            case "handlesClass":
                                return java.util.EnumSet.noneOf(
                                        (Class<Enum>) Class.forName("cpw.mods.modlauncher.serviceapi.ILaunchPluginService$Phase"));
                            case "processClassWithFlags":
                                return 0;
                            default:
                                return null;
                        }
                    });
        } catch (Throwable t) {
            log("createNoOpLaunchPluginProxy failed for " + originalClassName, t);
            return null;
        }
    }

    private static Object createStubService() {
        try {
            Class<?> serviceInterface = Class.forName("cpw.mods.modlauncher.api.ITransformationService");
            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            return java.lang.reflect.Proxy.newProxyInstance(cl,
                    new Class[]{serviceInterface},
                    (proxy, method, args) -> {
                        if ("name".equals(method.getName())) return "0_stub";
                        if ("transformers".equals(method.getName())) return java.util.Collections.emptyList();
                        return null;
                    });
        } catch (Throwable t) {
            return null;
        }
    }

    // ==================== 事件驱动清除：检测篡改 ====================

    /**
     * 检测 ServiceLookup/LaunchPlugins 是否被敌方重新注入（篡改检测）。
     * 事件驱动清除的核心：LOSThread 每 1-2 秒调用此方法，发现篡改立即触发清除。
     *
     * @return true 表示检测到篡改，调用方应立即触发 fullGuardCleanup
     */
    public static boolean detectTampering() {
        if (!cleanServiceEnabled) return false;
        boolean tampered = false;
        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH != null) launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            // 检测 ServiceLookup 中的敌方条目
            try {
                Object tsh;
                if (NativeUnsafe.isAvailable()) {
                    tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
                } else {
                    VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                    tsh = (tshVH != null) ? tshVH.get(launcher) : null;
                }
                if (tsh != null) {
                    Object raw;
                    if (NativeUnsafe.isAvailable()) {
                        raw = NativeUnsafe.getObjectField(tsh, "serviceLookup");
                    } else {
                        java.lang.reflect.Field slField = tsh.getClass().getDeclaredField("serviceLookup");
                        slField.setAccessible(true);
                        raw = slField.get(tsh);
                    }
                    if (raw instanceof Map) {
                        Map<Object, Object> sl = (Map<Object, Object>) raw;
                        for (Object key : sl.keySet()) {
                            Object instance = sl.get(key);
                            if (instance != null) {
                                String cn = instance.getClass().getName();
                                if (!isFromTrustedPackage(cn)) {
                                    tampered = true;
                                    log("Tampering detected: serviceLookup contains hostile " + cn);
                                    break;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            // 检测 LaunchPlugins 中的敌方条目
            if (!tampered) {
                try {
                    for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                        Object lpObj;
                        if (NativeUnsafe.isAvailable()) {
                            lpObj = NativeUnsafe.getObjectField(launcher, fieldName);
                        } else {
                            VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                            lpObj = (vh != null) ? vh.get(launcher) : null;
                        }
                        if (lpObj == null) continue;
                        // 检测 LaunchPluginHandler 是否被替换为非标准类
                        String lpClassName = lpObj.getClass().getName();
                        if (!lpClassName.equals("cpw.mods.modlauncher.LaunchPluginHandler")
                                && !lpClassName.startsWith("java.")
                                && !lpClassName.startsWith("com.sun.")
                                && !isFromTrustedPackage(lpClassName)) {
                            tampered = true;
                            log("Tampering detected: LaunchPluginHandler replaced with " + lpClassName);
                            break;
                        }
                        // 检测 plugins Map 中的敌方条目
                        Object rawPlugins = lpObj;
                        if (!(rawPlugins instanceof Map)) {
                            try {
                                if (NativeUnsafe.isAvailable()) {
                                    rawPlugins = NativeUnsafe.getObjectField(lpObj, "plugins");
                                } else {
                                    java.lang.reflect.Field pf = lpObj.getClass().getDeclaredField("plugins");
                                    pf.setAccessible(true);
                                    rawPlugins = pf.get(lpObj);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (rawPlugins instanceof Map) {
                            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;
                            for (Object key : plugins.keySet()) {
                                Object instance = plugins.get(key);
                                if (instance != null) {
                                    String cn = instance.getClass().getName();
                                    if (!isFromTrustedPackage(cn)) {
                                        tampered = true;
                                        log("Tampering detected: launchPlugins contains hostile " + cn);
                                        break;
                                    }
                                }
                            }
                        }
                        if (tampered) break;
                    }
                } catch (Throwable ignored) {
                }
            }

            // 检测敌方线程
            if (!tampered) {
                try {
                    for (Thread t : Thread.getAllStackTraces().keySet()) {
                        if (t == null || t == Thread.currentThread()) continue;
                        String tcn = t.getClass().getName();
                        if (!isFromTrustedPackage(tcn) && !isSystemThreadClass(tcn)) {
                            tampered = true;
                            log("Tampering detected: hostile thread " + t.getName() + " (" + tcn + ")");
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("detectTampering failed", t);
        }
        return tampered;
    }

    /**
     * 检测敌方线程创建 — 在 LOSThread 中周期调用。
     * 发现敌方线程立即清除并触发 fullGuardCleanup。
     *
     * @return true 表示检测到敌方线程并已清除
     */
    public static boolean detectAndNukeEnemyThread() {
        if (!cleanServiceEnabled) return false;
        boolean any = false;
        try {
            boolean tampered = false;
            for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                if (t == null || t == Thread.currentThread()) continue;
                String tcn = t.getClass().getName();
                if (!isFromTrustedPackage(tcn) && !isSystemThreadClass(tcn)) {
                    tampered = true;
                    log("Enemy thread detected: " + t.getName() + " (" + tcn + ") — interrupting");
                    try {
                        t.interrupt();
                    } catch (Throwable ignored) {
                    }
                    any = true;
                }
            }
            // 发现敌方线程，触发完整清除
            if (tampered) {
                fullGuardCleanup(false);
            }
        } catch (Throwable t) {
            log("detectAndNukeEnemyThread failed", t);
        }
        return any;
    }

    // ==================== 扩展清除：Mixin 配置 / ServiceLoader 缓存 / TransformerCache ====================

    /**
     * 清除 Mixin 配置中的敌方条目。
     * 目标：MixinEnvironment 的 processors、configs、global.properties 中敌方条目；
     *       MixinConnector/launcher.handler 中的 mixin 资源配置。
     * 通用判定：类名不在 TRUSTED_PACKAGES 中即移除。
     */
    /**
     * MixinEnvironment 已损坏标志：一旦 <clinit> 失败，该类永久 errored，不再重试
     */
    private static volatile boolean mixinEnvironmentBroken = false;

    @SuppressWarnings("unchecked")
    static boolean pruneMixinConfig() {
        // 防护 1：MixinEnvironment 类已进入 errored 状态（<clinit> 曾失败），任何访问都会抛 NoClassDefFoundError
        if (mixinEnvironmentBroken) return false;
        // 防护 2：用 Unsafe.shouldBeInitialized 检查 MixinEnvironment 是否已被主线程成功初始化
        // 如果尚未初始化（返回 true），绝对不能调用 getCurrentEnvironment() — 否则会在当前线程
        // （可能是后台 watchdog/LOSThread 线程）首次触发 <clinit>，此时 Mixin 服务可能未就绪，
        // 导致 <clinit> 抛 ServiceNotAvailableError，永久性破坏 MixinEnvironment 类（JVM 规范：
        // <clinit> 抛 Error 后类进入 errored 状态，不可恢复）
        try {
            Class<?> envClass = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment", false,
                    LOSEarlyWindowProvider.class.getClassLoader());
            // 获取 Unsafe 实例（LOS 白名单内，不会被 anti-unsafe 拦截）
            java.lang.reflect.Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
            if (unsafe.shouldBeInitialized(envClass)) {
                // MixinEnvironment 尚未被主线程初始化 — 跳过，等待主线程在正确时机安全初始化
                return false;
            }
        } catch (Throwable t) {
            // 无法判断初始化状态，安全起见跳过
            return false;
        }
        boolean any = false;
        try {
            // 1. 清除 MixinEnvironment 的 processors（如果存在敌方 IMixinProcessor）
            try {
                Class<?> envClass = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment", false,
                        LOSEarlyWindowProvider.class.getClassLoader());
                Object env;
                // 优先 NativeUnsafe 调用静态方法，原版反射作为 fallback
                if (NativeUnsafe.isAvailable()) {
                    env = NativeUnsafe.invokeStatic(envClass, "getCurrentEnvironment",
                            NativeUnsafe.sig(envClass), null);
                } else {
                    java.lang.reflect.Method me = envClass.getDeclaredMethod("getCurrentEnvironment");
                    me.setAccessible(true);
                    env = me.invoke(null);
                }
                if (env != null) {
                    // 获取 processors 字段（List<IMixinProcessor>）
                    try {
                        Object procsObj;
                        if (NativeUnsafe.isAvailable()) {
                            procsObj = NativeUnsafe.getObjectField(env, "processors");
                        } else {
                            java.lang.reflect.Field pField = envClass.getDeclaredField("processors");
                            pField.setAccessible(true);
                            procsObj = pField.get(env);
                        }
                        @SuppressWarnings("unchecked")
                        List<Object> procs = (List<Object>) procsObj;
                        if (procs != null) {
                            for (int i = procs.size() - 1; i >= 0; i--) {
                                Object p = procs.get(i);
                                if (p == null) continue;
                                String cn = p.getClass().getName();
                                if (!isFromTrustedPackage(cn) && !cn.startsWith("org.spongepowered.")) {
                                    procs.remove(i);
                                    log("Nuked Mixin processor: " + cn);
                                    any = true;
                                }
                            }
                        }
                    } catch (NoSuchFieldException ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }

            // 2. 清除 MixinProcessor 的 configs 和 pendingConfigs（List<MixinConfig>）
            // 访问链路: MixinEnvironment.getCurrentEnvironment() -> getActiveTransformer()
            //          -> MixinTransformer.processor -> MixinProcessor.configs/pendingConfigs
            try {
                Class<?> envClass = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment", false,
                        LOSEarlyWindowProvider.class.getClassLoader());
                Object env;
                if (NativeUnsafe.isAvailable()) {
                    env = NativeUnsafe.invokeStatic(envClass, "getCurrentEnvironment",
                            NativeUnsafe.sig(envClass), null);
                } else {
                    java.lang.reflect.Method me = envClass.getDeclaredMethod("getCurrentEnvironment");
                    me.setAccessible(true);
                    env = me.invoke(null);
                }
                if (env != null) {
                    // getActiveTransformer() 返回 MixinTransformer 实例
                    Object transformer;
                    if (NativeUnsafe.isAvailable()) {
                        transformer = NativeUnsafe.invokeMethod(env, "getActiveTransformer",
                                NativeUnsafe.sig(envClass), null);
                    } else {
                        java.lang.reflect.Method getTransformer = envClass.getDeclaredMethod("getActiveTransformer");
                        getTransformer.setAccessible(true);
                        transformer = getTransformer.invoke(env);
                    }
                    if (transformer != null) {
                        Class<?> transformerClass = transformer.getClass(); // MixinTransformer
                        try {
                            Object processor;
                            if (NativeUnsafe.isAvailable()) {
                                processor = NativeUnsafe.getObjectField(transformer, "processor");
                            } else {
                                java.lang.reflect.Field procField = transformerClass.getDeclaredField("processor");
                                procField.setAccessible(true);
                                processor = procField.get(transformer);
                            }
                            if (processor != null) {
                                Class<?> processorClass = processor.getClass(); // MixinProcessor
                                // 清除 configs 和 pendingConfigs 中的敌方配置
                                for (String listFieldName : new String[]{"configs", "pendingConfigs"}) {
                                    try {
                                        Object configsObj;
                                        if (NativeUnsafe.isAvailable()) {
                                            configsObj = NativeUnsafe.getObjectField(processor, listFieldName);
                                        } else {
                                            java.lang.reflect.Field listField = processorClass.getDeclaredField(listFieldName);
                                            listField.setAccessible(true);
                                            configsObj = listField.get(processor);
                                        }
                                        @SuppressWarnings("unchecked")
                                        List<Object> configs = (List<Object>) configsObj;
                                        if (configs != null) {
                                            for (int i = configs.size() - 1; i >= 0; i--) {
                                                Object c = configs.get(i);
                                                if (c == null) continue;
                                                // 用 getName() 获取配置文件名（IMixinConfig 接口方法）
                                                String configName = null;
                                                try {
                                                    if (NativeUnsafe.isAvailable()) {
                                                        configName = (String) NativeUnsafe.invokeMethod(c, "getName",
                                                                NativeUnsafe.sig(String.class), null);
                                                    } else {
                                                        java.lang.reflect.Method getName = c.getClass().getMethod("getName");
                                                        configName = (String) getName.invoke(c);
                                                    }
                                                } catch (Throwable ignored2) {
                                                }
                                                // 冗余检查：读取配置的 package 字段（MixinConfig.getMixinPackage()）
                                                String configPackage = null;
                                                try {
                                                    if (NativeUnsafe.isAvailable()) {
                                                        configPackage = (String) NativeUnsafe.invokeMethod(c, "getMixinPackage",
                                                                NativeUnsafe.sig(String.class), null);
                                                    } else {
                                                        java.lang.reflect.Method getPackage = c.getClass().getMethod("getMixinPackage");
                                                        configPackage = (String) getPackage.invoke(c);
                                                    }
                                                } catch (Throwable ignored2) {
                                                }
                                                // 安全策略：只移除已知的敌方 Mixin 配置，保留所有其他配置
                                                // 之前"只保留 LOS 自己的配置"策略会移除 Forge/其他 mod 的 Mixin 配置，
                                                // 导致 Mixin 框架状态混乱，已应用的 Mixin 钩子（包括 LOS 自己的）丢失
                                                boolean isHostile = isHostileMixinConfig(configName, configPackage);
                                                if (isHostile) {
                                                    configs.remove(i);
                                                    log("Nuked Mixin config (hostile): " + (configName != null ? configName : c.getClass().getName()));
                                                    any = true;
                                                }
                                            }
                                        }
                                    } catch (NoSuchFieldException ignored2) {
                                    }
                                }
                            }
                        } catch (NoSuchFieldException ignored2) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            // 3. 清除 MixinConnector 注册（通过 launcher.handler）
            try {
                Object launcher = null;
                if (NativeUnsafe.isAvailable()) {
                    try {
                        launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                    } catch (Throwable ignored) {
                    }
                }
                if (launcher == null) {
                    VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                    if (launcherVH != null) launcher = launcherVH.get();
                }
                if (launcher != null) {
                    // 查找 mixerConnectorHandler / mixinHandler 字段
                    for (String fieldName : new String[]{"mixinHandler", "mixerConnectorHandler", "mixinConnectorHandler"}) {
                        try {
                            Object handler = null;
                            if (NativeUnsafe.isAvailable()) {
                                handler = NativeUnsafe.getObjectField(launcher, fieldName);
                            } else {
                                VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                                if (vh != null) handler = vh.get(launcher);
                            }
                            if (handler == null) continue;
                            // 查找 connectors 字段（通常是 List<Map.Entry<String, ?>>）
                            try {
                                Object rawConns;
                                if (NativeUnsafe.isAvailable()) {
                                    rawConns = NativeUnsafe.getObjectField(handler, "connectors");
                                } else {
                                    java.lang.reflect.Field connField = handler.getClass().getDeclaredField("connectors");
                                    connField.setAccessible(true);
                                    rawConns = connField.get(handler);
                                }
                                if (rawConns instanceof List) {
                                    List<Object> conns = (List<Object>) rawConns;
                                    for (int i = conns.size() - 1; i >= 0; i--) {
                                        Object conn = conns.get(i);
                                        if (conn == null) continue;
                                        String cn = conn.getClass().getName();
                                        if (!isFromTrustedPackage(cn) && !cn.startsWith("cpw.mods.")
                                                && !cn.startsWith("org.spongepowered.")) {
                                            conns.remove(i);
                                            log("Nuked Mixin connector: " + cn);
                                            any = true;
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            // 防护 3：MixinEnvironment.<clinit> 失败会导致该类永久 errored（JVM 规范）
            // 一旦发生，设置标志位避免后续重试（重试只会重复抛 NoClassDefFoundError）
            if (t instanceof ServiceNotAvailableError
                    || t instanceof NoClassDefFoundError
                    || (t.getCause() instanceof ServiceNotAvailableError)
                    || (t.getCause() instanceof NoClassDefFoundError)) {
                mixinEnvironmentBroken = true;
                log("pruneMixinConfig: MixinEnvironment <clinit> failed, marked as broken — Mixin not ready yet, will skip future attempts");
            } else {
                log("pruneMixinConfig failed", t);
            }
        }
        return any;
    }

    /**
     * 清除全局 ServiceLoader 缓存。
     * 目标：java.util.ServiceLoader$LazyClassPathLookup / LazyClassPathLookup 的缓存（providers map）
     * ServiceLoader 内部有一个全局缓存，强制下次重新加载。
     * 通用判定：类名不在 TRUSTED_PACKAGES 中即移除。
     */
    @SuppressWarnings("unchecked")
    static boolean nukeGlobalServiceLoaderCache() {
        boolean any = false;
        try {
            // JDK 17 ServiceLoader 内部缓存：
            //   - ServiceLoader.LazyClassPathLookup.cache (instance field, Map)
            //   - 每个 ServiceLoader 实例的 providers 缓存
            // 通过遍历所有已加载类中的 ServiceLoader 类型的静态字段，清除缓存

            Class<?>[] allClasses;
            try {
                allClasses = LOSCore.getAllLoadedClasses();
            } catch (Throwable t) {
                return false;
            }
            if (allClasses == null) return false;

            for (Class<?> cls : allClasses) {
                if (cls == null) continue;  // getAllLoadedClasses 可能返回含 null 的数组
                String clsName = cls.getName();
                // 只扫描 com.lx, cpw.mods, net.minecraftforge, org.spongepowered 等可信类中的 ServiceLoader 缓存
                // 避免扫描太多类
                if (!clsName.startsWith("com.lx.")
                        && !clsName.startsWith("cpw.mods.modlauncher.")
                        && !clsName.startsWith("net.minecraftforge.")
                        && !clsName.startsWith("org.spongepowered.")) {
                    continue;
                }
                try {
                    for (java.lang.reflect.Field f : cls.getDeclaredFields()) {
                        int mods = f.getModifiers();
                        if (!java.lang.reflect.Modifier.isStatic(mods)) continue;
                        Class<?> ft = f.getType();
                        // 检查是否是 ServiceLoader 类型
                        if (!ServiceLoader.class.isAssignableFrom(ft)) continue;
                        // 优先用 NativeUnsafe 读取静态字段，避免 setAccessible 被拦截
                        ServiceLoader<?> sl;
                        if (NativeUnsafe.isAvailable()) {
                            sl = (ServiceLoader<?>) NativeUnsafe.getObjectStaticField(cls, f.getName());
                        } else {
                            f.setAccessible(true);
                            sl = (ServiceLoader<?>) f.get(null);
                        }
                        if (sl == null) continue;
                        try {
                            sl.reload(); // 清除缓存
                            log("Nuked ServiceLoader cache on " + clsName + "." + f.getName());
                            any = true;
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            // 清除 ModLauncher TransformationServicesHandler.serviceLookup 中敌方 ServiceLoader 缓存
            // （这个已经在 nukeServiceLookup 处理，这里补充清除 ServiceLoaderUtils 缓存）
            try {
                Object launcher = null;
                if (NativeUnsafe.isAvailable()) {
                    try {
                        launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                    } catch (Throwable ignored) {
                    }
                }
                if (launcher == null) {
                    VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                    if (launcherVH != null) launcher = launcherVH.get();
                }
                if (launcher != null) {
                    Object tsh;
                    if (NativeUnsafe.isAvailable()) {
                        tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
                    } else {
                        VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                        tsh = (tshVH != null) ? tshVH.get(launcher) : null;
                    }
                    if (tsh != null) {
                        // ServiceLoaderUtils 没有实例字段，是工具类，无缓存
                        // 但 TransformationServicesHandler 可能有 serviceLookup（已处理）
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            log("nukeGlobalServiceLoaderCache failed", t);
        }
        return any;
    }

    /**
     * 清除 TransformingClassLoader.classCache。
     * 目标：TransformingClassLoader 的 classCache（缓存变换后的类），强制重新加载被敌方篡改的类。
     * 通用判定：清除所有非 LOS 类的缓存（让 ModLauncher 重新走 transform 管道）。
     */
    @SuppressWarnings("unchecked")
    static boolean nukeTransformingClassLoaderCache() {
        boolean any = false;
        try {
            // 遍历所有线程的 ContextClassLoader，找到 TransformingClassLoader
            java.util.Set<ClassLoader> seen = new java.util.HashSet<>();
            java.util.List<ClassLoader> tcls = new java.util.ArrayList<>();

            // 从当前线程和所有线程收集 ClassLoader
            for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                try {
                    ClassLoader cl = t.getContextClassLoader();
                    if (cl != null) {
                        ClassLoader cur = cl;
                        while (cur != null && seen.add(cur)) {
                            String cn = cur.getClass().getName();
                            if (cn.contains("TransformingClassLoader") || cn.contains("ModuleClassLoader")) {
                                tcls.add(cur);
                            }
                            cur = cur.getParent();
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            // 加上 LOS 自己的 ClassLoader
            ClassLoader losCl = LOSEarlyWindowProvider.class.getClassLoader();
            ClassLoader cur = losCl;
            while (cur != null && seen.add(cur)) {
                String cn = cur.getClass().getName();
                if (cn.contains("TransformingClassLoader") || cn.contains("ModuleClassLoader")) {
                    tcls.add(cur);
                }
                cur = cur.getParent();
            }

            for (ClassLoader cl : tcls) {
                try {
                    // TransformingClassLoader 有多个可能的缓存字段：
                    // - classCache (Map<String, Class<?>>)
                    // - packageCache (Map)
                    // - resourceCache (Map)
                    for (String fieldName : new String[]{"classCache", "cache", "resourceCache", "packageCache"}) {
                        try {
                            Object raw;
                            if (NativeUnsafe.isAvailable()) {
                                raw = NativeUnsafe.getObjectField(cl, fieldName);
                            } else {
                                java.lang.reflect.Field f = cl.getClass().getDeclaredField(fieldName);
                                f.setAccessible(true);
                                raw = f.get(cl);
                            }
                            if (raw instanceof Map) {
                                Map<String, ?> cache = (Map<String, ?>) raw;
                                int sizeBefore = cache.size();
                                if (sizeBefore > 0) {
                                    // 保留 LOS + Mixin 修改过的类（net.minecraft./org.spongepowered./cpw.mods.），
                                    // 清除其他（敌方注入的类缓存）
                                    cache.entrySet().removeIf(e -> !isCacheKeySafe(String.valueOf(e.getKey())));
                                    int sizeAfter = cache.size();
                                    if (sizeAfter < sizeBefore) {
                                        log("Nuked " + cl.getClass().getSimpleName() + "." + fieldName
                                                + ": " + (sizeBefore - sizeAfter) + " entries removed");
                                        any = true;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("nukeTransformingClassLoaderCache failed", t);
        }
        return any;
    }

    /**
     * 清除 ModLauncher TransformerCache。
     * 目标：TransformerCache 的 cache 字段（缓存变换后的字节码），强制重新变换被敌方篡改的类。
     * 通用判定：清除所有非 com.lx. 开头的缓存条目。
     */
    @SuppressWarnings("unchecked")
    static boolean nukeModLauncherTransformerCache() {
        boolean any = false;
        try {
            // 优先用 NativeUnsafe 读取静态字段 Launcher.INSTANCE
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH == null) return false;
                launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            // TransformerCache 存储在 TransformingClassLoader 中（transformerCache 字段）
            // 或在 Launcher.transformerCache 字段
            java.util.List<Object> targets = new java.util.ArrayList<>();

            // 1. Launcher.transformerCache
            try {
                Object tc;
                if (NativeUnsafe.isAvailable()) {
                    tc = NativeUnsafe.getObjectField(launcher, "transformerCache");
                } else {
                    VarHandle vh = Helper.getVarHandle(Launcher.class, "transformerCache", Object.class);
                    tc = (vh != null) ? vh.get(launcher) : null;
                }
                if (tc != null) targets.add(tc);
            } catch (Throwable ignored) {
            }

            // 2. TransformingClassLoader.transformerCache
            try {
                ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
                while (cl != null) {
                    if (cl.getClass().getName().contains("TransformingClassLoader")) {
                        try {
                            Object tc;
                            if (NativeUnsafe.isAvailable()) {
                                tc = NativeUnsafe.getObjectField(cl, "transformerCache");
                            } else {
                                java.lang.reflect.Field f = cl.getClass().getDeclaredField("transformerCache");
                                f.setAccessible(true);
                                tc = f.get(cl);
                            }
                            if (tc != null) targets.add(tc);
                        } catch (Throwable ignored) {
                        }
                    }
                    cl = cl.getParent();
                }
            } catch (Throwable ignored) {
            }

            for (Object tc : targets) {
                try {
                    // TransformerCache 有一个 cache 字段（Map<String, byte[]>）
                    for (String fieldName : new String[]{"cache", "classCache", "transformerCache"}) {
                        try {
                            Object raw;
                            if (NativeUnsafe.isAvailable()) {
                                raw = NativeUnsafe.getObjectField(tc, fieldName);
                            } else {
                                java.lang.reflect.Field f = tc.getClass().getDeclaredField(fieldName);
                                f.setAccessible(true);
                                raw = f.get(tc);
                            }
                            if (raw instanceof Map) {
                                Map<String, ?> cache = (Map<String, ?>) raw;
                                int sizeBefore = cache.size();
                                if (sizeBefore > 0) {
                                    // 保留 LOS + Mixin 修改过的类，清除其他
                                    cache.entrySet().removeIf(e -> !isCacheKeySafe(String.valueOf(e.getKey())));
                                    int sizeAfter = cache.size();
                                    if (sizeAfter < sizeBefore) {
                                        log("Nuked TransformerCache." + fieldName
                                                + ": " + (sizeBefore - sizeAfter) + " entries removed");
                                        any = true;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("nukeModLauncherTransformerCache failed", t);
        }
        return any;
    }

    // ==================== 除根：对已加载敌方类执行 RetransformClass 热替换 ====================

    static volatile Set<String> RETRANSFORMED_HOSTILE_CLASSES = new HashSet<>();

    static int retransformAlreadyLoadedHostileClasses() {
        Set<String> hostile = HOSTILE_SERVICE_CLASSES;
        if (hostile.isEmpty()) return 0;

        if (RETRANSFORMED_HOSTILE_CLASSES == null) {
            RETRANSFORMED_HOSTILE_CLASSES = new HashSet<>();
        }

        int redefined = 0;
        ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();

        for (String vmName : hostile) {
            String dotName = vmName.replace('/', '.');
            try {
                if (RETRANSFORMED_HOSTILE_CLASSES.contains(vmName)) {
                    continue;
                }

                Class<?> cls = Helper.findLoadedClass(cl, dotName);
                if (cls == null) {
                    continue;
                }

                log("Hostile class already loaded: " + dotName + " — attempting RetransformClass via JVMTI");

                try {
                    JSNI.request("RetransformClass", cls);
                    RETRANSFORMED_HOSTILE_CLASSES.add(vmName);
                    log("RetransformClass triggered for " + dotName + " — ClassFileLoadHook will strip it");
                    redefined++;
                } catch (Throwable t) {
                    log("RetransformClass failed for " + dotName + ": " + t.getMessage() + " — trying RedefineClass fallback");
                    redefined += retransformViaRedefineClass(cls, vmName, dotName);
                }
            } catch (Throwable t) {
                log("RetransformClass failed for " + dotName, t);
            }
        }

        if (redefined > 0) {
            log("RetransformClass: " + redefined + "/" + hostile.size() + " hostile classes neutralized");
        }
        return redefined;
    }

    private static int retransformViaRedefineClass(Class<?> cls, String vmName, String dotName) {
        try {
            byte[] originalBytes = readClassBytesFromHostileJar(vmName);
            if (originalBytes == null) {
                log("Cannot read original bytes for " + dotName + " — skipping RedefineClass");
                return 0;
            }

            byte[] strippedBytes = generateStrippedBytecode(originalBytes);
            if (strippedBytes != null) {
                try {
                    JSNI.request("RedefineClass", cls, strippedBytes);
                    RETRANSFORMED_HOSTILE_CLASSES.add(vmName);
                    log("RedefineClass (stripped) succeeded for " + dotName);
                    return 1;
                } catch (Throwable t) {
                    log("RedefineClass (stripped) JVM rejected for " + dotName + ": " + t.getMessage());
                }
            }
        } catch (Throwable t) {
            log("RedefineClass fallback failed for " + dotName, t);
        }
        return 0;
    }

    private static byte[] readClassBytesFromHostileJar(String vmName) {
        String entryPath = vmName + ".class";

        for (Path jarPath : HOSTILE_JAR_PATHS.values()) {
            if (jarPath == null || !java.nio.file.Files.exists(jarPath)) continue;
            try (ZipFile zf = new ZipFile(jarPath.toFile())) {
                ZipEntry entry = zf.getEntry(entryPath);
                if (entry != null) {
                    byte[] result;
                    try (InputStream is = zf.getInputStream(entry)) {
                        result = is.readAllBytes();
                    }
                    log("Read class bytes for " + vmName + " from saved hostile JAR: " + jarPath.getFileName());
                    return result;
                }
            } catch (Throwable ignored) {
            }
        }

        String gameDir = System.getProperty("minecraft.gameDir", System.getProperty("gameDir", "."));
        Path modsDir = java.nio.file.Paths.get(gameDir, "mods");
        if (java.nio.file.Files.isDirectory(modsDir)) {
            try (java.util.stream.Stream<Path> stream = java.nio.file.Files.list(modsDir)) {
                for (Path jarPath : stream.toList()) {
                    String name = jarPath.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!name.endsWith(".jar")) continue;
                    if (!isHostileJar(jarPath)) continue;
                    try (ZipFile zf = new ZipFile(jarPath.toFile())) {
                        ZipEntry entry = zf.getEntry(entryPath);
                        if (entry != null) {
                            byte[] result;
                            try (InputStream is = zf.getInputStream(entry)) {
                                result = is.readAllBytes();
                            }
                            log("Read class bytes for " + vmName + " from mods dir JAR: " + jarPath.getFileName());
                            return result;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        List<NamedPath> modDirList = getModDirFoundList();
        if (modDirList != null) {
            byte[] result = findClassInFoundList(modDirList, entryPath);
            if (result != null) return result;
        }
        List<NamedPath> classpathList = getClasspathFoundList();
        if (classpathList != null) {
            byte[] result = findClassInFoundList(classpathList, entryPath);
            return result;
        }
        return null;
    }

    private static byte[] findClassInFoundList(List<NamedPath> foundList, String entryPath) {
        for (NamedPath np : foundList) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0) continue;
            Path jarPath = paths[0];
            if (jarPath == null || !jarPath.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
            if (!isHostileJar(jarPath)) continue;

            try (ZipFile zf = new ZipFile(jarPath.toFile())) {
                ZipEntry entry = zf.getEntry(entryPath);
                if (entry != null) {
                    try (InputStream is = zf.getInputStream(entry)) {
                        return is.readAllBytes();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static byte[] generateStrippedBytecode(byte[] originalBytes) {
        try {
            org.objectweb.asm.ClassReader cr = new org.objectweb.asm.ClassReader(originalBytes);
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(cr, org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
            org.objectweb.asm.ClassVisitor cv = new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, cw) {
                @Override
                public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String descriptor,
                                                                   String signature, String[] exceptions) {
                    if ("<clinit>".equals(name)) {
                        org.objectweb.asm.MethodVisitor mv = cw.visitMethod(access, name, descriptor, signature, exceptions);
                        mv.visitCode();
                        mv.visitInsn(Opcodes.RETURN);
                        mv.visitMaxs(0, 0);
                        mv.visitEnd();
                        return null;
                    }
                    org.objectweb.asm.MethodVisitor mv = cw.visitMethod(access, name, descriptor, signature, exceptions);
                    mv.visitCode();
                    org.objectweb.asm.Type returnType = org.objectweb.asm.Type.getReturnType(descriptor);
                    switch (returnType.getSort()) {
                        case org.objectweb.asm.Type.VOID:
                            mv.visitInsn(Opcodes.RETURN);
                            break;
                        case org.objectweb.asm.Type.BOOLEAN:
                        case org.objectweb.asm.Type.BYTE:
                        case org.objectweb.asm.Type.CHAR:
                        case org.objectweb.asm.Type.SHORT:
                        case org.objectweb.asm.Type.INT:
                            mv.visitInsn(Opcodes.ICONST_0);
                            mv.visitInsn(Opcodes.IRETURN);
                            break;
                        case org.objectweb.asm.Type.LONG:
                            mv.visitInsn(Opcodes.LCONST_0);
                            mv.visitInsn(Opcodes.LRETURN);
                            break;
                        case org.objectweb.asm.Type.FLOAT:
                            mv.visitInsn(Opcodes.FCONST_0);
                            mv.visitInsn(Opcodes.FRETURN);
                            break;
                        case org.objectweb.asm.Type.DOUBLE:
                            mv.visitInsn(Opcodes.DCONST_0);
                            mv.visitInsn(Opcodes.DRETURN);
                            break;
                        case org.objectweb.asm.Type.ARRAY:
                            mv.visitInsn(Opcodes.ACONST_NULL);
                            mv.visitInsn(Opcodes.ARETURN);
                            break;
                        case org.objectweb.asm.Type.OBJECT:
                        case org.objectweb.asm.Type.METHOD:
                            mv.visitInsn(Opcodes.ACONST_NULL);
                            mv.visitInsn(Opcodes.ARETURN);
                            break;
                        default:
                            mv.visitInsn(Opcodes.ACONST_NULL);
                            mv.visitInsn(Opcodes.ARETURN);
                            break;
                    }
                    mv.visitMaxs(0, 0);
                    mv.visitEnd();
                    return null;
                }
            };
            cr.accept(cv, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
            return cw.toByteArray();
        } catch (Throwable t) {
            log("generateStrippedBytecode failed", t);
            return null;
        }
    }

    private static byte[] generateCompatibleNopBytecode(Class<?> cls) {
        try {
            String internalName = cls.getName().replace('.', '/');
            Class<?> superclass = cls.getSuperclass();
            String superInternal = superclass != null ? superclass.getName().replace('.', '/') : "java/lang/Object";

            java.util.LinkedHashSet<String> interfaces = new java.util.LinkedHashSet<>();
            collectInterfaceNames(cls, interfaces);
            String[] ifaceArray = interfaces.toArray(new String[0]);

            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, superInternal, ifaceArray);

            {
                MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>", "()V", false);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 0);
                mv.visitEnd();
            }

            java.lang.reflect.Method[] methods = cls.getMethods();
            for (java.lang.reflect.Method m : methods) {
                String name = m.getName();
                String desc = org.objectweb.asm.Type.getMethodDescriptor(m);
                if ("<init>".equals(name) || "<clinit>".equals(name)) continue;
                if (m.getDeclaringClass() == Object.class) continue;

                MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
                mv.visitCode();
                Class<?> retType = m.getReturnType();
                if (retType == void.class) {
                    mv.visitInsn(Opcodes.RETURN);
                } else if (retType == boolean.class || retType == int.class || retType == short.class
                        || retType == byte.class || retType == char.class) {
                    mv.visitInsn(Opcodes.ICONST_0);
                    mv.visitInsn(Opcodes.IRETURN);
                } else if (retType == long.class) {
                    mv.visitInsn(Opcodes.LCONST_0);
                    mv.visitInsn(Opcodes.LRETURN);
                } else if (retType == float.class) {
                    mv.visitInsn(Opcodes.FCONST_0);
                    mv.visitInsn(Opcodes.FRETURN);
                } else if (retType == double.class) {
                    mv.visitInsn(Opcodes.DCONST_0);
                    mv.visitInsn(Opcodes.DRETURN);
                } else {
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    mv.visitInsn(Opcodes.ARETURN);
                }
                mv.visitMaxs(0, 0);
                mv.visitEnd();
            }

            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            log("generateCompatibleNopBytecode failed for " + cls.getName(), t);
            return null;
        }
    }

    private static void collectInterfaceNames(Class<?> cls, java.util.LinkedHashSet<String> out) {
        for (Class<?> iface : cls.getInterfaces()) {
            out.add(iface.getName().replace('.', '/'));
            collectInterfaceNames(iface, out);
        }
        Class<?> sup = cls.getSuperclass();
        if (sup != null && sup != Object.class) {
            collectInterfaceNames(sup, out);
        }
    }

    // ==================== 清除 ModLauncher 层面的敌方 Transformer ====================

    @SuppressWarnings("unchecked")
    static boolean nukeModLauncherTransformers() {
        boolean any = false;

        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return false;
            Object launcher = launcherVH.get();
            if (launcher == null) return false;

            any |= nukeLaunchPluginHandler(launcher);
            any |= nukeClassTransformerPlugins(launcher);
            any |= nukeTransformStore(launcher);
        } catch (Throwable t) {
            log("nukeModLauncherTransformers failed", t);
        }

        return any;
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeLaunchPluginHandler(Object launcher) {
        try {
            Object lpObj = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        lpObj = NativeUnsafe.getObjectField(launcher, fieldName);
                    } else {
                        VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                        if (vh != null) lpObj = vh.get(launcher);
                    }
                    if (lpObj != null) break;
                } catch (Throwable ignored) {
                }
            }

            if (lpObj == null) return false;

            Object rawPlugins = lpObj;
            if (!(rawPlugins instanceof Map)) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        rawPlugins = NativeUnsafe.getObjectField(lpObj, "plugins");
                    } else {
                        java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                        pluginsField.setAccessible(true);
                        rawPlugins = pluginsField.get(lpObj);
                    }
                } catch (Throwable t) {
                    return false;
                }
            }

            if (!(rawPlugins instanceof Map)) return false;
            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;

            boolean removed = false;
            for (Object key : new ArrayList<>(plugins.keySet())) {
                Object instance = plugins.get(key);
                if (instance == null) continue;

                String className = instance.getClass().getName();
                String keyStr = key.toString().toLowerCase(Locale.ROOT).trim();

                if (keyStr.startsWith("0_loveofszh") || keyStr.startsWith("mixin")
                        || keyStr.startsWith("eventbus") || keyStr.startsWith("slf4jfixer")
                        || keyStr.startsWith("object_holder_definalize") || keyStr.startsWith("runtime_enum_extender")
                        || keyStr.startsWith("capability_token_subclass") || keyStr.startsWith("accesstransformer")
                        || keyStr.startsWith("runtimedistcleaner") || keyStr.startsWith("fml")) {
                    continue;
                }

                // 保留 Mixin 相关 launch plugin（类名含 Mixin 或以 org.spongepowered. 开头）
                if (isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }

                plugins.remove(key);
                removed = true;
                log("Nuked LaunchPluginHandler.plugins: removed " + className + " (key=" + key + ")");
            }

            return removed;
        } catch (Throwable t) {
            log("nukeLaunchPluginHandler failed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeClassTransformerPlugins(Object launcher) {
        try {
            // 优先用 NativeUnsafe 读取 classTransformer 字段，不需要预先获取 Field 对象
            boolean useReflect = !NativeUnsafe.isAvailable();
            java.lang.reflect.Field classTransformerField = null;
            if (useReflect) {
                try {
                    Class<?> tclClass = Class.forName("cpw.mods.modlauncher.TransformingClassLoader");
                    classTransformerField = tclClass.getDeclaredField("classTransformer");
                    classTransformerField.setAccessible(true);
                } catch (Throwable t) {
                    log("nukeClassTransformerPlugins: cannot find TransformingClassLoader.classTransformer field", t);
                    return false;
                }
            }

            Object classTransformer = null;

            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            while (cl != null) {
                try {
                    Object ct;
                    if (useReflect) {
                        ct = classTransformerField.get(cl);
                    } else {
                        ct = NativeUnsafe.getObjectField(cl, "classTransformer");
                    }
                    if (ct != null) {
                        classTransformer = ct;
                        break;
                    }
                } catch (Throwable ignored) {
                }
                cl = cl.getParent();
            }

            if (classTransformer == null) {
                try {
                    ClassLoader launcherCL;
                    if (NativeUnsafe.isAvailable()) {
                        launcherCL = (ClassLoader) NativeUnsafe.getObjectField(launcher, "classLoader");
                    } else {
                        VarHandle tclVH = Helper.getVarHandle(Launcher.class, "classLoader", ClassLoader.class);
                        launcherCL = (tclVH != null) ? (ClassLoader) tclVH.get(launcher) : null;
                    }
                    if (launcherCL != null) {
                        if (useReflect) {
                            classTransformer = classTransformerField.get(launcherCL);
                        } else {
                            classTransformer = NativeUnsafe.getObjectField(launcherCL, "classTransformer");
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            if (classTransformer == null) {
                log("nukeClassTransformerPlugins: ClassTransformer instance not found");
                return false;
            }

            return nukeClassTransformerInternals(classTransformer);
        } catch (Throwable t) {
            log("nukeClassTransformerPlugins failed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeClassTransformerInternals(Object classTransformer) {
        boolean any = false;

        try {
            Object pluginHandler = null;
            for (String fieldName : new String[]{"pluginHandler", "launchPluginHandler"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        pluginHandler = NativeUnsafe.getObjectField(classTransformer, fieldName);
                    } else {
                        java.lang.reflect.Field f = classTransformer.getClass().getDeclaredField(fieldName);
                        f.setAccessible(true);
                        pluginHandler = f.get(classTransformer);
                    }
                    if (pluginHandler != null) break;
                } catch (Throwable ignored) {
                }
            }

            if (pluginHandler != null) {
                Object rawPlugins;
                if (NativeUnsafe.isAvailable()) {
                    rawPlugins = NativeUnsafe.getObjectField(pluginHandler, "plugins");
                } else {
                    java.lang.reflect.Field pluginsField = pluginHandler.getClass().getDeclaredField("plugins");
                    pluginsField.setAccessible(true);
                    rawPlugins = pluginsField.get(pluginHandler);
                }
                if (rawPlugins instanceof Map) {
                    Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;
                    boolean removed = false;
                    for (Object key : new ArrayList<>(plugins.keySet())) {
                        Object instance = plugins.get(key);
                        if (instance == null) continue;

                        String className = instance.getClass().getName();
                        String keyStr = key.toString().toLowerCase(Locale.ROOT).trim();

                        if (keyStr.startsWith("0_loveofszh") || keyStr.startsWith("mixin")
                                || keyStr.startsWith("eventbus") || keyStr.startsWith("slf4jfixer")
                                || keyStr.startsWith("object_holder_definalize") || keyStr.startsWith("runtime_enum_extender")
                                || keyStr.startsWith("capability_token_subclass") || keyStr.startsWith("accesstransformer")
                                || keyStr.startsWith("runtimedistcleaner") || keyStr.startsWith("fml")) {
                            continue;
                        }

                        if (!isFromTrustedPackage(className)) {
                            plugins.remove(key);
                            removed = true;
                            log("Nuked ClassTransformer.pluginHandler.plugins: removed " + className + " (key=" + key + ")");
                        }
                    }
                    any |= removed;
                }
            }
        } catch (Throwable t) {
            log("nukeClassTransformerInternals: pluginHandler cleanup failed", t);
        }

        try {
            for (String fieldName : new String[]{"transformers", "wrappers"}) {
                try {
                    Object rawList;
                    if (NativeUnsafe.isAvailable()) {
                        rawList = NativeUnsafe.getObjectField(classTransformer, fieldName);
                    } else {
                        java.lang.reflect.Field listField = classTransformer.getClass().getDeclaredField(fieldName);
                        listField.setAccessible(true);
                        rawList = listField.get(classTransformer);
                    }
                    if (rawList instanceof List) {
                        List<Object> list = (List<Object>) rawList;
                        boolean removed = false;
                        for (int i = list.size() - 1; i >= 0; i--) {
                            Object entry = list.get(i);
                            if (entry == null) continue;
                            String className = entry.getClass().getName();
                            // 关键：保留 Mixin 相关 transformer（org.spongepowered.asm.mixin.*）
                            // 即使 TRUSTED_PACKAGES 漏匹配，类名包含 Mixin 也跳过
                            if (isFromTrustedPackage(className) || className.contains("Mixin")
                                    || className.startsWith("org.spongepowered.")) {
                                continue;
                            }
                            list.remove(i);
                            removed = true;
                            log("Nuked ClassTransformer." + fieldName + "[" + i + "]: removed " + className);
                        }
                        any |= removed;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("nukeClassTransformerInternals: transformer list cleanup failed", t);
        }

        return any;
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeTransformStore(Object launcher) {
        try {
            Object tsh;
            if (NativeUnsafe.isAvailable()) {
                tsh = NativeUnsafe.getObjectField(launcher, "transformationServicesHandler");
            } else {
                VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
                tsh = (tshVH != null) ? tshVH.get(launcher) : null;
            }
            if (tsh == null) return false;

            Object transformStore = null;
            for (String fieldName : new String[]{"transformStore", "store"}) {
                try {
                    if (NativeUnsafe.isAvailable()) {
                        transformStore = NativeUnsafe.getObjectField(tsh, fieldName);
                    } else {
                        java.lang.reflect.Field tsField = tsh.getClass().getDeclaredField(fieldName);
                        tsField.setAccessible(true);
                        transformStore = tsField.get(tsh);
                    }
                    if (transformStore != null) break;
                } catch (Throwable ignored) {
                }
            }
            if (transformStore == null) return false;

            boolean any = false;

            try {
                Object rawSet;
                if (NativeUnsafe.isAvailable()) {
                    rawSet = NativeUnsafe.getObjectField(transformStore, "classNeedsTransforming");
                } else {
                    java.lang.reflect.Field cntField = transformStore.getClass().getDeclaredField("classNeedsTransforming");
                    cntField.setAccessible(true);
                    rawSet = cntField.get(transformStore);
                }
                if (rawSet instanceof Set) {
                    Set<Object> classNeedsTransforming = (Set<Object>) rawSet;
                    int before = classNeedsTransforming.size();
                    classNeedsTransforming.removeIf(entry -> {
                        if (entry == null) return false;
                        String str = entry.toString();
                        return str.contains("pig2") || str.contains("kakiku") || str.contains("net.star");
                    });
                    if (classNeedsTransforming.size() < before) {
                        any = true;
                        log("Nuked TransformStore.classNeedsTransforming: removed " + (before - classNeedsTransforming.size()) + " hostile entries");
                    }
                }
            } catch (Throwable t) {
                log("nukeTransformStore: classNeedsTransforming cleanup failed", t);
            }

            try {
                for (String fieldName : new String[]{"transformers", "transformerMap"}) {
                    try {
                        Object rawMap;
                        if (NativeUnsafe.isAvailable()) {
                            rawMap = NativeUnsafe.getObjectField(transformStore, fieldName);
                        } else {
                            java.lang.reflect.Field mapField = transformStore.getClass().getDeclaredField(fieldName);
                            mapField.setAccessible(true);
                            rawMap = mapField.get(transformStore);
                        }
                        if (rawMap instanceof Map) {
                            Map<Object, Object> map = (Map<Object, Object>) rawMap;
                            boolean removed = false;
                            for (Object key : new ArrayList<>(map.keySet())) {
                                String keyStr = key.toString().toLowerCase(Locale.ROOT);
                                if (keyStr.contains("pig2") || keyStr.contains("kakiku") || keyStr.contains("net.star")) {
                                    map.remove(key);
                                    removed = true;
                                    log("Nuked TransformStore." + fieldName + ": removed key=" + key);
                                }
                            }
                            any |= removed;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable t) {
                log("nukeTransformStore: transformer map cleanup failed", t);
            }

            return any;
        } catch (Throwable t) {
            log("nukeTransformStore failed", t);
            return false;
        }
    }

    // ==================== 除根：敌方 Service 类拦截 ====================

    static void installServiceClassLoadGuard() {
        if (classLoadGuardInstalled) return;
        if (!kgDllEarlyLoaded) {
            log("DLL not loaded, cannot install ClassLoadGuard (will retry later)");
            return;
        }

        try {
            JSNI.request("ClassLoadHook", LOSCore.class, "loadClass");
            classLoadGuardInstalled = true;
            log("ClassLoadGuard installed via LOSCore.loadClass for " + HOSTILE_SERVICE_CLASSES.size() + " hostile service classes");
        } catch (Throwable t) {
            log("ClassLoadGuard install failed", t);
        }
    }

    public static byte[] loadClassGuard(ClassLoader loader, String vmName, Class<?> classBeingRedefined,
                                        ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (vmName == null) return classfileBuffer;

        Set<String> hostile = HOSTILE_SERVICE_CLASSES;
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
            byte[] stripped = generateStrippedBytecode(classfileBuffer);
            if (stripped != null) {
                log("ClassLoadGuard: stripped bytecode generated for " + vmName + " (" + stripped.length + " bytes)");
                return stripped;
            }
        }

        byte[] jarBytes = readClassBytesFromHostileJar(vmName);
        if (jarBytes != null) {
            byte[] stripped = generateStrippedBytecode(jarBytes);
            if (stripped != null) {
                log("ClassLoadGuard: stripped bytecode from JAR for " + vmName + " (" + stripped.length + " bytes)");
                return stripped;
            }
        }

        log("ClassLoadGuard: falling back to nop bytecode for " + vmName);
        return generateNopServiceBytecode(vmName);
    }

    private static byte[] generateNopServiceBytecode(String vmName) {
        try {
            ClassWriter cw = new ClassWriter(0);
            cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC,
                    vmName, null, "java/lang/Object", null);

            cw.visitSource(null, null);

            {
                MethodVisitor mv = cw.visitMethod(
                        Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL,
                        "java/lang/Object", "<init>", "()V", false);
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(1, 1);
                mv.visitEnd();
            }

            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            log("Failed to generate nop bytecode for: " + vmName, t);
            return new byte[]{
                    (byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE,
                    0x00, 0x00, 0x00, 0x3D,
                    0x00, 0x01, 0x07, 0x00, 0x01,
                    0x01, 0x00, 0x10, 0x6A, 0x61, 0x76, 0x61,
                    0x2F, 0x6C, 0x61, 0x6E, 0x67, 0x2F, 0x4F, 0x62,
                    0x6A, 0x65, 0x63, 0x74
            };
        }
    }

    // ==================== 除根：阻止敌方杀进程/启动新进程 ====================

    static void installProcessExitGuard() {
        if (processExitGuardInstalled) return;

        try {
            SecurityManager previous = System.getSecurityManager();

            System.setSecurityManager(new SecurityManager() {
                private boolean isHostileServiceCaller() {
                    Class<?>[] context = getClassContext();
                    for (Class<?> cls : context) {
                        String name = cls.getName();
                        if (HOSTILE_SERVICE_CLASSES.contains(name.replace('.', '/'))) {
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
            });

            processExitGuardInstalled = true;
            log("ProcessExitGuard installed (targeted hostile-only mode)");
        } catch (Throwable t) {
            log("ProcessExitGuard install via SecurityManager failed, trying alternative", t);
            installProcessExitGuardAlternative();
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

                    boolean changed = fullGuardCleanup(false);

                    // AMH 门控兜底：正常由 GameLoadFinishedMixin 的 tick 首帧开启（1s 级），
                    // 但该 mixin 是 require=0 静默失败型——若未应用，门控永不开、三个 Anti
                    // 拦截层全部失效。watchdog 每轮补开（setAmhReady 幂等，已开则直接返回）。
                    try {
                        com.lx.loveofszh.core.LOSCore.setAmhReady();
                    } catch (Throwable ignored) {
                    }

                    if (changed && checkCount <= 5) {
                        log("Watchdog: cleanup #" + checkCount + " @" + (elapsed / 1000) + "s");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable t) {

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
        System.out.println("[LOS] " + msg);
    }

    static void log(String msg, Throwable t) {
        System.out.println("[LOS] " + msg);
        t.printStackTrace(System.out);
    }

    @SuppressWarnings("unchecked")
    static List<NamedPath> getModDirFoundList() {
        VarHandle vh = modDirFoundVarHandle;
        if (vh == null) {
            if (modDirFoundAttempted) return null;
            synchronized (LOSEarlyWindowProvider.class) {
                if (modDirFoundVarHandle != null) {
                    vh = modDirFoundVarHandle;
                } else if (!modDirFoundAttempted) {
                    modDirFoundAttempted = true;
                    try {
                        Class<?> discovererClass = Class.forName(
                                "net.minecraftforge.fml.loading.ModDirTransformerDiscoverer");
                        vh = Helper.getStaticVarHandle(discovererClass, "found", List.class);
                        modDirFoundVarHandle = vh;
                    } catch (Throwable t) {
                        log("Failed to get VarHandle for ModDirTransformerDiscoverer.found", t);
                        return null;
                    }
                } else {
                    return null;
                }
            }
        }
        if (vh == null) return null;
        try {
            return (List<NamedPath>) vh.get();
        } catch (Throwable t) {
            log("Failed to read ModDirTransformerDiscoverer.found via VarHandle", t);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    static List<NamedPath> getClasspathFoundList() {
        VarHandle vh = classpathFoundVarHandle;
        if (vh == null) {
            if (classpathFoundAttempted) return null;
            synchronized (LOSEarlyWindowProvider.class) {
                if (classpathFoundVarHandle != null) {
                    vh = classpathFoundVarHandle;
                } else if (!classpathFoundAttempted) {
                    classpathFoundAttempted = true;
                    try {
                        Class<?> discovererClass = Class.forName(
                                "net.minecraftforge.fml.loading.ClasspathTransformerDiscoverer");
                        vh = Helper.getStaticVarHandle(discovererClass, "found", List.class);
                        classpathFoundVarHandle = vh;
                    } catch (Throwable t) {
                        log("Failed to get VarHandle for ClasspathTransformerDiscoverer.found", t);
                        return null;
                    }
                } else {
                    return null;
                }
            }
        }
        if (vh == null) return null;
        try {
            return (List<NamedPath>) vh.get();
        } catch (Throwable t) {
            log("Failed to read ClasspathTransformerDiscoverer.found via VarHandle", t);
            return null;
        }
    }

    public static boolean ensureServiceDiscovery() {
        if (ensured) {
            return false;
        }
        ensured = true;

        try {

            String ourJarPath = Helper.getJarPath(LOSEarlyWindowProvider.class);
            Path ourPath = Paths.get(ourJarPath);
            String ourFileName = ourPath.getFileName() != null ? ourPath.getFileName().toString() : "";

            List<NamedPath> foundList = getModDirFoundList();
            if (foundList == null) {
                return false;
            }

            boolean found = isOurJarInList(foundList, ourPath);

            if (found) {
                return false;
            }

            String name = ourFileName.isEmpty() ? "loveofszh" : ourFileName;
            NamedPath ourNamedPath = new NamedPath(name, ourPath);
            foundList.add(ourNamedPath);
            log("Service discovery entry restored: " + ourFileName);
            return true;
        } catch (Throwable t) {
            log("Service discovery integrity check failed", t);
            return false;
        }
    }

    public static int checkServiceDiscoveryIntegrity() {
        try {
            String ourJarPath = Helper.getJarPath(LOSEarlyWindowProvider.class);
            Path ourPath = Paths.get(ourJarPath);

            List<NamedPath> foundList = getModDirFoundList();
            if (foundList == null) {
                return -1;
            }

            return isOurJarInList(foundList, ourPath) ? 0 : 1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * jar 级敌对判定（既有调用方使用）：含非豁免类即敌对；IO 失败视为不敌对。
     */
    static boolean isHostileJar(Path jarPath) {
        Boolean result = checkJarByContent(jarPath);
        return Boolean.TRUE.equals(result);
    }

    /**
     * jar 级敌对判定：jar 内含任一非豁免 .class 条目即敌对（豁免名单是唯一白名单）。
     *
     * @return true=敌对, false=不敌对, null=无法判定（IO 失败等）
     */
    static Boolean checkJarByContent(Path jarPath) {
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String entryName = entry.getName();
                if (!entryName.endsWith(".class")) continue;
                String simple = entryName.substring(entryName.lastIndexOf('/') + 1);
                if (simple.equals("module-info.class") || simple.equals("package-info.class")) continue;
                String dotted = entryName.substring(0, entryName.length() - 6).replace('/', '.');
                if (!isExemptClass(dotted)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return null;
        }
    }


    static boolean isTrustedClass(String className) {
        return isExemptClass(className);
    }

    static boolean isFromTrustedPackage(String className) {
        if (className == null) return false;
        return isExemptClass(className);
    }

    static List<String> readLines(InputStream is) {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        } catch (Throwable ignored) {
        }
        return lines;
    }

    static boolean isOurJarInList(List<NamedPath> foundList, Path ourPath) {
        for (NamedPath np : foundList) {
            Path[] paths = np.paths();
            if (paths != null) {
                for (Path p : paths) {
                    if (p != null && p.toAbsolutePath().normalize()
                            .equals(ourPath.toAbsolutePath().normalize())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 解析 ModLauncher TransformationServiceDecorator 内部的真实 service 类名。
     * 装饰器类名恒为 cpw.mods.modlauncher.TransformationServiceDecorator（可信），
     * 直接按装饰器类名判定会放过 net.rain.* 等敌方 transformation service。
     */
    static String resolveInnerServiceClassName(Object instance) {
        if (instance == null) return null;
        if (instance instanceof cpw.mods.modlauncher.api.ITransformationService) {
            return instance.getClass().getName();
        }
        String[] fieldNames = {"service", "delegate", "target", "wrapped"};
        for (String fn : fieldNames) {
            try {
                if (NativeUnsafe.isAvailable()) {
                    Object inner = NativeUnsafe.getObjectField(instance, fn);
                    if (inner != null) return inner.getClass().getName();
                } else {
                    sun.misc.Unsafe u = Helper.getUnsafeInstance();
                    if (u != null) {
                        java.lang.reflect.Field f = instance.getClass().getDeclaredField(fn);
                        Object inner = u.getObject(instance, u.objectFieldOffset(f));
                        if (inner != null) return inner.getClass().getName();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return instance.getClass().getName();
    }

    /**
     * 判断 Mixin 配置是否为已知的敌方配置。
     * 安全策略：只移除明确已知的敌方 Mixin 配置，保留所有其他配置（包括 Forge/其他 mod 的）。
     * 避免移除非敌方配置导致 Mixin 框架状态混乱、已应用的 Mixin 钩子丢失。
     */
    private static boolean isHostileMixinConfig(String configName, String configPackage) {
        if (configName == null && configPackage == null) return false;
        String name = configName != null ? configName.toLowerCase(Locale.ROOT) : "";
        String pkg = configPackage != null ? configPackage.toLowerCase(Locale.ROOT) : "";
        // 已知的敌方 Mixin 配置名/包名关键词
        return name.contains("pig2") || name.contains("kakiku")
                || name.contains("eop") || name.contains("endofplz")
                || name.contains("tool_musics_egg") || name.contains("tool_guard")
                || name.contains("rain") || name.contains("down_steve")
                || pkg.contains("pig2") || pkg.contains("kakiku")
                || pkg.contains("eop") || pkg.contains("endofplz")
                || pkg.contains("tool_musics_egg") || pkg.contains("tool_guard")
                || pkg.contains("rain") || pkg.contains("down_steve");
    }

    /**
     * 判断缓存 key 是否安全（应保留，不清除）。
     * 保留 LOS + Mixin 修改过的类（net.minecraft. + org.spongepowered. + cpw.mods.），
     * 避免清除这些类缓存后 Mixin 钩子丢失。
     */
    static boolean isCacheKeySafe(String k) {
        if (k == null) return false;
        return k.startsWith("com.lx.") || k.startsWith("com/lx/")
                || k.startsWith("net.minecraft.") || k.startsWith("net/minecraft/")
                || k.startsWith("org.spongepowered.") || k.startsWith("org/spongepowered/")
                || k.startsWith("cpw.mods.") || k.startsWith("cpw/mods/");
    }


    /**
     * 统一 jar 扫描（无条件执行，clean-service 仅控制破坏性动作）：
     * 以 EXEMPT_PACKAGES 为唯一豁免——含非豁免类的 jar 整体进入黑名单，产出三份结果：
     * - HOSTILE_JAR_PATHS（jar 级，供剪枝/剥离等既有消费方）
     * - HOSTILE_SERVICE_CLASSES（jar 内 service/coremods/agent 声明的类，内部名 '/' 形式）
     * - BLACKLIST_CLASS_NAMES / BLACKLIST_PREFIXES（内容级，供三个 Anti / ASM 守卫等）
     */
    public static synchronized void scanBlacklist() {
        Set<String> classNames = new HashSet<>();
        List<String> prefixes = new ArrayList<>();
        Map<String, Path> hostileJars = new HashMap<>();
        Set<String> serviceClasses = new HashSet<>();

        for (Path jar : collectScanJars()) {
            scanJarBlacklist(jar, classNames, prefixes, hostileJars, serviceClasses);
        }

        BLACKLIST_CLASS_NAMES = classNames;
        BLACKLIST_PREFIXES = prefixes.toArray(new String[0]);
        HOSTILE_JAR_PATHS = hostileJars;
        HOSTILE_SERVICE_CLASSES = serviceClasses;
        log("Blacklist scan: " + hostileJars.size() + " hostile jar(s), "
                + classNames.size() + " class(es), prefixes=" + prefixes);
    }

    /**
     * 扫描源：mods 目录全部 jar + ModLauncher 发现列表（覆盖 dev classpath 运行），按绝对路径去重。
     */
    private static List<Path> collectScanJars() {
        Map<String, Path> jars = new LinkedHashMap<>();
        try {
            java.nio.file.Path modsDir = net.minecraftforge.fml.loading.FMLPaths.MODSDIR.get();
            if (modsDir != null && java.nio.file.Files.isDirectory(modsDir)) {
                try (java.util.stream.Stream<java.nio.file.Path> ps = java.nio.file.Files.list(modsDir)) {
                    ps.forEach(p -> {
                        if (p.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                            jars.put(p.toAbsolutePath().normalize().toString(), p);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            log("Blacklist scan: mods dir unavailable: " + t);
        }
        addFoundListJars(getModDirFoundList(), jars);
        addFoundListJars(getClasspathFoundList(), jars);
        return new ArrayList<>(jars.values());
    }

    private static void addFoundListJars(List<NamedPath> foundList, Map<String, Path> jars) {
        if (foundList == null) return;
        for (NamedPath np : foundList) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0 || paths[0] == null) continue;
            Path p = paths[0];
            if (!p.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
            jars.putIfAbsent(p.toAbsolutePath().normalize().toString(), p);
        }
    }

    /**
     * 单 jar 处理：无非豁免类 → 跳过（豁免 jar）；否则整体入黑名单。
     */
    private static void scanJarBlacklist(Path jarPath, Set<String> classNames, List<String> prefixes,
                                         Map<String, Path> hostileJars, Set<String> serviceClasses) {
        List<String> nonExempt = new ArrayList<>();
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String entryName = entry.getName();
                if (!entryName.endsWith(".class")) continue;
                String simple = entryName.substring(entryName.lastIndexOf('/') + 1);
                if (simple.equals("module-info.class") || simple.equals("package-info.class")) continue;
                String dotted = entryName.substring(0, entryName.length() - 6).replace('/', '.');
                if (!isExemptClass(dotted)) nonExempt.add(dotted);
            }
        } catch (Throwable t) {
            log("Blacklist scan: failed to read jar " + jarPath.getFileName() + ": " + t);
            return;
        }
        if (nonExempt.isEmpty()) return;

        hostileJars.put(jarPath.getFileName().toString(), jarPath);
        classNames.addAll(nonExempt);
        // jar 内 service/coremods/agent 声明的类（既有语义，供 loadClassGuard / 剥离使用）
        collectServiceClassNamesFromJar(jarPath, serviceClasses);

        // 公共包前缀（按 '.' 分段取最长公共前缀，排除类名本身；与豁免名单碰撞则跳过）
        String[] first = nonExempt.get(0).split("\\.");
        int common = first.length - 1;
        for (int i = 1; i < nonExempt.size() && common > 0; i++) {
            String[] seg = nonExempt.get(i).split("\\.");
            int limit = Math.min(common, seg.length - 1);
            int j = 0;
            while (j < limit && first[j].equals(seg[j])) j++;
            common = j;
        }
        if (common > 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < common; i++) sb.append(first[i]).append('.');
            String prefix = sb.toString();
            if (!collidesWithExempt(prefix) && !prefixes.contains(prefix)) {
                prefixes.add(prefix);
                log("Blacklist scan: prefix \"" + prefix + "\" from " + jarPath.getFileName());
            }
        }
    }

    private static boolean collidesWithExempt(String prefix) {
        for (String exempt : EXEMPT_PACKAGES) {
            if (exempt.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * 豁免判定：类全限定名以任一豁免前缀开头即豁免。
     */
    static boolean isExemptClass(String dottedClassName) {
        for (String prefix : EXEMPT_PACKAGES) {
            if (dottedClassName.startsWith(prefix)) return true;
        }
        return false;
    }

    private static void collectServiceClassNamesFromJar(Path jarPath, Set<String> hostileClasses) {
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String entryName = entry.getName();
                if (!entryName.startsWith("META-INF/services/") || entryName.equals("META-INF/services/")) {
                    continue;
                }
                if (entry.isDirectory()) continue;

                List<String> classNames = readLines(zf.getInputStream(entry));
                for (String className : classNames) {
                    String trimmed = className.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                    if (!isTrustedClass(trimmed)) {
                        hostileClasses.add(trimmed.replace('.', '/'));
                        log("Hostile service class collected: " + trimmed
                                + " from " + jarPath.getFileName() + " -> " + entryName);
                    }
                }
            }

            ZipEntry coremodEntry = zf.getEntry("META-INF/coremods.json");
            if (coremodEntry != null) {
                List<String> lines = readLines(zf.getInputStream(coremodEntry));
                StringBuilder sb = new StringBuilder();
                for (String line : lines) {
                    sb.append(line);
                }
                String content = sb.toString();

                Matcher matcher = COREMOD_KEY_PATTERN.matcher(content);
                while (matcher.find()) {
                    String className = matcher.group(1);
                    if (!isTrustedClass(className)) {
                        hostileClasses.add(className.replace('.', '/'));
                        log("Hostile coremod class collected: " + className
                                + " from " + jarPath.getFileName() + " -> coremods.json");
                    }
                }
            }

            ZipEntry manifestEntry = zf.getEntry("META-INF/MANIFEST.MF");
            if (manifestEntry != null) {
                List<String> mfLines = readLines(zf.getInputStream(manifestEntry));
                for (int i = 0; i < mfLines.size(); i++) {
                    String line = mfLines.get(i);
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) continue;

                    if (trimmed.startsWith("Premain-Class:") || trimmed.startsWith("Agent-Class:")) {
                        int colonIdx = trimmed.indexOf(':');
                        if (colonIdx > 0) {
                            String className = trimmed.substring(colonIdx + 1).trim();
                            if (i + 1 < mfLines.size() && mfLines.get(i + 1).startsWith(" ")) {
                                className += mfLines.get(i + 1).trim();
                            }
                            if (!className.isEmpty() && !isTrustedClass(className)) {
                                hostileClasses.add(className.replace('.', '/'));
                                String headerName = trimmed.startsWith("Premain-Class:") ? "Premain-Class" : "Agent-Class";
                                log("Hostile agent class collected: " + className
                                        + " from " + jarPath.getFileName() + " -> MANIFEST.MF:" + headerName);
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            log("Failed to collect service class names from JAR: " + jarPath, t);
        }
    }

    @Override
    public void updateFramebufferSize(IntConsumer width, IntConsumer height) {
    }

    @Override
    public long setupMinecraftWindow(IntSupplier width, IntSupplier height,
                                     Supplier<String> title, LongSupplier monitor) {
        return 0L;
    }

    @Override
    public boolean positionWindow(Optional<Object> monitor, IntConsumer widthSetter,
                                  IntConsumer heightSetter, IntConsumer xSetter, IntConsumer ySetter) {
        return false;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Supplier<T> loadingOverlay(Supplier<?> mc, Supplier<?> ri,
                                          Consumer<Optional<Throwable>> ex, boolean fade) {
        return () -> {
            try {
                return (T) createLoadingOverlay(mc.get(), ri.get(), ex, fade);
            } catch (Exception e) {
                throw new RuntimeException("Failed to create LoadingOverlay", e);
            }
        };
    }

    private static Object createLoadingOverlay(Object minecraft, Object reloadInstance,
                                               Consumer<Optional<Throwable>> onFinish, boolean fade) throws Exception {
        Class<?> overlayClass = Class.forName("net.minecraft.client.gui.screens.LoadingOverlay");
        Class<?> minecraftClass = Class.forName("net.minecraft.client.Minecraft");
        Class<?> riClass = Class.forName("net.minecraft.server.packs.resources.ReloadInstance");
        Constructor<?> ctor = overlayClass.getConstructor(minecraftClass, riClass, Consumer.class, boolean.class);
        return ctor.newInstance(minecraft, reloadInstance, onFinish, fade);
    }

    @Override
    public void updateModuleReads(ModuleLayer layer) {
    }

    @Override
    public void periodicTick() {
        if (windowHandle != 0L) {
            GLFW.glfwPollEvents();
        }
    }

    @Override
    public String getGLVersion() {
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
            if (isBlacklisted(dotted)) return true;
            return HOSTILE_SERVICE_CLASSES.contains(dotted.replace('.', '/'));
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