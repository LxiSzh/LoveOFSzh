package com.lx.loveofszh.client.render;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.client.gui.overlay.ForgeGui;
public class LOSDeathGui extends ForgeGui {
    public static long lastTickTime = System.currentTimeMillis();
    public LOSDeathGui(Minecraft mc) {
        super(mc);
    }
    public LOSDeathGui(Gui old) {
        super(old.minecraft);
    }
    @Override
    public void render(GuiGraphics guiGraphics, float partialTick) {
        super.render(guiGraphics, partialTick);
    }
    @Override
    public void renderHealth(int width, int height, GuiGraphics guiGraphics) {
        net.minecraft.client.renderer.GameRenderer gr = this.minecraft.gameRenderer;
        gr.lightTexture().turnOnLightLayer();
        net.minecraft.client.renderer.entity.ItemRenderer ir = this.minecraft.getItemRenderer();
        ir.textureManager.getTexture(net.minecraft.client.gui.Gui.GUI_ICONS_LOCATION).setFilter(false, false);
        RenderSystem.enableBlend();
        Player player = (Player) this.minecraft.getCameraEntity();
        if (player == null) {
            RenderSystem.disableBlend();
            return;
        }
        int health = Mth.ceil(0.0F);
        boolean highlight = this.healthBlinkTime > this.tickCount && (this.healthBlinkTime - this.tickCount) / 3L % 2L == 1L;
        if (health < this.lastHealth && player.invulnerableTime > 0) {
            this.lastHealthTime = Util.getMillis();
            this.healthBlinkTime = this.tickCount + 20;
        } else if (health > this.lastHealth && player.invulnerableTime > 0) {
            this.lastHealthTime = Util.getMillis();
            this.healthBlinkTime = this.tickCount + 10;
        }
        if (Util.getMillis() - this.lastHealthTime > 1000L) {
            this.lastHealth = health;
            this.displayHealth = health;
            this.lastHealthTime = Util.getMillis();
        }
        this.lastHealth = health;
        int healthLast = this.displayHealth;
        AttributeInstance attrMaxHealth = player.getAttribute(Attributes.MAX_HEALTH);
        float healthMax = Math.max((float) attrMaxHealth.getValue(), Math.max(healthLast, health));
        int absorb = Mth.ceil(player.getAbsorptionAmount());
        int healthRows = Mth.ceil((healthMax + absorb) / 2.0F / 10.0F);
        int rowHeight = Math.max(10 - (healthRows - 2), 3);
        this.random.setSeed(this.tickCount * 312871L);
        int left = width / 2 - 91;
        int top = height - this.leftHeight;
        this.leftHeight += healthRows * rowHeight;
        if (rowHeight != 10) {
            this.leftHeight += 10 - rowHeight;
        }
        this.renderHearts(guiGraphics, player, left, top, rowHeight, -1, 20.0F, 0, 0, absorb, highlight);
        RenderSystem.disableBlend();
    }
}
