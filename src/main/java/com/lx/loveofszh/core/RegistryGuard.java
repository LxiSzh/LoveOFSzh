package com.lx.loveofszh.core;

import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.LOSTrace;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 注册表保护（S7 自 LOSCore 拆出）：冻结 ForgeRegistries.ITEMS 内部 map，
 * 周期性校验 LOS 物品是否被反注册。与 LOSCore 仅剩调用关系，无状态回读。
 */
public final class RegistryGuard {

    private RegistryGuard() {
    }

    // ==================== 注册表保护 ====================

    /**
     * LOS 物品的 ResourceLocation 集合（用于校验是否被反注册）
     */
    private static final Set<String> LOS_ITEM_KEYS = new HashSet<>();
    /**
     * 已冻结的 ForgeRegistry map 引用（用于周期性校验）
     */
    private static volatile boolean registryProtected = false;

    /**
     * 防止物品被卸载注册：
     * 1. 记录所有 LOS 物品的 ResourceLocation
     * 2. 冻结 ForgeRegistry 内部 map 为不可修改版本（反射修改会抛 UnsupportedOperationException）
     * 优先使用 NativeUnsafe（绕过 Java 层反射拦截），原版反射作为 fallback
     * 3. 周期性校验（由 LOSThread 调用 verifyItemRegistry）
     */
    public static void protectItemRegistry() {
        // 1. 记录 LOS 物品 key
        LOS_ITEM_KEYS.add("loveofszh:loveofszh");
        LOS_ITEM_KEYS.add("loveofszh:deathitem");
        LOS_ITEM_KEYS.add("loveofszh:deathitem1");
        LOS_ITEM_KEYS.add("loveofszh:deathitem2");
        LOS_ITEM_KEYS.add("loveofszh:set_health_item");
        LOS_ITEM_KEYS.add("loveofszh:test_attack_item");
        LOS_ITEM_KEYS.add("loveofszh:lx_entity_spawn_egg");

        // 2. 冻结 ForgeRegistry 内部 map（仅保护非 BiMap 字段，避免破坏 BiMap 契约）
        try {
            Object forgeReg = net.minecraftforge.registries.ForgeRegistries.ITEMS;
            boolean usedNative = false;

            // 优先 NativeUnsafe（绕过 Java 层反射拦截）
            if (NativeUnsafe.isAvailable()) {
                try {
                    for (String fieldName : new String[]{"ids", "idToKey", "keyToId"}) {
                        try {
                            Object map = NativeUnsafe.getObjectField(forgeReg, fieldName);
                            if (map instanceof Map && !(map instanceof com.google.common.collect.BiMap)) {
                                @SuppressWarnings("unchecked")
                                Map<Object, Object> orig = (Map<Object, Object>) map;
                                NativeUnsafe.putObjectField(forgeReg, fieldName, java.util.Collections.unmodifiableMap(orig));
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("RegistryGuard.protectItemRegistry", ignored);
                            // 字段名可能在不同 Forge 版本不同，跳过
                        }
                    }
                    registryProtected = true;
                    usedNative = true;
                    System.out.println("[LOS] item registry protected via NativeUnsafe (LOS_ITEM_KEYS=" + LOS_ITEM_KEYS.size() + ")");
                } catch (Throwable t) {
                    System.out.println("[LOS] protectItemRegistry: NativeUnsafe freeze failed, fallback to reflect");
                    t.printStackTrace(System.out);
                }
            }

            // Fallback: 原版反射
            if (!usedNative) {
                Class<?> forgeRegClass = forgeReg.getClass();
                for (String fieldName : new String[]{"ids", "idToKey", "keyToId"}) {
                    try {
                        Field f = forgeRegClass.getDeclaredField(fieldName);
                        f.setAccessible(true);
                        Object map = f.get(forgeReg);
                        if (map instanceof Map && !(map instanceof com.google.common.collect.BiMap)) {
                            @SuppressWarnings("unchecked")
                            Map<Object, Object> orig = (Map<Object, Object>) map;
                            f.set(forgeReg, java.util.Collections.unmodifiableMap(orig));
                        }
                    } catch (NoSuchFieldException ignored) {
                        LOSTrace.swallowed("RegistryGuard.protectItemRegistry", ignored);
                    }
                }
                registryProtected = true;
                System.out.println("[LOS] item registry protected via reflect fallback (LOS_ITEM_KEYS=" + LOS_ITEM_KEYS.size() + ")");
            }
        } catch (Throwable t) {
            System.out.println("[LOS] protectItemRegistry: freeze failed");
            t.printStackTrace(System.out);
        }
    }

    /**
     * 周期性校验物品注册表：检查 LOS 物品是否被反注册。
     * 由 LOSThread 每 30 秒调用一次。
     * 优先使用 NativeUnsafe 读字段，原版反射作为 fallback。
     */
    public static void verifyItemRegistry() {
        if (!registryProtected) return;
        try {
            // 检查 LOSItems 中所有 RegistryObject 的 get() 是否返回 null
            Field[] fields = com.lx.loveofszh.init.LOSItems.class.getDeclaredFields();
            for (Field f : fields) {
                try {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    if (!f.getType().getName().contains("RegistryObject")) continue;

                    // 读取静态字段值
                    Object regObj;
                    if (NativeUnsafe.isAvailable()) {
                        // NativeUnsafe 不支持读静态字段，用反射 fallback
                        f.setAccessible(true);
                        regObj = f.get(null);
                    } else {
                        f.setAccessible(true);
                        regObj = f.get(null);
                    }
                    if (regObj == null) continue;

                    // RegistryObject.get() 应该返回非 null
                    try {
                        Object value = ((java.util.function.Supplier<?>) regObj).get();
                        if (value == null) {
                            System.out.println("[LOS] verifyItemRegistry: " + f.getName() + " returned null — registry may be tampered");
                        }
                    } catch (Throwable t) {
                        System.out.println("[LOS] verifyItemRegistry: " + f.getName() + " get() failed — registry tampered");
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("RegistryGuard.verifyItemRegistry", ignored);
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("RegistryGuard.verifyItemRegistry", ignored);
        }
    }
}
