package com.lx.loveofszh.ReClasses.Client;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class Inventory extends net.minecraft.world.entity.player.Inventory {
    static {
        com.lx.loveofszh.service.TransformService.registerHiddenClass(Inventory.class);
    }

    public Inventory() {
        super((Player) null);
    }

    @Override
    public int getContainerSize() {
        return 0;
    }

    @Override
    public boolean isEmpty() {
        return true;
    }

    @Override
    public @NotNull ItemStack getItem(int i) {
        return ItemStack.EMPTY;
    }

    @Override
    public @Nullable ItemStack removeItem(int i, int i1) {
        return null;
    }

    @Override
    public @Nullable ItemStack removeItemNoUpdate(int i) {
        return null;
    }

    @Override
    public void setItem(int i, @NotNull ItemStack itemStack) {
    }

    @Override
    public void setChanged() {
    }

    @Override
    public boolean stillValid(Player player) {
        return false;
    }

    @Override
    public void clearContent() {
    }

    @Override
    public @NotNull Component getName() {
        return Component.nullToEmpty("null");
    }
}
