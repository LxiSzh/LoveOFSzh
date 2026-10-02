package com.lx.loveofszh.bytecode;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.annotation.*;
import java.lang.reflect.Modifier;
import java.util.*;
import com.lx.loveofszh.service.LOSTrace;

/**
 * MixinNext —— 注解驱动的轻量字节码织入引擎，纯 ASM 实现，不依赖 Sponge Mixin。
 *
 * <h3>工作原理</h3>
 * <ol>
 *   <li>{@link #addHost(Class)} 用 ClassLoader.getResourceAsStream 直读宿主类的
 *       .class 字节（不是反射），收集其中所有标有 {@link LxMixinPlus} 的
 *       public static 方法，建立 注解 -> 钩子 表；</li>
 *   <li>{@link #accept(ClassNode)} 对外来类按注解匹配目标类、定位目标方法，
 *       把方法体改写为对钩子的 INVOKESTATIC 调用（按 {@link Mode} 选织入形态）；</li>
 *   <li>织入前后各做一次 {@link ClassSchema} 结构快照，只要类的外部结构
 *       （类名/父类/接口/字段/方法签名）发生变化就整体回滚——
 *       保证 accept 吐出去的字节永远能通过 JVM 的 redefinition 校验。</li>
 * </ol>
 *
 * <h3>四种注入模式（{@link Mode}）</h3>
 * <ul>
 *   <li>OVERRIDE：目标方法体整段替换为钩子调用，原参数透传，钩子返回类型须与目标一致；</li>
 *   <li>INSERT：在方法入口插入钩子调用，钩子最后一个参数是 {@link Call}，
 *       钩子里 call.cancel()/call.cancel(result) 可跳过原方法体并指定返回值；</li>
 *   <li>APPEND：在方法内每一条 return 指令前插入钩子调用，
 *       可拦截并改写"即将返回"的值；</li>
 *   <li>CLEAR：清空方法体，按返回类型给出默认值（0 / false / null），不需要钩子方法。</li>
 * </ul>
 *
 * <h3>钩子书写规则</h3>
 * <ul>
 *   <li>必须是 public static，否则扫描阶段被静默忽略；</li>
 *   <li>{@code method()} 写 Java 源码式签名（含返回类型），如
 *       {@code "float getHealth()"}，由 org.objectweb.asm.commons.Method.getMethod 解析；</li>
 *   <li>{@code extra()=true}（默认）时除精确类名外还匹配 clazz 的所有子类
 *       （依赖 {@link ClassStruct#extendsTo}）；{@code clazz="*"} 匹配所有类；</li>
 *   <li>目标方法是 native / abstract 时跳过不注入。</li>
 * </ul>
 *
 * <h3>移植/复用前必须同步的写死点</h3>
 * 本类有三处与本仓包名绑定的硬编码，改包名漏改的后果是钩子表静默为空
 * （唯一运行时证据是 addHost 日志不再打印 hook 数）：
 * <ol>
 *   <li>{@link #parseLxMixinPlus} 里按字符串匹配的注解内部名
 *       {@code "Lcom/lx/loveofszh/bytecode/MixinNext$LxMixinPlus;"}；</li>
 *   <li>{@link #loadTSRG} 里的映射资源路径
 *       {@code "com/lx/loveofszh/bytecode/srg-mappings.tsrg"}；</li>
 *   <li>{@link #accept} 里对 LOSConfig.isEnabled("retransform-mods") 的
 *       全限定调用及其保护的目标 mod 包名前缀（剥离成独立库时替换成自己的开关）。</li>
 * </ol>
 *
 * <h3>运行依赖</h3>
 * asm、asm-tree、asm-commons；配套类 {@link ClassStruct}（同包，仅依赖 ASM + JDK）。
 */
public final class MixinNext {

    private static Map<String, String> srgToMcpMethod;
    private static boolean tsrgLoaded;
    private static ClassLoader workingClassLoader;

    private final Map<LxMixinPlus, HookInfo> methods = new HashMap<>();

    public MixinNext(Class<?> hoster) {
        addHost(hoster);
    }

