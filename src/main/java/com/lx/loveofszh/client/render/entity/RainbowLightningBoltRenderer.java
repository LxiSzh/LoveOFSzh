package com.lx.loveofszh.client.render.entity;
import com.lx.loveofszh.client.render.cosmic.LOSRenderTypes;
import com.lx.loveofszh.client.render.cosmic.LOSShaders;
import com.lx.loveofszh.client.render.postprocess.LOSMaskRenderer;
import com.lx.loveofszh.entity.RainbowLightningBolt;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.joml.Matrix4f;
import java.util.List;
@OnlyIn(Dist.CLIENT)
public class RainbowLightningBoltRenderer extends EntityRenderer<RainbowLightningBolt> {
    private static final float STAR_WIDTH = 0.91F;
    private static final float COSMIC_SCALE = 3.0F;
    private static final float COSMIC_OPACITY = 0.25F;
    public RainbowLightningBoltRenderer(EntityRendererProvider.Context context) {
        super(context);
    }
    @Override
    public void render(RainbowLightningBolt lightning, float entityYaw, float partialTicks, PoseStack poseStack,
                       MultiBufferSource buffer, int packedLight) {
        float[] afloat = new float[8];
        float[] afloat1 = new float[8];
        float f = 0.0F;
        float f1 = 0.0F;
        RandomSource randomsource = RandomSource.create(lightning.seed);
        for (int i = 7; i >= 0; i--) {
            afloat[i] = f;
            afloat1[i] = f1;
            f += randomsource.nextInt(11) - 5;
            f1 += randomsource.nextInt(11) - 5;
        }
        float timeOffset = (float) (System.currentTimeMillis() % 2000L) / 2000.0F;
        VertexConsumer vertexconsumer = buffer.getBuffer(RenderType.lightning());
        List<LOSMaskRenderer.ColorVertex> sourceVertices = LOSMaskRenderer.colorVertices();
        Matrix4f matrix4f = poseStack.last().pose();
        for (int j = 0; j < 4; j++) {
            RandomSource randomsource1 = RandomSource.create(lightning.seed);
            for (int k = 0; k < 3; k++) {
                int l = 7;
                int i1 = 0;
                if (k > 0) {
                    l = 7 - k;
                }
                if (k > 0) {
                    i1 = l - 2;
                }
                float f2 = afloat[l] - f;
                float f3 = afloat1[l] - f1;
                for (int j1 = l; j1 >= i1; j1--) {
                    float f4 = f2;
                    float f5 = f3;
                    if (k == 0) {
                        f2 += randomsource1.nextInt(11) - 5;
                        f3 += randomsource1.nextInt(11) - 5;
                    } else {
                        f2 += randomsource1.nextInt(31) - 15;
                        f3 += randomsource1.nextInt(31) - 15;
                    }
                    float f10 = 0.1F + j * 0.2F;
                    if (k == 0) {
                        f10 *= j1 * 0.1F + 1.0F;
                    }
                    float f11 = 0.1F + j * 0.2F;
                    if (k == 0) {
                        f11 *= (j1 - 1.0F) * 0.1F + 1.0F;
                    }
                    quadRainbow(matrix4f, vertexconsumer, sourceVertices, f2, f3, j1, f4, f5, f10, f11, timeOffset, false, false, true, false);
                    quadRainbow(matrix4f, vertexconsumer, sourceVertices, f2, f3, j1, f4, f5, f10, f11, timeOffset, true, false, true, true);
                    quadRainbow(matrix4f, vertexconsumer, sourceVertices, f2, f3, j1, f4, f5, f10, f11, timeOffset, true, true, false, true);
                    quadRainbow(matrix4f, vertexconsumer, sourceVertices, f2, f3, j1, f4, f5, f10, f11, timeOffset, false, true, false, false);
                }
            }
        }
        LOSMaskRenderer.recordColor(VertexFormat.Mode.QUADS, sourceVertices, matrix4f);
        renderCosmicStars(poseStack, buffer, afloat, afloat1, f, f1, lightning.seed);
    }
    @Override
    public ResourceLocation getTextureLocation(RainbowLightningBolt entity) {
        return TextureAtlas.LOCATION_BLOCKS;
    }
    private void renderCosmicStars(PoseStack poseStack, MultiBufferSource buffer,
                                     float[] pathX, float[] pathZ, float baseX, float baseZ, long seed) {
        if (LOSShaders.cosmicShader == null || LOSShaders.timeUniform == null
                || LOSShaders.cosmicuvsUniform == null || LOSShaders.opacityUniform == null
                || LOSShaders.yawUniform == null || LOSShaders.pitchUniform == null
                || LOSShaders.externalScaleUniform == null
                || LOSShaders.COSMIC_SPRITES[0] == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        float yaw = 0.0F;
        float pitch = 0.0F;
        if (mc.player != null) {
            yaw = (float) ((mc.player.getYRot() * 2.0F) * Math.PI / 360.0D);
            pitch = -((float) ((mc.player.getXRot() * 2.0F) * Math.PI / 360.0D));
        }
        if (mc.level != null) {
            LOSShaders.timeUniform.set(mc.level.getGameTime() % Integer.MAX_VALUE);
        }
        LOSShaders.yawUniform.set(yaw);
        LOSShaders.pitchUniform.set(pitch);
        LOSShaders.externalScaleUniform.set(COSMIC_SCALE);
        LOSShaders.opacityUniform.set(COSMIC_OPACITY);
        LOSShaders.cosmicuvsUniform.set(LOSShaders.COSMIC_UVS);
        TextureAtlasSprite whiteSprite = LOSShaders.WHITE_SPRITE;
        if (whiteSprite == null) {
            whiteSprite = mc.getTextureAtlas(InventoryMenu.BLOCK_ATLAS)
                    .apply(ResourceLocation.tryBuild("loveofszh", "misc/white"));
        }
        float u0 = whiteSprite.getU0();
        float v0 = whiteSprite.getV0();
        float u1 = whiteSprite.getU1();
        float v1 = whiteSprite.getV1();
        VertexConsumer consumer = buffer.getBuffer(LOSRenderTypes.COSMIC_LIGHTNING_TYPE);
        Matrix4f mat = poseStack.last().pose();
        int light = 15728880;
        float w = STAR_WIDTH;
        RandomSource randomsource = RandomSource.create(seed);
        for (int k = 0; k < 3; k++) {
            int l = 7;
            int i1 = 0;
            if (k > 0) {
                l = 7 - k;
                i1 = l - 2;
            }
            float f2 = pathX[l] - baseX;
            float f3 = pathZ[l] - baseZ;
            for (int j1 = l; j1 >= i1; j1--) {
                float topX = f2;
                float topZ = f3;
                float topY = (j1 + 1) * 16.0F;
                if (k == 0) {
                    f2 += randomsource.nextInt(11) - 5;
                    f3 += randomsource.nextInt(11) - 5;
                } else {
                    f2 += randomsource.nextInt(31) - 15;
                    f3 += randomsource.nextInt(31) - 15;
                }
                float botX = f2;
                float botZ = f3;
                float botY = j1 * 16.0F;
                renderCosmicQuadBox(consumer, mat, topX, topZ, topY, botX, botZ, botY, w, u0, v0, u1, v1, light);
            }
        }
    }
    private static void renderCosmicQuadBox(VertexConsumer consumer, Matrix4f mat,
                                              float x1, float z1, float y1,
                                              float x2, float z2, float y2,
                                              float w, float u0, float v0, float u1, float v1, int light) {
        consumer.vertex(mat, x1 - w, y1, z1 + w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v0).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
        consumer.vertex(mat, x1 + w, y1, z1 + w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v0).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
        consumer.vertex(mat, x2 + w, y2, z2 + w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v1).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
        consumer.vertex(mat, x2 - w, y2, z2 + w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v1).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, 1.0F).endVertex();
        consumer.vertex(mat, x1 + w, y1, z1 - w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v0).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, -1.0F).endVertex();
        consumer.vertex(mat, x1 - w, y1, z1 - w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v0).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, -1.0F).endVertex();
        consumer.vertex(mat, x2 - w, y2, z2 - w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v1).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, -1.0F).endVertex();
        consumer.vertex(mat, x2 + w, y2, z2 - w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v1).overlayCoords(0, 0).uv2(light).normal(0.0F, 0.0F, -1.0F).endVertex();
        consumer.vertex(mat, x1 + w, y1, z1 + w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v0).overlayCoords(0, 0).uv2(light).normal(1.0F, 0.0F, 0.0F).endVertex();
        consumer.vertex(mat, x1 + w, y1, z1 - w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v0).overlayCoords(0, 0).uv2(light).normal(1.0F, 0.0F, 0.0F).endVertex();
        consumer.vertex(mat, x2 + w, y2, z2 - w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v1).overlayCoords(0, 0).uv2(light).normal(1.0F, 0.0F, 0.0F).endVertex();
        consumer.vertex(mat, x2 + w, y2, z2 + w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v1).overlayCoords(0, 0).uv2(light).normal(1.0F, 0.0F, 0.0F).endVertex();
        consumer.vertex(mat, x1 - w, y1, z1 - w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v0).overlayCoords(0, 0).uv2(light).normal(-1.0F, 0.0F, 0.0F).endVertex();
        consumer.vertex(mat, x1 - w, y1, z1 + w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v0).overlayCoords(0, 0).uv2(light).normal(-1.0F, 0.0F, 0.0F).endVertex();
        consumer.vertex(mat, x2 - w, y2, z2 + w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u1, v1).overlayCoords(0, 0).uv2(light).normal(-1.0F, 0.0F, 0.0F).endVertex();
        consumer.vertex(mat, x2 - w, y2, z2 - w).color(1.0F, 1.0F, 1.0F, 1.0F).uv(u0, v1).overlayCoords(0, 0).uv2(light).normal(-1.0F, 0.0F, 0.0F).endVertex();
    }
    private static void quadRainbow(
            Matrix4f matrix4f,
            VertexConsumer vertexconsumer,
            List<LOSMaskRenderer.ColorVertex> sourceVertices,
            float f2, float f3, int j1,
            float f4, float f5,
            float f10, float f11,
            float timeOffset,
            boolean b1, boolean b2, boolean b3, boolean b4) {
        float totalHeight = 128.0F;
        float y1 = j1 * 16;
        float y2 = (j1 + 1) * 16;
        float[] color1 = getGradientColor(y1, totalHeight, timeOffset);
        float[] color2 = getGradientColor(y2, totalHeight, timeOffset);
        emitRainbowVertex(matrix4f, vertexconsumer, sourceVertices,
                f2 + (b1 ? f11 : -f11), y1, f3 + (b2 ? f11 : -f11), color1);
        emitRainbowVertex(matrix4f, vertexconsumer, sourceVertices,
                f4 + (b1 ? f10 : -f10), y2, f5 + (b2 ? f10 : -f10), color2);
        emitRainbowVertex(matrix4f, vertexconsumer, sourceVertices,
                f4 + (b3 ? f10 : -f10), y2, f5 + (b4 ? f10 : -f10), color2);
        emitRainbowVertex(matrix4f, vertexconsumer, sourceVertices,
                f2 + (b3 ? f11 : -f11), y1, f3 + (b4 ? f11 : -f11), color1);
    }
    private static void emitRainbowVertex(Matrix4f matrix, VertexConsumer consumer,
                                           List<LOSMaskRenderer.ColorVertex> sourceVertices,
                                           float x, float y, float z, float[] color) {
        consumer.vertex(matrix, x, y, z).color(color[0], color[1], color[2], 0.5F).endVertex();
        LOSMaskRenderer.addColorVertex(sourceVertices, x, y, z, color[0], color[1], color[2], 0.5F);
    }

    private static float[] getGradientColor(float y, float totalHeight, float timeOffset) {
        float progress = y / totalHeight;
        progress = 1.0F - progress;
        float hue = progress * 0.85F;
        int rgb = java.awt.Color.HSBtoRGB(hue, 1.0F, 1.0F);
        float red = (rgb >> 16 & 0xFF) / 255.0F;
        float green = (rgb >> 8 & 0xFF) / 255.0F;
        float blue = (rgb & 0xFF) / 255.0F;
        return new float[]{red, green, blue};
    }
}