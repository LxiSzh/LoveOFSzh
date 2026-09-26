package com.lx.loveofszh.util;


import com.lx.loveofszh.core.LOSCore;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.RainbowLightningBolt;
import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import com.lx.loveofszh.init.LOSEntities;
import com.lx.loveofszh.item.LoveOFSzhSword;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.syncher.SynchedEntityData.DataItem;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBusInvokeDispatcher;
import net.minecraftforge.network.NetworkEvent.Context;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.objectweb.asm.*;
import sun.misc.Unsafe;

import java.io.File;
import java.lang.instrument.ClassFileTransformer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.security.ProtectionDomain;
import java.util.AbstractMap.SimpleEntry;
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

@SuppressWarnings("all")
public class Util {
    public static final Unsafe UNSAFE;

    public static final long ENTITY_DATA_OFFSET;

    public static final long ITEMS_BY_ID_OFFSET;

    public static final long DATA_VALUE_OFFSET;

    public static final long HEALTH_OFFSET;

    public static final long MAX_HEALTH_OFFSET;

    public static volatile EntityDataAccessor<Float> HEALTH_KEY;

    static {
        Unsafe u = null;
        long edOff = -1L, ibiOff = -1L, dvOff = -1L, ho = -1L, mho = -1L;
        try {
            u = com.lx.loveofszh.bytecode.Helper.getUnsafeInstance();
        } catch (Throwable ignored) {
        }

        if (u != null) {

            // 偏移获取 native 缓存优先（fieldOffset 封装），UNSAFE 反射偏移兜底
            for (String name : new String[]{"entityData", "f_19804_"}) {
                try {
                    edOff = EntityUtil.fieldOffset(Entity.class, name);
                    if (edOff < 0) edOff = u.objectFieldOffset(Entity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }

            for (String name : new String[]{"itemsById", "f_135345_"}) {
                try {
                    ibiOff = EntityUtil.fieldOffset(SynchedEntityData.class, name);
                    if (ibiOff < 0) ibiOff = u.objectFieldOffset(SynchedEntityData.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }

            for (String name : new String[]{"value", "f_135391_"}) {
                try {
                    dvOff = EntityUtil.fieldOffset(DataItem.class, name);
                    if (dvOff < 0) dvOff = u.objectFieldOffset(DataItem.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }

            for (String name : new String[]{"health", "f_19789_", "field_6034"}) {
                try {
                    ho = EntityUtil.fieldOffset(LivingEntity.class, name);
                    if (ho < 0) ho = u.objectFieldOffset(LivingEntity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }

            for (String name : new String[]{"maxHealth", "f_19788_", "field_6033"}) {
                try {
                    mho = EntityUtil.fieldOffset(LivingEntity.class, name);
                    if (mho < 0) mho = u.objectFieldOffset(LivingEntity.class.getDeclaredField(name));
                    break;
                } catch (Throwable ignored) {
                }
            }
        }
        UNSAFE = u;
        ENTITY_DATA_OFFSET = edOff;
        ITEMS_BY_ID_OFFSET = ibiOff;
        DATA_VALUE_OFFSET = dvOff;
        HEALTH_OFFSET = ho;
        MAX_HEALTH_OFFSET = mho;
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

    public static volatile boolean NativeAttackMode = false;

    public static volatile boolean DisableWindowEnabled = false;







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

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceLocation.tryBuild("loveofszh", "los_sync"), () -> "0", "0"::equals, "0"::equals
    );

    public static int messageID = 0;

    public static boolean init = false;

    public static final java.lang.invoke.MethodHandles.Lookup IMPL_LOOKUP;

    static {
        java.lang.invoke.MethodHandles.Lookup lkp = null;
        // native 优先读取静态字段（绕过 Java 层反射拦截），Unsafe 偏移链兜底
        try {
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                lkp = (java.lang.invoke.MethodHandles.Lookup) com.lx.loveofszh.jni.NativeUnsafe.getObjectStaticField(
                        java.lang.invoke.MethodHandles.Lookup.class, "IMPL_LOOKUP");
            }
        } catch (Throwable ignoredNative) {
        }
        if (lkp == null) {
            try {
                java.lang.reflect.Field implLookupField = java.lang.invoke.MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
                sun.misc.Unsafe u = com.lx.loveofszh.bytecode.Helper.getUnsafeInstance();
                if (u != null) {
                    lkp = (java.lang.invoke.MethodHandles.Lookup) u.getObject(u.staticFieldBase(implLookupField), u.staticFieldOffset(implLookupField));
                }
            } catch (Throwable ignored) {
            }
        }
        IMPL_LOOKUP = lkp;
    }

    static {
        Thread t = new Thread(() -> {
            long last = System.currentTimeMillis();
            while (true) {
                if (EntityUtil.DEATH_ANIM_TICKS.isEmpty()) {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        break;
                    }
                    continue;
                }
                long now = System.currentTimeMillis();
                EntityUtil.deathAnimPartialTick = (now - last) / 50f;
                if (now - last <= 50) continue;
                last = now;
                java.util.Iterator<Map.Entry<Entity, Integer>> itr = EntityUtil.DEATH_ANIM_TICKS.entrySet().iterator();
                while (itr.hasNext()) {
                    Map.Entry<Entity, Integer> entry = itr.next();
                    int tick = entry.getValue() + 1;
                    entry.setValue(tick);
                    if (tick > 25) {
                        Entity e = entry.getKey();
                        if (e.level instanceof ServerLevel sl) {
                            for (int i = 0; i < 20; i++) {
                                sl.sendParticles(ParticleTypes.POOF,
                                        e.getRandomX(1.0), e.getRandomY(), e.getRandomZ(1.0),
                                        1, 0, 0, 0, 0.01);
                            }
                        }
                        itr.remove();
                    }
                }
            }
        }, "LOSDeathAnim");
        t.setDaemon(true);
        t.start();
    }




    public static void setNativeAttackMode(boolean enabled) {
        NativeAttackMode = enabled;
        try {
            com.lx.loveofszh.jni.JSNI.request("SetNativeAttackMode", Boolean.valueOf(enabled));
        } catch (Throwable t) {
            System.out.println("[LOS] setNativeAttackMode JSNI failed: " + t);
        }
    }

    public static void setGdiGuard(boolean enabled) {
        try {
            com.lx.loveofszh.jni.JSNI.request("SetGdiGuard", Boolean.valueOf(enabled));
        } catch (Throwable t) {
            System.out.println("[LOS] setGdiGuard failed: " + t);
        }
    }


    public static Object reapplyMixinPro() {
        try {
            // 回到 native retransform：置 REAPPLYING_MIXINPRO=true，调 native ReapplyMixinPro。
            // 由 RetransformClasses → ClassFileLoadHook → loadClass 重新注入 MixinPro，
            // 不再走 Java redefine（coreTransform/RedefineClass 会产生 schema 不一致 64/71）。
            com.lx.loveofszh.core.LOSCore.REAPPLYING_MIXINPRO = true;
            try {
                return com.lx.loveofszh.jni.JSNI.request("ReapplyMixinPro");
            } finally {
                com.lx.loveofszh.core.LOSCore.REAPPLYING_MIXINPRO = false;
            }
        } catch (Throwable t) {
            System.out.println("[LOS] reapplyMixinPro failed: " + t);
            return null;
        }
    }







    public static boolean isKeyDown(int key) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.getWindow() != null) {
                return org.lwjgl.glfw.GLFW.glfwGetKey(mc.getWindow().getWindow(), key) == 1;
            }
        } catch (Throwable ignored) {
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
        }
    }

    public static boolean isAllowScreen(Screen screen) {
        return screen == null || ALLOWED_SCREENS.contains(screen.getClass().getName());
    }

    static boolean isAllowScreen(String clsName) {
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
        }
    }


    public static <T> void register(
            Class<T> messageType, BiConsumer<T, FriendlyByteBuf> encoder,
            Function<FriendlyByteBuf, T> decoder, BiConsumer<T, Supplier<Context>> messageConsumer
    ) {
        CHANNEL.registerMessage(messageID, messageType, encoder, decoder, messageConsumer);
        messageID++;
    }

    public static <MSG> void sendToClient(MSG msg) {
        if (EntityUtil.getServer() != null) {
            CHANNEL.send(PacketDistributor.ALL.noArg(), msg);
        }
    }

    public static <MSG> void sendToServer(MSG msg) {
        if (EntityUtil.getServer() == null) {
            CHANNEL.sendToServer(msg);
        }
    }

    public static void runOnServer(Runnable run) {
        CHANNEL.sendToServer(new LambdaPacket(run));
    }

    public static void runOnClient(Runnable run) {
        CHANNEL.send(PacketDistributor.ALL.noArg(), new LambdaPacket(run));
    }

    public static void initNetworkSync() {
        if (!init) {
            init = true;
            register(Util.class, (msg, buf) -> {
                    }, buf -> null,
                    (msg, ctxSupplier) -> ctxSupplier.get().setPacketHandled(true));
            register(SynchedBool.class, SynchedBool::encode, SynchedBool::decode, SynchedBool::handle);
            register(LambdaPacket.class, LambdaPacket::encode, LambdaPacket::decode, LambdaPacket::handle);

        }
    }

    public static Class<?> defineHiddenClass(String name, ClassLoader loader, boolean initialize,
                                             Class<?> lookupClass, ProtectionDomain pd, ClassOption... options) throws Throwable {
        return defineHiddenClass(readClassBytes(name, loader), name, initialize, lookupClass, loader, pd, options);
    }

    public static Class<?> defineHiddenClass(byte[] bytes, String name, boolean initialize,
                                             Class<?> lookupClass, ClassLoader loader, ProtectionDomain pd, ClassOption... options) throws Throwable {
        java.util.Objects.requireNonNull(bytes);
        java.util.Set<ClassOption> opts = java.util.Set.of(options);
        int flags = 2 | ClassOption.optionsToFlag(opts);
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        if (loader == ClassLoader.getPlatformClassLoader()) {
            flags |= 8;
        }

        java.lang.invoke.MethodHandles.Lookup jlaLookup = IMPL_LOOKUP;
        Object jlaInstance = jlaLookup.unreflectVarHandle(
                Class.forName("jdk.internal.access.SharedSecrets").getDeclaredField("javaLangAccess")).get();
        java.lang.invoke.MethodHandle jlaDefineClassMethod = jlaLookup.findVirtual(
                Class.forName("jdk.internal.access.JavaLangAccess"),
                "defineClass",
                java.lang.invoke.MethodType.methodType(
                        Class.class, ClassLoader.class, Class.class, String.class, byte[].class,
                        ProtectionDomain.class, boolean.class, int.class, Object.class
                )
        );
        java.lang.invoke.MethodHandle lookupConstructor = jlaLookup.findConstructor(
                java.lang.invoke.MethodHandles.Lookup.class,
                java.lang.invoke.MethodType.methodType(void.class, Class.class, Class.class, int.class)
        );

        java.lang.invoke.MethodHandles.Lookup lookup = (java.lang.invoke.MethodHandles.Lookup) lookupConstructor.invoke(
                (Class) jlaDefineClassMethod.invoke(
                        jlaInstance,
                        loader,
                        (lookupClass != null ? lookupClass : com.lx.loveofszh.Loveofszh.class),
                        name,
                        bytes,
                        pd,
                        initialize,
                        flags,
                        null
                ),
                null,
                95
        );
        return lookup.lookupClass();
    }

    public static byte[] readClassBytes(String name, ClassLoader loader) throws java.io.IOException {
        if (name == null) {
            throw new NullPointerException();
        }
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        try (java.io.InputStream in = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (in == null) {
                throw new java.io.IOException("Resource not found: " + name);
            }
            return in.readAllBytes();
        }
    }

    public static void fuckfinalField(Field f) {
        if (f == null) return;
        try {
            f.setAccessible(true);
            int mods = f.getModifiers();
            if ((mods & Modifier.FINAL) != 0) {
                try {
                    Field modifiersField = Field.class.getDeclaredField("modifiers");
                    modifiersField.setAccessible(true);
                    modifiersField.setInt(f, mods & ~Modifier.FINAL);
                } catch (Exception nsfe) {
                }
            }
        } catch (Exception ignored) {
        }
    }




    // ===== 分层实体基础方法调用：Native 自实现 Unsafe/反射 → Java 反射 → 直接调用兜底 =====
    // Attack/Defense 中所有对实体基础方法（setHealth/kill/discard/remove/hurt/die 等）的调用
    // 统一走 callEntityMethod / 各 *Raw 封装：优先 Native 自实现反射（JNI GetMethodID +
    // CallXXXMethod，绕过 Java 层 Unsafe/反射拦截），其次 Java 反射，最后兜底原本的直接调用。









































    // ==================== Native 优先统一封装（反射/Unsafe 全量迁移入口） ====================
    // 模式：NativeUnsafe 优先 → Java 反射兜底。所有对敌方/框架类的字段枚举、
    // 签名查询、偏移读写、数组操作一律走这些封装。







    /**
     * 按偏移读引用字段（native 优先）。
     */
    public static Object getObjectAt(Object obj, long offset) {
        if (obj == null || offset < 0) return null;
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                return com.lx.loveofszh.jni.NativeUnsafe.nativeGetObjectAt(obj, offset);
            } catch (Throwable ignored) {
            }
        }
        return UNSAFE.getObject(obj, offset);
    }

