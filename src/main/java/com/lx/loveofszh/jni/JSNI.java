package com.lx.loveofszh.jni;

import com.lx.loveofszh.service.LOSTrace;

import java.lang.reflect.Method;
import java.util.ArrayList;


public class JSNI {
    private static volatile String cmd = null;
    private static volatile Object[] args = null;
    private static volatile Object result = null;
    private static volatile boolean lastRequestTimedOut = false;
    private static volatile boolean requestPoisoned = false;
    private static volatile boolean synchronousDispatchRequested = false;
    public static volatile boolean nativePolled = false;

    private static native void processOnCurrentThread();


    private static volatile Class<?> bridgeClass = null;
    private static volatile Method bridgeRequest = null;
    private static volatile boolean bridgeFailed = false;


    public static volatile boolean normalRenderFlag = false;


    public static volatile float[] lxEntityState = null;
    public static volatile boolean lxRenderRequested = false;


    public static volatile byte[] lxModelData = null;
    public static volatile boolean lxModelDone = false;


    public static volatile boolean lxOverlayEnabled = false;
    public static volatile long lxFrameSequence = 0;


    public static volatile boolean lxRenderEnabled = false;


    private static final ThreadLocal<Boolean> IN_BRIDGE = ThreadLocal.withInitial(() -> Boolean.FALSE);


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


        boolean skipBridge = false;


        boolean inBridge = IN_BRIDGE.get();
        if (!inBridge && !skipBridge) {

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
            } else {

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
                LOSTrace.swallowed("JSNI.request", ignored);
            } finally {
                thread.setName(threadName);
                synchronousDispatchRequested = false;
            }
        }


        long startTime = System.currentTimeMillis();
        long lastLog = 0;
        long timeoutMs = "ReapplyMixinPro".equals(_cmd) ? 300000
                : "RetransformClassesBatch".equals(_cmd) ? 5000 : 10000;
        while (cmd != null && args != null) {
            Thread.yield();
            long elapsed = System.currentTimeMillis() - startTime;
            if (elapsed >= timeoutMs) {
                System.out.println("[LOS] JSNI timeout: " + _cmd + " (" + (elapsed / 1000) + "s)");
                lastRequestTimedOut = true;
                requestPoisoned = true;
                return null;
            }

            if (Boolean.getBoolean("los.verbose-log") && elapsed >= lastLog + 30000) {
                lastLog = elapsed;
                System.out.println("[LOS] JSNI waiting: " + _cmd + " (" + (elapsed / 1000) + "s)");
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
            LOSTrace.swallowed("JSNI.bridgeRequestTimedOut", ignored);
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


    public static void setNormalRender(boolean enabled) {
        if (!IN_BRIDGE.get() && bridgeClass != null) {

            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("normalRenderFlag");
                f.setAccessible(true);
                f.setBoolean(null, enabled);
                return;
            } catch (Throwable t) {

            }
        }

        normalRenderFlag = enabled;
    }

    private static void ensureFastPathBridge() {
        if (!IN_BRIDGE.get() && bridgeClass == null && !bridgeFailed) {
            setupBridgeToLayerService();
        }
    }


    public static void setLxEntityState(float[] state) {
        ensureFastPathBridge();
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("lxEntityState");
                f.setAccessible(true);
                f.set(null, state);
                return;
            } catch (Throwable t) {

            }
        }
        lxEntityState = state;
    }


    public static void requestLxRender() {
        ensureFastPathBridge();
        if (!IN_BRIDGE.get() && bridgeClass != null) {
            try {
                java.lang.reflect.Field f = bridgeClass.getDeclaredField("lxRenderRequested");
                f.setAccessible(true);
                f.setBoolean(null, true);
                return;
            } catch (Throwable t) {

            }
        }
        lxRenderRequested = true;
    }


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

            }
        }
        lxModelData = data;
        lxModelDone = true;
    }


    public static void setLxOverlayEnabled(boolean enabled) {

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
                LOSTrace.swallowed("JSNI.setLxOverlayEnabled", ignored);

            }
            try {
                java.lang.reflect.Field legacy = bridgeClass.getDeclaredField("lxRenderEnabled");
                legacy.setAccessible(true);
                legacy.setBoolean(null, enabled);
                bridged = true;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("JSNI.setLxOverlayEnabled", ignored);

            }
            if (bridged) return;
        }
        return;
    }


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

            }
        }
    }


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
                LOSTrace.swallowed("JSNI.disableLxOverlay", ignored);

            }
        }
    }


    public static void enableLxOverlayPermanent() {
        setLxOverlayEnabled(true);
    }


    public static void enableLxRender() {
        enableLxOverlayPermanent();
    }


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
                System.out.println("[LOS] JSNI timeout: " + _cmd + " (" + (elapsed / 1000) + "s)");
                cmd = null;
                args = null;
                return null;
            }
            if (elapsed >= lastLog + 30000) {
                lastLog = elapsed;
                System.out.println("[LOS] JSNI waiting: " + _cmd + " (" + (elapsed / 1000) + "s)");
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


    public static synchronized boolean loaded() {

        if (bridgeClass != null && bridgeRequest != null) {
            try {
                Object r = bridgeRequest.invoke(null, "");
                return r != null || true;
            } catch (Throwable t) {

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


    public static void setupBridgeToLayerService() {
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


    private static Class<?> findLayerServiceJSNIClass() {
        String targetClassName = "com.lx.loveofszh.jni.JSNI";
        Class<?> currentClass = JSNI.class;
        ClassLoader currentCL = currentClass.getClassLoader();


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

                                        String clName = moduleCL.getClass().getName();
                                        int priority;
                                        if (clName.contains("ModuleClassLoader")) {
                                            priority = 2;
                                        } else if (clName.contains("TransformingClassLoader")) {
                                            priority = 0;
                                        } else {
                                            priority = 1;
                                        }
                                        boolean nativePolled = false;
                                        try {
                                            java.lang.reflect.Field pf = cls.getDeclaredField("nativePolled");
                                            pf.setAccessible(true);
                                            nativePolled = pf.getBoolean(null);
                                        } catch (Throwable ignored) {
                                            LOSTrace.swallowed("JSNI.verifyBridge", ignored);
                                        }
                                        if (nativePolled && priority > bestPriority) {
                                            bestPriority = priority;
                                            bestCandidate = cls;
                                            bestCL = moduleCL;
                                        }
                                    }
                                } catch (Throwable ignored) {
                                    LOSTrace.swallowed("JSNI.verifyBridge", ignored);
                                }
                            }
                        } catch (Throwable ignored) {
                            LOSTrace.swallowed("JSNI.verifyBridge", ignored);
                        }
                    }

                    if (bestCandidate != null) {
                        return bestCandidate;
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("[LOS] JSNI bridge: ModuleLayerHandler traversal failed: " + t);
        }


        ClassLoader cl = currentCL;
        while (cl != null) {
            if (cl != currentCL) {
                try {
                    Class<?> cls = Class.forName(targetClassName, false, cl);
                    if (cls != currentClass) return cls;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("JSNI.verifyBridge", ignored);
                }
            }
            cl = cl.getParent();
        }


        for (Thread t : new ArrayList<>(Thread.getAllStackTraces().keySet())) {
            ClassLoader tcl = t.getContextClassLoader();
            if (tcl == null || tcl == currentCL) continue;
            try {
                Class<?> cls = Class.forName(targetClassName, false, tcl);
                if (cls != currentClass) return cls;
            } catch (Throwable ignored) {
                LOSTrace.swallowed("JSNI.verifyBridge", ignored);
            }
        }

        return null;
    }
}
