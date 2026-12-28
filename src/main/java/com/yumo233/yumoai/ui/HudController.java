package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.render.FrameTimingHud;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.core.YumoAiHistory;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.YumoAiSession;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;

import net.minecraft.client.Minecraft;

/**
 * HUD 的创建 / 定位 / 渲染 / 显隐与统计。
 *
 * <p>由 {@link YumoAiUi} 的公开静态方法委托调用；会话状态读 {@link ChatSessionController}。</p>
 */
final class HudController {

    private HudController() {
    }

    /**
     * HUD 贴下边时离视口底最少留多少 GUI px：快捷栏 22 高 + 4 留白。
     *
     * <p>快捷栏在视口底部居中（3 档实测 gui y=266..288、x=165..347，视口 512×288），
     * 配置里的 {@code hudOffsetY} 默认只有 10，会让面板底边压在快捷栏上；这里兜住下限。
     * 样式表里的 {@code --ya-hud-bottom} 也是 26，但 Java 写的 inline style 优先级更高，
     * 所以真正的下限在 {@link #positionHud()} 里。</p>
     */
    static final int HUD_BOTTOM_CLEARANCE_PX = 26;

    /** HUD 只显示最近这么多条。 */
    static final int HUD_LINES = 6;
    /** HUD 刷新节流：每隔这么多 tick 更新一次（20 tick = 1 秒）。 */
    static final int HUD_UPDATE_INTERVAL_TICKS = 4;
    /** 空态类名：一行可显示的都没有时挂到 body 上，让 micro 形态把整块面板收掉（样式见 chat.css）。 */
    static final String HUD_EMPTY_CLASS = "hud-empty";

    // ------------------------------------------------------------------ HUD 状态

    static Document hudDoc;
    static String hudKey = "";
    static String hudHintKey = "";
    static int hudTickCounter;
    /** 运行期的 HUD 显示开关覆盖；null 表示跟着配置走。 */
    static Boolean hudOverride;
    static boolean hudFailedOnce;

    // ---- HUD 统计（H7：证明不每帧重建、给出渲染耗时量级） ----
    /** 这次 HUD 建立的时间点。 */
    static long hudBornAtNs;
    /** 建立时文档的整页重建代数（AUI 每整棵 DOM 重建一次 +1）。 */
    static long hudRefreshGenerationAtCreate;
    /**
     * 上一次「按当前代数写过位置和内容」的代数。AUI 重载资源（F3+T / 本模组更新页面后
     * 调 {@code ClientLoader.reloadResources}）会整棵重建 DOM：inline style 和日志行都会没，
     * 而内容指纹没变，所以必须靠代数变化发现「该重写一遍」。
     */
    static long hudGenerationSeen;
    /** 本次 HUD 生命周期内我们主动整块重建日志 DOM 的次数。 */
    static int hudLogRebuilds;
    /** renderHud 被调用的次数。 */
    static int hudRenderCalls;
    /** renderHud 自己的累计耗时（纳秒），只算 DOM 更新，不算 AUI 绘制。 */
    static long hudRenderNanos;

    /** 客户端每 tick 的 HUD：按开关决定显示或拆掉，内容更新按 {@link #HUD_UPDATE_INTERVAL_TICKS} 节流。 */
    static void tick(Minecraft mc) {
        if (shouldShowHud()) {
            ensureHud(mc);
            if (++hudTickCounter >= HUD_UPDATE_INTERVAL_TICKS) {
                hudTickCounter = 0;
                renderHud();
            }
        } else {
            removeHud();
        }
    }

    /** 运行期显示 / 隐藏 HUD（不动配置文件）。 */
    public static void setHudVisible(boolean visible) {
        hudOverride = visible;
        if (!visible) {
            removeHud();
        } else {
            hudKey = "";
            ensureHud(Minecraft.getInstance());
        }
    }

    public static boolean isHudVisible() {
        return hudDoc != null && hudDoc.isActive();
    }

    /** 配置改了（锚点 / 偏移 / 开关）之后立刻重排一次。 */
    public static void applyHudConfig() {
        hudKey = "";
        if (shouldShowHud()) {
            ensureHud(Minecraft.getInstance());
            positionHud();
            renderHud();
        } else {
            removeHud();
        }
    }

