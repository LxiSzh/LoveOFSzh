package com.lx.loveofszh.client;

import com.lx.loveofszh.recode.client.DeathScreen;
import com.lx.loveofszh.util.EntityUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.entity.Entity;
import org.lwjgl.glfw.GLFW;
import com.lx.loveofszh.service.LOSTrace;

/**
 * 客户端状态与画面小工具 —— 全是只在客户端才有意义的那一撮：
 * 屏幕白名单（LOS 主人开屏时不冻结准星/不抢鼠标）、鼠标抓取、FOV、
 * 假血渲染窗口标记，以及强制死亡屏的重绘。
 *
 * <p>开关都在这里：读的人一眼能看到"这个开关是谁在什么时机改的"。
 */
public final class LOSClient {

    private LOSClient() {
    }

    public static volatile boolean BlockGUI = false;
    /**
     * 假血开关：玩家红心无条件渲染为 0 血（全空,死亡即视感）。只改渲染,真实血量不变。
     */
    public static volatile boolean FakeBlood = false;
    /**
     * MixinNext 假血渲染窗口：仅 ForgeGui.renderHealth 执行期间拦截 getHealth，
     * 绝不影响服务端 tick/伤害/死亡等真实逻辑。
     */
    public static final ThreadLocal<Boolean> FAKE_BLOOD_RENDER_WINDOW =
            ThreadLocal.withInitial(() -> Boolean.FALSE);
    public static final java.util.Set<String> ALLOWED_SCREENS = java.util.Set.of(
            "net.minecraft.client.gui.screens.AccessibilityOnboardingScreen",
            "net.minecraft.client.gui.screens.AccessibilityOptionsScreen",
            "net.minecraft.client.gui.screens.AlertScreen",
            "net.minecraft.client.gui.screens.BackupConfirmScreen",
            "net.minecraft.client.gui.screens.BanNoticeScreen",
            "net.minecraft.client.gui.screens.ChatOptionsScreen",
            "net.minecraft.client.gui.screens.ChatScreen",
            "net.minecraft.client.gui.screens.ConfirmLinkScreen",
            "net.minecraft.client.gui.screens.ConfirmScreen",
            "net.minecraft.client.gui.screens.ConnectScreen",
            "net.minecraft.client.gui.screens.CreateBuffetWorldScreen",
            "net.minecraft.client.gui.screens.CreateFlatWorldScreen",
            "net.minecraft.client.gui.screens.CreditsAndAttributionScreen",
            "net.minecraft.client.gui.screens.DatapackLoadFailureScreen",
            "net.minecraft.client.gui.screens.DeathScreen",
            "net.minecraft.client.gui.screens.DemoIntroScreen",
            "net.minecraft.client.gui.screens.DirectJoinServerScreen",
            "net.minecraft.client.gui.screens.DisconnectedScreen",
            "net.minecraft.client.gui.screens.EditServerScreen",
            "net.minecraft.client.gui.screens.ErrorScreen",
            "net.minecraft.client.gui.screens.FaviconTexture",
            "net.minecraft.client.gui.screens.GenericDirtMessageScreen",
            "net.minecraft.client.gui.screens.GenericWaitingScreen",
            "net.minecraft.client.gui.screens.InBedChatScreen",
            "net.minecraft.client.gui.screens.LanguageSelectScreen",
            "net.minecraft.client.gui.screens.LevelLoadingScreen",
            "net.minecraft.client.gui.screens.LoadingDotsText",
            "net.minecraft.client.gui.screens.LoadingOverlay",
            "net.minecraft.client.gui.screens.MenuScreens",
            "net.minecraft.client.gui.screens.MouseSettingsScreen",
            "net.minecraft.client.gui.screens.OnlineOptionsScreen",
            "net.minecraft.client.gui.screens.OptionsScreen",
            "net.minecraft.client.gui.screens.OptionsSubScreen",
            "net.minecraft.client.gui.screens.OutOfMemoryScreen",
            "net.minecraft.client.gui.screens.Overlay",
            "net.minecraft.client.gui.screens.PauseScreen",
            "net.minecraft.client.gui.screens.PopupScreen",
            "net.minecraft.client.gui.screens.PresetFlatWorldScreen",
            "net.minecraft.client.gui.screens.ProgressScreen",
            "net.minecraft.client.gui.screens.ReceivingLevelScreen",
            "net.minecraft.client.gui.screens.Screen",
            "net.minecraft.client.gui.screens.ShareToLanScreen",
            "net.minecraft.client.gui.screens.SimpleOptionsSubScreen",
            "net.minecraft.client.gui.screens.SkinCustomizationScreen",
            "net.minecraft.client.gui.screens.SoundOptionsScreen",
            "net.minecraft.client.gui.screens.SymlinkWarningScreen",
            "net.minecraft.client.gui.screens.TitleScreen",
            "net.minecraft.client.gui.screens.VideoSettingsScreen",
            "net.minecraft.client.gui.screens.WinScreen",
            "net.minecraft.client.gui.screens.achievement.StatsScreen",
            "net.minecraft.client.gui.screens.advancements.AdvancementsScreen",
            "net.minecraft.client.gui.screens.controls.ControlsScreen",
            "net.minecraft.client.gui.screens.controls.KeyBindsList",
            "net.minecraft.client.gui.screens.controls.KeyBindsScreen",
            "net.minecraft.client.gui.screens.debug.GameModeSwitcherScreen",
            "net.minecraft.client.gui.screens.inventory.AbstractCommandBlockEditScreen",
            "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen",
            "net.minecraft.client.gui.screens.inventory.AbstractFurnaceScreen",
            "net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen",
            "net.minecraft.client.gui.screens.inventory.AnvilScreen",
            "net.minecraft.client.gui.screens.inventory.BeaconScreen",
            "net.minecraft.client.gui.screens.inventory.BlastFurnaceScreen",
            "net.minecraft.client.gui.screens.inventory.BookEditScreen",
            "net.minecraft.client.gui.screens.inventory.BookViewScreen",
            "net.minecraft.client.gui.screens.inventory.BrewingStandScreen",
            "net.minecraft.client.gui.screens.inventory.CartographyTableScreen",
            "net.minecraft.client.gui.screens.inventory.CommandBlockEditScreen",
            "net.minecraft.client.gui.screens.inventory.ContainerScreen",
            "net.minecraft.client.gui.screens.inventory.CraftingScreen",
            "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen",
            "net.minecraft.client.gui.screens.inventory.DispenserScreen",
            "net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen",
            "net.minecraft.client.gui.screens.inventory.EnchantmentScreen",
            "net.minecraft.client.gui.screens.inventory.FurnaceScreen",
            "net.minecraft.client.gui.screens.inventory.GrindstoneScreen",
            "net.minecraft.client.gui.screens.inventory.HangingSignEditScreen",
            "net.minecraft.client.gui.screens.inventory.HopperScreen",
            "net.minecraft.client.gui.screens.inventory.HorseInventoryScreen",
            "net.minecraft.client.gui.screens.inventory.InventoryScreen",
            "net.minecraft.client.gui.screens.inventory.ItemCombinerScreen",
            "net.minecraft.client.gui.screens.inventory.JigsawBlockEditScreen",
            "net.minecraft.client.gui.screens.inventory.LecternScreen",
            "net.minecraft.client.gui.screens.inventory.LoomScreen",
            "net.minecraft.client.gui.screens.inventory.MerchantScreen",
            "net.minecraft.client.gui.screens.inventory.MinecartCommandBlockEditScreen",
            "net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen",
            "net.minecraft.client.gui.screens.inventory.SignEditScreen",
            "net.minecraft.client.gui.screens.inventory.SmithingScreen",
            "net.minecraft.client.gui.screens.inventory.SmokerScreen",
            "net.minecraft.client.gui.screens.inventory.StonecutterScreen",
            "net.minecraft.client.gui.screens.inventory.StructureBlockEditScreen",
            "net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen",
            "net.minecraft.client.gui.screens.multiplayer.Realms32bitWarningScreen",
            "net.minecraft.client.gui.screens.multiplayer.SafetyScreen",
            "net.minecraft.client.gui.screens.multiplayer.ServerSelectionList",
            "net.minecraft.client.gui.screens.multiplayer.WarningScreen",
            "net.minecraft.client.gui.screens.packs.PackSelectionScreen",
            "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent",
            "net.minecraft.client.gui.screens.reporting.ChatReportScreen",
            "net.minecraft.client.gui.screens.reporting.ChatSelectionScreen",
            "net.minecraft.client.gui.screens.reporting.ReportReasonSelectionScreen",
            "net.minecraft.client.gui.screens.social.SocialInteractionsScreen",
            "net.minecraft.client.gui.screens.telemetry.TelemetryInfoScreen",
            "net.minecraft.client.gui.screens.worldselection.ConfirmExperimentalFeaturesScreen",
            "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen",
            "net.minecraft.client.gui.screens.worldselection.EditGameRulesScreen",
            "net.minecraft.client.gui.screens.worldselection.EditWorldScreen",
            "net.minecraft.client.gui.screens.worldselection.ExperimentsScreen",
            "net.minecraft.client.gui.screens.worldselection.OptimizeWorldScreen",
            "net.minecraft.client.gui.screens.worldselection.SelectWorldScreen",
            "net.minecraft.client.gui.screens.worldselection.WorldSelectionList"
    );
    public static boolean isKeyDown(int key) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.getWindow() != null) {
                return org.lwjgl.glfw.GLFW.glfwGetKey(mc.getWindow().getWindow(), key) == 1;
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSClient.isKeyDown", ignored);
        }
        return false;
    }
    public static void procGui(Minecraft mc) {
        if (mc.player == null) return;
        if (!BlockGUI && !EntityUtil.checkLOSOwner(mc.player)) return;
        Screen currentScreen = mc.screen;
        try {
            if (currentScreen == null) {

            } else if (isAllowScreen(currentScreen)) {

            } else {
                mc.screen = null;
                setMouseGrab(mc, true);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSClient.procGui", ignored);
        }
    }
    public static boolean isAllowScreen(Screen screen) {
        return screen == null || ALLOWED_SCREENS.contains(screen.getClass().getName());
    }
    public static boolean isAllowScreen(String clsName) {
        return clsName != null && ALLOWED_SCREENS.contains(clsName);
    }
    public static void setMouseGrab(Minecraft mc, boolean grab) {
        MouseHandler mh = mc.mouseHandler;
        com.mojang.blaze3d.platform.Window window = mc.getWindow();
        long lwindow = window.getWindow();
        if (grab) {
            if (mh.minecraft.isWindowActive()) {
                if (!Minecraft.ON_OSX) {
                    net.minecraft.client.KeyMapping.setAll();
                }
                mh.mouseGrabbed = true;
                mh.xpos = window.getScreenWidth() / 2.0;
                mh.ypos = window.getScreenHeight() / 2.0;
                org.lwjgl.glfw.GLFW.glfwSetCursorPos(lwindow, mh.xpos, mh.ypos);
                org.lwjgl.glfw.GLFW.glfwSetInputMode(lwindow, 208897, 212995);
                mc.missTime = 0;
                mh.ignoreFirstMove = false;
            }
        } else {
            if (mh.mouseGrabbed) {
                mh.mouseGrabbed = false;
            }
            org.lwjgl.glfw.GLFW.glfwSetCursorPos(lwindow, mh.xpos, mh.ypos);
            org.lwjgl.glfw.GLFW.glfwSetInputMode(lwindow, 212993, 212995);
        }
    }
    public static void setFovIfNeeded(Minecraft mc) {
        try {
            if (mc.player != null && EntityUtil.checkLOSOwner(Minecraft.getInstance().player)) {
                mc.options.fov().set(90);
            }
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSClient.setFovIfNeeded", ignored);
        }
    }
    // ===== 强制死亡 Screen 手动渲染（双 Mixin 冗余核心实现）=====
    public static com.lx.loveofszh.recode.client.DeathScreen forcedDeathScreen;
    public static long forcedDeathLastNano = -1L;
    /**
     * 手动渲染强制死亡 Screen（DeathItem/DeathItem1）。
     * 完全不依赖 mc.screen / setScreen 渲染路径：帧末直接构造 GuiGraphics 手动调
     * render 画在最终画面上，敌方 cancel setScreen / 清 screen / 换界面 / cancel
     * Screen.render 全部无效——无条件每帧绘制（用独立实例，与 vanilla 路径实例
     * 各画各的，同一实例不会被 render 两次，无动画加速）。
     * 双 Mixin 冗余：本方法同时被两套 mixin 的 GameRenderer.render 钩子调用
     * （Mixins.java 第一套 RETURN 钩子 + MixinNext 第二套 APPEND 钩子），
     * 两钩子在同一次 render 调用中先后触发、nanoTime 相同 → 帧守卫去重只画一次；
     * 任一套被敌方剔除/破坏，另一套仍能渲染。
     */
    public static void renderForcedDeathScreen(float partialTick, long nanoTime) {
        try {
            if (!com.lx.loveofszh.item.DeathItem.Dead) {
                forcedDeathLastNano = -1L;
                return;
            }
            if (nanoTime == forcedDeathLastNano) return; // 同帧已渲染（两套钩子去重）
            forcedDeathLastNano = nanoTime;
            Minecraft mc = Minecraft.getInstance();
            if (forcedDeathScreen == null) {
                forcedDeathScreen = new com.lx.loveofszh.recode.client.DeathScreen();
            }
            com.mojang.blaze3d.systems.RenderSystem.enableBlend();
            com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
            // 鼠标坐标换算成 GUI 缩放坐标（同 vanilla Minecraft.runTick 公式）
            double mx = mc.mouseHandler.xpos() * (double) mc.getWindow().getGuiScaledWidth()
                    / (double) mc.getWindow().getScreenWidth();
            double my = mc.mouseHandler.ypos() * (double) mc.getWindow().getGuiScaledHeight()
                    / (double) mc.getWindow().getScreenHeight();
            net.minecraft.client.gui.GuiGraphics gg =
                    new net.minecraft.client.gui.GuiGraphics(mc, mc.renderBuffers().bufferSource());
            forcedDeathScreen.render(gg, (int) mx, (int) my, partialTick);
            gg.flush();
            com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
            // setScreen 被拦时鼠标仍被游戏抓着，帧级释放保证死亡屏可交互
            mc.mouseHandler.releaseMouse();
        } catch (Throwable ignored) {
            LOSTrace.swallowed("LOSClient.renderForcedDeathScreen", ignored);
        }
    }
}
