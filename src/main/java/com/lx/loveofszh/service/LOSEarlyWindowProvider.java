package com.lx.loveofszh.service;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.NamedPath;
import net.minecraftforge.fml.loading.ImmediateWindowProvider;
import org.lwjgl.glfw.GLFW;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.module.Configuration;
import java.lang.module.ResolvedModule;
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
public class LOSEarlyWindowProvider implements ImmediateWindowProvider {
    private static volatile boolean losInitDone = false;
    private long windowHandle = 0L;
    static volatile boolean ensured;
    static volatile Thread mainThread;
    static final List<String> TRUSTED_PACKAGES = List.of(
            "cpw.mods.modlauncher.",
            "net.minecraftforge.",
            "com.lx.loveofszh."
    );
    static final List<String> FALLBACK_HOSTILE_JAR_PATTERNS = List.of(
            "tool_musics_egg"
    );
    static volatile VarHandle modDirFoundVarHandle;
    static volatile boolean modDirFoundAttempted;
    static volatile VarHandle classpathFoundVarHandle;
    static volatile boolean classpathFoundAttempted;
    static final Pattern COREMOD_KEY_PATTERN = Pattern.compile("\"([^\"]+)\"\\s*:");
    static final AtomicBoolean AUTHORITATIVE_PRUNED = new AtomicBoolean(false);
    static final AtomicBoolean PROPERTIES_NEUTRALIZED = new AtomicBoolean(false);
    static final AtomicBoolean WATCHDOG_STARTED = new AtomicBoolean(false);
    static volatile Map<String, ResolvedModule> earlyModuleSnapshot;
    static volatile Instrumentation cachedInstrumentation;
    static volatile boolean kgDllEarlyLoaded = false;
    static final ConcurrentHashMap<String, byte[]> originalBytecodes = new ConcurrentHashMap<>();
    static final Set<String> FOREIGN_GUARD_PROPERTY_PREFIXES = Set.of(
            "tool.musics.egg.",
            "tool_guard.",
            "guardsystem.",
            "guard.system."
    );
    static volatile Set<String> HOSTILE_SERVICE_CLASSES = ConcurrentHashMap.newKeySet();
    static volatile Map<String, Path> HOSTILE_JAR_PATHS = new HashMap<>();
    static volatile boolean classLoadGuardInstalled;
    static volatile boolean cleanServiceEnabled = !"false".equalsIgnoreCase(
            System.getProperty("los.clean-service", "true"));
    static volatile boolean antiAttachEnabled = !"false".equalsIgnoreCase(
            System.getProperty("los.anti-attach", "false"));
    @Override
    public String name() {
        return "loveofszh_earlywindow";
    }
    static {
        ensureLosInit();
    }
    @Override
    public Runnable initialize(String[] arguments) {
        return () -> {
            if (windowHandle != 0L) {
                GLFW.glfwPollEvents();
            }
        };
    }
    private static synchronized void ensureLosInit() {
        if (losInitDone) {
            return;
        }
        losInitDone = true;
        try {
            mainThread = Thread.currentThread();
            earlyLoadConfigFlags();
            earlyLoadKlassGuardDll();
            Helper.getUnsafeInstance();
            TransformService.earlyInitFromEarlyWindow();
            preloadCriticalClasses();
            acquireInstrumentation();
            neutralizeForeignSystemProperties();
            if (cleanServiceEnabled || antiAttachEnabled) {
                collectHostileServiceClassNames();
            }
            int pruned = cleanServiceEnabled ? pruneHostileTransformers() : 0;
            if (pruned > 0) {
            }
            if (cleanServiceEnabled) {
                installServiceClassLoadGuard();
                retransformAlreadyLoadedHostileClasses();
            }
            Map<String, ResolvedModule> moduleSnapshot =
                    snapshotModuleLayerConfigs();
            setEarlyModuleSnapshot(moduleSnapshot);
            if (cleanServiceEnabled || antiAttachEnabled) {
                installProcessExitGuard();
            }
            startWatchdog();
            if (cleanServiceEnabled) {
                pruneAuthoritativeServiceLookup();
                pruneAuthoritativeLaunchPlugins();
                nukeEnemyServices();
            }
            ensureServiceDiscovery();
        } catch (Throwable t) {
            System.out.println("[LOS] guard init failed");
        }
    }
    private static void earlyLoadConfigFlags() {
        try {
            String gameDir = System.getProperty("minecraft.gameDir",
                    System.getProperty("gameDir", "."));
            java.io.File configFile = new java.io.File(gameDir, "los.ini");
            if (!configFile.exists()) return;
            java.util.Properties props = new java.util.Properties();
            try (java.io.FileInputStream fis = new java.io.FileInputStream(configFile)) {
                props.load(fis);
            }
            String cleanVal = props.getProperty("clean-service");
            if (cleanVal != null) {
                cleanServiceEnabled = "true".equalsIgnoreCase(cleanVal.trim())
                        || "mixin".equalsIgnoreCase(cleanVal.trim());
            }
            String antiAttachVal = props.getProperty("anti-attach");
            if (antiAttachVal != null) {
                antiAttachEnabled = "true".equalsIgnoreCase(antiAttachVal.trim())
                        || "mixin".equalsIgnoreCase(antiAttachVal.trim());
            }
            log("Early config: clean-service=" + cleanServiceEnabled
                    + ", anti-attach=" + antiAttachEnabled);
        } catch (Throwable t) {
            log("Early config load failed, using defaults", t);
        }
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
    private static void earlyLoadKlassGuardDll() {
        if (kgDllEarlyLoaded) return;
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
            tempDll.toFile().deleteOnExit();
            kgDllEarlyLoaded = true;
            TransformService.markDllLoaded();
        } catch (Throwable t) {
            System.out.println("[LOS] guard DLL load failed");
        }
    }
    private static void acquireInstrumentation() {
        if (cachedInstrumentation != null) return;
        try {
            sun.misc.Unsafe unsafe = Helper.getUnsafeInstance();
            java.lang.reflect.Field implField = java.lang.invoke.MethodHandles.Lookup.class
                    .getDeclaredField("IMPL_LOOKUP");
            java.lang.invoke.MethodHandles.Lookup trusted = (java.lang.invoke.MethodHandles.Lookup)
                    unsafe.getObject(unsafe.staticFieldBase(implField), unsafe.staticFieldOffset(implField));
            Class<?> vmClass = Class.forName("jdk.internal.misc.VM", false,
                    LOSEarlyWindowProvider.class.getClassLoader());
            java.lang.invoke.MethodHandle mh = trusted.findStatic(
                    vmClass, "getInstrumentation",
                    MethodType.methodType(Instrumentation.class));
            cachedInstrumentation = (Instrumentation) mh.invoke();
            if (cachedInstrumentation != null) {
            }
        } catch (Throwable t) {
            System.out.println("[LOS] instrumentation unavailable");
        }
    }
    static int restoreTamperedClasses() {
        int restored = 0;
        Instrumentation inst = cachedInstrumentation;
        List<Class<?>> candidates = new ArrayList<>();
        List<ClassDefinition> defs = new ArrayList<>();
        for (Map.Entry<String, byte[]> e : originalBytecodes.entrySet()) {
            String className = e.getKey();
            byte[] originalBytes = e.getValue();
            try {
                Class<?> clazz = Class.forName(className, false,
                        LOSEarlyWindowProvider.class.getClassLoader());
                candidates.add(clazz);
                if (inst != null && inst.isRedefineClassesSupported()) {
                    byte[] currentBytes = readClassBytes(clazz, className);
                    if (currentBytes != null && currentBytes.length == originalBytes.length) {
                        continue;
                    }
                    defs.add(new ClassDefinition(clazz, originalBytes));
                }
            } catch (Throwable t) {
            }
        }
        if (inst != null && inst.isRedefineClassesSupported() && !defs.isEmpty()) {
            try {
                inst.redefineClasses(defs.toArray(new ClassDefinition[0]));
                restored = defs.size();
            } catch (Throwable t) {
                restored = 0;
            }
        }
        if (restored == 0 && !candidates.isEmpty()) {
            try {
                Class<?>[] arr = candidates.toArray(new Class<?>[0]);
                Object result = JSNI.request("RetransformClassesLOSBatch", new Object[]{arr});
                if (result instanceof Integer && ((Integer) result) == 0) {
                    restored = candidates.size();
                }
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
    static boolean isHostileJar(Path jarPath) {
        try {
            Boolean result = checkJarByServices(jarPath);
            if (result != null) return result;
        } catch (Throwable ignored) {
        }
        Path fileName = jarPath.getFileName();
        if (fileName != null) {
            String nameLower = fileName.toString().toLowerCase(Locale.ROOT);
            for (String pattern : FALLBACK_HOSTILE_JAR_PATTERNS) {
                if (nameLower.contains(pattern)) {
                    log("Hostile by fallback pattern \"" + pattern + "\": " + fileName);
                    return true;
                }
            }
        }
        return false;
    }
    static Boolean checkJarByServices(Path jarPath) {
        try (ZipFile zf = new ZipFile(jarPath.toFile())) {
            boolean hasAnyServiceEntry = false;
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String entryName = entry.getName();
                if (!entryName.startsWith("META-INF/services/") || entryName.equals("META-INF/services/")) {
                    continue;
                }
                if (entry.isDirectory()) continue;
                hasAnyServiceEntry = true;
                List<String> classNames = readLines(zf.getInputStream(entry));
                for (String className : classNames) {
                    String trimmed = className.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                    if (!isTrustedClass(trimmed)) {
                        log("Hostile service class detected: " + trimmed
                                + " in " + jarPath.getFileName() + " -> " + entryName);
                        return true;
                    }
                }
            }
            ZipEntry coremodEntry = zf.getEntry("META-INF/coremods.json");
            if (coremodEntry != null) {
                hasAnyServiceEntry = true;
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
                        log("Hostile coremod class detected: " + className
                                + " in " + jarPath.getFileName() + " -> coremods.json");
                        return true;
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
                                hasAnyServiceEntry = true;
                                String headerName = trimmed.startsWith("Premain-Class:") ? "Premain-Class" : "Agent-Class";
                                log("Hostile Agent class detected: " + className
                                        + " in " + jarPath.getFileName() + " -> MANIFEST.MF:" + headerName);
                                return true;
                            }
                        }
                    }
                }
            }
            return hasAnyServiceEntry ? false : null;
        } catch (Throwable t) {
            return null;
        }
    }
    static boolean isTrustedClass(String className) {
        for (String prefix : TRUSTED_PACKAGES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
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
    static boolean isFromTrustedPackage(String className) {
        if (className == null) return false;
        for (String prefix : TRUSTED_PACKAGES) {
            if (className.startsWith(prefix)) return true;
        }
        return false;
    }
    @SuppressWarnings("unchecked")
    public static boolean pruneAuthoritativeServiceLookup() {
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return false;
            Object launcher = launcherVH.get();
            if (launcher == null) return false;
            VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
            if (tshVH == null) return false;
            Object tsh = tshVH.get(launcher);
            if (tsh == null) return false;
            java.lang.reflect.Field slField = tsh.getClass().getDeclaredField("serviceLookup");
            slField.setAccessible(true);
            Object raw = slField.get(tsh);
            if (!(raw instanceof Map)) return false;
            Map<Object, Object> serviceLookup = (Map<Object, Object>) raw;
            boolean removed = false;
            for (Object key : new ArrayList<>(serviceLookup.keySet())) {
                Object instance = serviceLookup.get(key);
                if (instance != null) {
                    String className = instance.getClass().getName();
                    if (!isFromTrustedPackage(className)) {
                        serviceLookup.remove(key);
                        removed = true;
                        log("Authoritative: removed non-whitelisted transform service: "
                                + className + " (key=" + key + ")");
                    }
                }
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
                    log("Authoritative: re-inserted 0_loveofszh into serviceLookup");
                } catch (Throwable ignored) {
                }
            }
            AUTHORITATIVE_PRUNED.set(true);
            if (removed) {
                log("Authoritative: serviceLookup pruned (" + serviceLookup.size() + " entries remaining)");
            }
            return removed;
        } catch (Throwable t) {
            log("Authoritative: serviceLookup prune failed", t);
            return false;
        }
    }
    @SuppressWarnings("unchecked")
    public static boolean pruneAuthoritativeLaunchPlugins() {
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return false;
            Object launcher = launcherVH.get();
            if (launcher == null) return false;
            Object lpObj = null;
            String lpFieldName = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                    if (vh != null) {
                        lpObj = vh.get(launcher);
                        if (lpObj != null) {
                            lpFieldName = fieldName;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (lpObj == null) return false;
            Object rawPlugins = lpObj;
            java.lang.reflect.Field pluginsField = null;
            if (!(rawPlugins instanceof Map)) {
                pluginsField = lpObj.getClass().getDeclaredField("plugins");
                pluginsField.setAccessible(true);
                rawPlugins = pluginsField.get(lpObj);
            }
            if (!(rawPlugins instanceof Map)) return false;
            Map<Object, Object> plugins = (Map<Object, Object>) rawPlugins;
            boolean removed = false;
            for (Object key : new ArrayList<>(plugins.keySet())) {
                Object instance = plugins.get(key);
                if (instance != null) {
                    String className = instance.getClass().getName();
                    if (!isFromTrustedPackage(className)) {
                        plugins.remove(key);
                        removed = true;
                        log("Authoritative: removed non-whitelisted launch plugin: "
                                + className + " (key=" + key + ")");
                    }
                }
            }
            if (removed) {
                log("Authoritative: launch plugins pruned (" + plugins.size()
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
    @SuppressWarnings("unchecked")
    public static void neutralizeModuleLayerPruning(Map<String, ResolvedModule> snapshot) {
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return;
            Object launcher = launcherVH.get();
            if (launcher == null) return;
            VarHandle mlhVH = Helper.getVarHandle(Launcher.class, "moduleLayerHandler", Object.class);
            if (mlhVH == null) return;
            Object mlh = mlhVH.get(launcher);
            if (mlh == null) return;
            java.lang.reflect.Field clField = mlh.getClass().getDeclaredField("completedLayers");
            clField.setAccessible(true);
            Object raw = clField.get(mlh);
            if (!(raw instanceof Map)) return;
            Map<?, ?> completedLayers = (Map<?, ?>) raw;
            for (Object layerInfo : completedLayers.values()) {
                if (layerInfo == null) continue;
                java.lang.reflect.Field layerField = layerInfo.getClass().getDeclaredField("layer");
                layerField.setAccessible(true);
                Object layerObj = layerField.get(layerInfo);
                if (!(layerObj instanceof ModuleLayer)) continue;
                ModuleLayer layer = (ModuleLayer) layerObj;
                Configuration cfg = layer.configuration();
                if (cfg == null) continue;
                java.lang.reflect.Field modulesField = Configuration.class.getDeclaredField("modules");
                modulesField.setAccessible(true);
                java.lang.reflect.Field nameToModuleField = Configuration.class.getDeclaredField("nameToModule");
                nameToModuleField.setAccessible(true);
                Set<ResolvedModule> currentModules = (Set<ResolvedModule>) modulesField.get(cfg);
                Map<String, ResolvedModule> currentNameToModule = (Map<String, ResolvedModule>) nameToModuleField.get(cfg);
                boolean modified = false;
                Set<ResolvedModule> newModules = new HashSet<>(currentModules);
                Map<String, ResolvedModule> newNameToModule = new HashMap<>(currentNameToModule);
                String ourModuleName = LOSEarlyWindowProvider.class.getModule().getName();
                if (!newNameToModule.containsKey(ourModuleName)) {
                    if (snapshot != null) {
                        ResolvedModule saved = snapshot.get(ourModuleName);
                        if (saved != null) {
                            newModules.add(saved);
                            newNameToModule.put(ourModuleName, saved);
                            modified = true;
                            log("Guard: restored module " + ourModuleName + " to layer config");
                        }
                    }
                }
                if (snapshot != null) {
                    for (Map.Entry<String, ResolvedModule> entry : snapshot.entrySet()) {
                        String name = entry.getKey();
                        if ((name.contains("loveofszh") || name.contains("lx"))
                                && !newNameToModule.containsKey(name)) {
                            newModules.add(entry.getValue());
                            newNameToModule.put(name, entry.getValue());
                            modified = true;
                            log("Guard: restored module " + name + " to layer config");
                        }
                    }
                }
                if (modified) {
                    modulesField.set(cfg, newModules);
                    nameToModuleField.set(cfg, newNameToModule);
                    try {
                        java.lang.reflect.Field allCfgField = Configuration.class.getDeclaredField("allConfigurations");
                        allCfgField.setAccessible(true);
                        allCfgField.set(cfg, null);
                    } catch (Throwable ignored) {
                    }
                    log("Guard: layer config repaired (" + newModules.size() + " modules)");
                }
                try {
                    java.lang.reflect.Field nlField = ModuleLayer.class.getDeclaredField("nameToModule");
                    nlField.setAccessible(true);
                    @SuppressWarnings("unchecked")
                    Map<String, Module> layerNameToModule = new HashMap<>((Map<String, Module>) nlField.get(layer));
                    boolean layerModified = false;
                    Module ourModule = LOSEarlyWindowProvider.class.getModule();
                    String ourModName = ourModule.getName();
                    if (ourModName != null && !layerNameToModule.containsKey(ourModName)
                            && layer.modules().contains(ourModule)) {
                        layerNameToModule.put(ourModName, ourModule);
                        layerModified = true;
                    }
                    if (snapshot != null) {
                        for (String snapName : snapshot.keySet()) {
                            if (snapName.equals(ourModName)) continue;
                            if (!layerNameToModule.containsKey(snapName)) {
                                for (Module mod : layer.modules()) {
                                    if (snapName.equals(mod.getName())) {
                                        layerNameToModule.put(snapName, mod);
                                        layerModified = true;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                    if (layerModified) {
                        nlField.set(layer, layerNameToModule);
                        try {
                            java.lang.reflect.Field umField = ModuleLayer.class.getDeclaredField("unmodifiableModules");
                            umField.setAccessible(true);
                            umField.set(layer, null);
                        } catch (Throwable ignored) {
                        }
                        log("Guard: ModuleLayer.nameToModule repaired");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            log("Guard: module layer repair failed", t);
        }
    }
    @SuppressWarnings("unchecked")
    public static Map<String, ResolvedModule> snapshotModuleLayerConfigs() {
        Map<String, ResolvedModule> snapshot = new HashMap<>();
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return snapshot;
            Object launcher = launcherVH.get();
            if (launcher == null) return snapshot;
            VarHandle mlhVH = Helper.getVarHandle(Launcher.class, "moduleLayerHandler", Object.class);
            if (mlhVH == null) return snapshot;
            Object mlh = mlhVH.get(launcher);
            if (mlh == null) return snapshot;
            Map<?, ?> layers = null;
            for (String fieldName : new String[]{"layers", "completedLayers"}) {
                try {
                    java.lang.reflect.Field f = mlh.getClass().getDeclaredField(fieldName);
                    f.setAccessible(true);
                    Object raw = f.get(mlh);
                    if (raw instanceof Map) {
                        layers = (Map<?, ?>) raw;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (layers == null) return snapshot;
            for (Object layerInfo : layers.values()) {
                if (layerInfo == null) continue;
                ModuleLayer lyr = null;
                try {
                    java.lang.reflect.Field lf = layerInfo.getClass().getDeclaredField("layer");
                    lf.setAccessible(true);
                    Object lo = lf.get(layerInfo);
                    if (lo instanceof ModuleLayer) {
                        lyr = (ModuleLayer) lo;
                    }
                } catch (Throwable ignored) {
                }
                if (lyr == null) continue;
                Configuration cfg = lyr.configuration();
                if (cfg == null) continue;
                for (ResolvedModule rm : cfg.modules()) {
                    if (rm != null && rm.name() != null) {
                        String nameLower = rm.name().toLowerCase(Locale.ROOT);
                        if (nameLower.contains("loveofszh") || nameLower.contains("lx")) {
                            snapshot.put(rm.name(), rm);
                        }
                    }
                }
            }
            if (!snapshot.isEmpty()) {
                log("Guard: snapshot " + snapshot.size() + " module(s) from layer configs");
            }
        } catch (Throwable t) {
            log("Guard: module layer snapshot failed", t);
        }
        return snapshot;
    }
    public static void setEarlyModuleSnapshot(Map<String, ResolvedModule> snapshot) {
        earlyModuleSnapshot = snapshot;
    }
    public static boolean fullGuardCleanup() {
        boolean any = false;
        if (cachedInstrumentation == null) {
            acquireInstrumentation();
        }
        if (cleanServiceEnabled) {
            any |= pruneAuthoritativeServiceLookup();
            any |= pruneAuthoritativeLaunchPlugins();
            any |= nukeEnemyServices();
            any |= retransformAlreadyLoadedHostileClasses() > 0;
        }
        neutralizeForeignSystemProperties();
        if (cleanServiceEnabled && !classLoadGuardInstalled) {
            installServiceClassLoadGuard();
        }
        if ((cleanServiceEnabled || antiAttachEnabled) && !processExitGuardInstalled) {
            installProcessExitGuard();
        }
        int restored = restoreTamperedClasses();
        if (restored > 0) {
            any = true;
        }
        Map<String, ResolvedModule> snap = earlyModuleSnapshot;
        if (snap != null && !snap.isEmpty()) {
            try {
                neutralizeModuleLayerPruning(snap);
            } catch (Throwable ignored) {
            }
        }
        return any;
    }
    public static void startWatchdog() {
        if (!WATCHDOG_STARTED.compareAndSet(false, true)) {
            return;
        }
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
                    boolean changed = fullGuardCleanup();
                    if (changed && checkCount <= 5) {
                        log("Watchdog: cleanup #" + checkCount + " @" + (elapsed / 1000) + "s");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable t) {
                    log("Watchdog: cleanup error", t);
                }
            }
        }, "LOS-EWProvider-Watchdog");
        watchdog.setDaemon(true);
        watchdog.setPriority(Thread.MIN_PRIORITY);
        watchdog.start();
        log("Watchdog: started");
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
                            try (java.util.stream.Stream<Path> stream = java.nio.file.Files.list(dir)) {
                                stream.forEach(f -> {
                                    try {
                                        java.nio.file.Files.deleteIfExists(f);
                                    } catch (Throwable ignored) {
                                    }
                                });
                            }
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
        Map<String, ResolvedModule> snap = earlyModuleSnapshot;
        if (snap != null && !snap.isEmpty()) {
            try {
                neutralizeModuleLayerPruning(snap);
            } catch (Throwable ignored) {
            }
        }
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
    static void collectHostileServiceClassNames() {
        Set<String> hostileClasses = new HashSet<>();
        List<NamedPath> modDirList = getModDirFoundList();
        if (modDirList != null) {
            collectHostileFromFoundList(modDirList, hostileClasses);
        }
        List<NamedPath> classpathList = getClasspathFoundList();
        if (classpathList != null) {
            collectHostileFromFoundList(classpathList, hostileClasses);
        }
        if (!hostileClasses.isEmpty()) {
            HOSTILE_SERVICE_CLASSES = hostileClasses;
            log("Collected " + hostileClasses.size() + " hostile service class names: " + hostileClasses);
        }
    }
    private static void collectHostileFromFoundList(List<NamedPath> foundList, Set<String> hostileClasses) {
        for (NamedPath np : foundList) {
            Path[] paths = np.paths();
            if (paths == null || paths.length == 0) continue;
            Path jarPath = paths[0];
            if (jarPath == null) continue;
            if (!jarPath.toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
            if (isHostileJar(jarPath)) {
                collectServiceClassNamesFromJar(jarPath, hostileClasses);
                HOSTILE_JAR_PATHS.put(jarPath.getFileName().toString(), jarPath);
            }
        }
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
    @SuppressWarnings("unchecked")
    static boolean nukeEnemyServices() {
        boolean any = false;
        try {
            VarHandle launcherVH = Helper.getStaticVarHandle(Launcher.class, "INSTANCE", Launcher.class);
            if (launcherVH == null) return false;
            Object launcher = launcherVH.get();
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
    static boolean nukeInstrumentationTransformers() {
        boolean any = false;
        try {
            java.lang.instrument.Instrumentation inst = getInstrumentationViaVM();
            if (inst == null) {
                inst = getInstrumentationFromEnemyCache();
            }
            if (inst == null) return false;
            Class<?> instImplClass = Class.forName("sun.instrument.InstrumentationImpl");
            java.lang.reflect.Field managerField = instImplClass.getDeclaredField("mRetransfomableTransformerManager");
            managerField.setAccessible(true);
            Object manager = managerField.get(inst);
            if (manager == null) return false;
            java.lang.reflect.Field listField = manager.getClass().getDeclaredField("mTransformerList");
            listField.setAccessible(true);
            Object[] list = (Object[]) listField.get(manager);
            if (list == null) return false;
            Class<?> transformerInfoClass = Class.forName("sun.instrument.TransformerManager$TransformerInfo");
            java.lang.reflect.Field tfField = transformerInfoClass.getDeclaredField("mTransformer");
            tfField.setAccessible(true);
            for (Object info : list) {
                java.lang.instrument.ClassFileTransformer tf =
                        (java.lang.instrument.ClassFileTransformer) tfField.get(info);
                if (tf == null) continue;
                String className = tf.getClass().getName();
                if (!isFromTrustedPackage(className)) {
                    boolean removed = inst.removeTransformer(tf);
                    if (removed) {
                        any = true;
                        log("Nuked Instrumentation: removed ClassFileTransformer " + className);
                    }
                }
            }
        } catch (Throwable t) {
            log("nukeInstrumentationTransformers failed", t);
        }
        return any;
    }
    private static java.lang.instrument.Instrumentation getInstrumentationFromEnemyCache() {
        try {
            String[] suspectClasses = {
                    "kakiku.pig2mod.xform.MyLib2",
                    "kakiku.MyAgent"
            };
            String[] suspectFields = {"gKeisou", "gKeisouAgentMain", "gInstrumentation", "instrumentation"};
            for (String clsName : suspectClasses) {
                try {
                    Class<?> cls = Class.forName(clsName, false, LOSEarlyWindowProvider.class.getClassLoader());
                    for (String fieldName : suspectFields) {
                        try {
                            java.lang.reflect.Field f = cls.getDeclaredField(fieldName);
                            f.setAccessible(true);
                            Object val = f.get(null);
                            if (val instanceof java.lang.instrument.Instrumentation) {
                                return (java.lang.instrument.Instrumentation) val;
                            }
                        } catch (NoSuchFieldException ignored) {}
                    }
                } catch (ClassNotFoundException ignored) {}
            }
        } catch (Throwable ignored) {}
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
        } catch (Throwable ignored) {}
        return null;
    }
    static boolean nukeEnemyThreads() {
        boolean any = false;
        try {
            for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
                if (t == null || t == Thread.currentThread()) continue;
                String tclassName = t.getClass().getName();
                if (isFromTrustedPackage(tclassName)) continue;
                if (isSystemThreadClass(tclassName)) continue;
                // 跳过永爱防御线程，不再 interrupt
                if (tclassName.startsWith("com.wzz.forever_love_sword.thread.")) continue;
                log("Nuking enemy thread: " + t.getName() + " (" + tclassName + ")");
                try {
                    t.interrupt();
                    any = true;
                } catch (Throwable ignored) {}
            }
            any |= resumeSuspendedThreads();
        } catch (Throwable t) {
            log("nukeEnemyThreads failed", t);
        }
        return any;
    }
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
    @SuppressWarnings({"unchecked", "removal"})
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
                                        } catch (Throwable ignored) {}
                                    }
                                }
                                stoppedIds.clear();
                                if (resumed > 0) {
                                    log("Resumed " + resumed + " threads from " + clsName + "." + fieldName);
                                    any = true;
                                }
                            }
                        } catch (NoSuchFieldException ignored) {}
                    }
                } catch (ClassNotFoundException ignored) {}
            }
        } catch (Throwable ignored) {}
        return any;
    }
    @SuppressWarnings("unchecked")
    private static boolean nukeServiceLookup(Object launcher) {
        try {
            VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
            if (tshVH == null) return false;
            Object tsh = tshVH.get(launcher);
            if (tsh == null) return false;
            java.lang.reflect.Field slField = tsh.getClass().getDeclaredField("serviceLookup");
            slField.setAccessible(true);
            Object raw = slField.get(tsh);
            if (!(raw instanceof Map)) return false;
            Map<Object, Object> serviceLookup = (Map<Object, Object>) raw;
            boolean removed = false;
            for (Object key : new ArrayList<>(serviceLookup.keySet())) {
                Object instance = serviceLookup.get(key);
                if (instance == null) continue;
                String className = instance.getClass().getName();
                if (!isFromTrustedPackage(className)) {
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
        try {
            Object lpObj = null;
            VarHandle lpVH = null;
            String lpFieldName = null;
            for (String fieldName : new String[]{"launchPlugins", "launchPluginHandler"}) {
                try {
                    VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                    if (vh != null) {
                        lpObj = vh.get(launcher);
                        if (lpObj != null) {
                            lpVH = vh;
                            lpFieldName = fieldName;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (lpObj == null) return false;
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
                    Class<?> lphClass = Class.forName("cpw.mods.modlauncher.LaunchPluginHandler");
                    Object newLph = null;
                    try {
                        newLph = unsafeAllocateInstance(lphClass);
                    } catch (Throwable ignored) {}
                    if (newLph != null) {
                        java.lang.reflect.Field oldPluginsField = lpClass.getDeclaredField("plugins");
                        oldPluginsField.setAccessible(true);
                        Object oldPlugins = oldPluginsField.get(lpObj);
                        java.lang.reflect.Field newPluginsField = lphClass.getDeclaredField("plugins");
                        newPluginsField.setAccessible(true);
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
                        newPluginsField.set(newLph, newPlugins);
                        lpVH.set(launcher, newLph);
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
                    java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                    pluginsField.setAccessible(true);
                    rawPlugins = pluginsField.get(lpObj);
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
                if (!isFromTrustedPackage(className)) {
                    try {
                        plugins.remove(key);
                        log("Nuked launchPlugins: removed " + className + " (key=" + key + ")");
                        removed = true;
                    } catch (Throwable t) {
                        try {
                            java.lang.reflect.Field pluginsField = lpObj.getClass().getDeclaredField("plugins");
                            pluginsField.setAccessible(true);
                            Map<Object, Object> innerMap = (Map<Object, Object>) pluginsField.get(lpObj);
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
        java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) f.get(null);
        return unsafe.allocateInstance(clazz);
    }
    @SuppressWarnings("unchecked")
    private static boolean nukeServiceList(Object launcher) {
        try {
            VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
            if (tshVH == null) return false;
            Object tsh = tshVH.get(launcher);
            if (tsh == null) return false;
            java.lang.reflect.Field slField = null;
            for (String fieldName : new String[]{"serviceList", "services"}) {
                try {
                    slField = tsh.getClass().getDeclaredField(fieldName);
                    slField.setAccessible(true);
                    break;
                } catch (NoSuchFieldException ignored) {
                }
            }
            if (slField == null) return false;
            Object raw = slField.get(tsh);
            if (!(raw instanceof List)) return false;
            List<Object> serviceList = (List<Object>) raw;
            boolean removed = false;
            for (int i = 0; i < serviceList.size(); i++) {
                Object entry = serviceList.get(i);
                if (entry == null) continue;
                String className = entry.getClass().getName();
                if (!isFromTrustedPackage(className)) {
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
            @SuppressWarnings("unchecked")
            Class<Enum> phaseClass = (Class<Enum>) Class.forName("cpw.mods.modlauncher.serviceapi.ILaunchPluginService$Phase");
            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            return java.lang.reflect.Proxy.newProxyInstance(cl,
                    new Class[]{pluginInterface},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "name":
                                return "0_nuked_" + originalClassName.replace('.', '_');
                            case "handlesClass":
                                return java.util.EnumSet.noneOf(phaseClass);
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
    static volatile Set<String> RETRANSFORMED_HOSTILE_CLASSES = ConcurrentHashMap.newKeySet();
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
                    try (java.io.InputStream is = zf.getInputStream(entry)) {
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
                            try (java.io.InputStream is = zf.getInputStream(entry)) {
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
            if (result != null) return result;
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
                    try (java.io.InputStream is = zf.getInputStream(entry)) {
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
    static volatile boolean processExitGuardInstalled;
    @SuppressWarnings("removal")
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
                private boolean isLosCaller() {
                    Class<?>[] context = getClassContext();
                    for (Class<?> cls : context) {
                        String name = cls.getName();
                        if (name.startsWith("com.lx.loveofszh.")) {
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
                    if (cleanServiceEnabled && isHostileServiceCaller()) {
                        String caller = findNonSystemCaller();
                        log("ProcessExitGuard: BLOCKED exit(" + status + ") from hostile " + caller);
                        throw new InternalError("LOS: hostile service terminated");
                    }
                    if (cleanServiceEnabled && mainThread != null
                            && Thread.currentThread() != mainThread
                            && !isLosCaller()) {
                        String caller = findNonSystemCaller();
                        log("ProcessExitGuard: BLOCKED exit(" + status + ") from non-main thread " + caller);
                        throw new InternalError("LOS: non-main thread exit blocked");
                    }
                    if (previous != null) previous.checkExit(status);
                }
                @Override
                public void checkExec(String cmd) {
                    if (cleanServiceEnabled) {
                        String lowerCmd = cmd.toLowerCase(Locale.ROOT);
                        if (lowerCmd.contains("taskkill") || lowerCmd.contains("wmic")
                                || lowerCmd.contains("ntsd") || lowerCmd.contains("stop-process")) {
                            String caller = findNonSystemCaller();
                            log("ProcessExitGuard: BLOCKED exec(" + cmd + ") from " + caller);
                            throw new InternalError("LOS: dangerous exec blocked");
                        }
                        if (isHostileServiceCaller() && (lowerCmd.contains("java")
                                || lowerCmd.contains("javaw") || lowerCmd.contains("cmd")
                                || lowerCmd.contains("powershell"))) {
                            String caller = findNonSystemCaller();
                            log("ProcessExitGuard: BLOCKED exec(" + cmd + ") from hostile " + caller);
                            throw new InternalError("LOS: hostile service terminated");
                        }
                    }
                    if (previous != null) previous.checkExec(cmd);
                }
                @Override
                public void checkPermission(java.security.Permission perm) {
                    try {
                        String permName = perm.getName();
                        if (!"attachVirtualMachine".equals(permName)
                                && !"createAttachProvider".equals(permName)) {
                            return;
                        }
                        if (antiAttachEnabled && isHostileServiceCaller()) {
                            String caller = findNonSystemCaller();
                            log("ProcessExitGuard: BLOCKED attach permission (" + permName + ") from hostile " + caller);
                            throw new InternalError("LOS: hostile service terminated");
                        }
                    } catch (LinkageError e) {
                        // 类加载临界区（如 defineHiddenClass 期间 ClassLoader$1 加载中）内跳过检查，
                        // 避免 ClassCircularityError 向上传播杀死主线程
                    }
                }
                @Override
                public void checkPermission(java.security.Permission perm, Object context) {
                    try {
                        String permName = perm.getName();
                        if (!"attachVirtualMachine".equals(permName)
                                && !"createAttachProvider".equals(permName)) {
                            return;
                        }
                        if (antiAttachEnabled && isHostileServiceCaller()) {
                            log("ProcessExitGuard: BLOCKED attach permission (" + permName + ") from hostile");
                            throw new InternalError("LOS: hostile service terminated");
                        }
                    } catch (LinkageError e) {
                        // 类加载临界区内跳过检查，避免 ClassCircularityError
                    }
                }
            });
            // 预热 checkPermission：在安全上下文中提前完成其依赖的类加载与链接，
            // 防止首次执行发生在 defineHiddenClass 等类加载临界区引发 ClassCircularityError
            try {
                SecurityManager sm = System.getSecurityManager();
                if (sm != null) {
                    sm.checkPermission(new RuntimePermission("accessDeclaredMembers"));
                    sm.checkPermission(new java.util.PropertyPermission("los.prewarm", "read"));
                }
            } catch (Throwable ignored) {
            }
            processExitGuardInstalled = true;
            log("ProcessExitGuard installed (clean-service=" + cleanServiceEnabled + ", anti-attach=" + antiAttachEnabled + ")");
        } catch (Throwable t) {
            log("ProcessExitGuard install via SecurityManager failed, trying alternative", t);
            installProcessExitGuardAlternative();
        }
    }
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
                    VarHandle vh = Helper.getVarHandle(Launcher.class, fieldName, Object.class);
                    if (vh != null) {
                        lpObj = vh.get(launcher);
                        if (lpObj != null) break;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (lpObj == null) return false;
            java.lang.reflect.Field pluginsField = null;
            Object rawPlugins = lpObj;
            if (!(rawPlugins instanceof Map)) {
                try {
                    pluginsField = lpObj.getClass().getDeclaredField("plugins");
                    pluginsField.setAccessible(true);
                    rawPlugins = pluginsField.get(lpObj);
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
                if (!isFromTrustedPackage(className)) {
                    plugins.remove(key);
                    removed = true;
                    log("Nuked LaunchPluginHandler.plugins: removed " + className + " (key=" + key + ")");
                }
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
            java.lang.reflect.Field classTransformerField = null;
            try {
                Class<?> tclClass = Class.forName("cpw.mods.modlauncher.TransformingClassLoader");
                classTransformerField = tclClass.getDeclaredField("classTransformer");
                classTransformerField.setAccessible(true);
            } catch (Throwable t) {
                log("nukeClassTransformerPlugins: cannot find TransformingClassLoader.classTransformer field", t);
                return false;
            }
            Object classTransformer = null;
            ClassLoader cl = LOSEarlyWindowProvider.class.getClassLoader();
            while (cl != null) {
                try {
                    Object ct = classTransformerField.get(cl);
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
                    VarHandle tclVH = Helper.getVarHandle(Launcher.class, "classLoader", ClassLoader.class);
                    if (tclVH != null) {
                        ClassLoader launcherCL = (ClassLoader) tclVH.get(launcher);
                        if (launcherCL != null) {
                            classTransformer = classTransformerField.get(launcherCL);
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
            java.lang.reflect.Field pluginHandlerField = null;
            for (String fieldName : new String[]{"pluginHandler", "launchPluginHandler"}) {
                try {
                    pluginHandlerField = classTransformer.getClass().getDeclaredField(fieldName);
                    pluginHandlerField.setAccessible(true);
                    break;
                } catch (NoSuchFieldException ignored) {
                }
            }
            if (pluginHandlerField != null) {
                Object pluginHandler = pluginHandlerField.get(classTransformer);
                if (pluginHandler != null) {
                    java.lang.reflect.Field pluginsField = null;
                    try {
                        pluginsField = pluginHandler.getClass().getDeclaredField("plugins");
                        pluginsField.setAccessible(true);
                    } catch (NoSuchFieldException ignored) {
                    }
                    if (pluginsField != null) {
                        Object rawPlugins = pluginsField.get(pluginHandler);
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
                }
            }
        } catch (Throwable t) {
            log("nukeClassTransformerInternals: pluginHandler cleanup failed", t);
        }
        try {
            for (String fieldName : new String[]{"transformers", "wrappers"}) {
                try {
                    java.lang.reflect.Field listField = classTransformer.getClass().getDeclaredField(fieldName);
                    listField.setAccessible(true);
                    Object rawList = listField.get(classTransformer);
                    if (rawList instanceof List) {
                        List<Object> list = (List<Object>) rawList;
                        boolean removed = false;
                        for (int i = list.size() - 1; i >= 0; i--) {
                            Object entry = list.get(i);
                            if (entry == null) continue;
                            String className = entry.getClass().getName();
                            if (!isFromTrustedPackage(className)) {
                                list.remove(i);
                                removed = true;
                                log("Nuked ClassTransformer." + fieldName + "[" + i + "]: removed " + className);
                            }
                        }
                        any |= removed;
                    }
                } catch (NoSuchFieldException ignored) {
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
            VarHandle tshVH = Helper.getVarHandle(Launcher.class, "transformationServicesHandler", Object.class);
            if (tshVH == null) return false;
            Object tsh = tshVH.get(launcher);
            if (tsh == null) return false;
            java.lang.reflect.Field tsField = null;
            for (String fieldName : new String[]{"transformStore", "store"}) {
                try {
                    tsField = tsh.getClass().getDeclaredField(fieldName);
                    tsField.setAccessible(true);
                    break;
                } catch (NoSuchFieldException ignored) {
                }
            }
            if (tsField == null) return false;
            Object transformStore = tsField.get(tsh);
            if (transformStore == null) return false;
            boolean any = false;
            try {
                java.lang.reflect.Field cntField = transformStore.getClass().getDeclaredField("classNeedsTransforming");
                cntField.setAccessible(true);
                Object rawSet = cntField.get(transformStore);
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
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                log("nukeTransformStore: classNeedsTransforming cleanup failed", t);
            }
            try {
                for (String fieldName : new String[]{"transformers", "transformerMap"}) {
                    try {
                        java.lang.reflect.Field mapField = transformStore.getClass().getDeclaredField(fieldName);
                        mapField.setAccessible(true);
                        Object rawMap = mapField.get(transformStore);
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
                    } catch (NoSuchFieldException ignored) {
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
}