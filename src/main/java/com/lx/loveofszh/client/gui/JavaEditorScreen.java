package com.lx.loveofszh.client.gui;

import com.lx.loveofszh.bytecode.ClassBytes;
import com.lx.loveofszh.core.LOSCore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.java.decompiler.api.Decompiler;
import org.jetbrains.java.decompiler.main.extern.IContextSource;
import org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences;
import org.jetbrains.java.decompiler.main.extern.IResultSaver;
import org.lwjgl.glfw.GLFW;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.util.Printer;
import org.objectweb.asm.util.Textifier;
import org.objectweb.asm.util.TraceClassVisitor;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.*;
import java.util.jar.Manifest;
import com.lx.loveofszh.service.LOSTrace;

/**
 * JavaEditor 字节码查看器 Screen（优化版）。
 *
 * <p>布局：
 * <ul>
 *   <li>顶部：类名输入框 + 查询 + 刷新 + 搜索按钮</li>
 *   <li>左侧：已加载类列表（完整类名，虚拟滚动，可过滤）</li>
 *   <li>右侧上：类元信息面板（父类/接口/字段数/方法数/access）</li>
 *   <li>右侧下：ASM 反汇编显示区（语法高亮，水平滚动，Ctrl+F 搜索）</li>
 * </ul>
 */
public class JavaEditorScreen extends Screen {

    // ==================== 布局常量 ====================

    /**
     * 左侧类列表默认宽度
     */
    private static final int LIST_WIDTH_DEFAULT = 300;
    /**
     * 左侧面板最窄宽度
     */
    private static final int SPLITTER_MIN_WIDTH = 120;
    /**
     * 分隔条命中区域半宽
     */
    private static final int SPLITTER_HIT = 6;
    /**
     * 顶部输入区高度（两排按钮，需容纳第二排）
     */
    private static final int TOP_HEIGHT = 56;
    /**
     * 元信息面板高度
     */
    private static final int META_HEIGHT = 56;
    /**
     * 每行高度
     */
    private static final int LINE_HEIGHT = 9;
    /**
     * 反汇编区最多缓存行数
     */
    private static final int DISASM_MAX_LINES = 20000;

    // ==================== 语法高亮颜色 ====================

    private static final int COLOR_DEFAULT = 0xFFDDDDDD;
    private static final int COLOR_OPCODE = 0xFF4EC9B0; // 指令青色
    private static final int COLOR_STRING = 0xFFCE9178; // 字符串橙色
    private static final int COLOR_NUMBER = 0xFFB5CEA8; // 数字浅绿
    private static final int COLOR_COMMENT = 0xFF6A9955; // 注释灰色
    private static final int COLOR_CLASSREF = 0xFFC586C0; // 类引用紫色
    private static final int COLOR_LABEL = 0xFFDCDCAA; // 标签黄色
    private static final int COLOR_KEYWORD = 0xFF569CD6; // 关键字蓝色
    private static final int COLOR_HIGHLIGHT = 0xFFFFFF00; // 搜索高亮
    private static final int COLOR_SELECTED = 0xFFFFFF00; // 选中
    private static final int COLOR_NORMAL = 0xFFCCCCCC; // 普通
    private static final int COLOR_DIM = 0xFF888888; // 暗淡

    // ==================== UI 组件 ====================

    private EditBox classNameInput;
    private EditBox searchInput;
    private boolean searchVisible = false;

    // ==================== 数据 ====================

    private List<String> allClassNames = new ArrayList<>();
    private List<String> filteredClassNames = new ArrayList<>();
    private String selectedClassName = null;
    private List<String> disasmLines = new ArrayList<>();
    /**
     * 搜索匹配的行号集合
     */
    private Set<Integer> searchMatchLines = new HashSet<>();
    /**
     * 类元信息行
     */
    private List<String> metaLines = new ArrayList<>();

    // ==================== 滚动状态 ====================

    private int listScrollOffset = 0;
    private int disasmScrollOffset = 0;
    private int disasmHorizontalOffset = 0;
    /**
     * 左侧面板当前宽度（可拖拽分隔条调整）
     */
    private int leftPanelWidth = LIST_WIDTH_DEFAULT;
    /**
     * 是否正在拖拽分隔条
     */
    private boolean draggingSplitter = false;
    private double splitterDragStartX = 0;
    private int splitterStartWidth = 0;
    /**
     * 反汇编区最大行宽（像素），用于水平滚动
     */
    private int cachedMaxDisasmWidth = 0;
    private boolean disasmWidthCacheValid = false;

    // ==================== 状态 ====================

    private String statusMessage = "输入类名或从列表选择";
    private String searchKeyword = "";
    /**
     * true=Java 源码反编译模式，false=ASM 反汇编模式
     */
    private boolean decompileMode = false;
    /**
     * 拖动中的滚动条：0=无 1=列表 2=反汇编垂直 3=反汇编水平
     */
    private int dragScrollbar = 0;
    /**
     * 源码编辑模式（仅源码模式可开启）
     */
    private boolean editMode = false;
    /**
     * 当前源码文本（反编译结果，可编辑）
     */
    private String currentSourceText = null;
    /**
     * 多行编辑器
     */
    private CodeEditor editor = null;

    public JavaEditorScreen() {
        super(Component.literal("Java Editor - Bytecode Viewer"));
    }

    @Override
    public void init() {
        super.init();
        Font font = Minecraft.getInstance().font;

        // 窗口缩放时钳制左侧面板宽度，避免挤压右侧源码区
        int maxLeft = Math.max(SPLITTER_MIN_WIDTH, this.width - 320);
        if (leftPanelWidth > maxLeft) leftPanelWidth = maxLeft;

        // 按钮固定靠右排列，分两排（每排4个），保证小窗口下不溢出屏幕
        int btnW = 46;
        int btnGap = 4;
        int rightMargin = 10;
        int leftMargin = 10;
        int rowButtons = 4; // 每排4个
        int rowButtonsW = rowButtons * btnW + (rowButtons - 1) * btnGap;

        // 顶部类名输入框
        int inputWidth = Math.max(80, this.width - leftMargin - rowButtonsW - rightMargin - 5);
        classNameInput = new EditBox(font, leftMargin, 12, inputWidth, 18, Component.literal("类名"));
        classNameInput.setHint(Component.literal("搜索类名 (支持简单名，如 Minecraft；空格=多关键字)"));
        classNameInput.setMaxLength(256);
        classNameInput.setResponder(this::onInputChanged);
        addWidget(classNameInput);

        // 两排按钮，从右往左排列。第一排：复制/源码/搜索/刷新；第二排：查询/编译/编辑/空壳
        int row1Y = 8;
        int row2Y = 32;
        int btnRight = this.width - rightMargin;
        // 第一排（上）：复制 / 源码 / 搜索 / 刷新
        int r1x = btnRight - btnW;
        addRenderableWidget(Button.builder(Component.literal("刷新"), b -> refreshClassList())
                .bounds(r1x, row1Y, btnW, 20).build());
        r1x -= btnW + btnGap;
        addRenderableWidget(Button.builder(Component.literal("搜索"), b -> toggleSearch())
                .bounds(r1x, row1Y, btnW, 20).build());
        r1x -= btnW + btnGap;
        addRenderableWidget(Button.builder(Component.literal("源码"), b -> toggleDecompileMode())
                .bounds(r1x, row1Y, btnW, 20).build());
        r1x -= btnW + btnGap;
        addRenderableWidget(Button.builder(Component.literal("复制"), b -> copyAll())
                .bounds(r1x, row1Y, btnW, 20).build());
        // 第二排（下）：查询 / 编译 / 编辑 / 空壳
        int r2x = btnRight - btnW;
        addRenderableWidget(Button.builder(Component.literal("空壳"), b -> applyShellToSource())
                .bounds(r2x, row2Y, btnW, 20).build());
        r2x -= btnW + btnGap;
        addRenderableWidget(Button.builder(Component.literal("编辑"), b -> toggleEditMode())
                .bounds(r2x, row2Y, btnW, 20).build());
        r2x -= btnW + btnGap;
        addRenderableWidget(Button.builder(Component.literal("编译"), b -> compileAndHotReload())
                .bounds(r2x, row2Y, btnW, 20).build());
        r2x -= btnW + btnGap;
        addRenderableWidget(Button.builder(Component.literal("查询"), b -> queryClass())
                .bounds(r2x, row2Y, btnW, 20).build());

        // 源码编辑器（拖拽分隔条时随面板更新，实际位置在 render 中设置）
        editor = new CodeEditor(font);
        editor.setFocused(false);
        if (currentSourceText != null) {
            editor.setText(currentSourceText);
        }

        // 反汇编搜索框（初始隐藏，位于输入框下方；宽度限制在左侧面板内，避免顶到右侧按钮）
        searchInput = new EditBox(font, leftMargin, 34, Math.max(80, Math.min(160, leftPanelWidth - 20)), 18, Component.literal("搜索"));
        searchInput.setHint(Component.literal("输入关键字搜索反汇编 (Ctrl+F)"));
        searchInput.setMaxLength(256);
        searchInput.setResponder(this::onSearchChanged);
        searchInput.setVisible(false);
        addWidget(searchInput);

        // 初始加载已加载类列表
        if (allClassNames.isEmpty()) {
            refreshClassList();
        }
    }

    // ==================== 类列表过滤 ====================

