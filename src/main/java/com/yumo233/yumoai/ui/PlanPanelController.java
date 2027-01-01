package com.yumo233.yumoai.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.yumo233.yumoai.YumoAi;
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.core.YumoAiTools;

import net.minecraft.client.Minecraft;

/**
 * 计划卡片：展示 / 确认 / 取消 / 修订 / 详情入口，以及聊天输入框草稿的存取。
 *
 * <p>由 {@link YumoAiUi} 的公开静态方法委托调用；状态读写 {@link ChatSessionController}，
 * 重画交给 {@link ChatTranscriptView}。</p>
 */
final class PlanPanelController {

    private PlanPanelController() {
    }

    /** 卡片内容指纹：变了才重写卡片里的文字，避免每帧重排。卡片内容本身在 {@link PlanCard} 里。 */
    static String planKey = "";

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
        ChatTranscriptView.logKey = "";
        PlanDetailScreen.refreshOpen();
        ChatTranscriptView.renderChatNow();
    }

    /** 玩家在详情面板点了「执行计划」：把计划交给注册的确认处理方。 */
    public static boolean confirmCurrentPlan() {
        if (YumoAiUi.checkingRevision()) {
            ChatSessionController.statusText = "正在核对新说法，暂时不能确认旧计划。";
            ChatTranscriptView.logKey = "";
            ChatTranscriptView.renderChatNow();
            return false;
        }
        ApiPlan plan = PlanCard.current();
        PlanCard.ConfirmOutcome outcome = PlanCard.confirm();
        switch (outcome) {
            case NO_PLAN -> ChatSessionController.statusText = "现在没有可执行的计划（可能已经处理过了）。";
            case FAILED -> ChatSessionController.statusText = "计划没有启动，请重新下令。";
            case BLOCKED -> ChatSessionController.statusText = plan.confirmationProblem();
            case ACCEPTED -> ChatSessionController.statusText = "已确认，等待处理结果。";
        }
        planKey = "";
        ChatTranscriptView.logKey = "";
        ChatTranscriptView.renderChatNow();
        return outcome == PlanCard.ConfirmOutcome.ACCEPTED;
    }

    /** 玩家在详情面板点了「取消计划」：作废这份计划，状态改「已取消」并留在卡片上。 */
    public static void cancelCurrentPlan() {
        ApiPlan plan = PlanCard.current();
        if (!PlanCard.cancel()) {
            ChatSessionController.statusText = "现在没有可取消的计划。";
            ChatTranscriptView.renderChatNow();
            return;
        }
        planKey = "";
        ChatTranscriptView.logKey = "";
        ChatSessionController.statusText = "计划已取消。";
        ChatTranscriptView.renderChatNow();
        YumoAiTools.notifyPlanCancelled(plan);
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
            ChatSessionController.statusText = "现在没有要改的计划。";
            ChatTranscriptView.logKey = "";
            ChatTranscriptView.renderChatNow();
            return;
        }
        if (ChatSessionController.busy) {
            ChatSessionController.statusText = "上一句还没答完，等它说完。";
            ChatTranscriptView.renderChatNow();
            return;
        }
        captureChatDraft();
        String text = ChatSessionController.draftInput == null ? "" : ChatSessionController.draftInput.trim();
        if (text.isEmpty()) {
            ChatSessionController.statusText = "先在输入框里写一句想怎么改，比如「别打仗，先攒粮」。";
            ChatTranscriptView.renderChatNow();
            return;
        }
        ChatSessionController.draftInput = "";
        String handled = YumoAiUi.handleRevision(text);
        if (handled != null) {
            ChatSessionController.statusText = handled;
            ChatTranscriptView.logKey = "";
            ChatTranscriptView.renderChatNow();
            return;
        }
        YumoAi.revisePlan(text, plan.toJson());
    }

    /**
     * 打开计划详情面板（点卡片任意位置、点行内「展开」都走这里）。
     *
     * <p>换屏前先把聊天输入框里的字存进 {@link ChatSessionController#draftInput}：详情面板里的「继续规划」
     * 用的就是这句话，回来时再填回去。</p>
     */
    public static void openPlanDetail() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || PlanCard.current() == null) {
            return;
        }
        UiPages.runOnClientThread(mc, () -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || PlanCard.current() == null) {
                return;
            }
            captureChatDraft();
            PlanDetailScreen.open(client.screen);
        });
    }

    /** 把聊天输入框当前内容记到静态草稿里（换屏前调）。 */
    static void captureChatDraft() {
        Document doc = ChatTranscriptView.currentChatDocument();
        if (doc == null) {
            return;
        }
        Element input = doc.getElementById("ya-input");
        if (input == null) {
            return;
        }
        String value = input.getValue();
        ChatSessionController.draftInput = value == null ? "" : value;
    }

    /** 回到聊天面板时把草稿填回输入框（输入框已经有人打了字就不动）。 */
    static void restoreChatDraft(Document doc) {
        if (doc == null || ChatSessionController.draftInput == null || ChatSessionController.draftInput.isEmpty()) {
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
        input.setValue(ChatSessionController.draftInput);
        if (input instanceof com.sighs.apricityui.element.AbstractText text) {
            // 光标跟着放到末尾：setValue 之后 selection 还停在 0，直接打字会插到最前面。
            text.setSelectionRange(ChatSessionController.draftInput.length(), ChatSessionController.draftInput.length(), "none");
        }
    }

    /** 把当前计划画进卡片；没有计划时收起卡片。 */
    static void renderPlanCard(Document doc) {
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
}
