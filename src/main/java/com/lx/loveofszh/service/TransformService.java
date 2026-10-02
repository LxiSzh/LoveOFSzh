package com.lx.loveofszh.service;

import com.lx.loveofszh.bytecode.FastStack;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.bytecode.MixinNext;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.LOSNativeBridge;
import cpw.mods.modlauncher.LaunchPluginHandler;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;
import cpw.mods.modlauncher.api.IncompatibleEnvironmentException;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import org.jetbrains.annotations.NotNull;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import sun.misc.Unsafe;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodHandles.Lookup;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.ref.SoftReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import com.lx.loveofszh.bytecode.ClassFixer;
import com.lx.loveofszh.bytecode.EnemyBytecode;

@SuppressWarnings("rawtypes")
public final class TransformService implements ITransformationService, ILaunchPluginService {

    private static volatile boolean kgDllLoaded = false;
    /**
     * Instrumentation 是否可用（由 nativeInitInstrumentationGuard 返回值决定）。
     * 不可用时 RetransformClass/RetransformClassLOS/RedefineClass/GetClassInstances 等命令会失败。
     */
    private static volatile boolean instrumentationAvailable = false;

    /**
     * Bridge 机制：当 TransformService 被 TRANSFORMER ClassLoader 重新加载时，
     * native 方法无法注册（DLL 已被 LAYER SERVICE 加载）。
     * 通过 bridgeClass 反射调用 LAYER SERVICE 中的 TransformService 的 native 方法。
     */
    private static volatile Class<?> bridgeClass = null;
    private static volatile java.lang.reflect.Method bridgeIsConfigHandled = null;
    /**
     * 标记当前 TransformService 是否为 LAYER SERVICE 中的（native 方法可用）。
     * 用于防止 bridge 死循环。
     */
    private static volatile boolean nativeMethodsBound = false;

    private static volatile MixinNext losMixin;

    private static final ThreadLocal<Boolean> LOADING_MIXIN = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final ThreadLocal<Boolean> PROCESSING_ACCEPT = ThreadLocal.withInitial(() -> Boolean.FALSE);

    // KLASS_WRITE_ALLOWED 已移除（NativeKlassPtrProtect 完整移除）
    // replaceClass 现在直接用 Unsafe 写 klass 指针，无 VEH 拦截

    private static final Set<String> mixinedClassNames = new HashSet<>();

    private static final String[] TRUSTED_PACKAGES = {
            "cpw.mods.modlauncher.", "net.minecraftforge.", "com.lx.loveofszh.", "org.spongepowered.asm."
    };

    private static volatile boolean pluginRegistered = false;

    /**
     * 权威 TransformService 实例（ModLauncher 传入 initialize/onLoad 的 this），供 reassert 复用
     */
    private static volatile TransformService SELF;

    private static volatile boolean finalCleanupDone = false;

    private static volatile boolean svcInitialized;
    private static volatile boolean svcAllClassesDefined;

    private static Class<?> svcHiddenServiceClass;
    private static Object svcHiddenServiceInstance;

    private static final Map<String, byte[]> svcAllClasses = new LinkedHashMap<>();

    private static final Set<String> HIDDEN_CLASS_PREFIXES = Set.of(
            "com/lx/loveofszh/recode/"
    );

    private static final Map<String, byte[]> cfOriginalBytecodes = new ConcurrentHashMap<>();

    private static final Map<String, Long> cfOriginalCRCs = new ConcurrentHashMap<>();

    private static final Map<String, byte[]> cfLoadedBytecodes = new ConcurrentHashMap<>();

    private static volatile boolean cfInitialized;

    private static volatile Instrumentation cfInstrumentation;

    /**
     * LOS 自还原 ClassFileTransformer 实例缓存（createTransformer 单例），供 reassert 复用
     */
    private static volatile java.lang.instrument.ClassFileTransformer cfTransformer;

    private static volatile boolean cfInstrumentationAttempted;

    private static final Object CF_INSTR_LOCK = new Object();

    private static Unsafe HIDDEN_UNSAFE;
    private static Lookup HIDDEN_TRUSTED;
    private static Object HIDDEN_JLA_INSTANCE;
    private static MethodHandle HIDDEN_JLA_DEFINE_CLASS;
    private static MethodHandle HIDDEN_LOOKUP_CONSTRUCTOR;
    private static MethodHandle HIDDEN_CL_DEFINE_CLASS;

    private static VarHandle HIDDEN_EETOP;
    private static VarHandle HIDDEN_CLASS_NAME;
    private static VarHandle HIDDEN_CLASS_MODULE;
    private static VarHandle HIDDEN_CLASS_LOADER;
    private static VarHandle HIDDEN_CLASS_DATA;
    private static VarHandle HIDDEN_CLASS_PACKAGE_NAME;
    private static VarHandle HIDDEN_CLASS_REFLECTION_DATA;
    private static VarHandle HIDDEN_ALLOW_SECURITY_MANAGER;

    private static final Map<String, Class<?>> HIDDEN_RE_CLASS_CACHE = new ConcurrentHashMap<>();
    private static final Set<String> REGISTERING = ConcurrentHashMap.newKeySet();
    private static volatile String cachedJarPathHCH;
    private static final Object JAR_PATH_LOCK_HCH = new Object();
    private static volatile boolean hiddenSupportInitialized;

    /**
     * 已发现的 TransformerManager 对象缓存：敌方把 InstrumentationImpl 的 manager
     * 字段置空后，JVM 的 CFLH 回调仍持有这些对象，轮询清除必须按对象身份继续清。
     * 注意：必须在 static 块（loadAndInitInstrumentationGuard → cleanupRegisteredTransformers）
     * 之前声明，否则 cleanupRegisteredTransformers 访问时该字段尚未初始化（NPE）。
     */
    private static final java.util.Set<Object> PURGE_MANAGERS =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    static {
        if (LOSEarlyWindowProvider.cleanServiceEnabled) {
            EnemyPurge.neutralizeForeignSystemProperties();
        }
        loadAndInitInstrumentationGuard();
    }

    @NotNull
    @Override
    public String name() {
        return "0_loveofszh";
    }

    @Override
    public void initialize(IEnvironment environment) {
        earlyVerbose("TransformService.initialize() start");
        // ===== 敌方防御（2026-08-15 生产实测：downSteve_ReCode / net.rain.*）=====
        // 其 JVMTI agent 在启动早期注册 11 个 CFLH transformer，把我们的
        // TransformService.read() / LOSEarlyWindowProvider.readClassBytes() 清空为
        // return new Byte[0] → VerifyError: Bad return type。
        // 必须在任何 com.lx 类被链接之前完成清除——此处处于 ModLauncher service
        // 初始化阶段，远早于游戏类加载。
        // 顺序：先清 transformer 列表（保留 manager 对象缓存），再剪除敌方 ModLauncher
        // service。注意：启动期绝不调用 EnemyPurge.fullGuardCleanup(true)——其中的
        // EnemyBytecode.nukeTransformingClassLoaderCache / EnemyBytecode.retransformAlreadyLoadedHostileClasses /
        // installServiceClassLoadGuard / nukeEnemyThreads 会破坏正在进行的类加载
        // （生产实测：启动期调用 → ModelBakery 阶段随机卡死）。这些重型清理仍由
        // LOSEarlyWindowProvider 的 watchdog 在 60s 后执行（原有行为不变）。
        try {
            cleanupRegisteredTransformers();
        } catch (Throwable t) {
            System.out.println("[LOS] early transformer purge failed: " + t);
        }
        // 【必须过 clean-service 门控】"清除其他 Service"类操作统一受该开关约束
        // （fullGuardCleanup 的注释就是这条约定）。这里以前是无条件调用，
        // 于是 ini 里 clean-service=false 时照样把敌对 transformation service 摘掉
        // —— 用户看到的就是"功能不听 ini 使唤"（实测 2026-09-30 17:40）。
        if (com.lx.loveofszh.service.LOSConfig.isEnabled("clean-service")) {
            try {
                EnemyPurge.pruneAuthoritativeServiceLookup();
                EnemyPurge.pruneAuthoritativeLaunchPlugins();
            } catch (Throwable t) {
                System.out.println("[LOS] early service prune failed: " + t);
            }
        } else {
            System.out.println("[LOS] early service prune skipped (clean-service=false)");
        }
        // ASM 守卫：这是能装上的最早时刻。
        // 不能更早（IWP 的 ensureLosInit）：那时 TransformingClassLoader 还没建出来，
        // RedefineClass 触发的 ClassFileLoadHook 会级联解析到 MC 注册表类而失败。
        // 也不能更晚（只留 LOSCore.init）：mod 构造期之前敌方的 ASM 使用就没人管了。
        // 黑名单由 IWP 的 scanBlacklist 填好（比这里早），守卫 Function 读的是
        // EnemyList.ENEMY_PREFIXES 实时字段，所以顺序安全。
        if (com.lx.loveofszh.service.LOSConfig.isEnabled("asm-guard")) {
            try {
                // 首选安装点。安装器已搬出 LOSCore（bytecode/EnemyCheckInjector），
                // 不再触发 LOSCore 链接 → 不再被 RenderTarget 卡住，
                // 因此这里能在任何 MC 类加载之前完成注入。
                if (com.lx.loveofszh.bytecode.EnemyCheckInjector.installAsmGuard()) {
                    System.out.println("[LOS] asm-guard: installed at launch-plugin init");
                }
            } catch (NoClassDefFoundError ncfe) {
                System.out.println("[LOS] asm-guard: deferred (class not resolvable yet: "
                        + ncfe.getMessage() + "); will retry at LOSCore.init");
                ncfe.printStackTrace(System.out);
            } catch (Throwable t) {
                System.out.println("[LOS] asm-guard: install at launch-plugin init failed: " + t);
            }
        }
        startReArmorDaemon();
        // 预注册 Mixin ClassInfo：LxEntity / NinetyOneWither 会在实体注册后被 setClassName
        // 伪装成 net.minecraft.world.entity.animal.Cat；改名后 Sponge 预处理器在应用 mixin 时
        // 按原名 forName 会 ClassNotFound（2026-08-19 22:55 生产实测崩溃）。
        // 此处远早于任何改名，提前 forName 把 ClassInfo 塞进 Mixin 全局缓存即可。
        try {
            org.spongepowered.asm.mixin.transformer.ClassInfo.forName("com.lx.loveofszh.entity.LxEntity");
            org.spongepowered.asm.mixin.transformer.ClassInfo.forName("com.lx.loveofszh.entity.nineonewither.NinetyOneWither");
            System.out.println("[LOS] mixin ClassInfo pre-seeded (disguise-safe)");
        } catch (Throwable t) {
            System.out.println("[LOS] mixin ClassInfo pre-seed failed: " + t);
        }
        try {
            ServiceGuard.ensureServiceDiscovery();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.initialize", ignored);
        }
        // 混淆包：Cat C 类（Util 等）在随机伪目录里，标准类路径不存在，必须由 Service 层
        // 提前读+解密+定义，否则下方 getMixin() 的 Util.class 引用直接 NoClassDefFoundError
        // （2026-08-15 生产实测：mixin init failed）。HiddenService 仍延后到 bootServiceLayer 启动。
        try {
            bootServiceLayerEarlyDefine();
        } catch (Throwable t) {
            System.out.println("[LOS] early Cat C define failed");
            t.printStackTrace(System.out);
        }
        // 资源解密层：重定义 ClassLoader.getResourceAsStream 对 com/lx/*.class 现场解密。
        // Sponge Mixin 字节码提供器与 MixinNext 都经此直读类字节——必须在 getMixin() 之前装好，
        // 否则 MixinNext 解析 Util 拿到密文（mixin parse failed 实测）。
        try {
            installResourceDecryptLayer();
        } catch (Throwable t) {
            System.out.println("[LOS] resource decrypt layer install failed");
            t.printStackTrace(System.out);
        }
        registerIntoLaunchPluginHandler(this);
        earlyVerbose("launch plugin registered: " + pluginRegistered);
        try {
            getMixin();
        } catch (Throwable t) {
            System.out.println("[LOS] mixin pre-init failed");
            t.printStackTrace(System.out);
        }
        probeInstrumentation();
        earlyVerbose("TransformService.initialize() done");
    }

    @Override
    public void onLoad(IEnvironment env, Set<String> otherServices) throws IncompatibleEnvironmentException {

        try {
            ServiceGuard.ensureServiceDiscovery();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.onLoad", ignored);
        }
        if (LOSEarlyWindowProvider.cleanServiceEnabled) {
            try {
                cleanupRegisteredTransformers();
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.onLoad", ignored);
            }
        }

        registerIntoLaunchPluginHandler(this);
    }

    @NotNull
    @Override
    public List<ITransformer> transformers() {
        return Collections.emptyList();
    }

    @Override
    public EnumSet<ILaunchPluginService.Phase> handlesClass(Type classType, boolean isEmpty) {
        if (isEmpty) return EnumSet.noneOf(ILaunchPluginService.Phase.class);
        if (classType.getClassName().startsWith("com.lx.loveofszh."))
            return EnumSet.noneOf(ILaunchPluginService.Phase.class);
        return EnumSet.of(ILaunchPluginService.Phase.BEFORE);
    }

