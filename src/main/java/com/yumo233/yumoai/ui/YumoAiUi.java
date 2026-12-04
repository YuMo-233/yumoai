package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.event.KeyEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.loader.ClientLoader;
import com.sighs.apricityui.screen.ApricityScreen;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.core.YumoAiHistory;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.YumoAiSession;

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
    private static int hudTickCounter;
    /** 运行期的 HUD 显示开关覆盖；null 表示跟着配置走。 */
    private static Boolean hudOverride;
    private static boolean hudFailedOnce;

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

    /** 进游戏后自动拉起引擎只做一次。 */
    private static boolean autoStartDone;

    /** 页面资源解压 + AUI 重载只做一次。 */
    private static boolean pagesReady;

    private YumoAiUi() {
    }

    // ================================================================== 生命周期（由 YumoAiClientSetup 挂事件）

    /** 客户端每 tick：HUD 刷新、自动起引擎、按键、延迟焦点/滚动。 */
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }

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
                        err -> YumoAiMod.LOGGER.warn("[yumoai] 引擎自动启动失败：{}", err));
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

    /** 退世界：拆 HUD，历史清空（重开一局就是新对话）。 */
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        removeHud();
        resetChatState();
        YumoAiSession.clear();
        chatScreen = null;
        boundChatDoc = null;
    }

    // ================================================================== 页面资源

    /**
     * 把 jar 里的页面文件同步到 {@code <gameDir>/apricity/yumoai/ai/}，再让 AUI 重扫资源。
     *
     * <p>AUI 只认 {@code <gameDir>/apricity/} 下的页面，扫不到模组 jar 里的
     * {@code assets/yumoai-ai/pages/} —— 所以「解压 → reloadResources」这两步不能省，
     * 少了任一步，{@code createInWorldDocument} / {@code ApricityScreen} 都会拿到空页面。</p>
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
        if (mc.screen instanceof ChatScreen) {
            return;
        }
        chatScreen = new ChatScreen();
        mc.setScreen(chatScreen);
    }

    /** 关掉聊天面板（如果开着）。 */
    public static void closeChat() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.screen instanceof ChatScreen screen) {
            screen.onClose();
        }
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
        mc.setScreen(new YumoAiConfigScreen(parent));
    }

    /** 从指令里打开设置页：关掉直接回游戏，不需要回某个界面。 */
    public static void openConfig() {
        openConfigScreen(null);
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
            // 主菜单 / 还没进世界：AUI 的「世界里」文档这会儿建不出来，等进世界再说。
            return;
        }
        if (hudDoc != null && hudDoc.isActive()) {
            // 已经挂在屏上了。位置只在「刚建好」和「配置改了」时写，不要每 tick 重排。
            return;
        }
        try {
            // 有就复用，没有就新建一个「世界里」的文档（叠在游戏画面上的 overlay）。
            hudDoc = ApricityUI.createInWorldDocument(HUD_PATH);
            hudFailedOnce = false;
            hudKey = "";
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
        if (hudDoc == null) {
            return;
        }
        hudDoc = null;
        hudKey = "";
        try {
            ApricityUI.removeDocument(HUD_PATH);
        } catch (Throwable ignored) {
            // 已经没了就算了。
        }
    }

    /**
     * 按配置把 HUD 面板摆到对应的角上。
     *
     * <p>CSS 里只给了默认的 {@code left/bottom}，这里用 inline style 整段覆盖。</p>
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
        int y = YumoAiConfig.hudOffsetY();
        String anchor = switch (YumoAiConfig.hudAnchor()) {
            case TOP_LEFT -> "left:" + x + "px;top:" + y + "px;";
            case TOP_RIGHT -> "right:" + x + "px;top:" + y + "px;";
            case BOTTOM_LEFT -> "left:" + x + "px;bottom:" + y + "px;";
            case BOTTOM_RIGHT -> "right:" + x + "px;bottom:" + y + "px;";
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
        List<String> lines = hudLines();
        String key = String.join("\u0001", lines);
        if (!key.equals(hudKey)) {
            hudKey = key;
            log.setInnerHTML("");
            for (String line : lines) {
                Element row = doc.createElement("div");
                row.setTextContent(line);
                log.appendChild(row);
            }
        }
        Element hint = doc.getElementById("ya-hud-hint");
        if (hint != null) {
            hint.setTextContent(hudHint());
        }
    }

    private static String hudHint() {
        if (YumoAiRuntime.state() != YumoAiRuntime.State.READY) {
            return "引擎：" + YumoAiRuntime.stateText();
        }
        if (busy) {
            return "AI 正在想…";
        }
        return "按 V 说话";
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
                + "\u0001" + errorText;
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
                live.setTextContent(liveText);
            }
        } else if (live != null) {
            // 说完了：内容已经在历史里重画过了，这条临时气泡收掉。
            doc.removeElement(live);
        }

        setStatus(doc, statusText);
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
        if (snapshot.isEmpty() && pendingUser == null && errorText == null) {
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
        if (liveText != null && !liveText.isEmpty()) {
            sb.append("<div id=\"ya-live\" class=\"ya-msg ya-ai ya-live\">")
                    .append(escapeHtml(liveText))
                    .append("</div>");
        }
        log.setInnerHTML(sb.toString());
    }

    private static void appendBubbleHtml(StringBuilder sb, String classes, String text) {
        sb.append("<div class=\"ya-msg ").append(classes).append("\">")
                .append(escapeHtml(text == null ? "" : text))
                .append("</div>");
    }

    private static String escapeHtml(String s) {
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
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
}