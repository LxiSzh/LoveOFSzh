package com.lx.loveofszh.bytecode;

import com.lx.loveofszh.service.LOSTrace;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.InputStream;
import java.util.*;

/**
 * ClassStruct —— 类结构最小视图 + 继承链解析器。
 * MixinNext 的配套类，只依赖 ASM + JDK，可独立搬运。
 *
 * 提供两类能力：
 * 1. 单类快照：从 ClassNode 或字节数组取出类名/父类/接口/方法表（name+desc -> MethodNode）；
 * 2. 继承链：{@link #down()} 逐级上溯父类，{@link #extendsTo(String)} 判断
 *    "本类自身或某一祖先是否为 other"——MixinNext 用它实现 extra()=true 的子类匹配。
 *
 * 父类字节按 System CL -> 本类 CL -> 上下文 CL -> Class.forName 反查的 Loader 顺序
 * 经 getResourceAsStream 读取；读不到的类按 java/lang/Object 收敛，
 * 解析结果缓存在静态表（DIRECT_SUPER / SUPER_CLOSURE）中，跨实例复用。
 *
 * 注：字段名 zhis 是"这类"的拼音，为作者书写风格，不是拼写错误。
 */
public final class ClassStruct {

    // 进程级缓存：类名 -> 直接父类 / 全祖先闭包。取不到字节的类记为 null/截断链，不再重试。
    private static final Map<String, String> DIRECT_SUPER = new HashMap<>();
    private static final Map<String, Set<String>> SUPER_CLOSURE = new HashMap<>();

    private final Map<String, MethodNode> methods = new HashMap<>();
    private final String zhis;
    private final String supr;
    private final List<String> impls;

    public ClassStruct(ClassNode cn) {
        this.zhis = cn.name;
        this.supr = cn.superName;
        this.impls = cn.interfaces;
        for (MethodNode mn : cn.methods) {
            methods.put(mn.name + mn.desc, mn);
        }
    }

    public ClassStruct(byte[] buf) {
        ClassNode cn = new ClassNode();
        new ClassReader(buf).accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        this.zhis = cn.name;
        this.supr = cn.superName;
        this.impls = cn.interfaces;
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

    // -- accessors --

    public String name() {
        return zhis;
    }

    public String superName() {
        return supr;
    }

    public List<String> impls() {
        return impls;
    }

    /** 上溯一级父类；无父类（java/lang/Object 或字节缺失）时返回 null。 */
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

    // -- super-closure helpers --

    /**
     * 本类自身或任一祖先是否为 other。other 接受点号全限定名或内部名（自动转换）。
     * 祖先闭包含自己，所以 other 等于本类时同样为 true。
     */
    public boolean extendsTo(String other) {
        return getSuperClosure(zhis).contains(other.replace(".", "/"));
    }

    private static synchronized String getDirectSuper(String name) {
        if (DIRECT_SUPER.containsKey(name)) return DIRECT_SUPER.get(name);
        try {
            byte[] buf = getClassBytes(name,
                    ClassLoader.getSystemClassLoader(),
                    ClassStruct.class.getClassLoader());
            if (buf == null) {
                DIRECT_SUPER.put(name, null);
                return null;
            }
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
        SUPER_CLOSURE.put(name, supers);
        return supers;
    }

    // -- utility --

    /**
     * 多路取类字节：指定 Loader 列表 -> 上下文 Loader -> Class.forName 反查其 Loader。
     * 全部失败返回 null（调用方按链到顶处理）。
     */
    private static byte[] getClassBytes(String name, ClassLoader... loaders) {
        for (ClassLoader cl : loaders) {
            if (cl == null) continue;
            try (InputStream is = cl.getResourceAsStream(name + ".class")) {
                if (is != null) return is.readAllBytes();
            } catch (Exception ignored) {
                LOSTrace.swallowed("ClassStruct.getClassBytes", ignored);
            }
        }
        ClassLoader ctxCl = Thread.currentThread().getContextClassLoader();
        if (ctxCl != null) {
            try (InputStream is = ctxCl.getResourceAsStream(name + ".class")) {
                if (is != null) return is.readAllBytes();
            } catch (Exception ignored) {
                LOSTrace.swallowed("ClassStruct.getClassBytes", ignored);
            }
        }
        try {
            Class<?> cls = Class.forName(name.replace("/", "."), false,
                    ctxCl != null ? ctxCl : ClassStruct.class.getClassLoader());
            ClassLoader cl2 = cls.getClassLoader();
            if (cl2 != null) {
                try (InputStream is = cl2.getResourceAsStream(name + ".class")) {
                    if (is != null) return is.readAllBytes();
                } catch (Exception ignored) {
                    LOSTrace.swallowed("ClassStruct.getClassBytes", ignored);
                }
            }
        } catch (ClassNotFoundException ignored) {
            LOSTrace.swallowed("ClassStruct.getClassBytes", ignored);
        } catch (Exception ignored) {
            LOSTrace.swallowed("ClassStruct.getClassBytes", ignored);
        }
        return null;
    }
}
