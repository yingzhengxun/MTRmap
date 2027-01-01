package com.mtrmap.client.web;

import com.mtrmap.MtrMapCommon;
import com.mtrmap.config.MtrMapConfig;
import com.mtrmap.server.MapHttpServer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;

/**
 * 只装了客户端时的本地网页地图服务。
 *
 * <p>连接「没装本模组的服务器」时，进服后等一小段时间仍收不到服务端的端口同步包，
 * 就在本机 {@code 127.0.0.1:1145} 起一个只监听环回的 HTTP 服务：
 * 网页、图片、API 全部由客户端自己提供，数据来自 MTR 已经同步到客户端的缓存。
 *
 * <p>如果对方服务器其实装了本模组、只是端口包晚到，这里会在收到端口后立刻停掉本地服务，
 * 改用服务端那份网页与数据，避免两套数据打架。
 */
public final class LocalMapServer {

	/** 进服后等多久（tick）还没收到服务端端口包，就认为对方没装本模组 */
	private static final int START_DELAY_TICKS = 60;

	private static volatile boolean running;
	/** 本服务器已经尝试过启动（失败也不每个 tick 重试） */
	private static volatile boolean attempted;
	private static volatile int port;
	private static int waitTicks;

	private LocalMapServer() {
	}

	public static boolean isRunning() {
		return running;
	}

	/** 实际监听的端口（0 表示未启动） */
	public static int getPort() {
		return port;
	}

	/** 客户端每个 tick 调用：判定是否需要启动 / 停止本地网页服务 */
	public static void onClientTick(Minecraft client) {
		if (client.player == null || client.level == null) {
			waitTicks = 0;
			return;
		}
		if (MtrMapCommon.hasServerMod()) {
			// 服务端装了本模组：用服务端的网页地图，本地这份必须让位
			if (running) {
				stop("服务端已安装本模组");
			}
			waitTicks = 0;
			attempted = false;
			return;
		}
		// 单人 / 局域网主机由集成服务端提供网页，不重复监听
		if (client.hasSingleplayerServer()) {
			return;
		}
		if (running || attempted) {
			return;
		}
		if (++waitTicks < START_DELAY_TICKS) {
			return;
		}
		attempted = true;
		start(client);
	}

	/**
	 * 玩家主动打开网页时调用：条件满足就立刻启动，不必等 60 tick。
	 * 服务端其实装了本模组时返回 false，由调用方改用服务端地址。
	 */
	public static boolean ensureStarted() {
		if (running) {
			return true;
		}
		Minecraft client = Minecraft.getInstance();
		if (client.player == null || client.level == null
				|| MtrMapCommon.hasServerMod() || client.hasSingleplayerServer()) {
			return false;
		}
		attempted = true;
		start(client);
		return running;
	}

	/** 断开连接：停止本地服务，下次进服重新判定 */
	public static void stop() {
		stop(null);
	}

	private static void stop(String reason) {
		if (running) {
			MapHttpServer.stop();
			running = false;
			port = 0;
			if (reason != null) {
				MtrMapCommon.LOGGER.info("本地网页地图已停止：{}", reason);
			}
		}
		waitTicks = 0;
		attempted = false;
	}

	private static void start(Minecraft client) {
		int preferred = MtrMapConfig.getPort();
		try {
			int actual = MapHttpServer.start(preferred, new ClientMapBackend(), true);
			running = true;
			port = actual;
			MtrMapCommon.LOGGER.info("服务端未安装本模组，本地网页地图已启动：http://localhost:{}", actual);
			if (client.player != null) {
				String text = actual == preferred
						? "§a[rbmm] 本地网页地图已开启：http://localhost:" + actual
						: "§e[rbmm] 端口 " + preferred + " 已被占用，本地网页地图已顺延到 http://localhost:" + actual;
				client.player.displayClientMessage(Component.literal(text), false);
			}
		} catch (IOException e) {
			MtrMapCommon.LOGGER.error("本地网页地图启动失败：{} 起的 {} 个端口都不可用",
					preferred, MapHttpServer.MAX_PORT_ATTEMPTS, e);
			if (client.player != null) {
				client.player.displayClientMessage(Component.literal(
						"§c[rbmm] 本地网页地图启动失败：" + preferred + " 起的 "
								+ MapHttpServer.MAX_PORT_ATTEMPTS + " 个端口都不可用"), false);
			}
		}
	}
}
