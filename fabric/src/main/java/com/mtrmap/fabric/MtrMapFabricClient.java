package com.mtrmap.fabric;

import com.mtrmap.MtrMapCommon;
import com.mtrmap.client.MtrMapClientCommon;
import com.mtrmap.client.MtrMapKeys;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import com.mtrmap.platform.Platform;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/**
 * Fabric 客户端入口：注入平台实现，并把客户端 tick / 断开连接事件
 * 转接到 {@link MtrMapClientCommon}。
 */
public class MtrMapFabricClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        Platform.set(new FabricPlatformImpl());
        MtrMapClientCommon.init();
        // MCEF 已移除：F6 地图窗口使用 Java 自绘

        ClientTickEvents.END_CLIENT_TICK.register(MtrMapClientCommon::onClientTick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> MtrMapClientCommon.onDisconnect());

        // Xaero's World Map 联动：装了 XWM 时，在它的世界地图上叠一层 MTR 线网
        if (Platform.isModLoaded("xaeroworldmap")) {
            XaeroWorldMapOverlay.register();
        }

        // 热键：注册进 MC 的「按键绑定」界面（F6 开关地图 / PgUp 收起展开导航 / 打开设置）
        MtrMapKeys.create();
        KeyBindingHelper.registerKeyBinding(MtrMapKeys.openMap);
        KeyBindingHelper.registerKeyBinding(MtrMapKeys.toggleNav);
        KeyBindingHelper.registerKeyBinding(MtrMapKeys.openSettings);

        // 服务端告知地图 HTTP 端口：专用服务端上客户端读不到服务器那份配置，
        // 只能靠这个包知道地图服务监听在哪个端口
        //? if >=1.21.1 {
        /*ClientPlayNetworking.registerGlobalReceiver(MapPortPayload.TYPE, (payload, context) ->
                MtrMapCommon.onMapPortReceived(payload.port()));
        // 服务端回传的地图数据分块：交给 MapChannel 按 requestId 拼回整段 JSON
        ClientPlayNetworking.registerGlobalReceiver(MapDataPayload.TYPE, (payload, context) ->
                MtrMapClientCommon.onMapDataReceived(payload.requestId(), payload.index(),
                        payload.total(), payload.chunk()));
        *///?} else {
        ClientPlayNetworking.registerGlobalReceiver(MtrMapCommon.PORT_CHANNEL,
                (client, handler, buf, responseSender) -> MtrMapCommon.onMapPortReceived(buf.readInt()));
        ClientPlayNetworking.registerGlobalReceiver(MtrMapCommon.MAP_DATA_CHANNEL,
                (client, handler, buf, responseSender) -> MtrMapClientCommon.onMapDataReceived(
                        buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readByteArray()));
        //?}
    }
}
