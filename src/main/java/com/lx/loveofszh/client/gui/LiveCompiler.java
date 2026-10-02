package com.lx.loveofszh.client.gui;

import com.lx.loveofszh.service.LOSEarlyWindowProvider;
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
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.EnemyPurge;

/**
 * 源码在线编译服务：
 * <ol>
 *   <li>使用内嵌 Eclipse JDT 编译器的底层 {@link Compiler} API 编译单个 Java 源码；
 *       类型解析通过 {@link INameEnvironment} 委托给运行时类加载器，直接取 JVM 中
 *       已加载类的真实字节码，从而绕开 jar/classpath 在 Forge 混合/混淆环境下的不匹配问题；</li>
 *   <li>通过 Instrumentation.redefineClasses 热替换同名已加载类（若可用）。</li>
 * </ol>
 */
public class LiveCompiler {

    /**
     * 编译诊断结果
     */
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

    /**
     * 已抓取到的运行时（官方名）字节码缓存，避免每次编译都 retransform。
     */
    private static final Map<String, byte[]> LOADED_BYTES_CACHE = new ConcurrentHashMap<>();

    /**
     * 热替换成功后的新字节码缓存。编辑器重新打开该类时优先显示此缓存，
     * 否则 ClassFileLoadHook 会从 jar 读回原始字节码，导致"看起来没生效"。
     */
    private static final Map<String, byte[]> HOT_RELOADED_BYTES = new ConcurrentHashMap<>();

    /**
     * 返回该类当前应显示的字节码：优先热替换后的新字节码，否则返回 null。
     */
    public static byte[] getHotReloadedBytes(String className) {
        return HOT_RELOADED_BYTES.get(className);
    }

    /**
     * 打开类时缓存的原类字节码（用于方法级合并，避免热替换时 retransform 干扰 JSNI）。
     */
    private static final Map<String, byte[]> ORIGINAL_BYTES = new ConcurrentHashMap<>();

    public static void cacheOriginalBytes(String className, byte[] bytes) {
        if (bytes != null && bytes.length > 0) ORIGINAL_BYTES.put(className, bytes);
    }

    public static byte[] getOriginalBytes(String className) {
        return ORIGINAL_BYTES.get(className);
    }

    /**
     * 找出能加载 net.minecraft.* 的游戏类加载器。
     * Forge 生产环境下线程上下文加载器可能不是游戏主加载器，
     * 因此优先取 net.minecraft.client.Minecraft 的加载器。
     */
    private static ClassLoader findLoader() {
        // 1. 游戏主类加载器
        try {
            Class<?> mc = Class.forName("net.minecraft.client.Minecraft", false,
                    LiveCompiler.class.getClassLoader());
            ClassLoader cl = mc.getClassLoader();
            if (cl != null) return cl;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LiveCompiler.findLoader", ignored);
        }
        // 2. 线程上下文
        ClassLoader ctx = Thread.currentThread().getContextClassLoader();
        if (ctx != null) return ctx;
        // 3. 自身
        return LiveCompiler.class.getClassLoader();
    }

    /**
     * 编译指定源码。类名取自源码中的 package + public class 声明。
     */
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

            // 类型解析委托给运行时类加载器
            INameEnvironment env = new LoaderNameEnvironment(loader);

            // 编译器选项：Java 17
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
            // 有编译错误时产物是"报错桩"，热替换会把坏类写进运行时，必须拒绝；
            // 同时把每条错误连同源码行内容打到控制台，方便定位（界面可能被截断）。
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

    /**
     * 收集编译产物的 requestor
     */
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

