package com.lx.loveofszh.client.gui;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 基于 srg-mappings.tsrg 的反混淆/混淆工具。
 * <p>
 * tsrg2 left right 格式：左列 = 官方名，右列 = SRG 名。
 * <ul>
 *   <li>反混淆（SRG→官方）：右列 → 左列。SRG 方法/字段名是全局唯一的，可全局替换。</li>
 *   <li>混淆（官方→SRG）：左列 → 右列。官方名不唯一，须按 owner 类 + 方法描述符定位。</li>
 * </ul>
 */
public class TsrgRemapper {

    private static final String TSRG_RESOURCE = "/com/lx/loveofszh/bytecode/srg-mappings.tsrg";

    // SRG 方法名(m_xxx_) → 官方名
    private final Map<String, String> srgMethodToOfficial = new HashMap<>();
    // SRG 字段名(f_xxx_) → 官方名
    private final Map<String, String> srgFieldToOfficial = new HashMap<>();
    // 类(slash) → (官方方法名+" "+描述符 → SRG方法名)
    private final Map<String, Map<String, String>> classMethodOfficialToSrg = new HashMap<>();
    // 类(slash) → (官方字段名 → SRG字段名)
    private final Map<String, Map<String, String>> classFieldOfficialToSrg = new HashMap<>();

    private static volatile TsrgRemapper instance;

    public static TsrgRemapper get() {
        if (instance == null) {
            synchronized (TsrgRemapper.class) {
                if (instance == null) instance = new TsrgRemapper();
            }
        }
        return instance;
    }

    private TsrgRemapper() {
        load();
    }

    private void load() {
        // 开发期（runClient 的工作目录是 run/，构建前 stageSrgForDev 会在那儿放一份全量表）优先读文件，
        // 对任意 MC 类做双向改名都不缺条目；发布环境只带按引用裁剪过的那份，9.1 MB 降到 1.3 MB。
        File full = new File("srg-mappings.tsrg");
        boolean fromDisk = full.isFile();
        try (InputStream is = fromDisk ? new FileInputStream(full)
                : TsrgRemapper.class.getResourceAsStream(TSRG_RESOURCE)) {
            if (is == null) {
                System.out.println("[LOS] TsrgRemapper: mapping not found: "
                        + (fromDisk ? full.getAbsolutePath() : "resource " + TSRG_RESOURCE));
                return;
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            String line;
            String curClass = null;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                int depth = 0;
                while (depth < line.length() && (line.charAt(depth) == '\t' || line.charAt(depth) == ' ')) depth++;
                String content = line.substring(depth).trim();
                if (content.isEmpty()) continue;
                if (depth == 0) {
                    // 类行：leftClass rightClass（可能带 "tsrg2" 头）
                    if (content.startsWith("tsrg2")) continue;
                    String[] parts = content.split("\\s+");
                    if (parts.length >= 1) curClass = parts[0];
                } else if (depth == 1) {
                    // 类成员行（参数映射在 depth>=2，忽略）
                    if (curClass == null) continue;
                    String[] parts = content.split("\\s+");
                    if (parts.length >= 3) {
                        // 方法：leftName leftDesc rightName [rightDesc]
                        String officialName = parts[0];
                        String desc = parts[1];
                        String srgName = parts[2];
                        srgMethodToOfficial.putIfAbsent(srgName, officialName);
                        classMethodOfficialToSrg
                                .computeIfAbsent(curClass, k -> new HashMap<>())
                                .put(officialName + " " + desc, srgName);
                    } else if (parts.length == 2) {
                        // 字段：leftName rightName
                        String officialName = parts[0];
                        String srgName = parts[1];
                        srgFieldToOfficial.putIfAbsent(srgName, officialName);
                        classFieldOfficialToSrg
                                .computeIfAbsent(curClass, k -> new HashMap<>())
                                .put(officialName, srgName);
                    }
                }
            }
            System.out.println("[LOS] TsrgRemapper loaded from "
                    + (fromDisk ? full.getAbsolutePath() : "classpath:" + TSRG_RESOURCE)
                    + ": methods=" + srgMethodToOfficial.size()
                    + " fields=" + srgFieldToOfficial.size()
                    + " classes=" + classMethodOfficialToSrg.size());
        } catch (Throwable t) {
            System.out.println("[LOS] TsrgRemapper load failed: " + t);
        }
    }

    private static boolean isMethodLine(String line) {
        // 方法行有 3+ 个 token（名字 描述符 名字 [描述符]），字段行只有 2 个
        String[] p = line.trim().split("\\s+");
        return p.length >= 3;
    }

    /**
     * 是否有已加载的映射。
     */
    public boolean available() {
        return !srgMethodToOfficial.isEmpty();
    }

    /**
     * 单个方法名 SRG→官方，无映射原样返回。
     */
    public String methodSrgToOfficial(String srgName) {
        String o = srgMethodToOfficial.get(srgName);
        return o != null ? o : srgName;
    }

    /**
     * 单个字段名 SRG→官方，无映射原样返回。
     */
    public String fieldSrgToOfficial(String srgName) {
        String o = srgFieldToOfficial.get(srgName);
        return o != null ? o : srgName;
    }

