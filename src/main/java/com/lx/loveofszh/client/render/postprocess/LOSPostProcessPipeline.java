package com.lx.loveofszh.client.render.postprocess;

import com.lx.loveofszh.item.LoveOFSzhSword;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;

/**
 * LOS 后处理管线：在 GameRenderer.render RETURN 时绘制屏幕空间粒子，
 * 将本帧记录的彩虹描边和 POSITION_COLOR 几何重放到共享 source target，
 * 再执行 separable blur 并合成回主 framebuffer。
 */
public class LOSPostProcessPipeline {

    /**
     * 后处理总开关（false = 完全跳过，旧 Inverted Hull 描边可独立启用对比）
     */
    private static boolean enabled = true;

    /**
     * Debug 可视化开关（true = mask 显示到屏幕角落，验证剑形状）
     */
    private static boolean debugEnabled = false;

    /**
     * Debug 显示区域大小（屏幕右下角，占屏幕 1/4）
     */
    private static final int DEBUG_SIZE_DIVISOR = 4;
    private static final int DEBUG_MARGIN = 10;

    /**
     * 在 GameRenderer.render RETURN 时由两套并行入口调用，使用 nanoTime 去重。
     */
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
        // 只在当前帧记录到指定发光源时执行；第一次入口 flush 后会清空任务，
        // 第二套 Mixin 的同帧入口会直接跳过，避免重复 Bloom 合成。
        if (!enabled || !LOSMaskRenderer.hasTasks()) return;

        RenderSystem.assertOnRenderThread();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        try {
            // ① SOURCE PASS：一次 clear 后重放彩虹描边和通用彩色几何
            LOSMaskTarget maskTarget = LOSMaskTarget.getInstance();
            LOSMaskRenderer.flushToMask(maskTarget);

            // bloom 已移除（导致 LOS 物品栏黑屏），仅保留 mask 渲染用于 debug
            mc.getMainRenderTarget().bindWrite(true);

            // ② DEBUG：source 颜色纹理 blit 到屏幕右下角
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
