package com.lx.loveofszh.entity.nineonewither;

import com.lx.loveofszh.service.LOSTrace;

import com.lx.loveofszh.entity.nineonewither.network.PacketHandler;
import com.lx.loveofszh.entity.nineonewither.network.SyncWitherHealthPacket;
import com.lx.loveofszh.service.TransformService;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.commands.KillCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;

import javax.annotation.Nullable;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.lang.StackWalker.Option;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * 九一凋零本体——壳子版本 + LxEntity 同等强度。
 * <p>
 * 保留：BigDecimal 超大血量字段（9.178E+9178）+ hurt/setHealth/getHealth 重写 + BossBar 显示 + 凋灵 AI（飞行/攻击/召唤头颅）。
 * 叠加 LxEntity 强度机制：
 * - 不可移除：kill/setRemoved/remove/discard 都无效，只有 forceKill 才能杀（血量归零后仍需 forceKill 才真正消失）
 * - tick 状态修复：每 tick 强制 invulnerable=true、removalReason=null、修复 entityManager 存储（deepRepairStorage）
 * - 完全不掉血：isInvulnerable/isInvulnerableTo 返回 true、actuallyHurt 空实现（原版 health 完全不掉，仅 BigDecimal 血量扣减）
 * - ALL_INSTANCES 维护线程：后台每毫秒修复所有 91凋灵 的 entityManager 存储
 * - 类名伪装成 Cat
 * 去掉：外部保护（WitherProtectionInstaller/FieldRollbackMonitor/ProtectionIntegrityMonitor/ProtectedEntityType）、
 * tick/baseTick/tickDeath 完全替换（改为 super.tick + 状态修复）、WHS/UAccessor 内存存储（改用普通 Java 字段）。
 */
public class NinetyOneWither extends WitherBoss implements NinetyOneInterface {

    // ===== LxEntity 风格的强度机制字段 =====
    public static final Set<NinetyOneWither> ALL_INSTANCES = ConcurrentHashMap.newKeySet();
    private volatile boolean forceKill = false;

    // ===== 91凋灵原 BigDecimal 血量字段 =====
    private final IndependentDataStorage independentDataStorage = new IndependentDataStorage();
    private final UUID trueUUID = UUID.randomUUID();
    public final BigDecimal fakeTrueHealth = BigDecimal.ONE.movePointRight(9178);
    public final BigDecimal TrueMaxHealth = new BigDecimal("9.178E+9178");

    // ===== String 血（seraphina 风格：BigDecimal → AES-GCM 加密 → hex String 存 EntityData） =====
    private static final BigDecimal INITIAL_HEALTH = new BigDecimal("9.178E+9178");
    private static final EntityDataAccessor<String> DATA_SS_HEALTH =
            SynchedEntityData.defineId(NinetyOneWither.class, EntityDataSerializers.STRING);

    // ===== 数组血（seraphina 风格第三层：float 比例 → int bits → 11 槽数组 + MAC + layout 混淆 → CompoundTag int[]） =====
    private static final EntityDataAccessor<CompoundTag> DATA_ARRAY_HEALTH =
            SynchedEntityData.defineId(NinetyOneWither.class, EntityDataSerializers.COMPOUND_TAG);

    // ===== Hash 血（Pig799 风格：float 比例 SHA-256 Feistel 加密存 static Map） =====
    // 用 Long(entityId) 作 key，避开 SetHealthItem 的 staticMapHealthRandomize（它用 uuid 查 Map）
    private static final ConcurrentHashMap<Long, byte[]> HASH_HEALTH_BY_ID = new ConcurrentHashMap<>();

    // ===== seraphina 同款防御：AES-GCM + 进程盐 + StackWalker + Command 令牌 + MAC =====
    private static final String TRUSTED_PACKAGE = "com.lx.loveofszh.";
    private static final int MAGIC_SEED = 0x5A3C7E9F;
    private static final byte[] CIPHER_FORMAT = new byte[]{'L', 'X', 2};
    private static final int NONCE_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final SecretKeySpec ENCRYPTION_KEY = createAesKey("encryption");
    private static final SecretKeySpec AUTHENTICATION_KEY = createAesKey("authentication");
    private static final long PROCESS_SALT = initProcessSalt();
    private static final AtomicLong COMMAND_NONCES = new AtomicLong(PROCESS_SALT);
    private static final AtomicLong HEALTH_NONCES = new AtomicLong(PROCESS_SALT ^ 0xD1B54A32D192ED03L);
    private static final java.util.Map<NinetyOneWither, HealthState> HEALTH_STATES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Map<NinetyOneWither, Integer> CLIENT_HEALTH_STATES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final StackWalker STACK_WALKER = StackWalker.getInstance(Option.RETAIN_CLASS_REFERENCE);
    private static final ClassLoader TRUSTED_CLASS_LOADER = NinetyOneWither.class.getClassLoader();
    private static final long COMMAND_TTL_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final int COMMAND_SET_HEALTH = 1;
    private static final int DEAD_HEALTH_BITS = Float.floatToRawIntBits(0.0F);
    // 数组层常量
    private static final String HEALTH_ARRAY_KEY = "a";
    private static final int HEALTH_ARRAY_MARKER = 0x4C583241; // "LX2A"
    private static final int HEALTH_ARRAY_VIEW_VERSION = 5;
    private static final int HEALTH_ARRAY_HEADER_LENGTH = 3;
    private static final int HEALTH_ARRAY_MIN_LENGTH = 16;
    private static final int HEALTH_ARRAY_VARIANTS = 13;
    private static final int ARRAY_LAYOUT_SLOT = 2;
    private static final int ARRAY_VALUE_SLOT = 0;
    private static final int ARRAY_NONCE_LOW_SLOT = 1;
    private static final int ARRAY_NONCE_HIGH_SLOT = 2;
    private static final int ARRAY_MAC_PRIMARY_LOW_SLOT = 3;
    private static final int ARRAY_MAC_PRIMARY_HIGH_SLOT = 4;
    private static final int ARRAY_MAC_SECONDARY_LOW_SLOT = 5;
    private static final int ARRAY_MAC_SECONDARY_HIGH_SLOT = 6;
    private static final int ARRAY_SHARED_MAC_PRIMARY_LOW_SLOT = 7;
    private static final int ARRAY_SHARED_MAC_PRIMARY_HIGH_SLOT = 8;
    private static final int ARRAY_SHARED_MAC_SECONDARY_LOW_SLOT = 9;
    private static final int ARRAY_SHARED_MAC_SECONDARY_HIGH_SLOT = 10;
    private static final int ARRAY_FIELD_COUNT = 11;

    private static final AtomicBoolean MAINTENANCE_STARTED = new AtomicBoolean();
    private final AtomicBoolean repairQueued = new AtomicBoolean();

    static {
        disguiseClassName();
    }

    public NinetyOneWither(EntityType<? extends NinetyOneWither> p_31437_, Level p_31438_) {
        super(p_31437_, p_31438_);
        independentDataStorage.saveWitherData(TrueMaxHealth);
        this.noCulling = true;
        this.uuid = trueUUID;
        ALL_INSTANCES.add(this);
        startHiddenMaintenanceThread();
        // 初始化 String 血和 Hash 血（叠加加密层）
        resyncStorages();
    }

    // ===== 类名伪装 =====
    private static void disguiseClassName() {
        try {
            TransformService.setClassName(NinetyOneWither.class, "net.minecraft.world.entity.animal.Cat");
        } catch (Exception ignored) {
            LOSTrace.swallowed("NinetyOneWither.disguiseClassName", ignored);
        }
    }

