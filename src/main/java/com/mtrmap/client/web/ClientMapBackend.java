package com.mtrmap.client.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mtrmap.MtrMapCommon;
import com.mtrmap.client.map.MapClientData;
import com.mtrmap.client.nav.NavController;
import com.mtrmap.server.MapDataCollector;
import com.mtrmap.server.MapHttpBackend;
import com.mtrmap.server.MtrNetwork;
import com.mtrmap.server.TripStore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * 只装了客户端时的本地网页取数后端。
 *
 * <p>服务端没装本模组时，MTR 仍会把它自己的线网 / 列车数据同步到客户端，
 * 这里把这些客户端缓存整理成与服务端 {@code /api/data} 完全相同结构的 JSON，
 * 再由 {@link LocalMapServer} 起在 {@code 127.0.0.1:1145} 提供给浏览器。
 *
 * <p>网页的导航、行程、头像等写操作也在这里落地：
 * 导航直接交给本地 {@link NavController}，行程写入 {@link TripStore}，
 * 头像从客户端已加载的玩家皮肤生成。网页因此不需要知道数据来自服务端还是本地。
 */
public final class ClientMapBackend implements MapHttpBackend {

	private static final Gson GSON = new GsonBuilder().create();
	private static final ClientMapBackend INSTANCE = new ClientMapBackend();

	/** 供游戏内地图窗口直接调用（不走 HTTP），返回与 HTTP 端点相同的 JSON 文本 */
	public static String handleLocal(String path, String body) {
		return INSTANCE.handle(path, body, null);
	}

	@Override
	public String handle(String pathWithQuery, String body, String remoteIp) {
		try {
			String route = pathWithQuery == null ? "" : pathWithQuery;
			int mark = route.indexOf('?');
			if (mark >= 0) {
				route = route.substring(0, mark);
			}
			switch (route) {
				case "/api/data":
					return data();
				case "/api/players":
					return GSON.toJson(playersSnapshot());
				case "/api/whoami":
					return whoami();
				case "/api/overlay":
					return overlay();
				case "/api/nav":
					return nav(body);
				case "/api/trips":
					return trips(body);
				case "/api/trips/delete":
					return tripsDelete(body);
				case "/api/debug":
					return debug();
				default:
					return error("未知的地图数据请求：" + route);
			}
		} catch (Throwable t) {
			MtrMapCommon.LOGGER.error("处理本地地图数据请求时发生异常：" + pathWithQuery, t);
			return error(t.getClass().getName() + ": " + t.getMessage());
		}
	}

	@Override
	public byte[] avatar(String uuid) {
		return ClientAvatars.get(uuid);
	}

	// ===== 取数 =====

	/** /api/data：线网 + 列车 + 玩家（结构与服务端一致，另带 clientOnly 标记） */
	private static String data() {
		if (!refreshOnClientThread()) {
			return error("客户端地图数据尚未就绪");
		}
		JsonObject data = MapClientData.collect();
		return GSON.toJson(data);
	}

	/** /api/overlay：只有线网几何，不含列车与玩家 */
	private static String overlay() {
		if (!refreshOnClientThread()) {
			return error("客户端地图数据尚未就绪");
		}
		JsonObject data = MapDataCollector.collect(null, false);
		data.addProperty("clientOnly", true);
		return GSON.toJson(data);
	}

	private static JsonArray playersSnapshot() {
		JsonArray players = onClientThread(MapClientData::players);
		return players == null ? new JsonArray() : players;
	}

	/** /api/whoami：本地网页永远对应当前客户端玩家 */
	private static String whoami() {
		JsonObject out = onClientThread(() -> {
			LocalPlayer player = Minecraft.getInstance().player;
			if (player == null) {
				return null;
			}
			JsonObject obj = new JsonObject();
			obj.addProperty("ok", true);
			obj.addProperty("uuid", player.getUUID().toString());
			obj.addProperty("name", player.getName().getString());
			obj.addProperty("x", player.getX());
			obj.addProperty("z", player.getZ());
			return obj;
		});
		if (out == null) {
			out = new JsonObject();
			out.addProperty("ok", false);
			out.addProperty("error", "not_in_game");
		}
		return GSON.toJson(out);
	}

