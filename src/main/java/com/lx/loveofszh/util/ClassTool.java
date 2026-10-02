package com.lx.loveofszh.util;

import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.service.TransformService;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.syncher.SynchedEntityData.DataItem;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import sun.misc.Unsafe;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.ProtectionDomain;
import com.lx.loveofszh.service.LOSTrace;

/**
 * HotSpot 对象头里的 klass 字：读、写、换体，以及换体要用的类内省。
 *
 * <p>原先这十几号成员（klass 偏移探测、replaceMode、八种写 klass 的写法、四个入口、
 * replaceEntityType、findFieldByType）连同它们依赖的 VarHandle / MemorySegment 反射缓存，
 * 全写死在物品类 LoveOFSzhSword 里。物品类不该知道 narrowKlass 是 4 字节还是 8 字节 ——
 * 这里按 TaiChiSword 的 util/ClassTool 归位。
 *
 * <p><b>硬约束：换体要求源类与目标类实例布局逐字节一致。</b>多一个字段就是越界写，
 * GC 按目标类布局把邻居对象的字节当成引用去 mark，会直接崩 JVM。所以能被换 klass 的
 * 类必须零新增实例字段（recode/LOSEntityGetterAdapter 就是因为这个才存在的）。
 *
 * <p>Unsafe 一律走 {@link Helper#getUnsafeInstance()}：native 自实现优先，
 * 其次 trusted VarHandle，最后才是反射 —— 与全仓同一份缓存，谁最早拿到谁占住。
 */
public final class ClassTool {

    private ClassTool() {
    }

