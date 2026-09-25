package com.lx.loveofszh.jni;

import com.lx.loveofszh.core.LOSCore;

/**
 * Native 实现的 Unsafe 和反射 — 绕过 Java 层 Unsafe/反射拦截。
 *
 * <p>所有操作通过 JNI 在 native 层完成，不依赖：
 * <ul>
 *   <li>sun.misc.Unsafe（putLong/getObject/putObject 等）</li>
 *   <li>java.lang.reflect（Field.set/Method.invoke）</li>
 *   <li>java.lang.invoke.MethodHandles</li>
 * </ul>
 *
 * <p>实现方式：
 * <ul>
 *   <li>字段访问：JNI 的 GetFieldID + GetXXXField/SetXXXField（搜索类层次）</li>
 *   <li>方法调用：JNI 的 GetMethodID + CallXXXMethod</li>
 *   <li>裸内存：jobject handle 解引用得到 oop，直接读写内存</li>
 * </ul>
 *
 * <p>使用前必须调用 {@link #init()} 初始化。
 */
public class NativeUnsafe {

    private static volatile boolean initialized = false;
    private static volatile boolean available = false;

    /**
     * 初始化 — 测试 native 方法是否绑定可用。
     * 在 LOSCore.init() 或 DLL 加载后调用。
     */
    public static synchronized boolean init() {
        if (initialized) return available;
        initialized = true;
        try {
            // 用 objectAddress 测试 native 方法是否绑定
            long addr = objectAddress(new Object());
            if (addr != 0) {
                available = true;
                System.out.println("[LOS] NativeUnsafe: initialized (test addr=0x" + Long.toHexString(addr) + ")");
            } else {
                System.out.println("[LOS] NativeUnsafe: objectAddress returned 0, native not bound");
            }
        } catch (Throwable t) {
            System.out.println("[LOS] NativeUnsafe: init failed - " + t);
        }
        return available;
    }

    public static boolean isAvailable() {
        return available;
    }

    // ===== 字段读写（通过字段名，搜索类层次）=====

    /**
     * 读取 Object 类型字段（搜索类层次，包括父类）
     */
    public static native Object getObjectField(Object obj, String fieldName);

    /**
     * 写入 Object 类型字段（搜索类层次，包括父类）
     */
    public static native void putObjectField(Object obj, String fieldName, Object value);

    /**
     * 读取 long 类型字段
     */
    public static native long getLongField(Object obj, String fieldName);

    /**
     * 写入 long 类型字段
     */
    public static native void putLongField(Object obj, String fieldName, long value);

    /**
     * 读取 int 类型字段
     */
    public static native int getIntField(Object obj, String fieldName);

    /**
     * 写入 int 类型字段
     */
    public static native void putIntField(Object obj, String fieldName, int value);

    /**
     * 读取 boolean 类型字段
     */
    public static native boolean getBooleanField(Object obj, String fieldName);

    /**
     * 写入 boolean 类型字段
     */
    public static native void putBooleanField(Object obj, String fieldName, boolean value);

    /**
     * 读取 float 类型字段
     */
    public static native float getFloatField(Object obj, String fieldName);

    /**
     * 写入 float 类型字段
     */
    public static native void putFloatField(Object obj, String fieldName, float value);

    /**
     * 读取 double 类型字段
     */
    public static native double getDoubleField(Object obj, String fieldName);

    /**
     * 写入 double 类型字段
     */
    public static native void putDoubleField(Object obj, String fieldName, double value);

    /**
     * 写入 short 类型字段
     */
    public static native void putShortField(Object obj, String fieldName, short value);

    /**
     * 写入 byte 类型字段
     */
    public static native void putByteField(Object obj, String fieldName, byte value);

    // ===== 静态字段读写（通过字段名，搜索类层次）=====

    /**
     * 读取静态 Object 类型字段（搜索类层次，包括父类）
     */
    public static native Object getObjectStaticField(Class<?> clazz, String fieldName);

    /**
     * 写入静态 Object 类型字段（搜索类层次，包括父类）
     */
    public static native void putObjectStaticField(Class<?> clazz, String fieldName, Object value);

    /**
     * 读取静态 long 类型字段
     */
    public static native long getLongStaticField(Class<?> clazz, String fieldName);

    /**
     * 写入静态 long 类型字段
     */
    public static native void putLongStaticField(Class<?> clazz, String fieldName, long value);

    /**
     * 读取静态 int 类型字段
     */
    public static native int getIntStaticField(Class<?> clazz, String fieldName);

    /**
     * 写入静态 int 类型字段
     */
    public static native void putIntStaticField(Class<?> clazz, String fieldName, int value);

    /**
     * 读取静态 boolean 类型字段
     */
    public static native boolean getBooleanStaticField(Class<?> clazz, String fieldName);

