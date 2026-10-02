package amhprobe;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import com.lx.loveofszh.service.LOSTrace;

/**
 * AntiMethodHandle 自检探针（放在非白名单包，验证注入的 resolveOrFail 检查是否存活）。
 * 若检查生效，probe() 里的 findStatic 会因调用者 amhprobe.* 不在白名单而抛 SecurityException。
 */
public final class AmhProbe {

    private AmhProbe() {
    }

    public static void target() {
    }

    public static void probe() {
        try {
            // 诊断：打印解析路径上的栈（看 amhprobe 帧是否出现、走哪个 resolve*）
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
