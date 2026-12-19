package com.mtrmap.client.nav;

import com.mtrmap.MtrMapCommon;
import com.mtrmap.client.render.GuiSink;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

/**
 * 游戏内导航 HUD：把网页「路径查询」的结果精简成一块面板，贴在游戏窗口右上角，
 * 黑底白字，当前进行的任务用灰底高亮。
 *
 * <p>位置每帧按 {@code guiScaledWidth/Height} 重新计算，窗口移动、缩放（含全屏切换）
 * 时面板始终贴着窗口右上角。
 *
 * 动画：任务刚到时整块淡入；一步完成切到下一步时，灰色高亮条从上一行
 * 平滑滑到新的一行（260ms，easeOut），不会生硬跳变。
 *
 * 面板底部固定显示「Ctrl+x可以退出导航哦」；全部走完后显示
 * 「恭喜🎉任务已完成」，3 秒后自动收起。
 */
public final class NavHud {

    private static final int PANEL_W = 196;
    private static final int PAD = 6;
    private static final int ROW_H = 22;
    /** 距窗口边缘的留白（缩放前的逻辑像素） */
    private static final int MARGIN = 8;
    /** 整块面板的缩放系数：让导航窗口比原来小一圈 */
    private static final float SCALE = 0.78f;
    /** 高亮切换动画时长（毫秒） */
    private static final float ANIM_MS = 260f;

    private static final int BG = 0xE6000000;
    private static final int BORDER = 0xFF3A3A3A;
    private static final int TITLE = 0xFFFFFFFF;
    private static final int DIM = 0xFFB8B8B8;
    private static final int FOOTER = 0xFF9A9A9A;
    private static final int HIGHLIGHT = 0xFF555555;
    private static final int ACCENT = 0xFF7EC8E3;

    /** 用于高亮条的行间滑动动画 */
    private static int shownIndex = -1;
    private static int fromIndex = -1;
    private static long animStart;
    /** 面板整块淡入的起点（任务到达时间） */
    private static long fadeStart;

    private NavHud() {
    }

