package com.lx.loveofszh.client.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;


public class CodeEditor {


    private static final int COLOR_TEXT = 0xFFDDDDDD;
    private static final int COLOR_CURSOR = 0xFFFFFFFF;
    private static final int COLOR_SELECTION = 0x40FFFF00;
    private static final int LINE_HEIGHT = 9;


    private int x, y, width, height;
    private final Font font;


    private final List<StringBuilder> lines = new ArrayList<>();

    private int cursorLine = 0;
    private int cursorCol = 0;

    private int selAnchorLine = -1;
    private int selAnchorCol = -1;

    private int scrollLine = 0;
    private int scrollPixel = 0;

    private long lastCursorToggle = 0;
    private boolean cursorVisible = true;

    private boolean focused = false;

    private boolean dragging = false;
    private long lastClickTime = 0;
    private int lastClickX = 0;
    private int lastClickY = 0;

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


    public void setText(String text) {
        loadText(text);
        undoStack.clear();
    }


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


    public void render(@NotNull GuiGraphics gg) {
        int visibleLines = Math.max(1, height / LINE_HEIGHT);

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

            drawSelection(gg, line, drawY);
            gg.drawString(font, text, x - scrollPixel, drawY, COLOR_TEXT);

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


    public boolean charTyped(char codePoint, int modifiers) {
        if (codePoint < 32 || codePoint == 127) return false;
        insertChar(codePoint);
        return true;
    }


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


    private void selectWordAtCursor() {
        String s = lines.get(cursorLine).toString();
        int len = s.length();
        int start = cursorCol, end = cursorCol;
        while (start > 0 && isWordChar(s.charAt(start - 1))) start--;
        while (end < len && isWordChar(s.charAt(end))) end++;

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

        StringBuilder merged = new StringBuilder();
        for (int l = startLine; l <= endLine; l++) {
            String s = lines.get(l).toString();
            if (l == startLine) merged.append(s, 0, Math.min(startCol, s.length()));
            if (l == endLine) merged.append(s, Math.min(endCol, s.length()), s.length());
        }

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


    private void followCursor() {
        int visibleLines = Math.max(1, height / LINE_HEIGHT);
        if (cursorLine < scrollLine) scrollLine = cursorLine;
        else if (cursorLine >= scrollLine + visibleLines) scrollLine = cursorLine - visibleLines + 1;

        String content = lines.get(cursorLine).toString();
        int cursorPixel = font.width(content.substring(0, Math.min(cursorCol, content.length())));
        if (cursorPixel - scrollPixel < 4) scrollPixel = Math.max(0, cursorPixel - 4);
        else if (cursorPixel - scrollPixel > width - 8) scrollPixel = cursorPixel - width + 8;
    }
}