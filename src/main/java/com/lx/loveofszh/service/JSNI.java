package com.lx.loveofszh.service;

import java.lang.reflect.Method;
import java.util.ArrayList;

/**
 * JSNI (Java-Native Spin-Notch Interface) — 自旋等待的 Java↔Native 桥接。
 * <p>
 * 工作原理:
 * <ol>
 *   <li>Java 端设置静态字段 cmd / args，然后自旋等待</li>
 *   <li>原生 DLL (los_klass_guard_x64.dll) 轮询 cmd/args, 执行对应操作</li>
 *   <li>原生 DLL 设置 result 并清空 cmd/args</li>
 *   <li>Java 端检测到 cmd==null，返回 result</li>
 * </ol>
 * <p>
 * 支持的命令:
 * <ul>
 *   <li>"ClassLoadHook" - 注册 JVM 级类加载回调 (args: Class, methodName)</li>
 *   <li>"BindSwapBuffers" - 绑定 swapBuffers 回调 (args: Class, methodName)</li>
 *   <li>"DefineClass" - 通过 native 定义类 (args: className, ClassLoader, byte[])</li>
 *   <li>"Return" - 使指定 DLL 的指定函数直接返回 (args: dllPath, funcName)</li>
 *   <li>"ReturnLibAll" - 使整个 DLL 的所有导出函数返回 (args: dllPath)</li>
 *   <li>"RetransformClass" - 触发 JVM TI RetransformClasses (args: Class)</li>
 *   <li>"RedefineClass" - 触class: JVM TI RedefineClasses (args: Class, byte[])</li>
 *   <li>"GetClassInstances" - 获取所有已加载的 class (args: Class)</li>
 *   <li>"DisableWindow" - 禁用窗口操作</li>
 *   <li>"ReapplyMixinPro" - 在 EOP 之后重新应用 LOS MixinPro 钩子</li>
 *   <li>"SetEOPPresent" - 通知 native EOP 是否存在 (args: Boolean)</li>
 *   <li>"RetransformClassLOS" - 对 LOS 自身类执行 RetransformClasses (绕过 vtable hook)</li>
 * </ul>
 * <p>
 * Bridge 机制：当 JSNI 被 TRANSFORMER ClassLoader 重新加载时，原生 DLL 轮询的是
 * LAYER SERVICE 中的 JSNI 静态字段，TRANSFORMER 中的 JSNI.request() 设置的字段
 * 不会被原生 DLL 看到。通过 bridge 反射调用 LAYER SERVICE 中的 JSNI.request() 解决此问题。
 */
public class JSNI {
    private static volatile String cmd = null;
    private static volatile Object[] args = null;
    private static volatile Object result = null;

    /**
     * Bridge 机制：当 JSNI 被 TRANSFORMER ClassLoader 重新加载时，原生 DLL 轮询的是
     * LAYER SERVICE 中的 JSNI 静态字段。通过 bridge 反射调用 LAYER SERVICE 中的 JSNI.request()。
     */
    private static volatile Class<?> bridgeClass = null;
    private static volatile Method bridgeRequest = null;
    private static volatile boolean bridgeFailed = false;

    /**
     * normalRenderFlag — 正常渲染管线标志。
     * Java 端直接写此字段（微秒级，无自旋等待，无 JNI native 方法绑定）。
     * Native poller 每 5ms 读取此字段同步到 g_inNormalRender（保持旧 5ms 时序行为）。
     * 替代 JSNI.request("SetNormalRender") 自旋等待和 RegisterNatives（后者导致 GC 崩溃）。
     */
    public static volatile boolean normalRenderFlag = false;