    /**
     * 向 MixinNext 注册额外的宿主类，扫描其中所有 {@link LxMixinPlus} 静态方法。
     * 每个 hook 记录其所属宿主 owner，注入时 INVOKESTATIC 会指向正确的宿主类。
     */
    public void addHost(Class<?> hoster) {
        String owner = Type.getInternalName(hoster);

        String resource = owner + ".class";
        ClassLoader cl = hoster.getClassLoader();
        InputStream is = cl.getResourceAsStream(resource);
        if (is == null) {
            cl = Thread.currentThread().getContextClassLoader();
            if (cl != null) is = cl.getResourceAsStream(resource);
        }
        if (is == null) {
            cl = ClassLoader.getSystemClassLoader();
            is = cl.getResourceAsStream(resource);
        }
        if (is == null) return;
        workingClassLoader = cl; // cache for TSRG loading

        try {
            byte[] bytes = is.readAllBytes();
            ClassReader reader = new ClassReader(bytes);
            ClassNode cn = new ClassNode();
            reader.accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            int added = 0;
            for (MethodNode mn : cn.methods) {
                LxMixinPlus anno = parseLxMixinPlus(mn);
                if (anno == null) continue;
                if (!Modifier.isStatic(mn.access)) continue;
                if (!Modifier.isPublic(mn.access)) continue;
                methods.put(anno, new HookInfo(mn.name, mn.desc, owner));
                added++;
            }
            if (added > 0) {
                System.out.println("[LOS] addHost " + hoster.getSimpleName()
                        + " (" + added + " hooks)");
            }
        } catch (Throwable t) {
            System.out.println("[LOS] mixin parse failed: " + hoster.getName());
        } finally {
            try {
                is.close();
            } catch (Throwable ignored) {
                LOSTrace.swallowed("MixinNext.addHost", ignored);
            }
        }
    }

    /**
     * 返回所有 MixinPro 目标类名（clazz() 字段的去重集合），供预筛选使用
     */
    public java.util.Set<String> getTargetClassNames() {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (LxMixinPlus anno : methods.keySet()) {
            if (!anno.clazz().equals("*")) {
                names.add(anno.clazz());
            }
        }
        return names;
    }

    /**
     * 对一个外来类应用所有匹配的钩子。就地修改传入的 ClassNode。
     *
     * 匹配规则：clazz 为 "*"、类名精确相等、或（extra=true 时）本类沿继承链能到 clazz。
     * 隐藏类名会先剥掉 "/0x..." 后缀再参与匹配。
     *
     * @return 实际织入的钩子数；若织入导致类结构快照变化，则整体回滚并返回 0
     */
    public int accept(ClassNode cn) {
        ClassStruct cs = new ClassStruct(cn);
        ClassNode inputSnapshot = copyClassNode(cn);
        ClassSchema inputSchema = new ClassSchema(cn);
        int applied = 0;

        for (Map.Entry<LxMixinPlus, HookInfo> e : methods.entrySet()) {
            LxMixinPlus anno = e.getKey();
            // 业务保护开关：关闭时不对目标对抗 mod（plz.lizi.endofplz.*）的类注入，
            // 调用方 TransformService / LOSCore 各自还有同开关的前置判断，这里是最后一道。
            if (!com.lx.loveofszh.service.LOSConfig.isEnabled("retransform-mods")
                    && anno.clazz().startsWith("plz.lizi.endofplz.")) {
                continue;
            }
            String cnName = stripHiddenSuffix(cn.name);
            String targetName = anno.clazz().replace(".", "/");
            boolean matches = anno.clazz().equals("*")
                    || cnName.equals(targetName)
                    || (anno.extra() && cs.extendsTo(anno.clazz()));
            if (!matches) continue;

            org.objectweb.asm.commons.Method target =
                    org.objectweb.asm.commons.Method.getMethod(anno.method());
            MethodNode mn = findTargetMethod(cn.methods, target.getName(), target.getDescriptor());
            if (mn == null) continue;
            if ((mn.access & (Modifier.NATIVE | Modifier.ABSTRACT)) != 0) {
                System.out.println("[LOS] Mixin skipped: " + cn.name + "#" + mn.name
                        + mn.desc + " (native/abstract method)");
                continue;
            }
            applied++;

            boolean isStatic = (mn.access & Modifier.STATIC) != 0;
            int local = isStatic ? 0 : 1;
            for (Type t : Type.getArgumentTypes(mn.desc)) local += t.getSize();

            Type returnType = Type.getReturnType(mn.desc);
            boolean isVoid = returnType == Type.VOID_TYPE;
            int returnOpcode = isVoid ? 177 : returnType.getOpcode(172);
            HookInfo hookInfo = e.getValue();
            String hookName = hookInfo.name;
            String hookDesc = hookInfo.desc;
            String hookOwner = hookInfo.owner;

            Mode mode = anno.mode();
            if (mode == Mode.OVERRIDE) {
                applyOverride(mn, isStatic, returnOpcode, hookName, hookDesc, hookOwner);
            } else if (mode == Mode.INSERT) {
                applyInsert(mn, isStatic, local, returnType, returnOpcode, hookName, hookDesc, hookOwner);
            } else if (mode == Mode.APPEND) {
                applyAppend(mn, isStatic, local, returnType, returnOpcode, hookName, hookDesc, hookOwner);
            } else if (mode == Mode.CLEAR) {
                applyClear(mn, returnType);
            }
        }

        if (!inputSchema.equals(new ClassSchema(cn))) {
            restoreClassNode(cn, inputSnapshot);
            System.out.println("[LOS] Mixin skipped: " + cn.name
                    + " (class schema changed; rolled back)");
            return 0;
        }

        if (applied > 0) {
            System.out.println("[LOS] Mixin applied: " + cn.name + " (" + applied + " hooks)");
        }

        return applied;
    }

