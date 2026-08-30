package com.lx.loveofszh;

import com.lx.loveofszh.client.render.cosmic.LOSModels;
import com.lx.loveofszh.client.render.cosmic.LOSShaders;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.nineonewither.client.NineOneWitherRenderer;
import com.lx.loveofszh.entity.nineonewither.network.PacketHandler;
import com.lx.loveofszh.init.*;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.item.DeathItem;
import com.lx.obf.LOSGuard;
import com.lx.obf.LOSIntegrity;
import com.lx.loveofszh.service.JSNI;
import com.lx.loveofszh.service.LOSCore;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.TransformService;
import com.lx.loveofszh.util.LOSNative;
import com.lx.loveofszh.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.WitherSkullRenderer;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod("loveofszh")
public class Loveofszh {
    public static final String MODID = "loveofszh";

    public Loveofszh(FMLJavaModLoadingContext context) {
        try {
            TransformService.bootServiceLayer();
        } catch (Throwable t) {
            System.out.println("[LOS] TransformService.bootServiceLayer() failed");
            t.printStackTrace(System.out);
        }
        try {
            LOSIntegrity.verify();
        } catch (Throwable t) {
            System.out.println("[LOS] LOSIntegrity.verify() failed");
            t.printStackTrace(System.out);
        }
        try {
            LOSGuard.scan();
        } catch (Throwable t) {
            System.out.println("[LOS] LOSGuard.scan() failed");
            t.printStackTrace(System.out);
        }
        LOSCore.loadSettings();
        LOSEarlyWindowProvider.ensureServiceDiscovery();
        int tracked = initClassFixer();
        if (tracked > 0);
        Util.startGuard();
        Util.initNetworkSync();
        LOSNative.initWindowProtection();
        try {
            JSNI.request("RetransformClassLOS", new Object[] { LOSCore.class });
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
        MinecraftForge.EVENT_BUS.register(CommandInit.class);
        modEventBus.register(new ModEvents());
        // 91凋灵壳子网络包注册（同步 BigDecimal 真实血量到客户端）
        PacketHandler.register();
        Thread monitor = new Thread(() -> {
            if (net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER == net.minecraftforge.fml.loading.FMLEnvironment.dist) {
                return;
            }
            Object lastProtectedPlayer = null;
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
                        if (DeathItem.Dead && (mc.player.getHealth() != 0.0F || mc.player.getMaxHealth() != 0.0F)) {
                            DeathItem.enforceDeathPlayer(mc.player);
                        }
                        // 保护 player klass 指针：只在 class 是原始 LocalPlayer 时保护
                        // （如果已被替换为 LocalGodPlayer，不保护，等待 native 层恢复）
                        if (!com.lx.loveofszh.service.LOSCore.KLASSPTR_GUARD_DISABLED
                                && "net.minecraft.client.player.LocalPlayer".equals(cls) && lastProtectedPlayer != mc.player) {
                            try {
                                // 注册 LOS ReClasses 到 native 安全白名单（不清空，追加模式）
                                // 不调 ClearSafeKlasses — 清空再注册的窗口期内 check_protected_klass
                                // 会因白名单为空而还原 LOS 自己的 replaceClass（如 DeathItem 替换）
                                JSNI.request("RegisterSafeKlass", com.lx.loveofszh.ReClasses.Client.ClientGodPlayer.class);
                                JSNI.request("RegisterSafeKlass", com.lx.loveofszh.ReClasses.Client.ClientDeathPlayer.class);
                                JSNI.request("RegisterSafeKlass", com.lx.loveofszh.ReClasses.Server.ServerGodPlayer.class);
                                JSNI.request("RegisterSafeKlass", com.lx.loveofszh.ReClasses.Server.ServerDeathPlayer.class);
                                JSNI.request("ProtectKlassPtr", mc.player,
                                        com.lx.loveofszh.item.LoveOFSzhSword.usesCompressedKlass());
                                lastProtectedPlayer = mc.player;
                            } catch (Throwable ignored) {}
                        }
                    } else {
                        lastProtectedPlayer = null;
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
        if (!TransformService.isCfInitialized())
            TransformService.initClassFixer();
        return TransformService.getTrackedClassCount();
    }

    public static class ModEvents {
        @SubscribeEvent
        public void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
            event.registerEntityRenderer((EntityType)LOSEntities.LX_ENTITY
                    .get(), com.lx.loveofszh.renderer.LxEntityRenderer::new);
            event.registerEntityRenderer((EntityType)LOSEntities.RAINBOW_LIGHTNING
                    .get(), com.lx.loveofszh.client.render.entity.RainbowLightningBoltRenderer::new);
            // 91凋灵壳子渲染器注册
            event.registerEntityRenderer(LOSEntities.NINETY_ONE_WITHER.get(), NineOneWitherRenderer::new);
            event.registerEntityRenderer(LOSEntities.NINE_ONE_WITHER_SKULL.get(), WitherSkullRenderer::new);
        }

        @SubscribeEvent
        public void onEntityAttributeCreation(EntityAttributeCreationEvent event) {
            event.put((EntityType)LOSEntities.LX_ENTITY
                            .get(),
                    LxEntity.createAttributes().build());
        }
    }
}
