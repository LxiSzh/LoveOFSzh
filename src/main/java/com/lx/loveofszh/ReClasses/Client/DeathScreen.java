package com.lx.loveofszh.ReClasses.Client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.NotNull;

import java.util.Random;

public class DeathScreen extends Screen {
    private static final Component TITLE = Component.literal("114514");
    private static final Component BUTTON_TEXT = Component.literal("乐乐");

    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(DeathScreen.class);
    }

    private float hueOffset = 0.0f;
    private float time = 0.0f;
    private final Random random = new Random();
    private final float[] starField = new float[150];
    private final float[] particleSpeedX = new float[75];
    private final float[] particleSpeedY = new float[75];
    private final float[] lightningBolts = new float[20];
    private float glitchOffsetX = 0.0f;
    private float glitchOffsetY = 0.0f;
    private int glitchTimer = 0;
    private boolean heavyGlitch = false;
    private int flashTimer = 0;
    private int flashIntensity = 0;

    public DeathScreen() {
        super(Component.empty());
        int n;
        for (n = 0; n < this.starField.length; n += 2) {
            this.starField[n] = this.random.nextFloat();
            this.starField[n + 1] = this.random.nextFloat();
        }
        for (n = 0; n < 75; ++n) {
            this.particleSpeedX[n] = (this.random.nextFloat() - 0.5f) * 0.02f;
            this.particleSpeedY[n] = (this.random.nextFloat() - 0.5f) * 0.02f;
        }
        for (n = 0; n < 20; n += 4) {
            this.lightningBolts[n] = this.random.nextFloat();
            this.lightningBolts[n + 1] = this.random.nextFloat();
            this.lightningBolts[n + 2] = this.random.nextFloat();
            this.lightningBolts[n + 3] = 0.0f;
        }
    }

    public void render(@NotNull GuiGraphics guiGraphics, int n, int n2, float f) {
        int n3 = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        int n4 = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        this.time += f * 2.0f;
        this.hueOffset += 0.02f;
        ++this.glitchTimer;
        if (this.glitchTimer > 20 + this.random.nextInt(60)) {
            this.heavyGlitch = !this.heavyGlitch;
            this.glitchTimer = 0;
            if (this.heavyGlitch) {
                this.glitchOffsetX = (this.random.nextFloat() - 0.5f) * 20.0f;
                this.glitchOffsetY = (this.random.nextFloat() - 0.5f) * 10.0f;
            } else {
                this.glitchOffsetX = 0.0f;
                this.glitchOffsetY = 0.0f;
            }
        }
        ++this.flashTimer;
        if (this.flashTimer > 10 + this.random.nextInt(20)) {
            this.flashTimer = 0;
            int n5 = this.flashIntensity = this.random.nextInt(100) > 70 ? 150 + this.random.nextInt(105) : 0;
        }
        if (this.flashIntensity > 0) {
            this.flashIntensity -= 10;
        }
        this.renderPsychedelicStrobeBackground(guiGraphics, n3, n4);
        this.renderLightningBolts(guiGraphics, n3, n4);
        this.renderScanlinesAggressive(guiGraphics, n3, n4);
        this.renderStarDustTrails(guiGraphics, n3, n4);
        this.renderRGBSplitNoise(guiGraphics, n3, n4);
        this.renderPulseGlowExplosive(guiGraphics, n3, n4);
        this.renderScreenGlitch(guiGraphics, n3, n4);
        this.renderGlitchTitle(guiGraphics, n3, n4);
        int n6 = n4 / 2 + 20;
        int n7 = n3 / 2 - 164;
        this.renderNeonButton(guiGraphics, n7, n6, 160, 24, BUTTON_TEXT, n, n2, -16711681);
        int n8 = n3 / 2 + 4;
        this.renderNeonButton(guiGraphics, n8, n6, 160, 24, BUTTON_TEXT, n, n2, -65281);
        this.renderNeonBorder(guiGraphics, n3, n4);
    }

    public boolean isPauseScreen() {
        return false;
    }

    private void renderPsychedelicStrobeBackground(GuiGraphics guiGraphics, int n, int n2) {
        int n3;
        if (this.flashIntensity > 0) {
            n3 = this.flashIntensity << 24 | 0xFFFFFF;
            guiGraphics.fill(0, 0, n, n2, n3);
        }
        n3 = 20;
        for (int i = 0; i < n3; ++i) {
            float f = (this.hueOffset + (float) i / (float) n3 + (float) Math.sin((double) this.time * 0.2) * 0.2f) % 1.0f;
            float f2 = 0.9f + this.random.nextFloat() * 0.1f;
            float f3 = 0.4f + (float) Math.sin((double) this.time * 0.5 + (double) i * 0.5) * 0.3f;
            int n4 = this.hslToRgb(f, f2, f3);
            int n5 = (int) (100.0 + Math.sin((double) this.time * 0.3 + (double) i) * 80.0 + (double) this.random.nextInt(50));
            if (n5 > 200) {
                n5 = 200;
            }
            int n6 = n5 << 24 | n4 & 0xFFFFFF;
            int n7 = i * n2 / n3;
            int n8 = (i + 1) * n2 / n3;
            int n9 = (int) (Math.sin((double) this.time * 0.5 + (double) i * 0.8) * 50.0);
            guiGraphics.fill(n9, n7, n + n9, n8, n6);
        }
    }

    private void renderLightningBolts(GuiGraphics guiGraphics, int n, int n2) {
        int n3;
        if (this.random.nextInt(20) == 0) {
            n3 = this.random.nextInt(5) * 4;
            this.lightningBolts[n3] = this.random.nextFloat();
            this.lightningBolts[n3 + 1] = this.random.nextFloat();
            this.lightningBolts[n3 + 2] = this.random.nextFloat() * 360.0f;
            this.lightningBolts[n3 + 3] = 1.0f;
        }
        for (n3 = 0; n3 < 20; n3 += 4) {
            float f = this.lightningBolts[n3 + 3];
            if (!(f > 0.0f)) continue;
            int n4 = n3 + 3;
            this.lightningBolts[n4] = this.lightningBolts[n4] - 0.05f;
            int n5 = (int) (this.lightningBolts[n3] * (float) n);
            int n6 = (int) (this.lightningBolts[n3 + 1] * (float) n2);
            float f2 = this.lightningBolts[n3 + 2];
            int n7 = 8;
            int n8 = n5;
            int n9 = n6;
            for (int i = 0; i < n7; ++i) {
                float f3 = (float) Math.toRadians(f2 + (this.random.nextFloat() - 0.5f) * 60.0f);
                int n10 = 30 + this.random.nextInt(50);
                int n11 = n8 + (int) (Math.cos(f3) * (double) n10);
                int n12 = n9 + (int) (Math.sin(f3) * (double) n10);
                float f4 = (this.hueOffset + (float) i * 0.1f) % 1.0f;
                int n13 = this.hslToRgb(f4, 1.0f, 0.8f);
                int n14 = (int) (f * 255.0f);
                int n15 = n14 << 24 | n13 & 0xFFFFFF;
                guiGraphics.fill(n8, n9, n11, n12 + 3, n15);
                n8 = n11;
                n9 = n12;
                f2 += (this.random.nextFloat() - 0.5f) * 90.0f;
            }
        }
    }

    private void renderScanlinesAggressive(GuiGraphics guiGraphics, int n, int n2) {
        int n3 = 25;
        for (int i = 0; i < n3; ++i) {
            float f = 5.0f + this.random.nextFloat() * 3.0f;
            float f2 = (this.time * f + (float) (i * (n2 / n3))) % (float) (n2 + 200) - 100.0f;
            if (!(f2 > -50.0f) || !(f2 < (float) (n2 + 50))) continue;
            int n4 = (int) f2;
            int n5 = 2 + this.random.nextInt(4);
            int n6 = (int) ((double) (40 + this.random.nextInt(100)) + Math.sin((double) this.time * 0.5 + (double) i) * 60.0);
            float f3 = (this.hueOffset + (float) i * 0.15f + this.random.nextFloat() * 0.1f) % 1.0f;
            int n7 = this.hslToRgb(f3, 1.0f, 0.9f);
            int n8 = Math.min(n6, 255) << 24 | n7 & 0xFFFFFF;
            guiGraphics.fill(0, n4, n, n4 + n5, n8);
            int n9 = n6 / 3;
            int n10 = n9 << 24 | n7 & 0xFFFFFF;
            guiGraphics.fillGradient(0, n4 - 20, n, n4, 0, n10);
        }
    }

    private void renderStarDustTrails(GuiGraphics guiGraphics, int n, int n2) {
        for (int i = 0; i < this.starField.length; i += 2) {
            int n3 = i / 2;
            int n4 = i;
            this.starField[n4] = this.starField[n4] + (this.particleSpeedX[n3] + (float) Math.sin((double) this.time * 0.1 + (double) n3) * 0.005f);
            int n5 = i + 1;
            this.starField[n5] = this.starField[n5] + (this.particleSpeedY[n3] + 0.003f);
            if (this.starField[i] > 1.0f) {
                this.starField[i] = 0.0f;
            }
            if (this.starField[i] < 0.0f) {
                this.starField[i] = 1.0f;
            }
            if (this.starField[i + 1] > 1.0f) {
                this.starField[i + 1] = 0.0f;
            }
            int n6 = (int) (this.starField[i] * (float) n);
            int n7 = (int) (this.starField[i + 1] * (float) n2);
            float f = (float) Math.abs(Math.sin((double) this.time * 0.8 + (double) n3 * 0.3));
            int n8 = (int) (f * 255.0f);
            int n9 = (int) (2.0f + f * 4.0f);
            float f2 = (this.hueOffset + (float) n3 * 0.02f) % 1.0f;
            int n10 = this.hslToRgb(f2, 1.0f, 0.9f);
            int n11 = n8 << 24 | n10 & 0xFFFFFF;
            guiGraphics.fill(n6 - n9 / 2, n7 - n9 / 2, n6 + n9 / 2, n7 + n9 / 2, n11);
            int n12 = n8 / 4 << 24 | n10 & 0xFFFFFF;
            guiGraphics.fill(n6 - n9, n7 - n9, n6 + n9, n7 + n9, n12);
            if (!(f > 0.9f)) continue;
            int n13 = 0x60000000 | n10 & 0xFFFFFF;
            guiGraphics.fill(n6 - n9 * 2, n7, n6 + n9 * 2, n7 + 1, n13);
            guiGraphics.fill(n6, n7 - n9 * 2, n6 + 1, n7 + n9 * 2, n13);
        }
    }

    private void renderRGBSplitNoise(GuiGraphics guiGraphics, int n, int n2) {
        int n3;
        int n4;
        int n5;
        int n6;
        if (this.heavyGlitch) {
            n6 = 5;
            n5 = 68;
            n4 = n5 << 24 | 0xFF0000;
            guiGraphics.fill(n6, 0, n + n6, n2, n4);
            n3 = n5 << 24 | 0xFF;
            guiGraphics.fill(-n6, 0, n - n6, n2, n3);
        }
        if (this.random.nextInt(3) == 0) {
            for (n6 = 0; n6 < 50; ++n6) {
                n5 = this.random.nextInt(n);
                n4 = this.random.nextInt(n2);
                n3 = 1 + this.random.nextInt(3);
                int n7 = this.random.nextInt(2) == 0 ? -1 : -16777216;
                guiGraphics.fill(n5, n4, n5 + n3, n4 + n3, n7);
            }
        }
    }

    private void renderPulseGlowExplosive(GuiGraphics guiGraphics, int n, int n2) {
        int n3;
        int n4;
        int n5 = n / 2;
        int n6 = n2 / 2;
        float f = (float) Math.abs(Math.sin((double) this.time * 0.3));
        float f2 = (float) Math.abs(Math.sin((double) this.time * 0.8));
        int n7 = (int) ((float) Math.min(n, n2) * (0.5f + f * 0.5f + f2 * 0.3f));
        for (n4 = n3 = 12; n4 >= 0; --n4) {
            float f3 = (float) n4 / (float) n3;
            int n8 = (int) ((float) n7 * f3);
            float f4 = (this.hueOffset + f3 * 0.5f + f2 * 0.2f) % 1.0f;
            int n9 = this.hslToRgb(f4, 1.0f, 0.7f);
            int n10 = (int) (30.0f * (1.0f - f3) * (0.3f + f2 * 0.7f));
            if (n4 % 2 == 0) {
                n10 *= 2;
            }
            int n11 = n10 << 24 | n9 & 0xFFFFFF;
            int n12 = n5 - n8;
            int n13 = n6 - n8;
            int n14 = n5 + n8;
            int n15 = n6 + n8;
            guiGraphics.fillGradient(n12, n13, n14, n15, n11, n11 & 0xFFFFFF);
        }
        if (f2 > 0.8f) {
            n4 = (int) (100.0f * f2);
            int n16 = (int) (200.0f * f2) << 24 | 0xFFFFFF;
            guiGraphics.fill(n5 - n4 / 2, n6 - n4 / 2, n5 + n4 / 2, n6 + n4 / 2, n16);
        }
    }

    private void renderScreenGlitch(GuiGraphics guiGraphics, int n, int n2) {
        if (this.heavyGlitch && this.random.nextInt(2) == 0) {
            int n3 = 10;
            for (int i = 0; i < n3; ++i) {
                if (this.random.nextInt(3) != 0) continue;
                int n4 = i * n2 / n3;
                int n5 = (i + 1) * n2 / n3;
                int n6 = (int) ((this.random.nextFloat() - 0.5f) * 30.0f);
                int n7 = 0x88000000 | this.random.nextInt(0xFFFFFF);
                if (n6 > 0) {
                    guiGraphics.fill(0, n4, n6, n5, n7);
                    continue;
                }
                guiGraphics.fill(n + n6, n4, n, n5, n7);
            }
        }
    }

    private void renderGlitchTitle(GuiGraphics guiGraphics, int n, int n2) {
        guiGraphics.pose().pushPose();
        float f = 2.2f + (this.heavyGlitch ? (this.random.nextFloat() - 0.5f) * 0.4f : 0.0f);
        guiGraphics.pose().scale(f, f, f);
        int n3 = (int) ((float) (n / 2) / f);
        int n4 = (int) ((float) (n2 / 2 - 60) / f);
        int n5 = (int) (this.glitchOffsetX / f);
        int n6 = (int) (this.glitchOffsetY / f);
        if (this.heavyGlitch) {
            guiGraphics.drawCenteredString(Minecraft.getInstance().font, TITLE, n3 - 2 + n5, n4 + n6, -65536);
            guiGraphics.drawCenteredString(Minecraft.getInstance().font, TITLE, n3 + 2 + n5, n4 + n6, -16776961);
        }
        int n7 = this.heavyGlitch ? this.hslToRgb(this.random.nextFloat(), 1.0f, 0.8f) : -43691;
        guiGraphics.drawCenteredString(Minecraft.getInstance().font, TITLE, n3 + 3, n4 + 3, Integer.MIN_VALUE);
        guiGraphics.drawCenteredString(Minecraft.getInstance().font, TITLE, n3 + n5, n4 + n6, n7);
        guiGraphics.pose().popPose();
    }

    private void renderNeonButton(GuiGraphics guiGraphics, int n, int n2, int n3, int n4, Component component, int n5, int n6, int n7) {
        int n8;
        int n9;
        int n10;
        boolean bl = n5 >= n && n5 < n + n3 && n6 >= n2 && n6 < n2 + n4;
        int n11 = bl ? 4 : 2;
        int n12 = bl ? 170 : 102;
        int n13 = n12 << 24 | n7 & 0xFFFFFF;
        for (n10 = n11; n10 > 0; --n10) {
            n9 = n12 / (n10 + 1);
            n8 = n9 << 24 | n7 & 0xFFFFFF;
            guiGraphics.fill(n - n10, n2 - n10, n + n3 + n10, n2, n8);
            guiGraphics.fill(n - n10, n2 + n4, n + n3 + n10, n2 + n4 + n10, n8);
            guiGraphics.fill(n - n10, n2, n, n2 + n4, n8);
            guiGraphics.fill(n + n3, n2, n + n3 + n10, n2 + n4, n8);
        }
        n10 = bl ? -584965598 : -1442840576;
        guiGraphics.fill(n, n2, n + n3, n2 + n4, n10);
        guiGraphics.fill(n, n2, n + n3, n2 + 2, n7);
        guiGraphics.fill(n, n2 + n4 - 2, n + n3, n2 + n4, n7);
        guiGraphics.fill(n, n2, n + 2, n2 + n4, n7);
        guiGraphics.fill(n + n3 - 2, n2, n + n3, n2 + n4, n7);
        n9 = n + n3 / 2;
        n8 = n2 + (n4 - 8) / 2;
        int n14 = this.heavyGlitch ? (int) ((this.random.nextFloat() - 0.5f) * 4.0f) : 0;
        int n15 = this.heavyGlitch ? (int) ((this.random.nextFloat() - 0.5f) * 2.0f) : 0;
        guiGraphics.drawCenteredString(Minecraft.getInstance().font, component, n9 + n14, n8 + n15, -1);
    }

    private void renderNeonBorder(GuiGraphics guiGraphics, int n, int n2) {
        float f = (float) (Math.sin((double) this.time * 0.5) * 0.5 + 0.5);
        int n3 = (int) (100.0f + f * 155.0f);
        int n4 = 40;
        int n5 = n3 << 24 | 0xFFFF;
        int n6 = n3 << 24 | 0xFF00FF;
        guiGraphics.fill(0, 0, n4, 4, n5);
        guiGraphics.fill(0, 0, 4, n4, n5);
        guiGraphics.fill(n - n4, 0, n, 4, n6);
        guiGraphics.fill(n - 4, 0, n, n4, n6);
        guiGraphics.fill(0, n2 - 4, n4, n2, n6);
        guiGraphics.fill(0, n2 - n4, 4, n2, n6);
        guiGraphics.fill(n - n4, n2 - 4, n, n2, n5);
        guiGraphics.fill(n - 4, n2 - n4, n, n2, n5);
    }

    private int hslToRgb(float f, float f2, float f3) {
        float f4;
        float f5;
        float f6;
        if (f2 == 0.0f) {
            f5 = f6 = f3;
            f4 = f6;
        } else {
            float f7 = f3 < 0.5f ? f3 * (1.0f + f2) : f3 + f2 - f3 * f2;
            float f8 = 2.0f * f3 - f7;
            f4 = this.hueToRgb(f8, f7, f + 0.33333334f);
            f5 = this.hueToRgb(f8, f7, f);
            f6 = this.hueToRgb(f8, f7, f - 0.33333334f);
        }
        return (int) (f4 * 255.0f) << 16 | (int) (f5 * 255.0f) << 8 | (int) (f6 * 255.0f);
    }

    private float hueToRgb(float f, float f2, float f3) {
        if (f3 < 0.0f) {
            f3 += 1.0f;
        }
        if (f3 > 1.0f) {
            f3 -= 1.0f;
        }
        if (f3 < 0.16666667f) {
            return f + (f2 - f) * 6.0f * f3;
        }
        if (f3 < 0.5f) {
            return f2;
        }
        if (f3 < 0.6666667f) {
            return f + (f2 - f) * (0.6666667f - f3) * 6.0f;
        }
        return f;
    }
}