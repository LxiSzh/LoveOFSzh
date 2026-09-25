package com.lx.loveofszh.entity.nineonewither;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.WitherSkull;
import net.minecraft.world.level.Level;

/**
 * 九一凋零头颅——壳子版本。
 * 去掉 onHitEntity 中的 ForceKillUtil / EntityFloatFieldModifier / NineOneUtil.KlassReplacer 攻击逻辑，
 * 完全回归原版 WitherSkull 行为。
 */
public class NineOneWitherSkull extends WitherSkull {
    public NineOneWitherSkull(EntityType<? extends WitherSkull> p_37598_, Level p_37599_) {
        super(p_37598_, p_37599_);
    }

    public NineOneWitherSkull(Level p_37609_, LivingEntity p_37610_, double p_37611_, double p_37612_, double p_37613_) {
        super(p_37609_, p_37610_, p_37611_, p_37612_, p_37613_);
    }
}
