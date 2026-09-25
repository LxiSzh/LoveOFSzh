package com.lx.loveofszh.mixin;

import com.lx.loveofszh.bytecode.MixinNext;
import com.lx.loveofszh.entity.nineonewither.client.font;
import com.lx.loveofszh.item.DeathItem2;
import com.lx.loveofszh.recode.client.DeathScreen;

import com.google.common.collect.Iterables;
import com.lx.loveofszh.recode.client.ClientGodPlayer;
import com.lx.loveofszh.recode.server.ServerGodPlayer;
import com.lx.loveofszh.client.render.cosmic.LOSBakedModelRenderer;
import com.lx.loveofszh.client.render.cosmic.LOSModels;
import com.lx.loveofszh.client.render.cosmic.LOSSwordTooltipRenderer;
import com.lx.loveofszh.client.render.postprocess.LOSPostProcessPipeline;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.LxFilterEntityGetter;
import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.item.DeathItem;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.item.SetHealthItem;
import com.lx.loveofszh.client.render.LxEntityRenderer;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.bytecode.FastStack;
import com.lx.loveofszh.bytecode.MixinNext.Call;
import com.lx.loveofszh.bytecode.MixinNext.LxMixinPlus;
import com.lx.loveofszh.bytecode.MixinNext.Mode;
import com.lx.loveofszh.util.Util;
import com.mojang.blaze3d.vertex.PoseStack;

import com.mojang.math.Axis;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.item.CompassItemPropertyFunction;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.*;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.entity.PartEntity;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static com.lx.loveofszh.util.Util.*;

/**
 * LxMixinPlus 宿主类，MixinNext 注入时 parser 直接扫描此类的所有
 * {@link LxMixinPlus} 泛型方法。包含：
 * - 原 Mixins.java 55 个 SMixin 内类全部转为 LxMixinPlus;
 * - Util.java 原有 146 个 LxMixinPlus 钩子全部移入此文件;
 * - renderForcedDeathScreen 统合后的渲染入口;
 * - PlayerOnlyEntityGetter 内部 helper 类。
 */
public class Mixins {

    private static com.lx.loveofszh.recode.client.DeathScreen forcedDeathScreen;
    private static long forcedDeathLastNano = -1L;



    // MadnessEntities.void crashGame(int, String[]) [CLEAR]
    @LxMixinPlus(extra = true, clazz = "net.madness.MadnessEntities", method = "void crashGame(int, String[])", mode = Mode.CLEAR)
    public static void madnessCrashGame() {
    }

    // Minecraft.void setScreen(net.minecraft.client.gui.screens.Screen) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.Minecraft", method = "void setScreen(net.minecraft.client.gui.screens.Screen)", mode = Mode.INSERT)
    public static void setScreen(Minecraft zhis, Screen p_91153_, Call<Void> call) {
        if (!LoveOFSzhSword.FuckRender || p_91153_ == null) return;
        // LOS 死亡 Screen 白名单放行（与 Mixins.java SetScreenFuckRenderMixin 对称）
        if (p_91153_ instanceof com.lx.loveofszh.recode.client.DeathScreen) return;
        call.cancel();
    }

