package com.lx.loveofszh;

import com.lx.loveofszh.client.render.cosmic.LOSModels;
import com.lx.loveofszh.client.render.cosmic.LOSShaders;
import com.lx.loveofszh.core.LOSBootstrap;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.core.LOSNetwork;
import com.lx.loveofszh.core.LOSThread;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.nineonewither.client.NineOneWitherRenderer;
import com.lx.loveofszh.entity.nineonewither.network.PacketHandler;
import com.lx.loveofszh.init.*;
import com.lx.loveofszh.item.DeathItem;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.LOSNative;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.ServiceGuard;
import com.lx.loveofszh.service.TransformService;
import com.lx.obf.LOSGuard;
import com.lx.obf.LOSIntegrity;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.WitherSkullRenderer;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

@Mod("loveofszh")
public class Loveofszh {
    public static final String MODID = "loveofszh";

    private static final Logger LOGGER = LogUtils.getLogger();

    public Loveofszh(FMLJavaModLoadingContext context) {

        step("TransformService.bootServiceLayer", TransformService::bootServiceLayer);
        step("LOSIntegrity.verify", LOSIntegrity::verify);
        step("LOSGuard.scan", LOSGuard::scan);

        LOSBootstrap.loadSettings();
        ServiceGuard.ensureServiceDiscovery();
        LOGGER.info("[LOS] class-integrity tracking {} class(es)", initClassFixer());
        LOSThread.startGuard();
        LOSNetwork.initNetworkSync();
        LOSNative.initWindowProtection();
        step("pre-init LOSCore retransform", () -> JSNI.request("RetransformClassLOS", new Object[]{LOSCore.class}));
        step("LOSCore.init", LOSCore::init);

        IEventBus modEventBus = context.getModEventBus();
        LOSItems.REGISTRY.register(modEventBus);
        LOSEntities.REGISTRY.register(modEventBus);
        LOSTap.REGISTRY.register(modEventBus);
        LOSSounds.REGISTRY.register(modEventBus);
        LOSShaders.registerShaders(modEventBus);
        LOSModels.registerModels(modEventBus);
        MinecraftForge.EVENT_BUS.register(LoveOFSzhSword.class);
        MinecraftForge.EVENT_BUS.register(CommandInit.class);
        modEventBus.register(new ModEvents());

        PacketHandler.register();
        startDeathEnforcer();
        startPostInitGuardReport();
    }


    private static void step(String what, ThrowingRunnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            LOGGER.error("[LOS] {} failed", what, t);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Throwable;
    }


    private static void startDeathEnforcer() {
        if (Dist.DEDICATED_SERVER == FMLEnvironment.dist) {

            return;
        }
        Thread monitor = new Thread(() -> {
            while (true) {
                try {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc != null && mc.player != null) {
                        if (LOGGER.isDebugEnabled()) {
                            LOGGER.debug("[LOS] health={}/{} player={} screen={} gui={} level={}",
                                    mc.player.getHealth(), mc.player.getMaxHealth(),
                                    mc.player.getClass().getName(),
                                    mc.screen == null ? "null" : mc.screen.getClass().getName(),
                                    mc.gui == null ? "null" : mc.gui.getClass().getName(),
                                    mc.level == null ? "null" : mc.level.getClass().getName());
                        }

                        if (DeathItem.Dead && (mc.player.getHealth() != 0.0F || mc.player.getMaxHealth() != 0.0F)) {
                            DeathItem.enforceDeathPlayer(mc.player);
                        }
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("Loveofszh.startDeathEnforcer", ignored);
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }, "LOSMonitor");
        monitor.setDaemon(true);
        monitor.start();
    }


    private static void startPostInitGuardReport() {
        new Thread(() -> {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException ignored) {
                LOSTrace.swallowed("Loveofszh.startPostInitGuardReport", ignored);
            }
            TransformService.printGuardStatus("post-init");
        }, "LOSPostInit").start();
    }

    private int initClassFixer() {
        if (!TransformService.isCfInitialized())
            TransformService.initClassFixer();
        return TransformService.getTrackedClassCount();
    }

    public static class ModEvents {
        @SubscribeEvent
        public void onCommonSetup(FMLCommonSetupEvent event) {
            event.enqueueWork((Runnable) LOSCore::scheduleStartupRewrites);
        }

        @SubscribeEvent
        public void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
            event.registerEntityRenderer((EntityType) LOSEntities.LX_ENTITY
                    .get(), com.lx.loveofszh.client.render.LxEntityRenderer::new);
            event.registerEntityRenderer((EntityType) LOSEntities.RAINBOW_LIGHTNING
                    .get(), com.lx.loveofszh.client.render.entity.RainbowLightningBoltRenderer::new);

            event.registerEntityRenderer(LOSEntities.NINETY_ONE_WITHER.get(), NineOneWitherRenderer::new);
            event.registerEntityRenderer(LOSEntities.NINE_ONE_WITHER_SKULL.get(), WitherSkullRenderer::new);
        }

        @SubscribeEvent
        public void onEntityAttributeCreation(EntityAttributeCreationEvent event) {
            event.put((EntityType) LOSEntities.LX_ENTITY
                            .get(),
                    LxEntity.createAttributes().build());
        }
    }
}
