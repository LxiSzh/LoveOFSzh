package com.lx.loveofszh.item;

import com.lx.loveofszh.util.ClassTool;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ambient.AmbientCreature;
import net.minecraft.world.entity.animal.*;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.frog.Frog;
import net.minecraft.world.entity.animal.goat.Goat;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.entity.animal.sniffer.Sniffer;
import net.minecraft.world.entity.boss.EnderDragonPart;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.Npc;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.Snowball;
import net.minecraft.world.entity.projectile.ThrowableProjectile;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.entity.vehicle.ChestBoat;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.lang.reflect.Field;
import java.util.List;
import com.lx.loveofszh.service.LOSTrace;

public class TestAttackItem extends Item {
    public TestAttackItem() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }

    @Override
    public boolean onLeftClickEntity(ItemStack stack, Player player, Entity entity) {
        replaceOne(entity);
        return true;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (level.isClientSide) return InteractionResultHolder.pass(player.getItemInHand(hand));

        AABB box = new AABB(player.blockPosition()).inflate(64);
        List<Entity> nearby = level.getEntitiesOfClass(Entity.class, box,
                e -> !(e instanceof Player) && e.isAlive());

        int count = 0;
        for (Entity e : nearby) {
            replaceOne(e);
            count++;
        }

        return InteractionResultHolder.success(player.getItemInHand(hand));
    }

    private static void replaceOne(Entity entity) {
        Class<?> nearest = findNearestVanilla(entity.getClass());

        Class<?> vanillaClass;
        EntityType<?> vanillaType;

        if (Warden.class.isAssignableFrom(nearest)) {
            vanillaClass = Warden.class;
            vanillaType = EntityType.WARDEN;
        } else if (WitherBoss.class.isAssignableFrom(nearest)) {
            vanillaClass = WitherBoss.class;
            vanillaType = EntityType.WITHER;
        } else if (EnderDragon.class.isAssignableFrom(nearest)) {
            vanillaClass = EnderDragon.class;
            vanillaType = EntityType.ENDER_DRAGON;
        } else if (EnderDragonPart.class.isAssignableFrom(nearest)) {
            return;
        } else if (Zombie.class.isAssignableFrom(nearest)) {
            vanillaClass = Zombie.class;
            vanillaType = EntityType.ZOMBIE;
        } else if (Skeleton.class.isAssignableFrom(nearest)) {
            vanillaClass = Skeleton.class;
            vanillaType = EntityType.SKELETON;
        } else if (Creeper.class.isAssignableFrom(nearest)) {
            vanillaClass = Creeper.class;
            vanillaType = EntityType.CREEPER;
        } else if (Spider.class.isAssignableFrom(nearest)) {
            vanillaClass = Spider.class;
            vanillaType = EntityType.SPIDER;
        } else if (EnderMan.class.isAssignableFrom(nearest)) {
            vanillaClass = EnderMan.class;
            vanillaType = EntityType.ENDERMAN;
        } else if (Slime.class.isAssignableFrom(nearest)) {
            vanillaClass = Slime.class;
            vanillaType = EntityType.SLIME;
        } else if (Witch.class.isAssignableFrom(nearest)) {
            vanillaClass = Witch.class;
            vanillaType = EntityType.WITCH;
        } else if (Blaze.class.isAssignableFrom(nearest)) {
            vanillaClass = Blaze.class;
            vanillaType = EntityType.BLAZE;
        } else if (Ghast.class.isAssignableFrom(nearest)) {
            vanillaClass = Ghast.class;
            vanillaType = EntityType.GHAST;
        } else if (MagmaCube.class.isAssignableFrom(nearest)) {
            vanillaClass = MagmaCube.class;
            vanillaType = EntityType.MAGMA_CUBE;
        } else if (Silverfish.class.isAssignableFrom(nearest)) {
            vanillaClass = Silverfish.class;
            vanillaType = EntityType.SILVERFISH;
        } else if (Guardian.class.isAssignableFrom(nearest)) {
            vanillaClass = Guardian.class;
            vanillaType = EntityType.GUARDIAN;
        } else if (ElderGuardian.class.isAssignableFrom(nearest)) {
            vanillaClass = ElderGuardian.class;
            vanillaType = EntityType.ELDER_GUARDIAN;
        } else if (Evoker.class.isAssignableFrom(nearest)) {
            vanillaClass = Evoker.class;
            vanillaType = EntityType.EVOKER;
        } else if (Vindicator.class.isAssignableFrom(nearest)) {
            vanillaClass = Vindicator.class;
            vanillaType = EntityType.VINDICATOR;
        } else if (Pillager.class.isAssignableFrom(nearest)) {
            vanillaClass = Pillager.class;
            vanillaType = EntityType.PILLAGER;
        } else if (Ravager.class.isAssignableFrom(nearest)) {
            vanillaClass = Ravager.class;
            vanillaType = EntityType.RAVAGER;
        } else if (Vex.class.isAssignableFrom(nearest)) {
            vanillaClass = Vex.class;
            vanillaType = EntityType.VEX;
        } else if (Phantom.class.isAssignableFrom(nearest)) {
            vanillaClass = Phantom.class;
            vanillaType = EntityType.PHANTOM;
        } else if (Drowned.class.isAssignableFrom(nearest)) {
            vanillaClass = Drowned.class;
            vanillaType = EntityType.DROWNED;
        } else if (Husk.class.isAssignableFrom(nearest)) {
            vanillaClass = Husk.class;
            vanillaType = EntityType.HUSK;
        } else if (Stray.class.isAssignableFrom(nearest)) {
            vanillaClass = Stray.class;
            vanillaType = EntityType.STRAY;
        } else if (Zoglin.class.isAssignableFrom(nearest)) {
            vanillaClass = Zoglin.class;
            vanillaType = EntityType.ZOGLIN;
        } else if (Hoglin.class.isAssignableFrom(nearest)) {
            vanillaClass = Hoglin.class;
            vanillaType = EntityType.HOGLIN;
        } else if (Piglin.class.isAssignableFrom(nearest)) {
            vanillaClass = Piglin.class;
            vanillaType = EntityType.PIGLIN;
        } else if (PiglinBrute.class.isAssignableFrom(nearest)) {
            vanillaClass = PiglinBrute.class;
            vanillaType = EntityType.PIGLIN_BRUTE;
        } else if (ZombifiedPiglin.class.isAssignableFrom(nearest)) {
            vanillaClass = ZombifiedPiglin.class;
            vanillaType = EntityType.ZOMBIFIED_PIGLIN;
        } else if (Monster.class.isAssignableFrom(nearest)) {
            vanillaClass = Zombie.class;
            vanillaType = EntityType.ZOMBIE;
        } else if (PathfinderMob.class.isAssignableFrom(nearest)) {
            vanillaClass = Zombie.class;
            vanillaType = EntityType.ZOMBIE;
        } else if (AbstractHorse.class.isAssignableFrom(nearest)) {
            vanillaClass = Horse.class;
            vanillaType = EntityType.HORSE;
        } else if (Camel.class.isAssignableFrom(nearest)) {
            vanillaClass = Camel.class;
            vanillaType = EntityType.CAMEL;
        } else if (Sniffer.class.isAssignableFrom(nearest)) {
            vanillaClass = Sniffer.class;
            vanillaType = EntityType.SNIFFER;
        } else if (Goat.class.isAssignableFrom(nearest)) {
            vanillaClass = Goat.class;
            vanillaType = EntityType.GOAT;
        } else if (Axolotl.class.isAssignableFrom(nearest)) {
            vanillaClass = Axolotl.class;
            vanillaType = EntityType.AXOLOTL;
        } else if (Frog.class.isAssignableFrom(nearest)) {
            vanillaClass = Frog.class;
            vanillaType = EntityType.FROG;
        } else if (Turtle.class.isAssignableFrom(nearest)) {
            vanillaClass = Turtle.class;
            vanillaType = EntityType.TURTLE;
        } else if (PolarBear.class.isAssignableFrom(nearest)) {
            vanillaClass = PolarBear.class;
            vanillaType = EntityType.POLAR_BEAR;
        } else if (Panda.class.isAssignableFrom(nearest)) {
            vanillaClass = Panda.class;
            vanillaType = EntityType.PANDA;
        } else if (Fox.class.isAssignableFrom(nearest)) {
            vanillaClass = Fox.class;
            vanillaType = EntityType.FOX;
        } else if (Wolf.class.isAssignableFrom(nearest)) {
            vanillaClass = Wolf.class;
            vanillaType = EntityType.WOLF;
        } else if (Ocelot.class.isAssignableFrom(nearest)) {
            vanillaClass = Ocelot.class;
            vanillaType = EntityType.OCELOT;
        } else if (Bee.class.isAssignableFrom(nearest)) {
            vanillaClass = Bee.class;
            vanillaType = EntityType.BEE;
        } else if (Parrot.class.isAssignableFrom(nearest)) {
            vanillaClass = Parrot.class;
            vanillaType = EntityType.PARROT;
        } else if (Dolphin.class.isAssignableFrom(nearest)) {
            vanillaClass = Dolphin.class;
            vanillaType = EntityType.DOLPHIN;
        } else if (WaterAnimal.class.isAssignableFrom(nearest)) {
            vanillaClass = Cod.class;
            vanillaType = EntityType.COD;
        } else if (AmbientCreature.class.isAssignableFrom(nearest)) {
            vanillaClass = net.minecraft.world.entity.ambient.Bat.class;
            vanillaType = EntityType.BAT;
        } else if (Animal.class.isAssignableFrom(nearest)) {
            vanillaClass = Cow.class;
            vanillaType = EntityType.COW;
        } else if (Npc.class.isAssignableFrom(nearest)) {
            vanillaClass = net.minecraft.world.entity.npc.Villager.class;
            vanillaType = EntityType.VILLAGER;
        } else if (Enemy.class.isAssignableFrom(nearest)) {
            vanillaClass = Zombie.class;
            vanillaType = EntityType.ZOMBIE;
        } else if (ArmorStand.class.isAssignableFrom(nearest)) {
            vanillaClass = ArmorStand.class;
            vanillaType = EntityType.ARMOR_STAND;
        } else if (Mob.class.isAssignableFrom(nearest)) {
            vanillaClass = Zombie.class;
            vanillaType = EntityType.ZOMBIE;
        } else if (AbstractArrow.class.isAssignableFrom(nearest)) {
            vanillaClass = net.minecraft.world.entity.projectile.Arrow.class;
            vanillaType = EntityType.ARROW;
        } else if (ThrowableProjectile.class.isAssignableFrom(nearest)) {
            vanillaClass = Snowball.class;
            vanillaType = EntityType.SNOWBALL;
        } else if (Projectile.class.isAssignableFrom(nearest)) {
            vanillaClass = net.minecraft.world.entity.projectile.Arrow.class;
            vanillaType = EntityType.ARROW;
        } else if (AbstractMinecart.class.isAssignableFrom(nearest)) {
            vanillaClass = net.minecraft.world.entity.vehicle.Minecart.class;
            vanillaType = EntityType.MINECART;
        } else if (ChestBoat.class.isAssignableFrom(nearest)) {
            vanillaClass = ChestBoat.class;
            vanillaType = EntityType.CHEST_BOAT;
        } else if (Boat.class.isAssignableFrom(nearest)) {
            vanillaClass = Boat.class;
            vanillaType = EntityType.BOAT;
        } else if (HangingEntity.class.isAssignableFrom(nearest)) {
            vanillaClass = net.minecraft.world.entity.decoration.ItemFrame.class;
            vanillaType = EntityType.ITEM_FRAME;
        } else if (ItemEntity.class.isAssignableFrom(nearest)) {
            vanillaClass = ItemEntity.class;
            vanillaType = EntityType.ITEM;
        } else if (PrimedTnt.class.isAssignableFrom(nearest)) {
            vanillaClass = PrimedTnt.class;
            vanillaType = EntityType.TNT;
        } else if (LivingEntity.class.isAssignableFrom(nearest)) {
            vanillaClass = ArmorStand.class;
            vanillaType = EntityType.ARMOR_STAND;
        } else if (AreaEffectCloud.class.isAssignableFrom(nearest)) {
            vanillaClass = AreaEffectCloud.class;
            vanillaType = EntityType.AREA_EFFECT_CLOUD;
        } else {
            vanillaClass = AreaEffectCloud.class;
            vanillaType = EntityType.AREA_EFFECT_CLOUD;
        }

        ClassTool.replaceClass(entity, vanillaClass);
        ClassTool.replaceEntityType(entity, vanillaType);
        refreshEntityData(entity);
        clearAI(entity);
    }

    private static void refreshEntityData(Entity entity) {
        try {
            net.minecraft.network.syncher.SynchedEntityData newData =
                    new net.minecraft.network.syncher.SynchedEntityData(entity);

            // 字段写值 native 优先，反射兜底
            String[] dataNames = {"entityData", "f_19804_"};
            boolean done = false;
            if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
                for (String name : dataNames) {
                    try {
                        com.lx.loveofszh.jni.NativeUnsafe.putObjectField(entity, name, newData);
                        done = true;
                        break;
                    } catch (Throwable ignored) {
                        LOSTrace.swallowed("TestAttackItem.refreshEntityData", ignored);
                    }
                }
            }
            if (!done) {
                for (String name : dataNames) {
                    try {
                        Field f = Entity.class.getDeclaredField(name);
                        f.setAccessible(true);
                        f.set(entity, newData);
                        break;
                    } catch (Exception ignored) {
                        LOSTrace.swallowed("TestAttackItem.refreshEntityData", ignored);
                    }
                }
            }

            java.lang.reflect.Method defineMethod = Entity.class.getDeclaredMethod("m_8097_");
            defineMethod.setAccessible(true);
            defineMethod.invoke(entity);
        } catch (Exception e) {
            try {
                java.lang.reflect.Method defineMethod = Entity.class.getDeclaredMethod("defineSynchedData");
                defineMethod.setAccessible(true);
                defineMethod.invoke(entity);
            } catch (Exception ignored) {
                LOSTrace.swallowed("TestAttackItem.refreshEntityData", ignored);
            }
        }
    }

    private static void clearAI(Entity entity) {
        if (!(entity instanceof Mob mob)) return;
        try {
            mob.goalSelector.removeAllGoals(goal -> true);
            mob.targetSelector.removeAllGoals(goal -> true);
        } catch (Exception ignored) {
            LOSTrace.swallowed("TestAttackItem.clearAI", ignored);
        }

        // 字段写值 native 优先（putObjectField 自动搜索类层次），反射兜底
        nullMobFields(mob, new String[]{"navigation", "f_21344_"});
        nullMobFields(mob, new String[]{"moveControl", "f_21365_"});
        nullMobFields(mob, new String[]{"lookControl", "f_21364_"});
    }

    private static void nullMobFields(Mob mob, String[] names) {
        if (com.lx.loveofszh.jni.NativeUnsafe.isAvailable()) {
            for (String name : names) {
                try {
                    com.lx.loveofszh.jni.NativeUnsafe.putObjectField(mob, name, null);
                    return;
                } catch (Throwable ignored) {
                    LOSTrace.swallowed("TestAttackItem.nullMobFields", ignored);
                }
            }
        }
        for (String name : names) {
            try {
                Field f = Mob.class.getDeclaredField(name);
                f.setAccessible(true);
                f.set(mob, null);
                return;
            } catch (Exception ignored) {
                LOSTrace.swallowed("TestAttackItem.nullMobFields", ignored);
            }
        }
    }

    private static Class<?> findNearestVanilla(Class<?> cls) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            if (c.getName().startsWith("net.minecraft.world.entity")) {
                return c;
            }
            c = c.getSuperclass();
        }
        return Entity.class;
    }
}