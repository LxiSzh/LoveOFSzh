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


































    public static volatile boolean NativeAttackMode = false;

    public static volatile boolean DisableWindowEnabled = false;








    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceLocation.tryBuild("loveofszh", "los_sync"), () -> "0", "0"::equals, "0"::equals
    );

    public static int messageID = 0;

    public static boolean init = false;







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








    // ===== 分层实体基础方法调用：Native 自实现 Unsafe/反射 → Java 反射 → 直接调用兜底 =====
    // Attack/Defense 中所有对实体基础方法（setHealth/kill/discard/remove/hurt/die 等）的调用
    // 统一走 callEntityMethod / 各 *Raw 封装：优先 Native 自实现反射（JNI GetMethodID +
    // CallXXXMethod，绕过 Java 层 Unsafe/反射拦截），其次 Java 反射，最后兜底原本的直接调用。









































    // ==================== Native 优先统一封装（反射/Unsafe 全量迁移入口） ====================
    // 模式：NativeUnsafe 优先 → Java 反射兜底。所有对敌方/框架类的字段枚举、
    // 签名查询、偏移读写、数组操作一律走这些封装。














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
