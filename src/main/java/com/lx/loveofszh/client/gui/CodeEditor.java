package com.lx.loveofszh.client.gui;

import com.lx.loveofszh.entity.nineonewither.client.font;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * 简易多行代码编辑器组件，用于 JavaEditor 的源码在线编辑。
 *
 * <p>支持：光标移动（方向键/Home/End/PageUp/PageDown）、文本插入（普通字符/回车/退格/删除）、
 * 点击定位光标、Ctrl+A 全选、Ctrl+X/C/V 剪贴板、Ctrl+Z 撤销、自动跟随光标滚动。
 * 渲染为纯文本，不启用语法高亮以保证编辑时字符位置稳定。
 */
public class CodeEditor {

    // 渲染/配色
    private static final int COLOR_TEXT = 0xFFDDDDDD;
    private static final int COLOR_CURSOR = 0xFFFFFFFF;
    private static final int COLOR_SELECTION = 0x40FFFF00;
    private static final int LINE_HEIGHT = 9;

    // 组件区域
    private int x, y, width, height;
    private final Font font;

    // 文档：行列表
    private final List<StringBuilder> lines = new ArrayList<>();
    // 光标
    private int cursorLine = 0;
    private int cursorCol = 0;
    // 选择锚点（-1 表示无选择）
    private int selAnchorLine = -1;
    private int selAnchorCol = -1;
    // 垂直水平滚动偏移
    private int scrollLine = 0;
    private int scrollPixel = 0;
    // 光标是否可见（闪烁）
    private long lastCursorToggle = 0;
    private boolean cursorVisible = true;
    // 焦点
    private boolean focused = false;
    // 拖拽选择状态
    private boolean dragging = false;
    private long lastClickTime = 0;
    private int lastClickX = 0;
    private int lastClickY = 0;
    // 撤销栈
    private final java.util.ArrayDeque<String> undoStack = new java.util.ArrayDeque<>();

    public CodeEditor(Font font) {
        this.font = font;
        lines.add(new StringBuilder());
    }

    public void setBounds(int x, int y, int width, int height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
    }

    public void setFocused(boolean focused) {
        this.focused = focused;
    }

    public boolean isFocused() {
        return focused;
    }

    public boolean isMouseOver(double mouseX, double mouseY) {
        return mouseX >= x && mouseX <= x + width && mouseY >= y && mouseY <= y + height;
    }

    /**
     * 设置完整文本（反编译/加载类时调用），并重置光标与撤销栈
     */
    public void setText(String text) {
        loadText(text);
        undoStack.clear();
    }

    /**
     * 仅替换文档内容，不清空撤销栈
     */
    private void loadText(String text) {
        lines.clear();
        if (text == null || text.isEmpty()) {
            lines.add(new StringBuilder());
        } else {
            String[] parts = text.split("\n", -1);
            for (String p : parts) lines.add(new StringBuilder(p));
        }
        cursorLine = 0;
        cursorCol = 0;
        selAnchorLine = -1;
        scrollLine = 0;
        scrollPixel = 0;
    }

    public String getText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    // ==================== 渲染 ====================

    public void render(@NotNull GuiGraphics gg) {
        int visibleLines = Math.max(1, height / LINE_HEIGHT);
        // 光标闪烁
        long now = System.currentTimeMillis();
        if (now - lastCursorToggle > 500) {
            lastCursorToggle = now;
            cursorVisible = !cursorVisible;
        }

        gg.enableScissor(x, y, x + width, y + height);
        int drawY = y;
        int end = Math.min(lines.size(), scrollLine + visibleLines + 1);
        for (int line = scrollLine; line < end; line++) {
            String text = lines.get(line).toString();
            // 选中背景
            drawSelection(gg, line, drawY);
            gg.drawString(font, text, x - scrollPixel, drawY, COLOR_TEXT);
            // 光标
            if (focused && cursorVisible && line == cursorLine) {
                int cx = x - scrollPixel + font.width(text.substring(0, Math.min(cursorCol, text.length())));
                gg.fill(cx, drawY, cx + 1, drawY + LINE_HEIGHT, COLOR_CURSOR);
            }
            drawY += LINE_HEIGHT;
        }
        gg.disableScissor();
    }

