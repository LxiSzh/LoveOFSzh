package com.lx.loveofszh.service;
import cpw.mods.modlauncher.LaunchPluginHandler;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IEnvironment;
import cpw.mods.modlauncher.api.ITransformationService;
import cpw.mods.modlauncher.api.ITransformer;
import cpw.mods.modlauncher.api.IncompatibleEnvironmentException;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import org.jetbrains.annotations.NotNull;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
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
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
@SuppressWarnings("rawtypes")
public final class TransformService implements ITransformationService, ILaunchPluginService {
    private static volatile boolean kgDllLoaded = false;
    private static volatile boolean instrumentationAvailable = false;
    private static volatile Class<?> bridgeClass = null;
    private static volatile java.lang.reflect.Method bridgeIsConfigHandled = null;
    private static volatile java.lang.reflect.Method bridgeGetConfig = null;
    private static volatile boolean nativeMethodsBound = false;
    private static volatile MixinNext losMixin;
    private static final ThreadLocal<Boolean> LOADING_MIXIN = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Boolean> PROCESSING_ACCEPT = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final Set<String> mixinedClassNames = ConcurrentHashMap.newKeySet();
    static {
        LOSEarlyWindowProvider.neutralizeForeignSystemProperties();
        loadAndInitInstrumentationGuard();
        initHiddenClassHelperFields();
    }
    private static final String[] TRUSTED_PACKAGES = {
            "cpw.mods.modlauncher.", "net.minecraftforge.", "com.lx.loveofszh."
    };
    private static void loadAndInitInstrumentationGuard() {
        try {
            if (!kgDllLoaded && LOSEarlyWindowProvider.kgDllEarlyLoaded) {
                kgDllLoaded = true;
            }
            if (!kgDllLoaded) {
                kgDllLoaded = loadNativeDll();
            }
            if (kgDllLoaded) {
                System.out.println("[LOS] initializing instrumentation guard...");
                boolean instHooked = nativeInitInstrumentationGuard(new String[]{
                    "cpw.mods.modlauncher.", "net.minecraftforge.", "com.lx.loveofszh."
                });
                nativeRetryInstrNatives();
                nativeMethodsBound = true;
                instrumentationAvailable = instHooked;
                System.out.println("[LOS] guard init: instHooked=" + instHooked);
            } else {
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
        try {
            cleanupRegisteredTransformers();
        } catch (Throwable t) {
            System.out.println("[LOS] guard cleanup failed");
            t.printStackTrace(System.out);
        }
    }
    private static void setupBridgeToLayerService() {
        if (nativeMethodsBound) return; 
        if (bridgeClass != null) return; 
        try {
            Class<?> found = findLayerServiceTransformServiceClass();
            if (found == null) {
                System.out.println("[LOS] bridge: LAYER SERVICE TransformService not found");
                return;
            }
            if (found == TransformService.class) {
                return;
            }
            bridgeClass = found;
            bridgeIsConfigHandled = found.getDeclaredMethod("isConfigHandledBridge", String.class);
            bridgeIsConfigHandled.setAccessible(true);
            bridgeGetConfig = found.getDeclaredMethod("getConfigBridge", String.class);
            bridgeGetConfig.setAccessible(true);
            kgDllLoaded = true;
            System.out.println("[LOS] bridge established to LAYER SERVICE TransformService: " + found.getClassLoader());
            JSNI.setupBridgeToLayerService();
        } catch (Throwable t) {
            System.out.println("[LOS] bridge setup failed");
            t.printStackTrace(System.out);
        }
    }
    private static Class<?> findLayerServiceTransformServiceClass() {
        String targetClassName = "com.lx.loveofszh.service.TransformService";
        Class<?> currentClass = TransformService.class;
        ClassLoader currentCL = currentClass.getClassLoader();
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
                            for (Module module : layer.modules()) {
                                ClassLoader moduleCL = module.getClassLoader();
                                if (moduleCL == null || moduleCL == currentCL) continue;
                                try {
                                    Class<?> cls = Class.forName(targetClassName, false, moduleCL);
                                    if (cls != currentClass) {
                                        System.out.println("[LOS] bridge: found LAYER SERVICE TransformService via ModuleLayer, classLoader=" + moduleCL);
                                        return cls;
                                    }
                                } catch (Throwable ignored) {}
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("[LOS] bridge: ModuleLayerHandler traversal failed: " + t);
        }
        ClassLoader cl = currentCL;
        while (cl != null) {
            if (cl != currentCL) {
                try {
                    Class<?> cls = Class.forName(targetClassName, false, cl);
                    if (cls != currentClass) return cls;
                } catch (Throwable ignored) {}
            }
            cl = cl.getParent();
        }
        for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
            ClassLoader tcl = t.getContextClassLoader();
            if (tcl == null || tcl == currentCL) continue;
            try {
                Class<?> cls = Class.forName(targetClassName, false, tcl);
                if (cls != currentClass) return cls;
            } catch (Throwable ignored) {}
        }
        try {
            ClassLoader launcherCL = cpw.mods.modlauncher.Launcher.class.getClassLoader();
            if (launcherCL != null && launcherCL != currentCL) {
                Class<?> cls = Class.forName(targetClassName, false, launcherCL);
                if (cls != currentClass) return cls;
            }
        } catch (Throwable ignored) {}
        return null;
    }
    static void earlyInitFromEarlyWindow() {
        if (LOSEarlyWindowProvider.kgDllEarlyLoaded) {
            kgDllLoaded = true;
            try {
                System.out.println("[LOS] early guard init from early window...");
                boolean instHooked = nativeInitInstrumentationGuard(new String[]{
                        "cpw.mods.modlauncher.", "net.minecraftforge.", "com.lx.loveofszh."
                });
                nativeRetryInstrNatives();
                nativeMethodsBound = true;
                instrumentationAvailable = instHooked;
                System.out.println("[LOS] early guard init: instHooked=" + instHooked);
            } catch (Throwable t) {
                System.out.println("[LOS] early guard init failed (native methods not bound), trying bridge");
                setupBridgeToLayerService();
                if (bridgeClass == null) {
                    t.printStackTrace(System.out);
                }
            }
        }
    }
    @SuppressWarnings("unchecked")
    private static void cleanupRegisteredTransformers() {
        Object instrumentation = null;
        try {
            java.lang.invoke.VarHandle instHandle = Helper.getStaticVarHandle(
                    Class.forName("jdk.internal.module.Modules"), "instrumentation",
                    java.lang.instrument.Instrumentation.class);
            if (instHandle != null) {
                instrumentation = instHandle.get();
            }
        } catch (Throwable ignored) {
        }
        if (instrumentation == null) {
            try {
                Class<?> holderClass = Class.forName("jzbds.nineonewither.C.InstrumentationHolder");
                java.lang.invoke.VarHandle holderVh = Helper.getStaticVarHandle(
                        holderClass, "instrumentation",
                        java.lang.instrument.Instrumentation.class);
                if (holderVh != null) {
                    instrumentation = holderVh.get();
                }
            } catch (Throwable ignored) {
            }
        }
        if (instrumentation == null) return;
        try {
            sun.misc.Unsafe unsafe = Helper.getUnsafeInstance();
            if (unsafe == null) return;
            Class<?> instrClass = instrumentation.getClass();
            java.lang.reflect.Method removeMethod = null;
            try {
                removeMethod = instrClass.getMethod("removeTransformer",
                        Class.forName("java.lang.instrument.ClassFileTransformer"));
            } catch (Throwable ignored) {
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
                            int removed = cleanOneManager(unsafe, mgr, removeMethod, instrumentation, mgrFieldName);
                            totalRemoved += removed;
                            break;
                        }
                    } catch (NoSuchFieldException e) {
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("[LOS] guard cleanup failed");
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
                }
            }
            return removed;
        } catch (Throwable t) {
            return 0;
        }
    }
    private static volatile boolean pluginRegistered = false;
    private static synchronized boolean registerIntoLaunchPluginHandler(TransformService self) {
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
            pluginRegistered = true;
            return true;
        } catch (Throwable t) {
            System.out.println("[LOS] plugin registration failed");
            t.printStackTrace(System.out);
            return false;
        }
    }
    public static synchronized MixinNext getMixin() {
        if (losMixin == null) {
            System.out.println("[LOS] initializing MixinNext (host: Util.class)...");
            LOADING_MIXIN.set(Boolean.TRUE);
            try {
                losMixin = new MixinNext(com.lx.loveofszh.util.Util.class);
                System.out.println("[LOS] MixinNext initialized: " + losMixin + ", hooks found");
            } catch (Throwable t) {
                System.out.println("[LOS] mixin init failed");
                t.printStackTrace(System.out);
            } finally {
                LOADING_MIXIN.set(Boolean.FALSE);
            }
        }
        return losMixin;
    }
    @NotNull
    @Override
    public String name() {
        return "0_loveofszh";
    }
    @Override
    public void initialize(IEnvironment environment) {
        System.out.println("[LOS] TransformService.initialize() start");
        try {
            LOSEarlyWindowProvider.ensureServiceDiscovery();
        } catch (Throwable ignored) {
        }
        try {
            LOSEarlyWindowProvider.fullGuardCleanup();
        } catch (Throwable ignored) {
        }
        registerIntoLaunchPluginHandler(this);
        System.out.println("[LOS] launch plugin registered: " + pluginRegistered);
        try {
            getMixin();
        } catch (Throwable t) {
            System.out.println("[LOS] mixin pre-init failed");
            t.printStackTrace(System.out);
        }
        probeInstrumentation();
        try {
            LOSEarlyWindowProvider.fullGuardCleanup();
        } catch (Throwable ignored) {}
        System.out.println("[LOS] TransformService.initialize() done");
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
                if (inst != null) { result = inst; source = "VM.getInstrumentation()"; }
            }
        } catch (Throwable ignored) {
        }
        if (result == null) {
            try {
                java.lang.invoke.VarHandle vh = Helper.getStaticVarHandle(
                        Class.forName("jdk.internal.module.Modules"), "instrumentation",
                        java.lang.instrument.Instrumentation.class);
                if (vh != null) {
                    java.lang.instrument.Instrumentation inst =
                            (java.lang.instrument.Instrumentation) vh.get();
                    if (inst != null) { result = inst; source = "Modules.instrumentation"; }
                }
            } catch (Throwable ignored) {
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
                    if (inst != null) { result = inst; source = "InstrumentationHolder"; }
                }
            } catch (Throwable ignored) {
            }
        }
        if (result != null) {
        } else {
        }
    }
    @Override
    public void onLoad(IEnvironment env, Set<String> otherServices) throws IncompatibleEnvironmentException {
        try {
            LOSEarlyWindowProvider.ensureServiceDiscovery();
        } catch (Throwable ignored) {
        }
        try {
            cleanupRegisteredTransformers();
        } catch (Throwable ignored) {
        }
        try {
            LOSEarlyWindowProvider.fullGuardCleanup();
        } catch (Throwable ignored) {
        }
        registerIntoLaunchPluginHandler(this);
    }
    @NotNull
    @Override
    public List<ITransformer> transformers() {
        return Collections.emptyList();
    }
    private static volatile boolean finalCleanupDone = false;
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
        if (!finalCleanupDone) {
            finalCleanupDone = true;
            try { LOSEarlyWindowProvider.fullGuardCleanup(); } catch (Throwable ignored) { }
        }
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
    private static native boolean nativeInitInstrumentationGuard(String[] trustedPackages);
    private static native boolean nativeRetryInstrNatives();
    private static native int nativeGetEnvHookStatus();
    private static native int nativeGetCreateProcessBlockCount();
    private static native int nativeGetBlockedTransformCount();
    private static native void nativeRegisterOriginal(String className, byte[] bytecode);
    private static native int nativeGetLosRestoreCount();
    private static native int nativeGetLosHookCalls();
    private static native int nativeGetLosBlockCount();
    private static native boolean nativeIsJarScanSucceeded();
    private static native void nativeReplaceClassByMethods(Object obj, Class<?> target, byte[] targetBytes);
    private static native void nativeReplaceClassByMethodEntry(Object obj, Class<?> target, byte[] targetBytes);
    private static native void nativeReplaceClassByJniHook(Object obj, Class<?> target, byte[] targetBytes);
    private static native void nativeReplaceClassByITable(Object obj, Class<?> target, byte[] targetBytes);
    static native boolean nativeIsConfigHandled(String key);
    static native boolean nativeGetConfig(String key);
    public static native boolean nativeInvokeLauncherTransform(Object classNode, String internalName);
    public static native java.lang.reflect.Method nativeGetDeclaredMethod(
            Class<?> targetClass, String methodName, Class<?>[] paramTypes);
    public static native Object nativeInvokeMethod(
            java.lang.reflect.Method method, Object receiver, Object[] args);
    public static native java.lang.invoke.MethodHandles.Lookup nativeGetTrustedLookup();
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
    public static boolean getConfigBridge(String key) {
        if (nativeMethodsBound) {
            try {
                return nativeGetConfig(key);
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }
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
    public static boolean getConfig(String key) {
        if (nativeMethodsBound) {
            try {
                return nativeGetConfig(key);
            } catch (Throwable t) {
                return false;
            }
        } else if (bridgeGetConfig != null) {
            try {
                return (boolean) bridgeGetConfig.invoke(null, key);
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }
    private static String formatGuardStatus(int v) {
        if (v == -1) return "GetEnv-not-hooked";
        if (v == -2) return "jvmti-not-hooked";
        int jvmtiIC = (v >> 16) & 0xFFFF;
        int getEnvPC = v & 0xFFFF;
        int cpBlocked = nativeGetCreateProcessBlockCount();
        int blockedXform = nativeGetBlockedTransformCount();
        int redefBlocked = (blockedXform >> 16) & 0xFFFF;
        int retransBlocked = blockedXform & 0xFFFF;
        int losRestored = nativeGetLosRestoreCount();
        int losHookCalls = nativeGetLosHookCalls();
        return "jvmtiIC=" + jvmtiIC + " getEnvPC=" + getEnvPC
            + " cpBlocked=" + cpBlocked
            + " redefBlocked=" + redefBlocked + " retransBlocked=" + retransBlocked
            + " losRst=" + losRestored + " losHk=" + losHookCalls;
    }
    public static void printGuardStatus(String tag) {
    }
    public static void registerOriginalBytecode(String className, byte[] bytecode) {
        try { nativeRegisterOriginal(className, bytecode); } catch (Throwable ignored) {}
    }
    public static ClassLoader getModLoader() {
        try {
            return Thread.currentThread().getContextClassLoader();
        } catch (Throwable t) {
            return TransformService.class.getClassLoader();
        }
    }
    private static boolean loadNativeDll() {
        if (kgDllLoaded) return true;
        try {
            String dllName = "los_klass_guard_x64.dll";
            Path tempDll = Files.createTempFile("los_klass_guard", ".dll");
            try (InputStream is = TransformService.class.getClassLoader().getResourceAsStream(dllName)) {
                if (is != null) {
                    Files.copy(is, tempDll, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Path devPath = Paths.get("src", "main", "native", dllName);
                    if (Files.exists(devPath)) {
                        Files.copy(devPath, tempDll, StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        return false;
                    }
                }
            }
            System.load(tempDll.toAbsolutePath().toString());
            tempDll.toFile().deleteOnExit();
            kgDllLoaded = true;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
    public static void markDllLoaded() { kgDllLoaded = true; }
    public static boolean isDllLoaded() { return kgDllLoaded; }
    public static void replaceClassByMethods(Object obj, Class<?> target) {
        byte[] bytes = LOSCore.getBytes(target);
        if (bytes == null) { log("replaceClassByMethods: cannot get bytes for " + target.getName()); return; }
        if (nativeMethodsBound) {
            try { nativeReplaceClassByMethods(obj, target, bytes); } catch (Throwable t) { t.printStackTrace(System.out); }
        } else {
            try { bridgeCall_replaceClassByMethods(obj, target, bytes); } catch (Throwable ignored) {}
        }
    }
    public static void replaceClassByMethodEntry(Object obj, Class<?> target) {
        byte[] bytes = LOSCore.getBytes(target);
        if (bytes == null) { log("replaceClassByMethodEntry: cannot get bytes for " + target.getName()); return; }
        if (nativeMethodsBound) {
            try { nativeReplaceClassByMethodEntry(obj, target, bytes); } catch (Throwable t) { t.printStackTrace(System.out); }
        } else {
            try { bridgeCall_replaceClassByMethodEntry(obj, target, bytes); } catch (Throwable ignored) {}
        }
    }
    public static void replaceClassByJniHook(Object obj, Class<?> target) {
        byte[] bytes = LOSCore.getBytes(target);
        if (bytes == null) { log("replaceClassByJniHook: cannot get bytes for " + target.getName()); return; }
        if (nativeMethodsBound) {
            try { nativeReplaceClassByJniHook(obj, target, bytes); } catch (Throwable t) { t.printStackTrace(System.out); }
        } else {
            try { bridgeCall_replaceClassByJniHook(obj, target, bytes); } catch (Throwable ignored) {}
        }
    }
    public static void replaceClassByITable(Object obj, Class<?> target) {
        byte[] bytes = LOSCore.getBytes(target);
        if (bytes == null) { log("replaceClassByITable: cannot get bytes for " + target.getName()); return; }
        if (nativeMethodsBound) {
            try { nativeReplaceClassByITable(obj, target, bytes); } catch (Throwable t) { t.printStackTrace(System.out); }
        } else {
            try { bridgeCall_replaceClassByITable(obj, target, bytes); } catch (Throwable ignored) {}
        }
    }
    private static void bridgeCall_replaceClassByMethods(Object obj, Class<?> target, byte[] bytes) {
        try {
            Class<?> bc = bridgeClass != null ? bridgeClass : findLayerServiceTransformServiceClass();
            if (bc == null || bc == TransformService.class) return;
            java.lang.reflect.Method m = bc.getDeclaredMethod("replaceClassByMethods", Object.class, Class.class, byte[].class);
            m.setAccessible(true);
            m.invoke(null, obj, target, bytes);
        } catch (Throwable ignored) {}
    }
    private static void bridgeCall_replaceClassByMethodEntry(Object obj, Class<?> target, byte[] bytes) {
        try {
            Class<?> bc = bridgeClass != null ? bridgeClass : findLayerServiceTransformServiceClass();
            if (bc == null || bc == TransformService.class) return;
            java.lang.reflect.Method m = bc.getDeclaredMethod("replaceClassByMethodEntry", Object.class, Class.class, byte[].class);
            m.setAccessible(true);
            m.invoke(null, obj, target, bytes);
        } catch (Throwable ignored) {}
    }
    private static void bridgeCall_replaceClassByJniHook(Object obj, Class<?> target, byte[] bytes) {
        try {
            Class<?> bc = bridgeClass != null ? bridgeClass : findLayerServiceTransformServiceClass();
            if (bc == null || bc == TransformService.class) return;
            java.lang.reflect.Method m = bc.getDeclaredMethod("replaceClassByJniHook", Object.class, Class.class, byte[].class);
            m.setAccessible(true);
            m.invoke(null, obj, target, bytes);
        } catch (Throwable ignored) {}
    }
    private static void bridgeCall_replaceClassByITable(Object obj, Class<?> target, byte[] bytes) {
        try {
            Class<?> bc = bridgeClass != null ? bridgeClass : findLayerServiceTransformServiceClass();
            if (bc == null || bc == TransformService.class) return;
            java.lang.reflect.Method m = bc.getDeclaredMethod("replaceClassByITable", Object.class, Class.class, byte[].class);
            m.setAccessible(true);
            m.invoke(null, obj, target, bytes);
        } catch (Throwable ignored) {}
    }
    public static void redefineClassToForward(Class<?> sourceClass, Class<?> targetClass) {
        try {
            Instrumentation inst = getInstrumentation();
            if (inst == null) {
                log("redefineClassToForward: Instrumentation unavailable");
                return;
            }
            byte[] targetBytes = LOSCore.getBytes(targetClass);
            if (targetBytes == null) {
                log("redefineClassToForward: cannot get target bytes for " + targetClass.getName());
                return;
            }
            ClassReader cr = new ClassReader(targetBytes);
            ClassNode cn = new ClassNode();
            cr.accept(cn, 0);
            cn.name = sourceClass.getName().replace('.', '/');
            Class<?> targetSuper = targetClass.getSuperclass();
            if (targetSuper != null) {
                cn.superName = targetSuper.getName().replace('.', '/');
            }
            if (cn.interfaces != null) cn.interfaces.clear();
            for (Class<?> ifs : sourceClass.getInterfaces()) {
                if (cn.interfaces == null) cn.interfaces = new java.util.ArrayList<>();
                cn.interfaces.add(ifs.getName().replace('.', '/'));
            }
            ClassWriter cw = new ClassWriter(0);
            cn.accept(cw);
            byte[] newBytes = cw.toByteArray();
            inst.redefineClasses(new ClassDefinition(sourceClass, newBytes));
            log("redefineClassToForward: " + sourceClass.getName() + " bytecode replaced with " + targetClass.getName());
        } catch (Throwable t) {
            log("redefineClassToForward failed", t);
        }
    }
    public static boolean isInstrumentationAvailable() {
        if (bridgeClass != null && !nativeMethodsBound) {
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("instrumentationAvailable");
                f.setAccessible(true);
                return f.getBoolean(null);
            } catch (Throwable ignored) {}
        }
        return instrumentationAvailable;
    }
    private static void log(String msg) {
        System.out.println("[LOS] " + msg);
    }
    private static void log(String msg, Throwable t) {
        System.out.println("[LOS] " + msg);
        t.printStackTrace(System.out);
    }
    private static volatile boolean svcInitialized;
    private static volatile boolean svcAllClassesDefined;
    private static Class<?> svcHiddenServiceClass;
    private static Object svcHiddenServiceInstance;
    private static final Map<String, byte[]> svcAllClasses = new ConcurrentHashMap<>();
    private static final Set<String> HIDDEN_CLASS_PREFIXES = Set.of(
            "com/lx/loveofszh/ReClasses/"
    );
    static void initService() {
        if (svcInitialized) {
            return;
        }
        svcInitialized = true;
        readAllClasses();
        initClassFixer();
    }
    static void defineAllClasses() {
        if (svcAllClassesDefined || svcAllClasses.isEmpty()) {
            return;
        }
        svcAllClassesDefined = true;
        log("Defining all classes (" + svcAllClasses.size() + ") - Minecraft is loaded...");
        for (Map.Entry<String, byte[]> entry : svcAllClasses.entrySet()) {
            String classEntry = entry.getKey();
            byte[] bytecode = entry.getValue();
            try {
                boolean hidden = isHiddenClass(classEntry);
                Class<?> cls = defineClassRaw(classEntry, bytecode, hidden);
            } catch (Throwable t) {
                if (t instanceof LinkageError) {
                    log("Class already loaded, skipping: " + classEntry);
                } else {
                    log("Failed to define class: " + classEntry, t);
                }
            }
        }
        try {
            svcHiddenServiceClass = HiddenService.class;
            svcHiddenServiceInstance = new HiddenService();
            ((HiddenService) svcHiddenServiceInstance).start();
            log("HiddenService started (inlined): " + HiddenService.class.getName());
        } catch (Throwable t) {
            log("Failed to start HiddenService", t);
        }
        log("All classes defined");
    }
    private static void readAllClasses() {
        log("Reading all classes...");
        try {
            String jarPath = Helper.getJarPath(TransformService.class);
            log("Jar path: " + jarPath);
            try (JarFile jar = new JarFile(jarPath)) {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.startsWith("com/lx/loveofszh/") && name.endsWith(".class")
                            && !MERGED_CLASS_ENTRIES.contains(name)) {
                        byte[] bytecode = readClassBytes(jar, name);
                        if (bytecode != null) {
                            svcAllClasses.put(name, bytecode);
                        }
                    }
                }
            }
            log("Read " + svcAllClasses.size() + " class bytecodes");
        } catch (Throwable t) {
            log("Failed to read classes from JAR", t);
            throw new RuntimeException("Failed to read classes from JAR", t);
        }
    }
    private static final Set<String> MERGED_CLASS_ENTRIES = Set.of(
            "com/lx/loveofszh/service/ClassFixer.class",
            "com/lx/loveofszh/service/HiddenClassHelper.class",
            "com/lx/loveofszh/service/HiddenClassHelper$HiddenService.class"
    );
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
    private static Class<?> defineClassRaw(String classEntry, byte[] bytecode, boolean hidden) {
        String className = resolveClassName(classEntry);
        Class<?> result = Helper.defineClass(className, bytecode, hidden);
        log((hidden ? "Hidden" : "Normal") + " class defined: " + classEntry);
        return result;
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
    private static final Map<String, byte[]> cfOriginalBytecodes = new ConcurrentHashMap<>();
    private static final Map<String, Long> cfOriginalCRCs = new ConcurrentHashMap<>();
    private static final Map<String, byte[]> cfLoadedBytecodes = new ConcurrentHashMap<>();
    private static volatile boolean cfInitialized;
    private static volatile Instrumentation cfInstrumentation;
    private static volatile boolean cfInstrumentationAttempted;
    private static final Object CF_INSTR_LOCK = new Object();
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
                    if (name.startsWith("com/lx/loveofszh/") && name.endsWith(".class")) {
                        byte[] bytecode = readEntry(jar, entry);
                        if (bytecode != null) {
                            String className = entryToClassName(name);
                            cfOriginalBytecodes.put(className, bytecode);
                            cfOriginalCRCs.put(className, computeCRC32(bytecode));
                            registerOriginalBytecode(className, bytecode);
                            count++;
                        }
                    }
                }
            }
            log("Stored " + count + " original class bytecodes");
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
        return new java.lang.instrument.ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                    java.security.ProtectionDomain protectionDomain, byte[] classfileBuffer) {
                if (className != null && className.startsWith("com/lx/loveofszh/")) {
                    String javaName = className.replace('/', '.');
                    if (classfileBuffer != null) {
                        cfLoadedBytecodes.put(javaName, classfileBuffer.clone());
                    }
                }
                if (className == null || !className.startsWith("com/lx/loveofszh/")) {
                    return null;
                }
                String javaName = className.replace('/', '.');
                byte[] original = cfOriginalBytecodes.get(javaName);
                if (original == null) {
                    return null;
                }
                if (classfileBuffer == null) {
                    return original;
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
    }
    static boolean isTampered(String className) {
        Long originalCRC = cfOriginalCRCs.get(className);
        if (originalCRC == null) {
            return false;
        }
        byte[] loadedBytes = cfLoadedBytecodes.get(className);
        if (loadedBytes != null) {
            return computeCRC32(loadedBytes) != originalCRC;
        }
        try {
            Class<?> clazz = Class.forName(className);
            String resourcePath = "/" + className.replace('.', '/') + ".class";
            try (InputStream is = clazz.getResourceAsStream(resourcePath)) {
                if (is != null) {
                    byte[] jarBytes = readAllBytes(is);
                    return computeCRC32(jarBytes) != originalCRC;
                }
            }
        } catch (ClassNotFoundException | IOException e) {
        }
        return false;
    }
    static Map<String, Boolean> scanAll() {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (String className : cfOriginalBytecodes.keySet()) {
            result.put(className, isTampered(className));
        }
        return result;
    }
    static boolean restore(String className) {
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
            InputStream is = clazz.getResourceAsStream(resourcePath);
            if (is == null) {
                return null;
            }
            try {
                return readAllBytes(is);
            } finally {
                is.close();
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
                    case 1:  cp[i] = in.readUTF(); break;
                    case 7:  cp[i] = "#" + in.readShort(); break;
                    case 8:  cp[i] = "#" + in.readShort(); break;
                    case 3:  in.readInt(); break;
                    case 4:  in.readInt(); break;
                    case 5:  in.readLong(); i++; break;
                    case 6:  in.readDouble(); i++; break;
                    case 9:  in.readInt(); break;
                    case 10: in.readInt(); break;
                    case 11: in.readInt(); break;
                    case 12: in.readInt(); break;
                    case 15: in.readByte(); in.readShort(); break;
                    case 16: in.readShort(); break;
                    case 17: in.readInt(); break;
                    case 18: in.readInt(); break;
                    default: break;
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
                in.readShort(); in.readShort(); in.readShort();
                int attrCount = in.readShort();
                for (int j = 0; j < attrCount; j++) {
                    in.readShort();
                    int len = in.readInt();
                    in.skipBytes(len);
                }
            }
            int methodCount = in.readShort();
            for (int i = 0; i < methodCount; i++) {
                in.readShort(); in.readShort(); in.readShort();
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
                        int toSkip = attrLen - 8 - codeLen;
                        if (toSkip > 0) {
                            in.skipBytes(toSkip);
                        }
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
                        flags |= 4;
                        break;
                }
            }
            return flags;
        }
    }
    private static Unsafe HCH_UNSAFE;
    private static Lookup HCH_TRUSTED;
    private static Object HCH_JLA_INSTANCE;
    private static MethodHandle HCH_JLA_DEFINE_CLASS;
    private static MethodHandle HCH_LOOKUP_CONSTRUCTOR;
    private static MethodHandle HCH_CL_DEFINE_CLASS;
    private static VarHandle HCH_EETOP;
    private static VarHandle HCH_CLASS_NAME;
    private static VarHandle HCH_CLASS_MODULE;
    private static VarHandle HCH_CLASS_LOADER;
    private static VarHandle HCH_CLASS_DATA;
    private static VarHandle HCH_CLASS_PACKAGE_NAME;
    private static VarHandle HCH_CLASS_REFLECTION_DATA;
    private static VarHandle HCH_ALLOW_SECURITY_MANAGER;
    private static void initHiddenClassHelperFields() {
        Unsafe unsafe = null;
        try {
            Constructor<Unsafe> c = Unsafe.class.getDeclaredConstructor();
            c.setAccessible(true);
            unsafe = c.newInstance();
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        HCH_UNSAFE = unsafe;
        Lookup lookup = null;
        try {
            Field implLookupField = Lookup.class.getDeclaredField("IMPL_LOOKUP");
            lookup = (Lookup) HCH_UNSAFE.getObject(
                    HCH_UNSAFE.staticFieldBase(implLookupField),
                    HCH_UNSAFE.staticFieldOffset(implLookupField));
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        HCH_TRUSTED = lookup;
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
        if (HCH_TRUSTED != null) {
            try {
                Class<?> sharedSecrets = Class.forName("jdk.internal.access.SharedSecrets");
                VarHandle jlaVH = HCH_TRUSTED.findStaticVarHandle(
                        sharedSecrets, "javaLangAccess",
                        Class.forName("jdk.internal.access.JavaLangAccess"));
                jlaInstance = jlaVH.get();
                jlaDefineClass = HCH_TRUSTED.findVirtual(
                        Class.forName("jdk.internal.access.JavaLangAccess"),
                        "defineClass",
                        MethodType.methodType(Class.class,
                                ClassLoader.class, Class.class, String.class,
                                byte[].class, ProtectionDomain.class,
                                boolean.class, int.class, Object.class));
                lookupConstructor = HCH_TRUSTED.findConstructor(
                        Lookup.class,
                        MethodType.methodType(void.class, Class.class, Class.class, int.class));
                clDefineClass = HCH_TRUSTED.findVirtual(
                        ClassLoader.class, "defineClass",
                        MethodType.methodType(Class.class, String.class,
                                byte[].class, int.class, int.class));
                eetop = HCH_TRUSTED.findVarHandle(Thread.class, "eetop", long.class);
                className = HCH_TRUSTED.findVarHandle(Class.class, "name", String.class);
                classModule = HCH_TRUSTED.findVarHandle(Class.class, "module", Module.class);
                classLoader = HCH_TRUSTED.findVarHandle(Class.class, "classLoader", ClassLoader.class);
                classData = HCH_TRUSTED.findVarHandle(Class.class, "classData", Object.class);
                classPackageName = HCH_TRUSTED.findVarHandle(Class.class, "packageName", String.class);
                classReflectionData = HCH_TRUSTED.findVarHandle(Class.class, "reflectionData", SoftReference.class);
                allowSecMgr = HCH_TRUSTED.findStaticVarHandle(System.class, "allowSecurityManager", int.class);
            } catch (Throwable t) {
                t.printStackTrace(System.out);
            }
        }
        HCH_JLA_INSTANCE = jlaInstance;
        HCH_JLA_DEFINE_CLASS = jlaDefineClass;
        HCH_LOOKUP_CONSTRUCTOR = lookupConstructor;
        HCH_CL_DEFINE_CLASS = clDefineClass;
        HCH_EETOP = eetop;
        HCH_CLASS_NAME = className;
        HCH_CLASS_MODULE = classModule;
        HCH_CLASS_LOADER = classLoader;
        HCH_CLASS_DATA = classData;
        HCH_CLASS_PACKAGE_NAME = classPackageName;
        HCH_CLASS_REFLECTION_DATA = classReflectionData;
        HCH_ALLOW_SECURITY_MANAGER = allowSecMgr;
    }
    public static Lookup getLookup() {
        return HCH_TRUSTED;
    }
    public static void createHiddenThread(Runnable task, String name) {
        Thread thread = new Thread((ThreadGroup) null, task, name);
        thread.start();
        if (HCH_EETOP != null) {
            HCH_EETOP.set(thread, 0L);
        }
    }
    static Class<?> defineHiddenClass(byte[] bytes, String name, boolean initialize,
                                      Class<?> lookupClass, ClassLoader loader, ProtectionDomain pd,
                                      ClassOption... options) throws Throwable {
        Objects.requireNonNull(bytes);
        if (HCH_TRUSTED != null) {
            try {
                Class<?> anchor = lookupClass != null ? lookupClass : TransformService.class;
                Lookup packageLookup = MethodHandles.privateLookupIn(anchor, HCH_TRUSTED);
                MethodHandles.Lookup.ClassOption[] jdkOptions = toJdkClassOptions(options);
                Lookup hiddenLookup = packageLookup.defineHiddenClass(bytes, initialize, jdkOptions);
                return hiddenLookup.lookupClass();
            } catch (Throwable ignored) {
            }
        }
        if (HCH_JLA_DEFINE_CLASS != null && HCH_JLA_INSTANCE != null && HCH_LOOKUP_CONSTRUCTOR != null) {
            try {
                Set<ClassOption> opts = Set.of(options);
                int flags = 2 | ClassOption.optionsToFlag(opts);
                if (loader == null) {
                    loader = ClassLoader.getSystemClassLoader();
                }
                if (loader == ClassLoader.getPlatformClassLoader()) {
                    flags |= 8;
                }
                Class<?> hiddenClass = (Class<?>) HCH_JLA_DEFINE_CLASS.invoke(
                        HCH_JLA_INSTANCE, loader,
                        lookupClass != null ? lookupClass : TransformService.class,
                        name, bytes, pd, initialize, flags, null);
                Lookup hiddenLookup = (Lookup) HCH_LOOKUP_CONSTRUCTOR.invoke(hiddenClass, null, -1);
                return hiddenLookup.lookupClass();
            } catch (Throwable ignored) {
            }
        }
        if (HCH_CL_DEFINE_CLASS != null) {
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
        if (HCH_CL_DEFINE_CLASS == null) {
            throw new IllegalStateException("HCH_CL_DEFINE_CLASS not initialized");
        }
        return (Class<?>) HCH_CL_DEFINE_CLASS.invokeExact(loader, name, bytes, 0, bytes.length);
    }
    static void putClass(Object o, Class<?> clazz) {
        if (o != null && clazz != null && o.getClass() != clazz) {
            try {
                Method m = HCH_UNSAFE.getClass().getDeclaredMethod("ensureClassInitialized", Class.class);
                m.invoke(HCH_UNSAFE, clazz);
                int klassPtr = HCH_UNSAFE.getIntVolatile(HCH_UNSAFE.allocateInstance(clazz), HCH_UNSAFE.addressSize());
                HCH_UNSAFE.putIntVolatile(o, HCH_UNSAFE.addressSize(), klassPtr);
            } catch (Exception ex) {
                ex.printStackTrace(System.out);
            }
        }
    }
    static String getClassName(Class<?> clazz) {
        return HCH_CLASS_NAME != null ? (String) HCH_CLASS_NAME.get(clazz) : null;
    }
    public static void setClassName(Class<?> clazz, String newName) {
        if (HCH_CLASS_NAME != null) HCH_CLASS_NAME.set(clazz, newName);
    }
    static Module getClassModule(Class<?> clazz) {
        return HCH_CLASS_MODULE != null ? (Module) HCH_CLASS_MODULE.get(clazz) : null;
    }
    static void setClassModule(Class<?> clazz, Module newModule) {
        if (HCH_CLASS_MODULE != null) HCH_CLASS_MODULE.set(clazz, newModule);
    }
    static ClassLoader getClassLoader(Class<?> clazz) {
        return HCH_CLASS_LOADER != null ? (ClassLoader) HCH_CLASS_LOADER.get(clazz) : null;
    }
    static void setClassLoader(Class<?> clazz, ClassLoader newLoader) {
        if (HCH_CLASS_LOADER != null) HCH_CLASS_LOADER.set(clazz, newLoader);
    }
    static Object getClassData(Class<?> clazz) {
        return HCH_CLASS_DATA != null ? HCH_CLASS_DATA.get(clazz) : null;
    }
    static void setClassData(Class<?> clazz, Object newData) {
        if (HCH_CLASS_DATA != null) HCH_CLASS_DATA.set(clazz, newData);
    }
    static String getPackageName(Class<?> clazz) {
        return HCH_CLASS_PACKAGE_NAME != null ? (String) HCH_CLASS_PACKAGE_NAME.get(clazz) : null;
    }
    static void setPackageName(Class<?> clazz, String newPkg) {
        if (HCH_CLASS_PACKAGE_NAME != null) HCH_CLASS_PACKAGE_NAME.set(clazz, newPkg);
    }
    static SoftReference<?> getReflectionData(Class<?> clazz) {
        return HCH_CLASS_REFLECTION_DATA != null ? (SoftReference<?>) HCH_CLASS_REFLECTION_DATA.get(clazz) : null;
    }
    static void setReflectionData(Class<?> clazz, SoftReference<?> newData) {
        if (HCH_CLASS_REFLECTION_DATA != null) HCH_CLASS_REFLECTION_DATA.set(clazz, newData);
    }
    static int getAllowSecurityManager() {
        return HCH_ALLOW_SECURITY_MANAGER != null ? (int) HCH_ALLOW_SECURITY_MANAGER.get() : 0;
    }
    static void setAllowSecurityManager(int value) {
        if (HCH_ALLOW_SECURITY_MANAGER != null) HCH_ALLOW_SECURITY_MANAGER.set(value);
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
    private static final Map<String, Class<?>> HIDDEN_RE_CLASS_CACHE = new ConcurrentHashMap<>();
    private static final Set<String> REGISTERING = ConcurrentHashMap.newKeySet();
    private static volatile String cachedJarPathHCH;
    private static final Object JAR_PATH_LOCK_HCH = new Object();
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
            return jar.getInputStream(entry).readAllBytes();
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