    /**
     * 写入静态 boolean 类型字段
     */
    public static native void putBooleanStaticField(Class<?> clazz, String fieldName, boolean value);

    // ===== 方法调用（通过 JNI 签名）=====

    /**
     * 调用实例方法。
     *
     * @param obj        目标对象
     * @param methodName 方法名
     * @param sig        JNI 签名，如 "(Ljava/lang/String;I)V"，用 {@link #sig} 构造
     * @param args       参数数组（可为 null 表示无参数）
     * @return 方法返回值（void 方法返回 null）
     */
    public static native Object invokeMethod(Object obj, String methodName, String sig, Object[] args);

    /**
     * 调用静态方法。
     *
     * @param clazz      目标类
     * @param methodName 方法名
     * @param sig        JNI 签名
     * @param args       参数数组
     * @return 方法返回值
     */
    public static native Object invokeStatic(Class<?> clazz, String methodName, String sig, Object[] args);

    // ===== 实例分配 =====

    /**
     * 分配实例（不调用构造函数），类似 Unsafe.allocateInstance
     */
    public static native Object allocateInstance(Class<?> clazz);

    // ===== 对象地址 + 裸内存 =====

    /**
     * 获取对象内存地址（oop）
     */
    public static native long objectAddress(Object obj);

    /**
     * 读取指定地址的 long
     */
    public static native long getLongAtAddress(long address);

    /**
     * 写入 long 到指定地址
     */
    public static native void putLongAtAddress(long address, long value);

    /**
     * 读取指定地址的 int
     */
    public static native int getIntAtAddress(long address);

    /**
     * 写入 int 到指定地址
     */
    public static native void putIntAtAddress(long address, int value);

    /**
     * 校验裸地址是否为已提交的可写内存（native 层 VirtualQuery）。
     * 把实体 long 字段值当堆外指针写之前必须先校验——字段值可能只是盐/nonce/MAC，
     * 盲写非规范/未映射地址会 #GP 直接崩 JVM。
     */
    public static native boolean isWritableAddress(long address);

    // ===== 扩展：字段/方法枚举、签名查询、偏移读写、数组、byte 写 =====

    /**
     * 枚举类（含父类链）全部字段名。JVMTI 不可用返回 null（调用方回退 Java 反射）。
     */
    public static native String[] nativeGetDeclaredFieldNames(Class<?> targetClass);

    /**
     * 查询字段签名（JNI 形式）。找不到返回 null。
     */
    public static native String nativeGetFieldSig(Class<?> targetClass, String fieldName);

    /**
     * 枚举类（含父类链）全部方法名（去重）。JVMTI 不可用返回 null。
     */
    public static native String[] nativeGetDeclaredMethodNames(Class<?> targetClass);

    /**
     * 查询字段偏移（native 端缓存）。失败返回 -1。
     */
    public static native long nativeFieldOffset(Class<?> targetClass, String fieldName);

    /**
     * 按偏移读对象字段（引用类型）。
     */
    public static native Object nativeGetObjectAt(Object obj, long offset);

    /**
     * 按偏移写对象字段（引用类型）。
     */
    public static native void nativePutObjectAt(Object obj, long offset, Object value);

    /**
     * 堆外 byte 粒度写。调用方需先 isWritableAddress 校验。
     */
    public static native void nativePutByteAtAddress(long address, byte value);

    /**
     * 数组长度。
     */
    public static native int nativeGetArrayLength(Object array);

    /**
     * 读对象数组元素。
     */
    public static native Object nativeGetObjectArrayElement(Object array, int index);

    /**
     * 写对象数组元素。
     */
    public static native void nativePutObjectArrayElement(Object array, int index, Object value);

    // ===== JNI 签名辅助方法 =====

    /**
     * 构造 JNI 方法签名。
     *
     * @param ret    返回类型
     * @param params 参数类型列表
     * @return JNI 签名，如 "(Ljava/lang/String;I)V"
     */
    public static String sig(Class<?> ret, Class<?>... params) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : params) {
            sb.append(sig(p));
        }
        sb.append(")").append(sig(ret));
        return sb.toString();
    }

    /**
     * 构造单个类型的 JNI 签名
     */
    public static String sig(Class<?> c) {
        if (c == int.class) return "I";
        if (c == long.class) return "J";
        if (c == boolean.class) return "Z";
        if (c == float.class) return "F";
        if (c == double.class) return "D";
        if (c == byte.class) return "B";
        if (c == char.class) return "C";
        if (c == short.class) return "S";
        if (c == void.class) return "V";
        if (c.isArray()) {
            // 数组类名已经是 (Ljava/lang/Object;)[I 格式的内部表示
            String name = c.getName();
            // 转换为 JNI 格式：[I, [Ljava/lang/String;
            return name.replace('.', '/');
        }
        return "L" + c.getName().replace('.', '/') + ";";
    }
}