    public static final Unsafe UNSAFE;
    public static final long ENTITY_DATA_OFFSET;
    public static final long ITEMS_BY_ID_OFFSET;
    public static final long DATA_VALUE_OFFSET;
    public static final long HEALTH_OFFSET;
    public static final long MAX_HEALTH_OFFSET;
    static {
        Unsafe u = null;
        long edOff = -1L, ibiOff = -1L, dvOff = -1L, ho = -1L, mho = -1L;
        try {
            u = com.lx.loveofszh.bytecode.Helper.getUnsafeInstance();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("ClassTool.ClassTool", ignored);
        }

        if (u != null) {

            // 偏移获取 native 缓存优先（fieldOffset 封装），UNSAFE 反射偏移兜底
            for (String name : new String[]{"entityData", "f_19804_"}) {
                try {
                    edOff = EntityUtil.fieldOffset(Entity.class, name);
                    if (edOff < 0) edOff = u.objectFieldOffset(Entity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ClassTool.ClassTool", ignored);
                }
            }

            for (String name : new String[]{"itemsById", "f_135345_"}) {
                try {
                    ibiOff = EntityUtil.fieldOffset(SynchedEntityData.class, name);
                    if (ibiOff < 0) ibiOff = u.objectFieldOffset(SynchedEntityData.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ClassTool.ClassTool", ignored);
                }
            }

            for (String name : new String[]{"value", "f_135391_"}) {
                try {
                    dvOff = EntityUtil.fieldOffset(DataItem.class, name);
                    if (dvOff < 0) dvOff = u.objectFieldOffset(DataItem.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ClassTool.ClassTool", ignored);
                }
            }

            for (String name : new String[]{"health", "f_19789_", "field_6034"}) {
                try {
                    ho = EntityUtil.fieldOffset(LivingEntity.class, name);
                    if (ho < 0) ho = u.objectFieldOffset(LivingEntity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ClassTool.ClassTool", ignored);
                }
            }

            for (String name : new String[]{"maxHealth", "f_19788_", "field_6033"}) {
                try {
                    mho = EntityUtil.fieldOffset(LivingEntity.class, name);
                    if (mho < 0) mho = u.objectFieldOffset(LivingEntity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ClassTool.ClassTool", ignored);
                }
            }
        }
        UNSAFE = u;
        ENTITY_DATA_OFFSET = edOff;
        ITEMS_BY_ID_OFFSET = ibiOff;
        DATA_VALUE_OFFSET = dvOff;
        HEALTH_OFFSET = ho;
        MAX_HEALTH_OFFSET = mho;
    }
    private static final java.lang.invoke.MethodHandles.Lookup IMPL_LOOKUP;
    static {
        java.lang.invoke.MethodHandles.Lookup lkp = null;
        // native 优先读取静态字段（绕过 Java 层反射拦截），Unsafe 偏移链兜底
        try {
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                lkp = (java.lang.invoke.MethodHandles.Lookup) com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(
                        java.lang.invoke.MethodHandles.Lookup.class, "IMPL_LOOKUP");
            }
        } catch (Throwable ignoredNative) {
            LOSTrace.swallowed("ClassTool.static-init", ignoredNative);
        }
        if (lkp == null) {
            try {
                java.lang.reflect.Field implLookupField = java.lang.invoke.MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
                sun.misc.Unsafe u = com.lx.loveofszh.bytecode.Helper.getUnsafeInstance();
                if (u != null) {
                    lkp = (java.lang.invoke.MethodHandles.Lookup) u.getObject(u.staticFieldBase(implLookupField), u.staticFieldOffset(implLookupField));
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ClassTool.ClassTool", ignored);
            }
        }
        IMPL_LOOKUP = lkp;
    }

    /**
     * 对象头 mark word 占 8 字节，klass 字紧随其后
     */
    private static final long KLASS_OFFSET = 8L;

    /**
     * 压缩 klass 指针（默认开）决定用 int 还是 long 读写；宽度搞错会留半截指针
     */
    private static final boolean USE_COMPRESSED_KLASS;

    /**
     * 写 klass 的实现选择：0=Volatile 1=copyMemory 2=CAS 3=long 4=非volatile 5=VarHandle 6=MemorySegment 7=native
     */
    public static int replaceMode = 0;

    /**
     * EntityType 字段在 Entity 里的偏移（延迟探测，供 replaceEntityType 用）
     */
    private static long TYPE_OFFSET = -1L;

    private static volatile VarHandle intBufferVarHandle = null;
    private static volatile boolean varHandleInitialized = false;
    /**
     * Buffer.address 字段，用来取直接 ByteBuffer 的原生地址
     */
    private static volatile Field bufferAddressField = null;
    /**
     * MemorySegment API 的反射缓存（JDK 内部类，拿不到就整条路不可用）
     */
    private static volatile boolean msChecked = false;
    private static volatile boolean msAvailable = false;
    private static volatile java.lang.reflect.Method msOfNative;
    private static volatile java.lang.reflect.Method msSet;
    private static volatile Object msJavaInt;

    public static boolean usesCompressedKlass() {
        return USE_COMPRESSED_KLASS;
    }

    static {
        boolean compressed = true;
        try {
            Object o = UNSAFE.allocateInstance(Object.class);
            long fullKlass = UNSAFE.getLong(o, KLASS_OFFSET);
            compressed = (fullKlass >>> 32) == 0;
        } catch (Throwable t) {
            System.out.println("[LOS] ClassTool: klass 宽度探测失败，按压缩指针处理 " + t);
        }
        USE_COMPRESSED_KLASS = compressed;
        System.out.println("[LOS] ClassTool: USE_COMPRESSED_KLASS=" + compressed + ", KLASS_OFFSET=" + KLASS_OFFSET);
    }


    public static void replaceClass(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;
        // 确保目标类已初始化 — 防止 GC 扫描未初始化的 klass 元数据导致 JVM 原生崩溃
        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;
        // class-diff 检查：只有对象当前类与目标类不同时才写 klass 指针。
        // 避免每 tick 冗余写 klass 指针（JIT 编译的代码假设 klass 稳定，频繁翻转会导致 JIT 崩溃）。
        if (object.getClass() == actualClass) return;
        try {
            UNSAFE.ensureClassInitialized(actualClass);
        } catch (Throwable t) {
            System.out.println("[LOS] replaceClass: ensureClassInitialized failed for " + targetClass.getName() + ": " + t);
        }
        replaceClassByMode(object, targetClass, replaceMode);
    }

    public static void replaceClassForce(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;
        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;
        try {
            UNSAFE.ensureClassInitialized(actualClass);
        } catch (Throwable t) {
            LOSTrace.swallowed("ClassTool.replaceClassForce", t);
        }
        replaceClassByMode(object, targetClass, replaceMode);
    }

    public static void replaceClassDirect(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;
        try {
            UNSAFE.ensureClassInitialized(targetClass);
            if (USE_COMPRESSED_KLASS) {
                int klassPtr = UNSAFE.getIntVolatile(UNSAFE.allocateInstance(targetClass), KLASS_OFFSET);
                UNSAFE.putIntVolatile(object, KLASS_OFFSET, klassPtr);
            } else {
                long klassPtr = UNSAFE.getLong(UNSAFE.allocateInstance(targetClass), KLASS_OFFSET);
                UNSAFE.putLong(object, KLASS_OFFSET, klassPtr);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("ClassTool.replaceClassDirect", ignored);
        }
    }

    public static void replaceClassByMode(Object object, Class<?> targetClass, int mode) {
        boolean ok = false;
        switch (mode) {
            case 1:
                replaceClassByCopyMemory(object, targetClass);
                ok = true;
                break;
            case 2:
                ok = replaceClassByCAS(object, targetClass);
                break;
            case 3:
                replaceClassByLong(object, targetClass);
                ok = true;
                break;
            case 4:
                replaceClassNoVolatile(object, targetClass);
                ok = true;
                break;
            case 5:
                replaceClassByVarHandle(object, targetClass);
                ok = varHandleInitialized;
                break;
            case 6:
                replaceClassByMemorySegment(object, targetClass);
                ok = msAvailable;
                break;
            case 7:
                replaceClassByNative(object, targetClass);
                ok = true;
                break;
            default:
                replaceClassByUnsafeVolatile(object, targetClass);
                ok = true;
                break;
        }
        if (!ok) {
            // fallback 到最可靠的 volatile 写
            replaceClassByUnsafeVolatile(object, targetClass);
        }
        // 非压缩 klass 模式下，4 字节读写模式自动 fallback 到 8 字节模式
        if (!USE_COMPRESSED_KLASS && mode != 3) {
            // 4 字节模式在非压缩 JVM 上无效，用 8 字节模式重试
            replaceClassByLong(object, targetClass);
        }
    }

    public static void replaceClassByUnsafeVolatile(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            int klass_ptr = UNSAFE.getIntVolatile(UNSAFE.allocateInstance(actualClass), KLASS_OFFSET);
            UNSAFE.putIntVolatile(object, KLASS_OFFSET, klass_ptr);
        } catch (InstantiationException e) {
            System.out.println("[LOS] replaceClassByUnsafeVolatile failed: " + e);
        }
    }

    public static void replaceClassByCopyMemory(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            Object template = UNSAFE.allocateInstance(actualClass);
            UNSAFE.copyMemory(template, 0L, object, 0L, 16L);
        } catch (InstantiationException ignored) {
            LOSTrace.swallowed("ClassTool.replaceClassByCopyMemory", ignored);
        }
    }

    public static boolean replaceClassByCAS(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return false;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            Object template = UNSAFE.allocateInstance(actualClass);
            int oldKlass = UNSAFE.getIntVolatile(object, KLASS_OFFSET);
            int newKlass = UNSAFE.getIntVolatile(template, KLASS_OFFSET);
            return UNSAFE.compareAndSwapInt(object, KLASS_OFFSET, oldKlass, newKlass);
        } catch (InstantiationException ignored) {
            return false;
        }
    }

    public static void replaceClassByLong(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            long klass_ptr = UNSAFE.getLong(UNSAFE.allocateInstance(actualClass), KLASS_OFFSET);
            UNSAFE.putLong(object, KLASS_OFFSET, klass_ptr);
        } catch (InstantiationException ignored) {
            LOSTrace.swallowed("ClassTool.replaceClassByLong", ignored);
        }
    }

    public static void replaceClassNoVolatile(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            int klass_ptr = UNSAFE.getInt(UNSAFE.allocateInstance(actualClass), KLASS_OFFSET);
            UNSAFE.putInt(object, KLASS_OFFSET, klass_ptr);
        } catch (InstantiationException ignored) {
            LOSTrace.swallowed("ClassTool.replaceClassNoVolatile", ignored);
        }
    }

    public static void replaceClassByVarHandle(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            Object template = UNSAFE.allocateInstance(actualClass);
            int klassPtr = UNSAFE.getIntVolatile(template, KLASS_OFFSET);

            // 延迟初始化 VarHandle
            if (!varHandleInitialized) {
                synchronized (ClassTool.class) {
                    if (!varHandleInitialized) {
                        intBufferVarHandle = MethodHandles.byteBufferViewVarHandle(
                                int[].class, ByteOrder.nativeOrder());
                        bufferAddressField = java.nio.Buffer.class.getDeclaredField("address");
                        bufferAddressField.setAccessible(true);
                        varHandleInitialized = true;
                    }
                }
            }
            if (intBufferVarHandle == null || bufferAddressField == null) return;

            // 用 VarHandle 将 klass 指针写入直接 ByteBuffer 的第 8 字节位置
            ByteBuffer buf = ByteBuffer.allocateDirect(16);
            buf.order(ByteOrder.nativeOrder());
            intBufferVarHandle.set(buf, 8, klassPtr);

            // 读取 ByteBuffer 的原生地址，用 Unsafe.copyMemory 将数据复制到目标对象 offset=8
            long bufAddr = bufferAddressField.getLong(buf);
            UNSAFE.copyMemory(null, bufAddr + 8, object, KLASS_OFFSET, 4L);
        } catch (Exception ignored) {
            LOSTrace.swallowed("ClassTool.replaceClassByVarHandle", ignored);
        }
    }

