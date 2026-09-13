package com.lx.loveofszh.client.render.cosmic;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.ChainedJsonException;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.GsonHelper;

import java.io.IOException;

public class LOSShaderInstance extends ShaderInstance {
    private LOSCosmicUniform cosmicuvsUniform;

    public LOSShaderInstance(ResourceProvider resourceProvider, ResourceLocation loc, VertexFormat format) throws IOException {
        super(resourceProvider, loc, format);
    }

    @Override
    public void parseUniformNode(JsonElement json) throws ChainedJsonException {
        JsonObject obj = GsonHelper.convertToJsonObject(json, "uniform");
        String name = GsonHelper.getAsString(obj, "name");
        if ("cosmicuvs".equals(name)) {
            int count = GsonHelper.getAsInt(obj, "count");
            LOSCosmicUniform uniform = new LOSCosmicUniform(name, count, this);
            if (obj.has("values")) {
                JsonArray jsonValues = GsonHelper.getAsJsonArray(obj, "values");
                float[] values = new float[count];
                for (int i = 0; i < Math.min(jsonValues.size(), count); i++) {
                    values[i] = GsonHelper.convertToFloat(jsonValues.get(i), "value");
                }
                if (count > 1 && jsonValues.size() == 1) {
                    for (int i = 1; i < count; i++) {
                        values[i] = values[0];
                    }
                }
                uniform.set(values);
            }
            this.uniforms.add(uniform);
            this.cosmicuvsUniform = uniform;
            return;
        }
        super.parseUniformNode(json);
    }

    @Override
    public Uniform getUniform(String name) {
        if ("cosmicuvs".equals(name) && this.cosmicuvsUniform != null) {
            return this.cosmicuvsUniform;
        }
        return super.getUniform(name);
    }
}
