package com.lx.loveofszh.client.render.postprocess;

import com.lx.loveofszh.client.render.cosmic.LOSBakedModelCosmic;

import com.lx.loveofszh.client.render.cosmic.LOSRenderTypes;
import com.lx.loveofszh.client.render.cosmic.LOSRenderUtils;
import com.lx.loveofszh.client.render.cosmic.LOSShaders;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;

import java.util.LinkedList;
import java.util.List;

/**
 * LOS 挥剑拖尾渲染器 — pose 快照 + cosmic 半透明残影。
 * <p>
 * 原理：
 * 1. 激活：onEntitySwing / releaseUsing 时调用 activate()，开启 TRAIL_DURATION_MS 的拖尾窗口
 * 2. 记录：LOSBakedModelCosmic.render 每帧调用 recordPose()，保存当前手持 pose (Matrix4f) + 时间戳
 * 3. 渲染：render 开头调用 renderTrail()，遍历历史 pose，用 cosmic 材质渲染半透明剑形残影
 * - alpha 随帧龄衰减（旧的更透明）
 * - 复用 cosmic shader（星空纹 + 彩虹），残影自带彩虹星空效果
 * - 走 bloom（cosmic 高亮区会被 bloom 提取发光）
 * <p>
 * 限制：
 * - 仅第一人称（render 在 FIRST_PERSON_RIGHT_HAND 时调用）
 * - pose 在 view 空间，挥剑期间玩家大幅转身可能轻微错位（可接受）
 */
public class LOSTrailRenderer {

    /**
     * 最大 pose 快照数（约 12 帧 @ 60fps = 200ms 历史）
     */
    private static final int MAX_SNAPSHOTS = 12;
    /**
     * 拖尾持续时间（ms）
     */
    private static final long TRAIL_DURATION_MS = 500;

    /**
     * pose 快照队列（新帧在队头，旧帧在队尾）
     */
    private static final LinkedList<Matrix4f> snapshots = new LinkedList<>();
    private static final LinkedList<Long> timestamps = new LinkedList<>();

    /**
     * 拖尾激活状态
     */
    private static boolean active = false;
    private static long activeUntil = 0;

    /**
     * 缓存的剑形 cosmic quad（mask sprite bake，避免每帧重建）
     */
    private static List<BakedQuad> cachedTrailQuads;
    private static ResourceLocation cachedMaskTexture;

    /**
     * 激活拖尾（挥剑/释放时调用）。
     * 清空旧快照，从新动作开始记录。
     */
    public static void activate() {
        active = true;
        activeUntil = System.currentTimeMillis() + TRAIL_DURATION_MS;
        snapshots.clear();
        timestamps.clear();
    }

    /**
     * 记录当前手持 pose（LOSBakedModelCosmic.render 开头调用）。
     * 只在拖尾激活时记录，避免无谓开销。
     */
    public static void recordPose(Matrix4f pose) {
        if (!active) return;
        long now = System.currentTimeMillis();
        snapshots.addFirst(new Matrix4f(pose));
        timestamps.addFirst(now);
        // 移除超时快照
        while (!timestamps.isEmpty() && now - timestamps.getLast() > TRAIL_DURATION_MS) {
            snapshots.removeLast();
            timestamps.removeLast();
        }
        // 限制最大数量
        while (snapshots.size() > MAX_SNAPSHOTS) {
            snapshots.removeLast();
            timestamps.removeLast();
        }
    }

    /**
     * 渲染拖尾残影（LOSBakedModelCosmic.render 开头，recordPose 后，当前剑渲染前调用）。
     * 遍历历史 pose，用 cosmic 材质渲染半透明剑形。
     */
    public static void renderTrail(PoseStack poseStack, MultiBufferSource bufferSource,
                                   ItemStack stack, int packedLight, int packedOverlay,
                                   ItemRenderer itemRenderer, Minecraft mc, boolean isGui,
                                   ResourceLocation maskTexture) {
        if (isGui || !active) return;

        long now = System.currentTimeMillis();
        if (now > activeUntil || snapshots.isEmpty()) {
            active = false;
            snapshots.clear();
            timestamps.clear();
            return;
        }

        // cosmic shader 未就绪时跳过
        if (LOSShaders.cosmicShader == null || LOSShaders.opacityUniform == null) return;

        // 准备剑形 cosmic quad（使用剑身 mask sprite，缓存复用）
        List<BakedQuad> trailQuads = ensureTrailQuads(mc, maskTexture);
        if (trailQuads == null || trailQuads.isEmpty()) return;

        // 遍历历史 pose（从旧到新），渲染半透明残影
        for (int i = snapshots.size() - 1; i >= 0; i--) {
            Matrix4f historicalPose = snapshots.get(i);
            long age = now - timestamps.get(i);
            // alpha 随帧龄线性衰减
            float alpha = 1.0F - (float) age / TRAIL_DURATION_MS;
            if (alpha <= 0.05F) continue;

            poseStack.pushPose();
            // 替换为历史 pose（pushPose 已保存当前 pose，popPose 会恢复）
            poseStack.last().pose().set(historicalPose);
            // 残影透明度（比当前剑更透明）
            LOSShaders.opacityUniform.set(alpha * 0.4F);
            VertexConsumer vertexConsumer = bufferSource.getBuffer(LOSRenderTypes.COSMIC_TRAIL_TYPE);
            itemRenderer.renderQuadList(poseStack, vertexConsumer, trailQuads, stack, packedLight, packedOverlay);
            poseStack.popPose();

            // 每段单独提交，确保该段使用自己的 opacity uniform
            if (bufferSource instanceof MultiBufferSource.BufferSource bs) {
                bs.endBatch(LOSRenderTypes.COSMIC_TRAIL_TYPE);
            }
        }

        // 恢复 opacity（当前剑渲染需要 1.0）
        LOSShaders.opacityUniform.set(1.0F);
    }

    /**
     * 获取/缓存剑形 cosmic trail quad（mask sprite bake）
     */
    private static List<BakedQuad> ensureTrailQuads(Minecraft mc, ResourceLocation maskTexture) {
        if (cachedTrailQuads != null && maskTexture.equals(cachedMaskTexture)) return cachedTrailQuads;
        try {
            TextureAtlasSprite maskSprite = mc.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(maskTexture);
            cachedTrailQuads = LOSRenderUtils.bakeItem(new TextureAtlasSprite[]{maskSprite});
            cachedMaskTexture = maskTexture;
        } catch (Throwable e) {
            System.err.println("[LOS] TrailRenderer: failed to bake trail quads: " + e.getMessage());
            cachedTrailQuads = null;
        }
        return cachedTrailQuads;
    }

    public static boolean isActive() {
        return active;
    }
}
