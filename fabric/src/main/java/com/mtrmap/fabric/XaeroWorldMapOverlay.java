package com.mtrmap.fabric;

import com.mtrmap.MtrMapCommon;
import com.mtrmap.client.map.MapDataClient;
import com.mtrmap.client.map.MapModel;
import com.mtrmap.client.render.GuiSink;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;

import java.lang.reflect.Field;
import java.util.List;

/**
 * Xaero's World Map（XWM）联动：在它的世界地图上叠一层 MTR 线网。
 *
 * <p>实现方式是不碰 Xaero 内部类的：用 Fabric 的 {@link ScreenEvents} 拿到
 * {@code xaero.map.gui.GuiMap} 这个界面渲染完成后的回调，再用反射读它的
 * {@code cameraX / cameraZ / scale / screenScale} 字段，自己把世界坐标换算成
 * 屏幕坐标并画车站圆点与线路折线。
 *
 * <p>这样做的原因：Xaero 的地图元素渲染器（{@code MapElementRenderHandler}）
 * 是把每个元素画在「已经按比例缩放的姿态矩阵」里的，接入需要实现一整套
 * 泛型抽象类；而地图界面的相机参数本身很稳定，换算公式是
 * {@code 屏幕坐标 = 屏幕中心 + (世界坐标 - cameraXZ) * 每格像素数}。
 * 用反射读参数对 Xaero 的版本更新更宽容，也不会因为没有安装 Xaero 而崩。
 *
 * <p>只在装了 {@code xaeroworldmap} 时注册（见 {@code MtrMapFabricClient}）。
 */
public final class XaeroWorldMapOverlay {

	private static final String GUI_MAP_CLASS = "xaero.map.gui.GuiMap";

	private static Field cameraXField;
	private static Field cameraZField;
	private static Field scaleField;
	private static Field screenScaleField;
	private static boolean resolved;

	private XaeroWorldMapOverlay() {
	}

