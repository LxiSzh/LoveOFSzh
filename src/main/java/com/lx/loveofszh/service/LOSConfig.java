package com.lx.loveofszh.service;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * los.ini 的【唯一读取点】。
 *
 * <p>过去配置被三套互不相通的代码各读一遍：{@code LOSCore.Settings}（mod 构造期）、
 * 本类前身 {@code LOSEarlyWindowProvider.computeCleanServiceEnabled/computeAttackJvmtiEnabled}
 * （IWP 类初始化，各自重新打开文件）、以及 {@code TransformService.getConfig()} 走 native
 * （DLL 里只有三段 strcmp，只认 3 个键，其余一律 false）。后果是 asm-guard / retransform-mods
 * 这类键在 ini 里写了也恒不生效。现在全部收敛到这里：
 *
 * <pre>
 *   IWP 字段初始化（LOSConfig.bootAndGet）
 *        └─> init() 解析一次 los.ini，得到不可变快照
 *              ├─> Java 侧全部读这份快照（LOSCore / LOSThread / Mixins / MixinNext / TransformService）
 *              └─> native 仍自己解析同一份文件（DLL 加载就在 IWP 的 earlyLoadKlassGuardDll 里，
 *                  与这里同一时刻）—— 未改 C++ 前无法消除，见 LOS_INI.md
 * </pre>
 *
 * <p>本类刻意零跨包依赖（只引 java.*），因为 IWP 是最早启动的一批代码，
 * 此时 {@code com.lx.loveofszh.core} 等包未必可加载。放 service 包与 IWP 同级。
 *
 * <h3>取值优先级</h3>
 * <ol>
 *   <li>系统属性 {@code -Dlos.<key>}（对所有键生效，不再只有 clean-service / attack-jvmti 两个；启动时快照）</li>
 *   <li>los.ini 中的值（key 大小写不敏感）</li>
 *   <li>{@code CONFIG_META} 里的默认值</li>
 * </ol>
 */
public final class LOSConfig {

    /**
     * 写入 los.ini 的配置项：key -> {默认值, 注释}。顺序即文件中的书写顺序。
     * 只放"用户该看到的"键。所有键都会写进 los.ini，没有隐藏键。
     */
    private static final Map<String, String[]> CONFIG_META = new LinkedHashMap<>();


    static {
        // ==== 自修复 ====
        CONFIG_META.put("restore-self", new String[]{"true", "修复 LOS 自身的类（被篡改时用 JAR 原字节重定义）"});
        CONFIG_META.put("restore-all", new String[]{"false", "修复被其他 mod 篡改的 Minecraft 类（false / mixin=推荐 / true=兼容模式）"});
        CONFIG_META.put("reapply-mixinpro", new String[]{"true", "重新注入 LOS 补丁（MixinPro）"});
        CONFIG_META.put("retransform-mods", new String[]{"false", "空壳化敌方 mod（关闭则敌方类保持原样）"});
        // ==== 服务层防护 ====
        CONFIG_META.put("clean-service", new String[]{"true", "清除敌方 Service/Transformer"});
        CONFIG_META.put("attack-jvmti", new String[]{"true", "拦截敌方 RedefineClasses + 瘫痪 InstrumentationImpl"});
        // ==== 反敌方注入 ====
        CONFIG_META.put("anti-inject", new String[]{"true", "反注入总闸（反射 / Unsafe / MethodHandle）。关掉则三项全关"});
        CONFIG_META.put("anti-reflect", new String[]{"true", "单独关闭反注入-反射（总闸 anti-inject 之下，想只关它时写 false）"});
        CONFIG_META.put("anti-unsafe", new String[]{"true", "单独关闭反注入-Unsafe"});
        CONFIG_META.put("anti-methodhandle", new String[]{"true", "单独关闭反注入-MethodHandle"});
        CONFIG_META.put("anti-exec", new String[]{"true", "拦截敌方拉起新 JVM（ProcessBuilder/Runtime.exec）。native 也直接读这一行，勿改名"});
        CONFIG_META.put("asm-guard", new String[]{"true", "拒绝敌方调用 ASM 转换基础设施"});
        // ==== 渲染/窗口 ====
        CONFIG_META.put("bind-swap-buffers", new String[]{"true", "接管游戏画面渲染（关闭后死亡画面失效）"});
        CONFIG_META.put("disable-gdi", new String[]{"true", "禁止 GDI 渲染（防外部截图/覆盖）"});
        CONFIG_META.put("disable-window", new String[]{"true", "阻止外部操纵游戏窗口"});
        CONFIG_META.put("render-guard", new String[]{"true", "渲染防御（DeathScreen/自定义渲染器/OutofScreen）"});
        // ==== 原生守护（只有 native 读，Java 侧不消费）====
        CONFIG_META.put("native-guard", new String[]{"true", "原生自愈守护总开关（hook 自愈 / .text 自校验 / poller）"});
        CONFIG_META.put("native-antidebug", new String[]{"true", "原生反调试检测总开关"});
        CONFIG_META.put("native-antidebug-hide-threads", new String[]{"false", "守护线程对调试器隐身"});
        CONFIG_META.put("native-guard-interval-ms", new String[]{"1000", "守护校验周期（毫秒，native 侧下限 250）"});
        CONFIG_META.put("hook-hwbp", new String[]{"false", "关键入口硬件写断点（实验性，用 DR0-DR3）"});
        CONFIG_META.put("hook-page-watch", new String[]{"false", "关键入口 PAGE_GUARD 页监视（实验性）"});
        // ==== 诊断 ====
        CONFIG_META.put("verbose-log", new String[]{"false", "输出完整诊断日志"});
        // ==== 云端更新 ====
        CONFIG_META.put("update-check", new String[]{"true", "启动时（IWP 最早阶段）向云更新平台 wy.llua.cn 检查新版本"});

    }