    private void drawSelection(GuiGraphics gg, int line, int drawY) {
        if (selAnchorLine < 0 || line < Math.min(selAnchorLine, cursorLine) || line > Math.max(selAnchorLine, cursorLine))
            return;
        int aCol = (line == selAnchorLine) ? selAnchorCol : 0;
        int bCol = (line == cursorLine) ? cursorCol : lines.get(line).length();
        if (aCol > bCol) {
            int t = aCol;
            aCol = bCol;
            bCol = t;
        }
        String content = lines.get(line).toString();
        aCol = Math.min(aCol, content.length());
        bCol = Math.min(bCol, content.length());
        int sx = x - scrollPixel + font.width(content.substring(0, aCol));
        int sw = font.width(content.substring(aCol, bCol));
        gg.fill(sx, drawY, sx + sw, drawY + LINE_HEIGHT, COLOR_SELECTION);
    }

    // ==================== 键盘输入 ====================

    /**
     * 处理按键，返回 true 表示已消费
     */
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        boolean ctrl = (modifiers & GLFW.GLFW_MOD_CONTROL) != 0;
        boolean shift = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;

        if (ctrl) {
            switch (keyCode) {
                case GLFW.GLFW_KEY_A:
                    selectAll();
                    return true;
                case GLFW.GLFW_KEY_C:
                    copySelection();
                    return true;
                case GLFW.GLFW_KEY_X:
                    cutSelection();
                    return true;
                case GLFW.GLFW_KEY_V:
                    paste();
                    return true;
                case GLFW.GLFW_KEY_Z:
                    undo();
                    return true;
            }
        }