	public static void register() {
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (!isXaeroWorldMap(screen)) {
				return;
			}
			// 地图数据平时只在 F6 窗口打开时轮询；XWM 打开期间也要取数，否则没有线网可画
			MapDataClient.open();
			ScreenEvents.remove(screen).register(s -> MapDataClient.close());
			// 屏幕渲染完成后回调，直接在同一个 GuiGraphics 上叠加线网
			ScreenEvents.afterRender(screen).register((s, graphics, mouseX, mouseY, tick) ->
					draw(s, graphics));
		});
	}

	private static boolean isXaeroWorldMap(Screen screen) {
		return screen != null && GUI_MAP_CLASS.equals(screen.getClass().getName());
	}

	// ===== 绘制 =====

	private static void draw(Screen screen, GuiGraphics graphics) {
		MapModel model = MapDataClient.model();
		if (model == null || !model.loaded || (model.stations.isEmpty() && model.routes.isEmpty())) {
			return;
		}
		double[] view = viewOf(screen);
		if (view == null) {
			return;
		}
		double cameraX = view[0];
		double cameraZ = view[1];
		double ppb = view[2];
		if (!(ppb > 0.0001) || Double.isNaN(ppb) || Double.isInfinite(ppb)) {
			return;
		}

		int width = screen.width;
		int height = screen.height;
		GuiSink sink = new GuiSink(graphics);

		// 线路：缩放越小线越细，避免缩小时整屏被糊成一条色带
		int thickness = (int) Math.max(1, Math.min(8, Math.round(2.0 * Math.sqrt(ppb))));
		for (MapModel.Route route : model.routes) {
			if (route.stations.size() < 2) {
				continue;
			}
			int color = alpha(route.color, 0.85f);
			for (List<double[]> path : route.paths) {
				polyline(sink, path, cameraX, cameraZ, ppb, width, height, color, thickness);
			}
		}

		// 车站圆点：白色底 + 线路色内芯，与模组自己的游戏内地图风格一致
		double radius = Math.max(3.5, Math.min(6.5, 2.5 * Math.sqrt(ppb)));
		if (ppb >= 0.12) {
			for (MapModel.Station station : model.stations) {
				double sx = screenX(station.x, cameraX, ppb, width);
				double sy = screenY(station.z, cameraZ, ppb, height);
				if (offScreen(sx, sy, radius + 2, width, height)) {
					continue;
				}
				filledCircle(sink, sx, sy, radius, 0xFFFFFFFF);
				filledCircle(sink, sx, sy, Math.max(1.5, radius - 1.5), alpha(station.color, 1f));
			}
		}

		// 站名：缩得太小时只显示换乘站，避免文字糊成一片
		if (ppb >= 0.35) {
			Font font = Minecraft.getInstance().font;
			int drawn = 0;
			for (MapModel.Station station : model.stations) {
				if (drawn >= 120) {
					break;
				}
				if (!station.isInterchange() && ppb < 0.6) {
					continue;
				}
				String name = MapModel.splitName(station.name)[0];
				if (name.isEmpty()) {
					continue;
				}
				double sx = screenX(station.x, cameraX, ppb, width);
				double sy = screenY(station.z, cameraZ, ppb, height);
				if (offScreen(sx, sy, 160, width, height)) {
					continue;
				}
				sink.text(font, name, (float) sx, (float) (sy - radius - 11), 0xFFFFFFFF, true);
				drawn++;
			}
		}
		sink.flush();
	}

	private static void polyline(GuiSink sink, List<double[]> points, double cameraX, double cameraZ,
								 double ppb, int width, int height, int color, int thickness) {
		if (points == null || points.size() < 2) {
			return;
		}
		double margin = thickness + 4.0;
		for (int i = 0; i < points.size() - 1; i++) {
			double x1 = screenX(points.get(i)[0], cameraX, ppb, width);
			double y1 = screenY(points.get(i)[1], cameraZ, ppb, height);
			double x2 = screenX(points.get(i + 1)[0], cameraX, ppb, width);
			double y2 = screenY(points.get(i + 1)[1], cameraZ, ppb, height);
			if ((x1 < -margin && x2 < -margin) || (x1 > width + margin && x2 > width + margin)
					|| (y1 < -margin && y2 < -margin) || (y1 > height + margin && y2 > height + margin)) {
				continue;
			}
			line(sink, x1, y1, x2, y2, color, thickness);
		}
	}

	private static double screenX(double worldX, double cameraX, double ppb, int width) {
		return width / 2.0 + (worldX - cameraX) * ppb;
	}

	private static double screenY(double worldZ, double cameraZ, double ppb, int height) {
		return height / 2.0 + (worldZ - cameraZ) * ppb;
	}

	private static boolean offScreen(double x, double y, double margin, int width, int height) {
		return x < -margin || y < -margin || x > width + margin || y > height + margin;
	}

	/** 一条带宽度、端点为圆头的线段（与游戏内地图同一套四边形画法） */
	private static void line(GuiSink sink, double x1, double y1, double x2, double y2, int color, int thickness) {
		double dx = x2 - x1;
		double dy = y2 - y1;
		double len = Math.hypot(dx, dy);
		if (len < 0.0001) {
			return;
		}
		double half = Math.max(0.5, thickness / 2.0);
		double nx = -dy / len * half;
		double ny = dx / len * half;
		sink.quad((float) (x1 + nx), (float) (y1 + ny),
				(float) (x2 + nx), (float) (y2 + ny),
				(float) (x2 - nx), (float) (y2 - ny),
				(float) (x1 - nx), (float) (y1 - ny), color);
	}

	/** 小实心圆：按行扫描填矩形，半径很小（< 8 像素）时开销可以忽略 */
	private static void filledCircle(GuiSink sink, double cx, double cy, double radius, int color) {
		int size = (int) Math.max(2, Math.round(radius * 2));
		int left = (int) Math.round(cx - radius);
		int top = (int) Math.round(cy - radius);
		double r = size / 2.0;
		for (int y = 0; y < size; y++) {
			double dy = y - r + 0.5;
			double half = Math.sqrt(Math.max(0, r * r - dy * dy));
			int x0 = (int) Math.round(left + r - half);
			int x1 = (int) Math.round(left + r + half);
			sink.fill(x0, top + y, x1, top + y + 1, color);
		}
	}

	/** ARGB 颜色按比例调透明度 */
	private static int alpha(int color, float factor) {
		int a = (int) (((color >>> 24) & 0xFF) * factor);
		return (a << 24) | (color & 0xFFFFFF);
	}

	// ===== 相机参数（反射读 Xaero 的私有字段）=====

	/**
	 * 返回 {@code {cameraX, cameraZ, 每格对应的 GUI 像素数}}；读不到时返回 null。
	 */
	private static double[] viewOf(Screen screen) {
		if (!resolved) {
			resolveFields(screen.getClass());
		}
		if (cameraXField == null || cameraZField == null || scaleField == null) {
			return null;
		}
		try {
			double cameraX = cameraXField.getDouble(screen);
			double cameraZ = cameraZField.getDouble(screen);
			// scale 是「每个方块多少原始像素」，屏幕绘制用的是 GUI 像素，要再除以界面缩放
			double guiScale = screenScaleField != null
					? screenScaleField.getDouble(screen)
					: Minecraft.getInstance().getWindow().getGuiScale();
			if (guiScale <= 0) {
				guiScale = 1;
			}
			return new double[]{cameraX, cameraZ, scaleField.getDouble(screen) / guiScale};
		} catch (Throwable t) {
			return null;
		}
	}

	private static synchronized void resolveFields(Class<?> type) {
		if (resolved) {
			return;
		}
		cameraXField = findField(type, "cameraX");
		cameraZField = findField(type, "cameraZ");
		scaleField = findField(type, "scale");
		screenScaleField = findField(type, "screenScale");
		resolved = true;
		if (cameraXField == null || cameraZField == null || scaleField == null) {
			MtrMapCommon.LOGGER.warn("未能读取 Xaero 世界地图的相机参数，地图联动已跳过");
		}
	}

	private static Field findField(Class<?> type, String name) {
		for (Class<?> c = type; c != null; c = c.getSuperclass()) {
			try {
				Field field = c.getDeclaredField(name);
				field.setAccessible(true);
				return field;
			} catch (NoSuchFieldException ignored) {
				// 继续在父类里找
			} catch (Throwable ignored) {
				return null;
			}
		}
		return null;
	}
}