    // Minecraft.void tick() [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.Minecraft",
            method = "void tick()", mode = Mode.APPEND)
    public static void mcTickDeathScreenGuard(Minecraft mc, Call<Void> call) {
        if (com.lx.loveofszh.item.DeathItem.Dead) {
            Screen cur = Minecraft.getInstance().screen;
            if (cur == null || !cur.getClass().getName().equals("com.lx.loveofszh.recode.client.DeathScreen")) {
                try {
                    com.lx.loveofszh.recode.client.DeathScreen ds =
                            new com.lx.loveofszh.recode.client.DeathScreen();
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

    // Minecraft.void tick() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.Minecraft", method = "void tick()", mode = Mode.INSERT)
    public static void mcTick(Minecraft zhis, Call<Void> call) {
        // 强制死亡 Screen 恢复 — 第二套 Mixin 注入点，
        // 与 Mixins.java SetScreenFuckRenderMixin.onTick 互为冗余（幂等：先查后恢复）
        if (com.lx.loveofszh.item.DeathItem.Dead) {
            Screen cur = Minecraft.getInstance().screen;
            if (!(cur instanceof com.lx.loveofszh.recode.client.DeathScreen)) {
                try {
                    Minecraft mc = Minecraft.getInstance();
                    com.lx.loveofszh.recode.client.DeathScreen ds =
                            new com.lx.loveofszh.recode.client.DeathScreen();
                    mc.screen = ds;
                    ds.init(mc, mc.getWindow().getGuiScaledWidth(),
                            mc.getWindow().getGuiScaledHeight());
                    mc.mouseHandler.releaseMouse();
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        if (LoveOFSzhSword.FuckRender) {
            Minecraft.getInstance().screen = null;
        }
    }

    // Minecraft.void updateTitle() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.Minecraft", method = "void updateTitle()", mode = Mode.INSERT)
    public static void updateTitle(Minecraft zhis, Call<Void> call) {
        if (checkLOSOwner(Minecraft.getInstance().player) && zhis.getWindow() != null) {
            String title = "LoveOFSzh | " + zhis.fps + " FPS";
            zhis.getWindow().setTitle(title);
        }
    }

    // MouseHandler.void releaseMouse() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.MouseHandler", method = "void releaseMouse()", mode = Mode.INSERT)
    public static void releaseMouse(MouseHandler zhis, Call<Void> call) {
        try {
            Minecraft mc = zhis.minecraft;
            if ((BlockGUI || checkLOSOwner(mc.player)) && !isAllowScreen(mc.screen)) {
                call.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    // Gui.void render(net.minecraft.client.gui.GuiGraphics, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.Gui", method = "void render(net.minecraft.client.gui.GuiGraphics, float)", mode = Mode.INSERT)
    public static void guiRender(Gui zhis, GuiGraphics p_283488_, float p_282559_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) {
            call.cancel();
        }
    }

    // GuiGraphics.void fillGradient(net.minecraft.client.renderer.RenderType, int, int, int, int, ... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.GuiGraphics", method = "void fillGradient(net.minecraft.client.renderer.RenderType, int, int, int, int, int, int, int)", mode = Mode.INSERT)
    public static void guiFillGradient(GuiGraphics zhis, net.minecraft.client.renderer.RenderType p_285448_, int p_285035_, int p_284963_, int p_284982_, int p_285256_, int p_285335_, int p_285350_, int p_285408_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) call.cancel();
    }

    // GuiGraphics.void renderFakeItem(net.minecraft.world.item.ItemStack, int, int) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.GuiGraphics", method = "void renderFakeItem(net.minecraft.world.item.ItemStack, int, int)", mode = Mode.INSERT)
    public static void guiRenderFakeItem(GuiGraphics zhis, ItemStack p_281412_, int p_281868_, int p_283605_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) call.cancel();
    }

    // GuiGraphics.void renderTooltipInternal(net.minecraft.client.gui.Font, java.util.List, int, i... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.GuiGraphics",
            method = "void renderTooltipInternal(net.minecraft.client.gui.Font, java.util.List, int, int, net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner)", mode = Mode.INSERT)
    public static void renderLOSSwordTooltip(GuiGraphics gfx, net.minecraft.client.gui.Font font,
                                             List<net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent> components,
                                             int x, int y,
                                             net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner positioner,
                                             Call<Void> call) {
        ItemStack ts = gfx.tooltipStack;
        if (ts != null && ts.is(LOSItems.LOVEOFSZH.get()) && !components.isEmpty()) {
            LOSSwordTooltipRenderer.render(gfx, ts);
            call.cancel();
        }
    }

    // BossHealthOverlay.void render(net.minecraft.client.gui.GuiGraphics) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.components.BossHealthOverlay", method = "void render(net.minecraft.client.gui.GuiGraphics)", mode = Mode.INSERT)
    public static void bossBarRender(BossHealthOverlay zhis, GuiGraphics p_283175_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) {
            call.cancel();
        }
    }

    // DeathScreen.void render(net.minecraft.client.gui.GuiGraphics, int, int, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.screens.DeathScreen",
            method = "void render(net.minecraft.client.gui.GuiGraphics, int, int, float)", mode = Mode.INSERT)
    public static void deathScreenGuard(net.minecraft.client.gui.screens.DeathScreen screen, GuiGraphics g,
                                        int mouseX, int mouseY, float partialTick, Call<Void> call) {
        if (!com.lx.loveofszh.core.LOSCore.SETTINGS.isEnabled("render-guard")) return;
        call.cancel();
    }

    // Screen.void render(net.minecraft.client.gui.GuiGraphics, int, int, float) [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.screens.Screen", method = "void render(net.minecraft.client.gui.GuiGraphics, int, int, float)", mode = Mode.APPEND)
    public static void renderScreenEffect(Screen screen, net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick, Call<Void> call) {
        if (screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen) {
            net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> containerScreen =
                    (net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) screen;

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

    // Screen.void render(net.minecraft.client.gui.GuiGraphics, int, int, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.screens.Screen", method = "void render(net.minecraft.client.gui.GuiGraphics, int, int, float)", mode = Mode.INSERT)
    public static void render(Screen screen, net.minecraft.client.gui.GuiGraphics p_281549_, int p_281550_, int p_282878_, float p_282465_, Call<Void> call) {
        try {
            if (screen.getMinecraft() != null
                    && (BlockGUI || checkLOSOwner(screen.getMinecraft().player))
                    && !isAllowScreen(screen)) {
                call.cancel();
            }
            if (LoveOFSzhSword.FuckRender) {
                call.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    // Screen.void renderBackground(net.minecraft.client.gui.GuiGraphics) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.screens.Screen", method = "void renderBackground(net.minecraft.client.gui.GuiGraphics)", mode = Mode.INSERT)
    public static void renderBackground(Screen zhis, GuiGraphics p_283688_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) {
            call.cancel();
        }
    }

    // ClientLevel.java.lang.Iterable entitiesForRendering() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel", method = "java.lang.Iterable entitiesForRendering()")
    public static Iterable<Entity> clEntitiesForRendering(ClientLevel zhis) {

        if (zhis.getEntities() instanceof LevelEntityGetterAdapter<Entity> adapter) {
            GETTERS.get(SC_CLIENT).add(adapter);
            return laGetAll(adapter);
        }
        return zhis.getEntities().getAll();
    }

    // ClientLevel.net.minecraft.world.level.entity.LevelEntityGetter getEntities() [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel", method = "net.minecraft.world.level.entity.LevelEntityGetter getEntities()", mode = Mode.APPEND)
    public static void clGetEntities(ClientLevel zhis, Call<LevelEntityGetter<Entity>> call) {
        if (LoveOFSzhSword.FuckRender) {
            Minecraft mc = Minecraft.getInstance();
            Player player = mc.player;
            if (player != null) {
                call.cancel(new LevelEntityGetter<>() {
                    @Override
                    public @org.jetbrains.annotations.Nullable Entity get(int i) {
                        if (player.getId() == i) return player;
                        for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                            if (e.getId() == i) return e;
                        }
                        return null;
                    }

                    @Override
                    public @org.jetbrains.annotations.Nullable Entity get(UUID uuid) {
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

    // ClientLevel.void addEntity(int, net.minecraft.world.entity.Entity) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel",
            method = "void addEntity(int, net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void clientAddEntity(ClientLevel level, int entityId, Entity entity, Call<Void> call) {
        if (Util.isTerminatedEntity(entity)) {
            call.cancel();
            return;
        }
        if (Util.isSpawnBlocked(entity)) {
            call.cancel();
        }
    }

    // ClientLevel.void removeEntity(int, net.minecraft.world.entity.Entity$RemovalReason) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel",
            method = "void removeEntity(int, net.minecraft.world.entity.Entity$RemovalReason)", mode = Mode.INSERT)
    public static void clientRemoveEntity(ClientLevel level, int entityId, Entity.RemovalReason reason, Call<Void> call) {
        for (LxEntity entity : LxEntity.ALL_INSTANCES) {
            if (entity.getId() == entityId) {
                call.cancel();
                return;
            }
        }
    }

    // ClientLevel.void tickNonPassenger(net.minecraft.world.entity.Entity) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel", method = "void tickNonPassenger(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losTimeStopClientNonPassenger(ClientLevel level, net.minecraft.world.entity.Entity entity, Call<Void> call) {
        if (shouldFreeze(entity)) {
            syncInterpolationFields(entity);
            call.cancel();
        }
    }

    // ClientLevel.void tickPassenger(net.minecraft.world.entity.Entity, net.minecraft.world.entity... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel", method = "void tickPassenger(net.minecraft.world.entity.Entity, net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losTimeStopClientPassenger(ClientLevel level, net.minecraft.world.entity.Entity riding, net.minecraft.world.entity.Entity passenger, Call<Void> call) {
        if (shouldFreeze(passenger)) {
            syncInterpolationFields(passenger);
            call.cancel();
        }
    }

    // ClientPacketListener.void handleContainerSetSlot(net.minecraft.network.protocol.game.ClientboundConta... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientPacketListener", method = "void handleContainerSetSlot(net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket)", mode = Mode.INSERT)
    public static void clientPacketListenerHandleContainerSetSlot(ClientPacketListener zhis, net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket pkt, Call<Void> call) {
        if (!LoveOFSzhSword.AntiUnarm) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null && checkLOSOwner(mc.player)) {
                ItemStack stack = pkt.getItem();
                if (stack == null || stack.isEmpty()) {
                    // 检查是否针对玩家背包主手槽
                    int containerId = pkt.getContainerId();
                    int slot = pkt.getSlot();
                    // containerId == 0 表示玩家背包
                    if (containerId == 0 && slot == 0) {
                        call.cancel();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ParticleEngine.void tick() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.particle.ParticleEngine", method = "void tick()", mode = Mode.INSERT)
    public static void losTimeStopParticleEngine(net.minecraft.client.particle.ParticleEngine engine, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    // LocalPlayer.boolean shouldShowDeathScreen() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.player.LocalPlayer", method = "boolean shouldShowDeathScreen()", mode = Mode.INSERT)
    public static void localShouldShowDeathScreen(LocalPlayer zhis, Call<Boolean> call) {
        if (checkLOSOwner(zhis)) call.cancel(false);
    }

    // LocalPlayer.void aiStep() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.player.LocalPlayer", method = "void aiStep()", mode = Mode.INSERT)
    public static void localPlayerAiStepFreeze(LocalPlayer zhis, Call<Void> call) {
        if (com.lx.loveofszh.item.DeathItem2.active) {
            call.cancel(null);
        }
    }

    // LocalPlayer.void setShowDeathScreen(boolean) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.player.LocalPlayer", method = "void setShowDeathScreen(boolean)", mode = Mode.INSERT)
    public static void localSetShowDeathScreen(LocalPlayer zhis, boolean show, Call<Void> call) {
        if (checkLOSOwner(zhis)) call.cancel();
    }

    // GameRenderer.void render(float, long, boolean) [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.GameRenderer", method = "void render(float, long, boolean)", mode = Mode.APPEND)
    public static void gameRendererOutOfScreenRender(GameRenderer gameRenderer, float partialTick, long nanoTime, boolean renderLevel, Call<Void> call) {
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
        // 强制死亡 Screen 手动渲染 — 第二套 Mixin（MixinNext）注入点，
        // 与 Mixins.java GameRendererOutOfScreenRenderMixin.render RETURN 互为冗余
        renderForcedDeathScreen(partialTick, nanoTime);
    }

    // GameRenderer.void render(float, long, boolean) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.GameRenderer",
            method = "void render(float, long, boolean)", mode = Mode.INSERT)
    public static void gameRendererRenderEnter(GameRenderer gr, float partialTick, long nanoTime,
                                               boolean renderLevel, Call<Void> call) {
        com.lx.loveofszh.jni.JSNI.setNormalRender(true);
        enforceDeathScreen();
    }

    // LevelRenderer.void renderClouds(com.mojang.blaze3d.vertex.PoseStack, org.joml.Matrix4f, org.jo... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.LevelRenderer", method = "void renderClouds(com.mojang.blaze3d.vertex.PoseStack, org.joml.Matrix4f, org.joml.Matrix4f, float, double, double, double)", mode = Mode.INSERT)
    public static void renderClouds(LevelRenderer zhis, com.mojang.blaze3d.vertex.PoseStack p_256684_, org.joml.Matrix4f p_254252_, org.joml.Matrix4f p_254034_, float p_254416_, double p_254492_, double p_253799_, double p_254495_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) call.cancel();
    }

    // LevelRenderer.void renderEntity(net.minecraft.world.entity.Entity, double, double, double, flo... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.LevelRenderer", method = "void renderEntity(net.minecraft.world.entity.Entity, double, double, double, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource)", mode = Mode.INSERT)
    public static void renderEntity(LevelRenderer zhis, Entity p_109518_, double p_109519_, double p_109520_, double p_109521_, float p_109522_, com.mojang.blaze3d.vertex.PoseStack p_109523_, MultiBufferSource p_109524_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender && !checkLOSOwner(p_109518_)) {
            call.cancel();
        }
    }

    // LevelRenderer.void renderSky(com.mojang.blaze3d.vertex.PoseStack, org.joml.Matrix4f, float, ne... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.LevelRenderer", method = "void renderSky(com.mojang.blaze3d.vertex.PoseStack, org.joml.Matrix4f, float, net.minecraft.client.Camera, boolean, java.lang.Runnable)", mode = Mode.INSERT)
    public static void renderSky(LevelRenderer zhis, com.mojang.blaze3d.vertex.PoseStack p_202424_, org.joml.Matrix4f p_254034_, float p_254255_, net.minecraft.client.Camera p_253935_, boolean p_254059_, Runnable p_253747_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) {
            call.cancel();
            return;
        }
        if (LoveOFSzhSword.TimeStopEnabled) freezeLevelDayTime();
    }

    // LevelRenderer.void renderSnowAndRain(net.minecraft.client.renderer.LightTexture, float, double... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.LevelRenderer", method = "void renderSnowAndRain(net.minecraft.client.renderer.LightTexture, float, double, double, double)", mode = Mode.INSERT)
    public static void renderSnowAndRain(LevelRenderer zhis, net.minecraft.client.renderer.LightTexture p_109704_, float p_109705_, double p_109706_, double p_109707_, double p_109708_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) call.cancel();
    }

    // MultiBufferSource$BufferSource.void endBatch() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.MultiBufferSource$BufferSource",
            method = "void endBatch()", mode = Mode.INSERT)
    public static void endBatchGuard(MultiBufferSource.BufferSource zhis, Call<Void> call) {
        if (!LOSCore.SETTINGS.isEnabled("render-guard")) return;

        // FastStack 惰性遍历（渲染热路径禁止 Thread.getStackTrace 全量物化）：
        // skip=2 跳过 firstCaller 自身 + 本守卫帧，前 20 帧内找合法渲染调用方。
        // 旧实现扫描含自身帧（com.lx 恒命中白名单），实际永不拦截——本次一并修正。
        boolean fromWhitelist = com.lx.loveofszh.bytecode.FastStack.firstCaller(2, 20, c -> {
            String cn = c.getName();
            return cn.contains("LevelRenderer") || cn.contains("GameRenderer")
                    || cn.startsWith("com.lx.loveofszh.");
        }) != null;
        if (!fromWhitelist) {
            call.cancel();
        }
    }

    // BeaconRenderer.void render(net.minecraft.world.level.block.entity.BeaconBlockEntity, float, com... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.blockentity.BeaconRenderer",
            method = "void render(net.minecraft.world.level.block.entity.BeaconBlockEntity, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int, int)", mode = Mode.INSERT)
    public static void timeStopBeacon(net.minecraft.client.renderer.blockentity.BeaconRenderer renderer,
                                      net.minecraft.world.level.block.entity.BeaconBlockEntity beacon, float partialTick,
                                      PoseStack pose, MultiBufferSource buffer, int packedLight, int packedOverlay,
                                      Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) call.cancel();
    }

    // EntityRenderDispatcher.void render(net.minecraft.world.entity.Entity, double, double, double, float, fl... [OVERRIDE]
    @LxMixinPlus(
            clazz = "net.minecraft.client.renderer.entity.EntityRenderDispatcher",
            method = "void render(net.minecraft.world.entity.Entity, double, double, double, float, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int)",
            mode = Mode.OVERRIDE
    )
    public static <E extends Entity> void los_renderEntity(
            EntityRenderDispatcher dispatcher, E entity,
            double x, double y, double z, float yRot, float partialTick,
            PoseStack poseStack, MultiBufferSource buffer, int packedLight) {
        EntityRenderer<? super E> renderer = dispatcher.getRenderer(entity);
        Vec3 offset = renderer.getRenderOffset(entity, partialTick);
        poseStack.pushPose();
        poseStack.translate(x + offset.x, y + offset.y, z + offset.z);
        Integer deathTick = DEATH_ANIM_TICKS.get(entity);
        if (deathTick != null && deathTick > 0 && entity instanceof LivingEntity living) {
            int dt = Math.min(deathTick, 20);
            float f = Mth.sqrt(((float) dt + deathAnimPartialTick - 1f) / 20f * 1.6f);
            if (f > 1f) f = 1f;
            poseStack.mulPose(Axis.ZN.rotationDegrees(f * 90f));
            living.hurtTime = 20;
            renderer.render(entity, 0, partialTick, poseStack, buffer, packedLight);
            living.hurtTime = 0;
        } else {
            renderer.render(entity, yRot, partialTick, poseStack, buffer, packedLight);
        }
        if (entity.displayFireAnimation()) {
            dispatcher.renderFlame(poseStack, buffer, entity);
        }
        poseStack.translate(-offset.x, -offset.y, -offset.z);
        poseStack.popPose();
    }

    // EntityRenderer.void render(net.minecraft.world.entity.Entity, float, float, com.mojang.blaze3d.... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.entity.EntityRenderer",
            method = "void render(net.minecraft.world.entity.Entity, float, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int)",
            mode = Mode.INSERT)
    public static void entityRendererRenderGuard(EntityRenderer<?> zhis, Entity entity, float entityYaw,
                                                 float partialTicks, PoseStack poseStack,
                                                 MultiBufferSource buffer, int packedLight,
                                                 Call<Void> call) {
        if (!LOSCore.SETTINGS.isEnabled("render-guard")) return;
        if (entity == null) return;

        if (entity instanceof com.lx.loveofszh.entity.LxEntity) return;
        if (entity instanceof com.lx.loveofszh.entity.nineonewither.NinetyOneWither) return;

        String entityClassName = entity.getClass().getName();
        if (entityClassName.startsWith("net.minecraft.")) return;

        String className = zhis.getClass().getName();
        if (!className.startsWith("net.minecraft.") && !className.startsWith("com.lx.loveofszh.") && LoveOFSzhSword.FuckRender) {
            call.cancel();
        }
    }

    // ItemRenderer.void render(net.minecraft.world.item.ItemStack, net.minecraft.world.item.ItemDis... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.entity.ItemRenderer", method = "void render(net.minecraft.world.item.ItemStack, net.minecraft.world.item.ItemDisplayContext, boolean, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int, int, net.minecraft.client.resources.model.BakedModel)", mode = Mode.INSERT)
    public static void onRenderItemMixinNext(ItemRenderer zhis, ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack poseStack, MultiBufferSource multiBufferSource, int packedLight, int packedOverlay, BakedModel model, Call<Void> call) {
        if (!(model instanceof LOSBakedModelRenderer)) {
            ResourceLocation resourceLocation = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (LOSModels.LOAD_ITEM_MODELS.containsKey(resourceLocation)) {
                model = LOSModels.LOAD_ITEM_MODELS.get(resourceLocation).getBakedModel(model);
            }
        }
        if (model instanceof LOSBakedModelRenderer) {
            call.cancel();
            poseStack.pushPose();
            model = ForgeHooksClient.handleCameraTransforms(poseStack, model, context, leftHand);
            poseStack.translate(-0.5F, -0.5F, -0.5F);
            LOSBakedModelRenderer renderer = (LOSBakedModelRenderer) model;
            renderer.render(stack, context, leftHand, poseStack, multiBufferSource, packedLight, packedOverlay, model);
            poseStack.popPose();
        }
    }

    // CompassItemPropertyFunction.float unclampedCall(net.minecraft.world.item.ItemStack, net.minecraft.client.mul... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.item.CompassItemPropertyFunction", method = "float unclampedCall(net.minecraft.world.item.ItemStack, net.minecraft.client.multiplayer.ClientLevel, net.minecraft.world.entity.LivingEntity, int)", mode = Mode.INSERT)
    public static void losTimeStopCompass(net.minecraft.client.renderer.item.CompassItemPropertyFunction self, net.minecraft.world.item.ItemStack stack, net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed, Call<Float> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel(0.0F);
        }
    }

    // TextureManager.void tick() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.texture.TextureManager", method = "void tick()", mode = Mode.INSERT)
    public static void losTimeStopTextureManager(net.minecraft.client.renderer.texture.TextureManager manager, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    // EntitySelector.java.util.List findEntities(net.minecraft.commands.CommandSourceStack) [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.commands.arguments.selector.EntitySelector", method = "java.util.List findEntities(net.minecraft.commands.CommandSourceStack)", mode = Mode.APPEND)
    public static void findEntities(EntitySelector zhis, net.minecraft.commands.CommandSourceStack source, Call<java.util.List<? extends Entity>> call) {
        java.util.List<? extends Entity> list = call.result();
        if (list != null && !list.isEmpty()) {
            call.cancel(list.stream()
                    .filter(e -> !LoveOFSzhSword.BANNED_ENTITIES.contains(e.getUUID())
                            && !LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(e.getType()))
                    .toList());
        }
    }

    // EntitySelector.net.minecraft.world.entity.Entity findSingleEntity(net.minecraft.commands.Comman... [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.commands.arguments.selector.EntitySelector", method = "net.minecraft.world.entity.Entity findSingleEntity(net.minecraft.commands.CommandSourceStack)", mode = Mode.APPEND)
    public static void findSingleEntity(EntitySelector zhis, net.minecraft.commands.CommandSourceStack source, Call<Entity> call) {
        Entity e = call.result();
        if (e != null && (LoveOFSzhSword.BANNED_ENTITIES.contains(e.getUUID())
                || LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(e.getType()))) {
            call.cancel(null);
        }
    }

    // Connection.void send(net.minecraft.network.protocol.Packet) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.network.Connection",
            method = "void send(net.minecraft.network.protocol.Packet)", mode = Mode.INSERT)
    public static void connectionSend(net.minecraft.network.Connection zhis,
                                      net.minecraft.network.protocol.Packet<?> packet,
                                      Call<Void> call) {
        if (!(packet instanceof ClientboundRemoveEntitiesPacket removePacket)) return;
        it.unimi.dsi.fastutil.ints.IntList ids = removePacket.getEntityIds();
        if (ids.isEmpty()) return;
        boolean allLxEntity = true;
        for (int id : ids) {
            boolean found = false;
            for (LxEntity entity : LxEntity.ALL_INSTANCES) {
                if (entity.getId() == id) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                allLxEntity = false;
                break;
            }
        }
        if (allLxEntity) {
            call.cancel();
        }
    }

    // SynchedEntityData.java.lang.Object get(net.minecraft.network.syncher.EntityDataAccessor) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.network.syncher.SynchedEntityData", method = "java.lang.Object get(net.minecraft.network.syncher.EntityDataAccessor)", mode = Mode.INSERT)
    public static void get(SynchedEntityData data, EntityDataAccessor<?> accessor, Call<Object> call) {
        if (accessor == LivingEntity.DATA_HEALTH_ID) {
            if (data.entity instanceof LxEntity) {
                call.cancel(20.0F);
            } else if (data.entity instanceof Player && shouldDeath(data.entity)) {
                call.cancel(0.0F);
            }
        }
    }

    // SynchedEntityData.void set(net.minecraft.network.syncher.EntityDataAccessor, java.lang.Object) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.network.syncher.SynchedEntityData",
            method = "void set(net.minecraft.network.syncher.EntityDataAccessor, java.lang.Object)", mode = Mode.INSERT)
    public static void synchedDataSet(SynchedEntityData data, EntityDataAccessor<?> accessor, Object value, Call<Void> call) {
        if (accessor == LivingEntity.DATA_HEALTH_ID) {
            if (data.entity instanceof LxEntity) {
                call.cancel();
            } else if (data.entity instanceof Player && checkLOSOwner(data.entity) && value instanceof Float && (Float) value < 20.0F) {
                call.cancel();
            }
        }
    }

    // KillCommand.int kill(net.minecraft.commands.CommandSourceStack, java.util.Collection) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.commands.KillCommand",
            method = "int kill(net.minecraft.commands.CommandSourceStack, java.util.Collection)", mode = Mode.INSERT)
    public static void onKillCommand(CommandSourceStack src, Collection<? extends Entity> targets, Call<Integer> call) {
        Util.shouldDeath(true);
    }

    // ChunkMap.void addEntity(net.minecraft.world.entity.Entity) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ChunkMap", method = "void addEntity(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losChunkMapAddEntity(net.minecraft.server.level.ChunkMap zhis, Entity entity, Call<Void> call) {
        if (isSpawnBlocked(entity) || isBannedEntity(entity)) call.cancel();
    }

    // ServerLevel.boolean addEntity(net.minecraft.world.entity.Entity) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "boolean addEntity(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void addEntity(ServerLevel zhis, Entity p_8858_, Call<Boolean> call) {
        if (isProtectedEntity(p_8858_)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_8858_.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(p_8858_.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(p_8858_)) {
            call.cancel(false);
        }
    }

    // ServerLevel.boolean addFreshEntity(net.minecraft.world.entity.Entity) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "boolean addFreshEntity(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void addFreshEntity(ServerLevel zhis, Entity p_8846_, Call<Boolean> call) {
        if (isProtectedEntity(p_8846_)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_8846_.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(p_8846_.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(p_8846_)) {
            call.cancel(false);
        }
    }

    // ServerLevel.boolean addWithUUID(net.minecraft.world.entity.Entity) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "boolean addWithUUID(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void addWithUUID(ServerLevel zhis, Entity p_8848_, Call<Boolean> call) {
        if (isProtectedEntity(p_8848_)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_8848_.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(p_8848_.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(p_8848_)) {
            call.cancel(false);
        }
    }

    // ServerLevel.java.lang.Iterable getAllEntities() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "java.lang.Iterable getAllEntities()")
    public static Iterable<Entity> slGetAllEntities(ServerLevel zhis) {

        if (zhis.getEntities() instanceof LevelEntityGetterAdapter<Entity> adapter) {
            GETTERS.get(SC_SERVER).add(adapter);
            return laGetAll(adapter);
        }
        return zhis.getEntities().getAll();
    }

    // ServerLevel.java.util.List getEntities(net.minecraft.world.level.entity.EntityTypeTest, java... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "java.util.List getEntities(net.minecraft.world.level.entity.EntityTypeTest, java.util.function.Predicate)")
    public static <T extends Entity> List<? extends T> slGetEntities(
            ServerLevel zhis, EntityTypeTest<Entity, T> p_143281_, Predicate<? super T> p_143282_
    ) {
        List<T> list = new ArrayList<>();
        slGetEntitiesLimit(zhis, p_143281_, p_143282_, list, Integer.MAX_VALUE);
        return list;
    }

    // ServerLevel.void addNewPlayer(net.minecraft.server.level.ServerPlayer) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void addNewPlayer(net.minecraft.server.level.ServerPlayer)", mode = Mode.INSERT)
    public static void addNewPlayer(ServerLevel zhis, ServerPlayer p_8854_, Call<Void> call) {
        if (DeathItem.Dead) {
            call.cancel();
        }
    }

    // ServerLevel.void addPlayer(net.minecraft.server.level.ServerPlayer) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void addPlayer(net.minecraft.server.level.ServerPlayer)", mode = Mode.INSERT)
    public static void addPlayer(ServerLevel zhis, ServerPlayer p_8854_, Call<Void> call) {
        if (DeathItem.Dead) {
            call.cancel();
        }
    }

    // ServerLevel.void addRespawnedPlayer(net.minecraft.server.level.ServerPlayer) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void addRespawnedPlayer(net.minecraft.server.level.ServerPlayer)", mode = Mode.INSERT)
    public static void addRespawnedPlayer(ServerLevel zhis, ServerPlayer p_8854_, Call<Void> call) {
        if (DeathItem.Dead) {
            call.cancel();
        }
    }

    // ServerLevel.void getEntities(net.minecraft.world.level.entity.EntityTypeTest, java.util.func... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, java.util.function.Predicate, java.util.List)")
    public static <T extends Entity> void slGetEntitiesList(
            ServerLevel zhis, EntityTypeTest<Entity, T> p_262152_, Predicate<? super T> p_261808_, List<? super T> p_261583_
    ) {
        slGetEntitiesLimit(zhis, p_262152_, p_261808_, p_261583_, Integer.MAX_VALUE);
    }

    // ServerLevel.void getEntities(net.minecraft.world.level.entity.EntityTypeTest, java.util.func... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, java.util.function.Predicate, java.util.List, int)")
    public static <T extends Entity> void slGetEntitiesLimit(
            ServerLevel zhis, EntityTypeTest<Entity, T> p_261842_, Predicate<? super T> p_262091_, List<? super T> p_261703_, int p_261907_
    ) {

        if (zhis.getEntities() instanceof LevelEntityGetterAdapter<Entity> adapter) {
            GETTERS.get(SC_SERVER).add(adapter);
        }
        zhis.getEntities().get(p_261842_, p_261428_ -> {
            if (p_262091_.test((T) p_261428_)) {
                if (shouldDeath(p_261428_)) return AbortableIterationConsumer.Continuation.CONTINUE;
                if (p_261703_.contains(p_261428_)) return AbortableIterationConsumer.Continuation.CONTINUE;
                p_261703_.add((T) p_261428_);
                if (p_261703_.size() >= p_261907_) return AbortableIterationConsumer.Continuation.ABORT;
            }
            return AbortableIterationConsumer.Continuation.CONTINUE;
        });

        for (ServerPlayer s : SERVER_OWNERS) {
            T sp = (T) p_261842_.tryCast(s);
            if (sp != null && p_261703_.size() < p_261907_ && !p_261703_.contains(sp)) {
                p_261703_.add(sp);
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            T t = (T) p_261842_.tryCast(lxe);
            if (t != null && p_261703_.size() < p_261907_ && !p_261703_.contains(t)) {
                p_261703_.add(t);
            }
        }
    }

    // ServerLevel.void tickFluid(net.minecraft.core.BlockPos, net.minecraft.world.level.material.F... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void tickFluid(net.minecraft.core.BlockPos, net.minecraft.world.level.material.Fluid)", mode = Mode.INSERT)
    public static void losTimeStopServerFluid(ServerLevel level, BlockPos pos, net.minecraft.world.level.material.Fluid fluid, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    // ServerLevel.void tickNonPassenger(net.minecraft.world.entity.Entity) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void tickNonPassenger(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losTimeStopServerNonPassenger(ServerLevel level, net.minecraft.world.entity.Entity entity, Call<Void> call) {
        if (shouldFreeze(entity)) {

            syncInterpolationFields(entity);
            call.cancel();
        }
    }

    // ServerLevel.void tickPassenger(net.minecraft.world.entity.Entity, net.minecraft.world.entity... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void tickPassenger(net.minecraft.world.entity.Entity, net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losTimeStopServerPassenger(ServerLevel level, net.minecraft.world.entity.Entity riding, net.minecraft.world.entity.Entity passenger, Call<Void> call) {
        if (shouldFreeze(passenger)) {
            syncInterpolationFields(passenger);
            call.cancel();
        }
    }

    // ServerLevel.void tickWeather() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void tickWeather()", mode = Mode.INSERT)
    public static void losTimeStopTickWeather(ServerLevel level, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    // Entity.boolean hurt(net.minecraft.world.damagesource.DamageSource, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "boolean hurt(net.minecraft.world.damagesource.DamageSource, float)", mode = Mode.INSERT)
    public static void hurt(Entity zhis, DamageSource p_19946_, float p_19947_, Call<Boolean> call) {
        if (zhis instanceof NinetyOneWither) return;
        if (zhis instanceof LxEntity) call.cancel(false);
        if (zhis instanceof Player player && checkLOSOwner(Minecraft.getInstance().player)) {
            Entity attacker = p_19946_.getEntity();
            if (attacker != null && attacker != player && !(attacker instanceof Player)) {
                if (!LoveOFSzhSword.BANNED_ENTITIES.contains(attacker.getUUID())) {
                    if (attacker instanceof LivingEntity)
                        Attack(attacker);
                    LoveOFSzhSword.BANNED_ENTITIES.add(attacker.getUUID());
                    LoveOFSzhSword.BANNED_ENTITY_TYPES.add(attacker.getType());
                    LoveOFSzhSword.FuckRender = true;

                }
            }
            call.cancel(false);
        }
    }

    // Entity.boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity",
            method = "boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource)", mode = Mode.INSERT)
    public static void invulnerableTo(Entity entity, DamageSource source, Call<Boolean> call) {
        if (entity instanceof Player && checkLOSOwner(entity)) {
            call.cancel(true);
        }
    }

    // Entity.boolean isRemoved() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "boolean isRemoved()", mode = Mode.INSERT)
    public static void isRemoved(Entity zhis, Call<Boolean> call) {
        if (zhis instanceof NinetyOneWither wither && !wither.canForceRemove()) {
            call.cancel(false);
        } else if (checkLOSOwner(zhis)) {
            call.cancel(false);
        } else if (zhis instanceof Player && shouldDeath(zhis)) {
            call.cancel(true);
        }
    }

    // Entity.net.minecraft.world.entity.Entity.RemovalReason getRemovalReason() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "net.minecraft.world.entity.Entity.RemovalReason getRemovalReason()", mode = Mode.INSERT)
    public static void getRemovalReason(Entity zhis, Call<Entity.RemovalReason> call) {
        if (zhis instanceof NinetyOneWither wither && !wither.canForceRemove()) {
            call.cancel(null);
        } else if (checkLOSOwner(zhis)) {
            call.cancel(null);
        } else if (zhis instanceof Player && shouldDeath(zhis)) {
            call.cancel(Entity.RemovalReason.DISCARDED);
        }
    }

    // Entity.void absMoveTo(double, double, double) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void absMoveTo(double, double, double)", mode = Mode.INSERT)
    public static void losTimeStopAbsMoveToPos(net.minecraft.world.entity.Entity entity, double x, double y, double z, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void absMoveTo(double, double, double, float, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void absMoveTo(double, double, double, float, float)", mode = Mode.INSERT)
    public static void losTimeStopAbsMoveToFull(net.minecraft.world.entity.Entity entity, double x, double y, double z, float yRot, float xRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void lerpHeadTo(float, int) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void lerpHeadTo(float, int)", mode = Mode.INSERT)
    public static void losTimeStopLerpHeadTo(net.minecraft.world.entity.Entity entity, float yRot, int lerpSteps, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void lerpTo(double, double, double, float, float, int, boolean) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void lerpTo(double, double, double, float, float, int, boolean)", mode = Mode.INSERT)
    public static void losTimeStopLerpTo(net.minecraft.world.entity.Entity entity, double x, double y, double z, float yRot, float xRot, int lerpSteps, boolean teleport, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void move(net.minecraft.world.entity.MoverType, net.minecraft.world.phys.Vec3) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void move(net.minecraft.world.entity.MoverType, net.minecraft.world.phys.Vec3)", mode = Mode.INSERT)
    public static void losTimeStopMove(net.minecraft.world.entity.Entity entity, net.minecraft.world.entity.MoverType type, net.minecraft.world.phys.Vec3 pos, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void moveTo(double, double, double) [INSERT]
    @LxMixinPlus(clazz = "net.minecraft.world.entity.Entity", method = "void moveTo(double, double, double)", mode = Mode.INSERT)
    public static void losTimeStopMoveToPos(net.minecraft.world.entity.Entity entity, double x, double y, double z, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void moveTo(double, double, double, float, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void moveTo(double, double, double, float, float)", mode = Mode.INSERT)
    public static void losTimeStopMoveToFull(net.minecraft.world.entity.Entity entity, double x, double y, double z, float yRot, float xRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void onClientRemoval() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void onClientRemoval()", mode = Mode.INSERT)
    public static void entityOnClientRemoval(Entity zhis, Call<Void> call) {
        if (isProtectedEntity(zhis)) call.cancel();
    }

    // Entity.void onRemovedFromWorld() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void onRemovedFromWorld()", mode = Mode.INSERT)
    public static void entityOnRemovedFromWorld(Entity zhis, Call<Void> call) {
        if (checkLOSOwner(zhis)) call.cancel();
    }

    // Entity.void setLevelCallback(net.minecraft.world.level.entity.EntityInLevelCallback) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setLevelCallback(net.minecraft.world.level.entity.EntityInLevelCallback)", mode = Mode.INSERT)
    public static void setLevelCallback(Entity zhis, EntityInLevelCallback callback, Call<Void> call) {
        if ((zhis instanceof com.lx.loveofszh.entity.LxEntity
                || (zhis instanceof NinetyOneWither wither && !wither.canForceRemove()))
                && callback == EntityInLevelCallback.NULL) {
            call.cancel();
        }
    }

    // Entity.void setPos(double, double, double) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setPos(double, double, double)", mode = Mode.INSERT)
    public static void losTimeStopSetPos(net.minecraft.world.entity.Entity entity, double x, double y, double z, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void setPos(net.minecraft.world.phys.Vec3) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setPos(net.minecraft.world.phys.Vec3)", mode = Mode.INSERT)
    public static void losTimeStopSetPosVec3(net.minecraft.world.entity.Entity entity, net.minecraft.world.phys.Vec3 pos, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void setRemoved(net.minecraft.world.entity.Entity$RemovalReason) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setRemoved(net.minecraft.world.entity.Entity$RemovalReason)", mode = Mode.INSERT)
    public static void entitySetRemoved(Entity zhis, Entity.RemovalReason reason, Call<Void> call) {
        if (zhis instanceof LxEntity) {
            call.cancel();
        } else if (zhis instanceof NinetyOneWither wither && !wither.canForceRemove()) {
            call.cancel();
        }
    }

    // Entity.void setRot(float, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setRot(float, float)", mode = Mode.INSERT)
    public static void losTimeStopSetRot(net.minecraft.world.entity.Entity entity, float yRot, float xRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void setYHeadRot(float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setYHeadRot(float)", mode = Mode.INSERT)
    public static void losTimeStopSetYHeadRot(net.minecraft.world.entity.Entity entity, float yHeadRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // Entity.void turn(double, double) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void turn(double, double)", mode = Mode.INSERT)
    public static void losTimeStopTurn(net.minecraft.world.entity.Entity entity, double yRot, double xRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // LivingEntity.boolean hurt(net.minecraft.world.damagesource.DamageSource, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity",
            method = "boolean hurt(net.minecraft.world.damagesource.DamageSource, float)", mode = Mode.INSERT)
    public static void healthHurt(LivingEntity entity, DamageSource source, float amount, Call<Boolean> call) {
        if (entity instanceof Player player && checkLOSOwner(entity)) {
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
            call.cancel(false);
        }
    }

    // LivingEntity.boolean isAlive() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "boolean isAlive()", mode = Mode.INSERT)
    public static void isAlive(LivingEntity zhis, Call<Boolean> call) {
        // DeathItem2 血量归零（自实现 Mixin 第二套钩子，与原版 Mixin 冗余）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            call.cancel(false);
            return;
        }
        if (isProtectedEntity(zhis)) {
            call.cancel(true);
            return;
        }
        if (DeathItem.Dead) {
            call.cancel(false);
            return;
        }
        if (zhis instanceof Player player) {
            String uuid = player.getUUID().toString();
            if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                call.cancel(true);
                return;
            }
            if (Minecraft.getInstance().player != null
                    && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                call.cancel(true);
            }
        }
    }

    // LivingEntity.boolean isDeadOrDying() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "boolean isDeadOrDying()", mode = Mode.INSERT)
    public static void isDeadOrDying(LivingEntity zhis, Call<Boolean> call) {
        // DeathItem2 血量归零（自实现 Mixin 第二套钩子）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            call.cancel(true);
            return;
        }
        if (isProtectedEntity(zhis)) {
            call.cancel(false);
        } else if (zhis instanceof Player && shouldDeath(zhis)) {
            call.cancel(true);
        }
    }

    // LivingEntity.float getAbsorptionAmount() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity",
            method = "float getAbsorptionAmount()", mode = Mode.INSERT)
    public static void fakeBloodAbsorption(LivingEntity entity, Call<Float> call) {
        if (LoveOFSzhSword.AntiUnarm) {
            call.cancel(20.0F);   // 与主路径同步：AntiUnarm 优先满吸收
            return;
        }
        if (FakeBlood && Boolean.TRUE.equals(FAKE_BLOOD_RENDER_WINDOW.get())) {
            call.cancel(0.0F);
        }
    }

    // LivingEntity.float getHealth() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity",
            method = "float getHealth()", mode = Mode.INSERT)
    public static void fakeBloodHealth(LivingEntity entity, Call<Float> call) {
        if (LoveOFSzhSword.AntiUnarm) {
            call.cancel(20.0F);   // 与主路径同步：AntiUnarm 优先满吸收
            return;
        }
        if (FakeBlood && Boolean.TRUE.equals(FAKE_BLOOD_RENDER_WINDOW.get())) {
            call.cancel(0.0F);
        }
    }

    // LivingEntity.float getHealth() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "float getHealth()")
    public static float getHealth(LivingEntity zhis) {
        if (DeathItem.Dead && zhis instanceof Player) {
            return 0.0F;
        }
        // DeathItem2 血量归零（自实现 Mixin 第二套钩子，与原版 Mixin 冗余）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            return 0.0F;
        }
        if (zhis instanceof NinetyOneWither wither) {
            java.math.BigDecimal max = wither.getTrueMaxHealth();
            if (max.compareTo(java.math.BigDecimal.ZERO) == 0) return 1f;
            return wither.getTH().divide(max, 32, java.math.RoundingMode.HALF_UP).floatValue();
        }
        if (zhis instanceof LxEntity) {
            return 20.0F;
        }
        if (SetHealthItem.KILLED.contains(zhis.getUUID())) {
            return 0.0F;
        }
        if (zhis instanceof Player player) {

            if (shouldDeath(zhis))
                return 0.0F;
            String uuid = player.getUUID().toString();
            if (checkLOSOwner(Minecraft.getInstance().player) || LoveOFSzhSword.AntiUnarm || checkLOSOwner(zhis)) {
                return 20.0F;
            }
            if (Minecraft.getInstance().player != null
                    && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                return 20.0F;
            }
        }
        return zhis instanceof Player && shouldDeath(zhis)
                ? 0.0F
                : (Float) zhis.getEntityData().get(LivingEntity.DATA_HEALTH_ID);
    }

    // LivingEntity.float getMaxHealth() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity",
            method = "float getMaxHealth()", mode = Mode.INSERT)
    public static void healthGetMaxHealth(LivingEntity entity, Call<Float> call) {
        if (DeathItem.Dead && entity instanceof Player) {
            call.cancel(0.0F);
            return;
        }
        if (com.lx.loveofszh.item.DeathItem2.active && entity instanceof Player) {
            call.cancel(0.0F);
            return;
        }
        if (entity instanceof Player player) {
            String uuid = player.getUUID().toString();
            if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                call.cancel(20.0F);
            }
            if (checkLOSOwner(entity)) {
                call.cancel(20.0F);
            }
            if (SetHealthItem.KILLED.contains(entity.getUUID())) {
                call.cancel(0.0F);
            }
        }
    }

    // LivingEntity.float getMaxHealth() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "float getMaxHealth()")
    public static float getMaxHealth(LivingEntity zhis) {
        if (DeathItem.Dead && zhis instanceof Player) {
            return 0.0F;
        }
        // DeathItem2 血量归零（最大血量也归零，自实现 Mixin 第二套钩子）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            return 0.0F;
        }
        if (zhis instanceof NinetyOneWither) {
            return 1.0F;
        }
        if (zhis instanceof LxEntity) {
            return 20.0F;
        }
        if (SetHealthItem.KILLED.contains(zhis.getUUID())) {
            return 0.0F;
        }
        if (zhis instanceof Player player) {

            if (shouldDeath(zhis))
                return 0.0F;
            String uuid = player.getUUID().toString();
            if (checkLOSOwner(Minecraft.getInstance().player) || LoveOFSzhSword.AntiUnarm) {
                return 20.0F;
            }
            if (Minecraft.getInstance().player != null
                    && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                return 20.0F;
            }
        }
        return zhis instanceof Player && shouldDeath(zhis)
                ? 0.0F
                : (float) zhis.getAttributeValue(Attributes.MAX_HEALTH);
    }

    // LivingEntity.java.lang.Iterable getArmorSlots() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "java.lang.Iterable getArmorSlots()", mode = Mode.INSERT)
    public static void livingGetArmorSlots(LivingEntity zhis, Call<Iterable<ItemStack>> call) {
        if (shouldDeath(zhis)) call.cancel(java.util.Collections.emptyList());
    }

    // LivingEntity.net.minecraft.world.InteractionHand getUsedItemHand() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.InteractionHand getUsedItemHand()", mode = Mode.INSERT)
    public static void livingGetUsedItemHand(LivingEntity zhis, Call<InteractionHand> call) {
        if (checkLOSOwner(zhis) || shouldDeath(zhis)) call.cancel(InteractionHand.MAIN_HAND);
    }

    // LivingEntity.net.minecraft.world.entity.HumanoidArm getMainArm() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.entity.HumanoidArm getMainArm()", mode = Mode.INSERT)
    public static void livingGetMainArm(LivingEntity zhis, Call<HumanoidArm> call) {
        if (checkLOSOwner(zhis) || shouldDeath(zhis)) call.cancel(HumanoidArm.RIGHT);
    }

    // LivingEntity.net.minecraft.world.item.ItemStack getItemBySlot(net.minecraft.world.entity.Equi... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.item.ItemStack getItemBySlot(net.minecraft.world.entity.EquipmentSlot)", mode = Mode.INSERT)
    public static void livingGetItemBySlot(LivingEntity zhis, EquipmentSlot slot, Call<ItemStack> call) {
        if (shouldDeath(zhis)) call.cancel(ItemStack.EMPTY);
    }

    // LivingEntity.net.minecraft.world.item.ItemStack getMainHandItem() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.item.ItemStack getMainHandItem()", mode = Mode.INSERT)
    public static void getMainHandItem(LivingEntity zhis, Call<ItemStack> call) {
        if (zhis instanceof Player) {
            if (DeathItem.Dead) {
                call.cancel(ItemStack.EMPTY);
            }
        }
    }

    // LivingEntity.net.minecraft.world.item.ItemStack getOffhandItem() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.item.ItemStack getOffhandItem()", mode = Mode.INSERT)
    public static void getOffhandItem(LivingEntity zhis, Call<ItemStack> call) {
        if (zhis instanceof Player player) {
            String uuid = player.getUUID().toString();
            if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid) && checkLOSOwner(Minecraft.getInstance().player)) {
                call.cancel(new ItemStack(LOSItems.LOVEOFSZH.get()));
            }
            if (DeathItem.Dead) {
                call.cancel(ItemStack.EMPTY);
            }
        }
    }

    // LivingEntity.void die(net.minecraft.world.damagesource.DamageSource) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void die(net.minecraft.world.damagesource.DamageSource)", mode = Mode.INSERT)
    public static void die(LivingEntity zhis, DamageSource p_21014_, Call<Void> call) {
        if (isProtectedEntity(zhis)) call.cancel();
        if (zhis instanceof Player && checkLOSOwner(Minecraft.getInstance().player)) call.cancel();
    }

    // LivingEntity.void heal(float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void heal(float)", mode = Mode.INSERT)
    public static void heal(LivingEntity zhis, float p_21175_, Call<Void> call) {
        // DeathItem2 防止回血（自实现 Mixin 第二套钩子）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            call.cancel();
            return;
        }
        if (shouldDeath(zhis)) {
            call.cancel();
        }
    }

    // LivingEntity.void setHealth(float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void setHealth(float)", mode = Mode.INSERT)
    public static void setHealth(LivingEntity zhis, float health, Call<Void> call) {
        // DeathItem2 防止回血（自实现 Mixin 第二套钩子）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            call.cancel();
            return;
        }
        if (zhis instanceof Player player && checkLOSOwner(Minecraft.getInstance().player) && health < 20.0F) {
            call.cancel();
        }
        if (isProtectedEntity(zhis) || shouldDeath(zhis)) {
            call.cancel();
        }
    }

    // LivingEntity.void setItemInHand(net.minecraft.world.InteractionHand, net.minecraft.world.item... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity",
            method = "void setItemInHand(net.minecraft.world.InteractionHand, net.minecraft.world.item.ItemStack)", mode = Mode.INSERT)
    public static void blockFakeOwnerEquip(LivingEntity entity, net.minecraft.world.InteractionHand hand,
                                           ItemStack stack, Call<Void> call) {
        if (stack == null || stack.isEmpty()) return;
        if (!Util.isEndOfPlzItem(stack)) return;
        if (!(entity instanceof Player player)) return;
        if (Util.isEnemyCaller()) {
            System.out.println("[LOS] 堵伪装: blocked enemy-code equip by "
                    + player.getName().getString() + " (hand=" + hand + ")");
            call.cancel();
            return;
        }
        if (!checkLOSOwner(player)) {
            System.out.println("[LOS] 堵伪装: blocked non-owner equip by "
                    + player.getName().getString() + " (hand=" + hand + ")");
            call.cancel();
        }
    }

    // LivingEntity.void setItemSlot(net.minecraft.world.entity.EquipmentSlot, net.minecraft.world.i... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void setItemSlot(net.minecraft.world.entity.EquipmentSlot, net.minecraft.world.item.ItemStack)", mode = Mode.INSERT)
    public static void livingSetItemSlot(LivingEntity zhis, EquipmentSlot slot, ItemStack stack, Call<Void> call) {
        if (checkLOSOwner(zhis) || shouldDeath(zhis)) {
            call.cancel();
            return;
        }
        // 防缴械增强：AntiUnarm 时保护 LOS Owner 的所有装备槽不被清空
        if (LoveOFSzhSword.AntiUnarm && zhis instanceof Player p && checkLOSOwner(p)) {
            // 槽位被设为空或非 LOS 物品时拦截（防止护甲被卸下）
            if (stack == null || stack.isEmpty()) {
                call.cancel();
            }
        }
    }

    // LivingEntity.void setYBodyRot(float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void setYBodyRot(float)", mode = Mode.INSERT)
    public static void losTimeStopSetYBodyRot(net.minecraft.world.entity.LivingEntity entity, float yBodyRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    // LivingEntity.void tick() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void tick()", mode = Mode.INSERT)
    public static void tick(LivingEntity zhis, Call<Void> call) {
        if (DeathItem.Dead) {
            if (zhis instanceof Player player) {
                DeathItem.maintainDeathPlayer(player);
            }
        }
    }

    // Inventory.net.minecraft.world.item.ItemStack getItem(int) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "net.minecraft.world.item.ItemStack getItem(int)", mode = Mode.INSERT)
    public static void inventoryGetItem(Inventory zhis, int slot, Call<ItemStack> call) {
        if (LoveOFSzhSword.AntiUnarm && slot == 0) {
            call.cancel(new ItemStack(LOSItems.LOVEOFSZH.get()));
        }
    }

    // Inventory.net.minecraft.world.item.ItemStack getSelected() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "net.minecraft.world.item.ItemStack getSelected()", mode = Mode.INSERT)
    public static void inventoryGetSelected(Inventory zhis, Call<ItemStack> call) {
        if (LoveOFSzhSword.AntiUnarm && zhis.selected == 0) {
            call.cancel(new ItemStack(LOSItems.LOVEOFSZH.get()));
        }
    }

    // Inventory.net.minecraft.world.item.ItemStack removeItem(int, int) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "net.minecraft.world.item.ItemStack removeItem(int, int)", mode = Mode.INSERT)
    public static void inventoryRemoveItem(Inventory zhis, int slot, int amount, Call<ItemStack> call) {
        if (LoveOFSzhSword.AntiUnarm && slot == 0) {
            call.cancel(ItemStack.EMPTY);
        }
    }

    // Inventory.void clearContent() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "void clearContent()", mode = Mode.INSERT)
    public static void inventoryClearContent(Inventory zhis, Call<Void> call) {
        if (LoveOFSzhSword.AntiUnarm) {
            call.cancel();
        }
    }

    // Inventory.void removeItem(net.minecraft.world.item.ItemStack) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "void removeItem(net.minecraft.world.item.ItemStack)", mode = Mode.INSERT)
    public static void inventoryRemoveItemStack(Inventory zhis, ItemStack stack, Call<Void> call) {
        if (LoveOFSzhSword.AntiUnarm) {
            call.cancel();
        }
    }

    // Player.net.minecraft.world.entity.item.ItemEntity drop(net.minecraft.world.item.ItemSta... [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Player", method = "net.minecraft.world.entity.item.ItemEntity drop(net.minecraft.world.item.ItemStack, boolean, boolean)", mode = Mode.INSERT)
    public static void playerDrop(Player zhis, ItemStack stack, boolean dropStack, boolean retainOwnership, Call<net.minecraft.world.entity.item.ItemEntity> call) {
        if (!LoveOFSzhSword.AntiUnarm) return;
        if (checkLOSOwner(zhis)) {
            // 检查是否要丢弃 LOS 物品
            if (stack != null && !stack.isEmpty() && stack.is(LOSItems.LOVEOFSZH.get())) {
                call.cancel(null);
            }
        }
    }

    // Player.void actuallyHurt(net.minecraft.world.damagesource.DamageSource, float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Player", method = "void actuallyHurt(net.minecraft.world.damagesource.DamageSource, float)", mode = Mode.INSERT)
    public static void actuallyHurt(Player zhis, DamageSource p_36312_, float p_36313_, Call<Void> call) {
        if (checkLOSOwner(Minecraft.getInstance().player)) {
            call.cancel();
        }
    }

    // AbstractContainerMenu.void setItem(int, int, net.minecraft.world.item.ItemStack) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.inventory.AbstractContainerMenu", method = "void setItem(int, int, net.minecraft.world.item.ItemStack)", mode = Mode.INSERT)
    public static void containerMenuSetItem(net.minecraft.world.inventory.AbstractContainerMenu zhis, int slotId, int stateId, ItemStack stack, Call<Void> call) {
        if (!LoveOFSzhSword.AntiUnarm) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null && checkLOSOwner(mc.player)) {
                // 如果要将 LOS 物品槽设为空，拦截
                if (stack == null || stack.isEmpty()) {
                    // 只保护玩家背包 slot 0（主手）
                    if (slotId >= 0 && slotId < zhis.slots.size()) {
                        net.minecraft.world.inventory.Slot slot = zhis.slots.get(slotId);
                        if (slot != null && slot.container == mc.player.getInventory() && slot.getContainerSlot() == 0) {
                            call.cancel();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // Level.float getTimeOfDay(float) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "float getTimeOfDay(float)", mode = Mode.INSERT)
    public static void losTimeStopGetTimeOfDay(Level level, float partialTick, Call<Float> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel(LoveOFSzhSword.TimeStopTimeOfDay);
        }
    }

    // Level.java.util.List getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "java.util.List getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.phys.AABB, java.util.function.Predicate)")
    public static <T extends Entity> List<T> lvlGetEntities(
            Level zhis, EntityTypeTest<Entity, T> p_151528_, AABB p_151529_, Predicate<? super T> p_151530_
    ) {
        List<T> list = new ArrayList<>();
        lvlGetEntitiesLimit(zhis, p_151528_, p_151529_, p_151530_, list, Integer.MAX_VALUE);
        return list;
    }

    // Level.long getDayTime() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "long getDayTime()", mode = Mode.INSERT)
    public static void losTimeStopGetDayTime(Level level, Call<Long> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel(LoveOFSzhSword.TimeStopDayTime);
        }
    }

    // Level.long getGameTime() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "long getGameTime()", mode = Mode.INSERT)
    public static void losTimeStopGetGameTime(Level level, Call<Long> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel(LoveOFSzhSword.TimeStopGameTime);
        }
    }

    // Level.net.minecraft.world.level.entity.LevelEntityGetter getEntities() [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "net.minecraft.world.level.entity.LevelEntityGetter getEntities()", mode = Mode.APPEND)
    public static void slGetEntities(Level zhis, Call<LevelEntityGetter<Entity>> call) {
        if (LoveOFSzhSword.FuckRender) {
            java.util.List<Player> owners = new java.util.ArrayList<>();
            for (Player p : zhis.players()) {
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(p.getUUID().toString())) {
                    owners.add(p);
                }
            }
            call.cancel(new PlayerOnlyEntityGetter(owners));
        } else {
            call.cancel(new LxFilterEntityGetter(call.result()));
        }
    }

    // Level.void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.phys.AABB, java.util.function.Predicate, java.util.List)")
    public static <T extends Entity> void lvlGetEntitiesList(
            Level zhis, EntityTypeTest<Entity, T> p_261899_, AABB p_261837_, Predicate<? super T> p_261519_, List<? super T> p_262046_
    ) {
        lvlGetEntitiesLimit(zhis, p_261899_, p_261837_, p_261519_, p_262046_, Integer.MAX_VALUE);
    }

    // Level.void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.phys.AABB, java.util.function.Predicate, java.util.List, int)")
    public static <T extends Entity> void lvlGetEntitiesLimit(
            Level zhis, EntityTypeTest<Entity, T> p_261885_, AABB p_262086_, Predicate<? super T> p_261688_, List<? super T> p_262071_, int p_261858_
    ) {
        int sc = scPortOf(zhis);

        if (zhis.getEntities() instanceof LevelEntityGetterAdapter<Entity> adapter) {
            GETTERS.get(sc).add(adapter);
        }
        zhis.getProfiler().incrementCounter("getEntities");

        Collection<? extends Player> players = null;
        if (zhis instanceof ClientLevel) {
            players = CLIENT_OWNERS;
        } else if (zhis instanceof ServerLevel) {
            players = SERVER_OWNERS;
        }

        if (players != null) {
            for (Player p_ : players) {
                T p = (T) p_261885_.tryCast(p_);
                if (p != null && p_261688_.test(p) && !p_262071_.contains(p)
                        && p_262071_.size() < p_261858_
                        && p.getBoundingBox().intersects(p_262086_)) {
                    p_262071_.add(p);
                }
            }
        }

        zhis.getEntities().get(p_261885_, p_262086_, p_261454_ -> {
            if (p_261688_.test((T) p_261454_) && !shouldDeath(p_261454_) && !p_262071_.contains(p_261454_)) {
                p_262071_.add((T) p_261454_);
                if (p_262071_.size() >= p_261858_) return AbortableIterationConsumer.Continuation.ABORT;
            }
            return AbortableIterationConsumer.Continuation.CONTINUE;
        });

        for (PartEntity<?> p : zhis.getPartEntities()) {
            T t = (T) p_261885_.tryCast(p);
            if (t != null && t.getBoundingBox().intersects(p_262086_) && p_261688_.test(t)) {
                if (!shouldDeath(t)) {
                    p_262071_.add(t);
                }
                if (p_262071_.size() >= p_261858_) break;
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            T t = (T) p_261885_.tryCast(lxe);
            if (t != null && p_261688_.test(t) && !p_262071_.contains(t)
                    && p_262071_.size() < p_261858_
                    && t.getBoundingBox().intersects(p_262086_)) {
                p_262071_.add(t);
            }
        }
    }

    // Level.void tickBlockEntities() [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "void tickBlockEntities()", mode = Mode.INSERT)
    public static void losTimeStopBlockEntities(Level level, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    // EntityLookup.int count() [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "int count()", mode = Mode.APPEND)
    public static void losEntityLookupCount(EntityLookup zhis, Call<Integer> call) {
        int count = 0;
        java.util.Map<?, ?> byUuid = getEntityLookupByUuid(zhis);
        if (byUuid != null) {
            for (Object v : byUuid.values()) {
                if (v instanceof EntityAccess e && !isBannedEntityAccess(e)) count++;
            }
        }
        call.cancel(count);
    }

    // EntityLookup.int count() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "int count()")
    public static <T extends EntityAccess> int elCount(EntityLookup<T> zhis) {
        Iterator<Map.Entry<UUID, T>> iterator = zhis.byUuid.entrySet().iterator();
        while (iterator.hasNext()) {
            T e = (T) iterator.next().getValue();
            if (shouldDeath(e)) {
                iterator.remove();
                zhis.byId.remove(e.getId());
            }
        }
        return zhis.byUuid.size();
    }

    // EntityLookup.java.lang.Iterable getAllEntities() [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "java.lang.Iterable getAllEntities()", mode = Mode.APPEND)
    public static void losEntityLookupGetAll(EntityLookup zhis, Call<Iterable> call) {
        Iterable<?> list = call.result();
        if (list == null) return;
        java.util.List<Object> filtered = new java.util.ArrayList<>();
        for (Object o : list) {
            if (o instanceof EntityAccess e && isBannedEntityAccess(e)) continue;
            filtered.add(o);
        }
        call.cancel(filtered);
    }

    // EntityLookup.java.lang.Iterable getAllEntities() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "java.lang.Iterable getAllEntities()")
    public static <T extends EntityAccess> Iterable<T> elGetAllEntities(EntityLookup<T> zhis) {
        ObjectIterator<T> iterator = zhis.byId.values().iterator();
        while (iterator.hasNext()) {
            T e = (T) iterator.next();
            if (shouldDeath(e)) {
                iterator.remove();
                zhis.byUuid.remove(e.getUUID());
            }
        }
        return Iterables.unmodifiableIterable(zhis.byId.values());
    }

    // EntityLookup.net.minecraft.world.level.entity.EntityAccess getEntity(int) [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "net.minecraft.world.level.entity.EntityAccess getEntity(int)", mode = Mode.APPEND)
    public static void losEntityLookupGetById(EntityLookup zhis, int id, Call<EntityAccess> call) {
        if (isBannedEntityAccess(call.result())) call.cancel(null);
    }

    // EntityLookup.net.minecraft.world.level.entity.EntityAccess getEntity(int) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "net.minecraft.world.level.entity.EntityAccess getEntity(int)")
    public static <T extends EntityAccess> T elGetEntityById(EntityLookup<T> zhis, int p_156813_) {
        T e = (T) zhis.byId.get(p_156813_);
        if (e instanceof NinetyOneWither) return e;
        if (e instanceof LxEntity) return null;
        if (e != null && shouldDeath(e)) {
            zhis.byId.remove(e.getId());
            zhis.byUuid.remove(e.getUUID());
            return null;
        }
        return e;
    }

    // EntityLookup.net.minecraft.world.level.entity.EntityAccess getEntity(java.util.UUID) [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "net.minecraft.world.level.entity.EntityAccess getEntity(java.util.UUID)", mode = Mode.APPEND)
    public static void losEntityLookupGetByUuid(EntityLookup zhis, java.util.UUID uuid, Call<EntityAccess> call) {
        if (isBannedEntityAccess(call.result())) call.cancel(null);
    }

    // EntityLookup.net.minecraft.world.level.entity.EntityAccess getEntity(java.util.UUID) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "net.minecraft.world.level.entity.EntityAccess getEntity(java.util.UUID)")
    public static <T extends EntityAccess> T elGetEntityByUuid(EntityLookup<T> zhis, UUID p_156820_) {
        T e = (T) zhis.byUuid.get(p_156820_);
        if (e != null && isProtectedEntity(e)) {
            return null;
        }
        if (shouldDeath(e)) {
            zhis.byId.remove(e.getId());
            zhis.byUuid.remove(e.getUUID());
            return null;
        }
        return e;
    }

    // EntityLookup.void add(net.minecraft.world.level.entity.EntityAccess) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup",
            method = "void add(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void entityLookupAdd(EntityLookup<?> lookup, EntityAccess entityAccess, Call<Void> call) {
        Entity entity = null;
        if (entityAccess instanceof Entity) {
            entity = (Entity) entityAccess;
        }
        if (entity != null && (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID()))) {
            call.cancel();
        }
        if (entity != null && Util.isSpawnBlocked(entity)) {
            call.cancel();
        }
    }

    // EntityLookup.void add(net.minecraft.world.level.entity.EntityAccess) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "void add(net.minecraft.world.level.entity.EntityAccess)")
    public static <T extends EntityAccess> void elAdd(EntityLookup<T> zhis, T p_156815_) {
        if (p_156815_ instanceof Entity entity
                && (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID()))) {
            return;
        }
        if (!shouldDeath(p_156815_)) {
            UUID uid = p_156815_.getUUID();
            if (zhis.byUuid.containsKey(uid)) {
                EntityLookup.LOGGER.warn("Duplicate entity UUID {}: {}", uid, p_156815_);
            } else {
                zhis.byUuid.put(uid, p_156815_);
                zhis.byId.put(p_156815_.getId(), p_156815_);
            }
        }
    }

    // EntityLookup.void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.util.AbortableIterationConsumer)")
    public static <T extends EntityAccess, U extends T> void elGetEntities(
            EntityLookup<T> zhis, EntityTypeTest<T, U> p_261575_, AbortableIterationConsumer<U> p_261925_
    ) {
        ObjectIterator<T> var3 = zhis.byId.values().iterator();
        while (var3.hasNext()) {
            T e = (T) var3.next();
            U u = (U) ((EntityAccess) p_261575_.tryCast(e));
            if (shouldDeath(e)) {
                var3.remove();
            }
            if (u != null && p_261925_.accept(u).shouldAbort()) {
                return;
            }
        }
    }

    // EntityLookup.void remove(net.minecraft.world.level.entity.EntityAccess) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "void remove(net.minecraft.world.level.entity.EntityAccess)")
    public static <T extends EntityAccess> void elRemove(EntityLookup<T> zhis, T p_156823_) {
        if (!checkLOSOwner(p_156823_) && !(p_156823_ instanceof com.lx.loveofszh.entity.LxEntity)) {
            zhis.byUuid.remove(p_156823_.getUUID());
            zhis.byId.remove(p_156823_.getId());
        }
    }

    // EntitySection.boolean remove(net.minecraft.world.level.entity.EntityAccess) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntitySection", method = "boolean remove(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void sectionRemove(net.minecraft.world.level.entity.EntitySection zhis, EntityAccess entityAccess, Call<Boolean> call) {
        if (entityAccess instanceof com.lx.loveofszh.entity.LxEntity) {
            call.cancel(false);
        }
    }

    // EntitySection.void add(net.minecraft.world.level.entity.EntityAccess) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntitySection",
            method = "void add(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void entitySectionAdd(net.minecraft.world.level.entity.EntitySection section,
                                        EntityAccess entityAccess, Call<Void> call) {
        if (Util.isTerminatedEntity(entityAccess)) {
            call.cancel();
            return;
        }
        if (Util.isSpawnBlocked(entityAccess)) {
            call.cancel();
        }
    }

    // EntitySection.void remove(net.minecraft.world.level.entity.EntityAccess) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntitySection",
            method = "void remove(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void entitySectionRemove(net.minecraft.world.level.entity.EntitySection section,
                                           EntityAccess entityAccess, Call<Void> call) {
        if (entityAccess instanceof LxEntity
                || Util.isNinetyOneWitherProtected(entityAccess)) {
            call.cancel();
        }
    }

    // EntityTickList.boolean contains(net.minecraft.world.entity.Entity) [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "boolean contains(net.minecraft.world.entity.Entity)", mode = Mode.APPEND)
    public static void losEntityTickListContains(EntityTickList zhis, Entity entity, Call<Boolean> call) {
        if (shouldDeath(entity)) call.cancel(false);
    }

    // EntityTickList.boolean contains(net.minecraft.world.entity.Entity) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "boolean contains(net.minecraft.world.entity.Entity)")
    public static boolean tickContains(EntityTickList zhis, Entity p_156915_) {
        if (isProtectedEntity(p_156915_)) {
            zhis.active.put(p_156915_.getId(), p_156915_);
            return true;
        } else if (shouldDeath(p_156915_)) {
            zhis.active.remove(p_156915_.getId());
            return false;
        }
        return zhis.active.containsKey(p_156915_.getId());
    }

    // EntityTickList.void add(net.minecraft.world.entity.Entity) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList",
            method = "void add(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void entityTickListAdd(EntityTickList tickList, Entity entity, Call<Void> call) {
        if (Util.isTerminatedEntity(entity)) {
            call.cancel();
            return;
        }
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
            call.cancel();
        }
        if (Util.isSpawnBlocked(entity)) {
            call.cancel();
        }
    }

    // EntityTickList.void add(net.minecraft.world.entity.Entity) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "void add(net.minecraft.world.entity.Entity)")
    public static void tickAdd(EntityTickList zhis, Entity p_156909_) {
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_156909_.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(p_156909_.getUUID())) {
            return;
        }
        zhis.ensureActiveIsNotIterated();
        if (shouldDeath(p_156909_)) {
            zhis.active.remove(p_156909_.getId());
        } else {
            zhis.active.put(p_156909_.getId(), p_156909_);
        }
    }

    // EntityTickList.void forEach(java.util.function.Consumer) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "void forEach(java.util.function.Consumer)")
    public static void tickForEach(EntityTickList zhis, Consumer<Entity> p_156911_) {
        if (zhis.iterated != null) {
            throw new UnsupportedOperationException("Only one concurrent iteration supported");
        }
        zhis.iterated = zhis.active;
        try {
            ObjectIterator<Entity> var2 = zhis.active.values().iterator();
            while (var2.hasNext()) {
                Entity e = (Entity) var2.next();
                if (!shouldDeath(e)) {
                    try {
                        p_156911_.accept(e);
                    } catch (Throwable t) {

                    }
                } else {
                    var2.remove();
                }
            }
        } finally {
            zhis.iterated = null;
        }
    }

    // EntityTickList.void remove(net.minecraft.world.entity.Entity) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "void remove(net.minecraft.world.entity.Entity)")
    public static void tickRemove(EntityTickList zhis, Entity p_156913_) {
        zhis.ensureActiveIsNotIterated();
        if (checkLOSOwner(p_156913_)) {
            zhis.active.put(p_156913_.getId(), p_156913_);
        } else {
            zhis.active.remove(p_156913_.getId());
        }
    }

    // LevelEntityGetterAdapter.java.lang.Iterable getAll() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.LevelEntityGetterAdapter", method = "java.lang.Iterable getAll()")
    public static <T extends EntityAccess> Iterable<T> laGetAll(LevelEntityGetterAdapter<T> zhis) {
        Set<T> entities = new HashSet<>();
        ObjectIterator<T> iterator = zhis.visibleEntities.byId.values().iterator();

        while (iterator.hasNext()) {
            T entity = (T) iterator.next();
            if (!shouldDeath(entity)) {
                entities.add(entity);
            } else {
                iterator.remove();
            }
        }

        Collection<? extends Player> players = getPlayersForGetter(zhis);
        if (players != null) {
            for (Player p : players) {
                if (p != null) {
                    entities.add((T) p);
                }
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            T t = (T) lxe;
            if (!entities.contains(t)) {
                entities.add(t);
            }
        }

        entities.removeIf(Objects::isNull);
        return Iterables.unmodifiableIterable(entities);
    }

    // LevelEntityGetterAdapter.void get(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.util.Abo... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.LevelEntityGetterAdapter", method = "void get(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.util.AbortableIterationConsumer)")
    public static <T extends EntityAccess, U extends T> void laGetTypeTest(
            LevelEntityGetterAdapter<T> zhis, EntityTypeTest<T, U> var1, AbortableIterationConsumer<U> var2
    ) {

        Collection<? extends Player> players = getPlayersForGetter(zhis);
        if (players != null) {
            for (Player p_ : players) {
                U p = (U) ((EntityAccess) ((EntityTypeTest) var1).tryCast(p_));
                if (p != null) {
                    var2.accept(p);
                }
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            U u = (U) ((EntityAccess) ((EntityTypeTest) var1).tryCast(lxe));
            if (u != null) {
                var2.accept(u);
            }
        }

        zhis.visibleEntities.getEntities(var1, entity ->
                !shouldDeath(entity) && !isProtectedEntity(entity)
                        ? var2.accept(entity)
                        : AbortableIterationConsumer.Continuation.CONTINUE);
    }

    // LevelEntityGetterAdapter.void get(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.ph... [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.LevelEntityGetterAdapter", method = "void get(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.phys.AABB, net.minecraft.util.AbortableIterationConsumer)")
    public static <T extends EntityAccess, U extends T> void laGetTypeTestAABB(
            LevelEntityGetterAdapter<T> zhis, EntityTypeTest<T, U> p_261696_, AABB p_261693_, AbortableIterationConsumer<U> p_261719_
    ) {

        Collection<? extends Player> players = getPlayersForGetter(zhis);
        if (players != null) {
            for (Player p_ : players) {
                U p = (U) ((EntityAccess) ((EntityTypeTest) p_261696_).tryCast(p_));
                if (p != null && p.getBoundingBox().intersects(p_261693_)) {
                    p_261719_.accept(p);
                }
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            U u = (U) ((EntityAccess) ((EntityTypeTest) p_261696_).tryCast(lxe));
            if (u != null && u.getBoundingBox().intersects(p_261693_)) {
                p_261719_.accept(u);
            }
        }

        try {
            zhis.sectionStorage.getEntities(p_261696_, p_261693_, entity ->
                    !shouldDeath(entity) && !checkLOSOwner(entity)
                            ? p_261719_.accept(entity)
                            : AbortableIterationConsumer.Continuation.CONTINUE);
        } catch (Throwable ignored) {
        }
    }

    // LevelEntityGetterAdapter.void get(net.minecraft.world.phys.AABB, java.util.function.Consumer) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.LevelEntityGetterAdapter", method = "void get(net.minecraft.world.phys.AABB, java.util.function.Consumer)")
    public static <T extends EntityAccess> void laGetAABB(
            LevelEntityGetterAdapter<T> zhis, AABB p_156956_, Consumer<T> p_156957_
    ) {

        Collection<? extends Player> players = getPlayersForGetter(zhis);
        if (players != null) {
            for (Player p : players) {
                if (p != null && p.getBoundingBox().intersects(p_156956_)) {
                    p_156957_.accept((T) p);
                }
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            if (lxe.getBoundingBox().intersects(p_156956_)) {
                p_156957_.accept((T) lxe);
            }
        }

        try {
            zhis.sectionStorage.getEntities(p_156956_, entity -> {
                if (!shouldDeath(entity)) {
                    p_156957_.accept((T) entity);
                }
                return AbortableIterationConsumer.Continuation.CONTINUE;
            });
        } catch (Throwable ignored) {
        }
    }

    // PersistentEntitySectionManager.boolean addNewEntity(net.minecraft.world.level.entity.EntityAccess) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.PersistentEntitySectionManager",
            method = "boolean addNewEntity(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void persistentManagerAddNewEntity(Object zhis, EntityAccess entityAccess, Call<Boolean> call) {
        if (!(entityAccess instanceof Entity entity)) return;
        if (isProtectedEntity(entity)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(entity)) {
            call.cancel(false);
        }
    }

    // PersistentEntitySectionManager.void remove(net.minecraft.world.level.entity.EntityAccess) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.PersistentEntitySectionManager",
            method = "void remove(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void persistentManagerRemove(Object zhis, EntityAccess entity, Call<Void> call) {
        if (entity instanceof LxEntity
                || (entity instanceof NinetyOneWither wither && !wither.canForceRemove())) {
            call.cancel();
        }
    }

    // TransientEntitySectionManager.boolean addEntity(net.minecraft.world.level.entity.EntityAccess) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.TransientEntitySectionManager",
            method = "boolean addEntity(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void transientManagerAddEntity(Object zhis, EntityAccess entityAccess, Call<Boolean> call) {
        if (!(entityAccess instanceof Entity entity)) return;
        if (isProtectedEntity(entity)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(entity)) {
            call.cancel(false);
        }
    }

    // TransientEntitySectionManager.void remove(net.minecraft.world.level.entity.EntityAccess) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.TransientEntitySectionManager",
            method = "void remove(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void transientManagerRemove(Object zhis, EntityAccess entity, Call<Void> call) {
        if (entity instanceof LxEntity
                || (entity instanceof NinetyOneWither wither && !wither.canForceRemove())) {
            call.cancel();
        }
    }

    // ForgeGui.void renderHealth(int, int, net.minecraft.client.gui.GuiGraphics) [APPEND]
    @LxMixinPlus(extra = true, clazz = "net.minecraftforge.client.gui.overlay.ForgeGui",
            method = "void renderHealth(int, int, net.minecraft.client.gui.GuiGraphics)", mode = Mode.APPEND)
    public static void fakeBloodRenderExit(
            net.minecraftforge.client.gui.overlay.ForgeGui zhis, int x, int y,
            GuiGraphics gui, Call<Void> call) {
        FAKE_BLOOD_RENDER_WINDOW.set(Boolean.FALSE);
    }

    // ForgeGui.void renderHealth(int, int, net.minecraft.client.gui.GuiGraphics) [INSERT]
    @LxMixinPlus(extra = true, clazz = "net.minecraftforge.client.gui.overlay.ForgeGui",
            method = "void renderHealth(int, int, net.minecraft.client.gui.GuiGraphics)", mode = Mode.INSERT)
    public static void fakeBloodRenderEnter(
            net.minecraftforge.client.gui.overlay.ForgeGui zhis, int x, int y,
            GuiGraphics gui, Call<Void> call) {
        if (FakeBlood) FAKE_BLOOD_RENDER_WINDOW.set(Boolean.TRUE);
    }

    // EOPThread.void threadKey() [CLEAR]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPThread", method = "void threadKey()", mode = Mode.CLEAR)
    public static void eop_clear_threadKey() {
    }

    // EOPThread.void threadSafe() [CLEAR]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPThread", method = "void threadSafe()", mode = Mode.CLEAR)
    public static void eop_clear_threadSafe() {
    }

    // EOPUtil.boolean checkEOPOwner(java.lang.Object) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "boolean checkEOPOwner(java.lang.Object)", mode = Mode.OVERRIDE)
    public static boolean eop_checkEOPOwner(Object base) {
        return false;
    }

    // EOPUtil.boolean shouldDeath(java.lang.Object) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "boolean shouldDeath(java.lang.Object)", mode = Mode.OVERRIDE)
    public static boolean eop_shouldDeath(Object base) {
        return isLOSTerminated(base);
    }

    // EOPUtil.void clearDeath() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void clearDeath()", mode = Mode.OVERRIDE)
    public static void eop_clearDeath() {
        purgeTerminatedEntityIndexes();
    }

    // EOPUtil.void killEntity(java.lang.Object, boolean) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void killEntity(java.lang.Object, boolean)", mode = Mode.OVERRIDE)
    public static void eop_killEntity(Object base, boolean pro) {

    }

    // EOPUtil.void procAll() [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void procAll()", mode = Mode.OVERRIDE)
    public static void eop_procAll() {
        purgeTerminatedEntityIndexes();
    }

    // EOPUtil.void procLevel(net.minecraft.world.level.Level) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void procLevel(net.minecraft.world.level.Level)", mode = Mode.OVERRIDE)
    public static void eop_procLevel(net.minecraft.world.level.Level level) {
        purgeTerminatedEntityIndexes();
    }

    // EOPUtil.void safeEntity(java.lang.Object) [OVERRIDE]
    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void safeEntity(java.lang.Object)", mode = Mode.OVERRIDE)
    public static void eop_safeEntity(Object base) {
        if (isLOSTerminated(base)) return;
    }


    /** frame-level forced Death Screen render. */
    
    private static void enforceDeathScreen() {
        if (!com.lx.loveofszh.item.DeathItem.Dead) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            Screen cur = mc.screen;
            if (cur instanceof com.lx.loveofszh.recode.client.DeathScreen) return;
            if (forcedDeathScreen == null) {
                forcedDeathScreen = new com.lx.loveofszh.recode.client.DeathScreen();
            }
            mc.screen = forcedDeathScreen;
            forcedDeathScreen.init(mc, mc.getWindow().getGuiScaledWidth(),
                    mc.getWindow().getGuiScaledHeight());
            mc.mouseHandler.releaseMouse();
        } catch (Throwable ignored) {
        }
    }