    static boolean shouldShowHud() {
        Boolean o = hudOverride;
        if (o != null) {
            return o;
        }
        return YumoAiConfig.hudEnabled();
    }

    static void ensureHud(Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null) {
            // 主菜单 / 还没进世界：先等进世界再说。
            return;
        }
        if (hudDoc != null && hudDoc.isActive()) {
            // 已经挂在平面叠层上了。位置只在「刚建好」和「配置改了」时写，不要每 tick 重排。
            // 例外：AUI 整页重建过（资源重载）——inline style 和日志行全没了，得重写一遍。
            long generation = hudDoc.getRefreshGeneration();
            if (generation != hudGenerationSeen) {
                hudGenerationSeen = generation;
                hudKey = "";
                hudHintKey = "";
                positionHud();
                renderHud();
            }
            return;
        }
        try {
            // 用**平面文档**（非 persistent）：AUI 会在「没有界面」的每一帧把它画在游戏画面之上
            // （Client.drawOverlay → RenderGuiEvent.Post），正是 HUD 要的叠法。
            // 不用 ApricityUI.createInWorldDocument：那份文档只会跟着 WorldWindow 画，
            // 而 AUI 的普通界面渲染明确跳过 inWorld 文档 —— 那就是旧版 HUD 永远看不见的原因。
            // 也不用 ApricityUI.createDocument：它 setReloadPersistent(true)，
            // 会在背包 / 暂停等原版界面上再叠一层（还可能挡鼠标）；非 persistent 的平面文档
            // 只在 screen==null 时画，界面一开就消失，天然不挡聊天输入。
            Document created = Document.create(YumoAiUi.HUD_PATH);
            if (created == null) {
                throw new IllegalStateException("页面模板缺失或创建失败：" + YumoAiUi.HUD_PATH);
            }
            hudDoc = created;
            hudFailedOnce = false;
            hudKey = "";
            hudHintKey = "";
            // 页面是 mode=gui：5 档以上给文档补 zoom，建完立刻设，别等下一 tick。
            AuiViewportCompensation.applyTo(created, YumoAiUi.HUD_PATH);
            hudBornAtNs = System.nanoTime();
            hudRefreshGenerationAtCreate = created.getRefreshGeneration();
            hudGenerationSeen = hudRefreshGenerationAtCreate;
            hudLogRebuilds = 0;
            hudRenderCalls = 0;
            hudRenderNanos = 0L;
            positionHud();
            renderHud();
        } catch (Throwable t) {
            hudDoc = null;
            if (!hudFailedOnce) {
                hudFailedOnce = true;
                YumoAiMod.LOGGER.warn("[yumoai-ai] 创建 HUD 页面失败（{}）：{}", YumoAiUi.HUD_PATH, t.toString());
            }
        }
    }

    static void removeHud() {
        Document doc = hudDoc;
        hudDoc = null;
        hudKey = "";
        hudHintKey = "";
        // 统计要在「文档被 dispose 之前」取：整页重建代数必须读活着的文档。
        String stats = hudStats(doc);
        try {
            ApricityUI.removeDocument(YumoAiUi.HUD_PATH);
        } catch (Throwable ignored) {
            // 已经没了就算了。
        }
        if (stats != null) {
            YumoAiMod.LOGGER.info("[yumoai-ai] HUD 统计：{}", stats);
        }
    }

    /** H7 证据：这次 HUD 挂了多久、整页重建了几次、我们自己重排了几次、AUI 绘制耗时量级。 */
    private static String hudStats(Document doc) {
        if (doc == null || !doc.isActive() || hudBornAtNs == 0L) {
            return null;
        }
        long aliveNs = System.nanoTime() - hudBornAtNs;
        long pageRebuilds = Math.max(0L, doc.getRefreshGeneration() - hudRefreshGenerationAtCreate);
        double aliveSeconds = aliveNs / 1_000_000_000.0d;
        double domMillis = hudRenderNanos / 1_000_000.0d;
        double domAvg = hudRenderCalls == 0 ? 0.0d : domMillis / hudRenderCalls;
        String timing = FrameTimingHud.frameStatsText();
        return String.format(
                Locale.ROOT,
                "存在 %.1f 秒，整页重建 %d 次，日志重排 %d 次，DOM 更新 %d 次 / 累计 %.3f ms"
                        + "（avg %.4f ms）%s",
                aliveSeconds,
                pageRebuilds,
                hudLogRebuilds,
                hudRenderCalls,
                domMillis,
                domAvg,
                timing == null ? "；AUI 绘制耗时未采样（debug.frameTimingHud 关闭）"
                        : "；AUI 绘制耗时 max/min/avg = " + timing);
    }

    /**
     * 按配置把 HUD 面板摆到对应的角上。
     *
     * <p>四个方向全部写进 inline style：样式表里 {@code .ya-hud-panel} 有默认的
     * {@code left/bottom}，只覆盖其中两个的话，AUI 的定位解析（{@code Position.resolveOutOfFlowOffset}）
     * 会优先认 {@code left}/{@code top}，右、下角就会被固定在左上。用 {@code auto} 把不用的那两个显式关掉
     * （{@code Position.isSet} 把 {@code auto} 当未设置）。</p>
     */
    private static void positionHud() {
        Document doc = hudDoc;
        if (doc == null || !doc.isActive()) {
            return;
        }
        Element panel = doc.getElementById("ya-hud-panel");
        if (panel == null) {
            return;
        }
        int x = YumoAiConfig.hudOffsetX();
        // 下边锚点的 offsetY 不能小于快捷栏高度，否则面板会被快捷栏压住。
        int y = switch (YumoAiConfig.hudAnchor()) {
            case BOTTOM_LEFT, BOTTOM_RIGHT -> Math.max(YumoAiConfig.hudOffsetY(), HUD_BOTTOM_CLEARANCE_PX);
            case TOP_LEFT, TOP_RIGHT -> YumoAiConfig.hudOffsetY();
        };
        String px = "px;";
        String anchor = switch (YumoAiConfig.hudAnchor()) {
            case TOP_LEFT -> "left:" + x + px + "top:" + y + px + "right:auto;bottom:auto;";
            case TOP_RIGHT -> "right:" + x + px + "top:" + y + px + "left:auto;bottom:auto;";
            case BOTTOM_LEFT -> "left:" + x + px + "bottom:" + y + px + "right:auto;top:auto;";
            case BOTTOM_RIGHT -> "right:" + x + px + "bottom:" + y + px + "left:auto;top:auto;";
        };
        panel.setInlineStyleCssText("position:fixed;" + anchor);
    }

    /** 重画 HUD 的最近几条消息（内容没变就什么都不做）。 */
    private static void renderHud() {
        Document doc = hudDoc;
        if (doc == null || !doc.isActive()) {
            return;
        }
        Element log = doc.getElementById("ya-hud-log");
        if (log == null) {
            return;
        }
        long startedNs = System.nanoTime();
        hudRenderCalls++;
        int limit = hudLineLimit(doc);
        List<String> lines = hudLines(limit);
        // 空态就把整块面板收掉：micro 形态下日志区空、提示行又被 CSS 收起，剩下的只有底色加边框，
        // 就是一整块 176×22 的空黑框。类名切换放在 key 判重之外，每轮都对齐一次，事件清空后能自愈。
        Element body = doc.body;
        if (body != null) {
            boolean empty = hudEmpty(lines);
            if (empty != body.getClassList().contains(HUD_EMPTY_CLASS)) {
                if (empty) {
                    body.getClassList().add(HUD_EMPTY_CLASS);
                } else {
                    body.getClassList().remove(HUD_EMPTY_CLASS);
                }
            }
        }
        String key = limit + "\u0001" + String.join("\u0001", lines);
        if (!key.equals(hudKey)) {
            hudKey = key;
            hudLogRebuilds++;
            log.setInnerHTML("");
            for (String line : lines) {
                Element row = doc.createElement("div");
                row.setTextContent(line);
                log.appendChild(row);
            }
        }
        Element hint = doc.getElementById("ya-hud-hint");
        if (hint != null) {
            String hintText = hudHint();
            // setTextContent 即使内容一样也会清一遍子节点，没必要每隔 4 tick 白跑一趟。
            if (!hintText.equals(hudHintKey)) {
                hudHintKey = hintText;
                hint.setTextContent(hintText);
            }
        }
        hudRenderNanos += System.nanoTime() - startedNs;
    }

    /**
     * 空态判据：这一轮一条可显示的行都没有（历史 / 待发 / 正在出的 / 错误全空）。
     *
     * <p>空态时 {@link #renderHud()} 给 body 挂 {@link #HUD_EMPTY_CLASS}，对外的可见性完全交给
     * chat.css：只有 micro 形态（176×22）会被整块藏掉，其余形态还有提示行，照常显示。
     * 留着这个纯函数是为了让「空 / 非空」这个分叉本身可单测，不必起客户端。</p>
     */
    static boolean hudEmpty(List<String> lines) {
        return lines.isEmpty();
    }

    private static String hudHint() {
        NodeStatus node = NodeSelector.get().current();
        String where = node.hudText();
        YumoAiRuntime.State state = YumoAiRuntime.state();
        // 引擎自己的三种状态优先：启动中 / 空闲已停 / 就绪。
        if (state == YumoAiRuntime.State.STARTING) {
            return "引擎：启动中";
        }
        if (state == YumoAiRuntime.State.STOPPED && YumoAiRuntime.idleStopped()) {
            return "引擎：空闲已停";
        }
        if (state != YumoAiRuntime.State.READY && node.source() == NodeStatus.Source.NONE) {
            String missing = YumoAiRuntime.missingText();
            return missing.isEmpty() ? "引擎：" + YumoAiRuntime.stateText() : missing;
        }
        if (ChatSessionController.busy) {
            return "AI 正在想…｜" + where;
        }
        if (state == YumoAiRuntime.State.READY && node.source() == NodeStatus.Source.LOCAL) {
            return "引擎：就绪｜按 V 说话";
        }
        return where + "｜按 V 说话";
    }

    /**
     * 当前预算高度下 HUD 最多留几行：按 {@link AuiViewportCompensation.Plan#height()} 分档，
     * 不认形态名——预算表加档 / 改名字时这里自动跟上。<br>
     * 一行日志 + 边框与内边距约 12，故 24 高只够 1 行（persistent-micro 22）、
     * 60 高够 2 行（compact 52），再往上按设计 6 行（full 104）。
     */
    private static int hudLineLimit(Document doc) {
        AuiViewportCompensation.Plan plan = AuiViewportCompensation.appliedPlan(doc);
        if (plan == null) {
            return HUD_LINES;
        }
        if (plan.height() < 40) {
            return 1;
        }
        if (plan.height() < 80) {
            return 2;
        }
        return HUD_LINES;
    }

    /** HUD 要显示的最近几条：历史 + 正在发的 + 正在出的 + 错误。 */
    private static List<String> hudLines(int limit) {
        List<String> all = new ArrayList<>();
        for (YumoAiHistory.Entry e : YumoAiSession.history().snapshot()) {
            all.add((e.user ? "你：" : "AI：") + ChatTranscriptView.oneLine(ChatTranscriptView.displayText(e)));
        }
        if (ChatSessionController.pendingUser != null || !ChatSessionController.pendingImages.isEmpty()) {
            String body = ChatSessionController.pendingUser != null
                    ? ChatTranscriptView.oneLine(ChatSessionController.pendingUser) : "[照片 × " + ChatSessionController.pendingImages.size() + "]";
            all.add("你：" + body);
        }
        if (!ChatSessionController.liveText.isEmpty()) {
            all.add("AI：" + ChatTranscriptView.oneLine(ChatSessionController.liveText) + "▌");
        }
        if (ChatSessionController.errorText != null) {
            all.add("⚠ " + ChatTranscriptView.oneLine(ChatSessionController.errorText));
        }
        if (all.size() <= limit) {
            return all;
        }
        return new ArrayList<>(all.subList(all.size() - limit, all.size()));
    }
}
