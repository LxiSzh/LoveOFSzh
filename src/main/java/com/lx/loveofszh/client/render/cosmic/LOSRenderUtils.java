package com.lx.loveofszh.client.render.cosmic;

import com.mojang.math.Transformation;
import net.minecraft.client.renderer.block.model.*;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.model.SimpleModelState;

import java.util.LinkedList;
import java.util.List;
import java.util.Map.Entry;

public class LOSRenderUtils {
    public static final ItemModelGenerator ITEM_MODEL_GENERATOR = new ItemModelGenerator();
    public static final FaceBakery FACE_BAKERY = new FaceBakery();
    private static final ResourceLocation COSMIC_LOCATION = ResourceLocation.tryBuild("loveofszh", "cosmic");

    public static List<BakedQuad> bakeItem(TextureAtlasSprite... sprites) {
        return bakeItem(Transformation.identity(), sprites);
    }

    public static List<BakedQuad> bakeItem(Transformation state, TextureAtlasSprite... sprites) {
        List<BakedQuad> quads = new LinkedList<>();
        for (int i = 0; i < sprites.length; ++i) {
            TextureAtlasSprite sprite = sprites[i];
            List<BlockElement> unbaked = ITEM_MODEL_GENERATOR.processFrames(i, "layer" + i, sprite.contents());
            for (BlockElement element : unbaked) {
                for (Entry<Direction, BlockElementFace> directionBlockElementFaceEntry : element.faces.entrySet()) {
                    quads.add(FACE_BAKERY.bakeQuad(element.from, element.to, directionBlockElementFaceEntry.getValue(), sprite, directionBlockElementFaceEntry.getKey(), new SimpleModelState(state), element.rotation, element.shade, COSMIC_LOCATION));
                }
            }
        }
        return quads;
    }
}
