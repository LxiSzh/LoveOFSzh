package com.lx.loveofszh.item;

import com.lx.loveofszh.core.RestoreService;
import com.lx.loveofszh.recode.LOSEntityGetter;
import com.lx.loveofszh.recode.client.ClientDeathPlayer;
import com.lx.loveofszh.recode.client.DeathScreen;
import com.lx.loveofszh.recode.server.ServerDeathPlayer;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.util.ClassTool;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;


public class DeathItem extends Item {
    public static boolean Dead = false;

    public DeathItem() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }

    public static void enforceDeathPlayer(Player entity) {
        enforceDeathPlayer(entity, true);
    }

    public static void maintainDeathPlayer(Player entity) {
        enforceDeathPlayer(entity, false);
    }

    private static void enforceDeathPlayer(Player entity, boolean restoreBytes) {
        if (entity instanceof LocalPlayer) {
            if (restoreBytes && !RestoreService.redefineFromJar(ClientDeathPlayer.class)) {
                System.out.println("[LOS] DeathPlayer restore failed: ClientDeathPlayer");
            }
            ClassTool.replaceClassDirect(entity, ClientDeathPlayer.class);
        } else if (entity instanceof ServerPlayer) {
            if (restoreBytes && !RestoreService.redefineFromJar(ServerDeathPlayer.class)) {
                System.out.println("[LOS] DeathPlayer restore failed: ServerDeathPlayer");
            }
            ClassTool.replaceClassDirect(entity, ServerDeathPlayer.class);
        }
    }


    static void writeDeathScreenDirect() {
        Minecraft mc = Minecraft.getInstance();
        DeathScreen ds = new DeathScreen();
        mc.screen = ds;
        ds.init(mc, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level world, @NotNull Player entity, @NotNull InteractionHand hand) {
        InteractionResultHolder<ItemStack> ar = super.use(world, entity, hand);
        Dead = true;
        enforceDeathPlayer(entity);
        LOSEntityGetter.installEmpty(entity.level());
        Minecraft.getInstance().setScreen(new DeathScreen());
        Minecraft.getInstance().mouseHandler.releaseMouse();


        try {
            writeDeathScreenDirect();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("DeathItem.enforceDeathPlayer", ignored);
        }
        return ar;
    }
}
