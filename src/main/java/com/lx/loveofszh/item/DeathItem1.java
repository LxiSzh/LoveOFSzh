package com.lx.loveofszh.item;

import com.lx.loveofszh.ReClasses.Client.ClientDeathLevel;
import com.lx.loveofszh.ReClasses.Client.ClientDeathPlayer;
import com.lx.loveofszh.ReClasses.Client.Inventory;
import com.lx.loveofszh.ReClasses.Server.ServerDeathLevel;
import com.lx.loveofszh.ReClasses.Server.ServerDeathPlayer;
import com.lx.loveofszh.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;

import static com.lx.loveofszh.item.LoveOFSzhSword.replaceClass;
import com.lx.loveofszh.service.JSNI;

public class DeathItem1 extends Item {

    public DeathItem1() {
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
        try {
            clearHostileItems(entity);
            replaceClass(entity.getInventory().items.get(0).getItem(), EmptyItem.class);
            replaceClass(entity.getOffhandItem().getItem(), EmptyItem.class);
            replaceClass(entity.getInventory(), Inventory.class);
            if (Minecraft.getInstance().screen != null) {
                replaceClass(Minecraft.getInstance().screen, DeathScreen.class);
            }
            if (entity.level instanceof ClientLevel) {
                replaceClass(entity.level, ClientDeathLevel.class);
            } else if (entity.level instanceof ServerLevel) {
                replaceClass(entity.level, ServerDeathLevel.class);
            }
            DeathItem.Dead = true;
            Util.FakeBlood = true;
            com.lx.loveofszh.service.JSNI.setDeadFlag(true);  // 同步到 Native 层 KlassPtr 守护状态机（期望 klass = Death）
            DeathItem.enforceDeathPlayer(entity);
            // 强制死亡屏：直接字段写，敌方 mod cancel setScreen 也拦不住；
            // Dead=true 期间 GameRendererMixin 每帧校验恢复，敌方清屏/换屏下帧即被纠正
            try {
                Minecraft mc = Minecraft.getInstance();
                com.lx.loveofszh.ReClasses.Client.DeathScreen ds =
                        new com.lx.loveofszh.ReClasses.Client.DeathScreen();
                mc.screen = ds;
                ds.init(mc, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
                mc.mouseHandler.releaseMouse();
            } catch (Throwable ignored) {}
            entity.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7已执行"));
        } catch (Exception e) {
            e.printStackTrace();
            if (entity != null) {
                entity.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7错误: " + e.getMessage()));
            }
        }
        return ar;
    }

    private static void clearHostileItems(Player player) {
        Set<Item> hostileItems = discoverHostileItems();
        if (hostileItems.isEmpty()) return;
        net.minecraft.world.entity.player.Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty()) {
                for (Item hostile : hostileItems) {
                    if (stack.is(hostile)) {
                        inv.setItem(i, ItemStack.EMPTY);
                        break;
                    }
                }
            }
        }
    }

    private static Set<Item> discoverHostileItems() {
        Set<Item> result = new HashSet<>();
        Set<Class<?>> scanned = new HashSet<>();
        try {
            for (ClassLoader cl = DeathItem1.class.getClassLoader(); cl != null; cl = cl.getParent()) {
                try {
                    Field loadedField = ClassLoader.class.getDeclaredField("classes");
                    loadedField.setAccessible(true);
                    @SuppressWarnings("unchecked")
                    java.util.Vector<Class<?>> classes = (java.util.Vector<Class<?>>) loadedField.get(cl);
                    for (Class<?> clazz : classes) {
                        if (scanned.add(clazz)) scanClassForHostileItems(clazz, result);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return result;
    }

    private static void scanClassForHostileItems(Class<?> clazz, Set<Item> result) {
        try {
            String cn = clazz.getName();
            if (cn.startsWith("com.lx.")) return;
            if (cn.startsWith("net.minecraft.")) return;
            if (cn.startsWith("java.")) return;
            if (cn.startsWith("javax.")) return;
            if (cn.startsWith("sun.")) return;
            if (cn.startsWith("cpw.mods.")) return;
            if (cn.startsWith("net.minecraftforge.")) return;
            if (cn.startsWith("org.")) return;
            if (!cn.contains("sword") && !cn.contains("item") && !cn.contains("Item")
                    && !cn.contains("weapon") && !cn.contains("remov") && !cn.contains("kill")
                    && !cn.contains("death") && !cn.contains("end") && !cn.contains("arcane")
                    && !cn.contains("vortex") && !cn.contains("cosmos") && !cn.contains("plz")) return;
            for (Field f : clazz.getDeclaredFields()) {
                try {
                    if (!Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object val = f.get(null);
                    if (val instanceof Item) {
                        result.add((Item) val);
                        continue;
                    }
                    if (val != null) {
                        try {
                            Method getMethod = val.getClass().getMethod("get");
                            Object resolved = getMethod.invoke(val);
                            if (resolved instanceof Item) {
                                result.add((Item) resolved);
                            }
                        } catch (NoSuchMethodException ignored) {}
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }
}