    public static void replaceClassByMemorySegment(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            Object template = UNSAFE.allocateInstance(actualClass);
            int klassPtr = UNSAFE.getIntVolatile(template, KLASS_OFFSET);

            // 延迟初始化 MemorySegment 反射
            if (!msChecked) {
                synchronized (ClassTool.class) {
                    if (!msChecked) {
                        try {
                            Class<?> msClass = Class.forName("jdk.incubator.foreign.MemorySegment");
                            Class<?> vaClass = Class.forName("jdk.incubator.foreign.ValueLayout");
                            Field javaIntField = vaClass.getDeclaredField("JAVA_INT");
                            javaIntField.setAccessible(true);
                            msJavaInt = javaIntField.get(null);
                            msOfNative = msClass.getMethod("ofNativeNative", long.class);
                            msSet = msClass.getMethod("set",
                                    Class.forName("jdk.incubator.foreign.ValueLayout"),
                                    long.class, int.class);
                            msAvailable = (msJavaInt != null && msOfNative != null && msSet != null);
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("ClassTool.replaceClassByMemorySegment", ignored);
                            msAvailable = false;
                        }
                        msChecked = true;
                    }
                }
            }
            if (!msAvailable) return;

            // 通过 JNI 获取对象的 oop 地址
            long objAddr = TransformService.nativeGetObjectAddress(object);
            if (objAddr == 0) return;

            // 创建原生 MemorySegment 并直接在 oop+8 处写入 klass 指针
            Object segment = msOfNative.invoke(null, objAddr + 8);
            msSet.invoke(segment, msJavaInt, 0L, klassPtr);
        } catch (Exception ignored) {
            LOSTrace.swallowed("ClassTool.replaceClassByMemorySegment", ignored);
        }
    }

    public static void replaceClassByNative(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            TransformService.nativeReplaceClass(object, actualClass);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("ClassTool.replaceClassByNative", ignored);
        }
    }

    public static void replaceEntityType(Object entity, EntityType<?> targetType) {
        try {
            if (TYPE_OFFSET == -1L) {
                // 字段枚举/签名 native 优先定位 EntityType 字段
                for (String fn : com.lx.loveofszh.util.EntityUtil.enumFieldNames(Entity.class)) {
                    String sig = com.lx.loveofszh.util.EntityUtil.fieldSig(Entity.class, fn);
                    if (sig != null && sig.contains("EntityType")) {
                        long off = com.lx.loveofszh.util.EntityUtil.fieldOffset(Entity.class, fn);
                        if (off >= 0) {
                            TYPE_OFFSET = off;
                            break;
                        }
                    }
                }
            }
            if (TYPE_OFFSET >= 0) {
                com.lx.loveofszh.util.EntityUtil.putObjectAt(entity, TYPE_OFFSET, targetType);
            }
        } catch (Exception e) {
            System.out.println("[LOS] replaceEntityType failed: " + e);
        }
    }

    public static Field findFieldByType(Class<?> clazz, Class<?> fieldType) throws NoSuchFieldException {
        // 字段枚举/签名 native 优先，反射兜底
        String targetSig = com.lx.loveofszh.jni.NativeUnsafe.sig(fieldType);
        for (String fn : com.lx.loveofszh.util.EntityUtil.enumFieldNames(clazz)) {
            String sig = com.lx.loveofszh.util.EntityUtil.fieldSig(clazz, fn);
            if (targetSig.equals(sig)) {
                try {
                    Field field = clazz.getDeclaredField(fn);
                    field.setAccessible(true);
                    return field;
                } catch (Exception ignored) {
                    LOSTrace.swallowed("ClassTool.findFieldByType", ignored);
                }
            }
        }
        for (Field field : clazz.getDeclaredFields()) {
            if (field.getType() == fieldType) {
                field.setAccessible(true);
                return field;
            }
        }
        throw new NoSuchFieldException("No field of type " + fieldType.getName() + " found in " + clazz.getName());
    }


    // ============================================================
    // 隐藏类定义 + 类字节码读取
    // ============================================================

    public static Class<?> defineHiddenClass(String name, ClassLoader loader, boolean initialize,
                                             Class<?> lookupClass, ProtectionDomain pd, ClassOption... options) throws Throwable {
        return defineHiddenClass(readClassBytes(name, loader), name, initialize, lookupClass, loader, pd, options);
    }
    public static Class<?> defineHiddenClass(byte[] bytes, String name, boolean initialize,
                                             Class<?> lookupClass, ClassLoader loader, ProtectionDomain pd, ClassOption... options) throws Throwable {
        java.util.Objects.requireNonNull(bytes);
        java.util.Set<ClassOption> opts = java.util.Set.of(options);
        int flags = 2 | ClassOption.optionsToFlag(opts);
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        if (loader == ClassLoader.getPlatformClassLoader()) {
            flags |= 8;
        }

        java.lang.invoke.MethodHandles.Lookup jlaLookup = IMPL_LOOKUP;
        Object jlaInstance = jlaLookup.unreflectVarHandle(
                Class.forName("jdk.internal.access.SharedSecrets").getDeclaredField("javaLangAccess")).get();
        java.lang.invoke.MethodHandle jlaDefineClassMethod = jlaLookup.findVirtual(
                Class.forName("jdk.internal.access.JavaLangAccess"),
                "defineClass",
                java.lang.invoke.MethodType.methodType(
                        Class.class, ClassLoader.class, Class.class, String.class, byte[].class,
                        ProtectionDomain.class, boolean.class, int.class, Object.class
                )
        );
        java.lang.invoke.MethodHandle lookupConstructor = jlaLookup.findConstructor(
                java.lang.invoke.MethodHandles.Lookup.class,
                java.lang.invoke.MethodType.methodType(void.class, Class.class, Class.class, int.class)
        );

        java.lang.invoke.MethodHandles.Lookup lookup = (java.lang.invoke.MethodHandles.Lookup) lookupConstructor.invoke(
                (Class) jlaDefineClassMethod.invoke(
                        jlaInstance,
                        loader,
                        (lookupClass != null ? lookupClass : com.lx.loveofszh.Loveofszh.class),
                        name,
                        bytes,
                        pd,
                        initialize,
                        flags,
                        null
                ),
                null,
                95
        );
        return lookup.lookupClass();
    }
    public static byte[] readClassBytes(String name, ClassLoader loader) throws java.io.IOException {
        if (name == null) {
            throw new NullPointerException();
        }
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        try (java.io.InputStream in = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (in == null) {
                throw new java.io.IOException("Resource not found: " + name);
            }
            return in.readAllBytes();
        }
    }
    public static void makeFieldNonFinal(Field f) {
        if (f == null) return;
        try {
            f.setAccessible(true);
            int mods = f.getModifiers();
            if ((mods & Modifier.FINAL) != 0) {
                try {
                    Field modifiersField = Field.class.getDeclaredField("modifiers");
                    modifiersField.setAccessible(true);
                    modifiersField.setInt(f, mods & ~Modifier.FINAL);
                } catch (Exception nsfe) {
                    LOSTrace.swallowed("ClassTool.makeFieldNonFinal", nsfe);
                }
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("ClassTool.makeFieldNonFinal", ignored);
        }
    }

    /** defineHiddenClass 的选项：和 java.lang.invoke.Lookup 那两个同名常量一一对应 */
    public enum ClassOption {
        NESTMATE,
        STRONG;

        static int optionsToFlag(java.util.Set<ClassOption> options) {
            int flag = 0;
            if (options.contains(NESTMATE)) flag |= 1;
            if (options.contains(STRONG)) flag |= 2;
            return flag;
        }
    }
}
