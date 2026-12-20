package com.lx.loveofszh.core;

import com.lx.loveofszh.bytecode.ClassBytes;
import com.lx.loveofszh.bytecode.ClassStruct;
import com.lx.loveofszh.bytecode.EnemyCheckInjector;
import com.lx.loveofszh.bytecode.MixinNext;
import com.lx.loveofszh.client.LOSClient;
import com.lx.loveofszh.client.render.LOSDeathGui;
import com.lx.loveofszh.client.render.LOSGuiGraphics;
import com.lx.loveofszh.client.render.LOSMainTarget;
import com.lx.loveofszh.jni.JSNI;
import com.lx.loveofszh.jni.LOSNative;
import com.lx.loveofszh.jni.NativeUnsafe;
import com.lx.loveofszh.service.*;
import com.lx.loveofszh.util.EntityUtil;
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


public class LOSCore {


    public static final Map<String, byte[]> CLASS_FILE_CACHE = new HashMap<>();
    public static volatile boolean EOPEX_MODE = false;
    public static final boolean[] LOS_DEATH = new boolean[2];
    public static volatile boolean REAPPLYING_MIXINPRO = false;


    private static volatile boolean STARTUP_REWRITES_SCHEDULED = false;
    private static volatile boolean STARTUP_REWRITES_STARTED = false;


    private static final Map<String, byte[]> SOURCE = new HashMap<>();


    public static final String AMH_READY_PROP = "LOS_AMH_READY";


    static final net.minecraftforge.fml.loading.moddiscovery.ModFile[] EOP_APPLY_CORES = new net.minecraftforge.fml.loading.moddiscovery.ModFile[0];
    static final net.minecraftforge.fml.loading.moddiscovery.ModFile SpongePoweredMixin = null;


