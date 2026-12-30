package com.yumo233.yumoai.ui;

import java.util.List;

import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.core.YumoAiClient;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.YumoAiSession;
import com.yumo233.yumoai.model.NodeSelector;

import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * 单次对话的即时状态：进行中 / 增量 / 失败提示 / 输入草稿，以及客户端 tick 与登录事件入口。
 *
 * <p>由 {@link YumoAiUi} 的公开静态方法委托调用；渲染交给 {@link ChatTranscriptView}、
 * HUD 交给 {@link HudController}、计划面板交给 {@link PlanPanelController}。</p>
 */
final class ChatSessionController {

    private ChatSessionController() {
    }

    // ------------------------------------------------------------------ 只显示、不进历史的状态

    /** 玩家刚发出、还没回的话。成功后才进历史，所以要先单独显示。 */
    static String pendingUser;
    /** 本条消息的截图相对路径，按附件顺序排列。 */
    static List<String> pendingImages = List.of();
    static final PhotoDraft DRAFT = new PhotoDraft();
    /** 本轮已经收到的累计文本（流式，逐字变长）。 */
    static String liveText = "";
    /** 最近一次错误，中文人话。 */
    static String errorText;
    /** 有没有一轮在跑。 */
    static boolean busy;
    /** 面板底部状态行。 */
    static String statusText = "按 Enter 发送，Esc 关闭";

    // ------------------------------------------------------------------ 草稿 / 生命周期标记

    /** 聊天输入框的草稿：打开计划详情面板时存下来，回来时填回去（「继续规划」用的就是它）。 */
    static String draftInput = "";

    /** 进游戏后自动拉起引擎只做一次。 */
    static boolean autoStartDone;

    // ================================================================== 生命周期（由 YumoAiClientSetup 挂事件）

    /** 客户端每 tick：HUD 刷新、自动起引擎、按键、延迟焦点/滚动。 */
    public static void onClientTick(ClientTickEvent.Post event) {
        // 引擎空闲自动停：放最前面，连标题屏（mc == null 的极早期）也能查。
        YumoAiRuntime.tickIdle();

        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }

        // AUI 文档的档位补偿：页面是 mode=gui，AUI 自己把文档档位封顶在 5 档，
        // 实际档位更高时得给文档补一个 zoom（见 AuiGuiScale）。创建 / 重载 / 玩家改界面缩放
        // 三种时机都靠这一句收口，zoom 没变时不会被重新布局。
        AuiViewportCompensation.tick(mc);

        ChatTranscriptView.tickPhotoSizeRetry();

        // 只读探针的自动模式（同理：环境变量 / -D / run/ 下的开关文件），默认关，不产生日志。
        YumoAiUiProbe.tickAuto();

        // 页面资源必须先落到 gameDir 下并让 AUI 重扫一遍，后面建 HUD / 开面板才有页面可读。
        // 放在第一次 tick 做：模组构造期 Minecraft.getInstance() 还不一定有 gameDir。
        UiPages.ensurePagesOnce();

        // 进世界后按配置自动拉起引擎（只做一次；/yumoai on 可以手动再起）。
        if (!autoStartDone && mc.player != null) {
            autoStartDone = true;
            if (YumoAiHardwareConfig.engineAutoStart()) {
                YumoAiRuntime.ensureStarted(
                        () -> { },
                        err -> noteStartupFailed(err));
            }
        }

        // HUD 内容 + 位置
        HudController.tick(mc);

        // 节点表的选点结果每 2 秒在后台探一次（HUD / 面板要显示「AI 跑在：谁」）。
        if (mc.player != null) {
            NodeSelector.get().refreshAsync(YumoAiClient::resolveNode);
            // 引擎刚起来 / 关了共享，能力描述就变了，顺手告诉服务端一声。
            com.yumo233.yumoai.client.ClientNodeTable.get().announceIfChanged();
        }