	// ===== 导航 / 行程 =====

	/** /api/nav：网页下发的路线直接交给本地导航，不再经过服务端 */
	private static String nav(String body) {
		if (body == null) {
			// 与服务端一致：没有任务时返回空对象（本地导航不走轮询，这里只保证端点语义一致）
			return "{}";
		}
		JsonObject payload = parseObject(body);
		if (payload == null || !payload.has("task")) {
			return error("导航任务格式不正确");
		}
		Minecraft.getInstance().execute(() -> {
			try {
				NavController.applyLocalTask(payload);
			} catch (Throwable t) {
				MtrMapCommon.LOGGER.warn("应用本地导航任务失败", t);
			}
		});
		JsonObject out = new JsonObject();
		out.addProperty("ok", true);
		return GSON.toJson(out);
	}

	private static String trips(String body) {
		String uuid = localUuid();
		if (uuid == null) {
			return body == null ? "[]" : error("尚未进入世界");
		}
		if (body != null) {
			JsonObject payload = parseObject(body);
			if (payload == null) {
				return error("行程数据格式不正确");
			}
			// 本地服务端只有一名玩家：一律记在当前玩家名下
			payload.addProperty("uuid", uuid);
			JsonObject saved = TripStore.add(payload);
			JsonObject out = new JsonObject();
			out.addProperty("ok", saved != null);
			if (saved != null) {
				out.add("trip", saved);
			}
			return GSON.toJson(out);
		}
		return GSON.toJson(TripStore.list(uuid));
	}

	private static String tripsDelete(String body) {
		String uuid = localUuid();
		JsonObject payload = parseObject(body);
		String id = payload != null && payload.has("id") && !payload.get("id").isJsonNull()
				? payload.get("id").getAsString() : null;
		JsonObject out = new JsonObject();
		out.addProperty("ok", uuid != null && TripStore.delete(uuid, id));
		return GSON.toJson(out);
	}

	private static String debug() {
		JsonObject out = new JsonObject();
		out.addProperty("clientOnly", true);
		out.addProperty("available", MtrNetwork.isAvailable());
		out.addProperty("stations", MtrNetwork.stations().size());
		out.addProperty("platforms", MtrNetwork.platforms().size());
		out.addProperty("routes", MtrNetwork.routes().size());
		out.addProperty("depots", MtrNetwork.depots().size());
		out.addProperty("trains", MtrNetwork.trains().size());
		return GSON.toJson(out);
	}

	// ===== 工具 =====

	private static String localUuid() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player == null ? null : player.getUUID().toString();
	}

	/**
	 * 在客户端线程刷新 MTR 缓存快照（HTTP 线程不能直接读客户端数据）。
	 * 客户端线程卡住时最多等 1.5 秒，避免网页请求一直挂着。
	 */
	private static boolean refreshOnClientThread() {
		Minecraft client = Minecraft.getInstance();
		if (client.isSameThread()) {
			MapClientData.refresh();
			return true;
		}
		CountDownLatch latch = new CountDownLatch(1);
		client.execute(() -> {
			try {
				MapClientData.refresh();
			} finally {
				latch.countDown();
			}
		});
		try {
			return latch.await(1500, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private static <T> T onClientThread(Supplier<T> supplier) {
		Minecraft client = Minecraft.getInstance();
		if (client.isSameThread()) {
			return supplier.get();
		}
		AtomicReference<T> result = new AtomicReference<>();
		CountDownLatch latch = new CountDownLatch(1);
		client.execute(() -> {
			try {
				result.set(supplier.get());
			} finally {
				latch.countDown();
			}
		});
		try {
			latch.await(1500, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return result.get();
	}

	private static JsonObject parseObject(String json) {
		if (json == null || json.isEmpty()) {
			return null;
		}
		try {
			JsonElement root = MtrMapCommon.parseJson(json);
			return root != null && root.isJsonObject() ? root.getAsJsonObject() : null;
		} catch (Exception e) {
			return null;
		}
	}

	private static String error(String message) {
		JsonObject err = new JsonObject();
		err.addProperty("error", true);
		err.addProperty("message", message);
		return GSON.toJson(err);
	}
}
