package com.lx.loveofszh.util;
import com.lx.loveofszh.service.Helper;
import com.lx.loveofszh.service.JSNI;
import com.lx.loveofszh.service.LOSCore;
import com.lx.loveofszh.service.TransformService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.lwjgl.glfw.GLFW;
import java.lang.reflect.Method;
public class LOSThread {
    private static final int KEY_BACKSLASH = 220;
    private static final int MOUSE_BUTTON_2 = 2;
    private static final int MOUSE_BUTTON_1 = 1;
    private static final int KEY_LEFT_SHIFT = 160;
    static volatile Minecraft mc = Minecraft.getInstance();
    private static volatile boolean eopRetransformDone = false;
    private static void tryRetransformEOP() {
        if (eopRetransformDone) return;
        if (mc == null) return;
        if (mc.level == null) return;
        try {
            ClassLoader loader = TransformService.getModLoader();
            if (loader == null) return;
            String[] eopClasses = {
                "plz.lizi.endofplz.util.EOPUtil",
                "plz.lizi.endofplz.util.EOPThread"
            };
            java.util.Map<String, Class<?>> loadedEopClasses = new java.util.HashMap<>();
            for (String name : eopClasses) {
                Class<?> c = Helper.findLoadedClass(loader, name);
                if (c == null) return; 
                loadedEopClasses.put(name, c);
            }
            Class<?> eopUtilClass = loadedEopClasses.get("plz.lizi.endofplz.util.EOPUtil");
            if (eopUtilClass == null) return; 
            java.lang.reflect.Field sourceField = eopUtilClass.getDeclaredField("SOURCE");
            sourceField.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<String, byte[]> source = (java.util.Map<String, byte[]>) sourceField.get(null);
            java.util.Map<String, byte[]> backup = new java.util.HashMap<>();
            java.util.Map<String, byte[]> modified = new java.util.HashMap<>();
            for (String name : eopClasses) {
                Class<?> eopClass = loadedEopClasses.get(name);
                String vmName = name.replace(".", "/");
                byte[] eopBytes = source.get(vmName);
                if (eopBytes == null) {
                    continue;
                }
                backup.put(vmName, eopBytes); 
                byte[] modifiedBytes = LOSCore.reapplyMixinPro(eopBytes, vmName);
                if (modifiedBytes != null) {
                    source.put(vmName, modifiedBytes);
                    modified.put(vmName, modifiedBytes);
                }
            }
            boolean allSuccess = true;
            for (String name : eopClasses) {
                Class<?> eopClass = loadedEopClasses.get(name);
                Object result = JSNI.request("RetransformClass", eopClass);
                int errCode = (result instanceof Integer) ? (Integer) result : -1;
                if (errCode != 0) {
                    System.out.println("[*] class retransform error: " + name);
                    allSuccess = false;
                }
            }
            if (allSuccess) {
                eopRetransformDone = true;
            } else {
                for (java.util.Map.Entry<String, byte[]> entry : backup.entrySet()) {
                    source.put(entry.getKey(), entry.getValue());
                }
                System.out.println("[*] retransform failed, rolled back SOURCE map");
            }
        } catch (Throwable t) {
            System.out.println("[*] retransform error");
            t.printStackTrace();
        }
    }
    public static void threadSafe() {
        if (mc == null) return;
        ClientPacketListener connection = mc.getConnection();
        long lastCleanTime = 0;
        while (mc.isRunning()) {
            try {
                long now = System.currentTimeMillis();
                if (now - lastCleanTime > 30000) {
                    lastCleanTime = now;
                    try {
                        com.lx.loveofszh.service.LOSEarlyWindowProvider.fullGuardCleanup();
                    } catch (Throwable ignored) {}
                }
                tryRetransformEOP(); 
                Util.procAll();
                connection = mc.getConnection();
                Util.safeEntity(mc.player);
                Util.procLevel(mc.level);
                if (mc.level == null && !Util.CLINET_OWNERS.isEmpty()) {
                    Util.CLINET_OWNERS.clear();
                }
                MinecraftServer server = Util.getServer();
                if (server == null) {
                    if (!Util.SERVER_OWNERS.isEmpty()) {
                        Util.SERVER_OWNERS.clear();
                    }
                } else {
                    try {
                        java.util.List<ServerLevel> levels = new java.util.ArrayList<>();
                        for (ServerLevel sl : server.getAllLevels()) {
                            levels.add(sl);
                        }
                        for (ServerLevel serverLevel : levels) {
                            Util.procLevel(serverLevel);
                        }
                    } catch (java.util.ConcurrentModificationException e) {
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }
    public static void threadKey() {
        if (mc == null) return;
        boolean rButton = false;
        boolean lButton = false;
        while (mc.isRunning()) {
            try {
                if (Util.checkLOSOwner(mc.player)) {
                    if (Util.isKeyDown(KEY_BACKSLASH) && mc.isWindowActive() && !LOSCore.EOPEX_MODE) {
                        LOSCore.EOPEX_MODE = true;
                        JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwCreateWindow");
                        JSNI.request("Return", "Gdi32.dll", "StretchBlt");
                        JSNI.request("Return", "Gdi32.dll", "BitBlt");
                        JSNI.request("Return", "Gdi32.dll", "SetPixel");
                        JSNI.request("Return", "Msimg32.dll", "AlphaBlend");
                        JSNI.request("Return", "User32.dll", "EnableWindow");
                        JSNI.request("Return", "User32.dll", "FillRect");
                        JSNI.request("Return", "User32.dll", "CreateWindowExA");
                        JSNI.request("Return", "User32.dll", "CreateWindowExW");
                        JSNI.request("Return", "jvm.dll", "JVM_StartThread");
                    }
                    if ((mc.screen == null || !Util.isAllowScreen(mc.screen)) && mc.player.getInventory().selected == 0) {
                        if (Util.isKeyDown(MOUSE_BUTTON_2)) {
                            if (!rButton) {
                                rButton = true;
                            }
                        } else if (rButton) {
                            rButton = false;
                            if (Util.isKeyDown(KEY_LEFT_SHIFT)) {
                                Util.clearDeath();
                                for (Entity entityIn : Util.getClientEntities()) {
                                    Util.Attack(entityIn);
                                }
                                for (Entity entityIn : Util.getServerEntities()) {
                                    Util.Attack(entityIn);
                                }
                            } else {
                                for (Entity entityIn : Util.getClientEntities()) {
                                    Util.Attack(entityIn);
                                }
                                for (Entity entityIn : Util.getServerEntities()) {
                                    Util.Attack(entityIn);
                                }
                            }
                        }
                        if (Util.isKeyDown(MOUSE_BUTTON_1)) {
                            if (!lButton) {
                                lButton = true;
                            }
                        } else if (lButton) {
                            lButton = false;
                        }
                    }
                }
            } catch (Throwable t) {
                t.printStackTrace();
            }
            try { Thread.sleep(1); } catch (InterruptedException ignored) { break; }
        }
    }
    public static void start(String name) {
        for (Method method : LOSThread.class.getDeclaredMethods()) {
            if (method.getName().startsWith("thread")) {
                final Method m = method;
                Thread thread = new Thread(() -> {
                    try {
                        m.invoke(null);
                    } catch (Throwable t) {
                        t.printStackTrace();
                    }
                }, name + "-" + m.getName());
                thread.setDaemon(true);
                thread.start();
            }
        }
    }
}