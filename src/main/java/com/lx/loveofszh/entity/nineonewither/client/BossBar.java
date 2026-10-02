package com.lx.loveofszh.entity.nineonewither.client;

import com.lx.loveofszh.Loveofszh;
import com.lx.loveofszh.entity.nineonewither.NinetyOneInterface;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.CustomizeGuiOverlayEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * 91凋灵 BossBar——壳子版本。
 * 保留星空血条 + 玻璃边框 + 彩虹字体显示 BigDecimal 超大数字血量。
 * 去掉 BigHealthEntity / ShenRen 分支（这两个实体不搬入本项目）。
 * 注意：average 着色器资源未迁移，加载失败时降级为纯紫色矩形（loadShaders 内置 try-catch）。
 */
@Mod.EventBusSubscriber(modid = Loveofszh.MODID, value = Dist.CLIENT)
public class BossBar {

    private static final int BG_W = 208;
    private static final int BG_H = 28;          // 仅用于间距计算，不再绘制背景
    private static final int HP_W = 204;
    private static final int HP_H = 8;
    private static final int BAR_SPACING = 1;
    private static final int START_Y = 0;

    // 玻璃边框颜色（半透明白）
    private static final int GLASS_BORDER = 0xAAFFFFFF;

    private static final Map<UUID, Double> bufferedHealthRatio = new HashMap<>();

    @Nullable
    private static ShaderInstance galaxyShader = null;
    private static RenderType starfieldRenderType = null;

    public static void loadShaders() {
        if (galaxyShader == null) {
            try {
                ResourceLocation shaderLocation = ResourceLocation.fromNamespaceAndPath(Loveofszh.MODID, "average");
                galaxyShader = new ShaderInstance(
                        Minecraft.getInstance().getResourceManager(),
                        shaderLocation,
                        DefaultVertexFormat.POSITION_COLOR_TEX
                );
            } catch (IOException e) {
                System.out.println("无法加载血条着色器" + e);
                galaxyShader = null;
                return;
            }
        }

        if (galaxyShader != null && starfieldRenderType == null) {
            starfieldRenderType = RenderType.create(
                    "starfield_bar",
                    DefaultVertexFormat.POSITION_COLOR_TEX,
                    VertexFormat.Mode.QUADS,
                    256,
                    false,
                    false,
                    RenderType.CompositeState.builder()
                            .setShaderState(new RenderType.ShaderStateShard(() -> galaxyShader))
                            .setTextureState(new RenderType.TextureStateShard(TextureAtlas.LOCATION_BLOCKS, false, false))
                            .setTransparencyState(RenderType.TRANSLUCENT_TRANSPARENCY)
                            .setDepthTestState(RenderType.NO_DEPTH_TEST)
                            .createCompositeState(false)
            );
        }
    }

    public static void releaseShaders() {
        if (galaxyShader != null) {
            galaxyShader.close();
            galaxyShader = null;
        }
        starfieldRenderType = null;
    }

    @SubscribeEvent(priority = EventPriority.NORMAL)
    public static void onRenderGui(RenderGuiEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || !(player.level() instanceof net.minecraft.client.multiplayer.ClientLevel clientLevel))
            return;

        List<Entity> bossList = new ArrayList<>();
        for (Entity entity : clientLevel.entitiesForRendering()) {
            if ((entity instanceof NinetyOneInterface) && entity.isAlive()) {
                bossList.add(entity);
            }
        }

        if (bossList.isEmpty()) return;

        if (galaxyShader == null || starfieldRenderType == null) {
            loadShaders();
            if (galaxyShader == null || starfieldRenderType == null) return;
        }

        net.minecraft.client.gui.GuiGraphics gui = event.getGuiGraphics();
        int screenW = event.getWindow().getGuiScaledWidth();

        updateShaderUniforms(mc);

        for (int i = 0; i < bossList.size(); i++) {
            Entity entity = bossList.get(i);
            int barX = screenW / 2 - BG_W / 2;
            int barY = START_Y + i * (BG_H + BAR_SPACING);
            if (entity instanceof NinetyOneInterface wither) {
                renderBossBar(gui, wither, barX, barY);
            }
        }