    /**
     * 防止 bridge 循环：当 TRANSFORMER JSNI 调用 LAYER SERVICE JSNI.request() 时，
     * LAYER SERVICE JSNI.request() 不应该再次 bridge（否则无限递归 → StackOverflowError）。
     * ThreadLocal 标记当前线程正在 bridge 转发中。
     */
    private static final ThreadLocal<Boolean> IN_BRIDGE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * 发起 JSNI 请求并等待结果。取消超时机制，无限自旋等待直到原生 DLL 响应。
     *
     * @param _cmd  命令名
     * @param _args 参数
     * @return 原生 DLL 返回的结果
     */
    public static synchronized Object request(String _cmd, Object... _args) {
        // ReapplyMixinPro 跳过 bridge 调用 — bridge 超时（10s）会导致 Native 端处理完但 Java 端不知道，
        // 降级到本地自旋时 Native 端已清除 cmd，新的 cmd 不会被处理，Java 端永久自旋。
        boolean skipBridge = "ReapplyMixinPro".equals(_cmd);

        // 防止 bridge 循环：如果当前线程正在 bridge 转发中（LAYER SERVICE JSNI 被调用），
        // 不再 bridge，直接走本地自旋（native 端能看到 LAYER SERVICE 的 JSNI 字段）。
        boolean inBridge = IN_BRIDGE.get();
        if (!inBridge && !skipBridge) {
            // Bridge 机制：如果 bridge 已建立，转发到 LAYER SERVICE 的 JSNI
            if (bridgeClass != null && bridgeRequest != null) {
                try {
                    IN_BRIDGE.set(Boolean.TRUE);
                    Object r = bridgeRequest.invoke(null, _cmd, _args);
                    return r;
                } catch (Throwable t) {
                    System.out.println("[LOS] JSNI bridge failed: " + _cmd + " — " + t);
                    // bridge 调用失败，回退到本地自旋
                } finally {
                    IN_BRIDGE.set(Boolean.FALSE);
                }
            } else {
                // Bridge 未建立 — 尝试建立（DLL 双重加载时 TRANSFORMER 中的 JSNI 需要 bridge 到 LAYER SERVICE）
                setupBridgeToLayerService();
                if (bridgeClass != null && bridgeRequest != null) {
                    try {
                        IN_BRIDGE.set(Boolean.TRUE);
                        Object r = bridgeRequest.invoke(null, _cmd, _args);
                        return r;
                    } catch (Throwable t) {
                        System.out.println("[LOS] JSNI bridge failed: " + _cmd + " — " + t);
                    } finally {
                        IN_BRIDGE.set(Boolean.FALSE);
                    }
                }
            }
        }

        result = null;
        args = _args;
        cmd = _cmd;

        // 自旋等待原生 DLL 处理完毕
        // 设置 10 秒超时（无论 bridge 是否建立），超时后返回 null，避免阻塞启动流程。
        // 如果 native 端能看到当前 JSNI 字段，通常 5ms 内就会处理。
        // ReapplyMixinPro 需要处理数千个类，超时改为 120 秒
        long startTime = System.currentTimeMillis();
        long lastLog = 0;
        long timeoutMs = "ReapplyMixinPro".equals(_cmd) ? 120000 : 10000;
        while (cmd != null && args != null) {
            Thread.yield();
            long elapsed = System.currentTimeMillis() - startTime;
            if (elapsed >= timeoutMs) {
                System.out.println("[LOS] JSNI timeout: " + _cmd + " (" + (elapsed/1000) + "s)");
                cmd = null;
                args = null;
                return null;
            }
            // 每 30 秒输出一次等待日志（避免日志过多）
            if (elapsed >= lastLog + 30000) {
                lastLog = elapsed;
                System.out.println("[LOS] JSNI waiting: " + _cmd + " (" + (elapsed/1000) + "s)");
            }
        }

        cmd = null;
        args = null;
        if (result instanceof Throwable) {
            System.out.println("[LOS] JSNI error result: " + _cmd);
            throwEx(new Throwable((Throwable) result));
        }
        return result;
    }

