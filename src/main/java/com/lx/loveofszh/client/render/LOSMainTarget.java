package com.lx.loveofszh.client.render;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import com.mojang.blaze3d.vertex.VertexFormat.Mode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraftforge.common.ForgeConfig;
import org.joml.Matrix4f;
import java.nio.IntBuffer;
public class LOSMainTarget extends MainTarget {
    public LOSMainTarget(RenderTarget old) {
        this(old.viewWidth, old.viewHeight);
        this.useDepth = old.useDepth;
        this.stencilEnabled = old.stencilEnabled;
        this.filterMode = old.filterMode;
        this.clearChannels[0] = old.clearChannels[0];
        this.clearChannels[1] = old.clearChannels[1];
        this.clearChannels[2] = old.clearChannels[2];
        this.clearChannels[3] = old.clearChannels[3];
        old.destroyBuffers();
    }
    public LOSMainTarget(int width, int height) {
        super(width, height);
    }
    @Override
    public void resize(int w, int h, boolean onMac) {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(() -> this._resize(w, h, onMac));
        } else {
            this._resize(w, h, onMac);
        }
    }
    public void _resize(int w, int h, boolean onMac) {
        RenderSystem.assertOnRenderThreadOrInit();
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
    public void copyDepthFrom(RenderTarget other) {
        RenderSystem.assertOnRenderThreadOrInit();
        GlStateManager._glBindFramebuffer(36008, other.frameBufferId);
        GlStateManager._glBindFramebuffer(36009, this.frameBufferId);
        GlStateManager._glBlitFrameBuffer(0, 0, other.width, other.height, 0, 0, this.width, this.height, 256, 9728);
        GlStateManager._glBindFramebuffer(36160, 0);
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
                if (!this.stencilEnabled) {
                    GlStateManager._glFramebufferTexture2D(36160, 36096, 3553, this.depthBufferId, 0);
                } else if (ForgeConfig.CLIENT.useCombinedDepthStencilAttachment.get()) {
                    GlStateManager._glFramebufferTexture2D(36160, 33306, 3553, this.depthBufferId, 0);
                } else {
                    GlStateManager._glFramebufferTexture2D(36160, 36096, 3553, this.depthBufferId, 0);
                    GlStateManager._glFramebufferTexture2D(36160, 36128, 3553, this.depthBufferId, 0);
                }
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
            if (status == 36054) throw new RuntimeException("GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT");
            else if (status == 36055) throw new RuntimeException("GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT");
            else if (status == 36059) throw new RuntimeException("GL_FRAMEBUFFER_INCOMPLETE_DRAW_BUFFER");
            else if (status == 36060) throw new RuntimeException("GL_FRAMEBUFFER_INCOMPLETE_READ_BUFFER");
            else if (status == 36061) throw new RuntimeException("GL_FRAMEBUFFER_UNSUPPORTED");
            else if (status == 1285) throw new RuntimeException("GL_OUT_OF_MEMORY");
            else throw new RuntimeException("glCheckFramebufferStatus returned unknown status:" + status);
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
            RenderSystem.recordRenderCall(() -> this._bindWrite(updateViewport));
        } else {
            this._bindWrite(updateViewport);
        }
    }
    public void _bindWrite(boolean updateViewport) {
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
    public void setClearColor(float r, float g, float b, float a) {
        this.clearChannels[0] = r;
        this.clearChannels[1] = g;
        this.clearChannels[2] = b;
        this.clearChannels[3] = a;
    }
    @Override
    public void blitToScreen(int w, int h) {
        this.blitToScreen(w, h, true);
    }
    @Override
    public void blitToScreen(int w, int h, boolean disableBlend) {
        RenderSystem.assertOnGameThreadOrInit();
        if (!RenderSystem.isInInitPhase()) {
            RenderSystem.recordRenderCall(() -> this._blitToScreen(w, h, disableBlend));
        } else {
            this._blitToScreen(w, h, disableBlend);
        }
    }
    public void _blitToScreen(int w, int h, boolean disableBlend) {
        RenderSystem.assertOnRenderThread();
        GlStateManager._colorMask(true, true, true, false);
        GlStateManager._disableDepthTest();
        GlStateManager._depthMask(false);
        GlStateManager._viewport(0, 0, w, h);
        if (disableBlend) {
            GlStateManager._disableBlend();
        }
        Minecraft minecraft = Minecraft.getInstance();
        ShaderInstance shaderinstance = minecraft.gameRenderer.blitShader;
        shaderinstance.setSampler("DiffuseSampler", this.colorTextureId);
        Matrix4f matrix4f = new Matrix4f().setOrtho(0.0F, w, h, 0.0F, 1000.0F, 3000.0F);
        RenderSystem.setProjectionMatrix(matrix4f, VertexSorting.ORTHOGRAPHIC_Z);
        if (shaderinstance.MODEL_VIEW_MATRIX != null) {
            shaderinstance.MODEL_VIEW_MATRIX.set(new Matrix4f().translation(0.0F, 0.0F, -2000.0F));
        }
        if (shaderinstance.PROJECTION_MATRIX != null) {
            shaderinstance.PROJECTION_MATRIX.set(matrix4f);
        }
        shaderinstance.apply();
        float f = w;
        float f1 = h;
        float f2 = (float) this.viewWidth / this.width;
        float f3 = (float) this.viewHeight / this.height;
        Tesselator tesselator = RenderSystem.renderThreadTesselator();
        BufferBuilder bufferbuilder = tesselator.getBuilder();
        bufferbuilder.begin(Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        bufferbuilder.vertex(0.0, f1, 0.0).uv(0.0F, 0.0F).color(255, 255, 255, 255).endVertex();
        bufferbuilder.vertex(f, f1, 0.0).uv(f2, 0.0F).color(255, 255, 255, 255).endVertex();
        bufferbuilder.vertex(f, 0.0, 0.0).uv(f2, f3).color(255, 255, 255, 255).endVertex();
        bufferbuilder.vertex(0.0, 0.0, 0.0).uv(0.0F, f3).color(255, 255, 255, 255).endVertex();
        BufferUploader.draw(bufferbuilder.end());
        shaderinstance.clear();
        GlStateManager._depthMask(true);
        GlStateManager._colorMask(true, true, true, true);
    }
    @Override
    public void clear(boolean onMac) {
        RenderSystem.assertOnRenderThreadOrInit();
        int[] prevViewport = new int[4];
        org.lwjgl.opengl.GL11.glGetIntegerv(org.lwjgl.opengl.GL11.GL_VIEWPORT, prevViewport);
        try {
            this.bindWrite(true);
            GlStateManager._clearColor(this.clearChannels[0], this.clearChannels[1], this.clearChannels[2], this.clearChannels[3]);
            int mask = 16384;
            if (this.useDepth) {
                GlStateManager._clearDepth(1.0);
                mask |= 256;
            }
            GlStateManager._clear(mask, onMac);
            this.unbindWrite();
        } finally {
            GlStateManager._viewport(prevViewport[0], prevViewport[1], prevViewport[2], prevViewport[3]);
        }
    }
    @Override
    public int getColorTextureId() {
        return this.colorTextureId;
    }
    @Override
    public int getDepthTextureId() {
        return this.depthBufferId;
    }
}
