package com.lx.loveofszh.service;

import sun.misc.Unsafe;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodHandles.Lookup;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.ref.SoftReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

public final class HiddenClassHelper {

    public static final Unsafe UNSAFE;
    private static final Lookup TRUSTED;
    private static final Object JLA_INSTANCE;
    private static final MethodHandle JLA_DEFINE_CLASS;
    private static final MethodHandle LOOKUP_CONSTRUCTOR;
    private static final MethodHandle CL_DEFINE_CLASS;

    public static final VarHandle EETOP;
    public static final VarHandle CLASS_NAME;
    public static final VarHandle CLASS_MODULE;
    public static final VarHandle CLASS_LOADER;
    public static final VarHandle CLASS_DATA;
    public static final VarHandle CLASS_PACKAGE_NAME;
    public static final VarHandle CLASS_REFLECTION_DATA;
    public static final VarHandle ALLOW_SECURITY_MANAGER;

    private static final Map<String, Class<?>> HIDDEN_RE_CLASS_CACHE = new ConcurrentHashMap<>();

    private static final Set<String> REGISTERING = ConcurrentHashMap.newKeySet();

    private static volatile String cachedJarPath;
    private static final Object JAR_PATH_LOCK = new Object();

    static {
        Unsafe unsafe = null;
        try {
            Constructor<Unsafe> c = Unsafe.class.getDeclaredConstructor();
            c.setAccessible(true);
            unsafe = c.newInstance();
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        UNSAFE = unsafe;

        Lookup lookup = null;
        try {
            Field implLookupField = Lookup.class.getDeclaredField("IMPL_LOOKUP");
            lookup = (Lookup) UNSAFE.getObject(
                    UNSAFE.staticFieldBase(implLookupField),
                    UNSAFE.staticFieldOffset(implLookupField));
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        TRUSTED = lookup;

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

        if (TRUSTED != null) {
            try {
                Class<?> sharedSecrets = Class.forName("jdk.internal.access.SharedSecrets");
                VarHandle jlaVH = TRUSTED.findStaticVarHandle(
                        sharedSecrets, "javaLangAccess",
                        Class.forName("jdk.internal.access.JavaLangAccess"));
                jlaInstance = jlaVH.get();

                jlaDefineClass = TRUSTED.findVirtual(
                        Class.forName("jdk.internal.access.JavaLangAccess"),
                        "defineClass",
                        MethodType.methodType(Class.class,
                                ClassLoader.class, Class.class, String.class,
                                byte[].class, ProtectionDomain.class,
                                boolean.class, int.class, Object.class));

                lookupConstructor = TRUSTED.findConstructor(
                        Lookup.class,
                        MethodType.methodType(void.class, Class.class, Class.class, int.class));

                clDefineClass = TRUSTED.findVirtual(
                        ClassLoader.class, "defineClass",
                        MethodType.methodType(Class.class, String.class,
                                byte[].class, int.class, int.class));

                eetop = TRUSTED.findVarHandle(Thread.class, "eetop", long.class);

                className = TRUSTED.findVarHandle(Class.class, "name", String.class);
                classModule = TRUSTED.findVarHandle(Class.class, "module", Module.class);
                classLoader = TRUSTED.findVarHandle(Class.class, "classLoader", ClassLoader.class);
                classData = TRUSTED.findVarHandle(Class.class, "classData", Object.class);
                classPackageName = TRUSTED.findVarHandle(Class.class, "packageName", String.class);
                classReflectionData = TRUSTED.findVarHandle(Class.class, "reflectionData", SoftReference.class);

                allowSecMgr = TRUSTED.findStaticVarHandle(System.class, "allowSecurityManager", int.class);
            } catch (Throwable t) {
                t.printStackTrace(System.out);
            }
        }

        JLA_INSTANCE = jlaInstance;
        JLA_DEFINE_CLASS = jlaDefineClass;
        LOOKUP_CONSTRUCTOR = lookupConstructor;
        CL_DEFINE_CLASS = clDefineClass;

        EETOP = eetop;
        CLASS_NAME = className;
        CLASS_MODULE = classModule;
        CLASS_LOADER = classLoader;
        CLASS_DATA = classData;
        CLASS_PACKAGE_NAME = classPackageName;
        CLASS_REFLECTION_DATA = classReflectionData;
        ALLOW_SECURITY_MANAGER = allowSecMgr;
    }

    private HiddenClassHelper() {
    }

    // ==================== 公开 API ====================

    public static Lookup getLookup() {
        return TRUSTED;
    }

    public static void createHiddenThread(Runnable task, String name) {
        Thread thread = new Thread((ThreadGroup) null, task, name);
        thread.start();
        if (EETOP != null) {
            EETOP.set(thread, 0L);
        }
    }

    public static Class<?> defineHiddenClass(
            byte[] bytes, String name, boolean initialize,
            Class<?> lookupClass, ClassLoader loader, ProtectionDomain pd,
            ClassOption... options
    ) throws Throwable {
        Objects.requireNonNull(bytes);

        // 方式1：Lookup.defineHiddenClass（优先，真正的 hidden class）
        if (TRUSTED != null) {
            try {
                Class<?> anchor = lookupClass != null ? lookupClass : HiddenClassHelper.class;
                Lookup packageLookup = MethodHandles.privateLookupIn(anchor, TRUSTED);
                Lookup.ClassOption[] jdkOptions = toJdkClassOptions(options);
                Lookup hiddenLookup = packageLookup.defineHiddenClass(bytes, initialize, jdkOptions);
                return hiddenLookup.lookupClass();
            } catch (Throwable ignored) {
            }
        }

        // 方式2：JLA defineClass（fallback，也是 hidden class）
        if (JLA_DEFINE_CLASS != null && JLA_INSTANCE != null && LOOKUP_CONSTRUCTOR != null) {
            try {
                Set<ClassOption> opts = Set.of(options);
                int flags = 2 | ClassOption.optionsToFlag(opts);

                if (loader == null) {
                    loader = ClassLoader.getSystemClassLoader();
                }

                if (loader == ClassLoader.getPlatformClassLoader()) {
                    flags |= 8;
                }

                Class<?> hiddenClass = (Class<?>) JLA_DEFINE_CLASS.invoke(
                        JLA_INSTANCE,
                        loader,
                        lookupClass != null ? lookupClass : HiddenClassHelper.class,
                        name,
                        bytes,
                        pd,
                        initialize,
                        flags,
                        null
                );

                Lookup hiddenLookup = (Lookup) LOOKUP_CONSTRUCTOR.invoke(hiddenClass, null, -1);
                return hiddenLookup.lookupClass();
            } catch (Throwable ignored) {
            }
        }

        // 方式3：CL_DEFINE_CLASS（最后 fallback，非 hidden class）
        if (CL_DEFINE_CLASS != null) {
            if (loader == null) {
                loader = ClassLoader.getSystemClassLoader();
            }
            return defineClass(loader, name, bytes);
        }

        return null;
    }

    public static Class<?> defineClass(ClassLoader loader, String name) throws Throwable {
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        return defineClass(loader, name, read(name, loader));
    }

    public static Class<?> defineClass(ClassLoader loader, String name, byte[] bytes) throws Throwable {
        return (Class<?>) CL_DEFINE_CLASS.invokeExact(loader, name, bytes, 0, bytes.length);
    }

    public static void putClass(Object o, Class<?> clazz) {
        if (o != null && clazz != null && o.getClass() != clazz) {
            try {
                Method m = UNSAFE.getClass().getDeclaredMethod("ensureClassInitialized", Class.class);
                m.invoke(UNSAFE, clazz);
                int klassPtr = UNSAFE.getIntVolatile(UNSAFE.allocateInstance(clazz), UNSAFE.addressSize());
                UNSAFE.putIntVolatile(o, UNSAFE.addressSize(), klassPtr);
            } catch (Exception ex) {
                ex.printStackTrace(System.out);
            }
        }
    }

    public static String getClassName(Class<?> clazz) {
        return CLASS_NAME != null ? (String) CLASS_NAME.get(clazz) : null;
    }

    public static void setClassName(Class<?> clazz, String newName) {
        if (CLASS_NAME != null) CLASS_NAME.set(clazz, newName);
    }

    public static Module getClassModule(Class<?> clazz) {
        return CLASS_MODULE != null ? (Module) CLASS_MODULE.get(clazz) : null;
    }

    public static void setClassModule(Class<?> clazz, Module newModule) {
        if (CLASS_MODULE != null) CLASS_MODULE.set(clazz, newModule);
    }

    public static ClassLoader getClassLoader(Class<?> clazz) {
        return CLASS_LOADER != null ? (ClassLoader) CLASS_LOADER.get(clazz) : null;
    }

    public static void setClassLoader(Class<?> clazz, ClassLoader newLoader) {
        if (CLASS_LOADER != null) CLASS_LOADER.set(clazz, newLoader);
    }

    public static Object getClassData(Class<?> clazz) {
        return CLASS_DATA != null ? CLASS_DATA.get(clazz) : null;
    }

    public static void setClassData(Class<?> clazz, Object newData) {
        if (CLASS_DATA != null) CLASS_DATA.set(clazz, newData);
    }

    public static String getPackageName(Class<?> clazz) {
        return CLASS_PACKAGE_NAME != null ? (String) CLASS_PACKAGE_NAME.get(clazz) : null;
    }

    public static void setPackageName(Class<?> clazz, String newPkg) {
        if (CLASS_PACKAGE_NAME != null) CLASS_PACKAGE_NAME.set(clazz, newPkg);
    }

    public static SoftReference<?> getReflectionData(Class<?> clazz) {
        return CLASS_REFLECTION_DATA != null ? (SoftReference<?>) CLASS_REFLECTION_DATA.get(clazz) : null;
    }

    public static void setReflectionData(Class<?> clazz, SoftReference<?> newData) {
        if (CLASS_REFLECTION_DATA != null) CLASS_REFLECTION_DATA.set(clazz, newData);
    }

    public static int getAllowSecurityManager() {
        return ALLOW_SECURITY_MANAGER != null ? (int) ALLOW_SECURITY_MANAGER.get() : 0;
    }

    public static void setAllowSecurityManager(int value) {
        if (ALLOW_SECURITY_MANAGER != null) ALLOW_SECURITY_MANAGER.set(value);
    }

    public static byte[] read(String name, ClassLoader loader) throws IOException {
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
            byte[] bytes = readFromJar(name);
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

    public static void replaceWithHiddenClass(Object o, Class<?> normalClass) {
        if (o == null || normalClass == null) return;
        Class<?> hiddenClass = getHiddenReClass(normalClass.getName());
        if (hiddenClass != null) {
            putClass(o, hiddenClass);
        }
    }

    // ==================== 私有 / 辅助方法 ====================

    private static Lookup.ClassOption[] toJdkClassOptions(ClassOption... options) {
        if (options == null || options.length == 0) {
            return new Lookup.ClassOption[0];
        }
        Lookup.ClassOption[] result = new Lookup.ClassOption[options.length];
        for (int i = 0; i < options.length; i++) {
            switch (options[i]) {
                case NESTMATE:
                    result[i] = Lookup.ClassOption.NESTMATE;
                    break;
                case STRONG:
                    result[i] = Lookup.ClassOption.STRONG;
                    break;
            }
        }
        return result;
    }

    private static String getJarPath() {
        if (cachedJarPath == null) {
            synchronized (JAR_PATH_LOCK) {
                if (cachedJarPath == null) {
                    try {
                        cachedJarPath = Helper.getJarPath(HiddenClassHelper.class);
                    } catch (Throwable t) {
                        return null;
                    }
                }
            }
        }
        return cachedJarPath;
    }

    private static byte[] readFromJar(String className) {
        String jarPath = getJarPath();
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

    // ==================== 内部类 ====================

    public enum ClassOption {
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

    // ==================== HiddenService ====================

    /**
     * 隐藏服务——简单的任务生命周期管理。
     * 与 HiddenClassHelper 配合，以 hidden class 运行增加隐蔽性。
     */
    public static final class HiddenService implements Runnable {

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
