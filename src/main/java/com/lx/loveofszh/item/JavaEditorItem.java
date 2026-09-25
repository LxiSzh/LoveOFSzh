package com.lx.loveofszh.item;

import com.lx.loveofszh.client.gui.JavaEditorScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

/**
 * JavaEditor 物品 — 右键打开字节码查看器。
 * 仅客户端打开 Screen，服务端无操作。
 */
public class JavaEditorItem extends Item {
    public JavaEditorItem() {
        super(new Properties().stacksTo(1).rarity(Rarity.UNCOMMON));
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level world, @NotNull Player entity, @NotNull InteractionHand hand) {
        InteractionResultHolder<ItemStack> ar = super.use(world, entity, hand);
        // 仅客户端打开 Screen
        if (world.isClientSide && entity == Minecraft.getInstance().player) {
            Minecraft.getInstance().setScreen(new JavaEditorScreen());
        }
        return ar;
    }
}