    /**
     * setNormalRender — 设置正常渲染管线标志的高性能入口。
     * <p>
     * Java 端直接写 normalRenderFlag volatile 字段（微秒级，无自旋等待）。
     * Native poller 每 5ms 读取此字段同步到 g_inNormalRender。
     * <p>
     * Bridge 场景（TRANSFORMER ClassLoader）：反射设置 LAYER SERVICE JSNI 的 normalRenderFlag，
     * 因为 native poller 轮询的是 LAYER SERVICE 的字段。
     */
    public static void setNormalRender(boolean enabled) {
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            // Bridge: 反射设置 LAYER SERVICE JSNI.normalRenderFlag
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("normalRenderFlag");
                f.setAccessible(true);
                f.setBoolean(null, enabled);
                return;
            } catch (Throwable t) {
                // bridge 反射失败，降级到本地字段写
            }
        }
        // 本地字段写 — native poller 读取此字段
        normalRenderFlag = enabled;
    }

    /**
     * 带自定义超时的 JSNI 请求。用于耗时较长的操作（如 ReapplyMixinPro）。
     *
     * @param _cmd      命令名
     * @param timeoutMs 超时时间（毫秒）
     * @param _args     参数
     * @return 结果，超时返回 null
     */
    public static Object requestWithTimeout(String _cmd, long timeoutMs, Object... _args) {
        if (bridgeClass != null && !bridgeFailed) {
            try {
                return bridgeRequest.invoke(null, _cmd, _args);
            } catch (Throwable e) {
                bridgeFailed = true;
            }
        }

        result = null;
        args = _args;
        cmd = _cmd;

        long startTime = System.currentTimeMillis();
        long lastLog = 0;
        while (cmd != null && args != null) {
            Thread.yield();
            long elapsed = System.currentTimeMillis() - startTime;
            if (elapsed >= timeoutMs) {
                System.out.println("[LOS] JSNI timeout: " + _cmd + " (" + (elapsed/1000) + "s)");
                cmd = null;
                args = null;
                return null;
            }
            if (elapsed >= lastLog + 30000) {
                lastLog = elapsed;
                System.out.println("[LOS] JSNI waiting: " + _cmd + " (" + (elapsed/1000) + "s)");
            }
        }

        cmd = null;
        args = null;
        if (result instanceof Throwable) {
            System.out.println("[LOS] JSNI error result: " + _cmd);
            throwEx(new Throwable((Throwable) result));
        }
        return result;
    }

    /**
     * 检测 JSNI 原生 DLL 是否已加载。
     * 发送空命令并等待最多 3 秒（3 次 x 1 秒），适应 DLL 重复加载场景。
     *
     * @return true 表示原生 DLL 已加载并正常响应
     */
    public static synchronized boolean loaded() {
        // Bridge 机制：优先通过 bridge 检测
        if (bridgeClass != null && bridgeRequest != null) {
            try {
                Object r = bridgeRequest.invoke(null, "");
                return r != null || true; // bridge 调用成功即表示已加载
            } catch (Throwable t) {
                // bridge 调用失败，回退到本地检测
            }
        }

        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                result = null;
                args = new Object[0];
                cmd = "";
                long testTime = System.currentTimeMillis();

                while (cmd != null && args != null) {
                    if (System.currentTimeMillis() - testTime >= 1000L) {
                        break;
                    }
                    Thread.yield();
                }

                if (cmd == null) {
                    cmd = null;
                    args = null;
                    return true;
                }

                // 超时，清理并准备重试
                cmd = null;
                args = null;
            } catch (Throwable t) {
                cmd = null;
                args = null;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwEx(Throwable t) throws T {
        throw (T) t;
    }

    /**
     * 建立 bridge 到 LAYER SERVICE 中的 JSNI。
     * 当 JSNI 被 TRANSFORMER ClassLoader 重新加载时调用。
     */
    static void setupBridgeToLayerService() {
        if (bridgeFailed) return;
        if (bridgeClass != null) return;

        try {
            Class<?> found = findLayerServiceJSNIClass();
            if (found == null) {
                System.out.println("[LOS] JSNI bridge: LAYER SERVICE JSNI not found");
                return;
            }
            if (found == JSNI.class) {
                return;
            }

            bridgeClass = found;
            bridgeRequest = found.getDeclaredMethod("request", String.class, Object[].class);
            bridgeRequest.setAccessible(true);

            // 验证 bridge：在 bridge 目标上设置 cmd="__ping__"，等 500ms。
            // 如果 cmd 被清空，说明 bridge 目标被 native poller 轮询，bridge 有效。
            // 如果 cmd 没被清空，说明 bridge 目标不被轮询（是 TRANSFORMER JSNI），bridge 无效。
            if (!verifyBridge()) {
                System.out.println("[LOS] JSNI bridge: verifyBridge failed (target not polled by native), clearing bridge. classLoader=" + found.getClassLoader());
                bridgeClass = null;
                bridgeRequest = null;
                bridgeFailed = true;
                return;
            }

            System.out.println("[LOS] JSNI bridge established to LAYER SERVICE JSNI: " + found.getClassLoader());
        } catch (Throwable t) {
            System.out.println("[LOS] JSNI bridge setup failed");
            t.printStackTrace(System.out);
            bridgeFailed = true;
        }
    }

    /**
     * 验证 bridge 目标是否被 native poller 轮询。
     * 通过反射直接操作 bridge 目标的 cmd/args 字段，设置 "__ping__" 命令，等 500ms。
     * 如果 cmd 被清空，说明 bridge 目标被轮询，bridge 有效。
     */
    private static boolean verifyBridge() {
        if (bridgeClass == null) return false;
        try {
            java.lang.reflect.Field cmdField = bridgeClass.getDeclaredField("cmd");
            cmdField.setAccessible(true);
            java.lang.reflect.Field argsField = bridgeClass.getDeclaredField("args");
            argsField.setAccessible(true);

            // 清空可能的残留
            cmdField.set(null, null);
            argsField.set(null, null);

            // 设置 cmd="__ping__"
            cmdField.set(null, "__ping__");
            argsField.set(null, new Object[0]);

            // 等 500ms，看 cmd 是否被清空
            long start = System.currentTimeMillis();
            while (System.currentTimeMillis() - start < 500) {
                if (cmdField.get(null) == null) {
                    return true; // cmd 被清空，bridge 有效
                }
                Thread.yield();
            }
            return false; // 超时，bridge 无效
        } catch (Throwable t) {
            return false;
        } finally {
            // 清理 cmd/args/result（如果没被处理或处理结果残留）
            try {
                java.lang.reflect.Field cmdField = bridgeClass.getDeclaredField("cmd");
                cmdField.setAccessible(true);
                java.lang.reflect.Field argsField = bridgeClass.getDeclaredField("args");
                argsField.setAccessible(true);
                java.lang.reflect.Field resultField = bridgeClass.getDeclaredField("result");
                resultField.setAccessible(true);
                cmdField.set(null, null);
                argsField.set(null, null);
                resultField.set(null, null);
            } catch (Throwable ignored) {}
        }
    }

    /**
     * 查找 LAYER SERVICE 中的 JSNI Class。
     * 通过 ModuleLayerHandler 遍历所有 ModuleLayer（与 TransformService.findLayerServiceTransformServiceClass 相同）。
     */
    private static Class<?> findLayerServiceJSNIClass() {
        String targetClassName = "com.lx.loveofszh.service.JSNI";
        Class<?> currentClass = JSNI.class;
        ClassLoader currentCL = currentClass.getClassLoader();

        // 方法1：通过 ModuleLayerHandler 遍历所有 ModuleLayer
        try {
            Class<?> launcherClass = Class.forName("cpw.mods.modlauncher.Launcher");
            java.lang.reflect.Field instanceField = launcherClass.getDeclaredField("INSTANCE");
            instanceField.setAccessible(true);
            Object launcherInstance = instanceField.get(null);

            java.lang.reflect.Field mlhField = launcherClass.getDeclaredField("moduleLayerHandler");
            mlhField.setAccessible(true);
            Object moduleLayerHandler = mlhField.get(launcherInstance);

            if (moduleLayerHandler != null) {
                Class<?> mlhClass = moduleLayerHandler.getClass();
                java.lang.reflect.Field completedLayersField = mlhClass.getDeclaredField("completedLayers");
                completedLayersField.setAccessible(true);
                java.util.EnumMap<?, ?> completedLayers = (java.util.EnumMap<?, ?>) completedLayersField.get(moduleLayerHandler);

                if (completedLayers != null) {
                    Class<?> layerInfoClass = Class.forName("cpw.mods.modlauncher.ModuleLayerHandler$LayerInfo");
                    java.lang.reflect.Field layerField = layerInfoClass.getDeclaredField("layer");
                    layerField.setAccessible(true);

                    // 收集所有候选 JSNI 类，优先选择 ModuleClassLoader（LAYER SERVICE）而非 TransformingClassLoader（TRANSFORMER）
                    Class<?> bestCandidate = null;
                    ClassLoader bestCL = null;
                    int bestPriority = -1;

                    for (Object layerInfo : completedLayers.values()) {
                        try {
                            ModuleLayer layer = (ModuleLayer) layerField.get(layerInfo);
                            if (layer == null) continue;
                            for (Module module : layer.modules()) {
                                ClassLoader moduleCL = module.getClassLoader();
                                if (moduleCL == null || moduleCL == currentCL) continue;
                                try {
                                    Class<?> cls = Class.forName(targetClassName, false, moduleCL);
                                    if (cls != currentClass) {
                                        // 优先级：ModuleClassLoader（LAYER SERVICE）> TransformingClassLoader（TRANSFORMER）> 其他
                                        String clName = moduleCL.getClass().getName();
                                        int priority;
                                        if (clName.contains("ModuleClassLoader")) {
                                            priority = 2; // LAYER SERVICE
                                        } else if (clName.contains("TransformingClassLoader")) {
                                            priority = 0; // TRANSFORMER（最低优先级）
                                        } else {
                                            priority = 1; // 其他
                                        }
                                        System.out.println("[LOS] JSNI bridge: found candidate JSNI, classLoader=" + moduleCL + ", priority=" + priority);
                                        if (priority > bestPriority) {
                                            bestPriority = priority;
                                            bestCandidate = cls;
                                            bestCL = moduleCL;
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        } catch (Throwable ignored) {}
                    }

                    if (bestCandidate != null) {
                        System.out.println("[LOS] JSNI bridge: selected best candidate JSNI, classLoader=" + bestCL);
                        return bestCandidate;
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("[LOS] JSNI bridge: ModuleLayerHandler traversal failed: " + t);
        }

        // 方法2：遍历 ClassLoader parent 链（fallback）
        ClassLoader cl = currentCL;
        while (cl != null) {
            if (cl != currentCL) {
                try {
                    Class<?> cls = Class.forName(targetClassName, false, cl);
                    if (cls != currentClass) return cls;
                } catch (Throwable ignored) {}
            }
            cl = cl.getParent();
        }

        // 方法3：遍历所有线程的 ContextClassLoader（fallback）
        for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
            ClassLoader tcl = t.getContextClassLoader();
            if (tcl == null || tcl == currentCL) continue;
            try {
                Class<?> cls = Class.forName(targetClassName, false, tcl);
                if (cls != currentClass) return cls;
            } catch (Throwable ignored) {}
        }

        return null;
    }
}
