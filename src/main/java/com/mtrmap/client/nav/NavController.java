package com.mtrmap.client.nav;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import com.mtrmap.MtrMapCommon;
import com.mtrmap.client.MapChannel;
import com.mtrmap.config.MtrMapConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;
import org.lwjgl.glfw.GLFW;

/**
 * 游戏内导航控制器。
 *
 * <p>数据流：网页地图把路线 POST 到地图服务的 /api/nav（记在该玩家名下），
 * 客户端这里每秒向服务端领一次任务（服务端取走即删，天然一次性）。
 * 领取与回传都走模组网络包（{@link MapChannel}），不依赖地图 HTTP 服务。
 * 领取到任务后就地保存在本地，之后不再依赖网络；到达判定、Ctrl+X 退出、
 * 完成/中途退出后回传行程记录，全部在本类里完成。
 *
 * <p>进度判定：任务是一串带坐标的步骤，玩家走到当前步骤的目标站附近
 * （水平距离小于 {@link #ARRIVE_RADIUS}，或已进入该站的站台范围）就推进到下一步，走完即完成。
 * 判定每 tick 从最后一步往回扫，所以即使中途某一步因为坐车太快或站台太长没判到，
 * 只要人到了后面的目标站（尤其是终点）也会直接推进 / 结束，不会卡在旧步骤上。
 */
public final class NavController {

    /** 轮询间隔：导航要跟手，1 秒一次 */
    private static final long POLL_INTERVAL_MS = 1000L;
    /** 到达当前步骤目标站的判定半径（方块） */
    private static final double ARRIVE_RADIUS = 16.0;
    /** 距当前步骤目标多近时弹出「即将到达」提示（方块） */
    private static final double ALERT_RADIUS = 80.0;
    /** 「即将到达」横幅展示时长（毫秒） */
    public static final long ALERT_MS = 2600L;
    /** 站台范围外扩多少格仍算「已到站」（站台很长时人可能站在站台一端） */
    private static final double STATION_MARGIN = 6.0;
    /** 步骤目标坐标与车站点位允许的最大偏差（找不到车站就只按半径判定） */
    private static final double STATION_MATCH_RADIUS = 32.0;
    /** 完成后「恭喜任务已完成」的展示时长（毫秒） */
    public static final long DONE_TOAST_MS = 3000L;

    private static volatile String playerUuid;
    private static volatile NavTask task;
    /** 当前任务的 rev：网页用它标识「同一条路线」，相同 rev 的重复下发只刷新展示信息 */
    private static volatile String taskRev;
    private static volatile int stepIndex;
    /** 任务刚收到的时间（用于切换动画） */
    private static volatile long taskArrivedAt;
    /** 当前步骤刚开始的时间（用于切换动画） */
    private static volatile long stepChangedAt;
    /** 全部步骤已完成，正在展示祝贺 */
    private static volatile boolean finished;
    private static volatile long finishedAt;
    /** 已经退出导航（Ctrl+X），不再显示面板 */
    private static volatile boolean stopped;
    /** 导航面板是否被收成胶囊（PgUp 切换） */
    private static volatile boolean collapsed;
    /** 已播报的步骤序号，避免同一步重复播报 */
    private static int narratedStep = -1;
    /** 已经弹过「即将到达」提示的步骤序号，-1 表示当前步骤还没提示 */
    private static volatile int alertStep = -1;
    /** 「即将到达」提示的弹出时间 */
    private static volatile long alertAt;

    private static volatile boolean threadStarted;
    private static boolean ctrlWasDown;

    private NavController() {
    }

    /** 客户端初始化：启动后台轮询线程（只启动一次） */
    public static void start() {
        if (threadStarted) {
            return;
        }
        threadStarted = true;
        Thread thread = new Thread(NavController::loop, "MTRMap-NavPoll");
        thread.setDaemon(true);
        thread.start();
    }

    /** 断开连接：清空当前任务与玩家标识 */
    public static void onDisconnect() {
        playerUuid = null;
        taskRev = null;
        clearTask();
    }

    private static void clearTask() {
        task = null;
        stepIndex = 0;
        finished = false;
        stopped = false;
        collapsed = false;
        narratedStep = -1;
        alertStep = -1;
    }

    // ===== 轮询 =====

