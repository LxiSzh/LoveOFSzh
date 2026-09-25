package com.lx.obf;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.*;

/**
 * LOS 后置混淆脚本（独立 sourceSet obf 编译，由 Gradle task 通过 JavaExec 调用）。
 *
 * 输入：
 *   args[0] = ProGuard 输出 jar 路径
 *   args[1] = ProGuard mapping.txt 路径（-dontobfuscate 模式下为空，不再使用）
 *   args[2] = 最终输出 jar 路径（_obfuscated.jar）
 *
 * 推倒重来后的职责（仅保留「字节级加密 + 伪目录」，其余 CFF/VM/字符串全量加密/
 * 数字/垃圾类/类头改写/打包器 全部移除）：
 *   1. 分三类处理 com/lx 类：
 *      A. 入口引导类（加载 native 的 TransformService/LOSEarlyWindowProvider，
 *         以及 com.lx.obf 运行时支持）——【不加密、不重命名】，仅做轻量静态混淆
 *         （字符串加密），保证能被 ModLauncher 提前加载以拉起 DLL。
 *      B. 启动必需的服务层类（service 包其余 + @Mod 入口 Loveofszh）——
 *         【字节加密、保留原名】，由 native ClassFileLoadHook 在正常类加载时解密。
 *      C. 游戏逻辑类（item/entity/renderer/client/init/util/ReClasses/network/gui 等）——
 *         【字节加密 + 伪目录条目名重命名】，由 Service 层读取 + native 解密 + Unsafe 定义。
 *   2. 其余（第三方库、资源、META-INF/services、mixins.json）原样拷贝。
 *
 * 加密算法与 native los_klass_guard_x64.dll 内置密钥严格一致：
 *   每个字节： b ^= keyByte(s0,s1,s2,i) ^ ((i*31 + idx*7) & 0xFF)
 *   keyByte(x) = (s0 + s1*i + s2*(i/251)) 经两次位移异或后取低 8 位
 *   idx = (name.hashCode() & 0x7FFFFFFF) % 251 + 5
 */
public class LOSPostObf {

    /** 内置解密密钥（三个 int 种子，硬编码在 DLL 与混淆器两侧，需严格一致） */
    private static final int S0 = 0x4C4F535F; // "LOS_"
    private static final int S1 = 0x4B4C4153; // "KLAS"
    private static final int S2 = 0x535F4745; // "S_GE"

