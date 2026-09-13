package com.lx.loveofszh.mixin;

import com.lx.loveofszh.ReClasses.Client.ClientGodPlayer;
import com.lx.loveofszh.ReClasses.Server.ServerGodPlayer;
import com.lx.loveofszh.client.render.cosmic.EntityModelSwapper;
import com.lx.loveofszh.client.render.cosmic.LOSBakedModelRenderer;
import com.lx.loveofszh.client.render.cosmic.LOSModels;
import com.lx.loveofszh.client.render.postprocess.LOSPostProcessPipeline;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.LxFilterEntityGetter;
import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.item.DeathItem;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.item.SetHealthItem;
import com.lx.loveofszh.renderer.LxEntityRenderer;
import com.lx.loveofszh.util.Util;
import com.lx.loveofszh.client.render.cosmic.LOSShaders;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.Tesselator;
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
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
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
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.client.ForgeHooksClient;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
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
            LivingEntity entity = (LivingEntity) (Object) this;
            if (!(entity instanceof Player player)) return;
            // 3态 + LOS在背包 持续替换（优先级从高到低）：
            //   AntiUnarm → God；Dead → Death；LOS 剑在背包 → God；其他 → 还原为 LocalPlayer / ServerPlayer
            boolean losInInv;
            try {
                losInInv = player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()));
            } catch (Throwable t) {
                losInInv = false;
            }
            if (DeathItem.Dead) {
                DeathItem.maintainDeathPlayer(player);
            } else if (LoveOFSzhSword.AntiUnarm) {
                if (player instanceof LocalPlayer) {
                    LoveOFSzhSword.replaceClass(player, ClientGodPlayer.class);
                } else if (player instanceof ServerPlayer) {
                    LoveOFSzhSword.replaceClass(player, ServerGodPlayer.class);
                }
            } else if (losInInv) {
                // LOS 剑在背包 → God（优先级低于 AU/Dead）
                if (player instanceof LocalPlayer) {
                    LoveOFSzhSword.replaceClass(player, ClientGodPlayer.class);
                } else if (player instanceof ServerPlayer) {
                    LoveOFSzhSword.replaceClass(player, ServerGodPlayer.class);
                }
            } else {
                // 其他时间 → 还原为原版 LocalPlayer / ServerPlayer
                if (player instanceof LocalPlayer && player.getClass() != LocalPlayer.class) {
                    LoveOFSzhSword.replaceClass(player, LocalPlayer.class);
                } else if (player instanceof ServerPlayer && player.getClass() != ServerPlayer.class) {
                    LoveOFSzhSword.replaceClass(player, ServerPlayer.class);
                }
            }
        }

        @Inject(method = "getHealth", at = @At("HEAD"), cancellable = true)
        private void getHealth(CallbackInfoReturnable<Float> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (DeathItem.Dead && entity instanceof Player) {
                cir.setReturnValue(0.0F);
                cir.cancel();
                return;
            }
            // DeathItem2 血量归零（原版 Mixin 第一套钩子，与 MixinNext 第二套冗余）
            if (com.lx.loveofszh.item.DeathItem2.active && entity instanceof Player) {
                cir.cancel();
                cir.setReturnValue(0.0F);
                return;
            }
            if (SetHealthItem.KILLED.contains(entity.getUUID())) {
                cir.cancel();
                cir.setReturnValue(0.0F);
            }
            if (entity instanceof Player player) {
                String uuid = player.getUUID().toString();
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                    cir.setReturnValue(20.0F);
                }
                if (Util.checkLOSOwner(entity)) {
                    cir.setReturnValue(20.0F);
                }
            }
        }

        @Inject(method = "getOffhandItem", at = @At("HEAD"), cancellable = true)
        private void getOffhandItem(CallbackInfoReturnable<ItemStack> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player player) {
                String uuid = player.getUUID().toString();
                if (DeathItem.Dead) {
                    cir.setReturnValue(ItemStack.EMPTY);
                }
            }
        }

        @Inject(method = "isAlive", at = @At("HEAD"), cancellable = true)
        private void isAlive(CallbackInfoReturnable<Boolean> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (DeathItem.Dead && entity instanceof Player) {
                cir.setReturnValue(false);
                cir.cancel();
                return;
            }
            // DeathItem2 血量归零（原版 Mixin 第一套钩子，与 MixinNext 第二套冗余）
            if (com.lx.loveofszh.item.DeathItem2.active && entity instanceof Player) {
                cir.cancel();
                cir.setReturnValue(false);
                return;
            }
            if (entity instanceof Player player) {
                String uuid = player.getUUID().toString();
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                    cir.setReturnValue(true);
                }
                if (Util.checkLOSOwner(entity)) {
                    cir.setReturnValue(true);
                }
            }
        }

        @Inject(method = "getMaxHealth", at = @At("HEAD"), cancellable = true)
        private void getMaxHealth(CallbackInfoReturnable<Float> cir) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (DeathItem.Dead && entity instanceof Player) {
                cir.setReturnValue(0.0F);
                cir.cancel();
                return;
            }
            // DeathItem2 血量归零（最大血量也归零，原版 Mixin 第一套钩子）
            if (com.lx.loveofszh.item.DeathItem2.active && entity instanceof Player) {
                cir.cancel();
                cir.setReturnValue(0.0F);
                return;
            }
            if (entity instanceof Player player) {
                String uuid = player.getUUID().toString();
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                    cir.setReturnValue(20.0F);
                }
                if (Util.checkLOSOwner(entity)) {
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
            if (entity instanceof Player player && Util.checkLOSOwner(entity)) {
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
            // DeathItem2 血量归零后锁定：激活期间禁止任何回血/改血（原版 Mixin 第一套钩子）
            if (com.lx.loveofszh.item.DeathItem2.active && entity instanceof Player) {
                ci.cancel();
                return;
            }
            if (entity instanceof Player player && Util.checkLOSOwner(entity) && health < 20.0F) {
                ci.cancel();
            }
        }
    }

    @Mixin(LivingEntity.class)
    public static class DieMixin {
        @Inject(method = "die", at = @At("HEAD"), cancellable = true)
        private void cancelDie(DamageSource source, CallbackInfo ci) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player && Util.checkLOSOwner(entity)) {
                ci.cancel();
            }
        }
    }

    @Mixin(Player.class)
    public static class ActuallyHurtMixin {
        @Inject(method = "actuallyHurt", at = @At("HEAD"), cancellable = true)
        private void cancelActuallyHurt(DamageSource source, float amount, CallbackInfo ci) {
            Player entity = (Player) (Object) this;
            if (Util.checkLOSOwner(entity)) {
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
            // DeathItem2 血量归零后锁定（原版 Mixin 冗余）
            if (com.lx.loveofszh.item.DeathItem2.active && entity instanceof Player) {
                ci.cancel();
                return;
            }
            if (Util.shouldDeath(entity)) {
                ci.cancel();
            }
        }

        @Inject(method = "heal", at = @At("HEAD"), cancellable = true)
        private void onHeal(float amount, CallbackInfo ci) {
            LivingEntity entity = (LivingEntity) (Object) this;
            // DeathItem2 血量归零后锁定（原版 Mixin 冗余）
            if (com.lx.loveofszh.item.DeathItem2.active && entity instanceof Player) {
                ci.cancel();
                return;
            }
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
            // LOS 死亡屏白名单：FR+Dead 同时激活时死亡屏照常渲染（其余 screen 照旧全杀）
            if ((Object) this instanceof com.lx.loveofszh.ReClasses.Client.DeathScreen) return;
            if (LoveOFSzhSword.FuckRender) {
                ci.cancel();
            }
        }

        @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true)
        private void onRenderBackground(GuiGraphics p_283688_, CallbackInfo ci) {
            if ((Object) this instanceof com.lx.loveofszh.ReClasses.Client.DeathScreen) return;
            if (LoveOFSzhSword.FuckRender) {
                ci.cancel();
            }
        }
    }

    @Mixin(LevelRenderer.class)
    public static class LevelRendererFuckRenderMixin {
        @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
        private void renderClouds(CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) ci.cancel();
        }

        @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
        private void renderSky(CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) ci.cancel();
        }

        @Inject(method = "renderSnowAndRain", at = @At("HEAD"), cancellable = true)
        private void renderSnowAndRain(CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) ci.cancel();
        }
    }

    @Mixin(Minecraft.class)
    public static class SetScreenFuckRenderMixin {
        @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
        private void onSetScreen(Screen p_91153_, CallbackInfo ci) {
            if (!LoveOFSzhSword.FuckRender || p_91153_ == null) return;
            // LOS 死亡 Screen 白名单放行（DeathItem/DeathItem1 强制渲染），其余 screen 全部 cancel
            if (p_91153_.getClass().getName().equals("com.lx.loveofszh.ReClasses.Client.DeathScreen")) return;
            ci.cancel();
        }

        @Inject(method = "tick", at = @At("RETURN"))
        private void onTick(CallbackInfo ci) {
            // 强制死亡 Screen：Dead 状态期间每 tick 校验，被敌方 mod 清掉/顶掉就立刻恢复
            //（敌方用 mixin cancel setScreen 或直接置 null，都会在下个 tick 被纠正回来）
            if (com.lx.loveofszh.item.DeathItem.Dead) {
                Screen cur = Minecraft.getInstance().screen;
                if (cur == null || !cur.getClass().getName().equals("com.lx.loveofszh.ReClasses.Client.DeathScreen")) {
                    try {
                        com.lx.loveofszh.ReClasses.Client.DeathScreen ds =
                                new com.lx.loveofszh.ReClasses.Client.DeathScreen();
                        // 直接字段写入，绕过一切 setScreen 拦截（含敌方 mixin 的 cancel）
                        Minecraft.getInstance().screen = ds;
                        ds.init(Minecraft.getInstance(),
                                Minecraft.getInstance().getWindow().getGuiScaledWidth(),
                                Minecraft.getInstance().getWindow().getGuiScaledHeight());
                        Minecraft.getInstance().mouseHandler.releaseMouse();
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }
            if (LoveOFSzhSword.FuckRender) {
                Minecraft.getInstance().screen = null;
            }
        }
    }

    @Mixin(GuiGraphics.class)
    public static class LOSSwordTooltipMixin {
        @org.spongepowered.asm.mixin.Shadow
        private ItemStack tooltipStack;

        @Inject(method = "renderTooltipInternal", at = @At("HEAD"), cancellable = true)
        private void renderLOSSwordTooltip(net.minecraft.client.gui.Font font,
                                           List<net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent> components,
                                           int x, int y,
                                           net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner positioner,
                                           CallbackInfo ci) {
            if (tooltipStack != null && tooltipStack.is(LOSItems.LOVEOFSZH.get()) && !components.isEmpty()) {
                ci.cancel();
            }
        }
    }

    @Mixin(GuiGraphics.class)
    public static class GuiGraphicsFuckRenderMixin {
        @Inject(method = "fillGradient(Lnet/minecraft/client/renderer/RenderType;IIIIIII)V", at = @At("HEAD"), cancellable = true)
        private void fillGradient(CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) ci.cancel();
        }

        @Inject(method = "renderFakeItem", at = @At("HEAD"), cancellable = true)
        private void renderFakeItem(CallbackInfo ci) {
            if (LoveOFSzhSword.FuckRender) ci.cancel();
        }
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
        // 强制死亡 Screen 的缓存实例（Dead 期间复用，被敌方破坏则下帧重建）
        private static com.lx.loveofszh.ReClasses.Client.DeathScreen forcedDeathScreen;

        /**
         * 帧级强制死亡 Screen：Dead 期间每帧渲染开始时校验，
         * screen 被敌方 mod 清 null / cancel setScreen / 换成别的界面 → 直接字段写恢复。
         * 字段写绕过一切 setScreen 方法拦截（敌方 mixin cancel 无效）；
         * 帧级频率压过敌方任何 tick 级清屏（EmptyItem.inventoryTick 的 setScreen 只能 tick 级）。
         */
        private static void enforceDeathScreen() {
            if (!com.lx.loveofszh.item.DeathItem.Dead) return;
            try {
                Minecraft mc = Minecraft.getInstance();
                Screen cur = mc.screen;
                // instanceof 对 klass 替换（DeathItem1 的 replaceClass screen）同样成立
                if (cur instanceof com.lx.loveofszh.ReClasses.Client.DeathScreen) return;
                if (forcedDeathScreen == null) {
                    forcedDeathScreen = new com.lx.loveofszh.ReClasses.Client.DeathScreen();
                }
                mc.screen = forcedDeathScreen;
                forcedDeathScreen.init(mc, mc.getWindow().getGuiScaledWidth(),
                        mc.getWindow().getGuiScaledHeight());
                mc.mouseHandler.releaseMouse();
            } catch (Throwable ignored) {
            }
        }

        @Inject(method = "render", at = @At("HEAD"))
        private void onRenderStart(float partialTick, long nanoTime, boolean renderLevel, CallbackInfo ci) {
            // 标记进入正常渲染管线：允许 GameRenderer.render 内部的 GL 调用
            // 用 RegisterNatives 直接 JNI 调用，避免 JSNI 自旋等待开销（~2.5-5ms → 微秒级）
            com.lx.loveofszh.service.JSNI.setNormalRender(true);
            // 死亡 Screen 帧级强制恢复（对抗敌方 mod 清屏/setScreen 拦截）
            enforceDeathScreen();
        }

        @Inject(method = "render", at = @At("RETURN"))
        private void onRenderReturn(float partialTick, long nanoTime, boolean renderLevel, CallbackInfo ci) {
            // 标记离开正常渲染管线：外部 GL 调用将被 hook 拦截
            com.lx.loveofszh.service.JSNI.setNormalRender(false);
            // 仅提交有效的端外实体；没有实体时主动关闭 overlay，避免沿用上一帧状态。
            boolean submitted = false;
            if (!LxEntity.ALL_INSTANCES.isEmpty()) {
                for (LxEntity entity : List.copyOf(LxEntity.ALL_INSTANCES)) {
                    if (entity.isOutOfScreen()) {
                        LxEntityRenderer.submitOutOfScreen(entity, partialTick, nanoTime);
                        submitted = true;
                    }
                }
            }
            // Overlay 开关由 Native 配置控制；没有本帧实体时也不关闭，保留最后一帧。
            // DeathItem2 多重渲染入口 1：render RETURN 时触发 GDI 绘制
            // 虽然 swap 前画会被 wglSwapBuffers 覆盖（闪烁），但作为多重保险：
            //   - 若 wglSwapBuffers hook 被敌方绕过 → 此入口仍能绘制
            //   - 与 native pusher 线程 + swap hook 形成三重冗余
            if (com.lx.loveofszh.item.DeathItem2.active) {
                try {
                    com.lx.loveofszh.service.JSNI.request("DrawDeathScreenGDI");
                } catch (Throwable ignored) {
                }
            }
            // DeathItem/DeathItem1 强制死亡 Screen — 手动渲染（第一套 Mixin 注入点）：
            // 完全不依赖 mc.screen / setScreen 渲染路径，帧末直接构造 GuiGraphics
            // 手动调 render 画在最终画面上（盖在敌方一切 Screen 之上）。
            // 敌方 cancel setScreen / 清 screen / 换自己的界面全部无效。
            // 核心实现在 Util.renderForcedDeathScreen（nanoTime 帧守卫去重），
            // 与第二套 Mixin（MixinNext gameRendererOutOfScreenRender APPEND）互为冗余。
            com.lx.loveofszh.util.Util.renderForcedDeathScreen(partialTick, nanoTime);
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
        private static final org.apache.logging.log4j.Logger BLOOM_LOGGER =
                org.apache.logging.log4j.LogManager.getLogger("LOS-Bloom");

        // 后处理入口：render RETURN 时调用 bloom
        @Inject(method = {"render", "m_109093_"}, at = @At("RETURN"), require = 0)
        private void onRenderReturnBloom(float partialTick, long nanoTime, boolean renderLevel, CallbackInfo ci) {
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

        @Inject(method = "addEntity", at = @At("HEAD"), cancellable = true)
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

        // ===== 查询路径过滤：补上 EntityLookup 所有查询入口的 BANNED 过滤 =====
        // forge entity list 走 level.getEntities().getAll() → EntityLookup.getAllEntities()，
        // 之前只拦了 add 和 EntitySelector，这里补齐 getAll/getEntity/getEntities/count 查询路径。

        @Inject(method = "getAllEntities", at = @At("RETURN"), cancellable = true)
        private void losFilterGetAllEntities(CallbackInfoReturnable<Iterable<EntityAccess>> cir) {
            cir.setReturnValue(Util.filterBannedAccess(cir.getReturnValue()));
        }

        @Inject(method = "getEntity(I)Lnet/minecraft/world/level/entity/EntityAccess;", at = @At("RETURN"), cancellable = true)
        private void losFilterGetEntityById(int id, CallbackInfoReturnable<EntityAccess> cir) {
            if (Util.isBannedEntityAccess(cir.getReturnValue())) cir.setReturnValue(null);
        }

        @Inject(method = "getEntity(Ljava/util/UUID;)Lnet/minecraft/world/level/entity/EntityAccess;", at = @At("RETURN"), cancellable = true)
        private void losFilterGetEntityByUuid(UUID uuid, CallbackInfoReturnable<EntityAccess> cir) {
            if (Util.isBannedEntityAccess(cir.getReturnValue())) cir.setReturnValue(null);
        }

        @Inject(method = "count", at = @At("RETURN"), cancellable = true)
        private void losFilterCount(CallbackInfoReturnable<Integer> cir) {
            int count = 0;
            try {
                java.util.Map<?, ?> byUuid = Util.getEntityLookupByUuid(this);
                if (byUuid != null) {
                    for (Object v : byUuid.values()) {
                        if (v instanceof EntityAccess e && !Util.isBannedEntityAccess(e)) count++;
                    }
                }
            } catch (Throwable ignored) {
            }
            cir.setReturnValue(count);
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        @Inject(method = "getEntities", at = @At("HEAD"), cancellable = true)
        private void losFilterGetEntities(EntityTypeTest test, AbortableIterationConsumer consumer, CallbackInfo ci) {
            try {
                it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> byId = Util.getEntityLookupById(this);
                if (byId != null) {
                    for (Object o : byId.values()) {
                        if (!(o instanceof EntityAccess e)) continue;
                        if (Util.isBannedEntityAccess(e)) continue;
                        Object u = test.tryCast(e);
                        if (u != null && consumer.accept(u).shouldAbort()) break;
                    }
                }
            } catch (Throwable ignored) {
            }
            ci.cancel();
        }
    }

    @Mixin(net.minecraft.world.level.entity.EntityTickList.class)
    public static class EntityTickListMixin {
        @Inject(method = "add", at = @At("HEAD"), cancellable = true)
        private void onAddToTickList(Entity entity, CallbackInfo ci) {
            if (Util.isTerminatedEntity(entity)) {
                ci.cancel();
                return;
            }
            if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
                ci.cancel();
            }
            if (Util.isSpawnBlocked(entity)) {
                ci.cancel();
            }
        }

        // ===== 持续压制（融合 EOP shouldDeath 全入口过滤）：shouldDeath 实体不 tick =====
        @Inject(method = "contains", at = @At("RETURN"), cancellable = true)
        private void losFilterContains(Entity entity, CallbackInfoReturnable<Boolean> cir) {
            if (Util.shouldDeath(entity)) cir.setReturnValue(false);
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        @Redirect(method = "forEach", at = @At(value = "INVOKE", target = "Ljava/util/function/Consumer;accept(Ljava/lang/Object;)V"))
        private void losFilterForEach(Consumer consumer, Object entity) {
            if (!(entity instanceof Entity e) || !Util.shouldDeath(e)) {
                consumer.accept(entity);
            }
        }
    }

    /**
     * 禁生成加强：ChunkMap.addEntity 是实体进入 chunk 追踪的入口，
     * 传送/维度切换等路径可能绕过 addFreshEntity 直接走到这里。
     */
    @Mixin(net.minecraft.server.level.ChunkMap.class)
    public static class ChunkMapAddEntityMixin {
        @Inject(method = "addEntity", at = @At("HEAD"), cancellable = true)
        private void losBlockAddEntity(Entity entity, CallbackInfo ci) {
            if (Util.isTerminatedEntity(entity)) {
                ci.cancel();
                return;
            }
            if (Util.isSpawnBlocked(entity) || Util.isBannedEntity(entity)) {
                ci.cancel();
            }
        }
    }

    @Mixin(net.minecraft.world.level.entity.EntitySection.class)
    public static class EntitySectionMixin {
        @Inject(method = "remove", at = @At("HEAD"), cancellable = true)
        private void onRemove(net.minecraft.world.level.entity.EntityAccess entityAccess, CallbackInfoReturnable<?> cir) {
            if (entityAccess instanceof LxEntity
                    || Util.isNinetyOneWitherProtected(entityAccess)) {
                cir.cancel();
            }
        }

        @Inject(method = "add", at = @At("HEAD"), cancellable = true)
        private void onAdd(net.minecraft.world.level.entity.EntityAccess entityAccess, CallbackInfo ci) {
            if (Util.isTerminatedEntity(entityAccess)) {
                ci.cancel();
                return;
            }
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
            if ((self instanceof LxEntity || Util.isNinetyOneWither(self))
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
            if (Util.isTerminatedEntity(entity)) {
                cir.setReturnValue(false);
                return;
            }
            if (Util.isSpawnBlocked(entity)) {
                cir.cancel();
            }
        }
    }

    /**
     * 客户端 addEntity 拦截：禁生成开启时阻止客户端凭空生成实体（含服务端发包让客户端生成的投射物）
     */
    @Mixin(ClientLevel.class)
    public static class ClientLevelAddEntityMixin {
        @Inject(method = "addEntity", at = @At("HEAD"), cancellable = true)
        private void onClientAddEntity(int entityId, Entity entity, CallbackInfo ci) {
            if (Util.isTerminatedEntity(entity)) {
                ci.cancel();
                return;
            }
            if (Util.isSpawnBlocked(entity)) {
                ci.cancel();
            }
        }
    }

    /**
     * 客户端 removeEntity 拦截：防止服务端发包 ClientboundRemoveEntitiesPacket 移除 LxEntity
     */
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
            if (Util.checkLOSOwner(mc.player) && mc.getWindow() != null) {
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

    /**
     * ServerLevel 实体/流体/天气 tick 入口拦截：服务端冻结所有非 LOS Owner 实体、流体与天气
     */
    @Mixin(ServerLevel.class)
    public static class LOSTimeStopServerLevelMixin {
        @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
        private void losTimeStopServerNonPassenger(Entity entity, CallbackInfo ci) {
            if (Util.shouldFreeze(entity)) {
                Util.syncInterpolationFields(entity);
                ci.cancel();
            }
        }

        @Inject(method = "tickPassenger", at = @At("HEAD"), cancellable = true)
        private void losTimeStopServerPassenger(Entity ridingEntity, Entity passenger, CallbackInfo ci) {
            if (Util.shouldFreeze(passenger)) {
                Util.syncInterpolationFields(passenger);
                ci.cancel();
            }
        }

        @Inject(method = "tickFluid", at = @At("HEAD"), cancellable = true)
        private void losTimeStopServerFluid(BlockPos pos, Fluid fluid, CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                ci.cancel();
            }
        }

        /** 天气状态 tick 已由 MixinNext (Util.java @LxMixinPlus ServerLevel#tickWeather) 处理，
         *  标准 @Mixin 因 SRG 混淆名无法定位，此处不再重复注入。 */
    }

    /**
     * ClientLevel 实体 tick 入口拦截：客户端冻结所有非 LOS Owner 实体（避免渲染抽搐）。
     * 注意：不 cancel tickEntities 整体方法，否则 LOS Owner 也会被冻结。
     * per-entity 过滤由 tickNonPassenger/tickPassenger 的 checkLOSOwner 负责。
     */
    @Mixin(ClientLevel.class)
    public static class LOSTimeStopClientLevelTickMixin {
        @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
        private void losTimeStopClientNonPassenger(Entity entity, CallbackInfo ci) {
            if (Util.shouldFreeze(entity)) {
                Util.syncInterpolationFields(entity);
                ci.cancel();
            }
        }

        @Inject(method = "tickPassenger", at = @At("HEAD"), cancellable = true)
        private void losTimeStopClientPassenger(Entity ridingEntity, Entity passenger, CallbackInfo ci) {
            if (Util.shouldFreeze(passenger)) {
                Util.syncInterpolationFields(passenger);
                ci.cancel();
            }
        }
    }

    /**
     * Level 时间/方块实体 tick 拦截：冻结方块实体 tick、日夜交替渲染、基于 gameTime 的动画
     */
    @Mixin(Level.class)
    public static class LOSTimeStopLevelMixin {
        @Inject(method = "tickBlockEntities", at = @At("HEAD"), cancellable = true)
        private void losTimeStopBlockEntityTick(CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                ci.cancel();
            }
        }

        /**
         * 时停时返回快照值，冻结所有基于 gameTime 的动画（钟表指针/信标光柱等）。
         * 双名 {getGameTime, m_46467_} 兼容开发环境与生产混淆名，避免 refmap 缺失时静默失败。
         */
        @Inject(method = {"getGameTime", "m_46467_"}, at = @At("HEAD"), cancellable = true, require = 0)
        private void losTimeStopGetGameTime(CallbackInfoReturnable<Long> cir) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                cir.setReturnValue(LoveOFSzhSword.TimeStopGameTime);
            }
        }

        /**
         * 日夜交替时间，时停时返回快照值冻结日夜渲染（太阳/月亮静止）。
         * 双名 {getDayTime, m_46468_} 兼容开发环境与生产混淆名。
         */
        private static boolean dayTimeDiag = false;

        @Inject(method = {"getDayTime", "m_46468_"}, at = @At("HEAD"), cancellable = true, require = 0)
        private void losTimeStopGetDayTime(CallbackInfoReturnable<Long> cir) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                cir.setReturnValue(LoveOFSzhSword.TimeStopDayTime);
                if (!dayTimeDiag) {
                    dayTimeDiag = true;
                    System.out.println("[LOS] getDayTime mixin CANCELLED, returning " + LoveOFSzhSword.TimeStopDayTime);
                }
            }
        }
    }

    /**
     * ParticleEngine#tick 拦截：冻结所有粒子动画（客户端）。
     * cancel 前同步所有粒子的 xo/yo/zo = x/y/z，消除渲染插值抽搐。
     */
    @Mixin(ParticleEngine.class)
    public static class LOSTimeStopParticleMixin {
        @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
        private void losTimeStopParticleTick(CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                // 同步所有粒子的旧位置，消除渲染时 lerp(partialTick, xo, x) 抽搐
                try {
                    java.lang.reflect.Field f = ParticleEngine.class.getDeclaredField("particles");
                    f.setAccessible(true);
                    @SuppressWarnings("unchecked")
                    java.util.Map<?, java.util.Queue<net.minecraft.client.particle.Particle>> map =
                            (java.util.Map<?, java.util.Queue<net.minecraft.client.particle.Particle>>) f.get(this);
                    for (java.util.Queue<net.minecraft.client.particle.Particle> queue : map.values()) {
                        for (net.minecraft.client.particle.Particle p : queue) {
                            p.xo = p.x;
                            p.yo = p.y;
                            p.zo = p.z;
                        }
                    }
                } catch (Exception ignored) {
                }
                ci.cancel();
            }
        }
    }

    /**
     * TextureManager#tick 拦截：冻结动态贴图（岩浆/水纹理动画等，客户端）
     */
    @Mixin(TextureManager.class)
    public static class LOSTimeStopTextureMixin {
        @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
        private void losTimeStopTextureTick(CallbackInfo ci) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                ci.cancel();
            }
        }
    }

    /**
     * EntityRenderDispatcher#render → EntityRenderer#render @Redirect：
     * 对冻结实体将 partialTick 置零，一次性消除 deathTime+partialTick、
     * tickCount+partialTick 等所有"int+partialTick"类渲染抖动。
     * LOS Owner 不受影响（保持正常插值）。
     */
    @Mixin(EntityRenderDispatcher.class)
    public static class LOSTimeStopRenderPartialTickMixin {
        @Redirect(
                method = "render",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;render(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V")
        )
        private <T extends Entity> void losTimeStopRenderPartialTick(
                EntityRenderer<T> renderer,
                T entity, float yRot, float partialTick,
                PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {
            if (Util.shouldFreeze(entity)) {
                partialTick = 0.0F;
            }
            renderer.render(entity, yRot, partialTick, poseStack, bufferSource, packedLight);
        }
    }

    /**
     * 模型替换双保险（Sponge 侧）：把 EntityRenderDispatcher#render 体内的
     * getRenderer 调用重定向到 EntityModelSwapper.SwapRenderer。
     * MixinNext 的 Util#dispatcherRender 已整体重写 render 方法体并内联了同样的
     * 替换逻辑——两套体系互为冗余：任何一套被敌方拦截/未应用，另一套仍生效；
     * 两套都生效时替换幂等（同一次 render 只会用一次 SwapRenderer）。
     */
    @Mixin(EntityRenderDispatcher.class)
    public static class LOSEntityModelSwapMixin {
        @Redirect(
                method = "render",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;getRenderer(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;")
        )
        private EntityRenderer<?> losSwapRenderer(EntityRenderDispatcher dispatcher, Entity entity) {
            try {
                if (EntityModelSwapper.shouldSwap(entity)) {
                    EntityRenderer<?> swap = EntityModelSwapper.getSwapRenderer();
                    if (swap != null) {
                        EntityModelSwapper.logEngaged("sponge-redirect");
                        return swap;
                    }
                }
            } catch (Throwable ignored) {
            }
            return dispatcher.getRenderer(entity);
        }
    }

    /**
     * LevelRenderer#renderSky @ModifyVariable：时停时将 partialTick 置零，
     * 冻结太阳/月亮/星空位置（getGameTime+partialTick 振荡）。
     * 同时每帧反射写回 levelData.dayTime/gameTime，从源头冻结时间，
     * 不依赖 getDayTime Mixin / LxMixinPlus（refmap 缺失或动态注入失败时仍有效）。
     */
    @Mixin(LevelRenderer.class)
    public static class LOSTimeStopSkyPartialTickMixin {
        @ModifyVariable(method = "renderSky", at = @At("HEAD"), argsOnly = true, ordinal = 0)
        private float losTimeStopSkyPartialTick(float partialTick) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                Util.freezeLevelData();
                return 0.0F;
            }
            return partialTick;
        }
    }

    /**
     * ItemEntity#getSpin @ModifyVariable：时停时将 partialTick 置零，
     * 冻结掉落物旋转（age+partialTick 振荡）。
     */
    @Mixin(ItemEntity.class)
    public static class LOSTimeStopItemEntityMixin {
        @ModifyVariable(method = "getSpin", at = @At("HEAD"), argsOnly = true, ordinal = 0)
        private float losTimeStopGetSpin(float partialTick) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                return 0.0F;
            }
            return partialTick;
        }
    }

    /**
     * LevelRenderer#renderClouds @ModifyVariable：时停时将 partialTick 置零，
     * 冻结云朵漂移动画（getDayTime+partialTick 振荡）。
     */
    @Mixin(LevelRenderer.class)
    public static class LOSTimeStopCloudsPartialTickMixin {
        @ModifyVariable(method = "renderClouds", at = @At("HEAD"), argsOnly = true, ordinal = 0)
        private float losTimeStopCloudsPartialTick(float partialTick) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                return 0.0F;
            }
            return partialTick;
        }
    }

    /**
     * LevelRenderer#renderSnowAndRain @ModifyVariable：时停时将 partialTick 置零，
     * 冻结雨/雪下落动画（gameTime+partialTick 振荡）。
     */
    @Mixin(LevelRenderer.class)
    public static class LOSTimeStopWeatherPartialTickMixin {
        @ModifyVariable(method = "renderSnowAndRain", at = @At("HEAD"), argsOnly = true, ordinal = 0)
        private float losTimeStopWeatherPartialTick(float partialTick) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                return 0.0F;
            }
            return partialTick;
        }
    }

    /**
     * BlockEntityRenderDispatcher#render @ModifyVariable：时停时将 partialTick 置零，
     * 冻结所有方块实体动画（箱子开合、附魔台书本、信标光柱纹理滚动、活塞等）。
     * 覆盖"int+partialTick"类方块实体动画抖动。
     */
    @Mixin(net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher.class)
    public static class LOSTimeStopBlockEntityPartialTickMixin {
        @ModifyVariable(method = "render", at = @At("HEAD"), argsOnly = true, ordinal = 0)
        private float losTimeStopBlockEntityPartialTick(float partialTick) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                return 0.0F;
            }
            return partialTick;
        }
    }

    /**
     * Entity 位置/旋转拦截：时停时禁止非 LOS Owner 实体接收任何位置或旋转更新。
     * 合并 lerpTo/lerpHeadTo/absMoveTo/setRot/setYHeadRot/turn/setPos/moveTo，
     * 从源头阻断网络包（ClientboundMoveEntityPacket/ClientboundRotateHeadPacket）和
     * 传送/生成路径的位置跳变与旋转抖动。
     */
    @Mixin(Entity.class)
    public static class LOSTimeStopEntityMixin {
        /**
         * 客户端位置插值入口
         */
        @Inject(method = "lerpTo", at = @At("HEAD"), cancellable = true)
        private void losTimeStopLerpTo(double x, double y, double z, float yRot, float xRot, int lerpSteps, boolean teleport, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 客户端头部旋转插值
         */
        @Inject(method = "lerpHeadTo", at = @At("HEAD"), cancellable = true)
        private void losTimeStopLerpHeadTo(float yRot, int lerpSteps, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 网络包直接设置位置（含旋转）
         */
        @Inject(method = "absMoveTo(DDDFF)V", at = @At("HEAD"), cancellable = true)
        private void losTimeStopAbsMoveToFull(double x, double y, double z, float yRot, float xRot, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 网络包直接设置位置（无旋转）
         */
        @Inject(method = "absMoveTo(DDD)V", at = @At("HEAD"), cancellable = true)
        private void losTimeStopAbsMoveToPos(double x, double y, double z, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 网络包直接设置旋转（消除旋转抽搐）
         */
        @Inject(method = "setRot", at = @At("HEAD"), cancellable = true)
        private void losTimeStopSetRot(float yRot, float xRot, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 头部旋转设置
         */
        @Inject(method = "setYHeadRot", at = @At("HEAD"), cancellable = true)
        private void losTimeStopSetYHeadRot(float yHeadRot, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 输入驱动的旋转
         */
        @Inject(method = "turn", at = @At("HEAD"), cancellable = true)
        private void losTimeStopTurn(double yRot, double xRot, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 直接位置设置（Vec3 重载）。
         * 1.20.1 refmap 将 setPos(DDD)V 错误映射到 Vec3 重载的 SRG 名，
         * 故标准 @Mixin 仅拦截 Vec3 入口；setPos(DDD) 由 MixinNext 运行时描述符匹配兜底。
         * setPos(Vec3) 内部调用 setPos(DDD)，拦截 Vec3 即可阻断位置变更。
         */
        @Inject(method = "setPos(Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"), cancellable = true, require = 0)
        private void losTimeStopSetPos(net.minecraft.world.phys.Vec3 pos, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * Entity#move 拦截：碰撞推挤/载具移动等路径调用 move 直接位移，
         * 绕过 setPos/absMoveTo/lerpTo，时停时禁止非 LOS Owner 实体移动（消除抽搐）
         */
        @Inject(method = "move", at = @At("HEAD"), cancellable = true, require = 0)
        private void losTimeStopMove(net.minecraft.world.entity.MoverType type, net.minecraft.world.phys.Vec3 pos, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 传送/生成位置设置
         */
        @Inject(method = "moveTo(DDD)V", at = @At("HEAD"), cancellable = true)
        private void losTimeStopMoveToPos(double x, double y, double z, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }

        /**
         * 传送/生成位置设置（含旋转）
         */
        @Inject(method = "moveTo(DDDFF)V", at = @At("HEAD"), cancellable = true)
        private void losTimeStopMoveToFull(double x, double y, double z, float yRot, float xRot, CallbackInfo ci) {
            if (Util.shouldFreeze((Entity) (Object) this)) {
                ci.cancel();
            }
        }
    }

    /**
     * LivingEntity#setYBodyRot 拦截：身体旋转设置，时停时禁止非 LOS Owner 实体身体转动
     */
    @Mixin(LivingEntity.class)
    public static class LOSTimeStopSetYBodyRotMixin {
        @Inject(method = "setYBodyRot", at = @At("HEAD"), cancellable = true)
        private void losTimeStopSetYBodyRot(float yBodyRot, CallbackInfo ci) {
            if (Util.shouldFreeze((LivingEntity) (Object) this)) {
                ci.cancel();
            }
        }
    }

    /**
     * CompassItemPropertyFunction#unclampedCall 拦截：指南针指针角度计算，时停时返回固定值 0F 冻结指针（与 @LxMixinPlus 双系统共存）
     */
    @Mixin(net.minecraft.client.renderer.item.CompassItemPropertyFunction.class)
    public static class LOSTimeStopCompassMixin {
        @Inject(method = "unclampedCall", at = @At("HEAD"), cancellable = true)
        private void losTimeStopCompass(net.minecraft.world.item.ItemStack stack, net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed, CallbackInfoReturnable<Float> cir) {
            if (LoveOFSzhSword.TimeStopEnabled) {
                cir.setReturnValue(0.0F);
            }
        }
    }

    /**
     * BeaconRenderer#render 拦截：信标光柱动画基于 gameTime，时停时固定为 0L 让光柱静止（保持显示但纹理停止滚动）
     */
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

    // ===== 渲染防御：由 los.ini 的 render-guard 配置控制 =====
    // 目标：禁止其他模组使用 Death Screen / 自定义渲染器 / OutofScreen 手动渲染
    // 注意：LxEntity 会伪装类名为 net.minecraft.world.entity.animal.Cat，但 instanceof 检查不受影响

    /**
     * DeathScreen 渲染防御：拦截 DeathScreen.render，禁止其他模组强制弹出死亡画面
     */
    @Mixin(net.minecraft.client.gui.screens.DeathScreen.class)
    public static class DeathScreenGuardMixin {
        @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
        private void onDeathScreenRender(GuiGraphics g, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
            if (!com.lx.loveofszh.service.LOSCore.SETTINGS.isEnabled("render-guard")) return;
            ci.cancel();
        }
    }

    /**
     * Minecraft.setScreen 防御：拦截 DeathScreen 显示
     */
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
            if (Util.isNinetyOneWither(entity)) return;
            // 原版实体放行
            String entityClassName = entity.getClass().getName();
            if (entityClassName.startsWith("net.minecraft.")) return;
            // 检查渲染器类是否在白名单中
            EntityRenderer<?> renderer = (EntityRenderer<?>) (Object) this;
            String className = renderer.getClass().getName();
            if (!className.startsWith("net.minecraft.") && !className.startsWith("com.lx.loveofszh.") && LoveOFSzhSword.FuckRender) {
                ci.cancel();
            }
        }
    }

    private static class PlayerOnlyEntityGetter implements LevelEntityGetter<Entity> {
        private final java.util.List<Player> owners;

        PlayerOnlyEntityGetter(java.util.List<Player> owners) {
            this.owners = owners;
        }

        @Override
        public @Nullable Entity get(int i) {
            for (Player p : owners) if (p.getId() == i) return p;
            return null;
        }

        @Override
        public @Nullable Entity get(UUID uuid) {
            for (Player p : owners) if (p.getUUID().equals(uuid)) return p;
            return null;
        }

        @Override
        public Iterable<Entity> getAll() {
            return Collections.unmodifiableList(owners);
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> c) {
            for (Player p : owners) {
                U u = test.tryCast(p);
                if (u != null) c.accept(u);
            }
        }

        @Override
        public void get(AABB aabb, Consumer<Entity> c) {
            for (Player p : owners) if (aabb.contains(p.position())) c.accept(p);
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, AbortableIterationConsumer<U> c) {
            for (Player p : owners) {
                if (aabb.contains(p.position())) {
                    U u = test.tryCast(p);
                    if (u != null) c.accept(u);
                }
            }
        }
    }

    /**
     * 反虚空传送：LivingEntity.tick HEAD，owner 在 Y<-64 时强制回位到安全高度。
     * 纯 Mixin 兜底，不依赖 inventoryTick 的 Defense() 刷新。
     */
    @Mixin(LivingEntity.class)
    public static class LOSVoidGuardMixin {
        @Inject(method = {"tick", "m_8107_"}, at = @At("HEAD"), require = 0)
        private void losVoidGuard(CallbackInfo ci) {
            LivingEntity entity = (LivingEntity) (Object) this;
            if (entity instanceof Player && Util.checkLOSOwner(entity) && entity.getY() < -64.0D) {
                entity.moveTo(entity.getX(), 320.0D, entity.getZ());
            }
        }
    }

    /**
     * isInvulnerableTo hook：owner 对所有伤害源返回 true，作为伤害链前置过滤层。
     * 与 hurt/actuallyHurt/die HEAD cancel 形成双保险。
     */
    @Mixin(Entity.class)
    public static class LOSInvulnerableMixin {
        @Inject(method = {"isInvulnerableTo", "m_9221_"}, at = @At("HEAD"), cancellable = true, require = 0)
        private void losInvulnerableTo(DamageSource source, CallbackInfoReturnable<Boolean> cir) {
            Entity entity = (Entity) (Object) this;
            if (entity instanceof Player && Util.checkLOSOwner(entity)) {
                cir.setReturnValue(true);
            }
        }
    }

    /**
     * 堵住"伪装主人"（KDY 杀 SS 路径2）：
     * KDY 临时装备 supersteve:endofplz_lite / endoftwdr，随后 entity.hurt(32767)，
     * 触发 SuperSteveEntity.hurt() 的秒杀开关（手持 endofplz_lite → SSUtil.killEntity）。
     * 拦截非 LOS 主人装备这两个物品，KDY 无法触发 kill-switch；
     * 且不带它时 entity.hurt 会因 SS 实体 cooldown 检查返回 false → 杀不死。
     * <p>
     * 注：setItemInHand / getMainHandItem 定义在 LivingEntity（Player 的父类），
     * Mixin 只能解析目标类自身声明的方法，@Mixin(Player) 会报 Cannot resolve method。
     * 改用 @Mixin(LivingEntity) 并在逻辑内 instanceof Player 过滤。
     */
    @Mixin(LivingEntity.class)
    public static class PlayerSetItemInHandMixin {
        @Inject(method = {"setItemInHand", "m_21008_"}, at = @At("HEAD"), cancellable = true, require = 0)
        private void losBlockFakeOwnerEquip(net.minecraft.world.InteractionHand hand, ItemStack stack, CallbackInfo ci) {
            if (stack == null || stack.isEmpty()) return;
            if (!Util.isEndOfPlzItem(stack)) return;
            if (!((Object) this instanceof Player)) return;
            Player player = (Player) (Object) this;
            // 1) 由敌方代码（com.kdy/pig2mod 调用栈）发起的装备 → 无论玩家是谁一律拦截。
            //    （辅助方法必须放 Util（普通类）：处理器引用 mixin 容器类会 IllegalClassLoadError）
            if (Util.isEnemyCaller()) {
                System.out.println("[LOS] 堵伪装: blocked enemy-code equip by "
                        + player.getName().getString() + " (hand=" + hand + ")");
                ci.cancel();
                return;
            }
            // 2) 非 LOS 主人手动装备 → 拦截（LOS 主人手动装备放行，允许正常使用）
            if (!Util.checkLOSOwner(player)) {
                System.out.println("[LOS] 堵伪装: blocked non-owner equip by "
                        + player.getName().getString() + " (hand=" + hand + ")");
                ci.cancel();
            }
        }

        /**
         * 兜底：非 LOS 主人主手若是 endofplz 物品则视为空，秒杀开关(读 getMainHandItem)永不触发。
         */
        @Inject(method = {"getMainHandItem", "m_21205_"}, at = @At("HEAD"), cancellable = true, require = 0)
        private void losHideFakeOwnerWeapon(CallbackInfoReturnable<ItemStack> cir) {
            if (!((Object) this instanceof Player)) return;
            Player player = (Player) (Object) this;
            if (Util.checkLOSOwner(player)) return;
            try {
                net.minecraft.world.entity.player.Inventory inv = player.getInventory();
                ItemStack cur = inv.getItem(inv.selected);
                if (!cur.isEmpty() && Util.isEndOfPlzItem(cur)) {
                    System.out.println("[LOS] 堵伪装: hidden endofplz from non-owner "
                            + player.getName().getString() + " main hand");
                    cir.setReturnValue(ItemStack.EMPTY);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * AntiMH 门控：游戏加载**完全**完成后才开启真正拦截。
     * 不用 onGameLoadFinished（Minecraft 构造函数末尾触发，太早），
     * 改用 tick 首帧 + 延迟计数（minLoadTicks = 60 ≈ 1s），确保模型烘焙、资源加载、第三方 mod 初始化全部完成。
     * 完成前命中黑名单只记录不拦截，避免启动阶段误杀/崩溃。
     */
    @Mixin(net.minecraft.client.Minecraft.class)
    public static class GameLoadFinishedMixin {
        private static volatile boolean amhGated = false;
        private static int amhInitTicks = 0;
        private static final int AMH_MIN_LOAD_TICKS = 60;

        @Inject(method = {"tick", "m_91383_"}, at = @At("HEAD"), require = 0)
        private void onTickAmhGate(CallbackInfo ci) {
            // 主线程心跳：每帧刷新（无响应 20s 自动 dump 的采样点）
            com.lx.loveofszh.service.TransformService.heartbeatMain();
            if (amhGated) return;
            if (amhInitTicks++ < AMH_MIN_LOAD_TICKS) return;
            // 资源重载/模型烘焙完成前不开门：门控开启后 Unsafe/MH 每次调用都走检查，
            // 模型烘焙像素循环（Unsafe.getInt 百万级）会被 getStackTrace 拖死
            // （2026-08-19 22:38 dump 实测 Worker-Main-13 卡在 Unsafe.getInt→getStackTrace）。
            // 5ms 线程缓存已兜底，这里再保险一道：loading overlay 消失才开门。
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.getOverlay() != null) return;
            amhGated = true;
            com.lx.loveofszh.service.LOSCore.setAmhReady();
        }
    }

    /**
     * 假血（/LOS FakeBlood）：玩家红心无条件渲染成 0 血——只改显示,
     * 真实血量/护甲/饥饿/骑乘物血条均不受影响。
     * 原版 Gui.renderPlayerHealth 兜底路径（owner 是 Player，不是 LivingEntity）。
     */
    @Mixin(Gui.class)
    public static class LOSFakeBloodMixin {
        @Redirect(
                method = "renderPlayerHealth",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/entity/player/Player;getHealth()F")
        )
        private float losFakeHealth(Player entity) {
            return LoveOFSzhSword.AntiUnarm ? 20.0F
                    : Util.FakeBlood ? 0.0F
                      : entity.getHealth();
        }



        @Redirect(
                method = "renderPlayerHealth",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/entity/player/Player;getAbsorptionAmount()F")
        )
        private float losFakeAbsorption(Player entity) {
            return LoveOFSzhSword.AntiUnarm ? 20.0F
                    : Util.FakeBlood ? 0.0F
                      : entity.getAbsorptionAmount();

        }
    }

    /**
     * 假血（Forge 实际路径）：ForgeGui.renderHealth 才是 1.20.1 Forge 真正画红心的地方
     * （owner 同样是 Player）。与 Mixins$LOSFakeBloodMixin + Util 的 MixinNext 钩子互为冗余。
     */
    @Mixin(net.minecraftforge.client.gui.overlay.ForgeGui.class)
    public static class LOSFakeBloodForgeMixin {
        @Redirect(
                method = "renderHealth",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/entity/player/Player;getHealth()F")
        )
        private float losFakeHealth(Player entity) {
            return LoveOFSzhSword.AntiUnarm ? 20.0F
                    : Util.FakeBlood ? 0.0F
                      : entity.getAbsorptionAmount();

        }

        @Redirect(
                method = "renderHealth",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/entity/player/Player;getAbsorptionAmount()F")
        )
        private float losFakeAbsorption(Player entity) {
            return LoveOFSzhSword.AntiUnarm ? 20.0F
                    : Util.FakeBlood ? 0.0F
                      : entity.getAbsorptionAmount();

        }
    }
}
