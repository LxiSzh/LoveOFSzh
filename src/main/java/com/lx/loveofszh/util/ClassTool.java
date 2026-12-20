package com.lx.loveofszh.util;

import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.TransformService;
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


    private static final long KLASS_OFFSET = 8L;


    private static final boolean USE_COMPRESSED_KLASS;


    public static int replaceMode = 0;


    private static long TYPE_OFFSET = -1L;

    private static volatile VarHandle intBufferVarHandle = null;
    private static volatile boolean varHandleInitialized = false;


    private static volatile Field bufferAddressField = null;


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

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;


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

            replaceClassByUnsafeVolatile(object, targetClass);
        }

        if (!USE_COMPRESSED_KLASS && mode != 3) {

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


            ByteBuffer buf = ByteBuffer.allocateDirect(16);
            buf.order(ByteOrder.nativeOrder());
            intBufferVarHandle.set(buf, 8, klassPtr);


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


            long objAddr = TransformService.nativeGetObjectAddress(object);
            if (objAddr == 0) return;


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
