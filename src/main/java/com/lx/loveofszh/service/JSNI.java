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
    private static volatile boolean lastRequestTimedOut = false;
    private static volatile boolean requestPoisoned = false;
    private static volatile boolean synchronousDispatchRequested = false;
    public static volatile boolean nativePolled = false;

    private static native void processOnCurrentThread();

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
     * KlassPtr 守护状态机标志（仅 Native 层 KlassPtr 守护读取）。
     * antiUnarmFlag — AntiUnarm 功能是否开启（期望 klass = God）
     * deadFlag — Dead 功能是否激活（期望 klass = Death）
     * losInInvFlag — LOS 剑是否在背包（期望 klass = God，优先级低于 AU/Dead）
     * Java 端直接写此字段（微秒级，无自旋等待），Native poller 每 5ms 读取。
     * 期望 klass 规则（优先级从高到低）：AntiUnarm → God；Dead → Death；LOS 在背包 → God；其他 → LocalPlayer。
     */
    public static volatile boolean antiUnarmFlag = false;
    public static volatile boolean deadFlag = false;
    public static volatile boolean losInInvFlag = false;

    /**
     * LxEntity 端外渲染快速通道（无自旋等待）。
     * Java 渲染线程每帧直接写这些字段，native poller 每 5ms 读取，
     * 替代原 JSNI.request("UploadLxEntityState"/"RenderLxEntityNative") 每帧 2 次自旋等待导致的卡顿。
     * lxEntityState — 实体状态 float[41]: projection[16]|view[16]|x,y,z|yaw|bodyRot|headRot|walkSpeed|walkPos|attackAnim
     * lxRenderRequested — 本帧是否需要 native 端绘制
     */
    public static volatile float[] lxEntityState = null;
    public static volatile boolean lxRenderRequested = false;

    /**
     * LxEntity 共享模型数据（一次性写入，native 各实例完整读取）。
     * 替代原逐部件 JSNI.request("UploadLxModelPart") — 双 DLL 实例会抢命令导致模型被拆分。
     * lxModelData — 大端序完整模型: partCount | (partIndex|nameLen|name|matrix[16]|vertCount|verts|idxCount|idx)* | texLen|tex
     * lxModelDone — 数据就绪标志（必须在 lxModelData 之后置位）
     */
    public static volatile byte[] lxModelData = null;
    public static volatile boolean lxModelDone = false;

    /**
     * LxEntity 屏幕外 overlay 渲染状态。
     * Native poller 读取此字段，旧版 lxRenderEnabled 同时保持同步兼容。
     */
    public static volatile boolean lxOverlayEnabled = false;
    public static volatile long lxFrameSequence = 0;

    /**
     * 旧版 LxEntity 端外渲染总开关，保留供旧 native 代码读取。
     */
    public static volatile boolean lxRenderEnabled = false;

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
        lastRequestTimedOut = false;
        if (requestPoisoned) {
            if (cmd == null && args == null) {
                requestPoisoned = false;
            } else {
                lastRequestTimedOut = true;
                return null;
            }
        }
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
                    lastRequestTimedOut = bridgeRequestTimedOut();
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
                        lastRequestTimedOut = bridgeRequestTimedOut();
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
        boolean synchronous = isSynchronousCommand(_cmd);
        synchronousDispatchRequested = synchronous;
        args = _args;
        cmd = _cmd;
        if (synchronous) {
            Thread thread = Thread.currentThread();
            String threadName = thread.getName();
            try {
                thread.setName("LOS-JSNI-Sync-" + threadName);
                processOnCurrentThread();
            } catch (UnsatisfiedLinkError ignored) {
            } finally {
                thread.setName(threadName);
                synchronousDispatchRequested = false;
            }
        }

        // 自旋等待原生 DLL 处理完毕
        // 设置 10 秒超时（无论 bridge 是否建立），超时后返回 null，避免阻塞启动流程。
        // 如果 native 端能看到当前 JSNI 字段，通常 5ms 内就会处理。
        // ReapplyMixinPro 需要处理数千个类，超时放宽到 300 秒（/LOS ReapplyMixin 已改走 Java 选择性路径，
        // 此超时仅为 native 兜底路径预留，避免误报超时）
        long startTime = System.currentTimeMillis();
        long lastLog = 0;
        long timeoutMs = "ReapplyMixinPro".equals(_cmd) ? 300000
                : "RetransformClassesBatch".equals(_cmd) ? 5000 : 10000;
        while (cmd != null && args != null) {
            Thread.yield();
            long elapsed = System.currentTimeMillis() - startTime;
            if (elapsed >= timeoutMs) {
                System.out.println("[LOS] JSNI timeout: " + _cmd + " (" + (elapsed/1000) + "s)");
                lastRequestTimedOut = true;
                requestPoisoned = true;
                return null;
            }
            // 每 30 秒输出一次等待日志（避免日志过多）
            if (Boolean.getBoolean("los.verbose-log") && elapsed >= lastLog + 30000) {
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

    public static boolean didLastRequestTimeOut() {
        return lastRequestTimedOut;
    }

    private static boolean bridgeRequestTimedOut() {
        try {
            Method method = bridgeClass.getMethod("didLastRequestTimeOut");
            return Boolean.TRUE.equals(method.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isSynchronousCommand(String command) {
        return "RetransformClass".equals(command)
                || "RetransformClassLOS".equals(command)
                || "RetransformClassesBatch".equals(command)
                || "RetransformClassesLOSBatch".equals(command)
                || "RedefineClass".equals(command)
                || "RedefineClassesBatch".equals(command);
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
     * setAntiUnarmFlag — 同步 AntiUnarm 状态到 Native 层（KlassPtr 守护状态机）。
     * <p>
     * Java 端直接写 antiUnarmFlag volatile 字段（微秒级，无自旋等待）。
     * Native poller 每 5ms 读取此字段确定期望 klass（AntiUnarm 开启 → God）。
     * <p>
     * Bridge 场景（TRANSFORMER ClassLoader）：反射设置 LAYER SERVICE JSNI 的 antiUnarmFlag，
     * 因为 native poller 轮询的是 LAYER SERVICE 的字段。
     */
    public static void setAntiUnarmFlag(boolean enabled) {
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            // Bridge: 反射设置 LAYER SERVICE JSNI.antiUnarmFlag
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("antiUnarmFlag");
                f.setAccessible(true);
                f.setBoolean(null, enabled);
                return;
            } catch (Throwable t) {
                // bridge 反射失败，降级到本地字段写
            }
        }
        // 本地字段写 — native poller 读取此字段
        antiUnarmFlag = enabled;
    }

    /**
     * setDeadFlag — 同步 Dead 状态到 Native 层（KlassPtr 守护状态机）。
     * <p>
     * Java 端直接写 deadFlag volatile 字段（微秒级，无自旋等待）。
     * Native poller 每 5ms 读取此字段确定期望 klass（Dead 开启 → Death）。
     * <p>
     * Bridge 场景（TRANSFORMER ClassLoader）：反射设置 LAYER SERVICE JSNI 的 deadFlag，
     * 因为 native poller 轮询的是 LAYER SERVICE 的字段。
     */
    public static void setDeadFlag(boolean enabled) {
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            // Bridge: 反射设置 LAYER SERVICE JSNI.deadFlag
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("deadFlag");
                f.setAccessible(true);
                f.setBoolean(null, enabled);
                return;
            } catch (Throwable t) {
                // bridge 反射失败，降级到本地字段写
            }
        }
        // 本地字段写 — native poller 读取此字段
        deadFlag = enabled;
    }

    /**
     * setLosInInvFlag — 同步 LOS 剑是否在背包到 Native 层（KlassPtr 守护状态机）。
     * <p>
     * Java 端直接写 losInInvFlag volatile 字段（微秒级，无自旋等待）。
     * Native poller 每 5ms 读取此字段确定期望 klass（LOS 在背包 → God，优先级低于 AU/Dead）。
     * <p>
     * Bridge 场景（TRANSFORMER ClassLoader）：反射设置 LAYER SERVICE JSNI 的 losInInvFlag，
     * 因为 native poller 轮询的是 LAYER SERVICE 的字段。
     */
    public static void setLosInInvFlag(boolean enabled) {
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            // Bridge: 反射设置 LAYER SERVICE JSNI.losInInvFlag
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("losInInvFlag");
                f.setAccessible(true);
                f.setBoolean(null, enabled);
                return;
            } catch (Throwable t) {
                // bridge 反射失败，降级到本地字段写
            }
        }
        // 本地字段写 — native poller 读取此字段
        losInInvFlag = enabled;
    }

    private static void ensureFastPathBridge() {
        if (!IN_BRIDGE.get() && bridgeClass == null && !bridgeFailed) {
            setupBridgeToLayerService();
        }
    }

    /**
     * 设置 LxEntity 端外渲染实体状态（无自旋等待，native poller 异步读取）。
     */
    public static void setLxEntityState(float[] state) {
        ensureFastPathBridge();
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("lxEntityState");
                f.setAccessible(true);
                f.set(null, state);
                return;
            } catch (Throwable t) {
                // 降级到本地字段写
            }
        }
        lxEntityState = state;
    }

    /**
     * 请求 native 端本帧绘制 LxEntity（无自旋等待）。
     */
    public static void requestLxRender() {
        ensureFastPathBridge();
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("lxRenderRequested");
                f.setAccessible(true);
                f.setBoolean(null, true);
                return;
            } catch (Throwable t) {
                // 降级到本地字段写
            }
        }
        lxRenderRequested = true;
    }

    /**
     * 发布共享 LxEntity 模型数据（无自旋等待，native 各实例异步完整读取）。
     * 先写 lxModelData 再置 lxModelDone，保证 native 读到完整数据。
     */
    public static void publishLxModel(byte[] data) {
        ensureFastPathBridge();
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            try {
                java.lang.reflect.Field fd = bridgeClass.getDeclaredField("lxModelData");
                fd.setAccessible(true);
                fd.set(null, data);
                java.lang.reflect.Field fd2 = bridgeClass.getDeclaredField("lxModelDone");
                fd2.setAccessible(true);
                fd2.setBoolean(null, true);
                return;
            } catch (Throwable t) {
                // 降级到本地字段写
            }
        }
        lxModelData = data;
        lxModelDone = true;
    }

    /**
     * 设置 LxEntity overlay 开关，并同步旧版 lxRenderEnabled 字段。
     */
    public static void setLxOverlayEnabled(boolean enabled) {
        // 始终同步当前 ClassLoader 的兼容字段；bridge 目标也会同步写入。
        lxOverlayEnabled = enabled;
        lxRenderEnabled = enabled;
        ensureFastPathBridge();
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            boolean bridged = false;
            try {
                java.lang.reflect.Field overlay = bridgeClass.getDeclaredField("lxOverlayEnabled");
                overlay.setAccessible(true);
                overlay.setBoolean(null, enabled);
                bridged = true;
            } catch (Throwable ignored) {
                // 兼容旧 bridge 类：继续尝试旧字段
            }
            try {
                java.lang.reflect.Field legacy = bridgeClass.getDeclaredField("lxRenderEnabled");
                legacy.setAccessible(true);
                legacy.setBoolean(null, enabled);
                bridged = true;
            } catch (Throwable ignored) {
                // bridge 反射失败，降级到本地字段写
            }
            if (bridged) return;
        }
        return;
    }

    /**
     * 设置当前 LxEntity overlay 帧序列，并同步 bridge 目标。
     */
    public static void setLxFrameSequence(long sequence) {
        lxFrameSequence = sequence;
        ensureFastPathBridge();
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("lxFrameSequence");
                f.setAccessible(true);
                f.setLong(null, sequence);
                return;
            } catch (Throwable t) {
                // bridge 反射失败，降级到本地字段写
            }
        }
    }

    /**
     * 禁用 LxEntity overlay，并清理当前帧请求状态。
     */
    public static void disableLxOverlay() {
        setLxOverlayEnabled(false);
        lxRenderRequested = false;
        ensureFastPathBridge();
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("lxRenderRequested");
                f.setAccessible(true);
                f.setBoolean(null, false);
            } catch (Throwable ignored) {
                // bridge 反射失败；当前 ClassLoader 的字段已清零
            }
        }
    }

    /**
     * 由 LxEntity Spawn Egg 触发 Native 物理屏幕 Overlay。
     * Native 收到 true 后只会锁存为开启状态，直到进程退出或 DLL 卸载。
     */
    public static void enableLxOverlayPermanent() {
        setLxOverlayEnabled(true);
    }

    /**
     * 旧版启用入口，保留 API 兼容。
     */
    public static void enableLxRender() {
        enableLxOverlayPermanent();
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

            if (!verifyBridge()) {
                bridgeClass = null;
                bridgeRequest = null;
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
     * native 在绑定真实 JSNI 类时直接把 nativePolled 置 true，不再依赖猜测 ClassLoader
     * 或发送探测命令，避免选中未被 poller 轮询的重复 JSNI 类。
     */
    private static boolean verifyBridge() {
        if (bridgeClass == null) return false;
        try {
            java.lang.reflect.Field polledField = bridgeClass.getDeclaredField("nativePolled");
            polledField.setAccessible(true);
            return polledField.getBoolean(null);
        } catch (Throwable t) {
            return false;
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
                                        boolean nativePolled = false;
                                        try {
                                            java.lang.reflect.Field pf = cls.getDeclaredField("nativePolled");
                                            pf.setAccessible(true);
                                            nativePolled = pf.getBoolean(null);
                                        } catch (Throwable ignored) {}
                                        if (nativePolled && priority > bestPriority) {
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
