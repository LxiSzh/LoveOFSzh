package com.lx.loveofszh.service;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;


public final class LOSConfig {


    private static final Map<String, String[]> CONFIG_META = new LinkedHashMap<>();


    static {

        CONFIG_META.put("restore-self", new String[]{"true", "修复 LOS 自身的类（被篡改时用 JAR 原字节重定义）"});
        CONFIG_META.put("restore-all", new String[]{"false", "修复被其他 mod 篡改的 Minecraft 类（false / mixin=推荐 / true=兼容模式）"});
        CONFIG_META.put("reapply-mixinpro", new String[]{"true", "重新注入 LOS 补丁（MixinPro）"});
        CONFIG_META.put("retransform-mods", new String[]{"false", "空壳化敌方 mod（关闭则敌方类保持原样）"});

        CONFIG_META.put("clean-service", new String[]{"true", "清除敌方 Service/Transformer"});
        CONFIG_META.put("attack-jvmti", new String[]{"true", "拦截敌方 RedefineClasses + 瘫痪 InstrumentationImpl"});

        CONFIG_META.put("anti-inject", new String[]{"true", "反注入总闸（反射 / Unsafe / MethodHandle）。关掉则三项全关"});
        CONFIG_META.put("anti-reflect", new String[]{"true", "单独关闭反注入-反射（总闸 anti-inject 之下，想只关它时写 false）"});
        CONFIG_META.put("anti-unsafe", new String[]{"true", "单独关闭反注入-Unsafe"});
        CONFIG_META.put("anti-methodhandle", new String[]{"true", "单独关闭反注入-MethodHandle"});
        CONFIG_META.put("anti-exec", new String[]{"true", "拦截敌方拉起新 JVM（ProcessBuilder/Runtime.exec）。native 也直接读这一行，勿改名"});
        CONFIG_META.put("asm-guard", new String[]{"true", "拒绝敌方调用 ASM 转换基础设施"});

        CONFIG_META.put("bind-swap-buffers", new String[]{"true", "接管游戏画面渲染（关闭后死亡画面失效）"});
        CONFIG_META.put("disable-gdi", new String[]{"true", "禁止 GDI 渲染（防外部截图/覆盖）"});
        CONFIG_META.put("disable-window", new String[]{"true", "阻止外部操纵游戏窗口"});
        CONFIG_META.put("render-guard", new String[]{"true", "渲染防御（DeathScreen/自定义渲染器/OutofScreen）"});

        CONFIG_META.put("native-guard", new String[]{"true", "原生自愈守护总开关（hook 自愈 / .text 自校验 / poller）"});
        CONFIG_META.put("native-antidebug", new String[]{"true", "原生反调试检测总开关"});
        CONFIG_META.put("native-antidebug-hide-threads", new String[]{"false", "守护线程对调试器隐身"});
        CONFIG_META.put("native-guard-interval-ms", new String[]{"1000", "守护校验周期（毫秒，native 侧下限 250）"});
        CONFIG_META.put("hook-hwbp", new String[]{"false", "关键入口硬件写断点（实验性，用 DR0-DR3）"});
        CONFIG_META.put("hook-page-watch", new String[]{"false", "关键入口 PAGE_GUARD 页监视（实验性）"});

        CONFIG_META.put("verbose-log", new String[]{"false", "输出完整诊断日志"});
    }

    private static final Map<String, String> VALUES = new LinkedHashMap<>();


    private static final Map<String, String> SYS_OVERRIDES = new LinkedHashMap<>();

    private static volatile boolean inited;
    private static volatile File resolvedFile;

    private LOSConfig() {
    }


    public static synchronized void init() {
        if (inited) return;
        inited = true;
        try {
            Properties sys = System.getProperties();
            for (String k : sys.stringPropertyNames()) {
                if (k.startsWith("los.") && k.length() > 4) {
                    SYS_OVERRIDES.put(k.substring(4), sys.getProperty(k).trim());
                }
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSConfig.init", ignored);
        }
        try {
            File ini = findLosIni();
            resolvedFile = ini;
            if (ini != null && ini.exists()) {
                Properties props = new Properties();
                try (FileInputStream fis = new FileInputStream(ini)) {
                    props.load(fis);
                }
                for (String k : props.stringPropertyNames()) {
                    VALUES.put(k, props.getProperty(k).trim());
                }
            }
            if (ini != null) {
                if (!ini.exists()) createWithDefaults(ini);
                else appendMissing(ini);
            }
        } catch (Throwable t) {
            System.out.println("[LOS] config init failed: " + t);
        }
    }


    public static boolean bootAndGet(String key) {
        init();
        return isEnabled(key);
    }


    public static boolean isEnabled(String key) {
        String v = lookup(key);
        return v != null && (v.equals("true") || v.equals("mixin"));
    }


    public static String get(String key) {
        String v = lookup(key);
        return v == null ? "" : v;
    }


    public static Map<String, String> effective() {
        init();
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : CONFIG_META.keySet()) out.put(k, get(k));
        return out;
    }

