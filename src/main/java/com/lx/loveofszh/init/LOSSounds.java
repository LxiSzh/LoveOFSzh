package com.lx.loveofszh.init;

import com.lx.loveofszh.Loveofszh;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public class LOSSounds {
    public static final DeferredRegister<SoundEvent> REGISTRY =
            DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, Loveofszh.MODID);
    public static final RegistryObject<SoundEvent> TITANPUNCH1 = REGISTRY.register("titanpunch1",
            () -> new SoundEvent(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "titanpunch1"), 16.0F, true));
    public static final RegistryObject<SoundEvent> TITANPUNCH2 = REGISTRY.register("titanpunch2",
            () -> new SoundEvent(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "titanpunch2"), 16.0F, true));
    public static final RegistryObject<SoundEvent> TITANSWING = REGISTRY.register("titanswing",
            () -> new SoundEvent(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "titanswing"), 16.0F, true));
    public static final RegistryObject<SoundEvent> TURRETSHOOT = REGISTRY.register("turretshoot",
            () -> new SoundEvent(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "turretshoot"), 16.0F, true));
    public static final RegistryObject<SoundEvent> SLASHFLESH = REGISTRY.register("slashflesh",
            () -> new SoundEvent(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "slashflesh"), 16.0F, true));
    public static final RegistryObject<SoundEvent> TITANCREATION = REGISTRY.register("titancreation",
            () -> new SoundEvent(ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "titancreation"), 16.0F, true));
}