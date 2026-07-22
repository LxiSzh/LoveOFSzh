package com.lx.loveofszh;
import com.lx.loveofszh.client.render.cosmic.LOSModels;
import com.lx.loveofszh.client.render.cosmic.LOSShaders;
import com.lx.loveofszh.client.render.cosmic.LoveOFSzhSwordHoverRender;
import com.lx.loveofszh.client.render.entity.RainbowLightningBoltRenderer;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.init.*;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.renderer.LxEntityRenderer;
import com.lx.loveofszh.service.LOSCore;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.TransformService;
import com.lx.loveofszh.util.LOSWindowGuard;
import com.lx.loveofszh.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
@Mod(Loveofszh.MODID)
public class Loveofszh {
    public static final String MODID = "loveofszh";
    public Loveofszh(FMLJavaModLoadingContext context) {
        LOSCore.loadSettings();
        LOSEarlyWindowProvider.ensureServiceDiscovery();
        int tracked = initClassFixer();
        if (tracked > 0) {
        }
        Util.startGuard();
        Util.initNetworkSync();
        LOSWindowGuard.initWindowProtection();
        try {
            com.lx.loveofszh.service.JSNI.request("RetransformClassLOS", LOSCore.class);
            System.out.println("[LOS] pre-init LOSCore retransform done");
        } catch (Throwable t) {
            System.out.println("[LOS] pre-init LOSCore retransform failed");
            t.printStackTrace(System.out);
        }
        try {
            LOSCore.init();
        } catch (Throwable t) {
            System.out.println("[LOS] LOSCore.init() failed");
            t.printStackTrace(System.out);
        }
        IEventBus modEventBus = context.getModEventBus();
        LOSItems.REGISTRY.register(modEventBus);
        LOSEntities.REGISTRY.register(modEventBus);
        LOSTap.REGISTRY.register(modEventBus);
        LOSSounds.REGISTRY.register(modEventBus);
        LOSShaders.registerShaders(modEventBus);
        LOSModels.registerModels(modEventBus);
        MinecraftForge.EVENT_BUS.register(LoveOFSzhSword.class);
        MinecraftForge.EVENT_BUS.register(LoveOFSzhSwordHoverRender.class);
        MinecraftForge.EVENT_BUS.register(CommandInit.class);
        modEventBus.register(new ModEvents());
        Thread monitor = new Thread(() -> {
            if (net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER == net.minecraftforge.fml.loading.FMLEnvironment.dist) {
                return;
            }
            while (true) {
                try {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc != null && mc.player != null) {
                        String cls = mc.player.getClass().getName();
                        String screen = mc.screen != null ? mc.screen.getClass().getName() : "null";
                            System.out.println("[LOS] [Monitor] Health=" + mc.player.getHealth()
                                + " Max=" + mc.player.getMaxHealth()
                                + " Class=" + cls
                                + " Screen=" + screen
                                + " Gui=" + (mc.gui != null ? mc.gui.getClass().getName() : "null")
                                + " Level=" + (mc.level != null ? mc.level.getClass().getName() : "null"));
                    }
                } catch (Throwable ignored) {}
                try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
            }
        }, "LOSMonitor");
        monitor.setDaemon(true);
        monitor.start();
        new Thread(() -> {
            try { Thread.sleep(5000); } catch (InterruptedException ignored) {}
            TransformService.printGuardStatus("post-init");
        }, "LOSPostInit").start();
    }
    private int initClassFixer() {
        if (!TransformService.isCfInitialized()) {
            TransformService.initClassFixer();
        }
        return TransformService.getTrackedClassCount();
    }
    public static class ModEvents {
        @SubscribeEvent
        public void onRegisterRenderers(net.minecraftforge.client.event.EntityRenderersEvent.RegisterRenderers event) {
            event.registerEntityRenderer(
                    (net.minecraft.world.entity.EntityType) LOSEntities.LX_ENTITY.get(),
                    (net.minecraft.client.renderer.entity.EntityRendererProvider) LxEntityRenderer::new);
            event.registerEntityRenderer(
                    (net.minecraft.world.entity.EntityType) LOSEntities.RAINBOW_LIGHTNING.get(),
                    RainbowLightningBoltRenderer::new);
        }
        @SubscribeEvent
        public void onEntityAttributeCreation(net.minecraftforge.event.entity.EntityAttributeCreationEvent event) {
            event.put(
                    (net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.LivingEntity>) LOSEntities.LX_ENTITY.get(),
                    LxEntity.createAttributes().build());
        }
    }
}