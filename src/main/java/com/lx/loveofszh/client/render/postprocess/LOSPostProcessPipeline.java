package com.lx.loveofszh.client.render.postprocess;

import com.lx.loveofszh.item.LoveOFSzhSword;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;


public class LOSPostProcessPipeline {


    private static boolean enabled = true;


    private static boolean debugEnabled = false;


    private static final int DEBUG_SIZE_DIVISOR = 4;
    private static final int DEBUG_MARGIN = 10;


    private static long lastFrame;

    public static void run() {
        run(0.0F, System.nanoTime());
    }

    public static void run(float partialTick, long nanoTime) {
        if (lastFrame == nanoTime) return;
        lastFrame = nanoTime;
        if (LoveOFSzhSword.FuckRender) {
            LOSMaskRenderer.clearTasks();
            return;
        }
        LOSParticleRenderer.render(partialTick);


        if (!enabled || !LOSMaskRenderer.hasTasks()) return;

        RenderSystem.assertOnRenderThread();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        try {

            LOSMaskTarget maskTarget = LOSMaskTarget.getInstance();
            LOSMaskRenderer.flushToMask(maskTarget);


            mc.getMainRenderTarget().bindWrite(true);


            if (debugEnabled) {
                int screenW = mc.getWindow().getWidth();
                int screenH = mc.getWindow().getHeight();
                int drawW = screenW / DEBUG_SIZE_DIVISOR;
                int drawH = screenH / DEBUG_SIZE_DIVISOR;
                int drawX = screenW - drawW - DEBUG_MARGIN;
                int drawY = screenH - drawH - DEBUG_MARGIN;
                maskTarget.debugBlitToScreen(drawX, drawY, drawW, drawH);
            }

        } catch (Throwable e) {
            System.err.println("[LOS] PostProcess pipeline error:");
            e.printStackTrace(System.err);
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean v) {
        enabled = v;
        System.out.println("[LOS] PostProcess pipeline enabled=" + enabled);
    }

    public static boolean isDebugEnabled() {
        return debugEnabled;
    }

    public static void setDebugEnabled(boolean v) {
        debugEnabled = v;
        System.out.println("[LOS] PostProcess debug enabled=" + debugEnabled);
    }
}
