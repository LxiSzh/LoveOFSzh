package com.lx.loveofszh.client.render.cosmic;

import com.lx.loveofszh.service.LOSTrace;
import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Skeleton;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模型替换器：把所有 Entity 的渲染模型统一替换为 pig / player / creeper 等目标模型。
 * <p>
 * 原理：不替换 EntityRenderDispatcher 的注册表，而是在 Util#dispatcherRender
 * （MixinNext 已接管 EntityRenderDispatcher#render 全方法体）里把 renderer 换成
 * 本类的 SwapRenderer。SwapRenderer 内部持有"目标模型假实体"（pig/creeper/... 实例），
 * 每帧把真实实体的位置/朝向/动画参数拷到假实体上，再调用目标模型的原版 renderer 渲染。
 * <p>
 * 指令（CommandInit）：/LOS ModelModify Model <pig|player|creeper|zombie|skeleton|
 * villager|sheep|chicken|ender_dragon|off>   /LOS ModelModify Player <true|false>
 */
public final class EntityModelSwapper {

    /**
     * 快捷候选模型名（不含 off）。除 player 需特殊构造外，其余均可按注册 ID 解析；
     * 本表同时用于指令 tab 补全。未列入的任意实体注册 ID（如 minecraft:cow）同样可用。
     */
    public static final String[] MODEL_NAMES = {
            "pig", "player", "creeper", "zombie", "skeleton", "villager", "sheep", "chicken",
            "ender_dragon", "cow", "mooshroom", "horse", "donkey", "mule", "llama",
            "trader_llama", "wolf", "cat", "ocelot", "fox", "axolotl", "bee", "parrot",
            "rabbit", "turtle", "dolphin", "squid", "glow_squid", "cod", "salmon", "slime",
            "magma_cube", "spider", "cave_spider", "blaze", "ghast", "wither", "warden",
            "iron_golem", "snow_golem", "enderman", "shulker", "phantom", "vex", "witch",
            "guardian", "elder_guardian", "evoker", "pillager", "vindicator", "ravager",
            "hoglin", "zoglin", "strider", "goat", "panda", "polar_bear", "frog", "tadpole",
            "allay", "camel", "sniffer", "bat", "silverfish", "endermite", "husk", "stray",
            "drowned", "zombie_villager", "wither_skeleton", "zombie_horse", "skeleton_horse"
    };

    /**
     * 当前生效模型；null = 关闭。
     */
    public static volatile String MODEL = null;

    /**
     * 玩家（Player 子类）是否也替换；默认 false（自己保持原样）。
     */
    public static volatile boolean INCLUDE_PLAYERS = false;

    private static final Map<String, FakeState> CACHE = new ConcurrentHashMap<>();
    private static volatile EntityRenderer<?> swapRenderer;
    private static volatile boolean contextFailed;

    /**
     * srg 免疫的动画时钟：游戏以 srg 命名运行（字段名是 f_xxxxx_），
     * 反射按官方名找 tickCount 等必然失败（23:34 生产实测腿伸长/Q弹全哑火）。
     * 动画改用墙上时钟驱动，返回 tick 当量（50ms ≈ 1 tick）。
     */
    static float animTime() {
        return (System.currentTimeMillis() % 5_000_000L) / 50.0F;
    }

    private EntityModelSwapper() {
    }

