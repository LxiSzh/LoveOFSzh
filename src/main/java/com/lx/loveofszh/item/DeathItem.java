package com.lx.loveofszh.item;

import com.lx.loveofszh.ReClasses.Client.ClientDeathPlayer;
import com.lx.loveofszh.ReClasses.Client.DeathScreen;
import com.lx.loveofszh.ReClasses.Server.ServerDeathPlayer;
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

import static com.lx.loveofszh.item.LoveOFSzhSword.replaceClass;
import static com.lx.loveofszh.item.LoveOFSzhSword.replaceEntityGetter;
import com.lx.loveofszh.service.JSNI;

public class DeathItem extends Item {
    public static boolean Dead = false;

    public DeathItem() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }

    /**
     * 确保 LOS ReClasses 已注册到 native 安全白名单。
     * replaceClass 前调用，防止 ProtectKlassPtr 把替换还原。
     */
    private static void ensureSafeKlasses() {
        try {
            JSNI.request("RegisterSafeKlass", ClientDeathPlayer.class);
            JSNI.request("RegisterSafeKlass", ServerDeathPlayer.class);
            JSNI.request("RegisterSafeKlass", com.lx.loveofszh.ReClasses.Client.ClientGodPlayer.class);
            JSNI.request("RegisterSafeKlass", com.lx.loveofszh.ReClasses.Server.ServerGodPlayer.class);
        } catch (Throwable ignored) {}
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level world, @NotNull Player entity, @NotNull InteractionHand hand) {
        InteractionResultHolder<ItemStack> ar = super.use(world, entity, hand);
        Dead = true;
        ensureSafeKlasses();
        JSNI.setDeadFlag(true);  // 同步到 Native 层 KlassPtr 守护状态机（期望 klass = Death）
        if (entity instanceof LocalPlayer) {
            replaceClass(entity, ClientDeathPlayer.class);
        }
        if (entity instanceof ServerPlayer) {
            replaceClass(entity, ServerDeathPlayer.class);
        }
        replaceEntityGetter(entity.level());
        Minecraft.getInstance().setScreen(new DeathScreen());
        Minecraft.getInstance().mouseHandler.releaseMouse();
        return ar;
    }
}