    /**
     * Clone the input tree so an accidental schema mutation can be rolled back.
     */
    private static ClassNode copyClassNode(ClassNode source) {
        ClassNode copy = new ClassNode();
        source.accept(copy);
        return copy;
    }

    /**
     * Restore every ClassNode component, including methods and fields.
     */
    private static void restoreClassNode(ClassNode target, ClassNode snapshot) {
        target.version = snapshot.version;
        target.access = snapshot.access;
        target.name = snapshot.name;
        target.signature = snapshot.signature;
        target.superName = snapshot.superName;
        target.interfaces = snapshot.interfaces;
        target.sourceFile = snapshot.sourceFile;
        target.sourceDebug = snapshot.sourceDebug;
        target.module = snapshot.module;
        target.outerClass = snapshot.outerClass;
        target.outerMethod = snapshot.outerMethod;
        target.outerMethodDesc = snapshot.outerMethodDesc;
        target.visibleAnnotations = snapshot.visibleAnnotations;
        target.invisibleAnnotations = snapshot.invisibleAnnotations;
        target.visibleTypeAnnotations = snapshot.visibleTypeAnnotations;
        target.invisibleTypeAnnotations = snapshot.invisibleTypeAnnotations;
        target.attrs = snapshot.attrs;
        target.innerClasses = snapshot.innerClasses;
        target.nestHostClass = snapshot.nestHostClass;
        target.nestMembers = snapshot.nestMembers;
        target.permittedSubclasses = snapshot.permittedSubclasses;
        target.recordComponents = snapshot.recordComponents;
        target.fields = snapshot.fields;
        target.methods = snapshot.methods;
    }