    private static final Map<String, String> VALUES = new LinkedHashMap<>();

    /**
     * {@code -Dlos.<key>} 的一次性快照（init 时抓）。不能每次读取都去 System.getProperty：
     * 那在 ProcessExitGuard 的 SecurityManager 下会转成一次 checkPermission 回调，
     * 而 LOSThread.threadSafe 是无 sleep 忙循环，实测（2026-10-01 启动日志）它和
     * ClassLoader.getSystemClassLoader() 一起把 java.lang.ClassLoader$1 的惰性加载
     * 拖成满屏 ClassCircularityError（见 LOSEarlyWindowProvider.warmUpSecurityManager）。
     */
    private static final Map<String, String> SYS_OVERRIDES = new LinkedHashMap<>();

    private static volatile boolean inited;
    private static volatile File resolvedFile;

    private LOSConfig() {
    }

    /**
     * 解析 los.ini。幂等；任何读取入口都会先调它，所以调用方不必关心时序。
     */
    public static synchronized void init() {
        if (inited) return;
        inited = true; // 先置位，解析失败也不再重试（避免启动期反复打日志）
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

    /** IWP 静态字段用：init() 后立刻取值，保证"配置读取"发生在类初始化阶段。 */
    public static boolean bootAndGet(String key) {
        init();
        return isEnabled(key);
    }

    /** 是否启用。认 {@code true} 与 {@code mixin}（三态键的中间档）。 */
    public static boolean isEnabled(String key) {
        String v = lookup(key);
        return v != null && (v.equals("true") || v.equals("mixin"));
    }

    /** 原始字符串值。未配置时返回 {@code ""}（与旧 Settings 行为一致）。 */
    public static String get(String key) {
        String v = lookup(key);
        return v == null ? "" : v;
    }

    /** verbose-log 用：key -> 生效值（含细项覆盖键）。 */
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

    /** 大小写不敏感的 key 查找，容忍 los.ini 手写时的键名大小写差异。 */
    private static String findCI(String key) {
        String exact = VALUES.get(key);
        if (exact != null) return exact;
        String lower = key.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : VALUES.entrySet()) {
            if (e.getKey().toLowerCase(Locale.ROOT).equals(lower)) return e.getValue();
        }
        return null;
    }

    // ==================== 文件定位与生成 ====================

    /**
     * 定位 los.ini。优先 Forge 的 GAMEDIR（反射取，避免对本类的类加载时机做假设），
     * 取不到再退到 IWP 早期那套系统属性探测。
     */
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
        // 都不存在：只有在【能确认游戏目录】时才返回待创建路径。
        // 若 GAMEDIR 解析失败、只能靠 user.dir 之类猜测，返回 null —— 
        // 贸然在猜测位置创建会生成一份默认 ini，把用户真正的设置顶掉
        // （实测 2026-09-30：用户手写的 anti-reflect=false 等被默认模板覆盖丢失）。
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
