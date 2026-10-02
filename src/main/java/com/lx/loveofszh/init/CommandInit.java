package com.lx.loveofszh.init;

import com.lx.loveofszh.core.RestoreService;
import com.lx.loveofszh.jni.LOSNative;
import com.lx.loveofszh.client.LOSClient;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.client.render.cosmic.EntityModelSwapper;
import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.core.MixinProReapply;
import com.lx.loveofszh.item.DeathItem;
import com.lx.loveofszh.item.EmptyItem;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.util.ClassTool;
import com.lx.loveofszh.util.EntityUtil;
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
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.server.ServerLifecycleHooks;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import com.lx.loveofszh.service.LOSTrace;

public class CommandInit {
    private static final Unsafe UNSAFE = Helper.getUnsafeInstance();
    private static volatile boolean commandsRegistered = false;

    private static final String[] REPLACE_MODE_NAMES = {
            "Unsafe putIntVolatile",  // 0
            "Unsafe copyMemory",      // 1
            "Unsafe CAS",             // 2
            "Unsafe putLong",         // 3
            "Unsafe putInt",          // 4
            "VarHandle",              // 5
            "MemorySegment",          // 6
            "JNI native"              // 7
    };

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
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

    public static void registerCommandsIfNeeded() {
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

    public static void killHealth(LivingEntity living) {
        Class<?> cls = living.getClass();
        offHeapZero(cls, living);
        standardHealthZero(cls, living);
        zeroTimers(living);
    }

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> mainCommand = Commands.literal("LOS")
                .requires(CommandSourceStack::isPlayer)
                .executes(context -> {
                    context.getSource().sendSuccess(() -> Component.literal("§e[LoveOFSzh] §7使用 /LOS <FuckRender|AntiUnarm|BlockGUI|Test|Fix|ReplaceMode|BanList|NativeAttack|ReapplyMixin|DisableWindow|ModelModify|FakeBlood> 来切换功能"), false);
                    return 1;
                });

        mainCommand.then(registerBooleanCommand("FuckRender", "FuckRender"));
        mainCommand.then(registerBooleanCommand("AntiUnarm", "AntiUnarm"));
        mainCommand.then(registerBlockGUICommand());
        mainCommand.then(registerActionCommand());
        mainCommand.then(registerFixCommand());
        mainCommand.then(registerReplaceModeCommand());
        mainCommand.then(registerBanListCommand());
        mainCommand.then(registerNativeAttackCommand());
        mainCommand.then(registerReapplyMixinCommand());
        mainCommand.then(registerProbeJvmUnlockCommand());
        mainCommand.then(registerUnlockJvmtiCommand());
        mainCommand.then(registerDisableWindowCommand());
        mainCommand.then(registerModelModifyCommand());
        mainCommand.then(registerFakeBloodCommand());
        mainCommand.then(registerAntiCommand());

        dispatcher.register(mainCommand);
    }

    private static LiteralArgumentBuilder<CommandSourceStack> registerBooleanCommand(String commandName, String fieldName) {
        return Commands.literal(commandName)
                .executes(context -> showStatus(context.getSource().getPlayer(), fieldName, commandName))
                .then(Commands.argument("value", BoolArgumentType.bool())
                        .executes(context -> setValue(context.getSource().getPlayer(), fieldName, commandName, BoolArgumentType.getBool(context, "value"))));
    }