    public static boolean isEnabled() {
        return MODEL != null;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean ENGAGE_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * 两条 mixin 路径各自调用一次，输出谁真正接管了替换（诊断用）。
     */
    public static void logEngaged(String owner) {
        if (ENGAGE_LOGGED.compareAndSet(false, true)) {
            System.out.println("[LOS] ModelSwap engaged by " + owner
                    + ": model=" + MODEL + " bounce=" + BOUNCE);
        }
    }

    /**
     * 是否需要替换该实体的模型。
     */
    public static boolean shouldSwap(Entity e) {
        String m = MODEL;
        if (m == null) return false;
        if (!INCLUDE_PLAYERS && e instanceof Player) return false;
        return e.level() != null && e.level().isClientSide();
    }

    /**
     * 设置模型；off/null 关闭；非法名称忽略并返回 false。
     * 接受快捷候选名或任意实体注册 ID（如 minecraft:cow）。
     */
    public static boolean setModel(String name) {
        if (name == null || name.equalsIgnoreCase("off")) {
            MODEL = null;
            return true;
        }
        for (String n : MODEL_NAMES) {
            if (n.equalsIgnoreCase(name)) {
                MODEL = n;
                return true;
            }
        }
        // 非候选名 → 尝试按注册 ID 解析（支持任意 mod 实体）
        if (isKnownModel(name)) {
            MODEL = name;
            return true;
        }
        return false;
    }

    /**
     * 名称是否可解析为可渲染实体：候选名 或 注册表中存在的实体 ID。
     */
    private static boolean isKnownModel(String name) {
        try {
            net.minecraft.resources.ResourceLocation rl =
                    net.minecraft.resources.ResourceLocation.tryParse(name);
            if (rl == null) return false;
            net.minecraft.world.entity.EntityType<?> type =
                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.get(rl);
            return type != null && type != EntityType.PLAYER;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 获取替换用 renderer（懒初始化单例；初始化失败返回 null，功能静默失效）。
     */
    @SuppressWarnings("unchecked")
    public static EntityRenderer<?> getSwapRenderer() {
        EntityRenderer<?> r = swapRenderer;
        if (r == null && !contextFailed) {
            synchronized (EntityModelSwapper.class) {
                r = swapRenderer;
                if (r == null && !contextFailed) {
                    try {
                        Minecraft mc = Minecraft.getInstance();
                        EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
                        EntityRendererProvider.Context ctx = buildContext(mc, erd);
                        if (ctx != null) {
                            swapRenderer = r = new SwapRenderer(ctx);
                        } else {
                            contextFailed = true;
                        }
                    } catch (Throwable t) {
                        contextFailed = true;
                        System.out.println("[LOS] ModelSwap: swap renderer build FAILED: " + t);
                    }
                }
            }
        } else {
            return r;
        }
        System.out.println("[LOS] ModelSwap: swap renderer ready (class="
                + (r != null ? r.getClass().getName() : "null") + ")");
        return r;
    }

    private static EntityRendererProvider.Context buildContext(Minecraft mc, EntityRenderDispatcher erd) {
        // 1.20.1 的 EntityRendererProvider$Context 是 public 类 + public 构造器（7 参），直接构造。
        try {
            return new EntityRendererProvider.Context(
                    erd,
                    mc.getItemRenderer(),
                    mc.getBlockRenderer(),
                    mc.gameRenderer.itemInHandRenderer,
                    mc.getResourceManager(),
                    mc.getEntityModels(),
                    mc.font);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Entity createFake(String model, Level level) {
        switch (model) {
            case "pig":
                return new Pig(EntityType.PIG, level);
            case "creeper":
                return new Creeper(EntityType.CREEPER, level);
            case "zombie":
                return new Zombie(EntityType.ZOMBIE, level);
            case "skeleton":
                return new Skeleton(EntityType.SKELETON, level);
            case "villager":
                return new Villager(EntityType.VILLAGER, level);
            case "sheep":
                return new Sheep(EntityType.SHEEP, level);
            case "chicken":
                return new Chicken(EntityType.CHICKEN, level);
            case "ender_dragon":
                return new EnderDragon(EntityType.ENDER_DRAGON, level);
            case "player":
                // AbstractClientPlayer 在 1.20.1 是抽象类，用 RemotePlayer（多人联机远端玩家）
                // 作假实体：构造简单、皮肤/模型管线完整。
                return new RemotePlayer((ClientLevel) level,
                        new GameProfile(java.util.UUID.randomUUID(), ""));
            default:
                // 其余候选按实体注册 ID 动态创建（含任意 mod 实体）
                return createFromRegistry(model, level);
        }
    }

    /**
     * 按注册 ID 创建假实体：支持 "cow" / "minecraft:cow" / 任意 mod 实体 id。
     * com.lx.* 实体排除（构造有副作用），player 由上方分支处理。
     */
    private static Entity createFromRegistry(String name, Level level) {
        try {
            net.minecraft.resources.ResourceLocation rl =
                    net.minecraft.resources.ResourceLocation.tryParse(name);
            if (rl == null) return null;
            net.minecraft.world.entity.EntityType<?> type =
                    net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.get(rl);
            if (type == null || type == EntityType.PLAYER) return null;
            Entity e = type.create(level);
            if (e != null && e.getClass().getName().startsWith("com.lx.")) return null;
            return e;
        } catch (Throwable t) {
            return null;
        }
    }

    private static FakeState ensureFake(Entity real, String model) {
        FakeState fs = CACHE.get(model);
        if (fs != null && fs.entity.level() == real.level()) return fs;
        try {
            Entity fake = createFake(model, real.level());
            if (fake == null) return null;
            EntityRenderDispatcher erd = Minecraft.getInstance().getEntityRenderDispatcher();
            EntityRenderer<?> target = erd.getRenderer(fake);
            if (target == null) return null;
            FakeState nf = new FakeState(fake, target);
            CACHE.put(model, nf);
            return nf;
        } catch (Throwable t) {
            return null;
        }
    }

    // ===== Q弹：整体挤压拉伸（自动拉伸→恢复→压扁循环，默认开） =====
    public static volatile boolean BOUNCE = true;
    /**
     * 挤压幅度（正常高度的 ±100%：0% 压扁 ↔ 200% 拉长）。
     */
    private static final float BOUNCE_AMP = 1.0F;
    /**
     * 挤压角速度（rad/tick，0.4 ≈ 0.78s 一个完整周期）。
     */
    private static final float BOUNCE_SPEED = 0.4F;

    private static final class FakeState {
        final Entity entity;
        final EntityRenderer<?> renderer;

        FakeState(Entity entity, EntityRenderer<?> renderer) {
            this.entity = entity;
            this.renderer = renderer;
        }
    }

    /**
     * 替换 renderer：把真实实体的姿态拷给目标模型假实体并委托原版渲染。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static final class SwapRenderer extends EntityRenderer<Entity> {
        SwapRenderer(EntityRendererProvider.Context context) {
            super(context);
            this.shadowRadius = 0.5F;
        }

        @Override
        public net.minecraft.resources.ResourceLocation getTextureLocation(Entity entity) {
            // 本 renderer 不直接采样贴图（渲染委托给目标模型的原版 renderer），返回占位即可。
            return new net.minecraft.resources.ResourceLocation("textures/entity/pig/pig.png");
        }

        private long lastLog;

        @Override
        public void render(Entity real, float yRot, float partialTick,
                           PoseStack stack, MultiBufferSource buffers, int light) {
            String model = MODEL;
            if (model == null) return;
            FakeState fs = ensureFake(real, model);
            if (fs == null) return;
            Entity fake = fs.entity;
            long nowMs = System.currentTimeMillis();
            if (nowMs - lastLog > 1000) {
                lastLog = nowMs;
                System.out.println("[LOS] ModelSwap render: model=" + model
                        + " fake=" + fake.getClass().getSimpleName()
                        + " bounce=" + BOUNCE
                        + " loader=" + EntityModelSwapper.class.getClassLoader());
            }

            try {
                // 位置/朝向（全部走公共 API，reobfJar 已做 srg 重映射，生产环境可用）
                fake.xOld = real.xOld;
                fake.yOld = real.yOld;
                fake.zOld = real.zOld;
                fake.setPos(real.getX(), real.getY(), real.getZ());
                fake.setYRot(real.getYRot());
                fake.setXRot(real.getXRot());
                fake.setOnGround(real.onGround());
                fake.setInvisible(false);
                if (real instanceof LivingEntity rl && fake instanceof LivingEntity fl) {
                    fl.setPose(rl.getPose());
                    fl.setShiftKeyDown(real.isShiftKeyDown());
                    fl.setSprinting(real.isSprinting());
                }
                // 名称标签：沿用真实实体（无名字的玩家模型由原版 shouldShowName 规则压制）
                fake.setCustomName(real.getCustomName());
                fake.setCustomNameVisible(real.isCustomNameVisible());

                // 动画时钟：墙上时钟（srg 下反射读 tickCount 必失败）
                float animTime = animTime();

                // Q弹：整体挤压拉伸（PoseStack 缩放，体积守恒果冻感；
                // 在 dispatcherRender 的 pushPose/translate 之后，围绕脚下原点伸缩）
                // sy ∈ [0, 2]（±100%）；压扁端 sxz 封顶 3.0 防止体积守恒在 sy→0 时爆炸
                if (BOUNCE) {
                    float sy = 1.0F + BOUNCE_AMP * (float) Math.sin(animTime * BOUNCE_SPEED);
                    float sxz = 1.0F / (float) Math.sqrt(Math.max(sy, 1.0F / 9.0F));
                    stack.scale(sxz, sy, sxz);
                }

                ((EntityRenderer) fs.renderer).render(fake, yRot, partialTick, stack, buffers, light);
            } catch (Throwable ignored) {
                LOSTrace.swallowed("EntityModelSwapper.getTextureLocation", ignored);
            }
        }
    }
}
