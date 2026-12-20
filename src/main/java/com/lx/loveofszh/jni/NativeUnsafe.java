package com.lx.loveofszh.jni;


public class NativeUnsafe {

    private static volatile boolean initialized = false;
    private static volatile boolean available = false;


    public static synchronized boolean init() {
        if (initialized) return available;
        initialized = true;
        try {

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


    public static native Object getObjectField(Object obj, String fieldName);


    public static native void putObjectField(Object obj, String fieldName, Object value);


    public static native long getLongField(Object obj, String fieldName);


    public static native void putLongField(Object obj, String fieldName, long value);


    public static native int getIntField(Object obj, String fieldName);


    public static native void putIntField(Object obj, String fieldName, int value);


    public static native boolean getBooleanField(Object obj, String fieldName);


    public static native void putBooleanField(Object obj, String fieldName, boolean value);


    public static native float getFloatField(Object obj, String fieldName);


    public static native void putFloatField(Object obj, String fieldName, float value);


    public static native double getDoubleField(Object obj, String fieldName);


    public static native void putDoubleField(Object obj, String fieldName, double value);


    public static native void putShortField(Object obj, String fieldName, short value);


    public static native void putByteField(Object obj, String fieldName, byte value);


    public static native Object getObjectStaticField(Class<?> clazz, String fieldName);


    public static native void putObjectStaticField(Class<?> clazz, String fieldName, Object value);


    public static native long getLongStaticField(Class<?> clazz, String fieldName);


    public static native void putLongStaticField(Class<?> clazz, String fieldName, long value);


    public static native int getIntStaticField(Class<?> clazz, String fieldName);


    public static native void putIntStaticField(Class<?> clazz, String fieldName, int value);


    public static native boolean getBooleanStaticField(Class<?> clazz, String fieldName);


    public static native void putBooleanStaticField(Class<?> clazz, String fieldName, boolean value);


    public static native Object invokeMethod(Object obj, String methodName, String sig, Object[] args);


    public static native Object invokeStatic(Class<?> clazz, String methodName, String sig, Object[] args);


    public static native Object allocateInstance(Class<?> clazz);


    public static native long objectAddress(Object obj);


    public static native long getLongAtAddress(long address);


    public static native void putLongAtAddress(long address, long value);


    public static native int getIntAtAddress(long address);


    public static native void putIntAtAddress(long address, int value);


    public static native boolean isWritableAddress(long address);


    public static native String[] nativeGetDeclaredFieldNames(Class<?> targetClass);


    public static native String nativeGetFieldSig(Class<?> targetClass, String fieldName);


    public static native String[] nativeGetDeclaredMethodNames(Class<?> targetClass);


    public static native long nativeFieldOffset(Class<?> targetClass, String fieldName);


    public static native Object nativeGetObjectAt(Object obj, long offset);


    public static native void nativePutObjectAt(Object obj, long offset, Object value);


    public static native void nativePutByteAtAddress(long address, byte value);


    public static native int nativeGetArrayLength(Object array);


    public static native Object nativeGetObjectArrayElement(Object array, int index);


    public static native void nativePutObjectArrayElement(Object array, int index, Object value);


    public static String sig(Class<?> ret, Class<?>... params) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : params) {
            sb.append(sig(p));
        }
        sb.append(")").append(sig(ret));
        return sb.toString();
    }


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

            String name = c.getName();

            return name.replace('.', '/');
        }
        return "L" + c.getName().replace('.', '/') + ";";
    }
}
