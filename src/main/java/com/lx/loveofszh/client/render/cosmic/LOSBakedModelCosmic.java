package com.lx.loveofszh.client.render.cosmic;

import com.lx.loveofszh.client.render.postprocess.LOSMaskRenderer;
import com.lx.loveofszh.client.render.postprocess.LOSTrailRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

public class LOSBakedModelCosmic extends LOSBakedModelRenderer {

    // ==================== 彩虹描边配置参数 ====================
    /**
     * 视图空间 XY 偏移量（0.015 = 较细描边，缓解斜视角厚边）
     */
    private static final float OUTLINE_OFFSET = 0.015F;
    /**
     * 色相循环周期（毫秒），5000ms = 5秒一圈彩虹
     */
    private static final long OUTLINE_HUE_CYCLE_MS = 5000L;
    /**
     * 描边透明度（0.0~1.0）
     */
    private static final float OUTLINE_ALPHA = 1.0F;
    /**
     * 色彩饱和度（0.0~1.0，0.85 = 微降，保持鲜明但不刺眼）
     */
    private static final float OUTLINE_SATURATION = 0.85F;
    /**
     * 色彩亮度（0.0~1.0，1.0 = 最亮）
     */
    private static final float OUTLINE_BRIGHTNESS = 1.0F;

    private final ResourceLocation maskTexture;

    public LOSBakedModelCosmic(BakedModel bakedModel, ResourceLocation maskTexture) {
        super(bakedModel);
        this.maskTexture = maskTexture;
    }

    @Override
    public void render(ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack poseStack, MultiBufferSource multiBufferSource, int packedLight, int packedOverlay, BakedModel model) {
        Minecraft mc = Minecraft.getInstance();
        ItemRenderer itemRenderer = mc.getItemRenderer();
        TextureAtlas textureAtlas = mc.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS);

        boolean isGui = context == ItemDisplayContext.GUI || context == ItemDisplayContext.FIXED;

        boolean hasShader = LOSShaders.cosmicShader != null && LOSShaders.timeUniform != null && LOSShaders.cosmicuvsUniform != null
                && LOSShaders.opacityUniform != null && LOSShaders.yawUniform != null && LOSShaders.pitchUniform != null
                && LOSShaders.externalScaleUniform != null;

        // 设置 cosmic shader uniforms
        if (hasShader) {
            float yaw = 0.0F;
            float pitch = 0.0F;
            float scale = 1.0F;

            if (LOSShaders.cosmicInventoryRender || context == ItemDisplayContext.GUI) {
                scale = 100.0F;
            } else {
                yaw = (float) ((mc.player.getYRot() * 2.0F) * Math.PI / 360.0D);
                pitch = -((float) ((mc.player.getXRot() * 2.0F) * Math.PI / 360.0D));
            }

            if (mc.level != null) {
                LOSShaders.timeUniform.set(mc.level.getGameTime() % Integer.MAX_VALUE);
            }
            LOSShaders.yawUniform.set(yaw);
            LOSShaders.pitchUniform.set(pitch);
            LOSShaders.externalScaleUniform.set(scale);
            LOSShaders.opacityUniform.set(1.0F);
            LOSShaders.cosmicuvsUniform.set(LOSShaders.COSMIC_UVS);
        }

        // 拖尾：记录当前 pose + 渲染历史残影（仅手持，非 GUI）
        // recordPose 保存当前帧 pose，renderTrail 用历史 pose 渲染半透明 cosmic 残影
        if (!isGui) {
            LOSTrailRenderer.recordPose(poseStack.last().pose());
            LOSTrailRenderer.renderTrail(poseStack, multiBufferSource, stack, packedLight, packedOverlay, itemRenderer, mc, isGui, maskTexture);
        }

