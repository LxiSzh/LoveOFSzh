package com.lx.loveofszh.item;
import com.lx.loveofszh.recode.LOSEntityGetterAdapter;
import com.lx.loveofszh.recode.LOSEntityGetter;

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

    /**
     * replaceClass 实现方式选择（0-7，默认 0）
     * 0=Unsafe putIntVolatile, 1=Unsafe copyMemory, 2=Unsafe CAS,
     * 3=Unsafe putLong, 4=Unsafe putInt, 5=VarHandle, 6=MemorySegment, 7=JNI native
     */
    public static int replaceMode = 0;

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

    private static final Set<Integer> pendingAttackTargets = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<Entity> pendingAttackEntities = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private static boolean leftClickHandled = false;
    private static Unsafe UNSAFE;
    private static final Random RANDOM = new Random();
    private static int toggleModeState = 0;

    /**
     * VarHandle 缓存（延迟初始化，可能不可用）
     */
    private static volatile VarHandle intBufferVarHandle = null;
    private static volatile boolean varHandleInitialized = false;
    /**
     * Buffer.address 字段（用于获取直接 ByteBuffer 的原生地址）
     */
    private static volatile Field bufferAddressField = null;

    /**
     * MemorySegment API 的反射缓存
     */
    private static volatile boolean msChecked = false;
    private static volatile boolean msAvailable = false;
    private static volatile java.lang.reflect.Method msOfNative;
    private static volatile java.lang.reflect.Method msSet;
    private static volatile Object msJavaInt;

    /**
     * klass 指针在对象头中的偏移量（HotSpot 固定为 8，mark word 之后）
     */
    private static final long KLASS_OFFSET = 8L;
    /**
     * 是否使用压缩 klass 指针（决定用 getInt 还是 getLong 读写）
     */
    private static final boolean USE_COMPRESSED_KLASS;

    public static boolean usesCompressedKlass() {
        return USE_COMPRESSED_KLASS;
    }

    /**
     * EntityType 字段在 Entity 中的偏移量（延迟检测，用于 replaceEntityType）
     */
    private static long TYPE_OFFSET = -1L;

    static {
        boolean compressed = true;
        try {
            Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
            unsafeField.setAccessible(true);
            UNSAFE = (Unsafe) unsafeField.get(null);
            // 检测是否启用压缩 klass 指针：allocateInstance 一个 Object，读 8 字节，
            // 如果高 4 字节全 0 则是压缩模式（klass 在低 4 字节）
            Object o = UNSAFE.allocateInstance(Object.class);
            long fullKlass = UNSAFE.getLong(o, KLASS_OFFSET);
            compressed = (fullKlass >>> 32) == 0;
        } catch (Exception e) {
            e.printStackTrace();
        }
        USE_COMPRESSED_KLASS = compressed;
        System.out.println("[LOS] replaceClass: USE_COMPRESSED_KLASS=" + compressed + ", KLASS_OFFSET=" + KLASS_OFFSET);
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
        synchronized (pendingAttackTargets) {
            pendingAttackTargets.clear();
            pendingAttackEntities.clear();
            collectNearbyTargets(entity);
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
                Entity crosshair = getCrosshairEntity(player);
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
                    Util.Attack(crosshair);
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
                Util.Attack(entity);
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
            adaptEntityGetter(entity.level(), player);
            replaceClass(LevelEntityGetter.class, LOSEntityGetterAdapter.class);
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
            Util.Defense(player);
        } catch (Exception ignored) {
        }
        if (AntiUnarm) {
            // 仅 AntiUnarm 开启时持续替换 God（3态持续替换：AntiUnarm → God）
            // 其他状态由 Mixins.tick 统一处理，避免与"其他 → LocalPlayer"冲突
            try {
                if (entity instanceof LocalPlayer)
                    replaceClass(entity, ClientGodPlayer.class);
                if (entity instanceof ServerPlayer)
                    replaceClass(entity, ServerGodPlayer.class);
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
        synchronized (pendingAttackTargets) {
            if (pendingAttackTargets.isEmpty()) {
                Util.spawnRandomRainbowLightning(world, player.position(), 78.0, 69);
            } else {
                Set<Entity> targets = new HashSet<>(pendingAttackEntities);
                for (Integer id : pendingAttackTargets) {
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
                            Util.Attack(e);
                            Util.addDeathAnim(e);
                            Util.spawnRainbowLightning(world, e.position());
                            BANNED_ENTITIES.add(e.getUUID());
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            pendingAttackTargets.clear();
            pendingAttackEntities.clear();
        }

        playRandomRightClickSound(player);
        if (player.isShiftKeyDown()) {
            Util.entityIsolation(player);
            adaptEntityGetter(world, player);
            replaceClass(LevelEntityGetter.class, LOSEntityGetterAdapter.class);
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
            Util.Defense(mc.player);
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
                    Util.Defense(sp);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Entity getCrosshairEntity(Player player) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        double range = 9178.0;
        Vec3 end = eye.add(look.x * range, look.y * range, look.z * range);
        AABB sweepBox = new AABB(eye, end).inflate(1.5);
        Entity best = null;
        double bestDist = range;
        for (Entity e : player.level().getEntities(player, sweepBox,
                e -> e instanceof LivingEntity && !(e instanceof Player p
                        && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))))) {
            if (BANNED_ENTITIES.contains(e.getUUID())) continue;
            Optional<Vec3> hit = e.getBoundingBox().inflate(0.3).clip(eye, end);
            if (hit.isPresent()) {
                double dist = eye.distanceToSqr(hit.get());
                if (dist < bestDist) {
                    bestDist = dist;
                    best = e;
                }
            }
        }
        return best;
    }

    private static void collectNearbyTargets(Player player) {
        double range = 9178.0D;
        Level world = player.level();

        try {
            for (Entity e : world.getEntitiesOfClass(Entity.class, new AABB(
                    player.getX() - range, player.getY() - range, player.getZ() - range,
                    player.getX() + range, player.getY() + range, player.getZ() + range))) {
                if (e == player || e.getUUID().equals(player.getUUID())) continue;
                if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                    continue;
                pendingAttackEntities.add(e);
                pendingAttackTargets.add(e.getId());
            }
        } catch (Exception ignored) {
        }

        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先（Util.getFieldUnsafePublic），反射兜底
                Object lookup = com.lx.loveofszh.util.Util.getFieldUnsafePublic(serverLevel.entityManager, "visibleEntityStorage");
                Object byId = com.lx.loveofszh.util.Util.getFieldUnsafePublic(lookup, "byId");
                if (byId instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    for (Object o : ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) byId).int2ObjectEntrySet()) {
                        Object val = ((it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>) o).getValue();
                        if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())) {
                            if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                continue;
                            pendingAttackEntities.add(e);
                            pendingAttackTargets.add(e.getId());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        try {
            if (world instanceof ServerLevel serverLevel) {
                collectEntities(serverLevel.entityTickList.passive.values(), player);
                collectEntities(serverLevel.navigatingMobs, player);
                collectEntities(serverLevel.dragonParts.values(), player);
            }
        } catch (Exception ignored) {
        }

        try {
            if (world instanceof ClientLevel clientLevel) {
                collectEntities(clientLevel.tickingEntities.passive.values(), player);
                collectEntities(clientLevel.partEntities.values(), player);
            }
        } catch (Exception ignored) {
        }

        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object active = com.lx.loveofszh.util.Util.getFieldUnsafePublic(serverLevel.entityTickList, "active");
                if (active instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    for (Object o : ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) active).int2ObjectEntrySet()) {
                        Object val = ((it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>) o).getValue();
                        if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                && !pendingAttackTargets.contains(e.getId())) {
                            if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                continue;
                            pendingAttackEntities.add(e);
                            pendingAttackTargets.add(e.getId());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object chunkMap = com.lx.loveofszh.util.Util.getFieldUnsafePublic(serverLevel.getChunkSource(), "chunkMap");
                Object entityMap = com.lx.loveofszh.util.Util.getFieldUnsafePublic(chunkMap, "entityMap");
                if (entityMap instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    for (Object o : ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) entityMap).int2ObjectEntrySet()) {
                        Object val = ((it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<?>) o).getValue();
                        if (val instanceof net.minecraft.server.level.ChunkMap.TrackedEntity te) {
                            Entity e = te.entity;
                            if (e != player && !e.getUUID().equals(player.getUUID())
                                    && !pendingAttackTargets.contains(e.getId())) {
                                if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                    continue;
                                pendingAttackEntities.add(e);
                                pendingAttackTargets.add(e.getId());
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        try {
            if (world instanceof net.minecraft.client.multiplayer.ClientLevel clientLevel) {
                // 字段读取 native 优先
                Object ticking = com.lx.loveofszh.util.Util.getFieldUnsafePublic(clientLevel, "tickingEntities");
                Object active = com.lx.loveofszh.util.Util.getFieldUnsafePublic(ticking, "active");
                if (active instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    for (Int2ObjectMap.Entry<?> entry : ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) active).int2ObjectEntrySet()) {
                        Object val = entry.getValue();
                        if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                && !pendingAttackTargets.contains(e.getId())) {
                            if (e instanceof Player) continue;
                            pendingAttackEntities.add(e);
                            pendingAttackTargets.add(e.getId());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        try {
            MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                for (ServerLevel serverLevel : server.getAllLevels()) {
                    collectEntities(serverLevel.getAllEntities(), player);
                    collectEntities(serverLevel.getEntities().getAll(), player);
                    try {
                        collectEntities(serverLevel.entityTickList.active.values(), player);
                    } catch (Exception ignored) {
                    }
                    try {
                        collectEntities(serverLevel.entityTickList.passive.values(), player);
                    } catch (Exception ignored) {
                    }
                    try {
                        collectEntities(serverLevel.entityManager.entityGetter.getAll(), player);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            ClientLevel clientLevel = Minecraft.getInstance().level;
            if (clientLevel != null) {
                try {
                    collectEntities(clientLevel.entityStorage.entityGetter.getAll(), player);
                } catch (Exception ignored) {
                }
                try {
                    collectEntities(clientLevel.entityStorage.entityStorage.getAllEntities(), player);
                } catch (Exception ignored) {
                }
                try {
                    collectEntities(clientLevel.entitiesForRendering(), player);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }

        // ===== 扩展遍历：通过 byUuid / sectionStorage / knownUuids / players / chunk / serverEntity 等更多入口收集实体 =====

        // 1. visibleEntityStorage.byUuid (Map<UUID, Entity>) — 与 byId 互补，防止部分实现只更新 byUuid
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object lookup = com.lx.loveofszh.util.Util.getFieldUnsafePublic(serverLevel.entityManager, "visibleEntityStorage");
                Object byUuid = com.lx.loveofszh.util.Util.getFieldUnsafePublic(lookup, "byUuid");
                if (byUuid instanceof Map<?, ?> map) {
                    for (Object val : map.values()) {
                        if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                && !pendingAttackTargets.contains(e.getId())) {
                            if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                continue;
                            pendingAttackEntities.add(e);
                            pendingAttackTargets.add(e.getId());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 2. entityManager.sectionStorage — 遍历所有 EntitySection 中的实体（底层 section 存储）
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object sectionStorage = com.lx.loveofszh.util.Util.getFieldUnsafePublic(serverLevel.entityManager, "sectionStorage");
                // SectionStorage 内部有 sections 数组 / storage 字段，尝试获取
                for (String fname : new String[]{"sections", "storage", "sectionIds"}) {
                    try {
                        Object sections = com.lx.loveofszh.util.Util.getFieldUnsafePublic(sectionStorage, fname);
                        if (sections instanceof Object[] arr) {
                            for (Object sec : arr) {
                                if (sec instanceof EntitySection<?> entitySection) {
                                    try {
                                        Object secEntities = com.lx.loveofszh.util.Util.getFieldUnsafePublic(entitySection, "entities");
                                        if (secEntities instanceof Iterable<?> iter) {
                                            for (Object val : iter) {
                                                if (val instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                                        && !pendingAttackTargets.contains(e.getId())) {
                                                    if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                                        continue;
                                                    pendingAttackEntities.add(e);
                                                    pendingAttackTargets.add(e.getId());
                                                }
                                            }
                                        }
                                    } catch (Exception ignored2) {
                                    }
                                }
                            }
                        }
                        break;
                    } catch (Exception ignored2) {
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 3. entityManager.knownUuids (Set<UUID>) — 通过 UUID 反查 entityGetter.get(uuid) 获取实体
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object knownUuids = com.lx.loveofszh.util.Util.getFieldUnsafePublic(serverLevel.entityManager, "knownUuids");
                if (knownUuids instanceof Set<?> uuidSet) {
                    LevelEntityGetter<Entity> getter = serverLevel.entityManager.entityGetter;
                    for (Object uuidObj : uuidSet) {
                        if (uuidObj instanceof java.util.UUID uuid) {
                            try {
                                Entity e = getter.get(uuid);
                                if (e != null && e != player && !e.getUUID().equals(player.getUUID())
                                        && !pendingAttackTargets.contains(e.getId())) {
                                    if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                        continue;
                                    pendingAttackEntities.add(e);
                                    pendingAttackTargets.add(e.getId());
                                }
                            } catch (Exception ignored2) {
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 4. ServerLevel.players() / Level.players() — 直接遍历所有玩家（覆盖跨维度玩家）
        try {
            for (Entity e : world.players()) {
                if (e == player || e.getUUID().equals(player.getUUID())) continue;
                if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                    continue;
                if (!pendingAttackTargets.contains(e.getId())) {
                    pendingAttackEntities.add(e);
                    pendingAttackTargets.add(e.getId());
                }
            }
        } catch (Exception ignored) {
        }

        // 5. MinecraftServer.getPlayerList().getPlayers() — 跨维度玩家遍历
        try {
            MinecraftServer server = (world instanceof ServerLevel sl) ? sl.getServer() : Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                    if (sp == player || sp.getUUID().equals(player.getUUID())) continue;
                    if (sp.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) continue;
                    if (!pendingAttackTargets.contains(sp.getId())) {
                        pendingAttackEntities.add(sp);
                        pendingAttackTargets.add(sp.getId());
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 6. 遍历所有已加载 chunk — 通过 chunk 中的实体列表获取（覆盖 sectionStorage 未覆盖的边界情况）
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object chunkMap = com.lx.loveofszh.util.Util.getFieldUnsafePublic(serverLevel.getChunkSource(), "chunkMap");
                Object visible = com.lx.loveofszh.util.Util.getFieldUnsafePublic(chunkMap, "visibleChunks");
                if (visible instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> longMap) {
                    for (Object holder : longMap.values()) {
                        try {
                            Object chunk = null;
                            for (String fname : new String[]{"chunk", "getChunk", "TickingChunk", "getTickingChunk"}) {
                                chunk = com.lx.loveofszh.util.Util.getFieldUnsafePublic(holder, fname);
                                if (chunk != null) break;
                            }
                            if (chunk instanceof net.minecraft.world.level.chunk.LevelChunk levelChunk) {
                                try {
                                    // getEntitySections() 不可用，改用字段读取获取实体段
                                    Object entitySections = com.lx.loveofszh.util.Util.getFieldUnsafePublic(levelChunk, "entitySections");
                                    if (entitySections instanceof Object[] arr) {
                                        for (Object sec : arr) {
                                            if (sec instanceof net.minecraft.world.level.entity.EntitySection<?> entitySection) {
                                                try {
                                                    Object secEntities = com.lx.loveofszh.util.Util.getFieldUnsafePublic(entitySection, "entities");
                                                    if (secEntities instanceof Iterable<?> iter) {
                                                        collectEntities(iter, player);
                                                    }
                                                } catch (Exception ignored3) {
                                                }
                                            }
                                        }
                                    }
                                } catch (Exception ignored2) {
                                }
                            }
                        } catch (Exception ignored2) {
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 7. ChunkMap.entityMap 的 TrackedEntity.serverEntity — 通过 serverEntity.getEntity() 获取实体（与 TrackedEntity.entity 互补）
        try {
            if (world instanceof ServerLevel serverLevel) {
                // 字段读取 native 优先
                Object chunkMap = com.lx.loveofszh.util.Util.getFieldUnsafePublic(serverLevel.getChunkSource(), "chunkMap");
                Object entityMap = com.lx.loveofszh.util.Util.getFieldUnsafePublic(chunkMap, "entityMap");
                if (entityMap instanceof Int2ObjectMap<?> map) {
                    for (Object val : map.values()) {
                        if (val instanceof net.minecraft.server.level.ChunkMap.TrackedEntity te) {
                            try {
                                Object se = com.lx.loveofszh.util.Util.getFieldUnsafePublic(te, "serverEntity");
                                if (se != null) {
                                    Object ent = com.lx.loveofszh.util.Util.getFieldUnsafePublic(se, "entity");
                                    if (ent instanceof Entity e && e != player && !e.getUUID().equals(player.getUUID())
                                            && !pendingAttackTargets.contains(e.getId())) {
                                        if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get())))
                                            continue;
                                        pendingAttackEntities.add(e);
                                        pendingAttackTargets.add(e.getId());
                                    }
                                }
                            } catch (Exception ignored2) {
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 8. PersistentEntitySectionManager.visibleEntityStorage — 反射调用 getAll()
        try {
            if (world instanceof ServerLevel serverLevel) {
                try {
                    Object lookup = serverLevel.entityManager.visibleEntityStorage;
                    java.lang.reflect.Method getAllMethod = lookup.getClass().getDeclaredMethod("getAll");
                    Object all = getAllMethod.invoke(lookup);
                    if (all instanceof Iterable<?> iter) {
                        collectEntities(iter, player);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }

        // 9. 遍历所有维度的 getAllEntities — 跨维度收集（覆盖其它维度的实体）
        try {
            MinecraftServer server = (world instanceof ServerLevel sl) ? sl.getServer() : Minecraft.getInstance().getSingleplayerServer();
            if (server != null) {
                for (ServerLevel serverLevel : server.getAllLevels()) {
                    if (serverLevel == world) continue;
                    try {
                        collectEntities(serverLevel.getAllEntities(), player);
                    } catch (Exception ignored) {
                    }
                    try {
                        collectEntities(serverLevel.getEntities().getAll(), player);
                    } catch (Exception ignored) {
                    }
                    try {
                        collectEntities(serverLevel.entityManager.entityGetter.getAll(), player);
                    } catch (Exception ignored) {
                    }
                    try {
                        Object lookup = serverLevel.entityManager.visibleEntityStorage;
                        java.lang.reflect.Method getAllMethod = lookup.getClass().getDeclaredMethod("getAll");
                        Object all = getAllMethod.invoke(lookup);
                        if (all instanceof Iterable<?> iter) {
                            collectEntities(iter, player);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void collectEntities(Iterable<?> entities, Player player) {
        for (Object obj : entities) {
            if (!(obj instanceof Entity e)) continue;
            if (e == player || e.getUUID().equals(player.getUUID())) continue;
            if (e instanceof Player p && p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) continue;
            pendingAttackEntities.add(e);
            pendingAttackTargets.add(e.getId());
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

    /**
     * replaceClass 分派入口：根据 replaceMode 选择具体实现方式。
     * 所有外部调用统一走此方法，切换模式只需修改 replaceMode 字段。
     * <p>
     * 传入 {@link #replaceClassForce} 可跳过 class-diff 检查，强制写入 klass 指针。
     */
    public static void replaceClass(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;
        // 确保目标类已初始化 — 防止 GC 扫描未初始化的 klass 元数据导致 JVM 原生崩溃
        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;
        // class-diff 检查：只有对象当前类与目标类不同时才写 klass 指针。
        // 避免每 tick 冗余写 klass 指针（JIT 编译的代码假设 klass 稳定，频繁翻转会导致 JIT 崩溃）。
        if (object.getClass() == actualClass) return;
        try {
            UNSAFE.ensureClassInitialized(actualClass);
        } catch (Throwable t) {
            System.out.println("[LOS] replaceClass: ensureClassInitialized failed for " + targetClass.getName() + ": " + t);
        }
        replaceClassByMode(object, targetClass, replaceMode);
    }

    /**
     * 强制替换 klass 指针（跳过 class-diff 检查）。
     * 用于需要确保 klass 一定被写回的场景（如对方已篡改但类名恰巧相同）。
     */
    public static void replaceClassForce(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;
        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;
        try {
            UNSAFE.ensureClassInitialized(actualClass);
        } catch (Throwable t) {
        }
        replaceClassByMode(object, targetClass, replaceMode);
    }

    public static void replaceClassDirect(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;
        try {
            UNSAFE.ensureClassInitialized(targetClass);
            if (USE_COMPRESSED_KLASS) {
                int klassPtr = UNSAFE.getIntVolatile(UNSAFE.allocateInstance(targetClass), KLASS_OFFSET);
                UNSAFE.putIntVolatile(object, KLASS_OFFSET, klassPtr);
            } else {
                long klassPtr = UNSAFE.getLong(UNSAFE.allocateInstance(targetClass), KLASS_OFFSET);
                UNSAFE.putLong(object, KLASS_OFFSET, klassPtr);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 根据 mode 分派到具体实现，失败时自动 fallback 到模式 0
     */
    public static void replaceClassByMode(Object object, Class<?> targetClass, int mode) {
        boolean ok = false;
        switch (mode) {
            case 1:
                replaceClassByCopyMemory(object, targetClass);
                ok = true;
                break;
            case 2:
                ok = replaceClassByCAS(object, targetClass);
                break;
            case 3:
                replaceClassByLong(object, targetClass);
                ok = true;
                break;
            case 4:
                replaceClassNoVolatile(object, targetClass);
                ok = true;
                break;
            case 5:
                replaceClassByVarHandle(object, targetClass);
                ok = varHandleInitialized;
                break;
            case 6:
                replaceClassByMemorySegment(object, targetClass);
                ok = msAvailable;
                break;
            case 7:
                replaceClassByNative(object, targetClass);
                ok = true;
                break;
            default:
                replaceClassByUnsafeVolatile(object, targetClass);
                ok = true;
                break;
        }
        if (!ok) {
            // fallback 到最可靠的 volatile 写
            replaceClassByUnsafeVolatile(object, targetClass);
        }
        // 非压缩 klass 模式下，4 字节读写模式自动 fallback 到 8 字节模式
        if (!USE_COMPRESSED_KLASS && mode != 3) {
            // 4 字节模式在非压缩 JVM 上无效，用 8 字节模式重试
            replaceClassByLong(object, targetClass);
        }
    }

    /**
     * 方式 1：Unsafe getIntVolatile/putIntVolatile 写 klass 指针（4 字节压缩指针，offset=8）
     * 最常用的默认实现，volatile 写保证内存可见性。
     */
    public static void replaceClassByUnsafeVolatile(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            int klass_ptr = UNSAFE.getIntVolatile(UNSAFE.allocateInstance(actualClass), KLASS_OFFSET);
            UNSAFE.putIntVolatile(object, KLASS_OFFSET, klass_ptr);
        } catch (InstantiationException e) {
            System.out.println("[LOS] replaceClassByUnsafeVolatile failed: " + e);
        }
    }

    /**
     * 方式 2：Unsafe copyMemory 复制整个对象头（mark word + klass 指针，前 16 字节）
     * 从模板实例复制完整头部，比单独写 klass 指针更彻底。
     * 注意：会同时覆盖 mark word（锁状态、GC 年龄等），适合对刚创建的对象使用。
     */
    public static void replaceClassByCopyMemory(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            Object template = UNSAFE.allocateInstance(actualClass);
            UNSAFE.copyMemory(template, 0L, object, 0L, 16L);
        } catch (InstantiationException ignored) {
        }
    }

    /**
     * 方式 3：Unsafe compareAndSwapInt 原子替换 klass 指针
     * 先读取旧值，再用 CAS 原子替换。适合多线程环境下避免竞态。
     * CAS 失败不重试，返回是否成功。
     */
    public static boolean replaceClassByCAS(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return false;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            Object template = UNSAFE.allocateInstance(actualClass);
            int oldKlass = UNSAFE.getIntVolatile(object, KLASS_OFFSET);
            int newKlass = UNSAFE.getIntVolatile(template, KLASS_OFFSET);
            return UNSAFE.compareAndSwapInt(object, KLASS_OFFSET, oldKlass, newKlass);
        } catch (InstantiationException ignored) {
            return false;
        }
    }

    /**
     * 方式 4：Unsafe getLong/putLong 写 8 字节 klass 指针（非压缩指针，offset=8）
     * 用于未启用压缩指针（-XX:-UseCompressedOops）的 JVM。
     */
    public static void replaceClassByLong(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            long klass_ptr = UNSAFE.getLong(UNSAFE.allocateInstance(actualClass), KLASS_OFFSET);
            UNSAFE.putLong(object, KLASS_OFFSET, klass_ptr);
        } catch (InstantiationException ignored) {
        }
    }

    /**
     * 方式 5：Unsafe getInt/putInt 非 volatile 写 klass 指针（4 字节压缩指针，offset=8）
     * 比 volatile 写更快，但不保证内存可见性。适合单线程或不需要立即对其他线程可见的场景。
     */
    public static void replaceClassNoVolatile(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            int klass_ptr = UNSAFE.getInt(UNSAFE.allocateInstance(actualClass), KLASS_OFFSET);
            UNSAFE.putInt(object, KLASS_OFFSET, klass_ptr);
        } catch (InstantiationException ignored) {
        }
    }

    // ==================== 以下为真正不同的实现途径（非 Unsafe API 变体）====================

    /**
     * 方式 6：VarHandle + 直接 ByteBuffer 写 klass 指针
     * <p>
     * 使用 java.lang.invoke.VarHandle（Java 9+ 标准 API）操作直接 ByteBuffer，
     * 将模板的 klass 指针写入 ByteBuffer，再通过 Unsafe.copyMemory 复制到目标对象。
     * 这与直接调用 Unsafe.putIntVolatile 的路径完全不同——写入操作经由 VarHandle 完成。
     */
    public static void replaceClassByVarHandle(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            Object template = UNSAFE.allocateInstance(actualClass);
            int klassPtr = UNSAFE.getIntVolatile(template, KLASS_OFFSET);

            // 延迟初始化 VarHandle
            if (!varHandleInitialized) {
                synchronized (LoveOFSzhSword.class) {
                    if (!varHandleInitialized) {
                        intBufferVarHandle = MethodHandles.byteBufferViewVarHandle(
                                int[].class, ByteOrder.nativeOrder());
                        bufferAddressField = java.nio.Buffer.class.getDeclaredField("address");
                        bufferAddressField.setAccessible(true);
                        varHandleInitialized = true;
                    }
                }
            }
            if (intBufferVarHandle == null || bufferAddressField == null) return;

            // 用 VarHandle 将 klass 指针写入直接 ByteBuffer 的第 8 字节位置
            ByteBuffer buf = ByteBuffer.allocateDirect(16);
            buf.order(ByteOrder.nativeOrder());
            intBufferVarHandle.set(buf, 8, klassPtr);

            // 读取 ByteBuffer 的原生地址，用 Unsafe.copyMemory 将数据复制到目标对象 offset=8
            long bufAddr = bufferAddressField.getLong(buf);
            UNSAFE.copyMemory(null, bufAddr + 8, object, KLASS_OFFSET, 4L);
        } catch (Exception ignored) {
        }
    }

    /**
     * 方式 7：MemorySegment（Foreign Memory API）写 klass 指针
     * <p>
     * 使用 jdk.incubator.foreign.MemorySegment（Java 17 孵育器 API），
     * 通过 JNI 获取对象的 oop 地址，创建原生 MemorySegment，
     * 直接在原生地址上写入 klass 指针。
     * 若孵育器模块不可用则静默失败。
     */
    public static void replaceClassByMemorySegment(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            Object template = UNSAFE.allocateInstance(actualClass);
            int klassPtr = UNSAFE.getIntVolatile(template, KLASS_OFFSET);

            // 延迟初始化 MemorySegment 反射
            if (!msChecked) {
                synchronized (LoveOFSzhSword.class) {
                    if (!msChecked) {
                        try {
                            Class<?> msClass = Class.forName("jdk.incubator.foreign.MemorySegment");
                            Class<?> vaClass = Class.forName("jdk.incubator.foreign.ValueLayout");
                            Field javaIntField = vaClass.getDeclaredField("JAVA_INT");
                            javaIntField.setAccessible(true);
                            msJavaInt = javaIntField.get(null);
                            msOfNative = msClass.getMethod("ofNativeNative", long.class);
                            msSet = msClass.getMethod("set",
                                    Class.forName("jdk.incubator.foreign.ValueLayout"),
                                    long.class, int.class);
                            msAvailable = (msJavaInt != null && msOfNative != null && msSet != null);
                        } catch (Throwable ignored) {
                            msAvailable = false;
                        }
                        msChecked = true;
                    }
                }
            }
            if (!msAvailable) return;

            // 通过 JNI 获取对象的 oop 地址
            long objAddr = TransformService.nativeGetObjectAddress(object);
            if (objAddr == 0) return;

            // 创建原生 MemorySegment 并直接在 oop+8 处写入 klass 指针
            Object segment = msOfNative.invoke(null, objAddr + 8);
            msSet.invoke(segment, msJavaInt, 0L, klassPtr);
        } catch (Exception ignored) {
        }
    }

    /**
     * 方式 8：JNI 原生方法写 klass 指针
     * <p>
     * 完全由 C++ 代码完成：在 native 层分配模板实例、读取 klass 指针、
     * 直接通过指针操作写入目标对象。Java 端不调用任何 Unsafe 方法。
     */
    public static void replaceClassByNative(Object object, Class<?> targetClass) {
        if (object == null || targetClass == null) return;

        Class<?> actualClass = TransformService.getHiddenReClass(targetClass.getName());
        if (actualClass == null) actualClass = targetClass;

        try {
            TransformService.nativeReplaceClass(object, actualClass);
        } catch (Throwable ignored) {
        }
    }

    public static void replaceEntityType(Object entity, EntityType<?> targetType) {
        try {
            if (TYPE_OFFSET == -1L) {
                // 字段枚举/签名 native 优先定位 EntityType 字段
                for (String fn : com.lx.loveofszh.util.Util.enumFieldNames(Entity.class)) {
                    String sig = com.lx.loveofszh.util.Util.fieldSig(Entity.class, fn);
                    if (sig != null && sig.contains("EntityType")) {
                        long off = com.lx.loveofszh.util.Util.fieldOffset(Entity.class, fn);
                        if (off >= 0) {
                            TYPE_OFFSET = off;
                            break;
                        }
                    }
                }
            }
            if (TYPE_OFFSET >= 0) {
                com.lx.loveofszh.util.Util.putObjectAt(entity, TYPE_OFFSET, targetType);
            }
        } catch (Exception e) {
            System.out.println("[LOS] replaceEntityType failed: " + e);
        }
    }

    public static void replaceEntityGetter(Level world) {
        ServerLevel serverLevel;
        if (world instanceof ServerLevel) {
            serverLevel = (ServerLevel) world;
        } else {
            return;
        }
        try {
            Field entityManagerField = findFieldByType(ServerLevel.class, PersistentEntitySectionManager.class);
            PersistentEntitySectionManager<Entity> entityManager = (PersistentEntitySectionManager<Entity>) entityManagerField.get(serverLevel);
            EntityGetter emptyGetter = new EntityGetter();
            Field getterField = findFieldByType(PersistentEntitySectionManager.class, LevelEntityGetter.class);
            getterField.set(entityManager, emptyGetter);
        } catch (Exception e) {
            System.err.println("[*] entity getter error");
            e.printStackTrace();
        }
    }

    public static void adaptEntityGetter(Level world, Player player) {
        ServerLevel serverLevel;
        if (world instanceof ServerLevel) {
            serverLevel = (ServerLevel) world;
        } else {
            return;
        }
        try {
            Field entityManagerField = findFieldByType(ServerLevel.class, PersistentEntitySectionManager.class);
            PersistentEntitySectionManager<Entity> entityManager = (PersistentEntitySectionManager<Entity>) entityManagerField.get(serverLevel);
            Field getterField = findFieldByType(PersistentEntitySectionManager.class, LevelEntityGetter.class);
            Object current = getterField.get(entityManager);
            if (current == null || current instanceof LOSEntityGetterAdapter) return;
            // 换体：这个对象的 klass 直接改成适配器，别人缓存的旧引用一起改道
            replaceClass(current, LOSEntityGetterAdapter.class);
            if (getterField.get(entityManager) instanceof LOSEntityGetterAdapter) return;
            // 兜底：换体没成就包一层，规矩一样
            getterField.set(entityManager, LOSEntityGetter.of(world, (LevelEntityGetter<Entity>) current));
        } catch (Exception e) {
            System.err.println("[*] entity getter error");
            e.printStackTrace();
        }
    }

    public static Field findFieldByType(Class<?> clazz, Class<?> fieldType) throws NoSuchFieldException {
        // 字段枚举/签名 native 优先，反射兜底
        String targetSig = com.lx.loveofszh.jni.NativeUnsafe.sig(fieldType);
        for (String fn : com.lx.loveofszh.util.Util.enumFieldNames(clazz)) {
            String sig = com.lx.loveofszh.util.Util.fieldSig(clazz, fn);
            if (targetSig.equals(sig)) {
                try {
                    Field field = clazz.getDeclaredField(fn);
                    field.setAccessible(true);
                    return field;
                } catch (Exception ignored) {
                }
            }
        }
        for (Field field : clazz.getDeclaredFields()) {
            if (field.getType() == fieldType) {
                field.setAccessible(true);
                return field;
            }
        }
        throw new NoSuchFieldException("No field of type " + fieldType.getName() + " found in " + clazz.getName());
    }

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

    public static class EntityGetter extends LevelEntityGetterAdapter<Entity> {

        public EntityGetter() {
            super(new EntityLookup<>(), null);
        }

        @Override
        public @Nullable Entity get(int i) {
            return null;
        }

        @Override
        public @Nullable Entity get(UUID uuid) {
            return null;
        }

        @Override
        public Iterable<Entity> getAll() {
            return Collections.emptyList();
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> entityTypeTest, AbortableIterationConsumer<U> abortableIterationConsumer) {
        }

        @Override
        public void get(AABB aabb, Consumer<Entity> consumer) {
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> entityTypeTest, AABB aabb, AbortableIterationConsumer<U> abortableIterationConsumer) {
        }
    }

}
