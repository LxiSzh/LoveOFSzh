package com.lx.loveofszh.service;

import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.ModuleLayerHandler;
import cpw.mods.modlauncher.api.NamedPath;
import net.minecraftforge.fml.loading.ModDirTransformerDiscoverer;
import sun.misc.Unsafe;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodHandles.Lookup;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.module.ResolvedModule;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.*;

public final class Helper {

    private static final Lookup LOOKUP;

    private static volatile Lookup TRUSTED_LOOKUP;
    private static volatile boolean TRUSTED_LOOKUP_ATTEMPTED;

    private static volatile Unsafe UNSAFE_INSTANCE;
    private static volatile boolean UNSAFE_ATTEMPTED;

    private static volatile Object jlaInstance;
    private static volatile MethodHandle jlaDefineClassMH;
    private static volatile MethodHandle classLoaderDefineClassMH;
    private static volatile java.lang.reflect.Method jlaDefineClassMethod;
    private static volatile java.lang.reflect.Method clDefineClassMethod;
    private static volatile boolean defineClassMHAttempted;

    private static volatile ConfigurationAccess CONFIG_ACCESS;

    static {
        Lookup l = null;
        try {
            l = MethodHandles.lookup();
        } catch (Throwable t) {
            log("CRITICAL: MethodHandles.lookup() failed", t);
        }
        LOOKUP = l;
    }

    static final class ConfigurationAccess {
        final Unsafe unsafe;
        final long modulesOffset;
        final long nameToModuleOffset;
        final long allConfigurationsOffset;

        private ConfigurationAccess(Unsafe unsafe, long modulesOffset,
                                    long nameToModuleOffset, long allConfigurationsOffset) {
            this.unsafe = unsafe;
            this.modulesOffset = modulesOffset;
            this.nameToModuleOffset = nameToModuleOffset;
            this.allConfigurationsOffset = allConfigurationsOffset;
        }

        @SuppressWarnings("unchecked")
        Set<ResolvedModule> modules(java.lang.module.Configuration config) {
            return (Set<ResolvedModule>) unsafe.getObject(config, modulesOffset);
        }

        @SuppressWarnings("unchecked")
        Map<String, ResolvedModule> nameToModule(java.lang.module.Configuration config) {
            return (Map<String, ResolvedModule>) unsafe.getObject(config, nameToModuleOffset);
        }

        Object allConfigurations(java.lang.module.Configuration config) {
            return unsafe.getObjectVolatile(config, allConfigurationsOffset);
        }

        void write(java.lang.module.Configuration config, Set<ResolvedModule> modules,
                   Map<String, ResolvedModule> nameToModule) {
            unsafe.putObject(config, modulesOffset, modules);
            unsafe.putObject(config, nameToModuleOffset, nameToModule);
            unsafe.putObjectVolatile(config, allConfigurationsOffset, null);
        }

        void restore(java.lang.module.Configuration config, Object modules,
                     Object nameToModule, Object allConfigurations) {
            unsafe.putObject(config, modulesOffset, modules);
            unsafe.putObject(config, nameToModuleOffset, nameToModule);
            unsafe.putObjectVolatile(config, allConfigurationsOffset, allConfigurations);
        }
    }

    static ConfigurationAccess getConfigurationAccess() {
        ConfigurationAccess cached = CONFIG_ACCESS;
        if (cached != null) return cached;
        synchronized (Helper.class) {
            cached = CONFIG_ACCESS;
            if (cached != null) return cached;
            try {
                Unsafe unsafe = getUnsafeInstance();
                if (unsafe == null) return null;
                java.lang.reflect.Field modules = java.lang.module.Configuration.class.getDeclaredField("modules");
                java.lang.reflect.Field nameToModule = java.lang.module.Configuration.class.getDeclaredField("nameToModule");
                java.lang.reflect.Field allConfigurations = java.lang.module.Configuration.class.getDeclaredField("allConfigurations");
                if (modules.getType() != Set.class || nameToModule.getType() != Map.class
                        || allConfigurations.getType() != List.class) return null;
                cached = new ConfigurationAccess(unsafe, unsafe.objectFieldOffset(modules),
                        unsafe.objectFieldOffset(nameToModule), unsafe.objectFieldOffset(allConfigurations));
                CONFIG_ACCESS = cached;
                return cached;
            } catch (Throwable t) {
                log("Configuration access unavailable", t);
                return null;
            }
        }
    }