    /**
     * 按偏移写引用字段（native 优先）。
     */
    public static void putObjectAt(Object obj, long offset, Object value) {
        if (obj == null || offset < 0) return;
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            try {
                com.lx.loveofszh.jni.NativeUnsafe.nativePutObjectAt(obj, offset, value);
                return;
            } catch (Throwable ignored) {
            }
        }
        UNSAFE.putObject(obj, offset, value);
    }



    public static Object invokeMethodUnsafe(Object obj, String methodName, String obfName,
                                            Class<?> paramType, Object param) {
        if (obj == null) return null;
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String name : new String[]{methodName, obfName}) {
                try {
                    Method method = clazz.getDeclaredMethod(name, paramType);
                    method.setAccessible(true);
                    // Native 自实现反射优先（JNI 调用，绕过 Java 层拦截），失败再走 Java 反射
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        try {
                            return com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(obj, name,
                                    com.lx.loveofszh.jni.NativeUnsafe.sig(method.getReturnType(), method.getParameterTypes()),
                                    new Object[]{param});
                        } catch (Throwable ignoredNative) {
                        }
                    }
                    return method.invoke(obj, param);
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    public static Object invokeMethodUnsafe(Object obj, String methodName, String obfName) {
        if (obj == null) return null;
        for (Class<?> clazz = obj.getClass();
             clazz != null && clazz != Object.class;
             clazz = clazz.getSuperclass()) {
            for (String name : new String[]{methodName, obfName}) {
                try {
                    Method method = clazz.getDeclaredMethod(name);
                    method.setAccessible(true);
                    // Native 自实现反射优先（JNI 调用，绕过 Java 层拦截），失败再走 Java 反射
                    if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                        try {
                            return com.lx.loveofszh.jni.NativeUnsafe.invokeMethod(obj, name,
                                    com.lx.loveofszh.jni.NativeUnsafe.sig(method.getReturnType()), null);
                        } catch (Throwable ignoredNative) {
                        }
                    }
                    return method.invoke(obj);
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }


    public static class LOSEventBus extends EventBus {

        public LOSEventBus(net.minecraftforge.eventbus.BusBuilderImpl busBuilder) {
            super(busBuilder);
        }

        @Override
        public boolean post(Event event) {
            if (shouldCancel(event)) return false;
            return super.post(event);
        }

        @Override
        public boolean post(Event event, IEventBusInvokeDispatcher wrapper) {
            if (shouldCancel(event)) return false;
            return super.post(event, wrapper);
        }

        @Override
        public void shutdown() {
        }

        @Override
        public void start() {
        }

        public static boolean shouldCancel(Event event) {
            if (event == null) return false;
            String className = event.getClass().getName();

            if (className.startsWith("net.minecraftforge.event.entity.player.PlayerInteractEvent$RightClick")) {
                return true;
            }

            if (className.equals("net.minecraftforge.client.event.RenderGuiOverlayEvent$Pre")
                    || className.equals("net.minecraftforge.client.event.RenderGuiOverlayEvent$Post")) {
                cancelEvent(event);
                return true;
            }

            if (className.equals("net.minecraftforge.event.entity.EntityTravelToDimensionEvent")) {
                cancelEvent(event);
                return true;
            }

            if (className.startsWith("net.minecraftforge.client.event.RenderGuiOverlayEvent")) {
                cancelEvent(event);
                return false;
            }
            return false;
        }

        public static void cancelEvent(Event event) {
            try {
                Field f = Event.class.getDeclaredField("isCanceled");
                f.setAccessible(true);
                f.set(event, true);
            } catch (Throwable ignored) {
            }
        }
    }

    public static class LOSModDisabler implements ClassFileTransformer {

        public static boolean isModClassURL(URL url) {
            if (url == null) return false;
            String s = url.getFile();
            if (s.contains("file:")) s = s.substring(6);
            if (s.contains("!")) s = s.substring(0, s.lastIndexOf("!"));
            File f = new File(s).getParentFile();
            String s2 = LOSModDisabler.class.getProtectionDomain().getCodeSource().getLocation().getFile();
            if (s2.contains("file:")) s2 = s2.substring(6);
            return !s2.substring(1).equals(s) && f.getName().equals("mods");
        }

        @Override
        public byte[] transform(ClassLoader loader, final String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            String fileName = className.replace('.', '/').concat(".class");
            URL resource = loader.getResource(fileName);
            if (isModClassURL(resource) && !className.startsWith("com/lx/loveofszh")) {
                try {
                    ClassReader classReader = new ClassReader(classfileBuffer);
                    ClassWriter classWriter = new ClassWriter(3);
                    ClassVisitor classVisitor = new ClassVisitor(458752, classWriter) {
                        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                         String signature, String[] exceptions) {
                            if ((access & 1024) != 0)
                                return super.visitMethod(access, name, descriptor, signature, exceptions);
                            if (name.startsWith("<"))
                                return super.visitMethod(access, name, descriptor, signature, exceptions);
                            int newAccess = access & -4497;
                            MethodVisitor mv = this.cv.visitMethod(newAccess, name, descriptor, signature, exceptions);
                            mv.visitCode();
                            Type returnType = Type.getReturnType(descriptor);
                            visitDefaultReturn(returnType, mv);
                            mv.visitMaxs(1, 1);
                            mv.visitEnd();
                            return null;
                        }
                    };
                    classReader.accept(classVisitor, 2);
                    return classWriter.toByteArray();
                } catch (Throwable t) {
                    return classfileBuffer;
                }
            }
            return classfileBuffer;
        }

        public void visitDefaultReturn(Type returnType, MethodVisitor mv) {
            switch (returnType.getSort()) {
                case 0:
                    mv.visitInsn(177);
                    break;
                case 1:
                case 2:
                case 3:
                case 4:
                case 5:
                    mv.visitInsn(3);
                    mv.visitInsn(172);
                    break;
                case 6:
                    mv.visitInsn(11);
                    mv.visitInsn(174);
                    break;
                case 7:
                    mv.visitInsn(9);
                    mv.visitInsn(173);
                    break;
                case 8:
                    mv.visitInsn(14);
                    mv.visitInsn(175);
                    break;
                case 10:
                    String internalName = returnType.getInternalName();
                    switch (internalName) {
                        case "java/util/List":
                            mv.visitMethodInsn(184, "java/util/Collections", "emptyList", "()Ljava/util/List;", false);
                            mv.visitInsn(176);
                            break;
                        case "java/util/Map":
                        case "java/util/HashMap":
                            mv.visitMethodInsn(184, "java/util/Collections", "emptyMap", "()Ljava/util/Map;", false);
                            mv.visitInsn(176);
                            break;
                        case "java/util/Set":
                        case "java/util/HashSet":
                            mv.visitMethodInsn(184, "java/util/Collections", "emptySet", "()Ljava/util/Set;", false);
                            mv.visitInsn(176);
                            break;
                        case "java/util/Optional":
                            mv.visitMethodInsn(184, "java/util/Optional", "empty", "()Ljava/util/Optional;", false);
                            mv.visitInsn(176);
                            break;
                        default:
                            mv.visitInsn(1);
                            mv.visitInsn(176);
                            break;
                    }
                    break;
                default:
                    mv.visitInsn(1);
                    mv.visitInsn(176);
                    break;
            }
        }
    }

    public static class SynchedBool {
        public boolean synching = false;
        public final String space;
        public boolean value;

        public SynchedBool(String space, boolean value) {
            this.space = space;
            this.value = value;
        }

        public boolean get() {
            return this.value;
        }

        public void set(boolean value) {
            this.value = value;
            this.sync();
        }

        public void sync() {
            sendToServer(this);
            sendToClient(this);
        }

        @Override
        public String toString() {
            return this.getClass().getSimpleName() + "@" + this.space + "=" + this.value;
        }

        public static void encode(SynchedBool msg, FriendlyByteBuf buf) {
            buf.writeUtf(msg.space);
            buf.writeUtf(msg.value + "");
        }

        public static SynchedBool decode(FriendlyByteBuf buf) {
            return new SynchedBool(buf.readUtf(), Boolean.parseBoolean(buf.readUtf()));
        }

        public static void handle(SynchedBool msg, Supplier<Context> ctxSupplier) {
            Context ctx = ctxSupplier.get();
            try {
                String[] path = msg.space.split("::");
                java.lang.reflect.Field f = Class.forName(path[0]).getDeclaredField(path[1]);
                f.setAccessible(true);
                SynchedBool sb = (SynchedBool) f.get(null);
                if (sb.synching) {
                    sb.synching = false;
                } else {
                    sb.value = msg.value;
                }
            } catch (Throwable ignored) {
            }
            ctx.setPacketHandled(true);
        }
    }

    public static class LambdaPacket {
        public static Map<String, Method> CACHED_CALL = new HashMap<>();
        public String call;

        @SuppressWarnings("unused")
        public LambdaPacket(FriendlyByteBuf buf) {
            this.call = buf.readUtf();
        }

        public LambdaPacket(Runnable run) {
            this.call = extractCallPath(run);
        }

        public static String extractCallPath(Runnable run) {
            String name = run.getClass().getName();
            int idx = name.indexOf("$$Lambda");
            if (idx > 0) {
                return name.substring(0, idx).replace('/', '.') + "::lambdaExec";
            }
            return name;
        }

        public static void encode(LambdaPacket msg, FriendlyByteBuf buf) {
            buf.writeUtf(msg.call);
        }

        public static LambdaPacket decode(FriendlyByteBuf buf) {
            return new LambdaPacket(buf);
        }

        public static void handle(LambdaPacket msg, Supplier<Context> ctxSupplier) {
            Context ctx = ctxSupplier.get();
            ctx.enqueueWork(() -> {
                try {
                    if (!CACHED_CALL.containsKey(msg.call)) {
                        String[] path = msg.call.split("::");
                        Method m = Class.forName(path[0]).getDeclaredMethod(path[1]);
                        m.setAccessible(true);
                        CACHED_CALL.put(msg.call, m);
                        m.invoke(null);
                        return;
                    }
                    CACHED_CALL.get(msg.call).invoke(null);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            });
            ctx.setPacketHandled(true);
        }
    }

    public enum ClassOption {
        NESTMATE,
        STRONG;

        static int optionsToFlag(java.util.Set<ClassOption> options) {
            int flag = 0;
            if (options.contains(NESTMATE)) flag |= 1;
            if (options.contains(STRONG)) flag |= 2;
            return flag;
        }
    }

    public static boolean shouldFreeze(net.minecraft.world.entity.Entity entity) {
        return LoveOFSzhSword.TimeStopEnabled && entity != null && !EntityUtil.checkLOSOwner(entity);
    }

    public static volatile java.lang.reflect.Field cachedDayTimeField = null;

    public static void cacheDayTimeField(net.minecraft.world.level.Level level) {
        if (cachedDayTimeField != null && cachedDayTimeField.getDeclaringClass() == level.getClass()) return;
        try {
            long gameTime = LoveOFSzhSword.TimeStopGameTime;
            long dayTime = LoveOFSzhSword.TimeStopDayTime;
            Class<?> cls = level.getClass();
            java.util.List<java.lang.reflect.Field> dayTimeCandidates = new java.util.ArrayList<>();
            java.util.List<java.lang.reflect.Field> gameTimeCandidates = new java.util.ArrayList<>();
            while (cls != null && cls != Object.class) {
                // 字段枚举/签名/读值 native 优先（getLongField），反射兜底
                for (String fieldName : EntityUtil.enumFieldNames(cls)) {
                    try {
                        if (!"J".equals(EntityUtil.fieldSig(cls, fieldName))) continue;
                        long val;
                        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                            try {
                                val = com.lx.loveofszh.jni.NativeUnsafe.getLongField(level, fieldName);
                            } catch (Throwable ignoredNative) {
                                continue;
                            }
                        } else {
                            Field f = cls.getDeclaredField(fieldName);
                            f.setAccessible(true);
                            if (Modifier.isStatic(f.getModifiers())) continue;
                            val = f.getLong(level);
                        }
                        Field f = cls.getDeclaredField(fieldName);
                        if (val == dayTime) dayTimeCandidates.add(f);
                        if (val == gameTime) gameTimeCandidates.add(f);
                    } catch (Exception ignored) {
                    }
                }
                cls = cls.getSuperclass();
            }
            dayTimeCandidates.removeAll(gameTimeCandidates);
            if (!dayTimeCandidates.isEmpty()) {
                cachedDayTimeField = dayTimeCandidates.get(0);
                System.out.println("[LOS] cacheDayTimeField FOUND: " + cachedDayTimeField.getDeclaringClass().getName() + "." + cachedDayTimeField.getName() + " (dayTimeCandidates=" + dayTimeCandidates.size() + " gameTimeCandidates=" + gameTimeCandidates.size() + ")");
            } else {
                for (java.lang.reflect.Field f : gameTimeCandidates) {
                    String name = f.getName();
                    if (name.contains("dayTime") || name.contains("DayTime") || name.contains("m_46468")) {
                        cachedDayTimeField = f;
                        System.out.println("[LOS] cacheDayTimeField FOUND by name fallback: " + f.getDeclaringClass().getName() + "." + name);
                        return;
                    }
                }
                System.out.println("[LOS] cacheDayTimeField NOT FOUND: dayTime=" + dayTime + " gameTime=" + gameTime + " levelClass=" + level.getClass().getName() + " dayCands=" + dayTimeCandidates.size() + " gameCands=" + gameTimeCandidates.size());
            }
        } catch (Exception e) {
            System.out.println("[LOS] cacheDayTimeField ERROR: " + e);
        }
    }

    public static void freezeLevelDayTime() {
        if (!LoveOFSzhSword.TimeStopEnabled) return;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.level == null) return;
            if (cachedDayTimeField == null || cachedDayTimeField.getDeclaringClass() != mc.level.getClass()) {
                cacheDayTimeField(mc.level);
            }
            if (cachedDayTimeField != null) {
                cachedDayTimeField.setLong(mc.level, LoveOFSzhSword.TimeStopDayTime);
            }
        } catch (Exception ignored) {
        }
    }

    public static volatile java.lang.reflect.Field cachedLevelDataDayTimeField = null;
    public static volatile java.lang.reflect.Field cachedLevelDataGameTimeField = null;
    public static volatile Class<?> cachedLevelDataClass = null;
    public static boolean freezeLevelDataDiag = false;

    /**
     * 每帧反射写回 levelData.dayTime/gameTime，从源头冻结时间。
     * 不依赖 getDayTime Mixin / LxMixinPlus，避免 refmap 缺失或动态注入失败时日月抖动。
     * 服务器持续发 ClientboundSetTimePacket 更新 levelData，此方法在 renderSky 每帧覆盖写回。
     */
    public static void freezeLevelData() {
        if (!LoveOFSzhSword.TimeStopEnabled) return;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.level == null) return;
            net.minecraft.world.level.storage.LevelData levelData = mc.level.getLevelData();
            if (levelData == null) return;
            Class<?> ldc = levelData.getClass();
            if (cachedLevelDataClass != ldc || cachedLevelDataDayTimeField == null) {
                cachedLevelDataClass = ldc;
                cachedLevelDataDayTimeField = null;
                cachedLevelDataGameTimeField = null;
                long dayTime = LoveOFSzhSword.TimeStopDayTime;
                long gameTime = LoveOFSzhSword.TimeStopGameTime;
                java.util.List<java.lang.reflect.Field> dayCands = new java.util.ArrayList<>();
                java.util.List<java.lang.reflect.Field> gameCands = new java.util.ArrayList<>();
                Class<?> cls = ldc;
                while (cls != null && cls != Object.class) {
                    for (java.lang.reflect.Field f : cls.getDeclaredFields()) {
                        if (f.getType() != long.class || Modifier.isStatic(f.getModifiers())) continue;
                        try {
                            f.setAccessible(true);
                            long val = f.getLong(levelData);
                            if (val == dayTime) dayCands.add(f);
                            if (val == gameTime) gameCands.add(f);
                        } catch (Exception ignored) {
                        }
                    }
                    cls = cls.getSuperclass();
                }
                dayCands.removeAll(gameCands);
                if (!dayCands.isEmpty()) {
                    cachedLevelDataDayTimeField = dayCands.get(0);
                } else {
                    for (java.lang.reflect.Field f : gameCands) {
                        String n = f.getName();
                        if (n.contains("dayTime") || n.contains("DayTime") || n.contains("m_46468")) {
                            cachedLevelDataDayTimeField = f;
                            break;
                        }
                    }
                }
                for (java.lang.reflect.Field f : gameCands) {
                    String n = f.getName();
                    if (n.contains("gameTime") || n.contains("GameTime") || n.contains("m_46467")) {
                        cachedLevelDataGameTimeField = f;
                        break;
                    }
                }
                if (cachedLevelDataGameTimeField == null) {
                    for (java.lang.reflect.Field f : gameCands) {
                        if (f != cachedLevelDataDayTimeField) {
                            cachedLevelDataGameTimeField = f;
                            break;
                        }
                    }
                }
                if (!freezeLevelDataDiag) {
                    freezeLevelDataDiag = true;
                    System.out.println("[LOS] freezeLevelData cache: dayField="
                            + (cachedLevelDataDayTimeField != null ? cachedLevelDataDayTimeField.getDeclaringClass().getName() + "." + cachedLevelDataDayTimeField.getName() : "null")
                            + " gameField="
                            + (cachedLevelDataGameTimeField != null ? cachedLevelDataGameTimeField.getDeclaringClass().getName() + "." + cachedLevelDataGameTimeField.getName() : "null")
                            + " levelDataClass=" + ldc.getName()
                            + " dayTime=" + dayTime + " gameTime=" + gameTime
                            + " dayCands=" + dayCands.size() + " gameCands=" + gameCands.size());
                }
            }
            if (cachedLevelDataDayTimeField != null) {
                cachedLevelDataDayTimeField.setLong(levelData, LoveOFSzhSword.TimeStopDayTime);
            }
            if (cachedLevelDataGameTimeField != null) {
                cachedLevelDataGameTimeField.setLong(levelData, LoveOFSzhSword.TimeStopGameTime);
            }
        } catch (Exception ignored) {
        }
    }

    public static void syncInterpolationFields(net.minecraft.world.entity.Entity entity) {
        entity.xOld = entity.getX();
        entity.yOld = entity.getY();
        entity.zOld = entity.getZ();
        entity.yRotO = entity.getYRot();
        entity.xRotO = entity.getXRot();
        if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
            living.yBodyRotO = living.yBodyRot;
            living.yHeadRotO = living.yHeadRot;
            living.oAttackAnim = living.attackAnim;

            try {
                // walkAnimation 内部字段 native 优先写 float，反射兜底
                Object walkAnimation = living.walkAnimation;
                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(walkAnimation, "position", 0.0F);
                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(walkAnimation, "speed", 0.0F);
                    com.lx.loveofszh.jni.NativeUnsafe.putFloatField(walkAnimation, "speedOld", 0.0F);
                } else {
                    Class<?> cls = living.walkAnimation.getClass();
                    Field posField = cls.getDeclaredField("position");
                    posField.setAccessible(true);
                    posField.setFloat(living.walkAnimation, 0.0F);
                    Field speedField = cls.getDeclaredField("speed");
                    speedField.setAccessible(true);
                    speedField.setFloat(living.walkAnimation, 0.0F);
                    Field speedOldField = cls.getDeclaredField("speedOld");
                    speedOldField.setAccessible(true);
                    speedOldField.setFloat(living.walkAnimation, 0.0F);
                }
            } catch (Exception ignored) {
            }

            try {
                // 读值 native 优先（getFloatField），写入走 setFieldUnsafe
                if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                    float runVal = com.lx.loveofszh.jni.NativeUnsafe.getFloatField(living, "run");
                    EntityUtil.setFieldUnsafe(living, "oRun", runVal);
                    float animStepVal = com.lx.loveofszh.jni.NativeUnsafe.getFloatField(living, "animStep");
                    EntityUtil.setFieldUnsafe(living, "animStepO", animStepVal);
                    float swimVal = com.lx.loveofszh.jni.NativeUnsafe.getFloatField(living, "swimAmount");
                    EntityUtil.setFieldUnsafe(living, "swimAmountO", swimVal);
                } else {
                    Class<?> lc = net.minecraft.world.entity.LivingEntity.class;

                    Field runField = lc.getDeclaredField("run");
                    runField.setAccessible(true);
                    EntityUtil.setFieldUnsafe(living, "oRun", runField.getFloat(living));

                    Field animStepField = lc.getDeclaredField("animStep");
                    animStepField.setAccessible(true);
                    EntityUtil.setFieldUnsafe(living, "animStepO", animStepField.getFloat(living));

                    Field swimField = lc.getDeclaredField("swimAmount");
                    swimField.setAccessible(true);
                    Field swimOField = lc.getDeclaredField("swimAmountO");
                    swimOField.setAccessible(true);
                    swimOField.setFloat(living, swimField.getFloat(living));
                }
            } catch (Exception ignored) {
            }
        }
    }


    // ==================== Mixin 处理器辅助（供注入处理器调用，不能放在 mixin 容器类里） ====================
    // Mixin 框架规定：注入到目标类的处理器代码不得直接引用 mixin 容器类（转换后该类无正常形态，
    // 运行时加载即抛 IllegalClassLoadError: cannot be referenced directly）。
    // 处理器需要的公共辅助方法必须放在本类（普通类）中。

    /**
     * 判断是否为 supersteve 的 endofplz_lite / endoftwdr 反SS物品。
     */
    public static boolean isEndOfPlzItem(ItemStack stack) {
        try {
            net.minecraft.resources.ResourceLocation key =
                    net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
            if (key == null) return false;
            String ns = key.getNamespace();
            String p = key.getPath();
            return ("supersteve".equals(ns) || "plzlizi".equals(ns) || "plz".equals(ns))
                    && ("endofplz_lite".equals(p) || "endoftwdr".equals(p));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 调用栈中是否含敌方包（LOSCore.ENEMY_PREFIXES 统一扫描黑名单）的代码帧。
     */
    public static boolean isEnemyCaller() {
        try {
            String[] prefixes = LOSCore.ENEMY_PREFIXES;
            if (prefixes == null || prefixes.length == 0) return false;
            Class<?> c = com.lx.loveofszh.bytecode.FastStack.firstCaller(1, 64, cc -> {
                String n = cc.getName();
                for (String p : prefixes) {
                    if (n.startsWith(p)) return true;
                }
                return false;
            });
            return c != null;
        } catch (Throwable ignored) {
        }
        return false;
    }
}