    @Override
    public int processClassWithFlags(ILaunchPluginService.Phase phase, ClassNode classNode, Type classType, String reason) {
        if (LOADING_MIXIN.get()) return ILaunchPluginService.ComputeFlags.NO_REWRITE;
        if (PROCESSING_ACCEPT.get()) return ILaunchPluginService.ComputeFlags.NO_REWRITE;
        String className = classType.getClassName();
        if (className.startsWith("com.lx.loveofszh."))
            return ILaunchPluginService.ComputeFlags.NO_REWRITE;
        if (className.startsWith("plz.lizi.endofplz.") && !getConfig("retransform-mods"))
            return ILaunchPluginService.ComputeFlags.NO_REWRITE;

        try {
            MixinNext mixin = getMixin();
            if (mixin != null) {
                if (mixinedClassNames.contains(className))
                    return ILaunchPluginService.ComputeFlags.NO_REWRITE;
                PROCESSING_ACCEPT.set(Boolean.TRUE);
                try {
                    int applied = mixin.accept(classNode);
                    if (applied > 0) {
                        mixinedClassNames.add(className);
                        return ILaunchPluginService.ComputeFlags.COMPUTE_FRAMES;
                    }
                } finally {
                    PROCESSING_ACCEPT.set(Boolean.FALSE);
                }
            }
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        return ILaunchPluginService.ComputeFlags.NO_REWRITE;
    }

    /**
     * 统一的配置检查入口：根据当前 ClassLoader 选择直接调 native 或走 bridge。
     * 供所有 Java 代码调用（避免直接调用 native 方法导致 UnsatisfiedLinkError）。
     */
    public static boolean isConfigHandled(String key) {
        if (nativeMethodsBound) {
            try {
                return nativeIsConfigHandled(key);
            } catch (Throwable t) {
                return false;
            }
        } else if (bridgeIsConfigHandled != null) {
            try {
                return (boolean) bridgeIsConfigHandled.invoke(null, key);
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    /**
     * 统一的配置读取入口：根据当前 ClassLoader 选择直接调 native 或走 bridge。
     * 供所有 Java 代码调用（避免直接调用 native 方法导致 UnsatisfiedLinkError）。
     */
    public static boolean getConfig(String key) {
        // 唯一读取点是 LOSConfig（IWP 阶段解析一次 los.ini 的快照）。
        // 旧实现走 nativeGetConfig，而 DLL 里只有 disable-gdi / disable-window /
        // bind-swap-buffers 三段 strcmp —— 其余键一律 false，导致 asm-guard、
        // retransform-mods 在 ini 里写了也从不生效。现在不再经过 native。
        return com.lx.loveofszh.service.LOSConfig.isEnabled(key);
    }

    /**
     * Bridge 设置：查找 LAYER SERVICE 中的 TransformService Class，并缓存其方法。
     * 当 TransformService 被 TRANSFORMER ClassLoader 重新加载时调用。
     */
    private static void setupBridgeToLayerService() {
        if (nativeMethodsBound) return; // 当前 ClassLoader 的 native 方法可用，不需要 bridge
        if (bridgeClass != null) return; // bridge 已设置

        try {
            Class<?> found = findLayerServiceTransformServiceClass();
            if (found == null) {
                System.out.println("[LOS] bridge: LAYER SERVICE TransformService not found");
                return;
            }
            if (found == TransformService.class) {
                // 找到的是自己，不是 LAYER SERVICE 中的
                return;
            }

            bridgeClass = found;
            bridgeIsConfigHandled = found.getDeclaredMethod("isConfigHandledBridge", String.class);
            bridgeIsConfigHandled.setAccessible(true);

            // 标记 kgDllLoaded = true，表示可以通过 bridge 调用 native 方法
            kgDllLoaded = true;
            System.out.println("[LOS] bridge established to LAYER SERVICE TransformService: " + found.getClassLoader());

            // 同时建立 JSNI bridge（JSNI 也有 ClassLoader 双重加载问题）
            JSNI.setupBridgeToLayerService();
        } catch (Throwable t) {
            System.out.println("[LOS] bridge setup failed");
            t.printStackTrace(System.out);
        }
    }

    /**
     * 查找 LAYER SERVICE 中的 TransformService Class。
     * LAYER SERVICE 和 TRANSFORMER 是两个平行的 ModuleLayer（不是父子 ClassLoader 关系），
     * 所以必须通过 ModuleLayerHandler 遍历所有 layer 才能找到。
     */
    private static Class<?> findLayerServiceTransformServiceClass() {
        String targetClassName = "com.lx.loveofszh.service.TransformService";
        Class<?> currentClass = TransformService.class;
        ClassLoader currentCL = currentClass.getClassLoader();

        // 方法1：通过 ModuleLayerHandler 遍历所有 ModuleLayer（LAYER SERVICE 在这里）
        // 参考 pig2mod MyXformService.makeMyModLoadable() 的反射逻辑
        try {
            Class<?> launcherClass = Class.forName("cpw.mods.modlauncher.Launcher");
            java.lang.reflect.Field instanceField = launcherClass.getDeclaredField("INSTANCE");
            instanceField.setAccessible(true);
            Object launcherInstance = instanceField.get(null);

            java.lang.reflect.Field mlhField = launcherClass.getDeclaredField("moduleLayerHandler");
            mlhField.setAccessible(true);
            Object moduleLayerHandler = mlhField.get(launcherInstance);

            if (moduleLayerHandler != null) {
                Class<?> mlhClass = moduleLayerHandler.getClass();
                java.lang.reflect.Field completedLayersField = mlhClass.getDeclaredField("completedLayers");
                completedLayersField.setAccessible(true);
                EnumMap<?, ?> completedLayers = (EnumMap<?, ?>) completedLayersField.get(moduleLayerHandler);

                if (completedLayers != null) {
                    Class<?> layerInfoClass = Class.forName("cpw.mods.modlauncher.ModuleLayerHandler$LayerInfo");
                    java.lang.reflect.Field layerField = layerInfoClass.getDeclaredField("layer");
                    layerField.setAccessible(true);

                    for (Object layerInfo : completedLayers.values()) {
                        try {
                            ModuleLayer layer = (ModuleLayer) layerField.get(layerInfo);
                            if (layer == null) continue;
                            // 遍历该 layer 中所有 module 的 ClassLoader
                            for (Module module : layer.modules()) {
                                ClassLoader moduleCL = module.getClassLoader();
                                if (moduleCL == null || moduleCL == currentCL) continue;
                                try {
                                    Class<?> cls = Class.forName(targetClassName, false, moduleCL);
                                    if (cls != currentClass) {
                                        System.out.println("[LOS] bridge: found LAYER SERVICE TransformService via ModuleLayer, classLoader=" + moduleCL);
                                        return cls;
                                    }
                                } catch (Throwable ignored) {
                                    LOSTrace.swallowed("TransformService.setupBridgeToLayerService", ignored);
                                }
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("TransformService.setupBridgeToLayerService", ignored);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("[LOS] bridge: ModuleLayerHandler traversal failed: " + t);
        }

        // 方法2：遍历 ClassLoader parent 链（fallback）
        ClassLoader cl = currentCL;
        while (cl != null) {
            if (cl != currentCL) {
                try {
                    Class<?> cls = Class.forName(targetClassName, false, cl);
                    if (cls != currentClass) return cls;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.setupBridgeToLayerService", ignored);
                }
            }
            cl = cl.getParent();
        }

        // 方法3：遍历所有线程的 ContextClassLoader（fallback）
        for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
            ClassLoader tcl = t.getContextClassLoader();
            if (tcl == null || tcl == currentCL) continue;
            try {
                Class<?> cls = Class.forName(targetClassName, false, tcl);
                if (cls != currentClass) return cls;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.setupBridgeToLayerService", ignored);
            }
        }

        // 方法4：通过 Launcher.class.getClassLoader() 查找（fallback）
        try {
            ClassLoader launcherCL = cpw.mods.modlauncher.Launcher.class.getClassLoader();
            if (launcherCL != null && launcherCL != currentCL) {
                Class<?> cls = Class.forName(targetClassName, false, launcherCL);
                if (cls != currentClass) return cls;
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.setupBridgeToLayerService", ignored);
        }

        return null;
    }

    static void earlyInitFromEarlyWindow() {
        if (LOSEarlyWindowProvider.kgDllEarlyLoaded) {
            kgDllLoaded = true;
            try {
                earlyVerbose("early guard init from early window...");
                boolean instHooked = nativeInitInstrumentationGuard(new String[]{
                        "cpw.mods.modlauncher.", "net.minecraftforge.", "com.lx.loveofszh."
                });
                nativeRetryInstrNatives();
                nativeMethodsBound = true;
                instrumentationAvailable = instHooked;
                earlyVerbose("early guard init: instHooked=" + instHooked);
            } catch (Throwable t) {
                // native 方法不可用（TRANSFORMER ClassLoader 重新加载）
                // 尝试设置 bridge 到 LAYER SERVICE 中的 TransformService
                System.out.println("[LOS] early guard init failed (native methods not bound), trying bridge");
                setupBridgeToLayerService();
                if (bridgeClass == null) {
                    t.printStackTrace(System.out);
                }
            }
        }
    }

    /**
     * Bridge 入口：检查配置项是否已被 native 端处理。
     * 供 TRANSFORMER ClassLoader 中的 TransformService 通过 bridge 反射调用。
     * 当 nativeMethodsBound=true（LAYER SERVICE 中）时直接调 native；
     * 否则返回 false 表示"未处理"（让 Java 端 fallback 逻辑生效）。
     */
    public static boolean isConfigHandledBridge(String key) {
        if (nativeMethodsBound) {
            try {
                return nativeIsConfigHandled(key);
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    /**
     * Bridge 入口：读取 native 配置开关。
     * 供 TRANSFORMER ClassLoader 中的 TransformService 通过 bridge 反射调用。
     * 当 nativeMethodsBound=true（LAYER SERVICE 中）时直接调 native；
     * 否则返回 false（关闭所有 native 配置开关，让 Java 端 fallback 生效）。
     */
    public static boolean getConfigBridge(String key) {
        // 与 getConfig 同语义：配置唯一来源是 LOSConfig，不再经过 native
        return getConfig(key);
    }

    // ==================== 资源解密层 ====================

    private static volatile boolean resDecryptLayerInstalled = false;

    /**
     * 资源解密层：重定义 java.lang.ClassLoader.getResourceAsStream，对 com/lx/*.class
     * 资源读取现场解密（辅助类 LosResDec 由 native 定义进引导类加载器）。
     * <p>
     * 字节加密的框架兼容层——Sponge Mixin 字节码提供器、MixinNext、LOSIntegrity
     * 等全部经 ClassLoader.getResourceAsStream 直读类字节；无此层则加密与框架
     * 不可调和（ClassMetadataNotFound / mixin parse failed 实测）。类加载本身仍走
     * native CFLH 解密，本层只服务"资源流直读"路径。
     */
    static synchronized void installResourceDecryptLayer() {
        if (resDecryptLayerInstalled) return;
        resDecryptLayerInstalled = true;
        try {
            // 1) 引导类加载器定义 LosResDec（自包含，仅 java.base 引用）
            byte[] helperBytes;
            try (InputStream in = TransformService.class.getClassLoader()
                    .getResourceAsStream("com/lx/loveofszh/jni/LosResDec.class")) {
                if (in == null) {
                    System.out.println("[LOS] res-decrypt: LosResDec resource missing, skip");
                    return;
                }
                helperBytes = in.readAllBytes();
            }
            boolean defined = nativeDefineBootClass("com.lx.loveofszh.jni.LosResDec", helperBytes);
            System.out.println("[LOS] res-decrypt: LosResDec boot define = " + defined);
            if (!defined) return;

            // 2) 重定义 ClassLoader.getResourceAsStream
            byte[] orig = readClassLoaderBytes();
            if (orig == null) {
                System.out.println("[LOS] res-decrypt: ClassLoader bytes unavailable, skip");
                return;
            }
            byte[] patched = transformClassLoaderGetResourceAsStream(orig);
            if (patched == null) {
                System.out.println("[LOS] res-decrypt: getResourceAsStream not found in ClassLoader, skip");
                return;
            }
            Object result = JSNI.request("RedefineClass", ClassLoader.class, patched);
            if (result instanceof Integer && (Integer) result == 0) {
                FastStack.registerGuard("resdec", 1, FastStack.newAllowGuard(1, new String[]{
                        "org.spongepowered.asm.", "com.lx.", "cpw.mods.",
                        "net.minecraftforge.", "net.minecraft.", "com.mojang.",
                        "java.", "sun.", "jdk."}));
            }
            System.out.println("[LOS] res-decrypt: ClassLoader.getResourceAsStream patched, result=" + result);
        } catch (Throwable t) {
            System.out.println("[LOS] res-decrypt: install failed");
            t.printStackTrace(System.out);
        }
    }

    private static byte[] readClassLoaderBytes() {
        try (InputStream in = ClassLoader.class.getResourceAsStream("/java/lang/ClassLoader.class")) {
            if (in != null) return in.readAllBytes();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.readClassLoaderBytes", ignored);
        }
        try {
            java.nio.file.Path p = java.nio.file.Paths.get(java.net.URI.create(
                    "jrt:/java.base/java/lang/ClassLoader.class"));
            return java.nio.file.Files.readAllBytes(p);
        } catch (Throwable t) {
            System.out.println("[LOS] res-decrypt: jrt read failed: " + t);
            return null;
        }
    }

    /**
     * 向 ClassLoader.getResourceAsStream 入口注入资源解密分派（schema-preserving）：
     * if (name 以 "com/lx/" 开头且以 ".class" 结尾) {
     * InputStream s = LosResDec.openDecrypted(this, name);
     * if (s != null) return s;
     * }
     * // 原方法体…
     */
    private static byte[] transformClassLoaderGetResourceAsStream(byte[] orig) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(orig).accept(cn, 0);
            for (MethodNode mn : cn.methods) {
                if (!"getResourceAsStream".equals(mn.name)) continue;
                if (!"(Ljava/lang/String;)Ljava/io/InputStream;".equals(mn.desc)) continue;
                // 调用方白名单：只允许框架/己方调用者获得解密资源；敌方调用者
                // 落入原始逻辑 → 拿到的是密文（且无密钥可解）。
                String[] ALLOW = {"org.spongepowered.asm.", "com.lx.", "cpw.mods.",
                        "net.minecraftforge.", "net.minecraft.", "com.mojang.",
                        "java.", "sun.", "jdk."};
                int rSlot = mn.maxLocals;
                mn.maxLocals += 1;
                LabelNode L_orig = new LabelNode();
                LabelNode L_do = new LabelNode();
                InsnList ins = new InsnList();
                // if (name == null) goto orig
                ins.add(new VarInsnNode(Opcodes.ALOAD, 1));
                ins.add(new JumpInsnNode(Opcodes.IFNULL, L_orig));
                // if (!name.startsWith("com/lx/")) goto orig
                ins.add(new VarInsnNode(Opcodes.ALOAD, 1));
                ins.add(new LdcInsnNode("com/lx/"));
                ins.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                        "startsWith", "(Ljava/lang/String;)Z", false));
                ins.add(new JumpInsnNode(Opcodes.IFEQ, L_orig));
                // if (!name.endsWith(".class")) goto orig
                ins.add(new VarInsnNode(Opcodes.ALOAD, 1));
                ins.add(new LdcInsnNode(".class"));
                ins.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                        "endsWith", "(Ljava/lang/String;)Z", false));
                ins.add(new JumpInsnNode(Opcodes.IFEQ, L_orig));
                // r = ((Function)System.getProperties().get("los.anti.fn.resdec")).apply(null)
                // 直接调用方白名单判定在 FastStack.newAllowGuard 的 lambda 里
                // （StackWalker 惰性遍历）；仅 java.base 引用、schema 零变化。
                ins.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/System",
                        "getProperties", "()Ljava/util/Properties;", false));
                ins.add(new LdcInsnNode(FastStack.GUARD_KEY_PREFIX + "resdec"));
                ins.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/Properties",
                        "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
                ins.add(new TypeInsnNode(Opcodes.CHECKCAST, "java/util/function/Function"));
                ins.add(new VarInsnNode(Opcodes.ASTORE, rSlot));
                ins.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
                ins.add(new JumpInsnNode(Opcodes.IFNULL, L_orig));
                ins.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
                ins.add(new InsnNode(Opcodes.ACONST_NULL));
                ins.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/function/Function",
                        "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
                ins.add(new VarInsnNode(Opcodes.ASTORE, rSlot));
                // if (r != Boolean.TRUE) goto orig（非白名单调用者 → 原逻辑 → 拿到密文）
                ins.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
                ins.add(new FieldInsnNode(Opcodes.GETSTATIC, "java/lang/Boolean",
                        "TRUE", "Ljava/lang/Boolean;"));
                ins.add(new JumpInsnNode(Opcodes.IF_ACMPNE, L_orig));
                // L_do: 解密分派
                ins.add(L_do);
                ins.add(new VarInsnNode(Opcodes.ALOAD, 0));
                ins.add(new VarInsnNode(Opcodes.ALOAD, 1));
                ins.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                        "com/lx/loveofszh/jni/LosResDec", "openDecrypted",
                        "(Ljava/lang/ClassLoader;Ljava/lang/String;)Ljava/io/InputStream;", false));
                ins.add(new InsnNode(Opcodes.DUP));
                ins.add(new JumpInsnNode(Opcodes.IFNULL, L_orig));
                ins.add(new InsnNode(Opcodes.ARETURN));
                ins.add(L_orig);
                mn.instructions.insert(ins);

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
            }
            return null;
        } catch (Throwable t) {
            System.out.println("[LOS] res-decrypt: transform failed: " + t);
            return null;
        }
    }

    /**
     * 用 ASM 转换 InstrumentationImpl 字节码：在 addTransformer 两个重载的入口【内联】
     * 调用栈黑名单检查——纯 Java 字节码，不添加任何新方法、不改变任何修饰符
     * （schema 完全不变，RetransformClasses 才能成功）。
     * <p>
     * 旧实现向类里添加 $$los_check native 方法再 RegisterNatives，被 JVMTI 以
     * "禁止改类结构"（err=63）拒绝，导致 retransform/redefine 全失败、
     * RegisterNatives 抛 NoSuchMethodError、整个守卫失效。内联方案自包含，
     * 不依赖 native 注册，且带 LDC 幂等标记防止 retransform 重复膨胀。
     *
     * @param originalBytes InstrumentationImpl 的字节码（可能已注入过 → 原样返回）
     * @return 转换后的字节码；无目标方法时返回 null（native 端回退硬编码路径）
     */
    public static byte[] transformInstrumentationImplASM(byte[] originalBytes) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(originalBytes).accept(cn, 0);

            // 内联守卫的幂等标记（LDC 常量，注入到 addTransformer 入口）
            String marker = "$$los_instr_guard";
            // 黑名单统一走 FastStack 守卫（LOSEarlyWindowProvider 统一扫描结果），不再硬编码
            FastStack.registerGuard("instr", 1, FastStack.newDenyReturnGuard(1));

            boolean[] any = {false};
            for (org.objectweb.asm.tree.MethodNode mn : cn.methods) {
                if (!"addTransformer".equals(mn.name)) continue;
                String d = mn.desc;
                if (!"(Ljava/lang/instrument/ClassFileTransformer;)V".equals(d)
                        && !"(Ljava/lang/instrument/ClassFileTransformer;Z)V".equals(d)) {
                    continue;
                }
                // 幂等：已注入过（含标记 LDC）则跳过，防止 retransform 反复膨胀
                boolean marked = false;
                for (org.objectweb.asm.tree.AbstractInsnNode in = mn.instructions.getFirst();
                     in != null; in = in.getNext()) {
                    if (in instanceof org.objectweb.asm.tree.LdcInsnNode
                            && marker.equals(((org.objectweb.asm.tree.LdcInsnNode) in).cst)) {
                        marked = true;
                        break;
                    }
                }
                if (marked) continue;
                insertInstrGuard(mn, marker);
                any[0] = true;
            }

            if (!any[0]) return null;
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
            System.out.println("[LOS] transformInstrumentationImplASM failed: " + t);
            return null;
        }
    }

