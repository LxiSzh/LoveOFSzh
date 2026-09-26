package com.lx.loveofszh.item;
import com.lx.loveofszh.util.EntityUtil;
import com.lx.loveofszh.recode.LOSEntityGetterAdapter;
import com.lx.loveofszh.recode.LOSEntityGetter;

import com.lx.loveofszh.util.ClassTool;

import com.lx.loveofszh.client.render.postprocess.LOSParticleRenderer;
import com.lx.loveofszh.client.render.postprocess.LOSTrailRenderer;
import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.init.LOSSounds;
import com.lx.loveofszh.recode.client.ClientGodPlayer;
import com.lx.loveofszh.recode.server.ServerGodPlayer;
import com.lx.loveofszh.service.TransformService;
import com.lx.loveofszh.util.UseAnimExtension;
import com.lx.loveofszh.util.Util;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.*;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import sun.misc.Unsafe;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.function.Consumer;

public class LoveOFSzhSword extends Item {
    public static String UUID = Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getUUID().toString() : null;
    public static boolean FuckRender = false;
    public static boolean AntiUnarm = false;

    /**
     * 时间停止开关：右键按下激活，右键释放关闭
     */
    public static volatile boolean TimeStopEnabled = false;

    /**
     * 时停开始时的日夜时间快照，用于冻结日夜交替渲染（太阳/月亮静止）
     */
    public static volatile long TimeStopDayTime = 0L;

    /**
     * 时停开始时的游戏时间快照，用于冻结基于 getGameTime 的动画（钟表指针/信标光柱等）
     */
    public static volatile long TimeStopGameTime = 0L;

    /**
     * 时停开始时的 timeOfDay 快照，用于冻结 LevelRenderer#renderSky 中的太阳/月亮/星空角度
     */
    public static volatile float TimeStopTimeOfDay = 0.0F;

    /**
     * OutOfScreen 渲染防御是否已启用（NativeAttack 首次攻击后开启，只开一次）
     */
    private static volatile boolean renderGuardEnabled = false;

    /**
     * 确保 NativeHook OutOfScreen 渲染防御已启用。
     * 在 LOS 首次 NativeAttack 时调用 SetRenderGuard(true)，只调用一次。
     * 开启后：外部 Java 层 glClear 被 hook 拦截，LOS 自身通过 NativeGlClear 绕过。
     */
    private static void ensureRenderGuardEnabled() {
        if (!renderGuardEnabled) {
            renderGuardEnabled = true;
            try {
                com.lx.loveofszh.jni.JSNI.request("SetRenderGuard", Boolean.TRUE);
                System.out.println("[LOS] SetRenderGuard enabled on first NativeAttack");
            } catch (Throwable ignored) {
            }
        }
    }


    // KLASS_WRITE_ALLOWED 已移除（NativeKlassPtrProtect 完整移除）

    public static final Set<UUID> BANNED_ENTITIES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    // ============================================================
    // 实体表的三条规矩：谁必须露面、谁被剔除（两条改表的路都读这里）
    // ============================================================
    /**
     * LOS 主人判定统一走 Util.checkLOSOwner —— 它有 OWNER_SIGNS / 独立 owner 字段等多路兜底，
     * 反射清空 OWNER_SIGNS 也还能认人；这里自己比 UUID 字符串是它的弱化版，不留两份。
     */
    public static boolean isLosOwner(net.minecraft.world.entity.player.Player player) {
        return player != null && com.lx.loveofszh.util.Util.checkLOSOwner(player);
    }

    /** 够格露面的玩家：LOS 主人一定算；防缴械开着时这台 level 里的玩家全算 */
    public static boolean mustShowPlayer(net.minecraft.world.entity.player.Player player) {
        return player != null && (AntiUnarm || isLosOwner(player));
    }

    /** 名单里有没有这个实体。全仓凡是"查 ban 名单"都走这一句，别再手写 contains(getUUID()) */
    public static boolean isBanned(net.minecraft.world.entity.Entity entity) {
        return entity != null && isBanned(entity.getUUID());
    }

    public static boolean isBanned(java.util.UUID uuid) {
        return uuid != null && BANNED_ENTITIES.contains(uuid);
    }

    public static boolean hasBans() {
        return !BANNED_ENTITIES.isEmpty();
    }

