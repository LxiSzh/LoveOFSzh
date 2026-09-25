package com.lx.loveofszh.core;

import com.lx.loveofszh.util.EntityUtil;
import com.lx.loveofszh.bytecode.Helper;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.service.TransformService;
import com.lx.loveofszh.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Method;

/**
 * LOS 后台线程 — 对标 EOPThread。
 * <p>
 * 两个线程:
 * <ul>
 *   <li>threadSafe — 持续处理实体/玩家安全（procAll, safeEntity, procLevel）</li>
 *   <li>threadKey — 热键检测（EOPEX 模式切换 + 攻击快捷键）</li>
 * </ul>
 */
public class LOSThread {

    private static final int KEY_BACKSLASH = 220;
    private static final int MOUSE_BUTTON_2 = 2;
    private static final int MOUSE_BUTTON_1 = 1;
    private static final int KEY_LEFT_SHIFT = 160;

    static Minecraft mc = Minecraft.getInstance();
    private static volatile boolean eopRetransformDone = false;

    /**
     * 保存线程引用，供存活检测和重启使用
     */
    private static final java.util.Map<String, Thread> THREADS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile String threadNamePrefix = "LOSThread";

    /**
     * 启动所有 thread* 方法作为守护线程。
     */
    public static void start(String name) {
        threadNamePrefix = name;
        for (Method method : LOSThread.class.getDeclaredMethods()) {
            if (method.getName().startsWith("thread")) {
                final Method m = method;
                String threadName = name + "-" + m.getName();
                Thread thread = new Thread(() -> {
                    try {
                        m.invoke(null);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }, threadName);
                thread.setDaemon(true);
                thread.start();
                THREADS.put(m.getName(), thread);
            }
        }
    }

    /**
     * 检测所有 LOSThread 线程是否存活
     */
    public static boolean isAlive() {
        if (THREADS.isEmpty()) return false;
        for (Thread t : THREADS.values()) {
            if (t == null || !t.isAlive()) return false;
        }
        return true;
    }

    /**
     * 检测并重启死掉的线程（应对 pig2mod Thread.stop()）
     */
    public static void restartDeadThreads() {
        for (Method method : LOSThread.class.getDeclaredMethods()) {
            if (method.getName().startsWith("thread")) {
                Thread t = THREADS.get(method.getName());
                if (t == null || !t.isAlive()) {
                    final Method m = method;
                    String threadName = threadNamePrefix + "-" + m.getName();
                    Thread newThread = new Thread(() -> {
                        try {
                            m.invoke(null);
                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                    }, threadName);
                    newThread.setDaemon(true);
                    newThread.start();
                    THREADS.put(m.getName(), newThread);
                    System.out.println("[LOS] LOSThread: restarted dead thread: " + threadName);
                }
            }
        }
    }

    public static void threadSafe() {
        ClientPacketListener connection = mc.getConnection();
        long lastCleanTime = 0;
        long lastWatchdogCheck = 0;
        long lastTamperCheck = 0;
        long lastThreadCheck = 0;
        long lastAttackJvmtiTime = 0;
        long lastRegistryCheck = 0;

        while (mc.isRunning()) {
            try {
                long now = System.currentTimeMillis();

                // 事件驱动清除：每 2 秒检测 ServiceLookup/LaunchPlugins 篡改
                // 发现篡改立即触发 fullGuardCleanup（不再等 30 秒）
                if (now - lastTamperCheck > 2000) {
                    lastTamperCheck = now;
                    try {
                        if (com.lx.loveofszh.service.LOSEarlyWindowProvider.detectTampering()) {
                            com.lx.loveofszh.service.LOSEarlyWindowProvider.fullGuardCleanup(false);
                            lastCleanTime = now; // 重置周期计时
                        }
                    } catch (Throwable ignored) {
                    }
                }

                // 事件驱动清除：每 2 秒检测敌方线程创建
                if (now - lastThreadCheck > 2000) {
                    lastThreadCheck = now;
                    try {
                        com.lx.loveofszh.service.LOSEarlyWindowProvider.detectAndNukeEnemyThread();
                    } catch (Throwable ignored) {
                    }
                }

                // 每 30 秒清除一次敌方 Service（应对敌方 mod 的持续反制）
                // 由 clean-service 开关控制
                // 使用非激进模式：不调用 restoreTamperedClasses（避免 Class.forName + RedefineClass 在运行时触发类加载递归）
                // restoreTamperedClasses 只在 LOSCore.init 中调用一次
                if (now - lastCleanTime > 30000) {
                    lastCleanTime = now;
                    try {
                        com.lx.loveofszh.service.LOSEarlyWindowProvider.fullGuardCleanup(false);
                    } catch (Throwable ignored) {
                    }
                }

                // attack-jvmti：每 5 秒执行一次（独立于 clean-service）
                // 瘫痪 InstrumentationImpl + 确保 native vtable hook 已激活
                if (now - lastAttackJvmtiTime > 5000) {
                    lastAttackJvmtiTime = now;
                    try {
                        com.lx.loveofszh.service.LOSEarlyWindowProvider.attackJvmti();
                    } catch (Throwable ignored) {
                    }
                }

                // 防止物品被卸载注册：每 30 秒校验 LOS 物品注册表
                if (now - lastRegistryCheck > 30000) {
                    lastRegistryCheck = now;
                    try {
                        com.lx.loveofszh.core.LOSCore.verifyItemRegistry();
                    } catch (Throwable ignored) {
                    }
                }

                // 三方互相监控：每 5 秒检测 Watchdog 和 guardThread，死了就重启
                if (now - lastWatchdogCheck > 5000) {
                    lastWatchdogCheck = now;
                    try {
                        if (!com.lx.loveofszh.service.ServiceGuard.isWatchdogAlive()) {
                            com.lx.loveofszh.service.ServiceGuard.restartWatchdog();
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (!Util.isGuardAlive()) {
                            Util.restartGuard();
                        }
                    } catch (Throwable ignored) {
                    }
                }

                tryRetransformEOP(); // 补救：EOP 类加载后重试 retransform
                Util.procAll(); // 内部已检查 checkLOSOwner，包含 safeEntity + procGui
                connection = mc.getConnection();

                boolean isLOSOwner = mc.player != null && Util.checkLOSOwner(mc.player);

                if (isLOSOwner) {
                    Util.procLevel(mc.level);
                }


                if (mc.level == null && !Util.CLINET_OWNERS.isEmpty()) {
                    Util.CLINET_OWNERS.clear();
                }

                MinecraftServer server = Util.getServer();
                if (server == null) {
                    if (!Util.SERVER_OWNERS.isEmpty()) {
                        Util.SERVER_OWNERS.clear();
                    }
                } else if (isLOSOwner) {
                    try {
                        java.util.List<ServerLevel> levels = new java.util.ArrayList<>();
                        for (ServerLevel sl : server.getAllLevels()) {
                            levels.add(sl);
                        }
                        for (ServerLevel serverLevel : levels) {
                            Util.procLevel(serverLevel);
                        }
                    } catch (java.util.ConcurrentModificationException e) {
                        System.out.println("[LOS] LOSThread CME in serverLevel attack, skipped this tick");
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    public static void threadKey() {
        boolean rButton = false;
        boolean lButton = false;

        while (mc.isRunning()) {
            try {
                if (Util.checkLOSOwner(mc.player)) {
                    // Backslash 键触发 EOPEX 模式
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
                        // 右键: M2 键
                        if (Util.isKeyDown(MOUSE_BUTTON_2)) {
                            if (!rButton) {
                                rButton = true;
                            }
                        } else if (rButton) {
                            rButton = false;
                            if (Util.isKeyDown(KEY_LEFT_SHIFT)) {
                                Util.clearDeath();

                                for (Entity entityIn : Util.getClientEntities()) {
                                    EntityUtil.Attack(entityIn);
                                }
                                for (Entity entityIn : Util.getServerEntities()) {
                                    EntityUtil.Attack(entityIn);
                                }
                            } else {
                                for (Entity entityIn : Util.getClientEntities()) {
                                    EntityUtil.Attack(entityIn);
                                }
                                for (Entity entityIn : Util.getServerEntities()) {
                                    EntityUtil.Attack(entityIn);
                                }
                            }
                        }

                        // 左键: M1 键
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
            try {
                Thread.sleep(1);
            } catch (InterruptedException ignored) {
                // 不退出：pig2mod 会 interrupt LOS 线程，退出后攻击/防御失效
            }
        }
    }

    /**
     * 补救逻辑：如果 EOP 类在 LOSCore.init() 时尚未加载，在后台线程中重试 retransform。
     * 使用 findLoadedClass 检查（不触发加载），避免与 EOP 的 DefineClass 冲突。
     */
    private static void tryRetransformEOP() {
        if (eopRetransformDone) return;
        if (!LOSCore.SETTINGS.isEnabled("retransform-mods")) return;
        // 等到游戏完全启动（进入世界）后才执行 — 避免在 EOP 初始化期间干扰
        if (mc.level == null) return;
        try {
            ClassLoader loader = TransformService.getModLoader();
            if (loader == null) return;

            String[] eopClasses = {
                    "plz.lizi.endofplz.util.EOPUtil",
                    "plz.lizi.endofplz.util.EOPThread"
            };
            // 用 trusted lookup 检查是否已加载（绕过模块系统限制，不触发加载）
            for (String name : eopClasses) {
                if (Helper.findLoadedClass(loader, name) == null) return; // 还没加载，等下次
            }

            // 关键：修改 EOP 的 SOURCE map — RedefineClass 会触发 ClassFileLoadHook，
            // EOP 的回调返回 SOURCE 中的字节码。如果 SOURCE 是原始字节码，
            // LOS 的 LxMixinPlus 修改会被 EOP 覆盖。
            // 解决：把 LxMixinPlus 修改后的字节码放入 SOURCE，让 EOP 的回调返回修改后的字节码。
            java.lang.reflect.Field sourceField = Helper.findLoadedClass(loader, "plz.lizi.endofplz.util.EOPUtil")
                    .getDeclaredField("SOURCE");
            sourceField.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<String, byte[]> source = (java.util.Map<String, byte[]>) sourceField.get(null);

            for (String name : eopClasses) {
                Class<?> eopClass = Helper.findLoadedClass(loader, name);
                String vmName = name.replace(".", "/");
                // 从 SOURCE 获取 EOP 的原始字节码（这是 in-memory 类的实际字节码）
                byte[] eopBytes = source.get(vmName);
                if (eopBytes == null) {
                    continue;
                }
                // 在 EOP 字节码上应用 LxMixinPlus
                byte[] modifiedBytes = LOSCore.reapplyMixinPro(eopBytes, vmName);
                if (modifiedBytes != null) {
                    // 把修改后的字节码放回 SOURCE — EOP 的回调将返回这些字节码
                    source.put(vmName, modifiedBytes);
                }
            }

            // 现在 SOURCE 包含 LxMixinPlus 修改后的字节码
            // 调用 RetransformClass — ClassFileLoadHook 触发时 EOP 的回调返回修改后的 SOURCE 字节码
            for (String name : eopClasses) {
                Class<?> eopClass = Helper.findLoadedClass(loader, name);
                Object result = JSNI.request("RetransformClass", eopClass);
                int errCode = (result instanceof Integer) ? (Integer) result : -1;
                if (errCode != 0) {
                    System.out.println("[*] class retransform error");
                }
            }
            eopRetransformDone = true;
            LOSCore.runDeferredRestoreSelf();
        } catch (Throwable t) {
            System.out.println("[*] retransform error");
            t.printStackTrace();
        }
    }
}