    /**
     * 向 addTransformer 入口注入守卫（Function 通道，仅 java.base 引用、schema 零变化）：
     * f = (Function) System.getProperties().get("los.anti.fn.instr");
     * if (f != null && f.apply(null) == Boolean.TRUE) return;  // 静默拒绝注册
     * 首业务帧黑名单判定在 FastStack.newDenyReturnGuard 的 lambda 里
     * （StackWalker 惰性遍历，跳过 JDK 关机/.instrument 帧）。
     * marker LDC 同时是幂等标记。
     */
    private static void insertInstrGuard(org.objectweb.asm.tree.MethodNode mn, String marker) {
        int fSlot = mn.maxLocals;
        int rSlot = mn.maxLocals + 1;
        mn.maxLocals += 2;

        org.objectweb.asm.tree.LabelNode L_allow = new org.objectweb.asm.tree.LabelNode();
        org.objectweb.asm.tree.InsnList insns = new org.objectweb.asm.tree.InsnList();
        // 幂等标记
        insns.add(new org.objectweb.asm.tree.LdcInsnNode(marker));
        insns.add(new org.objectweb.asm.tree.InsnNode(Opcodes.POP));
        // f = (Function) System.getProperties().get(KEY)
        insns.add(new org.objectweb.asm.tree.MethodInsnNode(Opcodes.INVOKESTATIC,
                "java/lang/System", "getProperties", "()Ljava/util/Properties;", false));
        insns.add(new org.objectweb.asm.tree.LdcInsnNode(FastStack.GUARD_KEY_PREFIX + "instr"));
        insns.add(new org.objectweb.asm.tree.MethodInsnNode(Opcodes.INVOKEVIRTUAL,
                "java/util/Properties", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        insns.add(new org.objectweb.asm.tree.TypeInsnNode(Opcodes.CHECKCAST, "java/util/function/Function"));
        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ASTORE, fSlot));
        // if (f == null) goto allow（守卫未注册 → 放行）
        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, fSlot));
        insns.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFNULL, L_allow));
        // r = f.apply(null)
        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, fSlot));
        insns.add(new org.objectweb.asm.tree.InsnNode(Opcodes.ACONST_NULL));
        insns.add(new org.objectweb.asm.tree.MethodInsnNode(Opcodes.INVOKEINTERFACE,
                "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ASTORE, rSlot));
        // if (r != Boolean.TRUE) goto allow；否则静默 return（拒绝注册，不抛异常）
        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, rSlot));
        insns.add(new org.objectweb.asm.tree.FieldInsnNode(Opcodes.GETSTATIC,
                "java/lang/Boolean", "TRUE", "Ljava/lang/Boolean;"));
        insns.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IF_ACMPNE, L_allow));
        insns.add(new org.objectweb.asm.tree.InsnNode(Opcodes.RETURN));
        insns.add(L_allow);
        mn.instructions.insert(insns);
    }

    public static byte[] transformTransformerManagerASM(byte[] originalBytes) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(originalBytes).accept(cn, 0);
            boolean changed = false;
            for (MethodNode mn : cn.methods) {
                if (!"transform".equals(mn.name)) continue;
                if (!"(Ljava/lang/Module;Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/lang/Class;Ljava/security/ProtectionDomain;[B)[B".equals(mn.desc))
                    continue;
                boolean marked = false;
                for (AbstractInsnNode in = mn.instructions.getFirst(); in != null; in = in.getNext()) {
                    if (in instanceof LdcInsnNode && "$$los_transform_guard".equals(((LdcInsnNode) in).cst)) {
                        marked = true;
                        break;
                    }
                }
                if (marked) continue;
                InsnList ins = new InsnList();
                LabelNode pass = new LabelNode();
                ins.add(new LdcInsnNode("$$los_transform_guard"));
                ins.add(new InsnNode(Opcodes.POP));
                ins.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                        "java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", false));
                ins.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
                        "java/lang/Thread", "getName", "()Ljava/lang/String;", false));
                ins.add(new LdcInsnNode("LOS-JSNI-"));
                ins.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
                        "java/lang/String", "startsWith", "(Ljava/lang/String;)Z", false));
                LabelNode checkClass = new LabelNode();
                ins.add(new JumpInsnNode(Opcodes.IFEQ, checkClass));
                ins.add(new VarInsnNode(Opcodes.ALOAD, 6));
                ins.add(new InsnNode(Opcodes.ARETURN));
                ins.add(checkClass);
                ins.add(new VarInsnNode(Opcodes.ALOAD, 3));
                ins.add(new JumpInsnNode(Opcodes.IFNULL, pass));
                ins.add(new VarInsnNode(Opcodes.ALOAD, 3));
                ins.add(new LdcInsnNode("com/lx/"));
                ins.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
                        "java/lang/String", "startsWith", "(Ljava/lang/String;)Z", false));
                ins.add(new JumpInsnNode(Opcodes.IFEQ, pass));
                ins.add(new VarInsnNode(Opcodes.ALOAD, 6));
                ins.add(new InsnNode(Opcodes.ARETURN));
                ins.add(pass);
                mn.instructions.insert(ins);
                changed = true;
            }
            if (!changed) return null;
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
            System.out.println("[LOS] transformTransformerManagerASM failed: " + t);
            return null;
        }
    }

    /**
     * 用 ASM 转换 java.lang.reflect.Field 字节码，在所有 get 和 set 系列方法开头注入
     * $$los_check_reflect 调用。同时添加 $$los_check_reflect native 方法声明，
     * 由 native 层 RegisterNatives 注册。
     * <p>
     * 注入逻辑：
     * invokestatic $$los_check_reflect()   // 检查调用者是否可信
     * ifne skip                            // 可信则跳过抛异常
     * new SecurityException
     * dup
     * ldc "blocked by LOS AntiReflect"
     * invokespecial SecurityException.&lt;init&gt;(String)
     * athrow
     * skip: ...原始字节码...
     */
    public static byte[] transformFieldASM(byte[] originalBytes) {
        try {
            ClassReader cr = new ClassReader(originalBytes);

            // 幂等性检查
            boolean[] alreadyInjected = {false};
            cr.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                    if ("$$los_check_reflect".equals(name) && "()Z".equals(desc)) {
                        alreadyInjected[0] = true;
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            if (alreadyInjected[0]) {
                return originalBytes;
            }

            // 需要注入检查的方法名集合（所有 get*/set* 公共方法）
            java.util.Set<String> targetMethods = new java.util.HashSet<>();
            for (String m : new String[]{"get", "set", "getBoolean", "getByte", "getChar", "getShort",
                    "getInt", "getLong", "getFloat", "getDouble",
                    "setBoolean", "setByte", "setChar", "setShort",
                    "setInt", "setLong", "setFloat", "setDouble"}) {
                targetMethods.add(m);
            }

            ClassWriter cw = new ClassWriter(cr, 0);
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public void visitEnd() {
                    // 添加 $$los_check_reflect native 方法声明
                    MethodVisitor mv = super.visitMethod(
                            Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE,
                            "$$los_check_reflect", "()Z", null, null);
                    if (mv != null) mv.visitEnd();
                    super.visitEnd();
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, sig, exceptions);
                    if (targetMethods.contains(name)) {
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitCode() {
                                mv.visitCode();
                                // invokestatic $$los_check_reflect()
                                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/reflect/Field", "$$los_check_reflect", "()Z", false);
                                // ifne skip: 可信则跳过抛异常
                                org.objectweb.asm.Label skip = new org.objectweb.asm.Label();
                                mv.visitJumpInsn(Opcodes.IFNE, skip);
                                // new SecurityException
                                mv.visitTypeInsn(Opcodes.NEW, "java/lang/SecurityException");
                                mv.visitInsn(Opcodes.DUP);
                                mv.visitLdcInsn("blocked by LOS AntiReflect");
                                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/SecurityException", "<init>", "(Ljava/lang/String;)V", false);
                                mv.visitInsn(Opcodes.ATHROW);
                                mv.visitLabel(skip);
                            }
                        };
                    }
                    return mv;
                }
            }, 0);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOS] transformFieldASM failed: " + t);
            return null;
        }
    }

    /**
     * 用 ASM 转换 java.lang.reflect.Method 字节码，在 invoke 方法开头注入 $$los_check_reflect 调用。
     */
    public static byte[] transformMethodASM(byte[] originalBytes) {
        try {
            ClassReader cr = new ClassReader(originalBytes);

            // 幂等性检查
            boolean[] alreadyInjected = {false};
            cr.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                    if ("$$los_check_reflect".equals(name) && "()Z".equals(desc)) {
                        alreadyInjected[0] = true;
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            if (alreadyInjected[0]) {
                return originalBytes;
            }

            ClassWriter cw = new ClassWriter(cr, 0);
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public void visitEnd() {
                    // 添加 $$los_check_reflect native 方法声明
                    MethodVisitor mv = super.visitMethod(
                            Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE,
                            "$$los_check_reflect", "()Z", null, null);
                    if (mv != null) mv.visitEnd();
                    super.visitEnd();
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, sig, exceptions);
                    // 在 invoke 方法开头注入检查
                    if ("invoke".equals(name) && desc.startsWith("(Ljava/lang/Object;[Ljava/lang/Object;)")) {
                        return new MethodVisitor(Opcodes.ASM9, mv) {
                            @Override
                            public void visitCode() {
                                mv.visitCode();
                                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/reflect/Method", "$$los_check_reflect", "()Z", false);
                                org.objectweb.asm.Label skip = new org.objectweb.asm.Label();
                                mv.visitJumpInsn(Opcodes.IFNE, skip);
                                mv.visitTypeInsn(Opcodes.NEW, "java/lang/SecurityException");
                                mv.visitInsn(Opcodes.DUP);
                                mv.visitLdcInsn("blocked by LOS AntiReflect");
                                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/SecurityException", "<init>", "(Ljava/lang/String;)V", false);
                                mv.visitInsn(Opcodes.ATHROW);
                                mv.visitLabel(skip);
                            }
                        };
                    }
                    return mv;
                }
            }, 0);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOS] transformMethodASM failed: " + t);
            return null;
        }
    }

    private static native boolean nativeInitInstrumentationGuard(String[] trustedPackages);

    private static native boolean nativeRetryInstrNatives();

    private static native int nativeGetEnvHookStatus();

    private static native int nativeGetBlockedTransformCount();

    private static native void nativeRegisterOriginal(String className, byte[] bytecode);

    private static native int nativeGetLosRestoreCount();

    private static native int nativeGetLosHookCalls();

    private static native int nativeGetLosBlockCount();

    private static native boolean nativeIsJarScanSucceeded();

    /**
     * Native 端完整性校验：对比 g_class_originals 与当前加载字节码（反射无法清空 g_class_originals）
     */
    private static native boolean nativeIsTampered(String className, byte[] loadedBytes);

    /**
     * Native 端还原：RetransformClasses 触发 ClassFileLoadHook，用 g_class_originals 自动还原
     */
    private static native boolean nativeRestore(String className);

    static native boolean nativeIsConfigHandled(String key);

    static native boolean nativeGetConfig(String key);

    /**
     * AntiMethodHandle：直接 native 调用启用（绕过 JSNI bridge，bridge 在双重 DLL 下会 verifyBridge 失败）
     */
    public static native boolean nativeEnableAntiMethodHandle();

    /**
     * AntiMethodHandle：用 JNI DefineClass 把 LOSAmhBridge 定义进引导类加载器并启用（loader=null）
     */
    public static native boolean nativeDefineAmhBridge(byte[] bridgeBytes);

    /**
     * 通用：把自包含类定义进引导类加载器（资源解密层 LosResDec 用）
     */
    public static native boolean nativeDefineBootClass(String className, byte[] classBytes);

    /**
     * 诊断：打印 MemberName$Factory 三个 resolve 方法的运行时字节码长度（判断重定义是否生效）
     */
    public static native void nativeDumpResolveBytecode(Class<?> factory);

    /**
     * Native replaceClass：由 C++ 读取模板 klass 指针并写入目标对象（方式 6）
     */
    public static native boolean nativeReplaceClass(Object obj, Class<?> targetClass);

    /**
     * 获取对象的本地内存地址（oop），供 VarHandle/MemorySegment 方式使用
     */
    public static native long nativeGetObjectAddress(Object obj);

    /**
     * GuardCore 守护状态查询（打包计数器）：
     * bits 48-55 rebindCount（native 重绑定成功次数）, 40-47 rebindFail,
     * 32-39 remoteThread（可疑模块外线程）, 24-31 foreignDr（敌方 DR 硬件断点）,
     * 16-23 debugDetect（调试器检测）, 8-15 textTamper（本 DLL .text 被篡改并恢复）,
     * 0-7  hookTamper（hook 被摘除/篡改并自愈次数）
     */
    public static native long nativeGetGuardStatus();

    private static void loadAndInitInstrumentationGuard() {
        try {
            if (!kgDllLoaded && LOSEarlyWindowProvider.kgDllEarlyLoaded) {
                kgDllLoaded = true;
            }
            if (!kgDllLoaded) {
                kgDllLoaded = loadNativeDll();
            }
            if (kgDllLoaded) {
                earlyVerbose("initializing instrumentation guard...");
                boolean instHooked = nativeInitInstrumentationGuard(new String[]{
                        "cpw.mods.modlauncher.", "net.minecraftforge.", "com.lx.loveofszh."
                });
                nativeRetryInstrNatives();
                nativeMethodsBound = true;
                instrumentationAvailable = instHooked;
                earlyVerbose("guard init: instHooked=" + instHooked);
            } else {
                // System.load() 失败，可能是因为 DLL 已被 LAYER SERVICE 加载
                // 尝试通过 bridge 调用 LAYER SERVICE 中的 TransformService 的 native 方法
                setupBridgeToLayerService();
                if (bridgeClass != null) {
                    System.out.println("[LOS] bridge to LAYER SERVICE TransformService established");
                } else {
                    System.out.println("[LOS] DLL not loaded, skipping guard init");
                }
            }
        } catch (Throwable t) {
            System.out.println("[LOS] native guard init failed");
            t.printStackTrace(System.out);
        }

        if (LOSEarlyWindowProvider.cleanServiceEnabled) {
            try {
                cleanupRegisteredTransformers();
            } catch (Throwable t) {
                System.out.println("[LOS] guard cleanup failed");
                t.printStackTrace(System.out);
            }
        }
    }

    @SuppressWarnings("unchecked")
    public static boolean cleanupRegisteredTransformers() {
        // 收集 JVM 内所有可触及的 Instrumentation 实例，逐个清除其中的非可信 CFLH transformer。
        // 敌方（downSteve_ReCode → net.rain.*）通过自己的 JVMTI agent 在启动早期注册 11 个
        // ClassFileTransformer（AllReturn / UniversalBlocker / ...），把我们的
        // TransformService.read() / LOSEarlyWindowProvider.readClassBytes() 掏空成
        // return new Byte[0] → VerifyError: Bad return type（2026-08-15 生产实测）。
        // 必须清除，且要在任何 com.lx 类被链接之前完成（TransformService.initialize 早期调用）。
        java.util.LinkedHashMap<Object, String> candidates = new java.util.LinkedHashMap<>();
        java.util.Set<Object> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        // 1) sun.instrument.InstrumentationImpl 的静态字段（JDK 内部实例表，字段名随版本变，
        //    逐字段扫描而非硬编码字段名）
        try {
            harvestFromClass(candidates, seen, Class.forName("sun.instrument.InstrumentationImpl"),
                    "InstrumentationImpl.statics", 0);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
        }
        // 2) DownSteve 的持有者（其 JVMTI agent premain 把实例存入 INST）
        try {
            Class<?> rb = Class.forName("net.rain.loader.RainEarlyBootstrap", false,
                    TransformService.class.getClassLoader());
            harvestFromClass(candidates, seen, rb, "RainEarlyBootstrap.statics", 0);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
        }
        // 3) 历史敌方/兼容持有者
        try {
            Class<?> holderClass = Class.forName("jzbds.nineonewither.C.InstrumentationHolder");
            harvestFromClass(candidates, seen, holderClass, "InstrumentationHolder.statics", 0);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
        }
        try {
            java.lang.invoke.VarHandle instHandle = Helper.getStaticVarHandle(
                    Class.forName("jdk.internal.module.Modules"), "instrumentation",
                    java.lang.instrument.Instrumentation.class);
            if (instHandle != null) {
                Object inst = instHandle.get();
                if (inst != null) candidates.putIfAbsent(inst, "Modules.instrumentation");
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
        }

        int totalRemovedAll = 0;
        sun.misc.Unsafe unsafe = Helper.getUnsafeInstance();
        if (unsafe == null) return false;

        // 0) 先清上一轮缓存下来的 TransformerManager（即使敌方后来把
        //    InstrumentationImpl 的 manager 字段置空，JVM 的 CFLH 回调仍持有这些
        //    manager 对象，必须按对象身份直接清其内部列表才真正停掉敌方 transformer）
        for (Object mgr : PURGE_MANAGERS.toArray()) {
            try {
                totalRemovedAll += cleanOneManager(unsafe, mgr, null, null, "cached");
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
            }
        }

        for (java.util.Map.Entry<Object, String> e : candidates.entrySet()) {
            Object instrumentation = e.getKey();
            try {
                Class<?> instrClass = instrumentation.getClass();
                java.lang.reflect.Method removeMethod = null;
                try {
                    removeMethod = instrClass.getMethod("removeTransformer",
                            Class.forName("java.lang.instrument.ClassFileTransformer"));
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
                }

                String[][] managerFieldGroups = {
                        {"mTransformerManager"},
                        {"mRetransformableTransformerManager", "mRetransfomableTransformerManager"},
                };

                int totalRemoved = 0;
                for (String[] fieldNames : managerFieldGroups) {
                    for (String mgrFieldName : fieldNames) {
                        try {
                            java.lang.reflect.Field mgrField = instrClass.getDeclaredField(mgrFieldName);
                            long mgrOffset = unsafe.objectFieldOffset(mgrField);
                            Object mgr = unsafe.getObject(instrumentation, mgrOffset);
                            if (mgr != null) {
                                PURGE_MANAGERS.add(mgr);
                                int removed = cleanOneManager(unsafe, mgr, removeMethod, instrumentation, mgrFieldName);
                                totalRemoved += removed;
                                break;
                            }
                        } catch (NoSuchFieldException ex) {
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
                        }
                    }
                }
                if (totalRemoved > 0) {
                    System.out.println("[LOS] transformer purge [" + e.getValue() + "]: removed "
                            + totalRemoved + " foreign transformer(s)");
                }
                totalRemovedAll += totalRemoved;
            } catch (Throwable t) {
                System.out.println("[LOS] guard cleanup failed [" + e.getValue() + "]: " + t);
            }
        }
        return totalRemovedAll > 0;
    }

    /**
     * 泛化收割：从 clazz 的静态字段出发，递归收集 Instrumentation 实例
     * （含包装类 indirection，深度受限、按对象身份去重，不依赖具体字段名）。
     */
    private static void harvestFromClass(java.util.LinkedHashMap<Object, String> out,
                                         java.util.Set<Object> seen, Class<?> clazz,
                                         String tag, int depth) {
        if (clazz == null || depth > 3) return;
        if (seen.contains(clazz)) return;
        seen.add(clazz);
        sun.misc.Unsafe u = Helper.getUnsafeInstance();
        if (u == null && !com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) return;
        try {
            // 字段枚举 native 优先；静态字段读值走 getObjectStaticField，UNSAFE 偏移链兜底
            for (String fn : com.lx.loveofszh.util.EntityUtil.enumFieldNames(clazz)) {
                try {
                    Object v = null;
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        v = com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(clazz, fn);
                    }
                    if (v == null && u != null) {
                        java.lang.reflect.Field f = clazz.getDeclaredField(fn);
                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        Object base = u.staticFieldBase(f);
                        long off = u.staticFieldOffset(f);
                        v = u.getObject(base, off);
                    }
                    harvestObject(out, seen, v, tag + "." + fn, depth + 1);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
        }
    }

    private static void harvestObject(java.util.LinkedHashMap<Object, String> out,
                                      java.util.Set<Object> seen, Object v,
                                      String tag, int depth) {
        if (v == null || depth > 3) return;
        if (seen.contains(v)) return;
        seen.add(v);
        if (v instanceof java.lang.instrument.Instrumentation) {
            out.putIfAbsent(v, tag);
            return;
        }
        if (v instanceof java.util.List) {
            for (Object o : (java.util.List<?>) v) harvestObject(out, seen, o, tag, depth + 1);
            return;
        }
        if (v instanceof Object[]) {
            for (Object o : (Object[]) v) harvestObject(out, seen, o, tag, depth + 1);
            return;
        }
        if (v instanceof java.util.Map) {
            for (Object o : ((java.util.Map<?, ?>) v).values()) harvestObject(out, seen, o, tag, depth + 1);
            return;
        }
        // 包装对象：只在类名可信范围内继续下钻，避免遍历全世界
        String cn = v.getClass().getName();
        if (cn.startsWith("sun.instrument.") || cn.startsWith("net.rain.")
                || cn.startsWith("jzbds.") || cn.startsWith("java.lang.instrument.")) {
            sun.misc.Unsafe u = Helper.getUnsafeInstance();
            if (u == null && !com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) return;
            try {
                // 字段枚举 native 优先；实例字段读值走 getObjectField，UNSAFE 偏移链兜底
                for (String fn : com.lx.loveofszh.util.EntityUtil.enumFieldNames(v.getClass())) {
                    try {
                        Object iv = null;
                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                            iv = com.lx.loveofszh.jni.NativeUnsafe.getObjectField(v, fn);
                        }
                        if (iv == null && u != null) {
                            java.lang.reflect.Field f = v.getClass().getDeclaredField(fn);
                            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                            iv = u.getObject(v, u.objectFieldOffset(f));
                        }
                        harvestObject(out, seen, iv, tag + "." + fn, depth + 1);
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ignored);
            }
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean REARMOR_STARTED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * 卡死取证：启动 40s 后若游戏仍未就绪（模型烘焙/资源重载阶段随机卡死），
     * 自动把全部线程栈 + 死锁环 dump 到游戏目录 los_hang_dump.txt（每次运行只写一次）。
     */
    private static final java.util.concurrent.atomic.AtomicBoolean HANG_DUMPED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final long REARMOR_START_MS = System.currentTimeMillis();

    // ==================== 游戏无响应 20s 自动 dump（运行期心跳监控） ====================
    // 主线程（Render thread）每帧更新心跳时间戳；监控线程发现心跳停滞超 20s
    // 即判定无响应，dump 全线程栈（每次运行只写一次，文件名带时间戳防覆盖）。

    private static volatile long MAIN_HEARTBEAT_MS = System.currentTimeMillis();
    private static volatile boolean hangMonitorStarted = false;

    /**
     * 主线程心跳：由 Mixins$GameLoadFinishedMixin 的 Minecraft tick 每帧调用（幂等启动监控）。
     */
    public static void heartbeatMain() {
        MAIN_HEARTBEAT_MS = System.currentTimeMillis();
        if (!hangMonitorStarted) {
            synchronized (TransformService.class) {
                if (hangMonitorStarted) return;
                hangMonitorStarted = true;
            }
            Thread monitor = new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(1000);
                        long silent = System.currentTimeMillis() - MAIN_HEARTBEAT_MS;
                        // 20s 无心跳 → 无响应。dump 用独立线程做：主线程已卡死，
                        // getAllStackTraces 对卡死线程取栈是安全的（safepoint 由各线程自己到达）。
                        if (silent >= 20_000 && HANG_DUMPED.compareAndSet(false, true)) {
                            System.out.println("[LOS] main thread unresponsive " + (silent / 1000)
                                    + "s — dumping all thread stacks");
                            Thread dumper = new Thread(TransformService::dumpHangStacksForce,
                                    "LOS-HangDumper");
                            dumper.setDaemon(true);
                            dumper.start();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("TransformService.heartbeatMain", ignored);
                    }
                }
            }, "LOS-HangMonitor");
            monitor.setDaemon(true);
            monitor.start();
        }
    }

    /**
     * 强制 dump（绕过 HANG_DUMPED 的一次性限制由调用方控制），文件名带时间戳防覆盖。
     */
    private static void dumpHangStacksForce() {
        try {
            java.io.File f = new java.io.File("los_hang_dump_"
                    + System.currentTimeMillis() + ".txt");
            try (java.io.PrintWriter w = new java.io.PrintWriter(
                    new java.io.OutputStreamWriter(new java.io.FileOutputStream(f),
                            java.nio.charset.StandardCharsets.UTF_8))) {
                w.println("LOS hang dump @ " + new java.util.Date()
                        + " (main heartbeat silent for "
                        + ((System.currentTimeMillis() - MAIN_HEARTBEAT_MS) / 1000) + "s)");
                java.lang.management.ThreadMXBean mx =
                        java.lang.management.ManagementFactory.getThreadMXBean();
                try {
                    long[] dead = mx.findDeadlockedThreads();
                    if (dead != null && dead.length > 0) {
                        w.println("JVM DEADLOCK DETECTED, thread ids: "
                                + java.util.Arrays.toString(dead));
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.dumpHangStacksForce", ignored);
                }
                for (java.util.Map.Entry<Thread, StackTraceElement[]> e
                        : Thread.getAllStackTraces().entrySet()) {
                    Thread th = e.getKey();
                    w.println();
                    w.println("\"" + th.getName() + "\" #" + th.getId() + " "
                            + th.getState() + " daemon=" + th.isDaemon());
                    for (StackTraceElement el : e.getValue()) {
                        w.println("    at " + el);
                    }
                }
            }
            System.out.println("[LOS] hang dump written: " + f.getAbsolutePath());
        } catch (Throwable t) {
            System.out.println("[LOS] hang dump failed: " + t);
        }
    }

    /**
     * 周期性重装甲：敌方（UltimateDefenseService.scheduleDelayedHijack）会延时重新劫持
     * LaunchPluginHandler.plugins / 重新注册 transformer，daemon 每 3s 重扫一次。
     * 顺带承担卡死取证（40s 未就绪 → 线程栈 dump）。
     */
    private static void startReArmorDaemon() {
        if (!REARMOR_STARTED.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(3000);
                    // transformer 列表清理每轮都做：JDK 的 TransformerManager.transform
                    // 走快照迭代，移除操作不会与正在进行的类加载冲突。
                    cleanupRegisteredTransformers();
                    // 反制 pig2mod 摘除 LOS 的 LaunchPlugin / 自还原 ClassFileTransformer
                    reassertSelfRegistration();
                    // serviceLookup / launchPlugins 剪除门控到启动 60s 后：
                    // 启动期 ModLauncher 仍在用这些 Map 做 gatherTransformers /
                    // computeLaunchPluginTransformerSet，中途删条目会与类变换并发冲突
                    // （生产实测疑与 ModelBakery 阶段随机卡死相关）。
                    // 同样要过 clean-service 门控（此前只按 60s 时间条件，绕过了开关）
                    if (System.currentTimeMillis() - REARMOR_START_MS > 60_000
                            && com.lx.loveofszh.service.LOSConfig.isEnabled("clean-service")) {
                        EnemyPurge.pruneAuthoritativeServiceLookup();
                        EnemyPurge.pruneAuthoritativeLaunchPlugins();
                    }
                    if (!HANG_DUMPED.get()
                            && System.currentTimeMillis() - REARMOR_START_MS > 40_000) {
                        dumpHangStacks();
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.startReArmorDaemon", ignored);
                }
            }
        }, "LOS-ReArmor");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 全线程栈 + JVM 死锁检测，输出到游戏目录 los_hang_dump.txt（不依赖 jstack）。
     */
    private static void dumpHangStacks() {
        if (!HANG_DUMPED.compareAndSet(false, true)) return;
        try {
            java.io.File f = new java.io.File("los_hang_dump.txt");
            try (java.io.PrintWriter w = new java.io.PrintWriter(
                    new java.io.OutputStreamWriter(new java.io.FileOutputStream(f),
                            java.nio.charset.StandardCharsets.UTF_8))) {
                w.println("LOS hang dump @ " + new java.util.Date());
                java.lang.management.ThreadMXBean mx =
                        java.lang.management.ManagementFactory.getThreadMXBean();
                try {
                    long[] dead = mx.findDeadlockedThreads();
                    if (dead != null && dead.length > 0) {
                        w.println("JVM DEADLOCK DETECTED, thread ids: "
                                + java.util.Arrays.toString(dead));
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.dumpHangStacks", ignored);
                }
                for (java.util.Map.Entry<Thread, StackTraceElement[]> e
                        : Thread.getAllStackTraces().entrySet()) {
                    Thread th = e.getKey();
                    w.println();
                    w.println("\"" + th.getName() + "\" #" + th.getId() + " "
                            + th.getState() + " daemon=" + th.isDaemon());
                    for (StackTraceElement el : e.getValue()) {
                        w.println("    at " + el);
                    }
                }
            }
            System.out.println("[LOS] hang dump written: " + f.getAbsolutePath());
        } catch (Throwable t) {
            System.out.println("[LOS] hang dump failed: " + t);
        }
    }

    @SuppressWarnings("unchecked")
    private static int cleanOneManager(sun.misc.Unsafe unsafe, Object manager,
                                       java.lang.reflect.Method removeMethod,
                                       Object instrumentation, String mgrName) {
        try {
            java.util.List<Object> transformerList = null;
            Object[] transformerArray = null;
            try {
                java.lang.reflect.Field listField = manager.getClass().getDeclaredField("mTransformerList");
                long listOffset = unsafe.objectFieldOffset(listField);
                Object raw = unsafe.getObject(manager, listOffset);
                if (raw instanceof java.util.List) {
                    transformerList = (java.util.List<Object>) raw;
                } else if (raw instanceof Object[]) {
                    transformerArray = (Object[]) raw;
                } else if (raw != null) {
                    return 0;
                }
            } catch (Throwable t) {
                return 0;
            }
            if (transformerList == null && transformerArray == null) {
                return 0;
            }

            long tfOffset = -1;
            int removed = 0;
            int count = transformerList != null ? transformerList.size() : transformerArray.length;

            for (int i = 0; i < count; i++) {
                Object info = transformerList != null ? transformerList.get(i) : transformerArray[i];
                if (info == null) continue;

                if (tfOffset < 0) {
                    try {
                        java.lang.reflect.Field tfField = info.getClass().getDeclaredField("mTransformer");
                        tfOffset = unsafe.objectFieldOffset(tfField);
                    } catch (Throwable t) {
                        return removed;
                    }
                }

                Object transformer = unsafe.getObject(info, tfOffset);
                if (transformer == null) continue;

                String className = transformer.getClass().getName();
                boolean trusted = false;
                for (String prefix : TRUSTED_PACKAGES) {
                    if (className.startsWith(prefix)) {
                        trusted = true;
                        break;
                    }
                }
                if (!trusted) {
                    if (removeMethod != null) {
                        try {
                            removeMethod.invoke(instrumentation, transformer);
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("TransformService.dumpHangStacks", ignored);
                        }
                    }
                    removed++;
                }
            }

            if (transformerList != null && removed > 0 && tfOffset >= 0) {
                try {
                    java.util.Iterator<Object> it = transformerList.iterator();
                    while (it.hasNext()) {
                        Object info = it.next();
                        if (info == null) continue;
                        Object t = unsafe.getObject(info, tfOffset);
                        if (t != null) {
                            String cn = t.getClass().getName();
                            boolean ok = false;
                            for (String prefix : TRUSTED_PACKAGES) {
                                if (cn.startsWith(prefix)) {
                                    ok = true;
                                    break;
                                }
                            }
                            if (!ok) it.remove();
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.dumpHangStacks", ignored);
                }
            }

            return removed;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static synchronized boolean registerIntoLaunchPluginHandler(TransformService self) {
        if (self != null) SELF = self;
        if (pluginRegistered) {
            return true;
        }
        try {

            VarHandle launcherVH = Helper.getStaticVarHandle(
                    Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return false;
            Launcher launcher = (Launcher) launcherVH.get();
            if (launcher == null) return false;


            VarHandle launchPluginsVH = Helper.getVarHandle(
                    Launcher.class, "launchPlugins", LaunchPluginHandler.class);
            if (launchPluginsVH == null) return false;
            LaunchPluginHandler handler = (LaunchPluginHandler) launchPluginsVH.get(launcher);
            if (handler == null) return false;


            VarHandle pluginsVH = Helper.getVarHandle(
                    LaunchPluginHandler.class, "plugins", Map.class);
            if (pluginsVH == null) return false;
            @SuppressWarnings("unchecked")
            Map<String, ILaunchPluginService> plugins =
                    (Map<String, ILaunchPluginService>) pluginsVH.get(handler);
            if (plugins == null) return false;


            String key = self.name();
            ILaunchPluginService existing = plugins.get(key);
            if (existing == self) {
                pluginRegistered = true;
                return true;
            }
            plugins.put(key, self);
            // 反制 pig2mod MyLaunchPluginsMap：其 put 会把 LOS 判定为"其他坏 mod"而拒绝写入。
            // 若 put 后仍未写入（被敌方 Map.put 拦截），用 HashMap.put 直写绕过覆写。
            if (plugins.get(key) != self) {
                try {
                    java.lang.reflect.Method rawPut =
                            java.util.HashMap.class.getDeclaredMethod("put", Object.class, Object.class);
                    rawPut.setAccessible(true);
                    rawPut.invoke(plugins, key, self);
                    System.out.println("[LOS] launch plugin registered via HashMap.put bypass (hostile map detected)");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.registerIntoLaunchPluginHandler", ignored);
                }
            }
            pluginRegistered = true;
            return true;
        } catch (Throwable t) {
            System.out.println("[LOS] plugin registration failed");
            t.printStackTrace(System.out);
            return false;
        }
    }

    /**
     * 反制 pig2mod 对 LOS 字节码注入链的摘除：
     * - MyLaunchPluginsMap.put 把 LOS 的 LaunchPlugin 判定为"其他坏 mod"而拒绝写入 → 重注册
     * - killOtherXform 从 InstrumentationImpl 移除 LOS 的自还原 ClassFileTransformer → 重注册
     * 幂等、可由 ReArmor daemon / fullGuardCleanup 周期性调用。
     */
    public static void reassertSelfRegistration() {
        try {
            reassertLaunchPlugin();
        } catch (Throwable t) {
            System.out.println("[LOS] reassert launch plugin failed: " + t);
        }
        try {
            reassertRestoreTransformer();
        } catch (Throwable t) {
            System.out.println("[LOS] reassert restore transformer failed: " + t);
        }
    }

    /**
     * 重新断言 LOS 的 LaunchPlugin（0_loveofszh）确实存在于 LaunchPluginHandler.plugins 中。
     */
    private static void reassertLaunchPlugin() {
        TransformService self = SELF;
        if (self == null) return;
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return;
            Launcher launcher = (Launcher) launcherVH.get();
            if (launcher == null) return;

            VarHandle launchPluginsVH = Helper.getVarHandle(
                    Launcher.class, "launchPlugins", LaunchPluginHandler.class);
            if (launchPluginsVH == null) return;
            LaunchPluginHandler handler = (LaunchPluginHandler) launchPluginsVH.get(launcher);
            if (handler == null) return;

            VarHandle pluginsVH = Helper.getVarHandle(LaunchPluginHandler.class, "plugins", Map.class);
            if (pluginsVH == null) return;
            @SuppressWarnings("unchecked")
            Map<String, ILaunchPluginService> plugins =
                    (Map<String, ILaunchPluginService>) pluginsVH.get(handler);
            if (plugins == null) return;

            String key = self.name();
            if (plugins.get(key) == self) return; // 已注册
            plugins.put(key, self);
            // 反制 MyLaunchPluginsMap.put 拦截
            if (plugins.get(key) != self) {
                try {
                    java.lang.reflect.Method rawPut =
                            java.util.HashMap.class.getDeclaredMethod("put", Object.class, Object.class);
                    rawPut.setAccessible(true);
                    rawPut.invoke(plugins, key, self);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.reassertLaunchPlugin", ignored);
                }
            }
            if (plugins.get(key) == self) {
                System.out.println("[LOS] reassert launch plugin: 0_loveofszh re-registered");
            }
        } catch (Throwable t) {
            System.out.println("[LOS] reassert launch plugin failed: " + t);
        }
    }

    /**
     * 若 LOS 的自还原 ClassFileTransformer 被 killOtherXform 移除，则重新注册。
     */
    private static void reassertRestoreTransformer() {
        java.lang.instrument.ClassFileTransformer tf = cfTransformer;
        Instrumentation inst = cfInstrumentation;
        if (tf == null || inst == null) return;
        if (!isTransformerMissing(inst, tf)) return;
        try {
            inst.addTransformer(tf, true);
            System.out.println("[LOS] reassert transformer: re-registered LOS ClassFileTransformer");
        } catch (Throwable t) {
            System.out.println("[LOS] reassert transformer failed: " + t);
        }
    }

    /**
     * 返回 true 当且仅当能确定 tf 已不在 InstrumentationImpl 的 manager 中（且 manager 非空）。
     */
    private static boolean isTransformerMissing(Instrumentation inst,
                                                java.lang.instrument.ClassFileTransformer tf) {
        try {
            Class<?> impl = Class.forName("sun.instrument.InstrumentationImpl");
            sun.misc.Unsafe u = Helper.getUnsafeInstance();
            if (u == null) return false;
            boolean anyManager = false;
            boolean found = false;
            for (String mf : new String[]{"mRetransfomableTransformerManager", "mTransformerManager"}) {
                try {
                    java.lang.reflect.Field f = impl.getDeclaredField(mf);
                    f.setAccessible(true);
                    Object mgr = u.getObject(inst, u.objectFieldOffset(f));
                    if (mgr == null) continue;
                    anyManager = true;
                    java.lang.reflect.Field lf = mgr.getClass().getDeclaredField("mTransformerList");
                    lf.setAccessible(true);
                    Object raw = u.getObject(mgr, u.objectFieldOffset(lf));
                    java.lang.reflect.Field tfF = null;
                    if (raw instanceof java.util.List) {
                        for (Object info : (java.util.List<?>) raw) {
                            if (info == null) continue;
                            if (tfF == null) {
                                tfF = info.getClass().getDeclaredField("mTransformer");
                                tfF.setAccessible(true);
                            }
                            if (u.getObject(info, u.objectFieldOffset(tfF)) == tf) {
                                found = true;
                                break;
                            }
                        }
                    } else if (raw instanceof Object[]) {
                        for (Object info : (Object[]) raw) {
                            if (info == null) continue;
                            if (tfF == null) {
                                tfF = info.getClass().getDeclaredField("mTransformer");
                                tfF.setAccessible(true);
                            }
                            if (u.getObject(info, u.objectFieldOffset(tfF)) == tf) {
                                found = true;
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.reassertRestoreTransformer", ignored);
                }
            }
            // 无 manager（被 nuke 或本就无）→ 不重注册；有 manager 且确实缺失 → 重注册
            return anyManager && !found;
        } catch (Throwable t) {
            return false;
        }
    }

    public static synchronized MixinNext getMixin() {
        if (losMixin == null) {
            earlyVerbose("initializing MixinNext (host: Mixins.class)...");
            LOADING_MIXIN.set(Boolean.TRUE);
            try {
                losMixin = new MixinNext(com.lx.loveofszh.mixin.Mixins.class);
                earlyVerbose("MixinNext initialized: " + losMixin + ", hooks found");
            } catch (Throwable t) {
                System.out.println("[LOS] mixin init failed");
                t.printStackTrace(System.out);
            } finally {
                LOADING_MIXIN.set(Boolean.FALSE);
            }
        }
        return losMixin;
    }

    private static void probeInstrumentation() {
        java.lang.instrument.Instrumentation result = null;
        String source = null;


        try {
            Class<?> vmClass = Class.forName("jdk.internal.misc.VM");
            java.lang.invoke.MethodHandle getInstMH = Helper.getStaticMethodHandle(
                    vmClass, "getInstrumentation",
                    java.lang.invoke.MethodType.methodType(java.lang.instrument.Instrumentation.class));
            if (getInstMH != null) {
                java.lang.instrument.Instrumentation inst =
                        (java.lang.instrument.Instrumentation) getInstMH.invoke();
                if (inst != null) {
                    result = inst;
                    source = "VM.getInstrumentation()";
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.probeInstrumentation", ignored);
        }


        if (result == null) {
            try {
                java.lang.invoke.VarHandle vh = Helper.getStaticVarHandle(
                        Class.forName("jdk.internal.module.Modules"), "instrumentation",
                        java.lang.instrument.Instrumentation.class);
                if (vh != null) {
                    java.lang.instrument.Instrumentation inst =
                            (java.lang.instrument.Instrumentation) vh.get();
                    if (inst != null) {
                        result = inst;
                        source = "Modules.instrumentation";
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.probeInstrumentation", ignored);
            }
        }


        if (result == null) {
            try {
                Class<?> holderClass = Class.forName("jzbds.nineonewither.C.InstrumentationHolder", false,
                        Thread.currentThread().getContextClassLoader());
                java.lang.invoke.VarHandle vh = Helper.getStaticVarHandle(
                        holderClass, "instrumentation", java.lang.instrument.Instrumentation.class);
                if (vh != null) {
                    java.lang.instrument.Instrumentation inst =
                            (java.lang.instrument.Instrumentation) vh.get();
                    if (inst != null) {
                        result = inst;
                        source = "InstrumentationHolder";
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.probeInstrumentation", ignored);
            }
        }


        if (result != null) {
        } else {
        }
    }

    private static String formatGuardStatus(int v) {
        if (v == -1) return "GetEnv-not-hooked";
        if (v == -2) return "jvmti-not-hooked";
        int jvmtiIC = (v >> 16) & 0xFFFF;
        int getEnvPC = v & 0xFFFF;
        int blockedXform = nativeGetBlockedTransformCount();
        int redefBlocked = (blockedXform >> 16) & 0xFFFF;
        int retransBlocked = blockedXform & 0xFFFF;
        int losRestored = nativeGetLosRestoreCount();
        int losHookCalls = nativeGetLosHookCalls();
        return "jvmtiIC=" + jvmtiIC + " getEnvPC=" + getEnvPC
                + " redefBlocked=" + redefBlocked + " retransBlocked=" + retransBlocked
                + " losRst=" + losRestored + " losHk=" + losHookCalls;
    }

    public static void printGuardStatus(String tag) {
    }

    // enterKlassWrite/exitKlassWrite/protectKlassPtr/unprotectKlassPtr 已移除（NativeKlassPtrProtect 完整移除）

    public static void registerOriginalBytecode(String className, byte[] bytecode) {
        try {
            nativeRegisterOriginal(className, bytecode);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.registerOriginalBytecode", ignored);
        }
    }

    /**
     * 获取 Mod 的 ClassLoader（TransformingClassLoader）。
     */
    public static ClassLoader getModLoader() {
        try {
            return Thread.currentThread().getContextClassLoader();
        } catch (Throwable t) {
            return TransformService.class.getClassLoader();
        }
    }

    public static void withKlassWrite(Object protect, Runnable action) {
        action.run();
    }

    private static boolean loadNativeDll() {
        if (kgDllLoaded) return true;
        kgDllLoaded = LOSNativeBridge.ensureLoaded();
        return kgDllLoaded;
    }

    public static void markDllLoaded() {
        kgDllLoaded = true;
        LOSNativeBridge.markLoaded();
    }

    public static boolean isDllLoaded() {
        return kgDllLoaded;
    }

    /**
     * Instrumentation 是否可用（RetransformClass/RedefineClass 等命令需要它）
     */
    public static boolean isInstrumentationAvailable() {
        // 如果 bridge 已建立，查询 LAYER SERVICE 的 instrumentationAvailable
        if (bridgeClass != null && !nativeMethodsBound) {
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("instrumentationAvailable");
                f.setAccessible(true);
                return f.getBoolean(null);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.isInstrumentationAvailable", ignored);
            }
        }
        return instrumentationAvailable;
    }

    static void log(String msg) {
        LOSTrace.log(msg);
    }

    static void log(String msg, Throwable t) {
        LOSTrace.log(msg, t);
    }

    static void initService() {
        if (svcInitialized) {
            return;
        }
        svcInitialized = true;
        readAllClasses();
        initClassFixer();
    }

    /**
     * Service 层加载入口：读取伪目录加密类 → native 解密 → 定义到 mod loader。
     * 由 @Mod 构造器最先调用，确保游戏逻辑类在首次引用前已定义。
     */
    public static void bootServiceLayer() {
        initHiddenClassSupport();
        if (!svcInitialized) {
            svcInitialized = true;
            readAllClasses();
        }
        defineAllClassesEarly();
        startHiddenServiceOnce();
    }

    /**
     * initialize() 早期调用（bootServiceLayer 之前）：只定义类，幂等。
     * 混淆包下 MixinNext 的 host Util 等在 TransformService.initialize 期即被引用，
     * 必须比 @Mod 构造器更早完成定义。HiddenService 不在此启动（依赖游戏就绪）。
     */
    static void bootServiceLayerEarlyDefine() {
        if (!svcInitialized) {
            svcInitialized = true;
            readAllClasses();
        }
        defineAllClassesEarly();
    }

    private static volatile boolean svcHiddenServiceStarted = false;

    static void defineAllClassesEarly() {
        if (svcAllClassesDefined || svcAllClasses.isEmpty()) {
            return;
        }
        svcAllClassesDefined = true;
        log("Defining all classes (" + svcAllClasses.size() + ") - Minecraft is loaded...");

        for (Map.Entry<String, byte[]> entry : svcAllClasses.entrySet()) {
            String classEntry = entry.getKey();
            byte[] bytecode = entry.getValue();
            try {
                // 统一按普通类定义到 mod loader，保证 .class 字面量引用（含 recode 包）可解析
                Class<?> cls = defineClassRaw(classEntry, bytecode, false);
            } catch (Throwable t) {
                if (t instanceof LinkageError) {
                    log("Class already loaded, skipping: " + classEntry);
                } else {
                    log("Failed to define class: " + classEntry, t);
                }
            }
        }

        log("All classes defined");
    }

    static void startHiddenServiceOnce() {
        if (svcHiddenServiceStarted) {
            return;
        }
        svcHiddenServiceStarted = true;
        try {
            svcHiddenServiceClass = HiddenService.class;
            svcHiddenServiceInstance = new HiddenService();
            ((HiddenService) svcHiddenServiceInstance).start();
            log("HiddenService started (inlined): " + HiddenService.class.getName());
        } catch (Throwable t) {
            log("Failed to start HiddenService", t);
        }
    }

    private static void readAllClasses() {
        log("Reading encrypted game-logic classes...");
        try {
            String jarPath = Helper.getJarPath(TransformService.class);
            log("Jar path: " + jarPath);

            try (JarFile jar = new JarFile(jarPath)) {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    // 伪目录条目（含 "__losz" 子目录）即 Service 层负责定义、native 解密的加密游戏逻辑类
                    if (name.contains("/__losz/") && name.endsWith(".class")) {
                        byte[] enc = readClassBytes(jar, name);
                        if (enc != null) {
                            svcAllClasses.put(name, enc);
                        }
                    }
                }
            }
            log("Read " + svcAllClasses.size() + " encrypted class bytecodes");
        } catch (Throwable t) {
            log("Failed to read classes from JAR", t);
            throw new RuntimeException("Failed to read classes from JAR", t);
        }
    }

    private static byte[] readClassBytes(JarFile jar, String classEntry) {
        try {
            JarEntry entry = jar.getJarEntry(classEntry);
            if (entry == null) return null;
            try (InputStream is = jar.getInputStream(entry);
                 ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int len;
                while ((len = is.read(buf)) != -1) {
                    baos.write(buf, 0, len);
                }
                byte[] bytecode = baos.toByteArray();
                return bytecode;
            }
        } catch (IOException e) {
            log("Failed to read class entry: " + classEntry, e);
            return null;
        }
    }

    private static Class<?> defineClassRaw(String classEntry, byte[] encrypted, boolean hidden) {
        String internalName = resolveInternalName(classEntry);
        String className = internalName.replace('/', '.');
        byte[] decrypted = encrypted;
        try {
            byte[] dec = LOSNativeBridge.nativeDecrypt(internalName, encrypted);
            if (dec != null && dec.length >= 4
                    && (dec[0] & 0xFF) == 0xCA && (dec[1] & 0xFF) == 0xFE
                    && (dec[2] & 0xFF) == 0xBA && (dec[3] & 0xFF) == 0xBE) {
                decrypted = dec;
            }
        } catch (Throwable t) {
            log("nativeDecrypt failed for " + classEntry + ": " + t);
        }
        Class<?> result = Helper.defineClass(className, decrypted, hidden);
        log((hidden ? "Hidden" : "Normal") + " class defined: " + classEntry);
        return result;
    }

    /**
     * 从伪目录条目名还原内部类名（去掉 __losz 子目录与 .class 后缀）
     */
    private static String resolveInternalName(String classEntry) {
        if (classEntry.contains("/__losz/")) {
            classEntry = classEntry.replace("/__losz/", "/");
        }
        if (classEntry.endsWith(".class")) {
            classEntry = classEntry.substring(0, classEntry.length() - 6);
        }
        return classEntry;
    }

    private static boolean isHiddenClass(String classEntry) {
        for (String prefix : HIDDEN_CLASS_PREFIXES) {
            if (classEntry.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    static Class<?> defineHiddenClass(byte[] bytecode) {
        return Helper.defineClass(null, bytecode, true);
    }

    private static String resolveClassName(String classEntry) {
        if (classEntry.endsWith(".class")) {
            classEntry = classEntry.substring(0, classEntry.length() - 6);
        }
        return classEntry.replace('/', '.');
    }

    static Class<?> getHiddenServiceClass() {
        return svcHiddenServiceClass;
    }

    static Object getHiddenServiceInstance() {
        return svcHiddenServiceInstance;
    }

    static boolean isSvcInitialized() {
        return svcInitialized;
    }

    static boolean hasAllClassesDefined() {
        return svcAllClassesDefined;
    }

    public static void initClassFixer() {
        if (cfInitialized) {
            return;
        }
        cfInitialized = true;

        try {
            String jarPath = Helper.getJarPath(TransformService.class);
            log("Loading original bytecode from: " + jarPath);

            int count;
            try (JarFile jar = new JarFile(jarPath)) {
                Enumeration<JarEntry> entries = jar.entries();
                count = 0;
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    // 跳过伪目录条目（Service 层定义的加密游戏逻辑类，不走正常加载）
                    if (name.contains("*/")) continue;
                    if (name.startsWith("com/lx/loveofszh/") && name.endsWith(".class")) {
                        byte[] bytecode = readEntry(jar, entry);
                        if (bytecode != null) {
                            String className = entryToClassName(name);
                            // 服务层类(原名)已字节加密：native 解密后登记为原始字节码；
                            // 引导类为明文，解密结果非 CAFEBABE 则保留原样。
                            try {
                                byte[] dec = LOSNativeBridge.nativeDecrypt(name.substring(0, name.length() - 6), bytecode);
                                if (dec != null && dec.length >= 4
                                        && (dec[0] & 0xFF) == 0xCA && (dec[1] & 0xFF) == 0xFE
                                        && (dec[2] & 0xFF) == 0xBA && (dec[3] & 0xFF) == 0xBE) {
                                    bytecode = dec;
                                }
                            } catch (Throwable ignored) {
                                LOSTrace.swallowed("TransformService.initClassFixer", ignored);
                            }
                            cfOriginalBytecodes.put(className, bytecode);
                            cfOriginalCRCs.put(className, computeCRC32(bytecode));
                            registerOriginalBytecode(className, bytecode);
                            count++;
                        }
                    }
                }
            }
            log("Stored " + count + " original class bytecodes");

            // nativeRegisterOriginal 已在上面循环中对每个 LOS 类调用，
            // 把 jar 原始字节码注册到 native 端 g_class_originals。
            // classFileLoadHook 对 LOS 类会直接返回缓存的字节码，
            // 禁止 pig2mod 篡改，也不调用 Java 回调。

            registerTransformer();
        } catch (Throwable t) {
            log("Failed to initialize ClassFixer", t);
        }
    }

    private static synchronized void registerTransformer() {
        Instrumentation inst = getInstrumentation();
        if (inst == null) {
            log("Cannot register transformer: Instrumentation unavailable");
            return;
        }

        try {
            java.lang.instrument.ClassFileTransformer transformer = createTransformer();
            inst.addTransformer(transformer, true);
            log("ClassFileTransformer registered (retransform enabled)");


            int retransformed = 0;
            for (Class<?> clazz : inst.getAllLoadedClasses()) {
                try {
                    String name = clazz.getName();
                    if (name != null && name.startsWith("com.lx.loveofszh.")
                            && cfOriginalBytecodes.containsKey(name)
                            && inst.isModifiableClass(clazz)) {
                        inst.retransformClasses(clazz);
                        retransformed++;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.registerTransformer", ignored);
                }
            }
            if (retransformed > 0) {
                log("Retransformed " + retransformed + " already-loaded classes through transformer");
            }
        } catch (Throwable t) {
            log("Failed to register ClassFileTransformer", t);
        }
    }

    private static Instrumentation getInstrumentation() {
        Instrumentation inst = cfInstrumentation;
        if (inst != null) {
            return inst;
        }
        if (cfInstrumentationAttempted) {
            return null;
        }
        synchronized (CF_INSTR_LOCK) {
            if (cfInstrumentation != null) {
                return cfInstrumentation;
            }
            if (cfInstrumentationAttempted) {
                return null;
            }
            cfInstrumentationAttempted = true;

            inst = getInstrumentationViaMethodHandles();
            if (inst != null) {
                cfInstrumentation = inst;
                log("Instrumentation obtained via MethodHandles (API calls may still be blocked by native agent)");
                return inst;
            }

            log("Instrumentation unavailable (native agent blocked)");
            return null;
        }
    }

    private static Instrumentation getInstrumentationViaMethodHandles() {
        try {
            Class<?> vmClass = Class.forName("jdk.internal.misc.VM");
            MethodHandle getInstMH = Helper.getStaticMethodHandle(
                    vmClass, "getInstrumentation",
                    MethodType.methodType(Instrumentation.class));
            if (getInstMH != null) {
                Instrumentation inst = (Instrumentation) getInstMH.invoke();
                if (inst != null) {
                    return inst;
                }
            }
        } catch (Throwable t) {
        }
        return null;
    }

    private static java.lang.instrument.ClassFileTransformer createTransformer() {
        java.lang.instrument.ClassFileTransformer t = cfTransformer;
        if (t != null) return t;
        t = new java.lang.instrument.ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                    java.security.ProtectionDomain protectionDomain, byte[] classfileBuffer) {


                if (className != null && className.startsWith("com/lx/loveofszh/")) {
                    String javaName = className.replace('/', '.');
                    cfLoadedBytecodes.put(javaName, classfileBuffer.clone());
                }

                if (!className.startsWith("com/lx/loveofszh/")) {
                    return null;
                }

                String javaName = className.replace('/', '.');
                byte[] original = cfOriginalBytecodes.get(javaName);
                if (original == null) {
                    return null;
                }


                if (classfileBuffer.length == original.length) {
                    boolean same = true;
                    for (int i = 0; i < original.length; i++) {
                        if (classfileBuffer[i] != original[i]) {
                            same = false;
                            break;
                        }
                    }
                    if (same) {
                        return null;
                    }
                }

                log("Transformer blocked tampered class: " + javaName);
                return original;
            }
        };
        cfTransformer = t;
        return t;
    }

    static boolean isTampered(String className) {
        // 优先用 native 校验（g_class_originals 不可被反射清空）
        if (nativeMethodsBound) {
            try {
                byte[] loadedBytes = readLoadedBytes(className);
                if (loadedBytes != null && nativeIsTampered(className, loadedBytes)) {
                    return true;
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.isTampered", ignored);
            }
        }
        // fallback: Java CRC 校验（cfOriginalCRCs 被清空时返回 false）
        Long originalCRC = cfOriginalCRCs.get(className);
        if (originalCRC == null) {
            return false;
        }
        byte[] loadedBytes = readLoadedBytes(className);
        if (loadedBytes != null) {
            return computeCRC32(loadedBytes) != originalCRC;
        }
        return false;
    }

    /**
     * 读取类当前加载的字节码：优先 cfLoadedBytecodes 缓存，回退 classpath 读取。
     */
    private static byte[] readLoadedBytes(String className) {
        byte[] cached = cfLoadedBytecodes.get(className);
        if (cached != null) return cached;
        try {
            Class<?> clazz = Class.forName(className);
            String resourcePath = "/" + className.replace('.', '/') + ".class";
            try (InputStream is = clazz.getResourceAsStream(resourcePath)) {
                if (is != null) return readAllBytes(is);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.readLoadedBytes", ignored);
        }
        return null;
    }

    static Map<String, Boolean> scanAll() {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (String className : cfOriginalBytecodes.keySet()) {
            result.put(className, isTampered(className));
        }
        return result;
    }

    static boolean restore(String className) {
        // 优先用 native 还原（RetransformClasses 触发 ClassFileLoadHook 用 g_class_originals）
        if (nativeMethodsBound) {
            try {
                if (nativeRestore(className)) return true;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.restore", ignored);
            }
        }
        // fallback: Java RedefineClass（cfOriginalBytecodes/cfInstrumentation 被清空时失效）
        byte[] original = cfOriginalBytecodes.get(className);
        if (original != null) {
            Instrumentation inst = cfInstrumentation;
            if (inst != null) {
                try {
                    Class<?> clazz = Class.forName(className);
                    if (inst.isModifiableClass(clazz)) {
                        inst.redefineClasses(new ClassDefinition(clazz, original));
                        return true;
                    }
                } catch (Throwable t) {
                    log("Failed to redefine class: " + className, t);
                }
            }
        }
        return false;
    }

    static int restoreAll() {
        Instrumentation inst = cfInstrumentation;
        if (inst == null) {
            log("No Instrumentation available, cannot restore");
            return 0;
        }
        int fixed = 0;
        for (String className : cfOriginalBytecodes.keySet()) {
            if (restoreIfJarTampered(inst, className)) {
                fixed++;
            }
        }
        log("Restore all complete. Fixed: " + fixed);
        return fixed;
    }

    private static boolean restoreIfJarTampered(Instrumentation inst, String className) {
        byte[] original = cfOriginalBytecodes.get(className);
        Long originalCRC = cfOriginalCRCs.get(className);
        if (original == null || originalCRC == null) {
            return false;
        }


        byte[] loadedBytes = cfLoadedBytecodes.get(className);
        if (loadedBytes == null) {

            String resourcePath = "/" + className.replace('.', '/') + ".class";
            loadedBytes = readJarClassBytes(className, resourcePath);
            if (loadedBytes == null) {
                return false;
            }
        }

        if (computeCRC32(loadedBytes) == originalCRC) {
            return false;
        }

        try {
            Class<?> clazz = Class.forName(className);
            if (inst.isModifiableClass(clazz)) {
                inst.redefineClasses(new ClassDefinition(clazz, original));
                log("Restored: " + className);
                return true;
            }
        } catch (Throwable t) {

        }
        return false;
    }

    private static byte[] readJarClassBytes(String className, String resourcePath) {
        try {
            Class<?> clazz = Class.forName(className);
            try (InputStream is = clazz.getResourceAsStream(resourcePath)) {
                if (is == null) {
                    return null;
                }
                return readAllBytes(is);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    public static int forceRestoreAll() {
        Instrumentation inst = cfInstrumentation;
        if (inst == null) {
            log("No Instrumentation available, force restore skipped");
            return 0;
        }
        int fixed = 0;
        for (String className : cfOriginalBytecodes.keySet()) {
            if (forceRestoreOne(inst, className)) {
                fixed++;
            }
        }
        log("Force restore complete. Fixed: " + fixed);
        return fixed;
    }

    private static boolean forceRestoreOne(Instrumentation inst, String className) {
        byte[] original = cfOriginalBytecodes.get(className);
        if (original == null) {
            return false;
        }
        try {
            Class<?> clazz = Class.forName(className);
            if (inst.isModifiableClass(clazz)) {
                inst.redefineClasses(new ClassDefinition(clazz, original));
                return true;
            }
        } catch (Throwable t) {
        }
        return false;
    }

    private static byte[] readEntry(JarFile jar, JarEntry entry) {
        try (InputStream is = jar.getInputStream(entry);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int len;
            while ((len = is.read(buf)) != -1) {
                baos.write(buf, 0, len);
            }
            return baos.toByteArray();
        } catch (IOException e) {
            log("Failed to read entry: " + entry.getName(), e);
            return null;
        }
    }

    private static byte[] readAllBytes(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int len;
        while ((len = is.read(buf)) != -1) {
            baos.write(buf, 0, len);
        }
        return baos.toByteArray();
    }

    private static String entryToClassName(String entry) {
        if (entry.endsWith(".class")) {
            entry = entry.substring(0, entry.length() - 6);
        }
        return entry.replace('/', '.');
    }

    private static long computeCRC32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    static byte[] getOriginalBytecode(String className) {
        byte[] data = cfOriginalBytecodes.get(className);
        return data != null ? data.clone() : null;
    }

    static Long getOriginalCRC(String className) {
        return cfOriginalCRCs.get(className);
    }

    public static int getTrackedClassCount() {
        return cfOriginalBytecodes.size();
    }

    /**
     * 周期性完整性校验：扫描所有已缓存的 LOS 类，对被篡改的自动 RedefineClass 还原。
     */
    static int scanAndRestoreTampered() {
        if (!cfInitialized || cfInstrumentation == null) return 0;
        int restored = 0;
        for (String className : cfOriginalBytecodes.keySet()) {
            try {
                if (isTampered(className)) {
                    if (restore(className)) {
                        restored++;
                        log("Integrity: restored tampered class: " + className);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.scanAndRestoreTampered", ignored);
            }
        }
        return restored;
    }

    public static boolean isCfInitialized() {
        return cfInitialized;
    }

    @SuppressWarnings("unused")
    static List<byte[]> parseClassBytecodeList(byte[] classBytes) {
        List<byte[]> result = new ArrayList<>();
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(
                    new java.io.ByteArrayInputStream(classBytes));
            in.readInt();
            in.readShort();
            in.readShort();

            int cpCount = in.readShort();
            String[] cp = new String[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = in.readByte();
                switch (tag) {
                    case 1:
                        cp[i] = in.readUTF();
                        break;
                    case 7:
                        cp[i] = "#" + in.readShort();
                        break;
                    case 8:
                        cp[i] = "#" + in.readShort();
                        break;
                    case 3:
                        in.readInt();
                        break;
                    case 4:
                        in.readInt();
                        break;
                    case 5:
                        in.readLong();
                        i++;
                        break;
                    case 6:
                        in.readDouble();
                        i++;
                        break;
                    case 9:
                        in.readInt();
                        break;
                    case 10:
                        in.readInt();
                        break;
                    case 11:
                        in.readInt();
                        break;
                    case 12:
                        in.readInt();
                        break;
                    case 15:
                        in.readByte();
                        in.readShort();
                        break;
                    case 16:
                        in.readShort();
                        break;
                    case 17:
                        in.readInt();
                        break;
                    case 18:
                        in.readInt();
                        break;
                    default:
                        break;
                }
            }
            int codeCPIdx = -1;
            for (int i = 1; i < cp.length; i++) {
                if ("Code".equals(cp[i])) {
                    codeCPIdx = i;
                    break;
                }
            }

            in.readShort();
            in.readShort();
            in.readShort();
            int ifaceCount = in.readShort();
            for (int i = 0; i < ifaceCount; i++) in.readShort();
            int fieldCount = in.readShort();
            for (int i = 0; i < fieldCount; i++) {
                in.readShort();
                in.readShort();
                in.readShort();
                int attrCount = in.readShort();
                for (int j = 0; j < attrCount; j++) {
                    in.readShort();
                    int len = in.readInt();
                    in.skipBytes(len);
                }
            }
            int methodCount = in.readShort();
            for (int i = 0; i < methodCount; i++) {
                in.readShort();
                in.readShort();
                in.readShort();
                int attrCount = in.readShort();
                byte[] code = null;
                for (int j = 0; j < attrCount; j++) {
                    int nameIdx = in.readShort();
                    int attrLen = in.readInt();
                    if (nameIdx == codeCPIdx && codeCPIdx > 0) {
                        in.skipBytes(4);
                        int codeLen = in.readInt();
                        code = new byte[codeLen];
                        in.readFully(code);
                        in.skipBytes(attrLen - 8 - codeLen);
                    } else {
                        in.skipBytes(attrLen);
                    }
                }
                result.add(code != null ? code : new byte[0]);
            }
        } catch (Throwable t) {
            log("Failed to parse class bytecode list", t);
        }
        return result;
    }

    /**
     * 隐藏类支撑所需的 IMPL_LOOKUP / jla / VarHandle 一次性解析（全仓只此一份缓存）
     */
    private static synchronized void initHiddenClassSupport() {
        if (hiddenSupportInitialized) return;
        hiddenSupportInitialized = true;
        Unsafe unsafe = Helper.getUnsafeInstance();
        HIDDEN_UNSAFE = unsafe;

        Lookup lookup = null;
        try {
            // IMPL_LOOKUP 获取 native 优先，UNSAFE 偏移链兜底
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                try {
                    lookup = (Lookup) com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(Lookup.class, "IMPL_LOOKUP");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TransformService.initHiddenClassSupport", ignored);
                }
            }
            if (lookup == null && HIDDEN_UNSAFE != null) {
                Field implLookupField = Lookup.class.getDeclaredField("IMPL_LOOKUP");
                lookup = (Lookup) HIDDEN_UNSAFE.getObject(
                        HIDDEN_UNSAFE.staticFieldBase(implLookupField),
                        HIDDEN_UNSAFE.staticFieldOffset(implLookupField));
            }
            if (lookup == null || lookup.lookupModes() != -1) lookup = null;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.initHiddenClassSupport", ignored);
        }
        HIDDEN_TRUSTED = lookup;

        Object jlaInstance = null;
        MethodHandle jlaDefineClass = null;
        MethodHandle lookupConstructor = null;
        MethodHandle clDefineClass = null;
        VarHandle eetop = null;
        VarHandle className = null;
        VarHandle classModule = null;
        VarHandle classLoader = null;
        VarHandle classData = null;
        VarHandle classPackageName = null;
        VarHandle classReflectionData = null;
        VarHandle allowSecMgr = null;

        if (HIDDEN_TRUSTED != null) {
            try {
                Class<?> sharedSecrets = Class.forName("jdk.internal.access.SharedSecrets");
                VarHandle jlaVH = HIDDEN_TRUSTED.findStaticVarHandle(
                        sharedSecrets, "javaLangAccess",
                        Class.forName("jdk.internal.access.JavaLangAccess"));
                jlaInstance = jlaVH.get();

                jlaDefineClass = HIDDEN_TRUSTED.findVirtual(
                        Class.forName("jdk.internal.access.JavaLangAccess"),
                        "defineClass",
                        MethodType.methodType(Class.class,
                                ClassLoader.class, Class.class, String.class,
                                byte[].class, ProtectionDomain.class,
                                boolean.class, int.class, Object.class));

                lookupConstructor = HIDDEN_TRUSTED.findConstructor(
                        Lookup.class,
                        MethodType.methodType(void.class, Class.class, Class.class, int.class));

                clDefineClass = HIDDEN_TRUSTED.findVirtual(
                        ClassLoader.class, "defineClass",
                        MethodType.methodType(Class.class, String.class,
                                byte[].class, int.class, int.class));

                eetop = HIDDEN_TRUSTED.findVarHandle(Thread.class, "eetop", long.class);
                className = HIDDEN_TRUSTED.findVarHandle(Class.class, "name", String.class);
                classModule = HIDDEN_TRUSTED.findVarHandle(Class.class, "module", Module.class);
                classLoader = HIDDEN_TRUSTED.findVarHandle(Class.class, "classLoader", ClassLoader.class);
                classData = HIDDEN_TRUSTED.findVarHandle(Class.class, "classData", Object.class);
                classPackageName = HIDDEN_TRUSTED.findVarHandle(Class.class, "packageName", String.class);
                classReflectionData = HIDDEN_TRUSTED.findVarHandle(Class.class, "reflectionData", SoftReference.class);
                allowSecMgr = HIDDEN_TRUSTED.findStaticVarHandle(System.class, "allowSecurityManager", int.class);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.initHiddenClassSupport", ignored);
            }
        }

        HIDDEN_JLA_INSTANCE = jlaInstance;
        HIDDEN_JLA_DEFINE_CLASS = jlaDefineClass;
        HIDDEN_LOOKUP_CONSTRUCTOR = lookupConstructor;
        HIDDEN_CL_DEFINE_CLASS = clDefineClass;
        HIDDEN_EETOP = eetop;
        HIDDEN_CLASS_NAME = className;
        HIDDEN_CLASS_MODULE = classModule;
        HIDDEN_CLASS_LOADER = classLoader;
        HIDDEN_CLASS_DATA = classData;
        HIDDEN_CLASS_PACKAGE_NAME = classPackageName;
        HIDDEN_CLASS_REFLECTION_DATA = classReflectionData;
        HIDDEN_ALLOW_SECURITY_MANAGER = allowSecMgr;
    }

    public static Lookup getLookup() {
        initHiddenClassSupport();
        return HIDDEN_TRUSTED;
    }

    private static void earlyVerbose(String message) {
        if (Boolean.getBoolean("los.verbose-log")) {
            System.out.println("[LOS] " + message);
        }
    }

    public static void createHiddenThread(Runnable task, String name) {
        Thread thread = new Thread((ThreadGroup) null, task, name);
        thread.start();
        if (HIDDEN_EETOP != null) {
            HIDDEN_EETOP.set(thread, 0L);
        }
    }

    static Class<?> defineHiddenClass(byte[] bytes, String name, boolean initialize,
                                      Class<?> lookupClass, ClassLoader loader, ProtectionDomain pd,
                                      ClassOption... options) throws Throwable {
        Objects.requireNonNull(bytes);

        if (HIDDEN_TRUSTED != null) {
            try {
                Class<?> anchor = lookupClass != null ? lookupClass : TransformService.class;
                Lookup packageLookup = MethodHandles.privateLookupIn(anchor, HIDDEN_TRUSTED);
                MethodHandles.Lookup.ClassOption[] jdkOptions = toJdkClassOptions(options);
                Lookup hiddenLookup = packageLookup.defineHiddenClass(bytes, initialize, jdkOptions);
                return hiddenLookup.lookupClass();
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.createHiddenThread", ignored);
            }
        }

        if (HIDDEN_JLA_DEFINE_CLASS != null && HIDDEN_JLA_INSTANCE != null && HIDDEN_LOOKUP_CONSTRUCTOR != null) {
            try {
                Set<ClassOption> opts = Set.of(options);
                int flags = 2 | ClassOption.optionsToFlag(opts);
                if (loader == null) {
                    loader = ClassLoader.getSystemClassLoader();
                }
                if (loader == ClassLoader.getPlatformClassLoader()) {
                    flags |= 8;
                }
                Class<?> hiddenClass = (Class<?>) HIDDEN_JLA_DEFINE_CLASS.invoke(
                        HIDDEN_JLA_INSTANCE, loader,
                        lookupClass != null ? lookupClass : TransformService.class,
                        name, bytes, pd, initialize, flags, null);
                Lookup hiddenLookup = (Lookup) HIDDEN_LOOKUP_CONSTRUCTOR.invoke(hiddenClass, null, -1);
                return hiddenLookup.lookupClass();
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.createHiddenThread", ignored);
            }
        }

        if (HIDDEN_CL_DEFINE_CLASS != null) {
            if (loader == null) {
                loader = ClassLoader.getSystemClassLoader();
            }
            return defineClass(loader, name, bytes);
        }
        return null;
    }

    private static MethodHandles.Lookup.ClassOption[] toJdkClassOptions(ClassOption... options) {
        if (options == null || options.length == 0) {
            return new MethodHandles.Lookup.ClassOption[0];
        }
        MethodHandles.Lookup.ClassOption[] result = new MethodHandles.Lookup.ClassOption[options.length];
        for (int i = 0; i < options.length; i++) {
            switch (options[i]) {
                case NESTMATE:
                    result[i] = MethodHandles.Lookup.ClassOption.NESTMATE;
                    break;
                case STRONG:
                    result[i] = MethodHandles.Lookup.ClassOption.STRONG;
                    break;
            }
        }
        return result;
    }

    static Class<?> defineClass(ClassLoader loader, String name) throws Throwable {
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        return defineClass(loader, name, read(name, loader));
    }

    static Class<?> defineClass(ClassLoader loader, String name, byte[] bytes) throws Throwable {
        return (Class<?>) HIDDEN_CL_DEFINE_CLASS.invokeExact(loader, name, bytes, 0, bytes.length);
    }

    static void putClass(Object o, Class<?> clazz) {
        if (o != null && clazz != null && o.getClass() != clazz) {
            try {
                Method m = HIDDEN_UNSAFE.getClass().getDeclaredMethod("ensureClassInitialized", Class.class);
                m.invoke(HIDDEN_UNSAFE, clazz);
                int klassPtr = HIDDEN_UNSAFE.getIntVolatile(HIDDEN_UNSAFE.allocateInstance(clazz), HIDDEN_UNSAFE.addressSize());
                HIDDEN_UNSAFE.putIntVolatile(o, HIDDEN_UNSAFE.addressSize(), klassPtr);
            } catch (Exception ex) {
                ex.printStackTrace(System.out);
            }
        }
    }

    static String getClassName(Class<?> clazz) {
        return HIDDEN_CLASS_NAME != null ? (String) HIDDEN_CLASS_NAME.get(clazz) : null;
    }

    public static void setClassName(Class<?> clazz, String newName) {
        if (HIDDEN_CLASS_NAME != null) HIDDEN_CLASS_NAME.set(clazz, newName);
    }

    static Module getClassModule(Class<?> clazz) {
        return HIDDEN_CLASS_MODULE != null ? (Module) HIDDEN_CLASS_MODULE.get(clazz) : null;
    }

    static void setClassModule(Class<?> clazz, Module newModule) {
        if (HIDDEN_CLASS_MODULE != null) HIDDEN_CLASS_MODULE.set(clazz, newModule);
    }

    static ClassLoader getClassLoader(Class<?> clazz) {
        return HIDDEN_CLASS_LOADER != null ? (ClassLoader) HIDDEN_CLASS_LOADER.get(clazz) : null;
    }

    static void setClassLoader(Class<?> clazz, ClassLoader newLoader) {
        if (HIDDEN_CLASS_LOADER != null) HIDDEN_CLASS_LOADER.set(clazz, newLoader);
    }

    static Object getClassData(Class<?> clazz) {
        return HIDDEN_CLASS_DATA != null ? HIDDEN_CLASS_DATA.get(clazz) : null;
    }

    static void setClassData(Class<?> clazz, Object newData) {
        if (HIDDEN_CLASS_DATA != null) HIDDEN_CLASS_DATA.set(clazz, newData);
    }

    static String getPackageName(Class<?> clazz) {
        return HIDDEN_CLASS_PACKAGE_NAME != null ? (String) HIDDEN_CLASS_PACKAGE_NAME.get(clazz) : null;
    }

    static void setPackageName(Class<?> clazz, String newPkg) {
        if (HIDDEN_CLASS_PACKAGE_NAME != null) HIDDEN_CLASS_PACKAGE_NAME.set(clazz, newPkg);
    }

    static SoftReference<?> getReflectionData(Class<?> clazz) {
        return HIDDEN_CLASS_REFLECTION_DATA != null ? (SoftReference<?>) HIDDEN_CLASS_REFLECTION_DATA.get(clazz) : null;
    }

    static void setReflectionData(Class<?> clazz, SoftReference<?> newData) {
        if (HIDDEN_CLASS_REFLECTION_DATA != null) HIDDEN_CLASS_REFLECTION_DATA.set(clazz, newData);
    }

    static int getAllowSecurityManager() {
        return HIDDEN_ALLOW_SECURITY_MANAGER != null ? (int) HIDDEN_ALLOW_SECURITY_MANAGER.get() : 0;
    }

    static void setAllowSecurityManager(int value) {
        if (HIDDEN_ALLOW_SECURITY_MANAGER != null) HIDDEN_ALLOW_SECURITY_MANAGER.set(value);
    }

    static byte[] read(String name, ClassLoader loader) throws IOException {
        if (name == null) {
            throw new NullPointerException("class name must not be null");
        }
        try (InputStream in = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (in == null) {
                throw new IOException("Resource not found: " + name);
            }
            return in.readAllBytes();
        }
    }

    private static String getJarPathHCH() {
        if (cachedJarPathHCH == null) {
            synchronized (JAR_PATH_LOCK_HCH) {
                if (cachedJarPathHCH == null) {
                    try {
                        cachedJarPathHCH = Helper.getJarPath(TransformService.class);
                    } catch (Throwable t) {
                        return null;
                    }
                }
            }
        }
        return cachedJarPathHCH;
    }

    public static Class<?> registerHiddenClass(Class<?> originalClass) {
        String rawName = originalClass.getName();
        int slashIdx = rawName.indexOf('/');
        String name = slashIdx > 0 ? rawName.substring(0, slashIdx) : rawName;
        Class<?> existing = HIDDEN_RE_CLASS_CACHE.get(name);
        if (existing != null) {
            return existing;
        }
        if (!REGISTERING.add(name)) {
            return null;
        }
        try {
            byte[] bytes = readFromJarHCH(name);
            if (bytes == null) {
                return null;
            }
            Class<?> hiddenCls = defineHiddenClass(bytes, name, true, originalClass, null, null);
            if (hiddenCls != null) {
                Class<?> winner = HIDDEN_RE_CLASS_CACHE.putIfAbsent(name, hiddenCls);
                return winner != null ? winner : hiddenCls;
            } else {
                return null;
            }
        } catch (Throwable t) {
            return null;
        } finally {
            REGISTERING.remove(name);
        }
    }

    public static Class<?> getHiddenReClass(String originalClassName) {
        return HIDDEN_RE_CLASS_CACHE.get(originalClassName);
    }

    private static byte[] readFromJarHCH(String className) {
        String jarPath = getJarPathHCH();
        if (jarPath == null) return null;
        String entryName = className.replace('.', '/') + ".class";
        try (JarFile jar = new JarFile(jarPath)) {
            JarEntry entry = jar.getJarEntry(entryName);
            if (entry == null) {
                return null;
            }
            try (InputStream is = jar.getInputStream(entry)) {
                return is.readAllBytes();
            }
        } catch (Exception e) {
            return null;
        }
    }

    static void replaceWithHiddenClass(Object o, Class<?> normalClass) {
        if (o == null || normalClass == null) return;
        Class<?> hiddenClass = getHiddenReClass(normalClass.getName());
        if (hiddenClass != null) {
            putClass(o, hiddenClass);
        }
    }

    enum ClassOption {
        NESTMATE,
        STRONG;

        static int optionsToFlag(Set<ClassOption> options) {
            int flags = 0;
            for (ClassOption opt : options) {
                switch (opt) {
                    case NESTMATE:
                        flags |= 1;
                        break;
                    case STRONG:
                        flags |= 2;
                        break;
                }
            }
            return flags;
        }
    }

    static final class HiddenService implements Runnable {

        private boolean running;
        private int taskCount;

        private final String taskName;
        private volatile boolean completed;
        private volatile boolean cancelled;

        private byte[] data;
        private String type;

        public HiddenService() {
            this.taskName = "unnamed";
            this.data = new byte[0];
            this.type = "empty";
        }

        public void start() {
            running = true;
        }

        public void stop() {
            running = false;
        }

        public boolean isRunning() {
            return running;
        }

        public int incrementAndGetTaskCount() {
            return ++taskCount;
        }

        public int getTaskCount() {
            return taskCount;
        }

        @Override
        public void run() {
            if (!cancelled) {
                completed = true;
            }
        }

        public void cancel() {
            cancelled = true;
        }

        public boolean isCompleted() {
            return completed;
        }

        public boolean isCancelled() {
            return cancelled;
        }

        public String getTaskName() {
            return taskName;
        }

        public byte[] getPayload() {
            return java.util.Arrays.copyOf(data, data.length);
        }

        public void setPayload(byte[] data) {
            this.data = java.util.Arrays.copyOf(data, data.length);
        }

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
        }

        public int getSize() {
            return data.length;
        }
    }

}
