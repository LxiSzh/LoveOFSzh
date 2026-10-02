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
 * 彩虹抖动字体——BossBar 用它显示九一凋零血量数字。
 * 类名已从原 mod 的小写 font 改为 WitherHudFont（2026-10-02 手术 S2）。
 */
public class WitherHudFont extends Font {
    public WitherHudFont(Function<ResourceLocation, FontSet> fontSetGetter, boolean bidirectional) {
        super(fontSetGetter, bidirectional);
    }

    public static WitherHudFont getFont() {
        return new WitherHudFont(Minecraft.getInstance().font.fonts, false);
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
            for (int index = 0; index < text.length(); ++index) {
                String s = String.valueOf(text.charAt(index));
                float animationFactor = (float) (Math.sin(time * 0.01 + index) / 1.5f);
                float delta = random.nextFloat(-18, 18);
                float delta2 = random.nextFloat(-18, 18);
                float jitterY = animationFactor;
                long timeCounter = System.currentTimeMillis() / 20;
                int c = rgb & -16777216 | Mth.hsvToRgb((timeCounter % 360 + delta) / 360.0F, 0.8f + delta2 / 90, 1.0f);
                super.drawInBatch(s, x, y + jitterY, c, false, matrix4f, multiBufferSource, mode, i, i1);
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
