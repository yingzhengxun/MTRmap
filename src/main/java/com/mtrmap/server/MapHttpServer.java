package com.mtrmap.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mtrmap.MtrMapCommon;
import net.minecraft.server.MinecraftServer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * 基于 com.sun.net.httpserver 的轻量 HTTP 服务器。
 * 监听配置端口（默认 1145），提供地图网页与 JSON API。
 *
 * <p>取数逻辑通过 {@link MapHttpBackend} 注入：
 * 服务端用 {@link ServerMapBackend}，只装了客户端的玩家机器用客户端自己的后端，
 * 两者对外暴露同一套网页与端点，网页因此不需要区分数据来自哪里。
 *
 * 端点：
 *   GET  /              -> index.html
 *   GET  /style.css     -> style.css
 *   GET  /map.js        -> map.js
 *   GET  /api/data      -> 车站/线路/车厂/列车 JSON
 *   GET  /api/players   -> 玩家位置 JSON
 *   GET  /api/whoami    -> 按请求来源 IP 识别是哪个在线玩家
 *   POST /api/nav       -> 网页向某玩家下发导航任务
 *   GET  /api/nav       -> 游戏客户端轮询领取导航任务
 *   GET  /api/trips     -> 某玩家的行程记录
 *   POST /api/trips     -> 新增一条行程记录
 *   POST /api/trips/delete -> 删除一条行程记录
 *   GET  /avatar/{uuid} -> 玩家头像 PNG
 */
public class MapHttpServer {

	private static final Gson GSON = new GsonBuilder().create();
	private static final Object LOCK = new Object();

	/** 端口被占用时最多往后顺延多少个端口 */
	public static final int MAX_PORT_ATTEMPTS = 64;

	private static HttpServer server;
	private static MapHttpBackend backend;
	private static int boundPort;
	private static final Map<String, String> MIME_TYPES = new HashMap<>();

	static {
		MIME_TYPES.put("html", "text/html; charset=UTF-8");
		MIME_TYPES.put("css", "text/css; charset=UTF-8");
		MIME_TYPES.put("js", "application/javascript; charset=UTF-8");
		MIME_TYPES.put("png", "image/png");
		MIME_TYPES.put("json", "application/json; charset=UTF-8");
	}

	/**
	 * 服务端启动：监听配置端口，数据来自服务端 MTR 存档。
	 *
	 * <p>配置端口被别的程序（或上一次没退干净的实例）占用时，自动往后顺延到第一个
	 * 可用端口，避免整个地图服务起不来。返回实际绑定成功的端口。
	 */
	public static int start(int preferredPort, MinecraftServer mcServer) throws IOException {
		return start(preferredPort, new ServerMapBackend(mcServer), false);
	}

	/**
	 * 通用启动入口。
	 *
	 * @param handler  取数后端（服务端或客户端）
	 * @param loopback true 时只绑定 127.0.0.1（客户端本地网页用），false 时监听所有网卡
	 */
	public static int start(int preferredPort, MapHttpBackend handler, boolean loopback) throws IOException {
		synchronized (LOCK) {
			if (server != null) {
				// 同一进程里只保留一个实例：单人游戏由集成服务端提供，客户端不会再抢端口
				return boundPort;
			}
			IOException lastError = null;
			for (int attempt = 0; attempt < MAX_PORT_ATTEMPTS; attempt++) {
				int port = preferredPort + attempt;
				if (port > 65535) {
					break;
				}
				HttpServer created;
				try {
					created = HttpServer.create(bindAddress(port, loopback), 0);
				} catch (IOException e) {
					// 端口被占用：试下一个
					lastError = e;
					continue;
				}
				server = created;
				backend = handler;
				boundPort = port;
				registerContexts();
				server.setExecutor(Executors.newCachedThreadPool());
				server.start();
				return port;
			}
			backend = null;
			boundPort = 0;
			throw lastError != null ? lastError : new IOException("没有可用端口");
		}
	}

	private static InetSocketAddress bindAddress(int port, boolean loopback) throws IOException {
		// 显式用 IPv4 环回：Windows 上 localhost 常常先解析到 ::1，绑 127.0.0.1 最稳
		return loopback ? new InetSocketAddress("127.0.0.1", port) : new InetSocketAddress(port);
	}

