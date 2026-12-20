package com.lx.loveofszh.bytecode;

import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.LOSTrace;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;


public final class ClassBytes {

    private ClassBytes() {
    }

    public static byte[] getBytes(Class<?> cls) {
        if (cls == null || cls.isArray() || cls.isPrimitive()
                || cls.getName().contains("..Lambda.")
                || cls.getName().startsWith("java.lang.invoke.LambdaForm")) {
            return null;
        }
        String name = cls.getName();


        if (name.startsWith("java.")
                || name.startsWith("sun.")
                || name.startsWith("jdk.")
                || name.startsWith("com.sun.")
                || name.startsWith("javax.")) {
            return null;
        }


        if (name.startsWith("com.lx.")) {
            try {
                return LOSCore.getClassBytes(LOSCore.getJarPath(), name);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ClassBytes.getBytes", ignored);
                return null;
            }
        }
        LOSCore.CLASS_FILE_CACHE.putIfAbsent(name, null);
        try {
            Object r = JSNI.request("RetransformClass", cls);
            System.out.println("[LOS] getBytes retransform " + name + " -> " + r
                    + " cache=" + (LOSCore.CLASS_FILE_CACHE.get(name) != null ? "yes," + LOSCore.CLASS_FILE_CACHE.get(name).length : "no"));
        } catch (Throwable t) {
            System.out.println("[LOS] getBytes retransform " + name + " threw " + t);
        }
        byte[] cached = LOSCore.CLASS_FILE_CACHE.remove(name);
        return cached;
    }


    private static Class<?>[] getLoadedClassesFallback() {
        Set<Class<?>> result = new HashSet<>();
        Set<ClassLoader> loaders = new HashSet<>();


        ClassLoader[] roots = {
                Thread.currentThread().getContextClassLoader(),
                LOSCore.class.getClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        for (ClassLoader root : roots) {
            for (ClassLoader cl = root; cl != null && !loaders.contains(cl); cl = cl.getParent()) {
                loaders.add(cl);
            }
        }

        for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
            try {
                ClassLoader cl = t.getContextClassLoader();
                while (cl != null && !loaders.contains(cl)) {
                    loaders.add(cl);
                    cl = cl.getParent();
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("ClassBytes.getBytes", ignored);
            }
        }

        System.out.println("[LOS] getLoadedClassesFallback: collectors=" + loaders.size()
                + ", NativeUnsafe=" + NativeUnsafe.isAvailable());


        int successCount = 0;
        for (ClassLoader loader : loaders) {
            boolean found = false;

            for (String fieldName : new String[]{"classes", "classesVector"}) {
                try {
                    Object classesObj;
                    if (NativeUnsafe.isAvailable()) {
                        classesObj = NativeUnsafe.getObjectField(loader, fieldName);
                    } else {
                        Field classesField;
                        try {
                            classesField = loader.getClass().getDeclaredField(fieldName);
                        } catch (NoSuchFieldException nsfe) {
                            classesField = ClassLoader.class.getDeclaredField(fieldName);
                        }
                        classesField.setAccessible(true);
                        classesObj = classesField.get(loader);
                    }
                    if (classesObj instanceof java.util.Vector) {
                        @SuppressWarnings("unchecked")
                        java.util.Vector<Class<?>> classes = (java.util.Vector<Class<?>>) classesObj;
                        synchronized (classes) {
                            result.addAll(classes);
                        }
                        found = true;
                        successCount++;
                    } else if (classesObj instanceof java.util.Collection) {
                        synchronized (classesObj) {
                            result.addAll((java.util.Collection<Class<?>>) classesObj);
                        }
                        found = true;
                        successCount++;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ClassBytes.getBytes", ignored);
                }
                if (found) break;
            }
        }
        System.out.println("[LOS] getLoadedClassesFallback: success=" + successCount
                + "/" + loaders.size() + ", total classes=" + result.size());
        return result.toArray(new Class<?>[0]);
    }


    public static Class<?>[] getAllLoadedClasses() {


        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Class<?>[] classes = (Class<?>[]) JSNI.request("GetClassInstances", Class.class);
                if (classes != null && classes.length > 0) {
                    return classes;
                }

                if (attempt < 2) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ignored) {
                        LOSTrace.swallowed("ClassBytes.getBytes", ignored);
                    }
                }
            } catch (Throwable ignored) {
                if (attempt < 2) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ie) {
                        LOSTrace.swallowed("ClassBytes.getBytes", ie);
                    }
                }
            }
        }
        LOSCore.verbose("GetClassInstances unavailable, using ClassLoader fallback");
        return getLoadedClassesFallback();
    }

    public static List<String> getResNamesFromJar(String jarPath, String suffix, boolean noSuffix) {
        List<String> names = new ArrayList<>();
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath)) {
            java.util.Enumeration<java.util.jar.JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                String entryName = entries.nextElement().getName();
                if (noSuffix && entryName.endsWith(suffix)) {
                    names.add(entryName.substring(0, entryName.length() - suffix.length()));
                }
            }
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        return names;
    }
}
