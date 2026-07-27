package com.lx.loveofszh.renderer;

import com.lx.loveofszh.Loveofszh;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.service.JSNI;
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
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import org.lwjgl.opengl.GL30;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.List;

public class LxEntityRenderer extends EntityRenderer<LxEntity> {

    // 备份 FBO — 用于在对方 beforeSwap() 渲染之后恢复 Minecraft 的 framebuffer 内容
    private static RenderTarget backupFramebuffer = null;

    private static final ResourceLocation STEVE_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "textures/entity/steve.png");

    private final HumanoidModel<LxEntity> model;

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

        mc.getMainRenderTarget().bindWrite(true);

        // BeginLosRender：设置 g_inLosRender=true 放行 LOS 的 draw calls。
        // 不在 native 端调用 glClear（poller 线程无 GL context）。
        // 之后在 Java 端调用 RenderSystem.clear，hook 会因 g_inLosRender=true 而放行。
        boolean losRenderBegan = false;
        try {
            try {
                JSNI.request("BeginLosRender");
                losRenderBegan = true;
            } catch (Throwable ignored) {
                // native 未加载，hook 不存在，RenderSystem.clear 直接执行
            }
            // 无论 native 是否加载，都在 Java 端（render 线程）调用 clear
            // native 加载时：g_inLosRender=true → hook 放行
            // native 未加载时：无 hook，直接执行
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

            // bufferSource.endBatch() 已 flush 到 GPU，不需要额外 NativeGlFlush
            // （poller 线程无 OpenGL context，调用 glFlush 会报错）
        } finally {
            // EndLosRender：设置 g_inLosRender=false，恢复 hook 拦截状态
            if (losRenderBegan) {
                try { JSNI.request("EndLosRender"); } catch (Throwable ignored) {}
            }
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