package com.lx.loveofszh.service;

import com.lx.loveofszh.bytecode.EnemyBytecode;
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

@SuppressWarnings("rawtypes")
public final class TransformService implements ITransformationService, ILaunchPluginService {

    private static volatile boolean kgDllLoaded = false;


    private static volatile boolean instrumentationAvailable = false;


    private static volatile Class<?> bridgeClass = null;
    private static volatile java.lang.reflect.Method bridgeIsConfigHandled = null;


    private static volatile boolean nativeMethodsBound = false;

    private static volatile MixinNext losMixin;

    private static final ThreadLocal<Boolean> LOADING_MIXIN = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final ThreadLocal<Boolean> PROCESSING_ACCEPT = ThreadLocal.withInitial(() -> Boolean.FALSE);


    private static final Set<String> mixinedClassNames = new HashSet<>();

    private static final String[] TRUSTED_PACKAGES = {
            "cpw.mods.modlauncher.", "net.minecraftforge.", "com.lx.loveofszh.", "org.spongepowered.asm."
    };

    private static volatile boolean pluginRegistered = false;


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


    private static final java.util.Set<Object> PURGE_MANAGERS =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    static {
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


        try {
            cleanupRegisteredTransformers();
        } catch (Throwable t) {
            System.out.println("[LOS] early transformer purge failed: " + t);
        }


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


        if (com.lx.loveofszh.service.LOSConfig.isEnabled("asm-guard")) {
            try {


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


        try {
            bootServiceLayerEarlyDefine();
        } catch (Throwable t) {
            System.out.println("[LOS] early Cat C define failed");
            t.printStackTrace(System.out);
        }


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


        return com.lx.loveofszh.service.LOSConfig.isEnabled(key);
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


                System.out.println("[LOS] early guard init failed (native methods not bound), trying bridge");
                setupBridgeToLayerService();
                if (bridgeClass == null) {
                    t.printStackTrace(System.out);
                }
            }
        }
    }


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

