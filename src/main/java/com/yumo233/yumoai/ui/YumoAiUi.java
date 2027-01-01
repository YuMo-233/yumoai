package com.yumo233.yumoai.ui;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import org.lwjgl.glfw.GLFW;

import com.sighs.apricityui.event.KeyEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.api.ApiToolObserver;
import com.yumo233.yumoai.api.AuiPaths;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * 默认界面：左下角只读 HUD + 按 V 弹出的聊天面板 + 设置页。
 *
 * <p>全部基于 ApricityUI（AUI）的 HTML 页面。页面文件在
 * {@code src/main/resources/yumoai-ai/pages/}，运行期由
 * {@link com.yumo233.yumoai.core.YumoAiRuntime#extractPages()} 解压到 {@code <gameDir>/apricity/yumoai/ai/}
 * ——AUI 只认 gameDir 下的页面，扫不到模组 jar 里的 {@code assets/<别的modid>/}。</p>
 *
 * <p>本类是对外门面：公开静态方法与常量保持原位，实现拆在同包五个类里——
 * {@link HudController}（HUD）、{@link ChatTranscriptView}（消息区渲染与工具记录）、
 * {@link PlanPanelController}（计划卡片与草稿）、{@link ChatSessionController}（单次对话的即时状态）、
 * {@link UiPages}（面板 / 设置页开闭与客户端线程切换）。这里只做一行委托。</p>
 *
 * <h2>改这个文件前请记住</h2>
 * <ul>
 *   <li>一切 DOM 操作都必须在客户端线程。<b>本类及拆出的类都假定自己在客户端线程上</b>
 *       （异步回调那边已经在 {@code Minecraft.execute} 里切过来了）。</li>
 *   <li>不要长期缓存 {@code Element}：页面 refresh 会整棵 DOM 重建，
 *       缓存下来的引用会变成孤儿节点。每次用 {@code getElementById} 现取。</li>
 *   <li>中文全靠 AUI 自己的字体链渲染，页面里写中文即可，
 *       别用 {@code GuiGraphics.drawString} 另外画。</li>
 * </ul>
 */
public final class YumoAiUi {

    /** HUD 页面逻辑路径（相对于 {@code <gameDir>/apricity/}）。 */
    public static final String HUD_PATH = AuiPaths.HUD_PATH;
    /** 聊天面板页面逻辑路径。 */
    public static final String SCREEN_PATH = AuiPaths.SCREEN_PATH;
    /** 设置页页面逻辑路径。 */
    public static final String CONFIG_PATH = AuiPaths.CONFIG_PATH;

    /** HUD 下边留白下限（GUI px），实现在 {@link HudController}。 */
    static final int HUD_BOTTOM_CLEARANCE_PX = HudController.HUD_BOTTOM_CLEARANCE_PX;
    /** 空态类名，实现在 {@link HudController}。 */
    static final String HUD_EMPTY_CLASS = HudController.HUD_EMPTY_CLASS;

    private YumoAiUi() {
    }

    // ================================================================== 生命周期（由 YumoAiClientSetup 挂事件）

    /** 客户端每 tick：HUD 刷新、自动起引擎、按键、延迟焦点/滚动。 */
    public static void onClientTick(ClientTickEvent.Post event) {
        ChatSessionController.onClientTick(event);
    }

    /** 进世界：建 HUD。 */
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        ChatSessionController.onLoggingIn(event);
    }

    /** 退世界：拆 HUD，历史清空（重开一局就是新对话），节点表也一并丢掉。 */
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ChatSessionController.onLoggingOut(event);
    }

    // ================================================================== 页面资源

    /** 把 jar 里的页面文件同步到 gameDir，再让 AUI 重扫资源。 */
    public static void ensurePages() {
        UiPages.ensurePages();
    }

    /** 不重新同步文件，直接让 AUI 重扫页面资源（theme.css 被改写之后用）。 */
    public static void reloadPages() {
        UiPages.reloadPages();
    }

    // ================================================================== 聊天状态（由 YumoAi 的回调驱动）

    /** 玩家刚发出一句话。 */
    public static void noteUserSent(String text) {
        ChatSessionController.noteUserSent(text);
    }

    /** 玩家刚发出一条消息（可能带截图）。 */
    public static void notePhotosSent(String text, List<String> paths) {
        ChatSessionController.notePhotosSent(text, paths);
    }

    public static String attachPhoto(String caption, byte[] png, com.yumo233.yumoai.PhotoAim aim) {
        return ChatTranscriptView.attachPhoto(caption, png, aim);
    }

    public static int draftPhotoCount() {
        return ChatSessionController.DRAFT.photos().size();
    }

    public static void noteUserSent(String text, String imagePath) {
        ChatSessionController.noteUserSent(text, imagePath);
    }

    /** 收到一段（累计）回复。 */
    public static void noteDelta(String accumulated) {
        ChatSessionController.noteDelta(accumulated);
    }

    /** 本轮正常结束。 */
    public static void noteFinished() {
        ChatSessionController.noteFinished();
    }

    /** 本轮失败。 */
    public static void noteFailed(String friendly) {
        ChatSessionController.noteFailed(friendly);
    }

    /** 拍照降级：只换状态行那句话。 */
    public static void notePhotoDegraded(String friendly) {
        ChatSessionController.notePhotoDegraded(friendly);
    }

    /** 引擎自己没起来：面板里给一条中文提示。 */
    public static void noteStartupFailed(String friendly) {
        ChatSessionController.noteStartupFailed(friendly);
    }

    /** 借来的节点槽满了。 */
    public static void noteQueued(String text) {
        ChatSessionController.noteQueued(text);
    }

    /** 历史被清空了。 */
    public static void noteHistoryCleared() {
        ChatSessionController.noteHistoryCleared();
    }

    /** 有没有一轮在跑。 */
    public static boolean isBusy() {
        return ChatSessionController.busy;
    }

    // ================================================================== 计划卡片

    /** 收到一份计划。 */
    public static void showPlan(ApiPlan plan) {
        PlanPanelController.showPlan(plan);
    }

    /** 确认当前计划。 */
    public static void confirmCurrentPlan() {
        PlanPanelController.confirmCurrentPlan();
    }

    /** 客户端线程更新已确认计划的简短进度。过期回执不能改写另一张卡。 */
    public static void updatePlanProgress(ApiPlan plan, String text) {
        if (PlanCard.updateProgress(plan, text)) {
            clearLocalStatus("已确认，等待处理结果。");
            PlanDetailScreen.refreshOpen();
            refreshChat();
        }
    }

    public static boolean pendingPlan(ApiPlan expected) {
        return expected != null && PlanCard.current() == expected && PlanCard.canDecide();
    }

    public static void discardPendingPlan(ApiPlan expected) {
        if (expected != null && PlanCard.current() == expected && PlanCard.canDecide()) {
            PlanCard.clear();
            refreshChat();
        }
    }

    /** 取消当前计划。 */
    public static void cancelCurrentPlan() {
        PlanPanelController.cancelCurrentPlan();
    }

    /** 提交计划修订。 */
    public static void submitPlanRevision() {
        PlanPanelController.submitPlanRevision();
    }

    /** 打开计划详情页。 */
    public static void openPlanDetail() {
        PlanPanelController.openPlanDetail();
    }

    // ================================================================== 面板开关

    private record TrialActions(Supplier<String> status, Runnable open) {}

    private static TrialActions trialActions;

    /**
     * 注册试玩聊天的办事入口。任一参数为 null 即解除注册。
     * 在客户端主线程注册。回调也在客户端主线程运行，状态提供方应直接返回简短状态，空白表示隐藏状态行。
     */
    public static void setTrialActions(Supplier<String> status, Runnable open) {
        trialActions = status == null || open == null ? null : new TrialActions(status, open);
    }

    /** 打开聊天面板。 */
    public static void openChat() {
        UiPages.openChat();
    }

    /** 关掉聊天面板（如果开着）。 */
    public static void closeChat() {
        UiPages.closeChat();
    }

    /** 面板是不是开着。 */
    public static boolean isChatOpen() {
        return UiPages.isChatOpen();
    }

    /** 打开设置页；{@code parent} 是关掉后要回去的界面（可以是 null）。 */
    public static void openConfigScreen(Screen parent) {
        UiPages.openConfigScreen(parent);
    }

    /** 从指令里打开设置页。 */
    public static void openConfig() {
        UiPages.openConfig();
    }

    // ================================================================== HUD 开关

    /** 运行期显示 / 隐藏 HUD（不动配置文件）。 */
    public static void setHudVisible(boolean visible) {
        HudController.setHudVisible(visible);
    }

    /** 供自带阅读面板主题的宿主启用，HUD 和设置仍跟随游戏缩放。 */
    public static void useReadingPaneScale() {
        useReadingPaneScale(() -> true);
    }

    /** 宿主可按场景保留已有预览尺寸。 */
    public static void useReadingPaneScale(java.util.function.BooleanSupplier inHost) {
        AuiViewportCompensation.readingPanes = true;
        AuiViewportCompensation.inHost = java.util.Objects.requireNonNull(inHost);
    }

    public static boolean isHudVisible() {
        return HudController.isHudVisible();
    }

    /** 配置改了（锚点 / 偏移 / 开关）之后立刻重排一次。 */
    public static void applyHudConfig() {
        HudController.applyHudConfig();
    }

    /** 空态判据（给单测用）。 */
    static boolean hudEmpty(List<String> lines) {
        return HudController.hudEmpty(lines);
    }

    // ================================================================== 聊天面板 DOM 委托

    /** 绑事件 / 首次渲染（由 {@link ChatScreen} 调用）。 */
    static void bindChatDocument(Document doc) {
        ChatTranscriptView.bindChatDocument(doc);
    }

    /** 面板关了。 */
    static void onChatScreenGone() {
        ChatTranscriptView.onChatScreenGone();
    }

    private static java.util.function.Function<String, String> immediateTextHandler;
    private static java.util.function.Function<String, String> revisionHandler;
    private static java.util.function.BooleanSupplier checkingRevision = () -> false;

    public static void setCheckingRevision(java.util.function.BooleanSupplier checking) {
        checkingRevision = checking != null ? checking : () -> false;
    }

    static boolean checkingRevision() { return checkingRevision.getAsBoolean(); }

    /** 游戏可以接管已绑定到实际操作的计划修改。返回 null 时沿用普通会话。 */
    public static void setRevisionHandler(java.util.function.Function<String, String> handler) {
        revisionHandler = handler;
    }

    static String handleRevision(String text) {
        return revisionHandler == null ? null : revisionHandler.apply(text);
    }

    /** 仅限不依赖普通聊天轮次的文字指令。返回 null 时仍按原来的发送流程处理。 */
    public static void setImmediateTextHandler(java.util.function.Function<String, String> handler) {
        immediateTextHandler = handler;
    }

    static String handleImmediateText(String text) {
        return immediateTextHandler == null || text == null || text.isBlank() ? null : immediateTextHandler.apply(text);
    }

    private static java.util.function.BiFunction<String, List<com.yumo233.yumoai.PhotoAttachment>, String> immediatePhotoHandler;

    /** 返回状态文字表示已消费这轮，调用方记录历史。返回 null 继续原有图文发送。 */
    public static void setImmediatePhotoHandler(
            java.util.function.BiFunction<String, List<com.yumo233.yumoai.PhotoAttachment>, String> handler) {
        immediatePhotoHandler = handler;
    }

    static String handleImmediatePhoto(String text, List<com.yumo233.yumoai.PhotoAttachment> photos) {
        return immediatePhotoHandler == null ? null : immediatePhotoHandler.apply(text == null ? "" : text, photos);
    }

    private static java.util.function.Function<String, String> localTextHandler;

    /**
     * 让当前游戏在聊天窗口发送纯文字之前识别明确的本地命令。
     * 返回 null 继续普通聊天，返回状态文字则由游戏负责显示结果，本轮不请求模型。
     * 传 null 解除注册。带照片的消息、计划修改和程序接口不经过这里。
     */
    public static void setLocalTextHandler(java.util.function.Function<String, String> handler) {
        localTextHandler = handler;
    }

    /** 仅清除这条本地指令自己的等待提示，保留其后开始的聊天或录音。 */
    public static void clearLocalStatus(String expected) {
        if (!isBusy() && expected != null && expected.equals(ChatSessionController.statusText)) {
            ChatSessionController.statusText = "";
        }
    }

    static String handleLocalText(String text) {
        return localTextHandler == null || text == null || text.isBlank() ? null : localTextHandler.apply(text);
    }

    /** 从输入框发一句。 */
    static void sendFromInput() {
        ChatTranscriptView.sendFromInput();
    }

    // ================================================================== 语音输入

    /** 语音识别完成后把文字填进聊天输入框。 */
    public static void submitVoiceText(String text) {
        UiPages.submitVoiceText(text);
    }

    /** 语音输入的中文提示。 */
    public static void showVoiceMessage(String message) {
        UiPages.showVoiceMessage(message);
    }

    // ================================================================== 小工具（给别的地方用）

    /** 让外部的监听器也能拿到当前 chat 文档。 */
    static Document currentChatDocument() {
        return ChatTranscriptView.currentChatDocument();
    }

    /** 按当前历史 / 工具记录重画一次消息区。 */
    public static void refreshChat() {
        ChatTranscriptView.refreshChat();
    }

    /** 只读探针：把 HUD / 聊天 / 设置三个页面的视口尺寸和关键元素矩形写进客户端日志。 */
    public static void dumpUiRects() {
        YumoAiUiProbe.dump();
    }

    /** 内置工具观察者。 */
    public static ApiToolObserver toolRecordObserver() {
        return ChatTranscriptView.toolRecordObserver();
    }

    /** 当前工具记录。 */
    public static ToolCallLog toolCallLog() {
        return ChatTranscriptView.toolCallLog();
    }

    // ================================================================== 聊天面板

    /** AUI 会在首次布局后复用只含 BODY 的命中缓存。只在点击前失效，沿用它的原生派发。 */
    public static void beforePointerDown() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof ChatScreen screen) {
            Document doc = screen.getLinkedDocument();
            if (doc != null && doc.isActive()) doc.markHitTestDirtyAll();
        }
    }

    static boolean isTrialActivationKey(int keyCode) {
        return keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER
                || keyCode == GLFW.GLFW_KEY_SPACE;
    }

    static <T> T nextTrialChatFocus(T focused, T entry, T input, boolean backward) {
        if (focused == entry) return input;
        if (focused == input) return entry;
        return backward ? input : entry;
    }

    public static final class ChatScreen extends ApricityScreen {

        private final ChatMemoryPanel memory = new ChatMemoryPanel();
        private final ChatWorkPanel work = new ChatWorkPanel();
        private Document trialDocument;
        private boolean trialVisible;
        private String displayedTrialStatus;
        private int trialPressedKey = GLFW.GLFW_KEY_UNKNOWN;
        private boolean trialKeyArmed;

        public ChatScreen() {
            super(SCREEN_PATH);
            setPauseGame(false);
            setShowDefaultBackground(false);
            UiPages.setChatScreen(this);
        }

        @Override
        protected void init() {
            super.init();
            YumoAiUi.bindChatDocument(getLinkedDocument());
            memory.bind(getLinkedDocument());
            refreshTrialActions(getLinkedDocument());
        }

        @Override
        public void render(net.minecraft.client.gui.GuiGraphics graphics, int x, int y, float partialTick) {
            memory.bind(getLinkedDocument());
            work.frame(getLinkedDocument());
            refreshTrialActions(getLinkedDocument());
            memory.beforeFrame();
            ChatTranscriptView.beforeFrame();
            super.render(graphics, x, y, partialTick);
            memory.afterFrame();
            if (!memory.isOpen() && !work.open()) {
                ChatTranscriptView.afterFrame();
                ChatTranscriptView.drawCaret(graphics);
            }
        }

        private void refreshTrialActions(Document doc) {
            TrialActions actions = trialActions;
            if (doc == null || !doc.isActive() || (actions == null && !trialVisible)) return;
            Element button = doc.getElementById("ya-trial-open");
            Element status = doc.getElementById("ya-trial-status");
            if (button == null || status == null) return;
            if (trialDocument != doc) {
                trialDocument = doc;
                trialVisible = false;
                displayedTrialStatus = null;
                trialPressedKey = GLFW.GLFW_KEY_UNKNOWN;
                trialKeyArmed = false;
                bindTrialFocus(doc, button);
            }
            boolean visible = actions != null;
            if (trialVisible != visible) {
                trialVisible = visible;
                button.setInlineStyleProperty("display", visible ? "flex" : "none");
                if (!visible && doc.getFocusedElement() == button) {
                    doc.getElementById("ya-input").focus();
                }
                doc.markHitTestDirtyAll();
            }
            String text = visible ? actions.status().get() : null;
            if (text != null && text.isBlank()) text = null;
            if (!Objects.equals(displayedTrialStatus, text)) {
                boolean layoutChanged = displayedTrialStatus == null || text == null;
                displayedTrialStatus = text;
                status.setTextContent(text == null ? "" : text);
                if (layoutChanged) {
                    status.setInlineStyleProperty("display", text == null ? "none" : "block");
                    doc.markHitTestDirtyAll();
                }
            }
        }

        private void bindTrialFocus(Document doc, Element button) {
            button.addEventListener("blur", event -> {
                if (doc == trialDocument) trialKeyArmed = false;
            });
            button.addEventListener("click", event -> {
                event.preventDefault();
                if (doc != trialDocument) return;
                trialKeyArmed = false;
                openTrialActions(doc);
            });
            doc.addEventListener("keydown", event -> {
                if (!(event instanceof KeyEvent key) || !canUseTrialEntry(doc)) return;
                Element focused = doc.getFocusedElement();
                if (key.keyCode == GLFW.GLFW_KEY_TAB && !key.altKey && !key.controlKey && !key.metaKey) {
                    Element input = doc.getElementById("ya-input");
                    if (input == null) return;
                    event.preventDefault();
                    // 主聊天页的输入框和固定顶栏是这条新增键盘路径的两个停靠点。
                    Element next = nextTrialChatFocus(focused, button, input, key.shiftKey);
                    if (next == button) ChatTranscriptView.focusPending = false;
                    next.focus();
                } else if (key.keyCode == trialPressedKey || (focused == button && isTrialActivationKey(key.keyCode))) {
                    event.preventDefault();
                    event.stopPropagation();
                    if (!key.repeat && trialPressedKey == GLFW.GLFW_KEY_UNKNOWN) {
                        trialPressedKey = key.keyCode;
                        trialKeyArmed = true;
                    }
                }
            }, true);
            doc.addEventListener("keyup", event -> {
                if (doc != trialDocument || !(event instanceof KeyEvent key) || key.keyCode != trialPressedKey) return;
                trialPressedKey = GLFW.GLFW_KEY_UNKNOWN;
                boolean activate = trialKeyArmed;
                trialKeyArmed = false;
                if (activate && canUseTrialEntry(doc) && doc.getFocusedElement() == button) button.click();
            });
        }

        private boolean canUseTrialEntry(Document doc) {
            return trialActions != null && doc == getLinkedDocument() && doc.isActive()
                    && Minecraft.getInstance().screen == this && !memory.isOpen() && !work.open();
        }

        private void openTrialActions(Document doc) {
            TrialActions actions = trialActions;
            if (actions == null || !canUseTrialEntry(doc)) return;
            PlanPanelController.captureChatDraft();
            actions.open().run();
        }

        @Override
        public boolean isPauseScreen() {
            // 不暂停世界：否则单机里聊天时世界会冻住，流式文字也不刷新。
            return false;
        }

        @Override
        public boolean charTyped(char character, int modifiers) {
            // 原生字符已由 AUI 提前消费。外部工具也可直接调用 Screen.charTyped。
            Document doc = getLinkedDocument();
            if (doc != null && doc.isActive() && character >= 32 && character != 127
                    && doc.getFocusedElement() instanceof com.sighs.apricityui.element.AbstractText field
                    && field.canEditText()
                    && (memory.isOpen()
                            ? field == doc.getElementById(ChatMemoryPanel.SEARCH)
                                    || field == doc.getElementById(ChatMemoryPanel.EDITOR)
                            : field == doc.getElementById("ya-input"))) {
                field.insertText(String.valueOf(character));
                return true;
            }
            return super.charTyped(character, modifiers);
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (work.open()) {
                if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                    work.back();
                    return true;
                }
                return super.keyPressed(keyCode, scanCode, modifiers);
            }
            if (memory.isOpen()) {
                if (keyCode == GLFW.GLFW_KEY_ESCAPE) memory.back();
                else if (keyCode != GLFW.GLFW_KEY_ENTER && keyCode != GLFW.GLFW_KEY_KP_ENTER) {
                    return super.keyPressed(keyCode, scanCode, modifiers);
                }
                return true;
            }
            if (trialVisible && trialDocument != null && isTrialActivationKey(keyCode)
                    && (keyCode == trialPressedKey || (trialDocument.getFocusedElement() != null
                            && trialDocument.getFocusedElement() == trialDocument.getElementById("ya-trial-open")))) {
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_PAGE_UP || keyCode == GLFW.GLFW_KEY_PAGE_DOWN) {
                if (ChatTranscriptView.page(keyCode == GLFW.GLFW_KEY_PAGE_UP ? -1 : 1)) return true;
            }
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
        public void onClose() {
            // ApricityScreen.onClose 会先移除文档，等到 removed 时已读不到最后的编辑。
            PlanPanelController.captureChatDraft();
            super.onClose();
        }

        @Override
        public void removed() {
            YumoAiUi.onChatScreenGone();
            super.removed();
        }
    }
}
