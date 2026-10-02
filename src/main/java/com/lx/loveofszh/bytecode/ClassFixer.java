package com.lx.loveofszh.bytecode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.EnemyPurge;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.LosBlacklist;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.NamedPath;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.ServiceLoader;
import java.util.Set;

/**
 * 字节码反篡改修复器。
 * <p>
 * 防护策略：
 * 1. 备份 JAR 内原始字节码（标准 API，不受 native agent 阻断）
 * 2. 尝试通过 MethodHandles 调用 jdk.internal.misc.VM.getInstrumentation() 获取 Instrumentation
 * （绕过 native agent 的反射阻断，如果 Instrumentation 可用）
 * 3. ClassFileTransformer —— 在类加载时拦截，若字节码被篡改则返回原始字节码
 * 4. Instrumentation.redefineClasses —— 对已加载的类，用原始字节码覆盖修复
 * <p>
 * 注意：不再使用 Unsafe（被 native agent 阻断）和 self-attach（attachGate=1 阻断）。
 */
public final class ClassFixer {

    private static final ClassFixer INSTANCE = new ClassFixer();

    /**
     * 类名 -> 原始字节码
     */
    private final Map<String, byte[]> originalBytecodes = new ConcurrentHashMap<>();

    /**
     * 类名 -> CRC32
     */
    private final Map<String, Long> originalCRCs = new ConcurrentHashMap<>();

    /**
     * 类名 -> 类加载时实际通过 transformer 的字节码（用于检测内存篡改）
     */
    private final Map<String, byte[]> loadedBytecodes = new ConcurrentHashMap<>();

    /**
     * 是否已初始化
     */
    private volatile boolean initialized;

    /**
     * Instrumentation 实例（通过 MethodHandles 获取，可能为 null）
     */
    private volatile Instrumentation instrumentation;

    /**
     * 是否已尝试获取 Instrumentation（避免重复尝试）
     */
    private volatile boolean instrumentationAttempted;

    private ClassFixer() {
    }

    public static ClassFixer getInstance() {
        return INSTANCE;
    }

    /**
     * 从 JAR 中读取所有 mod 类的原始字节码并存储，同时注册 ClassFileTransformer。
     */
    public void init() {
        if (initialized) {
            return;
        }
        initialized = true;

        try {
            String jarPath = Helper.getJarPath(ClassFixer.class);
            log("Loading original bytecode from: " + jarPath);

            int count;
            try (JarFile jar = new JarFile(jarPath)) {
                Enumeration<JarEntry> entries = jar.entries();
                count = 0;
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.startsWith("com/lx/loveofszh/") && name.endsWith(".class")) {
                        byte[] bytecode = readEntry(jar, entry);
                        if (bytecode != null) {
                            String className = entryToClassName(name);
                            originalBytecodes.put(className, bytecode);
                            originalCRCs.put(className, computeCRC32(bytecode));
                            count++;
                        }
                    }
                }
            }
            log("Stored " + count + " original class bytecodes");

