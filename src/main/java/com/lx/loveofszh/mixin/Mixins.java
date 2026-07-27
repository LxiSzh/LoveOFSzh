package com.lx.loveofszh.mixin;

import com.lx.loveofszh.ReClasses.Client.ClientDeathPlayer;
import com.lx.loveofszh.ReClasses.Server.ServerDeathPlayer;
import com.lx.loveofszh.client.render.cosmic.LOSBakedModelRenderer;
import com.lx.loveofszh.client.render.cosmic.LOSModels;
import com.lx.loveofszh.client.render.postprocess.LOSPostProcessPipeline;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.LxFilterEntityGetter;
import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.item.DeathItem;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.item.SetHealthItem;
import com.lx.loveofszh.renderer.LxEntityRenderer;
import com.lx.loveofszh.util.Util;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.commands.KillCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.client.ForgeHooksClient;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public class Mixins {

    @Mixin(LivingEntity.class)
    public static class HealthMixin {

        @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
        private void tick(CallbackInfo ci) {
            if (DeathItem.Dead) {
                LivingEntity entity = (LivingEntity) (Object) this;
                if (entity instanceof LocalPlayer) {
                    LoveOFSzhSword.replaceClass(entity, ClientDeathPlayer.class);
                } else if (entity instanceof ServerPlayer) {
                    LoveOFSzhSword.replaceClass(entity, ServerDeathPlayer.class);
                }
            }
        }

        @Inject(method = "getHealth", at = @At("HEAD"), cancellable = true)
        private void getHealth(CallbackInfoReturnable<Float> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (SetHealthItem.KILLED.contains(entity.getUUID())) {
                cir.cancel();
                cir.setReturnValue(0.0F);
            }
            if (entity instanceof Player player) {
                String uuid = player.getUUID().toString();
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                    cir.setReturnValue(20.0F);
                }
                if (Minecraft.getInstance().player != null && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                    cir.setReturnValue(20.0F);
                }
            }
        }

        @Inject(method = "getOffhandItem", at = @At("HEAD"), cancellable = true)
        private void getOffhandItem(CallbackInfoReturnable<ItemStack> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player player) {
                String uuid = player.getUUID().toString();
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid) && Util.checkLOSOwner(Minecraft.getInstance().player)) {
                    cir.setReturnValue(new ItemStack(LOSItems.LOVEOFSZH.get()));
                }
                if (DeathItem.Dead) {
                    cir.setReturnValue(ItemStack.EMPTY);
                }
            }
        }

        @Inject(method = "isAlive", at = @At("HEAD"), cancellable = true)
        private void isAlive(CallbackInfoReturnable<Boolean> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player player) {
                String uuid = player.getUUID().toString();
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                    cir.setReturnValue(true);
                }
                if (Minecraft.getInstance().player != null && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                    cir.setReturnValue(true);
                }
            }
            if (DeathItem.Dead) {
                cir.setReturnValue(false);
            }
        }

        @Inject(method = "getMaxHealth", at = @At("HEAD"), cancellable = true)
        private void getMaxHealth(CallbackInfoReturnable<Float> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player player) {
                String uuid = player.getUUID().toString();
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                    cir.setReturnValue(20.0F);
                }
                if (Minecraft.getInstance().player != null && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                    cir.setReturnValue(20.0F);
                }
                if (SetHealthItem.KILLED.contains(entity.getUUID())) {
                    cir.cancel();
                    cir.setReturnValue(0.0F);
                }
            }
        }

        @Inject(method = "getMainHandItem", at = @At("HEAD"), cancellable = true)
        private void getMainHandItem(CallbackInfoReturnable<ItemStack> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player) {
                if (DeathItem.Dead) {
                    cir.setReturnValue(ItemStack.EMPTY);
                }
            }
        }

        @Inject(method = "hurt", at = @At("HEAD"), cancellable = true)
        private void onHurt(DamageSource source, float amount, CallbackInfoReturnable<Boolean> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player player && Util.checkLOSOwner(Minecraft.getInstance().player)) {
                Entity attacker = source.getEntity();
                if (attacker != null && attacker != player && !(attacker instanceof Player)) {
                    if (!LoveOFSzhSword.BANNED_ENTITIES.contains(attacker.getUUID())) {
                        if (attacker instanceof LivingEntity)
                            Util.Attack(attacker);
                        LoveOFSzhSword.BANNED_ENTITIES.add(attacker.getUUID());
                        LoveOFSzhSword.BANNED_ENTITY_TYPES.add(attacker.getType());
                        LoveOFSzhSword.FuckRender = true;
                    }
                }
                cir.setReturnValue(false);
            }
        }
    }

    @Mixin(LivingEntity.class)
    public static class SetHealthMixin {
        @Inject(method = "setHealth", at = @At("HEAD"), cancellable = true)
        private void onSetHealth(float health, CallbackInfo ci) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player player && Util.checkLOSOwner(Minecraft.getInstance().player) && health < 20.0F) {
                ci.cancel();
            }
        }
    }

    @Mixin(LivingEntity.class)
    public static class DieMixin {
        @Inject(method = "die", at = @At("HEAD"), cancellable = true)
        private void cancelDie(DamageSource source, CallbackInfo ci) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player && Util.checkLOSOwner(Minecraft.getInstance().player)) {
                ci.cancel();
            }
        }
    }

    @Mixin(Player.class)
    public static class ActuallyHurtMixin {
        @Inject(method = "actuallyHurt", at = @At("HEAD"), cancellable = true)
        private void cancelActuallyHurt(DamageSource source, float amount, CallbackInfo ci) {
            if (Util.checkLOSOwner(Minecraft.getInstance().player)) {
                ci.cancel();
            }
        }
    }

    @Mixin(LivingEntity.class)
    public static class LOSLifeLockMixin {
        @Inject(method = "getHealth", at = @At("HEAD"), cancellable = true)
        private void onGetHealth(CallbackInfoReturnable<Float> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (Util.shouldDeath(entity)) {
                cir.setReturnValue(0.0F);
                cir.cancel();
            }
        }

        @Inject(method = "setHealth", at = @At("HEAD"), cancellable = true)
        private void onSetHealth(float health, CallbackInfo ci) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (Util.shouldDeath(entity)) {
                ci.cancel();
            }
        }

        @Inject(method = "heal", at = @At("HEAD"), cancellable = true)
        private void onHeal(float amount, CallbackInfo ci) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (Util.shouldDeath(entity)) {
                ci.cancel();
            }
        }
    }

    @Mixin(KillCommand.class)
    public static class KillCommandMixin {
        @Inject(method = "kill", at = @At("HEAD"))
        private static void onKill(CommandSourceStack p_137814_, Collection<? extends Entity> p_137815_, CallbackInfoReturnable<Integer> cir) {
            Util.shouldDeath(true);
        }
    }

    @Mixin(EntityRenderer.class)
    public static class EntityRenderMixin {
        @Inject(method = "render", at = @At("HEAD"), cancellable = true)
        public void onRenderEntity(Entity entity, float entityYaw, float partialTicks, com.mojang.blaze3d.vertex.PoseStack matrixStack, MultiBufferSource buffer, int packedLight, CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender && !Util.checkLOSOwner(entity)) {
                ci.cancel();
            }
        }
    }

    @Mixin(LevelRenderer.class)
    public static class LevelEntityRenderingMixin {
        @Inject(method = "renderEntity", at = @At("HEAD"), cancellable = true)
        public void renderEntity(Entity p_109518_, double p_109519_, double p_109520_, double p_109521_, float p_109522_, PoseStack p_109523_, MultiBufferSource p_109524_, CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender && !Util.checkLOSOwner(p_109518_)) {
                ci.cancel();
            }
        }
    }

    @Mixin(BossHealthOverlay.class)
    public static class BossHealthOverlayMixin {
        @Inject(method = "render", at = @At("HEAD"), cancellable = true)
        private void onRenderBossBar(GuiGraphics p_283175_, CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) {
                ci.cancel();
            }
        }
    }

    @Mixin(net.minecraft.client.gui.Gui.class)
    public static class GuiRenderMixin {
        @Inject(method = "render", at = @At("HEAD"), cancellable = true)
        private void onRenderGui(GuiGraphics p_283488_, float p_282559_, CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) {
                ci.cancel();
            }
        }
    }

    @Mixin(net.minecraft.client.gui.screens.Screen.class)
    public static class ScreenRenderMixin {
        @Inject(method = "render", at = @At("HEAD"), cancellable = true)
        private void onRenderScreen(GuiGraphics p_281514_, int p_282762_, int p_282239_, float p_283724_, CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) {
                ci.cancel();
            }
        }

        @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true)
        private void onRenderBackground(GuiGraphics p_283688_, CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) {
                ci.cancel();
            }
        }
    }

    @Mixin(LevelRenderer.class)
    public static class LevelRendererFuckRenderMixin {
        @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
        private void renderClouds(CallbackInfo ci) { if (LoveOFSzhSword.FuckRender) ci.cancel(); }

        @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
        private void renderSky(CallbackInfo ci) { if (LoveOFSzhSword.FuckRender) ci.cancel(); }

        @Inject(method = "renderSnowAndRain", at = @At("HEAD"), cancellable = true)
        private void renderSnowAndRain(CallbackInfo ci) { if (LoveOFSzhSword.FuckRender) ci.cancel(); }
    }

    @Mixin(Minecraft.class)
    public static class SetScreenFuckRenderMixin {
        @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
        private void onSetScreen(Screen p_91153_, CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender && p_91153_ != null) ci.cancel();
        }

        @Inject(method = "tick", at = @At("RETURN"))
        private void onTick(CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) {
                Minecraft.getInstance().screen = null;
            }
        }
    }

    @Mixin(GuiGraphics.class)
    public static class GuiGraphicsFuckRenderMixin {
        @Inject(method = "fillGradient(Lnet/minecraft/client/renderer/RenderType;IIIIIII)V", at = @At("HEAD"), cancellable = true)
        private void fillGradient(CallbackInfo ci) { if (LoveOFSzhSword.FuckRender) ci.cancel(); }

        @Inject(method = "renderFakeItem", at = @At("HEAD"), cancellable = true)
        private void renderFakeItem(CallbackInfo ci) { if (LoveOFSzhSword.FuckRender) ci.cancel(); }
    }

    @Mixin(ItemRenderer.class)
    public static class LOSItemRendererMixin {
        @Inject(method = "render", at = @At("HEAD"), cancellable = true)
        public void onRenderItem(ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack poseStack, MultiBufferSource multiBufferSource, int packedLight, int packedOverlay, BakedModel model, CallbackInfo callbackInfo) {
            if (!(model instanceof LOSBakedModelRenderer)) {
                ResourceLocation resourceLocation = BuiltInRegistries.ITEM.getKey(stack.getItem());
                if (LOSModels.LOAD_ITEM_MODELS.containsKey(resourceLocation)) {
                    model = LOSModels.LOAD_ITEM_MODELS.get(resourceLocation).getBakedModel(model);
                }
            }
            if (model instanceof LOSBakedModelRenderer) {
                callbackInfo.cancel();

                poseStack.pushPose();
                model = ForgeHooksClient.handleCameraTransforms(poseStack, model, context, leftHand);
                poseStack.translate(-0.5F, -0.5F, -0.5F);

                LOSBakedModelRenderer renderer = (LOSBakedModelRenderer) model;
                renderer.render(stack, context, leftHand, poseStack, multiBufferSource, packedLight, packedOverlay, model);

                poseStack.popPose();
            }
        }
    }

    @Mixin(GameRenderer.class)
    public static class GameRendererOutOfScreenRenderMixin {
        @Inject(method = "render", at = @At("HEAD"))
        private void onRenderStart(float partialTick, long nanoTime, boolean renderLevel, CallbackInfo ci) {
            // 标记进入正常渲染管线：允许 GameRenderer.render 内部的 GL 调用
            // 用 RegisterNatives 直接 JNI 调用，避免 JSNI 自旋等待开销（~2.5-5ms → 微秒级）
            com.lx.loveofszh.service.JSNI.setNormalRender(true);
        }

        @Inject(method = "render", at = @At("RETURN"))
        private void onRenderReturn(float partialTick, long nanoTime, boolean renderLevel, CallbackInfo ci) {
            // 标记离开正常渲染管线：外部 GL 调用将被 hook 拦截
            com.lx.loveofszh.service.JSNI.setNormalRender(false);
            // 仅在有 LxEntity 时才保存 framebuffer + OutOfScreen 渲染
            // （无 LxEntity 时跳过 saveFramebuffer 内的 BeginLosRender/EndLosRender 自旋等待）
            if (!LxEntity.ALL_INSTANCES.isEmpty()) {
                try {
                    LxEntityRenderer.saveFramebuffer();
                } catch (Throwable ignored) {}
                for (LxEntity entity : List.copyOf(LxEntity.ALL_INSTANCES)) {
                    if (entity.isOutOfScreen()) {
                        LxEntityRenderer.renderOutOfScreen(entity, partialTick);
                    }
                }
            }
            // DeathItem2 GDI 死亡界面改由 native hooked_wglSwapBuffers 在 swap 之后绘制
            // （swap 前画会被 wglSwapBuffers 覆盖导致闪烁，故此处不再调用）
        }
    }

    // DeathItem2 输入冻结 — 第一套 Mixin 钩子（与第二套 MixinNext 的 Util.localPlayerAiStepFreeze 共存）
    // active 时 cancel aiStep，冻结玩家 WASD/跳跃/潜行输入（鼠标已由 DeathItem2.releaseMouse 释放）
    @Mixin(LocalPlayer.class)
    public static class LocalPlayerAiStepFreezeMixin {
        @Inject(method = "aiStep", at = @At("HEAD"), cancellable = true)
        private void loveofszh_freezeOnDeathItem2(CallbackInfo ci) {
            if (com.lx.loveofszh.item.DeathItem2.active) {
                ci.cancel();
            }
        }
    }

    @Mixin(GameRenderer.class)
    public static class GameRendererBloomMixin {
        private static boolean bloomMixinDiag = false;
        private static final org.apache.logging.log4j.Logger BLOOM_LOGGER =
                org.apache.logging.log4j.LogManager.getLogger("LOS-Bloom");
        // 后处理入口：render RETURN 时调用 bloom
        @Inject(method = "render", at = @At("RETURN"))
        private void onRenderReturnBloom(float partialTick, long nanoTime, boolean renderLevel, CallbackInfo ci) {
            if (!bloomMixinDiag) {
                bloomMixinDiag = true;
                BLOOM_LOGGER.info("GameRenderer.render RETURN, calling pipeline.run()");
            }
            LOSPostProcessPipeline.run(partialTick, nanoTime);
        }
    }

    @Mixin(ServerLevel.class)
    public static class ServerLevelEntitySpawnMixin {
        @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
        private void onAddFreshEntity(Entity entity, CallbackInfoReturnable<Boolean> cir) {
            if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
                cir.cancel();
            }
            if (Util.isSpawnBlocked(entity)) {
                cir.cancel();
            }
        }

        @Inject(method = "addEntity" , at = @At("HEAD"), cancellable = true)
        private void onAddEntity(Entity entity, CallbackInfoReturnable<Boolean> cir) {
            if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
                cir.cancel();
            }
            if (Util.isSpawnBlocked(entity)) {
                cir.cancel();
            }
        }

        @Inject(method = "addPlayer", at = @At("HEAD"), cancellable = true)
        private void onAddPlayer(ServerPlayer p_8854_, CallbackInfo ci) {
            if (DeathItem.Dead) {
                ci.cancel();
            }
        }

        @Inject(method = "addNewPlayer", at = @At("HEAD"), cancellable = true)
        private void onAddNewPlayer(ServerPlayer p_8854_, CallbackInfo ci) {
            if (DeathItem.Dead) {
                ci.cancel();
            }
        }

        @Inject(method = "addRespawnedPlayer", at = @At("HEAD"), cancellable = true)
        private void onAddRespawnedPlayer(ServerPlayer p_8854_, CallbackInfo ci) {
            if (DeathItem.Dead) {
                ci.cancel();
            }
        }

        @Inject(method = "addWithUUID", at = @At("HEAD"), cancellable = true)
        private void onAddWithUUID(Entity p_8848_, CallbackInfoReturnable<Boolean> cir) {
            if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_8848_.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(p_8848_.getUUID())) {
                cir.cancel();
            }
            if (Util.isSpawnBlocked(p_8848_)) {
                cir.cancel();
            }
        }
    }

    @Mixin(net.minecraft.world.level.entity.EntityLookup.class)
    public static class EntityLookupMixin {
        @Inject(method = "add", at = @At("HEAD"), cancellable = true)
        private void onAddEntity(EntityAccess entityAccess, CallbackInfo ci) {
            Entity entity = null;
            if (entityAccess instanceof Entity) {
                entity = (Entity) entityAccess;
            }

            if (entity != null && (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID()))) {
                ci.cancel();
            }
            if (entity != null && Util.isSpawnBlocked(entity)) {
                ci.cancel();
            }
        }
    }

    @Mixin(net.minecraft.world.level.entity.EntityTickList.class)
    public static class EntityTickListMixin {
        @Inject(method = "add", at = @At("HEAD"), cancellable = true)
        private void onAddToTickList(Entity entity, CallbackInfo ci) {
            if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
                ci.cancel();
            }
            if (Util.isSpawnBlocked(entity)) {
                ci.cancel();
            }
        }
    }

    @Mixin(net.minecraft.world.level.entity.EntitySection.class)
    public static class EntitySectionMixin {
        @Inject(method = "remove", at = @At("HEAD"), cancellable = true)
        private void onRemove(net.minecraft.world.level.entity.EntityAccess entityAccess, CallbackInfoReturnable<?> cir) {
            if (entityAccess instanceof LxEntity
                    || (entityAccess instanceof NinetyOneWither wither && !wither.canForceRemove())) {
                cir.cancel();
            }
        }

        @Inject(method = "add", at = @At("HEAD"), cancellable = true)
        private void onAdd(net.minecraft.world.level.entity.EntityAccess entityAccess, CallbackInfo ci) {
            if (Util.isSpawnBlocked(entityAccess)) {
                ci.cancel();
            }
        }
    }

    @Mixin(Entity.class)
    public static class EntityLevelCallbackMixin {
        @Inject(method = "setLevelCallback", at = @At("HEAD"), cancellable = true)
        private void onSetLevelCallback(net.minecraft.world.level.entity.EntityInLevelCallback callback, CallbackInfo ci) {
            Entity self = (Entity) (Object) this;
            if ((self instanceof LxEntity || self instanceof NinetyOneWither)
                && callback == net.minecraft.world.level.entity.EntityInLevelCallback.NULL) {
                ci.cancel();
            }
        }
    }

    @Mixin(net.minecraft.commands.arguments.selector.EntitySelector.class)
    public static class LOSEntitySelectorMixin {
        @Inject(method = "findEntities", at = @At("RETURN"), cancellable = true)
        private void interceptFindEntities(net.minecraft.commands.CommandSourceStack source,
                                            CallbackInfoReturnable<java.util.List<? extends Entity>> cir) {
            java.util.List<? extends Entity> list = cir.getReturnValue();
            if (list != null && !list.isEmpty()) {
                cir.setReturnValue(list.stream()
                    .filter(e -> !LoveOFSzhSword.BANNED_ENTITIES.contains(e.getUUID())
                        && !LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(e.getType()))
                    .toList());
            }
        }

        @Inject(method = "findSingleEntity", at = @At("RETURN"), cancellable = true)
        private void interceptFindSingleEntity(net.minecraft.commands.CommandSourceStack source,
                                                CallbackInfoReturnable<Entity> cir) {
            Entity e = cir.getReturnValue();
            if (e != null && (LoveOFSzhSword.BANNED_ENTITIES.contains(e.getUUID())
                || LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(e.getType()))) {
                cir.setReturnValue(null);
            }
        }
    }

    @Mixin(ServerLevel.class)
    public static class LOSEntitySpawnBlockMixin {
        @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
        private void onAddFreshEntity(Entity entity, CallbackInfoReturnable<Boolean> cir) {
            if (Util.isSpawnBlocked(entity)) {
                cir.cancel();
            }
        }
    }

    /** 客户端 addEntity 拦截：禁生成开启时阻止客户端凭空生成实体（含服务端发包让客户端生成的投射物） */
    @Mixin(ClientLevel.class)
    public static class ClientLevelAddEntityMixin {
        @Inject(method = "addEntity", at = @At("HEAD"), cancellable = true)
        private void onClientAddEntity(int entityId, Entity entity, CallbackInfo ci) {
            if (Util.isSpawnBlocked(entity)) {
                ci.cancel();
            }
        }
    }

    /** 客户端 removeEntity 拦截：防止服务端发包 ClientboundRemoveEntitiesPacket 移除 LxEntity */
    @Mixin(ClientLevel.class)
    public static class ClientLevelRemoveEntityMixin {
        @Inject(method = "removeEntity", at = @At("HEAD"), cancellable = true, require = 0)
        private void onClientRemoveEntity(int entityId, Entity.RemovalReason removalReason, CallbackInfo ci) {
            for (LxEntity entity : LxEntity.ALL_INSTANCES) {
                if (entity.getId() == entityId) {
                    ci.cancel();
                    return;
                }
            }
        }
    }

    @Mixin(ClientLevel.class)
    public static class ClientLevelMixin {
        @Inject(method = "getEntities", at = @At("RETURN"), cancellable = true)
        private void onGetEntities(CallbackInfoReturnable<LevelEntityGetter<Entity>> cir) {
            if (LoveOFSzhSword.FuckRender) {
                Minecraft mc = Minecraft.getInstance();
                Player player = mc.player;

                if (player != null) {
                    cir.setReturnValue(new LevelEntityGetter<>() {
                        @Override
                        public @Nullable Entity get(int i) {
                            if (player.getId() == i) return player;
                            for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                                if (e.getId() == i) return e;
                            }
                            return null;
                        }

                        @Override
                        public @Nullable Entity get(UUID uuid) {
                            if (player.getUUID().equals(uuid)) return player;
                            for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                                if (e.getUUID().equals(uuid)) return e;
                            }
                            return null;
                        }

                        @Override
                        public Iterable<Entity> getAll() {
                            java.util.List<Entity> list = new java.util.ArrayList<>();
                            list.add(player);
                            for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                                list.add(e);
                            }
                            return list;
                        }

                        @Override
                        public <U extends Entity> void get(EntityTypeTest<Entity, U> entityTypeTest, AbortableIterationConsumer<U> abortableIterationConsumer) {
                            U u = entityTypeTest.tryCast(player);
                            if (u != null) {
                                abortableIterationConsumer.accept(u);
                            }
                            for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                                U u2 = entityTypeTest.tryCast(e);
                                if (u2 != null) {
                                    abortableIterationConsumer.accept(u2);
                                }
                            }
                        }

                        @Override
                        public void get(AABB aabb, Consumer<Entity> consumer) {
                            if (aabb.contains(player.position())) {
                                consumer.accept(player);
                            }
                            for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                                if (aabb.contains(e.position())) {
                                    consumer.accept(e);
                                }
                            }
                        }

                        @Override
                        public <U extends Entity> void get(EntityTypeTest<Entity, U> entityTypeTest, AABB aabb, AbortableIterationConsumer<U> abortableIterationConsumer) {
                            if (aabb.contains(player.position())) {
                                U u = entityTypeTest.tryCast(player);
                                if (u != null) {
                                    abortableIterationConsumer.accept(u);
                                }
                            }
                            for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                                if (aabb.contains(e.position())) {
                                    U u = entityTypeTest.tryCast(e);
                                    if (u != null) {
                                        abortableIterationConsumer.accept(u);
                                    }
                                }
                            }
                        }
                    });
                }
            }
        }
    }

    @Mixin(Level.class)
    public static class ServerLevelMixin {
        @Inject(method = "getEntities()Lnet/minecraft/world/level/entity/LevelEntityGetter;", at = @At("RETURN"), cancellable = true, require = 0)
        private void onGetEntities(CallbackInfoReturnable<LevelEntityGetter<Entity>> cir) {
            if (LoveOFSzhSword.FuckRender) {
                Level level = (Level) (Object) this;
                java.util.List<Player> owners = new java.util.ArrayList<>();
                for (Player p : level.players()) {
                    if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(p.getUUID().toString())) {
                        owners.add(p);
                    }
                }
                cir.setReturnValue(new PlayerOnlyEntityGetter(owners));
            } else {
                cir.setReturnValue(new LxFilterEntityGetter(cir.getReturnValue()));
            }
        }
    }

    @Mixin(net.minecraft.client.Minecraft.class)
    public static class LOSWindowTitleMixin {
        @Inject(method = "updateTitle", at = @At("HEAD"))
        private void onUpdateTitle(CallbackInfo ci) {
            Minecraft mc = (Minecraft) (Object) this;
            if (Util.checkLOSOwner(Minecraft.getInstance().player) && mc.getWindow() != null) {
                String title = "LoveOFSzh | " + mc.fps + " FPS";
                mc.getWindow().setTitle(title);
            }
        }
    }

    @Mixin(net.minecraft.world.entity.player.Inventory.class)
    public static class InventoryMixin {
        @Inject(method = "getItem", at = @At("HEAD"), cancellable = true)
        private void onGetItem(int slot, CallbackInfoReturnable<ItemStack> cir) {
            if (LoveOFSzhSword.AntiUnarm && slot == 0) {
                cir.setReturnValue(new ItemStack(LOSItems.LOVEOFSZH.get()));
            }
        }

        @Inject(method = "getSelected", at = @At("HEAD"), cancellable = true)
        private void onGetSelected(CallbackInfoReturnable<ItemStack> cir) {
            if (LoveOFSzhSword.AntiUnarm) {
                net.minecraft.world.entity.player.Inventory self = (net.minecraft.world.entity.player.Inventory) (Object) this;
                if (self.selected == 0) {
                    cir.setReturnValue(new ItemStack(LOSItems.LOVEOFSZH.get()));
                }
            }
        }

        @Inject(method = "removeItem(II)Lnet/minecraft/world/item/ItemStack;", at = @At("HEAD"), cancellable = true)
        private void onRemoveItem(int slot, int amount, CallbackInfoReturnable<ItemStack> cir) {
            if (LoveOFSzhSword.AntiUnarm && slot == 0) {
                cir.setReturnValue(ItemStack.EMPTY);
            }
        }

        @Inject(method = "removeItem(Lnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"), cancellable = true)
        private void onRemoveItemStack(ItemStack stack, CallbackInfo ci) {
            if (LoveOFSzhSword.AntiUnarm) {
                ci.cancel();
            }
        }

        @Inject(method = "clearContent", at = @At("HEAD"), cancellable = true)
        private void onClearContent(CallbackInfo ci) {
            if (LoveOFSzhSword.AntiUnarm) {
                ci.cancel();
            }
        }
    }

    @Mixin(net.minecraft.client.gui.screens.Screen.class)
    public static class LOSScreenMixin {
        @Inject(method = "render", at = @At("RETURN"))
        private void onScreenRender(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
            Screen screen = (Screen) (Object) this;
            // 检测是否在容器屏幕中悬停在LOS剑上
            if (screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen) {
                net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> containerScreen =
                        (net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) screen;
                // 直接访问 hoveredSlot（AT 已将 AbstractContainerScreen 所有字段设为 public）
                // 不用反射：反射字符串 "hoveredSlot" 在生产环境 SRG 混淆名下会 NoSuchFieldException 被静默吞掉
                net.minecraft.world.inventory.Slot hoveredSlot = containerScreen.hoveredSlot;
                if (hoveredSlot != null && hoveredSlot.hasItem()) {
                    ItemStack stack = hoveredSlot.getItem();
                    if (stack.getItem() == com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get()) {
                        com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.setHoveredStack(stack);
                        com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.setActive(true);
                        com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.render(
                                guiGraphics, guiGraphics.guiWidth(), guiGraphics.guiHeight());
                        return;
                    }
                }
            }
            com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.setActive(false);
        }
    }

    // ==================== 时间停止 (Time Stop) Mixin ====================
    // 实现"完美时停"：右键按下激活，右键释放关闭。期间所有非 LOS Owner 的实体 tick、
    // 投射物 tick、粒子 tick、方块实体 tick、流体 tick、动态贴图 tick 全部被 cancel；
    // 同时叠加全屏伪灰度滤镜。
    //
    // 关键设计：注入到 Level.tickNonPassenger / tickPassenger（实体 tick 的统一入口），
    // 而非 Entity.tick / LivingEntity.tick。因为子类（ItemEntity/EndCrystal/ThrownEnderpearl 等）
    // override 了 tick() 且不调用 super.tick()，cancel 基类 tick 无法阻止子类 tick 逻辑。
    // tickNonPassenger 是 Level 中调用 entity.tick() 的包装方法，cancel 它能让所有实体子类
    // 的 tick 都不执行，彻底冻结。
    //
    // 与现有 Mixin 系统共存：
    //   - 标准 @Mixin HEAD cancel 与 MixinNext(@LxMixinPlus) 的 ASM INSERT 共存：
    //     标准 Mixin 先应用，HEAD cancel 后整个方法（含 MixinNext INSERT 字节码）跳过。
    //   - 与 HealthMixin(LivingEntity#tick HEAD) 不冲突：本组 Mixin 不再注入 Entity/LivingEntity tick。

    /** ServerLevel 实体/流体 tick 入口拦截：服务端冻结所有非 LOS Owner 实体与流体 */
    @Mixin(ServerLevel.class)
    public static class LOSTimeStopServerLevelMixin {
        @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
        private void losTimeStopServerNonPassenger(Entity entity, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled && !Util.checkLOSOwner(entity)) {
                entity.xOld = entity.getX();
                entity.yOld = entity.getY();
                entity.zOld = entity.getZ();
                ci.cancel();
            }
        }

        @Inject(method = "tickPassenger", at = @At("HEAD"), cancellable = true)
        private void losTimeStopServerPassenger(Entity ridingEntity, Entity passenger, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled && !Util.checkLOSOwner(passenger)) {
                passenger.xOld = passenger.getX();
                passenger.yOld = passenger.getY();
                passenger.zOld = passenger.getZ();
                ci.cancel();
            }
        }

        @Inject(method = "tickFluid", at = @At("HEAD"), cancellable = true)
        private void losTimeStopServerFluid(BlockPos pos, Fluid fluid, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                ci.cancel();
            }
        }
    }

    /** ClientLevel 实体 tick 入口拦截：客户端冻结所有非 LOS Owner 实体（避免渲染抽搐） */
    @Mixin(ClientLevel.class)
    public static class LOSTimeStopClientLevelTickMixin {
        @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
        private void losTimeStopClientNonPassenger(Entity entity, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled && !Util.checkLOSOwner(entity)) {
                entity.xOld = entity.getX();
                entity.yOld = entity.getY();
                entity.zOld = entity.getZ();
                ci.cancel();
            }
        }

        @Inject(method = "tickPassenger", at = @At("HEAD"), cancellable = true)
        private void losTimeStopClientPassenger(Entity ridingEntity, Entity passenger, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled && !Util.checkLOSOwner(passenger)) {
                passenger.xOld = passenger.getX();
                passenger.yOld = passenger.getY();
                passenger.zOld = passenger.getZ();
                ci.cancel();
            }
        }

        @Inject(method = "tickEntities", at = @At("HEAD"), cancellable = true)
        private void losTimeStopClientEntities(CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                ci.cancel();
            }
        }
    }

    /** Level#tickBlockEntities 拦截：冻结熔炉、漏斗等方块实体 tick */
    @Mixin(Level.class)
    public static class LOSTimeStopBlockEntityMixin {
        @Inject(method = "tickBlockEntities", at = @At("HEAD"), cancellable = true)
        private void losTimeStopBlockEntityTick(CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                ci.cancel();
            }
        }
    }

    /** ParticleEngine#tick 拦截：冻结所有粒子动画（客户端） */
    @Mixin(ParticleEngine.class)
    public static class LOSTimeStopParticleMixin {
        @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
        private void losTimeStopParticleTick(CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                ci.cancel();
            }
        }
    }

    /** TextureManager#tick 拦截：冻结动态贴图（岩浆/水纹理动画等，客户端） */
    @Mixin(TextureManager.class)
    public static class LOSTimeStopTextureMixin {
        @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
        private void losTimeStopTextureTick(CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                ci.cancel();
            }
        }
    }

    /** Entity#lerpTo 拦截：客户端位置插值入口，时停时禁止非 LOS Owner 实体接收位置更新（消除抽搐） */
    @Mixin(Entity.class)
    public static class LOSTimeStopLerpToMixin {
        @Inject(method = "lerpTo", at = @At("HEAD"), cancellable = true)
        private void losTimeStopLerpTo(double x, double y, double z, float yRot, float xRot, int lerpSteps, boolean teleport, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                Entity self = (Entity) (Object) this;
                if (!Util.checkLOSOwner(self)) {
                    ci.cancel();
                }
            }
        }
    }

    /** Entity#lerpHeadTo 拦截：客户端头部旋转插值，时停时禁止非 LOS Owner 实体头部转动（消除抽搐） */
    @Mixin(Entity.class)
    public static class LOSTimeStopLerpHeadToMixin {
        @Inject(method = "lerpHeadTo", at = @At("HEAD"), cancellable = true)
        private void losTimeStopLerpHeadTo(float yRot, int lerpSteps, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                Entity self = (Entity) (Object) this;
                if (!Util.checkLOSOwner(self)) {
                    ci.cancel();
                }
            }
        }
    }

    /** Entity#absMoveTo(DDDFF) 拦截：网络包直接设置位置（不经 lerp），时停时禁止非 LOS Owner 实体位置跳变（消除抽搐） */
    @Mixin(Entity.class)
    public static class LOSTimeStopAbsMoveToFullMixin {
        @Inject(method = "absMoveTo(DDDFF)V", at = @At("HEAD"), cancellable = true)
        private void losTimeStopAbsMoveToFull(double x, double y, double z, float yRot, float xRot, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                Entity self = (Entity) (Object) this;
                if (!Util.checkLOSOwner(self)) {
                    ci.cancel();
                }
            }
        }
    }

    /** Entity#absMoveTo(DDD) 拦截：网络包直接设置位置（无旋转），时停时禁止非 LOS Owner 实体位置跳变 */
    @Mixin(Entity.class)
    public static class LOSTimeStopAbsMoveToPosMixin {
        @Inject(method = "absMoveTo(DDD)V", at = @At("HEAD"), cancellable = true)
        private void losTimeStopAbsMoveToPos(double x, double y, double z, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                Entity self = (Entity) (Object) this;
                if (!Util.checkLOSOwner(self)) {
                    ci.cancel();
                }
            }
        }
    }

    /** CompassItemPropertyFunction#unclampedCall 拦截：指南针指针角度计算，时停时返回固定值 0F 冻结指针（与 @LxMixinPlus 双系统共存） */
    @Mixin(net.minecraft.client.renderer.item.CompassItemPropertyFunction.class)
    public static class LOSTimeStopCompassMixin {
        @Inject(method = "unclampedCall", at = @At("HEAD"), cancellable = true)
        private void losTimeStopCompass(net.minecraft.world.item.ItemStack stack, net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed, CallbackInfoReturnable<Float> cir) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                cir.setReturnValue(0.0F);
            }
        }
    }

    /** BeaconRenderer#render 拦截：信标光柱动画基于 gameTime，时停时固定为 0L 让光柱静止（保持显示但纹理停止滚动） */
    @Mixin(net.minecraft.client.renderer.blockentity.BeaconRenderer.class)
    public static class LOSTimeStopBeaconMixin {
        @Redirect(
                method = "render(Lnet/minecraft/world/level/block/entity/BeaconBlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;II)V",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getGameTime()J")
        )
        private long losTimeStopBeaconGameTime(Level level) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                return 0L;
            }
            return level.getGameTime();
        }
    }

    /** Gui#render RETURN 注入：全屏伪灰度滤镜（白+黑叠加模拟褪色灰度感） */
    @Mixin(net.minecraft.client.gui.Gui.class)
    public static class LOSTimeStopFilterMixin {
        @Inject(method = "render", at = @At("RETURN"))
        private void losTimeStopFilterRender(GuiGraphics guiGraphics, float partialTick, CallbackInfo ci) {
            if (!LoveOFSzhSword.TimeStopEnabled) return;
            int width = guiGraphics.guiWidth();
            int height = guiGraphics.guiHeight();
            // 伪灰度：先白色 50% 提亮暗部，再黑色 50% 压暗亮部，叠加后画面整体偏灰
            // 对于纯白像素(255)：白叠加→255，黑叠加→127（灰）
            // 对于纯黑像素(0)：白叠加→127（灰），黑叠加→63（深灰）
            // 视觉效果接近灰度滤镜
            guiGraphics.fill(0, 0, width, height, 0x80FFFFFF); // 白色 50% alpha
            guiGraphics.fill(0, 0, width, height, 0x80000000); // 黑色 50% alpha
        }
    }

    // ===== 渲染防御：由 los.ini 的 render-guard 配置控制 =====
    // 目标：禁止其他模组使用 Death Screen / 自定义渲染器 / OutofScreen 手动渲染
    // 注意：LxEntity 会伪装类名为 net.minecraft.world.entity.animal.Cat，但 instanceof 检查不受影响

    /** DeathScreen 渲染防御：拦截 DeathScreen.render，禁止其他模组强制弹出死亡画面 */
    @Mixin(net.minecraft.client.gui.screens.DeathScreen.class)
    public static class DeathScreenGuardMixin {
        @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
        private void onDeathScreenRender(GuiGraphics g, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
            if (!com.lx.loveofszh.service.LOSCore.SETTINGS.isEnabled("render-guard")) return;
            ci.cancel();
        }
    }

    /** Minecraft.setScreen 防御：拦截 DeathScreen 显示 */
    @Mixin(Minecraft.class)
    public static class SetScreenDeathGuardMixin {
        @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true, require = 0)
        private void onSetScreenDeath(Screen screen, CallbackInfo ci) {
            if (!com.lx.loveofszh.service.LOSCore.SETTINGS.isEnabled("render-guard")) return;
            if (screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
                ci.cancel();
            }
        }
    }

    /**
     * 自定义渲染器 + OutofScreen 防御：拦截 EntityRenderer.render，白名单过滤。
     * 白名单：net.minecraft.*（原版）+ com.lx.loveofszh.*（本项目）
     * 非白名单渲染器（其他模组的自定义渲染器）的 render 调用被 cancel，
     * 同时覆盖 OutofScreen 手动渲染（手动调用 renderer.render() 也会被拦截）。
     */
    @Mixin(EntityRenderer.class)
    public static class RenderGuardMixin {
        @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
        public void onRenderGuard(Entity entity, float entityYaw, float partialTicks, PoseStack matrixStack, MultiBufferSource buffer, int packedLight, CallbackInfo ci) {
            if (!com.lx.loveofszh.service.LOSCore.SETTINGS.isEnabled("render-guard")) return;
            if (entity == null) return;
            // 本项目实体放行（instanceof 不受类名伪装影响）
            if (entity instanceof LxEntity) return;
            if (entity instanceof com.lx.loveofszh.entity.nineonewither.NinetyOneWither) return;
            // 原版实体放行
            String entityClassName = entity.getClass().getName();
            if (entityClassName.startsWith("net.minecraft.")) return;
            // 检查渲染器类是否在白名单中
            EntityRenderer<?> renderer = (EntityRenderer<?>) (Object) this;
            String className = renderer.getClass().getName();
            if (!className.startsWith("net.minecraft.") && !className.startsWith("com.lx.loveofszh.")) {
                ci.cancel();
            }
        }
    }

    private static class PlayerOnlyEntityGetter implements LevelEntityGetter<Entity> {
        private final java.util.List<Player> owners;
        PlayerOnlyEntityGetter(java.util.List<Player> owners) { this.owners = owners; }
        @Override public @Nullable Entity get(int i) {
            for (Player p : owners) if (p.getId() == i) return p;
            return null;
        }
        @Override public @Nullable Entity get(UUID uuid) {
            for (Player p : owners) if (p.getUUID().equals(uuid)) return p;
            return null;
        }
        @Override public Iterable<Entity> getAll() { return Collections.unmodifiableList(owners); }
        @Override public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> c) {
            for (Player p : owners) { U u = test.tryCast(p); if (u != null) c.accept(u); }
        }
        @Override public void get(AABB aabb, Consumer<Entity> c) {
            for (Player p : owners) if (aabb.contains(p.position())) c.accept(p);
        }
        @Override public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, AbortableIterationConsumer<U> c) {
            for (Player p : owners) {
                if (aabb.contains(p.position())) { U u = test.tryCast(p); if (u != null) c.accept(u); }
            }
        }
    }
}
