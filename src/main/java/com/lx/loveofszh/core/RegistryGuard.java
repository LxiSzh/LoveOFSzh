package com.lx.loveofszh.core;

import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.LOSTrace;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;


public final class RegistryGuard {

    private RegistryGuard() {
    }


    private static final Set<String> LOS_ITEM_KEYS = new HashSet<>();


    private static volatile boolean registryProtected = false;


    public static void protectItemRegistry() {

        LOS_ITEM_KEYS.add("loveofszh:loveofszh");
        LOS_ITEM_KEYS.add("loveofszh:deathitem");
        LOS_ITEM_KEYS.add("loveofszh:deathitem1");
        LOS_ITEM_KEYS.add("loveofszh:deathitem2");
        LOS_ITEM_KEYS.add("loveofszh:set_health_item");
        LOS_ITEM_KEYS.add("loveofszh:test_attack_item");
        LOS_ITEM_KEYS.add("loveofszh:lx_entity_spawn_egg");


        try {
            Object forgeReg = net.minecraftforge.registries.ForgeRegistries.ITEMS;
            boolean usedNative = false;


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


    public static void verifyItemRegistry() {
        if (!registryProtected) return;
        try {

            Field[] fields = com.lx.loveofszh.init.LOSItems.class.getDeclaredFields();
            for (Field f : fields) {
                try {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    if (!f.getType().getName().contains("RegistryObject")) continue;


                    Object regObj;
                    if (NativeUnsafe.isAvailable()) {

                        f.setAccessible(true);
                        regObj = f.get(null);
                    } else {
                        f.setAccessible(true);
                        regObj = f.get(null);
                    }
                    if (regObj == null) continue;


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
