package com.lx.loveofszh.service;

import com.lx.loveofszh.bytecode.EnemyBytecode;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.NamedPath;
import org.spongepowered.asm.service.ServiceNotAvailableError;

import java.lang.instrument.Instrumentation;
import java.lang.invoke.VarHandle;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;


public final class EnemyPurge {

    private EnemyPurge() {
    }

    private static void log(String msg) {
        LOSTrace.log(msg);
    }

    private static void log(String msg, Throwable t) {
        LOSTrace.log(msg, t);
    }


    public static final AtomicBoolean AUTHORITATIVE_PRUNED = new AtomicBoolean(false);

    public static final AtomicBoolean PROPERTIES_NEUTRALIZED = new AtomicBoolean(false);

    public static volatile Instrumentation cachedInstrumentation;

    public static volatile boolean classLoadGuardInstalled;


    private static volatile boolean mixinEnvironmentBroken = false;


    public static volatile boolean nativeAttackJvmtiActive = false;

    public static int pruneHostileTransformers() {
        int totalRemoved = 0;

        List<NamedPath> modDirList = Helper.getModDirFoundList();
        if (modDirList != null) {
            int r = EnemyPurge.pruneFromFoundList(modDirList, "ModDirTransformerDiscoverer.found");
            totalRemoved += r;
        }

        List<NamedPath> classpathList = Helper.getClasspathFoundList();
        if (classpathList != null) {
            int r = EnemyPurge.pruneFromFoundList(classpathList, "ClasspathTransformerDiscoverer.found");
            totalRemoved += r;
        }

        if (totalRemoved > 0) {
            log("Total pruned: " + totalRemoved + " hostile transformer(s) from all discoverer lists");
        }
        return totalRemoved;
    }

    public static int pruneFromFoundList(List<NamedPath> foundList, String listName) {
        int removed = 0;
        if (foundList.isEmpty()) return 0;

        List<NamedPath> snapshot = new ArrayList<>(foundList);

        for (NamedPath np : snapshot) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0) continue;