    /**
     * /LOS Anti <Unsafe|Reflect|MethodHandle> — 手动触发一次对应 Anti 操作（重新注入）。
     */
    private static LiteralArgumentBuilder<CommandSourceStack> registerAntiCommand() {
        return Commands.literal("Anti")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    if (player != null) {
                        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7用法: /LOS Anti <Unsafe|Reflect|MethodHandle>"));
                    }
                    return 1;
                })
                .then(Commands.literal("Unsafe")
                        .executes(context -> triggerAnti(context.getSource().getPlayer(), "Unsafe")))
                .then(Commands.literal("Reflect")
                        .executes(context -> triggerAnti(context.getSource().getPlayer(), "Reflect")))
                .then(Commands.literal("MethodHandle")
                        .executes(context -> triggerAnti(context.getSource().getPlayer(), "MethodHandle")));
    }

    private static int triggerAnti(Player player, String which) {
        boolean ok;
        switch (which) {
            case "Unsafe":
                ok = com.lx.loveofszh.core.AntiInjector.triggerAntiUnsafe();
                break;
            case "Reflect":
                ok = com.lx.loveofszh.core.AntiInjector.triggerAntiReflect();
                break;
            case "MethodHandle":
                ok = com.lx.loveofszh.core.AntiInjector.triggerAntiMethodHandle();
                break;
            default:
                ok = false;
                break;
        }
        if (player != null) {
            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7Anti " + which + " 已触发"
                    + (ok ? "§a完成" : "§c失败")));
        }
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> registerBlockGUICommand() {
        return Commands.literal("BlockGUI")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    boolean current = LOSClient.BlockGUI;
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7BlockGUI 当前: " + (current ? "§a开启" : "§c关闭")));
                    return 1;
                })
                .then(Commands.argument("value", BoolArgumentType.bool())
                        .executes(context -> {
                            Player player = context.getSource().getPlayer();
                            boolean value = BoolArgumentType.getBool(context, "value");
                            LOSClient.BlockGUI = value;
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
                    // 使用 LOSCore.restoreSelf() — 直接以 JAR 原始字节 RedefineClass
                    // 不经过 LOSCore.loadClass() 的运行时变换
                    int[] result = RestoreService.restoreSelf();
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7restore-self: §a" + result[0] + " §7成功, §c" + result[1] + " §7失败"));
                    return 1;
                });
    }

    private static LiteralArgumentBuilder<CommandSourceStack> registerReplaceModeCommand() {
        return Commands.literal("ReplaceMode")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    int mode = ClassTool.replaceMode;
                    String name = (mode >= 0 && mode < REPLACE_MODE_NAMES.length) ? REPLACE_MODE_NAMES[mode] : "未知";
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7当前替换模式: §a" + mode + " §7(" + name + ")"));
                    player.sendSystemMessage(Component.literal("§7可用模式: 0-7 (0=UnsafeVolatile,1=copyMemory,2=CAS,3=putLong,4=putInt,5=VarHandle,6=MemorySegment,7=Native)"));
                    return 1;
                })
                .then(Commands.argument("mode", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 7))
                        .executes(context -> {
                            Player player = context.getSource().getPlayer();
                            int mode = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "mode");
                            ClassTool.replaceMode = mode;
                            String name = REPLACE_MODE_NAMES[mode];
                            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7替换模式已切换为: §a" + mode + " §7(" + name + ")"));
                            return 1;
                        }));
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

    /**
     * /LOS FakeBlood [true|false] — 玩家红心无条件渲染为 0 血（死亡即视感,只改显示）
     */
    private static LiteralArgumentBuilder<CommandSourceStack> registerFakeBloodCommand() {
        return Commands.literal("FakeBlood")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7FakeBlood 当前: "
                            + (LOSClient.FakeBlood ? "§a开启" : "§c关闭")
                            + " §7(红心无条件显示为空)"));
                    return 1;
                })
                .then(Commands.argument("value", BoolArgumentType.bool())
                        .executes(context -> {
                            Player player = context.getSource().getPlayer();
                            boolean value = BoolArgumentType.getBool(context, "value");
                            LOSClient.FakeBlood = value;
                            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7FakeBlood 已"
                                    + (value ? "§a开启" : "§c关闭")
                                    + " §7(真实血量不变,只有红心显示骗人)"));
                            return 1;
                        }));
    }

    /**
     * /LOS ModelModify — 把所有 Entity 的渲染模型替换为目标模型
     * /LOS ModelModify                              → 状态
     * /LOS ModelModify Model <pig|player|creeper|zombie|skeleton|villager|sheep|chicken|ender_dragon|off>
     * /LOS ModelModify Player <true|false>          → 是否连玩家一起变（默认不变）
     */
    private static LiteralArgumentBuilder<CommandSourceStack> registerModelModifyCommand() {
        return Commands.literal("ModelModify")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    String m = EntityModelSwapper.MODEL;
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ModelModify 当前模型: "
                            + (m == null ? "§c关闭" : "§a" + m)
                            + " §7| 玩家是否变: " + (EntityModelSwapper.INCLUDE_PLAYERS ? "§a是" : "§c否")
                            + " §7| Q弹: " + (EntityModelSwapper.BOUNCE ? "§a开" : "§c关")));
                    player.sendSystemMessage(Component.literal("§7用法: /LOS ModelModify Model <模型>  |  /LOS ModelModify Player <true|false>"));
                    player.sendSystemMessage(Component.literal("§7模型支持 tab 补全；也可输入任意实体注册 ID(如 minecraft:cow)"));
                    return 1;
                })
                .then(Commands.literal("Model")
                        .then(Commands.argument("name", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    for (String n : EntityModelSwapper.MODEL_NAMES) {
                                        builder.suggest(n);
                                    }
                                    return builder.suggest("off").buildFuture();
                                })
                                .executes(context -> {
                                    Player player = context.getSource().getPlayer();
                                    String name = com.mojang.brigadier.arguments.StringArgumentType.getString(context, "name");
                                    if (EntityModelSwapper.setModel(name)) {
                                        String m = EntityModelSwapper.MODEL;
                                        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ModelModify 模型: "
                                                + (m == null ? "§c已关闭" : "§a已切换为 " + m)));
                                    } else {
                                        player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7未知模型: " + name
                                                + " (候选可用 tab 补全,或输入实体注册 ID)"));
                                    }
                                    return 1;
                                })))
                .then(Commands.literal("Player")
                        .then(Commands.argument("value", BoolArgumentType.bool())
                                .executes(context -> {
                                    Player player = context.getSource().getPlayer();
                                    boolean value = BoolArgumentType.getBool(context, "value");
                                    EntityModelSwapper.INCLUDE_PLAYERS = value;
                                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ModelModify 玩家替换已"
                                            + (value ? "§a开启" : "§c关闭") + " §7(含你自己)"));
                                    return 1;
                                })))
                .then(Commands.literal("Bounce")
                        .then(Commands.argument("value", BoolArgumentType.bool())
                                .executes(context -> {
                                    Player player = context.getSource().getPlayer();
                                    boolean value = BoolArgumentType.getBool(context, "value");
                                    EntityModelSwapper.BOUNCE = value;
                                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ModelModify Q弹已"
                                            + (value ? "§a开启" : "§c关闭")
                                            + " §7(±100% 挤压拉伸,约0.78s一循环)"));
                                    return 1;
                                })));
    }

    /**
     * /LOS NativeAttack [bool|HeapScan|StopTick <class>] — Native 攻击模式开关 + 合并子功能
     */
    private static LiteralArgumentBuilder<CommandSourceStack> registerNativeAttackCommand() {
        return Commands.literal("NativeAttack")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    boolean current = LOSNative.NativeAttackMode;
                    int heapCount = EntityUtil.heapScanKillEntities();
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7NativeAttack 当前: " + (current ? "§a开启" : "§c关闭")
                            + " §7| HeapScan: §a" + heapCount + " §7个 LivingEntity 子类"));
                    return 1;
                })
                .then(Commands.argument("value", BoolArgumentType.bool())
                        .executes(context -> {
                            Player player = context.getSource().getPlayer();
                            boolean value = BoolArgumentType.getBool(context, "value");
                            LOSNative.setNativeAttackMode(value);
                            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7NativeAttack 已" + (value ? "§a开启" : "§c关闭")));
                            return 1;
                        }))
                .then(Commands.literal("HeapScan")
                        .executes(context -> {
                            Player player = context.getSource().getPlayer();
                            int count = EntityUtil.heapScanKillEntities();
                            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7HeapScan: 扫描到 §a" + count + " §7个 LivingEntity 子类"));
                            return 1;
                        }))
                .then(Commands.literal("StopTick")
                        .then(Commands.argument("className", com.mojang.brigadier.arguments.StringArgumentType.string())
                                .executes(context -> {
                                    Player player = context.getSource().getPlayer();
                                    String className = com.mojang.brigadier.arguments.StringArgumentType.getString(context, "className");
                                    try {
                                        Class<?> cls = Class.forName(className);
                                        int err = EntityUtil.stopEntityTick(cls);
                                        if (err == 0) {
                                            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7StopTick 成功: §a" + className));
                                        } else {
                                            player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7StopTick 失败: err=" + err + " (" + className + ")"));
                                        }
                                    } catch (ClassNotFoundException e) {
                                        player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7类未找到: " + className));
                                    }
                                    return 1;
                                })));
    }

    /**
     * /LOS ReapplyMixin — 异步触发选择性 ReapplyMixinPro，避免阻塞命令线程。
     */
    private static LiteralArgumentBuilder<CommandSourceStack> registerReapplyMixinCommand() {
        return Commands.literal("ReapplyMixin")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    if (!MixinProReapply.startReapplyMixinProAsync()) {
                        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ReapplyMixinPro 已在运行中"));
                        return 1;
                    }
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ReapplyMixinPro 已开始（后台选择性处理）"));
                    Thread reporter = new Thread(() -> {
                        try {
                            while (MixinProReapply.isReapplyMixinProRunning()) {
                                Thread.sleep(250L);
                            }
                            int count = MixinProReapply.getLastReapplyMixinProCount();
                            player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ReapplyMixinPro 完成: §a" + count + " §7个类已处理"));
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        } catch (Throwable t) {
                            player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7ReapplyMixinPro 异常: " + t.getMessage()));
                        }
                    }, "LOS-ReapplyMixin-Reporter");
                    reporter.setDaemon(true);
                    reporter.start();
                    return 1;
                });
    }

    /**
     * /LOS ProbeJvmUnlock — 只读探测 jvm.dll 中 VM_RedefineClasses 校验点（不 patch）。
     */
    private static LiteralArgumentBuilder<CommandSourceStack> registerProbeJvmUnlockCommand() {
        return Commands.literal("ProbeJvmUnlock")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7正在探测 JVMTI 校验点..."));
                    try {
                        Object result = JSNI.request("ProbeJvmUnlock");
                        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7ProbeJvmUnlock 完成: " + result));
                    } catch (Throwable t) {
                        player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7ProbeJvmUnlock 失败: " + t.getMessage()));
                    }
                    return 1;
                });
    }

    /**
     * /LOS UnlockJvmti [on|off] — 解除 jvm.dll 的 RedefineClasses schema 校验限制（单机自用，可回滚）。
     */
    private static LiteralArgumentBuilder<CommandSourceStack> registerUnlockJvmtiCommand() {
        return Commands.literal("UnlockJvmti")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    try {
                        Object result = JSNI.request("UnlockJvmti");
                        player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7UnlockJvmti: " + result));
                    } catch (Throwable t) {
                        player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7UnlockJvmti 失败: " + t.getMessage()));
                    }
                    return 1;
                })
                .then(Commands.literal("off")
                        .executes(context -> {
                            Player player = context.getSource().getPlayer();
                            try {
                                JSNI.request("RestoreJvmti");
                                player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7UnlockJvmti 已回滚"));
                            } catch (Throwable t) {
                                player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7回滚失败: " + t.getMessage()));
                            }
                            return 1;
                        }));
    }

    /**
     * /LOS DisableWindow [true|false] — 动态开关 Native disable-window 功能（阻止外部程序操纵窗口）
     */
    private static LiteralArgumentBuilder<CommandSourceStack> registerDisableWindowCommand() {
        return Commands.literal("DisableWindow")
                .executes(context -> {
                    Player player = context.getSource().getPlayer();
                    boolean current = LOSNative.DisableWindowEnabled;
                    player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7DisableWindow 当前: " + (current ? "§a开启" : "§c关闭")
                            + " §7(patch User32: EnableWindow/FillRect/SetWindowLongPtrW/A, 阻止外部程序操纵窗口)"));
                    return 1;
                })
                .then(Commands.argument("value", BoolArgumentType.bool())
                        .executes(context -> {
                            Player player = context.getSource().getPlayer();
                            boolean value = BoolArgumentType.getBool(context, "value");
                            try {
                                JSNI.request("SetDisableWindow", Boolean.valueOf(value));
                                LOSNative.DisableWindowEnabled = value;
                                player.sendSystemMessage(Component.literal("§e[LoveOFSzh] §7DisableWindow 已" + (value ? "§a开启" : "§c关闭")
                                        + (value ? " §7(外部窗口操作已拦截)" : " §7(外部窗口操作已放行)")));
                            } catch (Throwable t) {
                                player.sendSystemMessage(Component.literal("§c[LoveOFSzh] §7SetDisableWindow 失败: " + t.getMessage()));
                            }
                            return 1;
                        }));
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
            ClassTool.replaceClass(player.getMainHandItem().getItem(), EmptyItem.class);
            ClassTool.replaceClass(player.getOffhandItem().getItem(), EmptyItem.class);
            ClassTool.replaceClass(player.getInventory(), com.lx.loveofszh.recode.client.Inventory.class);
            if (Minecraft.getInstance().screen != null)
                ClassTool.replaceClass(Minecraft.getInstance().screen, DeathScreen.class);
            if (player.level instanceof ClientLevel) {
                ClassTool.replaceClass(player.level, com.lx.loveofszh.recode.client.ClientDeathLevel.class);
            } else if (player.level instanceof ServerLevel) {
                ClassTool.replaceClass(player.level, com.lx.loveofszh.recode.server.ServerDeathLevel.class);
            }
            DeathItem.Dead = true;
            DeathItem.enforceDeathPlayer(player);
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

    private static void offHeapZero(Class<?> cls, LivingEntity living) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            // 字段枚举/签名/读值 native 优先；写地址前先 isWritableAddress 校验
            for (String fn : com.lx.loveofszh.util.EntityUtil.enumFieldNames(c)) {
                if (!"J".equals(com.lx.loveofszh.util.EntityUtil.fieldSig(c, fn))) continue;
                try {
                    long ptr;
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        ptr = com.lx.loveofszh.jni.NativeUnsafe.getLongField(living, fn);
                    } else {
                        Field f = c.getDeclaredField(fn);
                        if (f.getType() != long.class) continue;
                        f.setAccessible(true);
                        ptr = f.getLong(living);
                    }
                    if (ptr < 0x10000L) continue;
                    if (UNSAFE != null) {
                        try {
                            // 地址合法性校验（两端 + 中间关键点），避免把盐/nonce/MAC 当指针写入
                            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()
                                    && (!com.lx.loveofszh.jni.NativeUnsafe.isWritableAddress(ptr)
                                    || !com.lx.loveofszh.jni.NativeUnsafe.isWritableAddress(ptr + 26L))) continue;
                            UNSAFE.putInt(ptr, 0);
                            UNSAFE.putInt(ptr + 4L, 1);
                            UNSAFE.putByte(ptr + 8L, (byte) 0);
                            UNSAFE.putInt(ptr + 9L, 0);
                            UNSAFE.putInt(ptr + 13L, 0);
                            UNSAFE.putInt(ptr + 17L, 1);
                            UNSAFE.putByte(ptr + 21L, (byte) 0);
                            UNSAFE.putInt(ptr + 22L, 0);
                            UNSAFE.putByte(ptr + 26L, (byte) 0);
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("CommandInit.offHeapZero", ignored);
                        }
                    }
                } catch (Exception ignored) {
                    LOSTrace.swallowed("CommandInit.offHeapZero", ignored);
                }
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
        try {
            living.getEntityData().set(LivingEntity.DATA_HEALTH_ID, 0.0F);
        } catch (Exception ignored) {
            LOSTrace.swallowed("CommandInit.standardHealthZero", ignored);
        }
        try {
            living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(0.0D);
        } catch (Exception ignored) {
            LOSTrace.swallowed("CommandInit.standardHealthZero", ignored);
        }
    }

    private static void zeroTimers(LivingEntity living) {
        living.setAbsorptionAmount(0.0F);
        living.invulnerableTime = 0;
        living.hurtDuration = 0;
        living.hurtTime = 0;
        living.deathTime = 0;
        try {
            living.hurtMarked = false;
        } catch (Exception ignored) {
            LOSTrace.swallowed("CommandInit.zeroTimers", ignored);
        }
    }

    private static void setFloat(Class<?> cls, Object obj, String name, float value) {
        // native 优先按名写 float（自动搜索类层次），反射兜底
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                com.lx.loveofszh.jni.NativeUnsafe.putFloatField(obj, name, value);
                return;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("CommandInit.setFloat", ignored);
            }
        }
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                if (f.getType() == float.class) {
                    f.setFloat(obj, value);
                    return;
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("CommandInit.setFloat", ignored);
            }
            c = c.getSuperclass();
        }
    }
}
