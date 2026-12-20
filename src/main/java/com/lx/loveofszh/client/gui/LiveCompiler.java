package com.lx.loveofszh.client.gui;

import com.lx.loveofszh.service.EnemyPurge;
import com.lx.loveofszh.service.LOSTrace;
import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.internal.compiler.*;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.ByteArrayInputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;


public class LiveCompiler {


    public static final class CompileResult {
        public final boolean success;
        public final List<String> diagnostics;
        public final Map<String, byte[]> classes;

        CompileResult(boolean success, List<String> diagnostics, Map<String, byte[]> classes) {
            this.success = success;
            this.diagnostics = diagnostics;
            this.classes = classes;
        }
    }

    private LiveCompiler() {
    }


    private static final Map<String, byte[]> LOADED_BYTES_CACHE = new ConcurrentHashMap<>();


    private static final Map<String, byte[]> HOT_RELOADED_BYTES = new ConcurrentHashMap<>();


    public static byte[] getHotReloadedBytes(String className) {
        return HOT_RELOADED_BYTES.get(className);
    }


    private static final Map<String, byte[]> ORIGINAL_BYTES = new ConcurrentHashMap<>();

    public static void cacheOriginalBytes(String className, byte[] bytes) {
        if (bytes != null && bytes.length > 0) ORIGINAL_BYTES.put(className, bytes);
    }

    public static byte[] getOriginalBytes(String className) {
        return ORIGINAL_BYTES.get(className);
    }


    private static ClassLoader findLoader() {

        try {
            Class<?> mc = Class.forName("net.minecraft.client.Minecraft", false,
                    LiveCompiler.class.getClassLoader());
            ClassLoader cl = mc.getClassLoader();
            if (cl != null) return cl;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LiveCompiler.findLoader", ignored);
        }

        ClassLoader ctx = Thread.currentThread().getContextClassLoader();
        if (ctx != null) return ctx;

        return LiveCompiler.class.getClassLoader();
    }


    public static CompileResult compile(String source) {
        List<String> diagnostics = new ArrayList<>();
        try {
            String className = inferClassName(source);
            if (className == null) {
                diagnostics.add("无法从源码推断类名（缺少 public class 声明）");
                return new CompileResult(false, diagnostics, new LinkedHashMap<>());
            }
            int dot = className.lastIndexOf('.');
            String simpleName = dot >= 0 ? className.substring(dot + 1) : className;
            String pkg = dot >= 0 ? className.substring(0, dot) : "";

            ClassLoader loader = findLoader();


            INameEnvironment env = new LoaderNameEnvironment(loader);


            Map<String, String> settings = new HashMap<>();
            settings.put(CompilerOptions.OPTION_Compliance, "17");
            settings.put(CompilerOptions.OPTION_Source, "17");
            settings.put(CompilerOptions.OPTION_TargetPlatform, "17");
            settings.put(CompilerOptions.OPTION_ReportUnusedImport, CompilerOptions.IGNORE);
            settings.put(CompilerOptions.OPTION_ReportDeprecation, CompilerOptions.IGNORE);

            CompileRequestor requestor = new CompileRequestor();
            IProblemFactory pf = new DefaultProblemFactory(Locale.ROOT);
            IErrorHandlingPolicy policy = new IErrorHandlingPolicy() {
                @Override
                public boolean proceedOnErrors() {
                    return true;
                }

                @Override
                public boolean stopOnFirstError() {
                    return false;
                }

                @Override
                public boolean ignoreAllErrors() {
                    return false;
                }
            };

            String fileName = (pkg.isEmpty() ? "" : pkg.replace('.', '/') + "/") + simpleName + ".java";
            ICompilationUnit unit = new org.eclipse.jdt.internal.compiler.batch.CompilationUnit(
                    source.toCharArray(), fileName, "UTF-8");

            Compiler compiler = new Compiler(env, policy, settings, requestor, pf);
            compiler.compile(new ICompilationUnit[]{unit});
            compiler.reset();
            env.cleanup();

            if (!requestor.diagnostics.isEmpty()) {
                diagnostics.addAll(requestor.diagnostics);
            }


            if (!diagnostics.isEmpty()) {
                String[] srcLines = source.split("\n", -1);
                System.out.println("[LOS] ===== 编译失败 " + diagnostics.size() + " 个错误 =====");
                for (String d : diagnostics) {
                    System.out.println("[LOS] " + d);
                    int line = 0;
                    int colon = d.indexOf('行');
                    if (colon > 0) {
                        int start = d.indexOf('第') + 1;
                        if (start > 0) {
                            try {
                                line = Integer.parseInt(d.substring(start, colon).trim());
                            } catch (NumberFormatException ignored) {
                                LOSTrace.swallowed("LiveCompiler.ignoreAllErrors", ignored);
                            }
                        }
                    }
                    if (line > 0 && line <= srcLines.length) {
                        System.out.println("[LOS]   源码第 " + line + " 行: " + srcLines[line - 1].trim());
                    }
                }
                System.out.println("[LOS] ===== 编译失败结束 =====");
                return new CompileResult(false, diagnostics, new LinkedHashMap<>());
            }
            if (!requestor.classes.isEmpty()) {
                return new CompileResult(true, diagnostics, requestor.classes);
            }
            if (diagnostics.isEmpty()) {
                diagnostics.add("编译无输出（可能源码为空或没有可编译内容）");
            }
            return new CompileResult(false, diagnostics, new LinkedHashMap<>());
        } catch (Throwable t) {
            diagnostics.add("编译异常: " + t);
            for (StackTraceElement el : t.getStackTrace()) {
                diagnostics.add("    at " + el);
            }
            return new CompileResult(false, diagnostics, new LinkedHashMap<>());
        }
    }