            Path jarPath = paths[0];
            if (jarPath == null) continue;
            if (!jarPath.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;

            if (LosBlacklist.isHostileJar(jarPath)) {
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
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.pruneAuthoritativeServiceLookup", ignored);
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


            Map<Object, Object> replacement = new LinkedHashMap<>(serviceLookup);

            boolean removed = false;
            for (Object key : new ArrayList<>(replacement.keySet())) {
                Object instance = replacement.get(key);
                if (instance != null) {
                    String className = EnemyPurge.resolveInnerServiceClassName(instance);
                    String keyStr = String.valueOf(key).toLowerCase(Locale.ROOT).trim();
                    boolean keyHostile = keyStr.startsWith("!");
                    if (keyHostile || !LosBlacklist.isFromTrustedPackage(className)) {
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
                    LOSTrace.swallowed("LOSEarlyWindowProvider.pruneAuthoritativeServiceLookup", ignored);
                }
            }


            if (removed || replacement.size() != serviceLookup.size()) {
                Helper.writeField(tsh, "serviceLookup", java.util.Collections.unmodifiableMap(replacement));
            }

            EnemyPurge.AUTHORITATIVE_PRUNED.set(true);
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
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.pruneAuthoritativeLaunchPlugins", ignored);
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
                    LOSTrace.swallowed("LOSEarlyWindowProvider.pruneAuthoritativeLaunchPlugins", ignored);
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


            Map<Object, Object> replacement = new LinkedHashMap<>(plugins);

            boolean removed = false;
            for (Object key : new ArrayList<>(replacement.keySet())) {
                Object instance = replacement.get(key);
                if (instance != null) {
                    String className = instance.getClass().getName();

                    if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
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

                if (rawPlugins == lpObj) {
                    Helper.writeField(launcher, lpFieldName, java.util.Collections.unmodifiableMap(replacement));
                } else {
                    Helper.writeField(lpObj, "plugins", java.util.Collections.unmodifiableMap(replacement));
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

    public static boolean fullGuardCleanup() {
        return EnemyPurge.fullGuardCleanup(true);
    }

    public static boolean fullGuardCleanup(boolean aggressiveCleanup) {
        boolean any = false;

        if (LOSEarlyWindowProvider.cleanServiceEnabled) {
            ServiceGuard.freezeServiceRegistry();
            any |= EnemyPurge.pruneAuthoritativeServiceLookup();
            any |= EnemyPurge.pruneAuthoritativeLaunchPlugins();
            any |= EnemyPurge.nukeEnemyServices();
            any |= EnemyPurge.pruneMixinConfig();
            any |= EnemyBytecode.nukeGlobalServiceLoaderCache();
            any |= EnemyBytecode.nukeTransformingClassLoaderCache();
            any |= EnemyBytecode.nukeModLauncherTransformerCache();
            any |= EnemyPurge.nukeInstrumentationTransformers();
            any |= EnemyBytecode.retransformAlreadyLoadedHostileClasses() > 0;
            if (!EnemyPurge.classLoadGuardInstalled) {
                EnemyPurge.installServiceClassLoadGuard();
            }
            if (!LOSEarlyWindowProvider.processExitGuardInstalled) {
                LOSEarlyWindowProvider.installProcessExitGuard();
            }
        }

        if (LOSEarlyWindowProvider.attackJvmtiEnabled) {
            any |= EnemyPurge.nukeInstrumentationImpl();
        }


        if (aggressiveCleanup) {
            int restored = EnemyBytecode.restoreTamperedClasses();
            if (restored > 0) {
                any = true;
            }
        }
        return any;
    }

    @SuppressWarnings("unchecked")
    public static boolean nukeEnemyServices() {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
        boolean any = false;

        try {
            Object launcher = null;
            if (NativeUnsafe.isAvailable()) {
                try {
                    launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeEnemyServices", ignored);
                }
            }
            if (launcher == null) {
                VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                if (launcherVH != null) launcher = launcherVH.get();
            }
            if (launcher == null) return false;

            any |= EnemyPurge.nukeServiceLookup(launcher);
            any |= EnemyPurge.nukeLaunchPlugins(launcher);
            any |= EnemyPurge.nukeServiceList(launcher);
            any |= EnemyPurge.nukeInstrumentationTransformers();
            any |= EnemyPurge.nukeEnemyThreads();
        } catch (Throwable t) {
            log("nukeEnemyServices failed", t);
        }

        return any;
    }


    public static boolean nukeInstrumentationTransformers() {
        boolean any = false;
        try {
            java.lang.instrument.Instrumentation inst = EnemyPurge.getInstrumentationViaVM();
            if (inst == null) return false;

            Class<?> instImplClass = Class.forName("sun.instrument.InstrumentationImpl");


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

                        if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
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
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeInstrumentationTransformers", ignored);
                }
            }
            any |= TransformService.cleanupRegisteredTransformers();
        } catch (Throwable t) {
            log("nukeInstrumentationTransformers failed", t);
        }
        return any;
    }


    public static boolean nukeInstrumentationImpl() {
        if (!LOSEarlyWindowProvider.attackJvmtiEnabled) return false;
        boolean any = false;
        try {
            java.lang.instrument.Instrumentation inst = EnemyPurge.getInstrumentationViaVM();
            if (inst == null) return false;

            Class<?> instImplClass = Class.forName("sun.instrument.InstrumentationImpl");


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
                    LOSTrace.swallowed("EnemyPurge.nukeInstrumentationImpl", ignored);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeInstrumentationImpl", ignored);
                }
            }
        } catch (Throwable t) {
            log("nukeInstrumentationImpl failed", t);
        }
        return any;
    }


    public static boolean attackJvmti() {
        if (!LOSEarlyWindowProvider.attackJvmtiEnabled) return false;
        boolean any = false;
        try {

            any |= EnemyPurge.nukeInstrumentationImpl();

            if (!EnemyPurge.nativeAttackJvmtiActive) {
                try {
                    Object r = JSNI.request("SetAttackJvmti", Boolean.TRUE);
                    if (r instanceof Boolean && (Boolean) r) {
                        EnemyPurge.nativeAttackJvmtiActive = true;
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
            LOSTrace.swallowed("LOSEarlyWindowProvider.getInstrumentationViaVM", ignored);
        }
        return null;
    }


    public static boolean nukeEnemyThreads() {
        boolean any = false;
        try {

            for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                if (t == null || t == Thread.currentThread()) continue;
                String tclassName = t.getClass().getName();

                if (LosBlacklist.isFromTrustedPackage(tclassName)) continue;
                if (ServiceGuard.isSystemThreadClass(tclassName)) continue;


                log("Nuking enemy thread: " + t.getName() + " (" + tclassName + ")");
                try {
                    t.interrupt();
                    any = true;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeEnemyThreads", ignored);
                }
            }

        } catch (Throwable t) {
            log("nukeEnemyThreads failed", t);
        }
        return any;
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeServiceLookup(Object launcher) {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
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

                String className = EnemyPurge.resolveInnerServiceClassName(instance);

                if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                Object noOp = EnemyPurge.createNoOpServiceProxy(className);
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
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeServiceLookup", ignored);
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
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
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
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeLaunchPlugins", ignored);
                }
            }

            if (lpObj == null) return false;

            Class<?> lpClass = lpObj.getClass();
            String lpClassName = lpClass.getName();
            boolean isReplacedHandler = !lpClassName.equals("cpw.mods.modlauncher.LaunchPluginHandler")
                    && !lpClassName.startsWith("java.")
                    && !lpClassName.startsWith("com.sun.")
                    && !LosBlacklist.isFromTrustedPackage(lpClassName);

            if (isReplacedHandler) {
                log("Nuked launchPlugins: detected replaced LaunchPluginHandler: " + lpClassName
                        + " — replacing with standard LaunchPluginHandler");
                try {

                    Class<?> lphClass = Class.forName("cpw.mods.modlauncher.LaunchPluginHandler");
                    Object newLph = null;
                    try {
                        newLph = sun.misc.Unsafe.class.getDeclaredField("theUnsafe") != null
                                ? EnemyPurge.unsafeAllocateInstance(lphClass)
                                : null;
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSEarlyWindowProvider.nukeLaunchPlugins", ignored);
                    }

                    if (newLph != null) {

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
                                if (LosBlacklist.isFromTrustedPackage(className) || className.startsWith("com.sun.")) {
                                    newPlugins.put(key, instance);
                                } else {
                                    log("Nuked launchPlugins: dropped " + className + " (key=" + key + ") during handler replacement");
                                }
                            }
                        }

                        if (NativeUnsafe.isAvailable()) {
                            NativeUnsafe.putObjectField(newLph, "plugins", newPlugins);
                        } else {
                            java.lang.reflect.Field newPluginsField = lphClass.getDeclaredField("plugins");
                            newPluginsField.setAccessible(true);
                            newPluginsField.set(newLph, newPlugins);
                        }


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

                if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                {
                    try {
                        plugins.remove(key);
                        log("Nuked launchPlugins: removed " + className + " (key=" + key + ")");
                        removed = true;
                    } catch (Throwable t) {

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


    private static Object unsafeAllocateInstance(Class<?> clazz) throws Throwable {


        sun.misc.Unsafe unsafe = com.lx.loveofszh.bytecode.Helper.getUnsafeInstance();
        if (unsafe == null) throw new IllegalStateException("Unsafe unavailable");
        return unsafe.allocateInstance(clazz);
    }

    @SuppressWarnings("unchecked")
    private static boolean nukeServiceList(Object launcher) {
        if (ServiceGuard.SERVICE_REGISTRY_FROZEN) return false;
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
                    LOSTrace.swallowed("LOSEarlyWindowProvider.nukeServiceList", ignored);
                }
            }
            if (!(raw instanceof List)) return false;

            List<Object> serviceList = (List<Object>) raw;
            boolean removed = false;

            for (int i = 0; i < serviceList.size(); i++) {
                Object entry = serviceList.get(i);
                if (entry == null) continue;

                String className = entry.getClass().getName();

                if (LosBlacklist.isFromTrustedPackage(className) || className.contains("Mixin")
                        || className.startsWith("org.spongepowered.")) {
                    continue;
                }
                Object noOp = EnemyPurge.createNoOpServiceProxy(className);
                if (noOp != null) {
                    serviceList.set(i, noOp);
                    log("Nuked serviceList[" + i + "]: replaced " + className + " with no-op proxy");
                } else {
                    serviceList.set(i, EnemyPurge.createStubService());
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

    public static void installServiceClassLoadGuard() {
        if (EnemyPurge.classLoadGuardInstalled) return;
        if (!LOSEarlyWindowProvider.kgDllEarlyLoaded) {
            log("DLL not loaded, cannot install ClassLoadGuard (will retry later)");
            return;
        }

        try {
            JSNI.request("ClassLoadHook", LOSCore.class, "loadClass");
            EnemyPurge.classLoadGuardInstalled = true;
            log("ClassLoadGuard installed via LOSCore.loadClass for " + LosBlacklist.HOSTILE_SERVICE_CLASSES.size() + " hostile service classes");
        } catch (Throwable t) {
            log("ClassLoadGuard install failed", t);
        }
    }


    public static String resolveInnerServiceClassName(Object instance) {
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
                LOSTrace.swallowed("LOSEarlyWindowProvider.resolveInnerServiceClassName", ignored);
            }
        }
        return instance.getClass().getName();
    }


    public static boolean isCacheKeySafe(String k) {
        if (k == null) return false;
        return k.startsWith("com.lx.") || k.startsWith("com/lx/")
                || k.startsWith("net.minecraft.") || k.startsWith("net/minecraft/")
                || k.startsWith("org.spongepowered.") || k.startsWith("org/spongepowered/")
                || k.startsWith("cpw.mods.") || k.startsWith("cpw/mods/");
    }

    @SuppressWarnings("unchecked")
    public static boolean pruneMixinConfig() {

        if (EnemyPurge.mixinEnvironmentBroken) return false;


        try {
            Class<?> envClass = Class.forName("org.spongepowered.asm.mixin.MixinEnvironment", false,
                    LOSEarlyWindowProvider.class.getClassLoader());

            java.lang.reflect.Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
            if (unsafe.shouldBeInitialized(envClass)) {

                return false;
            }
        } catch (Throwable t) {

            return false;
        }
        boolean any = false;
        try {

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
                                if (!LosBlacklist.isFromTrustedPackage(cn) && !cn.startsWith("org.spongepowered.")) {
                                    procs.remove(i);
                                    log("Nuked Mixin processor: " + cn);
                                    any = true;
                                }
                            }
                        }
                    } catch (NoSuchFieldException ignored) {
                        LOSTrace.swallowed("EnemyPurge.pruneMixinConfig", ignored);
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
            }


            try {
                Object launcher = null;
                if (NativeUnsafe.isAvailable()) {
                    try {
                        launcher = NativeUnsafe.getObjectStaticField(Launcher.class, "INSTANCE");
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
                    }
                }
                if (launcher == null) {
                    VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
                    if (launcherVH != null) launcher = launcherVH.get();
                }
                if (launcher != null) {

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
                                        if (!LosBlacklist.isFromTrustedPackage(cn) && !cn.startsWith("cpw.mods.")
                                                && !cn.startsWith("org.spongepowered.")) {
                                            conns.remove(i);
                                            log("Nuked Mixin connector: " + cn);
                                            any = true;
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {
                                LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
                        }
                    }
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSEarlyWindowProvider.pruneMixinConfig", ignored);
            }
        } catch (Throwable t) {


            if (t instanceof ServiceNotAvailableError
                    || t instanceof NoClassDefFoundError
                    || (t.getCause() instanceof ServiceNotAvailableError)
                    || (t.getCause() instanceof NoClassDefFoundError)) {
                EnemyPurge.mixinEnvironmentBroken = true;
                log("pruneMixinConfig: MixinEnvironment <clinit> failed, marked as broken — Mixin not ready yet, will skip future attempts");
            } else {
                log("pruneMixinConfig failed", t);
            }
        }
        return any;
    }
}
