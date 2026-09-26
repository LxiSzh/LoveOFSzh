package com.lx.loveofszh.util;

import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.service.TransformService;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import sun.misc.Unsafe;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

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

    private static final Unsafe UNSAFE = Helper.getUnsafeInstance();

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
        }
    }

    public static void replaceClassByNative(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            TransformService.nativeReplaceClass(object, actualClass);
        } catch (Throwable ignored) {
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
                com.lx.loveofszh.util.Util.putObjectAt(entity, TYPE_OFFSET, targetType);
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

}
