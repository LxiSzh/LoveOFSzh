package amhprobe;

import com.lx.loveofszh.service.LOSTrace;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;


public final class AmhProbe {

    private AmhProbe() {
    }

    public static void target() {
    }

    public static void probe() {
        try {

            try {
                StackTraceElement[] st = Thread.currentThread().getStackTrace();
                System.out.println("[LOS] amh-probe: stack-before (" + st.length + "):");
                for (int i = 2; i < Math.min(st.length, 14); i++) {
                    System.out.println("[LOS] amh-probe:   [" + i + "] " + st[i].getClassName() + "." + st[i].getMethodName());
                }
            } catch (Throwable ignored) {
                LOSTrace.swallowed("AmhProbe.probe", ignored);
            }
            MethodHandles.lookup().findStatic(AmhProbe.class, "target",
                    MethodType.methodType(void.class));
            System.out.println("[LOS] amh-probe: NOT_BLOCKED (injection dead)");
        } catch (SecurityException e) {
            System.out.println("[LOS] amh-probe: BLOCKED (injection alive)");
        } catch (Throwable t) {
            System.out.println("[LOS] amh-probe: OTHER " + t);
        }
    }
}
