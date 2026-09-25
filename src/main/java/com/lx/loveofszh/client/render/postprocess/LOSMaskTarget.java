package com.lx.loveofszh.client.render.postprocess;

import com.lx.loveofszh.client.render.LOSMainTarget;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;

import java.nio.IntBuffer;

/**
 * LOS 后处理 FBO — 通用 RenderTarget 实现（参考 LOSMainTarget 的 createBuffers）。
 * <p>
 * 用途：
 * 1. mask pass：LOSMaskRenderer.flushToMask 把剑渲染到单例 maskTarget，供边缘检测
 * 2. bloom pass：LOSBloomPipeline 用独立实例做 bright/blurH/blurV（new LOSMaskTarget(w,h,false)）
 * <p>
 * 与 SimpleFramebuffer 不同（该类在本 MC 版本不存在），本类直接继承 RenderTarget
 * 并实现 createBuffers，逻辑参考 LOSMainTarget。
 */
public class LOSMaskTarget extends RenderTarget {

    private static LOSMaskTarget instance;

    /**
     * 创建后处理 FBO。
     *
     * @param width    宽
     * @param height   高
     * @param useDepth 是否需要深度缓冲（mask 需要 true，bloom 用 false）
     */
    public LOSMaskTarget(int width, int height, boolean useDepth) {
        super(useDepth);
        this.resize(width, height, Minecraft.ON_OSX);
    }

    /**
     * 单例获取（mask pass 用，useDepth=true，尺寸为当前窗口）
     */
    public static LOSMaskTarget getInstance() {
        RenderSystem.assertOnRenderThreadOrInit();
        Minecraft mc = Minecraft.getInstance();
        int w = mc.getWindow().getWidth();
        int h = mc.getWindow().getHeight();
        if (instance == null) {
            instance = new LOSMaskTarget(w, h, true);
            instance.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
        } else {
            instance.ensureSize(w, h);
        }
        return instance;
    }

    /**
     * 尺寸适配：尺寸变化时 resize
     */
    public void ensureSize(int targetWidth, int targetHeight) {
        if (this.viewWidth != targetWidth || this.viewHeight != targetHeight) {
            this.resize(targetWidth, targetHeight, Minecraft.ON_OSX);
        }
    }