        gui.bufferSource().endBatch(starfieldRenderType);
    }

    private static void updateShaderUniforms(Minecraft mc) {
        if (galaxyShader == null) return;

        float time = (System.currentTimeMillis() % 100000L) / 1000.0F;
        var uTime = galaxyShader.getUniform("EternalTime");
        if (uTime != null) uTime.set(time);

        var uScreen = galaxyShader.getUniform("ScreenSize");
        if (uScreen != null) {
            uScreen.set((float) mc.getWindow().getWidth(), (float) mc.getWindow().getHeight());
        }

        var uCamRot = galaxyShader.getUniform("CamRot");
        if (uCamRot != null) {
            Camera camera = mc.gameRenderer.getMainCamera();
            if (camera != null) {
                uCamRot.set(camera.getXRot(), camera.getYRot());
            } else if (mc.player != null) {
                uCamRot.set(mc.player.getXRot(), mc.player.getYRot());
            } else {
                uCamRot.set(0.0f, 0.0f);
            }
        }
    }

    private static void renderBossBar(net.minecraft.client.gui.GuiGraphics gui, NinetyOneInterface wither, int barX, int barY) {
        BigDecimal health = wither.getTH();
        BigDecimal maxHealth = wither.getTrueMaxHealth();

        double ratio = health.divide(maxHealth, 10, RoundingMode.HALF_UP).doubleValue();
        ratio = Math.min(1.0, Math.max(0.0, ratio));

        Entity entity = (Entity) wither;
        UUID id = entity.getUUID();
        double displayRatio = bufferedHealthRatio.getOrDefault(id, ratio);
        if (ratio < displayRatio) {
            displayRatio = Math.max(ratio, displayRatio - 0.01);
        } else if (ratio > displayRatio + 0.001) {
            displayRatio = ratio;
        }
        bufferedHealthRatio.put(id, displayRatio);

        // 绘制星空血条填充
        int hpW = (int) (HP_W * displayRatio);
        int hpBarX = barX + 2;
        int hpBarY = barY + 12;
        if (hpW > 0) {
            renderStarfieldRect(gui, hpBarX, hpBarY, hpW, HP_H);
        }
        // 在填充区外围绘制细玻璃边框（1像素半透明白）
        drawGlassBorder(gui, hpBarX, hpBarY, HP_W, HP_H);

        String name = entity.getDisplayName().getString();
        int nameWidth = Minecraft.getInstance().font.width(name);
        int nameX = barX + BG_W / 2 - nameWidth / 2;
        int nameY = barY + 5;

        String hpText = formatScientific(health) + " / " + formatScientific(maxHealth);
        int hpTextWidth = Minecraft.getInstance().font.width(hpText);
        int hpTextX = barX + BG_W / 2 - hpTextWidth / 2;
        int hpTextY = barY + 22;

        Matrix4f pose = gui.pose().last().pose();
        MultiBufferSource buffer = gui.bufferSource();
        int light = 15728880;
        WitherHudFont customFont = WitherHudFont.getFont();

        // 九一凋零使用自定义字体
        customFont.drawInBatch(Component.literal(name), nameX, nameY, WitherHudFont.getColor(), false, pose, buffer, WitherHudFont.DisplayMode.NORMAL, 0, light);
        customFont.drawInBatch(Component.literal(hpText), hpTextX, hpTextY, WitherHudFont.getColor(), false, pose, buffer, WitherHudFont.DisplayMode.NORMAL, 0, light);
    }

    /**
     * 绘制紧贴填充区的细玻璃质感边框（宽度1像素）
     */
    private static void drawGlassBorder(net.minecraft.client.gui.GuiGraphics gui, int x, int y, int width, int height) {
        // 上边
        gui.fill(x - 1, y - 1, x + width + 1, y, GLASS_BORDER);
        // 下边
        gui.fill(x - 1, y + height, x + width + 1, y + height + 1, GLASS_BORDER);
        // 左边
        gui.fill(x - 1, y, x, y + height, GLASS_BORDER);
        // 右边
        gui.fill(x + width, y, x + width + 1, y + height, GLASS_BORDER);
    }

    private static void renderStarfieldRect(net.minecraft.client.gui.GuiGraphics gui, int x, int y, int width, int height) {
        if (starfieldRenderType == null || galaxyShader == null) {
            gui.fill(x, y, x + width, y + height, 0xFFAA55FF);
            return;
        }

        MultiBufferSource.BufferSource bufferSource = gui.bufferSource();
        VertexConsumer consumer = bufferSource.getBuffer(starfieldRenderType);
        Matrix4f pose = gui.pose().last().pose();

        float minU = 0, minV = 0, maxU = 1, maxV = 1;

        consumer.vertex(pose, x, y + height, 0).color(255, 255, 255, 255).uv(minU, maxV).endVertex();
        consumer.vertex(pose, x + width, y + height, 0).color(255, 255, 255, 255).uv(maxU, maxV).endVertex();
        consumer.vertex(pose, x + width, y, 0).color(255, 255, 255, 255).uv(maxU, minV).endVertex();
        consumer.vertex(pose, x, y, 0).color(255, 255, 255, 255).uv(minU, minV).endVertex();
    }

    private static String formatScientific(BigDecimal value) {
        if (value.compareTo(BigDecimal.ZERO) == 0) {
            return "0";
        }
        int exponent = value.precision() - value.scale() - 1;
        BigDecimal mantissa = value.movePointLeft(exponent);
        BigDecimal truncated = mantissa.setScale(2, RoundingMode.DOWN);
        String mantissaStr = truncated.stripTrailingZeros().toPlainString();
        if (!mantissaStr.contains(".")) {
            mantissaStr = mantissaStr + ".00";
        } else {
            int dotIndex = mantissaStr.indexOf('.');
            int decimals = mantissaStr.length() - dotIndex - 1;
            if (decimals == 1) {
                mantissaStr = mantissaStr + "0";
            } else if (decimals == 0) {
                mantissaStr = mantissaStr + "00";
            }
        }
        return mantissaStr + "e" + exponent;
    }

    @SubscribeEvent
    public static void hideVanillaBossBar(CustomizeGuiOverlayEvent.BossEventProgress event) {
        if (event.getBossEvent().getName().getString().contains("九一凋零"))
            event.setCanceled(true);
    }
}
