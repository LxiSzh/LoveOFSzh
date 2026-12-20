package com.lx.loveofszh.service;

import com.lx.loveofszh.bytecode.EnemyBytecode;
import com.lx.loveofszh.bytecode.FastStack;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import joptsimple.OptionParser;
import net.minecraftforge.fml.earlydisplay.ColourScheme;
import net.minecraftforge.fml.earlydisplay.DisplayWindow;
import net.minecraftforge.fml.earlydisplay.PerformanceInfo;
import net.minecraftforge.fml.loading.FMLConfig;
import net.minecraftforge.fml.loading.ImmediateWindowProvider;
import net.minecraftforge.fml.loading.progress.StartupNotificationManager;
import org.lwjgl.glfw.GLFW;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Paths;
import java.security.ProtectionDomain;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;

public class LOSEarlyWindowProvider implements ImmediateWindowProvider {


    static {


        ImmediateWindowServicePriority.promote();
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


    public static volatile boolean cleanServiceEnabled = LOSConfig.bootAndGet("clean-service");


    public static volatile boolean attackJvmtiEnabled = LOSConfig.bootAndGet("attack-jvmti");

    static volatile boolean processExitGuardInstalled;


    private static volatile boolean losInitDone = false;

    private final long windowHandle = 0L;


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


        setSuperField("colourScheme", ColourScheme.BLACK);

        setSuperField("maximized", parsed.has(maximizedopt) || FMLConfig.getBoolConfigValue(FMLConfig.ConfigValue.EARLY_WINDOW_MAXIMIZED));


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


            if (tick != null) {
                tick.run();
            }
        };
    }


    private static void setSuperField(String name, Object value) {
        try {
            if (displayWindow == null) {
                displayWindow = new DisplayWindow();
            }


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


                    if (matches(displayWindow, name, value)) {
                        return;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.setSuperField", ignored);

                }
            }
            Field f = DisplayWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            f.set(displayWindow, value);
        } catch (Throwable t) {
            System.out.println("[LOS] earlywindow: set " + name + " failed: " + t);
        }
    }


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


    private static PerformanceInfo newPerformanceInfo() {


        if (NativeUnsafe.isAvailable()) {
            try {
                Object o = NativeUnsafe.allocateInstance(PerformanceInfo.class);
                if (o instanceof PerformanceInfo) {
                    return (PerformanceInfo) o;
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.newPerformanceInfo", ignored);

            }
        }

        try {
            Constructor<PerformanceInfo> ctor = PerformanceInfo.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Throwable t) {
            System.out.println("[LOS] earlywindow: PerformanceInfo create failed: " + t);
            return null;
        }
    }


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


            LosBlacklist.scanBlacklist();


            if (cleanServiceEnabled) {
                EnemyPurge.pruneHostileTransformers();
            }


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


    private static void acquireInstrumentation() {
        if (EnemyPurge.cachedInstrumentation != null) return;
        System.out.println("[LOS] instrumentation acquisition disabled (agent paths abandoned, native JVMTI only)");
    }


    public static byte[] loadClassGuard(String vmName, Class<?> classBeingRedefined,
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


            warmUpSecurityManager(guard);

            System.setSecurityManager(guard);

            processExitGuardInstalled = true;
            log("ProcessExitGuard installed (targeted hostile-only mode)");
        } catch (Throwable t) {
            log("ProcessExitGuard install via SecurityManager failed, trying alternative", t);
            installProcessExitGuardAlternative();
        }
    }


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


    public static boolean nativeQueryHostileExit() {
        try {
            Class<?> initiator = FastStack.firstCaller(1, 48, c -> !FastStack.isJdkInternal(c));
            if (initiator == null) return false;
            String dotted = initiator.getName();
            if (LosBlacklist.isBlacklisted(dotted)) return true;
            return LosBlacklist.HOSTILE_SERVICE_CLASSES.contains(dotted.replace('.', '/'));
        } catch (Throwable t) {

        }
        return false;
    }


    public static native void nativeAllowExit(int code);
}
