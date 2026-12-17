package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.glfw.GLFW;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.event.KeyEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.loader.ClientLoader;
import com.sighs.apricityui.render.FrameTimingHud;
import com.sighs.apricityui.screen.ApricityScreen;
import com.yumo233.yumoai.YumoAi;
import com.yumo233.yumoai.api.AuiPaths;
import com.yumo233.yumoai.core.YumoAiInlineHtml;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.core.YumoAiHistory;
import com.yumo233.yumoai.core.YumoAiClient;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.YumoAiSession;
import com.yumo233.yumoai.core.PhotoStore;
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;
import com.yumo233.yumoai.client.photo.PhotoModeClient;
import com.yumo233.yumoai.api.ApiToolObserver;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * 默认界面：左下角只读 HUD + 按 V 弹出的聊天面板 + 设置页。
 *
 * <p>全部基于 ApricityUI（AUI）的 HTML 页面。页面文件在
 * {@code src/main/resources/yumoai-ai/pages/}，运行期由
 * {@link YumoAiRuntime#extractPages()} 解压到 {@code <gameDir>/apricity/yumoai/ai/}
 * ——AUI 只认 gameDir 下的页面，扫不到模组 jar 里的 {@code assets/<别的modid>/}。</p>
 *
 * <h2>改这个文件前请记住</h2>
 * <ul>
 *   <li>一切 DOM 操作都必须在客户端线程。<b>本类的所有方法都假定自己在客户端线程上</b>
 *       （异步回调那边已经在 {@code Minecraft.execute} 里切过来了）。</li>
 *   <li>不要长期缓存 {@code Element}：页面 refresh 会整棵 DOM 重建，
 *       缓存下来的引用会变成孤儿节点。每次用 {@code getElementById} 现取。</li>
 *   <li>中文全靠 AUI 自己的字体链渲染，页面里写中文即可，
 *       别用 {@code GuiGraphics.drawString} 另外画。</li>
 * </ul>
 *
 * <p>这套界面是<b>可抄的模板</b>：想自己画界面的模组照着 {@link ChatScreen} 和
 * {@link #bindChatDocument(Document)} 抄就行，细节见 {@code docs/for-addon-mods.md}。</p>
 */
public final class YumoAiUi {

    /** HUD 页面逻辑路径（相对于 {@code <gameDir>/apricity/}）。 */
    public static final String HUD_PATH = AuiPaths.HUD_PATH;
    /** 聊天面板页面逻辑路径。 */
    public static final String SCREEN_PATH = AuiPaths.SCREEN_PATH;
    /** 设置页页面逻辑路径。 */
    public static final String CONFIG_PATH = AuiPaths.CONFIG_PATH;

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
    private static final int HUD_LINES = 6;
    /** HUD 刷新节流：每隔这么多 tick 更新一次（20 tick = 1 秒）。 */
    private static final int HUD_UPDATE_INTERVAL_TICKS = 4;
    /** 空态类名：一行可显示的都没有时挂到 body 上，让 micro 形态把整块面板收掉（样式见 chat.css）。 */
    static final String HUD_EMPTY_CLASS = "hud-empty";

    /** 单行文本上限，防止一条长回复把 HUD 撑爆。 */
    private static final int LINE_MAX_CHARS = 220;
    private static final String EMPTY_HINT = "还没有聊过。说点什么吧，比如「讲个冷笑话」。";

    // ------------------------------------------------------------------ 只显示、不进历史的状态

    /** 玩家刚发出、还没回的话。成功后才进历史，所以要先单独显示。 */
    private static String pendingUser;
    /** 玩家刚发出那张截图的相对路径；没有图就是 null。 */
    private static String pendingImage;
    /** 本轮已经收到的累计文本（流式，逐字变长）。 */
    private static String liveText = "";
    /** 最近一次错误，中文人话。 */
    private static String errorText;
    /** 有没有一轮在跑。 */
    private static boolean busy;
    /** 面板底部状态行。 */
    private static String statusText = "按 Enter 发送，Esc 关闭";

    // ------------------------------------------------------------------ 工具调用记录（只给眼睛看）

    /**
     * 聊天区里的工具调用痕迹：每次调用一行，结束了就地改成成功/失败。
     *
     * <p>为什么默认就开、不给开关：玩家看不见 AI 到底调没调工具，就只会看到一句「已全部改好」，
     * 没法判断它是不是只说不做。少一行记录换不来什么性能，多这一行才让人踏实。</p>
     */
    private static final ToolCallLog TOOL_LOG = new ToolCallLog();

    static {
        // 记录插在哪：历史里已经有多少条 + 待发的那句用户消息占不占位。
        TOOL_LOG.setAnchorSource(() ->
                YumoAiSession.history().size() + (pendingUser == null && pendingImage == null ? 0 : 1));
    }

    /** 模组自己的工具观察者：记一行，然后把消息区重画一遍。 */
    private static final ApiToolObserver TOOL_RECORDER = new ApiToolObserver() {
        @Override
        public void onToolStart(String toolName, String humanLabel) {
            TOOL_LOG.onToolStart(toolName, humanLabel);
            logKey = "";
            renderChatNow();
        }

        @Override
        public void onToolResult(String toolName, boolean ok, String brief) {
            TOOL_LOG.onToolResult(toolName, ok, brief);
            logKey = "";
            renderChatNow();
        }
    };

    /**
     * 内置记录器（{@code YumoAiClientSetup} 拿去当 {@code YumoAiTools} 的内置观察者）。
     *
     * <p>和玩家自己 {@code YumoAi.setToolObserver} 挂的那份互不影响。</p>
     */
    public static ApiToolObserver toolRecordObserver() {
        return TOOL_RECORDER;
    }

    /** 当前的工具记录（探针 / 单测用）。 */
    public static ToolCallLog toolCallLog() {
        return TOOL_LOG;
    }

    // ------------------------------------------------------------------ HUD 状态

    private static Document hudDoc;
    private static String hudKey = "";
    private static String hudHintKey = "";
    private static int hudTickCounter;
    /** 运行期的 HUD 显示开关覆盖；null 表示跟着配置走。 */
    private static Boolean hudOverride;
    private static boolean hudFailedOnce;

    // ---- HUD 统计（H7：证明不每帧重建、给出渲染耗时量级） ----
    /** 这次 HUD 建立的时间点。 */
    private static long hudBornAtNs;
    /** 建立时文档的整页重建代数（AUI 每整棵 DOM 重建一次 +1）。 */
    private static long hudRefreshGenerationAtCreate;
    /**
     * 上一次「按当前代数写过位置和内容」的代数。AUI 重载资源（F3+T / 本模组更新页面后
     * 调 {@code ClientLoader.reloadResources}）会整棵重建 DOM：inline style 和日志行都会没，
     * 而内容指纹没变，所以必须靠代数变化发现「该重写一遍」。
     */
    private static long hudGenerationSeen;
    /** 本次 HUD 生命周期内我们主动整块重建日志 DOM 的次数。 */
    private static int hudLogRebuilds;
    /** renderHud 被调用的次数。 */
    private static int hudRenderCalls;
    /** renderHud 自己的累计耗时（纳秒），只算 DOM 更新，不算 AUI 绘制。 */
    private static long hudRenderNanos;

    // ------------------------------------------------------------------ 面板状态

    /** 当前已绑过事件的 chat 文档，用来防止 resize 时重复绑监听。 */
    private static Document boundChatDoc;
    private static ChatScreen chatScreen;
    /** 打开面板后要先把焦点塞进输入框，等下一帧 AUI 布局完成再做。 */
    private static boolean focusPending;
    /** 内容变了要滚到底，但布局可能还没算完，所以下一帧再滚一次。 */
    private static boolean scrollPending;
    /** 上一次渲染 log 用的「内容指纹」，变了才重建 DOM。 */
    private static String logKey = "";

    /**
     * 照片尺寸重试倒计时（tick）：面板刚开的那几帧日志区还没排版，
     * {@code getClientWidth/getClientHeight} 量回 0，照片可用空间就算不出来。
     * 这时只记一个倒计时，接下来几 tick 再算一次；量到之后指纹自己会变、DOM 自己会重画。
     */
    private static int photoSizeRetry;
    /** 等版面的上限（tick）：AUI 在首次渲染那一帧就排完版，10 tick 足够宽裕，超时就先用样式表兜着。 */
    private static final int PHOTO_SIZE_RETRY_TICKS = 10;

    /** 聊天输入框的草稿：打开计划详情面板时存下来，回来时填回去（「继续规划」用的就是它）。 */
    private static String draftInput = "";

    // ------------------------------------------------------------------ 计划卡片状态

    /** 卡片内容指纹：变了才重写卡片里的文字，避免每帧重排。卡片内容本身在 {@link PlanCard} 里。 */
    private static String planKey = "";

    /** 进游戏后自动拉起引擎只做一次。 */
    private static boolean autoStartDone;

    /** 页面资源解压 + AUI 重载只做一次。 */
    private static boolean pagesReady;

    private YumoAiUi() {
    }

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

        // 照片尺寸等版面：面板刚开的那几帧量不到日志区高矮，照片就没写显式尺寸。
        // 这里只负责多催几轮，量到之后指纹变了 DOM 自己会重画（见 photoSizing）。
        if (photoSizeRetry > 0) {
            photoSizeRetry--;
            renderChatNow();
        }

        // 只读探针的自动模式（同理：环境变量 / -D / run/ 下的开关文件），默认关，不产生日志。
        YumoAiUiProbe.tickAuto();

        // 页面资源必须先落到 gameDir 下并让 AUI 重扫一遍，后面建 HUD / 开面板才有页面可读。
        // 放在第一次 tick 做：模组构造期 Minecraft.getInstance() 还不一定有 gameDir。
        if (!pagesReady) {
            pagesReady = true;
            ensurePages();
        }

        // 进世界后按配置自动拉起引擎（只做一次；/yumoai on 可以手动再起）。
        if (!autoStartDone && mc.player != null) {
            autoStartDone = true;
            if (YumoAiHardwareConfig.engineAutoStart()) {
                YumoAiRuntime.ensureStarted(
                        () -> { },
                        err -> YumoAiUi.noteStartupFailed(err));
            }
        }

        // HUD 内容 + 位置
        if (shouldShowHud()) {
            ensureHud(mc);
            if (++hudTickCounter >= HUD_UPDATE_INTERVAL_TICKS) {
                hudTickCounter = 0;
                renderHud();
            }
        } else {
            removeHud();
        }

        // 节点表的选点结果每 2 秒在后台探一次（HUD / 面板要显示「AI 跑在：谁」）。
        if (mc.player != null) {
            NodeSelector.get().refreshAsync(YumoAiClient::resolveNode);
            // 引擎刚起来 / 关了共享，能力描述就变了，顺手告诉服务端一声。
            com.yumo233.yumoai.client.ClientNodeTable.get().announceIfChanged();
        }

        // 面板：延迟聚焦 / 延迟滚动
        if (focusPending) {
            focusPending = false;
            Element input = chatDoc() == null ? null : chatDoc().getElementById("ya-input");
            if (input != null) {
                input.focus();
            }
        }
        if (scrollPending) {
            scrollPending = false;
            scrollLogToBottom();
        }
    }

    /** 进世界：建 HUD。 */
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        // 每个新世界都重新判断一次「要不要自动起引擎」，这样改了配置 / 上次起失败都能重试。
        autoStartDone = false;
        // 注意：不清 hudOverride。运行期「/yumoai hud off」是这一局的选择，进新世界不该被抹掉；
        // 要改回来就用 /yumoai hud on，或者去配置文件里改 hud.enabled。
        hudKey = "";
        removeHud();
        if (shouldShowHud()) {
            ensureHud(Minecraft.getInstance());
        }
    }

    /** 退世界：拆 HUD，历史清空（重开一局就是新对话），节点表也一并丢掉。 */
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        removeHud();
        resetChatState();
        YumoAiSession.clear();
        com.yumo233.yumoai.client.ClientNodeTable.get().clear();
        com.yumo233.yumoai.model.NodeSelector.get().clearCurrent();
        chatScreen = null;
        boundChatDoc = null;
    }

    // ================================================================== 页面资源

    /**
     * 把 jar 里的页面文件同步到 {@code <gameDir>/apricity/yumoai/ai/}，再让 AUI 重扫资源。
     *
     * <p>AUI 只认 {@code <gameDir>/apricity/} 下的页面，扫不到模组 jar 里的
     * {@code assets/yumoai-ai/pages/} —— 所以「解压 → reloadResources」这两步不能省，
     * 少了任一步，{@code Document.create} / {@code ApricityScreen} 都会拿到空页面。</p>
     */
    public static void ensurePages() {
        try {
            if (YumoAiRuntime.extractPages()) {
                ClientLoader.reloadResources();
                YumoAiMod.LOGGER.info("[yumoai-ai] 页面资源已更新到 {}，AUI 已重载", YumoAiRuntime.pagesDir());
            }
        } catch (Throwable t) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 解压 / 重载页面资源失败：{}", t.toString());
        }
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
        boolean hasImage = imagePath != null && !imagePath.isBlank();
        String caption = text == null ? "" : text;
        pendingImage = hasImage ? imagePath : null;
        pendingUser = hasImage ? (caption.isEmpty() ? null : caption)
                : (caption.isEmpty() ? "[发了一张截图]" : caption);
        liveText = "";
        errorText = null;
        busy = true;
        statusText = "AI 正在想…";
        // 计划卡的状态（待确认 / 已确认 / 已取消）留着不动：它只在卡片和详情面板里显示，
        // 消息区不打回执，所以这里不用清任何一次性提示。
        logKey = "";
        renderChatNow();
    }

    /** 收到一段（累计）回复。 */
    public static void noteDelta(String accumulated) {
        liveText = accumulated == null ? "" : accumulated;
        renderChatNow();
    }

    /** 本轮正常结束：历史里已经有这一对了，清掉临时状态。 */
    public static void noteFinished() {
        pendingUser = null;
        pendingImage = null;
        liveText = "";
        errorText = null;
        busy = false;
        statusText = "说完了。Enter 继续说。";
        logKey = "";
        renderChatNow();
    }

    /** 本轮失败：不进历史，弹一条红边提示。 */
    public static void noteFailed(String friendly) {
        pendingUser = null;
        pendingImage = null;
        liveText = "";
        errorText = friendly == null ? "出了点问题。" : friendly;
        busy = false;
        statusText = "出错了，看下面那条红框。";
        logKey = "";
        renderChatNow();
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
        renderChatNow();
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
        renderChatNow();
    }

    /** 历史被清空了（重开一局 / 手动 clear）。 */
    public static void noteHistoryCleared() {
        resetChatState();
        logKey = "";
        hudKey = "";
        renderChatNow();
    }

    private static void resetChatState() {
        pendingUser = null;
        pendingImage = null;
        liveText = "";
        errorText = null;
        busy = false;
        statusText = "按 Enter 发送，Esc 关闭";
        logKey = "";
        hudKey = "";
        // 聊天记录清空 = 工具记录也清空：那些行属于这副面板，留着会跟新对话对不上。
        TOOL_LOG.clear();
        draftInput = "";
        PlanCard.clear();
        planKey = "";
    }

    // ================================================================== 计划卡片

    /**
     * 收到一份计划：交给 {@link PlanCard} 记下（卡片显示、替换旧卡、收掉旧提示那套逻辑都在那边），
     * 这里只负责让界面重画。
     *
     * <p>由 {@code YumoAiTools} 在客户端线程回调；面板没开时只存状态，
     * 下次打开面板会直接画出来。</p>
     */
    public static void showPlan(ApiPlan plan) {
        if (plan == null) {
            return;
        }
        PlanCard.show(plan);
        planKey = "";
        logKey = "";
        renderChatNow();
    }

    /** 玩家在详情面板点了「执行计划」：把计划交给注册的确认处理方。 */
    public static void confirmCurrentPlan() {
        PlanCard.ConfirmOutcome outcome = PlanCard.confirm();
        switch (outcome) {
            case NO_PLAN -> statusText = "现在没有可执行的计划（可能已经处理过了）。";
            case NO_HANDLER -> statusText = "这份计划没人接手（没注册执行处理方）。";
            case ACCEPTED -> statusText = "开始执行计划了。";
        }
        planKey = "";
        logKey = "";
        renderChatNow();
    }

    /** 玩家在详情面板点了「取消计划」：作废这份计划，状态改「已取消」并留在卡片上。 */
    public static void cancelCurrentPlan() {
        if (!PlanCard.cancel()) {
            statusText = "现在没有可取消的计划。";
            renderChatNow();
            return;
        }
        planKey = "";
        logKey = "";
        statusText = "计划已取消。";
        renderChatNow();
    }

    /**
     * 玩家在详情面板点了「继续规划」：把输入框里那句话发给 AI 让它<b>改这份计划</b>，
     * 不是新开一轮对话。
     *
     * <p>计划原文通过系统提示的附加段落带过去（{@code YumoAiClient.revisePlan}），
     * 玩家的原话照常作为一条用户消息进聊天记录 —— 注入的计划原文不进消息区。</p>
     */
    public static void submitPlanRevision() {
        ApiPlan plan = PlanCard.current();
        if (plan == null || !PlanCard.canDecide()) {
            statusText = "现在没有要改的计划。";
            logKey = "";
            renderChatNow();
            return;
        }
        if (busy) {
            statusText = "上一句还没答完，等它说完。";
            renderChatNow();
            return;
        }
        captureChatDraft();
        String text = draftInput == null ? "" : draftInput.trim();
        if (text.isEmpty()) {
            statusText = "先在输入框里写一句想怎么改，比如「别打仗，先攒粮」。";
            renderChatNow();
            return;
        }
        draftInput = "";
        YumoAi.revisePlan(text, plan.toJson());
    }

    /**
     * 打开计划详情面板（点卡片任意位置、点行内「展开」都走这里）。
     *
     * <p>换屏前先把聊天输入框里的字存进 {@link #draftInput}：详情面板里的「继续规划」
     * 用的就是这句话，回来时再填回去。</p>
     */
    public static void openPlanDetail() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || PlanCard.current() == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || PlanCard.current() == null) {
                return;
            }
            captureChatDraft();
            PlanDetailScreen.open(client.screen);
        });
    }

    /** 把聊天输入框当前内容记到静态草稿里（换屏前调）。 */
    private static void captureChatDraft() {
        Document doc = currentChatDocument();
        if (doc == null) {
            return;
        }
        Element input = doc.getElementById("ya-input");
        if (input == null) {
            return;
        }
        String value = input.getValue();
        draftInput = value == null ? "" : value;
    }

    /** 回到聊天面板时把草稿填回输入框（输入框已经有人打了字就不动）。 */
    private static void restoreChatDraft(Document doc) {
        if (doc == null || draftInput == null || draftInput.isEmpty()) {
            return;
        }
        Element input = doc.getElementById("ya-input");
        if (input == null) {
            return;
        }
        String value = input.getValue();
        if (value != null && !value.isEmpty()) {
            return;
        }
        input.setValue(draftInput);
        if (input instanceof com.sighs.apricityui.element.AbstractText text) {
            // 光标跟着放到末尾：setValue 之后 selection 还停在 0，直接打字会插到最前面。
            text.setSelectionRange(draftInput.length(), draftInput.length(), "none");
        }
    }

    /** 把当前计划画进卡片；没有计划时收起卡片。 */
    private static void renderPlanCard(Document doc) {
        Element card = doc.getElementById("ya-plan");
        if (card == null) {
            return;
        }
        ApiPlan plan = PlanCard.current();
        if (plan == null) {
            card.setInlineStyleProperty("display", "none");
            planKey = "";
            return;
        }
        card.setInlineStyleProperty("display", "flex");

        String key = PlanCard.key(plan);
        if (key.equals(planKey)) {
            return;
        }
        planKey = key;

        Element summary = doc.getElementById("ya-plan-summary");
        if (summary != null) {
            summary.setInnerHTML(PlanCard.summaryHtml(plan));
        }
        Element steps = doc.getElementById("ya-plan-steps");
        if (steps != null) {
            steps.setInnerHTML(PlanCard.previewChainHtml(plan));
        }
        Element state = doc.getElementById("ya-plan-state");
        if (state != null) {
            state.setInnerHTML(PlanCard.statusHtml());
        }
        Element risk = doc.getElementById("ya-plan-risk");
        if (risk != null) {
            String riskHtml = PlanCard.riskHtml(plan);
            if (riskHtml.isEmpty()) {
                risk.setInlineStyleProperty("display", "none");
            } else {
                risk.setInlineStyleProperty("display", "block");
                risk.setInnerHTML(riskHtml);
            }
        }
    }

    public static boolean isBusy() {
        return busy;
    }

    // ================================================================== 面板开关

    /** 打开聊天面板（V 键 / {@code /yumoai on} / {@code YumoAi.openChatScreen()}）。 */
    public static void openChat() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        // 引擎被空闲自动停过：一按 V 就顺手重新拉起，别等打字发出去才转圈。
        YumoAiRuntime.wakeIfIdleStopped();
        runOnClientThread(mc, () -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.screen instanceof ChatScreen) {
                return;
            }
            chatScreen = new ChatScreen();
            client.setScreen(chatScreen);
        });
    }

    /** 关掉聊天面板（如果开着）。 */
    public static void closeChat() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            Minecraft client = Minecraft.getInstance();
            if (client != null && client.screen instanceof ChatScreen screen) {
                screen.onClose();
            }
        });
    }

    /** 面板是不是开着。 */
    public static boolean isChatOpen() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.screen instanceof ChatScreen;
    }

    /** 打开设置页；{@code parent} 是关掉后要回去的界面（可以是 null）。 */
    public static void openConfigScreen(Screen parent) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null) {
                return;
            }
            try {
                YumoAiConfigScreen screen = new YumoAiConfigScreen(parent);
                client.setScreen(screen);
            } catch (Throwable t) {
                // 兜底：AUI 建页面失败时别把半初始化的界面留在 mc.screen 上 ——
                // 那种界面 minecraft 字段是空的，下一帧叙述回调直接 NPE 崩客户端。
                YumoAiMod.LOGGER.error("[yumoai-ai] 打开设置页失败", t);
                if (client.screen instanceof YumoAiConfigScreen) {
                    client.setScreen(parent);
                }
            }
        });
    }

    /** 从指令里打开设置页：关掉直接回游戏，不需要回某个界面。 */
    public static void openConfig() {
        openConfigScreen(null);
    }

    /**
     * 保证界面创建跑在客户端主线程（也就是渲染线程）上。
     *
     * <p>界面这一层会碰 {@code RenderSystem} 和 AUI 的文档 / 字体，一旦从别的线程
     * 建界面，会抛 {@code IllegalStateException: Rendersystem called from wrong thread}，
     * 界面停在半初始化状态，下一帧 {@code GameRenderer.render} 里的叙述回调拿到
     * {@code minecraft == null} 直接把客户端崩掉。调用方可能是脚手架的命令通道、
     * 别的模组的网络线程，或者别的模组的 tick，所以这里统一兜一层。</p>
     *
     * <p>已经在客户端主线程时直接执行，不额外多等一帧 —— V 键那条路行为不变。</p>
     */
    private static void runOnClientThread(Minecraft mc, Runnable action) {
        if (mc.isSameThread()) {
            action.run();
        } else {
            mc.execute(action);
        }
    }

    // ================================================================== HUD 开关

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

    private static boolean shouldShowHud() {
        Boolean o = hudOverride;
        if (o != null) {
            return o;
        }
        return YumoAiConfig.hudEnabled();
    }

    private static void ensureHud(Minecraft mc) {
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
            Document created = Document.create(HUD_PATH);
            if (created == null) {
                throw new IllegalStateException("页面模板缺失或创建失败：" + HUD_PATH);
            }
            hudDoc = created;
            hudFailedOnce = false;
            hudKey = "";
            hudHintKey = "";
            // 页面是 mode=gui：5 档以上给文档补 zoom，建完立刻设，别等下一 tick。
            AuiViewportCompensation.applyTo(created, HUD_PATH);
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
                YumoAiMod.LOGGER.warn("[yumoai-ai] 创建 HUD 页面失败（{}）：{}", HUD_PATH, t.toString());
            }
        }
    }

    private static void removeHud() {
        Document doc = hudDoc;
        hudDoc = null;
        hudKey = "";
        hudHintKey = "";
        // 统计要在「文档被 dispose 之前」取：整页重建代数必须读活着的文档。
        String stats = hudStats(doc);
        try {
            ApricityUI.removeDocument(HUD_PATH);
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
        if (busy) {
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
            all.add((e.user ? "你：" : "AI：") + oneLine(displayText(e)));
        }
        if (pendingUser != null || pendingImage != null) {
            String body = pendingUser != null ? oneLine(pendingUser) : "[一张照片]";
            all.add("你：" + body);
        }
        if (!liveText.isEmpty()) {
            all.add("AI：" + oneLine(liveText) + "▌");
        }
        if (errorText != null) {
            all.add("⚠ " + oneLine(errorText));
        }
        if (all.size() <= limit) {
            return all;
        }
        return new ArrayList<>(all.subList(all.size() - limit, all.size()));
    }

    // ================================================================== 聊天面板 DOM

    /** 当前 chat 面板所在的文档；面板没开就是 null。 */
    private static Document chatDoc() {
        ChatScreen screen = chatScreen;
        if (screen == null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.screen instanceof ChatScreen s) {
                screen = s;
            }
        }
        Document doc = screen == null ? null : screen.getLinkedDocument();
        return doc != null && doc.isActive() ? doc : null;
    }

    /** 只在面板开着时重画（没开就不用管，HUD 那边会跟上）。 */
    private static void renderChatNow() {
        Document doc = chatDoc();
        if (doc == null) {
            return;
        }
        renderChat(doc);
    }

    /**
     * 面板初始化 / resize 时把事件挂上，并画一次内容。
     *
     * <p>由 {@link ChatScreen#init()} 调用。resize 会重跑 {@code init()}，
     * 所以这里用文档身份去重，避免同一个按钮被绑两遍监听。</p>
     */
    static void bindChatDocument(Document doc) {
        if (doc == null) {
            return;
        }
        // 页面是 mode=gui：5 档以上给文档补 zoom（resize 会重跑 init，这里顺带兜重载）。
        AuiViewportCompensation.applyTo(doc, SCREEN_PATH);
        if (boundChatDoc == doc) {
            renderChat(doc);
            focusPending = true;
            return;
        }
        boundChatDoc = doc;
        logKey = "";

        Element send = doc.getElementById("ya-send");
        if (send != null) {
            send.addEventListener("click", e -> {
                e.preventDefault();
                sendFromInput();
            });
        }
        Element close = doc.getElementById("ya-close");
        if (close != null) {
            close.addEventListener("click", e -> {
                e.preventDefault();
                closeChat();
            });
        }

        // 拍照：把输入框里已经打好的字带走，关面板去取景（真正的切屏在下一个 tick 做，
        // 见 PhotoModeClient.requestPhoto —— 现在还在 AUI 的点击派发里）。
        // 清空输入框 + 压光标这套和 sendFromInput 一样，理由见那边。
        Element photo = doc.getElementById("ya-photo");
        if (photo != null) {
            photo.addEventListener("click", e -> {
                e.preventDefault();
                if (busy) {
                    setStatus(doc, "上一句还没答完，等它说完。");
                    return;
                }
                Element field = doc.getElementById("ya-input");
                String typed = field == null ? "" : field.getValue();
                if (field != null) {
                    field.setValue("");
                    if (field instanceof com.sighs.apricityui.element.AbstractText editable) {
                        editable.setSelectionRange(0, 0, "none");
                    }
                }
                draftInput = "";
                PhotoModeClient.requestPhoto(typed, new com.yumo233.yumoai.ChatCallbacks() {
                    @Override
                    public void onPhotoFailed(String humanMessage) {
                        noteFailed(humanMessage);
                    }
                });
            });
        }

        // 计划卡：整张卡（摘要、行内「展开」、节点链预览、状态行）都能点开详情面板。
        // 决定按钮只在详情面板里 —— 卡片不塞按钮，省下的高度留给步骤预览。
        Element planCard = doc.getElementById("ya-plan");
        if (planCard != null) {
            planCard.addEventListener("click", e -> {
                e.preventDefault();
                openPlanDetail();
            });
        }

        Element input = doc.getElementById("ya-input");
        if (input != null) {
            // 点输入框就聚焦（AUI 一般自己会处理，这里兜个底）。
            input.addEventListener("mousedown", e -> input.focus(), false);
            // 回车发送 / Esc 关闭，只能在 DOM 这层拦，不能靠 ChatScreen.keyPressed。
            // AUI 的 Operation.onKeyPressed 挂在 ScreenEvent.KeyPressed.Pre 上，焦点在
            // 输入框时它把 Enter 当“提交表单”处理：页面里没有 <form>，
            // submitEnclosingForm() 返回 false，于是 document.clearFocus() 并取消事件；
            // NeoForge 一旦取消就不再调 Screen.keyPressed —— ChatScreen 里那段
            // Enter 逻辑是死代码。而 Operation 是先派发 DOM 的 keydown、
            // 看到 defaultPrevented 才提前返回的，所以这里 preventDefault 就能接管。
            input.addEventListener("keydown", e -> {
                if (!(e instanceof KeyEvent ke) || ke.repeat) {
                    return;
                }
                boolean enter = ke.keyCode == GLFW.GLFW_KEY_ENTER || ke.keyCode == GLFW.GLFW_KEY_KP_ENTER;
                boolean escape = ke.keyCode == GLFW.GLFW_KEY_ESCAPE;
                if (!enter && !escape) {
                    return;
                }
                // preventDefault 必须同步调（Operation 派发完就立刻检查），
                // 但改 DOM / 换界面的活推到下一个客户端 tick 做，别在 AUI 的
                // keydown 派发中途把输入框清空或把整个界面关掉。
                e.preventDefault();
                Minecraft mc = Minecraft.getInstance();
                if (mc == null) {
                    return;
                }
                mc.execute(() -> {
                    if (enter) {
                        sendFromInput();
                    } else {
                        closeChat();
                    }
                });
            }, false);
        }

        setStatus(doc, statusText);
        renderChat(doc);
        restoreChatDraft(doc);
        focusPending = true;
    }

    /** 面板被关掉（Esc / 点关闭 / 切到别的界面）时清状态。 */
    static void onChatScreenGone() {
        // 关面板前把没发出去的字留住：切到计划详情再回来，玩家打得一半的话还在。
        captureChatDraft();
        chatScreen = null;
        boundChatDoc = null;
        focusPending = false;
        scrollPending = false;
        logKey = "";
    }

    /** 从输入框取内容发出去（Enter / 发送按钮都走这里）。 */
    static void sendFromInput() {
        Document doc = chatDoc();
        if (doc == null) {
            return;
        }
        Element input = doc.getElementById("ya-input");
        if (input == null) {
            return;
        }
        String text = input.getValue();
        if (text == null || text.isBlank()) {
            setStatus(doc, "先说点什么吧。");
            return;
        }
        if (busy) {
            setStatus(doc, "上一句还没答完，等它说完。");
            return;
        }
        input.setValue("");
        draftInput = "";
        // AUI 的 Element#setValue 只换 value、不挪光标：发完这一句光标还停在上句的长度上，
        // 下次打字 insertText 会做 value.substring(0, cursor) 直接抛
        // StringIndexOutOfBoundsException（Range [0, N) out of bounds for length 0）崩客户端。
        // 所以清空后必须把选区/光标压回 0。
        if (input instanceof com.sighs.apricityui.element.AbstractText editable) {
            editable.setSelectionRange(0, 0, "none");
        }
        // 交给统一入口：它会通知本类更新 pending/live 状态，回调走 null 就行。
        com.yumo233.yumoai.YumoAi.chat(text, null);
    }

    private static void setStatus(Document doc, String text) {
        Element status = doc.getElementById("ya-status");
        if (status != null) {
            status.setTextContent(text == null ? "" : text);
        }
    }

    /**
     * 把历史 + 正在发的 + 正在出的 + 错误，按顺序画进 {@code #ya-log}。
     *
     * <p>只在「消息条目集合」变了的时候才重建 DOM（{@code logKey} 是内容指纹），
     * 流式增长的那一条单独按 id 更新，不会闪。</p>
     */
    private static void renderChat(Document doc) {
        Element log = doc.getElementById("ya-log");
        if (log == null) {
            return;
        }
        List<YumoAiHistory.Entry> snapshot = YumoAiSession.history().snapshot();
        // 指纹里必须带上工具记录（条数 + 每行状态）：工具结束时历史没动，
        // 不把记录算进去的话 DOM 不会重建，那一行就永远停在「进行中」。
        // 覆盖层形态也算进指纹：窗口拉大/缩小换了形态（例如 modal-small 只留最近 2 轮）时要重画。
        String form = AuiViewportCompensation.appliedForm(doc);
        // 照片的可用空间也在指纹里：它变了照片就该重算尺寸（G-AICORE-57）。
        PhotoSizing photos = photoSizing(log);
        // 气泡宽度同理（G-AICORE-65）：内联 width 是 Java 算的，消息区宽度变了就得重画。
        BubbleSizing bubbles = bubbleSizing(log);
        if (!photos.measured() || !bubbles.measured()) {
            // 版面还没算出来：留几 tick 再量，量到了指纹变化会触发重画。
            photoSizeRetry = PHOTO_SIZE_RETRY_TICKS;
        }
        String key = ChatLogHtml.key(snapshot, pendingUser, pendingImage, errorText, TOOL_LOG, photos, bubbles)
                + "\u0002" + (form == null ? "" : form);
        if (!key.equals(logKey)) {
            logKey = key;
            rebuildLog(doc, log, snapshot, liveText, photos, bubbles);
        }

        // 流式中那一句：有 id 就更新文本，没有就整块重写（新建元素的
        // setTextContent 不可靠，见 rebuildLog 的注释）。
        Element live = doc.getElementById("ya-live");
        if (!liveText.isEmpty()) {
            if (live == null) {
                rebuildLog(doc, log, snapshot, liveText, photos, bubbles);
                live = doc.getElementById("ya-live");
            } else {
                live.setInnerHTML(ChatLogHtml.bubbleText(liveText));
            }
            // 流式气泡的长度每帧都在变：宽度也得跟着重算，否则它会一直停在
            // 第一次量到的那个宽度上（短的时候窄，后面挤成一条细长条）。
            applyLiveWidth(live, bubbles, liveText);
        } else if (live != null) {
            // 说完了：内容已经在历史里重画过了，这条临时气泡收掉。
            doc.removeElement(live);
        }

        setStatus(doc, statusText);
        renderPlanCard(doc);
        scrollLogToBottom();
        scrollPending = true;
    }

    /**
     * 一次性把整块消息区写成 HTML 串（拼装逻辑在 {@link ChatLogHtml}，那边是纯函数、有单测）。
     *
     * <p>为什么不用「createElement + appendChild + setTextContent」逐条拼：
     * AUI 1.3.2 的 {@code Element.setTextContent} 只对<b>已经在文档里、已经排过版</b>的
     * 元素可靠。新建元素先挂载再设文本时，版面算出来了（{@code getBoundingClientRect}
     * 有正确宽高），可绘制的边框与文字却停在「空元素」那一版——屏幕上就是一个几十像素
     * 的小空方块；流式那条之所以看着正常，是因为它每帧都在已挂载节点上重新 setTextContent。
     * {@code setInnerHTML} 走的是把 HTML 解析成子树再整体替换，只有一次改动，实测正常。</p>
     */
    private static void rebuildLog(Document doc, Element log, List<YumoAiHistory.Entry> snapshot,
                                   String liveText, PhotoSizing photos, BubbleSizing bubbles) {
        List<YumoAiHistory.Entry> shown = trimForForm(doc, snapshot);
        // 小号对话框只留最近几轮：裁剪后工具记录的 anchor 对不上，干脆不带（CSS 那边也整行隐藏）。
        List<ToolCallLog.Entry> tools = shown.size() == snapshot.size() ? TOOL_LOG.entries() : List.of();
        log.setInnerHTML(ChatLogHtml.build(shown, pendingUser, pendingImage, errorText, liveText, tools,
                EMPTY_HINT, photos, bubbles));
    }

    /**
     * 气泡宽度（GUI px）：按消息区<b>内容</b>宽算出两侧的上限，再配一把文本度量。
     *
     * <p>为什么宽度得由 Java 算：AUI 1.3.2 的 {@code Text.resolveWrapWidth} 只认显式
     * {@code width}，{@code max-width} 完全不参与折行宽 —— 只写 {@code max-width: 68%}
     * 时文字按整行宽折，全画到气泡圆角外面（Item 187）。百分比也不能直接写进 CSS：
     * 那边取 {@code CssLength.numberValue()}，{@code width: 68%} 会变成 68px 的窄条，
     * 所以要在 Java 这侧折成裸 px 再下发。</p>
     *
     * <p>度量用 Minecraft 自己的字体宽度，跟 AUI 的 {@code Client.getDefaultFontWidth}
     * （{@code ceil(font.width(text))}）是同一套，差一两个像素由 {@link BubbleSizing#WIDTH_SLACK} 兜。</p>
     *
     * @return 日志区还没排版（量回 0）时返回 {@link BubbleSizing#NONE}
     */
    private static BubbleSizing bubbleSizing(Element log) {
        Box padding = Box.of(log);
        int content = (int) Math.floor(log.getClientWidth() - padding.getPaddingHorizontal());
        int selfMax = BubbleSizing.maxWidthFor(ChatLogHtml.BUBBLE_WIDTH_RATIO, content);
        int otherMax = BubbleSizing.maxWidthFor(ChatLogHtml.OTHER_BUBBLE_WIDTH_RATIO, content);
        return BubbleSizing.of(selfMax, otherMax, YumoAiUi::measureTextWidth);
    }

    /**
     * 一段文字不折行时最宽那一行占多少像素（多行取最长行）。
     *
     * <p>取整口径跟 AUI 的 {@code getDefaultFontWidth} 一致：逐行 {@code ceil} 再取最大，
     * 不是先取最大再 ceil —— 两者会差 1px，而 1px 就够让最后一个字掉到下一行。</p>
     */
    private static int measureTextWidth(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.font == null) {
            return 0;
        }
        int widest = 0;
        for (String line : text.split("\n", -1)) {
            widest = Math.max(widest, (int) Math.ceil(mc.font.width(line)));
        }
        return widest;
    }

    /**
     * 把量出来的宽度写到流式气泡上（每帧都跑：这段文字还在长）。
     *
     * <p>量不到可用空间时把内联 width 撤掉，让 CSS 的 {@code max-width} 先兜着，
     * 别留一个上一帧算出来的旧宽度把文字挤住。</p>
     */
    private static void applyLiveWidth(Element live, BubbleSizing bubbles, String text) {
        int width = bubbles == null ? 0 : bubbles.widthPx(text, false);
        live.setInlineStyleProperty("width", width > 0 ? width + "px" : "");
    }

    /**
     * 照片可用空间（GUI px）：气泡最宽能有多宽（日志区<b>内容</b>宽的 68%）× 日志区可视高（60%）。
     *
     * <p>为什么要真量：面板宽高跟着窗口和覆盖层预算形态变（{@code --ya-ov-w/--ya-ov-h}、
     * {@code calc(100vw - 16px)}），写死 360×250 只是默认值，小窗下就错得离谱。
     * {@code getClientWidth/getClientHeight} 是 CSSOM 的 padding box，和 CSS 里
     * {@code max-width:68%} 的百分比基数（内容盒）只差一圈 10px 内边距，扣掉即对齐。</p>
     *
     * <p>只量<b>容器</b>不量图片本身：图片盒是我们的产物，量它就成了「按渲染反查高度」，
     * 晚一帧还和内容指纹打架（主人明确不要这条路）。</p>
     *
     * @return 量不到（面板刚开、还没排版，或宽高为 0）时返回 {@link PhotoSizing#NONE}
     */
    private static PhotoSizing photoSizing(Element log) {
        Box padding = Box.of(log);
        int maxWidth = (int) Math.floor(
                ChatLogHtml.BUBBLE_WIDTH_RATIO * (log.getClientWidth() - padding.getPaddingHorizontal()));
        int maxHeight = (int) Math.floor(
                ChatLogHtml.LOG_HEIGHT_RATIO * (log.getClientHeight() - padding.getPaddingVertical()));
        return PhotoSizing.of(maxWidth, maxHeight,
                path -> PhotoStore.sizeOf(YumoAiRuntime.gameDir(), path));
    }

    /**
     * 小号对话框只留最近几轮对话：按预算高度分档，不认形态名（预算表加档不用改这里）。
     * 一轮按「用户 + AI」两条算：高度 &lt; 170 留 2 轮（4 条），&lt; 140 留 1 轮（2 条）。
     */
    private static List<YumoAiHistory.Entry> trimForForm(Document doc, List<YumoAiHistory.Entry> snapshot) {
        AuiViewportCompensation.Plan plan = AuiViewportCompensation.appliedPlan(doc);
        if (plan == null) {
            return snapshot;
        }
        int keep = plan.height() < 140 ? 2 : plan.height() < 170 ? 4 : Integer.MAX_VALUE;
        if (snapshot.size() <= keep) {
            return snapshot;
        }
        return new ArrayList<>(snapshot.subList(snapshot.size() - keep, snapshot.size()));
    }

    /** 把消息区滚到最底（每次现取元素，不缓存）。 */
    private static void scrollLogToBottom() {
        Document doc = chatDoc();
        if (doc == null) {
            return;
        }
        Element log = doc.getElementById("ya-log");
        if (log == null) {
            return;
        }
        log.scrollTo(0, log.scrollHeight);
    }

    /** HUD 里那一行的文字：纯图条目用「[照片]」占位，别让「你：」后面空着。 */
    private static String displayText(YumoAiHistory.Entry e) {
        if (e.text.isEmpty() && e.imagePath != null) {
            return "[照片]";
        }
        return e.text;
    }

    private static String oneLine(String s) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ').replace('\r', ' ').trim();
        return one.length() > LINE_MAX_CHARS ? one.substring(0, LINE_MAX_CHARS) + "…" : one;
    }

    // ================================================================== 聊天面板（AUI Screen）

    /**
     * 聊天面板本体。
     *
     * <p>{@link ApricityScreen} 只有一个构造器，参数是<b>页面逻辑路径</b>
     * （相对于 {@code <gameDir>/apricity/}），不是父界面。</p>
     *
     * <p>按键策略：Enter 在这里先拦下来自己处理（AUI 的 DOM keydown 不一定把它当成文本键），
     * Esc 交给父类——{@code Screen.keyPressed} 收到 ESC 会走 {@code onClose()}。</p>
     */
    // ================================================================== 语音输入

    /** 语音识别完成后把文字填进聊天输入框；玩家确认或修改后按 Enter 走原来的发送路径。 */
    public static void submitVoiceText(String text) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            Document doc = chatDoc();
            if (doc != null) {
                Element input = doc.getElementById("ya-input");
                if (input != null) {
                    String existing = input.getValue();
                    String base = existing == null ? "" : existing;
                    String merged = base.isEmpty() ? clean : base + clean;
                    input.setValue(merged);
                    if (input instanceof com.sighs.apricityui.element.AbstractText t) {
                        t.setSelectionRange(merged.length(), merged.length(), "none");
                    }
                    draftInput = merged;
                    statusText = "语音识别完成，确认或修改后按 Enter 发送。";
                    setStatus(doc, statusText);
                    return;
                }
            }
            String current = draftInput == null ? "" : draftInput;
            draftInput = current.isEmpty() ? clean : current + clean;
            statusText = "语音识别完成，确认或修改后按 Enter 发送。";
            chatScreen = new ChatScreen();
            mc.setScreen(chatScreen);
        });
    }

    /** 语音输入的中文提示（模型缺失、录音失败等）：面板开着就写状态栏，没开就打开面板显示。 */
    public static void showVoiceMessage(String message) {
        String text = message == null ? "" : message;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            statusText = text;
            Document doc = chatDoc();
            if (doc != null) {
                setStatus(doc, text);
                return;
            }
            chatScreen = new ChatScreen();
            mc.setScreen(chatScreen);
        });
    }

    public static final class ChatScreen extends ApricityScreen {

        public ChatScreen() {
            super(SCREEN_PATH);
            setPauseGame(false);
            setShowDefaultBackground(false);
            YumoAiUi.chatScreen = this;
        }

        @Override
        protected void init() {
            super.init();
            YumoAiUi.bindChatDocument(getLinkedDocument());
        }

        @Override
        public boolean isPauseScreen() {
            // 不暂停世界：否则单机里聊天时世界会冻住，流式文字也不刷新。
            return false;
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                YumoAiUi.sendFromInput();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                // 关面板（页面自己的 DOM keydown 也会关，这里再关一次是幂等的）。
                // 必须返回 true 把这次 Esc 吃掉：KeyboardHandler 只在「没人处理这个键」时
                // 才继续往下走到 pauseGame，而那会儿屏幕已经被关成 null 了，pauseGame
                // 会顺手弹出原版暂停菜单（Item 70-A）。
                YumoAiUi.closeChat();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public void removed() {
            YumoAiUi.onChatScreenGone();
            super.removed();
        }
    }

    // ================================================================== 小工具（给别的地方用）

    /** 让外部的 {@link Event} 监听器也能拿到当前 chat 文档（配置页之类会用）。 */
    static Document currentChatDocument() {
        return chatDoc();
    }

    /**
     * 只读探针：把 HUD / 聊天 / 设置三个页面的视口尺寸和关键元素矩形写进客户端日志。
     *
     * <p>入口是 {@code /yumoai uirects}，给界面缩放门禁（item 117 / G16、G17）取证用；
     * 不写屏幕、不改 DOM，截图和探针可以随便穿插跑。</p>
     */
    /** 按当前历史 / 工具记录重画一次消息区（取证命令塞完数据后调用）。 */
    public static void refreshChat() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        // 指令在服务端线程执行，碰 AUI 文档必须回渲染线程，否则整块半初始化。
        runOnClientThread(mc, YumoAiUi::renderChatNow);
    }

    public static void dumpUiRects() {
        YumoAiUiProbe.dump();
    }
}