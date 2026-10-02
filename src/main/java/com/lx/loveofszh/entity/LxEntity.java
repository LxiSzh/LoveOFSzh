package com.lx.loveofszh.entity;

import com.lx.loveofszh.service.LOSTrace;

import com.lx.loveofszh.init.LOSSounds;
import com.lx.loveofszh.service.TransformService;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.commands.KillCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class LxEntity extends LivingEntity {

    private static volatile MethodHandle HIDDEN_GETTER_CTOR;

    private static final Map<ServerLevel, Long> LAST_REPAIR = new ConcurrentHashMap<>();

    public static final Set<LxEntity> ALL_INSTANCES = ConcurrentHashMap.newKeySet();

    /**
     * 在册的 LxEntity 全收 —— 在列表=没死，换 klass 那条路拿不到 level 时只能这么点
     */
    public static java.util.List<LxEntity> allInstances() {
        return new java.util.ArrayList<>(ALL_INSTANCES);
    }

    /**
     * 只算在这台 level 里的那些
     */
    public static java.util.List<LxEntity> mustShowIn(net.minecraft.world.level.Level level) {
        java.util.List<LxEntity> out = new java.util.ArrayList<>();
        if (level == null) return out;
        for (LxEntity lx : ALL_INSTANCES) if (lx.level() == level) out.add(lx);
        return out;
    }

    private static final NonNullList<ItemStack> EMPTY_ARMOR = NonNullList.withSize(4, ItemStack.EMPTY);

    private static final AtomicBoolean MAINTENANCE_STARTED = new AtomicBoolean();
    private final AtomicBoolean repairQueued = new AtomicBoolean();

    static {
        initHiddenGetter();
        disguiseClassName();
    }

    private final EntityType<?> creationType;
    private boolean outOfScreen = true;
    private volatile boolean forceKill = false;
    // TrackedEntity 只创建一次，避免维护线程重复创建导致客户端无限重建
    private volatile boolean trackedEntityCreated = false;

    public LxEntity(EntityType<? extends LivingEntity> type, Level level) {
        super(type, level);
        this.creationType = type;
        this.noCulling = true;
        this.noPhysics = true;
        this.eyeHeight = 1.62F;
        ALL_INSTANCES.add(this);
        startHiddenMaintenanceThread();
        if (!level.isClientSide()) {
            level.playSound(null, this.getX(), this.getY(), this.getZ(),
                    LOSSounds.TITANCREATION.get(), SoundSource.NEUTRAL, 1.0F, 1.0F);
        }
    }

    public boolean isOutOfScreen() {
        return this.outOfScreen;
    }

    public void setOutOfScreen(boolean outOfScreen) {
        this.outOfScreen = outOfScreen;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return LivingEntity.createLivingAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.ARMOR, 32767.0D)
                .add(Attributes.ATTACK_DAMAGE, 32767.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 32767.0D)
                .add(Attributes.FOLLOW_RANGE, 2048.0D);
    }

    @Override
    public EntityType<?> getType() {
        EntityType<?> t = super.getType();
        return t != null ? t : this.creationType;
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    public void tick() {
        ALL_INSTANCES.add(this);

        this.deathTime = 0;
        this.hurtTime = 0;
        this.hurtDuration = 0;
        this.noCulling = true;
        this.invulnerable = true;
        this.invulnerableTime = 20;
        this.hurtMarked = false;
        this.dead = false;

        this.isInPowderSnow = false;
        this.wasInPowderSnow = false;
        this.setOnGround(true);
        try {
            this.isAddedToWorld = true;
        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.tick", ignored);
        }
        try {
            Field validField = Entity.class.getDeclaredField("valid");
            validField.setAccessible(true);
            if (!validField.getBoolean(this)) validField.setBoolean(this, true);
        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.tick", ignored);
        }
        try {
            this.setPose(net.minecraft.world.entity.Pose.STANDING);
        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.tick", ignored);
        }
        try {
            this.entityData.set(LivingEntity.DATA_HEALTH_ID, this.getMaxHealth());
        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.tick", ignored);
        }

        try {
            com.lx.loveofszh.util.EntityUtil.setHealthRaw(this, 20.0F);
        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.tick", ignored);
        }
        this.fallDistance = 0.0F;
        this.discardFriction = false;
        try {
            Field rrField = Entity.class.getDeclaredField("removalReason");
            rrField.setAccessible(true);
            Object rr = rrField.get(this);
            if (rr != null) rrField.set(this, null);
        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.tick", ignored);
        }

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
            LOSTrace.swallowed("LxEntity.tick", ignored);
        }

        if (!this.level().isClientSide() && this.level() instanceof ServerLevel serverLevel) {

            try {
                repairGetterWrapperStatic(serverLevel);
            } catch (Exception ignored) {
                LOSTrace.swallowed("LxEntity.tick", ignored);
            }
            deepRepairStorage(serverLevel);

            this.xo = 0.0;
            this.yo = -60.0;
            this.zo = 0.0;
            this.xRotO = 0.0F;
            this.yRotO = 0.0F;
            this.yHeadRotO = 0.0F;
            // 不在 tick() 中广播 ClientboundAddEntityPacket —— TrackedEntity 机制会自动处理。
            // 每 tick 广播会导致客户端反复重建实体（无限生成问题）。
        }
    }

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

            // TrackedEntity 只创建一次，避免维护线程每 50ms 重复创建导致客户端无限重建
            if (!trackedEntityCreated) {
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
                            Object newTracked = teCtor.newInstance(chunkMap, this,
                                    vd, vd, false);
                            ((it.unimi.dsi.fastutil.ints.Int2ObjectMap) entityMap).put(this.getId(), newTracked);
                        }
                    }
                    trackedEntityCreated = true;
                } catch (Exception ignored) {
                    LOSTrace.swallowed("LxEntity.deepRepairStorage", ignored);
                }
            }

            ALL_INSTANCES.add(this);

        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.deepRepairStorage", ignored);
        }
    }

    @Override
    public void onRemovedFromWorld() {
    }

    @Override
    public boolean shouldBeSaved() {
        return true;
    }

    @Override
    public void checkDespawn() {
    }

    @Override
    public boolean isRemoved() {
        return false;
    }

    @Override
    public void setRemoved(RemovalReason r) {

    }

    @Override
    public void remove(RemovalReason r) {
    }

    @Override
    public void discard() {

    }

    @Override
    public void removeVehicle() {
    }

    @Override
    public void ejectPassengers() {
    }

    @Override
    public boolean isAddedToWorld() {
        return true;
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double dist) {
        return true;
    }

    @Override
    public boolean shouldRender(double x, double y, double z) {
        return true;
    }

    @Override
    public boolean broadcastToPlayer(ServerPlayer player) {
        return true;
    }

    @Override
    public boolean isInvisible() {
        return false;
    }

    @Override
    public double getX() {
        this.xo = 0.0;
        return 0.0;
    }

    @Override
    public double getY() {
        this.yo = -60.0;
        return -60.0;
    }

    @Override
    public double getZ() {
        this.zo = 0.0;
        return 0.0;
    }

    @Override
    public @NotNull Vec3 position() {
        return new Vec3(0.0, -60.0, 0.0);
    }

    @Override
    public net.minecraft.world.phys.@NotNull AABB makeBoundingBox() {
        return this.dimensions.makeBoundingBox(this.position());
    }


    @Override
    public void teleportTo(double x, double y, double z) {
    }

    @Override
    public void setPos(double x, double y, double z) {
        super.setPos(0.0, -60.0, 0.0);
    }

    @Override
    public void absMoveTo(double x, double y, double z, float yRot, float xRot) {
        super.absMoveTo(0.0, -60.0, 0.0, 0.0F, 0.0F);
    }

    @Override
    public void setPosRaw(double x, double y, double z) {
        super.setPosRaw(0.0, -60.0, 0.0);
    }

    // ===== 身份与位置完整锁定：防止外部 Mod 反射/直接调用改变实体身份与位置 =====
    @Override
    public void setUUID(UUID uuid) {
    }

    @Override
    public void setId(int id) {
    }

    @Override
    public void setBoundingBox(net.minecraft.world.phys.AABB bb) {
        super.setBoundingBox(this.dimensions.makeBoundingBox(this.position()));
    }

    @Override
    public void move(MoverType type, Vec3 pos) {
    }

    @Override
    public void moveTo(double x, double y, double z) {
    }

    @Override
    public void moveTo(double x, double y, double z, float yRot, float xRot) {
    }

    @Override
    public void turn(double yRot, double xRot) {
    }

    @Override
    public void setYHeadRot(float rot) {
    }

    @Override
    public void setYRot(float rot) {
    }

    @Override
    public void setXRot(float rot) {
    }

    @Override
    public void setOldPosAndRot() {
    }

    public void syncPacketPositionCodec(Vec3 pos) {
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int lerp, boolean isForced) {
    }

    @Override
    public void lerpHeadTo(float yHeadRot, int lerp) {
    }

    @Override
    public float getXRot() {
        this.xRotO = 0.0F;
        return 0.0F;
    }

    @Override
    public float getYRot() {
        this.yRotO = 0.0F;
        return 0.0F;
    }

    @Override
    public float getYHeadRot() {
        this.yHeadRotO = 0.0F;
        return 0.0F;
    }

    @Override
    public float getViewXRot(float f) {
        return 0.0F;
    }

    @Override
    public float getViewYRot(float f) {
        return 0.0F;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean isAttackable() {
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
    public void setPose(net.minecraft.world.entity.Pose pose) {
        super.setPose(net.minecraft.world.entity.Pose.STANDING);
    }

    @Override
    public void invalidateCaps() {
    }

    @Override
    public void animateHurt(float yaw) {
    }

    @Override
    public void gameEvent(net.minecraft.world.level.gameevent.GameEvent event) {
    }

    @Override
    public void gameEvent(net.minecraft.world.level.gameevent.GameEvent event, Entity entity) {
    }

    @Override
    public boolean hurt(DamageSource source, float a) {
        return false;
    }

    @Override
    public void actuallyHurt(DamageSource source, float a) {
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
            LOSTrace.swallowed("LxEntity.kill", ignored);
        }
    }

    @Override
    public void setLevelCallback(net.minecraft.world.level.entity.EntityInLevelCallback callback) {
        if (callback == net.minecraft.world.level.entity.EntityInLevelCallback.NULL) return;
    }

    @Override
    public void setInvulnerable(boolean invulnerable) {
        super.setInvulnerable(true);   // 永远无敌
    }

    // --- 3. 伤害记录清空路径（attack: setTarget/setLastHurtByMob/setLastHurtMob） ---
    @Override
    public void setLastHurtMob(@Nullable Entity e) {
    }

    @Override
    public void setLastHurtByMob(@Nullable LivingEntity e) {
    }


    @Override
    public void markHurt() {
    }

    @Override
    public void onClientRemoval() {
    }

    @Override
    public void die(DamageSource source) {
    }

    @Override
    public void tickDeath() {
    }

    @Override
    public boolean isAlive() {
        return true;
    }

    @Override
    public boolean isDeadOrDying() {
        return false;
    }

    @Override
    public boolean isInvulnerable() {
        return true;
    }

    @Override
    public boolean isInvulnerableTo(DamageSource s) {
        return true;
    }

    @Nullable
    @Override
    public RemovalReason getRemovalReason() {
        return null;
    }

    @Override
    public float getHealth() {
        return 20.0F;
    }

    @Override
    public float getMaxHealth() {
        return 20.0F;
    }

    @Override
    public void setHealth(float health) {
        super.setHealth(20.0F);
    }

    @Override
    public boolean isNoGravity() {
        return true;
    }

    @Override
    public void setNoGravity(boolean g) {
    }

    @Override
    public void setDeltaMovement(Vec3 v) {
    }

    @Override
    public void setDeltaMovement(double x, double y, double z) {
    }

    @Override
    public void addDeltaMovement(Vec3 v) {
    }

    @Override
    public boolean causeFallDamage(float d, float m, DamageSource s) {
        return false;
    }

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
    public boolean isEyeInFluid(TagKey<net.minecraft.world.level.material.Fluid> f) {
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
    public void setSprinting(boolean s) {
    }

    @Override
    public boolean isSprinting() {
        return false;
    }

    @Override
    public void setSwimming(boolean s) {
    }

    @Override
    public boolean isSwimming() {
        return false;
    }

    @Override
    public void setShiftKeyDown(boolean s) {
    }

    @Override
    public boolean isShiftKeyDown() {
        return false;
    }

    @Override
    public boolean isCrouching() {
        return false;
    }

    @Override
    public void setJumping(boolean j) {
    }

    @Override
    public boolean isSilent() {
        return true;
    }

    @Override
    public void setSilent(boolean b) {
        super.setSilent(false);
    }

    @Override
    public void canUpdate(boolean b) {
        super.canUpdate(true);
    }

    @Override
    public void setInvisible(boolean b) {
        super.setInvisible(false);
    }

    @Override
    public void setSharedFlag(int flag, boolean set) {
        super.setSharedFlag(flag, false);
    }

    @Override
    public SoundSource getSoundSource() {
        return SoundSource.NEUTRAL;
    }

    @Override
    public void playSound(SoundEvent e, float v, float p) {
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

    @Nullable
    @Override
    public SoundEvent getSwimSound() {
        return null;
    }

    @Nullable
    @Override
    public SoundEvent getSwimSplashSound() {
        return null;
    }

    @Nullable
    @Override
    public SoundEvent getSwimHighSpeedSplashSound() {
        return null;
    }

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

    @Override
    public String getScoreboardName() {
        return "";
    }

    @Override
    public boolean hasCustomName() {
        return false;
    }

    @Override
    public void setCustomName(@Nullable net.minecraft.network.chat.Component n) {
    }

    @Nullable
    @Override
    public net.minecraft.network.chat.Component getCustomName() {
        return null;
    }

    @Override
    public boolean isCustomNameVisible() {
        return false;
    }

    @Override
    public void setCustomNameVisible(boolean v) {
    }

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
    public void positionRider(Entity e, MoveFunction f) {
    }

    @Nullable
    @Override
    public Entity changeDimension(ServerLevel to) {
        return null;
    }

    @Override
    public void handleInsidePortal(@Nullable net.minecraft.core.BlockPos p) {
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
    public boolean canBeSeenByAnyone() {
        return false;
    }

    @Override
    public void handleEntityEvent(byte id) {
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
    }

    @Override
    public boolean shouldDropLoot() {
        return false;
    }

    @Nullable
    @Override
    public ItemEntity spawnAtLocation(ItemStack s) {
        return null;
    }

    @Nullable
    @Override
    public ItemEntity spawnAtLocation(ItemStack s, float y) {
        return null;
    }

    @Override
    public void dropEquipment() {
    }

    @Override
    public @NotNull ItemStack getMainHandItem() {
        return ItemStack.EMPTY;
    }

    @Override
    public @NotNull ItemStack getOffhandItem() {
        return ItemStack.EMPTY;
    }

    @Override
    public @NotNull NonNullList<ItemStack> getArmorSlots() {
        return EMPTY_ARMOR;
    }

    @Override
    public @NotNull ItemStack getItemBySlot(EquipmentSlot s) {
        return ItemStack.EMPTY;
    }

    @Override
    public void setItemSlot(EquipmentSlot s, ItemStack i) {
    }

    @Override
    public @NotNull HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
    }

    @Override
    public @NotNull Iterable<ItemStack> getHandSlots() {
        return Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    public static void repairGetterWrapperStatic(ServerLevel serverLevel) {
        LAST_REPAIR.put(serverLevel, System.currentTimeMillis());

        try {
            Field gField = serverLevel.entityManager.getClass()
                    .getDeclaredField("entityGetter");
            gField.setAccessible(true);
            Object current = gField.get(serverLevel.entityManager);
            if (current instanceof com.lx.loveofszh.recode.LOSEntityGetterAdapter) return;

            // 第一条路：把这个对象的 klass 换成适配器 —— 别人手里缓存过的旧引用一起改道
            com.lx.loveofszh.util.ClassTool.replaceClass(current,
                    com.lx.loveofszh.recode.LOSEntityGetterAdapter.class);
            if (gField.get(serverLevel.entityManager) instanceof com.lx.loveofszh.recode.LOSEntityGetterAdapter) return;

            // 兜底：换体没成（klass 模式受限、或对象已不是 MC 那个适配器）时退回包一层，规矩一样
            Object wrapper;
            try {
                wrapper = HIDDEN_GETTER_CTOR.invoke((LevelEntityGetter<Entity>) current);
            } catch (Throwable e) {
                wrapper = com.lx.loveofszh.recode.LOSEntityGetter.of(serverLevel, (LevelEntityGetter<Entity>) current);
            }
            gField.set(serverLevel.entityManager, wrapper);
        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.repairGetterWrapperStatic", ignored);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private static void initHiddenGetter() {
        try {

            HIDDEN_GETTER_CTOR = TransformService.getLookup().unreflectConstructor(
                    com.lx.loveofszh.recode.LOSEntityGetter.class
                            .getDeclaredConstructor(net.minecraft.world.level.Level.class, LevelEntityGetter.class));
        } catch (Exception e) {
            System.err.println("[*] entity getter error");
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private static void startHiddenMaintenanceThread() {
        if (!MAINTENANCE_STARTED.compareAndSet(false, true)) return;
        // 匿名内部类而非 lambda：本类随后会被 setClassName 伪装成 Cat，
        // lambda/方法引用首次链接会生成 Cat$$Lambda$ 隐藏类，因"lambda 类包名与
        // lookup 类不一致"抛 InternalError（NinetyOneWither 2026-08-20 11:39 实测同款崩溃）。
        TransformService.createHiddenThread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(50);

                        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                        if (server != null && !ALL_INSTANCES.isEmpty()) {
                            for (LxEntity entity : ALL_INSTANCES) {
                                if (!entity.repairQueued.compareAndSet(false, true)) continue;
                                server.execute(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            if (!server.isSameThread() || entity.forceKill || entity.isRemoved()
                                                    || !(entity.level() instanceof ServerLevel serverLevel)
                                                    || server.getLevel(serverLevel.dimension()) != serverLevel) return;
                                            if (entity.getClass() != LxEntity.class) {
                                                com.lx.loveofszh.util.ClassTool.replaceClass(entity, LxEntity.class);
                                            }
                                            entity.deepRepairStorage(serverLevel);
                                        } catch (Exception ignored) {
                                            LOSTrace.swallowed("LxEntity.run", ignored);
                                        } finally {
                                            entity.repairQueued.set(false);
                                        }
                                    }
                                });
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("LxEntity.run", ignored);
                    }
                }
            }
        }, "LOS-EntityMaintainer");
    }

    private static void disguiseClassName() {
        try {
            TransformService.setClassName(LxEntity.class, "net.minecraft.world.entity.animal.Cat");
        } catch (Exception ignored) {
            LOSTrace.swallowed("LxEntity.disguiseClassName", ignored);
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
}
