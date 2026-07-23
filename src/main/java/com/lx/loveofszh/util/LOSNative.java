package com.lx.loveofszh.util;

import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

@SuppressWarnings("all")
public class LOSNative {

    
    public static volatile boolean SCREENSHOT_PROTECTION = true;

    
    public static volatile boolean HIDE_WINDOW_TITLE = true;

    
    public static void beforeSwap() {
        if (!SCREENSHOT_PROTECTION) return;
        try {

            GL11.glDrawBuffer(GL11.GL_BACK);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        } catch (Throwable ignored) {}
    }

    
    public static void onSwapBuffers() {
        if (!SCREENSHOT_PROTECTION) return;
        beforeSwap();
    }

    
    public static void setScreenshotProtection(boolean enabled) {
        SCREENSHOT_PROTECTION = enabled;
    }

    
    public static void initWindowProtection() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) return;
            Window window = mc.getWindow();
            if (window == null) return;
            long handle = window.getWindow();

            if (HIDE_WINDOW_TITLE) {

                GLFW.glfwSetWindowTitle(handle, "");
            }

            GLFW.glfwSetWindowAttrib(handle, GLFW.GLFW_DECORATED, GLFW.GLFW_TRUE);
            GLFW.glfwSetWindowAttrib(handle, GLFW.GLFW_RESIZABLE, GLFW.GLFW_TRUE);
        } catch (Throwable ignored) {}
    }

}