        return getConfig(key);
    }


    private static volatile boolean resDecryptLayerInstalled = false;


    static synchronized void installResourceDecryptLayer() {
        if (resDecryptLayerInstalled) return;
        resDecryptLayerInstalled = true;
        try {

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


    private static byte[] transformClassLoaderGetResourceAsStream(byte[] orig) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(orig).accept(cn, 0);
            for (MethodNode mn : cn.methods) {
                if (!"getResourceAsStream".equals(mn.name)) continue;
                if (!"(Ljava/lang/String;)Ljava/io/InputStream;".equals(mn.desc)) continue;


                String[] ALLOW = {"org.spongepowered.asm.", "com.lx.", "cpw.mods.",
                        "net.minecraftforge.", "net.minecraft.", "com.mojang.",
                        "java.", "sun.", "jdk."};
                int rSlot = mn.maxLocals;
                mn.maxLocals += 1;
                LabelNode L_orig = new LabelNode();
                LabelNode L_do = new LabelNode();
                InsnList ins = new InsnList();

                ins.add(new VarInsnNode(Opcodes.ALOAD, 1));
                ins.add(new JumpInsnNode(Opcodes.IFNULL, L_orig));

                ins.add(new VarInsnNode(Opcodes.ALOAD, 1));
                ins.add(new LdcInsnNode("com/lx/"));
                ins.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                        "startsWith", "(Ljava/lang/String;)Z", false));
                ins.add(new JumpInsnNode(Opcodes.IFEQ, L_orig));

                ins.add(new VarInsnNode(Opcodes.ALOAD, 1));
                ins.add(new LdcInsnNode(".class"));
                ins.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/String",
                        "endsWith", "(Ljava/lang/String;)Z", false));
                ins.add(new JumpInsnNode(Opcodes.IFEQ, L_orig));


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

                ins.add(new VarInsnNode(Opcodes.ALOAD, rSlot));
                ins.add(new FieldInsnNode(Opcodes.GETSTATIC, "java/lang/Boolean",
                        "TRUE", "Ljava/lang/Boolean;"));
                ins.add(new JumpInsnNode(Opcodes.IF_ACMPNE, L_orig));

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


    public static byte[] transformInstrumentationImplASM(byte[] originalBytes) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(originalBytes).accept(cn, 0);


            String marker = "$$los_instr_guard";

            FastStack.registerGuard("instr", 1, FastStack.newDenyReturnGuard(1));

            boolean[] any = {false};
            for (org.objectweb.asm.tree.MethodNode mn : cn.methods) {
                if (!"addTransformer".equals(mn.name)) continue;
                String d = mn.desc;
                if (!"(Ljava/lang/instrument/ClassFileTransformer;)V".equals(d)
                        && !"(Ljava/lang/instrument/ClassFileTransformer;Z)V".equals(d)) {
                    continue;
                }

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


    private static void insertInstrGuard(org.objectweb.asm.tree.MethodNode mn, String marker) {
        int fSlot = mn.maxLocals;
        int rSlot = mn.maxLocals + 1;
        mn.maxLocals += 2;

        org.objectweb.asm.tree.LabelNode L_allow = new org.objectweb.asm.tree.LabelNode();
        org.objectweb.asm.tree.InsnList insns = new org.objectweb.asm.tree.InsnList();

        insns.add(new org.objectweb.asm.tree.LdcInsnNode(marker));
        insns.add(new org.objectweb.asm.tree.InsnNode(Opcodes.POP));

        insns.add(new org.objectweb.asm.tree.MethodInsnNode(Opcodes.INVOKESTATIC,
                "java/lang/System", "getProperties", "()Ljava/util/Properties;", false));
        insns.add(new org.objectweb.asm.tree.LdcInsnNode(FastStack.GUARD_KEY_PREFIX + "instr"));
        insns.add(new org.objectweb.asm.tree.MethodInsnNode(Opcodes.INVOKEVIRTUAL,
                "java/util/Properties", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        insns.add(new org.objectweb.asm.tree.TypeInsnNode(Opcodes.CHECKCAST, "java/util/function/Function"));
        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ASTORE, fSlot));

        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, fSlot));
        insns.add(new org.objectweb.asm.tree.JumpInsnNode(Opcodes.IFNULL, L_allow));

        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ALOAD, fSlot));
        insns.add(new org.objectweb.asm.tree.InsnNode(Opcodes.ACONST_NULL));
        insns.add(new org.objectweb.asm.tree.MethodInsnNode(Opcodes.INVOKEINTERFACE,
                "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true));
        insns.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ASTORE, rSlot));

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


    public static byte[] transformFieldASM(byte[] originalBytes) {
        try {
            ClassReader cr = new ClassReader(originalBytes);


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

                                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/reflect/Field", "$$los_check_reflect", "()Z", false);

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
            System.out.println("[LOS] transformFieldASM failed: " + t);
            return null;
        }
    }


    public static byte[] transformMethodASM(byte[] originalBytes) {
        try {
            ClassReader cr = new ClassReader(originalBytes);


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

                    MethodVisitor mv = super.visitMethod(
                            Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE,
                            "$$los_check_reflect", "()Z", null, null);
                    if (mv != null) mv.visitEnd();
                    super.visitEnd();
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, sig, exceptions);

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


    private static native boolean nativeIsTampered(String className, byte[] loadedBytes);


    private static native boolean nativeRestore(String className);

    static native boolean nativeIsConfigHandled(String key);

    static native boolean nativeGetConfig(String key);


    public static native boolean nativeEnableAntiMethodHandle();


    public static native boolean nativeDefineAmhBridge(byte[] bridgeBytes);


    public static native boolean nativeDefineBootClass(String className, byte[] classBytes);


    public static native void nativeDumpResolveBytecode(Class<?> factory);


    public static native boolean nativeReplaceClass(Object obj, Class<?> targetClass);


    public static native long nativeGetObjectAddress(Object obj);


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
        java.util.LinkedHashMap<Object, String> candidates = new java.util.LinkedHashMap<>();
        java.util.Set<Object> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());


        try {
            harvestFromClass(candidates, seen, Class.forName("sun.instrument.InstrumentationImpl"),
                    "InstrumentationImpl.statics", 0);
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
                            LOSTrace.swallowed("TransformService.cleanupRegisteredTransformers", ex);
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


    private static void harvestFromClass(java.util.LinkedHashMap<Object, String> out,
                                         java.util.Set<Object> seen, Class<?> clazz,
                                         String tag, int depth) {
        if (clazz == null || depth > 3) return;
        if (seen.contains(clazz)) return;
        seen.add(clazz);
        sun.misc.Unsafe u = Helper.getUnsafeInstance();
        if (u == null && !com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) return;
        try {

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

        String cn = v.getClass().getName();
        if (cn.startsWith("sun.instrument.")
                || cn.startsWith("java.lang.instrument.")) {
            sun.misc.Unsafe u = Helper.getUnsafeInstance();
            if (u == null && !com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) return;
            try {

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


    private static final java.util.concurrent.atomic.AtomicBoolean HANG_DUMPED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final long REARMOR_START_MS = System.currentTimeMillis();


    private static volatile long MAIN_HEARTBEAT_MS = System.currentTimeMillis();
    private static volatile boolean hangMonitorStarted = false;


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


    private static void dumpHangStacksForce() {
        dumpHangStacksTo("los_hang_dump_" + System.currentTimeMillis() + ".txt",
                " (main heartbeat silent for "
                        + ((System.currentTimeMillis() - MAIN_HEARTBEAT_MS) / 1000) + "s)");
    }


    private static void startReArmorDaemon() {
        if (!REARMOR_STARTED.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(3000);


                    cleanupRegisteredTransformers();
                    reassertSelfRegistration();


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


    private static void dumpHangStacks() {
        if (!HANG_DUMPED.compareAndSet(false, true)) return;
        dumpHangStacksTo("los_hang_dump.txt", "");
    }


    private static void dumpHangStacksTo(String fileName, String headerSuffix) {
        try {
            java.io.File f = new java.io.File(fileName);
            try (java.io.PrintWriter w = new java.io.PrintWriter(
                    new java.io.OutputStreamWriter(new java.io.FileOutputStream(f),
                            java.nio.charset.StandardCharsets.UTF_8))) {
                w.println("LOS hang dump @ " + new java.util.Date() + headerSuffix);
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
            if (plugins.get(key) == self) return;
            plugins.put(key, self);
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


    public static void registerOriginalBytecode(String className, byte[] bytecode) {
        try {
            nativeRegisterOriginal(className, bytecode);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("TransformService.registerOriginalBytecode", ignored);
        }
    }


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


    public static boolean isInstrumentationAvailable() {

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


    public static void bootServiceLayer() {
        initHiddenClassSupport();
        if (!svcInitialized) {
            svcInitialized = true;
            readAllClasses();
        }
        defineAllClassesEarly();
        startHiddenServiceOnce();
    }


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
        JarEntry entry = jar.getJarEntry(classEntry);
        if (entry == null) return null;
        return EnemyBytecode.readJarEntry(jar, entry);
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

                    if (name.contains("*/")) continue;
                    if (name.startsWith("com/lx/loveofszh/") && name.endsWith(".class")) {
                        byte[] bytecode = readEntry(jar, entry);
                        if (bytecode != null) {
                            String className = entryToClassName(name);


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
            LOSTrace.swallowed("TransformService.getInstrumentationViaMethodHandles", t);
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

        if (nativeMethodsBound) {
            try {
                if (nativeRestore(className)) return true;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("TransformService.restore", ignored);
            }
        }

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
            LOSTrace.swallowed("TransformService.restoreIfJarTampered", t);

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
            LOSTrace.swallowed("TransformService.forceRestoreOne", t);
        }
        return false;
    }

    private static byte[] readEntry(JarFile jar, JarEntry entry) {
        return EnemyBytecode.readJarEntry(jar, entry);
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


    private static synchronized void initHiddenClassSupport() {
        if (hiddenSupportInitialized) return;
        hiddenSupportInitialized = true;
        Unsafe unsafe = Helper.getUnsafeInstance();
        HIDDEN_UNSAFE = unsafe;

        Lookup lookup = null;
        try {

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