    // ===== 维护线程：按需启动，所有存储修复在 server thread 执行 =====
    private static void startHiddenMaintenanceThread() {
        if (!MAINTENANCE_STARTED.compareAndSet(false, true)) return;
        TransformService.createHiddenThread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(10);
                        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                        if (server == null || ALL_INSTANCES.isEmpty()) continue;
                        for (NinetyOneWither entity : ALL_INSTANCES) {
                            if (!entity.repairQueued.compareAndSet(false, true)) continue;
                            server.execute(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        if (!server.isSameThread() || entity.forceKill || entity.isRemoved()
                                                || !(entity.level() instanceof ServerLevel serverLevel)
                                                || server.getLevel(serverLevel.dimension()) != serverLevel) return;
                                        entity.deepRepairStorage(serverLevel);
                                    } catch (Exception ignored) {
                                        LOSTrace.swallowed("NinetyOneWither.run", ignored);
                                    } finally {
                                        entity.repairQueued.set(false);
                                    }
                                }
                            });
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("NinetyOneWither.run", ignored);
                    }
                }
            }
        }, "LOS-NinetyOneWitherMaintainer");
    }

    // ===== tick 重写：保留凋灵 AI + LxEntity 状态修复 =====
    @Override
    public void tick() {
        ALL_INSTANCES.add(this);
        super.tick();

        if (!forceKill) {
            if (this.deathTime != 0) this.deathTime = 0;
            if (this.hurtTime != 0) this.hurtTime = 0;
            if (this.hurtDuration != 0) this.hurtDuration = 0;
            this.noCulling = true;
            this.invulnerable = true;
            if (this.invulnerableTime < 20) this.invulnerableTime = 20;
            if (this.dead) this.dead = false;

            // 环境状态清零（LxEntity 风格）
            this.isInPowderSnow = false;
            this.wasInPowderSnow = false;
            this.setOnGround(true);
            this.fallDistance = 0.0F;
            this.discardFriction = false;
            try {
                this.setPose(Pose.STANDING);
            } catch (Exception ignored) {
                LOSTrace.swallowed("NinetyOneWither.tick", ignored);
            }

            try {
                this.isAddedToWorld = true;
            } catch (Exception ignored) {
                LOSTrace.swallowed("NinetyOneWither.tick", ignored);
            }
            try {
                Field validField = Entity.class.getDeclaredField("valid");
                validField.setAccessible(true);
                if (!validField.getBoolean(this)) validField.setBoolean(this, true);
            } catch (Exception ignored) {
                LOSTrace.swallowed("NinetyOneWither.tick", ignored);
            }
            try {
                if (this.entityData.get(LivingEntity.DATA_HEALTH_ID) != 1f) {
                    this.entityData.set(LivingEntity.DATA_HEALTH_ID, 1f);
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("NinetyOneWither.tick", ignored);
            }

            try {
                Field rrField = Entity.class.getDeclaredField("removalReason");
                rrField.setAccessible(true);
                Object rr = rrField.get(this);
                if (rr != null) rrField.set(this, null);
            } catch (Exception ignored) {
                LOSTrace.swallowed("NinetyOneWither.tick", ignored);
            }

            // 修复 levelCallback（防止原版移除回调丢失）
            try {
                Field lcField = Entity.class.getDeclaredField("levelCallback");
                lcField.setAccessible(true);
                Object lc = lcField.get(this);
                if (lc == null) {
                    Class<?> eilcClass = Class.forName("net.minecraft.world.level.entity.EntityInLevelCallback");
                    for (java.lang.reflect.Method m : eilcClass.getDeclaredMethods()) {
                        if (m.getName().contains("create") && m.getParameterCount() == 2) {
                            m.setAccessible(true);
                            lcField.set(this, m.invoke(null, this.level(), this));
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("NinetyOneWither.tick", ignored);
            }
        }

        if (!forceKill && !this.level().isClientSide() && this.level() instanceof ServerLevel serverLevel) {
            deepRepairStorage(serverLevel);
            // 三重血量校验恢复（防改血：BigDecimal/String/Hash 互相校验）
            verifyAndRecoverHealth();
        }
    }

    // ===== deepRepairStorage：持续把实体添加回所有存储，确保查询器永远能查到 =====
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void deepRepairStorage(ServerLevel serverLevel) {
        try {
            Object lookup = getField(serverLevel.entityManager, "visibleEntityStorage");
            if (lookup != null) {
                Object byId = getField(lookup, "byId");
                if (byId instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    it.unimi.dsi.fastutil.ints.Int2ObjectMap map = (it.unimi.dsi.fastutil.ints.Int2ObjectMap) byId;
                    map.put(this.getId(), (Object) this);
                }
                Object byUuid = getField(lookup, "byUuid");
                if (byUuid instanceof java.util.Map) {
                    java.util.Map map = (java.util.Map) byUuid;
                    map.put(this.getUUID(), (Object) this);
                }
            }

            Field kuField = serverLevel.entityManager.getClass().getDeclaredField("knownUuids");
            kuField.setAccessible(true);
            Object knownUuids = kuField.get(serverLevel.entityManager);
            if (knownUuids instanceof java.util.Set) {
                ((java.util.Set) knownUuids).add(this.getUUID());
            }

            Field activeField = serverLevel.entityTickList.getClass().getDeclaredField("active");
            activeField.setAccessible(true);
            Object active = activeField.get(serverLevel.entityTickList);
            if (active instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                it.unimi.dsi.fastutil.ints.Int2ObjectMap map = (it.unimi.dsi.fastutil.ints.Int2ObjectMap) active;
                map.put(this.getId(), (Object) this);
            }

            Field iawField = Entity.class.getDeclaredField("isAddedToWorld");
            iawField.setAccessible(true);
            iawField.setBoolean(this, true);

            try {
                Field chunkMapField = serverLevel.getChunkSource().getClass().getDeclaredField("chunkMap");
                chunkMapField.setAccessible(true);
                Object chunkMap = chunkMapField.get(serverLevel.getChunkSource());
                Field entityMapField = chunkMap.getClass().getDeclaredField("entityMap");
                entityMapField.setAccessible(true);
                Object entityMap = entityMapField.get(chunkMap);
                if (entityMap instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
                    Object tracked = ((it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>) entityMap).get(this.getId());
                    if (tracked == null) {
                        Class<?> teClass = Class.forName("net.minecraft.server.level.ChunkMap$TrackedEntity");
                        java.lang.reflect.Constructor<?> teCtor = teClass.getDeclaredConstructor(
                                net.minecraft.server.level.ChunkMap.class, Entity.class,
                                int.class, int.class, boolean.class);
                        teCtor.setAccessible(true);
                        Field vdField = net.minecraft.server.level.ChunkMap.class.getDeclaredField("viewDistance");
                        vdField.setAccessible(true);
                        int vd = vdField.getInt(chunkMap);
                        Object newTracked = teCtor.newInstance(chunkMap, this, vd, vd, false);
                        ((it.unimi.dsi.fastutil.ints.Int2ObjectMap) entityMap).put(this.getId(), newTracked);

                        // 仅在 TrackedEntity 丢失时才重新广播，避免客户端反复重建导致抽搐
                        ClientboundAddEntityPacket addPacket = new ClientboundAddEntityPacket(this);
                        serverLevel.getChunkSource().broadcast(this, addPacket);
                    }
                }
            } catch (Exception ignored) {
                LOSTrace.swallowed("NinetyOneWither.deepRepairStorage", ignored);
            }

            ALL_INSTANCES.add(this);

        } catch (Exception ignored) {
            LOSTrace.swallowed("NinetyOneWither.deepRepairStorage", ignored);
        }
    }

    private static Object getField(Object obj, String name) {
        try {
            Field f = obj.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(obj);
        } catch (Exception e) {
            return null;
        }
    }

    // ===== 名称相关 =====
    public void setCustomName(@Nullable Component p_31476_) {
        super.setCustomName(Component.literal("九一凋零"));
    }

    @Override
    public @Nullable Component getCustomName() {
        return Component.literal("九一凋零");
    }

    // ===== 完全不掉血（原版 health 完全不掉） =====
    @Override
    public void setHealth(float f) {
        // 空实现：不让外部 setHealth 改变原版 health
    }

    @Override
    public void actuallyHurt(DamageSource source, float a) {
        // 空实现：不让原版 actuallyHurt 扣血
    }

    @Override
    public boolean isInvulnerable() {
        return true;
    }

    @Override
    public boolean isInvulnerableTo(DamageSource s) {
        return true;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        return false;
    }

    @Override
    public void onRemovedFromWorld() {
        // 空实现：防止原版从世界中移除
    }

    // ===== 不可移除机制（kill/setRemoved/remove/discard 都无效，只有 forceKill 才能杀） =====
    @Override
    public boolean isRemoved() {
        return forceKill ? super.isRemoved() : false;
    }

    @Override
    public void setRemoved(RemovalReason p_146876_) {
        if (forceKill) {
            independentDataStorage.deleteWitherData();
            ALL_INSTANCES.remove(this);
            super.setRemoved(p_146876_);
        }
    }

    @Override
    public void remove(RemovalReason p_276115_) {
        if (forceKill) {
            super.remove(p_276115_);
        }
    }

    @Override
    public void discard() {
        if (forceKill) {
            super.discard();
        }
    }

    @Override
    public void kill() {
        try {
            if (com.lx.loveofszh.bytecode.FastStack.directCaller() == KillCommand.class) {
                this.forceKill = true;
                ALL_INSTANCES.remove(this);
                this.remove(RemovalReason.KILLED);
            }
        } catch (Exception ignored) {
            LOSTrace.swallowed("NinetyOneWither.kill", ignored);
        }
    }


    @Override
    public void removeVehicle() {
        // 空实现：防止被强制脱离载具
    }

    @Nullable
    @Override
    public RemovalReason getRemovalReason() {
        return forceKill ? super.getRemovalReason() : null;
    }

    public boolean canForceRemove() {
        return forceKill;
    }

    // ===== BigDecimal 血量接口 =====
    public boolean customIDOD() {
        return independentDataStorage.loadWitherData().compareTo(BigDecimal.ZERO) <= 0;
    }

    public UUID getUUIDtrue() {
        return this.trueUUID;
    }

    @Override
    public void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_SS_HEALTH, "");
        this.entityData.define(DATA_ARRAY_HEALTH, new CompoundTag());
    }

    public float getMaxHealth() {
        return 1f;
    }

    public float getHealth() {
        BigDecimal max = getTrueMaxHealth();
        if (max.compareTo(BigDecimal.ZERO) == 0) return 1f;
        return getTH().divide(max, 32, RoundingMode.HALF_UP).floatValue();
    }

    public BigDecimal getTrueMaxHealth() {
        return TrueMaxHealth;
    }

    public BigDecimal getTH() {
        return independentDataStorage.loadWitherData();
    }

    public void setTH(BigDecimal bigDecimal) {
        // StackWalker 调用者校验（seraphina 同款）：只允许 com.lx.loveofszh 包调用
        if (!trustedMutationAccess()) return;
        independentDataStorage.saveWitherData(bigDecimal);
        resyncStorages();
    }

    // Command 一次性令牌写入（seraphina 同款，防重放）
    public void setTHWithCommand(Object command) {
        BigDecimal value = readCommandValue(command);
        if (value == null) return;
        independentDataStorage.saveWitherData(value);
        resyncStorages();
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 1D)
                .add(Attributes.FOLLOW_RANGE, 2048.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.6D)
                .add(Attributes.FLYING_SPEED, 0.6D)
                .add(Attributes.ARMOR, 32767.0D)
                .add(Attributes.ATTACK_DAMAGE, 32767.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 32767.0D);
    }

    private void syncToTrackingClients() {
        if (level().isClientSide) return;
        PacketHandler.INSTANCE.send(
                PacketDistributor.TRACKING_ENTITY.with(new EntityTrackingSupplier(this)),
                new SyncWitherHealthPacket(this.getId(), independentDataStorage.loadWitherData())
        );
    }

    @Override
    public boolean isDeadOrDying() {
        return false;
    }

    @Override
    public boolean isAlive() {
        return true;
    }

    @Override
    public void die(DamageSource source) {
    }

    @Override
    public void tickDeath() {
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (!level().isClientSide) {
            if (independentDataStorage.loadWitherData() != null) {
                PacketHandler.INSTANCE.send(
                        PacketDistributor.TRACKING_ENTITY.with(new EntityTrackingSupplier(this)),
                        new SyncWitherHealthPacket(this.getId(), independentDataStorage.loadWitherData())
                );
            }
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
    }

    // ===== 凋灵 AI（保留） =====
    @Override
    public void performRangedAttack(int p_31449_, double p_31450_, double p_31451_, double p_31452_, boolean p_31453_) {
        if (!this.isSilent()) {
            this.level().levelEvent((Player) null, 1024, this.blockPosition(), 0);
        }

        double d0 = this.getHeadX(p_31449_);
        double d1 = this.getHeadY(p_31449_);
        double d2 = this.getHeadZ(p_31449_);
        double d3 = p_31450_ - d0;
        double d4 = p_31451_ - d1;
        double d5 = p_31452_ - d2;
        NineOneWitherSkull witherskull = new NineOneWitherSkull(this.level(), this, d3, d4, d5);
        witherskull.setOwner(this);
        witherskull.setPosRaw(d0, d1, d2);
        if (p_31453_) {
            witherskull.setDangerous(true);
        }
        this.level().addFreshEntity(witherskull);
    }

    @Override
    public void heal(float p_21116_) {
        this.setTH(getTH().add(BigDecimal.valueOf(p_21116_)));
    }

    @Override
    public void setNoAi(boolean p_21558_) {
        // 空实现：防止外部关闭 AI
    }

    public boolean isNoAi() {
        return false;
    }

    @Override
    public void dropCustomDeathLoot(DamageSource source, int looting, boolean recentlyHit) {
        if (!this.level.isClientSide) {
            ItemStack stack = new ItemStack(Items.NETHER_STAR, 91);
            this.spawnAtLocation(stack);
        }
    }

    @Override
    public boolean shouldRender(double p_20296_, double p_20297_, double p_20298_) {
        return true;
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double p_19883_) {
        return true;
    }

    // ===== LxEntity 风格的额外防御层（不破坏 boss 攻击/AI/掉落/BossBar 查询） =====

    @Override
    public boolean shouldBeSaved() {
        return true;
    }

    @Override
    public void checkDespawn() {
    }

    @Override
    public boolean isAddedToWorld() {
        return true;
    }

    @Override
    public boolean broadcastToPlayer(ServerPlayer player) {
        return true;
    }

    // ===== 环境伤害防御（水/火/冰冻/窒息/摔落全免疫） =====
    @Override
    public boolean isInWater() {
        return false;
    }

    @Override
    public boolean isInWaterOrBubble() {
        return false;
    }

    @Override
    public boolean isInWaterOrRain() {
        return false;
    }

    @Override
    public boolean isInWaterRainOrBubble() {
        return false;
    }

    @Override
    public boolean isUnderWater() {
        return false;
    }

    @Override
    public boolean isInLava() {
        return false;
    }

    @Override
    public boolean isEyeInFluid(TagKey<Fluid> f) {
        return false;
    }

    @Override
    public void updateInWaterStateAndDoWaterCurrentPushing() {
    }

    @Override
    public void updateSwimming() {
    }

    @Override
    public void doWaterSplashEffect() {
    }

    @Override
    public boolean isOnFire() {
        return false;
    }

    @Override
    public void setRemainingFireTicks(int t) {
    }

    @Override
    public void clearFire() {
    }

    @Override
    public boolean canFreeze() {
        return false;
    }

    @Override
    public boolean isFullyFrozen() {
        return false;
    }

    @Override
    public int getTicksFrozen() {
        return 0;
    }

    @Override
    public void setTicksFrozen(int t) {
    }

    @Override
    public int getTicksRequiredToFreeze() {
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean isInWall() {
        return false;
    }

    @Override
    public void onInsideBlock(BlockState s) {
    }

    @Override
    public boolean causeFallDamage(float d, float m, DamageSource s) {
        return false;
    }

    // ===== 状态效果防御（免疫所有药水效果） =====
    @Override
    public boolean isAffectedByPotions() {
        return false;
    }

    @Override
    public boolean addEffect(MobEffectInstance e, @Nullable Entity s) {
        return false;
    }

    @Override
    public boolean canBeAffected(MobEffectInstance e) {
        return false;
    }

    @Override
    public boolean removeAllEffects() {
        return false;
    }

    // ===== 实体交互防御（不可推动/不可碰撞，但保留可被攻击） =====
    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean canCollideWith(Entity e) {
        return false;
    }

    @Override
    public void push(Entity entity) {
    }

    @Override
    public void pushEntities() {
    }

    @Override
    public void makeStuckInBlock(BlockState s, Vec3 m) {
    }

    @Override
    public boolean touchingUnloadedChunk() {
        return false;
    }

    @Override
    public void animateHurt(float yaw) {
    }

    @Override
    public void gameEvent(GameEvent event) {
    }

    @Override
    public void gameEvent(GameEvent event, Entity entity) {
    }

    @Override
    public void invalidateCaps() {
    }

    // ===== 载具/乘客防御（不可骑乘/不可被骑） =====
    @Override
    public boolean isPassenger() {
        return false;
    }

    @Override
    public boolean isPassengerOfSameVehicle(Entity e) {
        return false;
    }

    @Override
    public boolean hasPassenger(Entity e) {
        return false;
    }

    @Override
    public boolean isVehicle() {
        return false;
    }

    @Nullable
    @Override
    public LivingEntity getControllingPassenger() {
        return null;
    }

    @Override
    public Entity getRootVehicle() {
        return this;
    }

    @Override
    public boolean startRiding(Entity e, boolean f) {
        return false;
    }

    @Override
    public void stopRiding() {
    }

    @Override
    public void removePassenger(Entity e) {
    }

    @Override
    public boolean canAddPassenger(Entity e) {
        return false;
    }

    @Override
    public boolean canRide(Entity e) {
        return false;
    }

    @Override
    public double getPassengersRidingOffset() {
        return 0.0D;
    }

    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity e) {
        return this.position();
    }

    @Override
    public void positionRider(Entity e, Entity.MoveFunction f) {
    }

    @Override
    public void ejectPassengers() {
    }

    // ===== 传送门/维度防御（不进传送门/不变维度） =====
    @Nullable
    @Override
    public Entity changeDimension(ServerLevel to) {
        return null;
    }

    @Override
    public void handleInsidePortal(@Nullable BlockPos p) {
    }

    @Override
    public int getPortalWaitTime() {
        return Integer.MAX_VALUE;
    }

    @Override
    public void setPortalCooldown() {
    }

    @Override
    public boolean isOnPortalCooldown() {
        return true;
    }

    // ===== 空气/发光防御（无限空气/不发光） =====
    @Override
    public int getAirSupply() {
        return Integer.MAX_VALUE;
    }

    @Override
    public void setAirSupply(int a) {
    }

    @Override
    public int getMaxAirSupply() {
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean isCurrentlyGlowing() {
        return false;
    }

    @Override
    public void setGlowingTag(boolean g) {
    }

    @Override
    public boolean hasGlowingTag() {
        return false;
    }

    // ===== 交互防御（免疫交互/不被怪物视为敌人） =====
    @Override
    public InteractionResult interact(Player p, InteractionHand h) {
        return InteractionResult.PASS;
    }

    @Override
    public InteractionResult interactAt(Player p, Vec3 v, InteractionHand h) {
        return InteractionResult.PASS;
    }

    @Override
    public boolean canBeSeenAsEnemy() {
        return false;
    }

    @Override
    public void handleEntityEvent(byte id) {
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
    }

    // ===== 掉落防御（不掉装备，但保留 dropCustomDeathLoot 的下界星） =====
    @Override
    public boolean shouldDropLoot() {
        return false;
    }

    @Override
    public void dropEquipment() {
    }

    // ===== Team/Allied 防御 =====
    @Nullable
    @Override
    public Team getTeam() {
        return null;
    }

    @Override
    public boolean isAlliedTo(Entity e) {
        return false;
    }

    @Override
    public boolean isAlliedTo(Team t) {
        return false;
    }

    // ===== 音效防御（静音/无受伤死亡音） =====
    @Override
    public boolean isSilent() {
        return true;
    }

    @Override
    public void setSilent(boolean b) {
        super.setSilent(false);
    }

    @Nullable
    @Override
    public SoundEvent getDeathSound() {
        return null;
    }

    @Nullable
    @Override
    public SoundEvent getHurtSound(DamageSource s) {
        return null;
    }

    @Nullable
    @Override
    public SoundEvent getFallDamageSound(int d) {
        return null;
    }

    // ===== 装备槽防御（空装备，防止被夺装备） =====
    @Override
    public void setItemSlot(EquipmentSlot s, ItemStack i) {
    }

    @Override
    public HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
    }

    // ===== String 血加密（seraphina 风格：BigDecimal → AES-GCM → hex String） =====
    private static SecretKeySpec createAesKey(String purpose) {
        try {
            byte[] material = ("LoveOFSzh|WitherCipher|" + purpose + '|'
                    + Integer.toUnsignedString(MAGIC_SEED, 16)).getBytes(StandardCharsets.UTF_8);
            return new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(material), "AES");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static long initProcessSalt() {
        long salt = ThreadLocalRandom.current().nextLong();
        salt ^= System.nanoTime();
        salt ^= ((long) System.identityHashCode(NinetyOneWither.class) << 32);
        return mix64(salt);
    }

    private static long mix64(long value) {
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdL;
        value ^= value >>> 33;
        value *= 0xc4ceb9fe1a85ec53L;
        value ^= value >>> 33;
        return value;
    }

    private static int mix32(long value) {
        long mixed = mix64(value);
        return (int) (mixed ^ (mixed >>> 32));
    }

    private static String bytesToHex(byte[] bytes) {
        char[] hexChars = new char[bytes.length * 2];
        char[] hex = "0123456789ABCDEF".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hexChars[i * 2] = hex[v >>> 4];
            hexChars[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(hexChars);
    }

    private static byte[] hexToBytes(String value) {
        int length = value.length();
        if ((length & 1) != 0) throw new IllegalArgumentException("Invalid hex length");
        byte[] data = new byte[length / 2];
        for (int i = 0; i < length; i += 2) {
            int high = Character.digit(value.charAt(i), 16);
            int low = Character.digit(value.charAt(i + 1), 16);
            if (high < 0 || low < 0) throw new IllegalArgumentException("Invalid hex");
            data[i / 2] = (byte) ((high << 4) | low);
        }
        return data;
    }

    // AES-GCM 加密 BigDecimal.toString()
    private static String encryptBigDecimal(BigDecimal value) {
        try {
            byte[] plain = value.toString().getBytes(StandardCharsets.UTF_8);
            byte[] nonce = new byte[NONCE_LENGTH];
            SECURE_RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, ENCRYPTION_KEY, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(CIPHER_FORMAT);
            byte[] encrypted = cipher.doFinal(plain);
            ByteBuffer result = ByteBuffer.allocate(CIPHER_FORMAT.length + nonce.length + encrypted.length);
            result.put(CIPHER_FORMAT).put(nonce).put(encrypted);
            return bytesToHex(result.array());
        } catch (Exception e) {
            return "";
        }
    }

    private static BigDecimal decryptBigDecimal(String cipherHex) {
        if (cipherHex == null || cipherHex.isEmpty()) return null;
        try {
            byte[] data = hexToBytes(cipherHex);
            if (data.length < CIPHER_FORMAT.length + NONCE_LENGTH + (GCM_TAG_BITS / Byte.SIZE)) return null;
            for (int i = 0; i < CIPHER_FORMAT.length; i++) {
                if (data[i] != CIPHER_FORMAT[i]) return null;
            }
            byte[] nonce = new byte[NONCE_LENGTH];
            System.arraycopy(data, CIPHER_FORMAT.length, nonce, 0, NONCE_LENGTH);
            byte[] encrypted = new byte[data.length - CIPHER_FORMAT.length - NONCE_LENGTH];
            System.arraycopy(data, CIPHER_FORMAT.length + NONCE_LENGTH, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, ENCRYPTION_KEY, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(CIPHER_FORMAT);
            byte[] plain = cipher.doFinal(encrypted);
            return new BigDecimal(new String(plain, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    // AES-GCM 加密任意字符串（String 血 material 用；BigDecimal 版本见上）
    private static String encryptString(String material) {
        try {
            byte[] plain = material.getBytes(StandardCharsets.UTF_8);
            byte[] nonce = new byte[NONCE_LENGTH];
            SECURE_RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, ENCRYPTION_KEY, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(CIPHER_FORMAT);
            byte[] encrypted = cipher.doFinal(plain);
            ByteBuffer result = ByteBuffer.allocate(CIPHER_FORMAT.length + nonce.length + encrypted.length);
            result.put(CIPHER_FORMAT).put(nonce).put(encrypted);
            return bytesToHex(result.array());
        } catch (Exception e) {
            return "";
        }
    }

    private static String decryptString(String cipherHex) {
        if (cipherHex == null || cipherHex.isEmpty()) return null;
        try {
            byte[] data = hexToBytes(cipherHex);
            if (data.length < CIPHER_FORMAT.length + NONCE_LENGTH + (GCM_TAG_BITS / Byte.SIZE)) return null;
            for (int i = 0; i < CIPHER_FORMAT.length; i++) {
                if (data[i] != CIPHER_FORMAT[i]) return null;
            }
            byte[] nonce = new byte[NONCE_LENGTH];
            System.arraycopy(data, CIPHER_FORMAT.length, nonce, 0, NONCE_LENGTH);
            byte[] encrypted = new byte[data.length - CIPHER_FORMAT.length - NONCE_LENGTH];
            System.arraycopy(data, CIPHER_FORMAT.length + NONCE_LENGTH, encrypted, 0, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, ENCRYPTION_KEY, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(CIPHER_FORMAT);
            byte[] plain = cipher.doFinal(encrypted);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    // HMAC-SHA256 标签
    private static String hmacTag(String material) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(AUTHENTICATION_KEY);
            return bytesToHex(mac.doFinal(material.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return bytesToHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] sha256Digest(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (byte[] part : parts) md.update(part);
            return md.digest();
        } catch (Exception e) {
            return new byte[32];
        }
    }

    private static byte[] longToBytes(long v) {
        return new byte[]{
                (byte) (v >> 56), (byte) (v >> 48), (byte) (v >> 40), (byte) (v >> 32),
                (byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v
        };
    }

    private static long readLong(byte[] bytes, int offset) {
        long value = 0L;
        for (int i = 0; i < Long.BYTES; i++) {
            value = (value << 8) | (bytes[offset + i] & 0xFFL);
        }
        return value;
    }

    // ===== StackWalker 调用者校验（seraphina 同款） =====
    // 注意：本类 static 块第一行就 disguiseClassName() 把类名伪装成
    // net.minecraft.world.entity.animal.Cat。改名后任何 lambda/方法引用首次链接都会让
    // JVM 生成 Cat$$Lambda$... 隐藏类，因"lambda 类包名与 lookup 类不一致"抛
    // InternalError（2026-08-19 23:59 tick 崩溃 + 2026-08-20 11:39 <clinit> 崩溃实测）。
    // static final 提前也没用——改名发生在 <clinit> 开头，早于一切字段初始化。
    // 唯一免疫方案：匿名内部类（类文件构建时就在 jar 里，不经过 LambdaMetafactory，
    // 与运行时类名无关）。
    private static final java.util.function.Function<StackWalker.StackFrame, Class<?>> FRAME_CLASS =
            new java.util.function.Function<StackWalker.StackFrame, Class<?>>() {
                @Override
                public Class<?> apply(StackWalker.StackFrame frame) {
                    return frame.getDeclaringClass();
                }
            };
    private static final Predicate<Class<?>> CALLER_FRAME_PRED =
            new Predicate<Class<?>>() {
                @Override
                public boolean test(Class<?> type) {
                    return isCallerFrame(type);
                }
            };
    private static final java.util.function.Function<java.util.stream.Stream<StackWalker.StackFrame>,
            java.util.Optional<Class<?>>> FIRST_CALLER =
            new java.util.function.Function<java.util.stream.Stream<StackWalker.StackFrame>,
                    java.util.Optional<Class<?>>>() {
                @Override
                public java.util.Optional<Class<?>> apply(
                        java.util.stream.Stream<StackWalker.StackFrame> frames) {
                    return frames.map(FRAME_CLASS).filter(CALLER_FRAME_PRED).findFirst();
                }
            };
    private static final Predicate<Class<?>> TRUSTED_MUTATION_CALLER_PRED =
            new Predicate<Class<?>>() {
                @Override
                public boolean test(Class<?> type) {
                    return isTrustedMutationCaller(type);
                }
            };

    private static boolean trustedMutationAccess() {
        return trustedAccess(TRUSTED_MUTATION_CALLER_PRED);
    }

    private static boolean trustedAccess(Predicate<Class<?>> callerTrust) {
        return STACK_WALKER.walk(FIRST_CALLER).filter(callerTrust).isPresent();
    }

    private static boolean isCallerFrame(Class<?> type) {
        String name = type.getName();
        return type != NinetyOneWither.class
                && !name.startsWith(NinetyOneWither.class.getName() + "$")
                && !name.startsWith("java.lang.invoke.")
                && !name.startsWith("java.lang.reflect.")
                && !name.startsWith("jdk.internal.reflect.");
    }

    private static boolean isTrustedMutationCaller(Class<?> type) {
        return type.getName().startsWith(TRUSTED_PACKAGE)
                && type.getClassLoader() == TRUSTED_CLASS_LOADER;
    }

    // ===== Command 一次性令牌（seraphina 同款，防重放） =====
    private static long nextCommandNonce(int kind, int value) {
        long counter = COMMAND_NONCES.addAndGet(0x9E3779B97F4A7C15L);
        long seed = counter ^ ((long) kind << 48) ^ Integer.toUnsignedLong(value);
        return mix64(seed ^ System.nanoTime());
    }

    private static long commandStamp(int kind, int value, long nonce, long createdAtNanos) {
        long stamp = PROCESS_SALT
                ^ ((long) kind << 48)
                ^ Integer.toUnsignedLong(value)
                ^ nonce
                ^ Long.rotateLeft(createdAtNanos, 17);
        return mix64(stamp);
    }

    private static boolean isCommandExpired(long createdAtNanos) {
        return System.nanoTime() - createdAtNanos > COMMAND_TTL_NANOS;
    }

    public static Object sealSetHealth(BigDecimal value) {
        if (!trustedMutationAccess()) return null;
        int valueBits = Float.floatToRawIntBits(value.floatValue());
        long nonce = nextCommandNonce(COMMAND_SET_HEALTH, valueBits);
        long createdAtNanos = System.nanoTime();
        long stamp = commandStamp(COMMAND_SET_HEALTH, valueBits, nonce, createdAtNanos);
        return new Command(COMMAND_SET_HEALTH, valueBits, nonce, createdAtNanos, stamp);
    }

    private static BigDecimal readCommandValue(Object command) {
        if (!(command instanceof Command sealed)) return null;
        if (sealed.kind != COMMAND_SET_HEALTH) return null;
        if (isCommandExpired(sealed.createdAtNanos)) return null;
        if (sealed.stamp != commandStamp(sealed.kind, sealed.value, sealed.nonce, sealed.createdAtNanos)) return null;
        if (!sealed.used.compareAndSet(false, true)) return null;
        return new BigDecimal(Float.toString(Float.intBitsToFloat(sealed.value)));
    }

    private static final class Command {
        private final int kind;
        private final int value;
        private final long nonce;
        private final long createdAtNanos;
        private final long stamp;
        private final AtomicBoolean used = new AtomicBoolean(false);

        private Command(int kind, int value, long nonce, long createdAtNanos, long stamp) {
            this.kind = kind;
            this.value = value;
            this.nonce = nonce;
            this.createdAtNanos = createdAtNanos;
            this.stamp = stamp;
        }
    }

    private static final class HealthState {
        private final BigDecimal value;
        private final String stringPayload;
        private final CompoundTag arrayPayload;

        private HealthState(BigDecimal value, String stringPayload, CompoundTag arrayPayload) {
            this.value = value;
            this.stringPayload = stringPayload;
            this.arrayPayload = arrayPayload.copy();
        }
    }

    // ===== 数组层加密（seraphina 同款第三层：11 槽数组 + MAC + layout 混淆） =====
    private static long nextHealthPayloadNonce(NinetyOneWither wither, int positiveBits) {
        long counter = HEALTH_NONCES.addAndGet(0x9E3779B97F4A7C15L);
        long seed = counter
                ^ wither.getUUID().getMostSignificantBits()
                ^ Long.rotateLeft(wither.getUUID().getLeastSignificantBits(), 21)
                ^ Integer.toUnsignedLong(positiveBits)
                ^ System.nanoTime();
        return mix64(seed);
    }

    private static int[] arraySlots(int length, int layout) {
        int[] slots = new int[ARRAY_FIELD_COUNT];
        boolean[] used = new boolean[length];
        for (int i = 0; i < HEALTH_ARRAY_HEADER_LENGTH; i++) used[i] = true;
        long cursor = mix64(Integer.toUnsignedLong(layout) ^ 0x2D5B4C1E9F07A3B6L);
        for (int role = 0; role < slots.length; role++) {
            boolean assigned = false;
            for (int attempts = 0; attempts < length * 2; attempts++) {
                int slot = HEALTH_ARRAY_HEADER_LENGTH
                        + (int) Long.remainderUnsigned(cursor, length - HEALTH_ARRAY_HEADER_LENGTH);
                cursor = mix64(cursor + 0x9E3779B97F4A7C15L + role);
                if (!used[slot]) {
                    used[slot] = true;
                    slots[role] = slot;
                    assigned = true;
                    break;
                }
            }
            if (!assigned) {
                for (int slot = HEALTH_ARRAY_HEADER_LENGTH; slot < length; slot++) {
                    if (!used[slot]) {
                        used[slot] = true;
                        slots[role] = slot;
                        break;
                    }
                }
            }
        }
        return slots;
    }

    private static int arrayFieldMask(int layout, int slot, int role) {
        long seed = Integer.toUnsignedLong(layout) << 32
                ^ ((long) slot << 16)
                ^ role
                ^ 0x6A09E667F3BCC909L;
        return mix32(seed);
    }

    private static void writeArrayField(int[] payload, int slot, int layout, int role, int value) {
        payload[slot] = value ^ arrayFieldMask(layout, slot, role);
    }

    private static int readArrayField(int[] payload, int slot, int layout, int role) {
        return payload[slot] ^ arrayFieldMask(layout, slot, role);
    }

    private static long[] arrayPayloadMac(NinetyOneWither wither, int positiveBits, long nonce, int payloadLength, int layout) {
        String material = "array-runtime|"
                + Long.toUnsignedString(PROCESS_SALT, 16) + '|'
                + wither.getUUID() + '|'
                + wither.getClass().getName() + '|'
                + Integer.toUnsignedString(positiveBits, 16) + '|'
                + Long.toUnsignedString(nonce, 16) + '|'
                + payloadLength + '|'
                + Integer.toUnsignedString(layout, 16);
        byte[] digest = sha256Digest(material.getBytes(StandardCharsets.UTF_8));
        return new long[]{readLong(digest, 0), readLong(digest, 8)};
    }

    private static long[] sharedArrayPayloadMac(NinetyOneWither wither, int positiveBits, long nonce, int payloadLength, int layout) {
        String material = "array-shared|"
                + wither.getUUID() + '|'
                + wither.getClass().getName() + '|'
                + Integer.toUnsignedString(positiveBits, 16) + '|'
                + Long.toUnsignedString(nonce, 16) + '|'
                + payloadLength + '|'
                + Integer.toUnsignedString(layout, 16);
        String tag = hmacTag(material);
        return new long[]{
                Long.parseUnsignedLong(tag.substring(0, Long.SIZE / 4), 16),
                Long.parseUnsignedLong(tag.substring(Long.SIZE / 4, Long.SIZE / 2), 16)
        };
    }

    // float 比例 → CompoundTag int[] 加密 payload
    private static CompoundTag encodeArrayPayload(NinetyOneWither wither, float ratio) {
        int positiveBits = Float.floatToRawIntBits(Math.max(0.0F, ratio));
        long nonce = nextHealthPayloadNonce(wither, positiveBits);
        int layout = mix32(nonce ^ 0x4D2C6B7A5F31E908L);
        int length = HEALTH_ARRAY_MIN_LENGTH + (int) Long.remainderUnsigned(nonce, HEALTH_ARRAY_VARIANTS);
        int[] payload = new int[length];
        for (int i = HEALTH_ARRAY_HEADER_LENGTH; i < payload.length; i++) {
            payload[i] = mix32(nonce + ((long) i * 0x632BE59BD9B4E019L) + layout);
        }
        payload[0] = HEALTH_ARRAY_MARKER;
        payload[1] = HEALTH_ARRAY_VIEW_VERSION;
        payload[ARRAY_LAYOUT_SLOT] = layout;
        int[] slots = arraySlots(payload.length, layout);
        long[] mac = arrayPayloadMac(wither, positiveBits, nonce, payload.length, layout);
        long[] sharedMac = sharedArrayPayloadMac(wither, positiveBits, nonce, payload.length, layout);
        writeArrayField(payload, slots[ARRAY_VALUE_SLOT], layout, ARRAY_VALUE_SLOT, positiveBits);
        writeArrayField(payload, slots[ARRAY_NONCE_LOW_SLOT], layout, ARRAY_NONCE_LOW_SLOT, (int) nonce);
        writeArrayField(payload, slots[ARRAY_NONCE_HIGH_SLOT], layout, ARRAY_NONCE_HIGH_SLOT, (int) (nonce >>> 32));
        writeArrayField(payload, slots[ARRAY_MAC_PRIMARY_LOW_SLOT], layout, ARRAY_MAC_PRIMARY_LOW_SLOT, (int) mac[0]);
        writeArrayField(payload, slots[ARRAY_MAC_PRIMARY_HIGH_SLOT], layout, ARRAY_MAC_PRIMARY_HIGH_SLOT, (int) (mac[0] >>> 32));
        writeArrayField(payload, slots[ARRAY_MAC_SECONDARY_LOW_SLOT], layout, ARRAY_MAC_SECONDARY_LOW_SLOT, (int) mac[1]);
        writeArrayField(payload, slots[ARRAY_MAC_SECONDARY_HIGH_SLOT], layout, ARRAY_MAC_SECONDARY_HIGH_SLOT, (int) (mac[1] >>> 32));
        writeArrayField(payload, slots[ARRAY_SHARED_MAC_PRIMARY_LOW_SLOT], layout, ARRAY_SHARED_MAC_PRIMARY_LOW_SLOT, (int) sharedMac[0]);
        writeArrayField(payload, slots[ARRAY_SHARED_MAC_PRIMARY_HIGH_SLOT], layout, ARRAY_SHARED_MAC_PRIMARY_HIGH_SLOT, (int) (sharedMac[0] >>> 32));
        writeArrayField(payload, slots[ARRAY_SHARED_MAC_SECONDARY_LOW_SLOT], layout, ARRAY_SHARED_MAC_SECONDARY_LOW_SLOT, (int) sharedMac[1]);
        writeArrayField(payload, slots[ARRAY_SHARED_MAC_SECONDARY_HIGH_SLOT], layout, ARRAY_SHARED_MAC_SECONDARY_HIGH_SLOT, (int) (sharedMac[1] >>> 32));
        CompoundTag tag = new CompoundTag();
        tag.putIntArray(HEALTH_ARRAY_KEY, payload);
        return tag;
    }

    private static Float decodeArrayPayload(NinetyOneWither wither, CompoundTag tag, boolean verifyMac) {
        if (tag == null) return null;
        int[] payload = tag.getIntArray(HEALTH_ARRAY_KEY);
        if (payload.length < HEALTH_ARRAY_MIN_LENGTH
                || payload.length >= HEALTH_ARRAY_MIN_LENGTH + HEALTH_ARRAY_VARIANTS
                || payload[0] != HEALTH_ARRAY_MARKER
                || payload[1] != HEALTH_ARRAY_VIEW_VERSION) {
            return null;
        }
        int layout = payload[ARRAY_LAYOUT_SLOT];
        int[] slots = arraySlots(payload.length, layout);
        int positiveBits = readArrayField(payload, slots[ARRAY_VALUE_SLOT], layout, ARRAY_VALUE_SLOT);
        int nonceLow = readArrayField(payload, slots[ARRAY_NONCE_LOW_SLOT], layout, ARRAY_NONCE_LOW_SLOT);
        int nonceHigh = readArrayField(payload, slots[ARRAY_NONCE_HIGH_SLOT], layout, ARRAY_NONCE_HIGH_SLOT);
        float ratio = Float.intBitsToFloat(positiveBits);
        if (!Float.isFinite(ratio) || ratio < 0.0F) return null;
        long nonce = ((long) nonceHigh << 32) | Integer.toUnsignedLong(nonceLow);
        int expectedLength = HEALTH_ARRAY_MIN_LENGTH + (int) Long.remainderUnsigned(nonce, HEALTH_ARRAY_VARIANTS);
        if (payload.length != expectedLength) return null;
        long[] expectedSharedMac = sharedArrayPayloadMac(wither, positiveBits, nonce, payload.length, layout);
        int sharedPrimaryLow = readArrayField(payload, slots[ARRAY_SHARED_MAC_PRIMARY_LOW_SLOT], layout, ARRAY_SHARED_MAC_PRIMARY_LOW_SLOT);
        int sharedPrimaryHigh = readArrayField(payload, slots[ARRAY_SHARED_MAC_PRIMARY_HIGH_SLOT], layout, ARRAY_SHARED_MAC_PRIMARY_HIGH_SLOT);
        int sharedSecondaryLow = readArrayField(payload, slots[ARRAY_SHARED_MAC_SECONDARY_LOW_SLOT], layout, ARRAY_SHARED_MAC_SECONDARY_LOW_SLOT);
        int sharedSecondaryHigh = readArrayField(payload, slots[ARRAY_SHARED_MAC_SECONDARY_HIGH_SLOT], layout, ARRAY_SHARED_MAC_SECONDARY_HIGH_SLOT);
        long sharedPrimaryMac = ((long) sharedPrimaryHigh << 32) | Integer.toUnsignedLong(sharedPrimaryLow);
        long sharedSecondaryMac = ((long) sharedSecondaryHigh << 32) | Integer.toUnsignedLong(sharedSecondaryLow);
        if (sharedPrimaryMac != expectedSharedMac[0] || sharedSecondaryMac != expectedSharedMac[1]) return null;
        if (verifyMac) {
            long[] expectedMac = arrayPayloadMac(wither, positiveBits, nonce, payload.length, layout);
            int macPrimaryLow = readArrayField(payload, slots[ARRAY_MAC_PRIMARY_LOW_SLOT], layout, ARRAY_MAC_PRIMARY_LOW_SLOT);
            int macPrimaryHigh = readArrayField(payload, slots[ARRAY_MAC_PRIMARY_HIGH_SLOT], layout, ARRAY_MAC_PRIMARY_HIGH_SLOT);
            int macSecondaryLow = readArrayField(payload, slots[ARRAY_MAC_SECONDARY_LOW_SLOT], layout, ARRAY_MAC_SECONDARY_LOW_SLOT);
            int macSecondaryHigh = readArrayField(payload, slots[ARRAY_MAC_SECONDARY_HIGH_SLOT], layout, ARRAY_MAC_SECONDARY_HIGH_SLOT);
            long primaryMac = ((long) macPrimaryHigh << 32) | Integer.toUnsignedLong(macPrimaryLow);
            long secondaryMac = ((long) macSecondaryHigh << 32) | Integer.toUnsignedLong(macSecondaryLow);
            if (primaryMac != expectedMac[0] || secondaryMac != expectedMac[1]) return null;
        }
        return ratio;
    }

    // String 血 payload（AES-GCM 加密 material + HMAC 运行时标签）
    private static String encodeHealthStringPayload(NinetyOneWither wither, BigDecimal value, CompoundTag arrayPayload) {
        String material = "health|"
                + wither.getUUID() + '|'
                + wither.getClass().getName() + '|'
                + value.toString();
        int[] arr = arrayPayload == null ? new int[0] : arrayPayload.getIntArray(HEALTH_ARRAY_KEY);
        StringBuilder sb = new StringBuilder(material.length() + arr.length * 9);
        sb.append(material).append('|').append(arr.length);
        for (int v : arr) sb.append(':').append(Integer.toUnsignedString(v, 16));
        String fullMaterial = sb.toString();
        String runtimeTag = sha256Hex("string|" + Long.toUnsignedString(PROCESS_SALT, 16) + '|' + fullMaterial);
        // 修复：material 是非数字字符串，不能用 new BigDecimal(fullMaterial)
        //（生产实测 NumberFormatException: missing "e" notation exponential mark → 无法召唤实体）。
        // 改用 encryptString 直接 AES-GCM 加密字符串。
        return "LX:" + encryptString(fullMaterial) + ':' + runtimeTag;
    }

    private static BigDecimal decodeHealthStringPayload(NinetyOneWither wither, String payload, CompoundTag arrayPayload, boolean verifyRuntimeTag) {
        if (payload == null || !payload.startsWith("LX:")) return null;
        int separator = payload.lastIndexOf(':');
        if (separator <= 3 || separator == payload.length() - 1) return null;
        String cipherHex = payload.substring(3, separator);
        String runtimeTag = payload.substring(separator + 1);
        String material = decryptString(cipherHex);
        if (material == null) return null;
        String expectedMaterial = "health|"
                + wither.getUUID() + '|'
                + wither.getClass().getName() + '|';
        if (!material.startsWith(expectedMaterial)) return null;
        String valuePart = material.substring(expectedMaterial.length());
        int arrayPartIdx = valuePart.indexOf('|');
        if (arrayPartIdx < 0) return null;
        String valueStr = valuePart.substring(0, arrayPartIdx);
        BigDecimal value;
        try {
            value = new BigDecimal(valueStr);
        } catch (Exception e) {
            return null;
        }
        if (verifyRuntimeTag) {
            String expectedRuntimeTag = sha256Hex("string|" + Long.toUnsignedString(PROCESS_SALT, 16) + '|' + material);
            if (!MessageDigest.isEqual(runtimeTag.getBytes(StandardCharsets.UTF_8), expectedRuntimeTag.getBytes(StandardCharsets.UTF_8))) {
                return null;
            }
        }
        return value;
    }

    // ===== Hash 血 Feistel（保留原有 Pig799 风格） =====
    private static void feistelEncrypt(byte[] data, long entityId) {
        byte[] idBytes = longToBytes(entityId);
        byte[] L = new byte[16], R = new byte[16];
        System.arraycopy(data, 0, L, 0, 16);
        System.arraycopy(data, 16, R, 0, 16);
        for (int round = 0; round < 8; round++) {
            byte[] f = sha256Digest(R, idBytes, new byte[]{(byte) round});
            byte[] newL = R;
            byte[] newR = new byte[16];
            for (int i = 0; i < 16; i++) newR[i] = (byte) (L[i] ^ f[i]);
            L = newL;
            R = newR;
        }
        System.arraycopy(L, 0, data, 0, 16);
        System.arraycopy(R, 0, data, 16, 16);
    }

    private static void feistelDecrypt(byte[] data, long entityId) {
        byte[] idBytes = longToBytes(entityId);
        byte[] L = new byte[16], R = new byte[16];
        System.arraycopy(data, 0, L, 0, 16);
        System.arraycopy(data, 16, R, 0, 16);
        for (int round = 7; round >= 0; round--) {
            byte[] f = sha256Digest(L, idBytes, new byte[]{(byte) round});
            byte[] newR = L;
            byte[] newL = new byte[16];
            for (int i = 0; i < 16; i++) newL[i] = (byte) (R[i] ^ f[i]);
            L = newL;
            R = newR;
        }
        System.arraycopy(L, 0, data, 0, 16);
        System.arraycopy(R, 0, data, 16, 16);
    }

    private static byte[] encryptFloatToHash(float value, long entityId) {
        int bits = Float.floatToIntBits(value);
        byte[] data = new byte[32];
        data[0] = (byte) (bits >> 24);
        data[1] = (byte) (bits >> 16);
        data[2] = (byte) (bits >> 8);
        data[3] = (byte) bits;
        byte[] idBytes = longToBytes(entityId);
        for (int i = 4; i < 32; i++) {
            data[i] = (byte) (idBytes[i % 8] ^ ((i * 91 + 0x57) & 0xFF));
        }
        feistelEncrypt(data, entityId);
        return data;
    }

    private static float decryptFloatFromHash(byte[] data, long entityId) {
        if (data == null || data.length != 32) return -1f;
        int[] freq = new int[256];
        for (byte b : data) freq[b & 0xFF]++;
        for (int f : freq) {
            if (f >= 4) return 1.0f;
        }
        byte[] copy = data.clone();
        feistelDecrypt(copy, entityId);
        int bits = ((copy[0] & 0xFF) << 24) | ((copy[1] & 0xFF) << 16) | ((copy[2] & 0xFF) << 8) | (copy[3] & 0xFF);
        float f = Float.intBitsToFloat(bits);
        if (Float.isFinite(f) && f >= 0f && f <= 1f) return f;
        return -1f;
    }

    // ===== 四层存储同步：BigDecimal → String + Array + Hash =====
    private void resyncStorages() {
        BigDecimal stored = independentDataStorage.loadWitherData();
        float ratio = stored.divide(TrueMaxHealth, 32, RoundingMode.HALF_UP).floatValue();
        if (!Float.isFinite(ratio) || ratio < 0f) ratio = 1.0f;
        if (ratio > 1f) ratio = 1.0f;
        CompoundTag arrayPayload = encodeArrayPayload(this, ratio);
        String stringPayload = encodeHealthStringPayload(this, stored, arrayPayload);
        HealthState state = new HealthState(stored, stringPayload, arrayPayload);
        synchronized (HEALTH_STATES) {
            HEALTH_STATES.put(this, state);
        }
        try {
            this.entityData.set(DATA_SS_HEALTH, stringPayload);
        } catch (Exception ignored) {
            LOSTrace.swallowed("NinetyOneWither.resyncStorages", ignored);
        }
        try {
            this.entityData.set(DATA_ARRAY_HEALTH, arrayPayload.copy());
        } catch (Exception ignored) {
            LOSTrace.swallowed("NinetyOneWither.resyncStorages", ignored);
        }
        try {
            HASH_HEALTH_BY_ID.put((long) this.getId(), encryptFloatToHash(ratio, this.getId()));
        } catch (Exception ignored) {
            LOSTrace.swallowed("NinetyOneWither.resyncStorages", ignored);
        }
    }

    // ===== 四层校验恢复：每 tick 检查 BigDecimal/String/Array/Hash 一致性 =====
    private void verifyAndRecoverHealth() {
        if (forceKill) return;
        BigDecimal stored = independentDataStorage.loadWitherData();
        BigDecimal fromString = null;
        Float fromArray = null;
        Float fromHash = null;
        try {
            String enc = this.entityData.get(DATA_SS_HEALTH);
            CompoundTag arrTag = this.entityData.get(DATA_ARRAY_HEALTH);
            if (enc != null && !enc.isEmpty()) fromString = decodeHealthStringPayload(this, enc, arrTag, true);
            fromArray = decodeArrayPayload(this, arrTag, true);
        } catch (Exception ignored) {
            LOSTrace.swallowed("NinetyOneWither.verifyAndRecoverHealth", ignored);
        }
        try {
            byte[] hashData = HASH_HEALTH_BY_ID.get((long) this.getId());
            if (hashData != null) fromHash = decryptFloatFromHash(hashData, this.getId());
        } catch (Exception ignored) {
            LOSTrace.swallowed("NinetyOneWither.verifyAndRecoverHealth", ignored);
        }

        boolean storedValid = stored != null && stored.compareTo(BigDecimal.ZERO) > 0;
        boolean stringValid = fromString != null && fromString.compareTo(BigDecimal.ZERO) > 0;
        boolean arrayValid = fromArray != null && fromArray > 0f;
        boolean hashValid = fromHash != null && fromHash > 0f;

        // 情况 1：BigDecimal 被篡改（归零或负数），从其他层恢复
        if (!storedValid) {
            if (stringValid) {
                independentDataStorage.saveWitherData(fromString);
            } else if (arrayValid) {
                BigDecimal recovered = new BigDecimal(Float.toString(fromArray)).multiply(TrueMaxHealth);
                independentDataStorage.saveWitherData(recovered);
            } else if (hashValid) {
                BigDecimal recovered = new BigDecimal(Float.toString(fromHash)).multiply(TrueMaxHealth);
                independentDataStorage.saveWitherData(recovered);
            } else {
                independentDataStorage.saveWitherData(TrueMaxHealth);
            }
            resyncStorages();
            return;
        }
        // 情况 2：BigDecimal 有效，检查其他层是否一致
        boolean needResync = false;
        if (!stringValid || stored.compareTo(fromString) != 0) {
            needResync = true;
        }
        float expectedRatio = stored.divide(TrueMaxHealth, 32, RoundingMode.HALF_UP).floatValue();
        if (Float.isFinite(expectedRatio)) {
            if (!arrayValid || Math.abs(fromArray - expectedRatio) > 0.01f) needResync = true;
            if (!hashValid || Math.abs(fromHash - expectedRatio) > 0.01f) needResync = true;
        }
        if (needResync) {
            resyncStorages();
        }
    }

    // ===== Hash 血加密（Pig799 风格：float 比例 → 32 字节 → SHA-256 Feistel 8 轮 → static Map<Long, byte[]>） =====
    // 用 Long(entityId) 作 key 避开 SetHealthItem 的 staticMapHealthRandomize（它用 uuid 查 Map，Long key 不匹配）

    /**
     * 独立血量存储——壳子版本改用普通 Java 字段，去掉 WHS/UAccessor 的 Unsafe 内存存储。
     */
    public class IndependentDataStorage {
        private BigDecimal stored = BigDecimal.ONE.movePointRight(9178);

        private IndependentDataStorage() {
        }

        public void saveWitherData(BigDecimal health) {
            stored = health;
        }

        public BigDecimal loadWitherData() {
            return stored;
        }

        public void deleteWitherData() {
            stored = BigDecimal.ZERO;
        }
    }
}
