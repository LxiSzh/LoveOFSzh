import org.objectweb.asm.*;
public class GenPatchedUnsafe {
    private static final String TL_OWNER = "com/lx/loveofszh/item/LoveOFSzhSword";
    private static final String TL_NAME  = "KLASS_WRITE_ALLOWED";
    private static final String TL_DESC  = "Ljava/lang/ThreadLocal;";
    private static final String[][] METHODS = {
        {"putInt",            "(Ljava/lang/Object;JI)V",   null},
        {"putIntVolatile",    "(Ljava/lang/Object;JI)V",   null},
        {"putLong",           "(Ljava/lang/Object;JJ)V",   null},
        {"putLongVolatile",   "(Ljava/lang/Object;JJ)V",   null},
        {"compareAndSwapInt",  "(Ljava/lang/Object;JII)Z",  "ICONST_0_IRETURN"},
        {"compareAndSwapLong", "(Ljava/lang/Object;JJJ)Z",  "ICONST_0_IRETURN"},
        {"getAndSetInt",       "(Ljava/lang/Object;JI)I",   "ICONST_0_IRETURN"},
        {"getAndAddInt",       "(Ljava/lang/Object;JI)I",   "ICONST_0_IRETURN"},
    };
    public static void main(String[] args) throws Exception {
        Class<?> unsafeClass;
        String nameInternal;
        try {
            unsafeClass = Class.forName("jdk.internal.misc.Unsafe");
            nameInternal = "jdk/internal/misc/Unsafe";
        } catch (ClassNotFoundException e) {
            unsafeClass = sun.misc.Unsafe.class;
            nameInternal = "sun/misc/Unsafe";
        }
        final String internalName = nameInternal;
        ClassReader cr = new ClassReader(unsafeClass.getResourceAsStream("Unsafe.class"));
        ClassWriter cw = new ClassWriter(cr, ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        java.util.Set<String> renamed = new java.util.HashSet<>();
        final String INTRINSIC_CANDIDATE_DESC = "Ljdk/internal/vm/annotation/IntrinsicCandidate;";
        cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc,
                                              String sig, String[] ex) {
                for (String[] m : METHODS) {
                    if (m[0].equals(name) && m[1].equals(desc) && !renamed.contains(name)) {
                        renamed.add(name);
                        final MethodVisitor inner = super.visitMethod(access, "$$lo_" + name, desc, sig, ex);
                        return new MethodVisitor(Opcodes.ASM9, inner) {
                            @Override
                            public org.objectweb.asm.AnnotationVisitor visitAnnotation(String annoDesc, boolean visible) {
                                if (INTRINSIC_CANDIDATE_DESC.equals(annoDesc)) return null;
                                return super.visitAnnotation(annoDesc, visible);
                            }
                        };
                    }
                }
                return super.visitMethod(access, name, desc, sig, ex);
            }
            @Override
            public void visitEnd() {
                for (String[] m : METHODS) {
                    if (renamed.contains(m[0])) {
                        addWrapper(cw, m[0], "$$lo_" + m[0], m[1], m[2], internalName);
                    }
                }
                super.visitEnd();
            }
        }, 0);
        byte[] bytes = cw.toByteArray();
        System.out.println("// Auto-generated patched " + internalName + " bytecode");
        System.out.println("// Patched class: " + internalName);
        System.out.println("// Methods guarded: putInt, putIntVolatile, putLong, putLongVolatile,");
        System.out.println("//                   compareAndSwapInt, compareAndSwapLong,");
        System.out.println("//                   getAndSetInt, getAndAddInt");
        System.out.println("// Guard: ThreadLocal KLASS_WRITE_ALLOWED.get() == null -> block");
        System.out.println("static const unsigned char PATCHED_UNSAFE_BYTES[] = {");
        for (int i = 0; i < bytes.length; i++) {
            if (i % 16 == 0) System.out.print("    ");
            System.out.printf("0x%02x", bytes[i] & 0xFF);
            if (i < bytes.length - 1) System.out.print(", ");
            if ((i + 1) % 16 == 0) System.out.println();
        }
        System.out.println("\n};");
        System.out.println("static const jint PATCHED_UNSAFE_LEN = " + bytes.length + ";");
    }
    private static void addWrapper(ClassVisitor cv, String name, String target,
                                    String desc, String blockAction, String owner) {
        MethodVisitor mv = cv.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        mv.visitCode();
        Label skipGuard = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitJumpInsn(Opcodes.IFNULL, skipGuard);
        mv.visitVarInsn(Opcodes.LLOAD, 2);
        mv.visitLdcInsn(8L);
        mv.visitInsn(Opcodes.LCMP);
        mv.visitJumpInsn(Opcodes.IFNE, skipGuard);
        mv.visitFieldInsn(Opcodes.GETSTATIC, TL_OWNER, TL_NAME, TL_DESC);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL,
            "java/lang/ThreadLocal", "get",
            "()Ljava/lang/Object;", false);
        mv.visitJumpInsn(Opcodes.IFNONNULL, skipGuard);
        if (blockAction == null) {
            mv.visitInsn(Opcodes.RETURN);
        } else {
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitInsn(Opcodes.IRETURN);
        }
        mv.visitLabel(skipGuard);
        mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        mv.visitVarInsn(Opcodes.ALOAD, 0); 
        loadParams(mv, desc);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, owner, target, desc, false);
        char retType = desc.charAt(desc.indexOf(')') + 1);
        if (retType == 'V') {
            mv.visitInsn(Opcodes.RETURN);
        } else if (retType == 'Z' || retType == 'I') {
            mv.visitInsn(Opcodes.IRETURN);
        } else if (retType == 'J') {
            mv.visitInsn(Opcodes.LRETURN);
        }
        mv.visitMaxs(6, 8); 
        mv.visitEnd();
    }
    private static void loadParams(MethodVisitor mv, String desc) {
        int idx = 1; 
        int paren = desc.indexOf('(') + 1;
        int end   = desc.indexOf(')');
        for (int i = paren; i < end; ) {
            char c = desc.charAt(i);
            if (c == 'L') {
                mv.visitVarInsn(Opcodes.ALOAD, idx);
                idx++;
                while (desc.charAt(i) != ';') i++;
                i++;
            } else if (c == 'J') {
                mv.visitVarInsn(Opcodes.LLOAD, idx);
                idx += 2;
                i++;
            } else if (c == 'I' || c == 'Z' || c == 'S' || c == 'B' || c == 'C') {
                mv.visitVarInsn(Opcodes.ILOAD, idx);
                idx++;
                i++;
            } else if (c == 'F') {
                mv.visitVarInsn(Opcodes.FLOAD, idx);
                idx++;
                i++;
            } else if (c == 'D') {
                mv.visitVarInsn(Opcodes.DLOAD, idx);
                idx += 2;
                i++;
            } else if (c == '[') {
                mv.visitVarInsn(Opcodes.ALOAD, idx);
                idx++;
                while (desc.charAt(i) == '[') i++;
                if (desc.charAt(i) == 'L') { while (desc.charAt(i) != ';') i++; }
                i++;
            }
        }
    }
}
