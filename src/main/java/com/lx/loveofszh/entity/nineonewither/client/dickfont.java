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
import java.util.Random;
import java.util.function.Function;

/**
 * 字体变体——保留原 mod 的 dickfont 实现。
 */
public class dickfont extends Font {
    public dickfont(Function<ResourceLocation, FontSet> fontSetGetter, boolean bidirectional) {
        super(fontSetGetter, bidirectional);
    }

    public static dickfont getFont() {
        return new dickfont(Minecraft.getInstance().font.fonts, false);
    }

    public int drawInBatch(@NotNull FormattedCharSequence formattedCharSequence, float x, float y, int rgb, boolean b1, @NotNull Matrix4f matrix4f, @NotNull MultiBufferSource multiBufferSource, @NotNull DisplayMode mode, int i, int i1) {
        StringBuilder stringBuilder = new StringBuilder();
        formattedCharSequence.accept((index, style, codePoint) -> {
            stringBuilder.appendCodePoint(codePoint);
            return true;
        });
        String text = ChatFormatting.stripFormatting(stringBuilder.toString());
        long time = System.currentTimeMillis();
        Random random = new Random();
        if (text != null) {
            if (text.isEmpty()) {
                return (int) x;
            }
            for (int index = 0; index < (text.length() + 2 - 1) / 2; ++index) {
                String s = String.valueOf(text.charAt(index));
                float animationFactor = (float) (Math.sin(time * 0.01 + index) / 1.5f);
                float delta = random.nextFloat(-18, 18);
                float delta2 = random.nextFloat(-18, 18);
                float jitterY = index * 2 + animationFactor;
                long timeCounter = System.currentTimeMillis() / 20;
                int c = 0xFF << 24 | Mth.hsvToRgb((timeCounter % 360 + delta) / 360.0F, 0.8f + delta2 / 90, 1.0f);
                super.drawInBatch(s, x, y - jitterY, c, false, matrix4f, multiBufferSource, mode, i, i1);
                x += (float) this.width(s);
            }
            for (int index2 = (text.length() + 2 - 1) / 2; (index2 >= text.length() / 2) && (index2 < text.length()); ++index2) {
                float animationFactor = (float) (Math.sin(time * 0.01 + index2) / 1.5f);
                String s = String.valueOf(text.charAt(index2));
                float delta = random.nextFloat(-18, 18);
                float delta2 = random.nextFloat(-18, 18);
                float jitterY = (text.length() + 2 - 1) / 2 * 2 - (index2 - (text.length() + 2 - 1) / 2) * 2 + animationFactor;
                long timeCounter = System.currentTimeMillis() / 20;
                int c = 0xFF << 24 | Mth.hsvToRgb((random.nextFloat(0, 360)) / 360.0F, 0.8f + delta2 / 90, 1.0f);
                super.drawInBatch(s, x, y - jitterY, c, false, matrix4f, multiBufferSource, mode, i, i1);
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
