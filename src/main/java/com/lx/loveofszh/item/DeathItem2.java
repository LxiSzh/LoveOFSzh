package com.lx.loveofszh.item;

import com.lx.loveofszh.service.LOSTrace;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;


public class DeathItem2 extends Item {
    public static boolean active = false;

    public DeathItem2() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level world, @NotNull Player entity, @NotNull InteractionHand hand) {
        InteractionResultHolder<ItemStack> ar = super.use(world, entity, hand);

        if (!world.isClientSide) return ar;
        if (active) return ar;
        active = true;

        try {
            com.lx.loveofszh.jni.JSNI.request("SetDeathItem2Active", Boolean.TRUE);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("DeathItem2.DeathItem2", ignored);
        }
        Minecraft.getInstance().mouseHandler.releaseMouse();
        entity.sendSystemMessage(Component.literal("§e[LoveOFSzh] §c永久死亡已触发"));
        return ar;
    }
}