    /**
     * 反编译出的源码文本：把 SRG 方法/字段标识符替换为官方名。
     */
    public String deobfuscateSource(String source) {
        if (source == null || source.isEmpty()) return source;
        StringBuilder sb = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            // 跳过字符串/字符/注释内的内容，避免误改
            if (c == '"' || c == '\'') {
                char quote = c;
                int start = i;
                i++;
                while (i < n) {
                    if (source.charAt(i) == '\\') {
                        i += 2;
                        continue;
                    }
                    if (source.charAt(i) == quote) {
                        i++;
                        break;
                    }
                    i++;
                }
                sb.append(source, start, Math.min(i, n));
                continue;
            }
            if (c == '/' && i + 1 < n) {
                char c2 = source.charAt(i + 1);
                if (c2 == '/' || c2 == '*') {
                    int start = i;
                    if (c2 == '/') {
                        i += 2;
                        while (i < n && source.charAt(i) != '\n') i++;
                    } else {
                        i += 2;
                        while (i < n && !(source.charAt(i) == '*' && i + 1 < n && source.charAt(i + 1) == '/')) i++;
                        if (i < n) i += 2;
                    }
                    sb.append(source, start, Math.min(i, n));
                    continue;
                }
            }
            // 识别标识符：m_###_ / f_###_
            if (Character.isJavaIdentifierStart(c)) {
                int start = i;
                while (i < n && Character.isJavaIdentifierPart(source.charAt(i))) i++;
                String word = source.substring(start, i);
                String mapped = mapIdentifier(word);
                if (mapped != null) sb.append(mapped);
                else sb.append(word);
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private String mapIdentifier(String word) {
        if (word.length() > 3 && word.charAt(0) == 'm' && word.charAt(1) == '_'
                && word.charAt(word.length() - 1) == '_') {
            String o = srgMethodToOfficial.get(word);
            if (o != null) return o;
        } else if (word.length() > 3 && word.charAt(0) == 'f' && word.charAt(1) == '_'
                && word.charAt(word.length() - 1) == '_') {
            String o = srgFieldToOfficial.get(word);
            if (o != null) return o;
        }
        return null;
    }

    /**
     * 反混淆类字节码（SRG→官方），用于编译时的类型骨架。失败返回原字节。
     */
    public byte[] deobfuscate(byte[] bytes) {
        try {
            ClassReader cr = new ClassReader(bytes);
            ClassWriter cw = new ClassWriter(0);
            ClassVisitor cv = new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    return super.visitMethod(access, methodSrgToOfficial(name), desc, sig, ex);
                }

                @Override
                public FieldVisitor visitField(int access, String name, String desc, String sig, Object val) {
                    return super.visitField(access, fieldSrgToOfficial(name), desc, sig, val);
                }
            };
            cr.accept(cv, 0);
            return cw.toByteArray();
        } catch (Throwable t) {
            return bytes;
        }
    }

    /**
     * 混淆字节码（官方→SRG），用于把编译产物映射回运行时 SRG 名。
     */
    public byte[] reobfuscate(byte[] bytes, ClassLoader loader) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(bytes).accept(cn, 0);
            String owner = cn.name;
            // 1) 本类自身方法：官方名→SRG，沿父类/接口向上查找
            for (MethodNode mn : cn.methods) {
                String srg = walkMethodSrg(owner, mn.name, mn.desc, loader);
                if (srg != null) mn.name = srg;
            }
            // 2) 字段
            for (FieldNode fn : cn.fields) {
                String srg = walkFieldSrg(owner, fn.name, loader);
                if (srg != null) fn.name = srg;
            }
            // 3) 方法体内的调用/字段引用：按 owner 类 + 名字 + desc 定位
            for (MethodNode mn : cn.methods) {
                for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode min = (MethodInsnNode) insn;
                        String srg = walkMethodSrg(min.owner, min.name, min.desc, loader);
                        if (srg != null) min.name = srg;
                    } else if (insn instanceof FieldInsnNode) {
                        FieldInsnNode fin = (FieldInsnNode) insn;
                        String srg = walkFieldSrg(fin.owner, fin.name, loader);
                        if (srg != null) fin.name = srg;
                    }
                }
            }
            ClassWriter cw = new ClassWriter(0);
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            return bytes;
        }
    }

    /**
     * 沿 owner 及其父类/接口向上查找官方方法名对应的 SRG 名。
     */
    private String walkMethodSrg(String owner, String name, String desc, ClassLoader loader) {
        java.util.Set<String> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(owner);
        while (!queue.isEmpty()) {
            String c = queue.poll();
            if (c == null || !visited.add(c)) continue;
            Map<String, String> m = classMethodOfficialToSrg.get(c);
            if (m != null) {
                String srg = m.get(name + " " + desc);
                if (srg != null) return srg;
            }
            try {
                Class<?> cls = Class.forName(c.replace('/', '.'), false, loader);
                Class<?> sup = cls.getSuperclass();
                if (sup != null) queue.add(sup.getName().replace('.', '/'));
                for (Class<?> iface : cls.getInterfaces()) queue.add(iface.getName().replace('.', '/'));
            } catch (Throwable t) { /* 忽略无法加载的类 */ }
        }
        return null;
    }

    /**
     * 沿 owner 及其父类/接口向上查找官方字段名对应的 SRG 名。
     */
    private String walkFieldSrg(String owner, String name, ClassLoader loader) {
        java.util.Set<String> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(owner);
        while (!queue.isEmpty()) {
            String c = queue.poll();
            if (c == null || !visited.add(c)) continue;
            Map<String, String> m = classFieldOfficialToSrg.get(c);
            if (m != null && m.containsKey(name)) return m.get(name);
            try {
                Class<?> cls = Class.forName(c.replace('/', '.'), false, loader);
                Class<?> sup = cls.getSuperclass();
                if (sup != null) queue.add(sup.getName().replace('.', '/'));
                for (Class<?> iface : cls.getInterfaces()) queue.add(iface.getName().replace('.', '/'));
            } catch (Throwable t) { /* 忽略 */ }
        }
        return null;
    }

    /**
     * 判断是否为 SRG 方法名。
     */
    public static boolean isSrgMethodName(String name) {
        return name.length() > 3 && name.startsWith("m_") && name.endsWith("_");
    }
}