        // 面板：延迟聚焦 / 延迟滚动
        ChatTranscriptView.flushPending();
    }

    /** 进世界：建 HUD。 */
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        // 每个新世界都重新判断一次「要不要自动起引擎」，这样改了配置 / 上次起失败都能重试。
        autoStartDone = false;
        // 注意：不清 hudOverride。运行期「/yumoai hud off」是这一局的选择，进新世界不该被抹掉；
        // 要改回来就用 /yumoai hud on，或者去配置文件里改 hud.enabled。
        HudController.hudKey = "";
        HudController.removeHud();
        if (HudController.shouldShowHud()) {
            HudController.ensureHud(Minecraft.getInstance());
        }
    }

    /** 退世界：拆 HUD，历史清空（重开一局就是新对话），节点表也一并丢掉。 */
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        HudController.removeHud();
        resetChatState();
        YumoAiSession.clear();
        com.yumo233.yumoai.client.ClientNodeTable.get().clear();
        com.yumo233.yumoai.model.NodeSelector.get().clearCurrent();
        UiPages.chatScreen = null;
        ChatTranscriptView.boundChatDoc = null;
    }

    // ================================================================== 聊天状态（由 YumoAi 的回调驱动）

    /** 玩家刚发出一句话。 */
    public static void noteUserSent(String text) {
        noteUserSent(text, "");
    }

    /**
     * 玩家刚发出一条消息（可能带截图）。
     *
     * <p>带图时 {@code caption} 可以为空：聊天区只画照片，不画空文字泡；
     * 没图（截图落盘失败）且没写字时退回原来的「发了一张截图」占位。</p>
     */
    public static void noteUserSent(String text, String imagePath) {
        startTurn(text, imagePath == null || imagePath.isBlank() ? List.of() : List.of(imagePath));
    }

    static void notePhotosSent(String text, List<String> paths) {
        if (DRAFT.accepted(text, paths)) {
            ChatTranscriptView.clearComposer();
        }
        startTurn(text, paths);
    }

    private static void startTurn(String text, List<String> paths) {
        pendingImages = List.copyOf(paths);
        boolean hasImage = !paths.isEmpty();
        String caption = text == null ? "" : text;
        pendingUser = hasImage ? (caption.isEmpty() ? null : caption)
                : (caption.isEmpty() ? "[发了一张截图]" : caption);
        liveText = "";
        errorText = null;
        busy = true;
        statusText = "AI 正在想…";
        // 计划卡的状态（待确认 / 已确认 / 已取消）留着不动：它只在卡片和详情面板里显示，
        // 消息区不打回执，所以这里不用清任何一次性提示。
        ChatTranscriptView.logKey = "";
        ChatTranscriptView.renderChatNow();
    }

    /** 收到一段（累计）回复。 */
    public static void noteDelta(String accumulated) {
        liveText = accumulated == null ? "" : accumulated;
        ChatTranscriptView.renderChatNow();
    }

    /** 本轮正常结束：历史里已经有这一对了，清掉临时状态。 */
    public static void noteFinished() {
        DRAFT.finished();
        pendingUser = null;
        pendingImages = List.of();
        liveText = "";
        errorText = null;
        busy = false;
        statusText = "按 Enter 发送，Esc 关闭";
        ChatTranscriptView.logKey = "";
        ChatTranscriptView.renderChatNow();
    }

    /** 本轮失败：不进历史，弹一条红边提示。 */
    public static void noteFailed(String friendly) {
        pendingUser = null;
        pendingImages = List.of();
        liveText = "";
        errorText = friendly == null ? "出了点问题。" : friendly;
        busy = false;
        String retry = DRAFT.failed();
        if (retry != null) ChatTranscriptView.restoreComposer(retry);
        statusText = DRAFT.empty() ? "发送失败" : "未发送 · 照片和文字已保留";
        ChatTranscriptView.logKey = "";
        ChatTranscriptView.renderChatNow();
    }

    /**
     * 拍照降级：模型看不了图，但请求照发 —— 只换状态行那句话，别的不动。
     *
     * <p>为什么不走 {@link #noteFailed}：那条会把照片气泡从「正在想」里摘掉、再弹一个红框，
     * 看着像「发送失败」，可这轮其实正常在跑。状态行只改写底部那行小字
     * （{@code statusText} 只用于界面渲染，不写历史、不进请求体），
     * 聊天气泡、忙碌态、之后的 {@code onDelta / onDone} 全都不受影响。</p>
     */
    public static void notePhotoDegraded(String friendly) {
        if (!busy) {
            return;
        }
        statusText = friendly == null || friendly.isBlank() ? "当前模型看不了图，这次只发文字。" : friendly;
        ChatTranscriptView.renderChatNow();
    }

    /**
     * 引擎自己没起来（缺引擎 / 缺模型 / 起失败）：面板里给一条中文提示。
     *
     * <p>只在空闲时提示，同一个原因只提示一次：自动启动失败后再手动点「开启」，
     * 不该一遍遍覆盖玩家正在打的字。</p>
     */
    public static void noteStartupFailed(String friendly) {
        String msg = friendly == null || friendly.isBlank() ? "本地模型引擎没起来。" : friendly;
        if (busy || msg.equals(errorText)) {
            return;
        }
        noteFailed(msg);
    }

    /** 借来的节点槽满了：界面上换成「节点忙，排队中」，请求本身还挂着。 */
    public static void noteQueued(String text) {
        if (!busy) {
            return;
        }
        statusText = text == null || text.isBlank() ? "节点忙，排队中" : text;
        ChatTranscriptView.renderChatNow();
    }

    /** 历史被清空了（重开一局 / 手动 clear）。 */
    public static void noteHistoryCleared() {
        resetChatState();
        ChatTranscriptView.logKey = "";
        HudController.hudKey = "";
        ChatTranscriptView.renderChatNow();
    }

    private static void resetChatState() {
        DRAFT.clear();
        pendingUser = null;
        pendingImages = List.of();
        liveText = "";
        errorText = null;
        busy = false;
        statusText = "按 Enter 发送，Esc 关闭";
        ChatTranscriptView.logKey = "";
        HudController.hudKey = "";
        // 聊天记录清空 = 工具记录也清空：那些行属于这副面板，留着会跟新对话对不上。
        ChatTranscriptView.TOOL_LOG.clear();
        ChatTranscriptView.clearComposer();
        PlanCard.clear();
        PlanPanelController.planKey = "";
    }

}