    /** 完整性签名字节类最小长度 */
    static final int MIN_SIG_CLASS_BYTES = 64;

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("Usage: LOSPostObf <inJar> <mapping.txt> <outJar>");
            System.exit(1);
        }
        Path inJar = Paths.get(args[0]);
        Path outJar = Paths.get(args[2]);

        // 分层表必须在 processJar 之前就绪：读不到就直接失败，绝不能按"谁都不豁免"降级跑完
        loadTiers(args.length >= 4 ? args[3] : "src/main/obf/los-tiers.txt");
        processJar(inJar, outJar);
        System.out.println("[LOSPostObf] Output: " + outJar);
    }

    // ============================================================
    // 分类
    // ============================================================
    /** 分层表：{等级, 前缀}，按文件里的出现顺序生效，第一条命中即定级。 */
    private static final List<String[]> TIER_RULES = new ArrayList<>();

    /**
     * 读分层表。等级只有两个真的起作用：
     *   A = 明文（不加密、不重命名，仅静态混淆）
     *   B = 字节加密 + 保留原名
     *   C = 字节加密 + 伪目录改名 —— 目前 processJar 对 B/C 走同一条路径，
     *       等级先按文档语义留着，等真做伪目录时再接上。
     */
    static void loadTiers(String path) throws IOException {
        TIER_RULES.clear();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(path), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                int sp = line.indexOf(' ');
                if (sp < 0) throw new IOException("分层表缺前缀: " + line);
                String tier = line.substring(0, sp).trim();
                String prefix = line.substring(sp + 1).trim();
                if (prefix.endsWith("=")) {
                    // "仅本类及其内部类"，不含同前缀的其它类
                    prefix = prefix.substring(0, prefix.length() - 1);
                    TIER_RULES.add(new String[]{tier, prefix, "$"});
                } else {
                    TIER_RULES.add(new String[]{tier, prefix, ""});
                }
            }
        }
        if (TIER_RULES.isEmpty()) throw new IOException("分层表为空: " + path);
        System.out.println("[LOSPostObf] tiers loaded: " + TIER_RULES.size() + " rule(s) from " + path);
    }

    /** 命中的等级；没有规则命中时返回 0。 */
    static char tierOf(String internalName) {
        for (String[] rule : TIER_RULES) {
            String prefix = rule[1];
            if (rule[2].isEmpty()) {
                if (internalName.startsWith(prefix)) return rule[0].charAt(0);
            } else if (internalName.equals(prefix) || internalName.startsWith(prefix + "$")) {
                return rule[0].charAt(0);
            }
        }
        return 0;
    }

    /** A. 入口引导类（不加密、不重命名，静态混淆）：见 src/main/obf/los-tiers.txt */
    static boolean isBootstrap(String internalName) {
        return tierOf(internalName) == 'A';
    }

    /** B. 启动必需层（字节加密、保留原名，native hook 解密） */
    static boolean isCatB(String internalName) {
        return tierOf(internalName) == 'B';
    }

    /** C. 游戏逻辑类（字节加密 + 伪目录，Service 层定义） */
    static boolean isCatC(String internalName) {
        return tierOf(internalName) == 'C';
    }

    // ============================================================
    // 加密（与 native 严格一致）
    // ============================================================
    /**
     * 密钥种子（16 字节）。
     * 与 native los_klass_guard.cpp 的 DEC_SEED、以及 LOSIntegrity 的 SEED 严格一致。
     * 旧版为线性 XOR 流（类文件头 0xCAFEBABE 是已知明文 → 4 字节即可代数还原整条密钥流），
     * 新版用 SHA-256(SEED || name || be32(blockIdx)) 按 32 字节块派生密钥流：
     * 密钥流不可由已知明文反推（单向），且带块计数器防重放/防拼接。
     */
    private static final byte[] SEED = {
            0x4C, 0x4F, 0x53, 0x5F, 0x4B, 0x4C, 0x41, 0x53,
            0x53, 0x5F, 0x47, 0x45, 0x31, 0x37, 0x2A, 0x7E
    }; // "LOS_KLASS_GE17*~"

    /** 对指定"名字"的数据做 SHA-256 密钥流 XOR（名字参与密钥派生，天然按类/文件隔离）。 */
    static byte[] xorWithKeystream(byte[] data, String name) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[data.length];
            int blocks = (data.length + 31) / 32;
            for (int b = 0; b < blocks; b++) {
                md.reset();
                md.update(SEED);
                md.update(nameBytes);
                md.update((byte) (b >>> 24));
                md.update((byte) (b >>> 16));
                md.update((byte) (b >>> 8));
                md.update((byte) b);
                byte[] ks = md.digest();
                int base = b * 32;
                for (int i = 0; i < 32 && base + i < data.length; i++) {
                    out[base + i] = (byte) (data[base + i] ^ ks[i]);
                }
            }
            return out;
        } catch (Throwable t) {
            throw new IllegalStateException("SHA-256 unavailable", t);
        }
    }

    /** 类级字节加密：整类字节流加密成密文（解密由 native los_decrypt 完成） */
    static byte[] encryptClass(byte[] data, String name) {
        return xorWithKeystream(data, name);
    }

    /** 本构建的伪目录名（随机合法 Java 标识符）。旧版固定 "__losz"，任何拿到过旧包的人
     *  一眼即可定位/还原条目；现每次构建随机化，并同步 patch 进 A/B 类中的 LDC 字符串，
     *  服务层（TransformService 的 "/__losz/" 常量）无需改源码。 */
    private static String PSEUDO_DIR = "__losz";

    /** 固定时间戳 jar 条目（构建可复现，M7） */
    static JarEntry newEntry(String name) {
        JarEntry je = new JarEntry(name);
        je.setTime(315532800000L); // 1980-01-01
        return je;
    }

    /** 把类字节里所有含 "__losz" 的 LDC 字符串替换为本构建随机伪目录名
     * （Cat B 加密前调用；Cat A 由 staticObfuscate 内部处理）。 */
    static byte[] patchPseudoDir(byte[] data) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(data).accept(cn, 0);
            boolean changed = false;
            for (MethodNode mn : cn.methods) {
                for (AbstractInsnNode in = mn.instructions.getFirst(); in != null; in = in.getNext()) {
                    if (in instanceof LdcInsnNode ldc && ldc.cst instanceof String s && s.contains("__losz")) {
                        ldc.cst = s.replace("__losz", PSEUDO_DIR);
                        changed = true;
                    }
                }
            }
            if (!changed) return data;
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
                @Override
                protected String getCommonSuperClass(String t1, String t2) {
                    try {
                        return super.getCommonSuperClass(t1, t2);
                    } catch (Throwable t) {
                        return "java/lang/Object";
                    }
                }
            };
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOSPostObf] patchPseudoDir failed: " + t);
            return data;
        }
    }

    // ============================================================
    // 伪目录条目名
    // ============================================================
    /** 伪目录条目名：给 .class 类名前插一个合法标识符子目录 __losz，伪装包结构，
     *  骗过解压/反编译工具；同时保证每个路径段都是合法 Java 标识符，不破坏 JVM 包扫描。 */
    static String packEntryName(String name, Set<String> usedEntry) {
        String out;
        if (name.endsWith(".class")) {
            int slash = name.lastIndexOf('/');
            String dir = slash < 0 ? "" : name.substring(0, slash);
            String base = slash < 0 ? name : name.substring(slash + 1);
            out = dir.isEmpty() ? (PSEUDO_DIR + "/" + base) : (dir + "/" + PSEUDO_DIR + "/" + base);
        } else {
            out = name;
        }
        String finalOut = out;
        int k = 0;
        while (!usedEntry.add(finalOut)) {
            finalOut = out + "." + (++k);
        }
        return finalOut;
    }

    // ============================================================
    // 处理 jar
    // ============================================================
    private static void processJar(Path inJar, Path outJar) throws IOException {
        Files.createDirectories(outJar.getParent());
        try (JarInputStream jin = new JarInputStream(Files.newInputStream(inJar));
             JarOutputStream jout = new JarOutputStream(Files.newOutputStream(outJar))) {
            Set<String> usedEntry = new HashSet<>();
            TreeMap<String, String> sigMap = new TreeMap<>();
            int catB = 0, catC = 0, plain = 0, staticObf = 0, thirdParty = 0;

            // 每次构建随机伪目录名（合法标识符），防分析者用固定 "__losz" 模式定位/还原条目
            PSEUDO_DIR = "__losz" + Integer.toHexString(
                    (int) ((System.nanoTime() ^ (System.currentTimeMillis() & 0xFFFFFL)) & 0xFFFFFFL));
            System.out.println("[LOSPostObf] pseudo dir: " + PSEUDO_DIR);

            // 复制输入 MANIFEST（JarInputStream 消费 manifest entry 后不再自动写出，M7）
            Manifest inMf = jin.getManifest();
            if (inMf != null) {
                jout.putNextEntry(newEntry(JarFile.MANIFEST_NAME));
                inMf.write(jout);
                jout.closeEntry();
            }

            JarEntry entry;
            while ((entry = jin.getNextJarEntry()) != null) {
                String name = entry.getName();
                byte[] data = readAll(jin);

                if (name.endsWith(".class")) {
                    String internalName = name.substring(0, name.length() - 6);
                    if (isBootstrap(internalName)) {
                        // A. 入口引导类 + mixin 包 + nativebridge：明文 + 静态混淆
                        // （引导类必须先于 native 解密可加载；mixin 类由框架按配置直读；
                        //  nativebridge 由 native DefineClass 定义进引导加载器）
                        byte[] obf = staticObfuscate(name, data);
                        if (obf != data) staticObf++;
                        jout.putNextEntry(newEntry(name));
                        jout.write(obf);
                        jout.closeEntry();
                        plain++;
                        if (obf.length >= MIN_SIG_CLASS_BYTES) {
                            try { sigMap.put(internalName + ".class", sha256Hex(obf)); } catch (Exception ignored) {}
                        }
                    } else if (internalName.startsWith("com/lx/")) {
                        // B. 其余全部 com.lx 类：SHA-256 密钥流字节加密、保留标准路径。
                        // 类加载走 native CFLH 现场解密（自愈式）；
                        // 框架直读（Sponge Mixin 字节码提供器 / MixinNext / LOSIntegrity）
                        // 走重定义后的 ClassLoader.getResourceAsStream 资源解密层。
                        byte[] enc = encryptClass(data, internalName);
                        jout.putNextEntry(newEntry(name));
                        jout.write(enc);
                        jout.closeEntry();
                        catB++;
                        if (enc.length >= MIN_SIG_CLASS_BYTES) {
                            try { sigMap.put(internalName + ".class", sha256Hex(enc)); } catch (Exception ignored) {}
                        }
                    } else {
                        // 第三方库：原样
                        jout.putNextEntry(newEntry(name));
                        jout.write(data);
                        jout.closeEntry();
                        thirdParty++;
                    }
                } else {
                    // 资源 / META-INF/services / mixins.json：原样（-dontobfuscate 无 mapping 需翻译）
                    jout.putNextEntry(newEntry(name));
                    jout.write(data);
                    jout.closeEntry();
                }
            }

            // 完整性签名（LOSIntegrity 读取；密文存储防类名清单泄露，M2）
            if (!sigMap.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> e : sigMap.entrySet()) {
                    sb.append(e.getKey()).append('|').append(e.getValue()).append('\n');
                }
                byte[] sigPlain = sb.toString().getBytes(StandardCharsets.UTF_8);
                byte[] sigEnc = xorWithKeystream(sigPlain, "META-INF/los_obf/signature.sig");
                jout.putNextEntry(newEntry("META-INF/los_obf/signature.sig"));
                jout.write(sigEnc);
                jout.closeEntry();
            }

            System.out.println("[LOSPostObf] bootstrap(static-obf): " + plain + " (obfuscated " + staticObf + ")");
            System.out.println("[LOSPostObf] catB(native-hook encrypt, keep name): " + catB);
            System.out.println("[LOSPostObf] catC(encrypt+pseudo-dir, service define): " + catC);
            System.out.println("[LOSPostObf] third-party copied: " + thirdParty);
            System.out.println("[LOSPostObf] integrity signature: " + sigMap.size() + " classes");
        }
    }

    // ============================================================
    // 入口类静态混淆：字符串加密 + 数字混淆 + 垃圾方法
    //   （不做 CFF/异常/类头改写，保证引导类可稳定加载；业务逻辑另有字节级加密）
    // ============================================================
    private static byte[] staticObfuscate(String entryName, byte[] classBytes) {
        try {
            ClassReader cr = new ClassReader(classBytes);
            // COMPUTE_FRAMES：数字混淆/垃圾指令改变指令长度，旧 COMPUTE_MAXS+EXPAND_FRAMES
            // 按旧偏移保留 StackMapTable → Java17 严格验证 VerifyError 隐患（M1）。
            // 帧整体重算 + getCommonSuperClass 回退 Object，彻底消除偏移错位。
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
                @Override
                protected String getCommonSuperClass(String type1, String type2) {
                    try {
                        return super.getCommonSuperClass(type1, type2);
                    } catch (Throwable t) {
                        return "java/lang/Object";
                    }
                }
            };
            EntryObfVisitor cv = new EntryObfVisitor(cw);
            cr.accept(cv, 0);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOSPostObf] static obf failed " + entryName + ": " + t);
            return classBytes;
        }
    }

    /** 压入 int 常量（按范围选最省字节码的指令） */
    static void emitInt(MethodVisitor mv, int val) {
        if (val >= -1 && val <= 5) {
            mv.visitInsn(Opcodes.ICONST_0 + val);
        } else if (val >= Byte.MIN_VALUE && val <= Byte.MAX_VALUE) {
            mv.visitIntInsn(Opcodes.BIPUSH, val);
        } else if (val >= Short.MIN_VALUE && val <= Short.MAX_VALUE) {
            mv.visitIntInsn(Opcodes.SIPUSH, val);
        } else {
            mv.visitLdcInsn(val);
        }
    }

    /** 入口类混淆访问器：字符串加密 + 数字混淆 + 垃圾方法注入 */
    static final class EntryObfVisitor extends ClassVisitor {
        private String owner;
        private final ClassWriter cw;
        private int counter; // 确定性混淆种子计数器（替代 nanoTime：构建可复现，M7）
        private static final String HELPER = "__los$";
        private static final String JUNK = "__los$junk";

        EntryObfVisitor(ClassWriter cw) {
            super(Opcodes.ASM9, cw);
            this.cw = cw;
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            this.owner = name;
            super.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            if (name.equals(HELPER) || name.equals(JUNK))
                return super.visitMethod(access, name, descriptor, signature, exceptions);
            MethodVisitor target = super.visitMethod(access, name, descriptor, signature, exceptions);
            if (target == null) return null;
            if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) return target;
            if (name.equals("<clinit>")) return target; // 静态块保持简单，避免自举依赖
            return new MethodVisitor(Opcodes.ASM9, target) {
                @Override
                public void visitInsn(int opcode) {
                    // 每 9 条指令插入一组栈中性垃圾指令（ICONST_0+POP），打断线性反编译
                    if (++counter % 9 == 0) {
                        super.visitInsn(Opcodes.ICONST_0);
                        super.visitInsn(Opcodes.POP);
                    }
                    if (opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5) {
                        int v = opcode - Opcodes.ICONST_0;
                        int a = (S1 ^ (counter++ * 0x9E3779B9) ^ (v * 0x85EBCA6B));
                        int b = a ^ v;
                        emitInt(target, a);
                        emitInt(target, b);
                        target.visitInsn(Opcodes.IXOR);
                    } else {
                        super.visitInsn(opcode);
                    }
                }

                @Override
                public void visitIntInsn(int opcode, int operand) {
                    if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) {
                        int a = (S1 ^ (counter++ * 0x9E3779B9) ^ (operand * 0x85EBCA6B));
                        int b = a ^ operand;
                        emitInt(target, a);
                        emitInt(target, b);
                        target.visitInsn(Opcodes.IXOR);
                    } else {
                        super.visitIntInsn(opcode, operand);
                    }
                }

                @Override
                public void visitLdcInsn(Object value) {
                    if (value instanceof String) {
                        // 伪目录名随构建随机化：同步替换源串中的固定占位（__losz）
                        String src = ((String) value).replace("__losz", PSEUDO_DIR);
                        String enc = strEnc(src);
                        super.visitLdcInsn(enc);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, owner, HELPER,
                                "(Ljava/lang/String;)Ljava/lang/String;", false);
                    } else if (value instanceof Integer) {
                        int v = (Integer) value;
                        int a = (S1 ^ (counter++ * 0x9E3779B9) ^ (v * 0x85EBCA6B));
                        int b = a ^ v;
                        emitInt(target, a);
                        emitInt(target, b);
                        target.visitInsn(Opcodes.IXOR);
                    } else {
                        super.visitLdcInsn(value);
                    }
                }
            };
        }

        @Override
        public void visitEnd() {
            // 注入 __los$(String)String 解密方法
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                    HELPER, "(Ljava/lang/String;)Ljava/lang/String;", null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "toCharArray", "()[C", false);
            mv.visitVarInsn(Opcodes.ASTORE, 1);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitInsn(Opcodes.ARRAYLENGTH);
            mv.visitVarInsn(Opcodes.ISTORE, 2);
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitVarInsn(Opcodes.ISTORE, 3);
            Label l1 = new Label(), l2 = new Label();
            mv.visitLabel(l1);
            // 循环头：显式写 stackmap frame（locals: this, char[], len, i；栈空），
            // 否则带回边的循环在 Java 17 严格验证下报 VerifyError
            mv.visitFrame(Opcodes.F_NEW, 4,
                    new Object[]{"java/lang/String", "[C", Opcodes.INTEGER, Opcodes.INTEGER}, 0, null);
            mv.visitVarInsn(Opcodes.ILOAD, 3);
            mv.visitVarInsn(Opcodes.ILOAD, 2);
            mv.visitJumpInsn(Opcodes.IF_ICMPGE, l2);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitVarInsn(Opcodes.ILOAD, 3);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitVarInsn(Opcodes.ILOAD, 3);
            mv.visitInsn(Opcodes.CALOAD);
            mv.visitVarInsn(Opcodes.ILOAD, 3);
            mv.visitIntInsn(Opcodes.BIPUSH, 7);
            mv.visitInsn(Opcodes.IMUL);
            mv.visitIntInsn(Opcodes.BIPUSH, S0 & 0xFF);
            mv.visitInsn(Opcodes.IADD);
            mv.visitIntInsn(Opcodes.SIPUSH, 0xFF);
            mv.visitInsn(Opcodes.IAND);
            mv.visitInsn(Opcodes.IXOR);
            mv.visitInsn(Opcodes.I2C);
            mv.visitInsn(Opcodes.CASTORE);
            mv.visitIincInsn(3, 1);
            mv.visitJumpInsn(Opcodes.GOTO, l1);
            mv.visitLabel(l2);
            // 循环出口：同样显式写 stackmap frame
            mv.visitFrame(Opcodes.F_NEW, 4,
                    new Object[]{"java/lang/String", "[C", Opcodes.INTEGER, Opcodes.INTEGER}, 0, null);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "([C)Ljava/lang/String;", false);
            mv.visitInsn(Opcodes.ARETURN);
            mv.visitMaxs(5, 4);
            mv.visitEnd();

            // 注入垃圾方法 __los$junk()V：不可达的合法死代码，增大反编译噪音
            try {
                MethodVisitor j = cw.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                        JUNK, "()V", null, null);
                j.visitCode();
                for (int i = 0; i < 10; i++) {
                    // 垃圾字符串也走加密通道（引用本类 HELPER），不再明文
                    j.visitLdcInsn(strEnc("junk-" + i));
                    j.visitMethodInsn(Opcodes.INVOKESTATIC, owner, HELPER,
                            "(Ljava/lang/String;)Ljava/lang/String;", false);
                    j.visitInsn(Opcodes.POP);
                }
                emitInt(j, 0x7F3A9C21);
                j.visitInsn(Opcodes.POP);
                emitInt(j, 0x5A5A5A5A);
                j.visitInsn(Opcodes.ICONST_0);
                j.visitInsn(Opcodes.IADD);
                j.visitInsn(Opcodes.POP);
                j.visitInsn(Opcodes.RETURN);
                j.visitMaxs(0, 0);
                j.visitEnd();
            } catch (Throwable ignored) {
            }
            super.visitEnd();
        }
    }

    /** 字符串加密：每字符 ^= (i*7 + (S0&0xFF)) */
    static String strEnc(String s) {
        char[] c = s.toCharArray();
        for (int i = 0; i < c.length; i++) {
            c[i] = (char) (c[i] ^ ((i * 7 + (S0 & 0xFF)) & 0xFF));
        }
        return new String(c);
    }

    // ============================================================
    // 工具
    // ============================================================
    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        return sb.toString();
    }
}
