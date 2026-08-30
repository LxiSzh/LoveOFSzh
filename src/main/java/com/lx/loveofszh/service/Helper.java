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

    static {
        Lookup l = null;
        try {
            l = MethodHandles.lookup();
        } catch (Throwable t) {
            log("CRITICAL: MethodHandles.lookup() failed", t);
        }
        LOOKUP = l;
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
        try {
            VarHandle foundVH = getStaticVarHandle(ModDirTransformerDiscoverer.class, "found", List.class);
            if (foundVH == null) {
                log("coexistenceCoreAndMod: cannot access ModDirTransformerDiscoverer.found");
                return false;
            }
            List<NamedPath> found = (List<NamedPath>) foundVH.get();
            if (found == null) {
                log("coexistenceCoreAndMod: ModDirTransformerDiscoverer.found is null");
                return false;
            }
            String helperJar = getJarPath(Helper.class);
            found.removeIf(np -> np != null && np.paths() != null && np.paths().length > 0
                    && helperJar.equals(np.paths()[0].toString()));

            VarHandle launcherInstVH = getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherInstVH == null) return false;
            Object launcherInst = launcherInstVH.get();
            if (launcherInst == null) return false;

            VarHandle mlhVH = getVarHandle(Launcher.class, "moduleLayerHandler", ModuleLayerHandler.class);
            if (mlhVH == null) return false;
            Object mlh = mlhVH.get(launcherInst);
            if (mlh == null) return false;

            VarHandle completedLayersVH = getVarHandle(ModuleLayerHandler.class, "completedLayers", EnumMap.class);
            if (completedLayersVH == null) return false;
            EnumMap<?, ?> completedLayers = (EnumMap<?, ?>) completedLayersVH.get(mlh);
            if (completedLayers == null) return false;

            String moduleName = Helper.class.getModule().getName();
            boolean moduleSeen = false;
            for (Object layerInfo : completedLayers.values()) {
                if (layerInfo == null) continue;
                VarHandle layerVH = getVarHandle(layerInfo.getClass(), "layer", ModuleLayer.class);
                if (layerVH == null) continue;
                ModuleLayer layer = (ModuleLayer) layerVH.get(layerInfo);
                if (layer == null) continue;
                for (Module module : layer.modules()) {
                    if (!moduleName.equals(module.getName())) continue;
                    moduleSeen = true;
                    VarHandle modulesVH = getVarHandle(layer.configuration().getClass(), "modules", Set.class);
                    VarHandle nameToModuleVH = getVarHandle(layer.configuration().getClass(), "nameToModule", Map.class);
                    if (modulesVH == null || nameToModuleVH == null) return false;
                    try {
                        Set<ResolvedModule> modules = new HashSet<>((Set<ResolvedModule>) modulesVH.get(layer.configuration()));
                        Map<String, ResolvedModule> nameToModule = new HashMap<>((Map<String, ResolvedModule>) nameToModuleVH.get(layer.configuration()));
                        modules.remove(nameToModule.remove(moduleName));
                        modulesVH.set(layer.configuration(), modules);
                        nameToModuleVH.set(layer.configuration(), nameToModule);
                    } catch (Throwable e) {
                        log("coexistenceCoreAndMod: failed to update layer configuration", e);
                        return false;
                    }
                }
            }
            if (!moduleSeen) {
                log("coexistenceCoreAndMod: LOS module not present in completed layers");
                return false;
            }
            return true;
        } catch (Throwable t) {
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