	/** 注册全部静态资源与 API 端点 */
	private static void registerContexts() {
		// 静态文件
		server.createContext("/", new StaticFileHandler("/assets/rbmm/web/index.html", "html"));
		server.createContext("/style.css", new StaticFileHandler("/assets/rbmm/web/style.css", "css"));
		server.createContext("/map.js", new StaticFileHandler("/assets/rbmm/web/map.js", "js"));

		// 所有 /api/* 端点统一交给后端，服务端与客户端只是后端实现不同
		server.createContext("/api/", exchange -> {
			try {
				String path = pathWithQuery(exchange, exchange.getRequestURI().getPath());
				String body = readBody(exchange);
				String json = backend == null ? "{}" : backend.handle(path, body, remoteIp(exchange));
				sendJson(exchange, json == null ? "{}" : json);
			} catch (Throwable t) {
				MtrMapCommon.LOGGER.error("处理地图数据请求时发生异常：" + exchange.getRequestURI(), t);
				JsonObject err = new JsonObject();
				err.addProperty("error", true);
				err.addProperty("message", t.getClass().getName() + ": " + t.getMessage());
				sendJson(exchange, GSON.toJson(err));
			}
		});

		// 头像端点
		server.createContext("/avatar/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			// /avatar/{uuid}.png 或 /avatar/{uuid}
			String uuidPart = path.substring("/avatar/".length());
			if (uuidPart.endsWith(".png")) {
				uuidPart = uuidPart.substring(0, uuidPart.length() - 4);
			}
			byte[] png = backend == null ? null : backend.avatar(uuidPart);
			if (png == null || png.length == 0) {
				exchange.sendResponseHeaders(404, -1);
			} else {
				exchange.getResponseHeaders().set("Content-Type", "image/png");
				exchange.getResponseHeaders().set("Cache-Control", "public, max-age=300");
				exchange.sendResponseHeaders(200, png.length);
				try (OutputStream os = exchange.getResponseBody()) {
					os.write(png);
				}
			}
			exchange.close();
		});
	}

	public static void stop() {
		synchronized (LOCK) {
			if (server != null) {
				server.stop(0);
				server = null;
			}
			backend = null;
			boundPort = 0;
		}
	}

	private static void sendJson(HttpExchange exchange, String json) throws IOException {
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
		exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
		exchange.getResponseHeaders().set("Cache-Control", "no-cache, no-store, must-revalidate");
		exchange.sendResponseHeaders(200, bytes.length);
		try (OutputStream os = exchange.getResponseBody()) {
			os.write(bytes);
		}
		exchange.close();
	}

	/** 请求来源 IP（归一化，环回地址统一成 loopback） */
	private static String remoteIp(HttpExchange exchange) {
		InetSocketAddress remote = exchange.getRemoteAddress();
		return remote == null ? null : PlayerTracker.normalize(remote.getAddress());
	}

	/** 读取请求体为字符串（原样交给后端解析）；为空时返回 null */
	private static String readBody(HttpExchange exchange) {
		try (InputStream is = exchange.getRequestBody()) {
			String body = new String(MtrMapCommon.readAll(is), StandardCharsets.UTF_8);
			return body.isEmpty() ? null : body;
		} catch (Exception e) {
			return null;
		}
	}

	/** 把请求的查询串接回路径，让后端统一解析 */
	private static String pathWithQuery(HttpExchange exchange, String path) {
		String query = exchange.getRequestURI().getQuery();
		return query == null || query.isEmpty() ? path : path + "?" + query;
	}

	/**
	 * 从 classpath 读取静态资源文件并返回。
	 */
	static class StaticFileHandler implements HttpHandler {

		private final String resourcePath;
		private final String type;

		StaticFileHandler(String resourcePath, String type) {
			this.resourcePath = resourcePath;
			this.type = type;
		}

		@Override
		public void handle(HttpExchange exchange) throws IOException {
			try (InputStream is = getClass().getResourceAsStream(resourcePath)) {
				if (is == null) {
					String msg = "资源未找到: " + resourcePath;
					byte[] bytes = msg.getBytes(StandardCharsets.UTF_8);
					exchange.sendResponseHeaders(404, bytes.length);
					try (OutputStream os = exchange.getResponseBody()) {
						os.write(bytes);
					}
				} else {
					byte[] bytes = MtrMapCommon.readAll(is);
					String mime = MIME_TYPES.getOrDefault(type, "application/octet-stream");
					exchange.getResponseHeaders().set("Content-Type", mime);
					exchange.getResponseHeaders().set("Cache-Control", "no-cache");
					exchange.sendResponseHeaders(200, bytes.length);
					try (OutputStream os = exchange.getResponseBody()) {
						os.write(bytes);
					}
				}
			}
			exchange.close();
		}
	}
}