            // 注册 ClassFileTransformer——关键步骤，之前缺失导致 Fixer 完全无效
            registerTransformer();
        } catch (Throwable t) {
            log("Failed to initialize ClassFixer", t);
        }
    }

    /**
     * 通过 MethodHandles 调用 jdk.internal.misc.VM.getInstrumentation() 获取 Instrumentation。
     * 使用 MethodHandles 而非反射，绕过 native agent 的反射阻断。
     */
    public Instrumentation getInstrumentation() {
        Instrumentation inst = instrumentation;
        if (inst != null) {
            return inst;
        }
        if (instrumentationAttempted) {
            return null;
        }
        synchronized (this) {
            if (instrumentation != null) {
                return instrumentation;
            }
            if (instrumentationAttempted) {
                return null;
            }
            instrumentationAttempted = true;

            inst = getInstrumentationViaMethodHandles();
            if (inst != null) {
                instrumentation = inst;
                log("Instrumentation obtained via MethodHandles (API calls may still be blocked by native agent)");
                return inst;
            }

            log("Instrumentation unavailable (native agent blocked)");
            return null;
        }
    }

    /**
     * 创建 ClassFileTransformer，在类加载时拦截并修复被篡改的字节码。
     * 同时缓存经过的字节码供 tamper detection 使用。
     */
    public java.lang.instrument.ClassFileTransformer createTransformer() {
        return new java.lang.instrument.ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                    java.security.ProtectionDomain protectionDomain, byte[] classfileBuffer) {

                // 缓存实际加载/重定义的字节码（用于内存篡改检测）
                if (className != null && className.startsWith("com/lx/loveofszh/")) {
                    String javaName = className.replace('/', '.');
                    loadedBytecodes.put(javaName, classfileBuffer.clone());
                }

                if (!className.startsWith("com/lx/loveofszh/")) {
                    return null;
                }

                String javaName = className.replace('/', '.');
                byte[] original = originalBytecodes.get(javaName);
                if (original == null) {
                    return null;
                }

                // 快速比较：先比长度，再按字节比对
                if (classfileBuffer.length == original.length) {
                    boolean same = true;
                    for (int i = 0; i < original.length; i++) {
                        if (classfileBuffer[i] != original[i]) {
                            same = false;
                            break;
                        }
                    }
                    if (same) {
                        return null; // 未被篡改，不干预
                    }
                }

                log("Transformer blocked tampered class: " + javaName);
                return original;
            }
        };
    }

    /**
     * 检查指定类是否被篡改（通过比较 transformer 缓存的内存字节码与原始 CRC32）。
     * 比 JAR 文件比对更准确：因为篡改发生在类加载时的内存中，JAR 文件并未被修改。
     */
    public boolean isTampered(String className) {
        Long originalCRC = originalCRCs.get(className);
        if (originalCRC == null) {
            return false;
        }

        // 优先使用 transformer 缓存的内存字节码（能检测类加载时的篡改）
        byte[] loadedBytes = loadedBytecodes.get(className);
        if (loadedBytes != null) {
            return computeCRC32(loadedBytes) != originalCRC;
        }

        // Fallback: 从已加载类获取字节码（对未经过 transformer 的类）
        try {
            Class<?> clazz = Class.forName(className);
            String resourcePath = "/" + className.replace('.', '/') + ".class";
            try (InputStream is = clazz.getResourceAsStream(resourcePath)) {
                if (is != null) {
                    byte[] jarBytes = readAllBytes(is);
                    return computeCRC32(jarBytes) != originalCRC;
                }
            }
        } catch (ClassNotFoundException | IOException e) {
            // ignore
        }
        return false;
    }

    /**
     * 扫描所有已追踪的类，返回被篡改的类名列表。
     */
    public Map<String, Boolean> scanAll() {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (String className : originalBytecodes.keySet()) {
            result.put(className, isTampered(className));
        }
        return result;
    }

    /**
     * 修复指定类 —— 使用 Instrumentation.redefineClasses 将原始字节码写回。
     */
    public boolean restore(String className) {
        byte[] original = originalBytecodes.get(className);
        if (original != null) {
            Instrumentation inst = this.instrumentation;
            if (inst != null) {
                try {
                    Class<?> clazz = Class.forName(className);
                    if (inst.isModifiableClass(clazz)) {
                        inst.redefineClasses(new ClassDefinition(clazz, original));
                        return true;
                    }
                } catch (Throwable t) {
                    log("Failed to redefine class: " + className, t);
                }
            }
        }
        return false;
    }

    /**
     * 扫描并修复所有被篡改的类（通过 JAR CRC 比对检测）。
     */
    public int restoreAll() {
        Instrumentation inst = this.instrumentation;
        if (inst == null) {
            log("No Instrumentation available, cannot restore");
            return 0;
        }
        int fixed = 0;
        for (String className : originalBytecodes.keySet()) {
            if (restoreIfJarTampered(inst, className)) {
                fixed++;
            }
        }
        log("Restore all complete. Fixed: " + fixed);
        return fixed;
    }

    /**
     * 无条件还原所有已加载的类到原始字节码（不检查是否篡改，强制覆盖）。
     */
    public int forceRestoreAll() {
        Instrumentation inst = this.instrumentation;
        if (inst == null) {
            log("No Instrumentation available, force restore skipped");
            return 0;
        }
        int fixed = 0;
        for (String className : originalBytecodes.keySet()) {
            if (forceRestoreOne(inst, className)) {
                fixed++;
            }
        }
        log("Force restore complete. Fixed: " + fixed);
        return fixed;
    }

    public byte[] getOriginalBytecode(String className) {
        byte[] data = originalBytecodes.get(className);
        return data != null ? data.clone() : null;
    }

    public Long getOriginalCRC(String className) {
        return originalCRCs.get(className);
    }

    public int getTrackedClassCount() {
        return originalBytecodes.size();
    }

    public boolean isInitialized() {
        return initialized;
    }

    // ==================== 私有 / 辅助方法 ====================

    static void log(String msg) {
        LOSTrace.log(msg);
    }

    static void log(String msg, Throwable t) {
        LOSTrace.log(msg, t);
    }

    /**
     * 将 ClassFileTransformer 注册到 Instrumentation，并尝试对已加载的类触发 retransform。
     */
    private synchronized void registerTransformer() {
        Instrumentation inst = getInstrumentation();
        if (inst == null) {
            log("Cannot register transformer: Instrumentation unavailable");
            return;
        }

        try {
            java.lang.instrument.ClassFileTransformer transformer = createTransformer();
            inst.addTransformer(transformer, true);
            log("ClassFileTransformer registered (retransform enabled)");

            // 对已加载的类触发 retransform，让 transformer 拦截并修复它们
            int retransformed = 0;
            for (Class<?> clazz : inst.getAllLoadedClasses()) {
                try {
                    String name = clazz.getName();
                    if (name != null && name.startsWith("com.lx.loveofszh.")
                            && originalBytecodes.containsKey(name)
                            && inst.isModifiableClass(clazz)) {
                        inst.retransformClasses(clazz);
                        retransformed++;
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("ClassFixer.registerTransformer", ignored);
                }
            }
            if (retransformed > 0) {
                log("Retransformed " + retransformed + " already-loaded classes through transformer");
            }
        } catch (Throwable t) {
            log("Failed to register ClassFileTransformer", t);
        }
    }

    /**
     * 通过 MethodHandles 调用 VM.getInstrumentation()。
     * 不使用反射，绕过 native agent 的 reflect 阻断。
     */
    private static Instrumentation getInstrumentationViaMethodHandles() {
        try {
            Class<?> vmClass = Class.forName("jdk.internal.misc.VM");
            MethodHandle getInstMH = Helper.getStaticMethodHandle(
                    vmClass, "getInstrumentation",
                    MethodType.methodType(Instrumentation.class));
            if (getInstMH != null) {
                Instrumentation inst = (Instrumentation) getInstMH.invoke();
                if (inst != null) {
                    return inst;
                }
            }
        } catch (Throwable t) {

        }
        return null;
    }

    /**
     * 检查类是否在内存中被篡改（通过 transformer 缓存的已加载字节码），若是则用原始字节码覆盖。
     */
    private boolean restoreIfJarTampered(Instrumentation inst, String className) {
        byte[] original = originalBytecodes.get(className);
        Long originalCRC = originalCRCs.get(className);
        if (original == null || originalCRC == null) {
            return false;
        }

        // 使用 transformer 缓存的内存字节码（能检测类加载时的篡改）
        byte[] loadedBytes = loadedBytecodes.get(className);
        if (loadedBytes == null) {
            // 未经过 transformer 缓存，尝试 JAR fallback
            String resourcePath = "/" + className.replace('.', '/') + ".class";
            loadedBytes = readJarClassBytes(className, resourcePath);
            if (loadedBytes == null) {
                return false;
            }
        }

        if (computeCRC32(loadedBytes) == originalCRC) {
            return false; // 未篡改
        }

        try {
            Class<?> clazz = Class.forName(className);
            if (inst.isModifiableClass(clazz)) {
                inst.redefineClasses(new ClassDefinition(clazz, original));
                log("Restored: " + className);
                return true;
            }
        } catch (Throwable t) {
            // ignore
        }
        return false;
    }

    private byte[] readJarClassBytes(String className, String resourcePath) {
        try {
            Class<?> clazz = Class.forName(className);
            InputStream is = clazz.getResourceAsStream(resourcePath);
            if (is == null) {
                return null;
            }
            try {
                return readAllBytes(is);
            } finally {
                is.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean forceRestoreOne(Instrumentation inst, String className) {
        byte[] original = originalBytecodes.get(className);
        if (original == null) {
            return false;
        }
        try {
            Class<?> clazz = Class.forName(className);
            if (inst.isModifiableClass(clazz)) {
                inst.redefineClasses(new ClassDefinition(clazz, original));
                return true;
            }
        } catch (Throwable t) {

        }
        return false;
    }

    private byte[] readEntry(JarFile jar, JarEntry entry) {
        return EnemyBytecode.readJarEntry(jar, entry);
    }

    private static byte[] readAllBytes(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int len;
        while ((len = is.read(buf)) != -1) {
            baos.write(buf, 0, len);
        }
        return baos.toByteArray();
    }

    private String entryToClassName(String entry) {
        if (entry.endsWith(".class")) {
            entry = entry.substring(0, entry.length() - 6);
        }
        return entry.replace('/', '.');
    }

    private long computeCRC32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    /**
     * 解析 class 文件，按方法顺序提取 Code 属性字节码。
     * 保留用于字节码分析（不依赖 Unsafe）。
     */
    @SuppressWarnings("unused")
    static java.util.List<byte[]> parseClassBytecodeList(byte[] classBytes) {
        java.util.List<byte[]> result = new java.util.ArrayList<>();
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(
                    new java.io.ByteArrayInputStream(classBytes));
            in.readInt();
            in.readShort();
            in.readShort();

            int cpCount = in.readShort();
            String[] cp = new String[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = in.readByte();
                switch (tag) {
                    case 1:
                        cp[i] = in.readUTF();
                        break;
                    case 7:
                        cp[i] = "#" + in.readShort();
                        break;
                    case 8:
                        cp[i] = "#" + in.readShort();
                        break;
                    case 3:
                        in.readInt();
                        break;
                    case 4:
                        in.readInt();
                        break;
                    case 5:
                        in.readLong();
                        i++;
                        break;
                    case 6:
                        in.readDouble();
                        i++;
                        break;
                    case 9:
                        in.readInt();
                        break;
                    case 10:
                        in.readInt();
                        break;
                    case 11:
                        in.readInt();
                        break;
                    case 12:
                        in.readInt();
                        break;
                    case 15:
                        in.readByte();
                        in.readShort();
                        break;
                    case 16:
                        in.readShort();
                        break;
                    case 17:
                        in.readInt();
                        break;
                    case 18:
                        in.readInt();
                        break;
                    default:
                        break;
                }
            }
            int codeCPIdx = -1;
            for (int i = 1; i < cp.length; i++) {
                if ("Code".equals(cp[i])) {
                    codeCPIdx = i;
                    break;
                }
            }

            in.readShort();
            in.readShort();
            in.readShort();
            int ifaceCount = in.readShort();
            for (int i = 0; i < ifaceCount; i++) in.readShort();
            int fieldCount = in.readShort();
            for (int i = 0; i < fieldCount; i++) {
                in.readShort();
                in.readShort();
                in.readShort();
                int attrCount = in.readShort();
                for (int j = 0; j < attrCount; j++) {
                    in.readShort();
                    int len = in.readInt();
                    in.skipBytes(len);
                }
            }
            int methodCount = in.readShort();
            for (int i = 0; i < methodCount; i++) {
                in.readShort();
                in.readShort();
                in.readShort();
                int attrCount = in.readShort();
                byte[] code = null;
                for (int j = 0; j < attrCount; j++) {
                    int nameIdx = in.readShort();
                    int attrLen = in.readInt();
                    if (nameIdx == codeCPIdx && codeCPIdx > 0) {
                        in.skipBytes(4);
                        int codeLen = in.readInt();
                        code = new byte[codeLen];
                        in.readFully(code);
                        in.skipBytes(attrLen - 8 - codeLen);
                    } else {
                        in.skipBytes(attrLen);
                    }
                }
                result.add(code != null ? code : new byte[0]);
            }
        } catch (Throwable t) {
            log("Failed to parse class bytecode list", t);
        }
        return result;
    }

    // ==== 自 LOSEarlyWindowProvider 搬入（未改逻辑） ====

}