    public static Unsafe getUnsafeInstance() {
        Unsafe u = UNSAFE_INSTANCE;
        if (u != null) return u;
        if (UNSAFE_ATTEMPTED) return null;
        synchronized (Helper.class) {
            if (UNSAFE_INSTANCE != null) return UNSAFE_INSTANCE;
            if (UNSAFE_ATTEMPTED) return null;
            UNSAFE_ATTEMPTED = true;

            try {
                Lookup trusted = getTrustedLookup();
                if (trusted != null) {
                    VarHandle theUnsafeVH = trusted.findStaticVarHandle(
                            Unsafe.class, "theUnsafe", Unsafe.class);
                    UNSAFE_INSTANCE = (Unsafe) theUnsafeVH.get();
                    if (UNSAFE_INSTANCE != null) return UNSAFE_INSTANCE;
                }
            } catch (Throwable t) {

            }

            try {
                java.lang.reflect.Field theUnsafeField = Unsafe.class.getDeclaredField("theUnsafe");
                theUnsafeField.setAccessible(true);
                UNSAFE_INSTANCE = (Unsafe) theUnsafeField.get(null);
                if (UNSAFE_INSTANCE != null) {
                    log("Unsafe obtained via reflection");
                    return UNSAFE_INSTANCE;
                }
            } catch (Throwable t) {

            }

            try {
                java.lang.reflect.Field theUnsafeField = Unsafe.class.getDeclaredField("theUnsafe");
                java.lang.reflect.Field modifiersField = java.lang.reflect.Field.class.getDeclaredField("modifiers");
                modifiersField.setAccessible(true);
                modifiersField.setInt(theUnsafeField,
                        theUnsafeField.getModifiers() & ~java.lang.reflect.Modifier.FINAL);
                theUnsafeField.setAccessible(true);
                UNSAFE_INSTANCE = (Unsafe) theUnsafeField.get(null);
                if (UNSAFE_INSTANCE != null) {
                    log("Unsafe obtained via reflection (modifiers hack)");
                }
            } catch (Throwable t2) {
                log("Unsafe unavailable (all paths failed)");
            }
            return UNSAFE_INSTANCE;
        }
    }

    public static VarHandle getStaticVarHandle(Class<?> clazz, String fieldName, Class<?> fieldType) {
        Lookup trusted = getTrustedLookup();
        if (trusted != null) {
            try {
                return trusted.findStaticVarHandle(clazz, fieldName, fieldType);
            } catch (Throwable t) {

            }
        }
        try {
            Lookup privLookup = MethodHandles.privateLookupIn(clazz, LOOKUP);
            return privLookup.findStaticVarHandle(clazz, fieldName, fieldType);
        } catch (Throwable t) {
            return null;
        }
    }

    public static VarHandle getVarHandle(Class<?> clazz, String fieldName, Class<?> fieldType) {
        Lookup trusted = getTrustedLookup();
        if (trusted != null) {
            try {
                return trusted.findVarHandle(clazz, fieldName, fieldType);
            } catch (Throwable t) {

            }
        }
        try {
            Lookup privLookup = MethodHandles.privateLookupIn(clazz, LOOKUP);
            return privLookup.findVarHandle(clazz, fieldName, fieldType);
        } catch (Throwable t) {
            return null;
        }
    }


    /**
     * 用 trusted lookup (IMPL_LOOKUP) 调用 ClassLoader.findLoadedClass，
     * 绕过 Java 17 模块系统对 java.lang 的访问限制。
     * 只检查类是否已加载，不触发加载。
     */
    public static Class<?> findLoadedClass(ClassLoader loader, String className) {
        try {
            Lookup trusted = getTrustedLookup();
            if (trusted != null) {
                MethodHandle mh = trusted.findVirtual(
                        ClassLoader.class, "findLoadedClass",
                        MethodType.methodType(Class.class, String.class));
                return (Class<?>) mh.invoke(loader, className);
            }
        } catch (Throwable t) {
            // fall through
        }
        return null;
    }

