package com.lx.loveofszh.entity.nineonewither.client;

import com.lx.loveofszh.Loveofszh;
import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import com.lx.loveofszh.init.LOSEntities;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 91凋灵实体属性注册——壳子版本。
 * 类名沿用原 mod 的 SwordShader（实际职责是实体属性注册，名字误导但保持兼容）。
 * 去掉 PIG_NINE_ONE / shenren 注册（这两个实体不搬入本项目）。
 * 注意：原 mod 写 value=Dist.CLIENT 是 bug（会导致专用服务器上实体无属性），此处改为双端触发。
 */
@Mod.EventBusSubscriber(modid = Loveofszh.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public class SwordShader {

    @SubscribeEvent
    public static void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(LOSEntities.NINETY_ONE_WITHER.get(), NinetyOneWither.createAttributes().build());
    }

}
