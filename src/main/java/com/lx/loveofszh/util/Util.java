package com.lx.loveofszh.util;

import com.google.common.collect.Iterables;
import com.lx.loveofszh.client.render.cosmic.EntityModelSwapper;
import com.lx.loveofszh.client.render.cosmic.LOSBakedModelRenderer;
import com.lx.loveofszh.client.render.cosmic.LOSModels;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.LxFilterEntityGetter;
import com.lx.loveofszh.entity.RainbowLightningBolt;
import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import com.lx.loveofszh.init.LOSEntities;
import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.item.DeathItem;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.lx.loveofszh.item.SetHealthItem;
import com.lx.loveofszh.renderer.LxEntityRenderer;
import com.lx.loveofszh.service.LOSCore;
import com.lx.loveofszh.service.MixinNext.Call;
import com.lx.loveofszh.service.MixinNext.LxMixinPlus;
import com.lx.loveofszh.service.MixinNext.Mode;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.syncher.SynchedEntityData.DataItem;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.AbortableIterationConsumer.Continuation;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.entity.PartEntity;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBusInvokeDispatcher;
import net.minecraftforge.network.NetworkEvent.Context;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.objectweb.asm.*;
import sun.misc.Unsafe;

import java.io.*;
import java.lang.instrument.ClassFileTransformer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.security.ProtectionDomain;
import java.util.AbstractMap.SimpleEntry;
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.*;

@SuppressWarnings("all")
public class Util {
    private static final Unsafe UNSAFE;

    private static final long ENTITY_DATA_OFFSET;

    private static final long ITEMS_BY_ID_OFFSET;

    private static final long DATA_VALUE_OFFSET;

    private static final long HEALTH_OFFSET;

    private static final long MAX_HEALTH_OFFSET;

    private static volatile EntityDataAccessor<Float> HEALTH_KEY;