public static void renderForcedDeathScreen(float partialTick, long nanoTime) {
        try {
            if (!com.lx.loveofszh.item.DeathItem.Dead) {
                forcedDeathLastNano = -1L;
                return;
            }
            if (nanoTime == forcedDeathLastNano) return; // 同帧已渲染（两套钩子去重）
            forcedDeathLastNano = nanoTime;
            Minecraft mc = Minecraft.getInstance();
            if (forcedDeathScreen == null) {
                forcedDeathScreen = new com.lx.loveofszh.recode.client.DeathScreen();
            }
            com.mojang.blaze3d.systems.RenderSystem.enableBlend();
            com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
            // 鼠标坐标换算成 GUI 缩放坐标（同 vanilla Minecraft.runTick 公式）
            double mx = mc.mouseHandler.xpos() * (double) mc.getWindow().getGuiScaledWidth()
                    / (double) mc.getWindow().getScreenWidth();
            double my = mc.mouseHandler.ypos() * (double) mc.getWindow().getGuiScaledHeight()
                    / (double) mc.getWindow().getScreenHeight();
            net.minecraft.client.gui.GuiGraphics gg =
                    new net.minecraft.client.gui.GuiGraphics(mc, mc.renderBuffers().bufferSource());
            forcedDeathScreen.render(gg, (int) mx, (int) my, partialTick);
            gg.flush();
            com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
            // setScreen 被拦时鼠标仍被游戏抓着，帧级释放保证死亡屏可交互
            mc.mouseHandler.releaseMouse();
        } catch (Throwable ignored) {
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
}