    public static void init() throws Throwable {
        verbose("init() start");


        try {
            NativeUnsafe.init();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSCore.init", ignored);
        }


        System.out.println("[LOS] registering ClassLoadHook...");
        if (!EnemyPurge.classLoadGuardInstalled) {
            JSNI.request("ClassLoadHook", LOSCore.class, "loadClass");
        } else {
            System.out.println("[LOS] ClassLoadHook already installed by early guard");
        }


        if (LOSConfig.isEnabled("asm-guard")) {
            try {
                EnemyCheckInjector.installAsmGuard();
            } catch (Throwable t) {
                System.out.println("[LOS] ASM guard install failed: " + t);
            }
        }


        boolean badTransformer = ClassBytes.getBytes(LOSCore.class) == null;
        System.out.println("[LOS] BAD_TRANSFORMER=" + badTransformer);

        if (!TransformService.isConfigHandled("disable-gdi") && TransformService.getConfig("disable-gdi")) {
            System.out.println("[LOS] disabling GDI functions (JSNI fallback)...");
            JSNI.request("ReturnLibAll", "Msimg32.dll");
            JSNI.request("Return", "Gdi32.dll", "StretchBlt");
            JSNI.request("Return", "Gdi32.dll", "SetPixel");

            try {
                LOSNative.setGdiGuard(true);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("LOSCore.init", ignored);
            }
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


        try {
            EnemyPurge.attackJvmti();
            System.out.println("[LOS] attack-jvmti: " + (LOSEarlyWindowProvider.attackJvmtiEnabled ? "enabled" : "disabled"));
        } catch (Throwable t) {
            System.out.println("[LOS] attack-jvmti init failed");
            t.printStackTrace(System.out);
        }


        LOSBootstrap.scanModsForEnemyPrefixes();
        try {


            boolean antiInject = LOSConfig.isEnabled("anti-inject");
            boolean antiReflect = antiInject && LOSConfig.isEnabled("anti-reflect");
            boolean antiUnsafe = antiInject && LOSConfig.isEnabled("anti-unsafe");
            boolean antiMethodHandle = antiInject && LOSConfig.isEnabled("anti-methodhandle");
            boolean antiExec = LOSConfig.isEnabled("anti-exec");
            JSNI.request("SetAntiReflect", antiReflect);
            JSNI.request("SetAntiUnsafe", antiUnsafe);

            JSNI.request("SetAntiExec", antiExec);


            if (antiMethodHandle) {
                try {
                    boolean ok = AntiInjector.enableAntiMethodHandleJava();
                    System.out.println("[LOS] anti-methodhandle: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-methodhandle enable failed: " + t);
                }
            } else {
                System.out.println("[LOS] anti-methodhandle: disabled");
            }


            if (antiReflect) {
                try {
                    boolean ok = AntiInjector.enableAntiReflectJava();
                    System.out.println("[LOS] anti-reflect-java: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-reflect-java enable failed: " + t);
                }
            }


            if (antiUnsafe) {
                try {
                    boolean ok = AntiInjector.enableAntiUnsafeJava();
                    System.out.println("[LOS] anti-unsafe-java: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-unsafe-java enable failed: " + t);
                }
            }

            if (antiExec) {
                try {
                    boolean ok = AntiInjector.enableAntiExecJava();
                    System.out.println("[LOS] anti-exec-java: " + (ok ? "enabled" : "enable failed"));
                } catch (Throwable t) {
                    System.out.println("[LOS] anti-exec-java enable failed: " + t);
                }
            }
            System.out.println("[LOS] anti-reflect: " + (antiReflect ? "enabled" : "disabled")
                    + ", anti-unsafe: " + (antiUnsafe ? "enabled" : "disabled")
                    + ", anti-exec: " + (antiExec ? "enabled" : "disabled"));
        } catch (Throwable t) {
            System.out.println("[LOS] anti-reflect/anti-unsafe/anti-methodhandle/anti-exec init failed");
            t.printStackTrace(System.out);
        }

        if (TransformService.getConfig("bind-swap-buffers")) {
            System.out.println("[LOS] binding swapBuffers...");
            JSNI.request("BindSwapBuffers", LOSCore.class, "swapBuffers");
        }


        System.out.println("[LOS] startup redefine skipped: deferred until FMLCommonSetupEvent");


        try {
            RegistryGuard.protectItemRegistry();
        } catch (Throwable t) {
            System.out.println("[LOS] protectItemRegistry failed");
            t.printStackTrace(System.out);
        }

        System.out.println("[LOS] initialized");
    }


    public static byte[] loadClass(ClassLoader loader, String vmName, Class<?> classBeingRedefined,
                                   ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        String className = vmName.replace("/", ".").replace("+", "/");

        Set<String> hostile = LosBlacklist.HOSTILE_SERVICE_CLASSES;
        if (LOSEarlyWindowProvider.cleanServiceEnabled && !hostile.isEmpty() && hostile.contains(vmName)) {
            System.out.println("[LOS] ClassLoadHook: BLOCKING hostile service class: " + vmName);
            return LOSEarlyWindowProvider.loadClassGuard(vmName, classBeingRedefined, protectionDomain, classfileBuffer);
        }

        if (className.startsWith("com.lx.loveofszh.")) {
            if (!SOURCE.containsKey(vmName)) {
                try {
                    byte[] jarBytes = getClassBytes(getJarPath(), className);
                    if (jarBytes != null && jarBytes.length > 0) {
                        SOURCE.put(vmName, jarBytes);
                    }
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("LOSCore.loadSettings", ignored);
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
            if (sourceBytes != null && sourceBytes.length > 0 && classBeingRedefined != null
                    && className.startsWith("com.lx.loveofszh.") && !java.util.Arrays.equals(classfileBuffer, sourceBytes)) {
                return sourceBytes;
            }

            ClassReader cr = new ClassReader(classfileBuffer);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, ClassReader.SKIP_DEBUG);


            if ((cn.access & Opcodes.ACC_INTERFACE) != 0) {
                return classfileBuffer;
            }


            Map<String, MethodNode> modifyCache = new HashMap<>();
            if (LOSConfig.isEnabled("restore-all")
                    && !REAPPLYING_MIXINPRO
                    && !isHiddenClass
                    && Objects.equals(loader, TransformService.getModLoader())) {
                byte[] source = getClassBytes(className, loader);
                if (source != null && source.length > 0) {
                    byte[] core = coreTransform(source, EOP_APPLY_CORES);

                    byte[] now = LOSConfig.get("restore-all").equals("true")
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

                boolean losOwned = isLosOwnedClass(classBeingRedefined)
                        || isLosOwnedInternalName(cn.name);
                if (!losOwned && mixin != null && mixin.accept(cn) > 0) {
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
                mh.mouseGrabbed = false;
                mh.xpos = mh.minecraft.getWindow().getScreenWidth() / 2;
                mh.ypos = mh.minecraft.getWindow().getScreenHeight() / 2;
                GLFW.glfwSetCursorPos(mh.minecraft.getWindow().getWindow(), mh.xpos, mh.ypos);
                GLFW.glfwSetInputMode(mh.minecraft.getWindow().getWindow(), 208897, 212993);
                GLFW.glfwSetKeyCallback(window.getWindow(), (p_90939_, p_90940_, p_90941_, p_90942_, p_90943_) -> {
                });
                GLFW.glfwSetCharModsCallback(window.getWindow(), (p_90935_, p_90936_, p_90937_) -> {
                });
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
                Method m = Gui.class.getDeclaredMethod("m_93066_");
                if (System.currentTimeMillis() - LOSDeathGui.lastTickTime > 50L) {
                    LOSDeathGui.lastTickTime = System.currentTimeMillis();
                    m.setAccessible(true);
                    m.invoke(mc.gui);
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
                Button button = Button.builder(Component.literal(""), p_280796_ -> {
                }).bounds(width / 2 - 100, height / 4 + 72, 200, 20).build();
                graphics.setColor(new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat(), new Random().nextFloat());
                graphics.blit(AbstractWidget.WIDGETS_LOCATION, button.getX(), button.getY(), 0, 66, 200, 20);
                graphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
                button = Button.builder(Component.literal(""), p_280796_ -> {
                }).bounds(width / 2 - 100, height / 4 + 96, 200, 20).build();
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

            EntityUtil.procAll();
            LOSClient.procGui(mc);

            if (mc.isRunning() && EntityUtil.checkLOSOwner(Minecraft.getInstance().player) && EOPEX_MODE) {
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
                    if (LOSClient.isAllowScreen(mc.screen)) {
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
            LOSTrace.swallowed("LOSCore.methodsEqual", t);
            return false;
        }
    }


    public static byte[] coreTransform(byte[] classBytes, net.minecraftforge.fml.loading.moddiscovery.ModFile... modFiles) {
        try {
            ClassReader cr = new ClassReader(classBytes);
            ClassNode cn = new ClassNode(Opcodes.ASM9);
            cr.accept(cn, ClassReader.SKIP_DEBUG);

            Field instField = Class.forName("cpw.mods.modlauncher.Launcher").getDeclaredField("INSTANCE");
            instField.setAccessible(true);
            Object launcher = instField.get(null);
            if (launcher != null) {
                Method getTransformStore = launcher.getClass().getMethod("getTransformStore");
                Object transformStore = getTransformStore.invoke(launcher);
                if (transformStore != null) {
                    org.objectweb.asm.Type classType = org.objectweb.asm.Type.getObjectType(cn.name);
                    Method transform = transformStore.getClass().getMethod("transform", ClassNode.class, org.objectweb.asm.Type.class);
                    transform.invoke(transformStore, cn, classType);
                }
            }

            if (modFiles != null && modFiles.length == 1 && modFiles[0] == null) {
                MixinNext mixin = TransformService.getMixin();

                if (mixin != null && !isLosOwnedInternalName(cn.name)) {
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


    static boolean isLosOwnedClass(Class<?> cls) {
        if (cls == null) return false;
        String name = cls.getName();
        return name.startsWith("com.lx.")
                || cls == com.lx.loveofszh.entity.LxEntity.class
                || cls == com.lx.loveofszh.entity.nineonewither.NinetyOneWither.class;
    }


    private static boolean isLosOwnedInternalName(String internalName) {
        return internalName != null
                && (internalName.startsWith("com/lx/loveofszh/")
                || internalName.startsWith("com/lx/obf/")
                || internalName.startsWith("com.lx.loveofszh.")
                || internalName.startsWith("com.lx.obf."));
    }


    public static void scheduleStartupRewrites() {
        if (STARTUP_REWRITES_SCHEDULED) return;
        synchronized (LOSCore.class) {
            if (STARTUP_REWRITES_SCHEDULED) return;
            STARTUP_REWRITES_SCHEDULED = true;
        }
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(15_000L);
                if (STARTUP_REWRITES_STARTED) return;
                STARTUP_REWRITES_STARTED = true;
                long start = System.currentTimeMillis();
                System.out.println("[LOS] startup redefine phase: begin");
                StartupRewrites.applyToLoadedClasses();
                if (LOSConfig.isEnabled("reapply-mixinpro")) {
                    System.out.println("[LOS] reapplying MixinPro (deferred)...");
                    REAPPLYING_MIXINPRO = true;
                    try {
                        Object result = JSNI.request("ReapplyMixinPro");
                        System.out.println("[LOS] ReapplyMixinPro (deferred) result=" + String.valueOf(result));
                    } finally {
                        REAPPLYING_MIXINPRO = false;
                    }
                }
                System.out.println("[LOS] startup redefine phase: complete elapsed="
                        + (System.currentTimeMillis() - start) + "ms");
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                System.out.println("[LOS] startup redefine phase failed");
                t.printStackTrace(System.out);
            }
        }, "LOS-Deferred-Startup-Rewrites");
        worker.setDaemon(true);
        worker.start();
    }


    public static void verbose(String message) {
        if (LOSConfig.isEnabled("verbose-log")) {
            System.out.println("[LOS] " + message);
        }
    }


}