        // GUI 特效层：五角星  光芒  cosmic pentagram
        if (isGui) {
            LoveOFSzhSwordBGRender.render(poseStack, multiBufferSource, context);
            LoveOFSzhSwordBGRender.renderGlow(poseStack, multiBufferSource);

            if (hasShader) {
                TextureAtlasSprite whiteSprite = LOSShaders.WHITE_SPRITE;
                if (whiteSprite == null) {
                    whiteSprite = mc.getTextureAtlas(InventoryMenu.BLOCK_ATLAS)
                            .apply(ResourceLocation.tryBuild("loveofszh", "misc/white"));
                }
                float u0 = whiteSprite.getU0();
                float v0 = whiteSprite.getV0();
                float u1 = whiteSprite.getU1();
                float v1 = whiteSprite.getV1();

                // 彩色50%星空50%
                LOSShaders.opacityUniform.set(0.5F);
                LoveOFSzhSwordBGRender.renderCosmicPentagram(poseStack, multiBufferSource, u0, v0, u1, v1, packedLight);
                if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
                    ((MultiBufferSource.BufferSource) multiBufferSource).endBatch(LOSRenderTypes.COSMIC_PENTAGRAM_TYPE);
                }
                LOSShaders.opacityUniform.set(1.0F);
            }
        }

        // 剑模型
        for (BakedModel passModel : model.getRenderPasses(stack, true)) {
            for (RenderType renderType : passModel.getRenderTypes(stack, true)) {
                itemRenderer.renderModelLists(passModel, stack, packedLight, packedOverlay, poseStack, multiBufferSource.getBuffer(renderType));
            }
        }

        // 刷新剑模型缓冲区
        if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
            ((MultiBufferSource.BufferSource) multiBufferSource).endBatch();
        }

        // 剑身彩虹描边（仅第一人称/第三人称，不在GUI中显示）
        if (!isGui) {
            renderRainbowOutline(poseStack, multiBufferSource, model, stack, mc, packedLight, packedOverlay, itemRenderer);
        }

        // cosmic 覆盖层（仅手持时，不在GUI/悬停中）
        if (hasShader && !isGui) {
            LOSShaders.opacityUniform.set(1.0F);

            TextureAtlasSprite maskSprite = textureAtlas.getSprite(this.maskTexture);
            TextureAtlasSprite[] textureAtlasSprites = new TextureAtlasSprite[]{maskSprite};

            VertexConsumer vertexConsumer = multiBufferSource.getBuffer(LOSRenderTypes.COSMIC_RENDER_TYPE);
            itemRenderer.renderQuadList(poseStack, vertexConsumer, LOSRenderUtils.bakeItem(textureAtlasSprites), stack, packedLight, packedOverlay);

            if (multiBufferSource instanceof MultiBufferSource.BufferSource) {
                ((MultiBufferSource.BufferSource) multiBufferSource).endBatch();
            }
        }
    }

    /**
     * 渲染剑身彩虹描边（Inverted Hull 反转外壳 + 视图空间 XY 偏移 + 自定义 Rainbow Outline 着色器）
     * <p>
     * 视图空间偏移方案（B4，解决 B3 厚边视角依赖残留 + 径向不对称）：
     * 1. 原模型已渲染并写入深度缓冲区（透明像素被 alpha 测试丢弃，不写深度）
     * 2. 顶点写【模型空间】坐标，着色器内做 ModelViewMat 变换  视图空间
     * - 着色器 ModelViewMat 由 RenderSystem 在 draw 时自动设置，时机正确
     * - 避开 B2 的 getModelViewMatrix 时机坑（Java 端预变换导致双重变换  描边消失）
     * 3. 着色器在视图空间 XY（=屏幕平面）做偏移：
     * - 视线方向是 -Z，XY 偏移天然清零视线分量  与朝向无关消厚边
     * - 法线 XY 为主：垂直于边  等宽（解决径向不对称，端头边也能推出）
     * - 翻转对立法线：前后大面同向偏移  无厚边
     * - centervertex 兜底：薄片正对镜头、法线 XY0 退化时不塌缩
     * 4. LEQUAL 深度测试 + glCullFace(GL_FRONT)：背面在原模型内被挡，只在轮廓外露出
     * 5. 自定义 rainbow_outline 着色器：fsh 纹理只贡献 alpha（裁形状），RGB 用顶点彩虹色
     * 6. 顶点色相基于模型空间位置梯度（沿长度80% + 宽度20%），分布均匀、过渡平滑
     */
    private void renderRainbowOutline(PoseStack poseStack, MultiBufferSource multiBufferSource,
                                      BakedModel model, ItemStack stack, Minecraft mc,
                                      int packedLight, int packedOverlay, ItemRenderer itemRenderer) {
        // 收集模型所有 quad
        List<BakedQuad> allQuads = new ArrayList<>();
        RandomSource random = RandomSource.create();
        for (BakedModel passModel : model.getRenderPasses(stack, true)) {
            for (Direction dir : Direction.values()) {
                random.setSeed(42L);
                allQuads.addAll(passModel.getQuads(null, dir, random));
            }
            random.setSeed(42L);
            allQuads.addAll(passModel.getQuads(null, null, random));
        }
        if (allQuads.isEmpty()) return;

        // 自定义彩虹描边着色器未就绪时跳过（避免 NPE）
        if (LOSShaders.rainbowOutlineShader == null) return;

        // 先 flush 现有缓冲区，确保原模型深度已写入深度缓冲区
        if (multiBufferSource instanceof MultiBufferSource.BufferSource bs) {
            bs.endBatch();
        }

        // 计算模型包围盒中心（模型空间，作为 Center uniform 传给着色器）
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (BakedQuad quad : allQuads) {
            int[] vertices = quad.getVertices();
            int vertexSize = 8;
            int vertexCount = vertices.length / vertexSize;
            for (int i = 0; i < vertexCount; i++) {
                float x = Float.intBitsToFloat(vertices[i * vertexSize + 0]);
                float y = Float.intBitsToFloat(vertices[i * vertexSize + 1]);
                float z = Float.intBitsToFloat(vertices[i * vertexSize + 2]);
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                if (z < minZ) minZ = z;
                if (z > maxZ) maxZ = z;
            }
        }
        float cx = (minX + maxX) * 0.5F;
        float cy = (minY + maxY) * 0.5F;
        float cz = (minZ + maxZ) * 0.5F;

        // 模型空间尺寸（用于色相位置归一化）
        float modelLength = maxY - minY;
        float modelWidth = maxX - minX;

        // 时间偏移：色相随时间循环
        long time = System.currentTimeMillis();
        float hueOffset = (time % OUTLINE_HUE_CYCLE_MS) / (float) OUTLINE_HUE_CYCLE_MS;

        // 使用 BLOCK 格式（含 UV 坐标），配合自定义 rainbow_outline 着色器做 alpha 测试
        // 顶点写【模型空间】坐标，着色器内做 ModelViewMat 变换 + 视图空间 XY 偏移
        Tesselator tesselator = Tesselator.getInstance();
        BufferBuilder buffer = tesselator.getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
        // 关键修复：Tesselator 的 BufferBuilder 是共享单例，如果之前的渲染调用
        // 设置了 defaultColor 且没 unset，我们的 .color() 调用会被静默忽略  白边
        buffer.unsetDefaultColor();

        for (BakedQuad quad : allQuads) {
            int[] vertices = quad.getVertices();
            int vertexSize = 8;
            int vertexCount = vertices.length / vertexSize;
            if (vertexCount < 3) continue;

            for (int i = 0; i < vertexCount; i++) {
                float x = Float.intBitsToFloat(vertices[i * vertexSize + 0]);
                float y = Float.intBitsToFloat(vertices[i * vertexSize + 1]);
                float z = Float.intBitsToFloat(vertices[i * vertexSize + 2]);
                // 读取原始 UV 坐标（用于纹理 alpha 采样）
                float u = Float.intBitsToFloat(vertices[i * vertexSize + 4]);
                float v = Float.intBitsToFloat(vertices[i * vertexSize + 5]);

                // 读取法线（传给着色器，用于视图空间法线 XY 偏移 + 翻转对立法线）
                int normalPacked = vertices[i * vertexSize + 7];
                float nx = ((byte) (normalPacked & 0xFF)) / 127.0F;
                float ny = ((byte) ((normalPacked >> 8) & 0xFF)) / 127.0F;
                float nz = ((byte) ((normalPacked >> 16) & 0xFF)) / 127.0F;

                // 色相基于模型空间位置梯度（沿长度方向为主，宽度方向为辅）
                // 优点：分布均匀（不依赖极角，细长形状不再挤在一侧）
                //       过渡平滑（位置连续变化，拐角处不跳变）
                float normalizedLength = (y - minY) / (modelLength + 0.001F);
                float normalizedWidth = (x - minX) / (modelWidth + 0.001F);
                float hue = (hueOffset + normalizedLength * 0.9F + normalizedWidth * 0.1F) % 1.0F;
                if (hue < 0) hue += 1.0F;
                float[] rgb = hsbToRgb(hue, OUTLINE_SATURATION, OUTLINE_BRIGHTNESS);

                // 写入 BLOCK 格式顶点：position(模型空间) + rainbow color + UV(原纹理) + overlay + lightmap + normal
                // 注意：Position 写模型空间坐标，着色器 vsh 内做 ModelViewMat 变换 + 视图空间 XY 偏移
                buffer.vertex(x, y, z)
                        .color(rgb[0], rgb[1], rgb[2], OUTLINE_ALPHA)
                        .uv(u, v)
                        .overlayCoords(0, 10)
                        .uv2(240, 240)
                        .normal(nx, ny, nz)
                        .endVertex();
            }
        }

        LOSMaskRenderer.recordOutline(allQuads, poseStack.last().pose(),
                RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix(),
                RenderSystem.getVertexSorting(), cx, cy, cz, OUTLINE_OFFSET, hueOffset,
                minX, minY, minZ, modelLength, modelWidth);

        // 设置渲染状态：
        // - 自定义 rainbow_outline 着色器：vsh 视图空间 XY 偏移，fsh 纹理只贡献 alpha
        // - 绑定方块图集：和原模型用同一张纹理（仅用于 alpha 采样）
        // - LEQUAL 深度测试 + depthMask(false)：靠原模型深度遮挡，只露轮廓
        // - glCullFace(GL_FRONT)：剔除前面，只画背面

        // 关键修复：同步 poseStack 到 RenderSystem.getModelViewStack()
        // B4 把变换交给着色器（vsh 做 ModelViewMat * Position），但 Tesselator 立即绘制时
        // RenderSystem.getModelViewMatrix() 可能是 identity（不是 poseStack）→ viewPos = modelPos
        // （没经过手持旋转）→ 位置错 → 描边飞出/被深度吃掉 → 消失。必须显式同步。
        RenderSystem.getModelViewStack().pushPose();
        RenderSystem.getModelViewStack().setIdentity();
        RenderSystem.getModelViewStack().last().pose().mul(poseStack.last().pose());
        RenderSystem.applyModelViewMatrix();

        RenderSystem.setShader(() -> LOSShaders.rainbowOutlineShader);
        RenderSystem.setShaderTexture(0, InventoryMenu.BLOCK_ATLAS);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

        // 设置 Center 和 Offset uniform（视图空间偏移参数，传给 vsh）
        if (LOSShaders.centerUniform != null) {
            LOSShaders.centerUniform.set(cx, cy, cz);
        }
        if (LOSShaders.offsetUniform != null) {
            LOSShaders.offsetUniform.set(OUTLINE_OFFSET);
        }

        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL);
        RenderSystem.depthMask(false);
        RenderSystem.enableCull();
        org.lwjgl.opengl.GL11.glCullFace(org.lwjgl.opengl.GL11.GL_FRONT);

        tesselator.end();

        // 恢复渲染状态
        org.lwjgl.opengl.GL11.glCullFace(org.lwjgl.opengl.GL11.GL_BACK);
        RenderSystem.disableCull();
        RenderSystem.depthMask(true);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.disableBlend();

        // 恢复 ModelViewStack（pop 掉同步的 poseStack，避免影响后续渲染）
        RenderSystem.getModelViewStack().popPose();
        RenderSystem.applyModelViewMatrix();
    }

    private static float[] hsbToRgb(float hue, float saturation, float brightness) {
        float r, g, b;
        if (saturation == 0) {
            r = g = b = brightness;
        } else {
            float h = (hue - (float) Math.floor(hue)) * 6.0F;
            float f = h - (float) Math.floor(h);
            float p = brightness * (1.0F - saturation);
            float q = brightness * (1.0F - saturation * f);
            float t = brightness * (1.0F - saturation * (1.0F - f));
            switch ((int) h) {
                case 0:
                    r = brightness;
                    g = t;
                    b = p;
                    break;
                case 1:
                    r = q;
                    g = brightness;
                    b = p;
                    break;
                case 2:
                    r = p;
                    g = brightness;
                    b = t;
                    break;
                case 3:
                    r = p;
                    g = q;
                    b = brightness;
                    break;
                case 4:
                    r = t;
                    g = p;
                    b = brightness;
                    break;
                default:
                    r = brightness;
                    g = p;
                    b = q;
                    break;
            }
        }
        return new float[]{r, g, b};
    }
}