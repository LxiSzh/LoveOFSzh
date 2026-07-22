package com.lx.loveofszh.service;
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
public final class ClassFixer {
    private static final ClassFixer INSTANCE = new ClassFixer();
    private static void log(String msg) {
        System.out.println("[LOS] " + msg);
    }
    private static void log(String msg, Throwable t) {
        System.out.println("[LOS] " + msg);
        t.printStackTrace(System.out);
    }
    private final Map<String, byte[]> originalBytecodes = new ConcurrentHashMap<>();
    private final Map<String, Long> originalCRCs = new ConcurrentHashMap<>();
    private final Map<String, byte[]> loadedBytecodes = new ConcurrentHashMap<>();
    private volatile boolean initialized;
    private volatile Instrumentation instrumentation;
    private volatile boolean instrumentationAttempted;
    private ClassFixer() {
    }
    public static ClassFixer getInstance() {
        return INSTANCE;
    }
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
            registerTransformer();
        } catch (Throwable t) {
            log("Failed to initialize ClassFixer", t);
        }
    }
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
                }
            }
            if (retransformed > 0) {
                log("Retransformed " + retransformed + " already-loaded classes through transformer");
            }
        } catch (Throwable t) {
            log("Failed to register ClassFileTransformer", t);
        }
    }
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
    public java.lang.instrument.ClassFileTransformer createTransformer() {
        return new java.lang.instrument.ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                    java.security.ProtectionDomain protectionDomain, byte[] classfileBuffer) {
                if (className != null && className.startsWith("com/lx/loveofszh/")) {
                    String javaName = className.replace('/', '.');
                    loadedBytecodes.put(javaName, classfileBuffer.clone());
                }
                if (className == null || !className.startsWith("com/lx/loveofszh/")) {
                    return null;
                }
                String javaName = className.replace('/', '.');
                byte[] original = originalBytecodes.get(javaName);
                if (original == null) {
                    return null;
                }
                if (classfileBuffer.length == original.length) {
                    boolean same = true;
                    for (int i = 0; i < original.length; i++) {
                        if (classfileBuffer[i] != original[i]) {
                            same = false;
                            break;
                        }
                    }
                    if (same) {
                        return null; 
                    }
                }
                log("Transformer blocked tampered class: " + javaName);
                return original;
            }
        };
    }
    public boolean isTampered(String className) {
        Long originalCRC = originalCRCs.get(className);
        if (originalCRC == null) {
            return false;
        }
        byte[] loadedBytes = loadedBytecodes.get(className);
        if (loadedBytes != null) {
            return computeCRC32(loadedBytes) != originalCRC;
        }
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
        }
        return false;
    }
    public Map<String, Boolean> scanAll() {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (String className : originalBytecodes.keySet()) {
            result.put(className, isTampered(className));
        }
        return result;
    }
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
        } else if (!initialized) {
            log("Warning: restore called before init, no original bytecodes available for " + className);
        }
        return false;
    }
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
    private boolean restoreIfJarTampered(Instrumentation inst, String className) {
        byte[] original = originalBytecodes.get(className);
        Long originalCRC = originalCRCs.get(className);
        if (original == null || originalCRC == null) {
            return false;
        }
        byte[] loadedBytes = loadedBytecodes.get(className);
        if (loadedBytes == null) {
            String resourcePath = "/" + className.replace('.', '/') + ".class";
            loadedBytes = readJarClassBytes(className, resourcePath);
            if (loadedBytes == null) {
                return false;
            }
        }
        if (computeCRC32(loadedBytes) == originalCRC) {
            return false; 
        }
        try {
            Class<?> clazz = Class.forName(className);
            if (inst.isModifiableClass(clazz)) {
                inst.redefineClasses(new ClassDefinition(clazz, original));
                log("Restored: " + className);
                return true;
            }
        } catch (Throwable t) {
            log("restore failed: " + className, t);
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
            log("forceRestore failed: " + className, t);
        }
        return false;
    }
    private byte[] readEntry(JarFile jar, JarEntry entry) {
        try (InputStream is = jar.getInputStream(entry);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int len;
            while ((len = is.read(buf)) != -1) {
                baos.write(buf, 0, len);
            }
            return baos.toByteArray();
        } catch (IOException e) {
            log("Failed to read entry: " + entry.getName(), e);
            return null;
        }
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
                    case 1:  cp[i] = in.readUTF(); break;
                    case 7:  cp[i] = "#" + in.readShort(); break;
                    case 8:  cp[i] = "#" + in.readShort(); break;
                    case 3:  in.readInt(); break;
                    case 4:  in.readInt(); break;
                    case 5:  in.readLong(); i++; break;
                    case 6:  in.readDouble(); i++; break;
                    case 9:  in.readInt(); break;
                    case 10: in.readInt(); break;
                    case 11: in.readInt(); break;
                    case 12: in.readInt(); break;
                    case 15: in.readByte(); in.readShort(); break;
                    case 16: in.readShort(); break;
                    case 17: in.readInt(); break;
                    case 18: in.readInt(); break;
                    default: break;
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
                in.readShort(); in.readShort(); in.readShort();
                int attrCount = in.readShort();
                for (int j = 0; j < attrCount; j++) {
                    in.readShort();
                    int len = in.readInt();
                    in.skipBytes(len);
                }
            }
            int methodCount = in.readShort();
            for (int i = 0; i < methodCount; i++) {
                in.readShort(); in.readShort(); in.readShort();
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
                        int toSkip = attrLen - 8 - codeLen;
                        if (toSkip > 0) {
                            in.skipBytes(toSkip);
                        }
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
}