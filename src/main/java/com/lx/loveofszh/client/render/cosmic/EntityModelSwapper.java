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


public final class EntityModelSwapper {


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


    public static volatile String MODEL = null;


    public static volatile boolean INCLUDE_PLAYERS = false;

    private static final Map<String, FakeState> CACHE = new ConcurrentHashMap<>();
    private static volatile EntityRenderer<?> swapRenderer;
    private static volatile boolean contextFailed;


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


    public static void logEngaged(String owner) {
        if (ENGAGE_LOGGED.compareAndSet(false, true)) {
            System.out.println("[LOS] ModelSwap engaged by " + owner
                    + ": model=" + MODEL + " bounce=" + BOUNCE);
        }
    }


    public static boolean shouldSwap(Entity e) {
        String m = MODEL;
        if (m == null) return false;
        if (!INCLUDE_PLAYERS && e instanceof Player) return false;
        return e.level() != null && e.level().isClientSide();
    }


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

        if (isKnownModel(name)) {
            MODEL = name;
            return true;
        }
        return false;
    }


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


                return new RemotePlayer((ClientLevel) level,
                        new GameProfile(java.util.UUID.randomUUID(), ""));
            default:

                return createFromRegistry(model, level);
        }
    }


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


    public static volatile boolean BOUNCE = true;


    private static final float BOUNCE_AMP = 1.0F;


    private static final float BOUNCE_SPEED = 0.4F;

    private static final class FakeState {
        final Entity entity;
        final EntityRenderer<?> renderer;

        FakeState(Entity entity, EntityRenderer<?> renderer) {
            this.entity = entity;
            this.renderer = renderer;
        }
    }


    @SuppressWarnings({"unchecked", "rawtypes"})
    public static final class SwapRenderer extends EntityRenderer<Entity> {
        SwapRenderer(EntityRendererProvider.Context context) {
            super(context);
            this.shadowRadius = 0.5F;
        }

        @Override
        public net.minecraft.resources.ResourceLocation getTextureLocation(Entity entity) {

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

                fake.setCustomName(real.getCustomName());
                fake.setCustomNameVisible(real.isCustomNameVisible());


                float animTime = animTime();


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
