package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.EnemyList;
import com.lx.loveofszh.service.LosBlacklist;
import com.lx.loveofszh.service.LOSConfig;
import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.LOSTrace;

import java.util.Map;

/**
 * 启动配置与门控族（S7 自 LOSCore 拆出）：loadSettings / setAmhReady / 黑名单刷新。
 * AMH_READY_PROP 常量留在 LOSCore（FastStack 跨引导类反读，绑定面）；
 * 原 ENEMY_PREFIXES / WHITELIST_PREFIXES 兼容别名字段确认零读者，未随迁、直接删除。
 */
public final class LOSBootstrap {

    private LOSBootstrap() {
    }

    /**
     * 三个 Anti（MethodHandle / Reflect / Unsafe）共用的【首业务帧黑名单】包前缀。
     * 不硬编码任何敌方条目——由统一 jar 扫描（LOSEarlyWindowProvider.scanBlacklist，
     * 无条件执行）从非豁免 jar 的包名动态生成；本字段只是共享视图。
     * buildEnemyEntryCheck 每次重定义时读取当前值，把前缀以 LDC 常量固化进注入字节码。
     */
    /** 已搬到 {@link com.lx.loveofszh.bytecode.EnemyList}（守卫 lambda 不能读 LOSCore，会触发链接）。 */
    public static volatile String[] ENEMY_PREFIXES = com.lx.loveofszh.bytecode.EnemyList.ENEMY_PREFIXES;
    /**
     * 三个 Anti 检查共用的【白名单】——首个业务帧命中任一前缀直接放行，
     * 优先级高于 ENEMY_PREFIXES（注入顺序：SKIP JDK 帧 → 白名单放行 → 黑名单拦截）。
     * - 必须精确到 LOS 自己的包：宽前缀 com.lx. 会把敌方伪装包（com.lx.endoflx.**，
     * 其 LocalGodPlayer klass 替换攻击）一起放行——klass 写守卫静默通过、不留日志。
     */
    public static final String[] WHITELIST_PREFIXES = com.lx.loveofszh.bytecode.EnemyList.WHITELIST_PREFIXES;
    /**
     * 游戏加载完成后由 mixin 调用：开启 AntiMH 真正拦截（幂等）。
     */
    public static void setAmhReady() {
        if (!"true".equals(System.getProperty(LOSCore.AMH_READY_PROP))) {
            System.setProperty(LOSCore.AMH_READY_PROP, "true");
            System.out.println("[LOS] AMH gate: game load finished, AntiMH now active");
            // 门控开启后重跑自检探针：启动期跑探针时门控未开（注入检查直接放行），
            // 永远误报 NOT_BLOCKED；只有门控开启后探针结果才有意义。
            // 探针必须异步跑：它触发注入检查抛 SecurityException，异常穿过 JVM
            // 方法句柄链接层（linkMethodHandleConstant），在渲染线程 tick 内同步抛出
            // 曾导致加载阶段偶发整体卡死（13:26 局复现）。改为守护线程 + 2s 延迟，
            // 即使探针出问题也只影响探针线程，不会卡住渲染线程/加载流程。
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
    /**
     * 三个 Anti 的黑名单刷新：复用全局统一 jar 扫描（LOSEarlyWindowProvider.scanBlacklist，
     * 无条件执行，以豁免名单为唯一白名单），不自行扫描、不硬编码。
     */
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
    /**
     * los.ini 只在 {@link LOSConfig} 里解析一次，时机是 IWP（LOSEarlyWindowProvider）
     * 的字段初始化 —— 比任何 mod 的 transformation service 都早。
     * 这里只做两件事：确保已初始化（幂等），以及在 verbose-log 下打印生效值。
     *
     * <p>原先这里有第二份实现（CONFIG_META + Settings.load），与 IWP 早期那份、
     * 以及 native 那份构成三套互不相通的解析。已全部删除。
     */
    public static void loadSettings() {
        LOSConfig.init();
        if (LOSConfig.isEnabled("verbose-log")) {
            java.io.File f = LOSConfig.resolvedFile();
            System.out.println("[LOS] config file: " + (f == null ? "(not resolved)" : f.getAbsolutePath()));
            for (Map.Entry<String, String> e : LOSConfig.effective().entrySet()) {
                System.out.println("[LOS] config " + e.getKey() + " = " + e.getValue());
            }
        }
        // clean-service / attack-jvmti 在 IWP 类初始化时已读过，这里再同步一次即可
        LOSEarlyWindowProvider.cleanServiceEnabled = LOSConfig.isEnabled("clean-service");
        LOSEarlyWindowProvider.attackJvmtiEnabled = LOSConfig.isEnabled("attack-jvmti");
    }
}
