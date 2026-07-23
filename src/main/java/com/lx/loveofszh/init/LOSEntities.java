package com.lx.loveofszh.init;

import com.lx.loveofszh.Loveofszh;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.RainbowLightningBolt;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public class LOSEntities {
    public static final DeferredRegister<EntityType<?>> REGISTRY =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, Loveofszh.MODID);

    public static final RegistryObject<EntityType<?>> LX_ENTITY = REGISTRY.register("lx_entity",
            () -> EntityType.Builder.of(LxEntity::new, MobCategory.MISC)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(32)
                    .updateInterval(3)
                    .build(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "lx_entity").toString()));

    public static final RegistryObject<EntityType<RainbowLightningBolt>> RAINBOW_LIGHTNING = REGISTRY.register("rainbow_lightning",
            () -> EntityType.Builder.of(RainbowLightningBolt::new, MobCategory.MISC)
                    .sized(0.0F, 0.0F)
                    .clientTrackingRange(16)
                    .updateInterval(Integer.MAX_VALUE)
                    .noSave()
                    .build(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "rainbow_lightning").toString()));
}