    @Override
    public void resize(int w, int h, boolean onMac) {
        RenderSystem.assertOnRenderThreadOrInit();
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(() -> this.doResize(w, h, onMac));
        } else {
            this.doResize(w, h, onMac);
        }
    }

    private void doResize(int w, int h, boolean onMac) {
        // 辅助方法（避免与 RenderTarget 内部方法名冲突）
        GlStateManager._enableDepthTest();
        if (this.frameBufferId >= 0) {
            this.destroyBuffers();
        }
        this.createBuffers(w, h, onMac);
        GlStateManager._glBindFramebuffer(36160, 0);
    }

    @Override
    public void destroyBuffers() {
        RenderSystem.assertOnRenderThreadOrInit();
        this.unbindRead();
        this.unbindWrite();
        if (this.depthBufferId > -1) {
            TextureUtil.releaseTextureId(this.depthBufferId);
            this.depthBufferId = -1;
        }
        if (this.colorTextureId > -1) {
            TextureUtil.releaseTextureId(this.colorTextureId);
            this.colorTextureId = -1;
        }
        if (this.frameBufferId > -1) {
            GlStateManager._glBindFramebuffer(36160, 0);
            GlStateManager._glDeleteFramebuffers(this.frameBufferId);
            this.frameBufferId = -1;
        }
    }

    @Override
    public void createBuffers(int w, int h, boolean onMac) {
        RenderSystem.assertOnRenderThreadOrInit();
        int max = RenderSystem.maxSupportedTextureSize();
        if (w > 0 && w <= max && h > 0 && h <= max) {
            this.viewWidth = w;
            this.viewHeight = h;
            this.width = w;
            this.height = h;
            this.frameBufferId = GlStateManager.glGenFramebuffers();
            this.colorTextureId = TextureUtil.generateTextureId();
            if (this.useDepth) {
                this.depthBufferId = TextureUtil.generateTextureId();
                GlStateManager._bindTexture(this.depthBufferId);
                GlStateManager._texParameter(3553, 10241, 9728);
                GlStateManager._texParameter(3553, 10240, 9728);
                GlStateManager._texParameter(3553, 34892, 0);
                GlStateManager._texParameter(3553, 10242, 33071);
                GlStateManager._texParameter(3553, 10243, 33071);
                if (!this.stencilEnabled) {
                    GlStateManager._texImage2D(3553, 0, 6402, this.width, this.height, 0, 6402, 5126, (IntBuffer) null);
                } else {
                    GlStateManager._texImage2D(3553, 0, 36013, this.width, this.height, 0, 34041, 36269, (IntBuffer) null);
                }
            }
            this.setFilterMode(9728);
            GlStateManager._bindTexture(this.colorTextureId);
            GlStateManager._texParameter(3553, 10242, 33071);
            GlStateManager._texParameter(3553, 10243, 33071);
            GlStateManager._texImage2D(3553, 0, 32856, this.width, this.height, 0, 6408, 5121, (IntBuffer) null);
            GlStateManager._glBindFramebuffer(36160, this.frameBufferId);
            GlStateManager._glFramebufferTexture2D(36160, 36064, 3553, this.colorTextureId, 0);
            if (this.useDepth) {
                GlStateManager._glFramebufferTexture2D(36160, 36096, 3553, this.depthBufferId, 0);
            }
            this.checkStatus();
            this.clear(onMac);
            this.unbindRead();
        } else {
            throw new IllegalArgumentException("Window " + w + "x" + h + " size out of bounds (max: " + max + ")");
        }
    }

    @Override
    public void setFilterMode(int mode) {
        RenderSystem.assertOnRenderThreadOrInit();
        this.filterMode = mode;
        GlStateManager._bindTexture(this.colorTextureId);
        GlStateManager._texParameter(3553, 10241, mode);
        GlStateManager._texParameter(3553, 10240, mode);
        GlStateManager._bindTexture(0);
    }

    @Override
    public void checkStatus() {
        RenderSystem.assertOnRenderThreadOrInit();
        int status = GlStateManager.glCheckFramebufferStatus(36160);
        if (status != 36053) {
            throw new RuntimeException("Framebuffer status error: " + status);
        }
    }

    @Override
    public void bindRead() {
        RenderSystem.assertOnRenderThread();
        GlStateManager._bindTexture(this.colorTextureId);
    }

    @Override
    public void unbindRead() {
        RenderSystem.assertOnRenderThreadOrInit();
        GlStateManager._bindTexture(0);
    }

    @Override
    public void bindWrite(boolean updateViewport) {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(() -> this.doBindWrite(updateViewport));
        } else {
            this.doBindWrite(updateViewport);
        }
    }

    private void doBindWrite(boolean updateViewport) {
        // 辅助方法（避免与 RenderTarget 内部方法名冲突）
        RenderSystem.assertOnRenderThreadOrInit();
        GlStateManager._glBindFramebuffer(36160, this.frameBufferId);
        if (updateViewport) {
            GlStateManager._viewport(0, 0, this.viewWidth, this.viewHeight);
        }
    }

    @Override
    public void unbindWrite() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(() -> GlStateManager._glBindFramebuffer(36160, 0));
        } else {
            GlStateManager._glBindFramebuffer(36160, 0);
        }
    }

    @Override
    public void clear(boolean onMac) {
        RenderSystem.assertOnRenderThreadOrInit();
        this.bindWrite(true);
        GlStateManager._clearColor(this.clearChannels[0], this.clearChannels[1], this.clearChannels[2], this.clearChannels[3]);
        int mask = 16384;
        if (this.useDepth) {
            GlStateManager._clearDepth(1.0);
            mask |= 256;
        }
        GlStateManager._clear(mask, onMac);
        this.unbindWrite();
    }

    /**
     * 调试可视化：把 mask 颜色纹理 blit 到屏幕指定区域。
     * 用于验证 mask 形状是否正确（剑应为白色形状，背景透明）。
     */
    public void debugBlitToScreen(int x, int y, int drawW, int drawH) {
        RenderSystem.assertOnRenderThread();
        RenderSystem.disableBlend();
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);

        Minecraft mc = Minecraft.getInstance();
        ShaderInstance shader = mc.gameRenderer.blitShader;
        Matrix4f matrix = new Matrix4f().setOrtho(0.0F, mc.getWindow().getWidth(),
                mc.getWindow().getHeight(), 0.0F, 1000.0F, 3000.0F);
        RenderSystem.setProjectionMatrix(matrix, VertexSorting.ORTHOGRAPHIC_Z);
        if (shader.MODEL_VIEW_MATRIX != null) {
            shader.MODEL_VIEW_MATRIX.set(new Matrix4f().translation(0.0F, 0.0F, -2000.0F));
        }
        if (shader.PROJECTION_MATRIX != null) {
            shader.PROJECTION_MATRIX.set(matrix);
        }
        shader.setSampler("DiffuseSampler", this.colorTextureId);
        shader.apply();

        float texU = (float) this.viewWidth / this.width;
        float texV = (float) this.viewHeight / this.height;
        Tesselator tesselator = RenderSystem.renderThreadTesselator();
        BufferBuilder buffer = tesselator.getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        buffer.vertex(x, y + drawH, 0.0).uv(0.0F, 0.0F).color(255, 255, 255, 255).endVertex();
        buffer.vertex(x + drawW, y + drawH, 0.0).uv(texU, 0.0F).color(255, 255, 255, 255).endVertex();
        buffer.vertex(x + drawW, y, 0.0).uv(texU, texV).color(255, 255, 255, 255).endVertex();
        buffer.vertex(x, y, 0.0).uv(0.0F, texV).color(255, 255, 255, 255).endVertex();
        BufferUploader.draw(buffer.end());
        shader.clear();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
    }
}
