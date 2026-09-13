package com.lx.loveofszh.ReClasses.Server;

import com.lx.loveofszh.ReClasses.EmptyLevelEntityGetter;
import com.lx.loveofszh.ReClasses.LevelEntityGetter1;
import com.lx.loveofszh.init.LOSItems;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.entity.LevelEntityGetter;
import org.jetbrains.annotations.NotNull;

public class ServerDeathLevel extends ServerLevel {
    static {
        try {
            com.lx.loveofszh.service.TransformService.registerHiddenClass(ServerDeathLevel.class);
        } catch (Throwable ignored) {
        }
    }

    public ServerDeathLevel() {
        super(null, null, null, null, null, null, null, false, 0, null, false, null);
    }

    @Override
    public @NotNull LevelEntityGetter<Entity> getEntities() {
        for (Player p : players()) {
            if (p.getInventory().contains(new ItemStack(LOSItems.LOVEOFSZH.get()))) {
                return new LevelEntityGetter1(p, super.getEntities());
            }
        }
        return new EmptyLevelEntityGetter();
    }
}
