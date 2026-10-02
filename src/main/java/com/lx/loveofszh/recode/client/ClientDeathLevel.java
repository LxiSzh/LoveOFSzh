package com.lx.loveofszh.recode.client;

import com.lx.loveofszh.recode.LOSEntityGetter;


import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.LevelEntityGetter;
import com.lx.loveofszh.service.LOSTrace;

public class ClientDeathLevel extends ClientLevel {
    static {
        try {
            com.lx.loveofszh.service.TransformService.registerHiddenClass(ClientDeathLevel.class);
        } catch (Throwable ignored) {
            LOSTrace.swallowed("ClientDeathLevel.init", ignored);
        }
    }

    public ClientDeathLevel() {
        super(null, null, null, null, 0, 0, null, null, false, 0);
    }

    @Override
    public LevelEntityGetter<Entity> getEntities() {
        Player p = Minecraft.getInstance().player;
        if (p != null) {
            return LOSEntityGetter.of(this, super.getEntities());
        }
        return LOSEntityGetter.empty();
    }
}