    /**
     * 懒加载 SRG→MCP 方法名映射表。
     * 资源是 tsrg2 格式（left=官方名 right=SRG 名）的裁剪表，由构建任务按源码字面量生成；
     * 第一行表头无条件丢弃，只取缩进一层的方法行。
     * 供 {@link #findTargetMethod} 在未重映射（SRG 环境）的类上做回退匹配。
     */
    private static synchronized void loadTSRG() {
        if (tsrgLoaded) return;
        tsrgLoaded = true;
        srgToMcpMethod = new HashMap<>();

        String tsrgPath = "com/lx/loveofszh/bytecode/srg-mappings.tsrg";
        InputStream is = null;
        if (workingClassLoader != null) {
            is = workingClassLoader.getResourceAsStream(tsrgPath);
        }
        if (is == null) {
            is = Thread.currentThread().getContextClassLoader().getResourceAsStream(tsrgPath);
        }
        if (is == null) {
            is = ClassLoader.getSystemClassLoader().getResourceAsStream(tsrgPath);
        }
        if (is == null) {
            System.out.println("[LOS] mapping file not found");
            return;
        }

        try (BufferedReader br = new BufferedReader(new InputStreamReader(is))) {
            String line;
            boolean headerSkipped = false;
            int methodCount = 0;

            while ((line = br.readLine()) != null) {
                if (!headerSkipped) {
                    headerSkipped = true;
                    continue;
                }
                if (line.isEmpty()) continue;

                int tabCount = 0;
                int i = 0;
                while (i < line.length() && line.charAt(i) == '\t') {
                    tabCount++;
                    i++;
                }
                if (tabCount != 1) continue;

                String rest = line.substring(1);
                int parenIdx = rest.indexOf('(');
                if (parenIdx < 0) continue;

                int spaceBeforeParen = rest.lastIndexOf(' ', parenIdx);
                if (spaceBeforeParen < 0) continue;
                String mcpName = rest.substring(0, spaceBeforeParen);

                int closeParen = rest.indexOf(')', parenIdx);
                if (closeParen < 0) continue;
                int spaceAfterParen = rest.indexOf(' ', closeParen);
                if (spaceAfterParen < 0) continue;
                String srgName = rest.substring(spaceAfterParen + 1);

                if (!srgName.isEmpty() && !mcpName.isEmpty()) {
                    srgToMcpMethod.put(srgName, mcpName);
                    methodCount++;
                }
            }

        } catch (Throwable t) {
            System.out.println("[LOS] mapping parse failed");
        }
    }

