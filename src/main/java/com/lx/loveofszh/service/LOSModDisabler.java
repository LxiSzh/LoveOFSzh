package com.lx.loveofszh.service;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

import java.io.File;
import java.lang.instrument.ClassFileTransformer;
import java.net.URL;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 卸载别人 mod 的 ClassFileTransformer：对 mods 目录下、又不是 com/lx/loveofszh 自身的类，
 * 把每个方法体换成"直接 return"，让对面加载到的是一份空壳。
 * 全仓目前没有人 addTransformer 它 —— 留着是当能力，不是当死代码。
 */
public class LOSModDisabler implements ClassFileTransformer {

    public static boolean isModClassURL(URL url) {
        if (url == null) return false;
        String s = url.getFile();
        if (s.contains("file:")) s = s.substring(6);
        if (s.contains("!")) s = s.substring(0, s.lastIndexOf("!"));
        File f = new File(s).getParentFile();
        String s2 = LOSModDisabler.class.getProtectionDomain().getCodeSource().getLocation().getFile();
        if (s2.contains("file:")) s2 = s2.substring(6);
        return !s2.substring(1).equals(s) && f.getName().equals("mods");
    }

    @Override
    public byte[] transform(ClassLoader loader, final String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        String fileName = className.replace('.', '/').concat(".class");
        URL resource = loader.getResource(fileName);
        if (isModClassURL(resource) && !className.startsWith("com/lx/loveofszh")) {
            try {
                ClassReader classReader = new ClassReader(classfileBuffer);
                ClassWriter classWriter = new ClassWriter(3);
                ClassVisitor classVisitor = new ClassVisitor(458752, classWriter) {
                    public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                     String signature, String[] exceptions) {
                        if ((access & 1024) != 0)
                            return super.visitMethod(access, name, descriptor, signature, exceptions);
                        if (name.startsWith("<"))
                            return super.visitMethod(access, name, descriptor, signature, exceptions);
                        int newAccess = access & -4497;
                        MethodVisitor mv = this.cv.visitMethod(newAccess, name, descriptor, signature, exceptions);
                        mv.visitCode();
                        Type returnType = Type.getReturnType(descriptor);
                        visitDefaultReturn(returnType, mv);
                        mv.visitMaxs(1, 1);
                        mv.visitEnd();
                        return null;
                    }
                };
                classReader.accept(classVisitor, 2);
                return classWriter.toByteArray();
            } catch (Throwable t) {
                return classfileBuffer;
            }
        }
        return classfileBuffer;
    }

    public void visitDefaultReturn(Type returnType, MethodVisitor mv) {
        switch (returnType.getSort()) {
            case 0:
                mv.visitInsn(177);
                break;
            case 1:
            case 2:
            case 3:
            case 4:
            case 5:
                mv.visitInsn(3);
                mv.visitInsn(172);
                break;
            case 6:
                mv.visitInsn(11);
                mv.visitInsn(174);
                break;
            case 7:
                mv.visitInsn(9);
                mv.visitInsn(173);
                break;
            case 8:
                mv.visitInsn(14);
                mv.visitInsn(175);
                break;
            case 10:
                String internalName = returnType.getInternalName();
                switch (internalName) {
                    case "java/util/List":
                        mv.visitMethodInsn(184, "java/util/Collections", "emptyList", "()Ljava/util/List;", false);
                        mv.visitInsn(176);
                        break;
                    case "java/util/Map":
                    case "java/util/HashMap":
                        mv.visitMethodInsn(184, "java/util/Collections", "emptyMap", "()Ljava/util/Map;", false);
                        mv.visitInsn(176);
                        break;
                    case "java/util/Set":
                    case "java/util/HashSet":
                        mv.visitMethodInsn(184, "java/util/Collections", "emptySet", "()Ljava/util/Set;", false);
                        mv.visitInsn(176);
                        break;
                    case "java/util/Optional":
                        mv.visitMethodInsn(184, "java/util/Optional", "empty", "()Ljava/util/Optional;", false);
                        mv.visitInsn(176);
                        break;
                    default:
                        mv.visitInsn(1);
                        mv.visitInsn(176);
                        break;
                }
                break;
            default:
                mv.visitInsn(1);
                mv.visitInsn(176);
                break;
        }
    }
}
