package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.event.KeyEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.yumo233.yumoai.PhotoAim;
import com.yumo233.yumoai.PhotoAttachment;
import com.yumo233.yumoai.YumoAi;
import com.yumo233.yumoai.api.ApiToolObserver;
import com.yumo233.yumoai.client.photo.PhotoModeClient;
import com.yumo233.yumoai.core.PhotoStore;
import com.yumo233.yumoai.core.YumoAiHistory;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.YumoAiSession;

import net.minecraft.client.Minecraft;

/**
 * 把历史快照渲染成聊天气泡（含换行 / 图片尺寸），并管工具调用记录。
 *
 * <p>由 {@link YumoAiUi} 的公开静态方法委托调用；即时状态读 {@link ChatSessionController}，
 * 计划卡片交给 {@link PlanPanelController}，面板生命周期交给 {@link UiPages}。</p>
 */
final class ChatTranscriptView {

    private ChatTranscriptView() {
    }

    // ------------------------------------------------------------------ 工具调用记录（只给眼睛看）

    /**
     * 聊天区里的工具调用痕迹：每次调用一行，结束了就地改成成功/失败。
     *
     * <p>为什么默认就开、不给开关：玩家看不见 AI 到底调没调工具，就只会看到一句「已全部改好」，
     * 没法判断它是不是只说不做。少一行记录换不来什么性能，多这一行才让人踏实。</p>
     */
    static final ToolCallLog TOOL_LOG = new ToolCallLog();

    static {
        // 记录插在哪：历史里已经有多少条 + 待发的那句用户消息占不占位。
        TOOL_LOG.setAnchorSource(() ->
                YumoAiSession.history().size() + (ChatSessionController.pendingUser == null && ChatSessionController.pendingImages.isEmpty() ? 0 : 1));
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
    static ApiToolObserver toolRecordObserver() {
        return TOOL_RECORDER;
    }

    /** 当前的工具记录（探针 / 单测用）。 */
    static ToolCallLog toolCallLog() {
        return TOOL_LOG;
    }

    /** 单行文本上限，防止一条长回复把 HUD 撑爆。 */
    private static final int LINE_MAX_CHARS = 220;
    private static final String EMPTY_HINT = "还没有聊过。说点什么吧，比如「讲个冷笑话」。";

    // ------------------------------------------------------------------ 面板状态

    /** 当前已绑过事件的 chat 文档，用来防止 resize 时重复绑监听。 */
    static Document boundChatDoc;
    /** 打开面板后要先把焦点塞进输入框，等下一帧 AUI 布局完成再做。 */
    static boolean focusPending;
    private static final PhotoDraft DRAFT = ChatSessionController.DRAFT;
    private static List<PhotoAttachment> renderedPhotos;
    /** 内容变了要滚到底，但布局可能还没算完，所以下一帧再滚一次。 */
    static boolean scrollPending;
    /** 上一次渲染 log 用的「内容指纹」，变了才重建 DOM。 */
    static String logKey = "";

    /**
     * 照片尺寸重试倒计时（tick）：面板刚开的那几帧日志区还没排版，
     * {@code getClientWidth/getClientHeight} 量回 0，照片可用空间就算不出来。
     * 这时只记一个倒计时，接下来几 tick 再算一次；量到之后指纹自己会变、DOM 自己会重画。
     */
    static int photoSizeRetry;
    /** 等版面的上限（tick）：AUI 在首次渲染那一帧就排完版，10 tick 足够宽裕，超时就先用样式表兜着。 */
    static final int PHOTO_SIZE_RETRY_TICKS = 10;

    // ================================================================== 聊天面板 DOM

    /** 当前 chat 面板所在的文档；面板没开就是 null。 */
    static Document chatDoc() {
        YumoAiUi.ChatScreen screen = UiPages.chatScreen;
        if (screen == null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.screen instanceof YumoAiUi.ChatScreen s) {
                screen = s;
            }
        }
        Document doc = screen == null ? null : screen.getLinkedDocument();
        return doc != null && doc.isActive() ? doc : null;
    }

    /** 只在面板开着时重画（没开就不用管，HUD 那边会跟上）。 */
    static void renderChatNow() {
        Document doc = chatDoc();
        if (doc == null) {
            return;
        }
        renderChat(doc);
    }

