package com.mtrmap.client.web;

import com.mtrmap.MtrMapCommon;
import com.mtrmap.server.AvatarHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;

import java.util.UUID;

/**
 * 本地网页的头像来源：直接读客户端玩家列表里已经同步好的 GameProfile。
 *
 * <p>离线服务器上玩家可能没有皮肤纹理，此时返回空数组，网页会显示默认头像。
 * 下载与裁剪复用服务端的 {@link AvatarHandler}，缓存也共用。
 */
public final class ClientAvatars {

	private static final byte[] EMPTY = new byte[0];

	private ClientAvatars() {
	}

	public static byte[] get(String uuidStr) {
		if (uuidStr == null || uuidStr.isEmpty()) {
			return EMPTY;
		}
		try {
			Minecraft client = Minecraft.getInstance();
			ClientPacketListener connection = client.getConnection();
			if (connection == null) {
				return EMPTY;
			}
			PlayerInfo info = connection.getPlayerInfo(UUID.fromString(uuidStr));
			if (info == null) {
				return EMPTY;
			}
			String skinUrl = AvatarHandler.skinUrlOf(info.getProfile());
			return AvatarHandler.getAvatarFromSkinUrl(uuidStr, skinUrl);
		} catch (Exception e) {
			MtrMapCommon.LOGGER.debug("获取客户端头像失败: " + uuidStr, e);
			return EMPTY;
		}
	}
}