    /**
     * 把方法描述符里斜杠形式的嵌套类改成 $ 形式（Entity/RemovalReason -> Entity$RemovalReason），
     * 用于 findTargetMethod 的第二轮描述符重试。判定依据：末段的前一段若以大写字母
     * 开头（如 Entity），说明末段是嵌套类而非包名，两段合并为 $ 形式。
     */
    private static String fixInnerClasses(String desc) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < desc.length()) {
            char c = desc.charAt(i);
            if (c == 'L') {
                int end = desc.indexOf(';', i);
                if (end < 0) {
                    sb.append(desc.substring(i));
                    break;
                }
                String cls = desc.substring(i + 1, end);
                int lastSlash = cls.lastIndexOf('/');
                if (lastSlash > 0) {
                    int prevSlash = cls.lastIndexOf('/', lastSlash - 1);
                    if (prevSlash >= 0 && cls.charAt(prevSlash + 1) >= 'A' && cls.charAt(prevSlash + 1) <= 'Z') {
                        cls = cls.substring(0, lastSlash) + "$" + cls.substring(lastSlash + 1);
                    }
                }
                sb.append('L').append(cls).append(';');
                i = end + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /**
     * Finds a MethodNode by MCP name, falling back to SRG→MCP TSRG lookup.
     */
    private static MethodNode findTargetMethod(List<MethodNode> methods,
                                               String mcpName, String desc) {
        // 1) direct MCP name match (already remapped classes)
        for (MethodNode mn : methods) {
            if (mn.name.equals(mcpName) && mn.desc.equals(desc)) return mn;
        }
        // 2) SRG→MCP reverse lookup via TSRG
        loadTSRG();
        if (srgToMcpMethod.isEmpty()) return null;
        for (MethodNode mn : methods) {
            if (mn.desc.equals(desc) && mcpName.equals(srgToMcpMethod.get(mn.name))) {

                return mn;
            }
        }
        // 3) try with $ for inner classes (Entity/RemovalReason → Entity$RemovalReason)
        String altDesc = fixInnerClasses(desc);
        if (!altDesc.equals(desc)) {
            for (MethodNode mn : methods) {
                if (mn.desc.equals(altDesc) && mcpName.equals(srgToMcpMethod.get(mn.name))) {

                    return mn;
                }
            }
        }
        return null;
    }

    /**
     * 从方法的 visibleAnnotations 还原 {@link LxMixinPlus}。
     * 注意：注解类型按描述符字符串硬编码匹配（改包名必须同步这里，
     * 否则全部钩子静默失配）；缺失 clazz/method 视为非法注解，返回 null。
     */
    private static LxMixinPlus parseLxMixinPlus(MethodNode mn) {
        if (mn.visibleAnnotations == null) return null;
        for (AnnotationNode an : mn.visibleAnnotations) {
            if (!an.desc.equals("Lcom/lx/loveofszh/bytecode/MixinNext$LxMixinPlus;"))
                continue;
            String clazz = null;
            String method = null;
            Mode mode = Mode.OVERRIDE;
            boolean extra = true;
            if (an.values != null) {
                for (int i = 0; i + 1 < an.values.size(); i += 2) {
                    String key = (String) an.values.get(i);
                    Object value = an.values.get(i + 1);
                    if ("clazz".equals(key)) {
                        clazz = (String) value;
                    } else if ("method".equals(key)) {
                        method = (String) value;
                    } else if ("mode".equals(key)) {
                        if (value instanceof String[] arr && arr.length >= 2) {
                            try {
                                mode = Mode.valueOf(arr[1]);
                            } catch (Throwable ignored) {
                                LOSTrace.swallowed("MixinNext.parseLxMixinPlus", ignored);
                            }
                        }
                    } else if ("extra".equals(key)) {
                        extra = (Boolean) value;
                    }
                }
            }
            if (clazz == null || method == null) return null;
            return new LxMixinPlusImpl(clazz, method, mode, extra);
        }
        return null;
    }

    // -- bytecode injection --

    /**
     * 隐藏类名形如 "父类名/0x...", 剥掉后缀让它能按父类身份参与注解匹配。
     */
    private static String stripHiddenSuffix(String className) {
        int idx = className.indexOf("/0x");
        if (idx > 0) {
            return className.substring(0, idx);
        }
        return className;
    }

    // -- mode implementations --

    /**
     * OVERRIDE：清空原方法体，按原参数表压栈后直接 INVOKESTATIC 钩子并返回。
     */
    private void applyOverride(MethodNode mn, boolean isStatic, int returnOpcode,
                               String hookName, String hookDesc, String hookOwner) {
        mn.instructions.clear();
        mn.tryCatchBlocks.clear();
        mn.localVariables.clear();
        InsnList il = new InsnList();
        if (!isStatic) il.add(new VarInsnNode(25, 0));
        int a = isStatic ? 0 : 1;
        for (Type t : Type.getArgumentTypes(mn.desc)) {
            il.add(new VarInsnNode(t.getOpcode(21), a));
            a += t.getSize();
        }
        il.add(new MethodInsnNode(184, hookOwner, hookName, hookDesc, false));
        il.add(new InsnNode(returnOpcode));
        mn.instructions.add(il);
    }

    /**
     * INSERT：在原方法体最前面插入 new Call(null) + 钩子调用；
     * call.canceled() 为真则用 call.result()（拆箱/强转后）作为返回值提前退出，
     * 否则落到原方法体继续执行。新局部变量从原参数表之后开始分配。
     */
    private void applyInsert(MethodNode mn, boolean isStatic, int local,
                             Type returnType, int returnOpcode,
                             String hookName, String hookDesc, String hookOwner) {
        InsnList il = new InsnList();
        il.add(new TypeInsnNode(187, Type.getInternalName(Call.class)));
        il.add(new InsnNode(89));
        il.add(new InsnNode(1));
        il.add(new MethodInsnNode(183, Type.getInternalName(Call.class),
                "<init>", "(Ljava/lang/Object;)V", false));
        int callVar = local++;
        il.add(new VarInsnNode(58, callVar));
        if (!isStatic) il.add(new VarInsnNode(25, 0));
        int argIdx = isStatic ? 0 : 1;
        for (Type argType : Type.getArgumentTypes(mn.desc)) {
            il.add(new VarInsnNode(argType.getOpcode(21), argIdx));
            argIdx += argType.getSize();
        }
        il.add(new VarInsnNode(25, callVar));
        il.add(new MethodInsnNode(184, hookOwner, hookName, hookDesc, false));
        LabelNode cont = new LabelNode();
        il.add(new VarInsnNode(25, callVar));
        il.add(new MethodInsnNode(182, Type.getInternalName(Call.class),
                "canceled", "()Z", false));
        il.add(new JumpInsnNode(153, cont));
        il.add(new VarInsnNode(25, callVar));
        il.add(new MethodInsnNode(182, Type.getInternalName(Call.class),
                "result", "()Ljava/lang/Object;", false));
        if (returnType.getSort() != Type.VOID) {
            if (returnType.getSort() != Type.OBJECT && returnType.getSort() != Type.ARRAY) {
                String wrapper = getWrapperClass(returnType);
                if (wrapper != null) {
                    il.add(new TypeInsnNode(192, wrapper));
                    unbox(il, returnType, wrapper);
                }
            } else {
                il.add(new TypeInsnNode(192, returnType.getInternalName()));
            }
        }
        il.add(new InsnNode(returnOpcode));
        il.add(cont);
        mn.instructions.insert(il);
    }

    /**
     * APPEND：遍历原方法所有 return 指令，在每条之前插入
     * store(原返回值) -> new Call(原值装箱) -> 钩子调用；
     * canceled 则返回 call.result()，否则把刚存下的原返回值 load 回来照常返回。
     */
    private void applyAppend(MethodNode mn, boolean isStatic, int local,
                             Type returnType, int returnOpcode,
                             String hookName, String hookDesc, String hookOwner) {
        AbstractInsnNode insn = mn.instructions.getFirst();
        while (insn != null) {
            AbstractInsnNode next = insn.getNext();
            if (insn.getOpcode() == returnOpcode) {
                InsnList pil = new InsnList();
                int origRetVar = -1;
                if (returnType.getSort() != Type.VOID) {
                    origRetVar = local++;
                    pil.add(new VarInsnNode(returnType.getOpcode(54), origRetVar));
                }
                pil.add(new TypeInsnNode(187, Type.getInternalName(Call.class)));
                pil.add(new InsnNode(89));
                if (returnType.getSort() != Type.VOID) {
                    box(pil, returnType, origRetVar);
                } else {
                    pil.add(new InsnNode(1));
                }
                pil.add(new MethodInsnNode(183, Type.getInternalName(Call.class),
                        "<init>", "(Ljava/lang/Object;)V", false));
                int callVar = local++;
                pil.add(new VarInsnNode(58, callVar));
                if (!isStatic) pil.add(new VarInsnNode(25, 0));
                int argIdx = isStatic ? 0 : 1;
                for (Type argType : Type.getArgumentTypes(mn.desc)) {
                    pil.add(new VarInsnNode(argType.getOpcode(21), argIdx));
                    argIdx += argType.getSize();
                }
                pil.add(new VarInsnNode(25, callVar));
                pil.add(new MethodInsnNode(184, hookOwner, hookName, hookDesc, false));
                LabelNode useOrig = new LabelNode();
                pil.add(new VarInsnNode(25, callVar));
                pil.add(new MethodInsnNode(182, Type.getInternalName(Call.class),
                        "canceled", "()Z", false));
                pil.add(new JumpInsnNode(153, useOrig));
                pil.add(new VarInsnNode(25, callVar));
                pil.add(new MethodInsnNode(182, Type.getInternalName(Call.class),
                        "result", "()Ljava/lang/Object;", false));
                if (returnType.getSort() != Type.VOID) {
                    unboxAndCast(pil, returnType);
                }
                pil.add(new InsnNode(returnOpcode));
                pil.add(useOrig);
                if (returnType.getSort() != Type.VOID) {
                    pil.add(new VarInsnNode(returnType.getOpcode(21), origRetVar));
                }
                mn.instructions.insertBefore(insn, pil);
            }
            insn = next;
        }
    }

    /**
     * CLEAR：清空方法体，只返回类型默认值（void / 0 / 0.0 / null）。不引用钩子。
     */
    private void applyClear(MethodNode mn, Type returnType) {
        mn.instructions.clear();
        mn.tryCatchBlocks.clear();
        mn.localVariables.clear();
        InsnList il = new InsnList();
        if (returnType == Type.VOID_TYPE) {
            il.add(new InsnNode(177));
        } else if (returnType.getSort() >= Type.BOOLEAN && returnType.getSort() <= Type.DOUBLE) {
            int sort = returnType.getSort();
            if (sort == Type.BOOLEAN || sort == Type.CHAR || sort == Type.BYTE
                    || sort == Type.SHORT || sort == Type.INT) {
                il.add(new InsnNode(3));
                il.add(new InsnNode(172));
            } else if (sort == Type.FLOAT) {
                il.add(new InsnNode(11));
                il.add(new InsnNode(174));
            } else if (sort == Type.LONG) {
                il.add(new InsnNode(9));
                il.add(new InsnNode(173));
            } else if (sort == Type.DOUBLE) {
                il.add(new InsnNode(14));
                il.add(new InsnNode(175));
            }
        } else {
            il.add(new InsnNode(1));
            il.add(new InsnNode(176));
        }
        mn.instructions.add(il);
    }

    // -- boxing / unboxing helpers --

    private static String getWrapperClass(Type type) {
        switch (type.getSort()) {
            case Type.BOOLEAN:
                return "java/lang/Boolean";
            case Type.CHAR:
                return "java/lang/Character";
            case Type.BYTE:
                return "java/lang/Byte";
            case Type.SHORT:
                return "java/lang/Short";
            case Type.INT:
                return "java/lang/Integer";
            case Type.FLOAT:
                return "java/lang/Float";
            case Type.LONG:
                return "java/lang/Long";
            case Type.DOUBLE:
                return "java/lang/Double";
            default:
                return null;
        }
    }

    private static void box(InsnList il, Type type, int varIndex) {
        String wrapper = getWrapperClass(type);
        if (wrapper != null) {
            il.add(new VarInsnNode(type.getOpcode(21), varIndex));
            il.add(new MethodInsnNode(184, wrapper, "valueOf",
                    "(" + type.getDescriptor() + ")L" + wrapper + ";", false));
        } else if (type.getSort() == Type.VOID) {
            il.add(new InsnNode(1));
        } else {
            il.add(new VarInsnNode(25, varIndex));
        }
    }

    private static void unbox(InsnList il, Type type, String wrapper) {
        if (wrapper == null) return;
        String methodName;
        switch (type.getSort()) {
            case Type.BOOLEAN:
                methodName = "booleanValue";
                break;
            case Type.CHAR:
                methodName = "charValue";
                break;
            case Type.BYTE:
                methodName = "byteValue";
                break;
            case Type.SHORT:
                methodName = "shortValue";
                break;
            case Type.INT:
                methodName = "intValue";
                break;
            case Type.FLOAT:
                methodName = "floatValue";
                break;
            case Type.LONG:
                methodName = "longValue";
                break;
            case Type.DOUBLE:
                methodName = "doubleValue";
                break;
            default:
                methodName = null;
                break;
        }
        String desc;
        switch (type.getSort()) {
            case Type.BOOLEAN:
                desc = "()Z";
                break;
            case Type.CHAR:
                desc = "()C";
                break;
            case Type.BYTE:
                desc = "()B";
                break;
            case Type.SHORT:
                desc = "()S";
                break;
            case Type.INT:
                desc = "()I";
                break;
            case Type.FLOAT:
                desc = "()F";
                break;
            case Type.LONG:
                desc = "()J";
                break;
            case Type.DOUBLE:
                desc = "()D";
                break;
            default:
                desc = null;
                break;
        }
        if (methodName != null && desc != null) {
            il.add(new TypeInsnNode(192, wrapper));
            il.add(new MethodInsnNode(182, wrapper, methodName, desc, false));
        }
    }

    private static void unboxAndCast(InsnList il, Type returnType) {
        if (returnType.getSort() == Type.OBJECT || returnType.getSort() == Type.ARRAY) {
            il.add(new TypeInsnNode(192, returnType.getInternalName()));
        } else if (returnType.getSort() != Type.VOID) {
            String wrapper = getWrapperClass(returnType);
            if (wrapper != null) {
                il.add(new TypeInsnNode(192, wrapper));
                unbox(il, returnType, wrapper);
            }
        }
    }

    /**
     * 注入模式：
     * OVERRIDE 整方法替换为钩子；INSERT 方法入口插入、可取消原方法体；
     * APPEND 每个 return 前插入、可改写返回值；CLEAR 清空为默认返回值。
     */
    public enum Mode {OVERRIDE, INSERT, APPEND, CLEAR}

    /**
     * 钩子注解，标在宿主类的 public static 方法上。
     * clazz：目标类全限定名（"." 形式），"*" 表示所有类；
     * method：Java 源码式签名（含返回类型），如 "float getHealth()"；
     * mode：注入模式，默认 OVERRIDE；
     * extra：是否连带匹配 clazz 的子类，默认 true。
     * Retention 必须是 RUNTIME——解析器只读字节码的 visibleAnnotations。
     */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface LxMixinPlus {
        String clazz();

        String method();

        Mode mode() default Mode.OVERRIDE;

        boolean extra() default true;
    }

    /**
     * INSERT / APPEND 模式传给钩子尾参的回调上下文。
     * 初始 result：INSERT 为 null，APPEND 为原返回值（基本类型已装箱）。
     * 不调 cancel 时原逻辑照常走（APPEND 等价于返回原值）；
     * cancel 后织入代码改为返回 result()——cancel() 不带值即返回 null/0。
     */
    public static final class Call<T> {
        private boolean canceled = false;
        private T result = null;

        public Call(T result) {
            this.result = result;
        }

        public void cancel() {
            this.canceled = true;
        }

        public void cancel(T result) {
            this.canceled = true;
            this.result = result;
        }

        public boolean canceled() {
            return this.canceled;
        }

        public T result() {
            return this.result;
        }
    }

    private static final class HookInfo {
        final String name, desc, owner;

        HookInfo(String n, String d, String o) {
            name = n;
            desc = d;
            owner = o;
        }
    }

    /**
     * Structural signature that is legal to preserve during class redefinition.
     */
    private static final class ClassSchema {
        final String name;
        final String superName;
        final int access;
        final List<String> interfaces;
        final List<String> fields;
        final List<String> methods;

        ClassSchema(ClassNode cn) {
            name = cn.name;
            superName = cn.superName;
            access = cn.access;
            interfaces = new ArrayList<>(cn.interfaces == null
                    ? java.util.Collections.emptyList() : cn.interfaces);
            fields = new ArrayList<>();
            if (cn.fields != null) {
                for (FieldNode fn : cn.fields) {
                    fields.add(fn.name + "|" + fn.desc + "|" + fn.access);
                }
            }
            methods = new ArrayList<>();
            if (cn.methods != null) {
                for (MethodNode mn : cn.methods) {
                    methods.add(mn.name + "|" + mn.desc + "|" + mn.access);
                }
            }
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof ClassSchema)) return false;
            ClassSchema other = (ClassSchema) obj;
            return access == other.access
                    && Objects.equals(name, other.name)
                    && Objects.equals(superName, other.superName)
                    && Objects.equals(interfaces, other.interfaces)
                    && Objects.equals(fields, other.fields)
                    && Objects.equals(methods, other.methods);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, superName, access, interfaces, fields, methods);
        }
    }

    private static final class LxMixinPlusImpl implements LxMixinPlus {
        private final String clazz, method;
        private final Mode mode;
        private final boolean extra;

        LxMixinPlusImpl(String c, String m, Mode mode, boolean e) {
            clazz = c;
            method = m;
            this.mode = mode;
            extra = e;
        }

        @Override
        public String clazz() {
            return clazz;
        }

        @Override
        public String method() {
            return method;
        }

        @Override
        public Mode mode() {
            return mode;
        }

        @Override
        public boolean extra() {
            return extra;
        }

        @Override
        public Class<? extends Annotation> annotationType() {
            return LxMixinPlus.class;
        }
    }
}
