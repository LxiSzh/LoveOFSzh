package com.lx.loveofszh.client.render;

import com.lx.loveofszh.Loveofszh;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.LOSTrace;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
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
import org.lwjgl.opengl.GL30;

import java.util.ArrayList;
import java.util.List;

public class LxEntityRenderer extends EntityRenderer<LxEntity> {


    private static RenderTarget backupFramebuffer = null;

    private static final ResourceLocation STEVE_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "textures/entity/steve.png");

    private final HumanoidModel<LxEntity> model;


    private static volatile boolean modelUploaded = false;


    private static final List<String> partNames = new ArrayList<>();
    private static final List<float[]> partMatrices = new ArrayList<>();


    private static final List<float[]> partVertices = new ArrayList<>();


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
            case SOUTH:
                return 90.0F;
            case WEST:
                return 0.0F;
            case NORTH:
                return 270.0F;
            case EAST:
                return 180.0F;
            default:
                return 0.0F;
        }
    }

    public static boolean isEntityUpsideDown(LivingEntity entity) {
        if (entity instanceof Player) {
            return ((Player) entity).getMainArm() == HumanoidArm.LEFT;
        }
        return false;
    }


    private static long lastSubmittedNanoTime = Long.MIN_VALUE;

    public static void renderOutOfScreen(LxEntity entity, GuiGraphics guiGraphics, float partialTick) {
        renderOutOfScreen(entity, partialTick);
    }


    public static void renderOutOfScreen(LxEntity entity, float partialTick) {
        submitOutOfScreen(entity, partialTick, System.nanoTime());
    }


    public static synchronized void submitOutOfScreen(LxEntity entity, float partialTick, long nanoTime) {
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable t) {

            return;
        }
        if (mc == null || mc.player == null || mc.level == null || entity == null) {

            return;
        }
        if (nanoTime == lastSubmittedNanoTime) return;
        lastSubmittedNanoTime = nanoTime;


        if (!modelUploaded) {
            try {
                collectAndUploadModel(mc);
            } catch (Throwable t) {

                System.out.println("[LOS] LxEntityRenderer model upload failed; native overlay state unchanged");
                t.printStackTrace(System.out);
                return;
            }
        }

        try {

            JSNI.setLxEntityState(buildEntityState(entity, partialTick, mc));
            JSNI.setLxFrameSequence(nanoTime);
        } catch (Throwable t) {

            System.out.println("[LOS] LxEntityRenderer frame submission failed; native overlay state unchanged");
            t.printStackTrace(System.out);
        }
    }


    private static void collectAndUploadModel(Minecraft mc) {
        if (modelUploaded) return;

        partNames.clear();
        partMatrices.clear();
        partVertices.clear();
        partIndices.clear();


        HumanoidModel<LxEntity> humanoidModel = getHumanoidModel(mc);
        if (humanoidModel == null) {
            throw new RuntimeException("Cannot get HumanoidModel instance");
        }


        collectPartRecursive("head", humanoidModel.head, new Matrix4f());
        collectPartRecursive("body", humanoidModel.body, new Matrix4f());
        collectPartRecursive("rightArm", humanoidModel.rightArm, new Matrix4f());
        collectPartRecursive("leftArm", humanoidModel.leftArm, new Matrix4f());
        collectPartRecursive("rightLeg", humanoidModel.rightLeg, new Matrix4f());
        collectPartRecursive("leftLeg", humanoidModel.leftLeg, new Matrix4f());

        if (humanoidModel.hat != null) {
            collectPartRecursive("hat", humanoidModel.hat, new Matrix4f());
        }

        System.out.println("[LOS] LxEntityRenderer: collected " + partNames.size() + " parts");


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


    private static HumanoidModel<LxEntity> getHumanoidModel(Minecraft mc) {
        try {
            EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();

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


    private static void collectPartRecursive(String name, ModelPart part, Matrix4f parentMatrix) {
        if (part == null) return;


        Matrix4f partMatrix = new Matrix4f(parentMatrix);


        PartVertexCollector collector = new PartVertexCollector();
        try {


            PoseStack poseStack = new PoseStack();
            part.render(poseStack, collector, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
        } catch (Throwable t) {

        }

        float[] vertices = collector.getVerticesArray();
        int[] indices = collector.getIndicesArray();

        if (vertices.length > 0) {
            partNames.add(name);
            partMatrices.add(toFloatArray(partMatrix));
            partVertices.add(vertices);
            partIndices.add(indices);
        }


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
            LOSTrace.swallowed("LxEntityRenderer.collectPartRecursive", ignored);

        }
    }

    private static float[] toFloatArray(Matrix4f m) {
        float[] arr = new float[16];
        m.get(arr);
        return arr;
    }


    private static float[] buildEntityState(LxEntity entity, float partialTick, Minecraft mc) {
        Camera camera = mc.gameRenderer.getMainCamera();
        Window window = mc.getWindow();


        float aspectRatio = (float) window.getWidth() / (float) window.getHeight();
        double fov = mc.gameRenderer.getFov(camera, partialTick, true);
        Matrix4f projection = new Matrix4f().perspective(
                (float) Math.toRadians(fov), aspectRatio, 0.05F, (float) mc.gameRenderer.getDepthFar()
        );


        Matrix4f view = new Matrix4f();
        Vec3 camPos = camera.getPosition();
        view.rotate((float) Math.toRadians(camera.getXRot()), 1, 0, 0);
        view.rotate((float) Math.toRadians(camera.getYRot() + 180.0F), 0, 1, 0);
        view.translate((float) -camPos.x, (float) -camPos.y, (float) -camPos.z);

        float[] state = new float[41];
        int off = 0;
        float[] projArr = new float[16];
        projection.get(projArr);
        System.arraycopy(projArr, 0, state, off, 16);
        off += 16;
        float[] viewArr = new float[16];
        view.get(viewArr);
        System.arraycopy(viewArr, 0, state, off, 16);
        off += 16;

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


    static class PartVertexCollector implements VertexConsumer {
        private final List<Float> vertices = new ArrayList<>();
        private final List<Integer> indices = new ArrayList<>();
        private float curX, curY, curZ, curU, curV, curNX, curNY, curNZ;
        private int vertCountInQuad = 0;

        @Override
        public VertexConsumer vertex(double x, double y, double z) {
            curX = (float) x;
            curY = (float) y;
            curZ = (float) z;
            vertCountInQuad++;
            return this;
        }

        @Override
        public VertexConsumer color(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer uv(float u, float v) {
            curU = u;
            curV = v;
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
            curNX = x;
            curNY = y;
            curNZ = z;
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
        public void defaultColor(int r, int g, int b, int a) {
        }

        @Override
        public void unsetDefaultColor() {
        }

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


    public static void saveFramebuffer() {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) return;


        if (backupFramebuffer == null ||
                backupFramebuffer.width != main.width ||
                backupFramebuffer.height != main.height) {
            if (backupFramebuffer != null) backupFramebuffer.destroyBuffers();
            backupFramebuffer = new TextureTarget(main.width, main.height, true, Minecraft.ON_OSX);
        }


        boolean losBegan = false;
        try {
            try {
                JSNI.request("BeginLosRender");
                losBegan = true;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LxEntityRenderer.saveFramebuffer", ignored);
            }
            main.bindRead();
            backupFramebuffer.bindWrite(true);
            GL30.glBlitFramebuffer(
                    0, 0, main.width, main.height,
                    0, 0, main.width, main.height,
                    0x00004000 | 0x00000100, 0x2600
            );
        } finally {
            if (losBegan) {
                try {
                    JSNI.request("EndLosRender");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LxEntityRenderer.saveFramebuffer", ignored);
                }
            }
        }
    }


    public static void restoreFramebuffer() {
        if (backupFramebuffer == null) return;
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) return;


        boolean losBegan = false;
        try {
            try {
                JSNI.request("BeginLosRender");
                losBegan = true;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LxEntityRenderer.restoreFramebuffer", ignored);
            }
            backupFramebuffer.bindRead();
            main.bindWrite(true);
            GL30.glBlitFramebuffer(
                    0, 0, backupFramebuffer.width, backupFramebuffer.height,
                    0, 0, main.width, main.height,
                    0x00004000 | 0x00000100, 0x2600
            );
        } finally {
            if (losBegan) {
                try {
                    JSNI.request("EndLosRender");
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LxEntityRenderer.restoreFramebuffer", ignored);
                }
            }
        }
    }
}