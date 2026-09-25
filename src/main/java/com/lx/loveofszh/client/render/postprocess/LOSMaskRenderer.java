package com.lx.loveofszh.client.render.postprocess;

import com.lx.loveofszh.client.render.cosmic.LOSShaders;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

import java.util.ArrayList;
import java.util.List;

public class LOSMaskRenderer {
    private static final List<OutlineTask> OUTLINE_TASKS = new ArrayList<>();
    private static final List<ColorTask> COLOR_TASKS = new ArrayList<>();

    public static void recordOutline(List<BakedQuad> quads, Matrix4f poseMatrix,
                                     Matrix4f modelView, Matrix4f projection,
                                     VertexSorting vertexSorting, float cx, float cy, float cz,
                                     float offset, float hueOffset, float minX, float minY, float minZ,
                                     float modelLength, float modelWidth) {
        List<OutlineVertex> vertices = new ArrayList<>();
        for (BakedQuad quad : quads) {
            int[] data = quad.getVertices();
            int vertexSize = 8;
            for (int i = 0; i < data.length / vertexSize; i++) {
                float x = Float.intBitsToFloat(data[i * vertexSize]);
                float y = Float.intBitsToFloat(data[i * vertexSize + 1]);
                float z = Float.intBitsToFloat(data[i * vertexSize + 2]);
                float u = Float.intBitsToFloat(data[i * vertexSize + 4]);
                float v = Float.intBitsToFloat(data[i * vertexSize + 5]);
                int normal = data[i * vertexSize + 7];
                float nx = (byte) (normal & 0xFF) / 127.0F;
                float ny = (byte) ((normal >> 8) & 0xFF) / 127.0F;
                float nz = (byte) ((normal >> 16) & 0xFF) / 127.0F;
                float length = (y - minY) / (modelLength + 0.001F);
                float width = (x - minX) / (modelWidth + 0.001F);
                float hue = (hueOffset + length * 0.9F + width * 0.1F) % 1.0F;
                float[] rgb = hsbToRgb(hue < 0.0F ? hue + 1.0F : hue, 0.85F, 1.0F);
                vertices.add(new OutlineVertex(x, y, z, u, v, nx, ny, nz, rgb[0], rgb[1], rgb[2]));
            }
        }
        if (!vertices.isEmpty()) {
            OUTLINE_TASKS.add(new OutlineTask(vertices, new Matrix4f(poseMatrix), new Matrix4f(modelView),
                    new Matrix4f(projection), vertexSorting, cx, cy, cz, offset));
        }
    }

    public static List<ColorVertex> colorVertices() {
        return new ArrayList<>();
    }

    public static void addColorVertex(List<ColorVertex> vertices, float x, float y, float z,
                                      float r, float g, float b, float a) {
        vertices.add(new ColorVertex(x, y, z, r, g, b, a));
    }

    public static void recordColor(VertexFormat.Mode mode, List<ColorVertex> vertices, Matrix4f poseMatrix) {
        recordColor(mode, vertices, poseMatrix, RenderSystem.getModelViewMatrix(),
                RenderSystem.getProjectionMatrix(), RenderSystem.getVertexSorting());
    }

    public static void recordColor(VertexFormat.Mode mode, List<ColorVertex> vertices, Matrix4f poseMatrix,
                                   Matrix4f modelView, Matrix4f projection, VertexSorting vertexSorting) {
        if (!vertices.isEmpty()) {
            COLOR_TASKS.add(new ColorTask(mode, List.copyOf(vertices), new Matrix4f(poseMatrix),
                    new Matrix4f(modelView), new Matrix4f(projection), vertexSorting));
        }
    }

