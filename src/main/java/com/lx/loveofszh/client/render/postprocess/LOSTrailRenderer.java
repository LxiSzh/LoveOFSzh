package com.lx.loveofszh.client.render.postprocess;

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


public class LOSTrailRenderer {


    private static final int MAX_SNAPSHOTS = 12;


    private static final long TRAIL_DURATION_MS = 500;


    private static final LinkedList<Matrix4f> snapshots = new LinkedList<>();
    private static final LinkedList<Long> timestamps = new LinkedList<>();


    private static boolean active = false;
    private static long activeUntil = 0;


    private static List<BakedQuad> cachedTrailQuads;
    private static ResourceLocation cachedMaskTexture;


    public static void activate() {
        active = true;
        activeUntil = System.currentTimeMillis() + TRAIL_DURATION_MS;
        snapshots.clear();
        timestamps.clear();
    }


    public static void recordPose(Matrix4f pose) {
        if (!active) return;
        long now = System.currentTimeMillis();
        snapshots.addFirst(new Matrix4f(pose));
        timestamps.addFirst(now);

        while (!timestamps.isEmpty() && now - timestamps.getLast() > TRAIL_DURATION_MS) {
            snapshots.removeLast();
            timestamps.removeLast();
        }

        while (snapshots.size() > MAX_SNAPSHOTS) {
            snapshots.removeLast();
            timestamps.removeLast();
        }
    }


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


        if (LOSShaders.cosmicShader == null || LOSShaders.opacityUniform == null) return;


        List<BakedQuad> trailQuads = ensureTrailQuads(mc, maskTexture);
        if (trailQuads == null || trailQuads.isEmpty()) return;


        for (int i = snapshots.size() - 1; i >= 0; i--) {
            Matrix4f historicalPose = snapshots.get(i);
            long age = now - timestamps.get(i);

            float alpha = 1.0F - (float) age / TRAIL_DURATION_MS;
            if (alpha <= 0.05F) continue;

            poseStack.pushPose();

            poseStack.last().pose().set(historicalPose);

            LOSShaders.opacityUniform.set(alpha * 0.4F);
            VertexConsumer vertexConsumer = bufferSource.getBuffer(LOSRenderTypes.COSMIC_TRAIL_TYPE);
            itemRenderer.renderQuadList(poseStack, vertexConsumer, trailQuads, stack, packedLight, packedOverlay);
            poseStack.popPose();


            if (bufferSource instanceof MultiBufferSource.BufferSource bs) {
                bs.endBatch(LOSRenderTypes.COSMIC_TRAIL_TYPE);
            }
        }


        LOSShaders.opacityUniform.set(1.0F);
    }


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
