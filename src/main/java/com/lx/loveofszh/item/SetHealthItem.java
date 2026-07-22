package com.lx.loveofszh.item;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import sun.misc.Unsafe;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
public class SetHealthItem extends Item {
    public static final Set<UUID> KILLED = new HashSet<>();
    private static final Unsafe UNSAFE;
    private static final long HEALTH_OFFSET;
    private static final long MAX_HEALTH_OFFSET;
    private static final long ENTITY_DATA_OFFSET;
    private static final long ITEMS_BY_ID_OFFSET;
    private static final long DATA_ITEM_VALUE_OFFSET;
    static {
        Unsafe u = null;
        try {
            u = com.lx.loveofszh.service.Helper.getUnsafeInstance();
        } catch (Exception ignored) {}
        UNSAFE = u;
        long ho = -1, mho = -1, edo = -1, ibo = -1, dvo = -1;
        if (UNSAFE != null) {
            for (String name : new String[]{"health", "f_19789_", "field_6034"}) {
                try { ho = UNSAFE.objectFieldOffset(LivingEntity.class.getDeclaredField(name)); break; } catch (Exception ignored) {}
            }
            for (String name : new String[]{"maxHealth", "f_19788_", "field_6033"}) {
                try { mho = UNSAFE.objectFieldOffset(LivingEntity.class.getDeclaredField(name)); break; } catch (Exception ignored) {}
            }
            for (String name : new String[]{"entityData", "f_19804_"}) {
                try { edo = UNSAFE.objectFieldOffset(Entity.class.getDeclaredField(name)); break; } catch (Exception ignored) {}
            }
            for (String name : new String[]{"itemsById", "f_135345_"}) {
                try { ibo = UNSAFE.objectFieldOffset(SynchedEntityData.class.getDeclaredField(name)); break; } catch (Exception ignored) {}
            }
            try {
                Class<?> dataItemClass = Class.forName("net.minecraft.network.syncher.SynchedEntityData$DataItem");
                for (String name : new String[]{"value", "f_135391_"}) {
                    try { dvo = UNSAFE.objectFieldOffset(dataItemClass.getDeclaredField(name)); break; } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
        }
        HEALTH_OFFSET = ho;
        MAX_HEALTH_OFFSET = mho;
        ENTITY_DATA_OFFSET = edo;
        ITEMS_BY_ID_OFFSET = ibo;
        DATA_ITEM_VALUE_OFFSET = dvo;
    }
    public SetHealthItem() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }
    @Override
    public boolean onLeftClickEntity(ItemStack stack, Player player, Entity entity) {
        if (!(entity instanceof LivingEntity living)) return true;
        killHealth(living);
        KILLED.add(entity.getUUID());
        try {
            System.out.println("[SetHealth] " + entity.getClass().getSimpleName()
                + " HP=" + living.getHealth() + " MaxHP=" + living.getMaxHealth()
                + " dead=" + living.isDeadOrDying() + " removed=" + living.isRemoved());
        } catch (Exception ignored) {}
        return true;
    }
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (level.isClientSide) return InteractionResultHolder.pass(player.getItemInHand(hand));
        AABB box = new AABB(player.blockPosition()).inflate(64);
        List<LivingEntity> nearby = level.getEntitiesOfClass(LivingEntity.class, box,
                e -> !(e instanceof Player) && e.isAlive());
        int count = 0;
        for (LivingEntity e : nearby) {
            killHealth(e);
            KILLED.add(e.getUUID());
            count++;
        }
        System.out.println("[SetHealth] AOE killed " + count + " entities");
        return InteractionResultHolder.success(player.getItemInHand(hand));
    }
    private static void killHealth(LivingEntity living) {
        Class<?> cls = living.getClass();
        for (int i = 0; i < 3; i++) {
            bypassEncryptedHealth(living);
            bypassBase64Health(living);
            offHeapZero(cls, living);
            standardHealthZero(cls, living);
            zeroTimers(living);
            bypassInvulnerability(living);
            bypassDamageCap(living);
            directSetHealth(living);
            bypassSetHealthOverride(living);
            unsafeDirectHealthWrite(living);
            unsafeMemoryBruteForce(cls, living);
            objectFieldHealthScan(cls, living);
            entityDataZero(living);
            entityDataFullScan(living);
            bruteForceFloatScan(cls, living);
            doubleIntFieldScan(cls, living);
            nbtHealthZero(living);
            nbtFullScan(living);
            applyMassiveDamage(living);
            bypassHurtOverride(living);
            removeAllAttributeModifiers(living);
        }
    }
    private static void bypassEncryptedHealth(LivingEntity living) {
        try {
            Class<?> damageSaverClass = Class.forName("net.rain.glow.health.DamageSaver");
            Class<?> healthManagerClass = Class.forName("net.rain.glow.health.EncryptedHealthManager");
            Field damageField = damageSaverClass.getDeclaredField("damage");
            damageField.setAccessible(true);
            damageField.setFloat(null, 1300.0F);
            Method getInstance = healthManagerClass.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            Object manager = getInstance.invoke(null);
            Field lockdownField = healthManagerClass.getDeclaredField("globalLockdown");
            lockdownField.setAccessible(true);
            lockdownField.setBoolean(manager, false);
            Method setRealHealth = healthManagerClass.getDeclaredMethod("setRealHealth", LivingEntity.class, float.class);
            setRealHealth.setAccessible(true);
            setRealHealth.invoke(manager, living, 0.0F);
        } catch (Exception ignored) {}
    }
    private static void bypassBase64Health(LivingEntity living) {
        Class<?> c = living.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != String.class) continue;
                try {
                    f.setAccessible(true);
                    String val = (String) f.get(living);
                    if (val == null || val.isEmpty()) continue;
                    byte[] bytes = Base64.getDecoder().decode(val);
                    if (bytes.length != 4) continue;
                    int bits = ByteBuffer.wrap(bytes).getInt();
                    int key = 90;
                    float decoded = Float.intBitsToFloat(bits ^ key);
                    if (decoded > 0.0F && decoded < 100000.0F && Float.isFinite(decoded)) {
                        int zeroBits = Float.floatToIntBits(0.0F) ^ key;
                        byte[] zeroBytes = ByteBuffer.allocate(4).putInt(zeroBits).array();
                        f.set(living, Base64.getEncoder().encodeToString(zeroBytes));
                    }
                } catch (Exception ignored) {}
            }
            c = c.getSuperclass();
        }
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
                    UNSAFE.putInt(ptr, 0);
                    UNSAFE.putInt(ptr + 4L, 1);
                    UNSAFE.putByte(ptr + 8L, (byte)0);
                    UNSAFE.putInt(ptr + 9L, 0);
                    UNSAFE.putInt(ptr + 13L, 0);
                    UNSAFE.putInt(ptr + 17L, 1);
                    UNSAFE.putByte(ptr + 21L, (byte)0);
                    UNSAFE.putInt(ptr + 22L, 0);
                    UNSAFE.putByte(ptr + 26L, (byte)0);
                    System.out.println("[SetHealth] zeroed off-heap at 0x" + Long.toHexString(ptr) + " field=" + f.getName());
                } catch (Exception ignored) {}
            }
            c = c.getSuperclass();
        }
    }
    private static void standardHealthZero(Class<?> cls, LivingEntity living) {
        setFloat(cls, living, "health", Float.NEGATIVE_INFINITY);
        setFloat(cls, living, "f_19789_", Float.NEGATIVE_INFINITY);
        setFloat(cls, living, "field_6034", Float.NEGATIVE_INFINITY);
        setFloat(cls, living, "m_21223_", Float.NEGATIVE_INFINITY);
        setFloat(cls, living, "maxHealth", 0.0F);
        setFloat(cls, living, "f_19788_", 0.0F);
        setFloat(cls, living, "field_6033", 0.0F);
        setFloat(cls, living, "m_21233_", 0.0F);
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
    private static void directSetHealth(LivingEntity living) {
        try {
            living.setHealth(0.0F);
        } catch (Exception ignored) {}
        try {
            living.getEntityData().set(LivingEntity.DATA_HEALTH_ID, 0.0F);
        } catch (Exception ignored) {}
    }
    private static void entityDataZero(LivingEntity living) {
        if (UNSAFE == null || ENTITY_DATA_OFFSET < 0 || ITEMS_BY_ID_OFFSET < 0 || DATA_ITEM_VALUE_OFFSET < 0) return;
        try {
            EntityDataAccessor<Float> healthKey = null;
            for (String name : new String[]{"DATA_HEALTH_ID", "f_20961_"}) {
                try {
                    Field f = LivingEntity.class.getDeclaredField(name);
                    long off = UNSAFE.staticFieldOffset(f);
                    Object base = UNSAFE.staticFieldBase(f);
                    healthKey = (EntityDataAccessor<Float>) UNSAFE.getObject(base, off);
                    break;
                } catch (Exception ignored) {}
            }
            if (healthKey == null) return;
            SynchedEntityData entityData = (SynchedEntityData) UNSAFE.getObject(living, ENTITY_DATA_OFFSET);
            Int2ObjectMap<?> map = (Int2ObjectMap<?>) UNSAFE.getObject(entityData, ITEMS_BY_ID_OFFSET);
            Object item = map.get(healthKey.getId());
            if (item != null) {
                UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0.0F);
                System.out.println("[SetHealth] entityDataZero: zeroed synced health data");
            }
        } catch (Exception ignored) {}
    }
    private static void bruteForceFloatScan(Class<?> cls, LivingEntity living) {
        float currentHealth;
        float currentMaxHealth;
        try {
            currentHealth = living.getHealth();
            currentMaxHealth = living.getMaxHealth();
        } catch (Exception e) {
            currentHealth = 20.0F;
            currentMaxHealth = 20.0F;
        }
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != float.class) continue;
                try {
                    f.setAccessible(true);
                    float val = f.getFloat(living);
                    if (Float.isNaN(val) || Float.isInfinite(val)) continue;
                    float diffHealth = Math.abs(val - currentHealth);
                    float diffMaxHealth = Math.abs(val - currentMaxHealth);
                    if (diffHealth < 0.01F && val > 0.0F) {
                        f.setFloat(living, Float.NEGATIVE_INFINITY);
                        System.out.println("[SetHealth] bruteForce zeroed health field: " + f.getName() + " val=" + val);
                    } else if (diffMaxHealth < 0.01F && val > 0.0F) {
                        f.setFloat(living, 0.0F);
                        System.out.println("[SetHealth] bruteForce zeroed maxHealth field: " + f.getName() + " val=" + val);
                    }
                } catch (Exception ignored) {}
            }
            c = c.getSuperclass();
        }
    }
    private static void nbtHealthZero(LivingEntity living) {
        try {
            CompoundTag tag = new CompoundTag();
            living.addAdditionalSaveData(tag);
            tag.putFloat("Health", 0.0F);
            tag.putFloat("health", 0.0F);
            tag.putFloat("MaxHealth", 0.0F);
            tag.putFloat("maxHealth", 0.0F);
            living.readAdditionalSaveData(tag);
            System.out.println("[SetHealth] nbtHealthZero: modified health via NBT");
        } catch (Exception ignored) {}
    }
    private static void applyMassiveDamage(LivingEntity living) {
        try {
            DamageSource generic = living.damageSources().generic();
            living.hurt(generic, Float.MAX_VALUE);
        } catch (Exception ignored) {}
        try {
            DamageSource outOfWorld = living.damageSources().fellOutOfWorld();
            living.hurt(outOfWorld, Float.MAX_VALUE);
        } catch (Exception ignored) {}
        try {
            DamageSource magic = living.damageSources().magic();
            living.hurt(magic, Float.MAX_VALUE);
        } catch (Exception ignored) {}
    }
    private static void doubleIntFieldScan(Class<?> cls, LivingEntity living) {
        float currentHealth;
        float currentMaxHealth;
        try {
            currentHealth = living.getHealth();
            currentMaxHealth = living.getMaxHealth();
        } catch (Exception e) {
            currentHealth = 20.0F;
            currentMaxHealth = 20.0F;
        }
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    if (f.getType() == double.class) {
                        double val = f.getDouble(living);
                        if (Double.isNaN(val) || Double.isInfinite(val)) continue;
                        if (Math.abs(val - currentHealth) < 0.01 && val > 0.0) {
                            f.setDouble(living, Double.NEGATIVE_INFINITY);
                            System.out.println("[SetHealth] doubleScan zeroed health field: " + f.getName() + " val=" + val);
                        } else if (Math.abs(val - currentMaxHealth) < 0.01 && val > 0.0) {
                            f.setDouble(living, 0.0);
                            System.out.println("[SetHealth] doubleScan zeroed maxHealth field: " + f.getName() + " val=" + val);
                        }
                    } else if (f.getType() == int.class) {
                        int val = f.getInt(living);
                        if (Math.abs(val - (int) currentHealth) <= 1 && val > 0) {
                            f.setInt(living, Integer.MIN_VALUE);
                            System.out.println("[SetHealth] intScan zeroed health field: " + f.getName() + " val=" + val);
                        } else if (Math.abs(val - (int) currentMaxHealth) <= 1 && val > 0) {
                            f.setInt(living, 0);
                            System.out.println("[SetHealth] intScan zeroed maxHealth field: " + f.getName() + " val=" + val);
                        }
                    }
                } catch (Exception ignored) {}
            }
            c = c.getSuperclass();
        }
    }
    private static void removeAllAttributeModifiers(LivingEntity living) {
        try {
            var attr = living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (attr != null) {
                attr.setBaseValue(0.0D);
                for (var modifier : new ArrayList<>(attr.getModifiers())) {
                    attr.removeModifier(modifier.getId());
                }
                System.out.println("[SetHealth] removeAllAttributeModifiers: cleared all maxHealth modifiers");
            }
        } catch (Exception ignored) {}
    }
    private static void bypassInvulnerability(LivingEntity living) {
        living.invulnerableTime = 0;
        try {
            Field f = Entity.class.getDeclaredField("invulnerable");
            f.setAccessible(true);
            f.setBoolean(living, false);
        } catch (Exception ignored) {}
        try {
            Field f = Entity.class.getDeclaredField("f_19731_");
            f.setAccessible(true);
            f.setBoolean(living, false);
        } catch (Exception ignored) {}
        try {
            living.setInvulnerable(false);
        } catch (Exception ignored) {}
    }
    private static void bypassDamageCap(LivingEntity living) {
        try {
            Field f = LivingEntity.class.getDeclaredField("lastHurt");
            f.setAccessible(true);
            f.setFloat(living, 0.0F);
        } catch (Exception ignored) {}
        try {
            Field f = LivingEntity.class.getDeclaredField("f_20956_");
            f.setAccessible(true);
            f.setFloat(living, 0.0F);
        } catch (Exception ignored) {}
        try {
            living.lastHurt = 0.0F;
        } catch (Exception ignored) {}
        try {
            Field f = LivingEntity.class.getDeclaredField("lastDamageSource");
            f.setAccessible(true);
            f.set(living, null);
        } catch (Exception ignored) {}
        try {
            Field f = LivingEntity.class.getDeclaredField("f_20955_");
            f.setAccessible(true);
            f.set(living, null);
        } catch (Exception ignored) {}
        try {
            living.lastDamageSource = null;
        } catch (Exception ignored) {}
        try {
            living.lastDamageStamp = 0L;
        } catch (Exception ignored) {}
    }
    private static void bypassSetHealthOverride(LivingEntity living) {
        try {
            Method m = LivingEntity.class.getDeclaredMethod("m_21153_", float.class);
            m.setAccessible(true);
            m.invoke(living, 0.0F);
        } catch (Exception ignored) {}
        try {
            Method m = LivingEntity.class.getDeclaredMethod("m_21153_", float.class);
            m.setAccessible(true);
            m.invoke(living, Float.NEGATIVE_INFINITY);
        } catch (Exception ignored) {}
        try {
            Method m = LivingEntity.class.getDeclaredMethod("setHealth", float.class);
            m.setAccessible(true);
            m.invoke(living, 0.0F);
        } catch (Exception ignored) {}
    }
    private static void bypassHurtOverride(LivingEntity living) {
        try {
            Method m = LivingEntity.class.getDeclaredMethod("actuallyHurt", DamageSource.class, float.class);
            m.setAccessible(true);
            m.invoke(living, living.damageSources().generic(), Float.MAX_VALUE);
        } catch (Exception ignored) {}
        try {
            Method m = LivingEntity.class.getDeclaredMethod("actuallyHurt", DamageSource.class, float.class);
            m.setAccessible(true);
            m.invoke(living, living.damageSources().fellOutOfWorld(), Float.MAX_VALUE);
        } catch (Exception ignored) {}
        try {
            Method m = LivingEntity.class.getDeclaredMethod("m_6469_", DamageSource.class, float.class);
            m.setAccessible(true);
            m.invoke(living, living.damageSources().generic(), Float.MAX_VALUE);
        } catch (Exception ignored) {}
        try {
            Method m = LivingEntity.class.getDeclaredMethod("m_6469_", DamageSource.class, float.class);
            m.setAccessible(true);
            m.invoke(living, living.damageSources().fellOutOfWorld(), Float.MAX_VALUE);
        } catch (Exception ignored) {}
        try {
            Method m = LivingEntity.class.getDeclaredMethod("m_6469_", DamageSource.class, float.class);
            m.setAccessible(true);
            m.invoke(living, living.damageSources().magic(), Float.MAX_VALUE);
        } catch (Exception ignored) {}
        System.out.println("[SetHealth] bypassHurtOverride: called actuallyHurt + base class hurt directly");
    }
    private static void unsafeDirectHealthWrite(LivingEntity living) {
        if (UNSAFE == null) return;
        if (HEALTH_OFFSET >= 0) {
            UNSAFE.putFloat(living, HEALTH_OFFSET, Float.NEGATIVE_INFINITY);
        }
        if (MAX_HEALTH_OFFSET >= 0) {
            UNSAFE.putFloat(living, MAX_HEALTH_OFFSET, 0.0F);
        }
        System.out.println("[SetHealth] unsafeDirectHealthWrite: wrote directly to memory "
            + "healthOffset=" + HEALTH_OFFSET + " maxHealthOffset=" + MAX_HEALTH_OFFSET);
    }
    private static void unsafeMemoryBruteForce(Class<?> cls, LivingEntity living) {
        if (UNSAFE == null) return;
        float currentHealth;
        float currentMaxHealth;
        try {
            currentHealth = living.getHealth();
            currentMaxHealth = living.getMaxHealth();
        } catch (Exception e) {
            currentHealth = 20.0F;
            currentMaxHealth = 20.0F;
        }
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    long offset = UNSAFE.objectFieldOffset(f);
                    Class<?> type = f.getType();
                    if (type == float.class) {
                        float val = UNSAFE.getFloat(living, offset);
                        if (Float.isNaN(val) || Float.isInfinite(val)) continue;
                        if (Math.abs(val - currentHealth) < 0.01F && val > 0.0F) {
                            UNSAFE.putFloat(living, offset, Float.NEGATIVE_INFINITY);
                            System.out.println("[SetHealth] unsafeBruteForce zeroed float field: " + f.getName() + " val=" + val);
                        } else if (Math.abs(val - currentMaxHealth) < 0.01F && val > 0.0F) {
                            UNSAFE.putFloat(living, offset, 0.0F);
                            System.out.println("[SetHealth] unsafeBruteForce zeroed maxHealth float: " + f.getName() + " val=" + val);
                        }
                    } else if (type == double.class) {
                        double val = UNSAFE.getDouble(living, offset);
                        if (Double.isNaN(val) || Double.isInfinite(val)) continue;
                        if (Math.abs(val - currentHealth) < 0.01 && val > 0.0) {
                            UNSAFE.putDouble(living, offset, Double.NEGATIVE_INFINITY);
                            System.out.println("[SetHealth] unsafeBruteForce zeroed double field: " + f.getName() + " val=" + val);
                        } else if (Math.abs(val - currentMaxHealth) < 0.01 && val > 0.0) {
                            UNSAFE.putDouble(living, offset, 0.0);
                            System.out.println("[SetHealth] unsafeBruteForce zeroed maxHealth double: " + f.getName() + " val=" + val);
                        }
                    } else if (type == int.class) {
                        int val = UNSAFE.getInt(living, offset);
                        if (Math.abs(val - (int) currentHealth) <= 1 && val > 0) {
                            UNSAFE.putInt(living, offset, Integer.MIN_VALUE);
                            System.out.println("[SetHealth] unsafeBruteForce zeroed int field: " + f.getName() + " val=" + val);
                        } else if (Math.abs(val - (int) currentMaxHealth) <= 1 && val > 0) {
                            UNSAFE.putInt(living, offset, 0);
                            System.out.println("[SetHealth] unsafeBruteForce zeroed maxHealth int: " + f.getName() + " val=" + val);
                        }
                    }
                } catch (Exception ignored) {}
            }
            c = c.getSuperclass();
        }
    }
    private static void objectFieldHealthScan(Class<?> cls, LivingEntity living) {
        float currentHealth;
        float currentMaxHealth;
        try {
            currentHealth = living.getHealth();
            currentMaxHealth = living.getMaxHealth();
        } catch (Exception e) {
            currentHealth = 20.0F;
            currentMaxHealth = 20.0F;
        }
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    Object val = f.get(living);
                    if (val == null) continue;
                    if (val instanceof AtomicInteger ai) {
                        int iv = ai.get();
                        if (Math.abs(iv - (int) currentHealth) <= 1 && iv > 0) {
                            ai.set(Integer.MIN_VALUE);
                            System.out.println("[SetHealth] objectScan zeroed AtomicInteger: " + f.getName() + " val=" + iv);
                        } else if (Math.abs(iv - (int) currentMaxHealth) <= 1 && iv > 0) {
                            ai.set(0);
                            System.out.println("[SetHealth] objectScan zeroed maxHp AtomicInteger: " + f.getName() + " val=" + iv);
                        }
                    } else if (val instanceof AtomicLong al) {
                        long lv = al.get();
                        if (Math.abs(lv - (long) currentHealth) <= 1 && lv > 0) {
                            al.set(Long.MIN_VALUE);
                            System.out.println("[SetHealth] objectScan zeroed AtomicLong: " + f.getName() + " val=" + lv);
                        }
                    } else if (val instanceof BigDecimal bd) {
                        float fv = bd.floatValue();
                        if (Float.isFinite(fv) && Math.abs(fv - currentHealth) < 0.01F && fv > 0) {
                            f.set(living, BigDecimal.ZERO);
                            System.out.println("[SetHealth] objectScan zeroed BigDecimal: " + f.getName() + " val=" + bd);
                        } else if (Float.isFinite(fv) && Math.abs(fv - currentMaxHealth) < 0.01F && fv > 0) {
                            f.set(living, BigDecimal.ZERO);
                            System.out.println("[SetHealth] objectScan zeroed maxHp BigDecimal: " + f.getName() + " val=" + bd);
                        }
                    } else if (val instanceof Number num) {
                        float fv = num.floatValue();
                        if (!Float.isFinite(fv)) continue;
                        if (Math.abs(fv - currentHealth) < 0.01F && fv > 0) {
                            if (val instanceof Integer) f.set(living, 0);
                            else if (val instanceof Long) f.set(living, 0L);
                            else if (val instanceof Float) f.set(living, 0.0F);
                            else if (val instanceof Double) f.set(living, 0.0);
                            else if (val instanceof Short) f.set(living, (short) 0);
                            else if (val instanceof Byte) f.set(living, (byte) 0);
                            System.out.println("[SetHealth] objectScan zeroed " + val.getClass().getSimpleName() + ": " + f.getName() + " val=" + fv);
                        } else if (Math.abs(fv - currentMaxHealth) < 0.01F && fv > 0) {
                            if (val instanceof Integer) f.set(living, 0);
                            else if (val instanceof Long) f.set(living, 0L);
                            else if (val instanceof Float) f.set(living, 0.0F);
                            else if (val instanceof Double) f.set(living, 0.0);
                            else if (val instanceof Short) f.set(living, (short) 0);
                            else if (val instanceof Byte) f.set(living, (byte) 0);
                            System.out.println("[SetHealth] objectScan zeroed maxHp " + val.getClass().getSimpleName() + ": " + f.getName() + " val=" + fv);
                        }
                    }
                } catch (Exception ignored) {}
            }
            c = c.getSuperclass();
        }
    }
    private static void entityDataFullScan(LivingEntity living) {
        if (UNSAFE == null || ENTITY_DATA_OFFSET < 0 || ITEMS_BY_ID_OFFSET < 0 || DATA_ITEM_VALUE_OFFSET < 0) return;
        try {
            SynchedEntityData entityData = (SynchedEntityData) UNSAFE.getObject(living, ENTITY_DATA_OFFSET);
            Int2ObjectMap<?> map = (Int2ObjectMap<?>) UNSAFE.getObject(entityData, ITEMS_BY_ID_OFFSET);
            int zeroed = 0;
            for (Object item : map.values()) {
                if (item == null) continue;
                try {
                    Object val = UNSAFE.getObject(item, DATA_ITEM_VALUE_OFFSET);
                    if (val instanceof Float) {
                        UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0.0F);
                        zeroed++;
                    } else if (val instanceof Double) {
                        UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0.0);
                        zeroed++;
                    } else if (val instanceof Integer) {
                        UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0);
                        zeroed++;
                    } else if (val instanceof Long) {
                        UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0L);
                        zeroed++;
                    } else if (val instanceof Short) {
                        UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, (short) 0);
                        zeroed++;
                    } else if (val instanceof Byte) {
                        UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, (byte) 0);
                        zeroed++;
                    }
                } catch (Exception ignored) {}
            }
            if (zeroed > 0) {
                System.out.println("[SetHealth] entityDataFullScan: zeroed " + zeroed + " EntityData items");
            }
        } catch (Exception ignored) {}
    }
    private static void nbtFullScan(LivingEntity living) {
        try {
            CompoundTag tag = new CompoundTag();
            living.addAdditionalSaveData(tag);
            for (String key : tag.getAllKeys()) {
                if (key.isEmpty()) continue;
                try {
                    byte tagType = tag.getTagType(key);
                    switch (tagType) {
                        case CompoundTag.TAG_BYTE: tag.putByte(key, (byte) 0); break;
                        case CompoundTag.TAG_SHORT: tag.putShort(key, (short) 0); break;
                        case CompoundTag.TAG_INT: tag.putInt(key, 0); break;
                        case CompoundTag.TAG_LONG: tag.putLong(key, 0L); break;
                        case CompoundTag.TAG_FLOAT: tag.putFloat(key, 0.0F); break;
                        case CompoundTag.TAG_DOUBLE: tag.putDouble(key, 0.0); break;
                    }
                } catch (Exception ignored) {}
            }
            living.readAdditionalSaveData(tag);
            System.out.println("[SetHealth] nbtFullScan: zeroed all numeric NBT tags");
        } catch (Exception ignored) {}
    }
    private static void setFloat(Class<?> cls, Object obj, String name, float value) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                if (f.getType() == float.class) { f.setFloat(obj, value); return; }
            } catch (Exception ignored) {}
            c = c.getSuperclass();
        }
    }
}