    /**
     * 类型解析驱动：需要哪个类型就从运行时类加载器取真正的字节码
     */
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
                return false; // 能加载成类 → 是类型不是包
            } catch (Throwable t) {
                return true; // 加载失败 → 视为包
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
                    // 兜底：从类加载器资源读取（如 javax.annotation.Nullable 等未加载的注解类）
                    try (java.io.InputStream ris = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
                        if (ris != null) bytes = ris.readAllBytes();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("LiveCompiler.answerFor", ignored);
                    }
                }
                if (bytes == null || bytes.length == 0) {
                    // 缺失的 javax.annotation.* 注解类：生成最小 @interface 桩（标记注解不影响运行时）
                    if (name.startsWith("javax.annotation.")) {
                        bytes = genAnnotationStub(name);
                    }
                }
                if (bytes == null || bytes.length == 0) return null;
                // 反混淆：把 SRG 方法/字段名映射回官方名，使编辑的官方名源码能编译
                byte[] deobf = TsrgRemapper.get().deobfuscate(bytes);
                ClassFileReader reader = ClassFileReader.read(
                        new ByteArrayInputStream(deobf), name + ".class");
                return new NameEnvironmentAnswer((org.eclipse.jdt.internal.compiler.env.IBinaryType) reader, null);
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /**
     * 读取类的真实字节码：优先 retransform 抓取运行时（官方名）字节码，失败则读资源（可能是 srg/混淆）。
     */
    private static byte[] getLoadedBytes(Class<?> c, String name) {
        byte[] cached = LOADED_BYTES_CACHE.get(name);
        if (cached != null) return cached;
        byte[] b = null;
        // 1) retransform 抓取 —— 得到运行时的官方命名字节码（方法/字段名正确）
        //    这是编译源码所必需的（jar 里是 srg/混淆名，只有 retransform 能得到官方名）。
        try {
            b = com.lx.loveofszh.bytecode.ClassBytes.getBytes(c);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LiveCompiler.getLoadedBytes", ignored);
        }
        // 2) 兜底：直接从类加载器读资源（对 com.lx / 已加载 mod 类通常可用）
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
                // ignore
            }
        }
        if (b != null && b.length > 0) LOADED_BYTES_CACHE.put(name, b);
        return b;
    }

    /**
     * 热替换已加载的同名类：优先 Instrumentation.redefineClasses，否则走 Native RedefineClass。
     */
    public static String hotReload(Map<String, byte[]> classes) {
        Instrumentation inst = EnemyPurge.cachedInstrumentation;
        boolean useInst = inst != null && inst.isRedefineClassesSupported();

        List<ClassDefinition> defs = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        // 需要 native 逐个 redefine 的类（byte[]，key=类名）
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
            // 批量原子提交：互相引用的类（如 FbItem 引用匿名类 FbItem$1）必须同一次
            // RedefineClasses 调用，否则 HotSpot 报 JVMTI_ERROR_INTERNAL(113)。
            // 先为每个类做方法级合并（保留原类属性，只覆盖方法体），再一次性提交。
            List<Class<?>> batchClasses = new java.util.ArrayList<>();
            List<byte[]> batchBytes = new java.util.ArrayList<>();
            java.util.LinkedHashMap<String, byte[]> mergedClasses = new java.util.LinkedHashMap<>();
            for (Map.Entry<String, byte[]> e : nativeDefs) {
                try {
                    Class<?> existing = Class.forName(e.getKey(), false,
                            com.lx.loveofszh.client.gui.LiveCompiler.findLoader());
                    byte[] merged = e.getValue();
                    try {
                        // 编译产物是官方名（因骨架已反混淆），先映射回运行时 SRG 名
                        byte[] official = e.getValue();
                        byte[] srg = TsrgRemapper.get().available()
                                ? TsrgRemapper.get().reobfuscate(official, findLoader())
                                : official;
                        // 优先用打开类时缓存的原字节，避免热替换时 retransform 干扰 JSNI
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
                // 批量失败：逐个重新提交，定位具体失败类与错误码，便于诊断/降级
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

    /**
     * 方法级合并：保留原始类的类结构/属性（SourceFile、泛型签名、BootstrapMethods 等，
     * JVMTI 禁止修改这些），只把编译产物里同名同签名的方法体覆盖进去。
     * 这样 RedefineClasses 不会报 CLASS_ATTRIBUTE_CHANGED(72)。
     * 注意：只能改方法体，不能新增/删除字段或方法、不能改签名。
     */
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
                    // 编译新增的方法（lambda$N 等合成方法）：尽量带上，否则引用处会 NoSuchMethodError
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
            // 用 COMPUTE_FRAMES 重新计算 StackMapTable 帧：替换后的方法体可能含新的控制流
            // （if/else/lambda/switch），若帧不重算，JVM 校验会报 JVMTI_ERROR_INTERNAL(113)。
            // 自定义 getCommonSuperClass 用运行时类加载器解析，避免 Forge 环境解析失败。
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

    /**
     * 生成一个最小 @interface 注解桩类（用于缺失的 javax.annotation.* 标记注解）。
     */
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

    /**
     * 从源码文本推断类名
     */
    private static final java.util.regex.Pattern CLASS_DECL_PATTERN = java.util.regex.Pattern.compile(
            "(?m)^\\s*(?:(?:public|protected|private|abstract|final|static|strictfp|sealed|non-sealed)\\s+)*" +
                    "(?:class|interface|enum|record|@interface)\\s+([A-Za-z_$][\\w$]*)\\b");

    private static String inferClassName(String source) {
        // 用正则匹配任意修饰符组合的类型声明（public abstract class / final class / sealed interface 等），
        // 取第一个顶层类型声明的类名。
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