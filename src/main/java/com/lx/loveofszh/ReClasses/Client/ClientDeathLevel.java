package com.lx.loveofszh.ReClasses.Client;

import com.lx.loveofszh.ReClasses.EmptyLevelEntityGetter;
import com.lx.loveofszh.ReClasses.LevelEntityGetter1;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.entity.LevelEntityGetter;

public class ClientDeathLevel extends ClientLevel {
    static {
        try {
            com.lx.loveofszh.service.TransformService.registerHiddenClass(ClientDeathLevel.class);
        } catch (Throwable ignored) {
        }
    }

    public ClientDeathLevel() {
        super(null, null, null, null, 0, 0, null, null, false, 0);
    }

    @Override
    public LevelEntityGetter<Entity> getEntities() {
        Player p = Minecraft.getInstance().player;
        if (p != null) {
            return new LevelEntityGetter1(p, super.getEntities());
        }
        return new EmptyLevelEntityGetter();
    }
}
