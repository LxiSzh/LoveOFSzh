package com.lx.loveofszh.service;
import com.lx.loveofszh.client.render.LOSDeathGui;
import com.lx.loveofszh.client.render.LOSGuiGraphics;
import com.lx.loveofszh.client.render.LOSMainTarget;
import com.lx.loveofszh.util.LOSThread;
import com.lx.loveofszh.util.Util;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.fml.loading.FMLPaths;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
public class LOSCore {
    public static final Map<String, byte[]> CLASS_FILE_CACHE = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, byte[]>(256, 0.75f, true) {
                private static final int MAX_ENTRIES = 8192;
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });
    public static volatile boolean EOPEX_MODE = false;
    public static volatile boolean BAD_TRANSFORMER = false;
    public static final boolean[] LOS_DEATH = new boolean[2];
    public static volatile boolean REAPPLYING_MIXINPRO = false;
    private static volatile Method cachedGuiRenderHotbarMethod;
    public static void init() throws Throwable {
        System.out.println("[LOS] init() start");
        try {
            LOSEarlyWindowProvider.fullGuardCleanup();
        } catch (Throwable ignored) {}
        boolean eopPresent = false;
        try {
            Class.forName("plz.lizi.endofplz.EndOfPLZMod", false, LOSCore.class.getClassLoader());
            eopPresent = true;
        } catch (ClassNotFoundException ignored) {}
        System.out.println("[LOS] EOP detected: " + eopPresent);
        try {
            JSNI.request("SetEOPPresent", eopPresent);
        } catch (Throwable ignored) {}
        System.out.println("[LOS] registering ClassLoadHook...");
        if (!LOSEarlyWindowProvider.classLoadGuardInstalled) {
            JSNI.request("ClassLoadHook", LOSCore.class, "loadClass");
        } else {
            System.out.println("[LOS] ClassLoadHook already installed by early guard");
        }
        BAD_TRANSFORMER = getBytes(LOSCore.class) == null;
        System.out.println("[LOS] BAD_TRANSFORMER=" + BAD_TRANSFORMER);
        System.out.println("[LOS] applyToLoadedClasses...");
        applyToLoadedClasses();
        if (!TransformService.isConfigHandled("disable-gdi") && TransformService.getConfig("disable-gdi")) {
            System.out.println("[LOS] disabling GDI functions (JSNI fallback)...");
            JSNI.request("ReturnLibAll", "Msimg32.dll");
            JSNI.request("Return", "Gdi32.dll", "StretchBlt");
            JSNI.request("Return", "Gdi32.dll", "SetPixel");
        }
        if (!TransformService.isConfigHandled("disable-window") && TransformService.getConfig("disable-window")) {
            System.out.println("[LOS] disabling Window functions (JSNI fallback)...");
            JSNI.request("Return", "User32.dll", "EnableWindow");
            JSNI.request("Return", "User32.dll", "FillRect");
            JSNI.request("Return", "User32.dll", "SetWindowLongPtrW");
            JSNI.request("Return", "User32.dll", "SetWindowLongPtrA");
        }
        LOSThread.start("LOSThread");
        System.out.println("[LOS] LOSThread started");
        if (TransformService.getConfig("bind-swap-buffers")) {
            System.out.println("[LOS] binding swapBuffers...");
            JSNI.request("BindSwapBuffers", LOSCore.class, "swapBuffers");
        }
        if (SETTINGS.isEnabled("reapply-mixinpro")) {
            System.out.println("[LOS] reapplying MixinPro...");
            try {
                REAPPLYING_MIXINPRO = true;
                reapplyMixinProSelective();
            } catch (Throwable t) {
                System.out.println("[LOS] ReapplyMixinPro failed");
                t.printStackTrace(System.out);
            } finally {
                REAPPLYING_MIXINPRO = false;
            }
        }
        System.out.println("[LOS] init() done");
    }
    private static void reapplyMixinProSelective() {
        MixinNext mixin = TransformService.getMixin();
        if (mixin == null) {
            System.out.println("[LOS] MixinPro: MixinNext not initialized, skip");
            return;
        }
        Set<String> targetClassNames = mixin.getTargetClassNames();
        System.out.println("[LOS] MixinPro targets: " + targetClassNames.size() + " unique classes");
        Set<Class<?>> targetClasses = new HashSet<>();
        for (String name : targetClassNames) {
            try {
                targetClasses.add(Class.forName(name, false, LOSCore.class.getClassLoader()));
            } catch (Throwable ignored) {}
        }
        System.out.println("[LOS] MixinPro targets loaded: " + targetClasses.size() + " classes");
        Class<?>[] allClasses;
        try {
            allClasses = (Class<?>[]) JSNI.request("GetClassInstances", Class.class);
        } catch (Throwable t) {
            System.out.println("[LOS] MixinPro: GetClassInstances failed");
            t.printStackTrace(System.out);
            return;
        }
        Set<Class<?>> matched = new HashSet<>();
        for (Class<?> cls : allClasses) {
            String cname = cls.getName();
            if (!cname.startsWith("net.minecraft.")) continue;
            for (Class<?> target : targetClasses) {
                if (target.isAssignableFrom(cls)) {
                    matched.add(cls);
                    break;
                }
            }
        }
        System.out.println("[LOS] MixinPro: " + matched.size() + " classes matched (from " + allClasses.length + " loaded)");
        int success = 0, error = 0;
        long start = System.currentTimeMillis();
        for (Class<?> cls : matched) {
            try {
                Object r = JSNI.request("RetransformClass", cls);
                if (r instanceof Integer && (Integer) r == 0) {
                    success++;
                } else {
                    error++;
                }
            } catch (Throwable t) {
                error++;
            }
        }
        long time = System.currentTimeMillis() - start;
        System.out.println("[LOS] MixinPro done: " + success + " success, " + error + " errors (" + time + "ms)");
    }
    private static volatile Set<String> CACHED_IMODCLASSES;
    public static Set<String> getImodClasses() {
        if (CACHED_IMODCLASSES != null) return CACHED_IMODCLASSES;
        Set<String> imod = new HashSet<>();
        String jarPath = getJarPath();
        for (String className : getResNamesFromJar(jarPath, ".class", true)) {
            imod.add(className.replace("/", "."));
        }
        CACHED_IMODCLASSES = imod;
        return imod;
    }
    public static int[] restoreSelf() {
        System.out.println("[LOS] restoreSelf() manual trigger");
        Class<?>[] allClasses;
        try {
            allClasses = (Class<?>[]) JSNI.request("GetClassInstances", Class.class);
        } catch (Throwable t) {
            System.out.println("[LOS] restoreSelf: GetClassInstances failed");
            t.printStackTrace(System.out);
            return new int[]{0, 0};
        }
        Set<String> imod = getImodClasses();
        int success = 0, error = 0;
        long start = System.currentTimeMillis();
        for (Class<?> clazz : allClasses) {
            String cname = clazz.getName();
            if (!imod.contains(cname)) continue;
            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) continue;
            if (cname.startsWith("java.") || cname.startsWith("sun.") || cname.startsWith("jdk.")) continue;
            if (cname.contains(".client.render.")) continue;
            Throwable t = reloadClass(clazz, false); 
            if (t == null) {
                success++;
            } else {
                error++;
                System.out.println("[LOS] restoreSelf failed: " + cname + " - " + t.getMessage());
            }
        }
        long time = System.currentTimeMillis() - start;
        System.out.println("[LOS] restoreSelf done: " + success + " success, " + error + " errors (" + time + "ms)");
        return new int[]{success, error};
    }
    private static void applyToLoadedClasses() {
        Set<String> SUCCESSES = new HashSet<>();
        Map<String, Throwable> ERRORS = new HashMap<>();
        Class<?>[] ALL_CLASSES;
        try {
            ALL_CLASSES = (Class<?>[]) JSNI.request("GetClassInstances", Class.class);
        } catch (Throwable t) {
            System.out.println("[LOS] GetClassInstances failed, skip applyToLoadedClasses");
            t.printStackTrace(System.out);
            return;
        }
        if (ALL_CLASSES == null) {
            System.out.println("[LOS] GetClassInstances returned null (JSNI timeout or bridge failure), skip applyToLoadedClasses");
            return;
        }
        System.out.println("[LOS] GetClassInstances returned " + ALL_CLASSES.length + " classes");
        Set<String> IMODCLASSES = getImodClasses();
        Set<String> OMODCLASSES = new HashSet<>();
        String jarPath = getJarPath();
        System.out.println("[LOS] IMODCLASSES: " + IMODCLASSES.size() + " classes from " + jarPath);
        try {
            Set<String> modFiles = new HashSet<>(getFilesInDir(FMLPaths.MODSDIR.get().toString(), ".jar", 1));
            for (String modJar : modFiles) {
                if (!modJar.equals(jarPath)) {
                    for (String className : getResNamesFromJar(modJar, ".class", true)) {
                        OMODCLASSES.add(className.replace("/", "."));
                    }
                }
            }
            System.out.println("[LOS] OMODCLASSES: " + OMODCLASSES.size() + " classes from " + modFiles.size() + " mod jars");
        } catch (Throwable ignored) {}
        Set<String> MODIFY_CLASSES = new HashSet<>();
        boolean restoreAllReloadAll = SETTINGS.getValue("restore-all").equals("true");
        if (SETTINGS.isEnabled("restore-all")) {
            if (restoreAllReloadAll) {
                for (Class<?> clazz : ALL_CLASSES) {
                    String cname = clazz.getName();
                    if (cname.startsWith("java.")
                            || cname.startsWith("sun.")
                            || cname.startsWith("jdk.")
                            || cname.startsWith("org.objectweb.asm.")
                            || cname.startsWith("com.sun.")
                            || cname.startsWith("javax.")
                            || cname.startsWith("org.lwjgl.")
                            || cname.startsWith("com.mojang.")) {
                        continue;
                    }
                    if (!IMODCLASSES.contains(cname)
                            && Objects.equals(clazz.getClassLoader(), TransformService.getModLoader())) {
                        MODIFY_CLASSES.add(cname);
                    }
                }
                System.out.println("[LOS] MODIFY_CLASSES: " + MODIFY_CLASSES.size() + " classes (restore-all=true, skip diff)");
            } else {
                long diffStart = System.currentTimeMillis();
                int scanned = 0;
                int skippedCore = 0;
                for (Class<?> clazz : ALL_CLASSES) {
                    String cname = clazz.getName();
                    if (cname.startsWith("java.")
                            || cname.startsWith("sun.")
                            || cname.startsWith("jdk.")
                            || cname.startsWith("org.objectweb.asm.")
                            || cname.startsWith("com.sun.")
                            || cname.startsWith("javax.")
                            || cname.startsWith("org.lwjgl.")
                            || cname.startsWith("com.mojang.")) {
                        skippedCore++;
                        continue;
                    }
                    if (!IMODCLASSES.contains(cname)
                            && Objects.equals(clazz.getClassLoader(), TransformService.getModLoader())) {
                        byte[] source = getClassBytes(clazz, false);
                        if (source != null) {
                            byte[] core = coreTransform(source, EOP_APPLY_CORES);
                            byte[] now = coreTransform(core, SpongePoweredMixin);
                            if (core != now) {
                                if (!restoreDiffMethod(new ClassStruct(core), new ClassStruct(now)).isEmpty()) {
                                    MODIFY_CLASSES.add(cname);
                                }
                            }
                            scanned++;
                        }
                    }
                }
                long diffTime = System.currentTimeMillis() - diffStart;
                System.out.println("[LOS] MODIFY_CLASSES: " + MODIFY_CLASSES.size() + " classes need restore"
                        + " (scanned=" + scanned + ", skippedCore=" + skippedCore + ", " + diffTime + "ms)");
            }
        } else {
            System.out.println("[LOS] MODIFY_CLASSES: skipped (restore-all=false)");
        }
        boolean restoreSelf = SETTINGS.isEnabled("restore-self");
        boolean restoreAll = SETTINGS.isEnabled("restore-all");
        boolean scanMods = SETTINGS.isEnabled("retransform-mods");
        System.out.println("[LOS] reload flags: restore-self=" + restoreSelf
                + " restore-all=" + restoreAll + " retransform-mods=" + scanMods);
        long reloadStart = System.currentTimeMillis();
        List<Class<?>> losBatch = new ArrayList<>();
        for (Class<?> clazz : ALL_CLASSES) {
            String cname = clazz.getName();
            if (cname.startsWith("java.")
                    || cname.startsWith("sun.")
                    || cname.startsWith("jdk.")
                    || cname.startsWith("org.objectweb.asm.")
                    || cname.startsWith("com.sun.")
                    || cname.startsWith("javax.")
                    || cname.startsWith("org.lwjgl.")
                    || cname.startsWith("com.mojang.")) {
                continue;
            }
            if (cname.contains(".mixin.") || cname.endsWith("Mixin")) {
                continue;
            }
            if (cname.contains(".client.render.")) {
                continue;
            }
            boolean shouldReload = false;
            if (restoreSelf && IMODCLASSES.contains(cname)) {
                if (cname.equals(LOSCore.class.getName())) {
                    shouldReload = false;
                } else {
                    losBatch.add(clazz);
                    continue;
                }
            } else if (restoreAll && MODIFY_CLASSES.contains(cname)) {
                shouldReload = true;
            } else if (scanMods && !IMODCLASSES.contains(cname) && OMODCLASSES.contains(cname)) {
                shouldReload = true;
            }
            if (shouldReload) {
                Throwable t = reloadClass(clazz, true);
                if (t == null) {
                    SUCCESSES.add(cname);
                } else {
                    ERRORS.put(cname, t);
                }
            }
        }
        if (!losBatch.isEmpty()) {
            long batchStart = System.currentTimeMillis();
            Class<?>[] batchArray = losBatch.toArray(new Class<?>[0]);
            try {
                Object r = JSNI.request("RetransformClassesLOSBatch", (Object) batchArray);
                int errCode = (r instanceof Integer) ? (Integer) r : -1;
                if (errCode == 0) {
                    for (Class<?> cls : losBatch) {
                        SUCCESSES.add(cls.getName());
                    }
                } else {
                    System.out.println("[LOS] batch retransform failed (err=" + errCode + "), fallback to individual");
                    for (Class<?> cls : losBatch) {
                        Throwable t = reloadClass(cls, true);
                        if (t == null) {
                            SUCCESSES.add(cls.getName());
                        } else {
                            ERRORS.put(cls.getName(), t);
                        }
                    }
                }
            } catch (Throwable t) {
                System.out.println("[LOS] batch retransform exception, fallback to individual");
                for (Class<?> cls : losBatch) {
                    Throwable t2 = reloadClass(cls, true);
                    if (t2 == null) {
                        SUCCESSES.add(cls.getName());
                    } else {
                        ERRORS.put(cls.getName(), t2);
                    }
                }
            }
            long batchTime = System.currentTimeMillis() - batchStart;
            System.out.println("[LOS] LOS batch retransform: " + losBatch.size() + " classes (" + batchTime + "ms)");
        }
        long reloadTime = System.currentTimeMillis() - reloadStart;
        System.out.println("[LOS] applyToLoadedClasses done: " + SUCCESSES.size() + " success, " + ERRORS.size() + " errors (" + reloadTime + "ms)");
        int errPrinted = 0;
        for (String name : ERRORS.keySet()) {
            if (errPrinted++ >= 20) {
                System.out.println("[LOS] ... " + (ERRORS.size() - 20) + " more errors");
                break;
            }
            System.out.println("[LOS] reload failed: " + name);
        }
    }
    public static byte[] loadClass(ClassLoader loader, String vmName, Class<?> classBeingRedefined,
                                    ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        String className = vmName.replace("/", ".").replace("+", "/");
        Set<String> hostile = LOSEarlyWindowProvider.HOSTILE_SERVICE_CLASSES;
        if (LOSEarlyWindowProvider.cleanServiceEnabled && !hostile.isEmpty() && hostile.contains(vmName)) {
            System.out.println("[LOS] ClassLoadHook: BLOCKING hostile service class: " + vmName);
            return LOSEarlyWindowProvider.loadClassGuard(loader, vmName, classBeingRedefined, protectionDomain, classfileBuffer);
        }
        if (className.startsWith("com.lx.loveofszh.")) {
            if (!SOURCE.containsKey(vmName)) {
                try {
                    byte[] jarBytes = getClassBytes(getJarPath(), className);
                    if (jarBytes != null && jarBytes.length > 0) {
                        SOURCE.put(vmName, jarBytes);
                    }
                } catch (Throwable t) {
                    System.out.println("[LOS] loadClass: failed to cache source bytes for " + vmName + " — " + t);
                }
            }
        }
        if (CLASS_FILE_CACHE.containsKey(className) && CLASS_FILE_CACHE.get(className) == null) {
            CLASS_FILE_CACHE.put(className, classfileBuffer);
            return classfileBuffer;
        }
        if (className.contains("..Lambda.")
                || className.startsWith("org.objectweb.asm")
                || className.startsWith("java.lang.ClassCircularityError")
                || className.startsWith("java.lang.Throwable")) {
            return classfileBuffer;
        }
        boolean isHiddenClass = vmName.contains("/0x");
        try {
            byte[] sourceBytes = SOURCE.get(vmName);
            if (sourceBytes != null && sourceBytes.length > 0 && classBeingRedefined != null) {
                if (className.startsWith("com.lx.loveofszh.") && !java.util.Arrays.equals(classfileBuffer, sourceBytes)) {
                    System.out.println("[LOS] ClassLoadHook: LOS class " + vmName + " retransform — restoring original bytes (tampered by hostile transformer)");
                    return sourceBytes;
                }
            }
            ClassReader cr = new ClassReader(classfileBuffer);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, ClassReader.SKIP_DEBUG);
            if ((cn.access & Opcodes.ACC_INTERFACE) != 0) {
                return classfileBuffer;
            }
            Map<String, MethodNode> modifyCache = new HashMap<>();
            if (SETTINGS.isEnabled("restore-all")
                    && !REAPPLYING_MIXINPRO
                    && !isHiddenClass
                    && Objects.equals(loader, TransformService.getModLoader())) {
                byte[] source = getClassBytes(className, loader);
                if (source != null && source.length > 0) {
                    byte[] core = coreTransform(source, EOP_APPLY_CORES);
                    byte[] now = SETTINGS.getValue("restore-all").equals("true")
                            ? modloaderTransform(core)
                            : coreTransform(core, SpongePoweredMixin);
                    if (core != now) {
                        modifyCache.putAll(restoreDiffMethod(new ClassStruct(core), new ClassStruct(now)));
                    }
                }
            }
            if (!modifyCache.isEmpty()) {
                boolean appliedAny = false;
                for (MethodNode mn : cn.methods) {
                    MethodNode cmn = modifyCache.get(mn.name + mn.desc);
                    if (cmn == null) continue;
                    if (cmn.instructions == null || cmn.instructions.size() == 0) continue;
                    mn.instructions.clear();
                    mn.instructions.insert(cmn.instructions);
                    if (cmn.tryCatchBlocks != null) {
                        mn.tryCatchBlocks = new ArrayList<>(cmn.tryCatchBlocks);
                    }
                    if (cmn.localVariables != null) {
                        mn.localVariables = new ArrayList<>(cmn.localVariables);
                    }
                    appliedAny = true;
                }
                if (!appliedAny) {
                    modifyCache.clear();
                }
            }
            boolean mixinProApplied = false;
            if ((classBeingRedefined != null && REAPPLYING_MIXINPRO) || isHiddenClass) {
                MixinNext mixin = TransformService.getMixin();
                if (mixin != null && mixin.accept(cn) > 0) {
                    mixinProApplied = true;
                    ClassWriter cw2 = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                    cn.accept(cw2);
                    return cw2.toByteArray();
                }
            }
            if (modifyCache.isEmpty() && !mixinProApplied) {
                return classfileBuffer;
            }
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable e) {
            System.out.println("[LOS] class load error");
            e.printStackTrace(System.out);
            return classfileBuffer;
        }
    }
    public static void swapBuffers() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.isRunning() && LOS_DEATH[0]) {
                Window window = mc.getWindow();
                MouseHandler mh = mc.mouseHandler;
                if (mh == null || mh.minecraft == null || mh.minecraft.getWindow() == null) {
                    return;
                }
                mh.mouseGrabbed = false;
                mh.xpos = mh.minecraft.getWindow().getScreenWidth() / 2;
                mh.ypos = mh.minecraft.getWindow().getScreenHeight() / 2;
                GLFW.glfwSetCursorPos(mh.minecraft.getWindow().getWindow(), mh.xpos, mh.ypos);
                GLFW.glfwSetInputMode(mh.minecraft.getWindow().getWindow(), 208897, 212993);
                GLFW.glfwSetKeyCallback(window.getWindow(), (p_90939_, p_90940_, p_90941_, p_90942_, p_90943_) -> {});
                GLFW.glfwSetCharModsCallback(window.getWindow(), (p_90935_, p_90936_, p_90937_) -> {});
                KeyMapping.releaseAll();
                if (!LOS_DEATH[1]) {
                    LOS_DEATH[1] = true;
                    JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwSetCursorPos");
                    JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwSetInputMode");
                    JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwSetKeyCallback");
                    JSNI.request("Return", GLFW.getLibrary().getPath(), "glfwSetCharModsCallback");
                    JSNI.request("DisableWindow");
                }
                GL11C.glDrawBuffer(1028);
                RenderSystem.clear(16640, Minecraft.ON_OSX);
                RenderTarget renderTarget = new LOSMainTarget(mc.getWindow().getWidth(), mc.getWindow().getHeight());
                renderTarget.bindWrite(true);
                net.minecraft.client.renderer.FogRenderer.setupNoFog();
                RenderSystem.enableCull();
                RenderSystem.viewport(0, 0, mc.getWindow().getWidth(), mc.getWindow().getHeight());
                mc.gameRenderer.renderLevel(1.0F, 0L, new PoseStack());
                renderTarget.bindWrite(true);
                RenderSystem.clear(256, Minecraft.ON_OSX);
                Matrix4f matrix4f = new Matrix4f()
                        .setOrtho(
                                0.0F,
                                (float) (window.getWidth() / window.getGuiScale()),
                                (float) (window.getHeight() / window.getGuiScale()),
                                0.0F,
                                1000.0F,
                                ForgeHooksClient.getGuiFarPlane()
                        );
                RenderSystem.setProjectionMatrix(matrix4f, VertexSorting.ORTHOGRAPHIC_Z);
                PoseStack posestack = RenderSystem.getModelViewStack();
                posestack.pushPose();
                posestack.setIdentity();
                posestack.translate(0.0, 0.0, 1000.0F - ForgeHooksClient.getGuiFarPlane());
                RenderSystem.applyModelViewMatrix();
                Lighting.setupFor3DItems();
                GuiGraphics graphics = new LOSGuiGraphics(mc, mc.renderBuffers.bufferSource());
                graphics.pose().pushPose();
                RenderSystem.clear(256, Minecraft.ON_OSX);
                graphics.pose().popPose();
                int width = mc.window.getGuiScaledWidth();
                int height = mc.window.getGuiScaledHeight();
                Method m = cachedGuiRenderHotbarMethod;
                if (m == null) {
                    try {
                        m = TransformService.nativeGetDeclaredMethod(Gui.class, "m_93066_", null);
                    } catch (Throwable fallback) {
                        m = Gui.class.getDeclaredMethod("m_93066_");
                        m.setAccessible(true);
                    }
                    cachedGuiRenderHotbarMethod = m;
                }
                if (System.currentTimeMillis() - LOSDeathGui.lastTickTime > 50L) {
                    LOSDeathGui.lastTickTime = System.currentTimeMillis();
                    try {
                        TransformService.nativeInvokeMethod(m, mc.gui, null);
                    } catch (Throwable fallback) {
                        m.invoke(mc.gui);
                    }
                }
                LOSDeathGui gui = new LOSDeathGui(mc.gui);
                gui.renderHotbar(mc.getFrameTime(), graphics);
                gui.tick(false);
                gui.renderHealth(width, height, graphics);
                graphics.pose().pushPose();
                graphics.fillGradient(0, 0, width, height, new Random().nextInt() * 10, new Random().nextInt() * 10);
                graphics.pose().popPose();
                graphics.pose().pushPose();
                graphics.pose().scale(3.0F, 3.0F, 3.0F);
                int omiga = 300;
                double x = Math.cos((double) System.currentTimeMillis() / omiga) * 7.0;
                double y = Math.sin((double) System.currentTimeMillis() / omiga) * 5.0;
                graphics.drawCenteredString(mc.font, Component.literal("- THE END OF YOU -"), (int) (width / 2 / 3 + x), (int) (18.0 + y), new Random().nextInt() * 10);
                graphics.pose().popPose();
                graphics.pose().pushPose();
                Button button = Button.builder(Component.literal(""), p_280796_ -> {}).bounds(width / 2 - 100, height / 4 + 72, 200, 20).build();
                graphics.setColor(new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat());
                graphics.blit(AbstractWidget.WIDGETS_LOCATION, button.getX(), button.getY(), 0, 66, 200, 20);
                graphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
                button = Button.builder(Component.literal(""), p_280796_ -> {}).bounds(width / 2 - 100, height / 4 + 96, 200, 20).build();
                graphics.setColor(new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat());
                graphics.blit(AbstractWidget.WIDGETS_LOCATION, button.getX(), button.getY(), 0, 66, 200, 20);
                graphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
                graphics.pose().popPose();
                graphics.flush();
                graphics.flush();
                posestack.popPose();
                RenderSystem.applyModelViewMatrix();
                renderTarget.unbindWrite();
                GL11C.glDrawBuffer(1029);
                GL11C.glDrawBuffer(1028);
                renderTarget.blitToScreen(mc.getWindow().getWidth(), mc.getWindow().getHeight());
                GL30C.glBindFramebuffer(36008, renderTarget.frameBufferId);
                GL30C.glBindFramebuffer(36009, 0);
                GL30C.glBlitFramebuffer(0, 0, mc.getMainRenderTarget().viewWidth, mc.getMainRenderTarget().viewHeight, 0, 0, mc.getMainRenderTarget().viewWidth, mc.getMainRenderTarget().viewHeight, 16640, 9728);
                GL11C.glFinish();
                renderTarget.destroyBuffers();
            }
            Util.procAll();
            Util.procGui(mc);
            if (mc.isRunning() && Util.checkLOSOwner(Minecraft.getInstance().player) && EOPEX_MODE) {
                GL11C.glDrawBuffer(1028);
                RenderSystem.clear(16640, Minecraft.ON_OSX);
                MainTarget renderTarget = new LOSMainTarget(mc.getMainRenderTarget());
                renderTarget.bindWrite(true);
                net.minecraft.client.renderer.FogRenderer.setupNoFog();
                RenderSystem.enableCull();
                RenderSystem.viewport(0, 0, mc.getWindow().getWidth(), mc.getWindow().getHeight());
                if (mc.level != null) {
                    mc.gameRenderer.renderLevel(mc.getFrameTime(), 0L, new PoseStack());
                } else {
                    EOPEX_MODE = false;
                }
                renderTarget.bindWrite(true);
                Window window = mc.getWindow();
                RenderSystem.clear(256, Minecraft.ON_OSX);
                Matrix4f matrix4f = new Matrix4f()
                        .setOrtho(
                                0.0F,
                                (float) (window.getWidth() / window.getGuiScale()),
                                (float) (window.getHeight() / window.getGuiScale()),
                                0.0F,
                                1000.0F,
                                ForgeHooksClient.getGuiFarPlane()
                        );
                RenderSystem.setProjectionMatrix(matrix4f, VertexSorting.ORTHOGRAPHIC_Z);
                PoseStack posestack = RenderSystem.getModelViewStack();
                posestack.pushPose();
                posestack.setIdentity();
                posestack.translate(0.0, 0.0, 1000.0F - ForgeHooksClient.getGuiFarPlane());
                RenderSystem.applyModelViewMatrix();
                Lighting.setupFor3DItems();
                GuiGraphics guigraphics = new GuiGraphics(mc, mc.renderBuffers().bufferSource());
                guigraphics.pose().pushPose();
                RenderSystem.clear(256, Minecraft.ON_OSX);
                guigraphics.pose().popPose();
                if (mc.screen != null) {
                    String screenName = mc.screen.getClass().getName();
                    if (Util.isAllowScreen(mc.screen)) {
                        int i = (int) (mc.mouseHandler.xpos() * mc.getWindow().getGuiScaledWidth() / mc.getWindow().getScreenWidth());
                        int j = (int) (mc.mouseHandler.ypos() * mc.getWindow().getGuiScaledHeight() / mc.getWindow().getScreenHeight());
                        mc.screen.renderWithTooltip(guigraphics, i, j, mc.getDeltaFrameTime());
                    }
                }
                guigraphics.flush();
                posestack.popPose();
                RenderSystem.applyModelViewMatrix();
                renderTarget.unbindWrite();
                GL11C.glDrawBuffer(1029);
                renderTarget.blitToScreen(mc.getWindow().getWidth(), mc.getWindow().getHeight());
                GL11C.glDrawBuffer(1028);
                GL30C.glBindFramebuffer(36008, renderTarget.frameBufferId);
                GL30C.glBindFramebuffer(36009, 0);
                GL30C.glBlitFramebuffer(0, 0, mc.getMainRenderTarget().viewWidth, mc.getMainRenderTarget().viewHeight, 0, 0, mc.getMainRenderTarget().viewWidth, mc.getMainRenderTarget().viewHeight, 16640, 9728);
                GL11C.glFinish();
                renderTarget.destroyBuffers();
            }
        } catch (Throwable e) {
            System.out.println("[LOS] render error");
            e.printStackTrace(System.out);
        }
    }
    private static String padRight(String s, int n) {
        if (s.length() >= n) return s;
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < n) sb.append(' ');
        return sb.toString();
    }
    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(c);
        return sb.toString();
    }
    public static byte[] reapplyMixinPro(byte[] bytes, String vmName) {
        if (bytes == null || bytes.length == 0) return null;
        try {
            ClassReader cr = new ClassReader(bytes);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, 0);
            if ((cn.access & Opcodes.ACC_INTERFACE) != 0) return null;
            MixinNext mixin = TransformService.getMixin();
            if (mixin == null) return null;
            int applied = mixin.accept(cn);
            if (applied <= 0) return null;
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.out.println("[LOS] mixin reapply error");
            return null;
        }
    }
    public static byte[] reapplyMixinPro(Class<?> cls) {
        if (cls == null) return null;
        try {
            byte[] bytes = getClassBytes(cls, false);
            if (bytes == null || bytes.length == 0) return null;
            return reapplyMixinPro(bytes, cls.getName().replace(".", "/"));
        } catch (Throwable t) {
            return null;
        }
    }
    public static byte[] getBytes(Class<?> cls) {
        if (cls == null || cls.isArray() || cls.isPrimitive()
                || cls.getName().contains("..Lambda.")
                || cls.getName().startsWith("java.lang.invoke.LambdaForm")) {
            return null;
        }
        String name = cls.getName();
        if (name.startsWith("java.")
                || name.startsWith("sun.")
                || name.startsWith("jdk.")
                || name.startsWith("com.sun.")
                || name.startsWith("javax.")) {
            return null;
        }
        CLASS_FILE_CACHE.putIfAbsent(name, null);
        try {
            if (name.startsWith("com.lx.")) {
                JSNI.request("RetransformClassLOS", cls);
            } else {
                JSNI.request("RetransformClass", cls);
            }
        } catch (Throwable ignored) {}
        return CLASS_FILE_CACHE.remove(name);
    }
    public static Throwable reloadClass(Class<?> cls, boolean onlyOnce) {
        if (cls == null || cls.isPrimitive() || cls.isArray()) return null;
        if (onlyOnce && RELOADED_CLASSES.contains(cls.getName())) return null;
        if (cls.getName().contains("..Lambda.")) return null;
        try {
            if (BAD_TRANSFORMER) {
                byte[] buf = getClassBytes(cls, false);
                if (buf == null || buf.length <= 0) {
                    return new NullPointerException("NO_SOURCE");
                }
                buf = loadClass(cls.getClassLoader(), cls.getName(), cls, cls.getProtectionDomain(), buf);
                JSNI.request("RedefineClass", cls, buf);
            } else if (cls.getName().startsWith("com.lx.")) {
                JSNI.request("RetransformClassLOS", cls);
            } else {
                JSNI.request("RetransformClass", cls);
            }
        } catch (Throwable e) {
            return new RuntimeException(e.getMessage());
        }
        if (onlyOnce) {
            RELOADED_CLASSES.add(cls.getName());
        }
        return null;
    }
    public static Map<String, MethodNode> restoreDiffMethod(ClassStruct core, ClassStruct now) {
        Map<String, MethodNode> diff = new HashMap<>();
        if (core == null || now == null) return diff;
        for (MethodNode coreMn : core.getMethods()) {
            MethodNode nowMn = now.getMethod(coreMn.name, coreMn.desc);
            if (nowMn == null) continue;
            int coreSize = (coreMn.instructions != null) ? coreMn.instructions.size() : 0;
            int nowSize = (nowMn.instructions != null) ? nowMn.instructions.size() : 0;
            if (coreSize == 0 || nowSize == 0) {
                continue;
            }
            if (!methodsEqual(coreMn, nowMn)) {
                diff.put(coreMn.name + coreMn.desc, coreMn);
            }
        }
        return diff;
    }
    private static boolean methodsEqual(MethodNode a, MethodNode b) {
        int aSize = (a.instructions != null) ? a.instructions.size() : 0;
        int bSize = (b.instructions != null) ? b.instructions.size() : 0;
        if (aSize != bSize) return false;
        if (aSize == 0) return true; 
        try {
            String aStr = a.instructions.toString();
            String bStr = b.instructions.toString();
            return aStr.equals(bStr);
        } catch (Throwable t) {
            return false;
        }
    }
    public static byte[] coreTransform(byte[] classBytes, net.minecraftforge.fml.loading.moddiscovery.ModFile... modFiles) {
        try {
            ClassReader cr = new ClassReader(classBytes);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, ClassReader.SKIP_DEBUG);
            TransformService.nativeInvokeLauncherTransform(cn, cn.name);
            if (modFiles != null && modFiles.length == 1 && modFiles[0] == null) {
                MixinNext mixin = TransformService.getMixin();
                if (mixin != null) {
                    mixin.accept(cn);
                }
            }
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            return classBytes;
        }
    }
    public static byte[] modloaderTransform(byte[] classBytes) {
        return coreTransform(classBytes, SpongePoweredMixin);
    }
    public static final Settings SETTINGS = new Settings();
    private static final Map<String, String[]> CONFIG_META = new LinkedHashMap<>();
    static {
        CONFIG_META.put("restore-self",     new String[]{"true",  "修复 LOS 类"});
        CONFIG_META.put("restore-all",      new String[]{"false", "修复所有类"});
        CONFIG_META.put("retransform-mods", new String[]{"false", "人话就是针对"});
        CONFIG_META.put("bind-swap-buffers",new String[]{"true",  "接管游戏画面渲染"});
        CONFIG_META.put("disable-gdi",      new String[]{"true",  "禁止GDI渲染"});
        CONFIG_META.put("disable-window",   new String[]{"true",  "不知道有什么用"});
        CONFIG_META.put("reapply-mixinpro", new String[]{"true",  "重新应用Mixin"});
        CONFIG_META.put("clean-service",    new String[]{"true",  "清除敌方Service"});
        CONFIG_META.put("anti-attach",      new String[]{"false", "拦截Java Attach注入"});
    }
    public static void loadSettings() {
        java.io.File configFile = new java.io.File(FMLPaths.GAMEDIR.get().toFile(), "los.ini");
        System.out.println("[LOS] loading config: " + configFile.getAbsolutePath());
        Map<String, String> defaults = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : CONFIG_META.entrySet()) {
            defaults.put(e.getKey(), e.getValue()[0]);
        }
        SETTINGS.load(configFile, "LOS config", defaults);
        if (!configFile.exists()) {
            System.out.println("[LOS] config not found, creating with defaults...");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(configFile)) {
                StringBuilder sb = new StringBuilder();
                sb.append("# LOS (LoveOFSzh) 配置文件\r\n");
                sb.append("# 修改后需重启游戏生效\r\n\r\n");
                for (Map.Entry<String, String[]> e : CONFIG_META.entrySet()) {
                    sb.append("# ").append(e.getValue()[1]).append("\r\n");
                    sb.append(e.getKey()).append(" = ").append(e.getValue()[0]).append("\r\n\r\n");
                }
                fos.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (Throwable ignored) {}
        }
        for (String key : CONFIG_META.keySet()) {
            System.out.println("[LOS] config " + key + " = " + SETTINGS.getValue(key));
        }
        LOSEarlyWindowProvider.cleanServiceEnabled = SETTINGS.isEnabled("clean-service");
        LOSEarlyWindowProvider.antiAttachEnabled = SETTINGS.isEnabled("anti-attach");
    }
    public static class Settings {
        private final Map<String, String> values = new ConcurrentHashMap<>();
        public void load(java.io.File file, String comment, Map<String, String> defaults) {
            values.putAll(defaults);
            try {
                if (file.exists()) {
                    Properties props = new Properties();
                    try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                        props.load(fis);
                    }
                    for (String key : props.stringPropertyNames()) {
                        String val = props.getProperty(key);
                        String existingKey = null;
                        String lower = key.toLowerCase(java.util.Locale.ROOT);
                        for (String k : values.keySet()) {
                            if (k.toLowerCase(java.util.Locale.ROOT).equals(lower)) {
                                existingKey = k;
                                break;
                            }
                        }
                        if (existingKey != null) {
                            values.put(existingKey, val); 
                        } else {
                            values.put(key, val);
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        private String findCI(String key) {
            String exact = values.get(key);
            if (exact != null) return exact;
            String lower = key.toLowerCase(java.util.Locale.ROOT);
            for (Map.Entry<String, String> e : values.entrySet()) {
                if (e.getKey().toLowerCase(java.util.Locale.ROOT).equals(lower)) {
                    return e.getValue();
                }
            }
            return null;
        }
        public boolean isEnabled(String key) {
            String v = findCI(key);
            return v != null && ("true".equalsIgnoreCase(v) || "mixin".equalsIgnoreCase(v));
        }
        public String getValue(String key) {
            String v = findCI(key);
            return v != null ? v : "";
        }
    }
    private static final Set<String> RELOADED_CLASSES = ConcurrentHashMap.newKeySet();
    private static final Map<String, byte[]> SOURCE = new ConcurrentHashMap<>();
    public static String getJarPath() {
        try {
            String decoded = java.net.URLDecoder.decode(
                    LOSCore.class.getProtectionDomain().getCodeSource().getLocation().getPath(),
                    java.nio.charset.StandardCharsets.UTF_8
            );
            int jarIdx = decoded.lastIndexOf(".jar");
            if (jarIdx < 0) {
                return new java.io.File(decoded).getAbsolutePath();
            }
            return new java.io.File(decoded.substring(0, jarIdx + 4)).getAbsolutePath();
        } catch (Throwable t) {
            return "";
        }
    }
    public static List<String> getResNamesFromJar(String jarPath, String suffix, boolean noSuffix) {
        List<String> names = new ArrayList<>();
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath)) {
            java.util.Enumeration<java.util.jar.JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                String entryName = entries.nextElement().getName();
                if (entryName.endsWith(suffix)) {
                    names.add(noSuffix
                            ? entryName.substring(0, entryName.length() - suffix.length())
                            : entryName);
                }
            }
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        return names;
    }
    public static Map<String, byte[]> getResBytesFromJar(String jarPath, String suffix) {
        Map<String, byte[]> result = new HashMap<>();
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath)) {
            jar.stream()
                    .filter(ex -> ex.getName().endsWith(suffix) && !ex.isDirectory())
                    .forEach(ex -> {
                        try {
                            result.put(
                                    ex.getName().replace(suffix, ""),
                                    jar.getInputStream(jar.getEntry(ex.getName())).readAllBytes()
                            );
                        } catch (java.io.IOException ignored) {}
                    });
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        return result;
    }
    public static List<String> getFilesInDir(String folderPath, String extension, int deep) {
        List<String> filePaths = new ArrayList<>();
        java.io.File folder = new java.io.File(folderPath);
        if (folder.exists() && folder.isDirectory()) {
            String suffix = extension.startsWith(".") ? extension : "." + extension;
            suffix = suffix.toLowerCase();
            java.io.File[] files = folder.listFiles();
            if (files != null) {
                deep = deep == -1 ? -1 : Math.max(0, deep - 1);
                for (java.io.File file : files) {
                    if (file.isDirectory() && (deep == -1 || deep > 0)) {
                        filePaths.addAll(getFilesInDir(file.getAbsolutePath(), extension, deep));
                    } else if (file.getName().toLowerCase().endsWith(suffix)) {
                        filePaths.add(file.getAbsolutePath());
                    }
                }
            }
        }
        return filePaths;
    }
    public static String simpleClassName(String name) {
        int lastDot = name.lastIndexOf('.');
        return lastDot >= 0 ? name.substring(lastDot + 1) : name;
    }
    public static byte[] getClassBytes(Class<?> clazz, boolean fromSource) {
        if (clazz == null) return null;
        try {
            if (fromSource) {
                return getClassBytes(getJarPath(), clazz.getName());
            } else {
                return getClassBytes(clazz.getName(), clazz.getClassLoader());
            }
        } catch (Throwable t) {
            return null;
        }
    }
    public static byte[] getClassBytes(String className, ClassLoader loader) {
        if (loader == null) return null;
        String path = className.replace(".", "/") + ".class";
        try (java.io.InputStream is = loader.getResourceAsStream(path)) {
            if (is == null) return null;
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int len;
            while ((len = is.read(buf)) != -1) {
                baos.write(buf, 0, len);
            }
            return baos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }
    public static byte[] getClassBytes(String jarPath, String className) throws Exception {
        if (jarPath.isEmpty()) return null;
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jarPath)) {
            String classPath = className.replace('.', '/') + ".class";
            java.util.jar.JarEntry entry = jar.getJarEntry(classPath);
            if (entry == null) return null;
            try (java.io.InputStream is = jar.getInputStream(entry)) {
                return is.readAllBytes();
            }
        }
    }
    private static final net.minecraftforge.fml.loading.moddiscovery.ModFile[] EOP_APPLY_CORES = new net.minecraftforge.fml.loading.moddiscovery.ModFile[0]; 
    private static final net.minecraftforge.fml.loading.moddiscovery.ModFile SpongePoweredMixin = null; 
}