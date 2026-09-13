package com.lx.loveofszh.entity;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.Level;

public class RainbowLightningBolt extends LightningBolt {
    public RainbowLightningBolt(EntityType<? extends LightningBolt> type, Level level) {
        super(type, level);
    }

    @Override
    public void tick() {
        super.tick();
    }
}