    private static final class CompileRequestor implements ICompilerRequestor {
        final Map<String, byte[]> classes = new LinkedHashMap<>();
        final List<String> diagnostics = new ArrayList<>();

        @Override
        public void acceptResult(CompilationResult result) {
            if (result.hasErrors()) {
                for (CategorizedProblem p : result.getAllProblems()) {
                    if (p.isError()) {
                        int line = p.getSourceLineNumber();
                        diagnostics.add((line > 0 ? "第" + line + "行: " : "") + p.getMessage());
                    }
                }
            }
            ClassFile[] cfs = result.getClassFiles();
            if (cfs != null) {
                for (ClassFile cf : cfs) {
                    char[][] cn = cf.getCompoundName();
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < cn.length; i++) {
                        if (i > 0) sb.append('.');
                        sb.append(cn[i]);
                    }
                    classes.put(sb.toString(), cf.getBytes());
                }
            }
        }
    }


    private static final class LoaderNameEnvironment implements INameEnvironment {
        private final ClassLoader loader;

        LoaderNameEnvironment(ClassLoader loader) {
            this.loader = loader;
        }

        @Override
        public NameEnvironmentAnswer findType(char[][] compoundTypeName) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < compoundTypeName.length; i++) {
                if (i > 0) sb.append('.');
                sb.append(compoundTypeName[i]);
            }
            return answerFor(sb.toString());
        }

        @Override
        public NameEnvironmentAnswer findType(char[] typeName, char[][] packageName) {
            StringBuilder sb = new StringBuilder();
            if (packageName != null) {
                for (int i = 0; i < packageName.length; i++) {
                    if (i > 0) sb.append('.');
                    sb.append(packageName[i]);
                }
                if (sb.length() > 0) sb.append('.');
            }
            sb.append(typeName);
            return answerFor(sb.toString());
        }

        @Override
        public boolean isPackage(char[][] parentPackageName, char[] packageName) {
            StringBuilder sb = new StringBuilder();
            if (parentPackageName != null) {
                for (int i = 0; i < parentPackageName.length; i++) {
                    if (i > 0) sb.append('.');
                    sb.append(parentPackageName[i]);
                }
                if (sb.length() > 0) sb.append('.');
            }
            sb.append(packageName);
            try {
                Class.forName(sb.toString(), false, loader);
                return false;
            } catch (Throwable t) {
                return true;
            }
        }

        @Override
        public void cleanup() {
        }

        private NameEnvironmentAnswer answerFor(String name) {
            try {
                byte[] bytes = null;
                Class<?> c = null;
                try {
                    c = Class.forName(name, false, loader);
                } catch (Throwable t) {
                    c = null;
                }
                if (c != null) {
                    bytes = getLoadedBytes(c, name);
                }
                if (bytes == null || bytes.length == 0) {

                    try (java.io.InputStream ris = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
                        if (ris != null) bytes = ris.readAllBytes();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LiveCompiler.answerFor", ignored);
                    }
                }
                if (bytes == null || bytes.length == 0) {

                    if (name.startsWith("javax.annotation.")) {
                        bytes = genAnnotationStub(name);
                    }
                }
                if (bytes == null || bytes.length == 0) return null;

                byte[] deobf = TsrgRemapper.get().deobfuscate(bytes);
                ClassFileReader reader = ClassFileReader.read(
                        new ByteArrayInputStream(deobf), name + ".class");
                return new NameEnvironmentAnswer((org.eclipse.jdt.internal.compiler.env.IBinaryType) reader, null);
            } catch (Throwable t) {
                return null;
            }
        }
    }


    private static byte[] getLoadedBytes(Class<?> c, String name) {
        byte[] cached = LOADED_BYTES_CACHE.get(name);
        if (cached != null) return cached;
        byte[] b = null;


        try {
            b = com.lx.loveofszh.bytecode.ClassBytes.getBytes(c);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LiveCompiler.getLoadedBytes", ignored);
        }

        if (b == null || b.length == 0) {
            try {
                java.io.InputStream is = c.getResourceAsStream("/" + name.replace('.', '/') + ".class");
                if (is != null) {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                    b = bos.toByteArray();
                }
            } catch (Throwable t) {

            }
        }
        if (b != null && b.length > 0) LOADED_BYTES_CACHE.put(name, b);
        return b;
    }


    public static String hotReload(Map<String, byte[]> classes) {
        Instrumentation inst = EnemyPurge.cachedInstrumentation;
        boolean useInst = inst != null && inst.isRedefineClassesSupported();

        List<ClassDefinition> defs = new ArrayList<>();
        List<String> skipped = new ArrayList<>();

        List<Map.Entry<String, byte[]>> nativeDefs = new ArrayList<>();

        for (Map.Entry<String, byte[]> e : classes.entrySet()) {
            try {
                Class<?> existing = Class.forName(e.getKey(), false,
                        com.lx.loveofszh.client.gui.LiveCompiler.findLoader());
                if (existing == null) {
                    skipped.add(e.getKey() + "(未加载)");
                    continue;
                }
                if (useInst) defs.add(new ClassDefinition(existing, e.getValue()));
                else nativeDefs.add(e);
            } catch (Throwable t) {
                skipped.add(e.getKey() + "(" + t.getMessage() + ")");
            }
        }

        String prefix;
        if (useInst) {
            if (defs.isEmpty()) {
                return "没有可热替换的已加载类：" + (skipped.isEmpty() ? "空集" : String.join(", ", skipped));
            }
            try {
                inst.redefineClasses(defs.toArray(new ClassDefinition[0]));
                prefix = "热替换成功(Inst)：" + defs.size() + " 个类";
                for (ClassDefinition d : defs) {
                    try {
                        HOT_RELOADED_BYTES.put(d.getDefinitionClass().getName(), d.getDefinitionClassFile());
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LiveCompiler.hotReload", ignored);
                    }
                }
            } catch (Throwable t) {
                prefix = "热替换失败(Inst，可能被 attack-jvmti 拦截)： " + t;
            }
        } else {
            if (nativeDefs.isEmpty()) {
                return "没有可热替换的已加载类：" + (skipped.isEmpty() ? "空集" : String.join(", ", skipped));
            }


            List<Class<?>> batchClasses = new java.util.ArrayList<>();
            List<byte[]> batchBytes = new java.util.ArrayList<>();
            java.util.LinkedHashMap<String, byte[]> mergedClasses = new java.util.LinkedHashMap<>();
            for (Map.Entry<String, byte[]> e : nativeDefs) {
                try {
                    Class<?> existing = Class.forName(e.getKey(), false,
                            com.lx.loveofszh.client.gui.LiveCompiler.findLoader());
                    byte[] merged = e.getValue();
                    try {

                        byte[] official = e.getValue();
                        byte[] srg = TsrgRemapper.get().available()
                                ? TsrgRemapper.get().reobfuscate(official, findLoader())
                                : official;

                        byte[] origBytes = ORIGINAL_BYTES.get(e.getKey());
                        if (origBytes == null) origBytes = com.lx.loveofszh.bytecode.ClassBytes.getBytes(existing);
                        if (origBytes != null && origBytes.length > 0) {
                            merged = mergeMethodBodies(origBytes, srg);
                        }
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LiveCompiler.hotReload", ignored);
                    }
                    batchClasses.add(existing);
                    batchBytes.add(merged);
                    mergedClasses.put(e.getKey(), merged);
                } catch (Throwable t) {
                    System.out.println("[LOS] hotReload prep failed " + e.getKey() + ": " + t.getMessage());
                }
            }
            if (batchClasses.isEmpty()) {
                return "没有可热替换的已加载类：" + (skipped.isEmpty() ? "空集" : String.join(", ", skipped));
            }
            Object r = com.lx.loveofszh.jni.JSNI.request("RedefineClassesBatch",
                    batchClasses.toArray(new Class<?>[0]),
                    batchBytes.toArray(new byte[0][]));
            System.out.println("[LOS] hotReload batch " + batchClasses.size() + " 个类 err=" + r);
            int ok = 0;
            StringBuilder err = new StringBuilder();
            if (r instanceof Integer && (Integer) r == 0) {
                ok = batchClasses.size();
                for (String k : mergedClasses.keySet()) {
                    HOT_RELOADED_BYTES.put(k, mergedClasses.get(k));
                }
            } else {

                for (int i = 0; i < batchClasses.size(); i++) {
                    String clsName = batchClasses.get(i).getName();
                    Object one = com.lx.loveofszh.jni.JSNI.request("RedefineClass",
                            batchClasses.get(i), batchBytes.get(i));
                    System.out.println("[LOS] hotReload individual " + clsName + " err=" + one);
                    if (one instanceof Integer && (Integer) one == 0) {
                        ok++;
                        HOT_RELOADED_BYTES.put(clsName, batchBytes.get(i));
                    } else {
                        err.append(clsName).append("(err=").append(one == null ? "null" : one).append(") ");
                    }
                }
                err.insert(0, "批量err=" + r + "；逐个:" + (err.length() == 0 ? "" : err));
            }
            prefix = "热替换成功(Native)：" + ok + "/" + nativeDefs.size() + " 个类";
            if (err.length() > 0) prefix += "；失败：" + err;
        }
        return prefix + (skipped.isEmpty() ? "" : "；跳过：" + String.join(", ", skipped));
    }


    private static byte[] mergeMethodBodies(byte[] original, byte[] compiled) {
        try {
            ClassNode on = new ClassNode();
            new ClassReader(original).accept(on, 0);
            ClassNode cn = new ClassNode();
            new ClassReader(compiled).accept(cn, 0);
            int replaced = 0;
            java.util.List<MethodNode> added = new java.util.ArrayList<>();
            for (MethodNode cm : cn.methods) {
                MethodNode om = findMethodNode(on, cm.name, cm.desc);
                if (om == null) {

                    added.add(cm);
                    continue;
                }
                om.instructions = cm.instructions;
                om.tryCatchBlocks = cm.tryCatchBlocks;
                om.localVariables = cm.localVariables;
                om.maxStack = cm.maxStack;
                om.maxLocals = cm.maxLocals;
                om.exceptions = cm.exceptions;
                om.visibleAnnotations = cm.visibleAnnotations;
                om.invisibleAnnotations = cm.invisibleAnnotations;
                om.annotationDefault = cm.annotationDefault;
                om.access = cm.access;
                replaced++;
            }
            if (replaced == 0 && added.isEmpty()) return compiled;
            on.methods.addAll(added);


            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
                @Override
                protected String getCommonSuperClass(String type1, String type2) {
                    try {
                        ClassLoader loader = findLoader();
                        Class<?> c1 = Class.forName(type1.replace('/', '.'), false, loader);
                        Class<?> c2 = Class.forName(type2.replace('/', '.'), false, loader);
                        if (c1.isAssignableFrom(c2)) return type1;
                        if (c2.isAssignableFrom(c1)) return type2;
                        if (c1.isInterface() || c2.isInterface()) return "java/lang/Object";
                        do {
                            c1 = c1.getSuperclass();
                        } while (c1 != null && !c1.isAssignableFrom(c2));
                        return c1 == null ? "java/lang/Object" : c1.getName().replace('.', '/');
                    } catch (Throwable t) {
                        return "java/lang/Object";
                    }
                }
            };
            on.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOS] mergeMethodBodies failed: " + t);
            return compiled;
        }
    }

    private static MethodNode findMethodNode(ClassNode cn, String name, String desc) {
        for (MethodNode m : cn.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) return m;
        }
        return null;
    }


    private static byte[] genAnnotationStub(String name) {
        try {
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
            cw.visit(org.objectweb.asm.Opcodes.V1_8,
                    org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_ANNOTATION
                            | org.objectweb.asm.Opcodes.ACC_INTERFACE | org.objectweb.asm.Opcodes.ACC_ABSTRACT,
                    name.replace('.', '/'), null, "java/lang/Object",
                    new String[]{"java/lang/annotation/Annotation"});
            cw.visitAnnotation("Ljava/lang/annotation/Retention;", true)
                    .visitEnum("value", "Ljava/lang/annotation/RetentionPolicy;", "RUNTIME");
            cw.visitEnd();
            return cw.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }


    private static final java.util.regex.Pattern CLASS_DECL_PATTERN = java.util.regex.Pattern.compile(
            "(?m)^\\s*(?:(?:public|protected|private|abstract|final|static|strictfp|sealed|non-sealed)\\s+)*" +
                    "(?:class|interface|enum|record|@interface)\\s+([A-Za-z_$][\\w$]*)\\b");

    private static String inferClassName(String source) {


        java.util.regex.Matcher m = CLASS_DECL_PATTERN.matcher(source);
        String simpleName = null;
        if (m.find()) simpleName = m.group(1);
        if (simpleName == null) return null;
        int pkgIdx = source.indexOf("package ");
        String pkg = "";
        if (pkgIdx >= 0) {
            int sc = source.indexOf(';', pkgIdx);
            if (sc > pkgIdx) pkg = source.substring(pkgIdx + "package ".length(), sc).trim();
        }
        return pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
    }
}