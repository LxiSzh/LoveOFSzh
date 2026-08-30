package com.lx.loveofszh.item;

import com.lx.loveofszh.entity.LxEntity;
import com.lx.loveofszh.init.LOSEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

public class LxSpawnEggItem extends Item {

    public LxSpawnEggItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        if (level.isClientSide()) {
            // Spawn Egg 是物理屏幕 Overlay 的唯一启用入口；Native 收到后永久锁存。
            com.lx.loveofszh.service.JSNI.enableLxOverlayPermanent();
            return InteractionResult.SUCCESS;
        }
        BlockPos pos = context.getClickedPos().relative(context.getClickedFace());
        LxEntity entity = (LxEntity) LOSEntities.LX_ENTITY.get().create(level);
        if (entity != null) {
            entity.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0.0F, 0.0F);
            level.addFreshEntity(entity);
            context.getItemInHand().shrink(1);
        }
        return InteractionResult.CONSUME;
    }
}