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
        return InteractionResultHolder.success(player.getItemInHand(hand));
    }
    private static void killHealth(LivingEntity living) {
        Class<?> cls = living.getClass();
        disableTrustedAccess(living);
        try {
            forgeEncryptedHealthDeathState(living);
        } catch (Throwable t) {
        }
        try {
            boolean alive = living.isAlive();
            if (!alive) {
                return;
            }
        } catch (Throwable ignored) {}
        reverseHealthFieldAttack(living);
        staticMapHealthRandomize(living);
        for (int i = 0; i < 3; i++) {
            customHealthFieldScan(living);
            entityDataStringDecryptScan(living);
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
        try {
            forgeEncryptedHealthDeathState(living);
        } catch (Throwable t) {
        }
    }
    private static void customHealthFieldScan(LivingEntity living) {
        float currentHealth;
        try {
            currentHealth = living.getHealth();
        } catch (Exception e) {
            return;
        }
        if (!Float.isFinite(currentHealth) || currentHealth <= 0.0F) return;
        Class<?> c = living.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object fieldVal = f.get(living);
                    if (fieldVal == null) continue;
                    Set<Class<?>> ifaces = new HashSet<>();
                    collectInterfaces(fieldVal.getClass(), ifaces);
                    for (Class<?> iface : ifaces) {
                        Method getter = null;
                        for (Method m : iface.getDeclaredMethods()) {
                            if (m.getParameterCount() != 0 && !m.isVarArgs()) continue;
                            if (m.getReturnType() == void.class) continue;
                            try {
                                m.setAccessible(true);
                                Object result = m.invoke(fieldVal);
                                if (result instanceof Number num) {
                                    float fv = num.floatValue();
                                    if (Float.isFinite(fv) && fv > 0.0F && Math.abs(fv - currentHealth) < 0.01F) {
                                        getter = m;
                                        break;
                                    }
                                }
                            } catch (Exception ignored) {}
                        }
                        if (getter == null) continue;
                        for (Method m2 : iface.getDeclaredMethods()) {
                            if (m2.getParameterCount() != 1) continue;
                            try {
                                m2.setAccessible(true);
                                if (m2.isVarArgs()) {
                                    m2.invoke(fieldVal, new Object[]{new Object[]{0.0F}});
                                } else {
                                    Class<?> paramType = m2.getParameterTypes()[0];
                                    if (paramType == float.class || paramType == Float.class) {
                                        m2.invoke(fieldVal, 0.0F);
                                    } else if (paramType == Object.class || paramType == Number.class) {
                                        m2.invoke(fieldVal, Float.valueOf(0.0F));
                                    } else if (paramType == int.class || paramType == Integer.class) {
                                        m2.invoke(fieldVal, 0);
                                    } else if (paramType == double.class || paramType == Double.class) {
                                        m2.invoke(fieldVal, 0.0);
                                    } else {
                                        continue;
                                    }
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                } catch (Exception ignored) {}
            }
            c = c.getSuperclass();
        }
    }
    private static void collectInterfaces(Class<?> cls, Set<Class<?>> out) {
        while (cls != null && cls != Object.class) {
            for (Class<?> iface : cls.getInterfaces()) {
                if (out.add(iface)) {
                    collectInterfaces(iface, out);
                }
            }
            cls = cls.getSuperclass();
        }
    }
    private static void entityDataStringDecryptScan(LivingEntity living) {
        if (UNSAFE == null || ENTITY_DATA_OFFSET < 0 || ITEMS_BY_ID_OFFSET < 0 || DATA_ITEM_VALUE_OFFSET < 0) return;
        float currentHealth;
        try {
            currentHealth = living.getHealth();
        } catch (Exception e) {
            return;
        }
        if (!Float.isFinite(currentHealth) || currentHealth <= 0.0F) return;
        try {
            SynchedEntityData entityData = (SynchedEntityData) UNSAFE.getObject(living, ENTITY_DATA_OFFSET);
            Int2ObjectMap<?> map = (Int2ObjectMap<?>) UNSAFE.getObject(entityData, ITEMS_BY_ID_OFFSET);
            int[] xorKeys = {0x114514, 0x917813, 0xF917813F, 90, 0xDEADBEEF, 0xCAFEBABE, 0x12345678};
            int[] rotateBits = {0, 7, 13, 16, 17, 23, 31};
            for (Object item : map.values()) {
                if (item == null) continue;
                try {
                    Object val = UNSAFE.getObject(item, DATA_ITEM_VALUE_OFFSET);
                    if (!(val instanceof String s)) continue;
                    String payload = s;
                    String prefix = "";
                    int eqIdx = s.indexOf('=');
                    if (eqIdx >= 0 && eqIdx < 16) {
                        prefix = s.substring(0, eqIdx + 1);
                        payload = s.substring(eqIdx + 1);
                    }
                    byte[] data;
                    try {
                        data = Base64.getDecoder().decode(payload);
                    } catch (Exception e) {
                        try {
                            data = Base64.getUrlDecoder().decode(payload);
                        } catch (Exception e2) {
                            continue;
                        }
                    }
                    if (data.length != 4) continue;
                    int bits = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16) | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
                    for (int k1 : xorKeys) {
                        for (int rot : rotateBits) {
                            int raw2 = Integer.rotateRight(bits, rot) ^ k1;
                            float f2 = Float.intBitsToFloat(raw2);
                            if (Float.isFinite(f2) && f2 > 0.0F && Math.abs(f2 - currentHealth) < 0.01F) {
                                int encBits = Integer.rotateLeft(k1, rot);
                                writeEncryptedEntityData(item, encBits, prefix);
                                return;
                            }
                            for (int k2 : xorKeys) {
                                int raw1 = Integer.rotateRight(bits ^ k2, rot) ^ k1;
                                float f1 = Float.intBitsToFloat(raw1);
                                if (Float.isFinite(f1) && f1 > 0.0F && Math.abs(f1 - currentHealth) < 0.01F) {
                                    int encBits = Integer.rotateLeft(k1, rot) ^ k2;
                                    writeEncryptedEntityData(item, encBits, prefix);
                                    return;
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }
    private static void writeEncryptedEntityData(Object item, int encBits, String prefix) {
        byte[] enc = new byte[]{(byte) (encBits >> 24), (byte) (encBits >> 16), (byte) (encBits >> 8), (byte) encBits};
        String encStr = prefix + Base64.getEncoder().encodeToString(enc);
        UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, encStr);
    }
    @SuppressWarnings("unchecked")
    private static void staticMapHealthRandomize(LivingEntity living) {
        UUID uuid = living.getUUID();
        java.util.Random rng = new java.util.Random();
        List<Field> mapFields = new ArrayList<>();
        Class<?> c = living.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                int mod = f.getModifiers();
                if (!java.lang.reflect.Modifier.isStatic(mod)) continue;
                if (Map.class.isAssignableFrom(f.getType())) {
                    mapFields.add(f);
                }
            }
            c = c.getSuperclass();
        }
        for (int attempt = 0; attempt < 30; attempt++) {
            for (Field f : mapFields) {
                try {
                    f.setAccessible(true);
                    Object obj = f.get(null);
                    if (!(obj instanceof Map)) continue;
                    Map<Object, Object> map = (Map<Object, Object>) obj;
                    Object val = map.get(uuid);
                    if (!(val instanceof byte[])) continue;
                    byte[] bytes = (byte[]) val;
                    if (bytes.length != 32) continue;
                    byte[] random = generateFrequencySafeBytes(rng, 32);
                    map.put(uuid, random);
                } catch (Exception ignored) {}
            }
            try {
                if (living.getHealth() <= 0.0F) return;
            } catch (Exception ignored) {}
            try {
                if (living.isDeadOrDying()) return;
            } catch (Exception ignored) {}
            try { living.setHealth(0.0F); } catch (Exception ignored) {}
            try {
                if (living.getHealth() <= 0.0F) return;
            } catch (Exception ignored) {}
        }
    }
    private static byte[] generateFrequencySafeBytes(java.util.Random rng, int len) {
        byte[] result = new byte[len];
        int[] count = new int[256];
        for (int i = 0; i < len; i++) {
            int b;
            do {
                b = rng.nextInt(256);
            } while (count[b] >= 3);
            count[b]++;
            result[i] = (byte) b;
        }
        return result;
    }
    @SuppressWarnings("unchecked")
    private static void reverseHealthFieldAttack(LivingEntity living) {
        Class<?> cls = living.getClass();
        float nan = Float.NaN;
        if (UNSAFE != null && HEALTH_OFFSET >= 0) {
            try { UNSAFE.putFloat(living, HEALTH_OFFSET, nan); } catch (Exception ignored) {}
        }
        try {
            java.lang.reflect.Field dhField = LivingEntity.class.getDeclaredField("DATA_HEALTH_ID");
            dhField.setAccessible(true);
            EntityDataAccessor<Float> accessor = (EntityDataAccessor<Float>) dhField.get(null);
            living.entityData.set(accessor, nan);
        } catch (Exception ignored) {}
        if (UNSAFE != null && MAX_HEALTH_OFFSET >= 0) {
            try { UNSAFE.putFloat(living, MAX_HEALTH_OFFSET, nan); } catch (Exception ignored) {}
        }
        Set<Field> staticMapFields = new HashSet<>();
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    int mod = f.getModifiers();
                    if (java.lang.reflect.Modifier.isStatic(mod) && Map.class.isAssignableFrom(f.getType())) {
                        staticMapFields.add(f);
                    }
                }
            } catch (Exception ignored) {}
            c = c.getSuperclass();
        }
        try {
            Class<?> mmClass = null;
            for (java.lang.reflect.Method m : cls.getMethods()) {
                if (m.getName().startsWith("_") && m.getParameterCount() == 1 && m.getReturnType() == float.class) {
                    Class<?> owner = m.getDeclaringClass();
                    for (Field f : owner.getDeclaredFields()) {
                        int mod = f.getModifiers();
                        if (java.lang.reflect.Modifier.isStatic(mod) && Map.class.isAssignableFrom(f.getType())) {
                            staticMapFields.add(f);
                        }
                    }
                    mmClass = owner;
                    break;
                }
            }
            for (String candidate : new String[]{
                    "seraphina.astralrail_cube.util.entity.MonsterManager",
                    "plz.lizi.supersteve.api.SSUtil"
            }) {
                try {
                    Class<?> kc = Class.forName(candidate);
                    for (Field f : kc.getDeclaredFields()) {
                        int mod = f.getModifiers();
                        if (java.lang.reflect.Modifier.isStatic(mod) && Map.class.isAssignableFrom(f.getType())) {
                            staticMapFields.add(f);
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (mmClass != null) {
                for (Field f : mmClass.getDeclaredFields()) {
                    int mod = f.getModifiers();
                    if (java.lang.reflect.Modifier.isStatic(mod) && Map.class.isAssignableFrom(f.getType())) {
                        staticMapFields.add(f);
                    }
                }
            }
        } catch (Exception ignored) {}
        for (Field mf : staticMapFields) {
            try {
                mf.setAccessible(true);
                Object mapObj = mf.get(null);
                if (!(mapObj instanceof Map)) continue;
                Map<Object, Object> map = (Map<Object, Object>) mapObj;
                Object targetKey = null;
                for (Object k : map.keySet()) {
                    if (k == living) { targetKey = k; break; }
                }
                if (targetKey == null) continue;
                Object state = map.get(targetKey);
                if (state == null) continue;
                for (Field sf : state.getClass().getDeclaredFields()) {
                    if (sf.getType() == int.class && sf.getName().toLowerCase().contains("bit")) {
                        sf.setAccessible(true);
                        sf.setInt(state, 0);
                    }
                    if (sf.getType() == int.class) {
                        sf.setAccessible(true);
                        sf.setInt(state, 0);
                    }
                }
                map.remove(targetKey);
            } catch (Exception ignored) {}
        }
        c = cls;
        while (c != null && c != Object.class) {
            try {
                for (Field f : c.getDeclaredFields()) {
                    int mod = f.getModifiers();
                    if (!java.lang.reflect.Modifier.isStatic(mod)) continue;
                    if (f.getType() != EntityDataAccessor.class) continue;
                    try {
                        f.setAccessible(true);
                        Object accessor = f.get(null);
                        if (accessor == null) continue;
                        corruptEntityDataByType(living.entityData, accessor);
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
            c = c.getSuperclass();
        }
    }
    @SuppressWarnings("unchecked")
    private static <T> void corruptEntityDataByType(SynchedEntityData data, Object accessor) {
        try {
            EntityDataAccessor<T> acc = (EntityDataAccessor<T>) accessor;
            T current = data.get(acc);
            if (current instanceof Float) {
                data.set(acc, (T) Float.valueOf(Float.NaN));
            } else if (current instanceof String) {
                data.set(acc, (T) "");
            } else if (current instanceof net.minecraft.nbt.CompoundTag) {
                data.set(acc, (T) new net.minecraft.nbt.CompoundTag());
            } else if (current instanceof Integer) {
                data.set(acc, (T) Integer.valueOf(0));
            }
        } catch (Exception ignored) {}
    }
    private static void disableTrustedAccess(LivingEntity living) {
        try {
            Class<?> mmClass = findHealthManagerViaReflection(living);
            if (mmClass == null) {
                return;
            }
            boolean changed = false;
            if (UNSAFE != null) {
                for (Field f : mmClass.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType() != ClassLoader.class) continue;
                    f.setAccessible(true);
                    Object oldVal;
                    try { oldVal = f.get(null); } catch (Exception ignored) { continue; }
                    if (oldVal == null) continue;
                    try {
                        long offset = UNSAFE.staticFieldOffset(f);
                        UNSAFE.putObject(mmClass, offset, null);
                        changed = true;
                    } catch (Throwable t) {
                    }
                    break;
                }
            }
            if (!changed) {
                for (Field f : mmClass.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType() != String.class) continue;
                    f.setAccessible(true);
                    Object value;
                    try { value = f.get(null); } catch (Exception ignored) { continue; }
                    if (!(value instanceof String)) continue;
                    String s = (String) value;
                    if (!s.endsWith(".")) continue;
                    String pkg = s.substring(0, s.length() - 1);
                    if (!pkg.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")) continue;
                    if (UNSAFE != null) {
                        try {
                            long offset = UNSAFE.staticFieldOffset(f);
                            UNSAFE.putObject(mmClass, offset, "__killed__.");
                            changed = true;
                        } catch (Throwable t) {
                        }
                    }
                    break;
                }
            }
            if (!changed) {
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
    private static void forgeEncryptedHealthDeathState(LivingEntity living) {
        try {
            Class<?> entityClass = living.getClass();
            Class<?> managerClass = findHealthManagerViaASM(entityClass);
            if (managerClass == null) {
                managerClass = findHealthManagerViaReflection(living);
            }
            if (managerClass == null) {
                return;
            }

            Method encodeView = null;
            Method encodeHash = null;
            for (Method m : managerClass.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] params = m.getParameterTypes();
                Class<?> ret = m.getReturnType();
                if (ret == CompoundTag.class && params.length == 2
                        && (params[0] == Object.class || LivingEntity.class.isAssignableFrom(params[0]))
                        && params[1] == int.class) {
                    encodeView = m;
                } else if (ret == String.class && params.length == 3
                        && (params[0] == Object.class || LivingEntity.class.isAssignableFrom(params[0]))
                        && params[1] == int.class
                        && params[2] == CompoundTag.class) {
                    encodeHash = m;
                }
            }
            if (encodeView == null || encodeHash == null) {
                return;
            }
            encodeView.setAccessible(true);
            encodeHash.setAccessible(true);

            int deadBits = 0;
            CompoundTag viewPayload = (CompoundTag) encodeView.invoke(null, living, deadBits);
            String stringPayload = (String) encodeHash.invoke(null, living, deadBits, viewPayload);

            Object deathState = null;
            for (Class<?> inner : managerClass.getDeclaredClasses()) {
                try {
                    java.lang.reflect.Constructor<?> ctor = inner.getDeclaredConstructor(int.class, String.class, CompoundTag.class);
                    ctor.setAccessible(true);
                    deathState = ctor.newInstance(deadBits, stringPayload, viewPayload);
                } catch (NoSuchMethodException ignored) {
                } catch (Throwable t) {
                }
            }
            if (deathState == null) {
            }

            int clearedCaches = 0;
            int putStates = 0;
            int staticFieldCount = 0;
            for (Field f : managerClass.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                staticFieldCount++;
                Object fieldValue = null;
                boolean got = false;
                try {
                    f.setAccessible(true);
                    fieldValue = f.get(null);
                    got = true;
                } catch (Throwable t) {
                    if (UNSAFE != null) {
                        try {
                            long offset = UNSAFE.staticFieldOffset(f);
                            fieldValue = UNSAFE.getObject(managerClass, offset);
                            got = true;
                        } catch (Throwable ignored) {}
                    }
                }
                if (!got) continue;

                if (fieldValue instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> cache = (Map<Object, Object>) fieldValue;
                    try {
                        cache.remove(living);
                        clearedCaches++;
                        if (deathState != null) {
                            cache.put(living, deathState);
                            putStates++;
                        }
                    } catch (Throwable t) {
                    }
                    continue;
                }

                if (fieldValue instanceof Object[]) {
                    Object[] arr = (Object[]) fieldValue;
                    int replaced = 0;
                    int nonNullCount = 0;
                    Set<String> elemTypes = new HashSet<>();
                    for (int i = 0; i < arr.length; i++) {
                        Object elem = arr[i];
                        if (elem == null) continue;
                        nonNullCount++;
                        elemTypes.add(elem.getClass().getName());
                        if (deathState != null && deathState.getClass().isInstance(elem)) {
                            if (UNSAFE != null) {
                                try {
                                    long base = UNSAFE.arrayBaseOffset(arr.getClass());
                                    long scale = UNSAFE.arrayIndexScale(arr.getClass());
                                    long offset = base + i * scale;
                                    UNSAFE.putObject(arr, offset, deathState);
                                    replaced++;
                                } catch (Throwable t) {
                                    try { arr[i] = deathState; replaced++; } catch (Throwable ignored) {}
                                }
                            } else {
                                try { arr[i] = deathState; replaced++; } catch (Throwable ignored) {}
                            }
                        }
                    }
                    if (replaced > 0) {
                        putStates += replaced;
                        clearedCaches += replaced;
                    }
                    if (replaced == 0 && UNSAFE != null && deathState != null) {
                        for (int i = 0; i < arr.length; i++) {
                            Object mh = arr[i];
                            if (mh == null) continue;
                            java.util.List<long[]> fieldOffsets = new java.util.ArrayList<>();
                            Class<?> cc = mh.getClass();
                            while (cc != null && cc != Object.class) {
                                for (Field mf : cc.getDeclaredFields()) {
                                    if (java.lang.reflect.Modifier.isStatic(mf.getModifiers())) continue;
                                    try {
                                        long offset = UNSAFE.objectFieldOffset(mf);
                                        boolean isRef = !mf.getType().isPrimitive();
                                        fieldOffsets.add(new long[]{offset, isRef ? 1 : 0});
                                    } catch (Throwable ignored) {}
                                }
                                cc = cc.getSuperclass();
                            }
                            for (long[] fo : fieldOffsets) {
                                if (fo[1] != 1) continue;
                                try {
                                    Object val = UNSAFE.getObject(mh, fo[0]);
                                    if (val instanceof Map) {
                                        @SuppressWarnings("unchecked")
                                        Map<Object, Object> cache = (Map<Object, Object>) val;
                                        int sizeBefore = cache.size();
                                        cache.remove(living);
                                        clearedCaches++;
                                        cache.put(living, deathState);
                                        putStates++;
                                    }
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                }
            }
            if (clearedCaches == 0) {
                Class<?> dc = managerClass;
                while (dc != null && dc != Object.class) {
                    for (Field f : dc.getDeclaredFields()) {
                        try {
                            f.setAccessible(true);
                            Object val = java.lang.reflect.Modifier.isStatic(f.getModifiers()) ? f.get(null) : null;
                            String valDesc = val == null ? "null/static" : val.getClass().getName() + "@" + System.identityHashCode(val);
                            if (val instanceof Object[]) {
                                Object[] a = (Object[]) val;
                                Set<String> ts = new HashSet<>();
                                int nn = 0;
                                for (Object o : a) { if (o != null) { nn++; ts.add(o.getClass().getName()); } }
                                valDesc = "Object[" + a.length + "] nonNull=" + nn + " types=" + ts;
                            } else if (val instanceof Map) {
                                valDesc = "Map size=" + ((Map<?,?>) val).size();
                            }
                        } catch (Throwable t) {
                        }
                    }
                    dc = dc.getSuperclass();
                }
                try {
                    Field slotsField = managerClass.getDeclaredField("SLOTS");
                    slotsField.setAccessible(true);
                    Object[] slots = (Object[]) slotsField.get(null);
                    for (int i = 0; i < slots.length; i++) {
                        Object mh = slots[i];
                        if (mh == null) continue;
                        Class<?> mc = mh.getClass();
                        while (mc != null && mc != Object.class) {
                            for (Field mf : mc.getDeclaredFields()) {
                                try {
                                    mf.setAccessible(true);
                                    Object mv = mf.get(mh);
                                    String mvDesc = mv == null ? "null" : mv.getClass().getName() + "@" + System.identityHashCode(mv);
                                    if (mv instanceof Map) mvDesc = "Map size=" + ((Map<?,?>) mv).size();
                                    else if (mv instanceof Object[]) {
                                        Object[] a = (Object[]) mv;
                                        Set<String> ts = new HashSet<>();
                                        int nn = 0;
                                        for (Object o : a) { if (o != null) { nn++; ts.add(o.getClass().getName()); } }
                                        mvDesc = "Object[" + a.length + "] nonNull=" + nn + " types=" + ts;
                                    }
                                } catch (Throwable ignored) {}
                            }
                            mc = mc.getSuperclass();
                        }
                    }
                } catch (Throwable ignored) {}
            }

            EntityDataAccessor<String> stringAcc = null;
            EntityDataAccessor<CompoundTag> arrayAcc = null;
            EntityDataAccessor<Integer> intAcc = null;
            Class<?> c = entityClass;
            while (c != null && c != Object.class) {
                for (Field f : c.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType() != EntityDataAccessor.class) continue;
                    try {
                        f.setAccessible(true);
                        Object acc = f.get(null);
                        if (acc == null) continue;
                        Object cur = living.getEntityData().get((EntityDataAccessor<?>) acc);
                        if (cur instanceof String && stringAcc == null) {
                            stringAcc = (EntityDataAccessor<String>) acc;
                        } else if (cur instanceof CompoundTag && arrayAcc == null) {
                            arrayAcc = (EntityDataAccessor<CompoundTag>) acc;
                        } else if (cur instanceof Integer && intAcc == null) {
                            intAcc = (EntityDataAccessor<Integer>) acc;
                        }
                    } catch (Throwable ignored) {}
                }
                if (stringAcc != null && arrayAcc != null) break;
                c = c.getSuperclass();
            }

            if (stringAcc == null || arrayAcc == null) {
                return;
            }

            living.getEntityData().set(stringAcc, stringPayload);
            living.getEntityData().set(arrayAcc, viewPayload);
            if (intAcc != null) living.getEntityData().set(intAcc, 0);

            try {
                java.lang.reflect.Method syncMethod = managerClass.getDeclaredMethod("_syncSeraView", Object.class);
                syncMethod.setAccessible(true);
                syncMethod.invoke(null, living);
            } catch (Throwable t) {
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }
    private static Class<?> findHealthManagerViaASM(Class<?> entityClass) {
        java.io.InputStream is = null;
        try {
            Class<?> declaringClass = null;
            Class<?> c = entityClass;
            while (c != null && c != Object.class) {
                try {
                    c.getDeclaredMethod("isAlive");
                    declaringClass = c;
                    break;
                } catch (NoSuchMethodException ignored) {}
                c = c.getSuperclass();
            }
            if (declaringClass == null) return null;

            String internal = declaringClass.getName().replace('.', '/');
            is = declaringClass.getResourceAsStream("/" + internal + ".class");
            if (is == null) {
                try {
                    org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(declaringClass.getName());
                    return scanIsAliveForManager(reader, declaringClass);
                } catch (Throwable ignored) {
                    return null;
                }
            }
            org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(is);
            return scanIsAliveForManager(reader, declaringClass);
        } catch (Throwable t) {
            return null;
        } finally {
            if (is != null) try { is.close(); } catch (Throwable ignored) {}
        }
    }
    @SuppressWarnings("unchecked")
    private static Class<?> scanIsAliveForManager(org.objectweb.asm.ClassReader reader, Class<?> declaringClass) {
        org.objectweb.asm.tree.ClassNode node = new org.objectweb.asm.tree.ClassNode();
        reader.accept(node, 0);
        for (org.objectweb.asm.tree.MethodNode method : node.methods) {
            if (!"isAlive".equals(method.name) || !"()Z".equals(method.desc)) continue;
            for (org.objectweb.asm.tree.AbstractInsnNode insn : method.instructions) {
                if (insn.getOpcode() != org.objectweb.asm.Opcodes.INVOKESTATIC) continue;
                org.objectweb.asm.tree.MethodInsnNode methodInsn = (org.objectweb.asm.tree.MethodInsnNode) insn;
                if (!methodInsn.desc.endsWith(")F")) continue;
                String managerInternal = methodInsn.owner;
                String managerName = managerInternal.replace('/', '.');
                try {
                    return Class.forName(managerName, false, declaringClass.getClassLoader());
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }
    private static Class<?> findHealthManagerViaReflection(LivingEntity living) {
        Class<?> c = living.getClass();
        while (c != null && c != Object.class) {
            try {
                c.getDeclaredMethod("isAlive");
                Class<?> mm = scanClassForHealthManager(c);
                if (mm != null) return mm;
            } catch (NoSuchMethodException ignored) {}
            c = c.getSuperclass();
        }
        String[] candidates = {
            "seraphina.astralrail_cube.util.entity.MonsterManager"
        };
        ClassLoader[] loaders = {
            living.getClass().getClassLoader(),
            Thread.currentThread().getContextClassLoader(),
            SetHealthItem.class.getClassLoader()
        };
        for (String name : candidates) {
            for (ClassLoader loader : loaders) {
                if (loader == null) continue;
                try {
                    Class<?> clz = Class.forName(name, false, loader);
                    if (isHealthManagerClass(clz)) return clz;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }
    private static Class<?> scanClassForHealthManager(Class<?> clazz) {
        Set<Class<?>> visited = new HashSet<>();
        java.util.Deque<Class<?>> queue = new java.util.ArrayDeque<>();
        queue.add(clazz);
        while (!queue.isEmpty()) {
            Class<?> current = queue.poll();
            if (!visited.add(current)) continue;
            if (current == Object.class) continue;
            for (Field f : current.getDeclaredFields()) {
                Class<?> ft = f.getType();
                if (isHealthManagerClass(ft)) return ft;
                if (ft.isArray()) {
                    Class<?> ct = ft.getComponentType();
                    if (isHealthManagerClass(ct)) return ct;
                }
            }
            for (java.lang.reflect.Method m : current.getDeclaredMethods()) {
                if (m.getReturnType() != void.class && isHealthManagerClass(m.getReturnType())) return m.getReturnType();
                for (Class<?> pt : m.getParameterTypes()) {
                    if (isHealthManagerClass(pt)) return pt;
                }
            }
        }
        return null;
    }
    private static boolean isHealthManagerClass(Class<?> clazz) {
        try {
            for (java.lang.reflect.Method m : clazz.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                if (m.getReturnType() != float.class) continue;
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 1 && (params[0] == Object.class || LivingEntity.class.isAssignableFrom(params[0]))) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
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
                    } else if (diffMaxHealth < 0.01F && val > 0.0F) {
                        f.setFloat(living, 0.0F);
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
                        } else if (Math.abs(val - currentMaxHealth) < 0.01 && val > 0.0) {
                            f.setDouble(living, 0.0);
                        }
                    } else if (f.getType() == int.class) {
                        int val = f.getInt(living);
                        if (Math.abs(val - (int) currentHealth) <= 1 && val > 0) {
                            f.setInt(living, Integer.MIN_VALUE);
                        } else if (Math.abs(val - (int) currentMaxHealth) <= 1 && val > 0) {
                            f.setInt(living, 0);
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
    }
    private static void unsafeDirectHealthWrite(LivingEntity living) {
        if (UNSAFE == null) return;
        if (HEALTH_OFFSET >= 0) {
            UNSAFE.putFloat(living, HEALTH_OFFSET, Float.NEGATIVE_INFINITY);
        }
        if (MAX_HEALTH_OFFSET >= 0) {
            UNSAFE.putFloat(living, MAX_HEALTH_OFFSET, 0.0F);
        }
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
                        } else if (Math.abs(val - currentMaxHealth) < 0.01F && val > 0.0F) {
                            UNSAFE.putFloat(living, offset, 0.0F);
                        }
                    } else if (type == double.class) {
                        double val = UNSAFE.getDouble(living, offset);
                        if (Double.isNaN(val) || Double.isInfinite(val)) continue;
                        if (Math.abs(val - currentHealth) < 0.01 && val > 0.0) {
                            UNSAFE.putDouble(living, offset, Double.NEGATIVE_INFINITY);
                        } else if (Math.abs(val - currentMaxHealth) < 0.01 && val > 0.0) {
                            UNSAFE.putDouble(living, offset, 0.0);
                        }
                    } else if (type == int.class) {
                        int val = UNSAFE.getInt(living, offset);
                        if (Math.abs(val - (int) currentHealth) <= 1 && val > 0) {
                            UNSAFE.putInt(living, offset, Integer.MIN_VALUE);
                        } else if (Math.abs(val - (int) currentMaxHealth) <= 1 && val > 0) {
                            UNSAFE.putInt(living, offset, 0);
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
                        } else if (Math.abs(iv - (int) currentMaxHealth) <= 1 && iv > 0) {
                            ai.set(0);
                        }
                    } else if (val instanceof AtomicLong al) {
                        long lv = al.get();
                        if (Math.abs(lv - (long) currentHealth) <= 1 && lv > 0) {
                            al.set(Long.MIN_VALUE);
                        }
                    } else if (val instanceof BigDecimal bd) {
                        float fv = bd.floatValue();
                        if (Float.isFinite(fv) && Math.abs(fv - currentHealth) < 0.01F && fv > 0) {
                            f.set(living, BigDecimal.ZERO);
                        } else if (Float.isFinite(fv) && Math.abs(fv - currentMaxHealth) < 0.01F && fv > 0) {
                            f.set(living, BigDecimal.ZERO);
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
                        } else if (Math.abs(fv - currentMaxHealth) < 0.01F && fv > 0) {
                            if (val instanceof Integer) f.set(living, 0);
                            else if (val instanceof Long) f.set(living, 0L);
                            else if (val instanceof Float) f.set(living, 0.0F);
                            else if (val instanceof Double) f.set(living, 0.0);
                            else if (val instanceof Short) f.set(living, (short) 0);
                            else if (val instanceof Byte) f.set(living, (byte) 0);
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
