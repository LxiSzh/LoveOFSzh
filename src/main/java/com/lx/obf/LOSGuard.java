package com.lx.obf;

import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.lang.reflect.Field;
import java.util.List;


public final class LOSGuard {

    private LOSGuard() {
    }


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


    private static boolean detectTimeAnomaly() {
        RuntimeMXBean mx = ManagementFactory.getRuntimeMXBean();
        long uptime = mx.getUptime();
        if (uptime <= 0) return false;
        long startMillis = mx.getStartTime();
        long nowMillis = System.currentTimeMillis();
        long elapsed = nowMillis - startMillis;

        if (elapsed <= 0) return false;
        double ratio = (double) uptime / (double) elapsed;

        return elapsed > 30_000L && ratio < 0.5d;
    }


    private static boolean detectInstrument() {
        try {
            Class<?> impl = Class.forName("sun.instrument.InstrumentationImpl");
            Field nativeAgentField = impl.getDeclaredField("nativeAgent");
            nativeAgentField.setAccessible(true);
            Object inst = nativeAgentField.get(null);
            if (inst != null) return true;
            return false;
        } catch (ClassNotFoundException e) {
            return false;
        } catch (Throwable t) {

            return true;
        }
    }
}