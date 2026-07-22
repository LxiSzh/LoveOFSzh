package com.lx.loveofszh.client.render.cosmic;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.lx.loveofszh.item.LoveOFSzhSword;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.Slot;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.joml.Matrix4f;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
public class LoveOFSzhSwordHoverRender {
    private static final int BG_COLOR = 0xFF05050E;
    private static final int BEAM_COUNT = 14;
    private static final long BEAM_ROTATION_MS = 26000L;
    private static final long BEAM_COLOR_CYCLE_MS = 9000L;
    private static final float BEAM_NEAR_ALPHA = 0.45F;
    private static final float BEAM_FAR_ALPHA = 0.04F;
    private static final float BEAM_WIDTH_FACTOR = 0.55F;
    private static final int GLOW_RINGS = 6;
    private static final int GLOW_SEGMENTS = 32;
    private static final float GLOW_ALPHA_CENTER = 0.5F;
    private static final int CARD_COUNT = 45;
    private static final long CARD_FRAME_MS = 160L;
    private static final String TITLE_1 = "Love";
    private static final String TITLE_2 = " OF ";
    private static final String TITLE_3 = "Szh";
    private static final int TITLE_COLOR = 0xF04DF0;
    private static final int TITLE_COLOR_MID = 0xF5C9F5;
    private static final int[] COSMIC_HEIGHTS = {64, 64, 80, 80, 64, 64, 96, 64, 112, 48};
    private static final ResourceLocation[] COSMIC_TEXTURES = new ResourceLocation[10];
    private static final List<Card> CARDS = new ArrayList<>();
    static {
        for (int i = 0; i < COSMIC_TEXTURES.length; i++) {
            COSMIC_TEXTURES[i] = ResourceLocation.tryBuild("loveofszh", "textures/shader/cosmic_" + i + ".png");
        }
        Random rand = new Random(9178L);
        for (int i = 0; i < CARD_COUNT; i++) {
            Card c = new Card();
            c.tex = rand.nextInt(COSMIC_TEXTURES.length);
            c.nx = 0.03F + rand.nextFloat() * 0.94F;
            c.ny = 0.03F + rand.nextFloat() * 0.94F;
            c.scaleN = 0.05F + rand.nextFloat() * 0.06F;
            c.rot0 = rand.nextFloat() * (float) (Math.PI * 2.0);
            c.rotSpeed = (rand.nextFloat() - 0.5F) * 0.7F;
            c.driftAmpX = 6.0F + rand.nextFloat() * 20.0F;
            c.driftAmpY = 6.0F + rand.nextFloat() * 20.0F;
            c.driftSpeed = 0.15F + rand.nextFloat() * 0.35F;
            c.phase = rand.nextFloat() * (float) (Math.PI * 2.0);
            c.frameOffset = rand.nextInt(16);
            CARDS.add(c);
        }
    }
    private static class Card {
        int tex;
        float nx, ny, scaleN, rot0, rotSpeed, driftAmpX, driftAmpY, driftSpeed, phase;
        int frameOffset;
    }
    @SubscribeEvent
    public static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        Screen screen = event.getScreen();
        if (!(screen instanceof AbstractContainerScreen<?> containerScreen)) return;
        if (!isHoveringLOSSword(containerScreen, event.getMouseX(), event.getMouseY())) return;
        renderEffect(event.getGuiGraphics(), screen.width, screen.height);
    }
    private static boolean isHoveringLOSSword(AbstractContainerScreen<?> screen, int mouseX, int mouseY) {
        int left = screen.getGuiLeft();
        int top = screen.getGuiTop();
        for (Slot slot : screen.getMenu().slots) {
            if (!slot.isActive()) continue;
            int sx = left + slot.x;
            int sy = top + slot.y;
            if (mouseX >= sx - 1 && mouseX < sx + 17 && mouseY >= sy - 1 && mouseY < sy + 17
                    && slot.getItem().getItem() instanceof LoveOFSzhSword) {
                return true;
            }
        }
        return false;
    }
    private static void renderEffect(GuiGraphics gg, int w, int h) {
        long time = System.currentTimeMillis();
        PoseStack pose = gg.pose();
        pose.pushPose();
        pose.translate(0.0F, 0.0F, 400.0F);
        gg.fill(RenderType.gui(), 0, 0, w, h, BG_COLOR);
        drawBeams(gg, w, h, time);
        drawCenterGlow(gg, w, h, time);
        gg.flush();
        drawCards(gg, w, h, time);
        gg.flush();
        drawTitle(gg, w, h, time);
        gg.flush();
        pose.popPose();
    }
    private static void drawBeams(GuiGraphics gg, int w, int h, long time) {
        float cx = w / 2.0F;
        float cy = h / 2.0F;
        float maxR = (float) Math.sqrt(cx * cx + cy * cy) + 40.0F;
        float nearR = Math.min(w, h) * 0.04F;
        float rot = (time % BEAM_ROTATION_MS) / (float) BEAM_ROTATION_MS * (float) (Math.PI * 2.0);
        float hueBase = (time % BEAM_COLOR_CYCLE_MS) / (float) BEAM_COLOR_CYCLE_MS;
        float step = (float) (Math.PI * 2.0) / BEAM_COUNT;
        VertexConsumer vc = gg.bufferSource().getBuffer(RenderType.gui());
        Matrix4f mat = gg.pose().last().pose();
        for (int i = 0; i < BEAM_COUNT; i++) {
            float a0 = rot + i * step;
            float a1 = a0 + step * BEAM_WIDTH_FACTOR;
            float hue = (hueBase + i / (float) BEAM_COUNT) % 1.0F;
            float[] rgb = LoveOFSzhSwordBGRender.hsbToRgb(hue, 0.85F, 1.0F);
            float bright = (i % 2 == 0) ? 1.0F : 0.55F;
            float aIn = BEAM_NEAR_ALPHA * bright;
            float aOut = BEAM_FAR_ALPHA * bright;
            float cos0 = (float) Math.cos(a0);
            float sin0 = (float) Math.sin(a0);
            float cos1 = (float) Math.cos(a1);
            float sin1 = (float) Math.sin(a1);
            vc.vertex(mat, cx + nearR * cos0, cy + nearR * sin0, 0.0F).color(rgb[0], rgb[1], rgb[2], aIn).endVertex();
            vc.vertex(mat, cx + nearR * cos1, cy + nearR * sin1, 0.0F).color(rgb[0], rgb[1], rgb[2], aIn).endVertex();
            vc.vertex(mat, cx + maxR * cos1, cy + maxR * sin1, 0.0F).color(rgb[0], rgb[1], rgb[2], aOut).endVertex();
            vc.vertex(mat, cx + maxR * cos0, cy + maxR * sin0, 0.0F).color(rgb[0], rgb[1], rgb[2], aOut).endVertex();
        }
    }
    private static void drawCenterGlow(GuiGraphics gg, int w, int h, long time) {
        float cx = w / 2.0F;
        float cy = h / 2.0F;
        float radius = Math.min(w, h) * 0.10F;
        float hue = (time % BEAM_COLOR_CYCLE_MS) / (float) BEAM_COLOR_CYCLE_MS;
        float[] rgb = LoveOFSzhSwordBGRender.hsbToRgb(hue, 0.35F, 1.0F);
        VertexConsumer vc = gg.bufferSource().getBuffer(RenderType.gui());
        Matrix4f mat = gg.pose().last().pose();
        for (int r = 0; r < GLOW_RINGS; r++) {
            float t0 = r / (float) GLOW_RINGS;
            float t1 = (r + 1) / (float) GLOW_RINGS;
            float rIn = radius * t0;
            float rOut = radius * t1;
            float aIn = GLOW_ALPHA_CENTER * (float) Math.cos(t0 * Math.PI / 2.0);
            float aOut = GLOW_ALPHA_CENTER * (float) Math.cos(t1 * Math.PI / 2.0);
            for (int i = 0; i < GLOW_SEGMENTS; i++) {
                float ang0 = (float) (2.0 * Math.PI * i / GLOW_SEGMENTS);
                float ang1 = (float) (2.0 * Math.PI * (i + 1) / GLOW_SEGMENTS);
                float cos0 = (float) Math.cos(ang0);
                float sin0 = (float) Math.sin(ang0);
                float cos1 = (float) Math.cos(ang1);
                float sin1 = (float) Math.sin(ang1);
                vc.vertex(mat, cx + rIn * cos0, cy + rIn * sin0, 0.0F).color(rgb[0], rgb[1], rgb[2], aIn).endVertex();
                vc.vertex(mat, cx + rOut * cos0, cy + rOut * sin0, 0.0F).color(rgb[0], rgb[1], rgb[2], aOut).endVertex();
                vc.vertex(mat, cx + rOut * cos1, cy + rOut * sin1, 0.0F).color(rgb[0], rgb[1], rgb[2], aOut).endVertex();
                vc.vertex(mat, cx + rIn * cos1, cy + rIn * sin1, 0.0F).color(rgb[0], rgb[1], rgb[2], aIn).endVertex();
            }
        }
    }
    private static void drawCards(GuiGraphics gg, int w, int h, long time) {
        float t = time / 1000.0F;
        int base = Math.min(w, h);
        PoseStack pose = gg.pose();
        for (Card c : CARDS) {
            float x = c.nx * w + (float) Math.sin(t * c.driftSpeed + c.phase) * c.driftAmpX;
            float y = c.ny * h + (float) Math.cos(t * c.driftSpeed * 0.9F + c.phase) * c.driftAmpY;
            int size = Math.max(12, Math.round(c.scaleN * base));
            int stripH = COSMIC_HEIGHTS[c.tex];
            int frames = stripH / 16;
            int frame = (int) ((time / CARD_FRAME_MS + c.frameOffset) % frames);
            pose.pushPose();
            pose.translate(x, y, 0.0F);
            pose.mulPose(Axis.ZP.rotation(c.rot0 + t * c.rotSpeed));
            gg.blit(COSMIC_TEXTURES[c.tex], -size / 2, -size / 2, 0.0F, (float) (frame * 16), size, size, 16, stripH);
            pose.popPose();
        }
    }
    private static void drawTitle(GuiGraphics gg, int w, int h, long time) {
        Font font = Minecraft.getInstance().font;
        float scale = Math.max(3.0F, Math.min(12.0F, h / 55.0F));
        scale *= 1.0F + 0.03F * (float) Math.sin(time / 1000.0F * Math.PI);
        int w1 = font.width(TITLE_1);
        int w2 = font.width(TITLE_2);
        int w3 = font.width(TITLE_3);
        float total = (w1 + w2 + w3) * scale;
        PoseStack pose = gg.pose();
        pose.pushPose();
        pose.translate((w - total) / 2.0F, h / 2.0F - 4.0F * scale, 0.0F);
        pose.scale(scale, scale, 1.0F);
        int x = 0;
        gg.drawString(font, TITLE_1, x, 0, TITLE_COLOR, true);
        x += w1;
        gg.drawString(font, TITLE_2, x, 0, TITLE_COLOR_MID, true);
        x += w2;
        gg.drawString(font, TITLE_3, x, 0, TITLE_COLOR, true);
        pose.popPose();
    }
}
