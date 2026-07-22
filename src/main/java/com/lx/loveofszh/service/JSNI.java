package com.lx.loveofszh.service;
import java.lang.reflect.Method;
public class JSNI {
    private static volatile String cmd = null;
    private static volatile Object[] args = null;
    private static volatile Object result = null;
    private static volatile Class<?> bridgeClass = null;
    private static volatile Method bridgeRequest = null;
    private static volatile boolean bridgeFailed = false;
    private static final ThreadLocal<Boolean> IN_BRIDGE = ThreadLocal.withInitial(() -> Boolean.FALSE);
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwEx(Throwable t) throws T {
        throw (T) t;
    }
    public static synchronized Object request(String _cmd, Object... _args) {
        boolean inBridge = IN_BRIDGE.get();
        if (!inBridge) {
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
            } else {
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
        long startTime = System.currentTimeMillis();
        long lastLog = 0;
        long timeoutMs = 10000;
        while (cmd != null) {
            Thread.yield();
            long elapsed = System.currentTimeMillis() - startTime;
            if (elapsed >= timeoutMs) {
                System.out.println("[LOS] JSNI timeout (returning null): " + _cmd + " (" + (elapsed/1000) + "s)");
                cmd = null;
                args = null;
                return null;
            }
            if (elapsed >= lastLog + 5000) {
                lastLog = elapsed;
                System.out.println("[LOS] JSNI waiting: " + _cmd + " (" + (elapsed/1000) + "s)");
            }
        }
        args = null;
        if (result instanceof Throwable) {
            System.out.println("[LOS] JSNI error result: " + _cmd);
            throwEx((Throwable) result);
        }
        return result;
    }
    public static synchronized boolean loaded() {
        if (bridgeClass != null && bridgeRequest != null) {
            try {
                Object r = bridgeRequest.invoke(null, "");
                return r != null; 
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
    static synchronized void setupBridgeToLayerService() {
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
    private static boolean verifyBridge() {
        if (bridgeClass == null) return false;
        synchronized (bridgeClass) {
            try {
                java.lang.reflect.Field cmdField = bridgeClass.getDeclaredField("cmd");
                cmdField.setAccessible(true);
                java.lang.reflect.Field argsField = bridgeClass.getDeclaredField("args");
                argsField.setAccessible(true);
                cmdField.set(null, null);
                argsField.set(null, null);
                cmdField.set(null, "__ping__");
                argsField.set(null, new Object[0]);
                long start = System.currentTimeMillis();
                while (System.currentTimeMillis() - start < 500) {
                    if (cmdField.get(null) == null) {
                        return true; 
                    }
                    Thread.yield();
                }
                return false; 
            } catch (Throwable t) {
                return false;
            } finally {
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
    }
    private static Class<?> findLayerServiceJSNIClass() {
        String targetClassName = "com.lx.loveofszh.service.JSNI";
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
        Thread[] threads = new Thread[Thread.activeCount() * 2];
        int n = Thread.enumerate(threads);
        for (int i = 0; i < n; i++) {
            Thread t = threads[i];
            if (t == null) continue;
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
