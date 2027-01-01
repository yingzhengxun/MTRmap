package com.mtrmap.server;

/**
 * 地图 HTTP 服务的取数后端。
 *
 * <p>同一个 {@link MapHttpServer} 既能跑在服务端（数据来自服务端 MTR 存档），
 * 也能跑在只装了客户端的玩家机器上（数据来自 MTR 的客户端同步缓存），
 * 差别只在下面这两个方法怎么实现。
 */
public interface MapHttpBackend {

	/**
	 * 处理一次 {@code /api/...} 请求，返回响应体 JSON 文本。
	 *
	 * @param pathWithQuery 完整路径（含查询串），如 {@code /api/trips?uuid=...}
	 * @param body          POST 体；GET 请求为 null
	 * @param remoteIp      请求来源 IP（已归一化），本地服务端为 127.0.0.1
	 */
	String handle(String pathWithQuery, String body, String remoteIp);

	/** 玩家头像 PNG；没有时返回空数组 */
	byte[] avatar(String uuid);
}
