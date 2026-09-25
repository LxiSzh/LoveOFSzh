package com.lx.loveofszh.service;

import com.lx.loveofszh.core.LOSThread;
import com.lx.loveofszh.util.Util;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 服务层看门狗 + 受保护类完整性检查。
 * <p>
 * 全部清理/修剪逻辑统一由 {@link LOSEarlyWindowProvider} 作为权威实现（单一路径），
 * 本类负责：看门狗线程生命周期、三方线程互相监控、周期性完整性检查、
 * 受保护类注册与周期防篡改还原。
 * 历史遗留：本类曾与 LOSEarlyWindowProvider 各维护一份 prune/nuke/neutralize 副本，
 * 每次清理执行两遍且状态分裂，已全部删除；LOSKlassGuard 的 KlassPtr 桥接已废弃，
 * 仅保留受保护类周期检查逻辑并入本类。
 */
public final class ServiceGuard {

    private static final AtomicBoolean WATCHDOG_STARTED = new AtomicBoolean(false);

    /**
     * Watchdog 线程引用，供 LOSThread/guardThread 互相监控使用
     */
    private static volatile Thread watchdogThread;

    /**
     * 受保护类集合：周期检查是否被字节码篡改（原 LOSKlassGuard）
     */
    private static final Set<Class<?>> PROTECTED_CLASSES = ConcurrentHashMap.newKeySet();

    static {
        try {
            PROTECTED_CLASSES.add(net.minecraft.world.entity.LivingEntity.class);
        } catch (Throwable ignored) {
        }
        try {
            PROTECTED_CLASSES.add(net.minecraft.world.entity.player.Player.class);
        } catch (Throwable ignored) {
        }
        try {
            PROTECTED_CLASSES.add(net.minecraft.client.player.LocalPlayer.class);
        } catch (Throwable ignored) {
        }
        try {
            PROTECTED_CLASSES.add(net.minecraft.server.level.ServerPlayer.class);
        } catch (Throwable ignored) {
        }
        try {
            PROTECTED_CLASSES.add(com.lx.loveofszh.entity.LxEntity.class);
        } catch (Throwable ignored) {
        }
        try {
            PROTECTED_CLASSES.add(com.lx.loveofszh.entity.nineonewither.NinetyOneWither.class);
        } catch (Throwable ignored) {
        }
        try {
            PROTECTED_CLASSES.add(com.lx.loveofszh.item.LoveOFSzhSword.class);
        } catch (Throwable ignored) {
        }
    }

    private ServiceGuard() {
    }

    /**
     * 注册受保护类（供 Util 动态追加被保护的实体类）
     */
    public static void registerProtectedClass(Class<?> clazz) {
        if (clazz != null) PROTECTED_CLASSES.add(clazz);
    }

    /**
     * 周期性校验受保护类完整性，对被篡改的类自动 RedefineClass 还原
     */
    public static int periodicKlassCheck() {
        if (PROTECTED_CLASSES.isEmpty()) return 0;
        Class<?>[] snapshot = PROTECTED_CLASSES.toArray(new Class<?>[0]);
        int restored = 0;
        for (Class<?> clazz : snapshot) {
            try {
                String className = clazz.getName();
                if (TransformService.isTampered(className)) {
                    if (TransformService.restore(className)) {
                        restored++;
                        System.out.println("[LOS] KlassGuard: restored tampered class: " + className);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return restored;
    }

    /**
     * 启动后台看门狗线程，周期性执行清理（幂等）。
     * <p>
     * 策略：前 60s 每秒一次，60-180s 每 5s 一次，之后每 30s 一次。
     */
    public static void startWatchdog() {
        if (!WATCHDOG_STARTED.compareAndSet(false, true)) {
            return;
        }
        watchdogThread = newWatchdogThread();
        watchdogThread.start();
        log("Watchdog: started");
    }

    /**
     * Watchdog 是否存活（供 LOSThread/guardThread 互相监控使用）
     */
    public static boolean isWatchdogAlive() {
        return watchdogThread != null && watchdogThread.isAlive();
    }

    /**
     * 重启 Watchdog（应对 pig2mod Thread.stop() 杀死线程）
     */
    public static void restartWatchdog() {
        watchdogThread = newWatchdogThread();
        watchdogThread.start();
        log("Watchdog: restarted (was dead)");
    }

    private static Thread newWatchdogThread() {
        Thread t = new Thread(ServiceGuard::watchdogLoop, "LOS-ServiceGuard-Watchdog");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    }

    private static void watchdogLoop() {
        long startTime = System.currentTimeMillis();
        int checkCount = 0;
        while (true) {
            try {
                long elapsed = System.currentTimeMillis() - startTime;
                long sleepMs = elapsed < 60_000 ? 1_000 : elapsed < 180_000 ? 5_000 : 30_000;
                Thread.sleep(sleepMs);
                checkCount++;

                // 本线程只做线程监控 + 周期完整性检查，不再周期执行清理/冻结
                // （清理+冻结由 LOSThread 首次 fullGuardCleanup 触发，之后幂等短路）。

                // 三方互相监控：检测 LOSThread 和 guardThread 是否被 stop 杀死，死则重启
                try {
                    if (!com.lx.loveofszh.core.LOSThread.isAlive()) {
                        com.lx.loveofszh.core.LOSThread.restartDeadThreads();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    if (!com.lx.loveofszh.util.Util.isGuardAlive()) {
                        com.lx.loveofszh.util.Util.restartGuard();
                    }
                } catch (Throwable ignored) {
                }

                if (checkCount % 10 == 0) {
                    try {
                        int restored = TransformService.scanAndRestoreTampered();
                        if (restored > 0) {
                            log("Watchdog: integrity check restored " + restored + " tampered classes");
                        }
                        periodicKlassCheck();
                    } catch (Throwable ignored) {
                    }
                }
            } catch (InterruptedException e) {
                // 不退出：pig2mod 会 interrupt/suspend LOS 线程，退出后无人恢复其他线程
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                // 静默处理，保持看门狗运行
            }
        }
    }

    private static void log(String msg) {
        System.out.println("[LOS] " + msg);
    }
}