    private static void loop() {
        while (true) {
            try {
                String uuid = playerUuid;
                if (uuid != null) {
                    JsonObject obj = fetchTask(uuid);
                    if (obj != null && obj.has("steps")) {
                        NavTask parsed = NavTask.parse(obj);
                        if (parsed != null) {
                            String rev = obj.has("rev") ? obj.get("rev").getAsString() : null;
                            if (rev != null && rev.equals(taskRev)) {
                                // 同一条路线：只刷新展示信息（例如步行距离），进度不动。
                                // 本地已经没有任务说明用户刚 Ctrl+X 退出或已完成这条路线，
                                // 此时忽略重复下发，否则退出后会被周期性重发又拉起来。
                                if (task != null) {
                                    task = parsed;
                                }
                            } else {
                                // 换了路线（换方案 / 换起终点）：整条替换并重新开始
                                taskRev = rev;
                                task = parsed;
                                stepIndex = 0;
                                finished = false;
                                stopped = false;
                                taskArrivedAt = System.currentTimeMillis();
                                stepChangedAt = taskArrivedAt;
                                collapsed = false;
                                narratedStep = -1;
                                alertStep = -1;
                                narrateTask(parsed);
                                announceStart();
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                // 服务端未启动 / 端口未监听时静默重试
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static JsonObject fetchTask(String uuid) {
        // 服务端没装本模组时没有 /api/nav，跳过轮询（否则每 2 秒白等一次超时）
        if (!MtrMapCommon.hasServerMod()) {
            return null;
        }
        String body = MapChannel.request("/api/nav?uuid=" + uuid, null);
        if (body == null) {
            return null;
        }
        JsonElement root = MtrMapCommon.parseJson(body);
        if (!root.isJsonObject()) {
            return null;
        }
        JsonObject obj = root.getAsJsonObject();
        // 服务端没有任务时返回空对象 {}
        return obj.size() == 0 ? null : obj;
    }

    /**
     * 服务端没装本模组时，游戏内地图直接把路线交给导航。
     *
     * <p>参数与 {@code /api/nav} 的请求体相同（{@code {uuid, task}}），
     * 这样两条路径共用 {@link NavTask#parse}，不必维护第二套解析。
     */
    public static void applyLocalTask(JsonObject body) {
        if (body == null || !body.has("task") || !body.get("task").isJsonObject()) {
            return;
        }
        JsonObject obj = body.getAsJsonObject("task");
        NavTask parsed = NavTask.parse(obj);
        if (parsed == null) {
            return;
        }
        String rev = obj.has("rev") ? obj.get("rev").getAsString() : null;
        if (rev != null && rev.equals(taskRev) && task != null) {
            // 同一条路线：只刷新展示信息，进度不动
            task = parsed;
            return;
        }
        taskRev = rev;
        task = parsed;
        stepIndex = 0;
        finished = false;
        stopped = false;
        taskArrivedAt = System.currentTimeMillis();
        stepChangedAt = taskArrivedAt;
        collapsed = false;
        narratedStep = -1;
        alertStep = -1;
        narrateTask(parsed);
        announceStart();
    }

    /**
     * 新任务开始时让 HUD 立刻弹一次横幅：玩家一开导航就有明确反馈，
     * 不用等到走近目标站。
     */
    private static void announceStart() {
        alertStep = 0;
        alertAt = System.currentTimeMillis();
        MtrMapCommon.LOGGER.info("[rbmm-nav] nav start: steps={}", task == null ? 0 : task.steps.length);
    }

    // ===== 每 tick =====

    public static void onClientTick(Minecraft mc) {
        if (mc.player == null) {
            return;
        }
        playerUuid = mc.player.getUUID().toString();

        // Ctrl+X 退出导航（只在没有打开任何界面时响应）
        boolean ctrlDown = isDown(mc, GLFW.GLFW_KEY_LEFT_CONTROL) || isDown(mc, GLFW.GLFW_KEY_RIGHT_CONTROL);
        boolean xDown = isDown(mc, GLFW.GLFW_KEY_X);
        boolean combo = ctrlDown && xDown;
        if (combo && !ctrlWasDown && mc.screen == null && task != null && !finished) {
            exitNavigation();
        }
        ctrlWasDown = combo;

        NavTask t = task;
        if (t == null) {
            return;
        }
        // 完成后展示 3 秒再收起
        if (finished) {
            if (System.currentTimeMillis() - finishedAt >= DONE_TOAST_MS) {
                clearTask();
            }
            return;
        }
        if (stopped) {
            return;
        }

        LocalPlayer player = mc.player;
        // 接近当前步骤的目标站时提前弹一次「即将到达」横幅
        updateArrivalAlert(mc, t, player);
        if (stepIndex >= t.steps.length) {
            finish(t);
            return;
        }
        // 从最后一步往回找：到终点直接结束；中途某步没判到也能跳过去，不会永远卡住
        int reached = -1;
        for (int i = t.steps.length - 1; i >= stepIndex; i--) {
            if (arrivedAt(t.steps[i], player)) {
                reached = i;
                break;
            }
        }
        if (reached < 0) {
            return;
        }
        stepIndex = reached + 1;
        stepChangedAt = System.currentTimeMillis();
        // 换到新的一步：允许它再弹一次到站提示
        alertStep = -1;
        narrateStep(t, stepIndex);
        if (stepIndex >= t.steps.length) {
            finish(t);
        }
    }

    /**
     * 是否已到达某一步的目标站。
     *
     * <p>两个条件满足其一：水平距离在 {@link #ARRIVE_RADIUS} 内，
     * 或人已经站在该站的站台范围内（站台很长时，站台中心离目标点可能远超 16 格）。
     */
    private static boolean arrivedAt(NavTask.Step step, LocalPlayer player) {
        double px = player.getX();
        double pz = player.getZ();
        double dx = px - step.x;
        double dz = pz - step.z;
        if (dx * dx + dz * dz <= ARRIVE_RADIUS * ARRIVE_RADIUS) {
            return true;
        }
        com.mtrmap.client.map.MapModel model = com.mtrmap.client.map.MapDataClient.model();
        if (model == null || model.stations == null) {
            return false;
        }
        // 任务里的坐标就是车站点位，就近找对应车站（避免依赖站名是否一致）
        com.mtrmap.client.map.MapModel.Station target = null;
        double best = STATION_MATCH_RADIUS * STATION_MATCH_RADIUS;
        for (com.mtrmap.client.map.MapModel.Station st : model.stations) {
            double ddx = st.x - step.x;
            double ddz = st.z - step.z;
            double d2 = ddx * ddx + ddz * ddz;
            if (d2 <= best) {
                best = d2;
                target = st;
            }
        }
        if (target == null || !target.hasArea()) {
            return false;
        }
        double minX = Math.min(target.ax1, target.ax2) - STATION_MARGIN;
        double maxX = Math.max(target.ax1, target.ax2) + STATION_MARGIN;
        double minZ = Math.min(target.az1, target.az2) - STATION_MARGIN;
        double maxZ = Math.max(target.az1, target.az2) + STATION_MARGIN;
        return px >= minX && px <= maxX && pz >= minZ && pz <= maxZ;
    }

    /**
     * 接近当前步骤的目标站时记录一次提示时间：HUD 据此弹出「即将到达 XX 站」横幅，
     * 同时（配置开启时）播放一声提示音。每一步只提示一次。
     */
    private static void updateArrivalAlert(Minecraft mc, NavTask t, LocalPlayer player) {
        if (t.steps.length == 0) {
            return;
        }
        int i = Math.min(stepIndex, t.steps.length - 1);
        if (i < 0 || alertStep == i) {
            return;
        }
        NavTask.Step s = t.steps[i];
        double dx = player.getX() - s.x;
        double dz = player.getZ() - s.z;
        if (dx * dx + dz * dz > ALERT_RADIUS * ALERT_RADIUS) {
            return;
        }
        alertStep = i;
        alertAt = System.currentTimeMillis();
        if (MtrMapConfig.isArrivalSoundEnabled()) {
            // 终点站用更高的音，便于和中途到站区分
            float pitch = i == t.steps.length - 1 ? 1.6f : 1.2f;
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_PLING, pitch));
        }
    }

    private static boolean isDown(Minecraft mc, int key) {
        return InputConstants.isKeyDown(mc.getWindow().getWindow(), key);
    }

    /** 走完全部步骤：展示祝贺并回传一条「已完成」行程 */
    private static void finish(NavTask t) {
        if (finished) {
            return;
        }
        finished = true;
        finishedAt = System.currentTimeMillis();
        NavNarrator.speak("导航完成，已到达" + t.toName + "站");
        postTrip(t, "completed");
    }

    /** Ctrl+X：中断导航并回传一条「已停止」行程 */
    private static void exitNavigation() {
        NavTask t = task;
        stopped = true;
        if (t != null) {
            postTrip(t, "stopped");
        }
        // 保留 stopped 标记用于刷新面板，下一 tick 由面板读取；简单起见这里直接清空
        clearTask();
    }

    // ===== 行程回传 =====

    private static void postTrip(NavTask t, String status) {
        final String uuid = playerUuid;
        if (uuid == null) {
            return;
        }
        JsonObject body = new JsonObject();
        body.addProperty("uuid", uuid);
        body.addProperty("status", status);
        body.addProperty("dist", t.dist);
        body.addProperty("timeSec", t.timeSec);
        body.addProperty("transfers", t.transfers);
        body.addProperty("time", t.startedAt > 0 ? t.startedAt : System.currentTimeMillis() / 1000L);
        JsonObject from = new JsonObject();
        from.addProperty("name", t.fromName);
        from.addProperty("x", t.fromX);
        from.addProperty("z", t.fromZ);
        body.add("from", from);
        JsonObject to = new JsonObject();
        to.addProperty("name", t.toName);
        to.addProperty("x", t.toX);
        to.addProperty("z", t.toZ);
        body.add("to", to);

        final String json = body.toString();
        Thread thread = new Thread(() -> postJson(uuid, json), "MTRMap-NavTrip");
        thread.setDaemon(true);
        thread.start();
    }

    private static void postJson(String uuid, String json) {
        // 服务端没装本模组：行程记到本地，网页从本地服务读取（失败同样不影响游戏）
        if (!MtrMapCommon.hasServerMod()) {
            if (com.mtrmap.client.web.LocalMapServer.isRunning()) {
                com.mtrmap.client.web.ClientMapBackend.handleLocal("/api/trips", json);
            }
            return;
        }
        MapChannel.request("/api/trips", json);
    }

    // ===== 供 HUD / waypoint 读取 =====

    public static NavTask getTask() {
        return task;
    }

    /** 导航面板是否处于胶囊（收起）状态 */
    public static boolean isCollapsed() {
        return collapsed;
    }

    /** PgUp：在有导航任务时收起 / 展开面板 */
    public static void toggleCollapsed() {
        if (task == null || finished) {
            return;
        }
        collapsed = !collapsed;
    }

    // ===== 讲述人播报 =====

    /** 新任务到达：播报全程概要 + 第一步 */
    private static void narrateTask(NavTask t) {
        NavNarrator.speak("开始导航，从" + t.fromName + "到" + t.toName
                + "，全程" + Math.round(t.dist) + "米，换乘" + t.transfers + "次");
        narrateStep(t, 0);
    }

    /** 播报某一步该怎么做 */
    private static void narrateStep(NavTask t, int index) {
        if (index < 0 || index >= t.steps.length || index == narratedStep) {
            return;
        }
        narratedStep = index;
        NavTask.Step s = t.steps[index];
        if (s.walk) {
            NavNarrator.speak("步行" + Math.round(s.distance) + "米，前往" + s.to + "站");
        } else {
            NavNarrator.speak("在" + s.from + "站上车，乘坐" + s.line + "，开往" + s.towards
                    + "方向，" + s.rideCount + "站后到" + s.to + "站");
        }
    }

    public static int getStepIndex() {
        return stepIndex;
    }

    /** HUD 用：已经提示过「即将到达」的步骤序号（-1 = 当前步骤还没提示） */
    public static int getAlertStep() {
        return alertStep;
    }

    /** HUD 用：最近一次「即将到达」提示的时间戳 */
    public static long getAlertAt() {
        return alertAt;
    }

    public static boolean isFinished() {
        return finished;
    }

    public static long getFinishedAt() {
        return finishedAt;
    }

    public static long getStepChangedAt() {
        return stepChangedAt;
    }

    public static long getTaskArrivedAt() {
        return taskArrivedAt;
    }

    /**
     * 当前导航要指向的目标坐标（waypoint）。
     * 取当前步骤的目标站；全部走完或没有任务时返回 null。
     */
    public static double[] getWaypoint() {
        NavTask t = task;
        if (t == null || finished) {
            return null;
        }
        int i = Math.min(stepIndex, t.steps.length - 1);
        if (i < 0) {
            return null;
        }
        NavTask.Step s = t.steps[i];
        return new double[]{s.x, s.z};
    }
}
