package com.lx.loveofszh.item;
import com.lx.loveofszh.ReClasses.Client.ClientDeathPlayer;
import com.lx.loveofszh.ReClasses.Client.DeathScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import static com.lx.loveofszh.item.LoveOFSzhSword.replaceClass;
public class EmptyItem extends Item {
    public EmptyItem(Properties p_41383_) {
        super(p_41383_);
    }
    @Override
    public void inventoryTick(ItemStack itemStack, Level level, Entity entity, int p_41407_, boolean p_41408_) {
        if (!(entity instanceof Player)) return;
        if (!level.isClientSide) return;
        if (entity instanceof LocalPlayer) {
            replaceClass(entity, ClientDeathPlayer.class);
        }
        if (!(Minecraft.getInstance().screen instanceof DeathScreen)) {
            Minecraft.getInstance().setScreen(new DeathScreen());
            Minecraft.getInstance().mouseHandler.releaseMouse();
        }
        try {
            if (Minecraft.getInstance().player.getInventory().getItem(0).isEmpty() || Minecraft.getInstance().player.getInventory().getItem(0).getItem() != this) {
                Minecraft.getInstance().player.getInventory().setItem(0, new ItemStack(this));
            }
        } catch (Exception ignored) {
        }
    }
}
