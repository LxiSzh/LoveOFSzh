package com.lx.loveofszh.client.render.cosmic;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import java.util.HashMap;
import java.util.Map;
public class LOSModels {
    public static final Map<ResourceLocation, BlockModel> LOAD_MODELS = java.util.Collections.synchronizedMap(new HashMap<>());
    public static final Map<ResourceLocation, LOSIBakedModelRenderer> LOAD_ITEM_MODELS = java.util.Collections.synchronizedMap(new HashMap<>());
    public static void registerModel(ResourceLocation loc, BlockModel model) {
        LOAD_MODELS.put(loc, model);
    }
    public static void registerItemModel(ResourceLocation loc, LOSIBakedModelRenderer renderer) {
        LOAD_ITEM_MODELS.put(loc, renderer);
    }
    public static void unregisterModel(ResourceLocation loc) {
        LOAD_MODELS.remove(loc);
    }
    public static void unregisterItemModel(ResourceLocation loc) {
        LOAD_ITEM_MODELS.remove(loc);
    }
    public static void clearAllModels() {
        LOAD_MODELS.clear();
        LOAD_ITEM_MODELS.clear();
    }
    public static void registerModels(IEventBus modEventBus) {
        modEventBus.addListener(LOSModels::onRegisterGeometryLoaders);
    }
    @SubscribeEvent
    public static void onRegisterGeometryLoaders(ModelEvent.RegisterGeometryLoaders event) {
        event.register("cosmic", new LOSGeometryLoaderCosmic());
    }
}
