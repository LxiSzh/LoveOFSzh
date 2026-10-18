package com.lx.loveofszh.service;

import com.lx.loveofszh.bytecode.Helper;
import net.minecraftforge.fml.loading.ImmediateWindowProvider;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/**
 * Move this module's IWP service record to the front of the current module layer's
 * ServicesCatalog. Forge has no numeric IWP priority; its ServiceLoader order is
 * the only ordering point before it invokes provider names.
 */
final class ImmediateWindowServicePriority {
    private static final String SERVICE_NAME = ImmediateWindowProvider.class.getName();

    private ImmediateWindowServicePriority() {}

    static void promote() {
        try {
            Module module = LOSEarlyWindowProvider.class.getModule();
            ModuleLayer layer = module.getLayer();
            if (layer == null) return;

            Unsafe unsafe = Helper.getUnsafeInstance();
            if (unsafe == null) return;
            Object catalog = get(unsafe, layer, field(ModuleLayer.class, "servicesCatalog"));
            if (catalog == null) return;

            Object rawMap = get(unsafe, catalog, field(catalog.getClass(), "map"));
            if (!(rawMap instanceof Map<?, ?>)) return;

            Object providers = ((Map<?, ?>) rawMap).get(SERVICE_NAME);
            if (!(providers instanceof List<?> providerList)) return;

            Object[] current = providerList.toArray();
            int ownIndex = -1;
            for (int i = 0; i < current.length; i++) {
                Object providerModule = get(unsafe, current[i], findField(current[i].getClass(), "module"));
                if (providerModule == module) {
                    ownIndex = i;
                    break;
                }
            }
            if (ownIndex <= 0) return;

            Object[] reordered = current.clone();
            Object ownProvider = reordered[ownIndex];
            System.arraycopy(reordered, 0, reordered, 1, ownIndex);
            reordered[0] = ownProvider;

            // JDK 17 ListN stores an array; its two-element List12 uses e0/e1.
            Field arrayField = findField(providers.getClass(), "array");
            if (arrayField != null) {
                put(unsafe, providers, arrayField, reordered);
            } else if (current.length == 2) {
                put(unsafe, providers, findField(providers.getClass(), "e0"), reordered[0]);
                put(unsafe, providers, findField(providers.getClass(), "e1"), reordered[1]);
            } else {
                return;
            }
            System.out.println("[LOS] IWP service order: promoted module " + module.getName()
                    + " from index " + ownIndex + " to index 0");
        } catch (Throwable t) {
            // Priority promotion is best-effort; never prevent Forge from loading the provider.
            System.out.println("[LOS] IWP service order: promotion unavailable: " + t);
        }
    }

    private static Object get(Unsafe unsafe, Object target, Field field) {
        if (field == null) return null;
        return unsafe.getObject(target, unsafe.objectFieldOffset(field));
    }

    private static void put(Unsafe unsafe, Object target, Field field, Object value) {
        unsafe.putObject(target, unsafe.objectFieldOffset(field), value);
    }

    private static Field field(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            return field;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            Field field = field(current, name);
            if (field != null) return field;
        }
        return null;
    }
}