    private void onInputChanged(String text) {
        filteredClassNames.clear();
        // 空格分隔多关键字，全部命中才保留
        String[] parts = text.trim().toLowerCase().split("\\s+");
        List<String> keywords = new ArrayList<>();
        for (String p : parts) {
            if (!p.isEmpty()) keywords.add(p);
        }
        if (keywords.isEmpty()) {
            filteredClassNames.addAll(allClassNames);
        } else {
            for (String name : allClassNames) {
                String lower = name.toLowerCase();
                String simple = lower.substring(lower.lastIndexOf('.') + 1);
                boolean match = true;
                for (String k : keywords) {
                    if (!lower.contains(k) && !simple.contains(k)) {
                        match = false;
                        break;
                    }
                }
                if (match) filteredClassNames.add(name);
            }
        }
        filteredClassNames.sort(Comparator.naturalOrder());
        listScrollOffset = 0;
    }

    private void refreshClassList() {
        statusMessage = "正在加载已加载类列表...";
        allClassNames.clear();
        try {
            Class<?>[] classes = ClassBytes.getAllLoadedClasses();
            if (classes != null) {
                for (Class<?> c : classes) {
                    if (c != null && !c.isSynthetic()) {
                        allClassNames.add(c.getName());
                    }
                }
            }
            allClassNames.sort(Comparator.naturalOrder());
            statusMessage = "已加载 " + allClassNames.size() + " 个类";
        } catch (Throwable t) {
            statusMessage = "加载类列表失败: " + t.getMessage();
        }
        onInputChanged(classNameInput != null ? classNameInput.getValue() : "");
    }

    private void queryClass() {
        String name = classNameInput.getValue().trim();
        if (name.isEmpty()) {
            statusMessage = "请输入类名";
            return;
        }
        // 输入的不是完整限定名时，从当前过滤列表按简单类名精确匹配补全
        if (!name.contains(".")) {
            String lower = name.toLowerCase();
            for (String candidate : filteredClassNames) {
                String simple = candidate.substring(candidate.lastIndexOf('.') + 1);
                if (simple.equalsIgnoreCase(lower)) {
                    name = candidate;
                    break;
                }
            }
        }
        loadClassBytecode(name);
    }

    // ==================== 反编译模式切换 ====================

    private void toggleDecompileMode() {
        decompileMode = !decompileMode;
        if (editMode && !decompileMode) editMode = false;
        if (selectedClassName != null) {
            loadClassBytecode(selectedClassName);
        } else {
            statusMessage = decompileMode ? "源码模式（选择类后反编译为 Java 源码）"
                    : "反汇编模式";
        }
    }

    /**
     * 切换源码编辑模式（仅反编译模式下可用）
     */
    private void toggleEditMode() {
        if (!decompileMode) {
            statusMessage = "请先切换到源码模式（点\"源码\"）再编辑";
            return;
        }
        if (currentSourceText == null) {
            statusMessage = "请先反编译一个类再编辑";
            return;
        }
        editMode = !editMode;
        if (editMode) {
            editor.setText(currentSourceText);
            editor.setFocused(true);
            statusMessage = "编辑模式：修改源码后点\"编译\"，可 Ctrl+Z 撤销、Ctrl+A 全选";
        } else {
            editor.setFocused(false);
            statusMessage = "已退出编辑（未保存的修改仍在编辑器里，重新点\"编辑\"可继续）";
        }
    }

    /**
     * 编译当前编辑的源码并尝试热替换
     */
    private void compileAndHotReload() {
        if (!editMode || editor == null) {
            statusMessage = "请先点\"编辑\"进入源码编辑模式";
            return;
        }
        String source = editor.getText();
        if (source == null || source.trim().isEmpty()) {
            statusMessage = "没有可编译的源码";
            return;
        }
        statusMessage = "正在编译...";
        // 编译可能在主线程执行，ECJ 编译是 CPU 密集但相对快，直接同步执行
        LiveCompiler.CompileResult result = LiveCompiler.compile(source);
        if (result.success) {
            String reloadMsg = LiveCompiler.hotReload(result.classes);
            StringBuilder sb = new StringBuilder("编译成功 " + result.classes.size() + " 个类；");
            sb.append(reloadMsg);
            if (!result.diagnostics.isEmpty()) {
                sb.append(" 提示: ").append(String.join("; ", result.diagnostics));
            }
            statusMessage = sb.toString();
            // 更新反编译视图为编译后的源码，便于查看
            currentSourceText = source;
            disasmLines.clear();
            for (String l : source.split("\n", -1)) disasmLines.add(l);
            disasmScrollOffset = 0;
            disasmWidthCacheValid = false;
        } else {
            // 编译失败：退出编辑模式，让主面板显示错误列表（编辑中断，源码仍保留可继续修改）
            editMode = false;
            if (editor != null) editor.setFocused(false);
            statusMessage = "编译失败：" + result.diagnostics.size() + " 个错误（点\"编辑\"可继续修改）";
            // 兜底：确保具体错误一定打到控制台，便于排查"看不到是什么"的问题
            System.out.println("[LOS] ===== 编译失败（界面兜底）共 " + result.diagnostics.size() + " 条 =====");
            for (String d : result.diagnostics) System.out.println("[LOS] " + d);
            disasmLines.clear();
            if (result.diagnostics.isEmpty()) {
                disasmLines.add("编译失败，但没有捕获到具体错误信息。");
                disasmLines.add("请检查源码是否包含无法解析的类/方法引用。");
            } else {
                for (String d : result.diagnostics) disasmLines.add(d);
            }
            disasmScrollOffset = 0;
            disasmWidthCacheValid = false;
        }
    }

    /**
     * 常见物品(Item)重写方法名单：把方法体清空，只保留 super 调用。
     */
    private static final java.util.Set<String> SHELL_ITEM_METHODS = java.util.Set.of(
            "use", "useOn", "inventoryTick", "onLeftClickEntity", "appendHoverText", "hurtEnemy",
            "releaseUsing", "getUseDuration", "getUseAnimation", "onUseTick",
            "finishUsingItem", "getMaxStackSize", "isEnchantable", "getEnchantmentValue",
            "isValidRepairItem", "getFoodProperties", "isEdible", "getDurabarWords",
            "getTooltipImage", "getCraftingRemainingItem", "hasCraftingRemainingItem",
            // MCreator 常用物品方法官方名
            "onItemUse", "onItemUseFinish", "onEntitySwing", "onBlockStartBreak", "onAddFuel",
            "onItemUseOnEntity", "onItemRightClick", "onItemLeftClick", "onEntityHit",
            "onHitEntity", "onLivingEntityHit", "onCrafted", "onSmelted", "onDroppedByPlayer",
            "onItemFished", "onEntityCollidedWithBlock", "onEntityDestroyedByItem",
            "onEntityDestroyedByBlock", "onEntityWalkedOn", "onUpdate", "onPlayerStoppedUsing"
    );

    /**
     * 一键空壳：把当前源码中常见物品方法的方法体清空，只保留 super.xxx(...) 调用；
     * 同时把构造里 super(...) 的攻击伤害/攻击速度归零。仅改源码，不编译。
     */
    private void applyShellToSource() {
        if (editor == null) {
            statusMessage = "没有编辑器";
            return;
        }
        String source = editor.getText();
        if (source == null || source.trim().isEmpty()) {
            statusMessage = "没有可编辑的源码";
            return;
        }
        String out = shellItemMethods(source);
        if (out == null) {
            statusMessage = "空壳失败：源码结构无法解析";
            return;
        }
        // 兜底：编辑器里可能是旧反编译缓存（仍缺逗号/缺 Item 前缀），先修复 super(...) 再归零
        out = fixSuperCtorDefects(out);
        // 空壳时顺带归零攻击伤害/攻击速度（改物品属性）
        String zeroed = zeroAttackAttributes(out);
        boolean attackZeroed = !zeroed.equals(out);
        out = zeroed;
        if (out.equals(source)) {
            statusMessage = "未改动：未发现可置空的物品方法（或方法体已为空壳）";
            return;
        }
        String changed = String.valueOf(countShelled(source, out));
        editor.setText(out);
        currentSourceText = out;
        statusMessage = "已空壳 " + changed + " 个物品方法" + (attackZeroed ? "，攻击伤害/攻击速度已归零" : "")
                + "（仅改源码，点\"编译\"后生效）";
    }

    /**
     * 归零攻击伤害/攻击速度：把构造函数里 super(...) 调用中、最后一个 "Properties" 参数
     * 前面的两个数值字面量（分别为攻击伤害加成、攻击速度加成）替换为零值。
     * 按原字面量类型归零（int→0、float→0F、double→0D、long→0L），避免参数类型变化
     * 导致构造器重载不匹配。找不到匹配则原样返回。
     */
    private static String zeroAttackAttributes(String source) {
        StringBuilder sb = new StringBuilder(source);
        java.util.List<int[]> zeroRanges = new java.util.ArrayList<>();
        java.util.List<String> zeroRepls = new java.util.ArrayList<>();
        int idx = 0;
        while (true) {
            int sp = source.indexOf("super(", idx);
            if (sp < 0) break;
            int open = sp + 6;
            int close = findMatchingParen(source, open);
            if (close < 0) {
                idx = sp + 6;
                continue;
            }
            java.util.List<int[]> argRanges = splitTopLevelRanges(source, open + 1, close);
            int propIdx = -1;
            for (int i = argRanges.size() - 1; i >= 0; i--) {
                int[] r = argRanges.get(i);
                if (source.substring(r[0], r[1]).contains("Properties")) {
                    propIdx = i;
                    break;
                }
            }
            if (propIdx >= 2) {
                // propIdx-2 = 攻击伤害加成，propIdx-1 = 攻击速度加成
                for (int k = propIdx - 1; k >= propIdx - 2; k--) {
                    int[] r = argRanges.get(k);
                    String seg = source.substring(r[0], r[1]).trim();
                    if (isNumericJavaLiteral(seg)) {
                        zeroRanges.add(new int[]{r[0], r[1]});
                        zeroRepls.add(zeroLiteral(seg));
                    }
                }
            }
            idx = close + 1;
        }
        // 从后往前替换，避免位置偏移
        for (int i = zeroRanges.size() - 1; i >= 0; i--) {
            int[] z = zeroRanges.get(i);
            sb.replace(z[0], z[1], zeroRepls.get(i));
        }
        return sb.toString();
    }