    public static void flushToMask(LOSMaskTarget sourceTarget) {
        if (!hasTasks()) return;
        RenderSystem.assertOnRenderThread();
        Minecraft mc = Minecraft.getInstance();
        Matrix4f oldProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting oldSorting = RenderSystem.getVertexSorting();
        ShaderInstance oldShader = RenderSystem.getShader();
        boolean oldDepthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean oldBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean oldCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean oldDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int oldCullFace = GL11.glGetInteger(GL11.GL_CULL_FACE_MODE);
        int oldBlendSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int oldBlendDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int oldBlendSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int oldBlendDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        PoseStack modelView = RenderSystem.getModelViewStack();

        sourceTarget.ensureSize(mc.getWindow().getWidth(), mc.getWindow().getHeight());
        sourceTarget.clear(Minecraft.ON_OSX);
        sourceTarget.bindWrite(true);
        modelView.pushPose();
        try {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableDepthTest();
            RenderSystem.depthMask(false);

            if (LOSShaders.rainbowOutlineShader != null && !OUTLINE_TASKS.isEmpty()) {
                RenderSystem.setShader(() -> LOSShaders.rainbowOutlineShader);
                RenderSystem.setShaderTexture(0, InventoryMenu.BLOCK_ATLAS);
                RenderSystem.enableCull();
                GL11.glCullFace(GL11.GL_FRONT);
                for (OutlineTask task : OUTLINE_TASKS) {
                    RenderSystem.setProjectionMatrix(task.projection,
                            task.vertexSorting != null ? task.vertexSorting : VertexSorting.ORTHOGRAPHIC_Z);
                    modelView.setIdentity();
                    modelView.last().pose().set(task.modelView).mul(task.poseMatrix);
                    RenderSystem.applyModelViewMatrix();
                    if (LOSShaders.centerUniform != null) LOSShaders.centerUniform.set(task.cx, task.cy, task.cz);
                    if (LOSShaders.offsetUniform != null) LOSShaders.offsetUniform.set(task.offset);

                    BufferBuilder buffer = Tesselator.getInstance().getBuilder();
                    buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
                    buffer.unsetDefaultColor();
                    for (OutlineVertex vertex : task.vertices) {
                        buffer.vertex(vertex.x, vertex.y, vertex.z)
                                .color(vertex.r, vertex.g, vertex.b, 1.0F)
                                .uv(vertex.u, vertex.v).overlayCoords(0, 10).uv2(240, 240)
                                .normal(vertex.nx, vertex.ny, vertex.nz).endVertex();
                    }
                    Tesselator.getInstance().end();
                }
            }

            if (!COLOR_TASKS.isEmpty()) {
                GL11.glCullFace(GL11.GL_BACK);
                RenderSystem.disableCull();
                RenderSystem.setShader(GameRenderer::getPositionColorShader);
                for (ColorTask task : COLOR_TASKS) {
                    RenderSystem.setProjectionMatrix(task.projection,
                            task.vertexSorting != null ? task.vertexSorting : VertexSorting.ORTHOGRAPHIC_Z);
                    modelView.setIdentity();
                    modelView.last().pose().set(task.modelView).mul(task.poseMatrix);
                    RenderSystem.applyModelViewMatrix();

                    BufferBuilder buffer = Tesselator.getInstance().getBuilder();
                    buffer.begin(task.mode, DefaultVertexFormat.POSITION_COLOR);
                    for (ColorVertex vertex : task.vertices) {
                        buffer.vertex(vertex.x, vertex.y, vertex.z)
                                .color(vertex.r, vertex.g, vertex.b, vertex.a).endVertex();
                    }
                    Tesselator.getInstance().end();
                }
            }
        } finally {
            GL11.glCullFace(oldCullFace);
            if (oldCull) RenderSystem.enableCull();
            else RenderSystem.disableCull();
            RenderSystem.blendFuncSeparate(oldBlendSrcRgb, oldBlendDstRgb, oldBlendSrcAlpha, oldBlendDstAlpha);
            if (oldBlend) RenderSystem.enableBlend();
            else RenderSystem.disableBlend();
            RenderSystem.depthMask(oldDepthMask);
            if (oldDepthTest) RenderSystem.enableDepthTest();
            else RenderSystem.disableDepthTest();
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(oldProjection, oldSorting);
            if (oldShader != null) RenderSystem.setShader(() -> oldShader);
            sourceTarget.unbindWrite();
            mc.getMainRenderTarget().bindWrite(true);
            clearTasks();
        }
    }

    public static boolean hasTasks() {
        return !OUTLINE_TASKS.isEmpty() || !COLOR_TASKS.isEmpty();
    }

    public static void clearTasks() {
        OUTLINE_TASKS.clear();
        COLOR_TASKS.clear();
    }

    private static float[] hsbToRgb(float hue, float saturation, float brightness) {
        int rgb = java.awt.Color.HSBtoRGB(hue, saturation, brightness);
        return new float[]{((rgb >> 16) & 255) / 255.0F, ((rgb >> 8) & 255) / 255.0F, (rgb & 255) / 255.0F};
    }

    public record ColorVertex(float x, float y, float z, float r, float g, float b, float a) {
    }

    private record OutlineVertex(float x, float y, float z, float u, float v,
                                 float nx, float ny, float nz, float r, float g, float b) {
    }

    private record OutlineTask(List<OutlineVertex> vertices, Matrix4f poseMatrix, Matrix4f modelView,
                               Matrix4f projection, VertexSorting vertexSorting,
                               float cx, float cy, float cz, float offset) {
    }

    private record ColorTask(VertexFormat.Mode mode, List<ColorVertex> vertices, Matrix4f poseMatrix,
                             Matrix4f modelView, Matrix4f projection, VertexSorting vertexSorting) {
    }
}
