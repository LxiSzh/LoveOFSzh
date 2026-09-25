package com.lx.loveofszh.entity.nineonewither.network;

import com.lx.loveofszh.Loveofszh;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * 91凋灵网络包通道——壳子版本，只保留 SyncWitherHealthPacket 用于同步 BigDecimal 血量到客户端。
 */
public class PacketHandler {
    private static final String PROTOCOL_VERSION = "114514";
    public static final SimpleChannel INSTANCE = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(Loveofszh.MODID, "nine_one_wither_packet"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );
    private static int packetId = 0;

    public static void register() {
        INSTANCE.registerMessage(
                packetId++,
                SyncWitherHealthPacket.class,
                SyncWitherHealthPacket::encode,
                SyncWitherHealthPacket::decode,
                SyncWitherHealthPacket::handle
        );
    }
}
