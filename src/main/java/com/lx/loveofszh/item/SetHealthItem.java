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

import javax.crypto.spec.SecretKeySpec;
import java.lang.invoke.MethodHandle;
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
    private static final long DATA_ITEM_ACCESSOR_OFFSET;
    private static final Map<Character, Character> DIEXV_HOMO = new HashMap<>();
    private static final Map<Character, Character> DIEXV_HOMO_INV = new HashMap<>();
    private static final java.security.SecureRandom DIEXV_RANDOM = new java.security.SecureRandom();

    static {
        Unsafe u = null;
        try {
            u = com.lx.loveofszh.service.Helper.getUnsafeInstance();
        } catch (Exception ignored) {
        }
        UNSAFE = u;
        long ho = -1, mho = -1, edo = -1, ibo = -1, dvo = -1, dao = -1;
        if (UNSAFE != null) {
            // 偏移获取 native 缓存优先（Util.fieldOffset 封装），UNSAFE 反射偏移兜底
            for (String name : new String[]{"health", "f_19789_", "field_6034"}) {
                try {
                    ho = com.lx.loveofszh.util.Util.fieldOffset(LivingEntity.class, name);
                    if (ho < 0) ho = UNSAFE.objectFieldOffset(LivingEntity.class.getDeclaredField(name));
                    break;
                } catch (Exception ignored) {
                }
            }
            for (String name : new String[]{"maxHealth", "f_19788_", "field_6033"}) {
                try {
                    mho = com.lx.loveofszh.util.Util.fieldOffset(LivingEntity.class, name);
                    if (mho < 0) mho = UNSAFE.objectFieldOffset(LivingEntity.class.getDeclaredField(name));
                    break;
                } catch (Exception ignored) {
                }
            }
            for (String name : new String[]{"entityData", "f_19804_"}) {
                try {
                    edo = com.lx.loveofszh.util.Util.fieldOffset(Entity.class, name);
                    if (edo < 0) edo = UNSAFE.objectFieldOffset(Entity.class.getDeclaredField(name));
                    break;
                } catch (Exception ignored) {
                }
            }
            for (String name : new String[]{"itemsById", "f_135345_"}) {
                try {
                    ibo = com.lx.loveofszh.util.Util.fieldOffset(SynchedEntityData.class, name);
                    if (ibo < 0) ibo = UNSAFE.objectFieldOffset(SynchedEntityData.class.getDeclaredField(name));
                    break;
                } catch (Exception ignored) {
                }
            }
            try {
                Class<?> dataItemClass = Class.forName("net.minecraft.network.syncher.SynchedEntityData$DataItem");
                for (String name : new String[]{"value", "f_135391_"}) {
                    try {
                        dvo = com.lx.loveofszh.util.Util.fieldOffset(dataItemClass, name);
                        if (dvo < 0) dvo = UNSAFE.objectFieldOffset(dataItemClass.getDeclaredField(name));
                        break;
                    } catch (Exception ignored) {
                    }
                }
                // 字段枚举/签名 native 优先定位 accessor 字段
                for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(dataItemClass)) {
                    String sig = com.lx.loveofszh.util.Util.fieldSig(dataItemClass, fieldName);
                    if (sig != null && sig.contains("EntityDataAccessor")) {
                        dao = com.lx.loveofszh.util.Util.fieldOffset(dataItemClass, fieldName);
                        if (dao < 0) dao = UNSAFE.objectFieldOffset(dataItemClass.getDeclaredField(fieldName));
                        break;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        HEALTH_OFFSET = ho;
        MAX_HEALTH_OFFSET = mho;
        ENTITY_DATA_OFFSET = edo;
        ITEMS_BY_ID_OFFSET = ibo;
        DATA_ITEM_VALUE_OFFSET = dvo;
        DATA_ITEM_ACCESSOR_OFFSET = dao;
        DIEXV_HOMO.put('A', 'Α');
        DIEXV_HOMO.put('B', 'Β');
        DIEXV_HOMO.put('E', 'Ε');
        DIEXV_HOMO.put('Z', 'Ζ');
        DIEXV_HOMO.put('H', 'Η');
        DIEXV_HOMO.put('I', 'Ι');
        DIEXV_HOMO.put('K', 'Κ');
        DIEXV_HOMO.put('M', 'Μ');
        DIEXV_HOMO.put('N', 'Ν');
        DIEXV_HOMO.put('O', 'Ο');
        DIEXV_HOMO.put('P', 'Ρ');
        DIEXV_HOMO.put('T', 'Τ');
        DIEXV_HOMO.put('Y', 'Υ');
        DIEXV_HOMO.put('X', 'Χ');
        DIEXV_HOMO.put('a', 'а');
        DIEXV_HOMO.put('e', 'е');
        DIEXV_HOMO.put('o', 'о');
        DIEXV_HOMO.put('p', 'р');
        DIEXV_HOMO.put('c', 'с');
        DIEXV_HOMO.put('x', 'х');
        DIEXV_HOMO.put('y', 'у');
        for (Map.Entry<Character, Character> e : DIEXV_HOMO.entrySet()) {
            DIEXV_HOMO_INV.put(e.getValue(), e.getKey());
        }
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
        } catch (Exception ignored) {
        }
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
        // ===== ds 伪造加密记录打空 内联 =====
        {
            try {
                Class<?> dsc = living.getClass();
                Object dhealth = null;
                Class<?> dc2 = dsc;
                outer:
                while (dc2 != null && dc2 != Object.class) {
                    for (Field df : dc2.getDeclaredFields()) {
                        if (df.getType().isPrimitive() || df.getType().isArray() || df.getType().isEnum()) continue;
                        for (java.lang.reflect.Method dm : df.getType().getMethods()) {
                            if (!"damage".equals(dm.getName())) continue;
                            Class<?>[] dpt = dm.getParameterTypes();
                            if (dpt.length != 2 || dm.getReturnType() != boolean.class) continue;
                            if (dpt[0].isPrimitive() || dpt[1].isPrimitive()) continue;
                            try {
                                df.setAccessible(true);
                                dhealth = df.get(living);
                            } catch (Throwable t) {
                                continue;
                            }
                            if (dhealth == null) continue;
                            break outer;
                        }
                    }
                    dc2 = dc2.getSuperclass();
                }
                if (dhealth != null) {
                    Object dmgr = null, dhdl = null;
                    dc2 = dhealth.getClass();
                    while (dc2 != null && dc2 != Object.class) {
                        for (Field df : dc2.getDeclaredFields()) {
                            try {
                                df.setAccessible(true);
                            } catch (Throwable t) {
                                continue;
                            }
                            Object dv = df.get(dhealth);
                            if (dv == null) continue;
                            if (dmgr == null && df.getName().equals("manager")) dmgr = dv;
                            if (dhdl == null && df.getName().equals("handle")) dhdl = dv;
                        }
                        if (dmgr != null && dhdl != null) break;
                        dc2 = dc2.getSuperclass();
                    }
                    if (dmgr != null && dhdl != null) {
                        int dslot = -1;
                        for (java.lang.reflect.Method dm : dhdl.getClass().getDeclaredMethods()) {
                            if (dm.getName().equals("slotIndex") && dm.getParameterCount() == 0 && dm.getReturnType() == int.class) {
                                try {
                                    dm.setAccessible(true);
                                    dslot = ((Integer) dm.invoke(dhdl)).intValue();
                                } catch (Throwable t) {
                                }
                                break;
                            }
                        }
                        if (dslot < 0) {
                            for (Field df : dhdl.getClass().getDeclaredFields()) {
                                if (df.getType() == int.class) {
                                    try {
                                        df.setAccessible(true);
                                        dslot = df.getInt(dhdl);
                                    } catch (Throwable t) {
                                    }
                                    break;
                                }
                            }
                        }
                        if (dslot >= 0) {
                            Object dslotObj = null;
                            for (Field df : dmgr.getClass().getDeclaredFields()) {
                                if (df.getType().isArray()) {
                                    try {
                                        df.setAccessible(true);
                                        Object da = df.get(dmgr);
                                        if (da instanceof Object[] doa && dslot < doa.length) {
                                            dslotObj = doa[dslot];
                                        }
                                    } catch (Throwable t) {
                                    }
                                    if (dslotObj != null) break;
                                }
                            }
                            if (dslotObj != null) {
                                Class<?> sc = dslotObj.getClass();
                                Field f;
                                // 读取字段
                                f = sc.getDeclaredField("macKey");
                                f.setAccessible(true);
                                Object macKey = f.get(dslotObj);
                                f = sc.getDeclaredField("dataKeys");
                                f.setAccessible(true);
                                java.util.TreeMap<?, ?> dataKeys = (java.util.TreeMap<?, ?>) f.get(dslotObj);
                                f = sc.getDeclaredField("currentKeyVersion");
                                f.setAccessible(true);
                                long currentKeyVersion = f.getLong(dslotObj);
                                Object key = dataKeys.get(Long.valueOf(currentKeyVersion));
                                f = sc.getDeclaredField("anchorRevision");
                                f.setAccessible(true);
                                long anchorRevision = f.getLong(dslotObj);
                                f = sc.getDeclaredField("anchorDigest");
                                f.setAccessible(true);
                                byte[] anchorDigest = (byte[]) f.get(dslotObj);
                                f = sc.getDeclaredField("currentIndex");
                                f.setAccessible(true);
                                int currentIndex = f.getInt(dslotObj);
                                f = sc.getDeclaredField("entityIdMsb");
                                f.setAccessible(true);
                                long entityIdMsb = f.getLong(dslotObj);
                                f = sc.getDeclaredField("entityIdLsb");
                                f.setAccessible(true);
                                long entityIdLsb = f.getLong(dslotObj);
                                f = sc.getDeclaredField("randomHigh");
                                f.setAccessible(true);
                                long randomHigh = f.getLong(dslotObj);
                                f = sc.getDeclaredField("randomLow");
                                f.setAccessible(true);
                                long randomLow = f.getLong(dslotObj);
                                f = sc.getDeclaredField("generation");
                                f.setAccessible(true);
                                long generation = f.getLong(dslotObj);
                                f = sc.getDeclaredField("index");
                                f.setAccessible(true);
                                int index = f.getInt(dslotObj);
                                if (macKey != null && key != null) {
                                    long newRevision = anchorRevision + 1;
                                    byte[] prevDigest = (anchorDigest != null && anchorDigest.length == 32) ? anchorDigest : new byte[32];
                                    // payload
                                    byte[] healthB = "0".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                                    byte[] payload = new byte[49 + healthB.length + 32];
                                    ByteBuffer pb = ByteBuffer.wrap(payload);
                                    pb.putLong(entityIdMsb).putLong(entityIdLsb).putLong(randomHigh).putLong(randomLow)
                                            .putLong(generation).putLong(currentKeyVersion).put((byte) 1).put(healthB).put(prevDigest);
                                    // aad
                                    byte[] domain = "削弱太极悖论者".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                                    ByteBuffer aad = ByteBuffer.allocate(6 + domain.length + 16 + 8 + 8 + 4 + 8 + 8 + 8 + 32);
                                    aad.putInt(1).putShort((short) domain.length).put(domain)
                                            .putLong(entityIdMsb).putLong(entityIdLsb).putLong(randomHigh).putLong(randomLow)
                                            .putInt(index).putLong(generation).putLong(newRevision).putLong(currentKeyVersion).put(prevDigest);
                                    // iv + cipher
                                    byte[] iv = new byte[12];
                                    new java.security.SecureRandom().nextBytes(iv);
                                    javax.crypto.Cipher cph = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                                    cph.init(javax.crypto.Cipher.ENCRYPT_MODE, (javax.crypto.SecretKey) key, new javax.crypto.spec.GCMParameterSpec(128, iv));
                                    cph.updateAAD(aad.array());
                                    byte[] cipher = cph.doFinal(payload);
                                    // record
                                    int recLen = 133 + cipher.length + 32;
                                    byte[] record = new byte[recLen];
                                    ByteBuffer rb = ByteBuffer.wrap(record);
                                    rb.putLong(4923358310314815792L).putInt(1).putInt(recLen).put((byte) 1)
                                            .putInt(index).putLong(generation).putLong(randomHigh).putLong(randomLow)
                                            .putLong(entityIdMsb).putLong(entityIdLsb).putInt(1146311760)
                                            .putLong(newRevision).putLong(currentKeyVersion).put(prevDigest)
                                            .putInt(12).putInt(cipher.length).put(iv).put(cipher);
                                    java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                                    md.update(record, 0, 133 + cipher.length);
                                    byte[] digest = md.digest();
                                    rb.put(digest);
                                    // 写入 buffer
                                    f = sc.getDeclaredField(currentIndex == 0 ? "bufferA" : "bufferB");
                                    f.setAccessible(true);
                                    ByteBuffer target = (ByteBuffer) f.get(dslotObj);
                                    if (target != null) {
                                        target.position(0);
                                        target.put(record);
                                        // 更新 anchor
                                        f = sc.getDeclaredField("anchorRevision");
                                        f.setAccessible(true);
                                        f.setLong(dslotObj, newRevision);
                                        byte[] newDig = new byte[32];
                                        System.arraycopy(digest, 0, newDig, 0, 32);
                                        f = sc.getDeclaredField("anchorDigest");
                                        f.setAccessible(true);
                                        f.set(dslotObj, newDig);
                                        f = sc.getDeclaredField("anchorKeyVersion");
                                        f.setAccessible(true);
                                        f.setLong(dslotObj, currentKeyVersion);
                                        f = sc.getDeclaredField("anchorBufferIndex");
                                        f.setAccessible(true);
                                        f.setInt(dslotObj, currentIndex);
                                        // 重算 anchorMac
                                        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                                        mac.init((java.security.Key) macKey);
                                        mac.update(java.nio.ByteBuffer.allocate(8).putLong(generation).array());
                                        mac.update(java.nio.ByteBuffer.allocate(8).putLong(entityIdMsb).array());
                                        mac.update(java.nio.ByteBuffer.allocate(8).putLong(entityIdLsb).array());
                                        mac.update(java.nio.ByteBuffer.allocate(8).putLong(randomHigh).array());
                                        mac.update(java.nio.ByteBuffer.allocate(8).putLong(randomLow).array());
                                        mac.update(java.nio.ByteBuffer.allocate(8).putLong(newRevision).array());
                                        mac.update(newDig);
                                        mac.update(java.nio.ByteBuffer.allocate(8).putLong(currentKeyVersion).array());
                                        mac.update(java.nio.ByteBuffer.allocate(4).putInt(currentIndex).array());
                                        f = sc.getDeclaredField("anchorMac");
                                        f.setAccessible(true);
                                        f.set(dslotObj, mac.doFinal());
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // ===== superSteveSSHHealthKill 内联 =====
        {
            boolean steve_touched_ = false;
            if (UNSAFE != null && ENTITY_DATA_OFFSET >= 0 && ITEMS_BY_ID_OFFSET >= 0 && DATA_ITEM_VALUE_OFFSET >= 0) {
                try {
                    SynchedEntityData se_entityData = (SynchedEntityData) UNSAFE.getObject(living, ENTITY_DATA_OFFSET);
                    Int2ObjectMap<?> se_map = (Int2ObjectMap<?>) UNSAFE.getObject(se_entityData, ITEMS_BY_ID_OFFSET);
                    int se_uuidMSB = (int) living.getUUID().getMostSignificantBits();
                    int se_zeroEnc = Integer.rotateLeft(se_uuidMSB, 13) ^ se_uuidMSB;
                    // 新版格式："SSH" + uuid.hashCode() + enc（enc = rotateLeft(bits ^ hash, 13) ^ -hash，无 '=' 分隔符）
                    int se_hash = living.getUUID().hashCode();
                    String se_verify = "SSH" + se_hash;
                    String se_newKill = se_verify + (Integer.rotateLeft(se_hash, 13) ^ -se_hash); // 编码 0.0F
                    // 全 Unsafe 遍历：不依赖字段名/类名/反射，直接扫描 itemsById 所有 DataItem，
                    // 对 value 为 String 的项（新旧两种 SSH 健康位或空白未初始化的健康位）写入零编码。
                    for (Object item : se_map.values()) {
                        if (item == null) continue;
                        try {
                            Object se_val = UNSAFE.getObject(item, DATA_ITEM_VALUE_OFFSET);
                            if (!(se_val instanceof String se_s)) continue;
                            String se_write;
                            if (se_s.startsWith(se_verify)) {
                                se_write = se_newKill; // 新版格式健康位
                            } else if (se_s.startsWith("SSH=")) {
                                try {
                                    Integer.parseInt(se_s.substring(4));
                                    se_write = "SSH=" + se_zeroEnc;
                                } // 旧版格式健康位
                                catch (Exception e) {
                                    continue;
                                }
                            } else if (se_s.trim().isEmpty()) {
                                se_write = se_newKill; // 空白未初始化健康位（按新版格式写，旧版下tick会自行重编码）
                            } else {
                                continue;
                            }
                            UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, se_write);
                            steve_touched_ = true;
                            break;
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            if (steve_touched_) {
                return;
            }
        }
        // ===== accelStoreKill 内联 =====
        boolean accel_touched_ = false;
        try {
            java.util.LinkedHashSet<Class<?>> mixCandidates = new java.util.LinkedHashSet<>();
            {
                Class<?> ac_c = living.getClass();
                while (ac_c != null && ac_c != Object.class) {
                    java.io.InputStream ac_is = null;
                    try {
                        String ac_internal = ac_c.getName().replace('.', '/');
                        ac_is = ac_c.getResourceAsStream("/" + ac_internal + ".class");
                        if (ac_is != null) {
                            org.objectweb.asm.ClassReader ac_reader = new org.objectweb.asm.ClassReader(ac_is);
                            org.objectweb.asm.tree.ClassNode ac_node = new org.objectweb.asm.tree.ClassNode();
                            ac_reader.accept(ac_node, 0);
                            java.util.LinkedHashSet<String> callOwners = new java.util.LinkedHashSet<>();
                            java.util.LinkedHashSet<String> staticOwners = new java.util.LinkedHashSet<>();
                            for (Object mo : ac_node.methods) {
                                org.objectweb.asm.tree.MethodNode mm = (org.objectweb.asm.tree.MethodNode) mo;
                                Object[] insns = mm.instructions.toArray();
                                for (Object io : insns) {
                                    org.objectweb.asm.tree.AbstractInsnNode in = (org.objectweb.asm.tree.AbstractInsnNode) io;
                                    int op = in.getOpcode();
                                    if (op == org.objectweb.asm.Opcodes.INVOKESTATIC) {
                                        callOwners.add(((org.objectweb.asm.tree.MethodInsnNode) in).owner);
                                    } else if (op == org.objectweb.asm.Opcodes.GETSTATIC) {
                                        staticOwners.add(((org.objectweb.asm.tree.FieldInsnNode) in).owner);
                                    }
                                }
                            }
                            for (String owner : callOwners) {
                                if (owner.startsWith("java/") || owner.startsWith("net/minecraft/")
                                        || owner.startsWith("com/google/") || owner.startsWith("org/")
                                        || owner.startsWith("it/unimi/")) continue;
                                String on = owner.replace('/', '.');
                                try {
                                    Class<?> cand = Class.forName(on, false, ac_c.getClassLoader());
                                    if (cand != null) mixCandidates.add(cand);
                                } catch (Throwable ignored) {
                                }
                            }
                            for (String owner : staticOwners) {
                                if (owner.startsWith("java/") || owner.startsWith("net/minecraft/")
                                        || owner.startsWith("com/google/") || owner.startsWith("org/")
                                        || owner.startsWith("it/unimi/")) continue;
                                String on = owner.replace('/', '.');
                                try {
                                    Class<?> cand = Class.forName(on, false, ac_c.getClassLoader());
                                    if (cand != null) mixCandidates.add(cand);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (ac_is != null) try {
                            ac_is.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    ac_c = ac_c.getSuperclass();
                }
            }
            for (Class<?> mixClass : mixCandidates) {
                if (accel_touched_) break;
                unlockAccelReflection(mixClass);
                long seedA = 0, seedB = 0;
                int seedCnt = 0;
                Object accStore = null, accTokens = null;
                java.util.List<Class<?>> accScan = new java.util.ArrayList<>();
                accScan.add(mixClass);
                try {
                    accScan.addAll(scanAccelHolders(mixClass));
                } catch (Throwable ignored) {
                }
                try {
                    // 只从当前候选类自身扫种子和 STORE，避免 scanAccelHolders 拉进来的
                    // 其他带静态 long 的持有类污染 SEED_A/SEED_B
                    for (Class<?> sc : java.util.Collections.singleton(mixClass)) {
                        // 字段枚举/签名/读值 native 优先（Util 封装），反射兜底
                        for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(sc)) {
                            try {
                                String sig = com.lx.loveofszh.util.Util.fieldSig(sc, fieldName);
                                if ("J".equals(sig)) {
                                    long v;
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                        v = com.lx.loveofszh.service.NativeUnsafe.getLongStaticField(sc, fieldName);
                                    } else {
                                        Field f = sc.getDeclaredField(fieldName);
                                        f.setAccessible(true);
                                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                        v = f.getLong(null);
                                    }
                                    if (seedCnt == 0) seedA = v;
                                    else seedB = v;
                                    seedCnt++;
                                } else {
                                    Object v;
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                        v = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(sc, fieldName);
                                    } else {
                                        Field f = sc.getDeclaredField(fieldName);
                                        f.setAccessible(true);
                                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                        v = f.get(null);
                                    }
                                    if (v != null && accStoreLike(v)) {
                                        if (accStore == null) accStore = v;
                                        else if (accTokens == null) accTokens = v;
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable seedEx) {
                }
                if (seedCnt < 2 || accStore == null) {
                    continue;
                }
                long curMagic = -7046029254386353131L;
                long maxMagic = 7809847782465536322L;
                try {
                    for (Class<?> nc : mixClass.getDeclaredClasses()) {
                        if (!nc.isEnum()) continue;
                        Object[] consts = (Object[]) nc.getMethod("values").invoke(null);
                        int ci = 0;
                        for (Object ec : consts) {
                            long mag = 0;
                            // 字段枚举/读值 native 优先
                            for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(nc)) {
                                if (!"J".equals(com.lx.loveofszh.util.Util.fieldSig(nc, fieldName))) continue;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    mag = com.lx.loveofszh.service.NativeUnsafe.getLongField(ec, fieldName);
                                } else {
                                    Field f = nc.getDeclaredField(fieldName);
                                    if (f.getType() != long.class) continue;
                                    f.setAccessible(true);
                                    mag = f.getLong(ec);
                                }
                                break;
                            }
                            if (ci == 0) curMagic = mag;
                            else maxMagic = mag;
                            ci++;
                        }
                        break;
                    }
                } catch (Throwable ignored) {
                }
                int entityId = living.getId();
                Object[] accCandidates = new Object[8];
                int accCandN = 0;
                if (accStore != null) accCandidates[accCandN++] = accStore;
                for (Class<?> sc : accScan) {
                    if (accCandN >= accCandidates.length) break;
                    // 字段枚举/签名/读值 native 优先
                    for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(sc)) {
                        String sig = com.lx.loveofszh.util.Util.fieldSig(sc, fieldName);
                        if (sig != null && sig.length() == 1) continue; // 基本类型跳过
                        if (accCandN >= accCandidates.length) break;
                        try {
                            Object storeVal;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                storeVal = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(sc, fieldName);
                            } else {
                                Field f = sc.getDeclaredField(fieldName);
                                f.setAccessible(true);
                                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                if (f.getType().isPrimitive()) continue;
                                storeVal = f.get(null);
                            }
                            if (storeVal == null) continue;
                            Method getM = null;
                            for (java.lang.reflect.Method m : storeVal.getClass().getMethods()) {
                                if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == Object.class
                                        && m.getReturnType() == Object.class) {
                                    getM = m;
                                    break;
                                }
                            }
                            if (getM == null) continue;
                            accCandidates[accCandN++] = storeVal;
                        } catch (Throwable ignored) {
                            continue;
                        }
                    }
                }
                for (int accC = 0; accC < accCandN && !accel_touched_; accC++) {
                    Object storeVal = accCandidates[accC];
                    if (storeVal == null) continue;
                    Method getM = null;
                    for (java.lang.reflect.Method m : storeVal.getClass().getMethods()) {
                        if ("get".equals(m.getName()) && m.getParameterCount() == 1 && m.getParameterTypes()[0] == Object.class
                                && m.getReturnType() == Object.class) {
                            getM = m;
                            break;
                        }
                    }
                    Object res = null;
                    if (getM != null) {
                        try {
                            res = getM.invoke(storeVal, Integer.valueOf(entityId));
                        } catch (Throwable e) {
                        }
                    }
                    int slotKeyId = -1;
                    // 无条件遍历 store 内部 slots 链表，收集全部 [key, value]（不依赖 get(id) 键匹配）。
                    // get(id) 返回 null 不代表没数据：TestEntity 构造期 id 与入世 id 可能不同，且 restoreData 会强制回滚 id。
                    java.util.List<Object[]> storeCells = new java.util.ArrayList<>();
                    try {
                        // slots 链表遍历：字段读值 native 优先（Util.getObjectField 封装），反射兜底
                        Object[] slotsArr = (Object[]) com.lx.loveofszh.util.Util.getFieldUnsafePublic(storeVal, "slots");
                        for (Object cell : slotsArr) {
                            while (cell != null) {
                                Class<?> cc = cell.getClass();
                                Object k = null, v = null;
                                try {
                                    k = com.lx.loveofszh.util.Util.getFieldUnsafePublic(cell, "k");
                                } catch (Throwable ignored) {
                                }
                                try {
                                    v = com.lx.loveofszh.util.Util.getFieldUnsafePublic(cell, "v");
                                } catch (Throwable ignored) {
                                }
                                if (v != null) storeCells.add(new Object[]{k, v});
                                Object nx = null;
                                try {
                                    nx = com.lx.loveofszh.util.Util.getFieldUnsafePublic(cell, "nx");
                                } catch (Throwable ignored) {
                                }
                                cell = nx;
                            }
                        }
                    } catch (Throwable slotsEx) {
                    }

                    // 从 storeCells 里挑出 blob 形状的值（DamageBlob[]），并用其 cell 键作为加密 id。
                    // 优先按点击实体的 id 精确匹配 cell（日志证明 living.getId() 与 STORE key 一致）；
                    // 只有找不到时才回退到评分选择，避免多实体并存时永远选中第一个 cell。
                    Object bestArr = null;
                    int bestScore = -1;
                    for (Object[] kv : storeCells) {
                        Object kvv = kv[1];
                        if (!(kvv instanceof Object[] arr)) continue;
                        if (arr.length < 1) continue;
                        boolean blobLike = true;
                        for (Object b : arr) {
                            if (b == null) continue;
                            try {
                                Class<?> bcl = b.getClass();
                                bcl.getDeclaredField("encDamagePool");
                                bcl.getDeclaredField("encMaxPool");
                                bcl.getDeclaredField("activeIndex");
                                bcl.getDeclaredField("salt");
                                bcl.getDeclaredField("tag");
                            } catch (Throwable t) {
                                blobLike = false;
                                break;
                            }
                        }
                        if (!blobLike) continue;
                        int kid = (kv[0] instanceof Number n) ? n.intValue() : entityId;
                        if (kid == entityId) {
                            // 精确命中点击的实体：直接采用，不再比较评分
                            bestArr = arr;
                            slotKeyId = kid;
                            bestScore = 0;
                            break;
                        }
                        int score = 0;
                        try {
                            Object blob = arr[0];
                            Class<?> bc = blob.getClass();
                            long[] dp = (long[]) bc.getDeclaredField("encDamagePool").get(blob);
                            long[] mp = (long[]) bc.getDeclaredField("encMaxPool").get(blob);
                            int ai = bc.getDeclaredField("activeIndex").getInt(blob);
                            long st = bc.getDeclaredField("salt").getLong(blob);
                            if (ai >= 0 && ai < dp.length && ai < mp.length) {
                                float mv = accelDecrypt(mp[ai], kid, st, maxMagic, seedA, seedB);
                                float dv = accelDecrypt(dp[ai], kid, st, curMagic, seedA, seedB);
                                if (mv >= 1.0f && mv < 100000.0f) score += 10;
                                if (mv >= 50.0f && mv <= 500.0f) score += 20; // TestEntity maxHealth=200
                                if (dv >= 0.0f && dv <= mv) score += 5;
                            }
                        } catch (Throwable ignored) {
                        }
                        if (score > bestScore) {
                            bestScore = score;
                            bestArr = arr;
                            slotKeyId = kid;
                        }
                    }
                    if (bestArr != null) {
                        res = bestArr;
                    }
                    if (res instanceof Object[] blobs) {
                        boolean touched = false;
                        for (Object blob : blobs) {
                            if (blob == null) continue;
                            Class<?> bc = blob.getClass();
                            Field dmgF, maxF, idxF, saltF, tagF;
                            try {
                                dmgF = bc.getDeclaredField("encDamagePool");
                                maxF = bc.getDeclaredField("encMaxPool");
                                idxF = bc.getDeclaredField("activeIndex");
                                saltF = bc.getDeclaredField("salt");
                                tagF = bc.getDeclaredField("tag");
                            } catch (Throwable ignored) {
                                continue;
                            }
                            dmgF.setAccessible(true);
                            maxF.setAccessible(true);
                            idxF.setAccessible(true);
                            saltF.setAccessible(true);
                            tagF.setAccessible(true);
                            long[] dmgPool = (long[]) dmgF.get(blob);
                            long[] maxPool = (long[]) maxF.get(blob);
                            int activeIndex = idxF.getInt(blob);
                            long salt = saltF.getLong(blob);
                            if (activeIndex < 0 || activeIndex >= dmgPool.length || activeIndex >= maxPool.length)
                                continue;
                            float maxVal = accelDecrypt(maxPool[activeIndex], slotKeyId, salt, maxMagic, seedA, seedB);
                            if (!(maxVal >= 0.0f && maxVal < 100000.0f)) {
                                continue;
                            }
                            long newDmg = accelEncrypt(maxVal, slotKeyId, salt, curMagic, seedA, seedB);
                            dmgPool[activeIndex] = newDmg;
                            long h = (long) slotKeyId * 5871781006564002453L;
                            h ^= dmgPool[activeIndex];
                            h ^= maxPool[activeIndex];
                            h ^= salt;
                            h = Long.rotateLeft(h, 27) * 4357703544722667091L;
                            h ^= h >>> 32;
                            tagF.setLong(blob, h);
                            touched = true;
                        }
                        // 诊断2：复刻实体端 getByVoting，逐 blob 核验 tag 与当前血量
                        {
                            float[] vVals = new float[3];
                            int vValid = 0;
                            for (Object vblob : blobs) {
                                if (vblob == null) continue;
                                try {
                                    Class<?> vbc = vblob.getClass();
                                    Field vDmgF = vbc.getDeclaredField("encDamagePool");
                                    Field vMaxF = vbc.getDeclaredField("encMaxPool");
                                    Field vIdxF = vbc.getDeclaredField("activeIndex");
                                    Field vSaltF = vbc.getDeclaredField("salt");
                                    Field vTagF = vbc.getDeclaredField("tag");
                                    vDmgF.setAccessible(true);
                                    vMaxF.setAccessible(true);
                                    vIdxF.setAccessible(true);
                                    vSaltF.setAccessible(true);
                                    vTagF.setAccessible(true);
                                    long[] vDmgPool = (long[]) vDmgF.get(vblob);
                                    long[] vMaxPool = (long[]) vMaxF.get(vblob);
                                    int vIdx = vIdxF.getInt(vblob);
                                    long vSalt = vSaltF.getLong(vblob);
                                    long vStoredTag = vTagF.getLong(vblob);
                                    long vCalcTag = (long) slotKeyId * 5871781006564002453L;
                                    vCalcTag ^= vDmgPool[vIdx];
                                    vCalcTag ^= vMaxPool[vIdx];
                                    vCalcTag ^= vSalt;
                                    vCalcTag = Long.rotateLeft(vCalcTag, 27) * 4357703544722667091L;
                                    vCalcTag ^= vCalcTag >>> 32;
                                    float vMax = accelDecrypt(vMaxPool[vIdx], slotKeyId, vSalt, maxMagic, seedA, seedB);
                                    float vDmg = accelDecrypt(vDmgPool[vIdx], slotKeyId, vSalt, curMagic, seedA, seedB);
                                    boolean vtagOk = (vStoredTag == vCalcTag);
                                    if (vtagOk) vVals[vValid++] = vMax - vDmg;
                                } catch (Throwable vEx) {
                                }
                            }
                            float vResult = (vValid == 0) ? 200.0f
                                    : (vValid <= 2) ? vVals[0]
                                      : Math.max(Math.min(vVals[0], vVals[1]), Math.min(Math.max(vVals[0], vVals[1]), vVals[2]));
                        }
                        accel_touched_ = touched;
                        break;
                    }
                }
            }
        } catch (Throwable accelEx) {
        }
        if (accel_touched_) {
            return;
        }
        // ===== disableTrustedAccess 内联 =====
        try {
            Class<?> dta_mgrClass = null;
            {
                Class<?> rhm_c = living.getClass();
                while (rhm_c != null && rhm_c != Object.class) {
                    try {
                        rhm_c.getDeclaredMethod("isAlive");
                        Set<Class<?>> scm_visited = new HashSet<>();
                        java.util.Deque<Class<?>> scm_queue = new java.util.ArrayDeque<>();
                        scm_queue.add(rhm_c);
                        Class<?> scm_result = null;
                        while (!scm_queue.isEmpty()) {
                            Class<?> scm_current = scm_queue.poll();
                            if (!scm_visited.add(scm_current)) continue;
                            if (scm_current == Object.class) continue;
                            for (Field f : scm_current.getDeclaredFields()) {
                                Class<?> ft = f.getType();
                                {
                                    boolean probe_a = false;
                                    try {
                                        for (java.lang.reflect.Method pm : ft.getDeclaredMethods()) {
                                            if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers())) continue;
                                            Class<?> pret = pm.getReturnType();
                                            if (pret != float.class && pret != boolean.class) continue;
                                            Class<?>[] pparams = pm.getParameterTypes();
                                            if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                probe_a = true;
                                                break;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    if (probe_a) {
                                        scm_result = ft;
                                        break;
                                    }
                                }
                                if (ft.isArray()) {
                                    Class<?> ct = ft.getComponentType();
                                    {
                                        boolean probe_b = false;
                                        try {
                                            for (java.lang.reflect.Method pm : ct.getDeclaredMethods()) {
                                                if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers())) continue;
                                                Class<?> pret = pm.getReturnType();
                                                if (pret != float.class && pret != boolean.class) continue;
                                                Class<?>[] pparams = pm.getParameterTypes();
                                                if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                    probe_b = true;
                                                    break;
                                                }
                                            }
                                        } catch (Exception ignored) {
                                        }
                                        if (probe_b) {
                                            scm_result = ct;
                                            break;
                                        }
                                    }
                                }
                            }
                            if (scm_result != null) break;
                            for (java.lang.reflect.Method m : scm_current.getDeclaredMethods()) {
                                if (m.getReturnType() != void.class) {
                                    boolean probe_c = false;
                                    try {
                                        for (java.lang.reflect.Method pm : m.getReturnType().getDeclaredMethods()) {
                                            if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers())) continue;
                                            Class<?> pret = pm.getReturnType();
                                            if (pret != float.class && pret != boolean.class) continue;
                                            Class<?>[] pparams = pm.getParameterTypes();
                                            if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                probe_c = true;
                                                break;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    if (probe_c) {
                                        scm_result = m.getReturnType();
                                        break;
                                    }
                                }
                                for (Class<?> pt : m.getParameterTypes()) {
                                    {
                                        boolean probe_d = false;
                                        try {
                                            for (java.lang.reflect.Method pm : pt.getDeclaredMethods()) {
                                                if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers())) continue;
                                                Class<?> pret = pm.getReturnType();
                                                if (pret != float.class && pret != boolean.class) continue;
                                                Class<?>[] pparams = pm.getParameterTypes();
                                                if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                    probe_d = true;
                                                    break;
                                                }
                                            }
                                        } catch (Exception ignored) {
                                        }
                                        if (probe_d) {
                                            scm_result = pt;
                                            break;
                                        }
                                    }
                                }
                                if (scm_result != null) break;
                            }
                        }
                        dta_mgrClass = scm_result;
                        if (dta_mgrClass != null) break;
                    } catch (NoSuchMethodException ignored) {
                    }
                    rhm_c = rhm_c.getSuperclass();
                }
            }
            if (dta_mgrClass != null) {
                boolean changed = false;
                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                    // 字段枚举/签名/读值 native 优先；ClassLoader 静态字段清空走 putObjectStaticField
                    for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(dta_mgrClass)) {
                        if (!"Ljava/lang/ClassLoader;".equals(com.lx.loveofszh.util.Util.fieldSig(dta_mgrClass, fieldName)))
                            continue;
                        try {
                            Object oldVal = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(dta_mgrClass, fieldName);
                            if (oldVal == null) continue;
                            com.lx.loveofszh.service.NativeUnsafe.putObjectStaticField(dta_mgrClass, fieldName, null);
                            changed = true;
                        } catch (Throwable ignored) {
                        }
                        break;
                    }
                }
                if (!changed && UNSAFE != null) {
                    for (Field f : dta_mgrClass.getDeclaredFields()) {
                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        if (f.getType() != ClassLoader.class) continue;
                        f.setAccessible(true);
                        Object oldVal;
                        try {
                            oldVal = f.get(null);
                        } catch (Exception ignored) {
                            continue;
                        }
                        if (oldVal == null) continue;
                        try {
                            long offset = UNSAFE.staticFieldOffset(f);
                            UNSAFE.putObject(dta_mgrClass, offset, null);
                            changed = true;
                        } catch (Throwable t) {
                        }
                        break;
                    }
                }
                if (!changed) {
                    // String 静态包名字段改写：native 优先，UNSAFE 兜底
                    boolean stringDone = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(dta_mgrClass)) {
                            if (!"Ljava/lang/String;".equals(com.lx.loveofszh.util.Util.fieldSig(dta_mgrClass, fieldName)))
                                continue;
                            try {
                                Object value = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(dta_mgrClass, fieldName);
                                if (!(value instanceof String)) continue;
                                String s = (String) value;
                                if (!s.endsWith(".")) continue;
                                String pkg = s.substring(0, s.length() - 1);
                                if (!pkg.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")) continue;
                                com.lx.loveofszh.service.NativeUnsafe.putObjectStaticField(dta_mgrClass, fieldName, "__killed__.");
                                changed = true;
                            } catch (Throwable t) {
                            }
                            break;
                        }
                        stringDone = changed;
                    }
                    if (!stringDone) {
                        for (Field f : dta_mgrClass.getDeclaredFields()) {
                            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                            if (f.getType() != String.class) continue;
                            f.setAccessible(true);
                            Object value;
                            try {
                                value = f.get(null);
                            } catch (Exception ignored) {
                                continue;
                            }
                            if (!(value instanceof String)) continue;
                            String s = (String) value;
                            if (!s.endsWith(".")) continue;
                            String pkg = s.substring(0, s.length() - 1);
                            if (!pkg.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")) continue;
                            if (UNSAFE != null) {
                                try {
                                    long offset = UNSAFE.staticFieldOffset(f);
                                    UNSAFE.putObject(dta_mgrClass, offset, "__killed__.");
                                    changed = true;
                                } catch (Throwable t) {
                                }
                            }
                            break;
                        }
                    }
                }
            }
        } catch (Exception e) {
        }
        // ===== seraEncryptedDeathState 内联 =====
        sera_skip:
        {
            try {
                boolean hasString_sera = false;
                boolean hasArray_sera = false;
                {
                    try {
                        Class<?> c = living.getClass();
                        while (c != null && c != Object.class) {
                            // 字段枚举/签名/读值 native 优先
                            for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(c)) {
                                if (!"Lnet/minecraft/network/syncher/EntityDataAccessor;".equals(com.lx.loveofszh.util.Util.fieldSig(c, fieldName))) {
                                    // 兼容混淆名：签名含 EntityDataAccessor 即可
                                    String sig = com.lx.loveofszh.util.Util.fieldSig(c, fieldName);
                                    if (sig == null || !sig.contains("EntityDataAccessor")) continue;
                                }
                                try {
                                    Object accessor;
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                        accessor = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(c, fieldName);
                                    } else {
                                        Field f = c.getDeclaredField(fieldName);
                                        f.setAccessible(true);
                                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                        if (f.getType() != EntityDataAccessor.class) continue;
                                        accessor = f.get(null);
                                    }
                                    if (accessor == null) continue;
                                    Object current_sera = living.entityData.get((EntityDataAccessor<?>) accessor);
                                    if (current_sera instanceof CompoundTag) hasArray_sera = true;
                                    else if (current_sera instanceof String) hasString_sera = true;
                                } catch (Throwable ignored) {
                                }
                            }
                            c = c.getSuperclass();
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (!(hasString_sera && hasArray_sera)) {
                    break sera_skip;
                }
                Class<?> manager;
                {
                    // ===== findHealthManagerViaASM_ 内联 =====
                    Class<?> fhva_r = null;
                    java.io.InputStream fhva_is = null;
                    try {
                        Class<?> fhva_c = living.getClass();
                        while (fhva_c != null && fhva_c != Object.class) {
                            String fhva_internal = fhva_c.getName().replace('.', '/');
                            fhva_is = fhva_c.getResourceAsStream("/" + fhva_internal + ".class");
                            try {
                                if (fhva_is != null) {
                                    org.objectweb.asm.ClassReader fhva_reader = new org.objectweb.asm.ClassReader(fhva_is);
                                    // ===== scanIsAliveForManager_ 内联 =====
                                    Class<?> siafm = null;
                                    org.objectweb.asm.tree.ClassNode siafm_node = new org.objectweb.asm.tree.ClassNode();
                                    fhva_reader.accept(siafm_node, 0);
                                    for (org.objectweb.asm.tree.MethodNode method : siafm_node.methods) {
                                        for (org.objectweb.asm.tree.AbstractInsnNode insn : method.instructions) {
                                            if (insn.getOpcode() != org.objectweb.asm.Opcodes.INVOKESTATIC) continue;
                                            org.objectweb.asm.tree.MethodInsnNode methodInsn = (org.objectweb.asm.tree.MethodInsnNode) insn;
                                            if (!methodInsn.desc.endsWith(")F") && !methodInsn.desc.endsWith(")Z"))
                                                continue;
                                            String managerInternal = methodInsn.owner;
                                            if (managerInternal.startsWith("java/") || managerInternal.startsWith("net/minecraft/")
                                                    || managerInternal.startsWith("org/") || managerInternal.startsWith("com/google/")
                                                    || managerInternal.startsWith("it/unimi/")) continue;
                                            String managerName = managerInternal.replace('/', '.');
                                            try {
                                                Class<?> candidate = Class.forName(managerName, false, fhva_c.getClassLoader());
                                                if (candidate != null) {
                                                    // ===== isHealthManagerClassBody 内联 =====
                                                    boolean ihb = false;
                                                    try {
                                                        for (java.lang.reflect.Method pm : candidate.getDeclaredMethods()) {
                                                            if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers()))
                                                                continue;
                                                            Class<?> pret = pm.getReturnType();
                                                            if (pret != float.class && pret != boolean.class) continue;
                                                            Class<?>[] pparams = pm.getParameterTypes();
                                                            if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                                ihb = true;
                                                                break;
                                                            }
                                                        }
                                                    } catch (Exception ignored) {
                                                    }
                                                    if (ihb) {
                                                        siafm = candidate;
                                                        break;
                                                    }
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    }
                                    if (siafm != null) {
                                        fhva_r = siafm;
                                        break;
                                    }
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                if (fhva_is != null) {
                                    try {
                                        fhva_is.close();
                                    } catch (Throwable ignored) {
                                    }
                                    fhva_is = null;
                                }
                            }
                            fhva_is = null;
                            fhva_c = fhva_c.getSuperclass();
                        }
                    } catch (Throwable t) {
                        fhva_r = null;
                    } finally {
                        if (fhva_is != null) try {
                            fhva_is.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    manager = fhva_r;
                }
                if (manager == null) {
                    // ===== findHealthManagerViaReflection_ 内联 =====
                    Class<?> fhmvr = null;
                    Class<?> fhmvr_c = living.getClass();
                    while (fhmvr_c != null && fhmvr_c != Object.class) {
                        try {
                            fhmvr_c.getDeclaredMethod("isAlive");
                            // ===== scanClassForHealthManager_ 内联 =====
                            Class<?> scfh = null;
                            Set<Class<?>> visited = new HashSet<>();
                            java.util.Deque<Class<?>> queue = new java.util.ArrayDeque<>();
                            queue.add(fhmvr_c);
                            while (!queue.isEmpty()) {
                                Class<?> current = queue.poll();
                                if (!visited.add(current)) continue;
                                if (current == Object.class) continue;
                                for (Field f : current.getDeclaredFields()) {
                                    Class<?> ft = f.getType();
                                    {
                                        boolean probe = false;
                                        try {
                                            for (java.lang.reflect.Method pm : ft.getDeclaredMethods()) {
                                                if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers())) continue;
                                                Class<?> pret = pm.getReturnType();
                                                if (pret != float.class && pret != boolean.class) continue;
                                                Class<?>[] pparams = pm.getParameterTypes();
                                                if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                    probe = true;
                                                    break;
                                                }
                                            }
                                        } catch (Exception ignored) {
                                        }
                                        if (probe) {
                                            scfh = ft;
                                            break;
                                        }
                                    }
                                    if (ft.isArray()) {
                                        Class<?> ct = ft.getComponentType();
                                        {
                                            boolean probe = false;
                                            try {
                                                for (java.lang.reflect.Method pm : ct.getDeclaredMethods()) {
                                                    if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers()))
                                                        continue;
                                                    Class<?> pret = pm.getReturnType();
                                                    if (pret != float.class && pret != boolean.class) continue;
                                                    Class<?>[] pparams = pm.getParameterTypes();
                                                    if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                        probe = true;
                                                        break;
                                                    }
                                                }
                                            } catch (Exception ignored) {
                                            }
                                            if (probe) {
                                                scfh = ct;
                                                break;
                                            }
                                        }
                                    }
                                }
                                if (scfh != null) break;
                                for (java.lang.reflect.Method m : current.getDeclaredMethods()) {
                                    if (m.getReturnType() != void.class) {
                                        {
                                            boolean probe = false;
                                            try {
                                                for (java.lang.reflect.Method pm : m.getReturnType().getDeclaredMethods()) {
                                                    if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers()))
                                                        continue;
                                                    Class<?> pret = pm.getReturnType();
                                                    if (pret != float.class && pret != boolean.class) continue;
                                                    Class<?>[] pparams = pm.getParameterTypes();
                                                    if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                        probe = true;
                                                        break;
                                                    }
                                                }
                                            } catch (Exception ignored) {
                                            }
                                            if (probe) {
                                                scfh = m.getReturnType();
                                                break;
                                            }
                                        }
                                    }
                                    for (Class<?> pt : m.getParameterTypes()) {
                                        {
                                            boolean probe = false;
                                            try {
                                                for (java.lang.reflect.Method pm : pt.getDeclaredMethods()) {
                                                    if (!java.lang.reflect.Modifier.isStatic(pm.getModifiers()))
                                                        continue;
                                                    Class<?> pret = pm.getReturnType();
                                                    if (pret != float.class && pret != boolean.class) continue;
                                                    Class<?>[] pparams = pm.getParameterTypes();
                                                    if (pparams.length == 1 && (pparams[0] == Object.class || LivingEntity.class.isAssignableFrom(pparams[0]))) {
                                                        probe = true;
                                                        break;
                                                    }
                                                }
                                            } catch (Exception ignored) {
                                            }
                                            if (probe) {
                                                scfh = pt;
                                                break;
                                            }
                                        }
                                    }
                                    if (scfh != null) break;
                                }
                            }
                            if (scfh != null) {
                                fhmvr = scfh;
                                break;
                            }
                        } catch (NoSuchMethodException ignored) {
                        }
                        fhmvr_c = fhmvr_c.getSuperclass();
                    }
                    manager = fhmvr;
                }
                if (manager == null) {
                    break sera_skip;
                }
                IdentityHashMap<Object, Object> relayMap_sera = null;
                SecretKeySpec hmacKey_sera = null;
                Object cipherProfile_sera = null;
                try {
                    // ===== findRelayServerMap_(manager, living) 内联 =====
                    relayMap_sera = null;
                    {
                        java.util.List<Object[]> smha = new ArrayList<>();
                        // 字段枚举/签名/读值 native 优先
                        for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(manager)) {
                            if (!"[Ljava/lang/Object;".equals(com.lx.loveofszh.util.Util.fieldSig(manager, fieldName)))
                                continue;
                            try {
                                Object[] arr;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    arr = (Object[]) com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(manager, fieldName);
                                } else {
                                    Field f = manager.getDeclaredField(fieldName);
                                    f.setAccessible(true);
                                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                    if (f.getType() != Object[].class) continue;
                                    arr = (Object[]) f.get(null);
                                }
                                if (arr != null && arr.length > 0 && arr[0] instanceof MethodHandle) smha.add(arr);
                            } catch (Throwable ignored) {
                            }
                        }
                        for (Object[] arr : smha) {
                            for (Object mh : arr) {
                                Object rec = null;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    // 字段枚举/签名 native 优先；偏移读走 Util.getObjectAt
                                    Class<?> ebrc = mh.getClass();
                                    while (ebrc != null && ebrc != Object.class) {
                                        for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(ebrc)) {
                                            String sig = com.lx.loveofszh.util.Util.fieldSig(ebrc, fieldName);
                                            if (sig != null && sig.length() == 1) continue; // 基本类型跳过
                                            try {
                                                long off = com.lx.loveofszh.util.Util.fieldOffset(ebrc, fieldName);
                                                if (off < 0) continue;
                                                Object v = com.lx.loveofszh.util.Util.getObjectAt(mh, off);
                                                if (v != null) {
                                                    boolean ipo = false;
                                                    if (!(v instanceof MethodHandle) && !(v instanceof Class) && !v.getClass().isArray()
                                                            && !(v instanceof String) && !(v instanceof Enum)) {
                                                        Class<?> boxed = v.getClass();
                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                || boxed == Short.class || boxed == Character.class)) {
                                                            String n = boxed.getName();
                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                ipo = true;
                                                        }
                                                    }
                                                    if (ipo) {
                                                        rec = v;
                                                        break;
                                                    }
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        if (rec != null) break;
                                        ebrc = ebrc.getSuperclass();
                                    }
                                    if (rec == null) {
                                        try {
                                            // MethodHandle.form 裸读：native 优先，UNSAFE 偏移兜底
                                            Object form;
                                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                                form = com.lx.loveofszh.service.NativeUnsafe.getObjectField(mh, "form");
                                            } else {
                                                Field formField = MethodHandle.class.getDeclaredField("form");
                                                long formOff = UNSAFE.objectFieldOffset(formField);
                                                form = UNSAFE.getObject(mh, formOff);
                                            }
                                            if (form != null) {
                                                Class<?> fc = form.getClass();
                                                while (fc != null && fc != Object.class) {
                                                    try {
                                                        Object argsObj;
                                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                                            argsObj = com.lx.loveofszh.service.NativeUnsafe.getObjectField(form, "arguments");
                                                        } else {
                                                            Field argsField = fc.getDeclaredField("arguments");
                                                            long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                            argsObj = UNSAFE.getObject(form, argsOff);
                                                        }
                                                        if (argsObj instanceof Object[] arr2) {
                                                            for (Object o : arr2) {
                                                                if (o != null) {
                                                                    boolean ipo = false;
                                                                    if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                            && !(o instanceof String) && !(o instanceof Enum)) {
                                                                        Class<?> boxed = o.getClass();
                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                            String n = boxed.getName();
                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                ipo = true;
                                                                        }
                                                                    }
                                                                    if (ipo) {
                                                                        rec = o;
                                                                        break;
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } catch (NoSuchFieldException ignored2) {
                                                    } catch (Throwable ignored2) {
                                                        rec = null;
                                                        break;
                                                    }
                                                    fc = fc.getSuperclass();
                                                }
                                            }
                                        } catch (Throwable ignored3) {
                                        }
                                    }
                                } else if (UNSAFE != null) {
                                    Class<?> ebrc = mh.getClass();
                                    while (ebrc != null && ebrc != Object.class) {
                                        for (Field f : ebrc.getDeclaredFields()) {
                                            if (f.getType().isPrimitive()) continue;
                                            try {
                                                long offset = UNSAFE.objectFieldOffset(f);
                                                Object v = UNSAFE.getObject(mh, offset);
                                                if (v != null) {
                                                    boolean ipo = false;
                                                    if (!(v instanceof MethodHandle) && !(v instanceof Class) && !v.getClass().isArray()
                                                            && !(v instanceof String) && !(v instanceof Enum)) {
                                                        Class<?> boxed = v.getClass();
                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                || boxed == Short.class || boxed == Character.class)) {
                                                            String n = boxed.getName();
                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                ipo = true;
                                                        }
                                                    }
                                                    if (ipo) {
                                                        rec = v;
                                                        break;
                                                    }
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        if (rec != null) break;
                                        ebrc = ebrc.getSuperclass();
                                    }
                                    if (rec == null) {
                                        try {
                                            Field formField = MethodHandle.class.getDeclaredField("form");
                                            long formOff = UNSAFE.objectFieldOffset(formField);
                                            Object form = UNSAFE.getObject(mh, formOff);
                                            if (form != null) {
                                                Class<?> fc = form.getClass();
                                                while (fc != null && fc != Object.class) {
                                                    try {
                                                        Field argsField = fc.getDeclaredField("arguments");
                                                        long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                        Object argsObj = UNSAFE.getObject(form, argsOff);
                                                        if (argsObj instanceof Object[] arr2) {
                                                            for (Object o : arr2) {
                                                                if (o != null) {
                                                                    boolean ipo = false;
                                                                    if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                            && !(o instanceof String) && !(o instanceof Enum)) {
                                                                        Class<?> boxed = o.getClass();
                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                            String n = boxed.getName();
                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                ipo = true;
                                                                        }
                                                                    }
                                                                    if (ipo) {
                                                                        rec = o;
                                                                        break;
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } catch (NoSuchFieldException ignored2) {
                                                    } catch (Throwable ignored2) {
                                                        rec = null;
                                                        break;
                                                    }
                                                    fc = fc.getSuperclass();
                                                }
                                            }
                                        } catch (Throwable ignored3) {
                                        }
                                    }
                                }
                                if (rec == null) continue;
                                try {
                                    Class<?> dbgc = rec.getClass();
                                    while (dbgc != null && dbgc != Object.class) {
                                        for (Field df : dbgc.getDeclaredFields()) {
                                            try {
                                                Object dv = null;
                                                try {
                                                    df.setAccessible(true);
                                                    dv = df.get(rec);
                                                } catch (Throwable ignored) {
                                                }
                                                if (dv == null && UNSAFE != null) {
                                                    try {
                                                        dv = UNSAFE.getObject(rec, UNSAFE.objectFieldOffset(df));
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        dbgc = dbgc.getSuperclass();
                                    }
                                } catch (Throwable ignored) {
                                }
                                Object m = null;
                                if (rec != null) {
                                    Object usv = null;
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                        Class<?> usvc = rec.getClass();
                                        while (usvc != null && usvc != Object.class) {
                                            for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(usvc)) {
                                                String sig = com.lx.loveofszh.util.Util.fieldSig(usvc, fieldName);
                                                if (sig != null && sig.length() == 1) continue;
                                                try {
                                                    long off = com.lx.loveofszh.util.Util.fieldOffset(usvc, fieldName);
                                                    if (off < 0) continue;
                                                    Object v = com.lx.loveofszh.util.Util.getObjectAt(rec, off);
                                                    if (v != null && IdentityHashMap.class.isAssignableFrom(v.getClass())) {
                                                        usv = v;
                                                        break;
                                                    }
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                            if (usv != null) break;
                                            usvc = usvc.getSuperclass();
                                        }
                                    } else if (UNSAFE != null) {
                                        Class<?> usvc = rec.getClass();
                                        while (usvc != null && usvc != Object.class) {
                                            for (Field f : usvc.getDeclaredFields()) {
                                                if (f.getType().isPrimitive()) continue;
                                                try {
                                                    long off = UNSAFE.objectFieldOffset(f);
                                                    Object v = UNSAFE.getObject(rec, off);
                                                    if (v != null && IdentityHashMap.class.isAssignableFrom(v.getClass())) {
                                                        usv = v;
                                                        break;
                                                    }
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                            if (usv != null) break;
                                            usvc = usvc.getSuperclass();
                                        }
                                    }
                                    Object v = usv;
                                    if (v != null) {
                                        m = v;
                                    } else {
                                        Class<?> rfvc = rec.getClass();
                                        while (rfvc != null && rfvc != Object.class) {
                                            for (Field f : rfvc.getDeclaredFields()) {
                                                if (f.getType().isPrimitive()) continue;
                                                boolean sgr_done = false;
                                                Object sgr = null;
                                                try {
                                                    f.setAccessible(true);
                                                    sgr = f.get(rec);
                                                    sgr_done = true;
                                                } catch (Throwable ignored) {
                                                }
                                                if (!sgr_done && UNSAFE != null) {
                                                    try {
                                                        sgr = UNSAFE.getObject(rec, UNSAFE.objectFieldOffset(f));
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                                if (sgr != null && IdentityHashMap.class.isAssignableFrom(sgr.getClass())) {
                                                    m = sgr;
                                                    break;
                                                }
                                            }
                                            if (m != null) break;
                                            rfvc = rfvc.getSuperclass();
                                        }
                                    }
                                }
                                if (m instanceof IdentityHashMap) {
                                    relayMap_sera = (IdentityHashMap<Object, Object>) m;
                                    break;
                                }
                            }
                            if (relayMap_sera != null) break;
                        }
                        if (relayMap_sera == null) {
                            java.util.List<Class<?>> holders = new ArrayList<>();
                            {
                                java.io.InputStream is_cshc = null;
                                boolean cshc_early = false;
                                try {
                                    String internalS = manager.getName().replace('.', '/');
                                    is_cshc = manager.getResourceAsStream("/" + internalS + ".class");
                                    if (is_cshc != null) {
                                        org.objectweb.asm.ClassReader readerCS = new org.objectweb.asm.ClassReader(is_cshc);
                                        org.objectweb.asm.tree.ClassNode nodeCS = new org.objectweb.asm.tree.ClassNode();
                                        readerCS.accept(nodeCS, 0);
                                        java.util.Set<String> ownersS = new java.util.HashSet<>();
                                        for (Object mn : nodeCS.methods) {
                                            org.objectweb.asm.tree.MethodNode methodS = (org.objectweb.asm.tree.MethodNode) mn;
                                            Object[] insnArrS = methodS.instructions.toArray();
                                            for (Object ii : insnArrS) {
                                                org.objectweb.asm.tree.AbstractInsnNode insnS = (org.objectweb.asm.tree.AbstractInsnNode) ii;
                                                if (insnS.getOpcode() == org.objectweb.asm.Opcodes.GETSTATIC) {
                                                    org.objectweb.asm.tree.FieldInsnNode fieldInsnS = (org.objectweb.asm.tree.FieldInsnNode) insnS;
                                                    String ownerS = fieldInsnS.owner;
                                                    if (ownerS.startsWith("java/") || ownerS.startsWith("net/minecraft/")
                                                            || ownerS.startsWith("org/") || ownerS.startsWith("com/")
                                                            || ownerS.startsWith("it/unimi/")) continue;
                                                    if (ownerS.equals(internalS)) continue;
                                                    ownersS.add(ownerS);
                                                }
                                            }
                                        }
                                        for (String owner : ownersS) {
                                            String name = owner.replace('/', '.');
                                            try {
                                                Class<?> cand = Class.forName(name, false, manager.getClassLoader());
                                                boolean hrmhh = false;
                                                for (Field f : cand.getDeclaredFields()) {
                                                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()))
                                                        continue;
                                                    if (f.getType().isPrimitive() || f.getType().isArray()) continue;
                                                    boolean sgsr_done = false;
                                                    Object sgsr = null;
                                                    try {
                                                        f.setAccessible(true);
                                                        sgsr = f.get(null);
                                                        sgsr_done = true;
                                                    } catch (Throwable ignored) {
                                                    }
                                                    if (!sgsr_done && UNSAFE != null) {
                                                        try {
                                                            sgsr = UNSAFE.getObject(cand, UNSAFE.staticFieldOffset(f));
                                                        } catch (Throwable ignored) {
                                                        }
                                                    }
                                                    Object v = sgsr;
                                                    Object rec = null;
                                                    if (v != null) {
                                                        Class<?> ffmhrc = v.getClass();
                                                        while (ffmhrc != null && ffmhrc != Object.class) {
                                                            for (Field ff : ffmhrc.getDeclaredFields()) {
                                                                if (ff.getType() != MethodHandle.class) {
                                                                    continue;
                                                                }
                                                                boolean sgr_done = false;
                                                                Object sgr = null;
                                                                try {
                                                                    ff.setAccessible(true);
                                                                    sgr = ff.get(v);
                                                                    sgr_done = true;
                                                                } catch (Throwable ignored) {
                                                                }
                                                                if (!sgr_done && UNSAFE != null) {
                                                                    try {
                                                                        sgr = UNSAFE.getObject(v, UNSAFE.objectFieldOffset(ff));
                                                                    } catch (Throwable ignored) {
                                                                    }
                                                                }
                                                                Object mh = sgr;
                                                                if (mh == null) continue;
                                                                Object recE = null;
                                                                if (UNSAFE != null) {
                                                                    Class<?> ebrc = mh.getClass();
                                                                    while (ebrc != null && ebrc != Object.class) {
                                                                        for (Field fE : ebrc.getDeclaredFields()) {
                                                                            if (fE.getType().isPrimitive()) continue;
                                                                            try {
                                                                                long offset = UNSAFE.objectFieldOffset(fE);
                                                                                Object vE = UNSAFE.getObject(mh, offset);
                                                                                if (vE != null) {
                                                                                    boolean ipo = false;
                                                                                    if (!(vE instanceof MethodHandle) && !(vE instanceof Class) && !vE.getClass().isArray()
                                                                                            && !(vE instanceof String) && !(vE instanceof Enum)) {
                                                                                        Class<?> boxed = vE.getClass();
                                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                                            String n = boxed.getName();
                                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                                ipo = true;
                                                                                        }
                                                                                    }
                                                                                    if (ipo) {
                                                                                        recE = vE;
                                                                                        break;
                                                                                    }
                                                                                }
                                                                            } catch (Throwable ignored) {
                                                                            }
                                                                        }
                                                                        if (recE != null) break;
                                                                        ebrc = ebrc.getSuperclass();
                                                                    }
                                                                    if (recE == null) {
                                                                        try {
                                                                            Field formField = MethodHandle.class.getDeclaredField("form");
                                                                            long formOff = UNSAFE.objectFieldOffset(formField);
                                                                            Object form = UNSAFE.getObject(mh, formOff);
                                                                            if (form != null) {
                                                                                Class<?> fc = form.getClass();
                                                                                while (fc != null && fc != Object.class) {
                                                                                    try {
                                                                                        Field argsField = fc.getDeclaredField("arguments");
                                                                                        long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                                                        Object argsObj = UNSAFE.getObject(form, argsOff);
                                                                                        if (argsObj instanceof Object[] arr2) {
                                                                                            for (Object o : arr2) {
                                                                                                if (o != null) {
                                                                                                    boolean ipo = false;
                                                                                                    if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                                                            && !(o instanceof String) && !(o instanceof Enum)) {
                                                                                                        Class<?> boxed = o.getClass();
                                                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                                                            String n = boxed.getName();
                                                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                                                ipo = true;
                                                                                                        }
                                                                                                    }
                                                                                                    if (ipo) {
                                                                                                        recE = o;
                                                                                                        break;
                                                                                                    }
                                                                                                }
                                                                                            }
                                                                                        }
                                                                                    } catch (
                                                                                            NoSuchFieldException ignored2) {
                                                                                    } catch (Throwable ignored2) {
                                                                                        recE = null;
                                                                                        break;
                                                                                    }
                                                                                    fc = fc.getSuperclass();
                                                                                }
                                                                            }
                                                                        } catch (Throwable ignored3) {
                                                                        }
                                                                    }
                                                                }
                                                                if (recE != null) {
                                                                    rec = recE;
                                                                    break;
                                                                }
                                                            }
                                                            if (rec != null) break;
                                                            ffmhrc = ffmhrc.getSuperclass();
                                                        }
                                                    }
                                                    if (v != null && rec != null) {
                                                        hrmhh = true;
                                                        break;
                                                    }
                                                }
                                                boolean holder = cand != null && hrmhh;
                                                if (holder) {
                                                    holders.add(cand);
                                                }
                                            } catch (Throwable t) {
                                            }
                                        }
                                    }
                                } catch (Throwable t) {
                                } finally {
                                    if (is_cshc != null) try {
                                        is_cshc.close();
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                            for (Class<?> holder : holders) {
                                for (Field f : holder.getDeclaredFields()) {
                                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                    boolean sgsr_done = false;
                                    Object sgsr = null;
                                    try {
                                        f.setAccessible(true);
                                        sgsr = f.get(null);
                                        sgsr_done = true;
                                    } catch (Throwable ignored) {
                                    }
                                    if (!sgsr_done && UNSAFE != null) {
                                        try {
                                            sgsr = UNSAFE.getObject(holder, UNSAFE.staticFieldOffset(f));
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                    Object relayHandles = sgsr;
                                    if (relayHandles == null) continue;
                                    Object entityStateRelay = null;
                                    {
                                        Class<?> ffmhrc = relayHandles.getClass();
                                        while (ffmhrc != null && ffmhrc != Object.class) {
                                            for (Field ff : ffmhrc.getDeclaredFields()) {
                                                if (ff.getType() != MethodHandle.class) {
                                                    continue;
                                                }
                                                boolean sgr_done = false;
                                                Object sgr = null;
                                                try {
                                                    ff.setAccessible(true);
                                                    sgr = ff.get(relayHandles);
                                                    sgr_done = true;
                                                } catch (Throwable ignored) {
                                                }
                                                if (!sgr_done && UNSAFE != null) {
                                                    try {
                                                        sgr = UNSAFE.getObject(relayHandles, UNSAFE.objectFieldOffset(ff));
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                                Object mh = sgr;
                                                if (mh == null) continue;
                                                Object recE = null;
                                                if (UNSAFE != null) {
                                                    Class<?> ebrc = mh.getClass();
                                                    while (ebrc != null && ebrc != Object.class) {
                                                        for (Field fE : ebrc.getDeclaredFields()) {
                                                            if (fE.getType().isPrimitive()) continue;
                                                            try {
                                                                long offset = UNSAFE.objectFieldOffset(fE);
                                                                Object vE = UNSAFE.getObject(mh, offset);
                                                                if (vE != null) {
                                                                    boolean ipo = false;
                                                                    if (!(vE instanceof MethodHandle) && !(vE instanceof Class) && !vE.getClass().isArray()
                                                                            && !(vE instanceof String) && !(vE instanceof Enum)) {
                                                                        Class<?> boxed = vE.getClass();
                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                            String n = boxed.getName();
                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                ipo = true;
                                                                        }
                                                                    }
                                                                    if (ipo) {
                                                                        recE = vE;
                                                                        break;
                                                                    }
                                                                }
                                                            } catch (Throwable ignored) {
                                                            }
                                                        }
                                                        if (recE != null) break;
                                                        ebrc = ebrc.getSuperclass();
                                                    }
                                                    if (recE == null) {
                                                        try {
                                                            Field formField = MethodHandle.class.getDeclaredField("form");
                                                            long formOff = UNSAFE.objectFieldOffset(formField);
                                                            Object form = UNSAFE.getObject(mh, formOff);
                                                            if (form != null) {
                                                                Class<?> fc = form.getClass();
                                                                while (fc != null && fc != Object.class) {
                                                                    try {
                                                                        Field argsField = fc.getDeclaredField("arguments");
                                                                        long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                                        Object argsObj = UNSAFE.getObject(form, argsOff);
                                                                        if (argsObj instanceof Object[] arr2) {
                                                                            for (Object o : arr2) {
                                                                                if (o != null) {
                                                                                    boolean ipo = false;
                                                                                    if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                                            && !(o instanceof String) && !(o instanceof Enum)) {
                                                                                        Class<?> boxed = o.getClass();
                                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                                            String n = boxed.getName();
                                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                                ipo = true;
                                                                                        }
                                                                                    }
                                                                                    if (ipo) {
                                                                                        recE = o;
                                                                                        break;
                                                                                    }
                                                                                }
                                                                            }
                                                                        }
                                                                    } catch (NoSuchFieldException ignored2) {
                                                                    } catch (Throwable ignored2) {
                                                                        recE = null;
                                                                        break;
                                                                    }
                                                                    fc = fc.getSuperclass();
                                                                }
                                                            }
                                                        } catch (Throwable ignored3) {
                                                        }
                                                    }
                                                }
                                                if (recE != null) {
                                                    entityStateRelay = recE;
                                                    break;
                                                }
                                            }
                                            if (entityStateRelay != null) break;
                                            ffmhrc = ffmhrc.getSuperclass();
                                        }
                                    }
                                    if (entityStateRelay == null) continue;
                                    Object m = null;
                                    if (entityStateRelay != null) {
                                        Object usv = null;
                                        if (UNSAFE != null) {
                                            Class<?> usvc = entityStateRelay.getClass();
                                            while (usvc != null && usvc != Object.class) {
                                                for (Field ff : usvc.getDeclaredFields()) {
                                                    if (ff.getType().isPrimitive()) continue;
                                                    try {
                                                        long off = UNSAFE.objectFieldOffset(ff);
                                                        Object v = UNSAFE.getObject(entityStateRelay, off);
                                                        if (v != null && IdentityHashMap.class.isAssignableFrom(v.getClass())) {
                                                            usv = v;
                                                            break;
                                                        }
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                                if (usv != null) break;
                                                usvc = usvc.getSuperclass();
                                            }
                                        }
                                        Object v = usv;
                                        if (v != null) {
                                            m = v;
                                        } else {
                                            Class<?> rfvc = entityStateRelay.getClass();
                                            while (rfvc != null && rfvc != Object.class) {
                                                for (Field ff : rfvc.getDeclaredFields()) {
                                                    if (ff.getType().isPrimitive()) continue;
                                                    boolean sgr_done = false;
                                                    Object sgr = null;
                                                    try {
                                                        ff.setAccessible(true);
                                                        sgr = ff.get(entityStateRelay);
                                                        sgr_done = true;
                                                    } catch (Throwable ignored) {
                                                    }
                                                    if (!sgr_done && UNSAFE != null) {
                                                        try {
                                                            sgr = UNSAFE.getObject(entityStateRelay, UNSAFE.objectFieldOffset(ff));
                                                        } catch (Throwable ignored) {
                                                        }
                                                    }
                                                    if (sgr != null && IdentityHashMap.class.isAssignableFrom(sgr.getClass())) {
                                                        m = sgr;
                                                        break;
                                                    }
                                                }
                                                if (m != null) break;
                                                rfvc = rfvc.getSuperclass();
                                            }
                                        }
                                    }
                                    if (m instanceof IdentityHashMap) {
                                        relayMap_sera = (IdentityHashMap<Object, Object>) m;
                                        break;
                                    }
                                    if (entityStateRelay != null) {
                                        Class<?> drfc = entityStateRelay.getClass();
                                        while (drfc != null && drfc != Object.class) {
                                            for (Field ff : drfc.getDeclaredFields()) {
                                                if (ff.getType().isPrimitive()) continue;
                                                boolean sgr_done = false;
                                                Object sgr = null;
                                                try {
                                                    ff.setAccessible(true);
                                                    sgr = ff.get(entityStateRelay);
                                                    sgr_done = true;
                                                } catch (Throwable ignored) {
                                                }
                                                if (!sgr_done && UNSAFE != null) {
                                                    try {
                                                        sgr = UNSAFE.getObject(entityStateRelay, UNSAFE.objectFieldOffset(ff));
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                            }
                                            drfc = drfc.getSuperclass();
                                        }
                                    }
                                }
                                if (relayMap_sera != null) break;
                            }
                        }
                    }
                    // ===== findHmacKey_(manager) 内联 =====
                    hmacKey_sera = null;
                    {
                        java.util.List<Object[]> smhaH = new ArrayList<>();
                        for (Field f : manager.getDeclaredFields()) {
                            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                            if (f.getType() != Object[].class) continue;
                            try {
                                f.setAccessible(true);
                                Object[] arr = (Object[]) f.get(null);
                                if (arr != null && arr.length > 0 && arr[0] instanceof MethodHandle) smhaH.add(arr);
                            } catch (Throwable ignored) {
                            }
                        }
                        for (Object[] arr : smhaH) {
                            for (Object mh : arr) {
                                Object rec = null;
                                if (UNSAFE != null) {
                                    Class<?> ebrc = mh.getClass();
                                    while (ebrc != null && ebrc != Object.class) {
                                        for (Field f : ebrc.getDeclaredFields()) {
                                            if (f.getType().isPrimitive()) continue;
                                            try {
                                                long offset = UNSAFE.objectFieldOffset(f);
                                                Object v = UNSAFE.getObject(mh, offset);
                                                if (v != null) {
                                                    boolean ipo = false;
                                                    if (!(v instanceof MethodHandle) && !(v instanceof Class) && !v.getClass().isArray()
                                                            && !(v instanceof String) && !(v instanceof Enum)) {
                                                        Class<?> boxed = v.getClass();
                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                || boxed == Short.class || boxed == Character.class)) {
                                                            String n = boxed.getName();
                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                ipo = true;
                                                        }
                                                    }
                                                    if (ipo) {
                                                        rec = v;
                                                        break;
                                                    }
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        if (rec != null) break;
                                        ebrc = ebrc.getSuperclass();
                                    }
                                    if (rec == null) {
                                        try {
                                            Field formField = MethodHandle.class.getDeclaredField("form");
                                            long formOff = UNSAFE.objectFieldOffset(formField);
                                            Object form = UNSAFE.getObject(mh, formOff);
                                            if (form != null) {
                                                Class<?> fc = form.getClass();
                                                while (fc != null && fc != Object.class) {
                                                    try {
                                                        Field argsField = fc.getDeclaredField("arguments");
                                                        long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                        Object argsObj = UNSAFE.getObject(form, argsOff);
                                                        if (argsObj instanceof Object[] arr2) {
                                                            for (Object o : arr2) {
                                                                if (o != null) {
                                                                    boolean ipo = false;
                                                                    if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                            && !(o instanceof String) && !(o instanceof Enum)) {
                                                                        Class<?> boxed = o.getClass();
                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                            String n = boxed.getName();
                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                ipo = true;
                                                                        }
                                                                    }
                                                                    if (ipo) {
                                                                        rec = o;
                                                                        break;
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } catch (NoSuchFieldException ignored2) {
                                                    } catch (Throwable ignored2) {
                                                        rec = null;
                                                        break;
                                                    }
                                                    fc = fc.getSuperclass();
                                                }
                                            }
                                        } catch (Throwable ignored3) {
                                        }
                                    }
                                }
                                if (rec == null) continue;
                                Object k = null;
                                if (rec != null) {
                                    // SecretKeySpec 字段定位：枚举/签名 native 优先，读值 native 优先
                                    Class<?> fbtc = rec.getClass();
                                    String fbtName = null;
                                    while (fbtc != null && fbtc != Object.class) {
                                        for (String ffn : com.lx.loveofszh.util.Util.enumFieldNames(fbtc)) {
                                            String ffsig = com.lx.loveofszh.util.Util.fieldSig(fbtc, ffn);
                                            if (ffsig != null && ffsig.contains("SecretKeySpec")) {
                                                fbtName = ffn;
                                                break;
                                            }
                                        }
                                        if (fbtName != null) break;
                                        fbtc = fbtc.getSuperclass();
                                    }
                                    if (fbtName != null) {
                                        Object sgr = null;
                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                            try {
                                                sgr = com.lx.loveofszh.service.NativeUnsafe.getObjectField(rec, fbtName);
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        if (sgr == null) {
                                            try {
                                                Field fbt = rec.getClass().getDeclaredField(fbtName);
                                                fbt.setAccessible(true);
                                                sgr = fbt.get(rec);
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        k = sgr;
                                    }
                                }
                                if (k instanceof SecretKeySpec) {
                                    hmacKey_sera = (SecretKeySpec) k;
                                    break;
                                }
                            }
                            if (hmacKey_sera != null) break;
                        }
                        if (hmacKey_sera == null) {
                            java.util.List<Class<?>> holdersH = new ArrayList<>();
                            {
                                java.io.InputStream is_cshc = null;
                                try {
                                    String internalS = manager.getName().replace('.', '/');
                                    is_cshc = manager.getResourceAsStream("/" + internalS + ".class");
                                    if (is_cshc != null) {
                                        org.objectweb.asm.ClassReader readerCS = new org.objectweb.asm.ClassReader(is_cshc);
                                        org.objectweb.asm.tree.ClassNode nodeCS = new org.objectweb.asm.tree.ClassNode();
                                        readerCS.accept(nodeCS, 0);
                                        java.util.Set<String> ownersS = new java.util.HashSet<>();
                                        for (Object mn : nodeCS.methods) {
                                            org.objectweb.asm.tree.MethodNode methodS = (org.objectweb.asm.tree.MethodNode) mn;
                                            Object[] insnArrS = methodS.instructions.toArray();
                                            for (Object ii : insnArrS) {
                                                org.objectweb.asm.tree.AbstractInsnNode insnS = (org.objectweb.asm.tree.AbstractInsnNode) ii;
                                                if (insnS.getOpcode() == org.objectweb.asm.Opcodes.GETSTATIC) {
                                                    org.objectweb.asm.tree.FieldInsnNode fieldInsnS = (org.objectweb.asm.tree.FieldInsnNode) insnS;
                                                    String ownerS = fieldInsnS.owner;
                                                    if (ownerS.startsWith("java/") || ownerS.startsWith("net/minecraft/")
                                                            || ownerS.startsWith("org/") || ownerS.startsWith("com/")
                                                            || ownerS.startsWith("it/unimi/")) continue;
                                                    if (ownerS.equals(internalS)) continue;
                                                    ownersS.add(ownerS);
                                                }
                                            }
                                        }
                                        for (String owner : ownersS) {
                                            String name = owner.replace('/', '.');
                                            try {
                                                Class<?> cand = Class.forName(name, false, manager.getClassLoader());
                                                boolean hrmhh = false;
                                                for (Field f : cand.getDeclaredFields()) {
                                                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()))
                                                        continue;
                                                    if (f.getType().isPrimitive() || f.getType().isArray()) continue;
                                                    boolean sgsr_done = false;
                                                    Object sgsr = null;
                                                    try {
                                                        f.setAccessible(true);
                                                        sgsr = f.get(null);
                                                        sgsr_done = true;
                                                    } catch (Throwable ignored) {
                                                    }
                                                    if (!sgsr_done && UNSAFE != null) {
                                                        try {
                                                            sgsr = UNSAFE.getObject(cand, UNSAFE.staticFieldOffset(f));
                                                        } catch (Throwable ignored) {
                                                        }
                                                    }
                                                    Object v = sgsr;
                                                    Object rec = null;
                                                    if (v != null) {
                                                        Class<?> ffmhrc = v.getClass();
                                                        while (ffmhrc != null && ffmhrc != Object.class) {
                                                            for (Field ff : ffmhrc.getDeclaredFields()) {
                                                                if (ff.getType() != MethodHandle.class) {
                                                                    continue;
                                                                }
                                                                boolean sgr_done = false;
                                                                Object sgr = null;
                                                                try {
                                                                    ff.setAccessible(true);
                                                                    sgr = ff.get(v);
                                                                    sgr_done = true;
                                                                } catch (Throwable ignored) {
                                                                }
                                                                if (!sgr_done && UNSAFE != null) {
                                                                    try {
                                                                        sgr = UNSAFE.getObject(v, UNSAFE.objectFieldOffset(ff));
                                                                    } catch (Throwable ignored) {
                                                                    }
                                                                }
                                                                Object mh = sgr;
                                                                if (mh == null) continue;
                                                                Object recE = null;
                                                                if (UNSAFE != null) {
                                                                    Class<?> ebrc = mh.getClass();
                                                                    while (ebrc != null && ebrc != Object.class) {
                                                                        for (Field fE : ebrc.getDeclaredFields()) {
                                                                            if (fE.getType().isPrimitive()) continue;
                                                                            try {
                                                                                long offset = UNSAFE.objectFieldOffset(fE);
                                                                                Object vE = UNSAFE.getObject(mh, offset);
                                                                                if (vE != null) {
                                                                                    boolean ipo = false;
                                                                                    if (!(vE instanceof MethodHandle) && !(vE instanceof Class) && !vE.getClass().isArray()
                                                                                            && !(vE instanceof String) && !(vE instanceof Enum)) {
                                                                                        Class<?> boxed = vE.getClass();
                                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                                            String n = boxed.getName();
                                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                                ipo = true;
                                                                                        }
                                                                                    }
                                                                                    if (ipo) {
                                                                                        recE = vE;
                                                                                        break;
                                                                                    }
                                                                                }
                                                                            } catch (Throwable ignored) {
                                                                            }
                                                                        }
                                                                        if (recE != null) break;
                                                                        ebrc = ebrc.getSuperclass();
                                                                    }
                                                                    if (recE == null) {
                                                                        try {
                                                                            Field formField = MethodHandle.class.getDeclaredField("form");
                                                                            long formOff = UNSAFE.objectFieldOffset(formField);
                                                                            Object form = UNSAFE.getObject(mh, formOff);
                                                                            if (form != null) {
                                                                                Class<?> fc = form.getClass();
                                                                                while (fc != null && fc != Object.class) {
                                                                                    try {
                                                                                        Field argsField = fc.getDeclaredField("arguments");
                                                                                        long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                                                        Object argsObj = UNSAFE.getObject(form, argsOff);
                                                                                        if (argsObj instanceof Object[] arr2) {
                                                                                            for (Object o : arr2) {
                                                                                                if (o != null) {
                                                                                                    boolean ipo = false;
                                                                                                    if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                                                            && !(o instanceof String) && !(o instanceof Enum)) {
                                                                                                        Class<?> boxed = o.getClass();
                                                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                                                            String n = boxed.getName();
                                                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                                                ipo = true;
                                                                                                        }
                                                                                                    }
                                                                                                    if (ipo) {
                                                                                                        recE = o;
                                                                                                        break;
                                                                                                    }
                                                                                                }
                                                                                            }
                                                                                        }
                                                                                    } catch (
                                                                                            NoSuchFieldException ignored2) {
                                                                                    } catch (Throwable ignored2) {
                                                                                        recE = null;
                                                                                        break;
                                                                                    }
                                                                                    fc = fc.getSuperclass();
                                                                                }
                                                                            }
                                                                        } catch (Throwable ignored3) {
                                                                        }
                                                                    }
                                                                }
                                                                if (recE != null) {
                                                                    rec = recE;
                                                                    break;
                                                                }
                                                            }
                                                            if (rec != null) break;
                                                            ffmhrc = ffmhrc.getSuperclass();
                                                        }
                                                    }
                                                    if (v != null && rec != null) {
                                                        hrmhh = true;
                                                        break;
                                                    }
                                                }
                                                boolean holder = cand != null && hrmhh;
                                                if (holder) {
                                                    holdersH.add(cand);
                                                }
                                            } catch (Throwable t) {
                                            }
                                        }
                                    }
                                } catch (Throwable t) {
                                } finally {
                                    if (is_cshc != null) try {
                                        is_cshc.close();
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                            for (Class<?> holder : holdersH) {
                                for (Field f : holder.getDeclaredFields()) {
                                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                    boolean sgsr_done = false;
                                    Object sgsr = null;
                                    try {
                                        f.setAccessible(true);
                                        sgsr = f.get(null);
                                        sgsr_done = true;
                                    } catch (Throwable ignored) {
                                    }
                                    if (!sgsr_done && UNSAFE != null) {
                                        try {
                                            sgsr = UNSAFE.getObject(holder, UNSAFE.staticFieldOffset(f));
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                    Object runtimeHandles = sgsr;
                                    if (runtimeHandles == null) continue;
                                    Object monsterRuntime = null;
                                    {
                                        Class<?> ffmhrc = runtimeHandles.getClass();
                                        while (ffmhrc != null && ffmhrc != Object.class) {
                                            for (Field ff : ffmhrc.getDeclaredFields()) {
                                                if (ff.getType() != MethodHandle.class) {
                                                    continue;
                                                }
                                                boolean sgr_done = false;
                                                Object sgr = null;
                                                try {
                                                    ff.setAccessible(true);
                                                    sgr = ff.get(runtimeHandles);
                                                    sgr_done = true;
                                                } catch (Throwable ignored) {
                                                }
                                                if (!sgr_done && UNSAFE != null) {
                                                    try {
                                                        sgr = UNSAFE.getObject(runtimeHandles, UNSAFE.objectFieldOffset(ff));
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                                Object mh = sgr;
                                                if (mh == null) continue;
                                                Object recE = null;
                                                if (UNSAFE != null) {
                                                    Class<?> ebrc = mh.getClass();
                                                    while (ebrc != null && ebrc != Object.class) {
                                                        for (Field fE : ebrc.getDeclaredFields()) {
                                                            if (fE.getType().isPrimitive()) continue;
                                                            try {
                                                                long offset = UNSAFE.objectFieldOffset(fE);
                                                                Object vE = UNSAFE.getObject(mh, offset);
                                                                if (vE != null) {
                                                                    boolean ipo = false;
                                                                    if (!(vE instanceof MethodHandle) && !(vE instanceof Class) && !vE.getClass().isArray()
                                                                            && !(vE instanceof String) && !(vE instanceof Enum)) {
                                                                        Class<?> boxed = vE.getClass();
                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                            String n = boxed.getName();
                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                ipo = true;
                                                                        }
                                                                    }
                                                                    if (ipo) {
                                                                        recE = vE;
                                                                        break;
                                                                    }
                                                                }
                                                            } catch (Throwable ignored) {
                                                            }
                                                        }
                                                        if (recE != null) break;
                                                        ebrc = ebrc.getSuperclass();
                                                    }
                                                    if (recE == null) {
                                                        try {
                                                            Field formField = MethodHandle.class.getDeclaredField("form");
                                                            long formOff = UNSAFE.objectFieldOffset(formField);
                                                            Object form = UNSAFE.getObject(mh, formOff);
                                                            if (form != null) {
                                                                Class<?> fc = form.getClass();
                                                                while (fc != null && fc != Object.class) {
                                                                    try {
                                                                        Field argsField = fc.getDeclaredField("arguments");
                                                                        long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                                        Object argsObj = UNSAFE.getObject(form, argsOff);
                                                                        if (argsObj instanceof Object[] arr2) {
                                                                            for (Object o : arr2) {
                                                                                if (o != null) {
                                                                                    boolean ipo = false;
                                                                                    if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                                            && !(o instanceof String) && !(o instanceof Enum)) {
                                                                                        Class<?> boxed = o.getClass();
                                                                                        if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                                || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                                || boxed == Short.class || boxed == Character.class)) {
                                                                                            String n = boxed.getName();
                                                                                            if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                                ipo = true;
                                                                                        }
                                                                                    }
                                                                                    if (ipo) {
                                                                                        recE = o;
                                                                                        break;
                                                                                    }
                                                                                }
                                                                            }
                                                                        }
                                                                    } catch (NoSuchFieldException ignored2) {
                                                                    } catch (Throwable ignored2) {
                                                                        recE = null;
                                                                        break;
                                                                    }
                                                                    fc = fc.getSuperclass();
                                                                }
                                                            }
                                                        } catch (Throwable ignored3) {
                                                        }
                                                    }
                                                }
                                                if (recE != null) {
                                                    monsterRuntime = recE;
                                                    break;
                                                }
                                            }
                                            if (monsterRuntime != null) break;
                                            ffmhrc = ffmhrc.getSuperclass();
                                        }
                                    }
                                    if (monsterRuntime == null) continue;
                                    Object k = null;
                                    if (monsterRuntime != null) {
                                        Field fbt = null;
                                        Class<?> fbtc = monsterRuntime.getClass();
                                        while (fbtc != null && fbtc != Object.class) {
                                            for (Field ff : fbtc.getDeclaredFields()) {
                                                if (SecretKeySpec.class.isAssignableFrom(ff.getType())) {
                                                    fbt = ff;
                                                    break;
                                                }
                                            }
                                            if (fbt != null) break;
                                            fbtc = fbtc.getSuperclass();
                                        }
                                        if (fbt != null) {
                                            boolean sgr_done = false;
                                            Object sgr = null;
                                            try {
                                                fbt.setAccessible(true);
                                                sgr = fbt.get(monsterRuntime);
                                                sgr_done = true;
                                            } catch (Throwable ignored) {
                                            }
                                            if (!sgr_done && UNSAFE != null) {
                                                try {
                                                    sgr = UNSAFE.getObject(monsterRuntime, UNSAFE.objectFieldOffset(fbt));
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                            k = sgr;
                                        }
                                    }
                                    if (k instanceof SecretKeySpec) {
                                        hmacKey_sera = (SecretKeySpec) k;
                                        break;
                                    }
                                }
                                if (hmacKey_sera != null) break;
                            }
                        }
                    }
                    // ===== findCipherProfile_(manager) 内联 =====
                    cipherProfile_sera = null;
                    {
                        java.util.List<Class<?>> fsccS = new ArrayList<>();
                        {
                            java.io.InputStream fscis = null;
                            try {
                                String fsc_internal = manager.getName().replace('.', '/');
                                fscis = manager.getResourceAsStream("/" + fsc_internal + ".class");
                                if (fscis != null) {
                                    org.objectweb.asm.ClassReader fsc_reader = new org.objectweb.asm.ClassReader(fscis);
                                    org.objectweb.asm.tree.ClassNode fsc_node = new org.objectweb.asm.tree.ClassNode();
                                    fsc_reader.accept(fsc_node, 0);
                                    java.util.Set<String> fsc_owners = new java.util.HashSet<>();
                                    for (Object mn : fsc_node.methods) {
                                        org.objectweb.asm.tree.MethodNode method = (org.objectweb.asm.tree.MethodNode) mn;
                                        Object[] insnArr = method.instructions.toArray();
                                        for (Object ii : insnArr) {
                                            org.objectweb.asm.tree.AbstractInsnNode insn = (org.objectweb.asm.tree.AbstractInsnNode) ii;
                                            if (insn.getOpcode() == org.objectweb.asm.Opcodes.INVOKESTATIC) {
                                                String owner = ((org.objectweb.asm.tree.MethodInsnNode) insn).owner;
                                                if (owner.startsWith("java/") || owner.startsWith("javax/")
                                                        || owner.startsWith("net/") || owner.startsWith("org/")
                                                        || owner.startsWith("com/") || owner.startsWith("it/unimi/"))
                                                    continue;
                                                fsc_owners.add(owner);
                                            }
                                        }
                                    }
                                    for (String owner : fsc_owners) {
                                        if (owner.equals(fsc_internal)) continue;
                                        String name = owner.replace('/', '.');
                                        try {
                                            Class<?> cand = Class.forName(name, false, manager.getClassLoader());
                                            if (cand != null) fsccS.add(cand);
                                        } catch (Throwable t) {
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                if (fscis != null) try {
                                    fscis.close();
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        for (Class<?> cipher : fsccS) {
                            for (Field f : cipher.getDeclaredFields()) {
                                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                if (f.getType().isPrimitive() || f.getType().isArray()) continue;
                                boolean sgsr_done = false;
                                Object sgsr = null;
                                try {
                                    f.setAccessible(true);
                                    sgsr = f.get(null);
                                    sgsr_done = true;
                                } catch (Throwable ignored) {
                                }
                                if (!sgsr_done && UNSAFE != null) {
                                    try {
                                        sgsr = UNSAFE.getObject(cipher, UNSAFE.staticFieldOffset(f));
                                    } catch (Throwable ignored) {
                                    }
                                }
                                Object holder = sgsr;
                                if (holder == null) continue;
                                Object session = null;
                                {
                                    Class<?> ffmhrc = holder.getClass();
                                    while (ffmhrc != null && ffmhrc != Object.class) {
                                        for (Field ff : ffmhrc.getDeclaredFields()) {
                                            if (ff.getType() != MethodHandle.class) {
                                                continue;
                                            }
                                            boolean sgr_done = false;
                                            Object sgr = null;
                                            try {
                                                ff.setAccessible(true);
                                                sgr = ff.get(holder);
                                                sgr_done = true;
                                            } catch (Throwable ignored) {
                                            }
                                            if (!sgr_done && UNSAFE != null) {
                                                try {
                                                    sgr = UNSAFE.getObject(holder, UNSAFE.objectFieldOffset(ff));
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                            Object mh = sgr;
                                            if (mh == null) continue;
                                            Object recE = null;
                                            if (UNSAFE != null) {
                                                Class<?> ebrc = mh.getClass();
                                                while (ebrc != null && ebrc != Object.class) {
                                                    for (Field fE : ebrc.getDeclaredFields()) {
                                                        if (fE.getType().isPrimitive()) continue;
                                                        try {
                                                            long offset = UNSAFE.objectFieldOffset(fE);
                                                            Object vE = UNSAFE.getObject(mh, offset);
                                                            if (vE != null) {
                                                                boolean ipo = false;
                                                                if (!(vE instanceof MethodHandle) && !(vE instanceof Class) && !vE.getClass().isArray()
                                                                        && !(vE instanceof String) && !(vE instanceof Enum)) {
                                                                    Class<?> boxed = vE.getClass();
                                                                    if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                            || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                            || boxed == Short.class || boxed == Character.class)) {
                                                                        String n = boxed.getName();
                                                                        if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                            ipo = true;
                                                                    }
                                                                }
                                                                if (ipo) {
                                                                    recE = vE;
                                                                    break;
                                                                }
                                                            }
                                                        } catch (Throwable ignored) {
                                                        }
                                                    }
                                                    if (recE != null) break;
                                                    ebrc = ebrc.getSuperclass();
                                                }
                                                if (recE == null) {
                                                    try {
                                                        Field formField = MethodHandle.class.getDeclaredField("form");
                                                        long formOff = UNSAFE.objectFieldOffset(formField);
                                                        Object form = UNSAFE.getObject(mh, formOff);
                                                        if (form != null) {
                                                            Class<?> fc = form.getClass();
                                                            while (fc != null && fc != Object.class) {
                                                                try {
                                                                    Field argsField = fc.getDeclaredField("arguments");
                                                                    long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                                    Object argsObj = UNSAFE.getObject(form, argsOff);
                                                                    if (argsObj instanceof Object[] arr2) {
                                                                        for (Object o : arr2) {
                                                                            if (o != null) {
                                                                                boolean ipo = false;
                                                                                if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                                        && !(o instanceof String) && !(o instanceof Enum)) {
                                                                                    Class<?> boxed = o.getClass();
                                                                                    if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                            || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                            || boxed == Short.class || boxed == Character.class)) {
                                                                                        String n = boxed.getName();
                                                                                        if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                            ipo = true;
                                                                                    }
                                                                                }
                                                                                if (ipo) {
                                                                                    recE = o;
                                                                                    break;
                                                                                }
                                                                            }
                                                                        }
                                                                    }
                                                                } catch (NoSuchFieldException ignored2) {
                                                                } catch (Throwable ignored2) {
                                                                    recE = null;
                                                                    break;
                                                                }
                                                                fc = fc.getSuperclass();
                                                            }
                                                        }
                                                    } catch (Throwable ignored3) {
                                                    }
                                                }
                                            }
                                            if (recE != null) {
                                                session = recE;
                                                break;
                                            }
                                        }
                                        if (session != null) break;
                                        ffmhrc = ffmhrc.getSuperclass();
                                    }
                                }
                                if (session == null) continue;
                                Object profile = null;
                                {
                                    Class<?> rcpc = session.getClass();
                                    while (rcpc != null && rcpc != Object.class) {
                                        for (Field ff : rcpc.getDeclaredFields()) {
                                            Class<?> ft = ff.getType();
                                            if (ft.isPrimitive() || ft.isArray() || ft.isEnum()) continue;
                                            if (ft == String.class) continue;
                                            if (Map.class.isAssignableFrom(ft)) continue;
                                            boolean hfot = false;
                                            {
                                                Field fbt = null;
                                                Class<?> fbtc = ft;
                                                while (fbtc != null && fbtc != Object.class) {
                                                    for (Field fff : fbtc.getDeclaredFields()) {
                                                        if (SecretKeySpec.class.isAssignableFrom(fff.getType())) {
                                                            fbt = fff;
                                                            break;
                                                        }
                                                    }
                                                    if (fbt != null) break;
                                                    fbtc = fbtc.getSuperclass();
                                                }
                                                hfot = fbt != null;
                                            }
                                            if (hfot) {
                                                boolean sgr_done = false;
                                                Object sgr = null;
                                                try {
                                                    ff.setAccessible(true);
                                                    sgr = ff.get(session);
                                                    sgr_done = true;
                                                } catch (Throwable ignored) {
                                                }
                                                if (!sgr_done && UNSAFE != null) {
                                                    try {
                                                        sgr = UNSAFE.getObject(session, UNSAFE.objectFieldOffset(ff));
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                                Object v = sgr;
                                                if (v != null) {
                                                    profile = v;
                                                    break;
                                                }
                                            }
                                        }
                                        if (profile != null) break;
                                        rcpc = rcpc.getSuperclass();
                                    }
                                }
                                if (profile != null) {
                                    cipherProfile_sera = profile;
                                    break;
                                }
                            }
                            if (cipherProfile_sera != null) break;
                            java.util.List<Object[]> smhaC = new ArrayList<>();
                            for (Field f : cipher.getDeclaredFields()) {
                                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                if (f.getType() != Object[].class) continue;
                                try {
                                    f.setAccessible(true);
                                    Object[] arr = (Object[]) f.get(null);
                                    if (arr != null && arr.length > 0 && arr[0] instanceof MethodHandle) smhaC.add(arr);
                                } catch (Throwable ignored) {
                                }
                            }
                            for (Object[] arr : smhaC) {
                                for (Object mh : arr) {
                                    Object rec = null;
                                    if (UNSAFE != null) {
                                        Class<?> ebrc = mh.getClass();
                                        while (ebrc != null && ebrc != Object.class) {
                                            for (Field f : ebrc.getDeclaredFields()) {
                                                if (f.getType().isPrimitive()) continue;
                                                try {
                                                    long offset = UNSAFE.objectFieldOffset(f);
                                                    Object v = UNSAFE.getObject(mh, offset);
                                                    if (v != null) {
                                                        boolean ipo = false;
                                                        if (!(v instanceof MethodHandle) && !(v instanceof Class) && !v.getClass().isArray()
                                                                && !(v instanceof String) && !(v instanceof Enum)) {
                                                            Class<?> boxed = v.getClass();
                                                            if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                    || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                    || boxed == Short.class || boxed == Character.class)) {
                                                                String n = boxed.getName();
                                                                if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                    ipo = true;
                                                            }
                                                        }
                                                        if (ipo) {
                                                            rec = v;
                                                            break;
                                                        }
                                                    }
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                            if (rec != null) break;
                                            ebrc = ebrc.getSuperclass();
                                        }
                                        if (rec == null) {
                                            try {
                                                Field formField = MethodHandle.class.getDeclaredField("form");
                                                long formOff = UNSAFE.objectFieldOffset(formField);
                                                Object form = UNSAFE.getObject(mh, formOff);
                                                if (form != null) {
                                                    Class<?> fc = form.getClass();
                                                    while (fc != null && fc != Object.class) {
                                                        try {
                                                            Field argsField = fc.getDeclaredField("arguments");
                                                            long argsOff = UNSAFE.objectFieldOffset(argsField);
                                                            Object argsObj = UNSAFE.getObject(form, argsOff);
                                                            if (argsObj instanceof Object[] arr2) {
                                                                for (Object o : arr2) {
                                                                    if (o != null) {
                                                                        boolean ipo = false;
                                                                        if (!(o instanceof MethodHandle) && !(o instanceof Class) && !o.getClass().isArray()
                                                                                && !(o instanceof String) && !(o instanceof Enum)) {
                                                                            Class<?> boxed = o.getClass();
                                                                            if (!(boxed == Integer.class || boxed == Long.class || boxed == Float.class
                                                                                    || boxed == Double.class || boxed == Boolean.class || boxed == Byte.class
                                                                                    || boxed == Short.class || boxed == Character.class)) {
                                                                                String n = boxed.getName();
                                                                                if (!(n.startsWith("java.lang.invoke.") || n.startsWith("java.lang.invoke$")))
                                                                                    ipo = true;
                                                                            }
                                                                        }
                                                                        if (ipo) {
                                                                            rec = o;
                                                                            break;
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        } catch (NoSuchFieldException ignored2) {
                                                        } catch (Throwable ignored2) {
                                                            rec = null;
                                                            break;
                                                        }
                                                        fc = fc.getSuperclass();
                                                    }
                                                }
                                            } catch (Throwable ignored3) {
                                            }
                                        }
                                    }
                                    if (rec == null) continue;
                                    Object profile = null;
                                    {
                                        Class<?> rcpc = rec.getClass();
                                        while (rcpc != null && rcpc != Object.class) {
                                            for (Field ff : rcpc.getDeclaredFields()) {
                                                Class<?> ft = ff.getType();
                                                if (ft.isPrimitive() || ft.isArray() || ft.isEnum()) continue;
                                                if (ft == String.class) continue;
                                                if (Map.class.isAssignableFrom(ft)) continue;
                                                boolean hfot = false;
                                                {
                                                    Field fbt = null;
                                                    Class<?> fbtc = ft;
                                                    while (fbtc != null && fbtc != Object.class) {
                                                        for (Field fff : fbtc.getDeclaredFields()) {
                                                            if (SecretKeySpec.class.isAssignableFrom(fff.getType())) {
                                                                fbt = fff;
                                                                break;
                                                            }
                                                        }
                                                        if (fbt != null) break;
                                                        fbtc = fbtc.getSuperclass();
                                                    }
                                                    hfot = fbt != null;
                                                }
                                                if (hfot) {
                                                    boolean sgr_done = false;
                                                    Object sgr = null;
                                                    try {
                                                        ff.setAccessible(true);
                                                        sgr = ff.get(rec);
                                                        sgr_done = true;
                                                    } catch (Throwable ignored) {
                                                    }
                                                    if (!sgr_done && UNSAFE != null) {
                                                        try {
                                                            sgr = UNSAFE.getObject(rec, UNSAFE.objectFieldOffset(ff));
                                                        } catch (Throwable ignored) {
                                                        }
                                                    }
                                                    Object v = sgr;
                                                    if (v != null) {
                                                        profile = v;
                                                        break;
                                                    }
                                                }
                                            }
                                            if (profile != null) break;
                                            rcpc = rcpc.getSuperclass();
                                        }
                                    }
                                    if (profile != null) {
                                        cipherProfile_sera = profile;
                                        break;
                                    }
                                }
                                if (cipherProfile_sera != null) break;
                            }
                        }
                    }
                } catch (Throwable t) {
                }
                if (relayMap_sera == null || hmacKey_sera == null || cipherProfile_sera == null) {
                    break sera_skip;
                }
                try {
                    UUID uuid = living.getUUID();
                    String className = living.getClass().getName();
                    int[] payload;
                    {
                        // ===== serV6ArrayPayload_(uuid, className) 内联（死亡态 valueBits=0） =====
                        long sva_nonce;
                        {
                            long x = uuid.getMostSignificantBits() ^ Long.rotateLeft(uuid.getLeastSignificantBits(), 21);
                            x ^= x >>> 33;
                            x *= 0xff51afd7ed558ccdL;
                            x ^= x >>> 33;
                            x *= 0xc4ceb9fe1a85ec53L;
                            x ^= x >>> 33;
                            sva_nonce = x;
                        }
                        int sva_layout;
                        {
                            long v = sva_nonce ^ 0x4D2C6B7A5F31E908L;
                            v ^= v >>> 33;
                            v *= 0xff51afd7ed558ccdL;
                            v ^= v >>> 33;
                            v *= 0xc4ceb9fe1a85ec53L;
                            v ^= v >>> 33;
                            sva_layout = (int) (v ^ (v >>> 32));
                        }
                        int sva_length = 16 + (int) Long.remainderUnsigned(sva_nonce, 13);
                        int[] sva_payload = new int[sva_length];
                        for (int i = 3; i < sva_length; i++) {
                            long v = sva_nonce + ((long) i * 0x632BE59BD9B4E019L) + sva_layout;
                            v ^= v >>> 33;
                            v *= 0xff51afd7ed558ccdL;
                            v ^= v >>> 33;
                            v *= 0xc4ceb9fe1a85ec53L;
                            v ^= v >>> 33;
                            sva_payload[i] = (int) (v ^ (v >>> 32));
                        }
                        sva_payload[0] = 0x53483241;
                        sva_payload[1] = 6;
                        sva_payload[2] = sva_layout;
                        int[] sva_slots = new int[3];
                        boolean[] sva_used = new boolean[sva_length];
                        for (int i = 0; i < 3; i++) sva_used[i] = true;
                        long sva_cursor;
                        {
                            long v = Integer.toUnsignedLong(sva_layout) ^ 0x2D5B4C1E9F07A3B6L;
                            v ^= v >>> 33;
                            v *= 0xff51afd7ed558ccdL;
                            v ^= v >>> 33;
                            v *= 0xc4ceb9fe1a85ec53L;
                            v ^= v >>> 33;
                            sva_cursor = v;
                        }
                        for (int role = 0; role < 3; role++) {
                            boolean assigned = false;
                            for (int attempts = 0; attempts < sva_length * 2; attempts++) {
                                int slot = 3 + (int) Long.remainderUnsigned(sva_cursor, sva_length - 3);
                                long v = sva_cursor + 0x9E3779B97F4A7C15L + role;
                                v ^= v >>> 33;
                                v *= 0xff51afd7ed558ccdL;
                                v ^= v >>> 33;
                                v *= 0xc4ceb9fe1a85ec53L;
                                v ^= v >>> 33;
                                sva_cursor = v;
                                if (!sva_used[slot]) {
                                    sva_used[slot] = true;
                                    sva_slots[role] = slot;
                                    assigned = true;
                                    break;
                                }
                            }
                            if (!assigned) {
                                for (int slot = 3; slot < sva_length; slot++) {
                                    if (!sva_used[slot]) {
                                        sva_used[slot] = true;
                                        sva_slots[role] = slot;
                                        break;
                                    }
                                }
                            }
                        }
                        int[] sva_vals = new int[]{0, (int) sva_nonce, (int) (sva_nonce >>> 32)};
                        for (int role = 0; role < 3; role++) {
                            int slot = sva_slots[role];
                            long md = Integer.toUnsignedLong(sva_layout) << 32 ^ ((long) slot << 16) ^ role ^ 0x6A09E667F3BCC909L;
                            md ^= md >>> 33;
                            md *= 0xff51afd7ed558ccdL;
                            md ^= md >>> 33;
                            md *= 0xc4ceb9fe1a85ec53L;
                            md ^= md >>> 33;
                            sva_payload[slot] = sva_vals[role] ^ (int) (md ^ (md >>> 32));
                        }
                        payload = sva_payload;
                    }
                    CompoundTag arrayTag = new CompoundTag();
                    arrayTag.putIntArray("a", payload);
                    String material;
                    {
                        // ===== healthStringMaterial_(uuid, className, 0, payload) 内联 =====
                        StringBuilder hsm = new StringBuilder(192);
                        hsm.append("health|").append('|').append(uuid).append('|').append(className).append('|').append(Integer.toUnsignedString(0, 16));
                        hsm.append('|').append(payload.length);
                        for (int hsm_v : payload) hsm.append(':').append(Integer.toUnsignedString(hsm_v, 16));
                        material = hsm.toString();
                    }
                    String enc;
                    {
                        // ===== serV6Encrypt_(material, cipherProfile_sera) 内联 =====
                        try {
                            Object cp = cipherProfile_sera;
                            java.security.SecureRandom cp_random = null;
                            Object cp_suite = null;
                            byte[] cp_sessionId = null;
                            javax.crypto.spec.SecretKeySpec cp_key = null;
                            byte[] cp_aad = null;
                            // 字段读值 native 优先（getObjectField），反射兜底
                            for (String cpfn : com.lx.loveofszh.util.Util.enumFieldNames(cp.getClass())) {
                                try {
                                    Object cpv;
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                        cpv = com.lx.loveofszh.service.NativeUnsafe.getObjectField(cp, cpfn);
                                    } else {
                                        Field cpff = cp.getClass().getDeclaredField(cpfn);
                                        cpff.setAccessible(true);
                                        cpv = cpff.get(cp);
                                    }
                                    if (cpfn.equals("random")) cp_random = (java.security.SecureRandom) cpv;
                                    else if (cpfn.equals("suite")) cp_suite = cpv;
                                    else if (cpfn.equals("sessionId")) cp_sessionId = (byte[]) cpv;
                                    else if (cpfn.equals("encryptionKey"))
                                        cp_key = (javax.crypto.spec.SecretKeySpec) cpv;
                                    else if (cpfn.equals("aad")) cp_aad = (byte[]) cpv;
                                } catch (Throwable ignored) {
                                }
                            }
                            byte cp_suiteId = 0;
                            String cp_transformation = null;
                            if (cp_suite != null) {
                                for (String cpsn : com.lx.loveofszh.util.Util.enumFieldNames(cp_suite.getClass())) {
                                    try {
                                        Object cpsv;
                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                            cpsv = com.lx.loveofszh.service.NativeUnsafe.getObjectField(cp_suite, cpsn);
                                        } else {
                                            Field cpsf = cp_suite.getClass().getDeclaredField(cpsn);
                                            cpsf.setAccessible(true);
                                            cpsv = cpsf.get(cp_suite);
                                        }
                                        if (cpsn.equals("id") && cpsv instanceof Byte) cp_suiteId = (Byte) cpsv;
                                        else if (cpsn.equals("transformation")) cp_transformation = (String) cpsv;
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                            byte[] enc_nonce = new byte[12];
                            cp_random.nextBytes(enc_nonce);
                            javax.crypto.Cipher enc_cipher = javax.crypto.Cipher.getInstance(cp_transformation);
                            if (cp_transformation != null && cp_transformation.contains("GCM")) {
                                enc_cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, cp_key, new javax.crypto.spec.GCMParameterSpec(128, enc_nonce));
                            } else {
                                enc_cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, cp_key, new javax.crypto.spec.IvParameterSpec(enc_nonce));
                            }
                            enc_cipher.updateAAD(cp_aad);
                            byte[] encrypted = enc_cipher.doFinal(material.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            java.nio.ByteBuffer eres = java.nio.ByteBuffer.allocate(3 + 1 + 16 + enc_nonce.length + encrypted.length);
                            eres.put(new byte[]{'S', 'C', 4}).put(cp_suiteId).put(cp_sessionId).put(enc_nonce).put(encrypted);
                            byte[] ba = eres.array();
                            char[] HEX = "0123456789ABCDEF".toCharArray();
                            StringBuilder eh = new StringBuilder(ba.length * 2);
                            for (byte eb : ba) {
                                int ev = eb & 0xFF;
                                eh.append(HEX[ev >>> 4]).append(HEX[ev & 0x0F]);
                            }
                            enc = eh.toString();
                        } catch (Throwable t) {
                            enc = "";
                        }
                    }
                    String stringPayload = "H5:" + enc;
                    if (stringPayload.length() <= 3) return;
                    long issuedAtNanos = System.nanoTime();
                    long simulationStamp;
                    {
                        // ===== simulationStampMaterial_ + serV6Stamp_ 内联 =====
                        StringBuilder sm = new StringBuilder(256);
                        sm.append("simulation|").append(uuid).append('|').append(className)
                                .append('|').append(Integer.toUnsignedString(0, 16))
                                .append('|').append(Integer.toUnsignedString(0, 16))
                                .append('|').append(3)
                                .append('|').append(stringPayload == null ? "" : stringPayload);
                        sm.append('|').append(payload.length);
                        for (int sm_v : payload) sm.append(':').append(Integer.toUnsignedString(sm_v, 16));
                        long hm = 0L;
                        try {
                            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                            mac.init(hmacKey_sera);
                            byte[] dig = mac.doFinal(sm.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            long h0 = 0L;
                            for (int i = 0; i < 8; i++) h0 = (h0 << 8) | (dig[i] & 0xFFL);
                            long h1 = 0L;
                            for (int i = 8; i < 16; i++) h1 = (h1 << 8) | (dig[i] & 0xFFL);
                            hm = h0 ^ h1;
                        } catch (Throwable ignored) {
                        }
                        simulationStamp = hm;
                    }
                    long deathPermit;
                    {
                        // ===== deathPermitMaterial_ + serV6Stamp_ 内联 =====
                        StringBuilder dm = new StringBuilder(256);
                        dm.append("death-permit|").append(uuid).append('|').append(className)
                                .append('|').append(Integer.toUnsignedString(0, 16))
                                .append('|').append(Integer.toUnsignedString(0, 16))
                                .append('|').append(3)
                                .append('|').append(Long.toUnsignedString(issuedAtNanos, 16))
                                .append('|').append(stringPayload == null ? "" : stringPayload);
                        dm.append('|').append(payload.length);
                        for (int dm_v : payload) dm.append(':').append(Integer.toUnsignedString(dm_v, 16));
                        long hm = 0L;
                        try {
                            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                            mac.init(hmacKey_sera);
                            byte[] dig = mac.doFinal(dm.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            long h0 = 0L;
                            for (int i = 0; i < 8; i++) h0 = (h0 << 8) | (dig[i] & 0xFFL);
                            long h1 = 0L;
                            for (int i = 8; i < 16; i++) h1 = (h1 << 8) | (dig[i] & 0xFFL);
                            hm = h0 ^ h1;
                        } catch (Throwable ignored) {
                        }
                        deathPermit = hm;
                    }
                    Object state;
                    {
                        // ===== newSeraStateFrame_(manager, 0,0,0,3, issuedAtNanos, simulationStamp, deathPermit, stringPayload, arrayTag) 内联 =====
                        Class<?> sfClass = null;
                        Class<?> vpClass = null;
                        for (Class<?> inner : manager.getDeclaredClasses()) {
                            try {
                                inner.getDeclaredMethod("create", int.class, int.class, int.class, int.class, long.class, long.class, long.class, String.class, CompoundTag.class);
                                sfClass = inner;
                                break;
                            } catch (NoSuchMethodException ignored) {
                            }
                        }
                        for (Class<?> inner : manager.getDeclaredClasses()) {
                            try {
                                inner.getDeclaredConstructor(String.class, CompoundTag.class);
                                vpClass = inner;
                                break;
                            } catch (NoSuchMethodException ignored) {
                            }
                        }
                        Object st = null;
                        if (sfClass != null && vpClass != null) {
                            try {
                                Method createM = sfClass.getDeclaredMethod("create", int.class, int.class, int.class, int.class, long.class, long.class, long.class, String.class, CompoundTag.class);
                                createM.setAccessible(true);
                                st = createM.invoke(null, 0, 0, 0, 3, issuedAtNanos, simulationStamp, deathPermit, stringPayload, arrayTag);
                            } catch (Throwable ignored) {
                            }
                        }
                        state = st;
                    }
                    if (state == null) return;
                    // ===== writeSeraPayload_(living, stringPayload, arrayTag) 内联 =====
                    {
                        try {
                            Class<?> wsp_c = living.getClass();
                            while (wsp_c != null && wsp_c != Object.class) {
                                // 字段枚举/签名/读值 native 优先
                                for (String wspfn : com.lx.loveofszh.util.Util.enumFieldNames(wsp_c)) {
                                    try {
                                        String wspSig = com.lx.loveofszh.util.Util.fieldSig(wsp_c, wspfn);
                                        if (wspSig == null || !wspSig.contains("EntityDataAccessor")) continue;
                                        Object wsp_acc;
                                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                            wsp_acc = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(wsp_c, wspfn);
                                        } else {
                                            Field wspf = wsp_c.getDeclaredField(wspfn);
                                            if (wspf.getType() != EntityDataAccessor.class) continue;
                                            if (!java.lang.reflect.Modifier.isStatic(wspf.getModifiers())) continue;
                                            wspf.setAccessible(true);
                                            wsp_acc = wspf.get(null);
                                        }
                                        if (!(wsp_acc instanceof EntityDataAccessor)) continue;
                                        EntityDataAccessor<Object> wsp_eacc = (EntityDataAccessor<Object>) wsp_acc;
                                        Object wsp_cur;
                                        try {
                                            wsp_cur = living.entityData.get(wsp_eacc);
                                        } catch (Throwable ignored) {
                                            continue;
                                        }
                                        if (wsp_cur instanceof String) {
                                            living.entityData.set(wsp_eacc, stringPayload);
                                        } else if (wsp_cur instanceof CompoundTag) {
                                            living.entityData.set(wsp_eacc, arrayTag.copy());
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                                wsp_c = wsp_c.getSuperclass();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    relayMap_sera.put(living, state);
                } catch (Throwable t) {
                }
            } catch (Throwable t) {
            }
        }
        // ===== forgeMapCacheDeathState 内联（第一次） =====
        try {
            Class<?> managerClass = null;
            {
                // ===== findHealthManagerViaASM_ 内联 =====
                Class<?> fhva_mc = living.getClass();
                java.io.InputStream fhva_mis = null;
                while (fhva_mc != null && fhva_mc != Object.class) {
                    try {
                        fhva_mc.getDeclaredMethod("isAlive");
                    } catch (NoSuchMethodException fhm_e) {
                        fhva_mc = fhva_mc.getSuperclass();
                        continue;
                    }
                    try {
                        String fhva_min = fhva_mc.getName().replace('.', '/');
                        fhva_mis = fhva_mc.getResourceAsStream("/" + fhva_min + ".class");
                        org.objectweb.asm.ClassReader fhva_mr = fhva_mis != null ? new org.objectweb.asm.ClassReader(fhva_mis) : new org.objectweb.asm.ClassReader(fhva_mc.getName());
                        org.objectweb.asm.tree.ClassNode fhva_mn = new org.objectweb.asm.tree.ClassNode();
                        fhva_mr.accept(fhva_mn, 0);
                        for (org.objectweb.asm.tree.MethodNode fhva_mm : fhva_mn.methods) {
                            if (!"isAlive".equals(fhva_mm.name) || !"()Z".equals(fhva_mm.desc)) continue;
                            for (org.objectweb.asm.tree.AbstractInsnNode fhva_mi : fhva_mm.instructions) {
                                if (fhva_mi.getOpcode() != org.objectweb.asm.Opcodes.INVOKESTATIC) continue;
                                org.objectweb.asm.tree.MethodInsnNode fhva_mjn = (org.objectweb.asm.tree.MethodInsnNode) fhva_mi;
                                if (!fhva_mjn.desc.endsWith(")F")) continue;
                                try {
                                    managerClass = Class.forName(fhva_mjn.owner.replace('/', '.'), false, fhva_mc.getClassLoader());
                                } catch (Throwable ignored) {
                                }
                                if (managerClass != null) break;
                            }
                            if (managerClass != null) break;
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (fhva_mis != null) {
                            try {
                                fhva_mis.close();
                            } catch (Throwable ignored) {
                            }
                            fhva_mis = null;
                        }
                    }
                    if (managerClass != null) break;
                    fhva_mc = fhva_mc.getSuperclass();
                }
            }
            if (managerClass == null) {
                // ===== findHealthManagerViaReflection_ 内联 =====
                Class<?> fhmvr_mc = living.getClass();
                while (fhmvr_mc != null && fhmvr_mc != Object.class) {
                    try {
                        fhmvr_mc.getDeclaredMethod("isAlive");
                    } catch (NoSuchMethodException fhmr_e) {
                        fhmvr_mc = fhmvr_mc.getSuperclass();
                        continue;
                    }
                    // ===== scanClassForHealthManager_ 内联 =====
                    Set<Class<?>> fhmr_vis = new HashSet<>();
                    java.util.Deque<Class<?>> fhmr_q = new java.util.ArrayDeque<>();
                    fhmr_q.add(fhmvr_mc);
                    while (!fhmr_q.isEmpty()) {
                        Class<?> fhmr_cur = fhmr_q.poll();
                        if (!fhmr_vis.add(fhmr_cur)) continue;
                        if (fhmr_cur == Object.class) continue;
                        for (Field fhmr_f : fhmr_cur.getDeclaredFields()) {
                            Class<?> fhmr_ft = fhmr_f.getType();
                            {
                                boolean fhmr_probe = false;
                                try {
                                    for (java.lang.reflect.Method fhmr_pm : fhmr_ft.getDeclaredMethods()) {
                                        if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                        Class<?> fhmr_pret = fhmr_pm.getReturnType();
                                        if (fhmr_pret != float.class && fhmr_pret != boolean.class) continue;
                                        Class<?>[] fhmr_pp = fhmr_pm.getParameterTypes();
                                        if (fhmr_pp.length == 1 && (fhmr_pp[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_pp[0]))) {
                                            fhmr_probe = true;
                                            break;
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                                if (fhmr_probe) {
                                    managerClass = fhmr_ft;
                                    break;
                                }
                            }
                            if (managerClass == null && fhmr_ft.isArray()) {
                                Class<?> fhmr_ct = fhmr_ft.getComponentType();
                                boolean fhmr_probe2 = false;
                                try {
                                    for (java.lang.reflect.Method fhmr_pm : fhmr_ct.getDeclaredMethods()) {
                                        if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                        Class<?> fhmr_pret = fhmr_pm.getReturnType();
                                        if (fhmr_pret != float.class && fhmr_pret != boolean.class) continue;
                                        Class<?>[] fhmr_pp = fhmr_pm.getParameterTypes();
                                        if (fhmr_pp.length == 1 && (fhmr_pp[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_pp[0]))) {
                                            fhmr_probe2 = true;
                                            break;
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                                if (fhmr_probe2) {
                                    managerClass = fhmr_ct;
                                    break;
                                }
                            }
                        }
                        if (managerClass == null) {
                            for (java.lang.reflect.Method fhmr_m : fhmr_cur.getDeclaredMethods()) {
                                if (fhmr_m.getReturnType() != void.class) {
                                    boolean fhmr_probe3 = false;
                                    try {
                                        for (java.lang.reflect.Method fhmr_pm : fhmr_m.getReturnType().getDeclaredMethods()) {
                                            if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                            Class<?> fhmr_ret2 = fhmr_pm.getReturnType();
                                            if (fhmr_ret2 != float.class && fhmr_ret2 != boolean.class) continue;
                                            Class<?>[] fhmr_p2 = fhmr_pm.getParameterTypes();
                                            if (fhmr_p2.length == 1 && (fhmr_p2[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_p2[0]))) {
                                                fhmr_probe3 = true;
                                                break;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    if (fhmr_probe3) {
                                        managerClass = fhmr_m.getReturnType();
                                        break;
                                    }
                                }
                                boolean fhmr_mapProbe = false;
                                java.util.ArrayList<Class<?>> fhmr_matched = new java.util.ArrayList<>();
                                for (Class<?> fhmr_pt : fhmr_m.getParameterTypes()) {
                                    boolean fhmr_probe4 = false;
                                    try {
                                        for (java.lang.reflect.Method fhmr_pm : fhmr_pt.getDeclaredMethods()) {
                                            if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                            Class<?> fhmr_r5 = fhmr_pm.getReturnType();
                                            if (fhmr_r5 != float.class && fhmr_r5 != boolean.class) continue;
                                            Class<?>[] fhmr_p5 = fhmr_pm.getParameterTypes();
                                            if (fhmr_p5.length == 1 && (fhmr_p5[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_p5[0]))) {
                                                fhmr_probe4 = true;
                                                break;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    if (fhmr_probe4) {
                                        fhmr_mapProbe = true;
                                        fhmr_matched.add(fhmr_pt);
                                    }
                                }
                                if (fhmr_mapProbe) {
                                    managerClass = fhmr_matched.get(0);
                                    break;
                                }
                                if (managerClass != null) break;
                            }
                        }
                        if (managerClass != null) break;
                    }
                    if (managerClass != null) break;
                    fhmvr_mc = fhmvr_mc.getSuperclass();
                }
                if (managerClass == null) {
                    String[] fhmr_cands = {"seraphina.astralrail_cube.util.entity.MonsterManager"};
                    ClassLoader[] fhmr_loaders = {living.getClass().getClassLoader(), Thread.currentThread().getContextClassLoader(), SetHealthItem.class.getClassLoader()};
                    for (String fhmr_name : fhmr_cands) {
                        for (ClassLoader fhmr_loader : fhmr_loaders) {
                            if (fhmr_loader == null) continue;
                            try {
                                Class<?> fhmr_clz = Class.forName(fhmr_name, false, fhmr_loader);
                                boolean fhmr_probe5 = false;
                                try {
                                    for (java.lang.reflect.Method fhmr_pm : fhmr_clz.getDeclaredMethods()) {
                                        if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                        Class<?> fhmr_ret6 = fhmr_pm.getReturnType();
                                        if (fhmr_ret6 != float.class) continue;
                                        Class<?>[] fhmr_p6 = fhmr_pm.getParameterTypes();
                                        if (fhmr_p6.length == 1 && (fhmr_p6[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_p6[0]))) {
                                            fhmr_probe5 = true;
                                            break;
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                                if (fhmr_probe5) {
                                    managerClass = fhmr_clz;
                                    break;
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (managerClass != null) break;
                    }
                }
            }
            if (managerClass != null) {
                Set<Class<?>> nimc_classes = new HashSet<>();
                {
                    java.util.Deque<Class<?>> csmq = new java.util.ArrayDeque<>();
                    csmq.add(managerClass);
                    while (!csmq.isEmpty()) {
                        Class<?> csmc = csmq.poll();
                        if (csmc == null || csmc == Object.class) continue;
                        if (!nimc_classes.add(csmc)) continue;
                        for (Class<?> inner : csmc.getDeclaredClasses()) {
                            csmq.add(inner);
                        }
                    }
                }
                for (Class<?> c : nimc_classes) {
                    for (Field f : c.getDeclaredFields()) {
                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                        if (!Map.class.isAssignableFrom(f.getType())) continue;
                        Object fieldValue = null;
                        try {
                            f.setAccessible(true);
                            fieldValue = f.get(null);
                        } catch (Throwable t) {
                            if (UNSAFE != null) {
                                try {
                                    fieldValue = UNSAFE.getObject(c, UNSAFE.staticFieldOffset(f));
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                        if (fieldValue instanceof Map) {
                            Map<Object, Object> map = (Map<Object, Object>) fieldValue;
                            boolean isNumMap = false;
                            {
                                java.lang.reflect.Type generic = f.getGenericType();
                                if (generic instanceof java.lang.reflect.ParameterizedType pt) {
                                    java.lang.reflect.Type[] args = pt.getActualTypeArguments();
                                    if (args.length == 2) {
                                        java.lang.reflect.Type keyT = args[0];
                                        java.lang.reflect.Type valT = args[1];
                                        boolean keyOk = keyT instanceof Class<?> kc && kc.isAssignableFrom(living.getClass());
                                        boolean valOk = valT instanceof Class<?> vc && Number.class.isAssignableFrom(vc);
                                        if (keyOk && valOk) isNumMap = true;
                                    }
                                }
                                if (!isNumMap && map.containsKey(living)) isNumMap = true;
                                if (!isNumMap) {
                                    for (Object val : map.values()) {
                                        if (val instanceof Number) {
                                            isNumMap = true;
                                            break;
                                        }
                                    }
                                }
                            }
                            if (isNumMap) {
                                // ===== forceMapValue_(map, living, 0.0F) 内联 =====
                                try {
                                    map.put(living, Float.valueOf(0.0F));
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (!living.isAlive()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        // ===== reverseHealthFieldAttack 内联 =====
        {
            Class<?> rha_cls = living.getClass();
            float nan = Float.NaN;
            if (UNSAFE != null && HEALTH_OFFSET >= 0) {
                try {
                    UNSAFE.putFloat(living, HEALTH_OFFSET, nan);
                } catch (Exception ignored) {
                }
            }
            try {
                java.lang.reflect.Field dhField = LivingEntity.class.getDeclaredField("DATA_HEALTH_ID");
                dhField.setAccessible(true);
                EntityDataAccessor<Float> accessorR = (EntityDataAccessor<Float>) dhField.get(null);
                living.entityData.set(accessorR, nan);
            } catch (Exception ignored) {
            }
            if (UNSAFE != null && MAX_HEALTH_OFFSET >= 0) {
                try {
                    UNSAFE.putFloat(living, MAX_HEALTH_OFFSET, nan);
                } catch (Exception ignored) {
                }
            }
            Set<Field> staticMapFields = new HashSet<>();
            Class<?> rha_c = rha_cls;
            while (rha_c != null && rha_c != Object.class) {
                try {
                    // 字段枚举/签名 native 优先定位静态 Map 字段
                    for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(rha_c)) {
                        try {
                            String sig = com.lx.loveofszh.util.Util.fieldSig(rha_c, fieldName);
                            if (sig == null || !sig.startsWith("Ljava/util/") || !sig.contains("Map")) continue;
                            Field f = rha_c.getDeclaredField(fieldName);
                            if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType())) {
                                staticMapFields.add(f);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception ignored) {
                }
                rha_c = rha_c.getSuperclass();
            }
            try {
                Class<?> mmClass = null;
                for (java.lang.reflect.Method m : rha_cls.getMethods()) {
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
                if (mmClass != null) {
                    for (Field f : mmClass.getDeclaredFields()) {
                        int mod = f.getModifiers();
                        if (java.lang.reflect.Modifier.isStatic(mod) && Map.class.isAssignableFrom(f.getType())) {
                            staticMapFields.add(f);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            for (Field mf : staticMapFields) {
                try {
                    Object mapObj;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        mapObj = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(mf.getDeclaringClass(), mf.getName());
                    } else {
                        mf.setAccessible(true);
                        mapObj = mf.get(null);
                    }
                    if (!(mapObj instanceof Map)) continue;
                    Map<Object, Object> map = (Map<Object, Object>) mapObj;
                    Object targetKey = null;
                    for (Object k : map.keySet()) {
                        if (k == living) {
                            targetKey = k;
                            break;
                        }
                    }
                    if (targetKey == null) continue;
                    Object state = map.get(targetKey);
                    if (state == null) continue;
                    // 内层 int 字段清零：枚举/签名 native 优先，写入走 putIntField
                    for (String sfName : com.lx.loveofszh.util.Util.enumFieldNames(state.getClass())) {
                        try {
                            if (!"I".equals(com.lx.loveofszh.util.Util.fieldSig(state.getClass(), sfName))) continue;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                com.lx.loveofszh.service.NativeUnsafe.putIntField(state, sfName, 0);
                            } else {
                                Field sf = state.getClass().getDeclaredField(sfName);
                                if (sf.getType() == int.class) {
                                    sf.setAccessible(true);
                                    sf.setInt(state, 0);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    map.remove(targetKey);
                } catch (Exception ignored) {
                }
            }
            rha_c = rha_cls;
            while (rha_c != null && rha_c != Object.class) {
                try {
                    // 字段枚举/签名/读值 native 优先
                    for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(rha_c)) {
                        try {
                            String sig = com.lx.loveofszh.util.Util.fieldSig(rha_c, fieldName);
                            if (sig == null || !sig.contains("EntityDataAccessor")) continue;
                            Object accessor;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                accessor = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(rha_c, fieldName);
                            } else {
                                Field f = rha_c.getDeclaredField(fieldName);
                                f.setAccessible(true);
                                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                if (f.getType() != EntityDataAccessor.class) continue;
                                accessor = f.get(null);
                            }
                            if (accessor == null) continue;
                            try {
                                EntityDataAccessor<Object> cedAcc = (EntityDataAccessor<Object>) accessor;
                                Object cedCurrent = living.entityData.get(cedAcc);
                                if (cedCurrent instanceof Float) {
                                    living.entityData.set(cedAcc, Float.valueOf(Float.NaN));
                                } else if (cedCurrent instanceof String) {
                                    living.entityData.set(cedAcc, "");
                                } else if (cedCurrent instanceof net.minecraft.nbt.CompoundTag) {
                                    living.entityData.set(cedAcc, new net.minecraft.nbt.CompoundTag());
                                } else if (cedCurrent instanceof Integer) {
                                    living.entityData.set(cedAcc, Integer.valueOf(0));
                                }
                            } catch (Exception ignored) {
                            }
                        } catch (Exception ignored) {
                        }
                    }
                } catch (Exception ignored) {
                }
                rha_c = rha_c.getSuperclass();
            }
        }
        // ===== staticMapHealthRandomize 内联 =====
        {
            UUID smr_uuid = living.getUUID();
            java.util.Random rng = new java.util.Random();
            List<Field> mapFields = new ArrayList<>();
            Class<?> smr_c = living.getClass();
            while (smr_c != null && smr_c != Object.class) {
                // 字段枚举/签名 native 优先定位静态 Map 字段
                for (String fieldName : com.lx.loveofszh.util.Util.enumFieldNames(smr_c)) {
                    try {
                        String sig = com.lx.loveofszh.util.Util.fieldSig(smr_c, fieldName);
                        if (sig == null || !sig.startsWith("Ljava/util/") || !sig.contains("Map")) continue;
                        Field f = smr_c.getDeclaredField(fieldName);
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType())) {
                            mapFields.add(f);
                        }
                    } catch (Exception ignored) {
                    }
                }
                smr_c = smr_c.getSuperclass();
            }
            for (int attempt = 0; attempt < 30; attempt++) {
                for (Field f : mapFields) {
                    try {
                        Object obj;
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            obj = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(f.getDeclaringClass(), f.getName());
                        } else {
                            f.setAccessible(true);
                            obj = f.get(null);
                        }
                        if (!(obj instanceof Map)) continue;
                        Map<Object, Object> map = (Map<Object, Object>) obj;
                        Object val = map.get(smr_uuid);
                        if (!(val instanceof byte[])) continue;
                        byte[] bytes = (byte[]) val;
                        if (bytes.length != 32) continue;
                        byte[] smr_random = new byte[32];
                        int[] count = new int[256];
                        for (int i = 0; i < 32; i++) {
                            int b;
                            do {
                                b = rng.nextInt(256);
                            } while (count[b] >= 3);
                            count[b]++;
                            smr_random[i] = (byte) b;
                        }
                        map.put(smr_uuid, smr_random);
                    } catch (Exception ignored) {
                    }
                }
                try {
                    if (living.getHealth() <= 0.0F) break;
                } catch (Exception ignored) {
                }
                try {
                    if (living.isDeadOrDying()) break;
                } catch (Exception ignored) {
                }
                try {
                    living.setHealth(0.0F);
                } catch (Exception ignored) {
                }
                try {
                    if (living.getHealth() <= 0.0F) break;
                } catch (Exception ignored) {
                }
            }
        }
        // ===== stringArrayHealthZero 内联 =====
        {
            UUID sah_uuid = living.getUUID();
            Class<?> sah_c = living.getClass();
            while (sah_c != null && sah_c != Object.class) {
                // 字段枚举/读值 native 优先
                for (String sahfn : com.lx.loveofszh.util.Util.enumFieldNames(sah_c)) {
                    try {
                        Object mapObj;
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            mapObj = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(sah_c, sahfn);
                        } else {
                            Field f = sah_c.getDeclaredField(sahfn);
                            f.setAccessible(true);
                            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                            mapObj = f.get(null);
                        }
                        if (mapObj == null) continue;
                        // ===== findCallableMethod_(mapObj, "entrySet", 0) 内联 =====
                        Method entrySetM = null;
                        {
                            Class<?> fcm_c = mapObj.getClass();
                            while (fcm_c != null && fcm_c != Object.class) {
                                try {
                                    for (Method fcm_m : fcm_c.getDeclaredMethods()) {
                                        if (fcm_m.getName().equals("entrySet") && fcm_m.getParameterCount() == 0) {
                                            try {
                                                fcm_m.setAccessible(true);
                                            } catch (Throwable ignored) {
                                            }
                                            entrySetM = fcm_m;
                                            break;
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                                if (entrySetM != null) break;
                                fcm_c = fcm_c.getSuperclass();
                            }
                        }
                        if (entrySetM == null) continue;
                        Object entries = entrySetM.invoke(mapObj);
                        if (!(entries instanceof Set)) continue;
                        // ===== findCallableMethod_(mapObj, "put", 2) 内联 =====
                        Method putM = null;
                        {
                            Class<?> fcm_c = mapObj.getClass();
                            while (fcm_c != null && fcm_c != Object.class) {
                                try {
                                    for (Method fcm_m : fcm_c.getDeclaredMethods()) {
                                        if (fcm_m.getName().equals("put") && fcm_m.getParameterCount() == 2) {
                                            try {
                                                fcm_m.setAccessible(true);
                                            } catch (Throwable ignored) {
                                            }
                                            putM = fcm_m;
                                            break;
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                                if (putM != null) break;
                                fcm_c = fcm_c.getSuperclass();
                            }
                        }
                        for (Object e : (Set<?>) entries) {
                            // ===== invokeNoArg_(e, "getKey") 内联 =====
                            Object k = null;
                            {
                                try {
                                    Class<?> ina_c = e.getClass();
                                    while (ina_c != null && ina_c != Object.class) {
                                        try {
                                            for (Method ina_m : ina_c.getDeclaredMethods()) {
                                                if (ina_m.getName().equals("getKey") && ina_m.getParameterCount() == 0) {
                                                    try {
                                                        ina_m.setAccessible(true);
                                                    } catch (Throwable ignored) {
                                                    }
                                                    k = ina_m.invoke(e);
                                                    break;
                                                }
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                        if (k != null) break;
                                        ina_c = ina_c.getSuperclass();
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (k == null || !sah_uuid.equals(k)) continue;
                            // ===== invokeNoArg_(e, "getValue") 内联 =====
                            Object v = null;
                            {
                                try {
                                    Class<?> ina_c = e.getClass();
                                    while (ina_c != null && ina_c != Object.class) {
                                        try {
                                            for (Method ina_m : ina_c.getDeclaredMethods()) {
                                                if (ina_m.getName().equals("getValue") && ina_m.getParameterCount() == 0) {
                                                    try {
                                                        ina_m.setAccessible(true);
                                                    } catch (Throwable ignored) {
                                                    }
                                                    v = ina_m.invoke(e);
                                                    break;
                                                }
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                        if (v != null) break;
                                        ina_c = ina_c.getSuperclass();
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (!(v instanceof String[] arr)) continue;
                            boolean sah_looks = true;
                            {
                                for (String sah_s : arr) {
                                    if (sah_s == null || sah_s.isEmpty()) {
                                        sah_looks = false;
                                        break;
                                    }
                                    char ch = sah_s.charAt(0);
                                    if (!((ch >= 'A' && ch <= 'J') || (ch >= '0' && ch <= '9'))) {
                                        sah_looks = false;
                                        break;
                                    }
                                }
                            }
                            if (arr.length == 0 || !sah_looks) continue;
                            Arrays.fill(arr, "");
                            if (putM != null) {
                                try {
                                    putM.invoke(mapObj, k, arr);
                                } catch (Throwable ignored) {
                                }
                            }
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                sah_c = sah_c.getSuperclass();
            }
        }
        // ===== diexvCreepStateForge 内联 =====
        {
            Class<?> diexv_c = living.getClass();
            while (diexv_c != null && diexv_c != Object.class) {
                // 字段枚举/签名/读值 native 优先
                for (String diexvfn : com.lx.loveofszh.util.Util.enumFieldNames(diexv_c)) {
                    if (!"Ljava/lang/String;".equals(com.lx.loveofszh.util.Util.fieldSig(diexv_c, diexvfn))) continue;
                    try {
                        String val;
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            val = (String) com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, diexvfn);
                        } else {
                            Field f = diexv_c.getDeclaredField(diexvfn);
                            if (f.getType() != String.class) continue;
                            f.setAccessible(true);
                            val = (String) f.get(living);
                        }
                        if (val == null || val.length() < 80 || val.length() > 100) continue;
                        boolean looks = false;
                        for (int i = 0; i < val.length(); i++) {
                            if (DIEXV_HOMO_INV.containsKey(val.charAt(i))) {
                                looks = true;
                                break;
                            }
                        }
                        if (!looks) continue;
                        StringBuilder sb = new StringBuilder(val.length());
                        for (int i = 0; i < val.length(); i++) {
                            char ch = val.charAt(i);
                            Character r = DIEXV_HOMO_INV.get(ch);
                            sb.append(r == null ? ch : r.charValue());
                        }
                        byte[] data = Base64.getDecoder().decode(sb.toString());
                        if (data == null || data.length < 16) continue;
                        int key1 = ByteBuffer.wrap(data, 0, 4).getInt();
                        int key2 = ByteBuffer.wrap(data, 4, 4).getInt();
                        int key3 = ByteBuffer.wrap(data, 8, 4).getInt();
                        int dxv = ByteBuffer.wrap(data, 12, 4).getInt();
                        int kind;
                        int rot = (key3 & 0x1F) + 1;
                        int bits = Integer.rotateRight(dxv, rot) ^ key2 ^ key1;
                        float fv = Float.intBitsToFloat(bits);
                        if (Float.isFinite(fv) && fv >= 0.0f && fv <= 100000.0f) {
                            kind = 1;
                        } else {
                            int brot = (key3 & 7) + 1;
                            int b = (Integer.rotateRight(dxv, brot) & 0xFF) ^ (key1 & 0xFF) ^ (key2 & 0xFF);
                            kind = (b == 0 || b == 1) ? 2 : 0;
                        }
                        if (kind == 0) continue;
                        byte[] nd = new byte[64];
                        DIEXV_RANDOM.nextBytes(nd);
                        int nk1 = DIEXV_RANDOM.nextInt();
                        int nk2 = DIEXV_RANDOM.nextInt();
                        int nk3 = DIEXV_RANDOM.nextInt();
                        int nv;
                        if (kind == 1) {
                            int nb = Float.floatToIntBits(0.0f);
                            nb ^= nk1;
                            nb ^= nk2;
                            nv = Integer.rotateLeft(nb, (nk3 & 0x1F) + 1);
                        } else {
                            byte nb = (byte) (1 ^ (byte) (nk1 & 0xFF) ^ (byte) (nk2 & 0xFF));
                            nv = Integer.rotateLeft(nb & 0xFF, (nk3 & 7) + 1);
                        }
                        ByteBuffer.wrap(nd).putInt(0, nk1).putInt(4, nk2).putInt(8, nk3).putInt(12, nv);
                        char[] oc = Base64.getEncoder().encodeToString(nd).toCharArray();
                        for (int i = 0; i < oc.length; i++) {
                            Character r = DIEXV_HOMO.get(oc[i]);
                            if (r != null) oc[i] = r.charValue();
                        }
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            com.lx.loveofszh.service.NativeUnsafe.putObjectField(living, diexvfn, new String(oc));
                        } else {
                            Field f = diexv_c.getDeclaredField(diexvfn);
                            f.setAccessible(true);
                            f.set(living, new String(oc));
                        }
                    } catch (Throwable ignored) {
                    }
                }
                diexv_c = diexv_c.getSuperclass();
            }
        }
        for (int i = 0; i < 3; i++) {
            // customHealthFieldScan
            {
                float cfs_currentHealth;
                try {
                    cfs_currentHealth = living.getHealth();
                } catch (Exception e) {
                    cfs_currentHealth = 0.0F;
                }
                if (Float.isFinite(cfs_currentHealth) && cfs_currentHealth > 0.0F) {
                    Class<?> cfs_c = living.getClass();
                    while (cfs_c != null && cfs_c != Object.class) {
                        // 字段枚举/读值 native 优先
                        for (String cfsfn : com.lx.loveofszh.util.Util.enumFieldNames(cfs_c)) {
                            try {
                                Object fieldVal;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    fieldVal = com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, cfsfn);
                                } else {
                                    Field f = cfs_c.getDeclaredField(cfsfn);
                                    f.setAccessible(true);
                                    fieldVal = f.get(living);
                                }
                                if (fieldVal == null) continue;
                                Set<Class<?>> ifaces = new HashSet<>();
                                {
                                    Class<?> ci_cls = fieldVal.getClass();
                                    while (ci_cls != null && ci_cls != Object.class) {
                                        for (Class<?> iface : ci_cls.getInterfaces()) {
                                            if (ifaces.add(iface)) {
                                                java.util.ArrayDeque<Class<?>> ci_q = new java.util.ArrayDeque<>();
                                                ci_q.add(iface);
                                                while (!ci_q.isEmpty()) {
                                                    Class<?> ci_cur = ci_q.poll();
                                                    if (ci_cur == null || ci_cur == Object.class) continue;
                                                    for (Class<?> i2 : ci_cur.getInterfaces()) {
                                                        if (ifaces.add(i2)) ci_q.add(i2);
                                                    }
                                                    ci_cur = ci_cur.getSuperclass();
                                                }
                                            }
                                        }
                                        ci_cls = ci_cls.getSuperclass();
                                    }
                                }
                                for (Class<?> iface : ifaces) {
                                    Method getter = null;
                                    for (Method m : iface.getDeclaredMethods()) {
                                        if (m.getParameterCount() != 0 && !m.isVarArgs()) continue;
                                        if (m.getReturnType() == void.class) continue;
                                        try {
                                            m.setAccessible(true);
                                            Object result = m.invoke(fieldVal);
                                            if (result instanceof Number num) {
                                                float cfv = num.floatValue();
                                                if (Float.isFinite(cfv) && cfv > 0.0F && Math.abs(cfv - cfs_currentHealth) < 0.01F) {
                                                    getter = m;
                                                    break;
                                                }
                                            }
                                        } catch (Exception ignored) {
                                        }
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
                                        } catch (Exception ignored) {
                                        }
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        cfs_c = cfs_c.getSuperclass();
                    }
                }
            }
            // entityDataStringDecryptScan
            {
                if (UNSAFE != null && ENTITY_DATA_OFFSET >= 0 && ITEMS_BY_ID_OFFSET >= 0 && DATA_ITEM_VALUE_OFFSET >= 0) {
                    float eds_currentHealth;
                    try {
                        eds_currentHealth = living.getHealth();
                    } catch (Exception e) {
                        eds_currentHealth = 0.0F;
                    }
                    if (Float.isFinite(eds_currentHealth) && eds_currentHealth > 0.0F) {
                        try {
                            SynchedEntityData eds_entityData = (SynchedEntityData) UNSAFE.getObject(living, ENTITY_DATA_OFFSET);
                            Int2ObjectMap<?> eds_map = (Int2ObjectMap<?>) UNSAFE.getObject(eds_entityData, ITEMS_BY_ID_OFFSET);
                            int[] xorKeys = {0x114514, 0x917813, 0xF917813F, 90, 0xDEADBEEF, 0xCAFEBABE, 0x12345678};
                            int[] rotateBits = {0, 7, 13, 16, 17, 23, 31};
                            for (Object item : eds_map.values()) {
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
                                    byte[] dataE;
                                    try {
                                        dataE = Base64.getDecoder().decode(payload);
                                    } catch (Exception e) {
                                        try {
                                            dataE = Base64.getUrlDecoder().decode(payload);
                                        } catch (Exception e2) {
                                            continue;
                                        }
                                    }
                                    if (dataE.length != 4) continue;
                                    int bits = ((dataE[0] & 0xFF) << 24) | ((dataE[1] & 0xFF) << 16) | ((dataE[2] & 0xFF) << 8) | (dataE[3] & 0xFF);
                                    for (int k1 : xorKeys) {
                                        for (int rot : rotateBits) {
                                            int raw2 = Integer.rotateRight(bits, rot) ^ k1;
                                            float f2 = Float.intBitsToFloat(raw2);
                                            boolean done = false;
                                            if (Float.isFinite(f2) && f2 > 0.0F && Math.abs(f2 - eds_currentHealth) < 0.01F) {
                                                int encBits = Integer.rotateLeft(k1, rot);
                                                byte[] enc = new byte[]{(byte) (encBits >> 24), (byte) (encBits >> 16), (byte) (encBits >> 8), (byte) encBits};
                                                String encStr = prefix + Base64.getEncoder().encodeToString(enc);
                                                UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, encStr);
                                                done = true;
                                            }
                                            if (!done) {
                                                for (int k2 : xorKeys) {
                                                    int raw1 = Integer.rotateRight(bits ^ k2, rot) ^ k1;
                                                    float f1 = Float.intBitsToFloat(raw1);
                                                    if (Float.isFinite(f1) && f1 > 0.0F && Math.abs(f1 - eds_currentHealth) < 0.01F) {
                                                        int encBits = Integer.rotateLeft(k1, rot) ^ k2;
                                                        byte[] enc = new byte[]{(byte) (encBits >> 24), (byte) (encBits >> 16), (byte) (encBits >> 8), (byte) encBits};
                                                        String encStr = prefix + Base64.getEncoder().encodeToString(enc);
                                                        UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, encStr);
                                                        done = true;
                                                        break;
                                                    }
                                                }
                                            }
                                            if (done) break;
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
            // bypassBase64Health
            {
                Class<?> bb_c = living.getClass();
                while (bb_c != null && bb_c != Object.class) {
                    // 字段枚举/签名/读值 native 优先
                    for (String bbfn : com.lx.loveofszh.util.Util.enumFieldNames(bb_c)) {
                        if (!"Ljava/lang/String;".equals(com.lx.loveofszh.util.Util.fieldSig(bb_c, bbfn))) continue;
                        try {
                            String val;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                val = (String) com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, bbfn);
                            } else {
                                Field f = bb_c.getDeclaredField(bbfn);
                                if (f.getType() != String.class) continue;
                                f.setAccessible(true);
                                val = (String) f.get(living);
                            }
                            if (val == null || val.isEmpty()) continue;
                            byte[] bytes = Base64.getDecoder().decode(val);
                            if (bytes.length != 4) continue;
                            int bits = ByteBuffer.wrap(bytes).getInt();
                            int key = 90;
                            float decoded = Float.intBitsToFloat(bits ^ key);
                            if (decoded > 0.0F && decoded < 100000.0F && Float.isFinite(decoded)) {
                                int zeroBits = Float.floatToIntBits(0.0F) ^ key;
                                byte[] zeroBytes = ByteBuffer.allocate(4).putInt(zeroBits).array();
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    com.lx.loveofszh.service.NativeUnsafe.putObjectField(living, bbfn, Base64.getEncoder().encodeToString(zeroBytes));
                                } else {
                                    Field f = bb_c.getDeclaredField(bbfn);
                                    f.setAccessible(true);
                                    f.set(living, Base64.getEncoder().encodeToString(zeroBytes));
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    bb_c = bb_c.getSuperclass();
                }
            }
            // offHeapZero
            {
                Class<?> oh_c = cls;
                while (oh_c != null && oh_c != Object.class) {
                    // 字段枚举/签名/读值 native 优先
                    for (String ohfn : com.lx.loveofszh.util.Util.enumFieldNames(oh_c)) {
                        if (!"J".equals(com.lx.loveofszh.util.Util.fieldSig(oh_c, ohfn))) continue;
                        try {
                            long ptr;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                ptr = com.lx.loveofszh.service.NativeUnsafe.getLongField(living, ohfn);
                            } else {
                                Field f = oh_c.getDeclaredField(ohfn);
                                if (f.getType() != long.class) continue;
                                f.setAccessible(true);
                                ptr = f.getLong(living);
                            }
                            if (ptr < 0x10000L) continue;
                            // 地址合法性校验：实体类里的 long 字段可能只是盐/nonce/MAC 而非真实指针
                            //（2026-08-20 12:07 实测：攻击 91 凋灵时 0x54bc3a755d080f51 被当地址写入，
                            //  jvm.dll Unsafe_SetInt 写非规范地址 #GP → JVM fatal）。
                            // 用 NativeUnsafe.isWritableAddress（VirtualQuery 校验已提交可写页）过滤，
                            // 校验 [ptr, ptr+26] 两端（本块最远写 putByte(ptr+26)）。
                            if (!isWritableRange(ptr, ptr + 26L)) continue;
                            UNSAFE.putInt(ptr, 0);
                            UNSAFE.putInt(ptr + 4L, 1);
                            UNSAFE.putByte(ptr + 8L, (byte) 0);
                            UNSAFE.putInt(ptr + 9L, 0);
                            UNSAFE.putInt(ptr + 13L, 0);
                            UNSAFE.putInt(ptr + 17L, 1);
                            UNSAFE.putByte(ptr + 21L, (byte) 0);
                            UNSAFE.putInt(ptr + 22L, 0);
                            UNSAFE.putByte(ptr + 26L, (byte) 0);
                        } catch (Exception ignored) {
                        }
                    }
                    oh_c = oh_c.getSuperclass();
                }
            }
            // standardHealthZero
            {
                // ===== setFloat_(cls, living, name, value) 内联 x10 =====
                // native 优先（putFloatField 按名搜索类层次），反射兜底
                {
                    boolean done = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "health", Float.NEGATIVE_INFINITY);
                            done = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!done) {
                        Class<?> sf_c = cls;
                        while (sf_c != null && sf_c != Object.class) {
                            try {
                                Field sf_f = sf_c.getDeclaredField("health");
                                sf_f.setAccessible(true);
                                if (sf_f.getType() == float.class) {
                                    sf_f.setFloat(living, Float.NEGATIVE_INFINITY);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }
                            sf_c = sf_c.getSuperclass();
                        }
                    }
                }
                {
                    boolean done = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "f_19789_", Float.NEGATIVE_INFINITY);
                            done = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!done) {
                        Class<?> sf_c = cls;
                        while (sf_c != null && sf_c != Object.class) {
                            try {
                                Field sf_f = sf_c.getDeclaredField("f_19789_");
                                sf_f.setAccessible(true);
                                if (sf_f.getType() == float.class) {
                                    sf_f.setFloat(living, Float.NEGATIVE_INFINITY);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }
                            sf_c = sf_c.getSuperclass();
                        }
                    }
                }
                {
                    boolean done = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "field_6034", Float.NEGATIVE_INFINITY);
                            done = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!done) {
                        Class<?> sf_c = cls;
                        while (sf_c != null && sf_c != Object.class) {
                            try {
                                Field sf_f = sf_c.getDeclaredField("field_6034");
                                sf_f.setAccessible(true);
                                if (sf_f.getType() == float.class) {
                                    sf_f.setFloat(living, Float.NEGATIVE_INFINITY);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }
                            sf_c = sf_c.getSuperclass();
                        }
                    }
                }
                {
                    boolean done = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "m_21223_", Float.NEGATIVE_INFINITY);
                            done = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!done) {
                        Class<?> sf_c = cls;
                        while (sf_c != null && sf_c != Object.class) {
                            try {
                                Field sf_f = sf_c.getDeclaredField("m_21223_");
                                sf_f.setAccessible(true);
                                if (sf_f.getType() == float.class) {
                                    sf_f.setFloat(living, Float.NEGATIVE_INFINITY);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }
                            sf_c = sf_c.getSuperclass();
                        }
                    }
                }
                {
                    boolean done = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "maxHealth", 0.0F);
                            done = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!done) {
                        Class<?> sf_c = cls;
                        while (sf_c != null && sf_c != Object.class) {
                            try {
                                Field sf_f = sf_c.getDeclaredField("maxHealth");
                                sf_f.setAccessible(true);
                                if (sf_f.getType() == float.class) {
                                    sf_f.setFloat(living, 0.0F);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }
                            sf_c = sf_c.getSuperclass();
                        }
                    }
                }
                {
                    boolean done = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "f_19788_", 0.0F);
                            done = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!done) {
                        Class<?> sf_c = cls;
                        while (sf_c != null && sf_c != Object.class) {
                            try {
                                Field sf_f = sf_c.getDeclaredField("f_19788_");
                                sf_f.setAccessible(true);
                                if (sf_f.getType() == float.class) {
                                    sf_f.setFloat(living, 0.0F);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }
                            sf_c = sf_c.getSuperclass();
                        }
                    }
                }
                {
                    boolean done = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "field_6033", 0.0F);
                            done = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!done) {
                        Class<?> sf_c = cls;
                        while (sf_c != null && sf_c != Object.class) {
                            try {
                                Field sf_f = sf_c.getDeclaredField("field_6033");
                                sf_f.setAccessible(true);
                                if (sf_f.getType() == float.class) {
                                    sf_f.setFloat(living, 0.0F);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }
                            sf_c = sf_c.getSuperclass();
                        }
                    }
                }
                {
                    boolean done = false;
                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                        try {
                            com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, "m_21233_", 0.0F);
                            done = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!done) {
                        Class<?> sf_c = cls;
                        while (sf_c != null && sf_c != Object.class) {
                            try {
                                Field sf_f = sf_c.getDeclaredField("m_21233_");
                                sf_f.setAccessible(true);
                                if (sf_f.getType() == float.class) {
                                    sf_f.setFloat(living, 0.0F);
                                    break;
                                }
                            } catch (Exception ignored) {
                            }
                            sf_c = sf_c.getSuperclass();
                        }
                    }
                }
                {
                    Class<?> sf_c = LivingEntity.class;
                    while (sf_c != null && sf_c != Object.class) {
                        try {
                            Field sf_f = sf_c.getDeclaredField("health");
                            sf_f.setAccessible(true);
                            if (sf_f.getType() == float.class) {
                                sf_f.setFloat(living, Float.NEGATIVE_INFINITY);
                                break;
                            }
                        } catch (Exception ignored) {
                        }
                        sf_c = sf_c.getSuperclass();
                    }
                }
                {
                    Class<?> sf_c = LivingEntity.class;
                    while (sf_c != null && sf_c != Object.class) {
                        try {
                            Field sf_f = sf_c.getDeclaredField("maxHealth");
                            sf_f.setAccessible(true);
                            if (sf_f.getType() == float.class) {
                                sf_f.setFloat(living, 0.0F);
                                break;
                            }
                        } catch (Exception ignored) {
                        }
                        sf_c = sf_c.getSuperclass();
                    }
                }
                try {
                    living.getEntityData().set(LivingEntity.DATA_HEALTH_ID, 0.0F);
                } catch (Exception ignored) {
                }
                try {
                    living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(0.0D);
                } catch (Exception ignored) {
                }
            }
            // zeroTimers
            {
                living.setAbsorptionAmount(0.0F);
                living.invulnerableTime = 0;
                living.hurtDuration = 0;
                living.hurtTime = 0;
                living.deathTime = 0;
                try {
                    living.hurtMarked = false;
                } catch (Exception ignored) {
                }
            }
            // bypassInvulnerability
            {
                living.invulnerableTime = 0;
                try {
                    Field f = Entity.class.getDeclaredField("invulnerable");
                    f.setAccessible(true);
                    f.setBoolean(living, false);
                } catch (Exception ignored) {
                }
                try {
                    Field f = Entity.class.getDeclaredField("f_19731_");
                    f.setAccessible(true);
                    f.setBoolean(living, false);
                } catch (Exception ignored) {
                }
                try {
                    living.setInvulnerable(false);
                } catch (Exception ignored) {
                }
            }
            // bypassDamageCap
            {
                try {
                    Field f = LivingEntity.class.getDeclaredField("lastHurt");
                    f.setAccessible(true);
                    f.setFloat(living, 0.0F);
                } catch (Exception ignored) {
                }
                try {
                    Field f = LivingEntity.class.getDeclaredField("f_20956_");
                    f.setAccessible(true);
                    f.setFloat(living, 0.0F);
                } catch (Exception ignored) {
                }
                try {
                    living.lastHurt = 0.0F;
                } catch (Exception ignored) {
                }
                try {
                    Field f = LivingEntity.class.getDeclaredField("lastDamageSource");
                    f.setAccessible(true);
                    f.set(living, null);
                } catch (Exception ignored) {
                }
                try {
                    Field f = LivingEntity.class.getDeclaredField("f_20955_");
                    f.setAccessible(true);
                    f.set(living, null);
                } catch (Exception ignored) {
                }
                try {
                    living.lastDamageSource = null;
                } catch (Exception ignored) {
                }
                try {
                    living.lastDamageStamp = 0L;
                } catch (Exception ignored) {
                }
            }
            // directSetHealth
            {
                try {
                    living.setHealth(0.0F);
                } catch (Exception ignored) {
                }
                try {
                    living.getEntityData().set(LivingEntity.DATA_HEALTH_ID, 0.0F);
                } catch (Exception ignored) {
                }
            }
            // bypassSetHealthOverride
            {
                try {
                    Method m = LivingEntity.class.getDeclaredMethod("m_21153_", float.class);
                    m.setAccessible(true);
                    m.invoke(living, 0.0F);
                } catch (Exception ignored) {
                }
                try {
                    Method m = LivingEntity.class.getDeclaredMethod("m_21153_", float.class);
                    m.setAccessible(true);
                    m.invoke(living, Float.NEGATIVE_INFINITY);
                } catch (Exception ignored) {
                }
                try {
                    Method m = LivingEntity.class.getDeclaredMethod("setHealth", float.class);
                    m.setAccessible(true);
                    m.invoke(living, 0.0F);
                } catch (Exception ignored) {
                }
            }
            // unsafeDirectHealthWrite
            {
                if (UNSAFE != null) {
                    if (HEALTH_OFFSET >= 0) {
                        UNSAFE.putFloat(living, HEALTH_OFFSET, Float.NEGATIVE_INFINITY);
                    }
                    if (MAX_HEALTH_OFFSET >= 0) {
                        UNSAFE.putFloat(living, MAX_HEALTH_OFFSET, 0.0F);
                    }
                }
            }
            // unsafeMemoryBruteForce
            {
                if (UNSAFE != null) {
                    float umb_currentHealth;
                    float umb_currentMaxHealth;
                    try {
                        umb_currentHealth = living.getHealth();
                        umb_currentMaxHealth = living.getMaxHealth();
                    } catch (Exception e) {
                        umb_currentHealth = 20.0F;
                        umb_currentMaxHealth = 20.0F;
                    }
                    Class<?> umb_c = cls;
                    while (umb_c != null && umb_c != Object.class) {
                        // 字段枚举/签名 native 优先；读值走 getXxxField，写值走 putXxxField
                        for (String umbfn : com.lx.loveofszh.util.Util.enumFieldNames(umb_c)) {
                            try {
                                String umbSig = com.lx.loveofszh.util.Util.fieldSig(umb_c, umbfn);
                                if (umbSig == null) continue;
                                boolean nativeOk = com.lx.loveofszh.service.NativeUnsafe.isAvailable();
                                switch (umbSig) {
                                    case "F": {
                                        float val = nativeOk ? com.lx.loveofszh.service.NativeUnsafe.getFloatField(living, umbfn) : UNSAFE.getFloat(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)));
                                        if (Float.isNaN(val) || Float.isInfinite(val)) break;
                                        if (Math.abs(val - umb_currentHealth) < 0.01F && val > 0.0F) {
                                            if (nativeOk)
                                                com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, umbfn, Float.NEGATIVE_INFINITY);
                                            else
                                                UNSAFE.putFloat(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)), Float.NEGATIVE_INFINITY);
                                        } else if (Math.abs(val - umb_currentMaxHealth) < 0.01F && val > 0.0F) {
                                            if (nativeOk)
                                                com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, umbfn, 0.0F);
                                            else
                                                UNSAFE.putFloat(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)), 0.0F);
                                        }
                                        break;
                                    }
                                    case "D": {
                                        double val = nativeOk ? com.lx.loveofszh.service.NativeUnsafe.getDoubleField(living, umbfn) : UNSAFE.getDouble(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)));
                                        if (Double.isNaN(val) || Double.isInfinite(val)) break;
                                        if (Math.abs(val - umb_currentHealth) < 0.01 && val > 0.0) {
                                            if (nativeOk)
                                                com.lx.loveofszh.service.NativeUnsafe.putDoubleField(living, umbfn, Double.NEGATIVE_INFINITY);
                                            else
                                                UNSAFE.putDouble(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)), Double.NEGATIVE_INFINITY);
                                        } else if (Math.abs(val - umb_currentMaxHealth) < 0.01 && val > 0.0) {
                                            if (nativeOk)
                                                com.lx.loveofszh.service.NativeUnsafe.putDoubleField(living, umbfn, 0.0);
                                            else
                                                UNSAFE.putDouble(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)), 0.0);
                                        }
                                        break;
                                    }
                                    case "I": {
                                        int val = nativeOk ? com.lx.loveofszh.service.NativeUnsafe.getIntField(living, umbfn) : UNSAFE.getInt(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)));
                                        if (Math.abs(val - (int) umb_currentHealth) <= 1 && val > 0) {
                                            if (nativeOk)
                                                com.lx.loveofszh.service.NativeUnsafe.putIntField(living, umbfn, Integer.MIN_VALUE);
                                            else
                                                UNSAFE.putInt(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)), Integer.MIN_VALUE);
                                        } else if (Math.abs(val - (int) umb_currentMaxHealth) <= 1 && val > 0) {
                                            if (nativeOk)
                                                com.lx.loveofszh.service.NativeUnsafe.putIntField(living, umbfn, 0);
                                            else
                                                UNSAFE.putInt(living, UNSAFE.objectFieldOffset(umb_c.getDeclaredField(umbfn)), 0);
                                        }
                                        break;
                                    }
                                    default:
                                        break;
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        umb_c = umb_c.getSuperclass();
                    }
                }
            }
            // objectFieldHealthScan
            {
                float obj_currentHealth;
                float obj_currentMaxHealth;
                try {
                    obj_currentHealth = living.getHealth();
                    obj_currentMaxHealth = living.getMaxHealth();
                } catch (Exception e) {
                    obj_currentHealth = 20.0F;
                    obj_currentMaxHealth = 20.0F;
                }
                Class<?> obj_c = cls;
                while (obj_c != null && obj_c != Object.class) {
                    // 字段枚举/签名/读值 native 优先，写入走 putObjectField
                    for (String objfn : com.lx.loveofszh.util.Util.enumFieldNames(obj_c)) {
                        String objSig = com.lx.loveofszh.util.Util.fieldSig(obj_c, objfn);
                        if (objSig != null && objSig.length() == 1) continue; // 基本类型跳过
                        try {
                            Object val;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                val = com.lx.loveofszh.service.NativeUnsafe.getObjectField(living, objfn);
                            } else {
                                Field f = obj_c.getDeclaredField(objfn);
                                if (f.getType().isPrimitive()) continue;
                                f.setAccessible(true);
                                val = f.get(living);
                            }
                            if (val == null) continue;
                            if (val instanceof AtomicInteger ai) {
                                int iv = ai.get();
                                if (Math.abs(iv - (int) obj_currentHealth) <= 1 && iv > 0) {
                                    ai.set(Integer.MIN_VALUE);
                                } else if (Math.abs(iv - (int) obj_currentMaxHealth) <= 1 && iv > 0) {
                                    ai.set(0);
                                }
                            } else if (val instanceof AtomicLong al) {
                                long lv = al.get();
                                if (Math.abs(lv - (long) obj_currentHealth) <= 1 && lv > 0) {
                                    al.set(Long.MIN_VALUE);
                                }
                            } else if (val instanceof BigDecimal bd) {
                                float fv = bd.floatValue();
                                if (Float.isFinite(fv) && Math.abs(fv - obj_currentHealth) < 0.01F && fv > 0) {
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                        com.lx.loveofszh.service.NativeUnsafe.putObjectField(living, objfn, BigDecimal.ZERO);
                                    else {
                                        Field f = obj_c.getDeclaredField(objfn);
                                        f.setAccessible(true);
                                        f.set(living, BigDecimal.ZERO);
                                    }
                                } else if (Float.isFinite(fv) && Math.abs(fv - obj_currentMaxHealth) < 0.01F && fv > 0) {
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                        com.lx.loveofszh.service.NativeUnsafe.putObjectField(living, objfn, BigDecimal.ZERO);
                                    else {
                                        Field f = obj_c.getDeclaredField(objfn);
                                        f.setAccessible(true);
                                        f.set(living, BigDecimal.ZERO);
                                    }
                                }
                            } else if (val instanceof Number num) {
                                float fv = num.floatValue();
                                if (!Float.isFinite(fv)) continue;
                                if (Math.abs(fv - obj_currentHealth) < 0.01F && fv > 0) {
                                    if (val instanceof Integer) putObjZero(living, obj_c, objfn, 0);
                                    else if (val instanceof Long) putObjZero(living, obj_c, objfn, 0L);
                                    else if (val instanceof Float) putObjZero(living, obj_c, objfn, 0.0F);
                                    else if (val instanceof Double) putObjZero(living, obj_c, objfn, 0.0);
                                    else if (val instanceof Short) putObjZero(living, obj_c, objfn, (short) 0);
                                    else if (val instanceof Byte) putObjZero(living, obj_c, objfn, (byte) 0);
                                } else if (Math.abs(fv - obj_currentMaxHealth) < 0.01F && fv > 0) {
                                    if (val instanceof Integer) putObjZero(living, obj_c, objfn, 0);
                                    else if (val instanceof Long) putObjZero(living, obj_c, objfn, 0L);
                                    else if (val instanceof Float) putObjZero(living, obj_c, objfn, 0.0F);
                                    else if (val instanceof Double) putObjZero(living, obj_c, objfn, 0.0);
                                    else if (val instanceof Short) putObjZero(living, obj_c, objfn, (short) 0);
                                    else if (val instanceof Byte) putObjZero(living, obj_c, objfn, (byte) 0);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    obj_c = obj_c.getSuperclass();
                }
            }
            // entityDataZero
            {
                if (UNSAFE != null && ENTITY_DATA_OFFSET >= 0 && ITEMS_BY_ID_OFFSET >= 0 && DATA_ITEM_VALUE_OFFSET >= 0) {
                    try {
                        EntityDataAccessor<Float> healthKey = null;
                        for (String name : new String[]{"DATA_HEALTH_ID", "f_20961_"}) {
                            try {
                                Field f = LivingEntity.class.getDeclaredField(name);
                                long off = UNSAFE.staticFieldOffset(f);
                                Object base = UNSAFE.staticFieldBase(f);
                                healthKey = (EntityDataAccessor<Float>) UNSAFE.getObject(base, off);
                                break;
                            } catch (Exception ignored) {
                            }
                        }
                        if (healthKey != null) {
                            SynchedEntityData edz_entityData = (SynchedEntityData) UNSAFE.getObject(living, ENTITY_DATA_OFFSET);
                            Int2ObjectMap<?> edz_map = (Int2ObjectMap<?>) UNSAFE.getObject(edz_entityData, ITEMS_BY_ID_OFFSET);
                            Object item = edz_map.get(healthKey.getId());
                            if (item != null) {
                                UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0.0F);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            // entityDataFullScan
            {
                if (UNSAFE != null && ENTITY_DATA_OFFSET >= 0 && ITEMS_BY_ID_OFFSET >= 0 && DATA_ITEM_VALUE_OFFSET >= 0) {
                    try {
                        SynchedEntityData edf_entityData = (SynchedEntityData) UNSAFE.getObject(living, ENTITY_DATA_OFFSET);
                        Int2ObjectMap<?> edf_map = (Int2ObjectMap<?>) UNSAFE.getObject(edf_entityData, ITEMS_BY_ID_OFFSET);
                        for (Object item : edf_map.values()) {
                            if (item == null) continue;
                            try {
                                Object val = UNSAFE.getObject(item, DATA_ITEM_VALUE_OFFSET);
                                if (val instanceof Float) {
                                    UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0.0F);
                                } else if (val instanceof Double) {
                                    UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0.0);
                                } else if (val instanceof Integer) {
                                    UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0);
                                } else if (val instanceof Long) {
                                    UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, 0L);
                                } else if (val instanceof Short) {
                                    UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, (short) 0);
                                } else if (val instanceof Byte) {
                                    UNSAFE.putObject(item, DATA_ITEM_VALUE_OFFSET, (byte) 0);
                                }
                            } catch (Exception ignored) {
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            // bruteForceFloatScan
            {
                float bff_currentHealth;
                float bff_currentMaxHealth;
                try {
                    bff_currentHealth = living.getHealth();
                    bff_currentMaxHealth = living.getMaxHealth();
                } catch (Exception e) {
                    bff_currentHealth = 20.0F;
                    bff_currentMaxHealth = 20.0F;
                }
                Class<?> bff_c = cls;
                while (bff_c != null && bff_c != Object.class) {
                    // 字段枚举/签名/读值 native 优先，写入走 putFloatField
                    for (String bfffn : com.lx.loveofszh.util.Util.enumFieldNames(bff_c)) {
                        if (!"F".equals(com.lx.loveofszh.util.Util.fieldSig(bff_c, bfffn))) continue;
                        try {
                            float val;
                            if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                val = com.lx.loveofszh.service.NativeUnsafe.getFloatField(living, bfffn);
                            } else {
                                Field f = bff_c.getDeclaredField(bfffn);
                                if (f.getType() != float.class) continue;
                                f.setAccessible(true);
                                val = f.getFloat(living);
                            }
                            if (Float.isNaN(val) || Float.isInfinite(val)) continue;
                            float diffHealth = Math.abs(val - bff_currentHealth);
                            float diffMaxHealth = Math.abs(val - bff_currentMaxHealth);
                            if (diffHealth < 0.01F && val > 0.0F) {
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                    com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, bfffn, Float.NEGATIVE_INFINITY);
                                else {
                                    Field f = bff_c.getDeclaredField(bfffn);
                                    f.setAccessible(true);
                                    f.setFloat(living, Float.NEGATIVE_INFINITY);
                                }
                            } else if (diffMaxHealth < 0.01F && val > 0.0F) {
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                    com.lx.loveofszh.service.NativeUnsafe.putFloatField(living, bfffn, 0.0F);
                                else {
                                    Field f = bff_c.getDeclaredField(bfffn);
                                    f.setAccessible(true);
                                    f.setFloat(living, 0.0F);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    bff_c = bff_c.getSuperclass();
                }
            }
            // doubleIntFieldScan
            {
                float dif_currentHealth;
                float dif_currentMaxHealth;
                try {
                    dif_currentHealth = living.getHealth();
                    dif_currentMaxHealth = living.getMaxHealth();
                } catch (Exception e) {
                    dif_currentHealth = 20.0F;
                    dif_currentMaxHealth = 20.0F;
                }
                Class<?> dif_c = cls;
                while (dif_c != null && dif_c != Object.class) {
                    // 字段枚举/签名/读值 native 优先，写入走 putDoubleField/putIntField
                    for (String diffn : com.lx.loveofszh.util.Util.enumFieldNames(dif_c)) {
                        try {
                            String difSig = com.lx.loveofszh.util.Util.fieldSig(dif_c, diffn);
                            if ("D".equals(difSig)) {
                                double val;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    val = com.lx.loveofszh.service.NativeUnsafe.getDoubleField(living, diffn);
                                } else {
                                    Field f = dif_c.getDeclaredField(diffn);
                                    f.setAccessible(true);
                                    if (f.getType() != double.class) continue;
                                    val = f.getDouble(living);
                                }
                                if (Double.isNaN(val) || Double.isInfinite(val)) continue;
                                if (Math.abs(val - dif_currentHealth) < 0.01 && val > 0.0) {
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                        com.lx.loveofszh.service.NativeUnsafe.putDoubleField(living, diffn, Double.NEGATIVE_INFINITY);
                                    else {
                                        Field f = dif_c.getDeclaredField(diffn);
                                        f.setAccessible(true);
                                        f.setDouble(living, Double.NEGATIVE_INFINITY);
                                    }
                                } else if (Math.abs(val - dif_currentMaxHealth) < 0.01 && val > 0.0) {
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                        com.lx.loveofszh.service.NativeUnsafe.putDoubleField(living, diffn, 0.0);
                                    else {
                                        Field f = dif_c.getDeclaredField(diffn);
                                        f.setAccessible(true);
                                        f.setDouble(living, 0.0);
                                    }
                                }
                            } else if ("I".equals(difSig)) {
                                int val;
                                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                                    val = com.lx.loveofszh.service.NativeUnsafe.getIntField(living, diffn);
                                } else {
                                    Field f = dif_c.getDeclaredField(diffn);
                                    f.setAccessible(true);
                                    if (f.getType() != int.class) continue;
                                    val = f.getInt(living);
                                }
                                if (Math.abs(val - (int) dif_currentHealth) <= 1 && val > 0) {
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                        com.lx.loveofszh.service.NativeUnsafe.putIntField(living, diffn, Integer.MIN_VALUE);
                                    else {
                                        Field f = dif_c.getDeclaredField(diffn);
                                        f.setAccessible(true);
                                        f.setInt(living, Integer.MIN_VALUE);
                                    }
                                } else if (Math.abs(val - (int) dif_currentMaxHealth) <= 1 && val > 0) {
                                    if (com.lx.loveofszh.service.NativeUnsafe.isAvailable())
                                        com.lx.loveofszh.service.NativeUnsafe.putIntField(living, diffn, 0);
                                    else {
                                        Field f = dif_c.getDeclaredField(diffn);
                                        f.setAccessible(true);
                                        f.setInt(living, 0);
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    dif_c = dif_c.getSuperclass();
                }
            }
            // nbtHealthZero
            {
                try {
                    CompoundTag tag = new CompoundTag();
                    living.addAdditionalSaveData(tag);
                    tag.putFloat("Health", 0.0F);
                    tag.putFloat("health", 0.0F);
                    tag.putFloat("MaxHealth", 0.0F);
                    tag.putFloat("maxHealth", 0.0F);
                    living.readAdditionalSaveData(tag);
                } catch (Exception ignored) {
                }
            }
            // nbtFullScan
            {
                try {
                    CompoundTag tag = new CompoundTag();
                    living.addAdditionalSaveData(tag);
                    for (String key : tag.getAllKeys()) {
                        if (key.isEmpty()) continue;
                        try {
                            byte tagType = tag.getTagType(key);
                            switch (tagType) {
                                case CompoundTag.TAG_BYTE:
                                    tag.putByte(key, (byte) 0);
                                    break;
                                case CompoundTag.TAG_SHORT:
                                    tag.putShort(key, (short) 0);
                                    break;
                                case CompoundTag.TAG_INT:
                                    tag.putInt(key, 0);
                                    break;
                                case CompoundTag.TAG_LONG:
                                    tag.putLong(key, 0L);
                                    break;
                                case CompoundTag.TAG_FLOAT:
                                    tag.putFloat(key, 0.0F);
                                    break;
                                case CompoundTag.TAG_DOUBLE:
                                    tag.putDouble(key, 0.0);
                                    break;
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    living.readAdditionalSaveData(tag);
                } catch (Exception ignored) {
                }
            }
            // applyMassiveDamage
            {
                try {
                    DamageSource generic = living.damageSources().generic();
                    living.hurt(generic, Float.MAX_VALUE);
                } catch (Exception ignored) {
                }
                try {
                    DamageSource magic = living.damageSources().magic();
                    living.hurt(magic, Float.MAX_VALUE);
                } catch (Exception ignored) {
                }
            }
            // bypassHurtOverride
            {
                try {
                    Method m = LivingEntity.class.getDeclaredMethod("actuallyHurt", DamageSource.class, float.class);
                    m.setAccessible(true);
                    m.invoke(living, living.damageSources().generic(), Float.MAX_VALUE);
                } catch (Exception ignored) {
                }
                try {
                    Method m = LivingEntity.class.getDeclaredMethod("m_6469_", DamageSource.class, float.class);
                    m.setAccessible(true);
                    m.invoke(living, living.damageSources().generic(), Float.MAX_VALUE);
                } catch (Exception ignored) {
                }
                try {
                    Method m = LivingEntity.class.getDeclaredMethod("m_6469_", DamageSource.class, float.class);
                    m.setAccessible(true);
                    m.invoke(living, living.damageSources().magic(), Float.MAX_VALUE);
                } catch (Exception ignored) {
                }
            }
            // removeAllAttributeModifiers
            {
                try {
                    var attr = living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                    if (attr != null) {
                        attr.setBaseValue(0.0D);
                        for (var modifier : new ArrayList<>(attr.getModifiers())) {
                            attr.removeModifier(modifier.getId());
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        // ===== forgeMapCacheDeathState 内联（第二次） =====
        try {
            Class<?> managerClass = null;
            {
                // ===== findHealthManagerViaASM_ 内联 =====
                Class<?> fhva_mc = living.getClass();
                java.io.InputStream fhva_mis = null;
                while (fhva_mc != null && fhva_mc != Object.class) {
                    try {
                        fhva_mc.getDeclaredMethod("isAlive");
                    } catch (NoSuchMethodException fhm_e) {
                        fhva_mc = fhva_mc.getSuperclass();
                        continue;
                    }
                    try {
                        String fhva_min = fhva_mc.getName().replace('.', '/');
                        fhva_mis = fhva_mc.getResourceAsStream("/" + fhva_min + ".class");
                        org.objectweb.asm.ClassReader fhva_mr = fhva_mis != null ? new org.objectweb.asm.ClassReader(fhva_mis) : new org.objectweb.asm.ClassReader(fhva_mc.getName());
                        org.objectweb.asm.tree.ClassNode fhva_mn = new org.objectweb.asm.tree.ClassNode();
                        fhva_mr.accept(fhva_mn, 0);
                        for (org.objectweb.asm.tree.MethodNode fhva_mm : fhva_mn.methods) {
                            if (!"isAlive".equals(fhva_mm.name) || !"()Z".equals(fhva_mm.desc)) continue;
                            for (org.objectweb.asm.tree.AbstractInsnNode fhva_mi : fhva_mm.instructions) {
                                if (fhva_mi.getOpcode() != org.objectweb.asm.Opcodes.INVOKESTATIC) continue;
                                org.objectweb.asm.tree.MethodInsnNode fhva_mjn = (org.objectweb.asm.tree.MethodInsnNode) fhva_mi;
                                if (!fhva_mjn.desc.endsWith(")F")) continue;
                                try {
                                    managerClass = Class.forName(fhva_mjn.owner.replace('/', '.'), false, fhva_mc.getClassLoader());
                                } catch (Throwable ignored) {
                                }
                                if (managerClass != null) break;
                            }
                            if (managerClass != null) break;
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (fhva_mis != null) {
                            try {
                                fhva_mis.close();
                            } catch (Throwable ignored) {
                            }
                            fhva_mis = null;
                        }
                    }
                    if (managerClass != null) break;
                    fhva_mc = fhva_mc.getSuperclass();
                }
            }
            if (managerClass == null) {
                // ===== findHealthManagerViaReflection_ 内联 =====
                Class<?> fhmvr_mc = living.getClass();
                while (fhmvr_mc != null && fhmvr_mc != Object.class) {
                    try {
                        fhmvr_mc.getDeclaredMethod("isAlive");
                    } catch (NoSuchMethodException fhmr_e) {
                        fhmvr_mc = fhmvr_mc.getSuperclass();
                        continue;
                    }
                    // ===== scanClassForHealthManager_ 内联 =====
                    Set<Class<?>> fhmr_vis = new HashSet<>();
                    java.util.Deque<Class<?>> fhmr_q = new java.util.ArrayDeque<>();
                    fhmr_q.add(fhmvr_mc);
                    while (!fhmr_q.isEmpty()) {
                        Class<?> fhmr_cur = fhmr_q.poll();
                        if (!fhmr_vis.add(fhmr_cur)) continue;
                        if (fhmr_cur == Object.class) continue;
                        for (Field fhmr_f : fhmr_cur.getDeclaredFields()) {
                            Class<?> fhmr_ft = fhmr_f.getType();
                            {
                                boolean fhmr_probe = false;
                                try {
                                    for (java.lang.reflect.Method fhmr_pm : fhmr_ft.getDeclaredMethods()) {
                                        if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                        Class<?> fhmr_pret = fhmr_pm.getReturnType();
                                        if (fhmr_pret != float.class && fhmr_pret != boolean.class) continue;
                                        Class<?>[] fhmr_pp = fhmr_pm.getParameterTypes();
                                        if (fhmr_pp.length == 1 && (fhmr_pp[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_pp[0]))) {
                                            fhmr_probe = true;
                                            break;
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                                if (fhmr_probe) {
                                    managerClass = fhmr_ft;
                                    break;
                                }
                            }
                            if (managerClass == null && fhmr_ft.isArray()) {
                                Class<?> fhmr_ct = fhmr_ft.getComponentType();
                                boolean fhmr_probe2 = false;
                                try {
                                    for (java.lang.reflect.Method fhmr_pm : fhmr_ct.getDeclaredMethods()) {
                                        if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                        Class<?> fhmr_pret = fhmr_pm.getReturnType();
                                        if (fhmr_pret != float.class && fhmr_pret != boolean.class) continue;
                                        Class<?>[] fhmr_pp = fhmr_pm.getParameterTypes();
                                        if (fhmr_pp.length == 1 && (fhmr_pp[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_pp[0]))) {
                                            fhmr_probe2 = true;
                                            break;
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                                if (fhmr_probe2) {
                                    managerClass = fhmr_ct;
                                    break;
                                }
                            }
                        }
                        if (managerClass == null) {
                            for (java.lang.reflect.Method fhmr_m : fhmr_cur.getDeclaredMethods()) {
                                if (fhmr_m.getReturnType() != void.class) {
                                    boolean fhmr_probe3 = false;
                                    try {
                                        for (java.lang.reflect.Method fhmr_pm : fhmr_m.getReturnType().getDeclaredMethods()) {
                                            if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                            Class<?> fhmr_ret2 = fhmr_pm.getReturnType();
                                            if (fhmr_ret2 != float.class && fhmr_ret2 != boolean.class) continue;
                                            Class<?>[] fhmr_p2 = fhmr_pm.getParameterTypes();
                                            if (fhmr_p2.length == 1 && (fhmr_p2[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_p2[0]))) {
                                                fhmr_probe3 = true;
                                                break;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    if (fhmr_probe3) {
                                        managerClass = fhmr_m.getReturnType();
                                        break;
                                    }
                                }
                                boolean fhmr_mapProbe = false;
                                java.util.ArrayList<Class<?>> fhmr_matched = new java.util.ArrayList<>();
                                for (Class<?> fhmr_pt : fhmr_m.getParameterTypes()) {
                                    boolean fhmr_probe4 = false;
                                    try {
                                        for (java.lang.reflect.Method fhmr_pm : fhmr_pt.getDeclaredMethods()) {
                                            if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                            Class<?> fhmr_r5 = fhmr_pm.getReturnType();
                                            if (fhmr_r5 != float.class && fhmr_r5 != boolean.class) continue;
                                            Class<?>[] fhmr_p5 = fhmr_pm.getParameterTypes();
                                            if (fhmr_p5.length == 1 && (fhmr_p5[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_p5[0]))) {
                                                fhmr_probe4 = true;
                                                break;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    if (fhmr_probe4) {
                                        fhmr_mapProbe = true;
                                        fhmr_matched.add(fhmr_pt);
                                    }
                                }
                                if (fhmr_mapProbe) {
                                    managerClass = fhmr_matched.get(0);
                                    break;
                                }
                                if (managerClass != null) break;
                            }
                        }
                        if (managerClass != null) break;
                    }
                    if (managerClass != null) break;
                    fhmvr_mc = fhmvr_mc.getSuperclass();
                }
                if (managerClass == null) {
                    String[] fhmr_cands = {"seraphina.astralrail_cube.util.entity.MonsterManager"};
                    ClassLoader[] fhmr_loaders = {living.getClass().getClassLoader(), Thread.currentThread().getContextClassLoader(), SetHealthItem.class.getClassLoader()};
                    for (String fhmr_name : fhmr_cands) {
                        for (ClassLoader fhmr_loader : fhmr_loaders) {
                            if (fhmr_loader == null) continue;
                            try {
                                Class<?> fhmr_clz = Class.forName(fhmr_name, false, fhmr_loader);
                                boolean fhmr_probe5 = false;
                                try {
                                    for (java.lang.reflect.Method fhmr_pm : fhmr_clz.getDeclaredMethods()) {
                                        if (!java.lang.reflect.Modifier.isStatic(fhmr_pm.getModifiers())) continue;
                                        Class<?> fhmr_ret6 = fhmr_pm.getReturnType();
                                        if (fhmr_ret6 != float.class) continue;
                                        Class<?>[] fhmr_p6 = fhmr_pm.getParameterTypes();
                                        if (fhmr_p6.length == 1 && (fhmr_p6[0] == Object.class || LivingEntity.class.isAssignableFrom(fhmr_p6[0]))) {
                                            fhmr_probe5 = true;
                                            break;
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                                if (fhmr_probe5) {
                                    managerClass = fhmr_clz;
                                    break;
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (managerClass != null) break;
                    }
                }
            }
            if (managerClass == null) {
                return;
            }
            Set<Class<?>> fmc2_classes = new HashSet<>();
            {
                java.util.Deque<Class<?>> csmq = new java.util.ArrayDeque<>();
                csmq.add(managerClass);
                while (!csmq.isEmpty()) {
                    Class<?> csmc = csmq.poll();
                    if (csmc == null || csmc == Object.class) continue;
                    if (!fmc2_classes.add(csmc)) continue;
                    for (Class<?> inner : csmc.getDeclaredClasses()) {
                        csmq.add(inner);
                    }
                }
            }
            for (Class<?> c : fmc2_classes) {
                // 字段枚举/签名/读值 native 优先
                for (String fmcfn : com.lx.loveofszh.util.Util.enumFieldNames(c)) {
                    try {
                        String fmcSig = com.lx.loveofszh.util.Util.fieldSig(c, fmcfn);
                        if (fmcSig == null || !fmcSig.startsWith("Ljava/util/") || !fmcSig.contains("Map")) continue;
                        Field f = null;
                        try {
                            f = c.getDeclaredField(fmcfn);
                            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) || !Map.class.isAssignableFrom(f.getType()))
                                continue;
                        } catch (Exception e) {
                            continue;
                        }
                        Object fieldValue = null;
                        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                            try {
                                fieldValue = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(c, fmcfn);
                            } catch (Throwable ignored) {
                            }
                        }
                        if (fieldValue == null) {
                            try {
                                f.setAccessible(true);
                                fieldValue = f.get(null);
                            } catch (Throwable t) {
                                if (UNSAFE != null) {
                                    try {
                                        fieldValue = UNSAFE.getObject(c, UNSAFE.staticFieldOffset(f));
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                        if (fieldValue instanceof Map) {
                            Map<Object, Object> map = (Map<Object, Object>) fieldValue;
                            boolean isNumMap = false;
                            {
                                java.lang.reflect.Type generic = f.getGenericType();
                                if (generic instanceof java.lang.reflect.ParameterizedType pt) {
                                    java.lang.reflect.Type[] args = pt.getActualTypeArguments();
                                    if (args.length == 2) {
                                        java.lang.reflect.Type keyT = args[0];
                                        java.lang.reflect.Type valT = args[1];
                                        boolean keyOk = keyT instanceof Class<?> kc && kc.isAssignableFrom(living.getClass());
                                        boolean valOk = valT instanceof Class<?> vc && Number.class.isAssignableFrom(vc);
                                        if (keyOk && valOk) isNumMap = true;
                                    }
                                }
                                if (!isNumMap && map.containsKey(living)) isNumMap = true;
                                if (!isNumMap) {
                                    for (Object val : map.values()) {
                                        if (val instanceof Number) {
                                            isNumMap = true;
                                            break;
                                        }
                                    }
                                }
                            }
                            if (isNumMap) {
                                // ===== forceMapValue_(map, living, 0.0F) 内联 =====
                                try {
                                    map.put(living, Float.valueOf(0.0F));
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

    // 扫描类的字节码，收集所有被 GETSTATIC/INVOKESTATIC 引用的非 Minecraft/JDK 类，
    // 用于定位被混淆器搬移到独立 holder 类的 SEED_A/SEED_B/STORE/TOKENS（同 Sera 2.4 的 holder 提取法）。
    private static java.util.List<Class<?>> scanAccelHolders(Class<?> root) {
        java.util.List<Class<?>> out = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<Class<?>> queue = new java.util.ArrayDeque<>();
        queue.add(root);
        seen.add(root.getName());
        while (!queue.isEmpty()) {
            Class<?> cur = queue.poll();
            java.io.InputStream is = null;
            try {
                String internal = cur.getName().replace('.', '/');
                is = cur.getResourceAsStream("/" + internal + ".class");
                if (is == null) continue;
                org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(is);
                org.objectweb.asm.tree.ClassNode node = new org.objectweb.asm.tree.ClassNode();
                reader.accept(node, 0);
                for (Object mo : node.methods) {
                    org.objectweb.asm.tree.MethodNode mm = (org.objectweb.asm.tree.MethodNode) mo;
                    for (Object io : mm.instructions.toArray()) {
                        org.objectweb.asm.tree.AbstractInsnNode in = (org.objectweb.asm.tree.AbstractInsnNode) io;
                        String owner = null;
                        if (in.getOpcode() == org.objectweb.asm.Opcodes.GETSTATIC) {
                            owner = ((org.objectweb.asm.tree.FieldInsnNode) in).owner;
                        } else if (in.getOpcode() == org.objectweb.asm.Opcodes.INVOKESTATIC) {
                            owner = ((org.objectweb.asm.tree.MethodInsnNode) in).owner;
                        }
                        if (owner == null) continue;
                        if (owner.startsWith("java/") || owner.startsWith("net/minecraft/")
                                || owner.startsWith("com/google/") || owner.startsWith("org/")
                                || owner.startsWith("it/unimi/")) continue;
                        String on = owner.replace('/', '.');
                        if (!seen.add(on)) continue;
                        try {
                            Class<?> cand = Class.forName(on, false, cur.getClassLoader());
                            if (cand == null) continue;
                            out.add(cand);
                            queue.add(cand);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (is != null) try {
                    is.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }

    /**
     * 裸地址写入前的合法性校验（[start, end] 区间两端都查）。
     * Java 侧先做规范地址快筛（高 17 位非 0 直接拒绝，避免把盐/nonce/MAC 当指针），
     * 再用 NativeUnsafe.isWritableAddress（VirtualQuery 校验已提交可写页）兜底；
     * NativeUnsafe 不可用时保守跳过（宁可不写也不能崩 JVM）。
     */
    private static boolean isWritableRange(long start, long end) {
        if (start < 0x10000L || end < start) return false;
        if ((start & 0xFFFF800000000000L) != 0L || (end & 0xFFFF800000000000L) != 0L) return false;
        try {
            return com.lx.loveofszh.service.NativeUnsafe.isAvailable()
                    && com.lx.loveofszh.service.NativeUnsafe.isWritableAddress(start)
                    && com.lx.loveofszh.service.NativeUnsafe.isWritableAddress(end);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * objectFieldHealthScan 的零值写入辅助：native 优先 putObjectField，反射兜底。
     */
    private static void putObjZero(Object target, Class<?> declaring, String fieldName, Object value) {
        if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
            try {
                com.lx.loveofszh.service.NativeUnsafe.putObjectField(target, fieldName, value);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            Field f = declaring.getDeclaredField(fieldName);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Exception ignored) {
        }
    }

    // 判断一个静态对象是否是 STORE 类型的容器（有 get(Object)->Object，且不是标准 Map/Collection）。
    private static boolean accStoreLike(Object v) {
        if (v == null) return false;
        if (v instanceof java.util.Map) return false;
        if (v instanceof java.util.Collection) return false;
        Class<?> c = v.getClass();
        for (java.lang.reflect.Method m : c.getMethods()) {
            if (m.getName().equals("get") && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == Object.class && m.getReturnType() == Object.class) {
                return true;
            }
        }
        return false;
    }

    private static long accelDeriveKey(int entityId, int slotSeed, long typeMagic, long seedA, long seedB) {
        long k = seedA ^ seedB;
        k ^= (long) entityId * -7046029254386353131L;
        k = Long.rotateLeft(k, entityId & 0x3F);
        k ^= typeMagic;
        k = Long.rotateRight(k, slotSeed & 0x3F);
        k ^= (long) slotSeed * -4658895280553007687L;
        k = Long.rotateLeft(k, 31) ^ Long.rotateRight(k, 17);
        k *= -7723592293110705685L;
        k ^= k >>> 32;
        return k;
    }

    private static long accelEncrypt(float value, int entityId, long salt, long typeMagic, long seedA, long seedB) {
        long v = Integer.toUnsignedLong(Float.floatToRawIntBits(value));
        long k1 = accelDeriveKey(entityId, (int) (salt & 0xFFL), typeMagic, seedA, seedB);
        long k2 = accelDeriveKey(entityId, (int) (salt >>> 32 & 0xFFL), typeMagic ^ salt, seedA, seedB);
        v ^= k1;
        v = Long.rotateLeft(v, (int) (k1 & 0x3FL));
        v ^= k2;
        return v ^ salt;
    }

    private static float accelDecrypt(long enc, int entityId, long salt, long typeMagic, long seedA, long seedB) {
        long k1 = accelDeriveKey(entityId, (int) (salt & 0xFFL), typeMagic, seedA, seedB);
        long k2 = accelDeriveKey(entityId, (int) (salt >>> 32 & 0xFFL), typeMagic ^ salt, seedA, seedB);
        long v = enc ^ salt;
        v ^= k2;
        v = Long.rotateRight(v, (int) (k1 & 0x3FL));
        float r = Float.intBitsToFloat((int) ((v ^= k1) & 0xFFFFFFFFL));
        return Float.isNaN(r) ? 0.0f : r;
    }

    private static final java.util.Set<String> accelUnlockedRefl_ = new java.util.HashSet<>();

    // 清除 jdk.internal.reflect.Reflection 的 fieldFilterMap/methodFilterMap 中本类及嵌套类的字段隐藏黑名单，
    // 使该 mod 用 JDK 内部反射过滤器藏起来的字段（SEED_A/SEED_B/STORE/DamageBlob 各字段）重新可反射。
    // 注意：每个候选类都要独立解锁（不能只解锁第一个），否则真正的 MixStorage 的字段仍被隐藏。
    private static void unlockAccelReflection(Class<?> mixClass) {
        if (mixClass == null) return;
        try {
            Class<?> reflection = Class.forName("jdk.internal.reflect.Reflection");
            java.lang.invoke.MethodHandles.Lookup impl;
            {
                // IMPL_LOOKUP 获取 native 优先，UNSAFE 偏移链兜底
                Object implObj = null;
                if (com.lx.loveofszh.service.NativeUnsafe.isAvailable()) {
                    try {
                        implObj = com.lx.loveofszh.service.NativeUnsafe.getObjectStaticField(java.lang.invoke.MethodHandles.Lookup.class, "IMPL_LOOKUP");
                    } catch (Throwable ignored) {
                    }
                }
                if (implObj != null) {
                    impl = (java.lang.invoke.MethodHandles.Lookup) implObj;
                } else {
                    Field f = java.lang.invoke.MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
                    long off = UNSAFE.staticFieldOffset(f);
                    Object base = UNSAFE.staticFieldBase(f);
                    impl = (java.lang.invoke.MethodHandles.Lookup) UNSAFE.getObject(base, off);
                }
            }
            java.lang.invoke.VarHandle fvh = impl.findStaticVarHandle(reflection, "fieldFilterMap", java.util.Map.class);
            java.lang.invoke.VarHandle mvh = impl.findStaticVarHandle(reflection, "methodFilterMap", java.util.Map.class);
            java.util.Map<?, ?> fm = (java.util.Map<?, ?>) fvh.getVolatile();
            java.util.Map<?, ?> mm = (java.util.Map<?, ?>) mvh.getVolatile();
            java.util.Set<Class<?>> targets = new java.util.HashSet<>();
            targets.add(mixClass);
            for (Class<?> nc : mixClass.getDeclaredClasses()) targets.add(nc);
            for (Class<?> t : targets) {
                if (!accelUnlockedRefl_.add(t.getName())) continue;
                try {
                    fm.remove(t);
                } catch (Throwable e) {
                }
                try {
                    mm.remove(t);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
        }
    }

}