    /**
     * 根据原字面量类型返回对应的零值，避免把 int 参数误改成 float 导致构造器不匹配。
     */
    private static String zeroLiteral(String s) {
        String t = s.trim();
        if (t.isEmpty()) return "0";
        char last = t.charAt(t.length() - 1);
        if (last == 'L' || last == 'l') return "0L";
        if (last == 'F' || last == 'f') return "0F";
        if (last == 'D' || last == 'd') return "0D";
        if (t.contains(".") || t.contains("e") || t.contains("E")) return "0F";
        return "0";
    }

    /**
     * 顶层逗号分割参数，返回每个参数在 source 中的绝对 [start, end) 区间。
     */
    private static java.util.List<int[]> splitTopLevelRanges(String s, int from, int to) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        int depth = 0;
        int start = from;
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\'') {
                i = skipString(s, i);
                continue;
            }
            if (c == '(' || c == '{' || c == '<') depth++;
            else if (c == ')' || c == '}' || c == '>') depth--;
            else if (c == ',' && depth == 0) {
                out.add(new int[]{start, i});
                start = i + 1;
            }
        }
        out.add(new int[]{start, to});
        return out;
    }

    /**
     * 判断是否为 Java 数值字面量（如 3F、-2.4F、0、2.5f）。
     */
    private static boolean isNumericJavaLiteral(String s) {
        if (s.isEmpty()) return false;
        return s.matches("-?\\d+\\.?\\d*[fFdD]?") || s.matches("-?\\d+[fFdD]?");
    }

    /**
     * 统计被置空的方法个数：比较前后差异，按方法名计数。
     */
    private static int countShelled(String before, String after) {
        // 简单统计：统计 before 中每行以 "public"/"protected" 开头且出现在 SHELL 名单里的方法声明行
        int cnt = 0;
        for (String line : before.split("\n", -1)) {
            String t = line.trim();
            for (String m : SHELL_ITEM_METHODS) {
                if (t.matches("(?s).*\\b" + java.util.regex.Pattern.quote(m) + "\\s*\\(.*")) {
                    cnt++;
                    break;
                }
            }
        }
        return cnt;
    }

    /**
     * 把源码里常见物品方法的方法体替换为只调 super 的空壳。
     * 逐方法用花括号配对定位方法体，保留签名与参数名，重建为 super 调用。
     * 解析失败返回 null。
     */
    private static String shellItemMethods(String source) {
        try {
            StringBuilder result = new StringBuilder(source.length());
            int n = source.length();
            int i = 0;
            int shelled = 0;
            while (i < n) {
                int lineEnd = source.indexOf('\n', i);
                if (lineEnd < 0) lineEnd = n;
                String line = source.substring(i, lineEnd);
                // 判断该行是否为名单中的物品方法声明
                String methodName = methodNameIfShellItem(line);
                if (methodName == null) {
                    result.append(line);
                    if (lineEnd < n) result.append('\n');
                    i = lineEnd + 1;
                    continue;
                }
                int paren = line.indexOf('(');
                int globalParen = i + paren;
                int closeParen = findMatchingParen(source, globalParen);
                int brace = findMethodBodyBrace(source, globalParen);
                if (closeParen < 0 || brace < 0) {
                    result.append(line);
                    if (lineEnd < n) result.append('\n');
                    i = lineEnd + 1;
                    continue;
                }
                int bodyEnd = findMatchingBrace(source, brace);
                if (bodyEnd < 0) {
                    result.append(line);
                    if (lineEnd < n) result.append('\n');
                    i = lineEnd + 1;
                    continue;
                }
                // 重建方法体：保留签名(行首到 '{')，方法体替换为 super 调用
                java.util.List<String> params = extractParamNames(source, globalParen, closeParen);
                String sigText = source.substring(i, brace);
                boolean isVoid = returnTypeIsVoid(sigText, methodName);
                StringBuilder body = new StringBuilder();
                body.append(sigText).append("{\n");
                body.append("        ");
                if (!isVoid) body.append("return ");
                body.append("super.").append(methodName).append("(");
                if (!params.isEmpty()) body.append(String.join(", ", params));
                body.append(");\n    }");
                result.append(body);
                shelled++;
                int next = bodyEnd + 1;
                if (next < n && source.charAt(next) == '\n') next++;
                i = next;
            }
            if (shelled > 0) return result.toString();
            // 没有匹配到任何可置空的物品方法：返回原源码，让调用方显示"未改动"
            return source;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 若该行是名单中的物品方法声明，返回方法名；否则返回 null。
     */
    private static String methodNameIfShellItem(String line) {
        String t = line.trim();
        if (t.isEmpty() || t.startsWith("//") || t.startsWith("/*") || t.startsWith("*")) return null;
        int paren = line.indexOf('(');
        if (paren < 0) return null;
        String before = line.substring(0, paren).trim();
        if (!isMethodDeclLine(before)) return null;
        // 方法名 = '(' 前最后一个标识符
        int nmEnd = paren;
        while (nmEnd > 0 && Character.isWhitespace(line.charAt(nmEnd - 1))) nmEnd--;
        int nmStart = nmEnd;
        while (nmStart > 0 && Character.isJavaIdentifierPart(line.charAt(nmStart - 1))) nmStart--;
        String name = line.substring(nmStart, nmEnd);
        return SHELL_ITEM_METHODS.contains(name) ? name : null;
    }

    /**
     * 判断一行在 '(' 之前的部分是否像方法声明（不是字段/if/for/while/new）。
     */
    private static boolean isMethodDeclLine(String before) {
        if (before.isEmpty()) return false;
        // 去掉修饰符和注解
        String kw = before.replaceAll("\\b(public|protected|private|static|final|abstract|"
                + "synchronized|native|default|strictfp|transient|volatile)\\b", "").trim();
        String[] toks = kw.split("\\s+");
        if (toks.length < 2) return false;
        String last = toks[toks.length - 1];
        if (!last.matches("[A-Za-z_$][\\w$]*")) return false;
        String[] bad = {"if", "for", "while", "switch", "new", "return", "catch", "synchronized",
                "case", "do", "else", "try", "super", "this", "assert"};
        for (String b : bad) if (last.equals(b)) return false;
        return true;
    }

    /**
     * 判断方法签名(methodName 之前的部分)的返回类型是否为 void。
     */
    private static boolean returnTypeIsVoid(String sigText, String methodName) {
        // 找方法名在签名中的位置，取其前面的返回类型 token
        int idx = sigText.indexOf(methodName);
        if (idx < 0) return false;
        String before = sigText.substring(0, idx).trim();
        if (before.isEmpty()) return false;
        String[] toks = before.split("\\s+");
        String ret = toks[toks.length - 1];
        // 泛型返回类型(如 InteractionResultHolder<ItemStack>)不会是 void；
        // 只有紧邻方法名的那一个 token 恰好是 "void" 才算 void
        return "void".equals(ret);
    }

    /**
     * 找到 '(' 之后匹配的 ')' 位置。
     */
    private static int findMatchingParen(String source, int openParen) {
        int depth = 0;
        for (int i = openParen; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            } else if (c == '"' || c == '\'') {
                i = skipString(source, i);
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                while (i < source.length() && source.charAt(i) != '\n') i++;
            }
        }
        return -1;
    }

    /**
     * 提取参数名列表：从参数列表文本中提取每个参数最后一个 token。
     */
    private static java.util.List<String> extractParamNames(String source, int openParen, int closeParen) {
        java.util.List<String> names = new java.util.ArrayList<>();
        String params = source.substring(openParen + 1, closeParen);
        if (params.trim().isEmpty()) return names;
        // 按逗号分割（忽略泛型内的逗号——简单处理：按顶层的逗号分）
        java.util.List<String> parts = splitTopLevel(args(params));
        for (String p : parts) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            // 去掉 final、注解
            String s = t.replaceAll("\\bfinal\\b", "").replaceAll("@\\w+(\\s*\\([^)]*\\))?", "").trim();
            // 最后一个 token 是参数名（去掉 ... 、[]）
            String[] toks = s.split("\\s+");
            String last = toks[toks.length - 1];
            last = last.replaceAll("\\[\\]$", "").replaceAll("\\.\\.\\.$", "");
            if (last.matches("[A-Za-z_$][\\w$]*")) names.add(last);
        }
        return names;
    }

    private static String args(String params) {
        return params;
    }

    private static java.util.List<String> splitTopLevel(String s) {
        java.util.List<String> out = new java.util.ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ',' && depth == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    /**
     * 找到 '(' 之后的方法体 '{' 位置（跳过可能的 throws/注解）。
     */
    private static int findMethodBodyBrace(String source, int parenPos) {
        int closeParen = findMatchingParen(source, parenPos);
        if (closeParen < 0) return -1;
        // 从 ')' 之后找 '{'
        for (int i = closeParen + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') return i;
            if (c == ';') return -1; // 抽象/接口方法没有方法体
            if (c == '\n' && i > closeParen + 1) {
                // 允许跨行（throws 等），但跳过注释
            }
        }
        return -1;
    }

    /**
     * 找到与方法体 '{' 配对的 '}' 位置。
     */
    private static int findMatchingBrace(String source, int openBrace) {
        int depth = 0;
        for (int i = openBrace; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            } else if (c == '"' || c == '\'') {
                i = skipString(source, i);
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                while (i < source.length() && source.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < source.length() && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) i++;
                i++;
            }
        }
        return -1;
    }

    /**
     * 跳过字符串/字符字面量，返回结束位置（含结束引号）。
     */
    private static int skipString(String source, int i) {
        char quote = source.charAt(i);
        i++;
        for (; i < source.length(); i++) {
            if (source.charAt(i) == '\\') {
                i++;
                continue;
            }
            if (source.charAt(i) == quote) {
                i++;
                break;
            }
            if (source.charAt(i) == '\n' && quote == '\'') break;
        }
        return i - 1;
    }

    private void copyAll() {
        if (disasmLines.isEmpty()) {
            statusMessage = "没有可复制的内容";
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String line : disasmLines) {
            sb.append(line).append('\n');
        }
        Minecraft.getInstance().keyboardHandler.setClipboard(sb.toString());
        statusMessage = "已复制全部 " + disasmLines.size() + " 行到剪贴板";
    }

    // ==================== 反汇编搜索 ====================

    private void toggleSearch() {
        searchVisible = !searchVisible;
        searchInput.setVisible(searchVisible);
        if (searchVisible) {
            searchInput.setFocused(true);
            // 搜索框固定在输入框下方，避免遮挡右侧按钮
            searchInput.setX(10);
            searchInput.setY(34);
        } else {
            classNameInput.setFocused(true);
            searchKeyword = "";
            searchMatchLines.clear();
        }
    }

    private void onSearchChanged(String text) {
        searchKeyword = text;
        searchMatchLines.clear();
        if (text.isEmpty()) return;
        String lower = text.toLowerCase();
        for (int i = 0; i < disasmLines.size(); i++) {
            if (disasmLines.get(i).toLowerCase().contains(lower)) {
                searchMatchLines.add(i);
            }
        }
        // 跳转到第一个匹配
        if (!searchMatchLines.isEmpty()) {
            disasmScrollOffset = searchMatchLines.iterator().next();
            clampDisasmScroll();
        }
    }

    private void jumpToNextSearchMatch() {
        if (searchMatchLines.isEmpty()) return;
        int current = disasmScrollOffset;
        int next = Integer.MAX_VALUE;
        for (int line : searchMatchLines) {
            if (line > current) {
                next = line;
                break;
            }
        }
        if (next == Integer.MAX_VALUE) {
            next = searchMatchLines.iterator().next(); // 循环
        }
        disasmScrollOffset = next;
        clampDisasmScroll();
    }

    // ==================== 字节码加载与反汇编 ====================

    private void loadClassBytecode(String className) {
        selectedClassName = className;
        disasmLines.clear();
        metaLines.clear();
        disasmScrollOffset = 0;
        disasmHorizontalOffset = 0;
        disasmWidthCacheValid = false;
        searchMatchLines.clear();
        currentSourceText = null;
        editMode = false;
        if (editor != null) editor.setFocused(false);
        if (searchInput != null) searchInput.setValue("");

        try {
            Class<?> cls = null;
            ClassLoader[] loaders = {
                    Thread.currentThread().getContextClassLoader(),
                    LOSCore.class.getClassLoader(),
                    ClassLoader.getSystemClassLoader()
            };
            for (ClassLoader cl : loaders) {
                if (cl == null) continue;
                try {
                    cls = Class.forName(className, false, cl);
                    break;
                } catch (ClassNotFoundException ignored) {
                    LOSTrace.swallowed("JavaEditorScreen.loadClassBytecode", ignored);
                }
            }

            byte[] bytes;
            // 优先显示热替换后的新字节码：否则 ClassFileLoadHook 会从 jar 读回原始字节码，
            // 导致热替换"看起来没生效"。
            byte[] hot = LiveCompiler.getHotReloadedBytes(className);
            if (hot != null && hot.length > 0) {
                bytes = hot;
            } else if (cls != null) {
                bytes = ClassBytes.getBytes(cls);
            } else {
                ClassLoader cl = Thread.currentThread().getContextClassLoader();
                if (cl == null) cl = LOSCore.class.getClassLoader();
                bytes = LOSCore.getClassBytes(className, cl);
            }
            // 缓存原类字节（用于热替换时的方法级合并，避免热替换阶段 retransform 干扰 JSNI）
            if (cls != null && hot == null) {
                try {
                    LiveCompiler.cacheOriginalBytes(className, bytes);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("JavaEditorScreen.loadClassBytecode", ignored);
                }
            }

            if (bytes == null || bytes.length == 0) {
                statusMessage = "无法获取字节码: " + className;
                disasmLines.add("无法获取字节码（可能是核心 JDK 类或数组/基本类型）");
                return;
            }

            // 解析类元信息
            parseClassMeta(bytes, className);

            if (decompileMode) {
                decompileClass(className, bytes, cls);
            } else {
                disassembleAsm(className, bytes);
            }

        } catch (Throwable t) {
            statusMessage = "反汇编失败: " + t.getMessage();
            disasmLines.add("错误: " + t.toString());
            for (StackTraceElement e : t.getStackTrace()) {
                disasmLines.add("    at " + e.toString());
            }
        }
    }

    /**
     * ASM 反汇编：将类字节码转换为可读的指令文本。
     */
    private void disassembleAsm(String className, byte[] bytes) {
        statusMessage = "正在反汇编 " + className + " (" + bytes.length + " bytes)...";
        try {
            ClassReader cr = new ClassReader(bytes);
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            Printer printer = new Textifier();
            TraceClassVisitor tcv = new TraceClassVisitor(null, printer, pw);
            cr.accept(tcv, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            pw.flush();

            String[] lines = sw.toString().split("\n");
            for (String line : lines) {
                if (disasmLines.size() >= DISASM_MAX_LINES) {
                    disasmLines.add("... (已截断，超过 " + DISASM_MAX_LINES + " 行)");
                    break;
                }
                disasmLines.add(line);
            }

            statusMessage = "反汇编完成: " + className + " (" + bytes.length + " bytes, " + disasmLines.size() + " 行)";
        } catch (Throwable t) {
            statusMessage = "反汇编失败: " + t.getMessage();
            disasmLines.add("错误: " + t.toString());
        }
    }

    /**
     * Vineflower 反编译：将字节码转换为可读的 Java 源码。
     */
    private void decompileClass(String className, byte[] bytes, Class<?> mainCls) {
        statusMessage = "正在反编译 " + className + " (" + bytes.length + " bytes)...";
        String classPath = className;

        try {
            MemoryResultSaver saver = new MemoryResultSaver();

            // 收集该类及其内部类（$1/$2/...）的字节码，喂给 Vineflower 以便内联匿名类，
            // 否则匿名类会被反编译成非法的 "new 1()"（如 FbItem$1 → new 1()）
            java.util.Map<String, byte[]> allBytes = new java.util.LinkedHashMap<>();
            java.util.List<String> allPaths = new java.util.ArrayList<>();
            allPaths.add(classPath);
            allBytes.put(classPath, bytes);
            // 用真正加载了主类的类加载器来找内部类；Forge 环境上下文加载器可能加载不到 mod 类
            ClassLoader cl = mainCls != null ? mainCls.getClassLoader() : null;
            if (cl == null) cl = Thread.currentThread().getContextClassLoader();
            if (cl == null) cl = LOSCore.class.getClassLoader();
            for (int i = 1; i <= 64; i++) {
                String innerPath = className + "$" + i;
                byte[] ib = null;
                // 1) 优先用主类加载器加载内部类并取字节
                try {
                    Class<?> ic = Class.forName(innerPath, false, cl);
                    ib = ClassBytes.getBytes(ic);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("JavaEditorScreen.decompileClass", ignored);
                }
                // 2) 兜底：从主类加载器资源读取原始字节（jar 里的原始字节才可能与主类字节一致）
                if (ib == null || ib.length == 0) {
                    try (InputStream ris = cl.getResourceAsStream(innerPath.replace('.', '/') + ".class")) {
                        if (ris != null) ib = ris.readAllBytes();
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("JavaEditorScreen.decompileClass", ignored);
                    }
                }
                if (ib == null || ib.length == 0) break;
                allPaths.add(innerPath);
                allBytes.put(innerPath, ib);
            }

            // 单个类的内存输入源
            IContextSource source = new IContextSource() {
                @Override
                public String getName() {
                    return className;
                }

                @Override
                public Entries getEntries() {
                    java.util.List<Entry> entries = new java.util.ArrayList<>();
                    for (String p : allPaths) entries.add(Entry.atBase(p));
                    return new Entries(entries, Collections.emptyList(), Collections.emptyList());
                }

                @Override
                public InputStream getInputStream(String path) {
                    byte[] b = null;
                    for (java.util.Map.Entry<String, byte[]> e : allBytes.entrySet()) {
                        String k = e.getKey();
                        String slash = k.replace('.', '/');
                        if (k.equals(path) || slash.equals(path)
                                || (k + ".class").equals(path) || (slash + ".class").equals(path)
                                || (slash + ".java").equals(path)
                                || (path != null && path.replace('/', '.').replaceAll("\\.class$|\\.java$", "").equals(k))) {
                            b = e.getValue();
                            break;
                        }
                    }
                    // 兜底返回主类字节，避免 Vineflower getInputStream 返回 null 导致 NPE
                    return b == null ? new ByteArrayInputStream(bytes) : new ByteArrayInputStream(b);
                }

                @Override
                public IContextSource.IOutputSink createOutputSink(IResultSaver saver) {
                    return new IContextSource.IOutputSink() {
                        @Override
                        public void begin() {
                        }

                        @Override
                        public void acceptClass(String qualifiedName, String fileName, String content, int[] mapping) {
                            saver.saveClassFile(classPath, qualifiedName, fileName, content, mapping);
                        }

                        @Override
                        public void acceptDirectory(String path) {
                        }

                        @Override
                        public void acceptOther(String path) {
                        }

                        @Override
                        public void close() {
                        }
                    };
                }
            };

            Decompiler decompiler = Decompiler.builder()
                    .inputs(source)
                    .output(saver)
                    .option(IFernflowerPreferences.DECOMPILE_GENERIC_SIGNATURES, true)
                    .option(IFernflowerPreferences.REMOVE_SYNTHETIC, true)
                    .option(IFernflowerPreferences.INDENT_STRING, "    ")
                    .build();

            decompiler.decompile();

            String content = null;
            for (Map.Entry<String, String> e : saver.sources.entrySet()) {
                content = e.getValue();
                break;
            }
            if (content == null || content.isEmpty()) {
                statusMessage = "反编译无输出: " + className;
                disasmLines.add("// 反编译未产生输出");
                return;
            }

            // 修复 Vineflower 把匿名类反编译成 "new 1()" 的非法产物
            content = fixNumericAnonymous(content, allBytes);
            // 修复反编译出的裸集合调用（如 "new ArrayList(xxx)"）缺泛型，导致增强 for 报类型不匹配
            content = fixRawCollections(content);
            // 修复 Vineflower 偶发对 super(...) 构造参数丢逗号/丢内部类前缀的畸形产物
            content = fixSuperCtorDefects(content);
            // 反混淆：把 SRG 方法/字段名映射回官方名，便于阅读和编辑
            content = TsrgRemapper.get().deobfuscateSource(content);

            // 记录可编辑源码
            currentSourceText = content;
            if (editor != null) editor.setText(content);
            editMode = false;

            String[] lines = content.split("\n");
            for (String line : lines) {
                if (disasmLines.size() >= DISASM_MAX_LINES) {
                    disasmLines.add("... (已截断，超过 " + DISASM_MAX_LINES + " 行)");
                    break;
                }
                disasmLines.add(line);
            }

            statusMessage = "反编译完成: " + className + " (" + disasmLines.size() + " 行)";
        } catch (Throwable t) {
            statusMessage = "反编译失败: " + t.getMessage();
            disasmLines.add("错误: " + t.toString());
            for (StackTraceElement e : t.getStackTrace()) {
                disasmLines.add("    at " + e.toString());
            }
        }
    }

    /**
     * 修复 Vineflower 把匿名类反编译成 "new 1()" / "import X.1;" 的非法产物。
     * 用内部类字节码单独反编译后内联成合法的匿名类。
     */
    private String fixNumericAnonymous(String content, java.util.Map<String, byte[]> allBytes) {
        try {
            // 1) 去掉形如 "import <pkg>.<Class>.N;" 的非法 import
            content = content.replaceAll("(?m)^import [^;]+\\.\\d+;\\s*\\n", "");

            // 2) 替换 "new N()" / "new N<...>()" 为内联匿名类，并合并匿名类所需的 import
            java.util.Set<String> extraImports = new java.util.LinkedHashSet<>();
            java.util.regex.Pattern p = java.util.regex.Pattern.compile("new\\s+(\\d+)(<[^>]*>)?\\s*\\(\\s*\\)");
            java.util.regex.Matcher m = p.matcher(content);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                int idx = Integer.parseInt(m.group(1));
                String body = extractAnonymousFromBytes(idx, allBytes, extraImports);
                if (body != null) {
                    m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(body));
                } else {
                    m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(0)));
                }
            }
            m.appendTail(sb);
            content = sb.toString();

            // 3) 把匿名类用到的 import 合并进主源码（去重，且不重复已有 import）
            if (!extraImports.isEmpty()) {
                StringBuilder merged = new StringBuilder();
                StringBuilder imports = new StringBuilder();
                for (String imp : extraImports) {
                    if (imp.contains("<") && !imp.endsWith(">")) continue;
                    imports.append("import ").append(imp).append(";\n");
                }
                if (imports.length() > 0) {
                    // 在第一个 import 之后、import 块末尾之前插入
                    int lastImportIdx = content.lastIndexOf("import ");
                    if (lastImportIdx >= 0) {
                        int lineEnd = content.indexOf('\n', lastImportIdx);
                        if (lineEnd < 0) lineEnd = content.length();
                        merged.append(content, 0, lineEnd + 1).append(imports).append(content, lineEnd + 1, content.length());
                    } else {
                        merged.append(imports).append(content);
                    }
                    content = merged.toString();
                }
            }
            return content;
        } catch (Throwable t) {
            System.out.println("[LOS] fixNumericAnonymous failed: " + t);
            return content;
        }
    }

    /**
     * 修复反编译出的裸集合构造调用（如 "new ArrayList(xxx)"）缺泛型参数的问题。
     * Vineflower 常把 MCreator 代码里的集合构造反编译成 raw type，导致后续
     * "for (Entity e : new ArrayList(...))" 报 "cannot convert from Object to Entity"。
     * 给常见集合在 new 调用处补上 diamond operator "<>"（不改变语义）。
     */
    private static String fixRawCollections(String content) {
        if (content == null || content.isEmpty()) return content;
        try {
            // 匹配 new ArrayList( / new HashMap( / new HashSet( ... 等（后面紧跟 (，说明是裸构造）
            final String[] names = {
                    "ArrayList", "LinkedList", "HashMap", "LinkedHashMap", "HashSet",
                    "LinkedHashSet", "TreeMap", "TreeSet", "Vector", "Stack", "ArrayDeque"
            };
            StringBuilder sb = null;
            for (String name : names) {
                java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                        "\\bnew\\s+" + name + "\\s*\\(");
                java.util.regex.Matcher m = p.matcher(content);
                boolean changed = false;
                StringBuilder tmp = new StringBuilder(content.length());
                while (m.find()) {
                    m.appendReplacement(tmp, java.util.regex.Matcher.quoteReplacement("new " + name + "<>("));
                    changed = true;
                }
                if (changed) {
                    m.appendTail(tmp);
                    content = tmp.toString();
                }
            }
            return content;
        } catch (Throwable t) {
            return content;
        }
    }

    /**
     * 修复 Vineflower 偶发对 super(...) 构造调用产生的畸形源码：
     * 1) 数字参数与后面的 new 之间丢逗号（如 "0F new Properties()"）
     * 2) 内部类前缀丢失（如 "new Properties()" 应为 "new Item.Properties()"）
     * 只作用于 super( 参数区间内，补逗号 + 补齐 Item 前缀，避免整段因数错误。
     */
    private static String fixSuperCtorDefects(String content) {
        if (content == null || content.isEmpty()) return content;
        try {
            StringBuilder sb = new StringBuilder(content);
            java.util.List<int[]> ranges = new java.util.ArrayList<>();
            int idx = 0;
            while (true) {
                int sp = content.indexOf("super(", idx);
                if (sp < 0) break;
                int open = sp + 6;
                int close = findMatchingParen(content, open);
                if (close < 0) {
                    idx = sp + 6;
                    continue;
                }
                ranges.add(new int[]{open + 1, close});
                idx = close + 1;
            }
            // 从后往前替换，避免位置偏移
            for (int i = ranges.size() - 1; i >= 0; i--) {
                int[] r = ranges.get(i);
                String params = content.substring(r[0], r[1]);
                String fixed = params
                        // 数字(含负数) 与 new/类型 之间缺逗号
                        .replaceAll("(-?\\d+(?:\\.\\d+)?[fFdDlL]?)\\s+(new\\s+[A-Za-z_$])", "$1, $2")
                        // super 构造里的 new Properties( 补齐 Item 前缀
                        .replaceAll("\\bnew\\s+Properties\\s*\\(", "new Item.Properties(");
                if (!fixed.equals(params)) {
                    sb.replace(r[0], r[1], fixed);
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return content;
        }
    }

    /**
     * 从内部类字节码反编译出可内联的匿名类表达式，失败返回 null。同时收集其 import。
     */
    private String extractAnonymousFromBytes(int idx, java.util.Map<String, byte[]> allBytes,
                                             java.util.Set<String> extraImports) {
        String key = null;
        byte[] bytes = null;
        for (java.util.Map.Entry<String, byte[]> e : allBytes.entrySet()) {
            if (e.getKey().matches(".*\\$" + idx + "$")) {
                key = e.getKey();
                bytes = e.getValue();
                break;
            }
        }
        if (bytes == null) return null;
        try {
            String src = decompileSingleClass(bytes, key);
            if (src == null) return null;
            // 收集该匿名类的 import（去掉已 import 的 java.lang 和数字类）
            java.util.regex.Matcher im = java.util.regex.Pattern.compile("(?m)^import\\s+([^;]+);\\s*$").matcher(src);
            while (im.find()) {
                String imp = im.group(1).trim();
                if (!imp.startsWith("java.lang.") && !imp.matches(".*\\.\\d+$")) extraImports.add(imp);
            }
            // 找到类声明行 "class 1 implements X {" / "class FbItem$1 implements X {" 等
            java.util.regex.Matcher cm = java.util.regex.Pattern
                    .compile("(?:class|interface)\\s+[A-Za-z0-9_$]+\\s+(?:extends|implements)\\s+([A-Za-z0-9_.]+)\\s*\\{")
                    .matcher(src);
            if (!cm.find()) return null;
            String superType = cm.group(1);
            int braceStart = src.indexOf('{', cm.start());
            int braceEnd = src.lastIndexOf('}');
            if (braceStart < 0 || braceEnd <= braceStart) return null;
            String innerBody = src.substring(braceStart + 1, braceEnd);
            return "new " + superType + "() {" + innerBody + "}";
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 用 Vineflower 反编译单个字节码类，返回源码。
     */
    private String decompileSingleClass(byte[] bytes, String qname) {
        try {
            MemoryResultSaver saver = new MemoryResultSaver();
            String path = qname;
            IContextSource source = new IContextSource() {
                @Override
                public String getName() {
                    return path;
                }

                @Override
                public Entries getEntries() {
                    return new Entries(Collections.singletonList(Entry.atBase(path)), Collections.emptyList(), Collections.emptyList());
                }

                @Override
                public InputStream getInputStream(String p) {
                    return new ByteArrayInputStream(bytes);
                }

                @Override
                public IContextSource.IOutputSink createOutputSink(IResultSaver saver) {
                    return new IContextSource.IOutputSink() {
                        @Override
                        public void begin() {
                        }

                        @Override
                        public void acceptClass(String q, String f, String c, int[] m) {
                            saver.saveClassFile(path, q, f, c, m);
                        }

                        @Override
                        public void acceptDirectory(String p) {
                        }

                        @Override
                        public void acceptOther(String p) {
                        }

                        @Override
                        public void close() {
                        }
                    };
                }
            };
            Decompiler decompiler = Decompiler.builder()
                    .inputs(source).output(saver)
                    .option(IFernflowerPreferences.DECOMPILE_GENERIC_SIGNATURES, true)
                    .option(IFernflowerPreferences.REMOVE_SYNTHETIC, true)
                    .option(IFernflowerPreferences.INDENT_STRING, "    ")
                    .build();
            decompiler.decompile();
            for (String c : saver.sources.values()) return c;
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 将 Vineflower 输出保存到内存的简化 IResultSaver 实现。
     */
    private static class MemoryResultSaver implements IResultSaver {
        final Map<String, String> sources = new HashMap<>();

        @Override
        public void saveFolder(String path) {
        }

        @Override
        public void copyFile(String oldPath, String newPath, String entryName) {
        }

        @Override
        public void saveClassFile(String path, String qualifiedName, String entryName, String content, int[] mapping) {
            sources.put(qualifiedName, content);
        }

        @Override
        public void createArchive(String path, String archiveName, Manifest manifest) {
        }

        @Override
        public void saveDirEntry(String path, String archiveName, String entryName) {
        }

        @Override
        public void copyEntry(String path, String archiveName, String entryName, String css) {
        }

        @Override
        public void saveClassEntry(String path, String archiveName, String qualifiedName, String entryName, String content) {
            sources.put(qualifiedName, content);
        }

        @Override
        public void closeArchive(String path, String archiveName) {
        }
    }

    /**
     * 解析类元信息：父类、接口、字段数、方法数、access flags、版本。
     */
    private void parseClassMeta(byte[] bytes, String className) {
        try {
            ClassReader cr = new ClassReader(bytes);
            ClassNode cn = new ClassNode();
            cr.accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            metaLines.add("类: " + className);
            metaLines.add("父类: " + (cn.superName != null ? cn.superName.replace('/', '.') : "无"));
            if (cn.interfaces != null && !cn.interfaces.isEmpty()) {
                StringBuilder sb = new StringBuilder("接口: ");
                for (int i = 0; i < cn.interfaces.size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(cn.interfaces.get(i).replace('/', '.'));
                }
                metaLines.add(sb.toString());
            }
            int fieldCount = cn.fields != null ? cn.fields.size() : 0;
            int methodCount = cn.methods != null ? cn.methods.size() : 0;
            metaLines.add("字段: " + fieldCount + "  方法: " + methodCount
                    + "  access: 0x" + Integer.toHexString(cn.access)
                    + "  版本: " + cn.version);
        } catch (Throwable t) {
            metaLines.add("元信息解析失败: " + t.getMessage());
        }
    }

    // ==================== 渲染 ====================

    @Override
    public void render(@NotNull GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        // 半透明背景
        gg.fill(0, 0, this.width, this.height, 0xC0000000);
        Font font = Minecraft.getInstance().font;

        // 顶部输入区背景
        gg.fill(0, 0, this.width, TOP_HEIGHT, 0x80000000);

        // 绘制输入框和按钮
        classNameInput.render(gg, mouseX, mouseY, partialTick);
        if (searchVisible) {
            searchInput.render(gg, mouseX, mouseY, partialTick);
        }
        super.render(gg, mouseX, mouseY, partialTick);

        // 状态消息（显示在底部，避免与搜索框/列表重叠）
        gg.drawString(font, statusMessage, 10, this.height - 12, COLOR_DIM);

        // ==================== 左侧类列表 ====================
        int listX = 10;
        int listY = TOP_HEIGHT + 16;
        int listHeight = this.height - listY - 10;
        int listVisibleLines = listHeight / LINE_HEIGHT;

        drawPanelBackground(gg, listX - 2, listY - 2, leftPanelWidth, listHeight);
        gg.drawString(font, "已加载类 (" + filteredClassNames.size() + ")", listX, listY - 11, COLOR_LABEL);

        // 虚拟滚动：只渲染可见行
        gg.enableScissor(listX, listY, listX + leftPanelWidth, listY + listHeight);
        int drawY = listY;
        int endIndex = Math.min(filteredClassNames.size(), listScrollOffset + listVisibleLines + 2);
        for (int i = listScrollOffset; i < endIndex && drawY < listY + listHeight; i++) {
            String name = filteredClassNames.get(i);
            boolean selected = name.equals(selectedClassName);
            boolean hovered = mouseX >= listX && mouseX < listX + leftPanelWidth
                    && mouseY >= drawY && mouseY < drawY + LINE_HEIGHT;
            // 选中/悬停背景
            if (selected) {
                gg.fill(listX, drawY, listX + leftPanelWidth - 2, drawY + LINE_HEIGHT, 0x40FFFF00);
            } else if (hovered) {
                gg.fill(listX, drawY, listX + leftPanelWidth - 2, drawY + LINE_HEIGHT, 0x30FFFFFF);
            }
            // 完整类名显示，截断到列表宽度
            String displayName = name;
            int maxW = leftPanelWidth - 6;
            if (font.width(name) > maxW) {
                displayName = truncateWithEllipsis(font, name, maxW);
            }
            int textColor = selected ? COLOR_SELECTED : (hovered ? 0xFFFFFFFF : COLOR_NORMAL);
            gg.drawString(font, displayName, listX + 2, drawY, textColor);
            drawY += LINE_HEIGHT;
        }
        gg.disableScissor();

        // 左侧滚动条
        drawScrollBar(gg, listX + leftPanelWidth - 4, listY, 2, listHeight,
                filteredClassNames.size(), listVisibleLines, listScrollOffset);

        // 可拖拽分隔条
        int splitterX = listX + leftPanelWidth;
        boolean splitterHovered = mouseX >= splitterX - SPLITTER_HIT && mouseX <= splitterX + SPLITTER_HIT
                && mouseY >= listY && mouseY <= listY + listHeight;
        gg.fill(splitterX - 1, listY, splitterX + 1, listY + listHeight,
                splitterHovered || draggingSplitter ? 0xFFFFFF00 : 0x33FFFFFF);

        // ==================== 右侧：反汇编区 ====================
        int rightX = listX + leftPanelWidth + 10;
        int rightY = listY;
        int rightWidth = this.width - rightX - 10;

        // ==================== 反汇编/源码区 ====================
        int disasmHeight = this.height - rightY - 10;
        int disasmVisibleLines = disasmHeight / LINE_HEIGHT;

        drawPanelBackground(gg, rightX - 2, rightY - 2, rightWidth, disasmHeight);
        String title = selectedClassName != null ? selectedClassName : "未选择类";
        title = (decompileMode ? "[源码] " : "[反汇编] ") + title;
        if (editMode) title += "  [编辑中]";
        if (searchVisible && !searchKeyword.isEmpty()) {
            title += "  [搜索: " + searchKeyword + " → " + searchMatchLines.size() + " 匹配]";
        }
        gg.drawString(font, title, rightX, rightY - 11, COLOR_LABEL);

        // 编辑模式：渲染可编辑源码编辑器
        if (editMode && editor != null) {
            editor.setBounds(rightX, rightY, rightWidth, disasmHeight);
            editor.render(gg);
            return; // 编辑模式下不绘制只读反汇编
        }

        // 缓存最大行宽
        if (!disasmWidthCacheValid) {
            cachedMaxDisasmWidth = 0;
            for (String line : disasmLines) {
                int w = font.width(line);
                if (w > cachedMaxDisasmWidth) cachedMaxDisasmWidth = w;
            }
            disasmWidthCacheValid = true;
        }

        // 反汇编文本（语法高亮 + 水平滚动）
        gg.enableScissor(rightX, rightY, rightX + rightWidth, rightY + disasmHeight);
        int dY = rightY;
        int endDisasm = Math.min(disasmLines.size(), disasmScrollOffset + disasmVisibleLines + 2);
        for (int i = disasmScrollOffset; i < endDisasm && dY < rightY + disasmHeight; i++) {
            String line = disasmLines.get(i);
            boolean isMatch = searchMatchLines.contains(i);
            // 搜索匹配行背景
            if (isMatch) {
                gg.fill(rightX, dY, rightX + rightWidth - 2, dY + LINE_HEIGHT, 0x50FFFF00);
            }
            // 语法高亮绘制（支持水平偏移）
            drawHighlightedLine(gg, font, line, rightX + 2 - disasmHorizontalOffset, dY, rightWidth - 6 + disasmHorizontalOffset);
            dY += LINE_HEIGHT;
        }
        gg.disableScissor();

        // 右侧滚动条（垂直）
        drawScrollBar(gg, rightX + rightWidth - 4, rightY, 2, disasmHeight,
                disasmLines.size(), disasmVisibleLines, disasmScrollOffset);

        // 水平滚动指示器
        int maxHScroll = Math.max(0, cachedMaxDisasmWidth - (rightWidth - 6));
        if (maxHScroll > 0) {
            int hBarWidth = Math.max(30, rightWidth * rightWidth / (rightWidth + maxHScroll));
            int hBarX = rightX + (rightWidth - hBarWidth) * disasmHorizontalOffset / Math.max(1, maxHScroll);
            gg.fill(hBarX, rightY + disasmHeight - 2, hBarX + hBarWidth, rightY + disasmHeight, 0xFF808080);
        }
    }

    // ==================== 语法高亮绘制 ====================

    /**
     * 分词高亮绘制单行反汇编文本。
     * 按规则着色：指令关键字、字符串、数字、类引用、标签、注释。
     */
    private void drawHighlightedLine(GuiGraphics gg, Font font, String line, int x, int y, int maxWidth) {
        if (line.isEmpty()) return;
        // 行首缩进
        int leading = 0;
        while (leading < line.length() && line.charAt(leading) == ' ') leading++;
        int curX = x;

        // 行号前缀（如 "  10: "）
        int colonIdx = line.indexOf(':', leading);
        if (colonIdx > 0 && colonIdx < leading + 10) {
            String prefix = line.substring(0, colonIdx + 1);
            // 检查是否是行号（数字）
            String numPart = line.substring(leading, colonIdx).trim();
            if (numPart.matches("\\d+")) {
                gg.drawString(font, prefix, curX, y, COLOR_NUMBER);
                curX += font.width(prefix);
                leading = colonIdx + 1;
                // 跳过冒号后的空格
                while (leading < line.length() && line.charAt(leading) == ' ') {
                    gg.drawString(font, " ", curX, y, COLOR_DEFAULT);
                    curX += font.width(" ");
                    leading++;
                }
            }
        }

        // 按空格分割剩余部分，逐 token 着色
        int pos = leading;
        while (pos < line.length()) {
            // 跳过空格
            if (line.charAt(pos) == ' ') {
                gg.drawString(font, " ", curX, y, COLOR_DEFAULT);
                curX += font.width(" ");
                pos++;
                continue;
            }

            // 提取下一个 token
            int tokenStart = pos;
            while (pos < line.length() && line.charAt(pos) != ' ') pos++;
            String token = line.substring(tokenStart, pos);

            int color = getTokenColor(line, token, tokenStart);
            gg.drawString(font, token, curX, y, color);
            curX += font.width(token);
        }
    }

    /**
     * 判断 token 的颜色。
     */
    private int getTokenColor(String line, String token, int pos) {
        // 注释
        if (token.startsWith("//")) return COLOR_COMMENT;
        // 字符串
        if (token.startsWith("\"") || token.startsWith("'")) return COLOR_STRING;
        // 类引用 Lcom/...;
        if (token.startsWith("L") && token.endsWith(";") && token.contains("/")) return COLOR_CLASSREF;
        // 标签定义（行首 LABEL:）
        if (token.endsWith(":") && pos < 20 && token.matches("[A-Za-z0-9_]+:")) return COLOR_LABEL;
        // 数字
        if (token.matches("-?\\d+(\\.\\d+)?[fFdDlL]?")) return COLOR_NUMBER;
        // 0x 开头的十六进制
        if (token.matches("0x[0-9a-fA-F]+")) return COLOR_NUMBER;
        // ASM 指令（全大写，可能带 _）
        if (token.matches("[A-Z][A-Z0-9_]+") && isOpcode(token)) return COLOR_OPCODE;
        // 关键字
        if (isKeyword(token)) return COLOR_KEYWORD;
        return COLOR_DEFAULT;
    }

    private static final Set<String> KNOWN_OPCODES = new HashSet<>();

    static {
        // 常见 ASM 指令
        String[] ops = {
                "ALOAD", "ASTORE", "ILOAD", "ISTORE", "LLOAD", "LSTORE", "FLOAD", "FSTORE", "DLOAD", "DSTORE",
                "IADD", "LADD", "FADD", "DADD", "ISUB", "LSUB", "FSUB", "DSUB",
                "IMUL", "LMUL", "FMUL", "DMUL", "IDIV", "LDIV", "FDIV", "DDIV",
                "IREM", "LREM", "FREM", "DREM", "INEG", "LNEG", "FNEG", "DNEG",
                "ISHL", "LSHL", "ISHR", "LSHR", "IUSHR", "LUSHR", "IAND", "LAND", "IOR", "LOR", "IXOR", "LXOR",
                "IINC", "I2L", "I2F", "I2D", "L2I", "L2F", "L2D", "F2I", "F2L", "F2D", "D2I", "D2L", "D2F",
                "I2B", "I2C", "I2S", "LCMP", "FCMPL", "FCMPG", "DCMPL", "DCMPG",
                "IFEQ", "IFNE", "IFLT", "IFGE", "IFGT", "IFLE", "IF_ICMPEQ", "IF_ICMPNE", "IF_ICMPLT",
                "IF_ICMPGE", "IF_ICMPGT", "IF_ICMPLE", "IF_ACMPEQ", "IF_ACMPNE", "GOTO", "JSR", "RET",
                "TABLESWITCH", "LOOKUPSWITCH", "IRETURN", "LRETURN", "FRETURN", "DRETURN", "ARETURN", "RETURN",
                "GETSTATIC", "PUTSTATIC", "GETFIELD", "PUTFIELD", "INVOKEVIRTUAL", "INVOKESPECIAL",
                "INVOKESTATIC", "INVOKEINTERFACE", "INVOKEDYNAMIC", "NEW", "NEWARRAY", "ANEWARRAY",
                "ARRAYLENGTH", "ATHROW", "CHECKCAST", "INSTANCEOF", "MONITORENTER", "MONITOREXIT",
                "MULTIANEWARRAY", "IFNULL", "IFNONNULL", "GOTO_W", "JSR_W", "BREAKPOINT", "IMPDEP1", "IMPDEP2",
                "NOP", "ACONST_NULL", "ICONST_M1", "ICONST_0", "ICONST_1", "ICONST_2", "ICONST_3", "ICONST_4",
                "ICONST_5", "LCONST_0", "LCONST_1", "FCONST_0", "FCONST_1", "FCONST_2", "DCONST_0", "DCONST_1",
                "BIPUSH", "SIPUSH", "LDC", "POP", "POP2", "DUP", "DUP_X1", "DUP_X2", "DUP2", "DUP2_X1", "DUP2_X2", "SWAP",
                "INVOKE", "GET", "PUT", "FIELD", "STATIC", "SPECIAL", "INTERFACE", "DYNAMIC",
                "TRYCATCHBLOCK", "LOCALVARIABLE", "LINENUMBER", "FRAME", "MAX", "MAXSTACK", "MAXLOCALS",
                "CLASS", "SUPER", "INTERFACES", "FIELD", "METHOD", "CODE", "EXCEPTION", "THROWS", "SIGNATURE",
                "SOURCE", "DEPRECATED", "INNERCLASS", "LINE"
        };
        for (String op : ops) KNOWN_OPCODES.add(op);
    }

    private boolean isOpcode(String token) {
        return KNOWN_OPCODES.contains(token);
    }

    private boolean isKeyword(String token) {
        switch (token) {
            case "public":
            case "private":
            case "protected":
            case "static":
            case "final":
            case "abstract":
            case "interface":
            case "class":
            case "enum":
            case "synchronized":
            case "volatile":
            case "transient":
            case "native":
            case "strictfp":
            case "throws":
                return true;
            default:
                return false;
        }
    }

    // ==================== 辅助绘制方法 ====================

    private void drawPanelBackground(GuiGraphics gg, int x, int y, int w, int h) {
        gg.fill(x, y, x + w, y + h, 0x60000000);
        // 边框
        gg.fill(x, y, x + w, y + 1, 0xFF404040);
        gg.fill(x, y + h - 1, x + w, y + h, 0xFF404040);
        gg.fill(x, y, x + 1, y + h, 0xFF404040);
        gg.fill(x + w - 1, y, x + w, y + h, 0xFF404040);
    }

    private void drawScrollBar(GuiGraphics gg, int x, int y, int w, int h, int total, int visible, int offset) {
        if (total <= visible) return;
        int barH = Math.max(20, h * visible / total);
        int barY = y + (h - barH) * offset / Math.max(1, total - visible);
        gg.fill(x, barY, x + w, barY + barH, 0xFF808080);
    }

    private String truncateWithEllipsis(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        String ellipsis = "...";
        int ellipsisW = font.width(ellipsis);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if (font.width(sb.toString() + text.charAt(i)) > maxWidth - ellipsisW) break;
            sb.append(text.charAt(i));
        }
        return sb.toString() + ellipsis;
    }

    // ==================== 鼠标交互 ====================

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (classNameInput.mouseClicked(mouseX, mouseY, button)) {
            editor.setFocused(false);
            return true;
        }
        if (searchVisible && searchInput.mouseClicked(mouseX, mouseY, button)) {
            editor.setFocused(false);
            return true;
        }

        // 编辑模式：优先把点击交给编辑器
        if (editMode && editor != null) {
            if (editor.isMouseOver(mouseX, mouseY)) {
                editor.setFocused(true);
                editor.mouseClicked(mouseX, mouseY, button);
                return true;
            } else {
                editor.setFocused(false);
            }
        }

        int listX = 10;
        int listY = TOP_HEIGHT + 16;
        int listHeight = this.height - listY - 10;
        int listVisibleLines = listHeight / LINE_HEIGHT;

        int rightX = listX + leftPanelWidth + 10;
        int rightY = listY;
        int rightWidth = this.width - rightX - 10;
        int disasmHeight = this.height - rightY - 10;
        int disasmVisibleLines = disasmHeight / LINE_HEIGHT;

        // 分隔条点击：开始拖拽面板宽度（只命中边界右侧，避免与左侧滚动条重叠冲突）
        int splitterX = listX + leftPanelWidth;
        if (button == 0 && mouseX >= splitterX && mouseX <= splitterX + SPLITTER_HIT
                && mouseY >= listY && mouseY <= listY + listHeight) {
            draggingSplitter = true;
            splitterDragStartX = mouseX;
            splitterStartWidth = leftPanelWidth;
            return true;
        }

        // 左侧类列表滚动条：点击即开始拖拽
        if (button == 0 && filteredClassNames.size() > listVisibleLines
                && mouseX >= listX + leftPanelWidth - 6 && mouseX <= listX + leftPanelWidth
                && mouseY >= listY && mouseY <= listY + listHeight) {
            dragScrollbar = 1;
            updateDragScrollbar(mouseY, mouseX);
            return true;
        }

        // 右侧反汇编垂直滚动条
        if (button == 0 && disasmLines.size() > disasmVisibleLines
                && mouseX >= rightX + rightWidth - 6 && mouseX <= rightX + rightWidth
                && mouseY >= rightY && mouseY <= rightY + disasmHeight) {
            dragScrollbar = 2;
            updateDragScrollbar(mouseY, mouseX);
            return true;
        }

        // 右侧反汇编水平滚动条
        int maxHScroll = Math.max(0, cachedMaxDisasmWidth - (rightWidth - 6));
        if (button == 0 && maxHScroll > 0
                && mouseY >= rightY + disasmHeight - 6 && mouseY <= rightY + disasmHeight
                && mouseX >= rightX && mouseX <= rightX + rightWidth) {
            dragScrollbar = 3;
            updateDragScrollbar(mouseY, mouseX);
            return true;
        }

        // 左侧类列表点击/右键
        if (mouseX >= listX && mouseX < listX + leftPanelWidth && mouseY >= listY && mouseY < listY + listHeight) {
            int clickedLine = (int) ((mouseY - listY) / LINE_HEIGHT) + listScrollOffset;
            if (clickedLine >= 0 && clickedLine < filteredClassNames.size()) {
                String name = filteredClassNames.get(clickedLine);
                if (button == 0) {
                    // 左键：加载字节码
                    classNameInput.setValue(name);
                    loadClassBytecode(name);
                } else if (button == 1) {
                    // 右键：复制类名
                    Minecraft.getInstance().keyboardHandler.setClipboard(name);
                    statusMessage = "已复制: " + name;
                }
            }
            return true;
        }

        // 右侧反汇编区右键复制整行
        if (button == 1 && mouseX >= rightX && mouseX < rightX + rightWidth
                && mouseY >= rightY && mouseY < rightY + disasmHeight) {
            int clickedLine = (int) ((mouseY - rightY) / LINE_HEIGHT) + disasmScrollOffset;
            if (clickedLine >= 0 && clickedLine < disasmLines.size()) {
                Minecraft.getInstance().keyboardHandler.setClipboard(disasmLines.get(clickedLine));
                statusMessage = "已复制第 " + clickedLine + " 行";
            }
            return true;
        }

        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        // 编辑模式：把拖拽交给编辑器（框选）
        if (editMode && editor != null && editor.isDragging()) {
            return editor.mouseDragged(mouseX, mouseY);
        }
        if (draggingSplitter) {
            int delta = (int) (mouseX - splitterDragStartX);
            int newWidth = splitterStartWidth + delta;
            int maxLeft = Math.max(SPLITTER_MIN_WIDTH, this.width - 320);
            leftPanelWidth = Math.max(SPLITTER_MIN_WIDTH, Math.min(maxLeft, newWidth));
            return true;
        }
        if (dragScrollbar != 0) {
            updateDragScrollbar(mouseY, mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (editor != null) editor.mouseReleased(mouseX, mouseY);
        dragScrollbar = 0; // 释放鼠标时结束拖拽
        draggingSplitter = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    /**
     * 根据鼠标位置更新当前拖拽的滚动条偏移
     */
    private void updateDragScrollbar(double mouseY, double mouseX) {
        int listX = 10;
        int listY = TOP_HEIGHT + 16;
        int listHeight = this.height - listY - 10;
        int listVisibleLines = listHeight / LINE_HEIGHT;

        int rightX = listX + leftPanelWidth + 10;
        int rightY = listY;
        int rightWidth = this.width - rightX - 10;
        int disasmHeight = this.height - rightY - 10;
        int disasmVisibleLines = disasmHeight / LINE_HEIGHT;

        if (dragScrollbar == 1) {
            // 左侧类列表
            int maxScroll = Math.max(0, filteredClassNames.size() - listVisibleLines);
            int barH = Math.max(20, listHeight * listVisibleLines / filteredClassNames.size());
            double ratio = (mouseY - listY - barH / 2.0) / Math.max(1, listHeight - barH);
            listScrollOffset = (int) Math.round(ratio * maxScroll);
            listScrollOffset = Math.max(0, Math.min(maxScroll, listScrollOffset));
        } else if (dragScrollbar == 2) {
            // 右侧反汇编垂直
            int maxScroll = Math.max(0, disasmLines.size() - disasmVisibleLines);
            int barH = Math.max(20, disasmHeight * disasmVisibleLines / disasmLines.size());
            double ratio = (mouseY - rightY - barH / 2.0) / Math.max(1, disasmHeight - barH);
            disasmScrollOffset = (int) Math.round(ratio * maxScroll);
            disasmScrollOffset = Math.max(0, Math.min(maxScroll, disasmScrollOffset));
        } else if (dragScrollbar == 3) {
            // 右侧反汇编水平
            int maxHScroll = Math.max(0, cachedMaxDisasmWidth - (rightWidth - 6));
            int hBarWidth = Math.max(30, rightWidth * rightWidth / (rightWidth + maxHScroll));
            double ratio = (mouseX - rightX - hBarWidth / 2.0) / Math.max(1, rightWidth - hBarWidth);
            disasmHorizontalOffset = (int) Math.round(ratio * maxHScroll);
            disasmHorizontalOffset = Math.max(0, Math.min(maxHScroll, disasmHorizontalOffset));
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        // 编辑模式：滚轮交给编辑器
        if (editMode && editor != null && editor.isMouseOver(mouseX, mouseY)) {
            return editor.mouseScrolled(mouseX, mouseY, delta);
        }
        int listX = 10;
        int listY = TOP_HEIGHT + 16;
        int listHeight = this.height - listY - 10;
        int listVisibleLines = listHeight / LINE_HEIGHT;

        // 左侧类列表滚动
        if (mouseX >= listX && mouseX < listX + leftPanelWidth && mouseY >= listY && mouseY < listY + listHeight) {
            int maxScroll = Math.max(0, filteredClassNames.size() - listVisibleLines);
            listScrollOffset = Math.max(0, Math.min(maxScroll, listScrollOffset - (int) delta * 5));
            return true;
        }

        // 右侧反汇编滚动
        int rightX = listX + leftPanelWidth + 10;
        int rightY = listY;
        int rightWidth = this.width - rightX - 10;
        int disasmHeight = this.height - rightY - 10;
        int disasmVisibleLines = disasmHeight / LINE_HEIGHT;

        if (mouseX >= rightX && mouseX < rightX + rightWidth && mouseY >= rightY && mouseY < rightY + disasmHeight) {
            // Shift + 滚轮 = 水平滚动
            if (hasShiftDown()) {
                int maxHScroll = Math.max(0, cachedMaxDisasmWidth - (rightWidth - 6));
                disasmHorizontalOffset = Math.max(0, Math.min(maxHScroll, disasmHorizontalOffset + (int) delta * 20));
            } else {
                disasmScrollOffset = Math.max(0, Math.min(
                        Math.max(0, disasmLines.size() - disasmVisibleLines),
                        disasmScrollOffset - (int) delta * 5));
            }
            return true;
        }

        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    private void clampDisasmScroll() {
        int rightX = 10 + leftPanelWidth + 10;
        int rightY = TOP_HEIGHT + 16;
        int disasmHeight = this.height - rightY - 10;
        int disasmVisibleLines = disasmHeight / LINE_HEIGHT;
        disasmScrollOffset = Math.max(0, Math.min(
                Math.max(0, disasmLines.size() - disasmVisibleLines), disasmScrollOffset));
    }

    // ==================== 键盘交互 ====================

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // 编辑模式：优先交给编辑器（Ctrl+F 在编辑模式下不应触发搜索，而是全选/其他）
        if (editMode && editor != null && editor.isFocused()) {
            if (editor.keyPressed(keyCode, scanCode, modifiers)) return true;
            // ESC 退出编辑
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                toggleEditMode();
                return true;
            }
            return true;
        }
        // Ctrl+F 打开搜索
        if (hasControlDown() && keyCode == GLFW.GLFW_KEY_F) {
            if (!searchVisible) toggleSearch();
            return true;
        }
        // F3 / Enter 跳转下一个搜索匹配
        if (keyCode == GLFW.GLFW_KEY_F3 || (searchVisible && keyCode == GLFW.GLFW_KEY_ENTER && searchInput.isFocused())) {
            jumpToNextSearchMatch();
            return true;
        }
        // 搜索框激活时，ESC 关闭搜索
        if (searchVisible && keyCode == GLFW.GLFW_KEY_ESCAPE && searchInput.isFocused()) {
            toggleSearch();
            return true;
        }
        // 搜索框处理输入
        if (searchVisible && searchInput.keyPressed(keyCode, scanCode, modifiers)) return true;
        // 类名输入框处理输入
        if (classNameInput.keyPressed(keyCode, scanCode, modifiers)) return true;
        // Enter 查询
        if (keyCode == GLFW.GLFW_KEY_ENTER && classNameInput.isFocused()) {
            queryClass();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (editMode && editor != null && editor.isFocused()) {
            return editor.charTyped(codePoint, modifiers);
        }
        return super.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
