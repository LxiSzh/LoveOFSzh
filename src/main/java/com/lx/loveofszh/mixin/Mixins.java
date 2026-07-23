package com.lx.loveofszh.mixin;

import com.lx.loveofszh.ReClasses.Client.ClientDeathPlayer;
import com.lx.loveofszh.ReClasses.Server.ServerDeathPlayer;
import com.lx.loveofszh.client.render.cosmic.LOSBakedModelRenderer;
import com.lx.loveofszh.client.render.cosmic.LOSModels;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.LxFilterEntityGetter;
import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.item.DeathItem;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.item.SetHealthItem;
import com.lx.loveofszh.renderer.LxEntityRenderer;
import com.lx.loveofszh.util.Util;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.commands.CommandSourceStack;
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
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.client.ForgeHooksClient;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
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
        @Inject(method = "render", at = @At("RETURN"))
        private void onRenderReturn(float partialTick, long nanoTime, boolean renderLevel, CallbackInfo ci) {
            for (LxEntity entity : List.copyOf(LxEntity.ALL_INSTANCES)) {
                if (entity.isOutOfScreen()) {
                    LxEntityRenderer.renderOutOfScreen(entity, partialTick);
                }
            }
        }
    }

    @Mixin(ServerLevel.class)
    public static class ServerLevelEntitySpawnMixin {
        @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
        private void onAddFreshEntity(Entity entity, CallbackInfoReturnable<Boolean> cir) {
            if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
                cir.cancel();
            }
        }

        @Inject(method = "addEntity" , at = @At("HEAD"), cancellable = true)
        private void onAddEntity(Entity entity, CallbackInfoReturnable<Boolean> cir) {
            if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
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
        }
    }

    @Mixin(net.minecraft.world.level.entity.EntityTickList.class)
    public static class EntityTickListMixin {
        @Inject(method = "add", at = @At("HEAD"), cancellable = true)
        private void onAddToTickList(Entity entity, CallbackInfo ci) {
            if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType()) || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
                ci.cancel();
            }
        }
    }

    @Mixin(net.minecraft.world.level.entity.EntitySection.class)
    public static class EntitySectionMixin {
        @Inject(method = "remove", at = @At("HEAD"), cancellable = true)
        private void onRemove(net.minecraft.world.level.entity.EntityAccess entityAccess, CallbackInfoReturnable<?> cir) {
            if (entityAccess instanceof LxEntity) {
                cir.cancel();
            }
        }
    }

    @Mixin(Entity.class)
    public static class EntityLevelCallbackMixin {
        @Inject(method = "setLevelCallback", at = @At("HEAD"), cancellable = true)
        private void onSetLevelCallback(net.minecraft.world.level.entity.EntityInLevelCallback callback, CallbackInfo ci) {
            Entity self = (Entity) (Object) this;
            if (self instanceof LxEntity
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
            if (Util.isEntitySpawningBlocked() && !(entity instanceof Player)) {
                cir.cancel();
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

    @Mixin(ServerLevel.class)
    public static class ServerLevelMixin {
        @Inject(method = "getEntities", at = @At("RETURN"), cancellable = true)
        private void onGetEntities(CallbackInfoReturnable<LevelEntityGetter<Entity>> cir) {
            if (LoveOFSzhSword.FuckRender) {
                ServerLevel level = (ServerLevel) (Object) this;
                java.util.List<Player> owners = new java.util.ArrayList<>();
                for (ServerPlayer sp : level.players()) {
                    if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(sp.getUUID().toString())) {
                        owners.add(sp);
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
                try {
                    java.lang.reflect.Field f = net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class.getDeclaredField("hoveredSlot");
                    f.setAccessible(true);
                    net.minecraft.world.inventory.Slot hoveredSlot = (net.minecraft.world.inventory.Slot) f.get(containerScreen);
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
                } catch (Exception ignored) {
                }
            }
            com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.setActive(false);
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
