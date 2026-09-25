package com.lx.loveofszh.client.render.cosmic;

import com.lx.loveofszh.client.render.postprocess.LOSMaskRenderer;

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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;

public class LOSShaders {
    private static final Logger LOGGER = LogManager.getLogger("LOS-Bloom");

    public static ShaderInstance cosmicShader;
    public static ShaderInstance rainbowOutlineShader;
    public static ShaderInstance blackholeShader;

    // 后处理 mask 着色器（占位，当前未注册，LOSMaskRenderer 检测 null 跳过）
    public static ShaderInstance maskShader;

    // Bloom 着色器
    public static ShaderInstance blurShader;
    public static ShaderInstance compositeShader;

    public static Uniform timeUniform;
    public static Uniform yawUniform;
    public static Uniform pitchUniform;
    public static Uniform externalScaleUniform;
    public static Uniform opacityUniform;
    public static Uniform cosmicuvsUniform;

    // 彩虹描边着色器 uniforms（视图空间偏移方案）
    public static Uniform centerUniform;
    public static Uniform offsetUniform;
    public static Uniform maskCenterUniform;
    public static Uniform maskOffsetUniform;

    // Bloom uniforms
    public static Uniform directionUniform;
    public static Uniform texelSizeUniform;
    public static Uniform intensityUniform;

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
            event.registerShader(new LOSShaderInstance(event.getResourceProvider(), ResourceLocation.tryBuild("loveofszh", "cosmic"), DefaultVertexFormat.BLOCK), shader -> {
                cosmicShader = shader;
                timeUniform = cosmicShader.getUniform("time");
                yawUniform = cosmicShader.getUniform("yaw");
                pitchUniform = cosmicShader.getUniform("pitch");
                externalScaleUniform = cosmicShader.getUniform("externalScale");
                opacityUniform = cosmicShader.getUniform("opacity");
                cosmicuvsUniform = cosmicShader.getUniform("cosmicuvs");
                cosmicShader.apply();
                System.out.println("[LOS] Cosmic shader registered successfully, uniforms: time=" + (timeUniform != null) + " yaw=" + (yawUniform != null) + " cosmicuvs=" + (cosmicuvsUniform != null));
            });

            // 彩虹描边着色器：纹理只贡献 alpha（裁形状），RGB 完全使用顶点彩虹色
            // 解决 cutout 着色器 vertexColor*textureColor 导致黑轮廓像素把彩虹乘黑的问题
            // 视图空间偏移方案：vsh 内做 ModelViewMat 变换 + XY 偏移，避开 getModelViewMatrix 时机坑
            event.registerShader(new ShaderInstance(event.getResourceProvider(), ResourceLocation.tryBuild("loveofszh", "rainbow_outline"), DefaultVertexFormat.BLOCK), shader -> {
                rainbowOutlineShader = shader;
                centerUniform = rainbowOutlineShader.getUniform("Center");
                offsetUniform = rainbowOutlineShader.getUniform("Offset");
                System.out.println("[LOS] Rainbow outline shader registered, Center=" + (centerUniform != null) + " Offset=" + (offsetUniform != null));
            });

            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    ResourceLocation.tryBuild("loveofszh", "blackhole"),
                    DefaultVertexFormat.POSITION_TEX), shader -> {
                blackholeShader = shader;
                System.out.println("[LOS] Blackhole shader registered, GameTime=" + (blackholeShader.getUniform("GameTime") != null));
            });

            // Bloom source 直接使用彩虹描边 shader，确保源几何和主描边一致
            maskShader = null;
            maskCenterUniform = null;
            maskOffsetUniform = null;

            // Bloom source 直接进入 separable blur，不再读取主颜色纹理
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    ResourceLocation.tryBuild("loveofszh", "los_blur"),
                    DefaultVertexFormat.POSITION_TEX), shader -> {
                blurShader = shader;
                directionUniform = blurShader.getUniform("Direction");
                texelSizeUniform = blurShader.getUniform("TexelSize");
                LOGGER.info("Bloom blur shader registered, Direction={} TexelSize={}", directionUniform != null, texelSizeUniform != null);
            });
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    ResourceLocation.tryBuild("loveofszh", "los_composite"),
                    DefaultVertexFormat.POSITION_TEX), shader -> {
                compositeShader = shader;
                intensityUniform = compositeShader.getUniform("Intensity");
                LOGGER.info("Bloom composite shader registered, Intensity={}", intensityUniform != null);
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