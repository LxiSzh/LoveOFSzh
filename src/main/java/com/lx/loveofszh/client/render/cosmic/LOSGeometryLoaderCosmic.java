package com.lx.loveofszh.client.render.cosmic;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.model.geometry.IGeometryBakingContext;
import net.minecraftforge.client.model.geometry.IGeometryLoader;
import net.minecraftforge.client.model.geometry.IUnbakedGeometry;
import java.util.function.Function;
public class LOSGeometryLoaderCosmic implements IGeometryLoader<LOSGeometryLoaderCosmic.ModelGeometryCosmic> {
    @Override
    public ModelGeometryCosmic read(JsonObject jsonObject, JsonDeserializationContext deserializationContext) throws JsonParseException {
        jsonObject.remove("loader");
        BlockModel blockModel = BlockModel.fromString(jsonObject.toString());
        if (!jsonObject.has("cosmic") || !jsonObject.get("cosmic").isJsonObject()) {
            throw new JsonParseException("Missing 'cosmic' object in model JSON");
        }
        JsonObject cosmic = jsonObject.getAsJsonObject("cosmic");
        String maskTexture = net.minecraft.util.GsonHelper.getAsString(cosmic, "mask");
        return new ModelGeometryCosmic(blockModel, ResourceLocation.tryParse(maskTexture));
    }
    public static class ModelGeometryCosmic implements IUnbakedGeometry<ModelGeometryCosmic>, LOSIBakedModelRenderer {
        private final BlockModel blockModel;
        private final ResourceLocation maskTexture;
        public ModelGeometryCosmic(BlockModel baseModel, ResourceLocation maskTexture) {
            this.blockModel = baseModel;
            this.maskTexture = maskTexture;
        }
        @Override
        public void resolveParents(Function<ResourceLocation, UnbakedModel> modelGetter, IGeometryBakingContext context) {
            this.blockModel.resolveParents(modelGetter);
        }
        @Override
        public BakedModel bake(IGeometryBakingContext context, ModelBaker baker, Function<Material, TextureAtlasSprite> spriteGetter, ModelState modelState, ItemOverrides overrides, ResourceLocation modelLocation) {
            BakedModel bakedModel = this.blockModel.bake(baker, this.blockModel, spriteGetter, modelState, modelLocation, true);
            return new LOSBakedModelCosmic(bakedModel, this.maskTexture);
        }
        @Override
        public BakedModel getBakedModel(BakedModel bakedModel) {
            return new LOSBakedModelCosmic(bakedModel, this.maskTexture);
        }
    }
}
