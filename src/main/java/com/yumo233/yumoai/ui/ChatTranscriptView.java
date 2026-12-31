package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import com.sighs.apricityui.element.AbstractText;
import com.sighs.apricityui.event.Event;
import com.yumo233.yumoai.client.voice.VoiceController;
import com.sighs.apricityui.event.KeyEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.ScrollLayout;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.style.Text;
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
    private static final TranscriptScroll SCROLL = new TranscriptScroll();
    private static List<PhotoAttachment> renderedPhotos;
    private static boolean renderDirty;
    private static boolean latestVisible;
    private static String renderedText = "";
    static String logKey = "";

    /** 计算气泡与照片时所用的正文可视尺寸。面板停靠后可能和首帧不同。 */
    private static Size measuredPort;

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
        if (boundChatDoc != null) VoiceController.cancel();
        boundChatDoc = doc;
        // 新文档的计划节点还是空的。保留未决计划，重新填充卡片内容。
        PlanPanelController.planKey = "";
        renderedPhotos = null;
        SCROLL.follow();
        logKey = "";

        latestVisible = false;
        Element latest = doc.getElementById("ya-latest");
        if (latest != null) {
            latest.setInlineStyleProperty("display", "none");
            latest.addEventListener("click", e -> {
                e.preventDefault();
                SCROLL.follow();
                focusPending = true;
            });
        }
        Element voice = doc.getElementById("ya-voice");
        if (voice != null) {
            voice.addEventListener("click", e -> {
                e.preventDefault();
                VoiceController.toggle(state -> {
                    if (doc != boundChatDoc) return;
                    voice.setTextContent(switch (state) {
                        case RECORDING -> "停止";
                        case TRANSCRIBING -> "识别中";
                        case IDLE -> "语音";
                    });
                    if (state == VoiceController.State.RECORDING) {
                        WAVE.reset();
                        voice.getClassList().add("recording");
                    }
                    else voice.getClassList().remove("recording");
                    for (String id : List.of("ya-send", "ya-photo", "ya-voice")) {
                        Element button = doc.getElementById(id);
                        if (button == null) continue;
                        boolean enabled = state == VoiceController.State.IDLE
                                || (button == voice && state == VoiceController.State.RECORDING);
                        if (enabled) button.removeAttribute("disabled");
                        else button.setAttribute("disabled", "true");
                    }
                    setStatus(doc, ChatSessionController.statusText);
                }, result -> {
                    if (doc != boundChatDoc || !doc.isActive()) return;
                    UiPages.submitVoiceText(result.text());
                }, result -> {
                    if (doc != boundChatDoc || !doc.isActive()) return;
                    UiPages.showVoiceMessage(result.ok() ? "听写完成，可编辑后发送。" : result.error());
                    focusPending = true;
                });
            });
        }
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
                // 外部输入法可能只在事件里带修饰键，实时查询键盘时已经松开。
                if (input instanceof AbstractText field && ((ke.keyCode == GLFW.GLFW_KEY_V && (ke.controlKey || ke.metaKey))
                        || (ke.keyCode == GLFW.GLFW_KEY_INSERT && ke.shiftKey))) {
                    e.preventDefault();
                    field.insertText(Minecraft.getInstance().keyboardHandler.getClipboard(), "insertFromPaste");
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
        VoiceController.cancel();
        // 关面板前把没发出去的字留住：切到计划详情再回来，玩家打得一半的话还在。
        PlanPanelController.captureChatDraft();
        UiPages.chatScreen = null;
        boundChatDoc = null;
        caretValue = null;
        measuredPort = null;
        focusPending = false;
        renderedPhotos = null;
        renderDirty = false;
        renderedText = "";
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
        if (VoiceController.state() != VoiceController.State.IDLE) return;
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
        text = switch (VoiceController.state()) {
            case RECORDING -> "听写中 · 停顿时自动转写，再点停止";
            case TRANSCRIBING -> "正在转写最后一段…";
            case IDLE -> text;
        };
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
        renderDirty = false;
        renderDraft(doc);
        Element log = doc.getElementById("ya-log");
        if (log == null) {
            return;
        }
        List<YumoAiHistory.Entry> snapshot = YumoAiSession.history().snapshot();
        // 指纹里必须带上工具记录（条数 + 每行状态）：工具结束时历史没动，
        // 不把记录算进去的话 DOM 不会重建，那一行就永远停在「进行中」。
        // 覆盖层形态也算进指纹：窗口拉大/缩小换了形态时要重画。
        String form = AuiViewportCompensation.appliedForm(doc);
        // 照片的可用空间也在指纹里：它变了照片就该重算尺寸（G-AICORE-57）。
        measuredPort = ScrollLayout.metrics(log).port();
        PhotoSizing photos = photoSizing(measuredPort);
        // 气泡宽度同理（G-AICORE-65）：内联 width 是 Java 算的，消息区宽度变了就得重画。
        BubbleSizing bubbles = bubbleSizing(log, (int) Math.floor(measuredPort.width()));
        String key = ChatLogHtml.key(snapshot, ChatSessionController.pendingUser, String.join("\u0003", ChatSessionController.pendingImages), ChatSessionController.errorText, TOOL_LOG, photos, bubbles)
                + "\u0002" + (form == null ? "" : form);
        boolean rebuilt = !key.equals(logKey);
        if (rebuilt) {
            logKey = key;
            rebuildLog(log, snapshot, ChatSessionController.liveText, photos, bubbles);
        }

        // 流式中那一句：有 id 就更新文本，没有就整块重写（新建元素的
        // setTextContent 不可靠，见 rebuildLog 的注释）。
        Element live = doc.getElementById("ya-live");
        if (!ChatSessionController.liveText.isEmpty() && !rebuilt && !renderedText.equals(ChatSessionController.liveText)) {
            if (live == null) {
                rebuildLog(log, snapshot, ChatSessionController.liveText, photos, bubbles);
                live = doc.getElementById("ya-live");
            } else {
                live.setInnerHTML(ChatLogHtml.bubbleText(ChatSessionController.liveText));
            }
            // 流式气泡的长度每帧都在变：宽度也得跟着重算，否则它会一直停在
            // 第一次量到的那个宽度上（短的时候窄，后面挤成一条细长条）。
            if (live != null) applyLiveWidth(live, bubbles, ChatSessionController.liveText);
        } else if (live != null && ChatSessionController.liveText.isEmpty()) {
            // 说完了：内容已经在历史里重画过了，这条临时气泡收掉。
            doc.removeElement(live);
        }

        renderedText = ChatSessionController.liveText;
        String status = ChatSessionController.statusText;
        if (!renderedText.isEmpty() && ChatSessionController.busy) status = "正在回复…";
        if (!DRAFT.empty() && ChatSessionController.errorText == null) {
            status = DRAFT.photos().size() + " / " + PhotoDraft.LIMIT + " 张待发送  ·  可继续编辑";
        }
        setStatus(doc, status);
        PlanPanelController.renderPlanCard(doc);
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
    private static void rebuildLog(Element log, List<YumoAiHistory.Entry> snapshot,
                                   String liveText, PhotoSizing photos, BubbleSizing bubbles) {
        // 空间变小时仍可滚回旧消息，工具记录的位置也和历史保持一致。
        log.setInnerHTML(ChatLogHtml.buildWithPhotos(snapshot, ChatSessionController.pendingUser,
                ChatSessionController.pendingImages, ChatSessionController.errorText, liveText,
                TOOL_LOG.entries(), EMPTY_HINT, photos, bubbles));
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
     * <p>按聊天区实际字体逐行量宽。原版 9px 和沙盘主题 13px 的文字宽度不同。
     * 使用只读的 measureLine，避免改写滚动区缓存中的文字。</p>
     */
    private static BubbleSizing bubbleSizing(Element log, int content) {
        int selfMax = BubbleSizing.maxWidthFor(ChatLogHtml.BUBBLE_WIDTH_RATIO, content);
        int otherMax = BubbleSizing.maxWidthFor(ChatLogHtml.OTHER_BUBBLE_WIDTH_RATIO, content);
        return BubbleSizing.of(selfMax, otherMax, value -> {
            Text font = Text.of(log);
            double widest = 0;
            for (String line : value.split("\n", -1)) {
                widest = Math.max(widest, Text.measureLine(font, line));
            }
            return (int) Math.ceil(widest);
        });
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

    /** 滚动视窗已扣除内边距、边框和滚动条，两种气泡使用同一份已排版的尺寸。 */
    private static PhotoSizing photoSizing(Size port) {
        int maxWidth = (int) Math.floor(ChatLogHtml.BUBBLE_WIDTH_RATIO * port.width());
        int maxHeight = (int) Math.floor(ChatLogHtml.LOG_HEIGHT_RATIO * port.height());
        return PhotoSizing.of(maxWidth, maxHeight,
                path -> PhotoStore.sizeOf(YumoAiRuntime.gameDir(), path));
    }

    static void followNewTurn() { SCROLL.follow(); }

    static void streamChanged() { renderDirty = true; }

    private static final VoiceWaveform WAVE = new VoiceWaveform();

    static void drawWaveform(net.minecraft.client.gui.GuiGraphics graphics) {
        Document doc = boundChatDoc;
        if (VoiceController.state() != VoiceController.State.RECORDING || doc == null || !doc.isActive()) return;
        Element input = doc.getElementById("ya-input");
        if (input == null) return;
        var rect = input.getBoundingClientRect();
        int limit = (int) rect.height - 4;
        if (limit < 2) return;
        WAVE.sample(net.minecraft.Util.getMillis(), VoiceController.latestLevel());
        int ink = (Text.getFontColor(input) & 0xffffff) | 0x50000000;
        int mid = (int) Math.round(rect.top + rect.height / 2);
        float scale = doc.getViewport().renderScale();
        graphics.pose().pushPose();
        try {
            graphics.pose().scale(scale, scale, 1);
            int age = 0;
            for (int x = (int) rect.right - 5; x >= rect.left + 3; x -= 4) {
                int h = WAVE.height(age++, limit);
                int top = mid - h / 2;
                graphics.fill(x, top, x + 2, top + h, ink);
            }
        } finally {
            graphics.pose().popPose();
        }
    }

    private static String caretValue;
    private static int caretEnd;
    private static double caretAdvance;

    // AUI 原生光标只有 0.7 CSS px，且在首字符左侧。按相同半秒节奏加粗，避免缩放后消失。
    static void drawCaret(net.minecraft.client.gui.GuiGraphics graphics) {
        Document doc = boundChatDoc;
        if (doc == null || !doc.isActive() || System.currentTimeMillis() % 1000 >= 500
                || !(doc.getFocusedElement() instanceof AbstractText field) || field.hasSelection()
                || field != doc.getElementById("ya-input")) return;
        var rect = field.getBoundingClientRect();
        if (rect.width < 10 || rect.height < 8) return;
        String value = java.util.Objects.toString(field.getValue(), "");
        int end = Math.clamp(field.getCursor(), 0, value.length());
        // 长段听写只在文本或插入点变化时重新测量。
        if (caretEnd != end || !value.equals(caretValue)) {
            caretEnd = end;
            caretValue = value;
            caretAdvance = end == 0 ? 0 : Text.measureLine(Text.of(field), value.substring(0, end));
        }
        double inset = com.sighs.apricityui.layout.Box.of(field).getPaddingLeft();
        int x = (int) Math.round(Math.clamp(rect.left + inset + caretAdvance - field.scrollLeft, rect.left, rect.right - 2));
        int top = (int) Math.round(rect.top + 3);
        float scale = doc.getViewport().renderScale();
        graphics.pose().pushPose();
        try {
            graphics.pose().scale(scale, scale, 1);
            graphics.fill(x, top, x + 2, (int) Math.round(rect.bottom - 3), Text.getFontColor(field) | 0xff000000);
        } finally {
            graphics.pose().popPose();
        }
    }

    static void beforeFrame() {
        if (renderDirty) renderChatNow();
    }

    static void afterFrame() {
        Document doc = boundChatDoc;
        if (doc == null || !doc.isActive()) return;
        Element log = doc.getElementById("ya-log");
        if (log == null) return;
        double target = log.getTargetScrollTop();
        Size area = ScrollLayout.metrics(log).port();
        // 初始布局、停靠和附件栏切换都可能改变可视区域。等下一帧与新文字一起排版。
        if (area.width() > 0 && area.height() > 0 && !area.equals(measuredPort)) renderDirty = true;
        double port = area.height();
        double next = SCROLL.update(log.scrollHeight, port, target, log.isScrollbarInteractionActive());
        if (next != target) log.setScrollTop(next);
        // 固定行高，按钮切换时不改变消息区高度或用户正在看的行。
        boolean show = port > 0 && !SCROLL.following() && log.scrollHeight > port + 0.5;
        if (show != latestVisible) {
            latestVisible = show;
            Element latest = doc.getElementById("ya-latest");
            if (latest != null) latest.setInlineStyleProperty("display", show ? "block" : "none");
        }
    }

    static boolean page(int direction) {
        Document doc = chatDoc();
        Element log = doc == null ? null : doc.getElementById("ya-log");
        if (log == null || log.getClientHeight() <= 0) return false;
        double port = ScrollLayout.metrics(log).port().height();
        if (port <= 0 || log.scrollHeight <= port) return false;
        double target = log.getTargetScrollTop() + direction * port * 0.85;
        log.setScrollTop(Math.clamp(target, 0, log.scrollHeight - port));
        return true;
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

    /** 面板：延迟聚焦（客户端 tick 里调）。 */
    static void flushPending() {
        if (focusPending) {
            focusPending = false;
            Element input = chatDoc() == null ? null : chatDoc().getElementById("ya-input");
            if (input != null) {
                input.focus();
            }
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
