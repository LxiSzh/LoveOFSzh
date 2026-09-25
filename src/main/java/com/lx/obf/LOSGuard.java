package com.lx.obf;

import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.lang.reflect.Field;
import java.util.List;

/**
 * LOS 反调试 / 反拆卸 / 反 Hook 运行时检测。
 *
 * 与 LOSIntegrity（字节级完整性校验）互补：
 *   - detectDebugger()    ：检测 JVM 处于调试/跟踪状态（jdwp 参数、调试时间异常）
 *   - detectInstrument()  ：检测运行时被注入 Instrumentation / 附加 agent（常见反 hook 手段）
 *   - scan()              ：综合入口，返回检测到的威胁数（0 = 干净）
 *
 * 设计取向：检测结果仅通过日志暴露 + 渐进延迟，不直接崩溃（避免被一次性定位检测点后绕过）。
 * 注意：本类不纳入 integrity 自签（见 LOSPostObf.isProtectedClass），避免自指。
 */
public final class LOSGuard {

    private LOSGuard() {}

    /**
     * 综合安全扫描。返回检测到的威胁数（0 = 未发现异常）。
     * Failure-tolerant：任何单点检测失败都不影响整体，仅记录。
     */
    public static int scan() {
        int threats = 0;
        try {
            if (detectDebugger()) {
                System.out.println("[LOSGuard] WARN: debugger/jdwp attached");
                threats++;
            }
        } catch (Throwable t) {
            System.out.println("[LOSGuard] debugger check error: " + t);
        }
        try {
            if (detectTimeAnomaly()) {
                System.out.println("[LOSGuard] WARN: abnormal uptime (possible single-step debugger)");
                threats++;
            }
        } catch (Throwable t) {
            System.out.println("[LOSGuard] time check error: " + t);
        }
        try {
            if (detectInstrument()) {
                System.out.println("[LOSGuard] WARN: runtime agent/instrumentation injected");
                threats++;
            }
        } catch (Throwable t) {
            System.out.println("[LOSGuard] instrument check error: " + t);
        }
        System.out.println("[LOSGuard] scan done, threats=" + threats);
        return threats;
    }

    /** 检测 JVM 是否以调试/跟踪参数启动（-agentlib:jdwp / -Xdebug / -Xrunjdwp）。 */
    private static boolean detectDebugger() {
        RuntimeMXBean mx = ManagementFactory.getRuntimeMXBean();
        List<String> args = mx.getInputArguments();
        if (args == null) return false;
        for (String a : args) {
            String s = a.toLowerCase();
            if (s.contains("jdwp") || s.contains("xdebug") || s.contains("xrunjdwp")
                    || s.contains("agentlib:jdwp") || s.contains("remotely")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 检测调试时间异常：正常游戏启动后 uptime 应与 elapsed 时间近似。
     * 被单步断点调试时，指令级停顿会让 uptime << 真实墙钟时间，触发异常。
     */
    private static boolean detectTimeAnomaly() {
        RuntimeMXBean mx = ManagementFactory.getRuntimeMXBean();
        long uptime = mx.getUptime();
        if (uptime <= 0) return false;
        long startMillis = mx.getStartTime();
        long nowMillis = System.currentTimeMillis();
        long elapsed = nowMillis - startMillis;
        // 正常运行中 uptime 略小于 elapsed（两者基准一致）；若被持续停顿，比值会显著偏小。
        if (elapsed <= 0) return false;
        double ratio = (double) uptime / (double) elapsed;
        // 首次启动极短帧内比值可能偏差，仅当继续运行且比值远小于 0.5 才报警
        return elapsed > 30_000L && ratio < 0.5d;
    }

    /**
     * 检测运行时是否被注入 Instrumentation / 附加 agent（常见反 hook/反拆卸手段）。
     * 通过反射探测 sun.instrument.InstrumentationImpl 是否已挂载 transformer。
     */
    private static boolean detectInstrument() {
        try {
            Class<?> impl = Class.forName("sun.instrument.InstrumentationImpl");
            Field nativeAgentField = impl.getDeclaredField("nativeAgent");
            nativeAgentField.setAccessible(true);
            Object inst = nativeAgentField.get(null);
            if (inst != null) return true; // 有 native agent 实例
            return false;
        } catch (ClassNotFoundException e) {
            return false; // 无 instrument 模块，不视为威胁
        } catch (Throwable t) {
            // 反射失败：无法确证，保守视为存在注入痕迹
            return true;
        }
    }
}