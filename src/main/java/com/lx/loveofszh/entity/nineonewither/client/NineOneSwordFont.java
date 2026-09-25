package com.lx.loveofszh.entity.nineonewither.client;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.NotNull;
import org.joml.Matrix4f;

import java.awt.*;
import java.util.function.Function;

/**
 * 字体变体——保留原 mod 的 NineOneSwordFont 实现（带光晕和粗体效果）。
 */
public class NineOneSwordFont extends Font {
    public NineOneSwordFont(Function<ResourceLocation, FontSet> fontSetGetter, boolean bidirectional) {
        super(fontSetGetter, bidirectional);
    }

    public static NineOneSwordFont getFont() {
        return new NineOneSwordFont(Minecraft.getInstance().font.fonts, false);
    }

    public int drawInBatch(@NotNull FormattedCharSequence formattedCharSequence, float x, float y, int rgb, boolean b1, @NotNull Matrix4f matrix4f, @NotNull MultiBufferSource multiBufferSource, @NotNull DisplayMode mode, int i, int i1) {
        StringBuilder stringBuilder = new StringBuilder();
        formattedCharSequence.accept((index, style, codePoint) -> {
            stringBuilder.appendCodePoint(codePoint);
            return true;
        });
        String text = ChatFormatting.stripFormatting(stringBuilder.toString());
        if (text != null) {
            for (int index = 0; index < text.length(); ++index) {
                String s = String.valueOf(text.charAt(index));
                long timeCounter = System.currentTimeMillis() / 5;
                int c = rgb & -16777216 | Mth.hsvToRgb((timeCounter % 360 + (float) (index * 20)) / 360.0F, 0.8f, 1.0f);

                // 光晕效果 - 绘制多层半透明外发光
                for (int glowLayer = 3; glowLayer > 0; glowLayer--) {
                    float glowOffset = glowLayer * 0.5f;
                    int glowAlpha = (int) (40 / glowLayer);
                    int glowColor = (glowAlpha << 24) | (c & 0x00FFFFFF);

                    // 8个方向的光晕
                    super.drawInBatch(s, x - glowOffset, y, glowColor, false, matrix4f, multiBufferSource, mode, i, i1);
                    super.drawInBatch(s, x + glowOffset, y, glowColor, false, matrix4f, multiBufferSource, mode, i, i1);
                    super.drawInBatch(s, x, y - glowOffset, glowColor, false, matrix4f, multiBufferSource, mode, i, i1);
                    super.drawInBatch(s, x, y + glowOffset, glowColor, false, matrix4f, multiBufferSource, mode, i, i1);
                    super.drawInBatch(s, x - glowOffset * 0.7f, y - glowOffset * 0.7f, glowColor, false, matrix4f, multiBufferSource, mode, i, i1);
                    super.drawInBatch(s, x + glowOffset * 0.7f, y - glowOffset * 0.7f, glowColor, false, matrix4f, multiBufferSource, mode, i, i1);
                    super.drawInBatch(s, x - glowOffset * 0.7f, y + glowOffset * 0.7f, glowColor, false, matrix4f, multiBufferSource, mode, i, i1);
                    super.drawInBatch(s, x + glowOffset * 0.7f, y + glowOffset * 0.7f, glowColor, false, matrix4f, multiBufferSource, mode, i, i1);
                }

                // 粗体效果 - 绘制多次偏移
                super.drawInBatch(s, x + 0.5f, y, c, false, matrix4f, multiBufferSource, mode, i, i1);
                super.drawInBatch(s, x, y + 0.5f, c, false, matrix4f, multiBufferSource, mode, i, i1);
                super.drawInBatch(s, x + 0.5f, y + 0.5f, c, false, matrix4f, multiBufferSource, mode, i, i1);

                // 主体文字
                super.drawInBatch(s, x, y, c, false, matrix4f, multiBufferSource, mode, i, i1);

                x += (float) this.width(s);
            }
        }


        return (int) x;
    }

    public int drawInBatch(@NotNull String string, float x, float y, int rgb, boolean dropShadow, @NotNull Matrix4f matrix, @NotNull MultiBufferSource bufferSource, @NotNull DisplayMode displayMode, int backgroundColor, int packedLight) {
        return this.drawInBatch(FormattedCharSequence.forward(string, Style.EMPTY), x, y, rgb, dropShadow, matrix, bufferSource, displayMode, backgroundColor, packedLight);
    }

    public int drawInBatch(@NotNull Component component, float x, float y, int rgb, boolean dropShadow, @NotNull Matrix4f matrix, @NotNull MultiBufferSource bufferSource, @NotNull DisplayMode displayMode, int backgroundColor, int packedLight) {
        return this.drawInBatch(component.getVisualOrderText(), x, y, rgb, dropShadow, matrix, bufferSource, displayMode, backgroundColor, packedLight);
    }

    public static long milliTime() {
        return System.nanoTime() / 1000000L;
    }

    public static int getColor() {
        return Color.HSBtoRGB((float) ((double) ((float) milliTime() / 7000.0F) % (double) 1.0F), 0.8F, 0.8F);
    }
}
