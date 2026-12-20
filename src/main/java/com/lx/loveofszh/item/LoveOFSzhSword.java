package com.lx.loveofszh.item;

import com.lx.loveofszh.client.LOSClient;
import com.lx.loveofszh.client.render.postprocess.LOSParticleRenderer;
import com.lx.loveofszh.client.render.postprocess.LOSTrailRenderer;
import com.lx.loveofszh.core.LOSTimeStop;
import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.init.LOSSounds;
import com.lx.loveofszh.jni.LOSNative;
import com.lx.loveofszh.recode.LOSEntityGetter;
import com.lx.loveofszh.recode.LOSEntityGetterAdapter;
import com.lx.loveofszh.recode.client.ClientGodPlayer;
import com.lx.loveofszh.recode.server.ServerGodPlayer;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.util.ClassTool;
import com.lx.loveofszh.util.EntityUtil;
import com.lx.loveofszh.util.UseAnimExtension;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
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
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.entity.LevelEntityGetterAdapter;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.jetbrains.annotations.NotNull;
import sun.misc.Unsafe;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

public class LoveOFSzhSword extends Item {
    public static boolean FuckRender = false;
    public static boolean AntiUnarm = false;


    private static volatile boolean renderGuardEnabled = false;


    private static void ensureRenderGuardEnabled() {
        if (!renderGuardEnabled) {
            renderGuardEnabled = true;
            try {
                com.lx.loveofszh.jni.JSNI.request("SetRenderGuard", Boolean.TRUE);
                System.out.println("[LOS] SetRenderGuard enabled on first NativeAttack");
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LoveOFSzhSword.ensureRenderGuardEnabled", ignored);
            }
        }
    }


    public static final Set<UUID> BANNED_ENTITIES = java.util.concurrent.ConcurrentHashMap.newKeySet();


    public static boolean isLosOwner(net.minecraft.world.entity.player.Player player) {
        return player != null && com.lx.loveofszh.util.EntityUtil.checkLOSOwner(player);
    }


    public static boolean isAntiUnarmEnabled() {
        try {
            return AntiUnarm;
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LoveOFSzhSword.isAntiUnarmEnabled", ignored);
        }
        return false;
    }


    public static boolean mustShowPlayer(net.minecraft.world.entity.player.Player player) {
        return player != null && (AntiUnarm || isLosOwner(player));
    }


    public static boolean isBanned(net.minecraft.world.entity.Entity entity) {
        return entity != null && isBanned(entity.getUUID());
    }

    public static boolean isBanned(java.util.UUID uuid) {
        return uuid != null && BANNED_ENTITIES.contains(uuid);
    }

    public static boolean hasBans() {
        return !BANNED_ENTITIES.isEmpty();
    }


