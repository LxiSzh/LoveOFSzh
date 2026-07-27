package com.lx.loveofszh.init;

import com.lx.loveofszh.Loveofszh;
import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.entity.RainbowLightningBolt;
import com.lx.loveofszh.entity.nineonewither.NineOneWitherSkull;
import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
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

    // ===== 91凋灵壳子（从 jzbds.nineonewither 搬入，去掉防御/攻击逻辑） =====
    public static final RegistryObject<EntityType<NinetyOneWither>> NINETY_ONE_WITHER =
            REGISTRY.register("nine_one_wither",
                    () -> EntityType.Builder.<NinetyOneWither>of(NinetyOneWither::new, MobCategory.MISC)
                            .sized(1.5F, 5.833F)
                            .clientTrackingRange(16)
                            .updateInterval(Integer.MAX_VALUE)
                            .build(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "nine_one_wither").toString()));

    public static final RegistryObject<EntityType<NineOneWitherSkull>> NINE_ONE_WITHER_SKULL =
            REGISTRY.register("nine_one_wither_skull",
                    () -> EntityType.Builder.<NineOneWitherSkull>of(
                                    NineOneWitherSkull::new,
                                    MobCategory.MISC)
                            .sized(0.3125F, 0.3125F)
                            .clientTrackingRange(10)
                            .updateInterval(20)
                            .build(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "nine_one_wither_skull").toString())
            );
}