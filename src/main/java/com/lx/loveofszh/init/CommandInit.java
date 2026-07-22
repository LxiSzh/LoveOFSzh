package com.lx.loveofszh.init;
import com.lx.loveofszh.ReClasses.Client.ClientDeathPlayer;
import com.lx.loveofszh.ReClasses.Server.ServerDeathPlayer;
import com.lx.loveofszh.item.DeathItem;
import com.lx.loveofszh.item.EmptyItem;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.service.Helper;
import com.lx.loveofszh.service.LOSCore;
import com.lx.loveofszh.util.Util;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.server.ServerLifecycleHooks;
import sun.misc.Unsafe;
import java.lang.reflect.Field;
public class CommandInit {
    private static final Unsafe UNSAFE = Helper.getUnsafeInstance();
    private static volatile boolean commandsRegistered = false;
    private static final Object REGISTER_LOCK = new Object();
    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        if (commandsRegistered) return;
        synchronized (REGISTER_LOCK) {
            if (commandsRegistered) return;
            try {
                CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
                registerCommands(dispatcher);
                commandsRegistered = true;
            } catch (Throwable e) {
                System.err.println("[*] command registration error");
                e.printStackTrace();
            }
        }
    }
    public static void registerCommandsIfNeeded() {
        if (commandsRegistered) return;
        synchronized (REGISTER_LOCK) {
            if (commandsRegistered) return;
            try {
                net.minecraft.server.MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                if (server == null) return;
                CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
                registerCommands(dispatcher);
                commandsRegistered = true;
            } catch (Throwable e) {
                System.err.println("[*] command registration error");
            }
        }
    }
    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> mainCommand = Commands.literal("LOS")
                .requires(src -> src.isPlayer() && src.hasPermission(2))
                .executes(context -> {
                    context.getSource().sendSuccess(() -> Component.literal("§e[LoveOFSzh] §7使用 /LOS <FuckRender|AntiUnarm|BlockGUI|Test|Fix> 来切换功能"), false);
                    return 1;
                });
        mainCommand.then(registerBooleanCommand("FuckRender", "FuckRender"));
        mainCommand.then(registerBooleanCommand("AntiUnarm", "AntiUnarm"));
        mainCommand.then(registerBlockGUICommand());
        mainCommand.then(registerActionCommand());
        mainCommand.then(registerFixCommand());
        mainCommand.then(registerBanListCommand());
        mainCommand.then(registerReplaceModeCommand());
        dispatcher.register(mainCommand);
    }
    private static LiteralArgumentBuilder<CommandSourceStack> registerBooleanCommand(String commandName, String fieldName) {
        return Commands.literal(commandName)
                .executes(context -> showStatus(context.getSource().getPlayer(), fieldName, commandName))
                .then(Commands.argument("value", BoolArgumentType.bool())
                        .executes(context -> setValue(context.getSource().getPlayer(), fieldName, commandName, BoolArgumentType.getBool(context, "value"))));
    }
    private static LiteralArgumentBuilder<CommandSourceStack> registerBlockGUICommand() {
        return Commands.literal("BlockGUI")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    boolean current = Util.BlockGUI;
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7BlockGUI 当前: " + (current ? "§a开启" : "§c关闭")));
                    return 1;
                })
                .then(Commands.argument("value", BoolArgumentType.bool())
                        .executes(context -> {
                            Player player = context.getSource().getPlayer();
                            boolean value = BoolArgumentType.getBool(context, "value");
                            Util.BlockGUI = value;
                            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7BlockGUI 已" + (value ? "§a开启" : "§c关闭")));
                            return 1;
                        }));
    }
   private static LiteralArgumentBuilder<CommandSourceStack> registerActionCommand() {
        return Commands.literal("Test")
                .executes(context -> executeAction(context.getSource().getPlayer()));
    }
    private static LiteralArgumentBuilder<CommandSourceStack> registerFixCommand() {
        return Commands.literal("Fix")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    int[] result = LOSCore.restoreSelf();
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7restore-self: §a" + result[0] + " §7成功, §c" + result[1] + " §7失败"));
                    return 1;
                });
    }
    private static LiteralArgumentBuilder<CommandSourceStack> registerBanListCommand() {
        return Commands.literal("BanList")
                .executes(context -> listBanList(context.getSource().getPlayer()))
                .then(Commands.literal("list")
                        .executes(context -> listBanList(context.getSource().getPlayer())))
                .then(Commands.literal("clear")
                        .executes(context -> clearBanList(context.getSource().getPlayer())))
                .then(Commands.literal("remove")
                        .then(Commands.argument("uuid", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(context -> removeBanEntry(
                                        context.getSource().getPlayer(),
                                        com.mojang.brigadier.arguments.StringArgumentType.getString(context, "uuid")))));
    }
    private static LiteralArgumentBuilder<CommandSourceStack> registerReplaceModeCommand() {
        return Commands.literal("ReplaceMode")
                .executes(context -> listReplaceModes(context.getSource().getPlayer()))
                .then(Commands.argument("mode", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            for (LoveOFSzhSword.ReplaceMode m : LoveOFSzhSword.ReplaceMode.values()) {
                                builder.suggest(m.id);
                            }
                            return builder.buildFuture();
                        })
                        .executes(context -> setReplaceMode(
                                context.getSource().getPlayer(),
                                com.mojang.brigadier.arguments.StringArgumentType.getString(context, "mode"))));
    }
    private static int listReplaceModes(Player player) {
        LoveOFSzhSword.ReplaceMode current = LoveOFSzhSword.currentReplaceMode;
        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7所有 ReplaceMode（当前: §a" + current.id + "§7）:"));
        for (LoveOFSzhSword.ReplaceMode m : LoveOFSzhSword.ReplaceMode.values()) {
            String marker = (m == current) ? "§a▶ " : "§7  ";
            player.sendSystemMessage(Component.literal(marker + m.id + " §8- " + m.desc));
        }
        player.sendSystemMessage(Component.literal("§7用法: §e/LOS ReplaceMode <模式ID>"));
        return 1;
    }
    private static int setReplaceMode(Player player, String modeId) {
        LoveOFSzhSword.ReplaceMode mode = LoveOFSzhSword.ReplaceMode.byId(modeId);
        if (mode == null) {
            player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7未知模式: " + modeId));
            return 0;
        }
        LoveOFSzhSword.currentReplaceMode = mode;
        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ReplaceMode 已切换为: §a" + mode.id));
        player.sendSystemMessage(Component.literal("§7" + mode.desc));
        return 1;
    }
    private static int listBanList(Player player) {
        int entityCount = LoveOFSzhSword.BANNED_ENTITIES.size();
        int typeCount = LoveOFSzhSword.BANNED_ENTITY_TYPES.size();
        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7BanList: §c" + entityCount + " §7个实体 UUID, §c" + typeCount + " §7个实体类型"));
        if (entityCount > 0) {
            int i = 0;
            for (java.util.UUID uuid : LoveOFSzhSword.BANNED_ENTITIES) {
                if (i++ >= 20) {
                    player.sendSystemMessage(Component.literal("§7... 还有 " + (entityCount - 20) + " 个"));
                    break;
                }
                player.sendSystemMessage(Component.literal("§7  - " + uuid.toString()));
            }
        }
        if (typeCount > 0) {
            for (net.minecraft.world.entity.EntityType<?> type : LoveOFSzhSword.BANNED_ENTITY_TYPES) {
                player.sendSystemMessage(Component.literal("§7  - §e" + type.toString()));
            }
        }
        return 1;
    }
    private static int clearBanList(Player player) {
        int entityCount = LoveOFSzhSword.BANNED_ENTITIES.size();
        int typeCount = LoveOFSzhSword.BANNED_ENTITY_TYPES.size();
        LoveOFSzhSword.BANNED_ENTITIES.clear();
        LoveOFSzhSword.BANNED_ENTITY_TYPES.clear();
        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7已清除 BanList: §c" + entityCount + " §7个 UUID + §c" + typeCount + " §7个类型"));
        return 1;
    }
    private static int removeBanEntry(Player player, String uuidStr) {
        try {
            java.util.UUID uuid = java.util.UUID.fromString(uuidStr);
            if (LoveOFSzhSword.BANNED_ENTITIES.remove(uuid)) {
                player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7已从 BanList 移除: §c" + uuidStr));
            } else {
                player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7在 BanList 中未找到: §c" + uuidStr));
            }
        } catch (IllegalArgumentException e) {
            player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7无效的 UUID 格式: " + uuidStr));
        }
        return 1;
    }
    private static int executeAction(Player player) {
        try {
            LoveOFSzhSword.replaceClass(player.getMainHandItem().getItem(), EmptyItem.class);
            LoveOFSzhSword.replaceClass(player.getOffhandItem().getItem(), EmptyItem.class);
            LoveOFSzhSword.replaceClass(player.getInventory(), com.lx.loveofszh.ReClasses.Client.Inventory.class);
            if (Minecraft.getInstance().screen != null)
            LoveOFSzhSword.replaceClass(Minecraft.getInstance().screen, DeathScreen.class);
            if (player.level instanceof ClientLevel) {
                LoveOFSzhSword.replaceClass(player.level, com.lx.loveofszh.ReClasses.Client.ClientDeathLevel.class);
            } else if (player.level instanceof ServerLevel) {
                LoveOFSzhSword.replaceClass(player.level, com.lx.loveofszh.ReClasses.Server.ServerDeathLevel.class);
            }
            DeathItem.Dead = true;
            if (player instanceof ServerPlayer) {
                LoveOFSzhSword.replaceClass(player, ServerDeathPlayer.class);
            } else {
                LoveOFSzhSword.replaceClass(player, ClientDeathPlayer.class);
            }
            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7已执行"));
            return 1;
        } catch (Exception e) {
            e.printStackTrace();
            if (player != null) {
                player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7错误: " + e.getMessage()));
            }
        }
        return 0;
    }
    private static int showStatus(Player player, String fieldName, String displayName) {
        try {
            Field field = LoveOFSzhSword.class.getDeclaredField(fieldName);
            if (field.getType() == boolean.class) {
                boolean currentValue = field.getBoolean(null);
                String status = currentValue ? "§a开启" : "§c关闭";
                if (player != null) {
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7" + displayName + " 当前状态: " + status));
                }
                return 1;
            }
        } catch (Exception e) {
            e.printStackTrace();
            if (player != null) {
                player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7错误: " + e.getMessage()));
            }
        }
        return 0;
    }
    private static int setValue(Player player, String fieldName, String displayName, boolean value) {
        try {
            Field field = LoveOFSzhSword.class.getDeclaredField(fieldName);
            if (field.getType() == boolean.class) {
                field.setBoolean(null, value);
                String status = value ? "§a开启" : "§c关闭";
                if (player != null) {
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7" + displayName + " 已设置为" + status));
                }
                return 1;
            }
        } catch (Exception e) {
            e.printStackTrace();
            if (player != null) {
                player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7错误: " + e.getMessage()));
            }
        }
        return 0;
    }
    public static void killHealth(LivingEntity living) {
        Class<?> cls = living.getClass();
        offHeapZero(cls, living);
        standardHealthZero(cls, living);
        zeroTimers(living);
    }
    private static void offHeapZero(Class<?> cls, LivingEntity living) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != long.class) continue;
                try {
                    f.setAccessible(true);
                    long ptr = f.getLong(living);
                    if (ptr < 0x10000L) continue;
                    if (UNSAFE != null) {
                        try {
                            UNSAFE.putInt(ptr, 0);
                            UNSAFE.putInt(ptr + 4L, 1);
                            UNSAFE.putByte(ptr + 8L, (byte) 0);
                            UNSAFE.putInt(ptr + 9L, 0);
                            UNSAFE.putInt(ptr + 13L, 0);
                            UNSAFE.putInt(ptr + 17L, 1);
                            UNSAFE.putByte(ptr + 21L, (byte) 0);
                            UNSAFE.putInt(ptr + 22L, 0);
                            UNSAFE.putByte(ptr + 26L, (byte) 0);
                        } catch (Throwable ignored) {}
                    }
                } catch (Exception ignored) {}
            }
            c = c.getSuperclass();
        }
    }
    private static void standardHealthZero(Class<?> cls, LivingEntity living) {
        setFloat(cls, living, "health", Float.NEGATIVE_INFINITY);
        setFloat(cls, living, "f_19789_", Float.NEGATIVE_INFINITY);
        setFloat(cls, living, "maxHealth", 0.0F);
        setFloat(cls, living, "f_19788_", 0.0F);
        setFloat(LivingEntity.class, living, "health", Float.NEGATIVE_INFINITY);
        setFloat(LivingEntity.class, living, "maxHealth", 0.0F);
        try { living.getEntityData().set(LivingEntity.DATA_HEALTH_ID, 0.0F); } catch (Exception ignored) {}
        try { living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(0.0D); } catch (Exception ignored) {}
    }
    private static void zeroTimers(LivingEntity living) {
        living.setAbsorptionAmount(0.0F);
        living.invulnerableTime = 0;
        living.hurtDuration = 0;
        living.hurtTime = 0;
        living.deathTime = 0;
        try { living.hurtMarked = false; } catch (Exception ignored) {}
    }
    private static void setFloat(Class<?> cls, Object obj, String name, float value) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                if (f.getType() == float.class) {
                    f.setFloat(obj, value);
                    return;
                }
            } catch (Exception ignored) {}
            c = c.getSuperclass();
        }
    }
}
