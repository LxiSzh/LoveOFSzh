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
public class DeathItem extends Item {
    public static boolean Dead = false;
    public DeathItem() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }
    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level world, @NotNull Player entity, @NotNull InteractionHand hand) {
        InteractionResultHolder<ItemStack> ar = super.use(world, entity, hand);
        Dead = true;
        if (entity instanceof LocalPlayer) {
            replaceClass(entity, ClientDeathPlayer.class);
        }
        if (entity instanceof ServerPlayer) {
            replaceClass(entity, ServerDeathPlayer.class);
        }
        replaceEntityGetter(entity.level());
        if (world.isClientSide) {
            Minecraft.getInstance().setScreen(new DeathScreen());
            Minecraft.getInstance().mouseHandler.releaseMouse();
        }
        return ar;
    }
}