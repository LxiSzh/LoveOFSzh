package com.lx.loveofszh.entity.nineonewither.network;

import com.lx.loveofszh.entity.nineonewither.NinetyOneWither;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.network.NetworkEvent;

import java.math.BigDecimal;
import java.util.function.Supplier;

/**
 * 同步 91凋灵 BigDecimal 真实血量到客户端——壳子版本，去掉 BigHealthEntity 分支。
 */
public class SyncWitherHealthPacket {
    private final int entityId;
    private final BigDecimal trueHealth;

    public SyncWitherHealthPacket(int entityId, BigDecimal trueHealth) {
        this.entityId = entityId;
        this.trueHealth = trueHealth;
    }

    public static void encode(SyncWitherHealthPacket msg, FriendlyByteBuf buf) {
        buf.writeInt(msg.entityId);
        buf.writeUtf(msg.trueHealth.toString());
    }

    public static SyncWitherHealthPacket decode(FriendlyByteBuf buf) {
        int id = buf.readInt();
        BigDecimal health = new BigDecimal(buf.readUtf());
        return new SyncWitherHealthPacket(id, health);
    }

    public static void handle(SyncWitherHealthPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            Entity entity = Minecraft.getInstance().level.getEntity(msg.entityId);
            if (entity instanceof NinetyOneWither wither) {
                wither.setTH(msg.trueHealth);
            }
        });
        ctx.get().setPacketHandled(true);
    }
}