    public static java.util.List<net.minecraft.world.entity.player.Player> mustShowPlayers(net.minecraft.world.level.Level level) {
        java.util.List<net.minecraft.world.entity.player.Player> out = new java.util.ArrayList<>(2);
        try {
            java.util.List<? extends net.minecraft.world.entity.player.Player> in =
                    com.lx.loveofszh.recode.LOSEntityGetter.playersOf(level);
            for (net.minecraft.world.entity.player.Player p : in) if (mustShowPlayer(p)) out.add(p);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LoveOFSzhSword.mustShowPlayers", ignored);
        }
        return out;
    }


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
            LOSTrace.swallowed("LoveOFSzhSword.mustShowPlayers", ignored);
        }
        return out;
    }

    public static final Set<EntityType<?>> BANNED_ENTITY_TYPES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static boolean leftClickHandled = false;
    private static Unsafe UNSAFE;
    private static final Random RANDOM = new Random();
    private static int toggleModeState = 0;


    static {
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
        EntityUtil.registerOwner(entity);
        LOSTimeStop.TimeStopDayTime = world.getDayTime();
        LOSTimeStop.TimeStopGameTime = world.getGameTime();
        LOSTimeStop.TimeStopTimeOfDay = world.getTimeOfDay(0.0F);
        LOSTimeStop.cacheDayTimeField(world);
        LOSTimeStop.TimeStopEnabled = true;
        System.out.println("[LOS] TimeStop ACTIVATED: side=" + (world.isClientSide ? "CLIENT" : "SERVER")
                + " dayTime=" + LOSTimeStop.TimeStopDayTime + " gameTime=" + LOSTimeStop.TimeStopGameTime
                + " timeOfDay=" + LOSTimeStop.TimeStopTimeOfDay);
        return ar;
    }

    @Override
    public boolean onEntitySwing(ItemStack stack, LivingEntity entity) {
        if (entity instanceof Player player) {
            if (!player.level().isClientSide) {
                player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                        LOSSounds.TITANSWING.get(), player.getSoundSource(), 1.0F, 1.0F);
            }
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

                    if (LOSNative.NativeAttackMode) {
                        ensureRenderGuardEnabled();
                        try {
                            EntityUtil.nativeForceKill(crosshair);
                            int heapCount = EntityUtil.heapScanKillEntities();
                            System.out.println("[LOS] NativeAttack HeapScan: " + heapCount + " LivingEntity subclasses");
                            EntityUtil.stopEntityTick(crosshair.getClass());
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("LoveOFSzhSword.onEntitySwing", ignored);
                        }
                    }
                    EntityUtil.addDeathAnim(crosshair);
                    EntityUtil.attack(crosshair);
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
            if (!EntityUtil.checkLOSOwner(entity)) {
                EntityUtil.terminateEntity(entity);
                EntityUtil.addDeathAnim(entity);
                EntityUtil.attack(entity);
                leftClickHandled = false;
                return true;
            }

            if (LOSNative.NativeAttackMode) {
                ensureRenderGuardEnabled();
                try {
                    EntityUtil.nativeForceKill(entity);
                    int heapCount = EntityUtil.heapScanKillEntities();
                    System.out.println("[LOS] NativeAttack HeapScan: " + heapCount + " LivingEntity subclasses");
                    EntityUtil.stopEntityTick(entity.getClass());
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LoveOFSzhSword.onLeftClickEntity", ignored);
                }
            }
            EntityUtil.spawnRainbowLightning(player.level(), entity.position());
        }
        if (player.isShiftKeyDown()) {
            LOSEntityGetterAdapter.adapt(entity.level(), player);
            ClassTool.replaceClass(LevelEntityGetter.class, LOSEntityGetter.class);
            ClassTool.replaceClass(LevelEntityGetterAdapter.class, LOSEntityGetterAdapter.class);
            EntityUtil.entityIsolation(player);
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
            EntityUtil.defense(player);
        } catch (Exception ignored) {
            LOSTrace.swallowed("LoveOFSzhSword.inventoryTick", ignored);
        }
        if (AntiUnarm) {


            try {
                if (entity instanceof LocalPlayer)
                    ClassTool.replaceClass(entity, ClientGodPlayer.class);
                if (entity instanceof ServerPlayer)
                    ClassTool.replaceClass(entity, ServerGodPlayer.class);
            } catch (Exception ignored) {
                LOSTrace.swallowed("LoveOFSzhSword.inventoryTick", ignored);
            }
            try {
                ItemStack los = new ItemStack(this);
                player.getInventory().items.set(0, los);
            } catch (Exception ignored) {
                LOSTrace.swallowed("LoveOFSzhSword.inventoryTick", ignored);
            }
        }
    }

    @Override
    public void releaseUsing(ItemStack itemStack, Level world, LivingEntity entity, int p_41415_) {
        if (!(entity instanceof Player player)) return;
        LOSTimeStop.TimeStopEnabled = false;
        System.out.println("[LOS] TimeStop RELEASED: side=" + (world.isClientSide ? "CLIENT" : "SERVER"));

        if (world.isClientSide) {
            entity.playSound(LOSSounds.SLASHFLESH.get(), 1.0F, 1.0F);
        } else {
            world.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
                    LOSSounds.SLASHFLESH.get(), entity.getSoundSource(), 1.0F, 1.0F);
        }

        if (world.isClientSide) {
            LOSTrailRenderer.activate();
            LOSParticleRenderer.spawnShockwave();
        }
        synchronized (EntityUtil.pendingAttackTargets) {
            if (EntityUtil.pendingAttackTargets.isEmpty()) {
                EntityUtil.spawnRandomRainbowLightning(world, player.position(), 78.0, 69);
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
                            if (EntityUtil.isTerminatedEntity(e)) {
                                continue;
                            }
                            EntityUtil.terminateEntity(e);
                            EntityUtil.spawnRainbowLightning(world, e.position());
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
                                LOSTrace.swallowed("LoveOFSzhSword.releaseUsing", ignored);
                            }
                            if (LOSNative.NativeAttackMode) {
                                ensureRenderGuardEnabled();
                                try {
                                    EntityUtil.nativeForceKill(e);
                                    int heapCount = EntityUtil.heapScanKillEntities();
                                    System.out.println("[LOS] NativeAttack HeapScan: " + heapCount + " LivingEntity subclasses");
                                    EntityUtil.stopEntityTick(e.getClass());
                                } catch (Throwable ignored) {
                                    LOSTrace.swallowed("LoveOFSzhSword.releaseUsing", ignored);
                                }
                            }
                            EntityUtil.attack(e);
                            EntityUtil.addDeathAnim(e);

                            BANNED_ENTITIES.add(e.getUUID());
                        }
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LoveOFSzhSword.releaseUsing", ignored);
                    }
                }
            }
            EntityUtil.pendingAttackTargets.clear();
            EntityUtil.pendingAttackEntities.clear();
        }

        playRandomRightClickSound(player);
        if (player.isShiftKeyDown()) {
            EntityUtil.entityIsolation(player);
            LOSEntityGetterAdapter.adapt(world, player);
            ClassTool.replaceClass(LevelEntityGetter.class, LOSEntityGetter.class);
            ClassTool.replaceClass(LevelEntityGetterAdapter.class, LOSEntityGetterAdapter.class);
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
            EntityUtil.purgeTerminatedEntityIndexes();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LoveOFSzhSword.onClientTick", ignored);
        }
        if (!EntityUtil.checkLOSOwner(mc.player)) return;
        try {
            EntityUtil.defense(mc.player);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LoveOFSzhSword.onClientTick", ignored);
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (cachedServer == null) return;
        try {
            EntityUtil.purgeTerminatedEntityIndexes();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LoveOFSzhSword.onServerTick", ignored);
        }
        for (ServerPlayer sp : cachedServer.getPlayerList().getPlayers()) {
            if (EntityUtil.checkLOSOwner(sp)) {
                try {
                    EntityUtil.defense(sp);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LoveOFSzhSword.onServerTick", ignored);
                }
            }
        }
    }


    private static void toggleMode(Player player) {
        toggleModeState = (toggleModeState + 1) % 3;
        switch (toggleModeState) {
            case 0 -> {
                LOSClient.BlockGUI = !LOSClient.BlockGUI;
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§e[LoveOFSzh] §7BlockGUI 已" + (LOSClient.BlockGUI ? "§a开启" : "§c关闭")));
            }
            case 1 -> {
                FuckRender = !FuckRender;
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§e[LoveOFSzh] §7FuckRender 已" + (FuckRender ? "§a开启" : "§c关闭")));
            }
            case 2 -> {
                boolean state = EntityUtil.toggleEntitySpawnBlocking();
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§e[LoveOFSzh] §7EntitySpawnBlock 已" + (state ? "§a开启" : "§c关闭")));
            }
        }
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


}