    static {
        Unsafe u = null;
        long edOff = -1L, ibiOff = -1L, dvOff = -1L, ho = -1L, mho = -1L;
        try {
            u = com.lx.loveofszh.service.Helper.getUnsafeInstance();
        } catch (Throwable ignored) {
        }

        if (u != null) {

            // 偏移获取 native 缓存优先（fieldOffset 封装），UNSAFE 反射偏移兜底
            for (String name : new String[]{"entityData", "f_19804_"}) {
                try {
                    edOff = fieldOffset(Entity.class, name);
                    if (edOff < 0) edOff = u.objectFieldOffset(Entity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }

            for (String name : new String[]{"itemsById", "f_135345_"}) {
                try {
                    ibiOff = fieldOffset(SynchedEntityData.class, name);
                    if (ibiOff < 0) ibiOff = u.objectFieldOffset(SynchedEntityData.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }

            for (String name : new String[]{"value", "f_135391_"}) {
                try {
                    dvOff = fieldOffset(DataItem.class, name);
                    if (dvOff < 0) dvOff = u.objectFieldOffset(DataItem.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }

            for (String name : new String[]{"health", "f_19789_", "field_6034"}) {
                try {
                    ho = fieldOffset(LivingEntity.class, name);
                    if (ho < 0) ho = u.objectFieldOffset(LivingEntity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }

            for (String name : new String[]{"maxHealth", "f_19788_", "field_6033"}) {
                try {
                    mho = fieldOffset(LivingEntity.class, name);
                    if (mho < 0) mho = u.objectFieldOffset(LivingEntity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }
        }
        UNSAFE = u;
        ENTITY_DATA_OFFSET = edOff;
        ITEMS_BY_ID_OFFSET = ibiOff;
        DATA_VALUE_OFFSET = dvOff;
        HEALTH_OFFSET = ho;
        MAX_HEALTH_OFFSET = mho;
    }

    private static volatile boolean killMAXDone = false;

    public static volatile boolean ATTACKING = false;

    public static volatile boolean MS_Attack = false;

    public static final java.util.concurrent.ConcurrentHashMap<String, net.minecraft.world.phys.Vec3> ENTITY_DEATH_POS = new java.util.concurrent.ConcurrentHashMap<>();

    public static final java.util.concurrent.ConcurrentHashMap<String, Float> ENTITY_DEATH_RANGE = new java.util.concurrent.ConcurrentHashMap<>();

    public static final Set<String> EOP_DEATH = new java.util.HashSet<>();

    private static final Map<Entity, Boolean> lifeLockedEntities = new java.util.WeakHashMap<>();

    private static final java.util.WeakHashMap<Object, Boolean> superSetHealthEntities = new java.util.WeakHashMap<>();

    public static boolean superSetHealth_DX = false;

    private static final Set<SynchedEntityData> MODIFIED_ENTITIES_DX = new HashSet<>();

    private static final Map<String, SimpleEntry<Float, Set<Vec3>>> srLock = new HashMap<>();

    private static final Map<LivingEntity, Long> fallingEntities = new ConcurrentHashMap<>();

    private static final Map<LivingEntity, Long> entitiesToRemove = new ConcurrentHashMap<>();

    private static volatile boolean guardRunning = false;

    private static Thread guardThread;

    private static final long GUARD_PERIOD_NS = 1_900_000L;

    static final Set<String> OWNER_SIGNS = ConcurrentHashMap.newKeySet();

    /**
     * 独立 owner 标记（volatile String，与 OWNER_SIGNS 的 Set 类型不同）。
     * checkLOSOwner 第四路兜底：反射清空 OWNER_SIGNS 不影响此字段。
     */
    static volatile String OWNER_UUID_FLAG = null;

    static final Set<LocalPlayer> CLIENT_OWNERS = ConcurrentHashMap.newKeySet();

    static final Set<ServerPlayer> SERVER_OWNERS = ConcurrentHashMap.newKeySet();

    static final Map<String, Entity> DEATH_ENTITIES = new ConcurrentHashMap<>();

    static final Map<Entity, Integer> DEATH_ANIM_TICKS = new ConcurrentHashMap<>();

    private static float deathAnimPartialTick = 0;

    static final Map<Integer, Set<LevelEntityGetterAdapter<Entity>>> GETTERS = Map.of(
            0, new HashSet<>(),
            1, new HashSet<>(),
            2, new HashSet<>()
    );

    static final int SC_CLIENT = 0;

    static final int SC_SERVER = 1;

    static final int SC_UNKNOW = 2;

    public static volatile boolean BlockGUI = false;

    /**
     * 假血开关：玩家红心无条件渲染为 0 血（全空,死亡即视感）。只改渲染,真实血量不变。
     */
    public static volatile boolean FakeBlood = false;
    /**
     * MixinNext 假血渲染窗口：仅 ForgeGui.renderHealth 执行期间拦截 getHealth，
     * 绝不影响服务端 tick/伤害/死亡等真实逻辑。
     */
    private static final ThreadLocal<Boolean> FAKE_BLOOD_RENDER_WINDOW =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static volatile boolean NativeAttackMode = false;

    public static volatile boolean DisableWindowEnabled = false;

    public static final Set<net.minecraft.world.entity.player.Player> CLINET_OWNERS = new java.util.HashSet<>();

    public static volatile Object[] SC_STEVE = new Object[2];

    private static final Set<UUID> LOS_TERMINATED_UUIDS = ConcurrentHashMap.newKeySet();
    private static final Set<Integer> LOS_TERMINATED_IDS = ConcurrentHashMap.newKeySet();
    private static final Set<Entity> LOS_TERMINATED_OBJECTS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Object LOS_TERMINATED_LOCK = new Object();

    private static volatile boolean blockSpawning = false;

    private static volatile boolean animHookReady = false;

    private static final Set<UUID> markedEntities_DX = new HashSet<>();

    private static final java.util.Set<String> ALLOWED_SCREENS = java.util.Set.of(
            "net.minecraft.client.gui.screens.AccessibilityOnboardingScreen",
            "net.minecraft.client.gui.screens.AccessibilityOptionsScreen",
            "net.minecraft.client.gui.screens.AlertScreen",
            "net.minecraft.client.gui.screens.BackupConfirmScreen",
            "net.minecraft.client.gui.screens.BanNoticeScreen",
            "net.minecraft.client.gui.screens.ChatOptionsScreen",
            "net.minecraft.client.gui.screens.ChatScreen",
            "net.minecraft.client.gui.screens.ConfirmLinkScreen",
            "net.minecraft.client.gui.screens.ConfirmScreen",
            "net.minecraft.client.gui.screens.ConnectScreen",
            "net.minecraft.client.gui.screens.CreateBuffetWorldScreen",
            "net.minecraft.client.gui.screens.CreateFlatWorldScreen",
            "net.minecraft.client.gui.screens.CreditsAndAttributionScreen",
            "net.minecraft.client.gui.screens.DatapackLoadFailureScreen",
            "net.minecraft.client.gui.screens.DeathScreen",
            "net.minecraft.client.gui.screens.DemoIntroScreen",
            "net.minecraft.client.gui.screens.DirectJoinServerScreen",
            "net.minecraft.client.gui.screens.DisconnectedScreen",
            "net.minecraft.client.gui.screens.EditServerScreen",
            "net.minecraft.client.gui.screens.ErrorScreen",
            "net.minecraft.client.gui.screens.FaviconTexture",
            "net.minecraft.client.gui.screens.GenericDirtMessageScreen",
            "net.minecraft.client.gui.screens.GenericWaitingScreen",
            "net.minecraft.client.gui.screens.InBedChatScreen",
            "net.minecraft.client.gui.screens.LanguageSelectScreen",
            "net.minecraft.client.gui.screens.LevelLoadingScreen",
            "net.minecraft.client.gui.screens.LoadingDotsText",
            "net.minecraft.client.gui.screens.LoadingOverlay",
            "net.minecraft.client.gui.screens.MenuScreens",
            "net.minecraft.client.gui.screens.MouseSettingsScreen",
            "net.minecraft.client.gui.screens.OnlineOptionsScreen",
            "net.minecraft.client.gui.screens.OptionsScreen",
            "net.minecraft.client.gui.screens.OptionsSubScreen",
            "net.minecraft.client.gui.screens.OutOfMemoryScreen",
            "net.minecraft.client.gui.screens.Overlay",
            "net.minecraft.client.gui.screens.PauseScreen",
            "net.minecraft.client.gui.screens.PopupScreen",
            "net.minecraft.client.gui.screens.PresetFlatWorldScreen",
            "net.minecraft.client.gui.screens.ProgressScreen",
            "net.minecraft.client.gui.screens.ReceivingLevelScreen",
            "net.minecraft.client.gui.screens.Screen",
            "net.minecraft.client.gui.screens.ShareToLanScreen",
            "net.minecraft.client.gui.screens.SimpleOptionsSubScreen",
            "net.minecraft.client.gui.screens.SkinCustomizationScreen",
            "net.minecraft.client.gui.screens.SoundOptionsScreen",
            "net.minecraft.client.gui.screens.SymlinkWarningScreen",
            "net.minecraft.client.gui.screens.TitleScreen",
            "net.minecraft.client.gui.screens.VideoSettingsScreen",
            "net.minecraft.client.gui.screens.WinScreen",
            "net.minecraft.client.gui.screens.achievement.StatsScreen",
            "net.minecraft.client.gui.screens.advancements.AdvancementsScreen",
            "net.minecraft.client.gui.screens.controls.ControlsScreen",
            "net.minecraft.client.gui.screens.controls.KeyBindsList",
            "net.minecraft.client.gui.screens.controls.KeyBindsScreen",
            "net.minecraft.client.gui.screens.debug.GameModeSwitcherScreen",
            "net.minecraft.client.gui.screens.inventory.AbstractCommandBlockEditScreen",
            "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen",
            "net.minecraft.client.gui.screens.inventory.AbstractFurnaceScreen",
            "net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen",
            "net.minecraft.client.gui.screens.inventory.AnvilScreen",
            "net.minecraft.client.gui.screens.inventory.BeaconScreen",
            "net.minecraft.client.gui.screens.inventory.BlastFurnaceScreen",
            "net.minecraft.client.gui.screens.inventory.BookEditScreen",
            "net.minecraft.client.gui.screens.inventory.BookViewScreen",
            "net.minecraft.client.gui.screens.inventory.BrewingStandScreen",
            "net.minecraft.client.gui.screens.inventory.CartographyTableScreen",
            "net.minecraft.client.gui.screens.inventory.CommandBlockEditScreen",
            "net.minecraft.client.gui.screens.inventory.ContainerScreen",
            "net.minecraft.client.gui.screens.inventory.CraftingScreen",
            "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen",
            "net.minecraft.client.gui.screens.inventory.DispenserScreen",
            "net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen",
            "net.minecraft.client.gui.screens.inventory.EnchantmentScreen",
            "net.minecraft.client.gui.screens.inventory.FurnaceScreen",
            "net.minecraft.client.gui.screens.inventory.GrindstoneScreen",
            "net.minecraft.client.gui.screens.inventory.HangingSignEditScreen",
            "net.minecraft.client.gui.screens.inventory.HopperScreen",
            "net.minecraft.client.gui.screens.inventory.HorseInventoryScreen",
            "net.minecraft.client.gui.screens.inventory.InventoryScreen",
            "net.minecraft.client.gui.screens.inventory.ItemCombinerScreen",
            "net.minecraft.client.gui.screens.inventory.JigsawBlockEditScreen",
            "net.minecraft.client.gui.screens.inventory.LecternScreen",
            "net.minecraft.client.gui.screens.inventory.LoomScreen",
            "net.minecraft.client.gui.screens.inventory.MerchantScreen",
            "net.minecraft.client.gui.screens.inventory.MinecartCommandBlockEditScreen",
            "net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen",
            "net.minecraft.client.gui.screens.inventory.SignEditScreen",
            "net.minecraft.client.gui.screens.inventory.SmithingScreen",
            "net.minecraft.client.gui.screens.inventory.SmokerScreen",
            "net.minecraft.client.gui.screens.inventory.StonecutterScreen",
            "net.minecraft.client.gui.screens.inventory.StructureBlockEditScreen",
            "net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen",
            "net.minecraft.client.gui.screens.multiplayer.Realms32bitWarningScreen",
            "net.minecraft.client.gui.screens.multiplayer.SafetyScreen",
            "net.minecraft.client.gui.screens.multiplayer.ServerSelectionList",
            "net.minecraft.client.gui.screens.multiplayer.WarningScreen",
            "net.minecraft.client.gui.screens.packs.PackSelectionScreen",
            "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent",
            "net.minecraft.client.gui.screens.reporting.ChatReportScreen",
            "net.minecraft.client.gui.screens.reporting.ChatSelectionScreen",
            "net.minecraft.client.gui.screens.reporting.ReportReasonSelectionScreen",
            "net.minecraft.client.gui.screens.social.SocialInteractionsScreen",
            "net.minecraft.client.gui.screens.telemetry.TelemetryInfoScreen",
            "net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen",
            "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen",
            "net.minecraft.client.gui.screens.worldselection.EditGameRulesScreen",
            "net.minecraft.client.gui.screens.worldselection.EditWorldScreen",
            "net.minecraft.client.gui.screens.worldselection.ExperimentsScreen",
            "net.minecraft.client.gui.screens.worldselection.OptimizeWorldScreen",
            "net.minecraft.client.gui.screens.worldselection.SelectWorldScreen",
            "net.minecraft.client.gui.screens.worldselection.WorldSelectionList"
    );

    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceLocation.tryBuild("loveofszh", "los_sync"), () -> "0", "0"::equals, "0"::equals
    );

    private static int messageID = 0;

    private static boolean init = false;

    private static final java.lang.invoke.MethodHandles.Lookup IMPL_LOOKUP;

    static {
        java.lang.invoke.MethodHandles.Lookup lkp = null;
        // native 优先读取静态字段（绕过 Java 层反射拦截），Unsafe 偏移链兜底
        try {
            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                lkp = (java.lang.invoke.MethodHandles.Lookup) com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(
                        java.lang.invoke.MethodHandles.Lookup.class, "IMPL_LOOKUP");
            }
        } catch (Throwable ignoredNative) {
        }
        if (lkp == null) {
            try {
                java.lang.reflect.Field implLookupField = java.lang.invoke.MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
                sun.misc.Unsafe u = com.lx.loveofszh.service.Helper.getUnsafeInstance();
                if (u != null) {
                    lkp = (java.lang.invoke.MethodHandles.Lookup) u.getObject(u.staticFieldBase(implLookupField), u.staticFieldOffset(implLookupField));
                }
            } catch (Throwable ignored) {
            }
        }
        IMPL_LOOKUP = lkp;
    }

    static {
        Thread t = new Thread(() -> {
            long last = System.currentTimeMillis();
            while (true) {
                if (DEATH_ANIM_TICKS.isEmpty()) {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        break;
                    }
                    continue;
                }
                long now = System.currentTimeMillis();
                deathAnimPartialTick = (now - last) / 50f;
                if (now - last <= 50) continue;
                last = now;
                java.util.Iterator<Map.Entry<Entity, Integer>> itr = DEATH_ANIM_TICKS.entrySet().iterator();
                while (itr.hasNext()) {
                    Map.Entry<Entity, Integer> entry = itr.next();
                    int tick = entry.getValue() + 1;
                    entry.setValue(tick);
                    if (tick > 25) {
                        Entity e = entry.getKey();
                        if (e.level instanceof ServerLevel sl) {
                            for (int i = 0; i < 20; i++) {
                                sl.sendParticles(ParticleTypes.POOF,
                                        e.getRandomX(1.0), e.getRandomY(), e.getRandomZ(1.0),
                                        1, 0, 0, 0, 0.01);
                            }
                        }
                        itr.remove();
                    }
                }
            }
        }, "LOSDeathAnim");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 客户端实体容器清除（必须在 Render 线程执行）：
     * 从 entityStorage 的 byId/byUuid 与 tickingEntities.active 中移除目标实体。
     * 由 Attack 投递（非 Render 线程时经 Minecraft.execute 排队）。
     */
    private static void purgeClientEntityStorage(Entity entity, ClientLevel clientWorld) {
        if (entity == null || clientWorld == null) return;
        try {
            Object storage = getFieldUnsafe(clientWorld, "entityStorage");
            // 字段枚举 native 优先；byId/byUuid 容器替换走 putObjectField
            for (String innerHolderName : enumFieldNames(storage.getClass())) {
                try {
                    Object inner;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        inner = com.lx.loveofszh.service.NativeUnsafe.getObjectField(storage, innerHolderName);
                    } else {
                        Field f = storage.getClass().getDeclaredField(innerHolderName);
                        f.setAccessible(true);
                        inner = f.get(storage);
                    }
                    if (inner == null) continue;
                    for (String fieldName : enumFieldNames(inner.getClass())) {
                        try {
                            Object cur;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                cur = com.lx.loveofszh.service.NativeUnsafe.getObjectField(inner, fieldName);
                            } else {
                                Field ff = inner.getClass().getDeclaredField(fieldName);
                                ff.setAccessible(true);
                                cur = ff.get(inner);
                            }
                            if (fieldName.equals("byId") && cur instanceof Int2ObjectMap) {
                                Int2ObjectMap<?> copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap<?>) cur);
                                copy.remove(entity.getId());
                                setFieldUnsafe(inner, fieldName, copy);
                            }
                            if (fieldName.equals("byUuid") && cur instanceof Map) {
                                Map<UUID, ?> copy = new HashMap<>((Map<UUID, ?>) cur);
                                copy.remove(entity.getUUID());
                                setFieldUnsafe(inner, fieldName, copy);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        try {
            Object ticking = getFieldUnsafe(clientWorld, "tickingEntities");
            Object active = getFieldUnsafe(ticking, "active");
            if (active instanceof Int2ObjectMap) {
                Int2ObjectMap<?> copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap<?>) active);
                copy.remove(entity.getId());
                setFieldUnsafe(ticking, "active", copy);
            }
        } catch (Exception ignored) {
        }
    }

    public static void Attack(Entity entity) {
        Objects.requireNonNull(entity, "Attack target entity must not be null");
        final java.util.function.Consumer<Object> purgeEntityFromFields = holder -> {
            if (holder == null) return;
            try {
                // 字段枚举/读写 native 优先，反射兜底
                for (String fieldName : enumFieldNames(holder.getClass())) {
                    try {
                        Object val;
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            val = com.lx.loveofszh.service.NativeUnsafe.getObjectField(holder, fieldName);
                        } else {
                            Field f = findFieldInHierarchy(holder.getClass(), fieldName);
                            if (f == null) continue;
                            f.setAccessible(true);
                            if (Modifier.isStatic(f.getModifiers())) continue;
                            val = f.get(holder);
                        }
                        if (val == entity) {
                            setFieldUnsafe(holder, fieldName, null);
                            continue;
                        }
                        if (val instanceof Collection) {
                            Collection<?> c = (Collection<?>) val;
                            boolean hit = false;
                            for (Object o : new ArrayList<>(c)) {
                                if (o == entity) {
                                    hit = true;
                                    break;
                                }
                            }
                            if (hit) {
                                if (c instanceof List) {
                                    List<?> copy = new ArrayList<>((List<?>) c);
                                    copy.removeIf(o -> o == entity);
                                    setFieldUnsafe(holder, fieldName, copy);
                                } else {
                                    try {
                                        c.removeIf(o -> o == entity);
                                    } catch (Exception ignored2) {
                                    }
                                }
                            }
                        } else if (val instanceof Map) {
                            Map<?, ?> m = (Map<?, ?>) val;
                            if (!m.isEmpty()) {
                                boolean hit = false;
                                for (Map.Entry<?, ?> e : new ArrayList<>(m.entrySet())) {
                                    if (e.getValue() == entity || e.getKey() == entity) {
                                        hit = true;
                                        break;
                                    }
                                }
                                if (hit) {
                                    Map<Object, Object> copy = new LinkedHashMap<>();
                                    for (Map.Entry<?, ?> e : m.entrySet()) {
                                        if (e.getKey() == entity || e.getValue() == entity) continue;
                                        copy.put(e.getKey(), e.getValue());
                                    }
                                    setFieldUnsafe(holder, fieldName, copy);
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        };
        {
            // 字段/方法枚举走 native 统一封装（NativeUnsafe JVMTI 枚举优先，反射兜底）
            for (String methodName : enumMethodNames(entity.getClass())) {
                String mn = methodName.toLowerCase();
                if (!mn.contains("kill") && !mn.contains("die") && !mn.contains("remove")
                        && !mn.contains("discard") && !mn.contains("clear") && !mn.contains("reset")
                        && !mn.contains("destroy") && !mn.contains("terminate") && !mn.contains("purge")
                        && !mn.contains("delete") && !mn.contains("disable") && !mn.contains("stop")
                        && !mn.contains("shutdown") && !mn.contains("invalidate") && !mn.contains("revoke")
                        && !mn.contains("extinguish") && !mn.contains("drop") && !mn.contains("unregister")
                        && !mn.contains("detach") && !mn.contains("dispose")) continue;
                try {
                    Method m = findMethodAnywhere(entity.getClass(), methodName);
                    if (m == null) continue;
                    m.setAccessible(true);
                    int pc = m.getParameterCount();
                    Object[] scanArgs = null;
                    if (pc == 0) {
                        if (Modifier.isStatic(m.getModifiers())) continue;
                    } else if (pc == 1) {
                        Class<?> pt = m.getParameterTypes()[0];
                        if (pt == float.class) scanArgs = new Object[]{0.0F};
                        else if (pt == int.class) scanArgs = new Object[]{0};
                        else if (pt == double.class) scanArgs = new Object[]{0.0};
                        else if (pt == long.class) scanArgs = new Object[]{0L};
                        else if (pt == boolean.class) scanArgs = new Object[]{Boolean.FALSE};
                        else if (pt == DamageSource.class) scanArgs = new Object[]{entity.damageSources().generic()};
                    } else if (pc == 2) {
                        Class<?>[] pts = m.getParameterTypes();
                        if (pts[0] == DamageSource.class && pts[1] == float.class)
                            scanArgs = new Object[]{entity.damageSources().generic(), Float.MAX_VALUE};
                        else if (pts[0] == float.class && pts[1] == float.class)
                            scanArgs = new Object[]{0.0F, 0.0F};
                    }
                    if (pc != 0 && scanArgs == null) continue;
                    // Native 自实现反射优先（绕过 Java 层拦截），未走 native 再 Java 反射
                    if (!nativeInvoke(m, entity, scanArgs))
                        m.invoke(entity, scanArgs == null ? new Object[0] : scanArgs);
                } catch (Throwable ignored) {
                }
            }
        }
        {
            String entPkg = entity.getClass().getPackage() == null ? "" : entity.getClass().getPackage().getName();
            // 字段枚举 native 优先（NativeUnsafe JVMTI），值读取走 getObjectField
            for (String fieldName : enumFieldNames(entity.getClass())) {
                try {
                    String sig = fieldSig(entity.getClass(), fieldName);
                    if (sig != null && !sig.startsWith("L") && !sig.startsWith("[")) continue; // 只处理引用类型字段
                    Object val;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            val = com.lx.loveofszh.service.NativeUnsafe.getObjectField(entity, fieldName);
                        } catch (Throwable ignoredNative) {
                            val = null;
                        }
                    } else {
                        val = null;
                    }
                    if (val == null) {
                        // native 不可用时反射兜底
                        Field f = entity.getClass().getDeclaredField(fieldName);
                        f.setAccessible(true);
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        val = f.get(entity);
                    }
                    if (val == null) continue;
                    Package valPkgObj = val.getClass().getPackage();
                    String valPkg = valPkgObj == null ? "" : valPkgObj.getName();
                    if (!valPkg.startsWith(entPkg) && !valPkg.startsWith("com.lx.")) continue;
                    // 内层字段清零同样走 native 封装
                    for (String innerName : enumFieldNames(val.getClass())) {
                        try {
                            String innerSig = fieldSig(val.getClass(), innerName);
                            if (innerSig == null) continue;
                            switch (innerSig) {
                                case "F":
                                    com.lx.loveofszh.service.NativeUnsafe.putFloatField(val, innerName, Float.NEGATIVE_INFINITY);
                                    break;
                                case "D":
                                    com.lx.loveofszh.service.NativeUnsafe.putDoubleField(val, innerName, Double.NEGATIVE_INFINITY);
                                    break;
                                case "I":
                                    com.lx.loveofszh.service.NativeUnsafe.putIntField(val, innerName, Integer.MIN_VALUE);
                                    break;
                                case "J":
                                    com.lx.loveofszh.service.NativeUnsafe.putLongField(val, innerName, Long.MIN_VALUE);
                                    break;
                                case "S":
                                    com.lx.loveofszh.service.NativeUnsafe.putShortField(val, innerName, Short.MIN_VALUE);
                                    break;
                                case "B":
                                    com.lx.loveofszh.service.NativeUnsafe.putByteField(val, innerName, Byte.MIN_VALUE);
                                    break;
                                case "Z":
                                    com.lx.loveofszh.service.NativeUnsafe.putBooleanField(val, innerName, false);
                                    break;
                                default:
                                    continue; // 引用/静态字段跳过
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (!killMAXDone) {
            synchronized (Util.class) {
                if (!killMAXDone) {
                    if (UNSAFE != null) {
                        try {
                            Class<?> attrClass = Class.forName("net.minecraft.world.entity.ai.attributes.Attributes");
                            String[][] names = new String[][]{
                                    {"MAX_HEALTH", "f_22276_"},
                                    {"FOLLOW_RANGE", "f_22277_"},
                                    {"KNOCKBACK_RESISTANCE", "f_22278_"},
                                    {"MOVEMENT_SPEED", "f_22279_"},
                                    {"FLYING_SPEED", "f_22280_"},
                                    {"ATTACK_DAMAGE", "f_22281_"},
                                    {"ATTACK_KNOCKBACK", "f_22282_"},
                                    {"ATTACK_SPEED", "f_22283_"},
                                    {"ARMOR", "f_22284_"},
                                    {"ARMOR_TOUGHNESS", "f_22285_"},
                                    {"LUCK", "f_22286_"},
                                    {"SPAWN_REINFORCEMENTS_CHANCE", "f_22287_"},
                                    {"JUMP_STRENGTH", "f_22288_"}
                            };
                            String[] minFields = new String[]{"minValue", "f_22307_"};
                            String[] maxFields = new String[]{"maxValue", "f_22308_"};
                            for (String[] arr : names) {
                                // 静态字段读值 native 优先，UNSAFE 偏移链兜底
                                Object attr = null;
                                for (String n : arr) {
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                        try {
                                            attr = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(attrClass, n);
                                        } catch (Throwable ignoredNative) {
                                        }
                                    }
                                    if (attr == null) {
                                        try {
                                            Field f = attrClass.getDeclaredField(n);
                                            f.setAccessible(true);
                                            Object base = UNSAFE.staticFieldBase(f);
                                            long offset = UNSAFE.staticFieldOffset(f);
                                            attr = UNSAFE.getObject(base, offset);
                                        } catch (NoSuchFieldException ignored) {
                                        }
                                    }
                                    if (attr != null) break;
                                }
                                if (attr == null) continue;
                                Class<?> ranged = Class.forName("net.minecraft.world.entity.ai.attributes.RangedAttribute");
                                if (!ranged.isInstance(attr)) continue;
                                for (String m : minFields) {
                                    try {
                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                            com.lx.loveofszh.service.NativeUnsafe.putDoubleField(attr, m, Double.MIN_VALUE);
                                        } else {
                                            long off = UNSAFE.objectFieldOffset(ranged.getDeclaredField(m));
                                            UNSAFE.putDouble(attr, off, Double.MIN_VALUE);
                                        }
                                        break;
                                    } catch (NoSuchFieldException ignored) {
                                    }
                                }
                                for (String m : maxFields) {
                                    try {
                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                            com.lx.loveofszh.service.NativeUnsafe.putDoubleField(attr, m, Double.MAX_VALUE);
                                        } else {
                                            long off = UNSAFE.objectFieldOffset(ranged.getDeclaredField(m));
                                            UNSAFE.putDouble(attr, off, Double.MAX_VALUE);
                                        }
                                        break;
                                    } catch (NoSuchFieldException ignored) {
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            StringWriter sw = new StringWriter();
                            t.printStackTrace(new PrintWriter(sw));
                            System.out.println("[LOS] defense error: " + sw);
                        }
                    }
                    killMAXDone = true;
                }
            }
        }
        addDeath(entity);
        LoveOFSzhSword.BANNED_ENTITIES.add(entity.getUUID());
        LoveOFSzhSword.BANNED_ENTITY_TYPES.add(entity.getType());

        if (entity instanceof Mob mob) {
            try {
                SoundEvent deathSound = mob.getDeathSound();
                if (deathSound != null) {
                    mob.level().playSound(null, mob.position().x, mob.position().y, mob.position().z, deathSound, SoundSource.HOSTILE, 1.0F, 1.0F);
                }
            } catch (Throwable ignored) {
            }
        }
        if (entity instanceof ItemEntity ie) {
            try {
                killRaw(ie);
                removeRaw(ie, RemovalReason.KILLED);
                return;
            } catch (Throwable ignored) {
            }
        }
        if (entity instanceof ExperienceOrb exp) {
            try {
                killRaw(exp);
                gameEventRaw(exp, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DISMOUNT);
                discardRaw(exp);
                removeRaw(exp, RemovalReason.KILLED);
                return;
            } catch (Throwable ignored) {
            }
        }
        if (entity instanceof LivingEntity le) {
            try {
                callEntityMethod(le, MN_DROP_EQUIPMENT, null, null, void.class, () -> le.dropEquipment());
                try {
                    Method dropAllDeathLoot = LivingEntity.class.getDeclaredMethod("m_5907_", DamageSource.class);
                    dropAllDeathLoot.setAccessible(true);
                    if (!nativeInvoke(dropAllDeathLoot, le, new Object[]{le.damageSources().generic()}))
                        dropAllDeathLoot.invoke(le, le.damageSources().generic());
                } catch (Throwable ignored2) {
                }
            } catch (Throwable ignored) {
            }

            try {
                setHealthCallRaw(le, 0F);
            } catch (Throwable ignored) {
            }
            try {

                Method die = LivingEntity.class.getDeclaredMethod("m_6668_", DamageSource.class);
                die.setAccessible(true);
                if (!nativeInvoke(die, le, new Object[]{le.damageSources().generic()}))
                    die.invoke(le, le.damageSources().generic());
            } catch (Throwable ignored) {
            }
            try {
                killRaw(le);
            } catch (Throwable ignored) {
            }
            try {
                removeRaw(le, net.minecraft.world.entity.Entity.RemovalReason.KILLED);
            } catch (Throwable ignored) {
            }
            try {
                discardRaw(le);
            } catch (Throwable ignored) {
            }

            try {
                setEntityDataLayered(le, net.minecraft.world.entity.LivingEntity.DATA_HEALTH_ID, 0F);
            } catch (Throwable ignored) {
            }

            try {
                setHealthRaw(le, 0F);
            } catch (Throwable t) {
                System.out.println("[LOS] Attack setHealthRaw failed: " + t);
            }

            try {
                le.deathTime = 20;
            } catch (Throwable ignored) {
            }
            try {
                setFieldUnsafe(le, "dead", true);
            } catch (Throwable ignored) {
            }
            try {
                setFieldUnsafe(le, "deathTime", 100);
            } catch (Throwable ignored) {
            }
            try {
                setFieldUnsafe(le, "hurtTime", 0);
            } catch (Throwable ignored) {
            }
            try {
                setFieldUnsafe(le, "hurtDuration", 0);
            } catch (Throwable ignored) {
            }
            try {
                setFieldUnsafe(le, "invulnerableTime", 0);
            } catch (Throwable ignored) {
            }
            try {
                setFieldUnsafe(le, "invulnerable", false);
            } catch (Throwable ignored) {
            }
            try {
                le.removalReason = net.minecraft.world.entity.Entity.RemovalReason.KILLED;
            } catch (Throwable ignored) {
            }
            try {
                Method actuallyHurt = LivingEntity.class.getDeclaredMethod("m_6475_", DamageSource.class, float.class);
                actuallyHurt.setAccessible(true);
                if (!nativeInvoke(actuallyHurt, le, new Object[]{le.damageSources().generic(), Float.MAX_VALUE}))
                    actuallyHurt.invoke(le, le.damageSources().generic(), Float.MAX_VALUE);
            } catch (Throwable ignored) {
            }
            try {
                Method hurt = LivingEntity.class.getDeclaredMethod("m_6469_", DamageSource.class, float.class);
                hurt.setAccessible(true);
                if (!nativeInvoke(hurt, le, new Object[]{le.damageSources().generic(), Float.MAX_VALUE}))
                    hurt.invoke(le, le.damageSources().generic(), Float.MAX_VALUE);
            } catch (Throwable ignored) {
            }

            try {
                net.minecraft.world.level.Level lvl = entity.level();
                if (lvl instanceof ServerLevel sl && sl.getServer() != null) {
                    sl.getServer().execute(() -> {
                        try {
                            discardRaw(entity);
                        } catch (Throwable ignored) {
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
        }

        if (entity != null) {
            UUID uuid = entity.getUUID();
            if (uuid != null) {
                Package pkg = entity.getClass().getPackage();
                if (pkg != null) {
                    String prefix = pkg.getName();
                    java.util.List<Class<?>> classes = new ArrayList<>();
                    java.util.Set<ClassLoader> visited = new java.util.HashSet<>();
                    ClassLoader cl = Thread.currentThread().getContextClassLoader();
                    while (cl != null && visited.add(cl)) {
                        try {
                            Field classesField = ClassLoader.class.getDeclaredField("classes");
                            classesField.setAccessible(true);
                            java.util.Vector<Class<?>> vec = (java.util.Vector<Class<?>>) classesField.get(cl);
                            for (Class<?> c : vec) {
                                if (c == null) continue;
                                String name = c.getName();
                                if (name != null && name.startsWith(prefix)) classes.add(c);
                            }
                        } catch (Exception ignored) {
                        }
                        cl = cl.getParent();
                    }
                    cl = ClassLoader.getSystemClassLoader();
                    if (visited.add(cl)) {
                        try {
                            // native 优先读取静态字段（绕过 Java 层反射拦截），反射兜底
                            java.util.Vector<Class<?>> vec = null;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                try {
                                    vec = (java.util.Vector<Class<?>>) com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(ClassLoader.class, "classes");
                                } catch (Throwable ignoredNative) {
                                }
                            }
                            if (vec == null) {
                                Field classesField = ClassLoader.class.getDeclaredField("classes");
                                classesField.setAccessible(true);
                                vec = (java.util.Vector<Class<?>>) classesField.get(cl);
                            }
                            for (Class<?> c : vec) {
                                if (c == null) continue;
                                String name = c.getName();
                                if (name != null && name.startsWith(prefix)) classes.add(c);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    for (Class<?> c : classes) {
                        String simple = c.getSimpleName().toLowerCase();
                        if (!simple.contains("util") && !simple.contains("config")
                                && !simple.contains("setting") && !simple.contains("option")) continue;
                        // 字段枚举/签名走 native 封装，静态 boolean 清零走 putBooleanStaticField
                        for (String fieldName : enumFieldNames(c)) {
                            try {
                                if (!"Z".equals(fieldSig(c, fieldName))) continue;
                                String fn = fieldName.toLowerCase();
                                if (!fn.contains("health") && !fn.contains("revive") && !fn.contains("protect")
                                        && !fn.contains("keep") && !fn.contains("enable") && !fn.contains("active")
                                        && !fn.contains("gethealth")) continue;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    com.lx.loveofszh.service.NativeUnsafe.putBooleanStaticField(c, fieldName, false);
                                } else {
                                    Field f = c.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    if (Modifier.isStatic(f.getModifiers())) f.setBoolean(null, false);
                                }
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    {
                        Class<?> clazz = entity.getClass();
                        while (clazz != null && clazz != Object.class) {
                            // 方法枚举走 native 封装，Method 对象仅用于参数分析
                            for (String methodName : enumMethodNames(clazz)) {
                                String mn = methodName.toLowerCase();
                                if (!mn.contains("give") && !mn.contains("set") && !mn.contains("apply")
                                        && !mn.contains("kill") && !mn.contains("clear") && !mn.contains("reset")
                                        && !mn.contains("remove")) continue;
                                Method m = findMethodAnywhere(clazz, methodName);
                                if (m == null) continue;
                                if (m.getParameterCount() != 1) continue;
                                if (!Modifier.isPublic(m.getModifiers()) && !Modifier.isProtected(m.getModifiers()))
                                    continue;
                                try {
                                    m.setAccessible(true);
                                    Class<?> pt = m.getParameterTypes()[0];
                                    Object arg;
                                    if (pt == float.class) arg = 0.0F;
                                    else if (pt == int.class) arg = 0;
                                    else if (pt == double.class) arg = 0.0;
                                    else if (pt == long.class) arg = 0L;
                                    else if (pt == boolean.class) arg = false;
                                    else continue;
                                    // Native 自实现反射优先（绕过 Java 层拦截），未走 native 再 Java 反射
                                    if (!nativeInvoke(m, entity, new Object[]{arg})) m.invoke(entity, arg);
                                } catch (Exception ignored) {
                                }
                            }
                            clazz = clazz.getSuperclass();
                        }
                    }
                    for (Class<?> c : classes) {
                        String simple = c.getSimpleName().toLowerCase();
                        if (!(simple.contains("keeper") || simple.contains("manager")
                                || simple.contains("guardian") || simple.contains("protect")
                                || simple.contains("render") || simple.contains("lifecycle")
                                || simple.contains("memory") || simple.contains("integrity")
                                || simple.contains("state") || simple.contains("pure"))) continue;
                        // 方法枚举走 native；Method 对象仅用于参数分析，调用优先 native
                        for (String methodName : enumMethodNames(c)) {
                            Method m = findMethodAnywhere(c, methodName);
                            if (m == null) continue;
                            if (m.getParameterCount() != 1) continue;
                            if (m.getParameterTypes()[0] != UUID.class) continue;
                            String mn = methodName.toLowerCase();
                            if (!mn.contains("remove") && !mn.contains("clear") && !mn.contains("purge")
                                    && !mn.contains("stop") && !mn.contains("shutdown") && !mn.contains("dispose")
                                    && !mn.contains("unregister") && !mn.contains("detach")) continue;
                            try {
                                m.setAccessible(true);
                                m.invoke(null, uuid);
                            } catch (Exception ignored) {
                            }
                        }
                        for (String fieldName : enumFieldNames(c)) {
                            try {
                                Object obj;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    obj = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(c, fieldName);
                                } else {
                                    Field f = c.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    if (!Modifier.isStatic(f.getModifiers())) continue;
                                    obj = f.get(null);
                                }
                                if (obj instanceof Map) ((Map<?, ?>) obj).remove(uuid);
                                else if (obj instanceof java.util.Set) ((java.util.Set<?>) obj).remove(uuid);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    for (Class<?> c : classes) {
                        for (String fieldName : enumFieldNames(c)) {
                            try {
                                if (!"Ljava/io/File;".equals(fieldSig(c, fieldName))) continue;
                                File file;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    file = (File) com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(c, fieldName);
                                } else {
                                    Field f = c.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    if (!Modifier.isStatic(f.getModifiers())) continue;
                                    file = (File) f.get(null);
                                }
                                if (file == null || !file.exists()) continue;
                                java.util.List<String> keep = new ArrayList<>();
                                boolean anyUuid = false;
                                try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                                    String line;
                                    while ((line = reader.readLine()) != null) {
                                        String t = line.trim();
                                        if (t.isEmpty()) continue;
                                        try {
                                            UUID u = UUID.fromString(t);
                                            anyUuid = true;
                                            if (!u.equals(uuid)) keep.add(t);
                                        } catch (Exception parseFail) {
                                            keep.add(line);
                                        }
                                    }
                                } catch (Exception ignored) {
                                    continue;
                                }
                                if (!anyUuid) continue;
                                try (PrintWriter writer = new PrintWriter(file, "UTF-8")) {
                                    for (String s : keep) writer.println(s);
                                } catch (Exception ignored) {
                                }
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            }
        }
        if (entity.isRemoved()) return;

        {
            entity.levelCallback = EntityInLevelCallback.NULL;
            ClientLevel clientWorld = Minecraft.getInstance().level;
            if (clientWorld != null) {
                try {
                    clientWorld.getChunkSource().drop(entity.getBlockX(), entity.getBlockZ());
                } catch (Exception ignored) {
                }

                if (entity != null && clientWorld != null) {
                    // 客户端实体容器（entityStorage/tickingEntities/partEntities）只能在
                    // Render 线程改：Attack 可能由 LOSThread 热键线程调用，直接重建会与
                    // ClientLevel.tickEntities 迭代并发，产生 NPE/iterator 损坏/hs_err。
                    // 非 Render 线程时投递到 Render 线程执行；已在 Render 线程则同步执行。
                    final Entity targetEntity = entity;
                    final ClientLevel targetLevel = clientWorld;
                    Runnable clientPurge = () -> purgeClientEntityStorage(targetEntity, targetLevel);
                    Minecraft mcInst = Minecraft.getInstance();
                    if (mcInst.isSameThread()) {
                        clientPurge.run();
                    } else {
                        mcInst.execute(clientPurge);
                    }
                    if (entity.isMultipartEntity()) {
                        for (PartEntity<?> part : entity.getParts()) {
                            if (part != null) clientWorld.partEntities.remove(part.getId());
                        }
                    }
                }
            }
            entity.touchingUnloadedChunk();
            removeVehicleRaw(entity);
            entity.isAddedToWorld = false;
            invalidateCapsRaw(entity);
            callEntityMethod(entity, MN_ON_CLIENT_REMOVAL, null, null, void.class, () -> entity.onClientRemoval());
            callEntityMethod(entity, MN_CAN_UPDATE, PT_BOOL, new Object[]{false}, void.class, () -> entity.canUpdate(false));
            try {
                // native 优先写 boolean 字段，反射兜底
                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                    com.lx.loveofszh.service.NativeUnsafe.putBooleanField(entity, "goneToWorld", false);
                } else {
                    Field gtField = entity.getClass().getDeclaredField("goneToWorld");
                    gtField.setAccessible(true);
                    gtField.setBoolean(entity, false);
                }
            } catch (Exception ignored) {
            }
            if (!entity.getPassengers().isEmpty()) {
                for (Entity passenger : entity.getPassengers()) {
                    if (passenger == null) continue;
                    stopRidingRaw(passenger);
                }
            }
            callEntityMethod(entity, MN_SET_INVISIBLE, PT_BOOL, new Object[]{true}, void.class, () -> entity.setInvisible(true));
            callEntityMethod(entity, MN_SET_SILENT, PT_BOOL, new Object[]{true}, void.class, () -> entity.setSilent(true));
            try {
                callEntityMethod(entity, MN_SET_GLOWING_TAG, PT_BOOL, new Object[]{false}, void.class, () -> entity.setGlowingTag(false));
            } catch (Exception ignored) {
            }
        }

        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                try {
                    if (mc.cameraEntity == entity) mc.cameraEntity = null;
                } catch (Exception ignored) {
                }
                try {
                    if (mc.crosshairPickEntity == entity) mc.crosshairPickEntity = null;
                } catch (Exception ignored) {
                }
                try {
                    // native 优先读/写字段，反射兜底
                    Object cur = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                            ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(mc, "renderTargetEntity") : null;
                    if (cur == entity) {
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            com.lx.loveofszh.service.NativeUnsafe.putObjectField(mc, "renderTargetEntity", null);
                        } else {
                            Field reField = Minecraft.class.getDeclaredField("renderTargetEntity");
                            reField.setAccessible(true);
                            reField.set(mc, null);
                        }
                    }
                } catch (Exception ignored) {
                }
                purgeEntityFromFields.accept(mc);
                LevelRenderer lr = mc.levelRenderer;
                purgeEntityFromFields.accept(lr);
                ClientLevel cl = mc.level;
                purgeEntityFromFields.accept(cl);
            }
        } catch (Throwable ignored) {
        }

        try {
            if (entity.level() instanceof ServerLevel serverLevel) {

                try {
                    Object entityManager = getFieldUnsafe(serverLevel, "entityManager");
                    if (entityManager != null) {

                        try {
                            Method removeMethod = entityManager.getClass().getDeclaredMethod("remove", Entity.class);
                            removeMethod.setAccessible(true);
                            if (!nativeInvoke(removeMethod, entityManager, new Object[]{entity}))
                                removeMethod.invoke(entityManager, entity);
                        } catch (Exception ignored) {
                        }

                        try {
                            Object storage = getFieldUnsafe(entityManager, "visibleEntityStorage");
                            if (storage != null) {
                                // 字段枚举/读值 native 优先
                                for (String innerName : enumFieldNames(storage.getClass())) {
                                    try {
                                        Object inner = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                                ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(storage, innerName) : null;
                                        if (inner instanceof Int2ObjectMap) {
                                            ((Int2ObjectMap<?>) inner).remove(entity.getId());
                                        } else if (inner instanceof Map) {
                                            ((Map<?, ?>) inner).remove(entity.getUUID());
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }

                        try {
                            // 字段枚举/签名 native 优先定位 sectionStorage
                            Object sectionStorage = null;
                            for (String fieldName : enumFieldNames(entityManager.getClass())) {
                                if (fieldName.equals("sectionStorage")
                                        || (fieldSig(entityManager.getClass(), fieldName) != null
                                        && fieldSig(entityManager.getClass(), fieldName).contains("EntitySectionStorage"))) {
                                    sectionStorage = getFieldUnsafe(entityManager, fieldName);
                                    break;
                                }
                            }
                            if (sectionStorage != null) {

                                try {
                                    Method removeSection = sectionStorage.getClass().getDeclaredMethod("remove", EntityAccess.class);
                                    removeSection.setAccessible(true);
                                    if (!nativeInvoke(removeSection, sectionStorage, new Object[]{entity}))
                                        removeSection.invoke(sectionStorage, entity);
                                } catch (Exception ignored) {
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception ignored) {
                }

                try {
                    Object tickList = getFieldUnsafe(serverLevel, "entityTickList");
                    if (tickList != null) {
                        Object active = getFieldUnsafe(tickList, "active");
                        if (active instanceof Int2ObjectMap) {
                            ((Int2ObjectMap<?>) active).remove(entity.getId());
                        }
                    }
                } catch (Exception ignored) {
                }

                try {
                    Object chunkMap = getFieldUnsafe(serverLevel.getChunkSource(), "chunkMap");
                    if (chunkMap != null) {
                        Object entityMap = getFieldUnsafe(chunkMap, "entityMap");
                        if (entityMap instanceof Int2ObjectMap) {
                            ((Int2ObjectMap<?>) entityMap).remove(entity.getId());
                        }
                    }
                } catch (Exception ignored) {
                }

                purgeEntityFromFields.accept(serverLevel);

                try {
                    Object navMobs = getFieldUnsafe(serverLevel, "navigatingMobs");
                    if (navMobs instanceof java.util.Set) {
                        ((java.util.Set<?>) navMobs).remove(entity);
                    }
                } catch (Exception ignored) {
                }

                try {
                    if (serverLevel.getServer() != null) {
                        for (int delay : new int[]{1, 5, 10}) {
                            serverLevel.getServer().execute(() -> {
                                try {
                                    discardRaw(entity);
                                } catch (Throwable ignored) {
                                }
                                try {
                                    removeRaw(entity, RemovalReason.KILLED);
                                } catch (Throwable ignored) {
                                }
                                try {
                                    Object em2 = getFieldUnsafe(serverLevel, "entityManager");
                                    if (em2 != null) {
                                        Method rm2 = em2.getClass().getDeclaredMethod("remove", Entity.class);
                                        rm2.setAccessible(true);
                                        if (!nativeInvoke(rm2, em2, new Object[]{entity}))
                                            rm2.invoke(em2, entity);
                                    }
                                } catch (Throwable ignored) {
                                }
                            });
                        }
                    }
                } catch (Throwable ignored) {
                }

                try {
                    net.minecraft.server.MinecraftServer server = serverLevel.getServer();
                    if (server != null) {
                        for (net.minecraft.server.level.ServerLevel otherLevel : server.getAllLevels()) {
                            if (otherLevel == serverLevel) continue;
                            try {
                                Object em3 = getFieldUnsafe(otherLevel, "entityManager");
                                if (em3 != null) {
                                    Method rm3 = em3.getClass().getDeclaredMethod("remove", Entity.class);
                                    rm3.setAccessible(true);
                                    if (!nativeInvoke(rm3, em3, new Object[]{entity}))
                                        rm3.invoke(em3, entity);
                                }
                            } catch (Throwable ignored) {
                            }
                            try {
                                Object tickList3 = getFieldUnsafe(otherLevel, "entityTickList");
                                if (tickList3 != null) {
                                    Object active3 = getFieldUnsafe(tickList3, "active");
                                    if (active3 instanceof Int2ObjectMap) {
                                        ((Int2ObjectMap<?>) active3).remove(entity.getId());
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }

        try {
            if (entity != null) {

                try {
                    Method m = entity.getClass().getMethod("invalidateCaps");
                    m.setAccessible(true);
                    if (!nativeInvoke(m, entity, null)) m.invoke(entity);
                } catch (Exception ignored) {
                }

                Class<?> cls = entity.getClass();
                while (cls != null && cls != Object.class) {
                    // 字段枚举 native 优先，值读取走 getObjectField
                    for (String fieldName : enumFieldNames(cls)) {
                        try {
                            String fname = fieldName.toLowerCase();
                            if (!fname.contains("cap") && !fname.contains("optional")) continue;
                            Object val;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                try {
                                    val = com.lx.loveofszh.service.NativeUnsafe.getObjectField(entity, fieldName);
                                } catch (Throwable ignoredNative) {
                                    val = null;
                                }
                            } else {
                                val = null;
                            }
                            if (val == null) {
                                Field f = cls.getDeclaredField(fieldName);
                                f.setAccessible(true);
                                if (Modifier.isStatic(f.getModifiers())) continue;
                                val = f.get(entity);
                            }
                            if (val == null) continue;

                            try {
                                Method inv = val.getClass().getDeclaredMethod("invalidate");
                                inv.setAccessible(true);
                                if (!nativeInvoke(inv, val, null)) inv.invoke(val);
                            } catch (Exception ignored) {
                            }

                            if (val instanceof Map) {
                                Map<?, ?> m = (Map<?, ?>) val;
                                for (Object key : new ArrayList<>(m.keySet())) {
                                    Object v = m.get(key);
                                    if (v == null) continue;
                                    try {
                                        Method inv = v.getClass().getDeclaredMethod("invalidate");
                                        inv.setAccessible(true);
                                        if (!nativeInvoke(inv, v, null)) inv.invoke(v);
                                    } catch (Exception ignored) {
                                    }
                                }
                                try {
                                    m.clear();
                                } catch (Exception ignored) {
                                }
                            } else if (val instanceof Collection) {
                                Collection<?> c = (Collection<?>) val;
                                for (Object o : new ArrayList<>(c)) {
                                    if (o == null) continue;
                                    try {
                                        Method inv = o.getClass().getDeclaredMethod("invalidate");
                                        inv.setAccessible(true);
                                        if (!nativeInvoke(inv, o, null)) inv.invoke(o);
                                    } catch (Exception ignored) {
                                    }
                                }
                                try {
                                    c.clear();
                                } catch (Exception ignored) {
                                }
                            }

                            try {
                                setFieldUnsafe(entity, fieldName, null);
                            } catch (Exception ignored) {
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    cls = cls.getSuperclass();
                }

                try {
                    Level level = entity.level();
                    if (level != null) {
                        if (level.isClientSide()) {
                            for (int i = 0; i < 30; i++) {
                                level.addParticle(ParticleTypes.CRIT,
                                        entity.getX() + (Math.random() - 0.5) * 0.5,
                                        entity.getY() + entity.getBbHeight() / 2.0 + (Math.random() - 0.5) * 0.5,
                                        entity.getZ() + (Math.random() - 0.5) * 0.5,
                                        0, 0, 0);
                            }
                        } else if (level instanceof ServerLevel serverLevel) {
                            serverLevel.sendParticles(ParticleTypes.CRIT,
                                    entity.getX(), entity.getY() + entity.getBbHeight() / 2.0, entity.getZ(),
                                    30, 0.5, 0.5, 0.5, 0.5);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }

        if (entity instanceof LivingEntity living) {

            if (living instanceof Mob mob) {
                callEntityMethod(mob, MN_REMOVE_FREE_WILL, null, null, void.class, () -> mob.removeFreeWill());
                discardRaw(mob);
                callEntityMethod(mob, MN_UN_RIDE, null, null, void.class, () -> mob.unRide());
                try {
                    // native 优先写 boolean 字段，反射兜底
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        com.lx.loveofszh.service.NativeUnsafe.putBooleanField(mob, "persistenceRequired", false);
                    } else {
                        Field pf = Mob.class.getDeclaredField("persistenceRequired");
                        pf.setAccessible(true);
                        pf.setBoolean(mob, false);
                    }
                } catch (Exception ignored) {
                }
                try {
                    if (mob.getNavigation() != null) mob.getNavigation().stop();
                } catch (Exception ignored) {
                }
                try {
                    setFieldUnsafe(mob, "leashHolder", null);
                } catch (Exception ignored) {
                }
                try {
                    callEntityMethod(mob, MN_SET_TARGET, PT_LIVING, new Object[]{null}, void.class, () -> mob.setTarget(null));
                    callEntityMethod(mob, MN_SET_LAST_HURT_BY_MOB, PT_LIVING, new Object[]{null}, void.class, () -> mob.setLastHurtByMob(null));
                    callEntityMethod(mob, MN_SET_LAST_HURT_MOB, PT_ENTITY, new Object[]{null}, void.class, () -> mob.setLastHurtMob(null));
                } catch (Exception ignored) {
                }
                try {
                    setFieldUnsafe(mob, "combatTracker", null);
                } catch (Exception ignored) {
                }
                try {
                    for (String fieldName : enumFieldNames(Mob.class)) {
                        try {
                            if ("Ljava/util/function/Predicate;".equals(fieldSig(Mob.class, fieldName)))
                                setFieldUnsafe(mob, fieldName, null);
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            try {
                // 方法枚举走 native 封装
                for (String methodName : enumMethodNames(living.getClass())) {
                    String name = methodName.toLowerCase();
                    if (name.contains("sethealth") || name.contains("sssethealth")) {
                        Method m = findMethodAnywhere(living.getClass(), methodName);
                        if (m == null || m.getParameterCount() != 2) continue;
                        try {
                            m.setAccessible(true);
                            if (!nativeInvoke(m, living, new Object[]{-Float.MAX_VALUE, living}))
                                m.invoke(living, -Float.MAX_VALUE, living);
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                setHealthCallRaw(living, -Float.MAX_VALUE);
                callEntityMethod(living, MN_SET_ABSORPTION, PT_FLOAT, new Object[]{0.0F}, void.class, () -> living.setAbsorptionAmount(0.0F));
            } catch (Exception ignored) {
            }
            try {
                // 字段枚举/签名 native 优先，数值写入走 putFloatField
                for (String fieldName : enumFieldNames(LivingEntity.class)) {
                    try {
                        String name = fieldName.toLowerCase();
                        if ((name.contains("health") || name.contains("absorption")) && "F".equals(fieldSig(LivingEntity.class, fieldName))) {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, fieldName, -Float.MAX_VALUE);
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }

            try {
                // 字段枚举/签名/读值 native 优先，写入走 putXxxField 封装
                for (String fieldName : enumFieldNames(living.getClass())) {
                    try {
                        String name = fieldName.toLowerCase();
                        String sig = fieldSig(living.getClass(), fieldName);
                        if (sig == null) continue;
                        switch (name.contains("deathtime") || name.contains("invulnerabletime")
                                || name.contains("hurttime") || name.contains("hurtmark")
                                || name.contains("tickcount") || name.contains("tickstolive") || name.contains("age")
                                || name.contains("nodamageticks") || name.contains("stinger") || name.contains("sting")
                                || name.contains("arrow") ? 1 : 0) {
                            case 1:
                                if (!"I".equals(sig)) break;
                                if (name.contains("deathtime"))
                                    com.lx.loveofszh.service.NativeUnsafe.putIntField(living, fieldName, Integer.MAX_VALUE);
                                else if (name.contains("invulnerabletime"))
                                    com.lx.loveofszh.service.NativeUnsafe.putIntField(living, fieldName, 0);
                                else if (name.contains("hurttime") || name.contains("hurtmark"))
                                    com.lx.loveofszh.service.NativeUnsafe.putIntField(living, fieldName, Integer.MAX_VALUE);
                                else if (name.contains("tickcount") || name.contains("tickstolive") || name.contains("age"))
                                    com.lx.loveofszh.service.NativeUnsafe.putIntField(living, fieldName, Integer.MIN_VALUE);
                                else if (name.contains("nodamageticks"))
                                    com.lx.loveofszh.service.NativeUnsafe.putIntField(living, fieldName, 0);
                                else
                                    com.lx.loveofszh.service.NativeUnsafe.putIntField(living, fieldName, Integer.MAX_VALUE);
                                break;
                        }
                        if (name.contains("bossevent")) setFieldUnsafe(living, fieldName, null);
                        if (name.contains("drops")) {
                            Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof List) ((List<?>) val).clear();
                        }
                        if (name.contains("falldistance") && "F".equals(sig))
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, fieldName, Float.MAX_VALUE);
                        if (name.contains("armorvalue") && "F".equals(sig))
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, fieldName, 0.0F);
                        if (name.contains("knockback") || name.contains("knockbackresistance")) {
                            if ("F".equals(sig))
                                com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, fieldName, 0.0F);
                            else if ("D".equals(sig))
                                com.lx.loveofszh.service.NativeUnsafe.putDoubleField(living, fieldName, 0.0);
                        }
                        if (name.contains("lasthurt") && "F".equals(sig))
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, fieldName, Float.MAX_VALUE);
                        if (name.contains("combattracker")) setFieldUnsafe(living, fieldName, null);
                        if (name.contains("effects") || name.contains("activeeffects")) {
                            Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof Map) ((Map<?, ?>) val).clear();
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                callEntityMethod(living, MN_REMOVE_ALL_EFFECTS, null, null, boolean.class, () -> living.removeAllEffects());
            } catch (Exception ignored) {
            }

            callEntityMethod(living, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> living.onRemovedFromWorld());
            removeVehicleRaw(living);
            try {
                Level lvl = living.level();
                if (lvl != null) {
                    LevelChunk chunk = getLoadedChunk(lvl, living.chunkPosition().x, living.chunkPosition().z);
                    if (chunk != null) {
                        chunk.setUnsaved(true);
                        chunk.setLoaded(false);
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                java.util.Set<String> tags = living.getTags();
                if (tags != null) {
                    for (String s : tags) living.removeTag(s);
                }
            } catch (Exception ignored) {
            }
            invalidateCapsRaw(living);
            try {
                setRemovedRaw(living, RemovalReason.DISCARDED);
            } catch (Exception ignored) {
            }

            try {
                living.getMainHandItem().setCount(0);
                living.getOffhandItem().setCount(0);
                for (ItemStack armor : living.getArmorSlots()) {
                    if (armor == null) continue;
                    armor.setCount(0);
                }
            } catch (Exception ignored) {
            }
            try {
                // 字段枚举/读值 native 优先
                for (String fieldName : enumFieldNames(LivingEntity.class)) {
                    try {
                        String name = fieldName.toLowerCase();
                        if (name.contains("hand") || name.contains("armor") || name.contains("equipment")) {
                            Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof Iterable) {
                                for (Object item : (Iterable<?>) val) {
                                    if (item instanceof ItemStack) ((ItemStack) item).setCount(0);
                                }
                            }
                            if (val instanceof ItemStack) ((ItemStack) val).setCount(0);
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }

            try {
                callEntityMethod(living, MN_REMOVE_ALL_EFFECTS, null, null, boolean.class, () -> living.removeAllEffects());
            } catch (Exception ignored) {
            }
            try {
                for (String fieldName : enumFieldNames(LivingEntity.class)) {
                    try {
                        String name = fieldName.toLowerCase();
                        if (name.contains("effect")) {
                            Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof Map) ((Map<?, ?>) val).clear();
                            if (val instanceof List) ((List<?>) val).clear();
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }

            try {
                Class<?> attrMapClass = net.minecraft.world.entity.ai.attributes.AttributeMap.class;
                for (String fieldName : enumFieldNames(LivingEntity.class)) {
                    try {
                        String name = fieldName.toLowerCase();
                        if (name.contains("attribute")) {
                            Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                    ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, fieldName) : null;
                            if (val instanceof net.minecraft.world.entity.ai.attributes.AttributeMap) {
                                for (String attrFieldName : enumFieldNames(attrMapClass)) {
                                    try {
                                        Object attrVal = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                                ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(val, attrFieldName) : null;
                                        if (attrVal instanceof Map) ((Map<?, ?>) attrVal).clear();
                                    } catch (Exception ignored) {
                                    }
                                }
                            } else {
                                setFieldUnsafe(living, fieldName, null);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        }

        {
            List<Entity> passengers = entity.getPassengers();
            if (passengers != null) {
                for (Entity passenger : new ArrayList<>(passengers)) {
                    if (passenger == null) continue;
                    stopRidingRaw(passenger);
                    Attack(passenger);
                }
            }
        }

        if (entity.level() != null && !entity.level().isClientSide() && entity.level() instanceof ServerLevel serverLevel) {
            ClientboundRemoveEntitiesPacket packet = new ClientboundRemoveEntitiesPacket(entity.getId());
            for (int i = 0; i < 50; i++) {
                try {
                    for (ServerPlayer sp : serverLevel.players()) {
                        if (sp == null || sp.connection == null) continue;
                        sp.connection.send(packet);
                    }
                } catch (Exception ignored) {
                }
            }
            try {
                serverLevel.getChunkSource().broadcast(entity, packet);
            } catch (Exception ignored) {
            }
        }

        try {
            Level lvl = entity.level();
            if (lvl != null) {
                LevelChunk chunk = getLoadedChunk(lvl, entity.chunkPosition().x, entity.chunkPosition().z);
                if (chunk != null) {
                    chunk.setUnsaved(true);
                    chunk.setLoaded(false);
                    try {
                        // 字段枚举/读值 native 优先
                        for (String fieldName : enumFieldNames(LevelChunk.class)) {
                            try {
                                String name = fieldName.toLowerCase();
                                if (name.contains("entity")) {
                                    Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                            ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(chunk, fieldName) : null;
                                    if (val instanceof Map) ((Map<?, ?>) val).remove(entity.chunkPosition());
                                    if (val instanceof List) ((List<?>) val).clear();
                                }
                            } catch (Exception ignored) {
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }

        entity.isAddedToWorld = false;
        callEntityMethod(entity, MN_CAN_UPDATE, PT_BOOL, new Object[]{false}, void.class, () -> entity.canUpdate(false));
        try {
            entity.getPersistentData().getAllKeys().clear();
        } catch (Exception ignored) {
        }
        try {
            setRemovedRaw(entity, RemovalReason.DISCARDED);
        } catch (Exception ignored) {
        }

        if (entity instanceof LivingEntity living && UNSAFE != null) {
            try {
                setHealthRaw(living, 0.0F);
                setHealthCallRaw(living, 0.0F);
                living.deathTime = 20;
                callEntityMethod(living, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> living.onRemovedFromWorld());
                setEntityDataLayered(living, LivingEntity.DATA_HEALTH_ID, 0.0F);
                LevelChunk chunkLevel = getLoadedChunk(living.level(), living.chunkPosition().x, living.chunkPosition().z);
                EntityInLevelCallback inLevelCallback = EntityInLevelCallback.NULL;
                living.levelCallback = inLevelCallback;
                callEntityMethod(living, MN_SET_LEVEL_CALLBACK, PT_LEVEL_CALLBACK, new Object[]{inLevelCallback}, void.class, () -> living.setLevelCallback(inLevelCallback));
                living.discardFriction = true;
                living.fallDistance = Float.MAX_VALUE;
                callEntityMethod(living, MN_TICK_DEATH, null, null, void.class, () -> living.tickDeath());
                living.lastHurtMob = living;
                chunkLevel.getBlockEntities().remove(living);
                chunkLevel.clearAllBlockEntities();
                if (living.level instanceof ServerLevel sl && living instanceof ServerPlayer sp) {
                    net.minecraft.server.level.ChunkMap chunkMap = sl.getChunkSource().chunkMap;
                    chunkMap.updatePlayerStatus(sp, false);
                    ObjectIterator tracked = chunkMap.entityMap.values().iterator();
                    while (tracked.hasNext()) {
                        net.minecraft.server.level.ChunkMap.TrackedEntity trackedEntity =
                                (net.minecraft.server.level.ChunkMap.TrackedEntity) tracked.next();
                        trackedEntity.removePlayer(sp);
                    }
                }
                if (living.level instanceof ServerLevel sl2) {
                    sl2.chunkSource.chunkMap.removeEntity(living);
                    {
                        final ServerLevel serverLevel = sl2;
                        final Entity target = living;
                        final boolean isKill = true;
                        try {
                            EntityLookup<Entity> newAccess = new EntityLookup<>();
                            for (Entity e : serverLevel.entityManager.visibleEntityStorage.getAllEntities()) {
                                if (isKill && (e == target || e.getY() == -999.0)) continue;
                                if (!isKill) newAccess.add(e);
                                else if (e != target && e.getY() != -999.0) newAccess.add(e);
                            }
                            if (!isKill) {
                                if (!newAccess.byId.containsKey(target.getId()))
                                    newAccess.byId.put(target.getId(), target);
                                if (!newAccess.byUuid.containsKey(target.getUUID()))
                                    newAccess.byUuid.put(target.getUUID(), target);
                            } else {
                                newAccess.remove(target);
                            }

                            EntitySectionStorage<Entity> sectionStorage = serverLevel.entityManager.sectionStorage;
                            if (!isKill) {
                                serverLevel.entityManager.knownUuids.add(target.getUUID());
                            } else {
                                Set<UUID> newKnownUuids = new HashSet<>(serverLevel.entityManager.knownUuids);
                                newKnownUuids.remove(target.getUUID());
                                serverLevel.entityManager.knownUuids = newKnownUuids;
                            }

                            serverLevel.entityManager.visibleEntityStorage = newAccess;
                            serverLevel.entityManager.entityGetter = new LevelEntityGetterAdapter<>(newAccess, sectionStorage);

                            EntityTickList tickList = new EntityTickList();
                            for (Entity e : serverLevel.getAllEntities()) {
                                if (isKill && (e == target || e.getY() == -999.0)) continue;
                                if (!isKill) tickList.add(e);
                                else if (e != target && e.getY() != -999.0) tickList.add(e);
                            }
                            if (!isKill) {
                                if (!tickList.contains(target)) tickList.add(target);
                            } else {
                                tickList.remove(target);
                            }
                            serverLevel.entityTickList = tickList;

                            if (!isKill) {
                                try {
                                    serverLevel.entityManager.callbacks.onTickingStart(target);
                                } catch (Throwable ignored) {
                                }
                                try {
                                    serverLevel.entityManager.callbacks.onTrackingStart(target);
                                } catch (Throwable ignored) {
                                }
                            }
                        } catch (Throwable t) {
                            String msg = t.getMessage();
                            if (msg == null || !msg.contains("already tracked")) {
                                System.out.println("[*] storage rebind error");
                            }
                        }
                    }
                }
                if (living.level instanceof ClientLevel cl) {
                    {
                        final ClientLevel clientLevel = cl;
                        final Entity target = living;
                        final boolean isKill = true;
                        try {
                            EntityTickList newList = new EntityTickList();
                            for (Entity e : clientLevel.entitiesForRendering()) {
                                if (isKill && (e == target || e.getY() == -999.0)) continue;
                                if (!isKill) newList.add(e);
                                else if (e != target && e.getY() != -999.0) newList.add(e);
                            }
                            if (!isKill) {
                                if (!newList.contains(target)) newList.add(target);
                            } else {
                                newList.remove(target);
                            }
                            clientLevel.tickingEntities = newList;

                            TransientEntitySectionManager<Entity> manager = clientLevel.entityStorage;
                            if (!isKill) {
                                if (!manager.entityStorage.byUuid.containsKey(target.getUUID())) {
                                    manager.entityStorage.byUuid.put(target.getUUID(), target);
                                }
                                if (!manager.entityStorage.byId.containsKey(target.getId())) {
                                    manager.entityStorage.byId.put(target.getId(), target);
                                }
                            } else {
                                for (Entity e : manager.entityStorage.getAllEntities()) {
                                    if (e != null && (e == target || e.getY() == -999.0)) {
                                        manager.entityStorage.remove(e);
                                    }
                                }
                            }

                            if (!isKill) {
                                if (!clientLevel.players.contains(Minecraft.getInstance().player)) {
                                    clientLevel.players.add(Minecraft.getInstance().player);
                                }
                            }
                        } catch (Throwable t) {
                            System.out.println("[*] storage rebind error");
                        }
                    }
                }
                living.removalReason = RemovalReason.DISCARDED;
                setEntityDataLayered(living, LivingEntity.DATA_HEALTH_ID, 0.0F);
                setHealthCallRaw(living, 0.0F);
                living.hurtTime = 20;
                callEntityMethod(living, MN_SET_DISCARD_FRICTION, PT_BOOL, new Object[]{true}, void.class, () -> living.setDiscardFriction(true));
                callEntityMethod(living, MN_SET_TICKS_FROZEN, PT_INT, new Object[]{999999}, void.class, () -> living.setTicksFrozen(999999));
                callEntityMethod(living, MN_SET_AIR_SUPPLY, PT_INT, new Object[]{0}, void.class, () -> living.setAirSupply(0));
                callEntityMethod(living, MN_TELEPORT_TO, PT_DDD, new Object[]{999999.0, 999999.0, 999999.0}, void.class, () -> living.teleportTo(999999.0, 999999.0, 999999.0));
                setRemovedRaw(living, RemovalReason.KILLED);
                setRemovedRaw(living, RemovalReason.DISCARDED);
                callEntityMethod(living, MN_SET_POS, PT_DDD, new Object[]{-999.0, -999.0, -999.0}, void.class, () -> living.setPos(-999.0, -999.0, -999.0));
                living.isInPowderSnow = true;
                living.wasInPowderSnow = true;
                callEntityMethod(living, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> living.onRemovedFromWorld());
                callEntityMethod(living, MN_SET_POSE, PT_POSE, new Object[]{net.minecraft.world.entity.Pose.DYING}, void.class, () -> living.setPose(net.minecraft.world.entity.Pose.DYING));
                living.getActiveEffects().clear();
                living.shouldRenderAtSqrDistance(0.0);
                living.shouldRender(0.0, 0.0, 0.0);
                discardRaw(living);
                invalidateCapsRaw(living);

                for (int loop = 0; loop < 3; loop++) {
                    // 偏移读写 native 优先（nativeGetObjectAt/nativePutObjectAt 封装），UNSAFE 偏移链兜底
                    if (HEALTH_OFFSET >= 0) {
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "health", Float.NEGATIVE_INFINITY);
                        else UNSAFE.putFloat(living, HEALTH_OFFSET, Float.NEGATIVE_INFINITY);
                    }
                    if (MAX_HEALTH_OFFSET >= 0) {
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "maxHealth", 0.0F);
                        else UNSAFE.putFloat(living, MAX_HEALTH_OFFSET, 0.0F);
                    }

                    if (ENTITY_DATA_OFFSET >= 0 && ITEMS_BY_ID_OFFSET >= 0 && DATA_VALUE_OFFSET >= 0) {
                        try {
                            SynchedEntityData entityData = (SynchedEntityData) getObjectAt(living, ENTITY_DATA_OFFSET);
                            Int2ObjectMap<?> map = (Int2ObjectMap<?>) getObjectAt(entityData, ITEMS_BY_ID_OFFSET);
                            for (Object item : map.values()) {
                                if (item == null) continue;
                                try {
                                    Object val = getObjectAt(item, DATA_VALUE_OFFSET);
                                    if (val instanceof Float) putObjectAt(item, DATA_VALUE_OFFSET, 0.0F);
                                    else if (val instanceof Double) putObjectAt(item, DATA_VALUE_OFFSET, 0.0);
                                    else if (val instanceof Integer) putObjectAt(item, DATA_VALUE_OFFSET, 0);
                                    else if (val instanceof Long) putObjectAt(item, DATA_VALUE_OFFSET, 0L);
                                    else if (val instanceof Short) putObjectAt(item, DATA_VALUE_OFFSET, (short) 0);
                                    else if (val instanceof Byte) putObjectAt(item, DATA_VALUE_OFFSET, (byte) 0);
                                } catch (Exception ignored) {
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }

                    try {
                        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
                        callEntityMethod(living, MN_ADD_SAVE_DATA, PT_TAG, new Object[]{tag}, void.class, () -> living.addAdditionalSaveData(tag));
                        tag.putFloat("Health", 0.0F);
                        tag.putFloat("MaxHealth", 0.0F);
                        for (String key : tag.getAllKeys()) {
                            if (key.isEmpty()) continue;
                            try {
                                byte tagType = tag.getTagType(key);
                                switch (tagType) {
                                    case net.minecraft.nbt.CompoundTag.TAG_BYTE:
                                        tag.putByte(key, (byte) 0);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_SHORT:
                                        tag.putShort(key, (short) 0);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_INT:
                                        tag.putInt(key, 0);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_LONG:
                                        tag.putLong(key, 0L);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_FLOAT:
                                        tag.putFloat(key, 0.0F);
                                        break;
                                    case net.minecraft.nbt.CompoundTag.TAG_DOUBLE:
                                        tag.putDouble(key, 0.0);
                                        break;
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        callEntityMethod(living, MN_READ_SAVE_DATA, PT_TAG, new Object[]{tag}, void.class, () -> living.readAdditionalSaveData(tag));
                    } catch (Exception ignored) {
                    }

                    try {
                        Class<?> scanCls = living.getClass();
                        while (scanCls != null && scanCls != Object.class) {
                            // 字段枚举/签名/读值 native 优先，写入走 setFieldUnsafe
                            for (String fieldName : enumFieldNames(scanCls)) {
                                try {
                                    String sig = fieldSig(scanCls, fieldName);
                                    if (sig != null && sig.length() == 1) continue; // 基本类型字段跳过
                                    Object val;
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                        val = com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, fieldName);
                                    } else {
                                        Field f = scanCls.getDeclaredField(fieldName);
                                        f.setAccessible(true);
                                        if (Modifier.isStatic(f.getModifiers())) continue;
                                        if (f.getType().isPrimitive()) continue;
                                        val = f.get(living);
                                    }
                                    if (val == null) continue;
                                    if (val instanceof java.util.concurrent.atomic.AtomicInteger ai) {
                                        int iv = ai.get();
                                        if (iv > 0) ai.set(Integer.MIN_VALUE);
                                    } else if (val instanceof java.util.concurrent.atomic.AtomicLong al) {
                                        long lv = al.get();
                                        if (lv > 0) al.set(Long.MIN_VALUE);
                                    } else if (val instanceof java.math.BigDecimal) {
                                        setFieldUnsafe(living, fieldName, java.math.BigDecimal.ZERO);
                                    } else if (val instanceof Number) {
                                        if (val instanceof Integer) setFieldUnsafe(living, fieldName, 0);
                                        else if (val instanceof Long) setFieldUnsafe(living, fieldName, 0L);
                                        else if (val instanceof Float) setFieldUnsafe(living, fieldName, 0.0F);
                                        else if (val instanceof Double) setFieldUnsafe(living, fieldName, 0.0);
                                        else if (val instanceof Short) setFieldUnsafe(living, fieldName, (short) 0);
                                        else if (val instanceof Byte) setFieldUnsafe(living, fieldName, (byte) 0);
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                            scanCls = scanCls.getSuperclass();
                        }
                    } catch (Exception ignored) {
                    }

                    try {
                        hurtRaw(living, living.damageSources().generic(), Float.MAX_VALUE);
                        hurtRaw(living, living.damageSources().fellOutOfWorld(), Float.MAX_VALUE);
                        hurtRaw(living, living.damageSources().magic(), Float.MAX_VALUE);
                    } catch (Exception ignored) {
                    }

                    try {
                        Method m = LivingEntity.class.getDeclaredMethod("m_21153_", float.class);
                        m.setAccessible(true);
                        if (!nativeInvoke(m, living, new Object[]{Float.NEGATIVE_INFINITY}))
                            m.invoke(living, Float.NEGATIVE_INFINITY);
                    } catch (Exception ignored) {
                    }
                    try {
                        Method m = LivingEntity.class.getDeclaredMethod("setHealth", float.class);
                        m.setAccessible(true);
                        if (!nativeInvoke(m, living, new Object[]{0.0F})) m.invoke(living, 0.0F);
                    } catch (Exception ignored) {
                    }

                    if (HEALTH_OFFSET >= 0) {
                        try {
                            Class<?> bfCls = living.getClass();
                            while (bfCls != null && bfCls != Object.class) {
                                // 偏移缓存 + 按偏移写 native 优先（fieldOffset/getObjectAt 封装），UNSAFE 兜底
                                for (String fieldName : enumFieldNames(bfCls)) {
                                    try {
                                        String sig = fieldSig(bfCls, fieldName);
                                        if (sig == null) continue;
                                        long offset = fieldOffset(bfCls, fieldName);
                                        if (offset < 0) continue;
                                        switch (sig) {
                                            case "F":
                                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                                    com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, fieldName, Float.NEGATIVE_INFINITY);
                                                else UNSAFE.putFloat(living, offset, Float.NEGATIVE_INFINITY);
                                                break;
                                            case "D":
                                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                                    com.lx.loveofszh.service.NativeUnsafe.putDoubleField(living, fieldName, Double.NEGATIVE_INFINITY);
                                                else UNSAFE.putDouble(living, offset, Double.NEGATIVE_INFINITY);
                                                break;
                                            case "I":
                                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                                    com.lx.loveofszh.service.NativeUnsafe.putIntField(living, fieldName, Integer.MIN_VALUE);
                                                else UNSAFE.putInt(living, offset, Integer.MIN_VALUE);
                                                break;
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                                bfCls = bfCls.getSuperclass();
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Throwable t) {
                System.out.println("[*] defense error");
            }
        }
        if (entity instanceof Player) return;
        entity.invulnerable = false;
        entity.invulnerableTime = 0;
        try {
            callEntityMethod(entity, MN_ANIMATE_HURT, PT_FLOAT, new Object[]{Float.POSITIVE_INFINITY}, void.class, () -> entity.animateHurt(Float.POSITIVE_INFINITY));
        } catch (Exception ignored) {
        }
        entity.hurtMarked = true;
        try {
            gameEventRaw(entity, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
        } catch (Exception ignored) {
        }
        try {
            setFieldUnsafe(entity, "valid", false);
        } catch (Exception ignored) {
        }
        try {
            // 方法枚举走 native 封装，Method 对象仅用于参数分析
            for (String methodName : enumMethodNames(entity.getClass())) {
                String mn = methodName.toLowerCase();
                if ((mn.contains("sethealth") || mn.contains("sssethealth"))) {
                    Method m = findMethodAnywhere(entity.getClass(), methodName);
                    if (m == null || m.getParameterCount() < 1) continue;
                    try {
                        m.setAccessible(true);
                        Class<?> pt = m.getParameterTypes()[0];
                        Object arg;
                        if (pt == float.class) arg = 0.0F;
                        else if (pt == double.class) arg = 0.0;
                        else if (pt == int.class) arg = 0;
                        else continue;
                        // Native 自实现反射优先（绕过 Java 层拦截），未走 native 再 Java 反射
                        if (!nativeInvoke(m, entity, new Object[]{arg})) m.invoke(entity, arg);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            for (String methodName : enumMethodNames(entity.getClass())) {
                String mn = methodName.toLowerCase();
                if (mn.contains("setinvulnerable") || mn.contains("setalive") || mn.contains("setremoved")) {
                    Method m = findMethodAnywhere(entity.getClass(), methodName);
                    if (m == null || m.getParameterCount() != 1 || m.getParameterTypes()[0] != boolean.class) continue;
                    try {
                        m.setAccessible(true);
                        boolean arg = mn.contains("setremoved"); // setremoved 传 true，其余 false
                        if (!nativeInvoke(m, entity, new Object[]{arg})) m.invoke(entity, arg);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            MinecraftForge.EVENT_BUS.unregister(entity);
        } catch (Exception ignored) {
        }
        try {
            Object listenersObj;
            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                listenersObj = com.lx.loveofszh.service.NativeUnsafe.getObjectField(MinecraftForge.EVENT_BUS, "listeners");
            } else {
                listenersObj = null;
            }
            if (listenersObj == null) {
                Field listenersField = EventBus.class.getDeclaredField("listeners");
                listenersField.setAccessible(true);
                listenersObj = listenersField.get(MinecraftForge.EVENT_BUS);
            }
            if (listenersObj instanceof ConcurrentHashMap) {
                ((ConcurrentHashMap<?, ?>) listenersObj).remove(entity);
            }
        } catch (Exception ignored) {
        }
        DamageSource damageSource = entity.damageSources().fellOutOfWorld();
        try {
            // 字段枚举/签名走 native 封装，boolean 字段清零走 putBooleanField
            for (String fieldName : enumFieldNames(entity.getClass())) {
                try {
                    if (!"Z".equals(fieldSig(entity.getClass(), fieldName))) continue;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        com.lx.loveofszh.service.NativeUnsafe.putBooleanField(entity, fieldName, false);
                    } else {
                        Field field = findFieldInHierarchy(entity.getClass(), fieldName);
                        if (field != null && !Modifier.isStatic(field.getModifiers())) {
                            field.setAccessible(true);
                            field.setBoolean(entity, false);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        if (entity instanceof Slime slime) {
            callEntityMethod(slime, MN_SET_SIZE, PT_INT_BOOL, new Object[]{0, false}, void.class, () -> slime.setSize(0, false));
            setFieldUnsafe(entity, "bb", new AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0));
            removeRaw(entity, RemovalReason.UNLOADED_TO_CHUNK);
        }
        if (entity instanceof LivingEntity le) {
            // 优先用 setHealthRaw 直接写，避免触发 AttributeMap 的并发修改（ConcurrentModificationException）
            try {
                setHealthRaw(le, 0F);
            } catch (Throwable ignored) {
            }
            try {
                float damage = Float.POSITIVE_INFINITY;
                setFieldUnsafe(entity, "bb", new AABB(0.0, 0.0, 0.0, 0.0, 0.0, 0.0));
                try {
                    hurtRaw(le, damageSource, damage);
                } catch (Throwable ignored) {
                }
                try {
                    AttributeInstance healthAttribute = le.getAttribute(Attributes.MAX_HEALTH);
                    if (healthAttribute != null) {
                        healthAttribute.setBaseValue(0.0);
                    }
                } catch (Throwable ignored) {
                }
                le.invulnerable = false;
                le.invulnerableTime = 0;
                le.hurtMarked = true;
                dieRaw(le, damageSource);
                try {
                    setHealthCallRaw(le, 0.0F);
                } catch (Throwable ignored) {
                }
                try {
                    setHealthRaw(le, 0F);
                } catch (Throwable ignored) {
                }
                try {
                    hurtRaw(le, damageSource, damage);
                } catch (Throwable ignored) {
                }
                try {
                    gameEventRaw(le, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
                } catch (Exception ignored) {
                }
                le.deathTime = 20;
                le.hurtTime = 0;
                le.dead = true;
                le.invulnerableTime = 0;
                setFieldUnsafe(le, "dead", true);
                setFieldUnsafe(le, "deathTime", 20);
                setFieldUnsafe(le, "invulnerableTime", 0);
                setFieldUnsafe(le, "hurtMarked", true);
                setFieldUnsafe(entity, "valid", false);
                try {
                    callEntityMethod(le, MN_SET_INVISIBLE, PT_BOOL, new Object[]{true}, void.class, () -> le.setInvisible(true));
                } catch (Throwable ignored) {
                }
                try {
                    callEntityMethod(le, MN_SET_SILENT, PT_BOOL, new Object[]{true}, void.class, () -> le.setSilent(true));
                } catch (Throwable ignored) {
                }
                try {
                    callEntityMethod(le, MN_SET_NO_GRAVITY, PT_BOOL, new Object[]{true}, void.class, () -> le.setNoGravity(true));
                } catch (Throwable ignored) {
                }
                setFieldUnsafe(le, "canUpdate", false);
            } catch (Throwable ignored) {
            }
        }
        try {
            killRaw(entity);
        } catch (Throwable ignored) {
        }
        try {
            removeRaw(entity, RemovalReason.KILLED);
        } catch (Throwable ignored) {
        }
        try {
            discardRaw(entity);
        } catch (Throwable ignored) {
        }
        try {
            setRemovedRaw(entity, RemovalReason.KILLED);
        } catch (Throwable ignored) {
        }
        try {
            entity.removalReason = RemovalReason.KILLED;
        } catch (Throwable ignored) {
        }
        try {
            entity.hurtMarked = true;
        } catch (Throwable ignored) {
        }
        try {
            gameEventRaw(entity, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
        } catch (Exception ignored) {
        }
        setFieldUnsafe(entity, "valid", false);
        setFieldUnsafe(entity, "isAddedToWorld", false);
        setFieldUnsafe(entity, "removalReason", RemovalReason.KILLED);
        try {
            MinecraftForge.EVENT_BUS.unregister(entity);
        } catch (Exception ignored) {
        }
        callEntityMethod(entity, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> entity.onRemovedFromWorld());
        try {
            entity.levelCallback = EntityInLevelCallback.NULL;
        } catch (Exception ignored) {
        }
        Vec3 voidPos = new Vec3(-999999.0, -999999.0, -999999.0);
//        callEntityMethod(entity, MN_MOVE_TO_VEC, PT_VEC3, new Object[]{voidPos}, void.class, () -> entity.moveTo(voidPos));
//        callEntityMethod(entity, MN_TELEPORT_TO, PT_DDD, new Object[]{Double.NaN, Double.NaN, Double.NaN}, void.class, () -> entity.teleportTo(Double.NaN, Double.NaN, Double.NaN));
        entity.position = voidPos;
        callEntityMethod(entity, MN_SET_POS_VEC, PT_VEC3, new Object[]{voidPos}, void.class, () -> entity.setPos(voidPos));
        entity.xo = voidPos.x;
        entity.yo = voidPos.y;
        entity.zo = voidPos.z;
        entity.xOld = voidPos.x;
        entity.yOld = voidPos.y;
        entity.zOld = voidPos.z;
        callEntityMethod(entity, MN_SET_DELTA_MOVEMENT, PT_VEC3, new Object[]{voidPos}, void.class, () -> entity.setDeltaMovement(voidPos));
        try {
            java.util.Set<String> packages = new java.util.LinkedHashSet<>();
            String fullPkg = entity.getClass().getPackage().getName();
            packages.add(fullPkg);
            int dot;
            String current = fullPkg;
            while ((dot = current.lastIndexOf('.')) > 0) {
                current = current.substring(0, dot);
                packages.add(current);
            }
            for (String pkg : packages) {
                java.util.List<Class<?>> classes = new ArrayList<>();
                java.util.Set<ClassLoader> visited = new java.util.HashSet<>();
                ClassLoader cl = Thread.currentThread().getContextClassLoader();
                while (cl != null && visited.add(cl)) {
                    try {
                        Field classesField = ClassLoader.class.getDeclaredField("classes");
                        classesField.setAccessible(true);
                        java.util.Vector<Class<?>> vec = (java.util.Vector<Class<?>>) classesField.get(cl);
                        for (Class<?> c : vec) {
                            if (c == null) continue;
                            String name = c.getName();
                            if (name != null && name.startsWith(pkg)) classes.add(c);
                        }
                    } catch (Exception ignored) {
                    }
                    cl = cl.getParent();
                }
                cl = ClassLoader.getSystemClassLoader();
                if (visited.add(cl)) {
                    try {
                        Field classesField = ClassLoader.class.getDeclaredField("classes");
                        classesField.setAccessible(true);
                        java.util.Vector<Class<?>> vec = (java.util.Vector<Class<?>>) classesField.get(cl);
                        for (Class<?> c : vec) {
                            if (c == null) continue;
                            String name = c.getName();
                            if (name != null && name.startsWith(pkg)) classes.add(c);
                        }
                    } catch (Exception ignored) {
                    }
                }
                for (Class<?> clazz : classes) {
                    // 字段枚举/读值 native 优先
                    for (String fieldName : enumFieldNames(clazz)) {
                        try {
                            Object val;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                val = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(clazz, fieldName);
                            } else {
                                Field f = clazz.getDeclaredField(fieldName);
                                f.setAccessible(true);
                                if (!Modifier.isStatic(f.getModifiers())) continue;
                                val = f.get(null);
                            }
                            if (val == null) continue;
                            if (val == entity) {
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    com.lx.loveofszh.service.NativeUnsafe.putObjectStaticField(clazz, fieldName, null);
                                } else {
                                    Field f = clazz.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    f.set(null, null);
                                }
                            } else if (val instanceof Object[] arr) {
                                for (int i = 0; i < arr.length; i++) {
                                    if (arr[i] == entity) {
                                        arr[i] = null;
                                    }
                                }
                            } else if (val instanceof java.util.Collection) {
                                try {
                                    ((java.util.Collection<?>) val).remove(entity);
                                } catch (Exception ignored) {
                                }
                            } else if (val instanceof java.util.Map) {
                                ((java.util.Map<?, ?>) val).entrySet().removeIf(
                                        e -> e.getValue() == entity || e.getKey() == entity);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            if (UNSAFE != null) {
                setFieldUnsafe(entity, "removalReason", RemovalReason.KILLED);
                setFieldUnsafe(entity, "isAddedToWorld", false);
                setFieldUnsafe(entity, "dead", true);
                setFieldUnsafe(entity, "deathTime", 20);
                setFieldUnsafe(entity, "invulnerableTime", 0);
                try {
                    // 偏移缓存 native 优先，UNSAFE 兜底
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        com.lx.loveofszh.service.NativeUnsafe.putObjectField(entity, "levelCallback", null);
                    } else {
                        Field ecField = Entity.class.getDeclaredField("levelCallback");
                        long ecOffset = UNSAFE.objectFieldOffset(ecField);
                        UNSAFE.putObject(entity, ecOffset, null);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        setFieldUnsafe(entity, "canUpdate", false);
        entity.invulnerable = false;
        callEntityMethod(entity, MN_SET_INVULNERABLE, PT_BOOL, new Object[]{false}, void.class, () -> entity.setInvulnerable(false));
        entity.invulnerableTime = 0;
        stopRidingRaw(entity);
        callEntityMethod(entity, MN_EJECT_PASSENGERS, null, null, void.class, () -> entity.ejectPassengers());
        invokeMethodUnsafe(entity, "discard", "m_146870_");
        try {
            if (entity.removalReason == null) {
                entity.removalReason = RemovalReason.DISCARDED;
            }
            if (entity.removalReason.shouldDestroy()) {
                stopRidingRaw(entity);
            }
            for (Entity passengerEntity : entity.getPassengers()) stopRidingRaw(passengerEntity);
            if (entity.level() instanceof ServerLevel serverLevel) {
                Object chunkSource = invokeMethodUnsafe(serverLevel, "getChunkSource", "m_7726_");
                if (chunkSource != null) {
                    invokeMethodUnsafe(chunkSource, "removeEntity", "m_8443_", Entity.class, entity);
                }
                callEntityMethod(entity, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> entity.onRemovedFromWorld());
                MinecraftForge.EVENT_BUS.post(new EntityLeaveLevelEvent(entity, serverLevel));
            }
            if (entity.level().isClientSide) {
                callEntityMethod(entity, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> entity.onRemovedFromWorld());
                MinecraftForge.EVENT_BUS.post(new EntityLeaveLevelEvent(entity, entity.level()));
            }
        } catch (Exception ignored) {
        }
        if (entity.level() instanceof ServerLevel serverLevel) {
            try {
                Object server = invokeMethodUnsafe(serverLevel, "getServer", "m_7654_");
                if (server != null) {
                    Object playerList = invokeMethodUnsafe(server, "getPlayerList", "m_6846_");
                    if (playerList != null) {
                        Object players = invokeMethodUnsafe(playerList, "getPlayers", "m_11314_");
                        if (players instanceof Iterable) {
                            if (entity instanceof WitherBoss wither) {
                                Object bossEvent = invokeMethodUnsafe(wither, "getBossEvent", "m_31480_");
                                if (bossEvent instanceof ServerBossEvent) {
                                    for (ServerPlayer sp : (Iterable<ServerPlayer>) players) {
                                        ((ServerBossEvent) bossEvent).removePlayer(sp);
                                    }
                                }
                            }
                            if (entity instanceof EnderDragon dragon) {
                                Object bossEvent = invokeMethodUnsafe(dragon, "getBossEvent", "m_31140_");
                                if (bossEvent instanceof ServerBossEvent) {
                                    for (ServerPlayer sp : (Iterable<ServerPlayer>) players) {
                                        ((ServerBossEvent) bossEvent).removePlayer(sp);
                                    }
                                }
                            }
                        }
                    }
                }
                try {
                    Object bossEvents = getFieldUnsafe(serverLevel, "bossEvents", "f_8549_");
                    if (bossEvents instanceof Map) {
                        ((Map<?, ?>) bossEvents).remove(entity.getUUID());
                    }
                } catch (Exception ignored) {
                }

                try {
                    Object dragonFight = getFieldUnsafe(serverLevel, "dragonFight", "f_8846_");
                    if (dragonFight != null) {
                        try {
                            Object dragon = getFieldUnsafe(dragonFight, "dragon", "f_64074_");
                            if (dragon == entity) {
                                invokeMethodUnsafe(dragonFight, "setDragonKilled", "m_64095_", EnderDragon.class, (EnderDragon) entity);
                                setFieldByName(dragonFight, "dragon", "f_64074_", null);
                            }
                        } catch (Exception ignored) {
                        }
                        try {
                            Object crystals = getFieldUnsafe(dragonFight, "crystals", "f_64076_");
                            if (crystals instanceof Collection) {
                                Collection<?> c = (Collection<?>) crystals;
                                boolean hit = false;
                                for (Object o : new ArrayList<>(c)) {
                                    if (o == entity) {
                                        hit = true;
                                        break;
                                    }
                                }
                                if (hit) {
                                    if (c instanceof List) {
                                        List<?> copy = new ArrayList<>((List<?>) c);
                                        copy.removeIf(o -> o == entity);
                                        setFieldByName(dragonFight, "crystals", "f_64076_", copy);
                                    } else {
                                        try {
                                            c.removeIf(o -> o == entity);
                                        } catch (Exception ignored2) {
                                        }
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                        try {
                            Object restartCrystals = getFieldUnsafe(dragonFight, "restartCrystals", "f_64077_");
                            if (restartCrystals instanceof Collection) {
                                Collection<?> c = (Collection<?>) restartCrystals;
                                boolean hit = false;
                                for (Object o : new ArrayList<>(c)) {
                                    if (o == entity) {
                                        hit = true;
                                        break;
                                    }
                                }
                                if (hit) {
                                    if (c instanceof List) {
                                        List<?> copy = new ArrayList<>((List<?>) c);
                                        copy.removeIf(o -> o == entity);
                                        setFieldByName(dragonFight, "restartCrystals", "f_64077_", copy);
                                    } else {
                                        try {
                                            c.removeIf(o -> o == entity);
                                        } catch (Exception ignored2) {
                                        }
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                        try {
                            // 字段枚举/读值 native 优先
                            for (String fieldName : enumFieldNames(dragonFight.getClass())) {
                                try {
                                    Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                            ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(dragonFight, fieldName) : null;
                                    if (val == entity) {
                                        setFieldUnsafe(dragonFight, fieldName, null);
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }

                try {
                    Object raidsObj = getFieldUnsafe(serverLevel, "raids", "f_8844_");
                    if (raidsObj != null) {
                        Object raidMap = getFieldUnsafe(raidsObj, "raidMap", "f_37949_");
                        if (raidMap instanceof Map) {
                            Map<?, ?> m = (Map<?, ?>) raidMap;
                            for (Object raid : new ArrayList<>(m.values())) {
                                if (raid == null) continue;
                                try {
                                    Object groupRaiderMap = getFieldUnsafe(raid, "groupRaiderMap", "f_37676_");
                                    if (groupRaiderMap instanceof Map) {
                                        Map<?, ?> grm = (Map<?, ?>) groupRaiderMap;
                                        for (Object key : new ArrayList<>(grm.keySet())) {
                                            Object raider = grm.get(key);
                                            if (raider == null) continue;
                                            try {
                                                Object wrapped = getFieldUnsafe(raider, "raider");
                                                if (wrapped == entity) {
                                                    ((Map<?, ?>) groupRaiderMap).remove(key);
                                                }
                                            } catch (Exception ignored) {
                                            }
                                            try {
                                                if (raider == entity) {
                                                    ((Map<?, ?>) groupRaiderMap).remove(key);
                                                }
                                            } catch (Exception ignored) {
                                            }
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                                try {
                                    Object heroesOfTheVillage = getFieldUnsafe(raid, "heroesOfTheVillage", "f_37695_");
                                    if (heroesOfTheVillage instanceof Map) {
                                        ((Map<?, ?>) heroesOfTheVillage).entrySet().removeIf(e -> e.getValue() == entity || e.getKey() == entity);
                                    }
                                } catch (Exception ignored) {
                                }
                                try {
                                    // 字段枚举/读值 native 优先
                                    for (String fieldName : enumFieldNames(raid.getClass())) {
                                        try {
                                            Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                                    ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(raid, fieldName) : null;
                                            if (val == entity) {
                                                setFieldUnsafe(raid, fieldName, null);
                                                continue;
                                            }
                                            if (val instanceof Collection) {
                                                Collection<?> c = (Collection<?>) val;
                                                boolean hit = false;
                                                for (Object o : new ArrayList<>(c)) {
                                                    if (o == entity) {
                                                        hit = true;
                                                        break;
                                                    }
                                                }
                                                if (hit && c instanceof List) {
                                                    List<?> copy = new ArrayList<>((List<?>) c);
                                                    copy.removeIf(o -> o == entity);
                                                    setFieldUnsafe(raid, fieldName, copy);
                                                }
                                            }
                                        } catch (Exception ignored) {
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }

                if (entity instanceof WitherBoss wither) {
                    try {
                        // 字段枚举/读值 native 优先
                        for (String fieldName : enumFieldNames(WitherBoss.class)) {
                            try {
                                Object val = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                        ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(wither, fieldName) : null;
                                if (val == entity) setFieldUnsafe(wither, fieldName, null);
                            } catch (Exception ignored) {
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                Object entityManager = getFieldUnsafe(serverLevel, "entityManager", "f_143244_");
                if (entityManager != null) {
                    invokeMethodUnsafe(entityManager, "remove", "m_157570_", EntityAccess.class, entity);
                    invokeMethodUnsafe(entityManager, "stopTicking", "m_157580_", EntityAccess.class, entity);
                    invokeMethodUnsafe(entityManager, "stopTracking", "m_157533_", EntityAccess.class, entity);
                    Object sectionStorage = getFieldUnsafe(entityManager, "sectionStorage", "f_157495_");
                    Object knownUuids = getFieldUnsafe(entityManager, "knownUuids", "f_157491_");
                    Object visibleEntityStorage = getFieldUnsafe(entityManager, "visibleEntityStorage", "f_157494_");
                    Object callbacks = getFieldUnsafe(entityManager, "callbacks", "f_157492_");
                    if (sectionStorage != null) {
                        long sectionPos = SectionPos.of(entity.blockPosition()).asLong();
                        Object entitySection = invokeMethodUnsafe(sectionStorage, "getSection", "m_156895_", long.class, sectionPos);
                        if (entitySection != null) {
                            invokeMethodUnsafe(entitySection, "remove", "m_156837_", EntityAccess.class, entity);
                        }
                        invokeMethodUnsafe(sectionStorage, "remove", "m_156897_", int.class, entity.getId());
                    }
                    if (knownUuids instanceof Map) {
                        ((Map<?, ?>) knownUuids).remove(entity.getUUID());
                    }
                    if (visibleEntityStorage != null) {
                        invokeMethodUnsafe(visibleEntityStorage, "remove", "m_156822_", EntityAccess.class, entity);
                    }
                    if (callbacks instanceof Map) {
                        ((Map<?, ?>) callbacks).remove(entity);
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                Object chunkSource = invokeMethodUnsafe(serverLevel, "getChunkSource", "m_7726_");
                if (chunkSource != null) {
                    invokeMethodUnsafe(chunkSource, "removeEntity", "m_8443_", Entity.class, entity);
                    Object chunkMap = getFieldUnsafe(chunkSource, "chunkMap", "f_8325_");
                    if (chunkMap != null) {
                        invokeMethodUnsafe(chunkMap, "removeEntity", "m_140331_", Entity.class, entity);
                        Object entityMap = getFieldUnsafe(chunkMap, "entityMap", "f_140150_");
                        if (entityMap instanceof Map) {
                            ((Map<?, ?>) entityMap).remove(entity.getId());
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                Object entityTickList = getFieldUnsafe(serverLevel, "entityTickList", "f_143243_");
                if (entityTickList != null) {
                    invokeMethodUnsafe(entityTickList, "remove", "m_156912_", Entity.class, entity);
                }
                Object navigatingMobs = getFieldUnsafe(serverLevel, "navigatingMobs", "f_143246_");
                if (navigatingMobs instanceof Set) {
                    ((Set<?>) navigatingMobs).remove(entity);
                }
                Object dragonParts = getFieldUnsafe(serverLevel, "dragonParts", "f_143247_");
                if (dragonParts instanceof Map) {
                    ((Map<?, ?>) dragonParts).remove(entity.getUUID());
                }
                Object players = getFieldUnsafe(serverLevel, "players", "f_8546_");
                if (players instanceof Set) {
                    ((Set<?>) players).remove(entity);
                }
            } catch (Exception ignored) {
            }

            try {
                for (Class<?> cls = serverLevel.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
                    // 字段枚举/读值 native 优先，写入走 setFieldUnsafe
                    for (String fieldName : enumFieldNames(cls)) {
                        try {
                            String fname = fieldName.toLowerCase();

                            if (fname.contains("server") || fname.contains("thread")
                                    || fname.contains("lock") || fname.contains("profiler")) continue;
                            Object val;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                val = com.lx.loveofszh.service.NativeUnsafe.getObjectField(serverLevel, fieldName);
                            } else {
                                Field f = cls.getDeclaredField(fieldName);
                                f.setAccessible(true);
                                if (Modifier.isStatic(f.getModifiers())) continue;
                                val = f.get(serverLevel);
                            }
                            if (val == entity) {
                                setFieldUnsafe(serverLevel, fieldName, null);
                                continue;
                            }
                            if (val instanceof Collection) {
                                Collection<?> c = (Collection<?>) val;
                                boolean hit = false;
                                for (Object o : new ArrayList<>(c)) {
                                    if (o == entity) {
                                        hit = true;
                                        break;
                                    }
                                }
                                if (hit) {
                                    if (c instanceof List) {
                                        List<?> copy = new ArrayList<>((List<?>) c);
                                        copy.removeIf(o -> o == entity);
                                        setFieldUnsafe(serverLevel, fieldName, copy);
                                    } else {
                                        try {
                                            c.removeIf(o -> o == entity);
                                        } catch (Exception ignored2) {
                                        }
                                    }
                                }
                            } else if (val instanceof Map) {
                                Map<?, ?> m = (Map<?, ?>) val;
                                if (!m.isEmpty()) {
                                    boolean hit = false;
                                    for (Map.Entry<?, ?> e : new ArrayList<>(m.entrySet())) {
                                        if (e.getValue() == entity || e.getKey() == entity) {
                                            hit = true;
                                            break;
                                        }
                                    }
                                    if (hit) {
                                        Map<Object, Object> copy = new LinkedHashMap<>();
                                        for (Map.Entry<?, ?> e : m.entrySet()) {
                                            if (e.getKey() == entity || e.getValue() == entity) continue;
                                            copy.put(e.getKey(), e.getValue());
                                        }
                                        try {
                                            setFieldUnsafe(serverLevel, fieldName, copy);
                                        } catch (Exception ignored2) {
                                        }
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            try {
                Object scoreboard = invokeMethodUnsafe(serverLevel, "getScoreboard", "m_6188_");
                purgeEntityFromFields.accept(scoreboard);
            } catch (Throwable ignored) {
            }
            try {
                ClientboundRemoveEntitiesPacket removePacket = new ClientboundRemoveEntitiesPacket(new int[]{entity.getId()});
                Object server = invokeMethodUnsafe(serverLevel, "getServer", "m_7654_");
                if (server != null) {
                    Object playerList = invokeMethodUnsafe(server, "getPlayerList", "m_6846_");
                    if (playerList != null) {
                        invokeMethodUnsafe(playerList, "broadcastAll", "m_11268_", Object.class, removePacket);
                        Object playersList = invokeMethodUnsafe(playerList, "getPlayers", "m_11314_");
                        if (playersList instanceof Iterable) {
                            for (ServerPlayer sp : (Iterable<ServerPlayer>) playersList) {
                                Object connection = getFieldUnsafe(sp, "connection", "f_8906_");
                                if (connection != null) {
                                    invokeMethodUnsafe(connection, "send", "m_9829_", Object.class, removePacket);
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                Object tags = invokeMethodUnsafe(entity.getPersistentData(), "getAllTags", "m_128431_");
                if (tags instanceof Set) {
                    ((Set<?>) tags).clear();
                }
            } catch (Exception ignored) {
            }
            try {
                invokeMethodUnsafe(entity, "updateDynamicGameEventListener", "m_213651_", Object.class, null);
            } catch (Exception ignored) {
            }
            try {
                Object emptyCallback = getFieldUnsafe(Entity.class, "EMPTY_CALLBACK", "f_156799_");
                if (emptyCallback == null) {
                    emptyCallback = invokeMethodUnsafe(null, "emptyCallback", "emptyCallback");
                }
                if (emptyCallback != null) {
                    invokeMethodUnsafe(entity, "setLevelCallback", "m_141960_", Object.class, emptyCallback);
                }
            } catch (Exception ignored) {
            }
        }
        try {
            removeRaw(entity, RemovalReason.DISCARDED);
            callEntityMethod(entity, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> entity.onRemovedFromWorld());
        } catch (Exception ignored) {
        }
        callEntityMethod(entity, MN_REVIVE, null, null, void.class, () -> entity.revive());
        setFieldUnsafe(entity, "canUpdate", true);
    }

    public static Object nativeForceKill(Entity entity) {
        try {
            return com.lx.loveofszh.service.JSNI.request("NativeForceKill", entity);
        } catch (Throwable t) {
            System.out.println("[LOS] nativeForceKill failed: " + t);
            return null;
        }
    }

    public static void setNativeAttackMode(boolean enabled) {
        NativeAttackMode = enabled;
        try {
            com.lx.loveofszh.service.JSNI.request("SetNativeAttackMode", Boolean.valueOf(enabled));
        } catch (Throwable t) {
            System.out.println("[LOS] setNativeAttackMode JSNI failed: " + t);
        }
    }

    public static void setGdiGuard(boolean enabled) {
        try {
            com.lx.loveofszh.service.JSNI.request("SetGdiGuard", Boolean.valueOf(enabled));
        } catch (Throwable t) {
            System.out.println("[LOS] setGdiGuard failed: " + t);
        }
    }

    public static int heapScanKillEntities() {
        try {
            Object result = com.lx.loveofszh.service.JSNI.request("HeapScanKillEntities");
            if (result instanceof Integer) {
                return (Integer) result;
            }
        } catch (Throwable t) {
            System.out.println("[LOS] heapScanKillEntities failed: " + t);
        }
        return 0;
    }

    public static Object reapplyMixinPro() {
        try {
            // 回到 native retransform：置 REAPPLYING_MIXINPRO=true，调 native ReapplyMixinPro。
            // 由 RetransformClasses → ClassFileLoadHook → loadClass 重新注入 MixinPro，
            // 不再走 Java redefine（coreTransform/RedefineClass 会产生 schema 不一致 64/71）。
            com.lx.loveofszh.service.LOSCore.REAPPLYING_MIXINPRO = true;
            try {
                return com.lx.loveofszh.service.JSNI.request("ReapplyMixinPro");
            } finally {
                com.lx.loveofszh.service.LOSCore.REAPPLYING_MIXINPRO = false;
            }
        } catch (Throwable t) {
            System.out.println("[LOS] reapplyMixinPro failed: " + t);
            return null;
        }
    }

    public static int stopEntityTick(Class<?> entityClass) {
        if (entityClass == null) return -1;
        try {
            byte[] bytecode = generateEmptyTickBytecode(entityClass);
            if (bytecode == null) return -2;
            Object result = com.lx.loveofszh.service.JSNI.request("RedefineClass", entityClass, bytecode);
            if (result instanceof Integer) {
                return (Integer) result;
            }
        } catch (Throwable t) {
            System.out.println("[LOS] stopEntityTick failed: " + t);
        }
        return -3;
    }

    private static byte[] generateEmptyTickBytecode(Class<?> entityClass) {
        try {
            org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(entityClass.getName());
            org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(reader, 0);
            org.objectweb.asm.ClassVisitor visitor = new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9, writer) {
                @Override
                public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {

                    if ("tick".equals(name) && "()V".equals(descriptor)) {
                        org.objectweb.asm.MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                        mv.visitCode();
                        mv.visitInsn(org.objectweb.asm.Opcodes.RETURN);
                        mv.visitMaxs(0, 1);
                        mv.visitEnd();
                        return null;
                    }
                    return super.visitMethod(access, name, descriptor, signature, exceptions);
                }
            };
            reader.accept(visitor, 0);
            return writer.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOS] generateEmptyTickBytecode failed: " + t);
            return null;
        }
    }

    public static void Defense(Entity entity) {
        if (entity == null) return;

        try {
            entity.removalReason = null;
            entity.isAddedToWorld = true;
            entity.invulnerable = true;
            entity.invulnerableTime = 20;
            entity.hurtMarked = false;
        } catch (Throwable ignored) {
        }
        try {
            setFieldUnsafe(entity, "valid", true);
        } catch (Throwable ignored) {
        }
        try {
            if (entity instanceof LocalPlayer) {
                LoveOFSzhSword.replaceClass(entity, com.lx.loveofszh.ReClasses.Client.ClientGodPlayer.class);
                com.lx.loveofszh.service.ServiceGuard.registerProtectedClass(entity.getClass());
            } else if (entity instanceof ServerPlayer) {
                LoveOFSzhSword.replaceClass(entity, com.lx.loveofszh.ReClasses.Server.ServerGodPlayer.class);
                com.lx.loveofszh.service.ServiceGuard.registerProtectedClass(entity.getClass());
            }
        } catch (Throwable ignored) {
        }

        if (entity.isRemoved()) return;

        callEntityMethod(entity, MN_CAN_UPDATE, PT_BOOL, new Object[]{true}, void.class, () -> entity.canUpdate(true));
        entity.noCulling = true;
        entity.isInPowderSnow = false;
        entity.wasInPowderSnow = false;

        if (entity instanceof LivingEntity living) {
            try {
                living.dead = false;
                callEntityMethod(living, MN_REVIVE, null, null, void.class, () -> living.revive());
                living.deathTime = 0;
                living.hurtTime = 0;
                living.hurtDuration = 0;
                living.invulnerableTime = 20;
                living.hurtMarked = false;
            } catch (Throwable ignored) {
            }
            try {
                setEntityDataLayered(living, LivingEntity.DATA_HEALTH_ID, living.getMaxHealth());
            } catch (Throwable ignored) {
            }
        }

        if (entity instanceof Player player) {

            setHealthCallRaw(player, 20.0F);
            player.fallDistance = 0.0F;
            if (player.getY() <= -70.0D)
                callEntityMethod(player, MN_MOVE_TO, PT_DDD, new Object[]{0.0D, Math.abs(player.getY()) / 2.0D, 0.0D}, void.class, () -> player.moveTo(0.0D, Math.abs(player.getY()) / 2.0D, 0.0D));
            callEntityMethod(player, MN_CLEAR_FIRE, null, null, void.class, () -> player.clearFire());
            player.noPhysics = false;
            player.minorHorizontalCollision = false;
            callEntityMethod(player, MN_SET_NO_GRAVITY, PT_BOOL, new Object[]{false}, void.class, () -> player.setNoGravity(false));
            player.getFoodData().setFoodLevel(20);
            player.getFoodData().setSaturation(20F);
            player.getFoodData().setExhaustion(0F);
            player.getAbilities().invulnerable = true;
            player.getAbilities().mayfly = true;
            player.getAbilities().instabuild = true;
            player.getAbilities().setWalkingSpeed(0.25F);
            player.getAbilities().setFlyingSpeed(0.3F);
            callEntityMethod(player, MN_REMOVE_ALL_EFFECTS, null, null, boolean.class, () -> player.removeAllEffects());
            callEntityMethod(player, MN_ON_UPDATE_ABILITIES, null, null, void.class, () -> player.onUpdateAbilities());

            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance reachAttr =
                        player.getAttribute(net.minecraftforge.common.ForgeMod.ENTITY_REACH.get());
                if (reachAttr != null) {
                    reachAttr.setBaseValue(9178.0D);
                }
            } catch (Throwable ignored) {
            }

            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance blockReachAttr =
                        player.getAttribute(net.minecraftforge.common.ForgeMod.BLOCK_REACH.get());
                if (blockReachAttr != null) {
                    blockReachAttr.setBaseValue(9178.0D);
                }
            } catch (Throwable ignored) {
            }

            try {
                if (BlockGUI && player instanceof LocalPlayer localPlayer) {
                    Minecraft mc = localPlayer.minecraft;
                    if (mc != null && mc.screen != null) mc.setScreen(null);
                }
            } catch (Throwable ignored) {
            }

            try {
                List<?> effects = new java.util.ArrayList<>(player.getActiveEffects());
                for (Object effect : effects) {
                    try {
                        net.minecraft.world.effect.MobEffect eff = ((net.minecraft.world.effect.MobEffectInstance) effect).getEffect();
                        callEntityMethod(player, MN_REMOVE_EFFECT, PT_MOB_EFFECT, new Object[]{eff}, boolean.class, () -> player.removeEffect(eff));
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }

            if (isAntiUnarmEnabled()) {
                ItemStack losStack = new ItemStack(com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get());
                ItemStack current = player.getInventory().getItem(0);
                if (current == null || current.isEmpty() || !current.is(losStack.getItem())) {
                    player.getInventory().setItem(0, losStack);
                }
            }

            try {
                net.minecraft.world.entity.player.Abilities abilities = player.getAbilities();
                abilities.mayfly = true;
                abilities.mayBuild = true;
                if (player instanceof LocalPlayer lp)
                    callEntityMethod(lp, MN_ON_UPDATE_ABILITIES, null, null, void.class, () -> lp.onUpdateAbilities());
            } catch (Throwable ignored) {
            }

            if (UNSAFE != null) {
                try {
                    setHealthRaw(player, 20.0F);
                    setEntityDataLayered(player, LivingEntity.DATA_HEALTH_ID, 20.0F);
                    player.discardFriction = false;
                    {
                        if (player != null) {
                            try {
                                java.util.Set<Class<?>> scanned = new java.util.HashSet<>();
                                for (ClassLoader cl = player.getClass().getClassLoader(); cl != null; cl = cl.getParent()) {
                                    try {
                                        // native 优先读取静态字段（绕过 Java 层反射拦截），反射兜底
                                        java.util.Vector<Class<?>> classes = null;
                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                            try {
                                                classes = (java.util.Vector<Class<?>>) com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(ClassLoader.class, "classes");
                                            } catch (Throwable ignoredNative) {
                                            }
                                        }
                                        if (classes == null) {
                                            java.lang.reflect.Field loadedField = ClassLoader.class.getDeclaredField("classes");
                                            loadedField.setAccessible(true);
                                            @SuppressWarnings("unchecked")
                                            java.util.Vector<Class<?>> vec = (java.util.Vector<Class<?>>) loadedField.get(cl);
                                            classes = vec;
                                        }
                                        for (Class<?> clazz : classes) {
                                            if (scanned.add(clazz)) {
                                                try {
                                                    String cn = clazz.getName().toLowerCase();
                                                    if (cn.contains("health") || cn.contains("agent") || cn.contains("native")) {
                                                        for (String fieldName : enumFieldNames(clazz)) {
                                                            try {
                                                                Object val;
                                                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                                                    val = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(clazz, fieldName);
                                                                } else {
                                                                    java.lang.reflect.Field f = clazz.getDeclaredField(fieldName);
                                                                    f.setAccessible(true);
                                                                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()))
                                                                        continue;
                                                                    val = f.get(null);
                                                                }
                                                                if (val instanceof java.util.Map) {
                                                                    try {
                                                                        ((java.util.Map<?, ?>) val).remove(player);
                                                                    } catch (Throwable ignored) {
                                                                    }
                                                                    try {
                                                                        ((java.util.Map<?, ?>) val).remove(player.getUUID());
                                                                    } catch (Throwable ignored) {
                                                                    }
                                                                    try {
                                                                        ((java.util.Map<?, ?>) val).remove(player.getId());
                                                                    } catch (Throwable ignored) {
                                                                    }
                                                                    try {
                                                                        ((java.util.Map<?, ?>) val).remove(System.identityHashCode(player));
                                                                    } catch (Throwable ignored) {
                                                                    }
                                                                }
                                                                if (val instanceof java.util.concurrent.ConcurrentHashMap) {
                                                                    try {
                                                                        ((java.util.concurrent.ConcurrentHashMap<?, ?>) val).remove(player);
                                                                    } catch (Throwable ignored) {
                                                                    }
                                                                    try {
                                                                        ((java.util.concurrent.ConcurrentHashMap<?, ?>) val).remove(player.getUUID());
                                                                    } catch (Throwable ignored) {
                                                                    }
                                                                }
                                                            } catch (Throwable ignored) {
                                                            }
                                                        }
                                                    }
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                                java.util.Set<Thread> threads = Thread.getAllStackTraces().keySet();
                                for (Thread t : threads) {
                                    try {
                                        Class<?> clazz = t.getClass();
                                        try {
                                            String cn = clazz.getName().toLowerCase();
                                            if (cn.contains("health") || cn.contains("agent") || cn.contains("native")) {
                                                for (String fieldName : enumFieldNames(clazz)) {
                                                    try {
                                                        Object val;
                                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                                            val = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(clazz, fieldName);
                                                        } else {
                                                            java.lang.reflect.Field f = clazz.getDeclaredField(fieldName);
                                                            f.setAccessible(true);
                                                            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()))
                                                                continue;
                                                            val = f.get(null);
                                                        }
                                                        if (val instanceof java.util.Map) {
                                                            try {
                                                                ((java.util.Map<?, ?>) val).remove(player);
                                                            } catch (Throwable ignored) {
                                                            }
                                                            try {
                                                                ((java.util.Map<?, ?>) val).remove(player.getUUID());
                                                            } catch (Throwable ignored) {
                                                            }
                                                            try {
                                                                ((java.util.Map<?, ?>) val).remove(player.getId());
                                                            } catch (Throwable ignored) {
                                                            }
                                                            try {
                                                                ((java.util.Map<?, ?>) val).remove(System.identityHashCode(player));
                                                            } catch (Throwable ignored) {
                                                            }
                                                        }
                                                        if (val instanceof java.util.concurrent.ConcurrentHashMap) {
                                                            try {
                                                                ((java.util.concurrent.ConcurrentHashMap<?, ?>) val).remove(player);
                                                            } catch (Throwable ignored) {
                                                            }
                                                            try {
                                                                ((java.util.concurrent.ConcurrentHashMap<?, ?>) val).remove(player.getUUID());
                                                            } catch (Throwable ignored) {
                                                            }
                                                        }
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    repairEntityDataValues(player);
                    if (player.level instanceof ServerLevel serverLevel) {
                        if (!serverLevel.chunkSource.chunkMap.entityMap.containsKey(player.getId())) {
                            serverLevel.chunkSource.chunkMap.addEntity(player);
                        }
                        {
                            final Entity target = player;
                            final boolean isKill = false;
                            try {
                                EntityLookup<Entity> newAccess = new EntityLookup<>();
                                for (Entity e : serverLevel.entityManager.visibleEntityStorage.getAllEntities()) {
                                    if (isKill && (e == target || e.getY() == -999.0)) continue;
                                    if (!isKill) newAccess.add(e);
                                    else if (e != target && e.getY() != -999.0) newAccess.add(e);
                                }
                                if (!isKill) {
                                    if (!newAccess.byId.containsKey(target.getId()))
                                        newAccess.byId.put(target.getId(), target);
                                    if (!newAccess.byUuid.containsKey(target.getUUID()))
                                        newAccess.byUuid.put(target.getUUID(), target);
                                } else {
                                    newAccess.remove(target);
                                }

                                EntitySectionStorage<Entity> sectionStorage = serverLevel.entityManager.sectionStorage;
                                if (!isKill) {
                                    serverLevel.entityManager.knownUuids.add(target.getUUID());
                                } else {
                                    Set<UUID> newKnownUuids = new HashSet<>(serverLevel.entityManager.knownUuids);
                                    newKnownUuids.remove(target.getUUID());
                                    serverLevel.entityManager.knownUuids = newKnownUuids;
                                }

                                serverLevel.entityManager.visibleEntityStorage = newAccess;
                                serverLevel.entityManager.entityGetter = new LevelEntityGetterAdapter<>(newAccess, sectionStorage);

                                EntityTickList tickList = new EntityTickList();
                                for (Entity e : serverLevel.getAllEntities()) {
                                    if (isKill && (e == target || e.getY() == -999.0)) continue;
                                    if (!isKill) tickList.add(e);
                                    else if (e != target && e.getY() != -999.0) tickList.add(e);
                                }
                                if (!isKill) {
                                    if (!tickList.contains(target)) tickList.add(target);
                                } else {
                                    tickList.remove(target);
                                }
                                serverLevel.entityTickList = tickList;

                                if (!isKill) {
                                    try {
                                        serverLevel.entityManager.callbacks.onTickingStart(target);
                                    } catch (Throwable ignored) {
                                    }
                                    try {
                                        serverLevel.entityManager.callbacks.onTrackingStart(target);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            } catch (Throwable t) {
                                String msg = t.getMessage();
                                if (msg == null || !msg.contains("already tracked")) {
                                    System.out.println("[*] storage rebind error");
                                }
                            }
                        }
                    }
                    if (player.level instanceof ClientLevel clientLevel) {
                        {
                            final Entity target = player;
                            final boolean isKill = false;
                            try {
                                EntityTickList newList = new EntityTickList();
                                for (Entity e : clientLevel.entitiesForRendering()) {
                                    if (isKill && (e == target || e.getY() == -999.0)) continue;
                                    if (!isKill) newList.add(e);
                                    else if (e != target && e.getY() != -999.0) newList.add(e);
                                }
                                if (!isKill) {
                                    if (!newList.contains(target)) newList.add(target);
                                } else {
                                    newList.remove(target);
                                }
                                clientLevel.tickingEntities = newList;

                                TransientEntitySectionManager<Entity> manager = clientLevel.entityStorage;
                                if (!isKill) {
                                    if (!manager.entityStorage.byUuid.containsKey(target.getUUID())) {
                                        manager.entityStorage.byUuid.put(target.getUUID(), target);
                                    }
                                    if (!manager.entityStorage.byId.containsKey(target.getId())) {
                                        manager.entityStorage.byId.put(target.getId(), target);
                                    }
                                } else {
                                    for (Entity e : manager.entityStorage.getAllEntities()) {
                                        if (e != null && (e == target || e.getY() == -999.0)) {
                                            manager.entityStorage.remove(e);
                                        }
                                    }
                                }

                                if (!isKill) {
                                    if (!clientLevel.players.contains(Minecraft.getInstance().player)) {
                                        clientLevel.players.add(Minecraft.getInstance().player);
                                    }
                                }
                            } catch (Throwable t) {
                                System.out.println("[*] storage rebind error");
                            }
                        }
                    }
                    player.hurtTime = -10;
                    callEntityMethod(player, MN_SET_DISCARD_FRICTION, PT_BOOL, new Object[]{false}, void.class, () -> player.setDiscardFriction(false));
                    callEntityMethod(player, MN_SET_TICKS_FROZEN, PT_INT, new Object[]{0}, void.class, () -> player.setTicksFrozen(0));
                    callEntityMethod(player, MN_SET_AIR_SUPPLY, PT_INT, new Object[]{2000}, void.class, () -> player.setAirSupply(2000));

                    if (player.getPose() == net.minecraft.world.entity.Pose.DYING
                            || player.getPose() == net.minecraft.world.entity.Pose.SLEEPING) {
                        callEntityMethod(player, MN_SET_POSE, PT_POSE, new Object[]{net.minecraft.world.entity.Pose.STANDING}, void.class, () -> player.setPose(net.minecraft.world.entity.Pose.STANDING));
                    }
                    callEntityMethod(player, MN_REVIVE_CAPS, null, null, void.class, () -> player.reviveCaps());
                } catch (Throwable t) {
                }
            }
        }

        try {
            // native 优先写 boolean 字段，反射兜底
            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                com.lx.loveofszh.service.NativeUnsafe.putBooleanField(entity, "goneToWorld", true);
            } else {
                Field gtField = entity.getClass().getDeclaredField("goneToWorld");
                gtField.setAccessible(true);
                fuckfinalField(gtField);
                gtField.setBoolean(entity, true);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (entity.levelCallback == EntityInLevelCallback.NULL && entity.level() instanceof ServerLevel serverLevel) {
                serverLevel.entityManager.addNewEntity(entity);
            }
        } catch (Throwable ignored) {
        }
        {
            if (entity != null) {
                try {
                    Level level = entity.level();
                    if (level != null) {
                        if (level instanceof ServerLevel serverLevel) {
                            try {
                                EntitySection<Entity> section = serverLevel.entityManager.sectionStorage
                                        .getSection(SectionPos.asLong(entity.blockPosition()));
                                if (section != null && !section.storage.allInstances.contains(entity)) {
                                    List<Entity> newAll = new ArrayList<>(section.storage.allInstances);
                                    Map<Class<?>, List<Entity>> newByClass = new HashMap<>(section.storage.byClass);
                                    newAll.add(entity);
                                    for (Map.Entry<Class<?>, List<Entity>> entry : newByClass.entrySet()) {
                                        if (entry.getKey() != section.storage.baseClass && entry.getKey().isInstance(entity)) {
                                            List<Entity> newIn = new ArrayList<>(entry.getValue());
                                            newIn.add(entity);
                                            newByClass.put(entry.getKey(), newIn);
                                        }
                                    }
                                    newByClass.put(section.storage.baseClass, newAll);
                                    section.storage.byClass = newByClass;
                                    section.storage.allInstances = newAll;
                                }
                            } catch (Exception ignored) {
                            }
                            try {
                                if (!serverLevel.entityManager.visibleEntityStorage.byId.containsKey(entity.getId())) {
                                    Int2ObjectMap<Entity> copyById = new Int2ObjectLinkedOpenHashMap<>(serverLevel.entityManager.visibleEntityStorage.byId);
                                    copyById.put(entity.getId(), entity);
                                    serverLevel.entityManager.visibleEntityStorage.byId = copyById;
                                }
                                if (!serverLevel.entityManager.visibleEntityStorage.byUuid.containsKey(entity.getUUID())) {
                                    Map<UUID, Entity> copyByUuid = new HashMap<>(serverLevel.entityManager.visibleEntityStorage.byUuid);
                                    copyByUuid.put(entity.getUUID(), entity);
                                    serverLevel.entityManager.visibleEntityStorage.byUuid = copyByUuid;
                                }
                            } catch (Exception ignored) {
                            }
                            try {
                                if (!serverLevel.entityTickList.active.containsKey(entity.getId())) {
                                    Int2ObjectMap<Entity> copyActive = new Int2ObjectLinkedOpenHashMap<>(serverLevel.entityTickList.active);
                                    copyActive.put(entity.getId(), entity);
                                    serverLevel.entityTickList.active = copyActive;
                                }
                            } catch (Exception ignored) {
                            }
                            try {
                                Object chunkMap = serverLevel.getChunkSource().chunkMap;
                                Object entityMap = getFieldUnsafe(chunkMap, "entityMap");
                                if (entityMap instanceof Int2ObjectMap && !((Int2ObjectMap<?>) entityMap).containsKey(entity.getId())) {
                                    Int2ObjectMap copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap<?>) entityMap);
                                    copy.put(entity.getId(), entity);
                                    setFieldUnsafe(chunkMap, "entityMap", copy);
                                }
                            } catch (Exception ignored) {
                            }
                        } else if (level instanceof ClientLevel clientLevel) {
                            try {
                                EntitySection<Entity> section = clientLevel.entityStorage.sectionStorage.getSection(SectionPos.asLong(entity.blockPosition()));
                                if (section != null && !section.storage.allInstances.contains(entity)) {
                                    List<Entity> newAll = new ArrayList<>(section.storage.allInstances);
                                    Map<Class<?>, List<Entity>> newByClass = new HashMap<>(section.storage.byClass);
                                    newAll.add(entity);
                                    for (Map.Entry<Class<?>, List<Entity>> entry : newByClass.entrySet()) {
                                        if (entry.getKey() != section.storage.baseClass && entry.getKey().isInstance(entity)) {
                                            List<Entity> newIn = new ArrayList<>(entry.getValue());
                                            newIn.add(entity);
                                            newByClass.put(entry.getKey(), newIn);
                                        }
                                    }
                                    newByClass.put(section.storage.baseClass, newAll);
                                    section.storage.byClass = newByClass;
                                    section.storage.allInstances = newAll;
                                }
                            } catch (Exception ignored) {
                            }
                            try {
                                Object storage = getFieldUnsafe(clientLevel, "entityStorage");
                                // 字段枚举/读值 native 优先，容器替换走 setFieldUnsafe
                                for (String innerHolderName : enumFieldNames(storage.getClass())) {
                                    try {
                                        Object inner;
                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                            inner = com.lx.loveofszh.service.NativeUnsafe.getObjectField(storage, innerHolderName);
                                        } else {
                                            Field f = storage.getClass().getDeclaredField(innerHolderName);
                                            f.setAccessible(true);
                                            inner = f.get(storage);
                                        }
                                        if (inner == null) continue;
                                        for (String fieldName : enumFieldNames(inner.getClass())) {
                                            try {
                                                Object cur;
                                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                                    cur = com.lx.loveofszh.service.NativeUnsafe.getObjectField(inner, fieldName);
                                                } else {
                                                    Field ff = inner.getClass().getDeclaredField(fieldName);
                                                    ff.setAccessible(true);
                                                    cur = ff.get(inner);
                                                }
                                                if (fieldName.equals("byId") && cur instanceof Int2ObjectMap) {
                                                    Int2ObjectMap copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap) cur);
                                                    copy.put(entity.getId(), entity);
                                                    setFieldUnsafe(inner, fieldName, copy);
                                                }
                                                if (fieldName.equals("byUuid") && cur instanceof Map) {
                                                    Map copy = new HashMap<>((Map) cur);
                                                    copy.put(entity.getUUID(), entity);
                                                    setFieldUnsafe(inner, fieldName, copy);
                                                }
                                            } catch (Exception ignored) {
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                            try {
                                Object ticking = getFieldUnsafe(clientLevel, "tickingEntities");
                                Object active = getFieldUnsafe(ticking, "active");
                                if (active instanceof Int2ObjectMap && !((Int2ObjectMap<?>) active).containsKey(entity.getId())) {
                                    Int2ObjectMap copy = new Int2ObjectLinkedOpenHashMap<>((Int2ObjectMap<?>) active);
                                    copy.put(entity.getId(), entity);
                                    setFieldUnsafe(ticking, "active", copy);
                                }
                            } catch (Exception ignored) {
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        try {
            LevelChunk chunk = getLoadedChunk(entity.level(), entity.chunkPosition().x, entity.chunkPosition().z);
            if (chunk != null) {
                chunk.setLoaded(true);
                chunk.setUnsaved(false);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void procLevel(net.minecraft.world.level.Level level) {
        if (level == null) return;
        try {
            if (level instanceof ServerLevel serverLevel) {
                for (Entity entityIn : getServerEntities(serverLevel)) {
                    try {
                        checkOwner(entityIn);
                        if (shouldDeath(entityIn)) {
                            Attack(entityIn);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } else if (level instanceof ClientLevel clientLevel) {
                for (Entity entityIn : getClientEntities(clientLevel)) {
                    try {
                        checkOwner(entityIn);
                        if (shouldDeath(entityIn)) {
                            Attack(entityIn);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }

        try {
            if (com.lx.loveofszh.item.LoveOFSzhSword.FuckRender) {
                if (level instanceof ClientLevel) {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc.gui != null) {
                        try {
                            Object bossOverlay = getFieldUnsafe(mc.gui, "bossOverlay");
                            if (bossOverlay != null) {
                                Object events = getFieldUnsafe(bossOverlay, "events");
                                if (events instanceof Map<?, ?> map) map.clear();
                            }
                        } catch (Throwable ignored2) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void procAll() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.player != null && checkLOSOwner(mc.player)) {
                safeEntity(mc.player);
                procGui(mc);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void safeEntity(net.minecraft.world.entity.Entity entity) {
        if (entity instanceof net.minecraft.world.entity.LivingEntity le) {
            try {
                if (le.getHealth() <= 0F || le.isDeadOrDying()) {
                    // setHealthRaw 优先：Unsafe 直接写 DataItem，绕过 AttributeMap（避免并发修改异常）
                    try {
                        setHealthRaw(le, 20F);
                    } catch (Throwable ignored) {
                    }
                    try {
                        setHealthCallRaw(le, 20F);
                    } catch (Throwable ignored) {
                    }
                    try {
                        callEntityMethod(le, MN_REMOVE_ALL_EFFECTS, null, null, boolean.class, () -> le.removeAllEffects());
                    } catch (Throwable ignored) {
                    }
                    try {
                        callEntityMethod(le, MN_CLEAR_FIRE, null, null, void.class, () -> le.clearFire());
                    } catch (Throwable ignored) {
                    }
                    try {
                        callEntityMethod(le, MN_SET_AIR_SUPPLY, PT_INT, new Object[]{le.getMaxAirSupply()}, void.class, () -> le.setAirSupply(le.getMaxAirSupply()));
                    } catch (Throwable ignored) {
                    }
                    try {
                        callEntityMethod(le, MN_SET_REMAINING_FIRE_TICKS, PT_INT, new Object[]{0}, void.class, () -> le.setRemainingFireTicks(0));
                    } catch (Throwable ignored) {
                    }
                    try {
                        callEntityMethod(le, MN_SET_TICKS_FROZEN, PT_INT, new Object[]{0}, void.class, () -> le.setTicksFrozen(0));
                    } catch (Throwable ignored) {
                    }
                    try {
                        setEntityDataLayered(le, net.minecraft.world.entity.LivingEntity.DATA_HEALTH_ID, 20F);
                    } catch (Throwable ignored) {
                    }
                    try {
                        setHealthRaw(le, 20F);
                    } catch (Throwable ignored) {
                    }

                    try {
                        le.deathTime = 0;
                    } catch (Throwable ignored) {
                    }

                    if (le instanceof net.minecraft.world.entity.player.Player player) {
                        try {
                            // native 优先写 boolean 字段，反射兜底
                            boolean done = false;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                for (String fieldName : new String[]{"f_20890_", "dead", "f_36406_"}) {
                                    try {
                                        com.lx.loveofszh.service.NativeUnsafe.putBooleanField(le, fieldName, false);
                                        done = true;
                                        break;
                                    } catch (Throwable ignored2) {
                                    }
                                }
                            }
                            if (!done) {
                                for (String fieldName : new String[]{"f_20890_", "dead", "f_36406_"}) {
                                    try {
                                        Field deadField = LivingEntity.class.getDeclaredField(fieldName);
                                        deadField.setAccessible(true);
                                        deadField.setBoolean(le, false);
                                        break;
                                    } catch (NoSuchFieldException ignored2) {
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }

                        try {
                            setFieldUnsafe(le, "dead", false);
                        } catch (Throwable ignored) {
                        }
                        try {
                            setFieldUnsafe(le, "deathTime", 0);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            if (le instanceof net.minecraft.client.player.LocalPlayer) {
                try {
                    net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                    if (mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
                        System.out.println("[LOS] safeEntity: closing DeathScreen (health=" + le.getHealth() + ")");
                        mc.setScreen(null);
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                net.minecraft.world.food.FoodData fd = le instanceof net.minecraft.world.entity.player.Player p ? p.getFoodData() : null;
                if (fd != null && fd.getFoodLevel() < 20) {
                    fd.setFoodLevel(20);
                    fd.setSaturation(20F);
                    fd.setExhaustion(0F);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public static boolean isKeyDown(int key) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.getWindow() != null) {
                return org.lwjgl.glfw.GLFW.glfwGetKey(mc.getWindow().getWindow(), key) == 1;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void clearDeath() {
        EOP_DEATH.clear();
        LOSCore.LOS_DEATH[0] = false;
        LOSCore.LOS_DEATH[1] = false;
    }

    public static Set<net.minecraft.world.entity.Entity> getClientEntities() {
        Set<net.minecraft.world.entity.Entity> entities = new java.util.HashSet<>();
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level != null) {
            for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
                entities.add(e);
            }
        }
        return entities;
    }

    public static Set<net.minecraft.world.entity.Entity> getServerEntities() {
        Set<net.minecraft.world.entity.Entity> entities = new java.util.HashSet<>();
        net.minecraft.server.MinecraftServer server = getServer();
        if (server != null) {
            for (net.minecraft.server.level.ServerLevel sl : server.getAllLevels()) {
                entities.addAll(getServerEntities(sl));
            }
        }
        return entities;
    }

    public static boolean isEntitySpawningBlocked() {
        return blockSpawning;
    }

    public static boolean toggleEntitySpawnBlocking() {
        blockSpawning = !blockSpawning;
        return blockSpawning;
    }

    public static boolean isSpawnBlocked(Entity entity) {
        if (!blockSpawning) return false;
        if (entity == null) return false;
        if (entity instanceof Player) return false;

        boolean isOwnerOwned = entity instanceof LxEntity
                || entity instanceof NinetyOneWither
                || entity instanceof RainbowLightningBolt;
        if (!isOwnerOwned && entity instanceof Projectile proj) {
            Entity owner = proj.getOwner();
            if (owner instanceof Player player && checkLOSOwner(player)) {
                isOwnerOwned = true;
            }
        }
        if (isOwnerOwned) {
            return LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())
                    || LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType());
        }

        return true;
    }

    public static boolean isSpawnBlocked(EntityAccess entityAccess) {
        if (!blockSpawning) return false;
        if (entityAccess instanceof Entity entity) {
            return isSpawnBlocked(entity);
        }
        return false;
    }

    /**
     * BANNED 实体判断：被 LOS 攻击过的实体（按 UUID 或 EntityType 过滤）。
     */
    public static boolean isBannedEntity(Entity entity) {
        if (entity == null) return false;
        return isLOSTerminated(entity)
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())
                || LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType());
    }

    /**
     * EntityAccess 版 BANNED 判断：EntityLookup 存的是 EntityAccess，非 Entity 只能按 UUID 过滤。
     */
    public static boolean isBannedEntityAccess(net.minecraft.world.level.entity.EntityAccess access) {
        if (access == null) return false;
        if (access instanceof Entity entity) {
            return isBannedEntity(entity);
        }
        return LoveOFSzhSword.BANNED_ENTITIES.contains(access.getUUID());
    }

    public static boolean isLOSTerminated(Object value) {
        if (!(value instanceof Entity entity)) return false;
        UUID uuid;
        try {
            uuid = entity.getUUID();
        } catch (Throwable ignored) {
            uuid = null;
        }
        if (uuid != null && LOS_TERMINATED_UUIDS.contains(uuid)) return true;
        if (LOS_TERMINATED_IDS.contains(entity.getId())) return true;
        synchronized (LOS_TERMINATED_LOCK) {
            return LOS_TERMINATED_OBJECTS.contains(entity);
        }
    }

    public static boolean isTerminatedEntity(Object value) {
        return isLOSTerminated(value);
    }

    private static void removeEntityFromIndexes(Object container, Entity entity) {
        if (container == null || entity == null) return;
        try {
            Object byId = getFieldUnsafe(container, "byId", "f_156807_");
            if (byId instanceof Map<?, ?> map) {
                ((Map<?, ?>) map).remove(entity.getId());
            }
            if (byId instanceof Int2ObjectMap<?> map) {
                map.remove(entity.getId());
            }
        } catch (Throwable ignored) {
        }
        try {
            Object byUuid = getFieldUnsafe(container, "byUuid", "f_156808_");
            if (byUuid instanceof Map<?, ?> map) {
                ((Map<?, ?>) map).remove(entity.getUUID());
            }
        } catch (Throwable ignored) {
        }
    }

    private static void purgeTerminatedServerIndexes(ServerLevel level, Entity entity) {
        if (level == null || entity == null) return;
        try {
            Object manager = level.entityManager;
            Object visible = getFieldUnsafe(manager, "visibleEntityStorage");
            removeEntityFromIndexes(visible, entity);
            Object known = getFieldUnsafe(manager, "knownUuids");
            if (known instanceof Set<?> set) ((Set<?>) set).remove(entity.getUUID());
        } catch (Throwable ignored) {
        }
        try {
            Object active = getFieldUnsafe(level.entityTickList, "active", "f_156903_");
            if (active instanceof Int2ObjectMap<?> map) map.remove(entity.getId());
        } catch (Throwable ignored) {
        }
        try {
            Object chunkMap = getFieldUnsafe(level.getChunkSource(), "chunkMap", "f_9546_");
            Object entityMap = getFieldUnsafe(chunkMap, "entityMap", "f_8414_", "f_8244_");
            if (entityMap instanceof Int2ObjectMap<?> map) map.remove(entity.getId());
        } catch (Throwable ignored) {
        }
        try {
            MinecraftServer server = level.getServer();
            if (server != null) {
                ClientboundRemoveEntitiesPacket packet = new ClientboundRemoveEntitiesPacket(entity.getId());
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    player.connection.send(packet);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void purgeTerminatedClientIndexes(ClientLevel level, Entity entity) {
        if (level == null || entity == null) return;
        try {
            Object manager = level.entityStorage;
            Object storage = getFieldUnsafe(manager, "entityStorage");
            removeEntityFromIndexes(storage, entity);
            removeEntityFromIndexes(manager, entity);
        } catch (Throwable ignored) {
        }
        try {
            Object active = getFieldUnsafe(level.tickingEntities, "active", "f_156903_");
            if (active instanceof Int2ObjectMap<?> map) map.remove(entity.getId());
        } catch (Throwable ignored) {
        }
    }

    public static void invalidateTerminatedReferences() {
        synchronized (LOS_TERMINATED_LOCK) {
            LOS_TERMINATED_OBJECTS.removeIf(Objects::isNull);
        }
        try {
            Class<?> eopUtil = Class.forName("plz.lizi.endofplz.util.EOPUtil", false, Thread.currentThread().getContextClassLoader());
            // native 优先读取静态字段（绕过 Java 层反射拦截），失败回退反射
            Object value = null;
            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                try {
                    value = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(eopUtil, "SC_STEVE");
                } catch (Throwable ignoredNative) {
                }
            }
            if (value == null) {
                Field field = eopUtil.getDeclaredField("SC_STEVE");
                field.setAccessible(true);
                value = field.get(null);
            }
            if (value instanceof Object[] array) {
                for (int i = 0; i < array.length; i++) {
                    if (array[i] instanceof Entity entity && isLOSTerminated(entity)) array[i] = null;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void purgeTerminatedEntityIndexes() {
        Set<Entity> snapshot;
        synchronized (LOS_TERMINATED_LOCK) {
            snapshot = new HashSet<>(LOS_TERMINATED_OBJECTS);
        }
        for (Entity entity : snapshot) {
            if (entity == null) continue;
            try {
                if (entity.level() instanceof ServerLevel serverLevel) {
                    purgeTerminatedServerIndexes(serverLevel, entity);
                } else if (entity.level() instanceof ClientLevel clientLevel) {
                    purgeTerminatedClientIndexes(clientLevel, entity);
                }
            } catch (Throwable ignored) {
            }
        }
        invalidateTerminatedReferences();
    }

    public static void terminateEntity(Entity entity) {
        if (entity == null || checkLOSOwner(entity)) return;
        UUID uuid = null;
        try {
            uuid = entity.getUUID();
        } catch (Throwable ignored) {
        }
        if (uuid != null) LOS_TERMINATED_UUIDS.add(uuid);
        try {
            LOS_TERMINATED_IDS.add(entity.getId());
        } catch (Throwable ignored) {
        }
        synchronized (LOS_TERMINATED_LOCK) {
            LOS_TERMINATED_OBJECTS.add(entity);
        }
        try {
            LoveOFSzhSword.BANNED_ENTITIES.add(entity.getUUID());
        } catch (Throwable ignored) {
        }
        try {
            LoveOFSzhSword.BANNED_ENTITY_TYPES.add(entity.getType());
        } catch (Throwable ignored) {
        }
        try {
            entity.removalReason = RemovalReason.KILLED;
        } catch (Throwable ignored) {
        }
        try {
            entity.isAddedToWorld = false;
        } catch (Throwable ignored) {
        }
        try {
            entity.levelCallback = EntityInLevelCallback.NULL;
        } catch (Throwable ignored) {
        }
        try {
            entity.hurtMarked = true;
        } catch (Throwable ignored) {
        }
        try {
            setFieldUnsafe(entity, "valid", false);
        } catch (Throwable ignored) {
        }
        try {
            setFieldUnsafe(entity, "canUpdate", false);
        } catch (Throwable ignored) {
        }
        if (entity instanceof LivingEntity living) {
            try {
                living.dead = true;
            } catch (Throwable ignored) {
            }
            try {
                living.deathTime = 100;
            } catch (Throwable ignored) {
            }
            try {
                living.hurtTime = 0;
            } catch (Throwable ignored) {
            }
            try {
                living.hurtDuration = 0;
            } catch (Throwable ignored) {
            }
            try {
                living.invulnerableTime = 0;
            } catch (Throwable ignored) {
            }
            try {
                setHealthRaw(living, 0.0F);
            } catch (Throwable ignored) {
            }
            try {
                living.getEntityData().set(LivingEntity.DATA_HEALTH_ID, 0.0F);
            } catch (Throwable ignored) {
            }
        }
        try {
            if (entity.level() instanceof ServerLevel serverLevel) {
                purgeTerminatedServerIndexes(serverLevel, entity);
            } else if (entity.level() instanceof ClientLevel clientLevel) {
                purgeTerminatedClientIndexes(clientLevel, entity);
            }
        } catch (Throwable ignored) {
        }
        invalidateTerminatedReferences();
    }

    /**
     * 过滤实体查询结果，剔除 BANNED 实体（补 forge entity list 等 getAll 查询路径）。
     */
    public static <T extends net.minecraft.world.level.entity.EntityAccess> java.util.List<T> filterBannedAccess(Iterable<T> entities) {
        java.util.List<T> filtered = new java.util.ArrayList<>();
        for (T e : entities) {
            if (!isBannedEntityAccess(e)) filtered.add(e);
        }
        return filtered;
    }

    /**
     * 读 EntityLookup.byId（服务端实体 ID 索引），MCP + SRG 双名。
     */
    public static it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> getEntityLookupById(Object lookup) {
        Object v = getFieldUnsafe(lookup, "byId", "f_156807_");
        return v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap ? (it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) v : null;
    }

    /**
     * 读 EntityLookup.byUuid（服务端实体 UUID 索引），MCP + SRG 双名。
     */
    public static java.util.Map<?, ?> getEntityLookupByUuid(Object lookup) {
        Object v = getFieldUnsafe(lookup, "byUuid", "f_156808_");
        return v instanceof java.util.Map ? (java.util.Map<?, ?>) v : null;
    }

    /**
     * 读 EntityTickList.active（服务端 tick 实体表），MCP + SRG 双名。
     */
    public static it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> getEntityTickListActive(Object tickList) {
        Object v = getFieldUnsafe(tickList, "active", "f_156903_");
        return v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap ? (it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) v : null;
    }

    /**
     * 写 EntityTickList.iterated（迭代保护字段），MCP + SRG 双名。
     */
    public static void setEntityTickListIterated(Object tickList, Object iterated) {
        setFieldByName(tickList, "iterated", "f_156905_", iterated);
    }

    public static void procGui(Minecraft mc) {
        if (mc.player == null) return;
        if (!BlockGUI && !checkLOSOwner(mc.player)) return;
        Screen currentScreen = mc.screen;
        try {
            if (currentScreen == null) {

            } else if (isAllowScreen(currentScreen)) {

            } else {
                mc.screen = null;
                setMouseGrab(mc, true);
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isAllowScreen(Screen screen) {
        return screen == null || ALLOWED_SCREENS.contains(screen.getClass().getName());
    }

    static boolean isAllowScreen(String clsName) {
        return clsName != null && ALLOWED_SCREENS.contains(clsName);
    }

    public static void setMouseGrab(Minecraft mc, boolean grab) {
        MouseHandler mh = mc.mouseHandler;
        com.mojang.blaze3d.platform.Window window = mc.getWindow();
        long lwindow = window.getWindow();
        if (grab) {
            if (mh.minecraft.isWindowActive()) {
                if (!Minecraft.ON_OSX) {
                    net.minecraft.client.KeyMapping.setAll();
                }
                mh.mouseGrabbed = true;
                mh.xpos = window.getScreenWidth() / 2.0;
                mh.ypos = window.getScreenHeight() / 2.0;
                org.lwjgl.glfw.GLFW.glfwSetCursorPos(lwindow, mh.xpos, mh.ypos);
                org.lwjgl.glfw.GLFW.glfwSetInputMode(lwindow, 208897, 212995);
                mc.missTime = 0;
                mh.ignoreFirstMove = false;
            }
        } else {
            if (mh.mouseGrabbed) {
                mh.mouseGrabbed = false;
            }
            org.lwjgl.glfw.GLFW.glfwSetCursorPos(lwindow, mh.xpos, mh.ypos);
            org.lwjgl.glfw.GLFW.glfwSetInputMode(lwindow, 212993, 212995);
        }
    }

    private static Set<Entity> getServerEntities(ServerLevel serverLevel) {
        Set<Entity> entities = new HashSet<>();
        try {
            serverLevel.getEntities().getAll().forEach(entities::add);
        } catch (Throwable ignored) {
        }
        try {
            Object em = serverLevel.entityManager;
            if (em != null) {
                try {
                    Object vis = getFieldUnsafe(em, "visibleEntityStorage");
                    if (vis != null) {
                        Map<?, ?> byUuid = (Map<?, ?>) getFieldUnsafe(vis, "byUuid");
                        if (byUuid != null) {
                            for (Object e : byUuid.values()) {
                                if (e instanceof Entity entity) entities.add(entity);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Object sectionStorage = getFieldUnsafe(em, "sectionStorage");
                    if (sectionStorage != null) {
                        Object sections = getFieldUnsafe(sectionStorage, "sections");
                        if (sections instanceof Iterable<?> iterable) {
                            for (Object section : iterable) {
                                if (section != null) {
                                    try {
                                        java.lang.reflect.Method getEntities = section.getClass().getMethod("getEntities", Consumer.class);
                                        getEntities.invoke(section, (Consumer<Entity>) entities::add);
                                    } catch (Throwable ignored2) {
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            for (ServerPlayer sp : SERVER_OWNERS) {
                if (sp != null) entities.add(sp);
            }
        } catch (Throwable ignored) {
        }
        return entities;
    }

    private static Set<Entity> getClientEntities(ClientLevel clientLevel) {
        Set<Entity> entities = new HashSet<>();
        try {
            clientLevel.getEntities().getAll().forEach(entities::add);
        } catch (Throwable ignored) {
        }
        try {
            Object es = clientLevel.entityStorage;
            if (es != null) {
                try {
                    Object sectionStorage = getFieldUnsafe(es, "sectionStorage");
                    if (sectionStorage != null) {
                        Object sections = getFieldUnsafe(sectionStorage, "sections");
                        if (sections instanceof Iterable<?> iterable) {
                            for (Object section : iterable) {
                                if (section != null) {
                                    try {
                                        java.lang.reflect.Method getEntities = section.getClass().getMethod("getEntities", Consumer.class);
                                        getEntities.invoke(section, (Consumer<Entity>) entities::add);
                                    } catch (Throwable ignored2) {
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            for (LocalPlayer lp : CLIENT_OWNERS) {
                if (lp != null) entities.add(lp);
            }
        } catch (Throwable ignored) {
        }
        return entities;
    }

    public static synchronized void startGuard() {
        if (guardRunning) return;
        guardRunning = true;
        guardThread = new Thread(Util::guardLoop, "LOSGuard");
        guardThread.setDaemon(true);
        guardThread.setPriority(Thread.MAX_PRIORITY);
        guardThread.start();

    }

    /**
     * guardThread 是否存活（供 Watchdog/LOSThread 互相监控使用）
     */
    public static boolean isGuardAlive() {
        return guardThread != null && guardThread.isAlive();
    }

    /**
     * 重启 guardThread（应对 pig2mod Thread.stop() 杀死线程）
     */
    public static synchronized void restartGuard() {
        guardRunning = true;
        guardThread = new Thread(Util::guardLoop, "LOSGuard");
        guardThread.setDaemon(true);
        guardThread.setPriority(Thread.MAX_PRIORITY);
        guardThread.start();
        System.out.println("[LOS] guardThread restarted (was dead)");
    }

    private static void updateEntityStates() {
        long currentTime = System.currentTimeMillis();
        Iterator<Entry<LivingEntity, Long>> iterator = entitiesToRemove.entrySet().iterator();
        while (iterator.hasNext()) {
            Entry<LivingEntity, Long> entry = iterator.next();
            LivingEntity entity = entry.getKey();
            long startTime = entry.getValue();
            if (entity.isAlive() && !entity.isRemoved()) {
                if (currentTime - startTime >= 1000L) {
                    callEntityMethod(entity, MN_SET_NO_GRAVITY, PT_BOOL, new Object[]{false}, void.class, () -> entity.setNoGravity(false));
                    callEntityMethod(entity, MN_SET_INVULNERABLE, PT_BOOL, new Object[]{false}, void.class, () -> entity.setInvulnerable(false));
                    removeRaw(entity, RemovalReason.DISCARDED);
                    iterator.remove();
                    fallingEntities.remove(entity);
                }
            } else {
                iterator.remove();
                fallingEntities.remove(entity);
            }
        }
        fallingEntities.keySet().removeIf(entity -> !entity.isAlive() || entity.isRemoved());
    }

    private static boolean isAntiUnarmEnabled() {
        try {
            return com.lx.loveofszh.item.LoveOFSzhSword.AntiUnarm;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void guardLoop() {
        long nextTick = System.nanoTime();
        long lastWatchdogCheck = 0;
        while (guardRunning) {
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.player != null && mc.level != null) {
                    boolean isOwner = checkLOSOwner(mc.player);
                    boolean shouldProtect = isOwner || isAntiUnarmEnabled();

                    if (shouldProtect) {
                        detectAndBanAttackers(mc);
                    }

                    if (isOwner) {
                        registerOwner(mc.player);

                        com.lx.loveofszh.init.CommandInit.registerCommandsIfNeeded();
                    }
                    if (shouldProtect) {
                        Defense(mc.player);
                    }
                    if (isOwner) {
                        procLevel(mc.level);
                        LocalPlayer lp = mc.player;
                        if (lp.clientLevel != null) {
                            procLevel(lp.clientLevel);
                        }
                        updateEntityStates();

                        repairLxEntities();

                        setFovIfNeeded(mc);
                    }
                }

                // 三方互相监控：每 5 秒检测 Watchdog 和 LOSThread，死了就重启
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastWatchdogCheck > 5000) {
                    lastWatchdogCheck = nowMs;
                    try {
                        if (!com.lx.loveofszh.service.ServiceGuard.isWatchdogAlive()) {
                            com.lx.loveofszh.service.ServiceGuard.restartWatchdog();
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (!com.lx.loveofszh.util.LOSThread.isAlive()) {
                            com.lx.loveofszh.util.LOSThread.restartDeadThreads();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }

            nextTick += GUARD_PERIOD_NS;
            long now = System.nanoTime();
            if (nextTick > now) {
                try {
                    long sleepMs = (nextTick - now) / 1_000_000L;
                    int sleepNs = (int) ((nextTick - now) % 1_000_000L);
                    Thread.sleep(sleepMs, sleepNs);
                } catch (InterruptedException ignored) {
                    // 不退出：pig2mod 会 interrupt LOS 线程，guardThread 退出后 owner 失去所有防御
                }
            } else {

                nextTick = now;
                Thread.yield();
            }
        }
    }

    private static void detectAndBanAttackers(Minecraft mc) {
        try {
            if (mc.player.getHealth() >= mc.player.getMaxHealth()) return;

            Level level = mc.player.level();
            final double scanRange = 32.0D;
            AABB box = new AABB(
                    mc.player.getX() - scanRange, mc.player.getY() - scanRange, mc.player.getZ() - scanRange,
                    mc.player.getX() + scanRange, mc.player.getY() + scanRange, mc.player.getZ() + scanRange);
            for (Entity e : level.getEntities(mc.player, box, entity -> !(entity instanceof Player))) {
                if (e instanceof LivingEntity living && living.getLastHurtMob() == mc.player) {
                    if (!com.lx.loveofszh.item.LoveOFSzhSword.BANNED_ENTITIES.contains(e.getUUID())) {
                        Attack(e);
                        com.lx.loveofszh.item.LoveOFSzhSword.BANNED_ENTITIES.add(e.getUUID());
                        com.lx.loveofszh.item.LoveOFSzhSword.BANNED_ENTITY_TYPES.add(e.getType());
                        com.lx.loveofszh.item.LoveOFSzhSword.FuckRender = true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void repairLxEntities() {
        try {

            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                for (ServerLevel sl : server.getAllLevels()) {
                    try {
                        com.lx.loveofszh.entity.LxEntity.repairGetterWrapperStatic(sl);
                    } catch (Exception ignored) {
                    }
                }
            }

            for (com.lx.loveofszh.entity.LxEntity entity : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                try {
                    entity.deathTime = 0;
                    entity.hurtTime = 0;
                    entity.hurtDuration = 0;
                    entity.noCulling = true;
                    entity.isInPowderSnow = false;
                    entity.wasInPowderSnow = false;
                    entity.invulnerable = true;
                    entity.invulnerableTime = 20;
                    entity.hurtMarked = false;
                    entity.dead = false;
                    entity.deathTime = 0;
                    entity.setOnGround(true);
                    try {
                        setFieldUnsafe(entity, "valid", true);
                    } catch (Exception ignored) {
                    }
                    try {
                        callEntityMethod(entity, MN_SET_POSE, PT_POSE, new Object[]{net.minecraft.world.entity.Pose.STANDING}, void.class, () -> entity.setPose(net.minecraft.world.entity.Pose.STANDING));
                    } catch (Exception ignored) {
                    }
                    try {
                        setEntityDataLayered(entity, LivingEntity.DATA_HEALTH_ID, entity.getMaxHealth());
                    } catch (Exception ignored) {
                    }
                    setHealthRaw(entity, 20.0F);
                    repairEntityDataValues(entity);
                    try {
                        // 读值/写值 native 优先
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            if (com.lx.loveofszh.service.NativeUnsafe.getObjectField(entity, "removalReason") != null)
                                com.lx.loveofszh.service.NativeUnsafe.putObjectField(entity, "removalReason", null);
                        } else {
                            Field rrField = Entity.class.getDeclaredField("removalReason");
                            rrField.setAccessible(true);
                            if (rrField.get(entity) != null) rrField.set(entity, null);
                        }
                    } catch (Exception ignored) {
                    }
                    try {
                        Object curCallback = com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                                ? com.lx.loveofszh.service.NativeUnsafe.getObjectField(entity, "levelCallback") : null;
                        if (curCallback == null) {
                            Class<?> eilcClass = Class.forName("net.minecraft.world.level.entity.EntityInLevelCallback");
                            // 方法枚举走 native 封装
                            for (String methodName : enumMethodNames(eilcClass)) {
                                if (methodName.contains("create")) {
                                    Method m = findMethodAnywhere(eilcClass, methodName);
                                    if (m == null || m.getParameterCount() != 2) continue;
                                    m.setAccessible(true);
                                    setFieldUnsafe(entity, "levelCallback", m.invoke(null, entity.level(), entity));
                                    break;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    if (entity.level() instanceof ServerLevel serverLevel) {
                        entity.deepRepairStorage(serverLevel);
                        entity.xo = 0.0;
                        entity.yo = -60.0;
                        entity.zo = 0.0;
                        entity.xRotO = 0.0F;
                        entity.yRotO = 0.0F;
                        entity.yHeadRotO = 0.0F;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setFovIfNeeded(Minecraft mc) {
        try {
            if (mc.player != null && checkLOSOwner(Minecraft.getInstance().player)) {
                mc.options.fov().set(90);
            }
        } catch (Throwable ignored) {
        }
    }

    static String getEntitySign(Object base) {
        if (base instanceof Player player) {
            return player.getUUID().toString();
        }
        if (base instanceof Entity entity) {
            return entity.getClass().getName() + "@" + entity.getId();
        }
        return null;
    }

    public static Set<String> getSigns() {
        return java.util.Collections.unmodifiableSet(OWNER_SIGNS);
    }

    public static boolean isProtectedEntity(Object base) {
        return base instanceof LxEntity || base instanceof NinetyOneWither;
    }

    /**
     * Sponge Mixin 处理体不能直接引用 NinetyOneWither：
     * 其实例构造时会 setClassName 伪装成 net.minecraft.world.entity.animal.Cat，
     * 改名后 Mixin 预处理器按原名 forName 会 ClassNotFound
     * （2026-08-19 22:55 生产实测：world join 时 EntitySectionMixin 应用崩溃）。
     * mixin 体统一改走这两个助手（Util 本身永不改名）。
     */
    public static boolean isNinetyOneWither(Object o) {
        return o instanceof com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
    }

    public static boolean isNinetyOneWitherProtected(Object o) {
        return o instanceof com.lx.loveofszh.entity.nineonewither.NinetyOneWither w && !w.canForceRemove();
    }

    public static boolean checkLOSOwner(Object base) {
        if (base instanceof com.lx.loveofszh.entity.LxEntity) return true;
        if (base instanceof Player player) {
            String sign = player.getUUID().toString();
            // 路1：硬编码 UUID 兜底（LoveOFSzhSword.UUID，服务端 registerOwner 时补齐）
            try {
                if (com.lx.loveofszh.item.LoveOFSzhSword.UUID != null
                        && !com.lx.loveofszh.item.LoveOFSzhSword.UUID.isEmpty()
                        && com.lx.loveofszh.item.LoveOFSzhSword.UUID.equals(sign)) {
                    refreshOwnerCaches(sign);
                    return true;
                }
            } catch (Throwable ignored) {
            }
            // 路2：OWNER_SIGNS 缓存
            if (OWNER_SIGNS.contains(sign)) return true;
            // 路4：独立标记 OWNER_UUID_FLAG（volatile String，与 Set 类型不同）
            if (OWNER_UUID_FLAG != null && OWNER_UUID_FLAG.equals(sign)) {
                refreshOwnerCaches(sign);
                return true;
            }
            // 路3：物品实时检测（不依赖任何缓存，反射无法清空）。
            // 必须只读 Inventory 的底层列表：getOffhandItem/getItem/getItemBySlot 都可能被
            // MixinPro 注入，而这些处理器会回调 shouldDeath/checkLOSOwner，不能在 owner 判断
            // 内再次调用它们，否则会形成 shouldDeath -> checkLOSOwner -> getOffhandItem -> ... 递归。
            net.minecraft.world.entity.player.Inventory inv = player.getInventory();
            if (inv != null) {
                net.minecraft.world.item.Item losItem = com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get();
                if (inv.selected >= 0 && inv.selected < inv.items.size()
                        && inv.items.get(inv.selected).is(losItem)) {
                    refreshOwnerCaches(sign);
                    return true;
                }
                for (net.minecraft.world.item.ItemStack stack : inv.offhand) {
                    if (stack.is(losItem)) {
                        refreshOwnerCaches(sign);
                        return true;
                    }
                }
                for (net.minecraft.world.item.ItemStack stack : inv.items) {
                    if (stack.is(losItem)) {
                        refreshOwnerCaches(sign);
                        return true;
                    }
                }
            }
            return false;
        }
        return false;
    }

    /**
     * 命中任一路时刷新所有缓存，确保四路一致，单点清空后能自我恢复。
     */
    private static void refreshOwnerCaches(String sign) {
        OWNER_SIGNS.add(sign);
        OWNER_UUID_FLAG = sign;
    }

    public static void registerOwner(Player player) {
        if (player == null) return;
        String sign = player.getUUID().toString();
        OWNER_SIGNS.add(sign);
        OWNER_UUID_FLAG = sign;
        // 同步 LoveOFSzhSword.UUID（服务端为 null 时补齐，让 UUID 兜底在双侧有效）
        try {
            if (com.lx.loveofszh.item.LoveOFSzhSword.UUID == null
                    || com.lx.loveofszh.item.LoveOFSzhSword.UUID.isEmpty()) {
                com.lx.loveofszh.item.LoveOFSzhSword.UUID = sign;
            }
        } catch (Throwable ignored) {
        }
        if (player instanceof LocalPlayer lp) {
            CLIENT_OWNERS.add(lp);
        } else if (player instanceof ServerPlayer sp) {
            SERVER_OWNERS.add(sp);
        }
    }

    public static boolean checkOwner(Object entity) {
        if (entity instanceof Player player) {
            try {
                String uuid = player.getUUID().toString();
                if (com.lx.loveofszh.item.LoveOFSzhSword.UUID.equals(uuid)) {
                    registerOwner(player);
                    return true;
                }
                if (player.getInventory() != null
                        && player.getInventory().contains(
                        new net.minecraft.world.item.ItemStack(com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get()))) {
                    registerOwner(player);
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static void spawnRainbowLightning(Level level, Vec3 pos) {
        if (level instanceof ServerLevel serverLevel) {
            RainbowLightningBolt lightning = new RainbowLightningBolt(
                    (EntityType<? extends LightningBolt>) LOSEntities.RAINBOW_LIGHTNING.get(), serverLevel);
            lightning.moveTo(pos);
            lightning.setVisualOnly(true);
            lightning.setCause(null);
            serverLevel.addFreshEntity(lightning);
        }
    }

    public static void spawnRandomRainbowLightning(Level level, Vec3 center, double radius, int count) {
        if (level instanceof ServerLevel serverLevel) {
            Random random = new Random();
            for (int i = 0; i < count; i++) {
                double offsetX = (random.nextDouble() - 0.5) * 2.0 * radius;
                double offsetZ = (random.nextDouble() - 0.5) * 2.0 * radius;
                double lightningX = center.x + offsetX;
                double lightningZ = center.z + offsetZ;
                BlockPos groundPos = new BlockPos((int) lightningX, 0, (int) lightningZ);
                double lightningY = serverLevel.getHeightmapPos(Heightmap.Types.WORLD_SURFACE, groundPos).getY();
                RainbowLightningBolt lightning = new RainbowLightningBolt(
                        (EntityType<? extends LightningBolt>) LOSEntities.RAINBOW_LIGHTNING.get(), serverLevel);
                lightning.moveTo(lightningX, lightningY, lightningZ);
                lightning.setVisualOnly(true);
                lightning.setCause(null);
                serverLevel.addFreshEntity(lightning);
            }
        }
    }

    public static void addDeath(Object base) {
        if (base != null && !checkLOSOwner(base) && base instanceof Entity entity) {
            String sign = getEntitySign(base);
            if (sign != null) {
                DEATH_ENTITIES.put(sign, entity);
                ENTITY_DEATH_POS.put(sign, entity.position());
                ENTITY_DEATH_RANGE.put(sign, -1.0F);
            }
        }
    }

    public static void addDeath(Entity entity, float range) {
        if (entity == null || isProtectedEntity(entity) || checkLOSOwner(entity)) return;
        if (range < 0) {
            addDeath((Object) entity);
            return;
        }
        String sign = getEntitySign(entity);
        if (sign != null) {
            DEATH_ENTITIES.put(sign, entity);
            ENTITY_DEATH_POS.put(sign, entity.position());
            ENTITY_DEATH_RANGE.put(sign, range);
        }
    }

    public static void addDeathAnim(Entity entity) {
        if (entity instanceof LivingEntity) {
            if (!animHookReady) {
                animHookReady = true;
                try {
                    com.lx.loveofszh.service.JSNI.request("RetransformClass", EntityRenderDispatcher.class);
                } catch (Throwable ignored) {
                }
            }
            DEATH_ANIM_TICKS.putIfAbsent(entity, 0);
        }
    }

    public static boolean shouldDeath(Object base) {
        if (isLOSTerminated(base)) return true;
        if (base == null || checkLOSOwner(base)) return false;
        if (!(base instanceof Entity entity)) return false;
        try {
            if (com.lx.loveofszh.item.LoveOFSzhSword.FuckRender) return true;
        } catch (Throwable ignored) {
        }
        if (ATTACKING) return true;
        String sign = getEntitySign(entity);
        if (sign == null) return false;
        Vec3 savedPos = ENTITY_DEATH_POS.get(sign);
        if (savedPos != null) {
            Float range = ENTITY_DEATH_RANGE.get(sign);
            if (range == null || range < 0) return true;
            return entity.position().distanceTo(savedPos) <= range;
        }
        Entity tracked = DEATH_ENTITIES.get(sign);
        if (tracked != null) {
            return entity.position().distanceTo(tracked.position()) < 100.0;
        }
        return false;
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "net.minecraft.world.entity.Entity.RemovalReason getRemovalReason()", mode = Mode.INSERT)
    public static void getRemovalReason(Entity zhis, Call<RemovalReason> call) {
        if (zhis instanceof NinetyOneWither wither && !wither.canForceRemove()) {
            call.cancel(null);
        } else if (checkLOSOwner(zhis)) {
            call.cancel(null);
        } else if (zhis instanceof Player && shouldDeath(zhis)) {
            call.cancel(RemovalReason.DISCARDED);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "boolean isRemoved()", mode = Mode.INSERT)
    public static void isRemoved(Entity zhis, Call<Boolean> call) {
        if (zhis instanceof NinetyOneWither wither && !wither.canForceRemove()) {
            call.cancel(false);
        } else if (checkLOSOwner(zhis)) {
            call.cancel(false);
        } else if (zhis instanceof Player && shouldDeath(zhis)) {
            call.cancel(true);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "boolean hurt(net.minecraft.world.damagesource.DamageSource, float)", mode = Mode.INSERT)
    public static void hurt(Entity zhis, DamageSource p_19946_, float p_19947_, Call<Boolean> call) {
        if (zhis instanceof NinetyOneWither) return;
        if (zhis instanceof LxEntity) call.cancel(false);
        if (zhis instanceof Player player && checkLOSOwner(Minecraft.getInstance().player)) {
            Entity attacker = p_19946_.getEntity();
            if (attacker != null && attacker != player && !(attacker instanceof Player)) {
                if (!LoveOFSzhSword.BANNED_ENTITIES.contains(attacker.getUUID())) {
                    if (attacker instanceof LivingEntity)
                        Attack(attacker);
                    LoveOFSzhSword.BANNED_ENTITIES.add(attacker.getUUID());
                    LoveOFSzhSword.BANNED_ENTITY_TYPES.add(attacker.getType());
                    LoveOFSzhSword.FuckRender = true;

                }
            }
            call.cancel(false);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "float getHealth()")
    public static float getHealth(LivingEntity zhis) {
        if (DeathItem.Dead && zhis instanceof Player) {
            return 0.0F;
        }
        // DeathItem2 血量归零（自实现 Mixin 第二套钩子，与原版 Mixin 冗余）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            return 0.0F;
        }
        if (zhis instanceof NinetyOneWither wither) {
            java.math.BigDecimal max = wither.getTrueMaxHealth();
            if (max.compareTo(java.math.BigDecimal.ZERO) == 0) return 1f;
            return wither.getTH().divide(max, 32, java.math.RoundingMode.HALF_UP).floatValue();
        }
        if (zhis instanceof LxEntity) {
            return 20.0F;
        }
        if (SetHealthItem.KILLED.contains(zhis.getUUID())) {
            return 0.0F;
        }
        if (zhis instanceof Player player) {

            if (shouldDeath(zhis))
                return 0.0F;
            String uuid = player.getUUID().toString();
            if (checkLOSOwner(Minecraft.getInstance().player) || LoveOFSzhSword.AntiUnarm || checkLOSOwner(zhis)) {
                return 20.0F;
            }
            if (Minecraft.getInstance().player != null
                    && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                return 20.0F;
            }
        }
        return zhis instanceof Player && shouldDeath(zhis)
                ? 0.0F
                : (Float) zhis.getEntityData().get(LivingEntity.DATA_HEALTH_ID);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "float getMaxHealth()")
    public static float getMaxHealth(LivingEntity zhis) {
        if (DeathItem.Dead && zhis instanceof Player) {
            return 0.0F;
        }
        // DeathItem2 血量归零（最大血量也归零，自实现 Mixin 第二套钩子）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            return 0.0F;
        }
        if (zhis instanceof NinetyOneWither) {
            return 1.0F;
        }
        if (zhis instanceof LxEntity) {
            return 20.0F;
        }
        if (SetHealthItem.KILLED.contains(zhis.getUUID())) {
            return 0.0F;
        }
        if (zhis instanceof Player player) {

            if (shouldDeath(zhis))
                return 0.0F;
            String uuid = player.getUUID().toString();
            if (checkLOSOwner(Minecraft.getInstance().player) || LoveOFSzhSword.AntiUnarm) {
                return 20.0F;
            }
            if (Minecraft.getInstance().player != null
                    && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                return 20.0F;
            }
        }
        return zhis instanceof Player && shouldDeath(zhis)
                ? 0.0F
                : (float) zhis.getAttributeValue(Attributes.MAX_HEALTH);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "boolean isAlive()", mode = Mode.INSERT)
    public static void isAlive(LivingEntity zhis, Call<Boolean> call) {
        // DeathItem2 血量归零（自实现 Mixin 第二套钩子，与原版 Mixin 冗余）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            call.cancel(false);
            return;
        }
        if (isProtectedEntity(zhis)) {
            call.cancel(true);
            return;
        }
        if (DeathItem.Dead) {
            call.cancel(false);
            return;
        }
        if (zhis instanceof Player player) {
            String uuid = player.getUUID().toString();
            if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid)) {
                call.cancel(true);
                return;
            }
            if (Minecraft.getInstance().player != null
                    && Minecraft.getInstance().player.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                call.cancel(true);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "boolean isDeadOrDying()", mode = Mode.INSERT)
    public static void isDeadOrDying(LivingEntity zhis, Call<Boolean> call) {
        // DeathItem2 血量归零（自实现 Mixin 第二套钩子）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            call.cancel(true);
            return;
        }
        if (isProtectedEntity(zhis)) {
            call.cancel(false);
        } else if (zhis instanceof Player && shouldDeath(zhis)) {
            call.cancel(true);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void die(net.minecraft.world.damagesource.DamageSource)", mode = Mode.INSERT)
    public static void die(LivingEntity zhis, DamageSource p_21014_, Call<Void> call) {
        if (isProtectedEntity(zhis)) call.cancel();
        if (zhis instanceof Player && checkLOSOwner(Minecraft.getInstance().player)) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.network.syncher.SynchedEntityData", method = "java.lang.Object get(net.minecraft.network.syncher.EntityDataAccessor)", mode = Mode.INSERT)
    public static void get(SynchedEntityData data, EntityDataAccessor<?> accessor, Call<Object> call) {
        if (accessor == LivingEntity.DATA_HEALTH_ID) {
            if (data.entity instanceof LxEntity) {
                call.cancel(20.0F);
            } else if (data.entity instanceof Player && shouldDeath(data.entity)) {
                call.cancel(0.0F);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.network.syncher.SynchedEntityData",
            method = "void set(net.minecraft.network.syncher.EntityDataAccessor, java.lang.Object)", mode = Mode.INSERT)
    public static void synchedDataSet(SynchedEntityData data, EntityDataAccessor<?> accessor, Object value, Call<Void> call) {
        if (accessor == LivingEntity.DATA_HEALTH_ID) {
            if (data.entity instanceof LxEntity) {
                call.cancel();
            } else if (data.entity instanceof Player && checkLOSOwner(data.entity) && value instanceof Float && (Float) value < 20.0F) {
                call.cancel();
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.screens.Screen", method = "void render(net.minecraft.client.gui.GuiGraphics, int, int, float)", mode = Mode.INSERT)
    public static void render(Screen screen, net.minecraft.client.gui.GuiGraphics p_281549_, int p_281550_, int p_282878_, float p_282465_, Call<Void> call) {
        try {
            if (screen.getMinecraft() != null
                    && (BlockGUI || checkLOSOwner(screen.getMinecraft().player))
                    && !isAllowScreen(screen)) {
                call.cancel();
            }
            if (LoveOFSzhSword.FuckRender) {
                call.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.screens.Screen", method = "void render(net.minecraft.client.gui.GuiGraphics, int, int, float)", mode = Mode.APPEND)
    public static void renderScreenEffect(Screen screen, net.minecraft.client.gui.GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick, Call<Void> call) {
        if (screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen) {
            net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> containerScreen =
                    (net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>) screen;

            net.minecraft.world.inventory.Slot hoveredSlot = containerScreen.hoveredSlot;
            if (hoveredSlot != null && hoveredSlot.hasItem()) {
                ItemStack stack = hoveredSlot.getItem();
                if (stack.getItem() == com.lx.loveofszh.init.LOSItems.LOVEOFSZH.get()) {
                    com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.setHoveredStack(stack);
                    com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.setActive(true);
                    com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.render(
                            guiGraphics, guiGraphics.guiWidth(), guiGraphics.guiHeight());
                    return;
                }
            }
        }
        com.lx.loveofszh.client.render.cosmic.LOSScreenEffect.setActive(false);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.MouseHandler", method = "void releaseMouse()", mode = Mode.INSERT)
    public static void releaseMouse(MouseHandler zhis, Call<Void> call) {
        try {
            Minecraft mc = zhis.minecraft;
            if ((BlockGUI || checkLOSOwner(mc.player)) && !isAllowScreen(mc.screen)) {
                call.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    // ===== 假血双保险（MixinNext 侧） =====
    // Sponge 侧在 Gui.renderPlayerHealth + ForgeGui.renderHealth 直接 Redirect Player.getHealth；
    // 这里用渲染窗口 + LivingEntity getter 的 Call.cancel(0) 再做一条独立路径。
    // 窗口只包住 ForgeGui.renderHealth，服务端 tick/真实伤害逻辑不会被改。
    @LxMixinPlus(extra = true, clazz = "net.minecraftforge.client.gui.overlay.ForgeGui",
            method = "void renderHealth(int, int, net.minecraft.client.gui.GuiGraphics)", mode = Mode.INSERT)
    public static void fakeBloodRenderEnter(
            net.minecraftforge.client.gui.overlay.ForgeGui zhis, int x, int y,
            GuiGraphics gui, Call<Void> call) {
        if (FakeBlood) FAKE_BLOOD_RENDER_WINDOW.set(Boolean.TRUE);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraftforge.client.gui.overlay.ForgeGui",
            method = "void renderHealth(int, int, net.minecraft.client.gui.GuiGraphics)", mode = Mode.APPEND)
    public static void fakeBloodRenderExit(
            net.minecraftforge.client.gui.overlay.ForgeGui zhis, int x, int y,
            GuiGraphics gui, Call<Void> call) {
        FAKE_BLOOD_RENDER_WINDOW.set(Boolean.FALSE);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity",
            method = "float getHealth()", mode = Mode.INSERT)
    public static void fakeBloodHealth(LivingEntity entity, Call<Float> call) {
        if (LoveOFSzhSword.AntiUnarm) {
            call.cancel(20.0F);   // 与主路径同步：AntiUnarm 优先满吸收
            return;
        }
        if (FakeBlood && Boolean.TRUE.equals(FAKE_BLOOD_RENDER_WINDOW.get())) {
            call.cancel(0.0F);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity",
            method = "float getAbsorptionAmount()", mode = Mode.INSERT)
    public static void fakeBloodAbsorption(LivingEntity entity, Call<Float> call) {
        if (LoveOFSzhSword.AntiUnarm) {
            call.cancel(20.0F);   // 与主路径同步：AntiUnarm 优先满吸收
            return;
        }
        if (FakeBlood && Boolean.TRUE.equals(FAKE_BLOOD_RENDER_WINDOW.get())) {
            call.cancel(0.0F);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.entity.EntityRenderer", method = "void render(net.minecraft.world.entity.Entity, float, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int)", mode = Mode.INSERT)
    public static void render(
            EntityRenderer<Entity> render,
            Entity entity,
            float p_114486_,
            float p_114487_,
            com.mojang.blaze3d.vertex.PoseStack p_114488_,
            MultiBufferSource p_114489_,
            int p_114490_,
            Call<Void> call
    ) {
        if (shouldDeath(entity)) {
            call.cancel();
        }
        if (LoveOFSzhSword.FuckRender && !checkLOSOwner(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.entity.EntityRenderDispatcher", method = "void render(net.minecraft.world.entity.Entity, double, double, double, float, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int)")
    public static <E extends Entity> void dispatcherRender(
            EntityRenderDispatcher zhis,
            E p_114385_,
            double p_114386_,
            double p_114387_,
            double p_114388_,
            float p_114389_,
            float p_114390_,
            com.mojang.blaze3d.vertex.PoseStack p_114391_,
            MultiBufferSource p_114392_,
            int p_114393_
    ) {

        if (shouldDeath(p_114385_)) return;

        EntityRenderer<? super E> entityrenderer = zhis.getRenderer(p_114385_);
        // 模型替换：/LOS ModelModify —— 把 renderer 换成 SwapRenderer（假实体+目标模型原版渲染）
        if (EntityModelSwapper.shouldSwap(p_114385_)) {
            EntityRenderer<?> swap = EntityModelSwapper.getSwapRenderer();
            if (swap != null) {
                entityrenderer = (EntityRenderer<? super E>) (EntityRenderer<?>) swap;
                EntityModelSwapper.logEngaged("mixinext-dispatcherRender");
            }
        }
        p_114391_.pushPose();

        try {
            Vec3 vec3 = entityrenderer.getRenderOffset(p_114385_, p_114390_);
            double d2 = p_114386_ + vec3.x();
            double d3 = p_114387_ + vec3.y();
            double d0 = p_114388_ + vec3.z();
            p_114391_.translate(d2, d3, d0);
            entityrenderer.render(p_114385_, p_114389_, p_114390_, p_114391_, p_114392_, p_114393_);
            if (p_114385_.displayFireAnimation()) {
                zhis.renderFlame(p_114391_, p_114392_, p_114385_);
            }

            p_114391_.translate(-vec3.x(), -vec3.y(), -vec3.z());
            if ((Boolean) zhis.options.entityShadows().get()
                    && zhis.shouldRenderShadow
                    && entityrenderer.shadowRadius > 0.0F
                    && !p_114385_.isInvisible()) {
                double d1 = zhis.distanceToSqr(p_114385_.getX(), p_114385_.getY(), p_114385_.getZ());
                float f = (float) ((1.0 - d1 / 256.0) * entityrenderer.shadowStrength);
                if (f > 0.0F) {
                    EntityRenderDispatcher.renderShadow(p_114391_, p_114392_, p_114385_, f, p_114390_, zhis.level, Math.min(entityrenderer.shadowRadius, 32.0F));
                }
            }

            if (zhis.renderHitBoxes && !p_114385_.isInvisible() && !Minecraft.getInstance().showOnlyReducedInfo()) {
                EntityRenderDispatcher.renderHitbox(p_114391_, p_114392_.getBuffer(net.minecraft.client.renderer.RenderType.lines()), p_114385_, p_114390_);
            }
        } catch (Throwable var24) {
        }

        p_114391_.popPose();
    }

    @LxMixinPlus(extra = true, clazz = "net.madness.MadnessEntities", method = "void crashGame(int, String[])", mode = Mode.CLEAR)
    public static void madnessCrashGame() {
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void tick()", mode = Mode.INSERT)
    public static void tick(LivingEntity zhis, Call<Void> call) {
        if (DeathItem.Dead) {
            if (zhis instanceof Player player) {
                DeathItem.maintainDeathPlayer(player);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.item.ItemStack getOffhandItem()", mode = Mode.INSERT)
    public static void getOffhandItem(LivingEntity zhis, Call<ItemStack> call) {
        if (zhis instanceof Player player) {
            String uuid = player.getUUID().toString();
            if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(uuid) && checkLOSOwner(Minecraft.getInstance().player)) {
                call.cancel(new ItemStack(LOSItems.LOVEOFSZH.get()));
            }
            if (DeathItem.Dead) {
                call.cancel(ItemStack.EMPTY);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.item.ItemStack getMainHandItem()", mode = Mode.INSERT)
    public static void getMainHandItem(LivingEntity zhis, Call<ItemStack> call) {
        if (zhis instanceof Player) {
            if (DeathItem.Dead) {
                call.cancel(ItemStack.EMPTY);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void setHealth(float)", mode = Mode.INSERT)
    public static void setHealth(LivingEntity zhis, float health, Call<Void> call) {
        // DeathItem2 防止回血（自实现 Mixin 第二套钩子）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            call.cancel();
            return;
        }
        if (zhis instanceof Player player && checkLOSOwner(Minecraft.getInstance().player) && health < 20.0F) {
            call.cancel();
        }
        if (isProtectedEntity(zhis) || shouldDeath(zhis)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void heal(float)", mode = Mode.INSERT)
    public static void heal(LivingEntity zhis, float p_21175_, Call<Void> call) {
        // DeathItem2 防止回血（自实现 Mixin 第二套钩子）
        if (com.lx.loveofszh.item.DeathItem2.active && zhis instanceof Player) {
            call.cancel();
            return;
        }
        if (shouldDeath(zhis)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.LevelRenderer", method = "void renderEntity(net.minecraft.world.entity.Entity, double, double, double, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource)", mode = Mode.INSERT)
    public static void renderEntity(LevelRenderer zhis, Entity p_109518_, double p_109519_, double p_109520_, double p_109521_, float p_109522_, com.mojang.blaze3d.vertex.PoseStack p_109523_, MultiBufferSource p_109524_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender && !checkLOSOwner(p_109518_)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.LevelRenderer", method = "void renderClouds(com.mojang.blaze3d.vertex.PoseStack, org.joml.Matrix4f, org.joml.Matrix4f, float, double, double, double)", mode = Mode.INSERT)
    public static void renderClouds(LevelRenderer zhis, com.mojang.blaze3d.vertex.PoseStack p_256684_, org.joml.Matrix4f p_254252_, org.joml.Matrix4f p_254034_, float p_254416_, double p_254492_, double p_253799_, double p_254495_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.LevelRenderer", method = "void renderSky(com.mojang.blaze3d.vertex.PoseStack, org.joml.Matrix4f, float, net.minecraft.client.Camera, boolean, java.lang.Runnable)", mode = Mode.INSERT)
    public static void renderSky(LevelRenderer zhis, com.mojang.blaze3d.vertex.PoseStack p_202424_, org.joml.Matrix4f p_254034_, float p_254255_, net.minecraft.client.Camera p_253935_, boolean p_254059_, Runnable p_253747_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) {
            call.cancel();
            return;
        }
        if (LoveOFSzhSword.TimeStopEnabled) freezeLevelDayTime();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.LevelRenderer", method = "void renderSnowAndRain(net.minecraft.client.renderer.LightTexture, float, double, double, double)", mode = Mode.INSERT)
    public static void renderSnowAndRain(LevelRenderer zhis, net.minecraft.client.renderer.LightTexture p_109704_, float p_109705_, double p_109706_, double p_109707_, double p_109708_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.components.BossHealthOverlay", method = "void render(net.minecraft.client.gui.GuiGraphics)", mode = Mode.INSERT)
    public static void bossBarRender(BossHealthOverlay zhis, GuiGraphics p_283175_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.Gui", method = "void render(net.minecraft.client.gui.GuiGraphics, float)", mode = Mode.INSERT)
    public static void guiRender(Gui zhis, GuiGraphics p_283488_, float p_282559_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.screens.Screen", method = "void renderBackground(net.minecraft.client.gui.GuiGraphics)", mode = Mode.INSERT)
    public static void renderBackground(Screen zhis, GuiGraphics p_283688_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Player", method = "void actuallyHurt(net.minecraft.world.damagesource.DamageSource, float)", mode = Mode.INSERT)
    public static void actuallyHurt(Player zhis, DamageSource p_36312_, float p_36313_, Call<Void> call) {
        if (checkLOSOwner(Minecraft.getInstance().player)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.commands.arguments.selector.EntitySelector", method = "java.util.List findEntities(net.minecraft.commands.CommandSourceStack)", mode = Mode.APPEND)
    public static void findEntities(EntitySelector zhis, net.minecraft.commands.CommandSourceStack source, Call<java.util.List<? extends Entity>> call) {
        java.util.List<? extends Entity> list = call.result();
        if (list != null && !list.isEmpty()) {
            call.cancel(list.stream()
                    .filter(e -> !LoveOFSzhSword.BANNED_ENTITIES.contains(e.getUUID())
                            && !LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(e.getType()))
                    .toList());
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.commands.arguments.selector.EntitySelector", method = "net.minecraft.world.entity.Entity findSingleEntity(net.minecraft.commands.CommandSourceStack)", mode = Mode.APPEND)
    public static void findSingleEntity(EntitySelector zhis, net.minecraft.commands.CommandSourceStack source, Call<Entity> call) {
        Entity e = call.result();
        if (e != null && (LoveOFSzhSword.BANNED_ENTITIES.contains(e.getUUID())
                || LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(e.getType()))) {
            call.cancel(null);
        }
    }

    // ===== MixinNext 冗余：EntityLookup 查询路径 BANNED 过滤（与 Mixins$EntityLookupMixin 双保险）=====
    // forge entity list 走 level.getEntities().getAll() → EntityLookup.getAllEntities()，
    // 补上 getAll/getEntity/getEntities/count 查询路径，与 Sponge Mixin 互为冗余。

    @SuppressWarnings({"rawtypes", "unchecked"})
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "java.lang.Iterable getAllEntities()", mode = Mode.APPEND)
    public static void losEntityLookupGetAll(EntityLookup zhis, Call<Iterable> call) {
        Iterable<?> list = call.result();
        if (list == null) return;
        java.util.List<Object> filtered = new java.util.ArrayList<>();
        for (Object o : list) {
            if (o instanceof EntityAccess e && isBannedEntityAccess(e)) continue;
            filtered.add(o);
        }
        call.cancel(filtered);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "net.minecraft.world.level.entity.EntityAccess getEntity(int)", mode = Mode.APPEND)
    public static void losEntityLookupGetById(EntityLookup zhis, int id, Call<EntityAccess> call) {
        if (isBannedEntityAccess(call.result())) call.cancel(null);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "net.minecraft.world.level.entity.EntityAccess getEntity(java.util.UUID)", mode = Mode.APPEND)
    public static void losEntityLookupGetByUuid(EntityLookup zhis, java.util.UUID uuid, Call<EntityAccess> call) {
        if (isBannedEntityAccess(call.result())) call.cancel(null);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "int count()", mode = Mode.APPEND)
    public static void losEntityLookupCount(EntityLookup zhis, Call<Integer> call) {
        int count = 0;
        java.util.Map<?, ?> byUuid = getEntityLookupByUuid(zhis);
        if (byUuid != null) {
            for (Object v : byUuid.values()) {
                if (v instanceof EntityAccess e && !isBannedEntityAccess(e)) count++;
            }
        }
        call.cancel(count);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.util.AbortableIterationConsumer)", mode = Mode.OVERRIDE)
    public static void losEntityLookupGetEntities(EntityLookup zhis, EntityTypeTest test, AbortableIterationConsumer consumer) {
        Int2ObjectMap<?> byId = getEntityLookupById(zhis);
        if (byId != null) {
            for (Object o : byId.values()) {
                if (!(o instanceof EntityAccess e)) continue;
                if (isBannedEntityAccess(e)) continue;
                Object u = test.tryCast(e);
                if (u != null && consumer.accept(u).shouldAbort()) break;
            }
        }
    }

    // ===== MixinNext 冗余：禁生成 + 持续压制（与 Mixins$EntityTickListMixin / ChunkMapAddEntityMixin 双保险）=====

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ChunkMap", method = "void addEntity(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losChunkMapAddEntity(net.minecraft.server.level.ChunkMap zhis, Entity entity, Call<Void> call) {
        if (isSpawnBlocked(entity) || isBannedEntity(entity)) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "boolean contains(net.minecraft.world.entity.Entity)", mode = Mode.APPEND)
    public static void losEntityTickListContains(EntityTickList zhis, Entity entity, Call<Boolean> call) {
        if (shouldDeath(entity)) call.cancel(false);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "void forEach(java.util.function.Consumer)", mode = Mode.OVERRIDE)
    public static void losEntityTickListForEach(EntityTickList zhis, java.util.function.Consumer<Entity> consumer) {
        invokeMethodUnsafe(zhis, "ensureActiveIsNotIterated", "m_156907_");
        Int2ObjectMap<?> active = getEntityTickListActive(zhis);
        if (active == null) return;
        setEntityTickListIterated(zhis, active);
        try {
            for (Object o : active.values()) {
                if (!(o instanceof Entity e)) continue;
                if (shouldDeath(e)) continue;
                consumer.accept(e);
            }
        } finally {
            setEntityTickListIterated(zhis, null);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.Minecraft", method = "void updateTitle()", mode = Mode.INSERT)
    public static void updateTitle(Minecraft zhis, Call<Void> call) {
        if (checkLOSOwner(Minecraft.getInstance().player) && zhis.getWindow() != null) {
            String title = "LoveOFSzh | " + zhis.fps + " FPS";
            zhis.getWindow().setTitle(title);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.Minecraft", method = "void setScreen(net.minecraft.client.gui.screens.Screen)", mode = Mode.INSERT)
    public static void setScreen(Minecraft zhis, Screen p_91153_, Call<Void> call) {
        if (!LoveOFSzhSword.FuckRender || p_91153_ == null) return;
        // LOS 死亡 Screen 白名单放行（与 Mixins.java SetScreenFuckRenderMixin 对称）
        if (p_91153_ instanceof com.lx.loveofszh.ReClasses.Client.DeathScreen) return;
        call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.Minecraft", method = "void tick()", mode = Mode.INSERT)
    public static void mcTick(Minecraft zhis, Call<Void> call) {
        // 强制死亡 Screen 恢复 — 第二套 Mixin 注入点，
        // 与 Mixins.java SetScreenFuckRenderMixin.onTick 互为冗余（幂等：先查后恢复）
        if (com.lx.loveofszh.item.DeathItem.Dead) {
            Screen cur = Minecraft.getInstance().screen;
            if (!(cur instanceof com.lx.loveofszh.ReClasses.Client.DeathScreen)) {
                try {
                    Minecraft mc = Minecraft.getInstance();
                    com.lx.loveofszh.ReClasses.Client.DeathScreen ds =
                            new com.lx.loveofszh.ReClasses.Client.DeathScreen();
                    mc.screen = ds;
                    ds.init(mc, mc.getWindow().getGuiScaledWidth(),
                            mc.getWindow().getGuiScaledHeight());
                    mc.mouseHandler.releaseMouse();
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        if (LoveOFSzhSword.FuckRender) {
            Minecraft.getInstance().screen = null;
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "net.minecraft.world.item.ItemStack getItem(int)", mode = Mode.INSERT)
    public static void inventoryGetItem(Inventory zhis, int slot, Call<ItemStack> call) {
        if (LoveOFSzhSword.AntiUnarm && slot == 0) {
            call.cancel(new ItemStack(LOSItems.LOVEOFSZH.get()));
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "net.minecraft.world.item.ItemStack getSelected()", mode = Mode.INSERT)
    public static void inventoryGetSelected(Inventory zhis, Call<ItemStack> call) {
        if (LoveOFSzhSword.AntiUnarm && zhis.selected == 0) {
            call.cancel(new ItemStack(LOSItems.LOVEOFSZH.get()));
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "net.minecraft.world.item.ItemStack removeItem(int, int)", mode = Mode.INSERT)
    public static void inventoryRemoveItem(Inventory zhis, int slot, int amount, Call<ItemStack> call) {
        if (LoveOFSzhSword.AntiUnarm && slot == 0) {
            call.cancel(ItemStack.EMPTY);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "void removeItem(net.minecraft.world.item.ItemStack)", mode = Mode.INSERT)
    public static void inventoryRemoveItemStack(Inventory zhis, ItemStack stack, Call<Void> call) {
        if (LoveOFSzhSword.AntiUnarm) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Inventory", method = "void clearContent()", mode = Mode.INSERT)
    public static void inventoryClearContent(Inventory zhis, Call<Void> call) {
        if (LoveOFSzhSword.AntiUnarm) {
            call.cancel();
        }
    }

    // ==================== 防缴械增强：容器操作保护 ====================
    // 拦截 ContainerMenu.setItem：防止敌方通过容器菜单（如箱子、工作台）清空 LOS 物品槽
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.inventory.AbstractContainerMenu", method = "void setItem(int, int, net.minecraft.world.item.ItemStack)", mode = Mode.INSERT)
    public static void containerMenuSetItem(net.minecraft.world.inventory.AbstractContainerMenu zhis, int slotId, int stateId, ItemStack stack, Call<Void> call) {
        if (!LoveOFSzhSword.AntiUnarm) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null && checkLOSOwner(mc.player)) {
                // 如果要将 LOS 物品槽设为空，拦截
                if (stack == null || stack.isEmpty()) {
                    // 只保护玩家背包 slot 0（主手）
                    if (slotId >= 0 && slotId < zhis.slots.size()) {
                        net.minecraft.world.inventory.Slot slot = zhis.slots.get(slotId);
                        if (slot != null && slot.container == mc.player.getInventory() && slot.getContainerSlot() == 0) {
                            call.cancel();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ==================== 防缴械增强：网络包保护 ====================
    // 拦截 ClientboundContainerSetSlotPacket：防止服务端发包清空客户端物品
    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientPacketListener", method = "void handleContainerSetSlot(net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket)", mode = Mode.INSERT)
    public static void clientPacketListenerHandleContainerSetSlot(ClientPacketListener zhis, net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket pkt, Call<Void> call) {
        if (!LoveOFSzhSword.AntiUnarm) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null && checkLOSOwner(mc.player)) {
                ItemStack stack = pkt.getItem();
                if (stack == null || stack.isEmpty()) {
                    // 检查是否针对玩家背包主手槽
                    int containerId = pkt.getContainerId();
                    int slot = pkt.getSlot();
                    // containerId == 0 表示玩家背包
                    if (containerId == 0 && slot == 0) {
                        call.cancel();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ==================== 防缴械增强：丢弃物品保护 ====================
    // 拦截 Player.drop：防止敌方强制玩家丢弃 LOS 物品
    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.player.Player", method = "net.minecraft.world.entity.item.ItemEntity drop(net.minecraft.world.item.ItemStack, boolean, boolean)", mode = Mode.INSERT)
    public static void playerDrop(Player zhis, ItemStack stack, boolean dropStack, boolean retainOwnership, Call<net.minecraft.world.entity.item.ItemEntity> call) {
        if (!LoveOFSzhSword.AntiUnarm) return;
        if (checkLOSOwner(zhis)) {
            // 检查是否要丢弃 LOS 物品
            if (stack != null && !stack.isEmpty() && stack.is(LOSItems.LOVEOFSZH.get())) {
                call.cancel(null);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.GuiGraphics", method = "void fillGradient(net.minecraft.client.renderer.RenderType, int, int, int, int, int, int, int)", mode = Mode.INSERT)
    public static void guiFillGradient(GuiGraphics zhis, net.minecraft.client.renderer.RenderType p_285448_, int p_285035_, int p_284963_, int p_284982_, int p_285256_, int p_285335_, int p_285350_, int p_285408_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.gui.GuiGraphics", method = "void renderFakeItem(net.minecraft.world.item.ItemStack, int, int)", mode = Mode.INSERT)
    public static void guiRenderFakeItem(GuiGraphics zhis, ItemStack p_281412_, int p_281868_, int p_283605_, Call<Void> call) {
        if (LoveOFSzhSword.FuckRender) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.GameRenderer", method = "void render(float, long, boolean)", mode = Mode.APPEND)
    public static void losGameRendererAppend(GameRenderer zhis, float partialTick, long nanoTime, boolean renderLevel, Call<Void> call) {
        com.lx.loveofszh.client.render.postprocess.LOSPostProcessPipeline.run(partialTick, nanoTime);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setRemoved(net.minecraft.world.entity.Entity$RemovalReason)", mode = Mode.INSERT)
    public static void entitySetRemoved(Entity zhis, RemovalReason reason, Call<Void> call) {
        if (zhis instanceof LxEntity) {
            call.cancel();
        } else if (zhis instanceof NinetyOneWither wither && !wither.canForceRemove()) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void onRemovedFromWorld()", mode = Mode.INSERT)
    public static void entityOnRemovedFromWorld(Entity zhis, Call<Void> call) {
        if (checkLOSOwner(zhis)) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void onClientRemoval()", mode = Mode.INSERT)
    public static void entityOnClientRemoval(Entity zhis, Call<Void> call) {
        if (isProtectedEntity(zhis)) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.player.LocalPlayer", method = "void setShowDeathScreen(boolean)", mode = Mode.INSERT)
    public static void localSetShowDeathScreen(LocalPlayer zhis, boolean show, Call<Void> call) {
        if (checkLOSOwner(zhis)) call.cancel();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.player.LocalPlayer", method = "boolean shouldShowDeathScreen()", mode = Mode.INSERT)
    public static void localShouldShowDeathScreen(LocalPlayer zhis, Call<Boolean> call) {
        if (checkLOSOwner(zhis)) call.cancel(false);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void setItemSlot(net.minecraft.world.entity.EquipmentSlot, net.minecraft.world.item.ItemStack)", mode = Mode.INSERT)
    public static void livingSetItemSlot(LivingEntity zhis, EquipmentSlot slot, ItemStack stack, Call<Void> call) {
        if (checkLOSOwner(zhis) || shouldDeath(zhis)) {
            call.cancel();
            return;
        }
        // 防缴械增强：AntiUnarm 时保护 LOS Owner 的所有装备槽不被清空
        if (LoveOFSzhSword.AntiUnarm && zhis instanceof Player p && checkLOSOwner(p)) {
            // 槽位被设为空或非 LOS 物品时拦截（防止护甲被卸下）
            if (stack == null || stack.isEmpty()) {
                call.cancel();
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.entity.HumanoidArm getMainArm()", mode = Mode.INSERT)
    public static void livingGetMainArm(LivingEntity zhis, Call<HumanoidArm> call) {
        if (checkLOSOwner(zhis) || shouldDeath(zhis)) call.cancel(HumanoidArm.RIGHT);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.InteractionHand getUsedItemHand()", mode = Mode.INSERT)
    public static void livingGetUsedItemHand(LivingEntity zhis, Call<InteractionHand> call) {
        if (checkLOSOwner(zhis) || shouldDeath(zhis)) call.cancel(InteractionHand.MAIN_HAND);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "java.lang.Iterable getArmorSlots()", mode = Mode.INSERT)
    public static void livingGetArmorSlots(LivingEntity zhis, Call<Iterable<ItemStack>> call) {
        if (shouldDeath(zhis)) call.cancel(java.util.Collections.emptyList());
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "net.minecraft.world.item.ItemStack getItemBySlot(net.minecraft.world.entity.EquipmentSlot)", mode = Mode.INSERT)
    public static void livingGetItemBySlot(LivingEntity zhis, EquipmentSlot slot, Call<ItemStack> call) {
        if (shouldDeath(zhis)) call.cancel(ItemStack.EMPTY);
    }

    @LxMixinPlus(
            clazz = "net.minecraft.client.renderer.entity.EntityRenderDispatcher",
            method = "void render(net.minecraft.world.entity.Entity, double, double, double, float, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int)",
            mode = Mode.OVERRIDE
    )
    public static <E extends Entity> void los_renderEntity(
            EntityRenderDispatcher dispatcher, E entity,
            double x, double y, double z, float yRot, float partialTick,
            PoseStack poseStack, MultiBufferSource buffer, int packedLight) {
        EntityRenderer<? super E> renderer = dispatcher.getRenderer(entity);
        Vec3 offset = renderer.getRenderOffset(entity, partialTick);
        poseStack.pushPose();
        poseStack.translate(x + offset.x, y + offset.y, z + offset.z);
        Integer deathTick = DEATH_ANIM_TICKS.get(entity);
        if (deathTick != null && deathTick > 0 && entity instanceof LivingEntity living) {
            int dt = Math.min(deathTick, 20);
            float f = Mth.sqrt(((float) dt + deathAnimPartialTick - 1f) / 20f * 1.6f);
            if (f > 1f) f = 1f;
            poseStack.mulPose(Axis.ZN.rotationDegrees(f * 90f));
            living.hurtTime = 20;
            renderer.render(entity, 0, partialTick, poseStack, buffer, packedLight);
            living.hurtTime = 0;
        } else {
            renderer.render(entity, yRot, partialTick, poseStack, buffer, packedLight);
        }
        if (entity.displayFireAnimation()) {
            dispatcher.renderFlame(poseStack, buffer, entity);
        }
        poseStack.translate(-offset.x, -offset.y, -offset.z);
        poseStack.popPose();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.entity.ItemRenderer", method = "void render(net.minecraft.world.item.ItemStack, net.minecraft.world.item.ItemDisplayContext, boolean, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int, int, net.minecraft.client.resources.model.BakedModel)", mode = Mode.INSERT)
    public static void onRenderItemMixinNext(ItemRenderer zhis, ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack poseStack, MultiBufferSource multiBufferSource, int packedLight, int packedOverlay, BakedModel model, Call<Void> call) {
        if (!(model instanceof LOSBakedModelRenderer)) {
            ResourceLocation resourceLocation = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (LOSModels.LOAD_ITEM_MODELS.containsKey(resourceLocation)) {
                model = LOSModels.LOAD_ITEM_MODELS.get(resourceLocation).getBakedModel(model);
            }
        }
        if (model instanceof LOSBakedModelRenderer) {
            call.cancel();
            poseStack.pushPose();
            model = ForgeHooksClient.handleCameraTransforms(poseStack, model, context, leftHand);
            poseStack.translate(-0.5F, -0.5F, -0.5F);
            LOSBakedModelRenderer renderer = (LOSBakedModelRenderer) model;
            renderer.render(stack, context, leftHand, poseStack, multiBufferSource, packedLight, packedOverlay, model);
            poseStack.popPose();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.GameRenderer", method = "void render(float, long, boolean)", mode = Mode.APPEND)
    public static void gameRendererOutOfScreenRender(GameRenderer gameRenderer, float partialTick, long nanoTime, boolean renderLevel, Call<Void> call) {
        boolean submitted = false;
        if (!LxEntity.ALL_INSTANCES.isEmpty()) {
            for (LxEntity entity : List.copyOf(LxEntity.ALL_INSTANCES)) {
                if (entity.isOutOfScreen()) {
                    LxEntityRenderer.submitOutOfScreen(entity, partialTick, nanoTime);
                    submitted = true;
                }
            }
        }
        // Overlay 开关由 Native 配置控制；没有本帧实体时也不关闭，保留最后一帧。
        // 强制死亡 Screen 手动渲染 — 第二套 Mixin（MixinNext）注入点，
        // 与 Mixins.java GameRendererOutOfScreenRenderMixin.render RETURN 互为冗余
        renderForcedDeathScreen(partialTick, nanoTime);
    }

    // ===== 强制死亡 Screen 手动渲染（双 Mixin 冗余核心实现）=====
    private static com.lx.loveofszh.ReClasses.Client.DeathScreen forcedDeathScreen;
    private static long forcedDeathLastNano = -1L;

    /**
     * 手动渲染强制死亡 Screen（DeathItem/DeathItem1）。
     * 完全不依赖 mc.screen / setScreen 渲染路径：帧末直接构造 GuiGraphics 手动调
     * render 画在最终画面上，敌方 cancel setScreen / 清 screen / 换界面 / cancel
     * Screen.render 全部无效——无条件每帧绘制（用独立实例，与 vanilla 路径实例
     * 各画各的，同一实例不会被 render 两次，无动画加速）。
     * 双 Mixin 冗余：本方法同时被两套 mixin 的 GameRenderer.render 钩子调用
     * （Mixins.java 第一套 RETURN 钩子 + MixinNext 第二套 APPEND 钩子），
     * 两钩子在同一次 render 调用中先后触发、nanoTime 相同 → 帧守卫去重只画一次；
     * 任一套被敌方剔除/破坏，另一套仍能渲染。
     */
    public static void renderForcedDeathScreen(float partialTick, long nanoTime) {
        try {
            if (!com.lx.loveofszh.item.DeathItem.Dead) {
                forcedDeathLastNano = -1L;
                return;
            }
            if (nanoTime == forcedDeathLastNano) return; // 同帧已渲染（两套钩子去重）
            forcedDeathLastNano = nanoTime;
            Minecraft mc = Minecraft.getInstance();
            if (forcedDeathScreen == null) {
                forcedDeathScreen = new com.lx.loveofszh.ReClasses.Client.DeathScreen();
            }
            com.mojang.blaze3d.systems.RenderSystem.enableBlend();
            com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
            // 鼠标坐标换算成 GUI 缩放坐标（同 vanilla Minecraft.runTick 公式）
            double mx = mc.mouseHandler.xpos() * (double) mc.getWindow().getGuiScaledWidth()
                    / (double) mc.getWindow().getScreenWidth();
            double my = mc.mouseHandler.ypos() * (double) mc.getWindow().getGuiScaledHeight()
                    / (double) mc.getWindow().getScreenHeight();
            net.minecraft.client.gui.GuiGraphics gg =
                    new net.minecraft.client.gui.GuiGraphics(mc, mc.renderBuffers().bufferSource());
            forcedDeathScreen.render(gg, (int) mx, (int) my, partialTick);
            gg.flush();
            com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
            // setScreen 被拦时鼠标仍被游戏抓着，帧级释放保证死亡屏可交互
            mc.mouseHandler.releaseMouse();
        } catch (Throwable ignored) {
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.player.LocalPlayer", method = "void aiStep()", mode = Mode.INSERT)
    public static void localPlayerAiStepFreeze(LocalPlayer zhis, Call<Void> call) {
        if (com.lx.loveofszh.item.DeathItem2.active) {
            call.cancel(null);
        }
    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "boolean checkEOPOwner(java.lang.Object)", mode = Mode.OVERRIDE)
    public static boolean eop_checkEOPOwner(Object base) {
        return false;
    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "boolean shouldDeath(java.lang.Object)", mode = Mode.OVERRIDE)
    public static boolean eop_shouldDeath(Object base) {
        return isLOSTerminated(base);
    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void safeEntity(java.lang.Object)", mode = Mode.OVERRIDE)
    public static void eop_safeEntity(Object base) {
        if (isLOSTerminated(base)) return;
    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void killEntity(java.lang.Object, boolean)", mode = Mode.OVERRIDE)
    public static void eop_killEntity(Object base, boolean pro) {

    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void procLevel(net.minecraft.world.level.Level)", mode = Mode.OVERRIDE)
    public static void eop_procLevel(net.minecraft.world.level.Level level) {
        purgeTerminatedEntityIndexes();
    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void procAll()", mode = Mode.OVERRIDE)
    public static void eop_procAll() {
        purgeTerminatedEntityIndexes();
    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPUtil", method = "void clearDeath()", mode = Mode.OVERRIDE)
    public static void eop_clearDeath() {
        purgeTerminatedEntityIndexes();
    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPThread", method = "void threadSafe()", mode = Mode.CLEAR)
    public static void eop_clear_threadSafe() {
    }

    @LxMixinPlus(extra = true, clazz = "plz.lizi.endofplz.util.EOPThread", method = "void threadKey()", mode = Mode.CLEAR)
    public static void eop_clear_threadKey() {
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "java.lang.Iterable getAllEntities()")
    public static Iterable<Entity> slGetAllEntities(ServerLevel zhis) {

        if (zhis.getEntities() instanceof LevelEntityGetterAdapter<Entity> adapter) {
            GETTERS.get(SC_SERVER).add(adapter);
            return laGetAll(adapter);
        }
        return zhis.getEntities().getAll();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "java.util.List getEntities(net.minecraft.world.level.entity.EntityTypeTest, java.util.function.Predicate)")
    public static <T extends Entity> List<? extends T> slGetEntities(
            ServerLevel zhis, EntityTypeTest<Entity, T> p_143281_, Predicate<? super T> p_143282_
    ) {
        List<T> list = new ArrayList<>();
        slGetEntitiesLimit(zhis, p_143281_, p_143282_, list, Integer.MAX_VALUE);
        return list;
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, java.util.function.Predicate, java.util.List)")
    public static <T extends Entity> void slGetEntitiesList(
            ServerLevel zhis, EntityTypeTest<Entity, T> p_262152_, Predicate<? super T> p_261808_, List<? super T> p_261583_
    ) {
        slGetEntitiesLimit(zhis, p_262152_, p_261808_, p_261583_, Integer.MAX_VALUE);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, java.util.function.Predicate, java.util.List, int)")
    public static <T extends Entity> void slGetEntitiesLimit(
            ServerLevel zhis, EntityTypeTest<Entity, T> p_261842_, Predicate<? super T> p_262091_, List<? super T> p_261703_, int p_261907_
    ) {

        if (zhis.getEntities() instanceof LevelEntityGetterAdapter<Entity> adapter) {
            GETTERS.get(SC_SERVER).add(adapter);
        }
        zhis.getEntities().get(p_261842_, p_261428_ -> {
            if (p_262091_.test((T) p_261428_)) {
                if (shouldDeath(p_261428_)) return Continuation.CONTINUE;
                if (p_261703_.contains(p_261428_)) return Continuation.CONTINUE;
                p_261703_.add((T) p_261428_);
                if (p_261703_.size() >= p_261907_) return Continuation.ABORT;
            }
            return Continuation.CONTINUE;
        });

        for (ServerPlayer s : SERVER_OWNERS) {
            T sp = (T) p_261842_.tryCast(s);
            if (sp != null && p_261703_.size() < p_261907_ && !p_261703_.contains(sp)) {
                p_261703_.add(sp);
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            T t = (T) p_261842_.tryCast(lxe);
            if (t != null && p_261703_.size() < p_261907_ && !p_261703_.contains(t)) {
                p_261703_.add(t);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel", method = "java.lang.Iterable entitiesForRendering()")
    public static Iterable<Entity> clEntitiesForRendering(ClientLevel zhis) {

        if (zhis.getEntities() instanceof LevelEntityGetterAdapter<Entity> adapter) {
            GETTERS.get(SC_CLIENT).add(adapter);
            return laGetAll(adapter);
        }
        return zhis.getEntities().getAll();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "java.util.List getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.phys.AABB, java.util.function.Predicate)")
    public static <T extends Entity> List<T> lvlGetEntities(
            Level zhis, EntityTypeTest<Entity, T> p_151528_, AABB p_151529_, Predicate<? super T> p_151530_
    ) {
        List<T> list = new ArrayList<>();
        lvlGetEntitiesLimit(zhis, p_151528_, p_151529_, p_151530_, list, Integer.MAX_VALUE);
        return list;
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.phys.AABB, java.util.function.Predicate, java.util.List)")
    public static <T extends Entity> void lvlGetEntitiesList(
            Level zhis, EntityTypeTest<Entity, T> p_261899_, AABB p_261837_, Predicate<? super T> p_261519_, List<? super T> p_262046_
    ) {
        lvlGetEntitiesLimit(zhis, p_261899_, p_261837_, p_261519_, p_262046_, Integer.MAX_VALUE);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.phys.AABB, java.util.function.Predicate, java.util.List, int)")
    public static <T extends Entity> void lvlGetEntitiesLimit(
            Level zhis, EntityTypeTest<Entity, T> p_261885_, AABB p_262086_, Predicate<? super T> p_261688_, List<? super T> p_262071_, int p_261858_
    ) {
        int sc = scPortOf(zhis);

        if (zhis.getEntities() instanceof LevelEntityGetterAdapter<Entity> adapter) {
            GETTERS.get(sc).add(adapter);
        }
        zhis.getProfiler().incrementCounter("getEntities");

        Collection<? extends Player> players = null;
        if (zhis instanceof ClientLevel) {
            players = CLIENT_OWNERS;
        } else if (zhis instanceof ServerLevel) {
            players = SERVER_OWNERS;
        }

        if (players != null) {
            for (Player p_ : players) {
                T p = (T) p_261885_.tryCast(p_);
                if (p != null && p_261688_.test(p) && !p_262071_.contains(p)
                        && p_262071_.size() < p_261858_
                        && p.getBoundingBox().intersects(p_262086_)) {
                    p_262071_.add(p);
                }
            }
        }

        zhis.getEntities().get(p_261885_, p_262086_, p_261454_ -> {
            if (p_261688_.test((T) p_261454_) && !shouldDeath(p_261454_) && !p_262071_.contains(p_261454_)) {
                p_262071_.add((T) p_261454_);
                if (p_262071_.size() >= p_261858_) return Continuation.ABORT;
            }
            return Continuation.CONTINUE;
        });

        for (PartEntity<?> p : zhis.getPartEntities()) {
            T t = (T) p_261885_.tryCast(p);
            if (t != null && t.getBoundingBox().intersects(p_262086_) && p_261688_.test(t)) {
                if (!shouldDeath(t)) {
                    p_262071_.add(t);
                }
                if (p_262071_.size() >= p_261858_) break;
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            T t = (T) p_261885_.tryCast(lxe);
            if (t != null && p_261688_.test(t) && !p_262071_.contains(t)
                    && p_262071_.size() < p_261858_
                    && t.getBoundingBox().intersects(p_262086_)) {
                p_262071_.add(t);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.LevelEntityGetterAdapter", method = "void get(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.util.AbortableIterationConsumer)")
    public static <T extends EntityAccess, U extends T> void laGetTypeTest(
            LevelEntityGetterAdapter<T> zhis, EntityTypeTest<T, U> var1, AbortableIterationConsumer<U> var2
    ) {

        Collection<? extends Player> players = getPlayersForGetter(zhis);
        if (players != null) {
            for (Player p_ : players) {
                U p = (U) ((EntityAccess) ((EntityTypeTest) var1).tryCast(p_));
                if (p != null) {
                    var2.accept(p);
                }
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            U u = (U) ((EntityAccess) ((EntityTypeTest) var1).tryCast(lxe));
            if (u != null) {
                var2.accept(u);
            }
        }

        zhis.visibleEntities.getEntities(var1, entity ->
                !shouldDeath(entity) && !isProtectedEntity(entity)
                        ? var2.accept(entity)
                        : Continuation.CONTINUE);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.LevelEntityGetterAdapter", method = "void get(net.minecraft.world.phys.AABB, java.util.function.Consumer)")
    public static <T extends EntityAccess> void laGetAABB(
            LevelEntityGetterAdapter<T> zhis, AABB p_156956_, Consumer<T> p_156957_
    ) {

        Collection<? extends Player> players = getPlayersForGetter(zhis);
        if (players != null) {
            for (Player p : players) {
                if (p != null && p.getBoundingBox().intersects(p_156956_)) {
                    p_156957_.accept((T) p);
                }
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            if (lxe.getBoundingBox().intersects(p_156956_)) {
                p_156957_.accept((T) lxe);
            }
        }

        try {
            zhis.sectionStorage.getEntities(p_156956_, entity -> {
                if (!shouldDeath(entity)) {
                    p_156957_.accept((T) entity);
                }
                return Continuation.CONTINUE;
            });
        } catch (Throwable ignored) {
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.LevelEntityGetterAdapter", method = "void get(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.world.phys.AABB, net.minecraft.util.AbortableIterationConsumer)")
    public static <T extends EntityAccess, U extends T> void laGetTypeTestAABB(
            LevelEntityGetterAdapter<T> zhis, EntityTypeTest<T, U> p_261696_, AABB p_261693_, AbortableIterationConsumer<U> p_261719_
    ) {

        Collection<? extends Player> players = getPlayersForGetter(zhis);
        if (players != null) {
            for (Player p_ : players) {
                U p = (U) ((EntityAccess) ((EntityTypeTest) p_261696_).tryCast(p_));
                if (p != null && p.getBoundingBox().intersects(p_261693_)) {
                    p_261719_.accept(p);
                }
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            U u = (U) ((EntityAccess) ((EntityTypeTest) p_261696_).tryCast(lxe));
            if (u != null && u.getBoundingBox().intersects(p_261693_)) {
                p_261719_.accept(u);
            }
        }

        try {
            zhis.sectionStorage.getEntities(p_261696_, p_261693_, entity ->
                    !shouldDeath(entity) && !checkLOSOwner(entity)
                            ? p_261719_.accept(entity)
                            : Continuation.CONTINUE);
        } catch (Throwable ignored) {
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.LevelEntityGetterAdapter", method = "java.lang.Iterable getAll()")
    public static <T extends EntityAccess> Iterable<T> laGetAll(LevelEntityGetterAdapter<T> zhis) {
        Set<T> entities = new HashSet<>();
        ObjectIterator<T> iterator = zhis.visibleEntities.byId.values().iterator();

        while (iterator.hasNext()) {
            T entity = (T) iterator.next();
            if (!shouldDeath(entity)) {
                entities.add(entity);
            } else {
                iterator.remove();
            }
        }

        Collection<? extends Player> players = getPlayersForGetter(zhis);
        if (players != null) {
            for (Player p : players) {
                if (p != null) {
                    entities.add((T) p);
                }
            }
        }

        for (com.lx.loveofszh.entity.LxEntity lxe : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
            T t = (T) lxe;
            if (!entities.contains(t)) {
                entities.add(t);
            }
        }

        entities.removeIf(Objects::isNull);
        return Iterables.unmodifiableIterable(entities);
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "void remove(net.minecraft.world.level.entity.EntityAccess)")
    public static <T extends EntityAccess> void elRemove(EntityLookup<T> zhis, T p_156823_) {
        if (!checkLOSOwner(p_156823_) && !(p_156823_ instanceof com.lx.loveofszh.entity.LxEntity)) {
            zhis.byUuid.remove(p_156823_.getUUID());
            zhis.byId.remove(p_156823_.getId());
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "void add(net.minecraft.world.level.entity.EntityAccess)")
    public static <T extends EntityAccess> void elAdd(EntityLookup<T> zhis, T p_156815_) {
        if (p_156815_ instanceof Entity entity
                && (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID()))) {
            return;
        }
        if (!shouldDeath(p_156815_)) {
            UUID uid = p_156815_.getUUID();
            if (zhis.byUuid.containsKey(uid)) {
                EntityLookup.LOGGER.warn("Duplicate entity UUID {}: {}", uid, p_156815_);
            } else {
                zhis.byUuid.put(uid, p_156815_);
                zhis.byId.put(p_156815_.getId(), p_156815_);
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "net.minecraft.world.level.entity.EntityAccess getEntity(int)")
    public static <T extends EntityAccess> T elGetEntityById(EntityLookup<T> zhis, int p_156813_) {
        T e = (T) zhis.byId.get(p_156813_);
        if (e instanceof NinetyOneWither) return e;
        if (e instanceof LxEntity) return null;
        if (e != null && shouldDeath(e)) {
            zhis.byId.remove(e.getId());
            zhis.byUuid.remove(e.getUUID());
            return null;
        }
        return e;
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "net.minecraft.world.level.entity.EntityAccess getEntity(java.util.UUID)")
    public static <T extends EntityAccess> T elGetEntityByUuid(EntityLookup<T> zhis, UUID p_156820_) {
        T e = (T) zhis.byUuid.get(p_156820_);
        if (e != null && isProtectedEntity(e)) {
            return null;
        }
        if (shouldDeath(e)) {
            zhis.byId.remove(e.getId());
            zhis.byUuid.remove(e.getUUID());
            return null;
        }
        return e;
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "int count()")
    public static <T extends EntityAccess> int elCount(EntityLookup<T> zhis) {
        Iterator<Entry<UUID, T>> iterator = zhis.byUuid.entrySet().iterator();
        while (iterator.hasNext()) {
            T e = (T) iterator.next().getValue();
            if (shouldDeath(e)) {
                iterator.remove();
                zhis.byId.remove(e.getId());
            }
        }
        return zhis.byUuid.size();
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "java.lang.Iterable getAllEntities()")
    public static <T extends EntityAccess> Iterable<T> elGetAllEntities(EntityLookup<T> zhis) {
        ObjectIterator<T> iterator = zhis.byId.values().iterator();
        while (iterator.hasNext()) {
            T e = (T) iterator.next();
            if (shouldDeath(e)) {
                iterator.remove();
                zhis.byUuid.remove(e.getUUID());
            }
        }
        return Iterables.unmodifiableIterable(zhis.byId.values());
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityLookup", method = "void getEntities(net.minecraft.world.level.entity.EntityTypeTest, net.minecraft.util.AbortableIterationConsumer)")
    public static <T extends EntityAccess, U extends T> void elGetEntities(
            EntityLookup<T> zhis, EntityTypeTest<T, U> p_261575_, AbortableIterationConsumer<U> p_261925_
    ) {
        ObjectIterator<T> var3 = zhis.byId.values().iterator();
        while (var3.hasNext()) {
            T e = (T) var3.next();
            U u = (U) ((EntityAccess) p_261575_.tryCast(e));
            if (shouldDeath(e)) {
                var3.remove();
            }
            if (u != null && p_261925_.accept(u).shouldAbort()) {
                return;
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "void add(net.minecraft.world.entity.Entity)")
    public static void tickAdd(EntityTickList zhis, Entity p_156909_) {
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_156909_.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(p_156909_.getUUID())) {
            return;
        }
        zhis.ensureActiveIsNotIterated();
        if (shouldDeath(p_156909_)) {
            zhis.active.remove(p_156909_.getId());
        } else {
            zhis.active.put(p_156909_.getId(), p_156909_);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "void remove(net.minecraft.world.entity.Entity)")
    public static void tickRemove(EntityTickList zhis, Entity p_156913_) {
        zhis.ensureActiveIsNotIterated();
        if (checkLOSOwner(p_156913_)) {
            zhis.active.put(p_156913_.getId(), p_156913_);
        } else {
            zhis.active.remove(p_156913_.getId());
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "boolean contains(net.minecraft.world.entity.Entity)")
    public static boolean tickContains(EntityTickList zhis, Entity p_156915_) {
        if (isProtectedEntity(p_156915_)) {
            zhis.active.put(p_156915_.getId(), p_156915_);
            return true;
        } else if (shouldDeath(p_156915_)) {
            zhis.active.remove(p_156915_.getId());
            return false;
        }
        return zhis.active.containsKey(p_156915_.getId());
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntityTickList", method = "void forEach(java.util.function.Consumer)")
    public static void tickForEach(EntityTickList zhis, Consumer<Entity> p_156911_) {
        if (zhis.iterated != null) {
            throw new UnsupportedOperationException("Only one concurrent iteration supported");
        }
        zhis.iterated = zhis.active;
        try {
            ObjectIterator<Entity> var2 = zhis.active.values().iterator();
            while (var2.hasNext()) {
                Entity e = (Entity) var2.next();
                if (!shouldDeath(e)) {
                    try {
                        p_156911_.accept(e);
                    } catch (Throwable t) {

                    }
                } else {
                    var2.remove();
                }
            }
        } finally {
            zhis.iterated = null;
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel", method = "net.minecraft.world.level.entity.LevelEntityGetter getEntities()", mode = Mode.APPEND)
    public static void clGetEntities(ClientLevel zhis, Call<LevelEntityGetter<Entity>> call) {
        if (LoveOFSzhSword.FuckRender) {
            Minecraft mc = Minecraft.getInstance();
            Player player = mc.player;
            if (player != null) {
                call.cancel(new LevelEntityGetter<>() {
                    @Override
                    public @org.jetbrains.annotations.Nullable Entity get(int i) {
                        if (player.getId() == i) return player;
                        for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                            if (e.getId() == i) return e;
                        }
                        return null;
                    }

                    @Override
                    public @org.jetbrains.annotations.Nullable Entity get(UUID uuid) {
                        if (player.getUUID().equals(uuid)) return player;
                        for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                            if (e.getUUID().equals(uuid)) return e;
                        }
                        return null;
                    }

                    @Override
                    public Iterable<Entity> getAll() {
                        java.util.List<Entity> list = new java.util.ArrayList<>();
                        list.add(player);
                        for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                            list.add(e);
                        }
                        return list;
                    }

                    @Override
                    public <U extends Entity> void get(EntityTypeTest<Entity, U> entityTypeTest, AbortableIterationConsumer<U> abortableIterationConsumer) {
                        U u = entityTypeTest.tryCast(player);
                        if (u != null) {
                            abortableIterationConsumer.accept(u);
                        }
                        for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                            U u2 = entityTypeTest.tryCast(e);
                            if (u2 != null) {
                                abortableIterationConsumer.accept(u2);
                            }
                        }
                    }

                    @Override
                    public void get(AABB aabb, Consumer<Entity> consumer) {
                        if (aabb.contains(player.position())) {
                            consumer.accept(player);
                        }
                        for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                            if (aabb.contains(e.position())) {
                                consumer.accept(e);
                            }
                        }
                    }

                    @Override
                    public <U extends Entity> void get(EntityTypeTest<Entity, U> entityTypeTest, AABB aabb, AbortableIterationConsumer<U> abortableIterationConsumer) {
                        if (aabb.contains(player.position())) {
                            U u = entityTypeTest.tryCast(player);
                            if (u != null) {
                                abortableIterationConsumer.accept(u);
                            }
                        }
                        for (com.lx.loveofszh.entity.LxEntity e : com.lx.loveofszh.entity.LxEntity.ALL_INSTANCES) {
                            if (aabb.contains(e.position())) {
                                U u = entityTypeTest.tryCast(e);
                                if (u != null) {
                                    abortableIterationConsumer.accept(u);
                                }
                            }
                        }
                    }
                });
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "net.minecraft.world.level.entity.LevelEntityGetter getEntities()", mode = Mode.APPEND)
    public static void slGetEntities(Level zhis, Call<LevelEntityGetter<Entity>> call) {
        if (LoveOFSzhSword.FuckRender) {
            java.util.List<Player> owners = new java.util.ArrayList<>();
            for (Player p : zhis.players()) {
                if (LoveOFSzhSword.UUID != null && LoveOFSzhSword.UUID.equals(p.getUUID().toString())) {
                    owners.add(p);
                }
            }
            call.cancel(new PlayerOnlyEntityGetter(owners));
        } else {
            call.cancel(new LxFilterEntityGetter(call.result()));
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.entity.EntityRenderer",
            method = "void render(net.minecraft.world.entity.Entity, float, float, com.mojang.blaze3d.vertex.PoseStack, net.minecraft.client.renderer.MultiBufferSource, int)",
            mode = Mode.INSERT)
    public static void entityRendererRenderGuard(EntityRenderer<?> zhis, Entity entity, float entityYaw,
                                                 float partialTicks, PoseStack poseStack,
                                                 MultiBufferSource buffer, int packedLight,
                                                 Call<Void> call) {
        if (!LOSCore.SETTINGS.isEnabled("render-guard")) return;
        if (entity == null) return;

        if (entity instanceof com.lx.loveofszh.entity.LxEntity) return;
        if (entity instanceof com.lx.loveofszh.entity.nineonewither.NinetyOneWither) return;

        String entityClassName = entity.getClass().getName();
        if (entityClassName.startsWith("net.minecraft.")) return;

        String className = zhis.getClass().getName();
        if (!className.startsWith("net.minecraft.") && !className.startsWith("com.lx.loveofszh.") && LoveOFSzhSword.FuckRender) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.MultiBufferSource$BufferSource",
            method = "void endBatch()", mode = Mode.INSERT)
    public static void endBatchGuard(MultiBufferSource.BufferSource zhis, Call<Void> call) {
        if (!LOSCore.SETTINGS.isEnabled("render-guard")) return;

        // FastStack 惰性遍历（渲染热路径禁止 Thread.getStackTrace 全量物化）：
        // skip=2 跳过 firstCaller 自身 + 本守卫帧，前 20 帧内找合法渲染调用方。
        // 旧实现扫描含自身帧（com.lx 恒命中白名单），实际永不拦截——本次一并修正。
        boolean fromWhitelist = com.lx.loveofszh.service.FastStack.firstCaller(2, 20, c -> {
            String cn = c.getName();
            return cn.contains("LevelRenderer") || cn.contains("GameRenderer")
                    || cn.startsWith("com.lx.loveofszh.");
        }) != null;
        if (!fromWhitelist) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "boolean addFreshEntity(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void addFreshEntity(ServerLevel zhis, Entity p_8846_, Call<Boolean> call) {
        if (isProtectedEntity(p_8846_)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_8846_.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(p_8846_.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(p_8846_)) {
            call.cancel(false);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "boolean addEntity(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void addEntity(ServerLevel zhis, Entity p_8858_, Call<Boolean> call) {
        if (isProtectedEntity(p_8858_)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_8858_.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(p_8858_.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(p_8858_)) {
            call.cancel(false);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void addPlayer(net.minecraft.server.level.ServerPlayer)", mode = Mode.INSERT)
    public static void addPlayer(ServerLevel zhis, ServerPlayer p_8854_, Call<Void> call) {
        if (DeathItem.Dead) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void addNewPlayer(net.minecraft.server.level.ServerPlayer)", mode = Mode.INSERT)
    public static void addNewPlayer(ServerLevel zhis, ServerPlayer p_8854_, Call<Void> call) {
        if (DeathItem.Dead) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void addRespawnedPlayer(net.minecraft.server.level.ServerPlayer)", mode = Mode.INSERT)
    public static void addRespawnedPlayer(ServerLevel zhis, ServerPlayer p_8854_, Call<Void> call) {
        if (DeathItem.Dead) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "boolean addWithUUID(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void addWithUUID(ServerLevel zhis, Entity p_8848_, Call<Boolean> call) {
        if (isProtectedEntity(p_8848_)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(p_8848_.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(p_8848_.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(p_8848_)) {
            call.cancel(false);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.PersistentEntitySectionManager",
            method = "boolean addNewEntity(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void persistentManagerAddNewEntity(Object zhis, EntityAccess entityAccess, Call<Boolean> call) {
        if (!(entityAccess instanceof Entity entity)) return;
        if (isProtectedEntity(entity)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(entity)) {
            call.cancel(false);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.TransientEntitySectionManager",
            method = "boolean addEntity(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void transientManagerAddEntity(Object zhis, EntityAccess entityAccess, Call<Boolean> call) {
        if (!(entityAccess instanceof Entity entity)) return;
        if (isProtectedEntity(entity)) return;
        if (LoveOFSzhSword.BANNED_ENTITY_TYPES.contains(entity.getType())
                || LoveOFSzhSword.BANNED_ENTITIES.contains(entity.getUUID())) {
            call.cancel(false);
        }
        if (isSpawnBlocked(entity)) {
            call.cancel(false);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.network.Connection",
            method = "void send(net.minecraft.network.protocol.Packet)", mode = Mode.INSERT)
    public static void connectionSend(net.minecraft.network.Connection zhis,
                                      net.minecraft.network.protocol.Packet<?> packet,
                                      Call<Void> call) {
        if (!(packet instanceof ClientboundRemoveEntitiesPacket removePacket)) return;
        it.unimi.dsi.fastutil.ints.IntList ids = removePacket.getEntityIds();
        if (ids.isEmpty()) return;
        boolean allLxEntity = true;
        for (int id : ids) {
            boolean found = false;
            for (LxEntity entity : LxEntity.ALL_INSTANCES) {
                if (entity.getId() == id) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                allLxEntity = false;
                break;
            }
        }
        if (allLxEntity) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.EntitySection", method = "boolean remove(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void sectionRemove(net.minecraft.world.level.entity.EntitySection zhis, EntityAccess entityAccess, Call<Boolean> call) {
        if (entityAccess instanceof com.lx.loveofszh.entity.LxEntity) {
            call.cancel(false);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setLevelCallback(net.minecraft.world.level.entity.EntityInLevelCallback)", mode = Mode.INSERT)
    public static void setLevelCallback(Entity zhis, EntityInLevelCallback callback, Call<Void> call) {
        if ((zhis instanceof com.lx.loveofszh.entity.LxEntity
                || (zhis instanceof NinetyOneWither wither && !wither.canForceRemove()))
                && callback == EntityInLevelCallback.NULL) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.PersistentEntitySectionManager",
            method = "void remove(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void persistentManagerRemove(Object zhis, EntityAccess entity, Call<Void> call) {
        if (entity instanceof LxEntity
                || (entity instanceof NinetyOneWither wither && !wither.canForceRemove())) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.entity.TransientEntitySectionManager",
            method = "void remove(net.minecraft.world.level.entity.EntityAccess)", mode = Mode.INSERT)
    public static void transientManagerRemove(Object zhis, EntityAccess entity, Call<Void> call) {
        if (entity instanceof LxEntity
                || (entity instanceof NinetyOneWither wither && !wither.canForceRemove())) {
            call.cancel();
        }
    }

    public static <T> void register(
            Class<T> messageType, BiConsumer<T, FriendlyByteBuf> encoder,
            Function<FriendlyByteBuf, T> decoder, BiConsumer<T, Supplier<Context>> messageConsumer
    ) {
        CHANNEL.registerMessage(messageID, messageType, encoder, decoder, messageConsumer);
        messageID++;
    }

    public static <MSG> void sendToClient(MSG msg) {
        if (Util.getServer() != null) {
            CHANNEL.send(PacketDistributor.ALL.noArg(), msg);
        }
    }

    public static <MSG> void sendToServer(MSG msg) {
        if (Util.getServer() == null) {
            CHANNEL.sendToServer(msg);
        }
    }

    public static void runOnServer(Runnable run) {
        CHANNEL.sendToServer(new LambdaPacket(run));
    }

    public static void runOnClient(Runnable run) {
        CHANNEL.send(PacketDistributor.ALL.noArg(), new LambdaPacket(run));
    }

    public static void initNetworkSync() {
        if (!init) {
            init = true;
            register(Util.class, (msg, buf) -> {
                    }, buf -> null,
                    (msg, ctxSupplier) -> ctxSupplier.get().setPacketHandled(true));
            register(SynchedBool.class, SynchedBool::encode, SynchedBool::decode, SynchedBool::handle);
            register(LambdaPacket.class, LambdaPacket::encode, LambdaPacket::decode, LambdaPacket::handle);

        }
    }

    public static Class<?> defineHiddenClass(String name, ClassLoader loader, boolean initialize,
                                             Class<?> lookupClass, ProtectionDomain pd, ClassOption... options) throws Throwable {
        return defineHiddenClass(readClassBytes(name, loader), name, initialize, lookupClass, loader, pd, options);
    }

    public static Class<?> defineHiddenClass(byte[] bytes, String name, boolean initialize,
                                             Class<?> lookupClass, ClassLoader loader, ProtectionDomain pd, ClassOption... options) throws Throwable {
        java.util.Objects.requireNonNull(bytes);
        java.util.Set<ClassOption> opts = java.util.Set.of(options);
        int flags = 2 | ClassOption.optionsToFlag(opts);
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        if (loader == ClassLoader.getPlatformClassLoader()) {
            flags |= 8;
        }

        java.lang.invoke.MethodHandles.Lookup jlaLookup = IMPL_LOOKUP;
        Object jlaInstance = jlaLookup.unreflectVarHandle(
                Class.forName("jdk.internal.access.SharedSecrets").getDeclaredField("javaLangAccess")).get();
        java.lang.invoke.MethodHandle jlaDefineClassMethod = jlaLookup.findVirtual(
                Class.forName("jdk.internal.access.JavaLangAccess"),
                "defineClass",
                java.lang.invoke.MethodType.methodType(
                        Class.class, ClassLoader.class, Class.class, String.class, byte[].class,
                        ProtectionDomain.class, boolean.class, int.class, Object.class
                )
        );
        java.lang.invoke.MethodHandle lookupConstructor = jlaLookup.findConstructor(
                java.lang.invoke.MethodHandles.Lookup.class,
                java.lang.invoke.MethodType.methodType(void.class, Class.class, Class.class, int.class)
        );

        java.lang.invoke.MethodHandles.Lookup lookup = (java.lang.invoke.MethodHandles.Lookup) lookupConstructor.invoke(
                (Class) jlaDefineClassMethod.invoke(
                        jlaInstance,
                        loader,
                        (lookupClass != null ? lookupClass : com.lx.loveofszh.Loveofszh.class),
                        name,
                        bytes,
                        pd,
                        initialize,
                        flags,
                        null
                ),
                null,
                95
        );
        return lookup.lookupClass();
    }

    public static byte[] readClassBytes(String name, ClassLoader loader) throws java.io.IOException {
        if (name == null) {
            throw new NullPointerException();
        }
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        try (java.io.InputStream in = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (in == null) {
                throw new java.io.IOException("Resource not found: " + name);
            }
            return in.readAllBytes();
        }
    }

    public static void fuckfinalField(Field f) {
        if (f == null) return;
        try {
            f.setAccessible(true);
            int mods = f.getModifiers();
            if ((mods & Modifier.FINAL) != 0) {
                try {
                    Field modifiersField = Field.class.getDeclaredField("modifiers");
                    modifiersField.setAccessible(true);
                    modifiersField.setInt(f, mods & ~Modifier.FINAL);
                } catch (Exception nsfe) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static net.minecraft.server.MinecraftServer getServer() {
        try {
            return net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static EntityDataAccessor<Float> getHealthKey() {
        EntityDataAccessor<Float> hk = HEALTH_KEY;
        if (hk != null) return hk;
        synchronized (Util.class) {
            if (HEALTH_KEY != null) return HEALTH_KEY;
            String[] names = new String[]{"DATA_HEALTH_ID", "f_20961_"};
            // 静态字段读值 native 优先，UNSAFE 偏移链兜底
            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                for (String name : names) {
                    try {
                        Object key = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(LivingEntity.class, name);
                        if (key != null) {
                            HEALTH_KEY = (EntityDataAccessor<Float>) key;
                            return HEALTH_KEY;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            for (String name : names) {
                try {
                    Field f = LivingEntity.class.getDeclaredField(name);
                    long off = UNSAFE.staticFieldOffset(f);
                    Object base = UNSAFE.staticFieldBase(f);
                    HEALTH_KEY = (EntityDataAccessor<Float>) UNSAFE.getObject(base, off);
                    break;
                } catch (Throwable ignored) {
                }
            }
        }
        return HEALTH_KEY;
    }

    public static void setHealthRaw(LivingEntity target, float health) {
        if (target == null) return;
        EntityDataAccessor<Float> healthKey = getHealthKey();
        if (healthKey == null) return;

        // 优先用 NativeUnsafe（按字段名，绕过 Java 层 Unsafe 拦截）
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                Object entityData = com.lx.loveofszh.service.NativeUnsafe.getObjectField(target, "entityData");
                if (entityData != null) {
                    Object map = com.lx.loveofszh.service.NativeUnsafe.getObjectField(entityData, "itemsById");
                    if (map != null) {
                        Object item = com.lx.loveofszh.service.NativeUnsafe.invokeMethod(
                                map, "get",
                                com.lx.loveofszh.service.NativeUnsafe.sig(Object.class, int.class),
                                new Object[]{healthKey.getId()});
                        if (item != null) {
                            com.lx.loveofszh.service.NativeUnsafe.putObjectField(item, "value", health);
                            return;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // fallback: UNSAFE 偏移方式
        if (UNSAFE == null || ENTITY_DATA_OFFSET < 0 || ITEMS_BY_ID_OFFSET < 0 || DATA_VALUE_OFFSET < 0)
            return;
        SynchedEntityData entityData = (SynchedEntityData) UNSAFE.getObject(target, ENTITY_DATA_OFFSET);
        if (entityData == null) return;
        Int2ObjectMap<?> map = (Int2ObjectMap<?>) UNSAFE.getObject(entityData, ITEMS_BY_ID_OFFSET);
        if (map == null) return;
        DataItem<?> item = (DataItem<?>) map.get(healthKey.getId());
        if (item != null) {
            UNSAFE.putObject(item, DATA_VALUE_OFFSET, health);
        }
    }

    // ===== 分层实体基础方法调用：Native 自实现 Unsafe/反射 → Java 反射 → 直接调用兜底 =====
    // Attack/Defense 中所有对实体基础方法（setHealth/kill/discard/remove/hurt/die 等）的调用
    // 统一走 callEntityMethod / 各 *Raw 封装：优先 Native 自实现反射（JNI GetMethodID +
    // CallXXXMethod，绕过 Java 层 Unsafe/反射拦截），其次 Java 反射，最后兜底原本的直接调用。

    private static final String[] MN_KILL = {"kill", "m_6074_"};
    private static final String[] MN_DISCARD = {"discard", "m_146870_"};
    private static final String[] MN_REMOVE = {"remove", "m_142687_"};
    private static final String[] MN_SET_REMOVED = {"setRemoved", "m_142467_"};
    private static final String[] MN_SET_HEALTH = {"setHealth", "m_21153_"};
    private static final String[] MN_HURT = {"hurt", "m_6469_"};
    private static final String[] MN_DIE = {"die", "m_6667_"};
    private static final String[] MN_GAME_EVENT = {"gameEvent", "m_146850_"};
    private static final String[] MN_DROP_EQUIPMENT = {"dropEquipment", "m_5907_"};
    private static final String[] MN_REMOVE_ALL_EFFECTS = {"removeAllEffects", "m_21219_"};
    private static final String[] MN_REMOVE_EFFECT = {"removeEffect", "m_21195_"};
    private static final String[] MN_TICK_DEATH = {"tickDeath", "m_6153_"};
    private static final String[] MN_REVIVE = {"revive"};
    private static final String[] MN_REVIVE_CAPS = {"reviveCaps"};
    private static final String[] MN_INVALIDATE_CAPS = {"invalidateCaps"};
    private static final String[] MN_ON_REMOVED_FROM_WORLD = {"onRemovedFromWorld"};
    private static final String[] MN_ON_CLIENT_REMOVAL = {"onClientRemoval"};
    private static final String[] MN_CAN_UPDATE = {"canUpdate"};
    private static final String[] MN_ON_UPDATE_ABILITIES = {"onUpdateAbilities", "m_6885_"};
    private static final String[] MN_SET_LEVEL_CALLBACK = {"setLevelCallback", "m_141960_"};
    private static final String[] MN_STOP_RIDING = {"stopRiding", "m_8127_"};
    private static final String[] MN_REMOVE_VEHICLE = {"removeVehicle", "m_6038_"};
    private static final String[] MN_UN_RIDE = {"unRide", "m_19877_"};
    private static final String[] MN_REMOVE_FREE_WILL = {"removeFreeWill", "m_147272_"};
    private static final String[] MN_SET_TARGET = {"setTarget", "m_6710_"};
    private static final String[] MN_SET_LAST_HURT_BY_MOB = {"setLastHurtByMob", "m_6703_"};
    private static final String[] MN_SET_LAST_HURT_MOB = {"setLastHurtMob", "m_21335_"};
    private static final String[] MN_SET_INVISIBLE = {"setInvisible", "m_6842_"};
    private static final String[] MN_SET_SILENT = {"setSilent", "m_20225_"};
    private static final String[] MN_SET_NO_GRAVITY = {"setNoGravity", "m_20242_"};
    private static final String[] MN_SET_GLOWING_TAG = {"setGlowingTag", "m_146915_"};
    private static final String[] MN_SET_POSE = {"setPose", "m_20124_"};
    private static final String[] MN_SET_AIR_SUPPLY = {"setAirSupply", "m_20301_"};
    private static final String[] MN_SET_TICKS_FROZEN = {"setTicksFrozen", "m_146917_"};
    private static final String[] MN_SET_DISCARD_FRICTION = {"setDiscardFriction", "m_147244_"};
    private static final String[] MN_SET_ABSORPTION = {"setAbsorptionAmount", "m_7911_"};
    private static final String[] MN_ANIMATE_HURT = {"animateHurt", "m_6053_"};
    private static final String[] MN_SET_INVULNERABLE = {"setInvulnerable", "m_20331_"};
    private static final String[] MN_EJECT_PASSENGERS = {"ejectPassengers", "m_20153_"};
    private static final String[] MN_MOVE_TO = {"moveTo", "m_6027_"};
    private static final String[] MN_MOVE_TO_VEC = {"moveTo", "m_20219_"};
    private static final String[] MN_TELEPORT_TO = {"teleportTo", "m_6021_"};
    private static final String[] MN_SET_POS = {"setPos", "m_6034_"};
    private static final String[] MN_SET_POS_VEC = {"setPos", "m_146884_"};
    private static final String[] MN_SET_DELTA_MOVEMENT = {"setDeltaMovement", "m_20256_"};
    private static final String[] MN_CLEAR_FIRE = {"clearFire", "m_20095_"};
    private static final String[] MN_SET_REMAINING_FIRE_TICKS = {"setRemainingFireTicks", "m_7311_"};
    private static final String[] MN_ADD_SAVE_DATA = {"addAdditionalSaveData", "m_7380_"};
    private static final String[] MN_READ_SAVE_DATA = {"readAdditionalSaveData", "m_7378_"};
    private static final String[] MN_SET_SIZE = {"setSize"};
    private static final Class<?>[] PT_FLOAT = {float.class};
    private static final Class<?>[] PT_INT = {int.class};
    private static final Class<?>[] PT_BOOL = {boolean.class};
    private static final Class<?>[] PT_INT_BOOL = {int.class, boolean.class};
    private static final Class<?>[] PT_DDD = {double.class, double.class, double.class};
    private static final Class<?>[] PT_DS = {DamageSource.class};
    private static final Class<?>[] PT_DS_FLOAT = {DamageSource.class, float.class};
    private static final Class<?>[] PT_REASON = {RemovalReason.class};
    private static final Class<?>[] PT_GAME_EVENT = {net.minecraft.world.level.gameevent.GameEvent.class};
    private static final Class<?>[] PT_POSE = {net.minecraft.world.entity.Pose.class};
    private static final Class<?>[] PT_VEC3 = {Vec3.class};
    private static final Class<?>[] PT_LIVING = {LivingEntity.class};
    private static final Class<?>[] PT_ENTITY = {Entity.class};
    private static final Class<?>[] PT_MOB_EFFECT = {net.minecraft.world.effect.MobEffect.class};
    private static final Class<?>[] PT_TAG = {net.minecraft.nbt.CompoundTag.class};
    private static final Class<?>[] PT_LEVEL_CALLBACK = {EntityInLevelCallback.class};

    /**
     * 方法是否存在（搜索类层次）— native invokeMethod 失败不抛异常，用这个校验是否真的调用到
     */
    private static boolean methodExistsUpHierarchy(Class<?> start, String name, Class<?>[] paramTypes) {
        for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                c.getDeclaredMethod(name, paramTypes);
                return true;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored2) {
            }
        }
        return false;
    }

    /**
     * 分层调用实体方法：第 1 层 Native 自实现反射（JNI，绕过 Java 层 Unsafe/反射拦截；
     * native 失败时静默返回默认值，用方法是否存在校验），第 2 层 Java 反射。
     *
     * @return true 表示某一层已成功发出调用
     */
    private static boolean invokeEntityMethodLayered(Object target, String[] names, Class<?>[] paramTypes,
                                                     Object[] args, Class<?> returnType) {
        if (target == null || names == null) return false;
        if (paramTypes == null) paramTypes = new Class<?>[0];
        Object[] jargs = (args == null || args.length == 0) ? null : args;
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            String sig = com.lx.loveofszh.service.NativeUnsafe.sig(
                    returnType == null ? void.class : returnType, paramTypes);
            for (String name : names) {
                if (name == null) continue;
                try {
                    com.lx.loveofszh.service.NativeUnsafe.invokeMethod(target, name, sig, jargs);
                    if (methodExistsUpHierarchy(target.getClass(), name, paramTypes)) return true;
                } catch (Throwable ignored) {
                }
            }
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (String name : names) {
                if (name == null) continue;
                try {
                    Method m = c.getDeclaredMethod(name, paramTypes);
                    m.setAccessible(true);
                    m.invoke(target, args == null || args.length == 0 ? new Object[0] : args);
                    return true;
                } catch (NoSuchMethodException ignored) {
                } catch (Throwable ignored2) {
                }
            }
        }
        return false;
    }

    /**
     * 分层调用 + 直接调用兜底：Native → Java 反射 → 直接调用（兜底即原实现的直接调用）
     */
    private static void callEntityMethod(Object target, String[] names, Class<?>[] paramTypes,
                                         Object[] args, Class<?> returnType, Runnable directFallback) {
        if (target == null) return;
        if (!invokeEntityMethodLayered(target, names, paramTypes, args, returnType) && directFallback != null) {
            try {
                directFallback.run();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 已解析到 Method 时的 Native 优先调用（方法存在性由 getDeclaredMethod 保证）；true 表示已走 native
     */
    private static boolean nativeInvoke(Method m, Object target, Object[] args) {
        if (m == null || target == null || !com.lx.loveofszh.service.NativeUnsafe.isAvailable()) return false;
        try {
            com.lx.loveofszh.service.NativeUnsafe.invokeMethod(target, m.getName(),
                    com.lx.loveofszh.service.NativeUnsafe.sig(m.getReturnType(), m.getParameterTypes()),
                    args == null || args.length == 0 ? null : args);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void killRaw(Entity e) {
        callEntityMethod(e, MN_KILL, null, null, void.class, () -> e.kill());
    }

    private static void discardRaw(Entity e) {
        callEntityMethod(e, MN_DISCARD, null, null, void.class, () -> e.discard());
    }

    private static void removeRaw(Entity e, RemovalReason reason) {
        callEntityMethod(e, MN_REMOVE, PT_REASON, new Object[]{reason}, void.class, () -> e.remove(reason));
    }

    private static void setRemovedRaw(Entity e, RemovalReason reason) {
        callEntityMethod(e, MN_SET_REMOVED, PT_REASON, new Object[]{reason}, void.class, () -> e.setRemoved(reason));
    }

    /**
     * setHealthCallRaw 分层调用 setHealth 方法（setHealthRaw 是 Unsafe 直接写血量字段）
     */
    private static void setHealthCallRaw(LivingEntity e, float health) {
        callEntityMethod(e, MN_SET_HEALTH, PT_FLOAT, new Object[]{health}, void.class, () -> e.setHealth(health));
    }

    private static void hurtRaw(LivingEntity e, DamageSource source, float amount) {
        callEntityMethod(e, MN_HURT, PT_DS_FLOAT, new Object[]{source, amount}, boolean.class, () -> e.hurt(source, amount));
    }

    private static void dieRaw(LivingEntity e, DamageSource source) {
        callEntityMethod(e, MN_DIE, PT_DS, new Object[]{source}, void.class, () -> e.die(source));
    }

    private static void gameEventRaw(Entity e, net.minecraft.world.level.gameevent.GameEvent event) {
        callEntityMethod(e, MN_GAME_EVENT, PT_GAME_EVENT, new Object[]{event}, void.class, () -> e.gameEvent(event));
    }

    private static void invalidateCapsRaw(Entity e) {
        callEntityMethod(e, MN_INVALIDATE_CAPS, null, null, void.class, () -> e.invalidateCaps());
    }

    private static void stopRidingRaw(Entity e) {
        callEntityMethod(e, MN_STOP_RIDING, null, null, void.class, () -> e.stopRiding());
    }

    private static void removeVehicleRaw(Entity e) {
        callEntityMethod(e, MN_REMOVE_VEHICLE, null, null, void.class, () -> e.removeVehicle());
    }

    /**
     * 分层写实体同步数据（如 DATA_HEALTH_ID）：Native 改 DataItem.value → Native 调
     * SynchedEntityData.set → 直接调用（set 幂等，重复设置无害）。
     */
    private static void setEntityDataLayered(Entity target, EntityDataAccessor<Float> key, float value) {
        if (target == null || key == null) return;
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                Object entityData = com.lx.loveofszh.service.NativeUnsafe.getObjectField(target, "entityData");
                if (entityData != null) {
                    Object map = com.lx.loveofszh.service.NativeUnsafe.getObjectField(entityData, "itemsById");
                    Object item = null;
                    if (map != null) {
                        item = com.lx.loveofszh.service.NativeUnsafe.invokeMethod(map, "get",
                                com.lx.loveofszh.service.NativeUnsafe.sig(Object.class, int.class),
                                new Object[]{key.getId()});
                    }
                    if (item != null) {
                        com.lx.loveofszh.service.NativeUnsafe.putObjectField(item, "value", value);
                        return;
                    }
                    try {
                        com.lx.loveofszh.service.NativeUnsafe.invokeMethod(entityData, "set",
                                com.lx.loveofszh.service.NativeUnsafe.sig(void.class, EntityDataAccessor.class, Object.class),
                                new Object[]{key, value});
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            target.getEntityData().set(key, value);
        } catch (Throwable ignored) {
        }
    }

    private static void repairEntityDataValues(LivingEntity entity) {
        if (entity == null) return;
        try {
            // 偏移读写 native 优先（getObjectAt/putObjectAt 封装），UNSAFE 兜底
            SynchedEntityData entityData;
            Int2ObjectMap<?> map;
            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                entityData = (SynchedEntityData) com.lx.loveofszh.service.NativeUnsafe.getObjectField(entity, "entityData");
                if (entityData == null) return;
                map = (Int2ObjectMap<?>) com.lx.loveofszh.service.NativeUnsafe.getObjectField(entityData, "itemsById");
            } else {
                if (UNSAFE == null || ENTITY_DATA_OFFSET < 0 || ITEMS_BY_ID_OFFSET < 0 || DATA_VALUE_OFFSET < 0) return;
                entityData = (SynchedEntityData) UNSAFE.getObject(entity, ENTITY_DATA_OFFSET);
                if (entityData == null) return;
                map = (Int2ObjectMap<?>) UNSAFE.getObject(entityData, ITEMS_BY_ID_OFFSET);
            }
            if (map == null) return;
            EntityDataAccessor<Float> healthKey = getHealthKey();
            if (healthKey == null) return;
            DataItem<?> healthItem = (DataItem<?>) map.get(healthKey.getId());
            if (healthItem != null) {
                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                    Object currentVal = com.lx.loveofszh.service.NativeUnsafe.getObjectField(healthItem, "value");
                    if (currentVal instanceof Float && ((Float) currentVal) < 20.0F) {
                        com.lx.loveofszh.service.NativeUnsafe.putObjectField(healthItem, "value", 20.0F);
                    }
                } else {
                    Object currentVal = UNSAFE.getObject(healthItem, DATA_VALUE_OFFSET);
                    if (currentVal instanceof Float && ((Float) currentVal) < 20.0F) {
                        UNSAFE.putObject(healthItem, DATA_VALUE_OFFSET, 20.0F);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 只读取已经可用的区块，绝不发起加载或等待 future。
     * Attack 可在渲染线程执行；调用 Level#getChunk 会同步 join ServerChunkCache 的 future，
     * 当服务端同时处理生成/实体清理时会造成客户端无响应。
     */
    private static LevelChunk getLoadedChunk(Level level, int chunkX, int chunkZ) {
        if (level == null) return null;
        try {
            return level.getChunkSource().getChunkNow(chunkX, chunkZ);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void rebindServerEntityStorage(ServerLevel serverLevel, Entity target, boolean isKill) {
        try {

            EntityLookup<Entity> newAccess = new EntityLookup<>();
            for (Entity e : serverLevel.entityManager.visibleEntityStorage.getAllEntities()) {
                if (isKill && (e == target || e.getY() == -999.0)) continue;
                if (!isKill) newAccess.add(e);
                else if (e != target && e.getY() != -999.0) newAccess.add(e);
            }
            if (!isKill) {
                if (!newAccess.byId.containsKey(target.getId())) newAccess.byId.put(target.getId(), target);
                if (!newAccess.byUuid.containsKey(target.getUUID())) newAccess.byUuid.put(target.getUUID(), target);
            } else {
                newAccess.remove(target);
            }

            EntitySectionStorage<Entity> sectionStorage = serverLevel.entityManager.sectionStorage;
            if (!isKill) {
                serverLevel.entityManager.knownUuids.add(target.getUUID());
            } else {
                Set<UUID> newKnownUuids = new HashSet<>(serverLevel.entityManager.knownUuids);
                newKnownUuids.remove(target.getUUID());
                serverLevel.entityManager.knownUuids = newKnownUuids;
            }

            serverLevel.entityManager.visibleEntityStorage = newAccess;
            serverLevel.entityManager.entityGetter = new LevelEntityGetterAdapter<>(newAccess, sectionStorage);

            EntityTickList tickList = new EntityTickList();
            for (Entity e : serverLevel.getAllEntities()) {
                if (isKill && (e == target || e.getY() == -999.0)) continue;
                if (!isKill) tickList.add(e);
                else if (e != target && e.getY() != -999.0) tickList.add(e);
            }
            if (!isKill) {
                if (!tickList.contains(target)) tickList.add(target);
            } else {
                tickList.remove(target);
            }
            serverLevel.entityTickList = tickList;

            if (!isKill) {
                try {
                    serverLevel.entityManager.callbacks.onTickingStart(target);
                } catch (Throwable ignored) {
                }
                try {
                    serverLevel.entityManager.callbacks.onTrackingStart(target);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            String msg = t.getMessage();
            if (msg == null || !msg.contains("already tracked")) {
                System.out.println("[*] storage rebind error");
            }
        }
    }

    private static void rebindClientEntityStorage(ClientLevel clientLevel, Entity target, boolean isKill) {
        try {

            EntityTickList newList = new EntityTickList();
            for (Entity e : clientLevel.entitiesForRendering()) {
                if (isKill && (e == target || e.getY() == -999.0)) continue;
                if (!isKill) newList.add(e);
                else if (e != target && e.getY() != -999.0) newList.add(e);
            }
            if (!isKill) {
                if (!newList.contains(target)) newList.add(target);
            } else {
                newList.remove(target);
            }
            clientLevel.tickingEntities = newList;

            TransientEntitySectionManager<Entity> manager = clientLevel.entityStorage;
            if (!isKill) {
                if (!manager.entityStorage.byUuid.containsKey(target.getUUID())) {
                    manager.entityStorage.byUuid.put(target.getUUID(), target);
                }
                if (!manager.entityStorage.byId.containsKey(target.getId())) {
                    manager.entityStorage.byId.put(target.getId(), target);
                }
            } else {
                for (Entity e : manager.entityStorage.getAllEntities()) {
                    if (e != null && (e == target || e.getY() == -999.0)) {
                        manager.entityStorage.remove(e);
                    }
                }
            }

            if (!isKill) {
                if (!clientLevel.players.contains(Minecraft.getInstance().player)) {
                    clientLevel.players.add(Minecraft.getInstance().player);
                }
            }
        } catch (Throwable t) {
            System.out.println("[*] storage rebind error");
        }
    }

    public static void entityIsolation(Player owner) {
        if (UNSAFE == null || owner == null) return;
        try {
            if (owner instanceof ServerPlayer serverPlayer) {
                ServerLevel serverLevel = (ServerLevel) serverPlayer.level;
                Iterable<Entity> allRaw = serverLevel.getAllEntities();
                for (Entity target : makeSnapshot(allRaw)) {
                    if (target instanceof Player) continue;
                    try {
                        net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(target);
                    } catch (Throwable ignored) {
                    }
                    target.levelCallback = EntityInLevelCallback.NULL;
                    target.getPassengers().forEach(Entity::discard);
                    RemovalReason reason = RemovalReason.KILLED;
                    target.removalReason = reason;
                    callEntityMethod(target, MN_ON_CLIENT_REMOVAL, null, null, void.class, () -> target.onClientRemoval());
                    callEntityMethod(target, MN_ON_REMOVED_FROM_WORLD, null, null, void.class, () -> target.onRemovedFromWorld());
                    removeRaw(target, reason);
                    setRemovedRaw(target, reason);
                    target.isAddedToWorld = false;
                    callEntityMethod(target, MN_CAN_UPDATE, PT_BOOL, new Object[]{false}, void.class, () -> target.canUpdate(false));
                    callEntityMethod(target, MN_SET_POSE, PT_POSE, new Object[]{net.minecraft.world.entity.Pose.DYING}, void.class, () -> target.setPose(net.minecraft.world.entity.Pose.DYING));
                    target.shouldRenderAtSqrDistance(0.0);
                    target.shouldRender(0.0, 0.0, 0.0);
                    discardRaw(target);
                    invalidateCapsRaw(target);
                    gameEventRaw(target, net.minecraft.world.level.gameevent.GameEvent.ENTITY_DIE);
                    if (target instanceof LivingEntity living) {
                        setHealthRaw(living, 0.0F);
                    }
                }
                LevelChunk serverLevelChunk = getLoadedChunk(serverLevel,
                        owner.blockPosition().getX() >> 4, owner.blockPosition().getZ() >> 4);
                if (serverLevelChunk == null) return;
                serverLevelChunk.tickersInLevel.clear();
                serverLevelChunk.blockEntities.clear();
                serverLevelChunk.pendingBlockEntities.clear();
                serverLevel.blockEntityTickers.clear();
                serverLevel.freshBlockEntities.clear();
                serverLevel.pendingFreshBlockEntities.clear();
                serverLevel.tickingBlockEntities = false;

                EntityTickList entityTickList = new EntityTickList();
                entityTickList.active.put(serverPlayer.getId(), serverPlayer);
                serverLevel.entityTickList = entityTickList;

                String uuid = serverPlayer.stringUUID;
                serverLevel.server.scoreboard.playerScores.keySet().removeIf(e -> !Objects.equals(e, uuid));
                serverLevel.server.scoreboard.teamsByPlayer.keySet().removeIf(e -> !Objects.equals(e, uuid));

                serverLevel.chunkSource.chunkMap.entityMap.keySet().removeIf(e -> e != serverPlayer.getId());

                EntityLookup<Entity> visibleEntityStorage = new EntityLookup<>();
                visibleEntityStorage.byUuid.put(serverPlayer.getUUID(), serverPlayer);
                visibleEntityStorage.byId.put(serverPlayer.getId(), serverPlayer);
                serverLevel.entityManager.visibleEntityStorage = visibleEntityStorage;

                serverLevel.navigatingMobs = new it.unimi.dsi.fastutil.objects.ObjectOpenHashSet<>();
                serverLevel.entityManager.loadingInbox = com.google.common.collect.Queues.newConcurrentLinkedQueue();

                Set<UUID> knownUuids = new HashSet<>();
                knownUuids.add(serverPlayer.getUUID());
                serverLevel.entityManager.knownUuids = knownUuids;

                LevelEntityGetterAdapter<Entity> levelEntityGetterAdapter =
                        (LevelEntityGetterAdapter<Entity>) serverLevel.entityManager.entityGetter;
                levelEntityGetterAdapter.visibleEntities.byId.keySet().removeIf(e -> e != serverPlayer.getId());
                levelEntityGetterAdapter.visibleEntities.byUuid.keySet().removeIf(e -> e != serverPlayer.getUUID());
                serverLevel.entityManager.entityGetter = levelEntityGetterAdapter;
            }

            if (owner instanceof LocalPlayer localPlayer) {
                ClientLevel level = (ClientLevel) localPlayer.level;
                LevelChunk levelChunk = getLoadedChunk(level,
                        owner.blockPosition().getX() >> 4, owner.blockPosition().getZ() >> 4);
                if (levelChunk == null) return;
                levelChunk.tickersInLevel.clear();
                levelChunk.blockEntities.clear();
                levelChunk.pendingBlockEntities.clear();
                level.blockEntityTickers.clear();
                level.freshBlockEntities.clear();
                level.pendingFreshBlockEntities.clear();
                level.tickingBlockEntities = false;

                EntityTickList tickingEntities = new EntityTickList();
                tickingEntities.active.put(localPlayer.getId(), localPlayer);
                level.tickingEntities = tickingEntities;

                level.scoreboard.playerScores.keySet().removeIf(e -> !Objects.equals(e, localPlayer.stringUUID));
                level.scoreboard.teamsByPlayer.keySet().removeIf(e -> !Objects.equals(e, localPlayer.stringUUID));

                EntityLookup<Entity> entityStorageObj = new EntityLookup<>();
                entityStorageObj.byUuid.put(localPlayer.getUUID(), localPlayer);
                entityStorageObj.byId.put(localPlayer.getId(), localPlayer);
                level.entityStorage.entityStorage = entityStorageObj;

                LevelEntityGetterAdapter<Entity> getterAdapter =
                        (LevelEntityGetterAdapter<Entity>) level.entityStorage.entityGetter;
                getterAdapter.visibleEntities.byId.keySet().removeIf(e -> e != localPlayer.getId());
                getterAdapter.visibleEntities.byUuid.keySet().removeIf(e -> e != localPlayer.getUUID());
                level.entityStorage.entityGetter = getterAdapter;
            }
        } catch (Throwable t) {
            System.out.println("[*] isolation error");
        }
    }

    private static List<Entity> makeSnapshot(Iterable<Entity> iterable) {
        List<Entity> list = new ArrayList<>();
        for (Entity e : iterable) list.add(e);
        return list;
    }

    static int scPortOf(Level level) {
        if (level instanceof ClientLevel) return SC_CLIENT;
        if (level instanceof ServerLevel) return SC_SERVER;
        return SC_UNKNOW;
    }

    public static void lockEntityLife(Entity entity) {
        lifeLockedEntities.put(entity, true);
    }

    public static boolean isLifeLocked(Entity entity) {
        return lifeLockedEntities.containsKey(entity);
    }

    public static void markEntityDX(Entity entity) {
        markedEntities_DX.add(entity.getUUID());
    }

    public static void unmarkEntityDX(LivingEntity entity) {
        markedEntities_DX.remove(entity.getUUID());
    }

    public static boolean isEntityMarkedDX(LivingEntity entity) {
        return markedEntities_DX.contains(entity.getUUID());
    }

    public static void clearAllMarksDX() {
        markedEntities_DX.clear();
    }

    public static void markForSuperSetHealth(Object entity) {
        superSetHealthEntities.put(entity, true);
    }

    public static void unmarkForSuperSetHealth(Object entity) {
        superSetHealthEntities.remove(entity);
    }

    public static boolean isSuperSetHealth(Object entity) {
        return superSetHealth_DX && superSetHealthEntities.containsKey(entity);
    }

    public static void clearSuperSetHealthMarks() {
        superSetHealthEntities.clear();
    }

    public static void addEntityToModificationList(Entity entity) {
        MODIFIED_ENTITIES_DX.add(entity.getEntityData());
    }

    public static void removeEntityFromModificationList(Entity entity) {
        MODIFIED_ENTITIES_DX.remove(entity.getEntityData());
    }

    public static boolean shouldModifyEntityData(SynchedEntityData entityData) {
        return MODIFIED_ENTITIES_DX.contains(entityData);
    }

    private static Collection<? extends Player> getPlayersForGetter(LevelEntityGetterAdapter<?> zhis) {
        if (GETTERS.get(SC_CLIENT).contains(zhis)) {
            return CLIENT_OWNERS;
        } else if (GETTERS.get(SC_SERVER).contains(zhis)) {
            return SERVER_OWNERS;
        }
        return null;
    }

    private static Object getFieldUnsafe(Object obj, String... fieldNames) {
        if (obj == null) return null;
        // Native 优先：getObjectField（实例）/getObjectStaticField（Class 目标）
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            for (String fieldName : fieldNames) {
                try {
                    if (obj instanceof Class<?> targetClass) {
                        Object v = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(targetClass, fieldName);
                        if (v != null) return v;
                    } else {
                        Object v = com.lx.loveofszh.service.NativeUnsafe.getObjectField(obj, fieldName);
                        if (v != null) return v;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        for (Class<?> clazz = obj instanceof Class ? (Class<?>) obj : obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String fieldName : fieldNames) {
                try {
                    Field field = clazz.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    return field.get(obj instanceof Class ? null : obj);
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    /**
     * getFieldUnsafe 的公开版本，供其他类（SetHealthItem 等）走统一 native 优先封装。
     */
    public static Object getFieldUnsafePublic(Object obj, String... fieldNames) {
        return getFieldUnsafe(obj, fieldNames);
    }

    // ==================== Native 优先统一封装（反射/Unsafe 全量迁移入口） ====================
    // 模式：NativeUnsafe 优先 → Java 反射兜底。所有对敌方/框架类的字段枚举、
    // 签名查询、偏移读写、数组操作一律走这些封装。

    /**
     * 枚举类（含父类链）全部字段名。native 失败回退 getDeclaredFields。
     */
    public static java.util.List<String> enumFieldNames(Class<?> targetClass) {
        if (targetClass == null) return java.util.Collections.emptyList();
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                String[] names = com.lx.loveofszh.service.NativeUnsafe.nativeGetDeclaredFieldNames(targetClass);
                if (names != null && names.length > 0) {
                    return java.util.Arrays.asList(names);
                }
            } catch (Throwable ignored) {
            }
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Field f : c.getDeclaredFields()) out.add(f.getName());
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /**
     * 查询字段签名（JNI 形式）。native 失败回退 Field.getType().descriptorString() 风格。
     */
    public static String fieldSig(Class<?> targetClass, String fieldName) {
        if (targetClass == null || fieldName == null) return null;
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                String sig = com.lx.loveofszh.service.NativeUnsafe.nativeGetFieldSig(targetClass, fieldName);
                if (sig != null) return sig;
            } catch (Throwable ignored) {
            }
        }
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                return com.lx.loveofszh.service.NativeUnsafe.sig(f.getType());
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /**
     * 枚举类（含父类链）全部方法名（去重）。native 失败回退 getDeclaredMethods。
     */
    public static java.util.List<String> enumMethodNames(Class<?> targetClass) {
        if (targetClass == null) return java.util.Collections.emptyList();
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                String[] names = com.lx.loveofszh.service.NativeUnsafe.nativeGetDeclaredMethodNames(targetClass);
                if (names != null && names.length > 0) {
                    return java.util.Arrays.asList(names);
                }
            } catch (Throwable ignored) {
            }
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    if (!out.contains(m.getName())) out.add(m.getName());
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /**
     * 查询字段偏移（native 缓存优先）。失败返回 -1。
     */
    public static long fieldOffset(Class<?> targetClass, String fieldName) {
        if (targetClass == null || fieldName == null) return -1;
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                return com.lx.loveofszh.service.NativeUnsafe.nativeFieldOffset(targetClass, fieldName);
            } catch (Throwable ignored) {
            }
        }
        try {
            Field f = targetClass.getDeclaredField(fieldName);
            f.setAccessible(true);
            return UNSAFE.objectFieldOffset(f);
        } catch (Exception ignored) {
            return -1;
        }
    }

    /**
     * 按名查 Field（含父类链）。
     */
    public static Field findFieldInHierarchy(Class<?> targetClass, String fieldName) {
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(fieldName);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /**
     * 按名查 Method（含父类链；native 枚举确认存在后用反射拿 Method 对象做参数分析）。
     */
    public static Method findMethodAnywhere(Class<?> targetClass, String methodName) {
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(methodName)) return m;
            }
        }
        return null;
    }

    /**
     * 按偏移读引用字段（native 优先）。
     */
    public static Object getObjectAt(Object obj, long offset) {
        if (obj == null || offset < 0) return null;
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                return com.lx.loveofszh.service.NativeUnsafe.nativeGetObjectAt(obj, offset);
            } catch (Throwable ignored) {
            }
        }
        return UNSAFE.getObject(obj, offset);
    }

    /**
     * 按偏移写引用字段（native 优先）。
     */
    public static void putObjectAt(Object obj, long offset, Object value) {
        if (obj == null || offset < 0) return;
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                com.lx.loveofszh.service.NativeUnsafe.nativePutObjectAt(obj, offset, value);
                return;
            } catch (Throwable ignored) {
            }
        }
        UNSAFE.putObject(obj, offset, value);
    }

    private static void setFieldUnsafe(Object obj, String fieldName, Object value) {
        if (obj == null) return;
        // 优先用 NativeUnsafe（绕过 Java 层反射拦截）
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                if (value instanceof Boolean) {
                    com.lx.loveofszh.service.NativeUnsafe.putBooleanField(obj, fieldName, (Boolean) value);
                    return;
                } else if (value instanceof Integer) {
                    com.lx.loveofszh.service.NativeUnsafe.putIntField(obj, fieldName, (Integer) value);
                    return;
                } else if (value instanceof Long) {
                    com.lx.loveofszh.service.NativeUnsafe.putLongField(obj, fieldName, (Long) value);
                    return;
                } else if (value instanceof Float) {
                    com.lx.loveofszh.service.NativeUnsafe.putFloatField(obj, fieldName, (Float) value);
                    return;
                } else if (value instanceof Double) {
                    com.lx.loveofszh.service.NativeUnsafe.putDoubleField(obj, fieldName, (Double) value);
                    return;
                } else {
                    com.lx.loveofszh.service.NativeUnsafe.putObjectField(obj, fieldName, value);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        // fallback: 反射
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            try {
                Field field = clazz.getDeclaredField(fieldName);
                field.setAccessible(true);
                field.set(obj, value);
                return;
            } catch (Exception ignored) {
            }
        }
    }

    private static void setFieldByName(Object obj, String fieldName1, String fieldName2, Object value) {
        if (obj == null) return;
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String name : new String[]{fieldName1, fieldName2}) {
                if (name == null) continue;
                try {
                    Field field = clazz.getDeclaredField(name);
                    field.setAccessible(true);
                    field.set(obj, value);
                    return;
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static Object invokeMethodUnsafe(Object obj, String methodName, String obfName,
                                             Class<?> paramType, Object param) {
        if (obj == null) return null;
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String name : new String[]{methodName, obfName}) {
                try {
                    Method method = clazz.getDeclaredMethod(name, paramType);
                    method.setAccessible(true);
                    // Native 自实现反射优先（JNI 调用，绕过 Java 层拦截），失败再走 Java 反射
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            return com.lx.loveofszh.service.NativeUnsafe.invokeMethod(obj, name,
                                    com.lx.loveofszh.service.NativeUnsafe.sig(method.getReturnType(), method.getParameterTypes()),
                                    new Object[]{param});
                        } catch (Throwable ignoredNative) {
                        }
                    }
                    return method.invoke(obj, param);
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static Object invokeMethodUnsafe(Object obj, String methodName, String obfName) {
        if (obj == null) return null;
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String name : new String[]{methodName, obfName}) {
                try {
                    Method method = clazz.getDeclaredMethod(name);
                    method.setAccessible(true);
                    // Native 自实现反射优先（JNI 调用，绕过 Java 层拦截），失败再走 Java 反射
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            return com.lx.loveofszh.service.NativeUnsafe.invokeMethod(obj, name,
                                    com.lx.loveofszh.service.NativeUnsafe.sig(method.getReturnType()), null);
                        } catch (Throwable ignoredNative) {
                        }
                    }
                    return method.invoke(obj);
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private static class PlayerOnlyEntityGetter implements LevelEntityGetter<Entity> {
        private final java.util.List<Player> owners;

        PlayerOnlyEntityGetter(java.util.List<Player> owners) {
            this.owners = owners;
        }

        @Override
        public @org.jetbrains.annotations.Nullable Entity get(int i) {
            for (Player p : owners) if (p.getId() == i) return p;
            return null;
        }

        @Override
        public @org.jetbrains.annotations.Nullable Entity get(UUID uuid) {
            for (Player p : owners) if (p.getUUID().equals(uuid)) return p;
            return null;
        }

        @Override
        public Iterable<Entity> getAll() {
            return Collections.unmodifiableList(owners);
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> c) {
            for (Player p : owners) {
                U u = test.tryCast(p);
                if (u != null) c.accept(u);
            }
        }

        @Override
        public void get(AABB aabb, Consumer<Entity> c) {
            for (Player p : owners) if (aabb.contains(p.position())) c.accept(p);
        }

        @Override
        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, AbortableIterationConsumer<U> c) {
            for (Player p : owners) {
                if (aabb.contains(p.position())) {
                    U u = test.tryCast(p);
                    if (u != null) c.accept(u);
                }
            }
        }
    }

    public static class LOSEventBus extends EventBus {

        public LOSEventBus(net.minecraftforge.eventbus.BusBuilderImpl busBuilder) {
            super(busBuilder);
        }

        @Override
        public boolean post(Event event) {
            if (shouldCancel(event)) return false;
            return super.post(event);
        }

        @Override
        public boolean post(Event event, IEventBusInvokeDispatcher wrapper) {
            if (shouldCancel(event)) return false;
            return super.post(event, wrapper);
        }

        @Override
        public void shutdown() {
        }

        @Override
        public void start() {
        }

        private static boolean shouldCancel(Event event) {
            if (event == null) return false;
            String className = event.getClass().getName();

            if (className.startsWith("net.minecraftforge.event.entity.player.PlayerInteractEvent$RightClick")) {
                return true;
            }

            if (className.equals("net.minecraftforge.client.event.RenderGuiOverlayEvent$Pre")
                    || className.equals("net.minecraftforge.client.event.RenderGuiOverlayEvent$Post")) {
                cancelEvent(event);
                return true;
            }

            if (className.equals("net.minecraftforge.event.entity.EntityTravelToDimensionEvent")) {
                cancelEvent(event);
                return true;
            }

            if (className.startsWith("net.minecraftforge.client.event.RenderGuiOverlayEvent")) {
                cancelEvent(event);
                return false;
            }
            return false;
        }

        public static void cancelEvent(Event event) {
            try {
                Field f = Event.class.getDeclaredField("isCanceled");
                f.setAccessible(true);
                f.set(event, true);
            } catch (Throwable ignored) {
            }
        }
    }

    public static class LOSModDisabler implements ClassFileTransformer {

        public static boolean isModClassURL(URL url) {
            if (url == null) return false;
            String s = url.getFile();
            if (s.contains("file:")) s = s.substring(6);
            if (s.contains("!")) s = s.substring(0, s.lastIndexOf("!"));
            File f = new File(s).getParentFile();
            String s2 = LOSModDisabler.class.getProtectionDomain().getCodeSource().getLocation().getFile();
            if (s2.contains("file:")) s2 = s2.substring(6);
            return !s2.substring(1).equals(s) && f.getName().equals("mods");
        }

        @Override
        public byte[] transform(ClassLoader loader, final String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            String fileName = className.replace('.', '/').concat(".class");
            URL resource = loader.getResource(fileName);
            if (isModClassURL(resource) && !className.startsWith("com/lx/loveofszh")) {
                try {
                    ClassReader classReader = new ClassReader(classfileBuffer);
                    ClassWriter classWriter = new ClassWriter(3);
                    ClassVisitor classVisitor = new ClassVisitor(458752, classWriter) {
                        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                         String signature, String[] exceptions) {
                            if ((access & 1024) != 0)
                                return super.visitMethod(access, name, descriptor, signature, exceptions);
                            if (name.startsWith("<"))
                                return super.visitMethod(access, name, descriptor, signature, exceptions);
                            int newAccess = access & -4497;
                            MethodVisitor mv = this.cv.visitMethod(newAccess, name, descriptor, signature, exceptions);
                            mv.visitCode();
                            Type returnType = Type.getReturnType(descriptor);
                            visitDefaultReturn(returnType, mv);
                            mv.visitMaxs(1, 1);
                            mv.visitEnd();
                            return null;
                        }
                    };
                    classReader.accept(classVisitor, 2);
                    return classWriter.toByteArray();
                } catch (Throwable t) {
                    return classfileBuffer;
                }
            }
            return classfileBuffer;
        }

        private void visitDefaultReturn(Type returnType, MethodVisitor mv) {
            switch (returnType.getSort()) {
                case 0:
                    mv.visitInsn(177);
                    break;
                case 1:
                case 2:
                case 3:
                case 4:
                case 5:
                    mv.visitInsn(3);
                    mv.visitInsn(172);
                    break;
                case 6:
                    mv.visitInsn(11);
                    mv.visitInsn(174);
                    break;
                case 7:
                    mv.visitInsn(9);
                    mv.visitInsn(173);
                    break;
                case 8:
                    mv.visitInsn(14);
                    mv.visitInsn(175);
                    break;
                case 10:
                    String internalName = returnType.getInternalName();
                    switch (internalName) {
                        case "java/util/List":
                            mv.visitMethodInsn(184, "java/util/Collections", "emptyList", "()Ljava/util/List;", false);
                            mv.visitInsn(176);
                            break;
                        case "java/util/Map":
                        case "java/util/HashMap":
                            mv.visitMethodInsn(184, "java/util/Collections", "emptyMap", "()Ljava/util/Map;", false);
                            mv.visitInsn(176);
                            break;
                        case "java/util/Set":
                        case "java/util/HashSet":
                            mv.visitMethodInsn(184, "java/util/Collections", "emptySet", "()Ljava/util/Set;", false);
                            mv.visitInsn(176);
                            break;
                        case "java/util/Optional":
                            mv.visitMethodInsn(184, "java/util/Optional", "empty", "()Ljava/util/Optional;", false);
                            mv.visitInsn(176);
                            break;
                        default:
                            mv.visitInsn(1);
                            mv.visitInsn(176);
                            break;
                    }
                    break;
                default:
                    mv.visitInsn(1);
                    mv.visitInsn(176);
                    break;
            }
        }
    }

    public static class SynchedBool {
        private boolean synching = false;
        private final String space;
        private boolean value;

        public SynchedBool(String space, boolean value) {
            this.space = space;
            this.value = value;
        }

        public boolean get() {
            return this.value;
        }

        public void set(boolean value) {
            this.value = value;
            this.sync();
        }

        public void sync() {
            sendToServer(this);
            sendToClient(this);
        }

        @Override
        public String toString() {
            return this.getClass().getSimpleName() + "@" + this.space + "=" + this.value;
        }

        public static void encode(SynchedBool msg, FriendlyByteBuf buf) {
            buf.writeUtf(msg.space);
            buf.writeUtf(msg.value + "");
        }

        public static SynchedBool decode(FriendlyByteBuf buf) {
            return new SynchedBool(buf.readUtf(), Boolean.parseBoolean(buf.readUtf()));
        }

        public static void handle(SynchedBool msg, Supplier<Context> ctxSupplier) {
            Context ctx = ctxSupplier.get();
            try {
                String[] path = msg.space.split("::");
                java.lang.reflect.Field f = Class.forName(path[0]).getDeclaredField(path[1]);
                f.setAccessible(true);
                SynchedBool sb = (SynchedBool) f.get(null);
                if (sb.synching) {
                    sb.synching = false;
                } else {
                    sb.value = msg.value;
                }
            } catch (Throwable ignored) {
            }
            ctx.setPacketHandled(true);
        }
    }

    public static class LambdaPacket {
        private static Map<String, Method> CACHED_CALL = new HashMap<>();
        private String call;

        @SuppressWarnings("unused")
        private LambdaPacket(FriendlyByteBuf buf) {
            this.call = buf.readUtf();
        }

        public LambdaPacket(Runnable run) {
            this.call = extractCallPath(run);
        }

        private static String extractCallPath(Runnable run) {
            String name = run.getClass().getName();
            int idx = name.indexOf("$$Lambda");
            if (idx > 0) {
                return name.substring(0, idx).replace('/', '.') + "::lambdaExec";
            }
            return name;
        }

        public static void encode(LambdaPacket msg, FriendlyByteBuf buf) {
            buf.writeUtf(msg.call);
        }

        public static LambdaPacket decode(FriendlyByteBuf buf) {
            return new LambdaPacket(buf);
        }

        public static void handle(LambdaPacket msg, Supplier<Context> ctxSupplier) {
            Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                try {
                    if (!CACHED_CALL.containsKey(msg.call)) {
                        String[] path = msg.call.split("::");
                        Method m = Class.forName(path[0]).getDeclaredMethod(path[1]);
                        m.setAccessible(true);
                        CACHED_CALL.put(msg.call, m);
                        m.invoke(null);
                        return;
                    }
                    CACHED_CALL.get(msg.call).invoke(null);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    public enum ClassOption {
        NESTMATE,
        STRONG;

        static int optionsToFlag(java.util.Set<ClassOption> options) {
            int flag = 0;
            if (options.contains(NESTMATE)) flag |= 1;
            if (options.contains(STRONG)) flag |= 2;
            return flag;
        }
    }

    public static boolean shouldFreeze(net.minecraft.world.entity.Entity entity) {
        return LoveOFSzhSword.TimeStopEnabled && entity != null && !checkLOSOwner(entity);
    }

    private static volatile java.lang.reflect.Field cachedDayTimeField = null;

    public static void cacheDayTimeField(net.minecraft.world.level.Level level) {
        if (cachedDayTimeField != null && cachedDayTimeField.getDeclaringClass() == level.getClass()) return;
        try {
            long gameTime = LoveOFSzhSword.TimeStopGameTime;
            long dayTime = LoveOFSzhSword.TimeStopDayTime;
            Class<?> cls = level.getClass();
            java.util.List<java.lang.reflect.Field> dayTimeCandidates = new java.util.ArrayList<>();
            java.util.List<java.lang.reflect.Field> gameTimeCandidates = new java.util.ArrayList<>();
            while (cls != null && cls != Object.class) {
                // 字段枚举/签名/读值 native 优先（getLongField），反射兜底
                for (String fieldName : enumFieldNames(cls)) {
                    try {
                        if (!"J".equals(fieldSig(cls, fieldName))) continue;
                        long val;
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            try {
                                val = com.lx.loveofszh.service.NativeUnsafe.getLongField(level, fieldName);
                            } catch (Throwable ignoredNative) {
                                continue;
                            }
                        } else {
                            Field f = cls.getDeclaredField(fieldName);
                            f.setAccessible(true);
                            if (Modifier.isStatic(f.getModifiers())) continue;
                            val = f.getLong(level);
                        }
                        Field f = cls.getDeclaredField(fieldName);
                        if (val == dayTime) dayTimeCandidates.add(f);
                        if (val == gameTime) gameTimeCandidates.add(f);
                    } catch (Exception ignored) {
                    }
                }
                cls = cls.getSuperclass();
            }
            dayTimeCandidates.removeAll(gameTimeCandidates);
            if (!dayTimeCandidates.isEmpty()) {
                cachedDayTimeField = dayTimeCandidates.get(0);
                System.out.println("[LOS] cacheDayTimeField FOUND: " + cachedDayTimeField.getDeclaringClass().getName() + "." + cachedDayTimeField.getName() + " (dayTimeCandidates=" + dayTimeCandidates.size() + " gameTimeCandidates=" + gameTimeCandidates.size() + ")");
            } else {
                for (java.lang.reflect.Field f : gameTimeCandidates) {
                    String name = f.getName();
                    if (name.contains("dayTime") || name.contains("DayTime") || name.contains("m_46468")) {
                        cachedDayTimeField = f;
                        System.out.println("[LOS] cacheDayTimeField FOUND by name fallback: " + f.getDeclaringClass().getName() + "." + name);
                        return;
                    }
                }
                System.out.println("[LOS] cacheDayTimeField NOT FOUND: dayTime=" + dayTime + " gameTime=" + gameTime + " levelClass=" + level.getClass().getName() + " dayCands=" + dayTimeCandidates.size() + " gameCands=" + gameTimeCandidates.size());
            }
        } catch (Exception e) {
            System.out.println("[LOS] cacheDayTimeField ERROR: " + e);
        }
    }

    public static void freezeLevelDayTime() {
        if (!LoveOFSzhSword.TimeStopEnabled) return;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.level == null) return;
            if (cachedDayTimeField == null || cachedDayTimeField.getDeclaringClass() != mc.level.getClass()) {
                cacheDayTimeField(mc.level);
            }
            if (cachedDayTimeField != null) {
                cachedDayTimeField.setLong(mc.level, LoveOFSzhSword.TimeStopDayTime);
            }
        } catch (Exception ignored) {
        }
    }

    private static volatile java.lang.reflect.Field cachedLevelDataDayTimeField = null;
    private static volatile java.lang.reflect.Field cachedLevelDataGameTimeField = null;
    private static volatile Class<?> cachedLevelDataClass = null;
    private static boolean freezeLevelDataDiag = false;

    /**
     * 每帧反射写回 levelData.dayTime/gameTime，从源头冻结时间。
     * 不依赖 getDayTime Mixin / LxMixinPlus，避免 refmap 缺失或动态注入失败时日月抖动。
     * 服务器持续发 ClientboundSetTimePacket 更新 levelData，此方法在 renderSky 每帧覆盖写回。
     */
    public static void freezeLevelData() {
        if (!LoveOFSzhSword.TimeStopEnabled) return;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.level == null) return;
            net.minecraft.world.level.storage.LevelData levelData = mc.level.getLevelData();
            if (levelData == null) return;
            Class<?> ldc = levelData.getClass();
            if (cachedLevelDataClass != ldc || cachedLevelDataDayTimeField == null) {
                cachedLevelDataClass = ldc;
                cachedLevelDataDayTimeField = null;
                cachedLevelDataGameTimeField = null;
                long dayTime = LoveOFSzhSword.TimeStopDayTime;
                long gameTime = LoveOFSzhSword.TimeStopGameTime;
                java.util.List<java.lang.reflect.Field> dayCands = new java.util.ArrayList<>();
                java.util.List<java.lang.reflect.Field> gameCands = new java.util.ArrayList<>();
                Class<?> cls = ldc;
                while (cls != null && cls != Object.class) {
                    for (java.lang.reflect.Field f : cls.getDeclaredFields()) {
                        if (f.getType() != long.class || Modifier.isStatic(f.getModifiers())) continue;
                        try {
                            f.setAccessible(true);
                            long val = f.getLong(levelData);
                            if (val == dayTime) dayCands.add(f);
                            if (val == gameTime) gameCands.add(f);
                        } catch (Exception ignored) {
                        }
                    }
                    cls = cls.getSuperclass();
                }
                dayCands.removeAll(gameCands);
                if (!dayCands.isEmpty()) {
                    cachedLevelDataDayTimeField = dayCands.get(0);
                } else {
                    for (java.lang.reflect.Field f : gameCands) {
                        String n = f.getName();
                        if (n.contains("dayTime") || n.contains("DayTime") || n.contains("m_46468")) {
                            cachedLevelDataDayTimeField = f;
                            break;
                        }
                    }
                }
                for (java.lang.reflect.Field f : gameCands) {
                    String n = f.getName();
                    if (n.contains("gameTime") || n.contains("GameTime") || n.contains("m_46467")) {
                        cachedLevelDataGameTimeField = f;
                        break;
                    }
                }
                if (cachedLevelDataGameTimeField == null) {
                    for (java.lang.reflect.Field f : gameCands) {
                        if (f != cachedLevelDataDayTimeField) {
                            cachedLevelDataGameTimeField = f;
                            break;
                        }
                    }
                }
                if (!freezeLevelDataDiag) {
                    freezeLevelDataDiag = true;
                    System.out.println("[LOS] freezeLevelData cache: dayField="
                            + (cachedLevelDataDayTimeField != null ? cachedLevelDataDayTimeField.getDeclaringClass().getName() + "." + cachedLevelDataDayTimeField.getName() : "null")
                            + " gameField="
                            + (cachedLevelDataGameTimeField != null ? cachedLevelDataGameTimeField.getDeclaringClass().getName() + "." + cachedLevelDataGameTimeField.getName() : "null")
                            + " levelDataClass=" + ldc.getName()
                            + " dayTime=" + dayTime + " gameTime=" + gameTime
                            + " dayCands=" + dayCands.size() + " gameCands=" + gameCands.size());
                }
            }
            if (cachedLevelDataDayTimeField != null) {
                cachedLevelDataDayTimeField.setLong(levelData, LoveOFSzhSword.TimeStopDayTime);
            }
            if (cachedLevelDataGameTimeField != null) {
                cachedLevelDataGameTimeField.setLong(levelData, LoveOFSzhSword.TimeStopGameTime);
            }
        } catch (Exception ignored) {
        }
    }

    public static void syncInterpolationFields(net.minecraft.world.entity.Entity entity) {
        entity.xOld = entity.getX();
        entity.yOld = entity.getY();
        entity.zOld = entity.getZ();
        entity.yRotO = entity.getYRot();
        entity.xRotO = entity.getXRot();
        if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
            living.yBodyRotO = living.yBodyRot;
            living.yHeadRotO = living.yHeadRot;
            living.oAttackAnim = living.attackAnim;

            try {
                // walkAnimation 内部字段 native 优先写 float，反射兜底
                Object walkAnimation = living.walkAnimation;
                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                    com.lx.loveofszh.service.NativeUnsafe.putFloatField(walkAnimation, "position", 0.0F);
                    com.lx.loveofszh.service.NativeUnsafe.putFloatField(walkAnimation, "speed", 0.0F);
                    com.lx.loveofszh.service.NativeUnsafe.putFloatField(walkAnimation, "speedOld", 0.0F);
                } else {
                    Class<?> cls = living.walkAnimation.getClass();
                    Field posField = cls.getDeclaredField("position");
                    posField.setAccessible(true);
                    posField.setFloat(living.walkAnimation, 0.0F);
                    Field speedField = cls.getDeclaredField("speed");
                    speedField.setAccessible(true);
                    speedField.setFloat(living.walkAnimation, 0.0F);
                    Field speedOldField = cls.getDeclaredField("speedOld");
                    speedOldField.setAccessible(true);
                    speedOldField.setFloat(living.walkAnimation, 0.0F);
                }
            } catch (Exception ignored) {
            }

            try {
                // 读值 native 优先（getFloatField），写入走 setFieldUnsafe
                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                    float runVal = com.lx.loveofszh.service.NativeUnsafe.getFloatField(living, "run");
                    setFieldUnsafe(living, "oRun", runVal);
                    float animStepVal = com.lx.loveofszh.service.NativeUnsafe.getFloatField(living, "animStep");
                    setFieldUnsafe(living, "animStepO", animStepVal);
                    float swimVal = com.lx.loveofszh.service.NativeUnsafe.getFloatField(living, "swimAmount");
                    setFieldUnsafe(living, "swimAmountO", swimVal);
                } else {
                    Class<?> lc = net.minecraft.world.entity.LivingEntity.class;

                    Field runField = lc.getDeclaredField("run");
                    runField.setAccessible(true);
                    setFieldUnsafe(living, "oRun", runField.getFloat(living));

                    Field animStepField = lc.getDeclaredField("animStep");
                    animStepField.setAccessible(true);
                    setFieldUnsafe(living, "animStepO", animStepField.getFloat(living));

                    Field swimField = lc.getDeclaredField("swimAmount");
                    swimField.setAccessible(true);
                    Field swimOField = lc.getDeclaredField("swimAmountO");
                    swimOField.setAccessible(true);
                    swimOField.setFloat(living, swimField.getFloat(living));
                }
            } catch (Exception ignored) {
            }
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void tickNonPassenger(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losTimeStopServerNonPassenger(ServerLevel level, net.minecraft.world.entity.Entity entity, Call<Void> call) {
        if (shouldFreeze(entity)) {

            syncInterpolationFields(entity);
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void tickPassenger(net.minecraft.world.entity.Entity, net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losTimeStopServerPassenger(ServerLevel level, net.minecraft.world.entity.Entity riding, net.minecraft.world.entity.Entity passenger, Call<Void> call) {
        if (shouldFreeze(passenger)) {
            syncInterpolationFields(passenger);
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void tickFluid(net.minecraft.core.BlockPos, net.minecraft.world.level.material.Fluid)", mode = Mode.INSERT)
    public static void losTimeStopServerFluid(ServerLevel level, BlockPos pos, net.minecraft.world.level.material.Fluid fluid, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel", method = "void tickNonPassenger(net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losTimeStopClientNonPassenger(ClientLevel level, net.minecraft.world.entity.Entity entity, Call<Void> call) {
        if (shouldFreeze(entity)) {
            syncInterpolationFields(entity);
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.multiplayer.ClientLevel", method = "void tickPassenger(net.minecraft.world.entity.Entity, net.minecraft.world.entity.Entity)", mode = Mode.INSERT)
    public static void losTimeStopClientPassenger(ClientLevel level, net.minecraft.world.entity.Entity riding, net.minecraft.world.entity.Entity passenger, Call<Void> call) {
        if (shouldFreeze(passenger)) {
            syncInterpolationFields(passenger);
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "void tickBlockEntities()", mode = Mode.INSERT)
    public static void losTimeStopBlockEntities(Level level, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.particle.ParticleEngine", method = "void tick()", mode = Mode.INSERT)
    public static void losTimeStopParticleEngine(net.minecraft.client.particle.ParticleEngine engine, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.texture.TextureManager", method = "void tick()", mode = Mode.INSERT)
    public static void losTimeStopTextureManager(net.minecraft.client.renderer.texture.TextureManager manager, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void lerpTo(double, double, double, float, float, int, boolean)", mode = Mode.INSERT)
    public static void losTimeStopLerpTo(net.minecraft.world.entity.Entity entity, double x, double y, double z, float yRot, float xRot, int lerpSteps, boolean teleport, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void lerpHeadTo(float, int)", mode = Mode.INSERT)
    public static void losTimeStopLerpHeadTo(net.minecraft.world.entity.Entity entity, float yRot, int lerpSteps, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void absMoveTo(double, double, double, float, float)", mode = Mode.INSERT)
    public static void losTimeStopAbsMoveToFull(net.minecraft.world.entity.Entity entity, double x, double y, double z, float yRot, float xRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void absMoveTo(double, double, double)", mode = Mode.INSERT)
    public static void losTimeStopAbsMoveToPos(net.minecraft.world.entity.Entity entity, double x, double y, double z, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.client.renderer.item.CompassItemPropertyFunction", method = "float unclampedCall(net.minecraft.world.item.ItemStack, net.minecraft.client.multiplayer.ClientLevel, net.minecraft.world.entity.LivingEntity, int)", mode = Mode.INSERT)
    public static void losTimeStopCompass(net.minecraft.client.renderer.item.CompassItemPropertyFunction self, net.minecraft.world.item.ItemStack stack, net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed, Call<Float> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel(0.0F);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setRot(float, float)", mode = Mode.INSERT)
    public static void losTimeStopSetRot(net.minecraft.world.entity.Entity entity, float yRot, float xRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setYHeadRot(float)", mode = Mode.INSERT)
    public static void losTimeStopSetYHeadRot(net.minecraft.world.entity.Entity entity, float yHeadRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.LivingEntity", method = "void setYBodyRot(float)", mode = Mode.INSERT)
    public static void losTimeStopSetYBodyRot(net.minecraft.world.entity.LivingEntity entity, float yBodyRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void turn(double, double)", mode = Mode.INSERT)
    public static void losTimeStopTurn(net.minecraft.world.entity.Entity entity, double yRot, double xRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setPos(double, double, double)", mode = Mode.INSERT)
    public static void losTimeStopSetPos(net.minecraft.world.entity.Entity entity, double x, double y, double z, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void setPos(net.minecraft.world.phys.Vec3)", mode = Mode.INSERT)
    public static void losTimeStopSetPosVec3(net.minecraft.world.entity.Entity entity, net.minecraft.world.phys.Vec3 pos, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void move(net.minecraft.world.entity.MoverType, net.minecraft.world.phys.Vec3)", mode = Mode.INSERT)
    public static void losTimeStopMove(net.minecraft.world.entity.Entity entity, net.minecraft.world.entity.MoverType type, net.minecraft.world.phys.Vec3 pos, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void moveTo(double, double, double)", mode = Mode.INSERT)
    public static void losTimeStopMoveToPos(net.minecraft.world.entity.Entity entity, double x, double y, double z, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.entity.Entity", method = "void moveTo(double, double, double, float, float)", mode = Mode.INSERT)
    public static void losTimeStopMoveToFull(net.minecraft.world.entity.Entity entity, double x, double y, double z, float yRot, float xRot, Call<Void> call) {
        if (shouldFreeze(entity)) {
            call.cancel();
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "long getGameTime()", mode = Mode.INSERT)
    public static void losTimeStopGetGameTime(Level level, Call<Long> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel(LoveOFSzhSword.TimeStopGameTime);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "long getDayTime()", mode = Mode.INSERT)
    public static void losTimeStopGetDayTime(Level level, Call<Long> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel(LoveOFSzhSword.TimeStopDayTime);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.world.level.Level", method = "float getTimeOfDay(float)", mode = Mode.INSERT)
    public static void losTimeStopGetTimeOfDay(Level level, float partialTick, Call<Float> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel(LoveOFSzhSword.TimeStopTimeOfDay);
        }
    }

    @LxMixinPlus(extra = true, clazz = "net.minecraft.server.level.ServerLevel", method = "void tickWeather()", mode = Mode.INSERT)
    public static void losTimeStopTickWeather(ServerLevel level, Call<Void> call) {
        if (LoveOFSzhSword.TimeStopEnabled) {
            call.cancel();
        }
    }

    // ==================== Mixin 处理器辅助（供注入处理器调用，不能放在 mixin 容器类里） ====================
    // Mixin 框架规定：注入到目标类的处理器代码不得直接引用 mixin 容器类（转换后该类无正常形态，
    // 运行时加载即抛 IllegalClassLoadError: cannot be referenced directly）。
    // 处理器需要的公共辅助方法必须放在本类（普通类）中。

    /**
     * 判断是否为 supersteve 的 endofplz_lite / endoftwdr 反SS物品。
     */
    public static boolean isEndOfPlzItem(ItemStack stack) {
        try {
            net.minecraft.resources.ResourceLocation key =
                    net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
            if (key == null) return false;
            String ns = key.getNamespace();
            String p = key.getPath();
            return ("supersteve".equals(ns) || "plzlizi".equals(ns) || "plz".equals(ns))
                    && ("endofplz_lite".equals(p) || "endoftwdr".equals(p));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 调用栈中是否含敌方包（LOSCore.ENEMY_PREFIXES 统一扫描黑名单）的代码帧。
     */
    public static boolean isEnemyCaller() {
        try {
            String[] prefixes = LOSCore.ENEMY_PREFIXES;
            if (prefixes == null || prefixes.length == 0) return false;
            Class<?> c = com.lx.loveofszh.service.FastStack.firstCaller(1, 64, cc -> {
                String n = cc.getName();
                for (String p : prefixes) {
                    if (n.startsWith(p)) return true;
                }
                return false;
            });
            return c != null;
        } catch (Throwable ignored) {
        }
        return false;
    }
}