package com.lx.loveofszh.client.render.cosmic;

import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.HashMap;
import java.util.Map;

public class LOSModels {

    public static final Map<ResourceLocation, BlockModel> LOAD_MODELS = new HashMap<>();
    public static final Map<ResourceLocation, LOSIBakedModelRenderer> LOAD_ITEM_MODELS = new HashMap<>();

    public static void registerModels(IEventBus modEventBus) {
        modEventBus.addListener(LOSModels::onRegisterGeometryLoaders);
    }

    @SubscribeEvent
    public static void onRegisterGeometryLoaders(ModelEvent.RegisterGeometryLoaders event) {
        event.register("cosmic", new LOSGeometryLoaderCosmic());
    }
}
