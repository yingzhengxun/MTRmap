package com.mtrmap.forge;

import com.mtrmap.MtrMapCommon;
import com.mtrmap.client.MtrMapClientCommon;
// Forge 的网络包路径分三代：
//   1.18.2+  net.minecraftforge.network
//   1.17.1   net.minecraftforge.fmllegacy.network（1.19 之前的过渡包）
//   1.16.5   net.minecraftforge.fml.network
//? if >=1.18.2 {
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
//?} else if >=1.17 {
/*import net.minecraftforge.fmllegacy.network.NetworkDirection;
import net.minecraftforge.fmllegacy.network.NetworkRegistry;
import net.minecraftforge.fmllegacy.network.PacketDistributor;
import net.minecraftforge.fmllegacy.network.simple.SimpleChannel;
*///?} else {
/*import net.minecraftforge.fml.network.NetworkDirection;
import net.minecraftforge.fml.network.NetworkRegistry;
import net.minecraftforge.fml.network.PacketDistributor;
import net.minecraftforge.fml.network.simple.SimpleChannel;
*///?}
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * Forge 网络通道（SimpleChannel）：承载客户端推送头像的消息，以及
 * 服务端下发地图 HTTP 端口的消息。
 * 收到后转交给与加载器无关的 {@link MtrMapCommon#onAvatarReceived} /
 * {@link MtrMapCommon#onMapPortReceived(int)}。
 */
public final class ForgeNetwork {

    private static final String PROTOCOL_VERSION = "1";

    //? if >=1.18.2 {
    private static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder
            .named(MtrMapCommon.AVATAR_CHANNEL)
            .networkProtocolVersion(() -> PROTOCOL_VERSION)
            // 通道是可选的：版本谓词一律返回 true，连"对端没有这个通道"也接受。
            // 否则只装了客户端的玩家连不上没装本模组的服务器
            // （Forge 会报 "mismatched mod channel list"）。
            .clientAcceptedVersions(version -> true)
            .serverAcceptedVersions(version -> true)
            .simpleChannel();
    //?} else {
    /*// 1.17.1 与 1.16.5 都还没有 ChannelBuilder，用工厂方法直接建通道
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            MtrMapCommon.AVATAR_CHANNEL,
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals);
    *///?}

    private ForgeNetwork() {
    }

    /** 注册消息处理器（在 mod 构造期调用一次）。 */
    public static void register() {
        CHANNEL.messageBuilder(AvatarMessage.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder(AvatarMessage::encode)
                .decoder(AvatarMessage::decode)
                // consumerMainThread 是 1.19 才加的；1.16.5 与 1.18.2 只有 consumer（在网络线程回调）
                //? if >=1.19 {
                .consumerMainThread((msg, ctx) -> {
                    MtrMapCommon.onAvatarReceived(MtrMapCommon.getCurrentServer(), msg.uuid(), msg.png());
                    ctx.get().setPacketHandled(true);
                })
                //?} else {
                /*.consumer((msg, ctx) -> {
                    MtrMapCommon.onAvatarReceived(MtrMapCommon.getCurrentServer(), msg.uuid(), msg.png());
                    ctx.get().setPacketHandled(true);
                })
                *///?}
                .add();

        // 服务端下发地图 HTTP 端口（PLAY_TO_CLIENT：只有客户端会收到）
        CHANNEL.messageBuilder(MapPortMessage.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(MapPortMessage::encode)
                .decoder(MapPortMessage::decode)
                //? if >=1.19 {
                .consumerMainThread((msg, ctx) -> {
                    MtrMapCommon.onMapPortReceived(msg.port());
                    ctx.get().setPacketHandled(true);
                })
                //?} else {
                /*.consumer((msg, ctx) -> {
                    MtrMapCommon.onMapPortReceived(msg.port());
                    ctx.get().setPacketHandled(true);
                })
                *///?}
                .add();

        // 游戏内地图取数请求：服务端按 path 取数后分块回给该玩家
        CHANNEL.messageBuilder(MapRequestMessage.class, 2, NetworkDirection.PLAY_TO_SERVER)
                .encoder(MapRequestMessage::encode)
                .decoder(MapRequestMessage::decode)
                //? if >=1.19 {
                .consumerMainThread((msg, ctx) -> {
                    MtrMapCommon.onMapRequest(MtrMapCommon.getCurrentServer(), ctx.get().getSender(),
                            msg.requestId(), msg.path(), msg.body());
                    ctx.get().setPacketHandled(true);
                })
                //?} else {
                /*.consumer((msg, ctx) -> {
                    MtrMapCommon.onMapRequest(MtrMapCommon.getCurrentServer(), ctx.get().getSender(),
                            msg.requestId(), msg.path(), msg.body());
                    ctx.get().setPacketHandled(true);
                })
                *///?}
                .add();

        // 地图数据分块回包（PLAY_TO_CLIENT）
        CHANNEL.messageBuilder(MapDataMessage.class, 3, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(MapDataMessage::encode)
                .decoder(MapDataMessage::decode)
                //? if >=1.19 {
                .consumerMainThread((msg, ctx) -> {
                    MtrMapClientCommon.onMapDataReceived(msg.requestId(), msg.index(), msg.total(), msg.chunk());
                    ctx.get().setPacketHandled(true);
                })
                //?} else {
                /*.consumer((msg, ctx) -> {
                    MtrMapClientCommon.onMapDataReceived(msg.requestId(), msg.index(), msg.total(), msg.chunk());
                    ctx.get().setPacketHandled(true);
                })
                *///?}
                .add();
    }

    /** 客户端把头像推给服务端。 */
    public static void sendAvatarToServer(UUID uuid, byte[] png) {
        CHANNEL.sendToServer(new AvatarMessage(uuid, png));
    }

    /** 服务端把地图 HTTP 端口告诉某个玩家。 */
    public static void sendMapPort(ServerPlayer player, int port) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new MapPortMessage(port));
    }

    /** 客户端向服务端要地图数据。 */
    public static void sendMapRequest(int requestId, String path, String body) {
        CHANNEL.sendToServer(new MapRequestMessage(requestId, path, body));
    }

    /** 服务端把地图数据的一个分块发给某个玩家。 */
    public static void sendMapData(ServerPlayer player, int requestId, int index, int total, byte[] chunk) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new MapDataMessage(requestId, index, total, chunk));
    }
}