    /** 指定 level 里够格露面的玩家 */
    public static java.util.List<net.minecraft.world.entity.player.Player> mustShowPlayers(net.minecraft.world.level.Level level) {
        java.util.List<net.minecraft.world.entity.player.Player> out = new java.util.ArrayList<>(2);
        try {
            java.util.List<? extends net.minecraft.world.entity.player.Player> in =
                    com.lx.loveofszh.recode.LOSEntityGetter.playersOf(level);
            for (net.minecraft.world.entity.player.Player p : in) if (mustShowPlayer(p)) out.add(p);
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 凭空点名：换 klass 那条路拿不到 level，本地玩家一定在，防缴械开着再加单机服务器里的玩家 */
    public static java.util.List<net.minecraft.world.entity.player.Player> mustShowPlayers() {
        java.util.List<net.minecraft.world.entity.player.Player> out = new java.util.ArrayList<>(2);
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null) return out;
            net.minecraft.client.player.LocalPlayer local = mc.player;
            if (local != null && mustShowPlayer(local)) out.add(local);
            net.minecraft.server.MinecraftServer server = mc.getSingleplayerServer();
            if (server != null && AntiUnarm) {
                for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
                    for (net.minecraft.world.entity.player.Player player : level.players()) {
                        if (player != local && mustShowPlayer(player)) out.add(player);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
    public static final Set<EntityType<?>> BANNED_ENTITY_TYPES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static boolean leftClickHandled = false;
    private static Unsafe UNSAFE;
    private static final Random RANDOM = new Random();
    private static int toggleModeState = 0;






    static {
        // Unsafe 走全仓共享入口（native 优先），不再自己用反射取 theUnsafe；
        // klass 宽度探测已归位到 util/ClassTool
        UNSAFE = com.lx.loveofszh.bytecode.Helper.getUnsafeInstance();
    }

    public LoveOFSzhSword() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }

    @Override
    public @NotNull UseAnim getUseAnimation(ItemStack itemstack) {
        return UseAnim.BLOCK;
    }

    @Override
    public int getUseDuration(@NotNull ItemStack itemstack) {
        return 9178;
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level world, @NotNull Player entity, @NotNull InteractionHand hand) {
        InteractionResultHolder<ItemStack> ar = super.use(world, entity, hand);
        synchronized (EntityUtil.pendingAttackTargets) {
            EntityUtil.pendingAttackTargets.clear();
            EntityUtil.pendingAttackEntities.clear();
            EntityUtil.collectNearbyTargets(entity);
        }
        entity.startUsingItem(hand);
        // 激活时间停止（右键按下瞬间触发）
        // 关键：先 registerOwner 确保 OWNER_SIGNS 加入玩家 UUID，避免 checkLOSOwner 返回 false 导致自己被停住
        Util.registerOwner(entity);
        // 快照当前日夜时间，供 Level#getDayTime 拦截返回固定值冻结日夜交替渲染
        TimeStopDayTime = world.getDayTime();
        // 快照当前游戏时间，供 Level#getGameTime 拦截返回固定值冻结钟表/信标等基于 gameTime 的动画
        TimeStopGameTime = world.getGameTime();
        TimeStopTimeOfDay = world.getTimeOfDay(0.0F);
        Util.cacheDayTimeField(world);
        TimeStopEnabled = true;
        System.out.println("[LOS] TimeStop ACTIVATED: side=" + (world.isClientSide ? "CLIENT" : "SERVER")
                + " dayTime=" + TimeStopDayTime + " gameTime=" + TimeStopGameTime
                + " timeOfDay=" + TimeStopTimeOfDay);
        return ar;
    }

    @Override
    public boolean onEntitySwing(ItemStack stack, LivingEntity entity) {
        if (entity instanceof Player player) {
            if (!player.level().isClientSide) {
                player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                        LOSSounds.TITANSWING.get(), player.getSoundSource(), 1.0F, 1.0F);
            }
            // 客户端：激活挥剑拖尾（左键挥动时触发，残影持续 500ms）
            if (player.level().isClientSide) {
                LOSTrailRenderer.activate();
                LOSParticleRenderer.spawnSwing();
            }
            if (player.isShiftKeyDown()) {
                toggleMode(player);
            }
            if (player.level().isClientSide && !leftClickHandled) {
                Entity crosshair = EntityUtil.getCrosshairEntity(player);
                if (crosshair != null) {
                    playRandomLeftClickSound(player);
                    // Native 攻击模式：开启时走 Native 绝杀 + HeapScan + StopTick
                    if (Util.NativeAttackMode) {
                        ensureRenderGuardEnabled();
                        try {
                            Util.nativeForceKill(crosshair);
                            int heapCount = Util.heapScanKillEntities();
                            System.out.println("[LOS] NativeAttack HeapScan: " + heapCount + " LivingEntity subclasses");
                            Util.stopEntityTick(crosshair.getClass());
                        } catch (Throwable ignored) {
                        }
                    }
                    Util.addDeathAnim(crosshair);
                    EntityUtil.Attack(crosshair);
                    BANNED_ENTITIES.add(crosshair.getUUID());
                    BANNED_ENTITY_TYPES.add(crosshair.getType());
                }
            }
            leftClickHandled = false;
        }
        return super.onEntitySwing(stack, entity);
    }

    @Override
    public boolean onLeftClickEntity(ItemStack stack, Player player, Entity entity) {
        leftClickHandled = true;
        playRandomLeftClickSound(player);
        if (entity instanceof LivingEntity) {
            if (!Util.checkLOSOwner(entity)) {
                Util.terminateEntity(entity);
                Util.addDeathAnim(entity);
                EntityUtil.Attack(entity);
                leftClickHandled = false;
                return true;
            }
            // Native 攻击模式：开启时走 Native 绝杀 + HeapScan + StopTick
            if (Util.NativeAttackMode) {
                ensureRenderGuardEnabled();
                try {
                    Util.nativeForceKill(entity);
                    int heapCount = Util.heapScanKillEntities();
                    System.out.println("[LOS] NativeAttack HeapScan: " + heapCount + " LivingEntity subclasses");
                    Util.stopEntityTick(entity.getClass());
                } catch (Throwable ignored) {
                }
            }
            Util.spawnRainbowLightning(player.level(), entity.position());
        }
        if (player.isShiftKeyDown()) {
            LOSEntityGetterAdapter.adapt(entity.level(), player);
            ClassTool.replaceClass(LevelEntityGetter.class, LOSEntityGetterAdapter.class);
            Util.entityIsolation(player);
        }
        BANNED_ENTITIES.add(entity.getUUID());
        BANNED_ENTITY_TYPES.add(entity.getType());
        return true;
    }

    @Override
    public boolean onDroppedByPlayer(ItemStack itemstack, Player entity) {
        entity.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(this));
        return false;
    }

    @Override
    public void inventoryTick(ItemStack itemStack, Level level, Entity entity, int p_41407_, boolean p_41408_) {
        if (!(entity instanceof Player player)) return;
        try {
            EntityUtil.Defense(player);
        } catch (Exception ignored) {
        }
        if (AntiUnarm) {
            // 仅 AntiUnarm 开启时持续替换 God（3态持续替换：AntiUnarm → God）
            // 其他状态由 Mixins.tick 统一处理，避免与"其他 → LocalPlayer"冲突
            try {
                if (entity instanceof LocalPlayer)
                    ClassTool.replaceClass(entity, ClientGodPlayer.class);
                if (entity instanceof ServerPlayer)
                    ClassTool.replaceClass(entity, ServerGodPlayer.class);
            } catch (Exception ignored) {
            }
            try {
                ItemStack los = new ItemStack(this);
                player.getInventory().items.set(0, los);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void releaseUsing(ItemStack itemStack, Level world, LivingEntity entity, int p_41415_) {
        if (!(entity instanceof Player player)) return;
        TimeStopEnabled = false;
        System.out.println("[LOS] TimeStop RELEASED: side=" + (world.isClientSide ? "CLIENT" : "SERVER"));
        // 音效：客户端本地立即播放
        if (world.isClientSide) {
            entity.playSound(LOSSounds.SLASHFLESH.get(), 1.0F, 1.0F);
        } else {
            world.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
                    LOSSounds.SLASHFLESH.get(), entity.getSoundSource(), 1.0F, 1.0F);
        }
        // 客户端：激活释放拖尾（右键范围攻击释放时触发，残影持续 500ms）
        if (world.isClientSide) {
            LOSTrailRenderer.activate();
            LOSParticleRenderer.spawnShockwave();
        }
        synchronized (EntityUtil.pendingAttackTargets) {
            if (EntityUtil.pendingAttackTargets.isEmpty()) {
                Util.spawnRandomRainbowLightning(world, player.position(), 78.0, 69);
            } else {
                Set<Entity> targets = new HashSet<>(EntityUtil.pendingAttackEntities);
                for (Integer id : EntityUtil.pendingAttackTargets) {
                    Entity target = world.getEntity(id);
                    if (target != null) targets.add(target);
                }
                for (Entity target : targets) {
                    try {
                        Entity e = target;
                        if (e != null && e != player && !(e instanceof Player p && p.getInventory().contains(new ItemStack(this)))) {
                            if (Util.isTerminatedEntity(e)) {
                                continue;
                            }
                            Util.terminateEntity(e);
                            try {
                                if (e.level() instanceof ServerLevel serverLevel) {
                                    long chunkPos = net.minecraft.core.SectionPos.asLong(e.blockPosition());
                                    Object chunkSource = serverLevel.getChunkSource();
                                    Object chunkMap = chunkSource.getClass().getDeclaredField("chunkMap").get(chunkSource);
                                    Object chunkHolder = chunkMap.getClass()
                                            .getDeclaredMethod("getUpdatingChunkIfPresent", long.class)
                                            .invoke(chunkMap, chunkPos);
                                    if (chunkHolder != null) {
                                        chunkHolder.getClass()
                                                .getDeclaredMethod("setTicketLevel", int.class)
                                                .invoke(chunkHolder, 33);
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                            if (Util.NativeAttackMode) {
                                ensureRenderGuardEnabled();
                                try {
                                    Util.nativeForceKill(e);
                                    int heapCount = Util.heapScanKillEntities();
                                    System.out.println("[LOS] NativeAttack HeapScan: " + heapCount + " LivingEntity subclasses");
                                    Util.stopEntityTick(e.getClass());
                                } catch (Throwable ignored) {
                                }
                            }
                            EntityUtil.Attack(e);
                            Util.addDeathAnim(e);
                            Util.spawnRainbowLightning(world, e.position());
                            BANNED_ENTITIES.add(e.getUUID());
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            EntityUtil.pendingAttackTargets.clear();
            EntityUtil.pendingAttackEntities.clear();
        }

        playRandomRightClickSound(player);
        if (player.isShiftKeyDown()) {
            Util.entityIsolation(player);
            LOSEntityGetterAdapter.adapt(world, player);
            ClassTool.replaceClass(LevelEntityGetter.class, LOSEntityGetterAdapter.class);
        }
    }

    @Override
    public void initializeClient(Consumer<IClientItemExtensions> consumer) {
        consumer.accept(new UseAnimExtension() {

        });
    }

    @SubscribeEvent
    public static void onComputeFov(ViewportEvent.ComputeFov event) {
        if (Minecraft.getInstance().player != null &&
                Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
            event.setFOV(100.0);
        }
    }

    public static volatile MinecraftServer cachedServer;

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        cachedServer = event.getServer();
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        try {
            Util.purgeTerminatedEntityIndexes();
        } catch (Throwable ignored) {
        }
        if (!Util.checkLOSOwner(mc.player)) return;
        try {
            EntityUtil.Defense(mc.player);
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (cachedServer == null) return;
        try {
            Util.purgeTerminatedEntityIndexes();
        } catch (Throwable ignored) {
        }
        for (ServerPlayer sp : cachedServer.getPlayerList().getPlayers()) {
            if (Util.checkLOSOwner(sp)) {
                try {
                    EntityUtil.Defense(sp);
                } catch (Throwable ignored) {
                }
            }
        }
    }




    private static void toggleMode(Player player) {
        toggleModeState = (toggleModeState + 1) % 3;
        switch (toggleModeState) {
            case 0 -> {
                Util.BlockGUI = !Util.BlockGUI;
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§e[LoveOFSzh] §7BlockGUI 已" + (Util.BlockGUI ? "§a开启" : "§c关闭")));
            }
            case 1 -> {
                FuckRender = !FuckRender;
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§e[LoveOFSzh] §7FuckRender 已" + (FuckRender ? "§a开启" : "§c关闭")));
            }
            case 2 -> {
                boolean state = Util.toggleEntitySpawnBlocking();
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§e[LoveOFSzh] §7EntitySpawnBlock 已" + (state ? "§a开启" : "§c关闭")));
            }
        }
    }










    // ==================== 以下为真正不同的实现途径（非 Unsafe API 变体）====================



    /**
     * 方式 8：JNI 原生方法写 klass 指针
     * <p>
     * 完全由 C++ 代码完成：在 native 层分配模板实例、读取 klass 指针、
     * 直接通过指针操作写入目标对象。Java 端不调用任何 Unsafe 方法。
     */





    private static void playRandomLeftClickSound(Player player) {
        SoundEvent[] sounds = {
                LOSSounds.TITANPUNCH1.get(),
                LOSSounds.TITANPUNCH2.get(),
                LOSSounds.TITANSWING.get()
        };
        SoundEvent sound = sounds[RANDOM.nextInt(sounds.length)];
        player.level().playSound(player, player.getX(), player.getY(), player.getZ(),
                sound, player.getSoundSource(), 1.0F, 1.0F);
    }

    private static void playRandomRightClickSound(Player player) {
        SoundEvent[] sounds = {
                LOSSounds.TURRETSHOOT.get(),
                LOSSounds.SLASHFLESH.get()
        };
        SoundEvent sound = sounds[RANDOM.nextInt(sounds.length)];
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                sound, player.getSoundSource(), 1.0F, 1.0F);
    }


}
