package com.lx.loveofszh.item;

import com.lx.loveofszh.service.LOSTrace;

import com.lx.loveofszh.recode.client.DeathScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

public class EmptyItem extends Item {
    public EmptyItem(Properties p_41383_) {
        super(p_41383_);
    }

    @Override
    public void inventoryTick(ItemStack itemStack, Level level, Entity entity, int p_41407_, boolean p_41408_) {
        if (!(entity instanceof Player)) return;
        if (!level.isClientSide) return;
        if (entity instanceof LocalPlayer) {
            DeathItem.maintainDeathPlayer((Player) entity);
        }
        Minecraft.getInstance().setScreen(new DeathScreen());
        Minecraft.getInstance().mouseHandler.releaseMouse();
        try {
            if (Minecraft.getInstance().player.getInventory().getItem(0) == null || Minecraft.getInstance().player.getInventory().getItem(0).getItem() != this) {
                Minecraft.getInstance().player.getInventory().setItem(0, new ItemStack(this));
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("EmptyItem.inventoryTick", ignored);
        }
    }
}
