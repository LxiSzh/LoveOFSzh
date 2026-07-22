package com.lx.loveofszh.service;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import java.io.InputStream;
import java.util.*;
public final class ClassStruct {
    private static final int SUPER_CACHE_MAX = 4096;
    private static final class SuperMap extends java.util.LinkedHashMap<String, String> {
        SuperMap() { super(256, 0.75f, true); }
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > SUPER_CACHE_MAX;
        }
    }
    private static final class ClosureMap extends java.util.LinkedHashMap<String, Set<String>> {
        ClosureMap() { super(256, 0.75f, true); }
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Set<String>> eldest) {
            return size() > SUPER_CACHE_MAX;
        }
    }
    private static final Map<String, String> DIRECT_SUPER = java.util.Collections.synchronizedMap(new SuperMap());
    private static final Map<String, Set<String>> SUPER_CLOSURE = java.util.Collections.synchronizedMap(new ClosureMap());
    private final Map<String, MethodNode> methods = new HashMap<>();
    private final String zhis;
    private final String supr;
    private final List<String> impls;
    public ClassStruct(ClassNode cn) {
        this.zhis = cn.name;
        this.supr = cn.superName;
        this.impls = cn.interfaces != null ? new ArrayList<>(cn.interfaces) : new ArrayList<>();
        for (MethodNode mn : cn.methods) {
            methods.put(mn.name + mn.desc, mn);
        }
    }
    public ClassStruct(byte[] buf) {
        ClassNode cn = new ClassNode();
        new ClassReader(buf).accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        this.zhis = cn.name;
        this.supr = cn.superName;
        this.impls = cn.interfaces != null ? new ArrayList<>(cn.interfaces) : new ArrayList<>();
        for (MethodNode mn : cn.methods) {
            methods.put(mn.name + mn.desc, mn);
        }
    }
    private ClassStruct(ClassStruct father) {
        byte[] buf = getClassBytes(father.supr,
                ClassLoader.getSystemClassLoader(),
                ClassStruct.class.getClassLoader());
        if (buf == null) {
            this.zhis = "java/lang/Object";
            this.supr = null;
            this.impls = List.of();
        } else {
            ClassNode cn = new ClassNode();
            new ClassReader(buf).accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            this.zhis = cn.name;
            this.supr = cn.superName;
            this.impls = cn.interfaces;
            for (MethodNode mn : cn.methods) {
                methods.put(mn.name + mn.desc, mn);
            }
        }
    }
    public String name() { return zhis; }
    public String superName() { return supr; }
    public List<String> impls() { return impls; }
    public ClassStruct down() {
        return supr == null ? null : new ClassStruct(this);
    }
    public MethodNode getMethod(String name, String desc) {
        return methods.get(name + desc);
    }
    public MethodNode getMethod(String sign) {
        return methods.get(sign);
    }
    public java.util.Collection<MethodNode> getMethods() {
        return methods.values();
    }
    private static synchronized String getDirectSuper(String name) {
        if (DIRECT_SUPER.containsKey(name)) return DIRECT_SUPER.get(name);
        try {
            byte[] buf = getClassBytes(name,
                    ClassLoader.getSystemClassLoader(),
                    ClassStruct.class.getClassLoader());
            if (buf == null) { DIRECT_SUPER.put(name, null); return null; }
            ClassNode cn = new ClassNode();
            new ClassReader(buf).accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            DIRECT_SUPER.put(name, cn.superName);
            return cn.superName;
        } catch (Throwable t) {
            DIRECT_SUPER.put(name, null);
            return null;
        }
    }
    private static synchronized Set<String> getSuperClosure(String name) {
        if (SUPER_CLOSURE.containsKey(name)) return SUPER_CLOSURE.get(name);
        Set<String> supers = new HashSet<>();
        for (String cur = name; cur != null; cur = getDirectSuper(cur)) {
            supers.add(cur);
            if ("java/lang/Object".equals(cur)) break;
        }
        Set<String> unmodifiable = Collections.unmodifiableSet(supers);
        SUPER_CLOSURE.put(name, unmodifiable);
        return unmodifiable;
    }
    public boolean extendsTo(String other) {
        return getSuperClosure(zhis).contains(other.replace(".", "/"));
    }
    private static byte[] getClassBytes(String name, ClassLoader... loaders) {
        if (name == null) return null;
        for (ClassLoader cl : loaders) {
            if (cl == null) continue;
            try (InputStream is = cl.getResourceAsStream(name + ".class")) {
                if (is != null) return is.readAllBytes();
            } catch (Exception ignored) { }
        }
        ClassLoader ctxCl = Thread.currentThread().getContextClassLoader();
        if (ctxCl != null) {
            try (InputStream is = ctxCl.getResourceAsStream(name + ".class")) {
                if (is != null) return is.readAllBytes();
            } catch (Exception ignored) { }
        }
        try {
            Class<?> cls = Class.forName(name.replace("/", "."), false,
                ctxCl != null ? ctxCl : ClassStruct.class.getClassLoader());
            ClassLoader cl2 = cls.getClassLoader();
            if (cl2 != null) {
                try (InputStream is = cl2.getResourceAsStream(name + ".class")) {
                    if (is != null) return is.readAllBytes();
                } catch (Exception ignored) { }
            }
        } catch (ClassNotFoundException ignored) {
        } catch (Exception ignored) {}
        return null;
    }
}