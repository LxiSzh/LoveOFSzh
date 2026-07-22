package com.lx.loveofszh.client.render.cosmic;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import java.io.IOException;
public class LOSShaders {
    public static ShaderInstance cosmicShader;
    public static Uniform timeUniform;
    public static Uniform yawUniform;
    public static Uniform pitchUniform;
    public static Uniform externalScaleUniform;
    public static Uniform opacityUniform;
    public static Uniform cosmicuvsUniform;
    public static boolean cosmicInventoryRender;
    public static float[] COSMIC_UVS = new float[40];
    public static TextureAtlasSprite[] COSMIC_SPRITES = new TextureAtlasSprite[10];
    public static TextureAtlasSprite WHITE_SPRITE;
    public static void registerShaders(IEventBus modEventBus) {
        modEventBus.addListener(LOSShaders::onRegisterShaders);
        modEventBus.addListener(LOSShaders::onTextureStitchPost);
    }
    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) {
        try {
            if (cosmicShader != null) {
                try {
                    cosmicShader.close();
                } catch (Throwable ignored) {
                }
                cosmicShader = null;
            }
            event.registerShader(new LOSShaderInstance(event.getResourceProvider(), ResourceLocation.tryBuild("loveofszh", "cosmic"), DefaultVertexFormat.BLOCK), shader -> {
                cosmicShader = shader;
                timeUniform = cosmicShader.getUniform("time");
                yawUniform = cosmicShader.getUniform("yaw");
                pitchUniform = cosmicShader.getUniform("pitch");
                externalScaleUniform = cosmicShader.getUniform("externalScale");
                opacityUniform = cosmicShader.getUniform("opacity");
                cosmicuvsUniform = cosmicShader.getUniform("cosmicuvs");
                System.out.println("[LOS] Cosmic shader registered successfully, uniforms: time=" + (timeUniform != null) + " yaw=" + (yawUniform != null) + " cosmicuvs=" + (cosmicuvsUniform != null));
            });
        } catch (IOException e) {
            System.err.println("[LOS] Failed to register cosmic shader: " + e.getMessage());
            e.printStackTrace();
        } catch (Exception e) {
            System.err.println("[LOS] Error registering cosmic shader: " + e.getMessage());
            e.printStackTrace();
        }
    }
    @SubscribeEvent
    public static void onTextureStitchPost(TextureStitchEvent.Post event) {
        if (event.getAtlas().location().equals(InventoryMenu.BLOCK_ATLAS)) {
            System.out.println("[LOS] TextureStitchEvent.Post fired, registering cosmic sprites");
            for (int i = 0; i < COSMIC_SPRITES.length; i++) {
                COSMIC_SPRITES[i] = event.getAtlas().getSprite(ResourceLocation.tryBuild("loveofszh", "shader/cosmic_" + i));
                LOSShaders.COSMIC_UVS[i * 4 + 0] = COSMIC_SPRITES[i].getU0();
                LOSShaders.COSMIC_UVS[i * 4 + 1] = COSMIC_SPRITES[i].getV0();
                LOSShaders.COSMIC_UVS[i * 4 + 2] = COSMIC_SPRITES[i].getU1();
                LOSShaders.COSMIC_UVS[i * 4 + 3] = COSMIC_SPRITES[i].getV1();
                System.out.println("[LOS] Cosmic sprite " + i + ": u0=" + COSMIC_SPRITES[i].getU0() + " v0=" + COSMIC_SPRITES[i].getV0() + " u1=" + COSMIC_SPRITES[i].getU1() + " v1=" + COSMIC_SPRITES[i].getV1());
            }
            WHITE_SPRITE = event.getAtlas().getSprite(ResourceLocation.tryBuild("loveofszh", "misc/white"));
            System.out.println("[LOS] White sprite registered: " + (WHITE_SPRITE != null));
        }
    }
}