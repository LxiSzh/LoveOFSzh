package com.lx.loveofszh.renderer;

import com.lx.loveofszh.Loveofszh;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.service.JSNI;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

public class LxEntityRenderer extends EntityRenderer<LxEntity> {

    // 备份 FBO — 用于在对方 beforeSwap() 渲染之后恢复 Minecraft 的 framebuffer 内容
    private static RenderTarget backupFramebuffer = null;

    private static final ResourceLocation STEVE_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "textures/entity/steve.png");

    private final HumanoidModel<LxEntity> model;

    // ==================== Native GL 渲染状态 ====================
    /** 模型是否已上传到 native 端 */
    private static volatile boolean modelUploaded = false;
    /** 采集的部件变换数据（部件名 → 默认变换矩阵的 16 个 float） */
    private static final List<String> partNames = new ArrayList<>();
    private static final List<float[]> partMatrices = new ArrayList<>();
    /** 采集的顶点数据（每个部件一个 float 数组：x,y,z,u,v,nx,ny,nz 8 个 float/顶点） */
    private static final List<float[]> partVertices = new ArrayList<>();
    /** 采集的索引数据（每个部件一个 int 数组） */
    private static final List<int[]> partIndices = new ArrayList<>();

    public LxEntityRenderer(EntityRendererProvider.Context context) {
        super(context);
        ModelPart root = context.bakeLayer(ModelLayers.PLAYER);
        this.model = new HumanoidModel<>(root);
        this.shadowRadius = 0.5F;
    }

    @Override
    public ResourceLocation getTextureLocation(LxEntity entity) {
        return STEVE_TEXTURE;
    }

    // ===== 自定义 render —— 不调用 super.render()，绕过 EntityRenderer.render 上的 Mixin =====
    @Override
    public void render(LxEntity entity, float entityYaw, float partialTicks, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight) {
        poseStack.pushPose();
        poseStack.scale(0.95F, 0.95F, 0.95F);
        this.model.attackTime = this.getAttackAnim(entity, partialTicks);
        boolean shouldSit = entity.isPassenger() && entity.getVehicle() != null && entity.getVehicle().shouldRiderSit();
        this.model.riding = shouldSit;
        this.model.young = entity.isBaby();
        float f = Mth.rotLerp(partialTicks, entity.yBodyRotO, entity.yBodyRot);
        float f1 = Mth.rotLerp(partialTicks, entity.yHeadRotO, entity.yHeadRot);
        float f2 = f1 - f;
        if (shouldSit && entity.getVehicle() instanceof LivingEntity) {
            LivingEntity livingentity = (LivingEntity) entity.getVehicle();
            f = Mth.rotLerp(partialTicks, livingentity.yBodyRotO, livingentity.yBodyRot);
            f2 = f1 - f;
            float f7 = Mth.wrapDegrees(f2);
            if (f7 < -85.0F) {
                f7 = -85.0F;
            }
            if (f7 >= 85.0F) {
                f7 = 85.0F;
            }
            f = f1 - f7;
            if (f7 * f7 > 2500.0F) {
                f += f7 * 0.2F;
            }
            f2 = f1 - f;
        }

        float f6 = Mth.lerp(partialTicks, entity.xRotO, entity.getXRot());
        if (isEntityUpsideDown(entity)) {
            f6 *= -1.0F;
            f2 *= -1.0F;
        }

        if (entity.hasPose(Pose.SLEEPING)) {
            Direction direction = entity.getBedOrientation();
            if (direction != null) {
                float f8 = entity.getEyeHeight(Pose.STANDING) - 0.1F;
                poseStack.translate(-direction.getStepX() * f8, 0.0F, -direction.getStepZ() * f8);
            }
        }

        float f7 = this.getBob(entity, partialTicks);
        this.setupRotations(entity, poseStack, f7, f, partialTicks);
        poseStack.scale(-1.0F, -1.0F, 1.0F);
        this.scale(entity, poseStack, partialTicks);
        poseStack.translate(0.0F, -1.501F, 0.0F);
        float f8 = 0.0F;
        float f5 = 0.0F;
        if (!shouldSit && entity.isAlive()) {
            f8 = entity.walkAnimation.speed(partialTicks);
            f5 = entity.walkAnimation.position(partialTicks);
            if (entity.isBaby()) {
                f5 *= 3.0F;
            }
            if (f8 > 1.0F) {
                f8 = 1.0F;
            }
        }

        this.model.prepareMobModel(entity, f5, f8, partialTicks);
        this.model.setupAnim(entity, f5, f8, f7, f2, f6);
        Minecraft minecraft = Minecraft.getInstance();
        boolean flag = this.isBodyVisible(entity);
        boolean flag1 = !flag && !entity.isInvisibleTo(minecraft.player);
        boolean flag2 = minecraft.shouldEntityAppearGlowing(entity);
        RenderType rendertype = this.getRenderType(entity, flag, flag1, flag2);
        if (rendertype != null) {
            VertexConsumer vertexconsumer = bufferSource.getBuffer(rendertype);
            int i = OverlayTexture.pack(OverlayTexture.u(this.getWhiteOverlayProgress(entity, partialTicks)), OverlayTexture.v(false));
            this.model.renderToBuffer(poseStack, vertexconsumer, packedLight, i, 1.0F, 1.0F, 1.0F, flag1 ? 0.15F : 1.0F);
        }

        poseStack.popPose();
        this.renderNameTag(entity, entity.getName(), poseStack, bufferSource, packedLight);
    }

    // ===== setupRotations —— 复制自 SteveRenderer =====
    public void setupRotations(LxEntity entity, PoseStack pose, float bob, float yBodyRot, float partialTicks) {
        if (this.isShaking(entity)) {
            yBodyRot += (float) (Math.cos(entity.tickCount * 3.25) * Math.PI * 0.4F);
        }

        if (!entity.hasPose(Pose.SLEEPING)) {
            pose.mulPose(Axis.YP.rotationDegrees(180.0F - yBodyRot));
        }

        if (entity.isAutoSpinAttack()) {
            pose.mulPose(Axis.XP.rotationDegrees(-90.0F - entity.getXRot()));
            pose.mulPose(Axis.YP.rotationDegrees((entity.tickCount + partialTicks) * -75.0F));
        } else if (entity.hasPose(Pose.SLEEPING)) {
            Direction direction = entity.getBedOrientation();
            float f1 = direction != null ? sleepDirectionToRotation(direction) : yBodyRot;
            pose.mulPose(Axis.YP.rotationDegrees(f1));
            pose.mulPose(Axis.ZP.rotationDegrees(this.getFlipDegrees(entity)));
            pose.mulPose(Axis.YP.rotationDegrees(270.0F));
        } else if (isEntityUpsideDown(entity)) {
            pose.translate(0.0F, entity.getBbHeight() + 0.1F, 0.0F);
            pose.mulPose(Axis.ZP.rotationDegrees(180.0F));
        }
    }

    // ===== LivingEntityRenderer 辅助方法（因直接继承 EntityRenderer 而手动实现）=====

    protected float getAttackAnim(LxEntity entity, float partialTicks) {
        return (float) entity.getAttackAnim(partialTicks);
    }

    protected float getBob(LxEntity entity, float partialTicks) {
        return (float) entity.deathTime / 20.0F;
    }

    protected void scale(LxEntity entity, PoseStack pose, float partialTicks) {
    }

    protected boolean isBodyVisible(LxEntity entity) {
        return !entity.isInvisible();
    }

    protected RenderType getRenderType(LxEntity entity, boolean bodyVisible, boolean translucent, boolean glowing) {
        if (translucent) {
            return RenderType.itemEntityTranslucentCull(this.getTextureLocation(entity));
        } else if (bodyVisible) {
            return glowing ? RenderType.outline(this.getTextureLocation(entity)) : RenderType.entityCutoutNoCull(this.getTextureLocation(entity));
        } else {
            return RenderType.itemEntityTranslucentCull(this.getTextureLocation(entity));
        }
    }

    protected float getWhiteOverlayProgress(LxEntity entity, float partialTicks) {
        return 0.0F;
    }

    protected boolean isShaking(LxEntity entity) {
        return false;
    }

    protected float getFlipDegrees(LxEntity entity) {
        return 0.0F;
    }

    protected static float sleepDirectionToRotation(Direction direction) {
        switch (direction) {
            case SOUTH: return 90.0F;
            case WEST: return 0.0F;
            case NORTH: return 270.0F;
            case EAST: return 180.0F;
            default: return 0.0F;
        }
    }

    public static boolean isEntityUpsideDown(LivingEntity entity) {
        if (entity instanceof Player) {
            return ((Player) entity).getMainArm() == HumanoidArm.LEFT;
        }
        return false;
    }

    public static void renderOutOfScreen(LxEntity entity, GuiGraphics guiGraphics, float partialTick) {
        renderOutOfScreen(entity, partialTick);
    }

    public static void renderOutOfScreen(LxEntity entity, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        // 首次调用时采集模型并发布到 native 端（一次性）
        if (!modelUploaded) {
            try {
                collectAndUploadModel(mc);
            } catch (Throwable t) {
                System.out.println("[LOS] LxEntityRenderer model upload failed");
                t.printStackTrace(System.out);
                renderOutOfScreenFallback(entity, partialTick);
                return;
            }
        }

        // 启用 native 端外渲染总开关（一次性，打开后不关闭）
        JSNI.enableLxRender();

        // 每帧写实体状态（无自旋等待，native poller 异步读取）
        try {
            JSNI.setLxEntityState(buildEntityState(entity, partialTick, mc));
        } catch (Throwable t) {
            // 状态更新失败不致命，native 端用上一帧的状态
        }
    }

    /**
     * 旧版 MC 路线渲染（fallback）。
     * 当 native 渲染不可用时使用。
     */
    private static void renderOutOfScreenFallback(LxEntity entity, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        mc.getMainRenderTarget().bindWrite(true);

        boolean losRenderBegan = false;
        try {
            try {
                JSNI.request("BeginLosRender");
                losRenderBegan = true;
            } catch (Throwable ignored) {
            }
            RenderSystem.clear(256, Minecraft.ON_OSX);

            RenderSystem.disableDepthTest();
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();

            Matrix4f prevProjection = RenderSystem.getProjectionMatrix();
            VertexSorting prevSorting = RenderSystem.getVertexSorting();

            Window window = mc.getWindow();
            Camera camera = mc.gameRenderer.getMainCamera();
            float aspectRatio = (float) window.getWidth() / (float) window.getHeight();
            double fov = mc.gameRenderer.getFov(camera, partialTick, true);
            Matrix4f projectionMatrix = new Matrix4f().perspective(
                    (float) Math.toRadians(fov), aspectRatio, 0.05F, (float) mc.gameRenderer.getDepthFar()
            );
            RenderSystem.setProjectionMatrix(projectionMatrix, VertexSorting.DISTANCE_TO_ORIGIN);

            PoseStack poseStack = new PoseStack();
            Vec3 camPos = camera.getPosition();
            poseStack.mulPose(Axis.XP.rotationDegrees(camera.getXRot()));
            poseStack.mulPose(Axis.YP.rotationDegrees(camera.getYRot() + 180.0F));
            poseStack.translate(-camPos.x, -camPos.y, -camPos.z);

            EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
            EntityRenderer<? super LxEntity> renderer = dispatcher.getRenderer(entity);
            Vec3 offset = renderer.getRenderOffset(entity, partialTick);
            poseStack.pushPose();
            poseStack.translate(entity.getX() + offset.x, entity.getY() + offset.y, entity.getZ() + offset.z);

            MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();
            int packedLight = LightTexture.FULL_BRIGHT;
            renderer.render(entity, entity.getViewYRot(partialTick), partialTick, poseStack, bufferSource, packedLight);
            poseStack.popPose();
            bufferSource.endBatch();

            RenderSystem.setProjectionMatrix(prevProjection, prevSorting);
            RenderSystem.enableDepthTest();
        } finally {
            if (losRenderBegan) {
                try { JSNI.request("EndLosRender"); } catch (Throwable ignored) {}
            }
        }
    }

    // ==================== Native GL 模型采集与上传 ====================

    /**
     * 采集 HumanoidModel 的所有部件顶点数据并上传到 native 端。
     * 只执行一次，后续帧直接用已上传的 VBO 渲染。
     */
    private static void collectAndUploadModel(Minecraft mc) {
        if (modelUploaded) return;

        partNames.clear();
        partMatrices.clear();
        partVertices.clear();
        partIndices.clear();

        // 获取 HumanoidModel 实例（通过创建临时 renderer 或反射已有 renderer）
        HumanoidModel<LxEntity> humanoidModel = getHumanoidModel(mc);
        if (humanoidModel == null) {
            throw new RuntimeException("Cannot get HumanoidModel instance");
        }

        // 遍历所有部件，采集顶点
        collectPartRecursive("head", humanoidModel.head, new Matrix4f());
        collectPartRecursive("body", humanoidModel.body, new Matrix4f());
        collectPartRecursive("rightArm", humanoidModel.rightArm, new Matrix4f());
        collectPartRecursive("leftArm", humanoidModel.leftArm, new Matrix4f());
        collectPartRecursive("rightLeg", humanoidModel.rightLeg, new Matrix4f());
        collectPartRecursive("leftLeg", humanoidModel.leftLeg, new Matrix4f());
        // hat 是 head 的子部件，但 HumanoidModel.hat 单独引用
        if (humanoidModel.hat != null) {
            collectPartRecursive("hat", humanoidModel.hat, new Matrix4f());
        }

        System.out.println("[LOS] LxEntityRenderer: collected " + partNames.size() + " parts");

        // 打包为单个大端序 byte[] 一次性发布到 JSNI 共享字段，native 各实例完整读取。
        // 不再逐部件走 JSNI.request — 双 DLL 实例会抢命令导致模型被拆分、Done 只到一个实例。
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream dos = new java.io.DataOutputStream(bos);
            dos.writeInt(partNames.size());
            for (int i = 0; i < partNames.size(); i++) {
                byte[] nameBytes = partNames.get(i).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                float[] matrix = partMatrices.get(i);
                float[] vertices = partVertices.get(i);
                int[] indices = partIndices.get(i);
                dos.writeInt(i);
                dos.writeInt(nameBytes.length);
                dos.write(nameBytes);
                for (float m : matrix) dos.writeFloat(m);
                dos.writeInt(vertices.length);
                for (float v : vertices) dos.writeFloat(v);
                dos.writeInt(indices.length);
                for (int idx : indices) dos.writeInt(idx);
            }
            // 贴图数据（读不到则写 0）
            byte[] texBytes = readSteveTexture();
            dos.writeInt(texBytes.length);
            if (texBytes.length > 0) dos.write(texBytes);
            dos.flush();

            JSNI.publishLxModel(bos.toByteArray());
            modelUploaded = true;
            System.out.println("[LOS] LxEntityRenderer: model published to native (" + bos.size() + " bytes)");
        } catch (Throwable t) {
            System.out.println("[LOS] LxEntityRenderer publish model failed");
            t.printStackTrace(System.out);
            throw new RuntimeException("publish model failed", t);
        }
    }

    /**
     * 读取 steve 贴图原始字节（读不到返回空数组）。
     */
    private static byte[] readSteveTexture() {
        try {
            String path = "/assets/" + Loveofszh.MODID + "/textures/entity/steve.png";
            java.io.InputStream is = LxEntityRenderer.class.getResourceAsStream(path);
            if (is == null) {
                System.out.println("[LOS] steve texture not found: " + path);
                return new byte[0];
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int n;
            while ((n = is.read(tmp)) > 0) bos.write(tmp, 0, n);
            is.close();
            return bos.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOS] readSteveTexture failed");
            return new byte[0];
        }
    }

    /**
     * 获取 HumanoidModel 实例。
     * 通过 EntityRenderDispatcher 获取 LxEntity 的 renderer，反射读取 model 字段。
     */
    private static HumanoidModel<LxEntity> getHumanoidModel(Minecraft mc) {
        try {
            EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
            // 创建临时 LxEntity 实例以获取 renderer
            LxEntity tempEntity = LxEntity.ALL_INSTANCES.isEmpty() ? null : LxEntity.ALL_INSTANCES.iterator().next();
            if (tempEntity == null) return null;
            EntityRenderer<? super LxEntity> renderer = dispatcher.getRenderer(tempEntity);
            if (renderer instanceof LxEntityRenderer) {
                java.lang.reflect.Field modelField = LxEntityRenderer.class.getDeclaredField("model");
                modelField.setAccessible(true);
                @SuppressWarnings("unchecked")
                HumanoidModel<LxEntity> model = (HumanoidModel<LxEntity>) modelField.get(renderer);
                return model;
            }
        } catch (Throwable t) {
            System.out.println("[LOS] getHumanoidModel failed");
            t.printStackTrace(System.out);
        }
        return null;
    }

    /**
     * 递归采集 ModelPart 及其子部件的顶点数据。
     * @param name 部件名
     * @param part ModelPart
     * @param parentMatrix 父部件的变换矩阵
     */
    private static void collectPartRecursive(String name, ModelPart part, Matrix4f parentMatrix) {
        if (part == null) return;

        // 计算当前部件的变换矩阵：parentMatrix * (translate + rotate + scale)
        // ModelPart 的默认变换：translate(originX, originY, originZ) + rotate(rotX, rotY, rotZ) + scale
        // 实际渲染时 ModelPart.render 会先 translate(origin), rotate, 然后 translate(-origin) 再画 cuboids
        // 简化：记录部件名和空矩阵，实际动画在 native 端根据部件名计算
        Matrix4f partMatrix = new Matrix4f(parentMatrix);

        // 采集顶点：用自定义 VertexConsumer 调用 compile方法采集
        PartVertexCollector collector = new PartVertexCollector();
        try {
            // 调用 part.compile 方法（如果存在），或用 renderToBuffer
            // ModelPart.compile(PoseStack.Pose, VertexConsumer, int, int, float, float, float, float)
            PoseStack poseStack = new PoseStack();
            part.render(poseStack, collector, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
        } catch (Throwable t) {
            // compile 方法可能不存在，忽略
        }

        float[] vertices = collector.getVerticesArray();
        int[] indices = collector.getIndicesArray();

        if (vertices.length > 0) {
            partNames.add(name);
            partMatrices.add(toFloatArray(partMatrix));
            partVertices.add(vertices);
            partIndices.add(indices);
        }

        // 递归处理子部件
        // ModelPart.children 是 Map<String, ModelPart>
        try {
            java.lang.reflect.Field childrenField = ModelPart.class.getDeclaredField("children");
            childrenField.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<String, ModelPart> children = (java.util.Map<String, ModelPart>) childrenField.get(part);
            if (children != null) {
                for (java.util.Map.Entry<String, ModelPart> entry : children.entrySet()) {
                    collectPartRecursive(name + "/" + entry.getKey(), entry.getValue(), partMatrix);
                }
            }
        } catch (Throwable ignored) {
            // children 字段访问失败，跳过子部件
        }
    }

    private static float[] toFloatArray(Matrix4f m) {
        float[] arr = new float[16];
        m.get(arr);
        return arr;
    }

    /**
     * 构建当前帧实体状态 float[41]：projection[16]|view[16]|x,y,z|yaw|bodyRot|headRot|walkSpeed|walkPos|attackAnim。
     * 不发起 JSNI 自旋等待，由调用方经 JSNI.setLxEntityState 写入快速通道，native poller 异步读取。
     */
    private static float[] buildEntityState(LxEntity entity, float partialTick, Minecraft mc) {
        Camera camera = mc.gameRenderer.getMainCamera();
        Window window = mc.getWindow();

        // 投影矩阵
        float aspectRatio = (float) window.getWidth() / (float) window.getHeight();
        double fov = mc.gameRenderer.getFov(camera, partialTick, true);
        Matrix4f projection = new Matrix4f().perspective(
                (float) Math.toRadians(fov), aspectRatio, 0.05F, (float) mc.gameRenderer.getDepthFar()
        );

        // view 矩阵
        Matrix4f view = new Matrix4f();
        Vec3 camPos = camera.getPosition();
        view.rotate((float) Math.toRadians(camera.getXRot()), 1, 0, 0);
        view.rotate((float) Math.toRadians(camera.getYRot() + 180.0F), 0, 1, 0);
        view.translate((float) -camPos.x, (float) -camPos.y, (float) -camPos.z);

        float[] state = new float[41];
        int off = 0;
        float[] projArr = new float[16];
        projection.get(projArr);
        System.arraycopy(projArr, 0, state, off, 16); off += 16;
        float[] viewArr = new float[16];
        view.get(viewArr);
        System.arraycopy(viewArr, 0, state, off, 16); off += 16;

        state[off++] = (float) entity.getX();
        state[off++] = (float) entity.getY();
        state[off++] = (float) entity.getZ();
        state[off++] = entity.getViewYRot(partialTick);
        state[off++] = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        state[off++] = Mth.rotLerp(partialTick, entity.yHeadRotO, entity.yHeadRot);
        state[off++] = entity.walkAnimation.speed(partialTick);
        state[off++] = entity.walkAnimation.position(partialTick);
        state[off++] = entity.getAttackAnim(partialTick);
        return state;
    }

    // ==================== 顶点采集器 ====================

    /**
     * 自定义 VertexConsumer，收集 ModelPart 渲染时产生的顶点数据。
     * 每个顶点 8 个 float：x, y, z, u, v, nx, ny, nz
     */
    static class PartVertexCollector implements VertexConsumer {
        private final List<Float> vertices = new ArrayList<>();
        private final List<Integer> indices = new ArrayList<>();
        private float curX, curY, curZ, curU, curV, curNX, curNY, curNZ;
        private int vertCountInQuad = 0;

        @Override
        public VertexConsumer vertex(double x, double y, double z) {
            curX = (float) x; curY = (float) y; curZ = (float) z;
            vertCountInQuad++;
            return this;
        }

        @Override
        public VertexConsumer color(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer uv(float u, float v) {
            curU = u; curV = v;
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer uv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer normal(float x, float y, float z) {
            curNX = x; curNY = y; curNZ = z;
            return this;
        }

        @Override
        public void endVertex() {
            vertices.add(curX);
            vertices.add(curY);
            vertices.add(curZ);
            vertices.add(curU);
            vertices.add(curV);
            vertices.add(curNX);
            vertices.add(curNY);
            vertices.add(curNZ);
            // 四边形顶点索引：每 4 个顶点形成 2 个三角形
            if (vertCountInQuad == 4) {
                int base = vertices.size() / 8 - 4;
                indices.add(base);
                indices.add(base + 1);
                indices.add(base + 2);
                indices.add(base);
                indices.add(base + 2);
                indices.add(base + 3);
                vertCountInQuad = 0;
            }
        }

        @Override
        public void defaultColor(int r, int g, int b, int a) {}

        @Override
        public void unsetDefaultColor() {}

        public float[] getVerticesArray() {
            float[] arr = new float[vertices.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = vertices.get(i);
            return arr;
        }

        public int[] getIndicesArray() {
            int[] arr = new int[indices.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = indices.get(i);
            return arr;
        }
    }

    // ==================== Framebuffer 保存/恢复（防御对方 beforeSwap() 渲染）====================

    /**
     * 保存主 framebuffer 到备份 FBO。
     * 在 GameRenderer.render RETURN 时调用，此时 framebuffer 包含 Minecraft 的完整渲染内容。
     */
    public static void saveFramebuffer() {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) return;

        // 初始化或调整备份 FBO 大小
        if (backupFramebuffer == null ||
            backupFramebuffer.width != main.width ||
            backupFramebuffer.height != main.height) {
            if (backupFramebuffer != null) backupFramebuffer.destroyBuffers();
            backupFramebuffer = new TextureTarget(main.width, main.height, true, Minecraft.ON_OSX);
        }

        // 使用 glBlitFramebuffer 复制主 FBO → 备份 FBO
        // 设置 g_inLosRender=true 放行 glBlitFramebuffer（被 hook 的函数）
        boolean losBegan = false;
        try {
            try { JSNI.request("BeginLosRender"); losBegan = true; } catch (Throwable ignored) {}
            main.bindRead();
            backupFramebuffer.bindWrite(true);
            GL30.glBlitFramebuffer(
                0, 0, main.width, main.height,
                0, 0, main.width, main.height,
                0x00004000 | 0x00000100, 0x2600 // GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT, GL_NEAREST
            );
        } finally {
            if (losBegan) {
                try { JSNI.request("EndLosRender"); } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * 从备份 FBO 恢复主 framebuffer。
     * 在 TaiChiRenderBridge.beforeSwap() RETURN 时调用，覆盖对方在 beforeSwap() 中渲染的内容。
     */
    public static void restoreFramebuffer() {
        if (backupFramebuffer == null) return;
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) return;

        // 使用 glBlitFramebuffer 复制备份 FBO → 主 FBO
        // 设置 g_inLosRender=true 放行 glBlitFramebuffer
        boolean losBegan = false;
        try {
            try { JSNI.request("BeginLosRender"); losBegan = true; } catch (Throwable ignored) {}
            backupFramebuffer.bindRead();
            main.bindWrite(true);
            GL30.glBlitFramebuffer(
                0, 0, backupFramebuffer.width, backupFramebuffer.height,
                0, 0, main.width, main.height,
                0x00004000 | 0x00000100, 0x2600 // GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT, GL_NEAREST
            );
        } finally {
            if (losBegan) {
                try { JSNI.request("EndLosRender"); } catch (Throwable ignored) {}
            }
        }
    }
}