        switch (keyCode) {
            case GLFW.GLFW_KEY_LEFT:
                moveCursor(-1, 0, shift, ctrl);
                return true;
            case GLFW.GLFW_KEY_RIGHT:
                moveCursor(1, 0, shift, ctrl);
                return true;
            case GLFW.GLFW_KEY_UP:
                moveCursor(0, -1, shift, ctrl);
                return true;
            case GLFW.GLFW_KEY_DOWN:
                moveCursor(0, 1, shift, ctrl);
                return true;
            case GLFW.GLFW_KEY_HOME:
                moveCursor(Integer.MIN_VALUE, 0, shift, false);
                return true;
            case GLFW.GLFW_KEY_END:
                moveCursor(Integer.MAX_VALUE, 0, shift, false);
                return true;
            case GLFW.GLFW_KEY_PAGE_UP:
                moveCursor(0, -(height / LINE_HEIGHT), shift, false);
                return true;
            case GLFW.GLFW_KEY_PAGE_DOWN:
                moveCursor(0, (height / LINE_HEIGHT), shift, false);
                return true;
            case GLFW.GLFW_KEY_BACKSPACE:
                backspace(ctrl);
                return true;
            case GLFW.GLFW_KEY_DELETE:
                delete(ctrl);
                return true;
            case GLFW.GLFW_KEY_ENTER:
                insertChar('\n');
                return true;
        }
        return false;
    }

    /**
     * 处理可打印字符（由 Screen 的 charTyped 转发）
     */
    public boolean charTyped(char codePoint, int modifiers) {
        if (codePoint < 32 || codePoint == 127) return false;
        insertChar(codePoint);
        return true;
    }

    // ==================== 鼠标 ====================

    /**
     * 将光标定位到鼠标点击位置（钳制到编辑区内）
     */
    private void placeCursor(double mouseX, double mouseY) {
        int clampX = (int) Math.max(x, Math.min(x + width, mouseX));
        int clampY = (int) Math.max(y, Math.min(y + height, mouseY));
        int relY = (int) ((clampY - y) / LINE_HEIGHT) + scrollLine;
        int line = Math.max(0, Math.min(lines.size() - 1, relY));
        String content = lines.get(line).toString();
        int targetX = (clampX - x) + scrollPixel;
        int col = 0;
        for (; col < content.length(); col++) {
            if (font.width(content.substring(0, col + 1)) > targetX) break;
        }
        cursorLine = line;
        cursorCol = col;
        followCursor();
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!isMouseOver(mouseX, mouseY)) return false;
        if (button == 0) {
            long now = System.currentTimeMillis();
            boolean doubleClick = (now - lastClickTime < 400)
                    && Math.abs(mouseX - lastClickX) < 3 && Math.abs(mouseY - lastClickY) < 3;
            lastClickTime = now;
            lastClickX = (int) mouseX;
            lastClickY = (int) mouseY;

            placeCursor(mouseX, mouseY);
            if (doubleClick) {
                selectWordAtCursor();
                dragging = false;
            } else {
                selAnchorLine = cursorLine;
                selAnchorCol = cursorCol;
                dragging = true;
            }
            return true;
        }
        return false;
    }

    /**
     * 拖拽选择：更新光标，锚点保持不动
     */
    public boolean mouseDragged(double mouseX, double mouseY) {
        if (!dragging) return false;
        placeCursor(mouseX, mouseY);
        return true;
    }

    public void mouseReleased(double mouseX, double mouseY) {
        dragging = false;
    }

    public boolean isDragging() {
        return dragging;
    }

    /**
     * 选中当前光标所在的单词（字母/数字/下划线）
     */
    private void selectWordAtCursor() {
        String s = lines.get(cursorLine).toString();
        int len = s.length();
        int start = cursorCol, end = cursorCol;
        while (start > 0 && isWordChar(s.charAt(start - 1))) start--;
        while (end < len && isWordChar(s.charAt(end))) end++;
        // 若光标不在单词上，保持原选择
        if (start == end) {
            selAnchorLine = -1;
            return;
        }
        selAnchorLine = cursorLine;
        selAnchorCol = start;
        cursorCol = end;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /**
     * 滚轮滚动：普通滚动行，Shift+滚轮水平滚动。返回 true 表示已消费
     */
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!isMouseOver(mouseX, mouseY)) return false;
        if (Screen.hasShiftDown()) {
            scrollPixel = Math.max(0, scrollPixel + (int) delta * 20);
        } else {
            int visible = Math.max(1, height / LINE_HEIGHT);
            int maxScroll = Math.max(0, lines.size() - visible);
            scrollLine = Math.max(0, Math.min(maxScroll, scrollLine - (int) delta * 3));
        }
        return true;
    }

    // ==================== 内部操作 ====================

    private void moveCursor(int dx, int dy, boolean shift, boolean ctrl) {
        if (shift) {
            if (selAnchorLine < 0) {
                selAnchorLine = cursorLine;
                selAnchorCol = cursorCol;
            }
        } else {
            selAnchorLine = -1;
        }
        if (ctrl) {
            // 按词移动
            if (dx != 0) moveWord(dx);
        } else if (dy != 0) {
            cursorLine = Math.max(0, Math.min(lines.size() - 1, cursorLine + dy));
            cursorCol = Math.min(cursorCol, lines.get(cursorLine).length());
        } else if (dx == Integer.MIN_VALUE) {
            cursorCol = 0;
        } else if (dx == Integer.MAX_VALUE) {
            cursorCol = lines.get(cursorLine).length();
        } else if (dx < 0) {
            if (cursorCol > 0) cursorCol--;
            else if (cursorLine > 0) {
                cursorLine--;
                cursorCol = lines.get(cursorLine).length();
            }
        } else {
            if (cursorCol < lines.get(cursorLine).length()) cursorCol++;
            else if (cursorLine < lines.size() - 1) {
                cursorLine++;
                cursorCol = 0;
            }
        }
        followCursor();
    }

    private void moveWord(int dx) {
        String s = lines.get(cursorLine).toString();
        int len = s.length();
        if (dx < 0) {
            while (cursorCol > 0 && s.charAt(cursorCol - 1) == ' ') cursorCol--;
            while (cursorCol > 0 && s.charAt(cursorCol - 1) != ' ') cursorCol--;
        } else {
            while (cursorCol < len && s.charAt(cursorCol) == ' ') cursorCol++;
            while (cursorCol < len && s.charAt(cursorCol) != ' ') cursorCol++;
        }
    }

    private void selectAll() {
        selAnchorLine = 0;
        selAnchorCol = 0;
        cursorLine = lines.size() - 1;
        cursorCol = lines.get(cursorLine).length();
    }

    private String getSelectionAsText() {
        if (selAnchorLine < 0) return null;
        int startLine = Math.min(selAnchorLine, cursorLine);
        int endLine = Math.max(selAnchorLine, cursorLine);
        int startCol = (selAnchorLine < cursorLine || (selAnchorLine == cursorLine && selAnchorCol <= cursorCol)) ? selAnchorCol : cursorCol;
        int endCol = (selAnchorLine > cursorLine || (selAnchorLine == cursorLine && selAnchorCol > cursorCol)) ? selAnchorCol : cursorCol;
        StringBuilder sb = new StringBuilder();
        for (int l = startLine; l <= endLine; l++) {
            if (l > startLine) sb.append('\n');
            String s = lines.get(l).toString();
            int a = (l == startLine) ? startCol : 0;
            int b = (l == endLine) ? endCol : s.length();
            a = Math.min(a, s.length());
            b = Math.min(b, s.length());
            if (a < b) sb.append(s, a, b);
        }
        return sb.toString();
    }

    private void deleteSelection() {
        if (selAnchorLine < 0) return;
        int startLine = Math.min(selAnchorLine, cursorLine);
        int endLine = Math.max(selAnchorLine, cursorLine);
        int startCol = (selAnchorLine < cursorLine || (selAnchorLine == cursorLine && selAnchorCol <= cursorCol)) ? selAnchorCol : cursorCol;
        int endCol = (selAnchorLine > cursorLine || (selAnchorLine == cursorLine && selAnchorCol > cursorCol)) ? selAnchorCol : cursorCol;
        // 合并 start~end 行
        StringBuilder merged = new StringBuilder();
        for (int l = startLine; l <= endLine; l++) {
            String s = lines.get(l).toString();
            if (l == startLine) merged.append(s, 0, Math.min(startCol, s.length()));
            if (l == endLine) merged.append(s, Math.min(endCol, s.length()), s.length());
        }
        // 删除中间行
        for (int l = endLine; l >= startLine + 1; l--) lines.remove(l);
        lines.get(startLine).setLength(0);
        lines.get(startLine).append(merged);
        cursorLine = startLine;
        cursorCol = Math.min(startCol, merged.length());
        selAnchorLine = -1;
    }

    private void copySelection() {
        String t = getSelectionAsText();
        if (t == null) t = "";
        // 复制整行
        if (t.isEmpty()) t = lines.get(cursorLine).toString();
        net.minecraft.client.Minecraft.getInstance().keyboardHandler.setClipboard(t);
    }

    private void cutSelection() {
        if (selAnchorLine < 0) {
            copySelection();
        } else {
            copySelection();
            pushUndo();
            deleteSelection();
        }
    }

    private void paste() {
        String clip = net.minecraft.client.Minecraft.getInstance().keyboardHandler.getClipboard();
        if (clip == null) return;
        pushUndo();
        if (selAnchorLine >= 0) deleteSelection();
        String[] parts = clip.split("\n", -1);
        StringBuilder cur = lines.get(cursorLine);
        cur.insert(cursorCol, parts[0]);
        cursorCol += parts[0].length();
        for (int i = 1; i < parts.length; i++) {
            // 插入新行
            String rest = cur.substring(cursorCol);
            cur.setLength(cursorCol);
            lines.add(cursorLine + 1, new StringBuilder(rest));
            cursorLine++;
            cur = lines.get(cursorLine);
            cur.insert(0, parts[i]);
            cursorCol = parts[i].length();
        }
        followCursor();
    }

    private void undo() {
        if (undoStack.isEmpty()) return;
        int savedLine = cursorLine;
        int savedCol = cursorCol;
        loadText(undoStack.pop());
        cursorLine = Math.min(savedLine, lines.size() - 1);
        cursorCol = Math.min(savedCol, lines.get(cursorLine).length());
        followCursor();
    }

    private void pushUndo() {
        if (undoStack.size() > 200) undoStack.pollLast();
        undoStack.push(getText());
    }

    private void insertChar(char c) {
        pushUndo();
        if (selAnchorLine >= 0) deleteSelection();
        StringBuilder cur = lines.get(cursorLine);
        if (c == '\n') {
            String rest = cur.substring(cursorCol);
            cur.setLength(cursorCol);
            lines.add(cursorLine + 1, new StringBuilder(rest));
            cursorLine++;
            cursorCol = 0;
        } else {
            cur.insert(cursorCol, c);
            cursorCol++;
        }
        followCursor();
    }

    private void backspace(boolean ctrl) {
        pushUndo();
        if (selAnchorLine >= 0) {
            deleteSelection();
            return;
        }
        if (cursorCol > 0) {
            if (ctrl) {
                // 删除前一个词
                String s = lines.get(cursorLine).toString();
                int c = cursorCol;
                while (c > 0 && s.charAt(c - 1) == ' ') c--;
                while (c > 0 && s.charAt(c - 1) != ' ') c--;
                lines.get(cursorLine).delete(c, cursorCol);
                cursorCol = c;
            } else {
                lines.get(cursorLine).deleteCharAt(cursorCol - 1);
                cursorCol--;
            }
        } else if (cursorLine > 0) {
            int prevLen = lines.get(cursorLine - 1).length();
            lines.get(cursorLine - 1).append(lines.get(cursorLine));
            lines.remove(cursorLine);
            cursorLine--;
            cursorCol = prevLen;
        }
        followCursor();
    }

    private void delete(boolean ctrl) {
        pushUndo();
        if (selAnchorLine >= 0) {
            deleteSelection();
            return;
        }
        StringBuilder cur = lines.get(cursorLine);
        if (cursorCol < cur.length()) {
            if (ctrl) {
                String s = cur.toString();
                int c = cursorCol;
                while (c < s.length() && s.charAt(c) == ' ') c++;
                while (c < s.length() && s.charAt(c) != ' ') c++;
                cur.delete(cursorCol, c);
            } else {
                cur.deleteCharAt(cursorCol);
            }
        } else if (cursorLine < lines.size() - 1) {
            cur.append(lines.get(cursorLine + 1));
            lines.remove(cursorLine + 1);
        }
        followCursor();
    }

    /**
     * 光标移动/编辑后调用：确保光标在可视区域内（滚轮手动滚动不触发）
     */
    private void followCursor() {
        int visibleLines = Math.max(1, height / LINE_HEIGHT);
        if (cursorLine < scrollLine) scrollLine = cursorLine;
        else if (cursorLine >= scrollLine + visibleLines) scrollLine = cursorLine - visibleLines + 1;
        // 水平滚动跟随光标
        String content = lines.get(cursorLine).toString();
        int cursorPixel = font.width(content.substring(0, Math.min(cursorCol, content.length())));
        if (cursorPixel - scrollPixel < 4) scrollPixel = Math.max(0, cursorPixel - 4);
        else if (cursorPixel - scrollPixel > width - 8) scrollPixel = cursorPixel - width + 8;
    }
}