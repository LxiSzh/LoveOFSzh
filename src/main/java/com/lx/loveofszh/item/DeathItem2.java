package com.lx.loveofszh.item;

import com.lx.loveofszh.service.LOSTrace;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

/**
 * DeathItem2 — 纯渲染死亡界面（手动 GDI 绘制）。
 * <p>
 * 右键切换 active 标志：
 * <ul>
 *   <li>激活时释放鼠标，由 Mixins.java 的 GameRenderer.render RETURN 钩子
 *       每帧调用 JSNI "DrawDeathScreenGDI" 在 OpenGL 之后用 GDI 叠加死亡界面</li>
 *   <li>不调用 replaceClass、不触发 MC 死亡逻辑、不发任何包 — 仅视觉 + 释放鼠标</li>
 * </ul>
 */
public class DeathItem2 extends Item {
    public static boolean active = false;

    public DeathItem2() {
        super(new Properties().stacksTo(1).rarity(Rarity.COMMON));
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level world, @NotNull Player entity, @NotNull InteractionHand hand) {
        InteractionResultHolder<ItemStack> ar = super.use(world, entity, hand);
        // 永久死亡 — 一次性激活，不复位
        if (!world.isClientSide) return ar;
        if (active) return ar; // 已激活，忽略后续右键
        active = true;
        // 设置 native 标志，hooked_wglSwapBuffers 据此跳过 swap 并用 GDI 绘制死亡界面
        try {
            com.lx.loveofszh.jni.JSNI.request("SetDeathItem2Active", Boolean.TRUE);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("DeathItem2.DeathItem2", ignored);
        }
        Minecraft.getInstance().mouseHandler.releaseMouse();
        entity.sendSystemMessage(Component.literal("§e[LoveOFSzh] §c永久死亡已触发"));
        return ar;
    }
}