    public static MethodHandle getStaticMethodHandle(Class<?> clazz, String methodName, MethodType type) {
        Lookup trusted = getTrustedLookup();
        if (trusted != null) {
            try {
                return trusted.findStatic(clazz, methodName, type);
            } catch (Throwable t) {

            }
        }
        try {
            Lookup privLookup = MethodHandles.privateLookupIn(clazz, LOOKUP);
            return privLookup.findStatic(clazz, methodName, type);
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> T getFieldValue(Class<?> target, String fieldName, Class<T> clazz) {
        try {
            VarHandle vh = getStaticVarHandle(target, fieldName, Object.class);
            if (vh != null) {
                return (T) vh.get();
            }
        } catch (Throwable t) {
            log("getFieldValue failed: " + target.getName() + "." + fieldName, t);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public static <T> T getFieldValue(Object target, String fieldName, Class<T> clazz) {
        try {
            VarHandle vh = getVarHandle(target.getClass(), fieldName, Object.class);
            if (vh != null) {
                return (T) vh.get(target);
            }
        } catch (Throwable t) {
            log("getFieldValue failed: " + target.getClass().getName() + "." + fieldName, t);
        }
        return null;
    }

    public static void setFieldValue(Class<?> target, String fieldName, Object value) {
        try {
            VarHandle vh = getStaticVarHandle(target, fieldName, Object.class);
            if (vh != null) {
                vh.set(value);
            }
        } catch (Throwable t) {
            log("setFieldValue failed: " + target.getName() + "." + fieldName, t);
        }
    }

    public static void setFieldValue(Object target, String fieldName, Object value) {
        try {
            Class<?> fieldType = value != null ? value.getClass() : Object.class;
            VarHandle vh = getVarHandle(target.getClass(), fieldName, fieldType);
            if (vh != null) {
                vh.set(target, value);
            }
        } catch (Throwable t) {
            log("setFieldValue failed: " + target.getClass().getName() + "." + fieldName, t);
        }
    }

    public static String getJarPath(Class<?> clazz) {
        String file = clazz.getProtectionDomain().getCodeSource().getLocation().getPath();
        if (!file.isEmpty()) {
            if (file.startsWith("union:"))
                file = file.substring(6);
            if (file.startsWith("/"))
                file = file.substring(1);
            file = file.substring(0, file.lastIndexOf(".jar") + 4);
            file = file.replaceAll("/", "\\\\");
        }
        return URLDecoder.decode(file, StandardCharsets.UTF_8);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static boolean coexistenceCoreAndMod() {
        class ConfigTxn {
            final Object config;
            final ConfigurationAccess access;
            final Object oldModules;
            final Object oldNameToModule;
            final Object oldAllConfigurations;
            final Object newModules;
            final Object newNameToModule;
            boolean modulesWritten;
            boolean nameToModuleWritten;
            boolean allConfigurationsWritten;

            ConfigTxn(Object config, ConfigurationAccess access,
                      Object oldModules, Object oldNameToModule,
                      Object oldAllConfigurations, Object newModules,
                      Object newNameToModule) {
                this.config = config;
                this.access = access;
                this.oldModules = oldModules;
                this.oldNameToModule = oldNameToModule;
                this.oldAllConfigurations = oldAllConfigurations;
                this.newModules = newModules;
                this.newNameToModule = newNameToModule;
            }
        }

        List<ConfigTxn> transactions = new ArrayList<>();
        List<NamedPath> foundSnapshot = null;
        List<NamedPath> found = null;
        try {
            VarHandle foundVH = getStaticVarHandle(ModDirTransformerDiscoverer.class, "found", List.class);
            if (foundVH == null) {
                log("coexistenceCoreAndMod: cannot access ModDirTransformerDiscoverer.found");
                return false;
            }
            found = (List<NamedPath>) foundVH.get();
            if (found == null) {
                log("coexistenceCoreAndMod: ModDirTransformerDiscoverer.found is null");
                return false;
            }
            synchronized (found) {
                foundSnapshot = new ArrayList<>(found);
            }

            Module helperModule = Helper.class.getModule();
            String moduleName = helperModule.getName();
            if (moduleName == null || moduleName.isEmpty()) {
                log("coexistenceCoreAndMod: Helper is in unnamed module; refusing metadata surgery");
                return false;
            }
            String helperLoader = String.valueOf(Helper.class.getClassLoader());
            log("coexistenceCoreAndMod: Helper.class module=" + moduleName
                    + " loader=" + helperLoader);

            VarHandle launcherInstVH = getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherInstVH == null) {
                log("coexistenceCoreAndMod: Launcher.INSTANCE handle unavailable");
                return false;
            }
            Object launcherInst = launcherInstVH.get();
            if (launcherInst == null) {
                log("coexistenceCoreAndMod: Launcher.INSTANCE is null");
                return false;
            }

            VarHandle mlhVH = getVarHandle(Launcher.class, "moduleLayerHandler", ModuleLayerHandler.class);
            if (mlhVH == null) {
                log("coexistenceCoreAndMod: moduleLayerHandler handle unavailable");
                return false;
            }
            Object mlh = mlhVH.get(launcherInst);
            if (mlh == null) {
                log("coexistenceCoreAndMod: moduleLayerHandler is null");
                return false;
            }

            VarHandle completedLayersVH = getVarHandle(ModuleLayerHandler.class, "completedLayers", EnumMap.class);
            if (completedLayersVH == null) {
                log("coexistenceCoreAndMod: completedLayers handle unavailable");
                return false;
            }
            EnumMap<?, ?> completedLayers = (EnumMap<?, ?>) completedLayersVH.get(mlh);
            if (completedLayers == null) {
                log("coexistenceCoreAndMod: completedLayers is null");
                return false;
            }

            ConfigurationAccess configAccess = getConfigurationAccess();
            if (configAccess == null) {
                log("coexistenceCoreAndMod: Configuration Unsafe access unavailable");
                return false;
            }

            boolean moduleSeen = false;
            boolean configAlreadyPruned = false;
            for (Object layerInfo : completedLayers.values()) {
                if (layerInfo == null) continue;
                VarHandle layerVH = getVarHandle(layerInfo.getClass(), "layer", ModuleLayer.class);
                if (layerVH == null) continue;
                ModuleLayer layer = (ModuleLayer) layerVH.get(layerInfo);
                if (layer == null) continue;
                for (Module module : layer.modules()) {
                    // Module identity is preferred; name is the controlled fallback because
                    // parallel ModLauncher layers create distinct Module objects for one jar.
                    if (module != helperModule && !moduleName.equals(module.getName())) continue;
                    moduleSeen = true;
                    log("coexistenceCoreAndMod: completed layer module=" + module.getName()
                            + " loader=" + module.getClassLoader()
                            + " layer=" + layer);
                    java.lang.module.Configuration config = layer.configuration();
                    Set<ResolvedModule> oldModules = configAccess.modules(config);
                    Map<String, ResolvedModule> oldNameToModule = configAccess.nameToModule(config);
                    Object oldAllConfigurations = configAccess.allConfigurations(config);
                    if (oldModules == null || oldNameToModule == null) {
                        log("coexistenceCoreAndMod: configuration collections unavailable");
                        return false;
                    }
                    Set<ResolvedModule> modules = new HashSet<>(oldModules);
                    Map<String, ResolvedModule> nameToModule = new HashMap<>(oldNameToModule);
                    ResolvedModule target = nameToModule.get(moduleName);
                    if (target == null || !modules.contains(target)) {
                        configAlreadyPruned = true;
                        continue;
                    }
                    modules.remove(target);
                    nameToModule.remove(moduleName);
                    transactions.add(new ConfigTxn(config, configAccess,
                            oldModules, oldNameToModule, oldAllConfigurations,
                            modules, nameToModule));
                }
            }
            if (!moduleSeen) {
                log("coexistenceCoreAndMod: no matching module in completed layers (wanted " + moduleName + ")");
                return false;
            }
            if (transactions.isEmpty() && !configAlreadyPruned) {
                log("coexistenceCoreAndMod: target missing from nameToModule");
                return false;
            }

            // Commit configuration metadata only after every matching layer passed preflight.
            try {
                for (ConfigTxn tx : transactions) {
                    tx.access.write((java.lang.module.Configuration) tx.config,
                            (Set<ResolvedModule>) tx.newModules,
                            (Map<String, ResolvedModule>) tx.newNameToModule);
                    tx.modulesWritten = true;
                    tx.nameToModuleWritten = true;
                    tx.allConfigurationsWritten = true;
                }
            } catch (Throwable commitFailure) {
                for (int i = transactions.size() - 1; i >= 0; --i) {
                    ConfigTxn tx = transactions.get(i);
                    try {
                        if (tx.modulesWritten || tx.nameToModuleWritten || tx.allConfigurationsWritten) {
                            tx.access.restore((java.lang.module.Configuration) tx.config,
                                    tx.oldModules, tx.oldNameToModule, tx.oldAllConfigurations);
                        }
                    } catch (Throwable rollbackFailure) {
                        log("coexistenceCoreAndMod: configuration rollback failed", rollbackFailure);
                    }
                }
                log("coexistenceCoreAndMod: configuration commit rolled back", commitFailure);
                return false;
            }

            // Discovery removal is the final commit step. If it fails, restore both the
            // configuration metadata and the original discovery list before reporting failure.
            String helperJar = getJarPath(Helper.class);
            int removedCount = 0;
            try {
                synchronized (found) {
                    for (java.util.Iterator<NamedPath> it = found.iterator(); it.hasNext();) {
                        NamedPath np = it.next();
                        if (np == null || np.paths() == null || np.paths().length == 0 || np.paths()[0] == null) continue;
                        String candidate = np.paths()[0].toString();
                        if (helperJar.equals(candidate)) {
                            it.remove();
                            removedCount++;
                        }
                    }
                }
            } catch (Throwable discoveryFailure) {
                for (int i = transactions.size() - 1; i >= 0; --i) {
                    ConfigTxn tx = transactions.get(i);
                    try {
                        tx.access.restore((java.lang.module.Configuration) tx.config,
                                tx.oldModules, tx.oldNameToModule, tx.oldAllConfigurations);
                    } catch (Throwable rollbackFailure) {
                        log("coexistenceCoreAndMod: discovery rollback failed", rollbackFailure);
                    }
                }
                try {
                    synchronized (found) {
                        found.clear();
                        found.addAll(foundSnapshot);
                    }
                } catch (Throwable rollbackFailure) {
                    log("coexistenceCoreAndMod: found-list rollback failed", rollbackFailure);
                }
                log("coexistenceCoreAndMod: discovery commit rolled back", discoveryFailure);
                return false;
            }
            log("coexistenceCoreAndMod: committed module=" + moduleName
                    + " layers=" + transactions.size() + " foundRemoved=" + removedCount);
            return true;
        } catch (Throwable t) {
            // No discovery or configuration mutation occurs before preflight/commit.
            log("coexistenceCoreAndMod failed", t);
            return false;
        }
    }

    public static Class<?> defineClass(String className, byte[] bytecode, boolean hidden) {
        initDefineClassMH();
        try {
            if (hidden) {

                if (jlaDefineClassMH != null && jlaInstance != null) {
                    int flags = -1;
                    return (Class<?>) jlaDefineClassMH.invoke(
                            jlaInstance,
                            Helper.class.getClassLoader(),
                            Helper.class,
                            className,
                            bytecode,
                            null,
                            false,
                            flags,
                            null);
                }
                if (jlaDefineClassMethod != null && jlaInstance != null) {
                    int flags = -1;
                    return (Class<?>) jlaDefineClassMethod.invoke(
                            jlaInstance,
                            Helper.class.getClassLoader(),
                            Helper.class,
                            className,
                            bytecode,
                            null,
                            false,
                            flags,
                            null);
                }

                if (clDefineClassMethod != null) {
                    clDefineClassMethod.setAccessible(true);
                    Class<?> cls = (Class<?>) clDefineClassMethod.invoke(
                            Helper.class.getClassLoader(), className, bytecode, 0, bytecode.length);
                    log("Hidden class defined via reflection (non-hidden fallback): " + className);
                    return cls;
                }
                throw new RuntimeException("defineClass (hidden) - no available path");
            } else {

                if (classLoaderDefineClassMH != null) {
                    ClassLoader loader = Helper.class.getClassLoader();
                    return (Class<?>) classLoaderDefineClassMH.invoke(
                            loader, className, bytecode, 0, bytecode.length);
                }
                if (clDefineClassMethod != null) {
                    ClassLoader loader = Helper.class.getClassLoader();
                    clDefineClassMethod.setAccessible(true);
                    return (Class<?>) clDefineClassMethod.invoke(
                            loader, className, bytecode, 0, bytecode.length);
                }
                throw new RuntimeException("defineClass (normal) - no available path");
            }
        } catch (Throwable t) {
            if (t instanceof LinkageError) {
                throw (LinkageError) t;
            }
            Throwable cause = t.getCause();
            if (cause instanceof LinkageError) {
                throw (LinkageError) cause;
            }
            if (cause instanceof NoClassDefFoundError) {
                throw (NoClassDefFoundError) cause;
            }
            log("Failed to define class: " + className, t);
            throw new RuntimeException("Failed to define class: " + className, t);
        }
    }

    public static Class<?> defineClass(String className, byte[] bytecode) {
        return defineClass(className, bytecode, true);
    }

    private static void log(String msg) {
        System.out.println("[LOS] " + msg);
    }

    private static void log(String msg, Throwable t) {
        System.out.println("[LOS] " + msg);
        t.printStackTrace(System.out);
    }

    @SuppressWarnings("removal")
    private static Lookup getTrustedLookup() {
        Lookup tl = TRUSTED_LOOKUP;
        if (tl != null) return tl;
        if (TRUSTED_LOOKUP_ATTEMPTED) return null;
        if (LOOKUP == null) return null;
        synchronized (Helper.class) {
            if (TRUSTED_LOOKUP != null) return TRUSTED_LOOKUP;
            if (TRUSTED_LOOKUP_ATTEMPTED) return null;
            TRUSTED_LOOKUP_ATTEMPTED = true;

            try {
                Lookup lookupLookup = MethodHandles.privateLookupIn(Lookup.class, LOOKUP);
                VarHandle implLookupVH = lookupLookup.findStaticVarHandle(
                        Lookup.class, "IMPL_LOOKUP", Lookup.class);
                Lookup implLookup = (Lookup) implLookupVH.get();
                if (implLookup != null) {
                    TRUSTED_LOOKUP = implLookup;
                    log("Trusted lookup (IMPL_LOOKUP) obtained via MethodHandles");
                    return TRUSTED_LOOKUP;
                }
            } catch (Throwable t) {

            }

            Unsafe unsafe = getUnsafeInstance();
            if (unsafe != null) {
                try {
                    java.lang.reflect.Field implLookupField = Lookup.class.getDeclaredField("IMPL_LOOKUP");
                    long offset = unsafe.staticFieldOffset(implLookupField);
                    Object base = unsafe.staticFieldBase(implLookupField);
                    Lookup implLookup = (Lookup) unsafe.getObject(base, offset);
                    if (implLookup != null) {
                        TRUSTED_LOOKUP = implLookup;
                        log("Trusted lookup (IMPL_LOOKUP) obtained via Unsafe");
                        return TRUSTED_LOOKUP;
                    }
                } catch (Throwable t) {

                }
            }

            try {
                java.lang.reflect.Field implLookupField = Lookup.class.getDeclaredField("IMPL_LOOKUP");
                java.lang.reflect.Field modifiersField = java.lang.reflect.Field.class.getDeclaredField("modifiers");
                modifiersField.setAccessible(true);
                modifiersField.setInt(implLookupField,
                        implLookupField.getModifiers() & ~java.lang.reflect.Modifier.FINAL);
                implLookupField.setAccessible(true);
                Lookup implLookup = (Lookup) implLookupField.get(null);
                if (implLookup != null) {
                    TRUSTED_LOOKUP = implLookup;
                    log("Trusted lookup (IMPL_LOOKUP) obtained via reflection (modifiers hack)");
                }
            } catch (Throwable t) {
                log("IMPL_LOOKUP unavailable (all paths failed)");
            }
            return TRUSTED_LOOKUP;
        }
    }

    private static void initDefineClassMH() {
        if (defineClassMHAttempted) return;
        synchronized (Helper.class) {
            if (defineClassMHAttempted) return;
            defineClassMHAttempted = true;

            try {
                Lookup trusted = getTrustedLookup();
                if (trusted != null) {
                    Class<?> sharedSecretsClass = Class.forName("jdk.internal.access.SharedSecrets");
                    Class<?> jlaClass = Class.forName("jdk.internal.access.JavaLangAccess");
                    VarHandle jlaVH = trusted.findStaticVarHandle(
                            sharedSecretsClass, "javaLangAccess", jlaClass);
                    jlaInstance = jlaVH.get();

                    jlaDefineClassMH = trusted.findVirtual(
                            jlaClass, "defineClass",
                            MethodType.methodType(Class.class, ClassLoader.class, Class.class,
                                    String.class, byte[].class, ProtectionDomain.class,
                                    Boolean.TYPE, Integer.TYPE, Object.class));

                    classLoaderDefineClassMH = trusted.findVirtual(
                            ClassLoader.class, "defineClass",
                            MethodType.methodType(Class.class, String.class, byte[].class,
                                    int.class, int.class));

                    log("defineClass: MethodHandles initialized via trusted lookup");
                    return;
                }
            } catch (Throwable t) {

            }

            Unsafe unsafe = getUnsafeInstance();
            if (unsafe != null) {
                try {
                    Class<?> sharedSecretsClass = Class.forName("jdk.internal.access.SharedSecrets");
                    java.lang.reflect.Field jlaField = sharedSecretsClass.getDeclaredField("javaLangAccess");
                    long offset = unsafe.staticFieldOffset(jlaField);
                    Object base = unsafe.staticFieldBase(jlaField);
                    jlaInstance = unsafe.getObject(base, offset);

                    if (jlaInstance != null) {
                        Class<?> jlaClass = Class.forName("jdk.internal.access.JavaLangAccess");
                        jlaDefineClassMethod = jlaClass.getDeclaredMethod("defineClass",
                                ClassLoader.class, Class.class, String.class, byte[].class,
                                ProtectionDomain.class, Boolean.TYPE, Integer.TYPE, Object.class);
                        jlaDefineClassMethod.setAccessible(true);
                    }

                    clDefineClassMethod = ClassLoader.class.getDeclaredMethod("defineClass",
                            String.class, byte[].class, int.class, int.class);
                    clDefineClassMethod.setAccessible(true);

                    log("defineClass: reflection fallback initialized via Unsafe");
                    return;
                } catch (Throwable t) {

                }
            }

            try {
                Class<?> sharedSecretsClass = Class.forName("jdk.internal.access.SharedSecrets");
                java.lang.reflect.Field jlaField = sharedSecretsClass.getDeclaredField("javaLangAccess");
                jlaField.setAccessible(true);
                jlaInstance = jlaField.get(null);

                if (jlaInstance != null) {
                    Class<?> jlaClass = Class.forName("jdk.internal.access.JavaLangAccess");
                    jlaDefineClassMethod = jlaClass.getDeclaredMethod("defineClass",
                            ClassLoader.class, Class.class, String.class, byte[].class,
                            ProtectionDomain.class, Boolean.TYPE, Integer.TYPE, Object.class);
                    jlaDefineClassMethod.setAccessible(true);
                }

                clDefineClassMethod = ClassLoader.class.getDeclaredMethod("defineClass",
                        String.class, byte[].class, int.class, int.class);
                clDefineClassMethod.setAccessible(true);

                log("defineClass: reflection fallback initialized");
                return;
            } catch (Throwable t) {
                log("defineClass: all init paths failed", t);
            }
        }
    }
}
