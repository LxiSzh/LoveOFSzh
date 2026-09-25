package com.lx.loveofszh.init;


import com.lx.loveofszh.Loveofszh;
import com.lx.loveofszh.item.*;
import net.minecraft.world.item.Item;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public class LOSItems {
    public static final DeferredRegister<Item> REGISTRY = DeferredRegister.create(ForgeRegistries.ITEMS, Loveofszh.MODID);
    public static final RegistryObject<Item> LOVEOFSZH = REGISTRY.register("loveofszh",
            LoveOFSzhSword::new);
    public static final RegistryObject<Item> DEATHITEM = REGISTRY.register("deathitem",
            DeathItem::new);
    public static final RegistryObject<Item> DEATHITEM1 = REGISTRY.register("deathitem1",
            DeathItem1::new);
    public static final RegistryObject<Item> DEATHITEM2 = REGISTRY.register("deathitem2",
            DeathItem2::new);
    public static final RegistryObject<Item> SET_HEALTH_ITEM = REGISTRY.register("set_health_item",
            SetHealthItem::new);
    public static final RegistryObject<Item> TEST_ATTACK_ITEM = REGISTRY.register("test_attack_item",
            TestAttackItem::new);
    public static final RegistryObject<Item> LX_ENTITY_SPAWN_EGG = REGISTRY.register("lx_entity_spawn_egg",
            () -> new LxSpawnEggItem(new Item.Properties()));
    public static final RegistryObject<Item> JAVA_EDITOR = REGISTRY.register("java_editor",
            JavaEditorItem::new);
}