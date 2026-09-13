package com.lx.loveofszh.client.render.cosmic;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

public class LOSRenderTypes {
    public static final RenderType GUI_NO_DEPTH = RenderType.create(
            "loveofszh_gui_no_depth", DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS, 786432, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> net.minecraft.client.renderer.GameRenderer.getPositionColorShader()))
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .createCompositeState(false));
    // 屏幕效果专用：完全忽略深度测试，用于全屏背景
    public static final RenderType SCREEN_OVERLAY = RenderType.create(
            "loveofszh_screen_overlay", DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS, 786432, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> net.minecraft.client.renderer.GameRenderer.getPositionColorShader()))
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .setCullState(RenderStateShard.NO_CULL)
                    .createCompositeState(false));
    // 描边专用：三角形模式，忽略深度
    public static final RenderType OUTLINE_TRIANGLES = RenderType.create(
            "loveofszh_outline_triangles", DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.TRIANGLES, 786432, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> net.minecraft.client.renderer.GameRenderer.getPositionColorShader()))
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .setCullState(RenderStateShard.NO_CULL)
                    .createCompositeState(false));
    // 彩虹描边专用：DEBUG_LINES模式，POSITION_COLOR格式，基础着色器，忽略深度
    public static final RenderType OUTLINE_LINES = RenderType.create(
            "loveofszh_outline_lines", DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.DEBUG_LINES, 256, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> net.minecraft.client.renderer.GameRenderer.getPositionColorShader()))
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .setCullState(RenderStateShard.NO_CULL)
                    .createCompositeState(false));
    public static final RenderType COSMIC_TRAIL_TYPE = RenderType.create(
            ResourceLocation.tryBuild("loveofszh", "cosmic_trail").toString(), DefaultVertexFormat.BLOCK,
            VertexFormat.Mode.QUADS, 2097152, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> LOSShaders.cosmicShader))
                    .setDepthTestState(RenderStateShard.LEQUAL_DEPTH_TEST)
                    .setLightmapState(RenderStateShard.LIGHTMAP)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setTextureState(RenderStateShard.BLOCK_SHEET)
                    .setCullState(RenderStateShard.NO_CULL)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .createCompositeState(true));
    public static final RenderType COSMIC_RENDER_TYPE = RenderType.create(
            ResourceLocation.tryBuild("loveofszh", "cosmic").toString(), DefaultVertexFormat.BLOCK,
            VertexFormat.Mode.QUADS, 2097152, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> LOSShaders.cosmicShader))
                    .setDepthTestState(RenderStateShard.EQUAL_DEPTH_TEST)
                    .setLightmapState(RenderStateShard.LIGHTMAP)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setTextureState(RenderStateShard.BLOCK_SHEET)
                    .createCompositeState(true));
    public static final RenderType COSMIC_PENTAGRAM_TYPE = RenderType.create(
            ResourceLocation.tryBuild("loveofszh", "cosmic_pentagram").toString(), DefaultVertexFormat.BLOCK,
            VertexFormat.Mode.QUADS, 2097152, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> LOSShaders.cosmicShader))
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setLightmapState(RenderStateShard.LIGHTMAP)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setTextureState(RenderStateShard.BLOCK_SHEET)
                    .setCullState(RenderStateShard.NO_CULL)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .createCompositeState(true));
    public static final RenderType COSMIC_LIGHTNING_TYPE = RenderType.create(
            ResourceLocation.tryBuild("loveofszh", "cosmic_lightning").toString(), DefaultVertexFormat.BLOCK,
            VertexFormat.Mode.QUADS, 2097152, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> LOSShaders.cosmicShader))
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setLightmapState(RenderStateShard.LIGHTMAP)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setTextureState(RenderStateShard.BLOCK_SHEET)
                    .setCullState(RenderStateShard.NO_CULL)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .createCompositeState(true));
    /**
     * 后处理描边 mask 专用 RenderType：
     * - BLOCK 格式（含 UV/Normal，兼容 BakedQuad 直接渲染）
     * - maskShader（纯白输出）
     * - LEQUAL 深度测试 + COLOR_DEPTH_WRITE（剑模型有深度遮挡，mask 需正确深度）
     * - BLOCK_SHEET 纹理（mask shader 不采样，但 RenderType 需要纹理状态）
     */
    public static final RenderType LOS_MASK_TYPE = RenderType.create(
            ResourceLocation.tryBuild("loveofszh", "los_mask").toString(), DefaultVertexFormat.BLOCK,
            VertexFormat.Mode.QUADS, 2097152, true, false,
            RenderType.CompositeState.builder()
                    .setShaderState(new RenderStateShard.ShaderStateShard(() -> LOSShaders.maskShader))
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setLightmapState(RenderStateShard.LIGHTMAP)
                    .setTextureState(RenderStateShard.BLOCK_SHEET)
                    .setCullState(RenderStateShard.NO_CULL)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .createCompositeState(true));
}