    /**
     * 面板初始化 / resize 时把事件挂上，并画一次内容。
     *
     * <p>由 {@link YumoAiUi.ChatScreen#init()} 调用。resize 会重跑 {@code init()}，
     * 所以这里用文档身份去重，避免同一个按钮被绑两遍监听。</p>
     */
    static void bindChatDocument(Document doc) {
        if (doc == null) {
            return;
        }
        // 页面是 mode=gui：5 档以上给文档补 zoom（resize 会重跑 init，这里顺带兜重载）。
        AuiViewportCompensation.applyTo(doc, YumoAiUi.SCREEN_PATH);
        if (boundChatDoc == doc) {
            renderChat(doc);
            focusPending = true;
            return;
        }
        boundChatDoc = doc;
        // 新文档的计划节点还是空的。保留未决计划，重新填充卡片内容。
        PlanPanelController.planKey = "";
        renderedPhotos = null;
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
                UiPages.closeChat();
            });
        }

        Element photo = doc.getElementById("ya-photo");
        if (photo != null) {
            photo.addEventListener("click", e -> {
                e.preventDefault();
                if (ChatSessionController.busy || DRAFT.full()) {
                    setStatus(doc, DRAFT.full() ? "最多 4 张，移除一张后可继续拍。" : "请等当前回复结束再拍。");
                    return;
                }
                PlanPanelController.captureChatDraft();
                PhotoModeClient.requestPhoto(ChatSessionController.draftInput, new com.yumo233.yumoai.ChatCallbacks() {
                    @Override public void onPhotoFailed(String problem) {
                        ChatSessionController.noteFailed(problem);
                    }
                });
            });
        }

        Element planCard = doc.getElementById("ya-plan");
        if (planCard != null) {
            planCard.addEventListener("click", e -> {
                e.preventDefault();
                PlanPanelController.openPlanDetail();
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
                        UiPages.closeChat();
                    }
                });
            }, false);
        }

        setStatus(doc, ChatSessionController.statusText);
        renderChat(doc);
        PlanPanelController.restoreChatDraft(doc);
        focusPending = true;
    }

    /** 面板被关掉（Esc / 点关闭 / 切到别的界面）时清状态。 */
    static void onChatScreenGone() {
        // 关面板前把没发出去的字留住：切到计划详情再回来，玩家打得一半的话还在。
        PlanPanelController.captureChatDraft();
        UiPages.chatScreen = null;
        boundChatDoc = null;
        focusPending = false;
        renderedPhotos = null;
        scrollPending = false;
        logKey = "";
    }

    static String attachPhoto(String caption, byte[] png, PhotoAim aim) {
        if (DRAFT.full()) return "一条消息最多附 4 张照片。";
        List<String> protectedPaths = new ArrayList<>(PhotoStore.referencedPaths(YumoAiSession.history().snapshot()));
        for (PhotoAttachment photo : DRAFT.photos()) protectedPaths.add(photo.imagePath());
        String path = PhotoStore.save(YumoAiRuntime.gameDir(), png, protectedPaths);
        if (path == null || path.isBlank()) return "照片未能保存，文字和已有照片仍在。";
        if (!DRAFT.add(new PhotoAttachment(png, path, aim))) return "照片还在发送，请稍后再拍。";
        ChatSessionController.draftInput = caption == null ? "" : caption;
        ChatSessionController.errorText = null;
        ChatSessionController.statusText = "按 Enter 发送，Esc 关闭";
        return null;
    }

    private static void renderDraft(Document doc) {
        Element tray = doc.getElementById("ya-attachments");
        if (tray == null) return;
        List<PhotoAttachment> photos = DRAFT.photos();
        if (photos.equals(renderedPhotos)) return;
        renderedPhotos = photos;
        tray.setInlineStyleProperty("display", photos.isEmpty() ? "none" : "flex");
        StringBuilder html = new StringBuilder();
        for (int i = 0; i < photos.size(); i++) {
            html.append("<div class=\"ya-attachment\"><img src=\"")
                    .append(photos.get(i).imagePath()).append("\" alt=\"照片 ").append(i + 1)
                    .append("\"><button class=\"ya-remove\" id=\"ya-remove-").append(i)
                    .append("\" title=\"移除照片 ").append(i + 1).append("\"><span>×</span></button></div>");
        }
        tray.setInnerHTML(html.toString());
        for (int i = 0; i < photos.size(); i++) {
            PhotoAttachment photo = photos.get(i);
            Element remove = doc.getElementById("ya-remove-" + i);
            if (remove != null) remove.addEventListener("click", e -> {
                e.preventDefault();
                if (!DRAFT.remove(photo)) return;
                ChatSessionController.statusText = "按 Enter 发送，Esc 关闭";
                ChatSessionController.errorText = null;
                renderChat(doc);
                focusPending = true;
            });
        }
        Element button = doc.getElementById("ya-photo");
        if (button != null) button.setTextContent(photos.isEmpty() ? "拍照" : DRAFT.full() ? "已满" : "再拍");
    }

    static void restoreComposer(String text) {
        Document doc = chatDoc();
        Element field = doc == null ? null : doc.getElementById("ya-input");
        String current = field == null ? ChatSessionController.draftInput : field.getValue();
        if (current != null && !current.isEmpty() && !text.equals(current)) {
            text = text.isEmpty() ? current : text + " " + current;
        }
        ChatSessionController.draftInput = text;
        if (field != null) {
            field.setValue(text);
            if (field instanceof com.sighs.apricityui.element.AbstractText editable) {
                editable.setSelectionRange(text.length(), text.length(), "none");
            }
        }
        focusPending = true;
    }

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
        if (DRAFT.empty() && (text == null || text.isBlank())) {
            setStatus(doc, "先说点什么吧。");
            return;
        }
        if (ChatSessionController.busy) {
            setStatus(doc, "上一句还没答完，等它说完。");
            return;
        }
        if (!DRAFT.empty()) {
            YumoAi.sendPhotos(text, DRAFT.photos(), null, null);
            return;
        }
        String local = YumoAiUi.handleLocalText(text);
        if (local != null) {
            clearComposer();
            ChatSessionController.statusText = local;
            renderChatNow();
            return;
        }
        clearComposer();
        YumoAi.chat(text, null);
    }

    static void clearComposer() {
        ChatSessionController.draftInput = "";
        Document doc = chatDoc();
        Element input = doc == null ? null : doc.getElementById("ya-input");
        if (input == null) return;
        input.setValue("");
        focusPending = true;
        // AUI 的 Element#setValue 只换 value、不挪光标：发完这一句光标还停在上句的长度上，
        // 下次打字 insertText 会做 value.substring(0, cursor) 直接抛
        // StringIndexOutOfBoundsException（Range [0, N) out of bounds for length 0）崩客户端。
        // 所以清空后必须把选区/光标压回 0。
        if (input instanceof com.sighs.apricityui.element.AbstractText editable) {
            editable.setSelectionRange(0, 0, "none");
        }
    }

    static void setStatus(Document doc, String text) {
        Element status = doc.getElementById("ya-status");
        if (status != null && !java.util.Objects.equals(status.getTextContent(), text)) {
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
        renderDraft(doc);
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
        String key = ChatLogHtml.key(snapshot, ChatSessionController.pendingUser, String.join("\u0003", ChatSessionController.pendingImages), ChatSessionController.errorText, TOOL_LOG, photos, bubbles)
                + "\u0002" + (form == null ? "" : form);
        if (!key.equals(logKey)) {
            logKey = key;
            rebuildLog(doc, log, snapshot, ChatSessionController.liveText, photos, bubbles);
        }

        // 流式中那一句：有 id 就更新文本，没有就整块重写（新建元素的
        // setTextContent 不可靠，见 rebuildLog 的注释）。
        Element live = doc.getElementById("ya-live");
        if (!ChatSessionController.liveText.isEmpty()) {
            if (live == null) {
                rebuildLog(doc, log, snapshot, ChatSessionController.liveText, photos, bubbles);
                live = doc.getElementById("ya-live");
            } else {
                live.setInnerHTML(ChatLogHtml.bubbleText(ChatSessionController.liveText));
            }
            // 流式气泡的长度每帧都在变：宽度也得跟着重算，否则它会一直停在
            // 第一次量到的那个宽度上（短的时候窄，后面挤成一条细长条）。
            applyLiveWidth(live, bubbles, ChatSessionController.liveText);
        } else if (live != null) {
            // 说完了：内容已经在历史里重画过了，这条临时气泡收掉。
            doc.removeElement(live);
        }

        String status = ChatSessionController.statusText;
        if (!ChatSessionController.liveText.isEmpty() && ChatSessionController.busy) status = "正在回复…";
        if (!DRAFT.empty() && ChatSessionController.errorText == null) {
            status = DRAFT.photos().size() + " / " + PhotoDraft.LIMIT + " 张待发送  ·  可继续编辑";
        }
        setStatus(doc, status);
        PlanPanelController.renderPlanCard(doc);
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
        log.setInnerHTML(ChatLogHtml.buildWithPhotos(shown, ChatSessionController.pendingUser,
                ChatSessionController.pendingImages, ChatSessionController.errorText, liveText, tools,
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
        return BubbleSizing.of(selfMax, otherMax, ChatTranscriptView::measureTextWidth);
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
    static String displayText(YumoAiHistory.Entry e) {
        if (e.text.isEmpty() && e.imagePath != null) {
            return "[照片]";
        }
        return e.text;
    }

    static String oneLine(String s) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ').replace('\r', ' ').trim();
        return one.length() > LINE_MAX_CHARS ? one.substring(0, LINE_MAX_CHARS) + "…" : one;
    }

    /** 面板：延迟聚焦 / 延迟滚动（客户端 tick 里调）。 */
    static void flushPending() {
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

    /** 照片尺寸等版面：面板刚开的那几帧量不到日志区高矮，照片就没写显式尺寸。 */
    static void tickPhotoSizeRetry() {
        if (photoSizeRetry > 0) {
            photoSizeRetry--;
            renderChatNow();
        }
    }

    // ================================================================== 小工具（给别的地方用）

    /** 让外部的 {@link Event} 监听器也能拿到当前 chat 文档（配置页之类会用）。 */
    static Document currentChatDocument() {
        return chatDoc();
    }

    /** 按当前历史 / 工具记录重画一次消息区（取证命令塞完数据后调用）。 */
    static void refreshChat() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        // 指令在服务端线程执行，碰 AUI 文档必须回渲染线程，否则整块半初始化。
        UiPages.runOnClientThread(mc, ChatTranscriptView::renderChatNow);
    }

}
