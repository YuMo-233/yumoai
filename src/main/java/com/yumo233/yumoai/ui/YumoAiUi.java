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
import com.sighs.apricityui.loader.ClientLoader;
import com.sighs.apricityui.render.FrameTimingHud;
import com.sighs.apricityui.screen.ApricityScreen;
import com.yumo233.yumoai.core.YumoAiInlineHtml;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.core.YumoAiHistory;
import com.yumo233.yumoai.core.YumoAiClient;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.YumoAiSession;
import com.yumo233.yumoai.plan.AiPlan;
import com.yumo233.yumoai.client.NodeSelector;
import com.yumo233.yumoai.client.NodeStatus;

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
    public static final String HUD_PATH = "yumoai/ai/chat-hud.html";
    /** 聊天面板页面逻辑路径。 */
    public static final String SCREEN_PATH = "yumoai/ai/chat-screen.html";
    /** 设置页页面逻辑路径。 */
    public static final String CONFIG_PATH = "yumoai/ai/config.html";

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

    /** 单行文本上限，防止一条长回复把 HUD 撑爆。 */
    private static final int LINE_MAX_CHARS = 220;
    private static final String EMPTY_HINT = "还没有聊过。说点什么吧，比如「讲个冷笑话」。";

    // ------------------------------------------------------------------ 只显示、不进历史的状态

    /** 玩家刚发出、还没回的话。成功后才进历史，所以要先单独显示。 */
    private static String pendingUser;
    /** 本轮已经收到的累计文本（流式，逐字变长）。 */
    private static String liveText = "";
    /** 最近一次错误，中文人话。 */
    private static String errorText;
    /** 有没有一轮在跑。 */
    private static boolean busy;
    /** 面板底部状态行。 */
    private static String statusText = "按 Enter 发送，Esc 关闭";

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
            if (YumoAiConfig.engineAutoStart()) {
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
        com.yumo233.yumoai.client.NodeSelector.get().clearCurrent();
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
        pendingUser = text;
        liveText = "";
        errorText = null;
        busy = true;
        statusText = "AI 正在想…";
        // 新一轮开始，「已取消」这类一次性提示就收掉；计划卡片本身留着，
        // 等玩家确认/取消，或者被下一份计划替换。
        PlanCard.clearNotice();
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
        liveText = "";
        errorText = friendly == null ? "出了点问题。" : friendly;
        busy = false;
        statusText = "出错了，看下面那条红框。";
        logKey = "";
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
        liveText = "";
        errorText = null;
        busy = false;
        statusText = "按 Enter 发送，Esc 关闭";
        logKey = "";
        hudKey = "";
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
    public static void showPlan(AiPlan plan) {
        if (plan == null) {
            return;
        }
        PlanCard.show(plan);
        planKey = "";
        logKey = "";
        renderChatNow();
    }

    /** 玩家点了「就这么干」：把计划交给注册的确认处理方，然后收起卡片。 */
    public static void confirmCurrentPlan() {
        PlanCard.ConfirmOutcome outcome = PlanCard.confirm();
        planKey = "";
        switch (outcome) {
            case NO_PLAN -> statusText = "现在没有要确认的计划。";
            case NO_HANDLER -> statusText = "这份计划没人接手（没注册确认处理方）。";
            case ACCEPTED -> {
                statusText = "开始执行计划了。";
                logKey = "";
            }
        }
        renderChatNow();
    }

    /** 玩家点了「算了」：收起卡片，并在聊天里追加一条「已取消」。 */
    public static void cancelCurrentPlan() {
        if (!PlanCard.cancel()) {
            return;
        }
        planKey = "";
        statusText = "计划取消了，有事再说。";
        logKey = "";
        renderChatNow();
    }

    /** 把当前计划画进卡片；没有计划时收起卡片。 */
    private static void renderPlanCard(Document doc) {
        Element card = doc.getElementById("ya-plan");
        if (card == null) {
            return;
        }
        AiPlan plan = PlanCard.current();
        if (plan == null) {
            card.setInlineStyleProperty("display", "none");
            planKey = "";
            return;
        }
        card.setInlineStyleProperty("display", "flex");

        String riskHtml = PlanCard.riskHtml(plan);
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
            steps.setInnerHTML(PlanCard.stepsHtml(plan));
        }
        Element risk = doc.getElementById("ya-plan-risk");
        if (risk != null) {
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
        List<String> lines = hudLines();
        String key = String.join("\u0001", lines);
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

    /** HUD 要显示的最近几条：历史 + 正在发的 + 正在出的 + 错误。 */
    private static List<String> hudLines() {
        List<String> all = new ArrayList<>();
        for (YumoAiHistory.Entry e : YumoAiSession.history().snapshot()) {
            all.add((e.user ? "你：" : "AI：") + oneLine(e.text));
        }
        if (pendingUser != null) {
            all.add("你：" + oneLine(pendingUser));
        }
        if (!liveText.isEmpty()) {
            all.add("AI：" + oneLine(liveText) + "▌");
        }
        if (errorText != null) {
            all.add("⚠ " + oneLine(errorText));
        }
        if (all.size() <= HUD_LINES) {
            return all;
        }
        return new ArrayList<>(all.subList(all.size() - HUD_LINES, all.size()));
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

        // 计划卡片上的两个按钮：显不显示都在 DOM 里，先绑上。
        Element planConfirm = doc.getElementById("ya-plan-confirm");
        if (planConfirm != null) {
            planConfirm.addEventListener("click", e -> {
                e.preventDefault();
                confirmCurrentPlan();
            });
        }
        Element planCancel = doc.getElementById("ya-plan-cancel");
        if (planCancel != null) {
            planCancel.addEventListener("click", e -> {
                e.preventDefault();
                cancelCurrentPlan();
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
        focusPending = true;
    }

    /** 面板被关掉（Esc / 点关闭 / 切到别的界面）时清状态。 */
    static void onChatScreenGone() {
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
        String key = snapshot.size()
                + "\u0001" + (snapshot.isEmpty() ? "" : snapshot.get(snapshot.size() - 1).text)
                + "\u0001" + pendingUser
                + "\u0001" + errorText
                + "\u0001" + PlanCard.notice();
        if (!key.equals(logKey)) {
            logKey = key;
            rebuildLog(log, snapshot, liveText);
        }

        // 流式中那一句：有 id 就更新文本，没有就整块重写（新建元素的
        // setTextContent 不可靠，见 rebuildLog 的注释）。
        Element live = doc.getElementById("ya-live");
        if (!liveText.isEmpty()) {
            if (live == null) {
                rebuildLog(log, snapshot, liveText);
            } else {
                live.setInnerHTML(YumoAiInlineHtml.toHtml(liveText));
            }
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
     * 一次性把整块消息区写成 HTML 串。
     *
     * <p>为什么不用「createElement + appendChild + setTextContent」逐条拼：
     * AUI 1.3.2 的 {@code Element.setTextContent} 只对<b>已经在文档里、已经排过版</b>的
     * 元素可靠。新建元素先挂载再设文本时，版面算出来了（{@code getBoundingClientRect}
     * 有正确宽高），可绘制的边框与文字却停在「空元素」那一版——屏幕上就是一个几十像素
     * 的小空方块；流式那条之所以看着正常，是因为它每帧都在已挂载节点上重新 setTextContent。
     * {@code setInnerHTML} 走的是把 HTML 解析成子树再整体替换，只有一次改动，实测正常。</p>
     */
    private static void rebuildLog(Element log, List<YumoAiHistory.Entry> snapshot, String liveText) {
        StringBuilder sb = new StringBuilder(256);
        String notice = PlanCard.notice();
        if (snapshot.isEmpty() && pendingUser == null && errorText == null && notice == null) {
            sb.append("<div class=\"ya-empty\">").append(EMPTY_HINT).append("</div>");
        }
        for (YumoAiHistory.Entry e : snapshot) {
            appendBubbleHtml(sb, e.user ? "ya-user" : "ya-ai", e.text);
        }
        if (pendingUser != null) {
            appendBubbleHtml(sb, "ya-user", pendingUser);
        }
        if (errorText != null) {
            appendBubbleHtml(sb, "ya-error", errorText);
        }
        if (notice != null) {
            appendBubbleHtml(sb, "ya-ai", notice);
        }
        if (liveText != null && !liveText.isEmpty()) {
            sb.append("<div id=\"ya-live\" class=\"ya-msg ya-ai ya-live\">")
                    .append(YumoAiInlineHtml.toHtml(liveText))
                    .append("</div>");
        }
        log.setInnerHTML(sb.toString());
    }

    private static void appendBubbleHtml(StringBuilder sb, String classes, String text) {
        sb.append("<div class=\"ya-msg ").append(classes).append("\">")
                .append(YumoAiInlineHtml.toHtml(text == null ? "" : text))
                .append("</div>");
    }

    private static void appendBubble(Document doc, Element log, String classes, String text, String id) {
        Element div = doc.createElement("div");
        div.setAttribute("class", "ya-msg " + classes);
        if (id != null) {
            div.setAttribute("id", id);
        }
        log.appendChild(div);
        div.setTextContent(text == null ? "" : text);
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
    public static void dumpUiRects() {
        YumoAiUiProbe.dump();
    }
}