    public static void render(GuiSink sink) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options != null && mc.options.hideGui) {
            return;
        }
        Font font = mc.font;
        int guiW = mc.getWindow().getGuiScaledWidth();
        int guiH = mc.getWindow().getGuiScaledHeight();
        long now = System.currentTimeMillis();

        // 完成祝贺：居中偏上，3 秒后消失
        if (NavController.isFinished()) {
            long dt = now - NavController.getFinishedAt();
            if (dt > NavController.DONE_TOAST_MS) {
                return;
            }
            drawCenteredToast(sink, font, guiW, guiH, dt);
            return;
        }

        NavTask task = NavController.getTask();
        if (task == null) {
            shownIndex = -1;
            fromIndex = -1;
            return;
        }

        // PgUp 收起态：只显示一枚胶囊，里面是当前正在进行的那一步
        if (NavController.isCollapsed()) {
            drawCapsule(sink, font, guiW, task);
            drawGuideArrow(sink, font, mc, guiW, guiH);
            drawAlertToast(sink, font, mc, guiW, guiH, task, now);
            return;
        }

        int idx = NavController.getStepIndex();
        if (idx != shownIndex) {
            fromIndex = shownIndex;
            shownIndex = idx;
            animStart = now;
        }
        if (fadeStart != NavController.getTaskArrivedAt()) {
            fadeStart = NavController.getTaskArrivedAt();
        }

        float titleAlpha = clamp((now - fadeStart) / 200f, 0f, 1f);

        int stepCount = task.steps.length;
        int headLines = 3;                                  // 标题 + 起终点 + 概要
        int contentH = headLines * 10 + stepCount * ROW_H + 14;
        int panelH = contentH + PAD * 2;

        sink.push();
        sink.translate(0f, 0f, 300f);
        // 面板整体按逻辑像素布局，最后统一缩放；窗口尺寸每帧都会读到，
        // 所以窗口一动（缩放/全屏）面板就跟着贴回右上角。
        sink.scale(SCALE);
        int logicalW = Math.round(guiW / SCALE);
        int logicalH = Math.round(guiH / SCALE);
        int x = logicalW - PANEL_W - MARGIN;
        int y = MARGIN;
        if (y + panelH > logicalH - MARGIN) {
            y = Math.max(MARGIN, logicalH - panelH - MARGIN);
        }

        // 面板底 + 边框
        sink.fill(x, y, x + PANEL_W, y + panelH, applyAlpha(BG, titleAlpha));
        border(sink, x, y, PANEL_W, panelH, applyAlpha(BORDER, titleAlpha));

        int tx = x + PAD;
        int innerW = PANEL_W - PAD * 2 - 4;
        int cy = y + PAD;

        // 标题
        text(sink, font, "导航中", tx, cy, applyAlpha(TITLE, titleAlpha));
        cy += 10;

        // 起终点
        String route = fit(font, task.fromName + " → " + task.toName, innerW);
        text(sink, font, route, tx, cy, applyAlpha(ACCENT, titleAlpha));
        cy += 10;

        // 概要
        String summary = fit(font,
                "全程 " + fmtDist(task.dist) + " · 约 " + fmtMin(task.timeSec) + " · 换乘 " + task.transfers,
                innerW);
        text(sink, font, summary, tx, cy, applyAlpha(DIM, titleAlpha));
        cy += 12;

        // 步骤列表
        float p = clamp((now - animStart) / ANIM_MS, 0f, 1f);
        float ease = 1f - (1f - p) * (1f - p);
        int firstRowY = cy;
        int highlight = HIGHLIGHT;
        if (fromIndex >= 0 && fromIndex != idx && fromIndex < stepCount) {
            float hy = lerp(firstRowY + fromIndex * ROW_H, firstRowY + idx * ROW_H, ease);
            sink.fill(x + 3, (int) hy, x + PANEL_W - 3, (int) hy + ROW_H - 2, applyAlpha(highlight, ease));
        } else if (fromIndex < 0 || fromIndex == idx) {
            sink.fill(x + 3, firstRowY + idx * ROW_H, x + PANEL_W - 3,
                    firstRowY + idx * ROW_H + ROW_H - 2, applyAlpha(highlight, titleAlpha));
        }

        for (int i = 0; i < stepCount; i++) {
            NavTask.Step s = task.steps[i];
            int ry = firstRowY + i * ROW_H;
            int c = i == idx ? TITLE : applyAlpha(DIM, 0.75f);
            // 线路色块（乘车步骤）
            int sx = tx;
            if (!s.walk) {
                sink.fill(sx, ry + 1, sx + 3, ry + 11, applyAlpha(opaque(s.color), titleAlpha));
                sx += 7;
            }
            String line1;
            String line2;
            if (s.walk) {
                line1 = "步行 " + fmtDist(s.distance) + (s.dir.isEmpty() ? "" : " 往" + s.dir);
                line2 = "到 " + s.to;
            } else {
                line1 = "在" + s.from + "站上车 · " + s.line;
                line2 = "开往 " + s.towards + " · " + s.rideCount + " 站 → " + s.to;
            }
            text(sink, font, fit(font, line1, innerW - (sx - tx)), sx, ry + 1, c);
            text(sink, font, fit(font, line2, innerW - (sx - tx)), sx, ry + 11, applyAlpha(DIM, 0.85f));
        }

        // 底部提示：Ctrl+x可以退出导航哦
        String footer = fit(font, "Ctrl+x可以退出导航哦", innerW);
        text(sink, font, footer, tx, firstRowY + stepCount * ROW_H + 2, applyAlpha(FOOTER, titleAlpha));

        sink.pop();

        // 屏幕下方的指向箭头与到站横幅：不占用右上角面板
        drawGuideArrow(sink, font, mc, guiW, guiH);
        drawAlertToast(sink, font, mc, guiW, guiH, task, now);
    }

    /**
     * 屏幕中央下方的指向箭头：箭头指向当前步骤的目标站，
     * 下方显示到目标站的直线剩余距离。
     *
     * <p>这里不判断是否打开了界面：1.20.1 的 HUD 在界面之下，界面会自然盖住它；
     * 1.21.1 的 HUD 在界面之上，开地图时也能看到指引。
     */
    private static void drawGuideArrow(GuiSink sink, Font font, Minecraft mc, int guiW, int guiH) {
        if (mc.player == null) {
            diagArrow("no player");
            return;
        }
        double[] wp = NavController.getWaypoint();
        if (wp == null) {
            diagArrow("no waypoint");
            return;
        }
        double dx = wp[0] - mc.player.getX();
        double dz = wp[1] - mc.player.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist < 2.0) {
            diagArrow("too close (" + Math.round(dist) + ")");
            return;
        }
        float ux = (float) (dx / dist);
        float uy = (float) (dz / dist);
        int cx = guiW / 2;
        int cy = Math.round(guiH * 0.64f);
        sink.push();
        sink.translate(0f, 0f, 350f);
        // 先画一圈深色描边，保证在亮色背景（雪地/天空）上也看得清
        drawArrowShape(sink, cx, cy, ux, uy, 1.45f, 0xB0000000);
        drawArrowShape(sink, cx, cy, ux, uy, 1.0f, 0xFF7EC8E3);
        sink.text(font, "剩余 " + fmtDist(dist), cx, cy + 17, 0xFFFFFFFF, true);
        sink.pop();
    }

    private static long lastArrowDiag;

    /** 箭头没画出来时记一条日志（5 秒最多一条），方便排查是哪个条件没满足 */
    private static void diagArrow(String reason) {
        long now = System.currentTimeMillis();
        if (now - lastArrowDiag < 5000L) {
            return;
        }
        lastArrowDiag = now;
        MtrMapCommon.LOGGER.info("[rbmm-nav] guide arrow hidden: {}", reason);
    }

    /** 箭头顶点按「朝向 + 缩放」算出，用两个三角形拼成一个实心三角 */
    private static void drawArrowShape(GuiSink sink, int cx, int cy, float ux, float uy,
                                       float scale, int color) {
        float tipX = cx + ux * 13f * scale;
        float tipY = cy + uy * 13f * scale;
        float baseX = cx - ux * 7f * scale;
        float baseY = cy - uy * 7f * scale;
        float px = -uy * 7f * scale;
        float py = ux * 7f * scale;
        sink.quad(tipX, tipY,
                baseX + px, baseY + py,
                baseX, baseY,
                baseX - px, baseY - py, color);
    }

    /** 「即将到达 XX 站」横幅：任务开始时与到站前 80 格各弹出一次，结束前自动淡出 */
    private static void drawAlertToast(GuiSink sink, Font font, Minecraft mc, int guiW, int guiH,
                                       NavTask task, long now) {
        int idx = NavController.getStepIndex();
        if (idx < 0 || idx >= task.steps.length || NavController.getAlertStep() != idx) {
            return;
        }
        long dt = now - NavController.getAlertAt();
        if (dt < 0 || dt > NavController.ALERT_MS) {
            return;
        }
        float alpha = dt > NavController.ALERT_MS - 500L
                ? clamp((NavController.ALERT_MS - dt) / 500f, 0f, 1f)
                : 1f;
        NavTask.Step s = task.steps[idx];
        double dist = mc.player == null ? s.distance
                : Math.hypot(mc.player.getX() - s.x, mc.player.getZ() - s.z);
        String msg;
        if (s.walk) {
            msg = "步行 " + fmtDist(dist) + " 到 " + s.to + " 站";
        } else if (dist > 120) {
            msg = "前往 " + s.to + " 站";
        } else {
            msg = "即将到达 " + s.to + " 站";
        }
        int w = font.width(msg) + 28;
        int h = 22;
        int x = (guiW - w) / 2;
        int y = guiH / 5;
        sink.push();
        sink.translate(0f, 0f, 400f);
        sink.fill(x, y, x + w, y + h, applyAlpha(BG, alpha));
        border(sink, x, y, w, h, applyAlpha(ACCENT, alpha));
        sink.text(font, msg, x + w / 2f, y + (h - 8) / 2f, applyAlpha(TITLE, alpha), true);
        sink.pop();
    }

    /** 收起态胶囊：贴在右上角，只显示当前正在进行的任务 */
    private static void drawCapsule(GuiSink sink, Font font, int guiW, NavTask task) {
        int idx = NavController.getStepIndex();
        if (idx < 0 || idx >= task.steps.length) {
            return;
        }
        NavTask.Step s = task.steps[idx];
        String text = s.walk
                ? "🚶 步行到 " + s.to + "站"
                : "▶ 在" + s.from + "站上车 · " + s.line + " 开往 " + s.towards;
        text = fit(font, text, guiW / 2);
        int w = font.width(text) + 22;
        int h = 16;
        int x = guiW - w - MARGIN;
        int y = MARGIN;
        sink.push();
        sink.translate(0f, 0f, 300f);
        sink.fill(x, y, x + w, y + h, 0xE6000000);
        border(sink, x, y, w, h, 0xFF3A3A3A);
        int dot = s.walk ? 0xFFFFD040 : opaque(s.color);
        sink.fill(x + 6, y + 5, x + 9, y + 11, dot);
        sink.text(font, text, x + w / 2f + 1f, y + 4, TITLE, true);
        sink.pop();
    }

    /** 完成祝贺横幅 */
    private static void drawCenteredToast(GuiSink sink, Font font, int guiW, int guiH, long dt) {
        float alpha = dt > NavController.DONE_TOAST_MS - 500L
                ? clamp((NavController.DONE_TOAST_MS - dt) / 500f, 0f, 1f)
                : 1f;
        String msg = "恭喜🎉任务已完成";
        int w = font.width(msg) + 28;
        int h = 24;
        int x = (guiW - w) / 2;
        int y = guiH / 4;
        sink.push();
        sink.translate(0f, 0f, 400f);
        sink.fill(x, y, x + w, y + h, applyAlpha(BG, alpha));
        border(sink, x, y, w, h, applyAlpha(ACCENT, alpha));
        sink.text(font, msg, x + w / 2f, y + (h - 8) / 2f, applyAlpha(TITLE, alpha), true);
        sink.pop();
    }

    // ===== 小工具 =====

    private static void border(GuiSink sink, int x, int y, int w, int h, int color) {
        sink.fill(x, y, x + w, y + 1, color);
        sink.fill(x, y + h - 1, x + w, y + h, color);
        sink.fill(x, y, x + 1, y + h, color);
        sink.fill(x + w - 1, y, x + w, y + h, color);
    }

    /** 左对齐文字：GuiSink.text 居中，这里换算成中心坐标 */
    private static void text(GuiSink sink, Font font, String s, int left, int y, int color) {
        sink.text(font, s, left + font.width(s) / 2f, y, color, true);
    }

    /** 截断结果的缓存：HUD 每帧对同样的字符串调多次 fit，宽度计算在热路径上 */
    private static final java.util.Map<String, String> FIT_CACHE = new java.util.HashMap<>();

    /** 超宽时截断并加省略号 */
    private static String fit(Font font, String s, int maxW) {
        if (s == null) {
            return "";
        }
        String key = maxW + "\u0000" + s;
        String cached = FIT_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        String result;
        if (font.width(s) <= maxW) {
            result = s;
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                String next = sb.toString() + s.charAt(i);
                if (font.width(next + "…") > maxW) {
                    break;
                }
                sb.append(s.charAt(i));
            }
            result = sb + "…";
        }
        if (FIT_CACHE.size() > 512) {
            FIT_CACHE.clear();
        }
        FIT_CACHE.put(key, result);
        return result;
    }

    private static String fmtDist(double meters) {
        if (meters >= 1000) {
            return String.format("%.1fkm", meters / 1000.0);
        }
        return Math.round(meters) + "m";
    }

    private static String fmtMin(double sec) {
        int m = (int) Math.round(sec / 60.0);
        if (m < 1) {
            m = 1;
        }
        return m + "分钟";
    }

    private static int opaque(int argb) {
        return (argb & 0x00FFFFFF) | 0xFF000000;
    }

    private static int applyAlpha(int argb, float alpha) {
        int a = (argb >>> 24) & 0xFF;
        int na = Math.round(a * clamp(alpha, 0f, 1f));
        return (na << 24) | (argb & 0x00FFFFFF);
    }

    private static float clamp(float v, float min, float max) {
        return v < min ? min : (v > max ? max : v);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
