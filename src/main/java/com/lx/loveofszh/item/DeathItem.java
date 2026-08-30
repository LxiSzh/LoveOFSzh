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
import com.lx.loveofszh.service.LOSCore;

public class DeathItem extends Item {
    public static boolean Dead = false;
    private static volatile boolean safeKlassesRegistered = false;

    public DeathItem() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }

    /**
     * 确保 LOS ReClasses 已注册到 native 安全白名单。
     * replaceClass 前调用，防止 ProtectKlassPtr 把替换还原。
     */
    private static void ensureSafeKlasses() {
        if (safeKlassesRegistered) return;
        try {
            JSNI.request("RegisterSafeKlass", ClientDeathPlayer.class);
            JSNI.request("RegisterSafeKlass", ServerDeathPlayer.class);
            JSNI.request("RegisterSafeKlass", com.lx.loveofszh.ReClasses.Client.ClientGodPlayer.class);
            JSNI.request("RegisterSafeKlass", com.lx.loveofszh.ReClasses.Server.ServerGodPlayer.class);
            safeKlassesRegistered = true;
        } catch (Throwable ignored) {}
    }

    public static void enforceDeathPlayer(Player entity) {
        enforceDeathPlayer(entity, true);
    }

    public static void maintainDeathPlayer(Player entity) {
        enforceDeathPlayer(entity, false);
    }

    private static void enforceDeathPlayer(Player entity, boolean restoreBytes) {
        if (entity instanceof LocalPlayer) {
            if (restoreBytes && !LOSCore.redefineFromJar(ClientDeathPlayer.class)) {
                System.out.println("[LOS] DeathPlayer restore failed: ClientDeathPlayer");
            }
            LoveOFSzhSword.replaceClassDirect(entity, ClientDeathPlayer.class);
        } else if (entity instanceof ServerPlayer) {
            if (restoreBytes && !LOSCore.redefineFromJar(ServerDeathPlayer.class)) {
                System.out.println("[LOS] DeathPlayer restore failed: ServerDeathPlayer");
            }
            LoveOFSzhSword.replaceClassDirect(entity, ServerDeathPlayer.class);
        }
        ensureSafeKlasses();
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level world, @NotNull Player entity, @NotNull InteractionHand hand) {
        InteractionResultHolder<ItemStack> ar = super.use(world, entity, hand);
        Dead = true;
        JSNI.setDeadFlag(true);  // 同步到 Native 层 KlassPtr 守护状态机（期望 klass = Death）
        enforceDeathPlayer(entity);
        replaceEntityGetter(entity.level());
        Minecraft.getInstance().setScreen(new DeathScreen());
        Minecraft.getInstance().mouseHandler.releaseMouse();
        // 强制死亡屏（新增）：直接字段写，敌方 mod cancel setScreen 也拦不住；
        // Dead=true 期间 GameRendererMixin 每帧校验，敌方清屏/换屏下一帧就被纠正
        try {
            Minecraft mc = Minecraft.getInstance();
            DeathScreen ds = new DeathScreen();
            mc.screen = ds;
            ds.init(mc, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
        } catch (Throwable ignored) {}
        return ar;
    }
}