    public static File resolvedFile() {
        init();
        return resolvedFile;
    }

    private static String lookup(String key) {
        init();
        String sysProp = SYS_OVERRIDES.get(key);
        if (sysProp != null) return sysProp;
        String v = findCI(key);
        if (v != null) return v;
        String[] meta = CONFIG_META.get(key);
        return meta == null ? null : meta[0];
    }


    private static String findCI(String key) {
        String exact = VALUES.get(key);
        if (exact != null) return exact;
        String lower = key.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : VALUES.entrySet()) {
            if (e.getKey().toLowerCase(Locale.ROOT).equals(lower)) return e.getValue();
        }
        return null;
    }


    private static File findLosIni() {
        String gameDir = gameDirFromFml();
        if (gameDir != null && !gameDir.isEmpty()) {
            File f = new File(gameDir, "los.ini");
            if (f.exists()) return f;
        }
        String[] candidates = {
                System.getProperty("minecraft.gameDir"),
                System.getProperty("gameDir"),
                System.getProperty("user.dir"),
                "."
        };
        for (String dir : candidates) {
            if (dir == null || dir.isEmpty()) continue;
            try {
                File f = new File(dir, "los.ini");
                if (f.exists()) return f;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSConfig.findLosIni", ignored);
            }
        }


        if (gameDir != null && !gameDir.isEmpty()) {
            return new File(gameDir, "los.ini");
        }
        System.out.println("[LOS] config: GAMEDIR unresolvable, skip auto-create (read-only mode)");
        return null;
    }

    private static String gameDirFromFml() {
        try {
            Class<?> c = Class.forName("net.minecraftforge.fml.loading.FMLPaths");
            Object field = c.getField("GAMEDIR").get(null);
            if (field == null) return null;
            Object path = field.getClass().getMethod("get").invoke(field);
            return path == null ? null : path.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void createWithDefaults(File ini) {
        System.out.println("[LOS] config not found, creating with defaults: " + ini.getAbsolutePath());
        try (FileOutputStream fos = new FileOutputStream(ini)) {
            StringBuilder sb = new StringBuilder();
            sb.append("# LOS (LoveOFSzh) 配置文件\r\n");
            sb.append("# 修改后需重启游戏生效\r\n");
            sb.append("# 完整说明见仓库根目录 LOS_INI.md\r\n\r\n");
            writeEntries(sb, new ArrayList<>(CONFIG_META.entrySet()));
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            System.out.println("[LOS] config create failed: " + t);
        }
    }

    private static void appendMissing(File ini) {
        try {
            Properties existing = new Properties();
            try (FileInputStream fis = new FileInputStream(ini)) {
                existing.load(fis);
            }
            List<Map.Entry<String, String[]>> missing = new ArrayList<>();
            for (Map.Entry<String, String[]> e : CONFIG_META.entrySet()) {
                boolean found = false;
                for (String k : existing.stringPropertyNames()) {
                    if (k.equalsIgnoreCase(e.getKey())) {
                        found = true;
                        break;
                    }
                }
                if (!found) missing.add(e);
            }
            if (missing.isEmpty()) return;
            System.out.println("[LOS] config missing " + missing.size() + " keys, appending...");
            try (FileOutputStream fos = new FileOutputStream(ini, true)) {
                StringBuilder sb = new StringBuilder();
                sb.append("\r\n# ==== 以下为新增配置项（自动追加）====\r\n\r\n");
                writeEntries(sb, missing);
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            System.out.println("[LOS] config append failed: " + t);
        }
    }

    private static void writeEntries(StringBuilder sb, List<Map.Entry<String, String[]>> entries) {
        for (Map.Entry<String, String[]> e : entries) {
            sb.append("# ").append(e.getValue()[1]).append("\r\n");
            sb.append(e.getKey()).append(" = ").append(e.getValue()[0]).append("\r\n\r\n");
        }
    }
}
