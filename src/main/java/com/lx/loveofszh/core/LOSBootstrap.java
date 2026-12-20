package com.lx.loveofszh.core;

import com.lx.loveofszh.service.LOSConfig;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.LOSTrace;
import com.lx.loveofszh.service.LosBlacklist;

import java.util.Map;


public final class LOSBootstrap {

    private LOSBootstrap() {
    }


    public static volatile String[] ENEMY_PREFIXES = com.lx.loveofszh.bytecode.EnemyList.ENEMY_PREFIXES;


    public static final String[] WHITELIST_PREFIXES = com.lx.loveofszh.bytecode.EnemyList.WHITELIST_PREFIXES;


    public static void setAmhReady() {
        if (!"true".equals(System.getProperty(LOSCore.AMH_READY_PROP))) {
            System.setProperty(LOSCore.AMH_READY_PROP, "true");
            System.out.println("[LOS] AMH gate: game load finished, AntiMH now active");


            Thread probeThread = new Thread(() -> {
                try {
                    Thread.sleep(2000);
                    Class.forName("amhprobe.AmhProbe").getMethod("probe").invoke(null);
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSBootstrap.setAmhReady", ignored);
                }
            }, "LOS-AMH-Probe");
            probeThread.setDaemon(true);
            probeThread.start();
        }
    }


    public static void scanModsForEnemyPrefixes() {
        try {
            LosBlacklist.scanBlacklist();
        } catch (Throwable t) {
            System.out.println("[LOS] anti-scan failed: " + t);
        }
        com.lx.loveofszh.bytecode.EnemyList.ENEMY_PREFIXES = LosBlacklist.BLACKLIST_PREFIXES;
        System.out.println("[LOS] anti-scan: blacklist prefixes (" + com.lx.loveofszh.bytecode.EnemyList.ENEMY_PREFIXES.length + ") -> "
                + java.util.Arrays.toString(com.lx.loveofszh.bytecode.EnemyList.ENEMY_PREFIXES));
    }


    public static void loadSettings() {
        LOSConfig.init();
        if (LOSConfig.isEnabled("verbose-log")) {
            java.io.File f = LOSConfig.resolvedFile();
            System.out.println("[LOS] config file: " + (f == null ? "(not resolved)" : f.getAbsolutePath()));
            for (Map.Entry<String, String> e : LOSConfig.effective().entrySet()) {
                System.out.println("[LOS] config " + e.getKey() + " = " + e.getValue());
            }
        }

        LOSEarlyWindowProvider.cleanServiceEnabled = LOSConfig.isEnabled("clean-service");
        LOSEarlyWindowProvider.attackJvmtiEnabled = LOSConfig.isEnabled("attack-jvmti");
    }
}
