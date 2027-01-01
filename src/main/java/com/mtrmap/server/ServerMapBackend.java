package com.mtrmap.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;

/**
 * 服务端（专用服务器 / 单人集成服务器）的地图取数后端。
 *
 * <p>除了 {@code /api/whoami}、{@code /api/overlay}、{@code /api/debug} 这三个
 * 需要用到服务端对象或请求来源的端点，其余全部转给 {@link MapRequestRouter}，
 * 保证网页与游戏内网络包取的是同一份数据。
 */
final class ServerMapBackend implements MapHttpBackend {

	private static final Gson GSON = new GsonBuilder().create();

	private final MinecraftServer server;

	ServerMapBackend(MinecraftServer server) {
		this.server = server;
	}

	@Override
	public String handle(String pathWithQuery, String body, String remoteIp) {
		String route = pathWithQuery == null ? "" : pathWithQuery;
		int mark = route.indexOf('?');
		if (mark >= 0) {
			route = route.substring(0, mark);
		}
		if ("/api/whoami".equals(route)) {
			return whoami(remoteIp);
		}
		if ("/api/overlay".equals(route)) {
			return GSON.toJson(MapDataCollector.collect(server, false));
		}
		if ("/api/debug".equals(route)) {
			return GSON.toJson(MapDataCollector.debug(server));
		}
		return MapRequestRouter.handle(server, pathWithQuery, body, null);
	}

	@Override
	public byte[] avatar(String uuid) {
		return AvatarHandler.getAvatar(server, uuid);
	}

	/**
	 * 识别「当前网页是谁打开的」：按请求来源 IP 匹配在线玩家；
	 * 匹配不到时若只有一名玩家在线就用他；否则返回「您未在游戏中」。
	 */
	private String whoami(String remoteIp) {
		PlayerTracker.PlayerInfo player = PlayerTracker.findByIp(remoteIp);
		if (player == null) {
			player = PlayerTracker.sole();
		}
		JsonObject out = new JsonObject();
		if (player == null) {
			out.addProperty("ok", false);
			out.addProperty("error", "not_in_game");
		} else {
			out.addProperty("ok", true);
			out.addProperty("uuid", player.uuid);
			out.addProperty("name", player.name);
			out.addProperty("x", player.x);
			out.addProperty("z", player.z);
		}
		return GSON.toJson(out);
	}
}
