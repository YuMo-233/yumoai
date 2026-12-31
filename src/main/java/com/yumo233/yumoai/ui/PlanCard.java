package com.yumo233.yumoai.ui;

import com.yumo233.yumoai.core.YumoAiInlineHtml;
import com.yumo233.yumoai.core.YumoAiTools;
import com.yumo233.yumoai.api.ApiPlan;

/**
 * 计划卡的状态与渲染片段：摘要、节点链、状态行。纯显示逻辑，不碰 DOM。
 *
 * <p>卡片只负责「让玩家知道有个计划、现在什么状态、点开能看细的」；
 * 「就这么干 / 算了」两个决定按钮在独立详情面板里（{@link PlanDetailScreen}）。</p>
 *
 * <p>文字一律先过 {@link com.yumo233.yumoai.plan.PlanText} 清洗（在 {@link ApiPlan#parse} 里做），
 * 这里只负责转义与拼 HTML，不再出现工具名、字段名。</p>
 */
final class PlanCard {

    /** 详情面板最多画几步（超过的忽略，防止模型一次给二十步撑爆界面）。 */
    static final int MAX_STEPS = 6;

    /** 卡片上预览几步，剩下的让玩家点开看。 */
    static final int PREVIEW_STEPS = 2;

    /** 计划状态。文案直接给玩家看，别出现英文。 */
    enum Status {
        PENDING("待确认"),
        CONFIRMING("正在确认"),
        CONFIRMED("已确认"),
        CANCELLED("已取消"),
        FAILED("处理失败");

        final String text;

        Status(String text) {
            this.text = text;
        }
    }

    /** 玩家确认计划的结果。 */
    enum ConfirmOutcome {
        NO_PLAN,
        FAILED,
        BLOCKED,
        ACCEPTED
    }

    private static ApiPlan current;
    private static Status status;
    private static String progress = "";

    static boolean updateProgress(ApiPlan plan, String text) {
        if (plan == null || plan != current || status != Status.CONFIRMED || text == null || text.isBlank()) {
            return false;
        }
        progress = text;
        return true;
    }

    private PlanCard() {
    }

    static ApiPlan current() {
        return current;
    }

    /** 当前状态；没计划时返回 null。 */
    static Status status() {
        return current == null ? null : status;
    }

    /** 状态文案；没计划时返回空串。 */
    static String statusText() {
        Status now = status();
        if (now == null) {
            return "";
        }
        if (now == Status.PENDING && !current.confirmationProblem().isEmpty()) {
            return "仅供参考";
        }
        return now == Status.CONFIRMED && !progress.isEmpty() ? progress : now.text;
    }

    static String detailStatusText() {
        String text = statusText();
        if (current != null && (status == Status.PENDING || status == Status.FAILED)
                && !current.confirmationProblem().isEmpty()) {
            return text + "。" + current.confirmationProblem();
        }
        return text;
    }

    /** 当前计划还能取消或修订。 */
    static boolean canDecide() {
        return current != null && status == Status.PENDING;
    }

    static boolean canConfirm() {
        return canDecide() && current.confirmationProblem().isEmpty();
    }

    /** 收到新计划：换成它，状态回到「待确认」。 */
    static void show(ApiPlan plan) {
        if (plan == null) {
            return;
        }
        // 先解析状态枚举，确保类加载失败时不会把半初始化的卡片交给渲染。
        progress = "";
        status = Status.PENDING;
        current = plan;
    }

    /** 玩家点了「就这么干」。 */
    static ConfirmOutcome confirm() {
        if (!canDecide()) {
            return ConfirmOutcome.NO_PLAN;
        }
        if (!canConfirm()) {
            return ConfirmOutcome.BLOCKED;
        }
        ApiPlan plan = current;
        status = Status.CONFIRMING;
        boolean accepted = YumoAiTools.confirmPlan(plan);
        if (current == plan && status == Status.CONFIRMING) {
            status = accepted ? Status.CONFIRMED : Status.FAILED;
        }
        if (accepted) {
            return ConfirmOutcome.ACCEPTED;
        }
        return plan.confirmationProblem().isEmpty() ? ConfirmOutcome.FAILED : ConfirmOutcome.BLOCKED;
    }

    /** 玩家点了「算了」：状态改「已取消」，计划留着给玩家看个回执。 */
    static boolean cancel() {
        if (current == null || status != Status.PENDING) {
            return false;
        }
        status = Status.CANCELLED;
        return true;
    }

    /** 清空（清历史 / 换新计划时由调用方决定要不要用）。 */
    static void clear() {
        progress = "";
        current = null;
        status = null;
    }

    /** 内容 + 状态指纹：一样就不用重画。 */
    static String key(ApiPlan plan) {
        if (plan == null) {
            return "";
        }
        StringBuilder stepsKey = new StringBuilder();
        int limit = Math.min(plan.steps.size(), MAX_STEPS);
        for (int i = 0; i < limit; i++) {
            ApiPlan.Step step = plan.steps.get(i);
            stepsKey.append(step.title).append('\u0002').append(step.detail).append('\u0002');
        }
        return plan.summary + "\u0001" + plan.steps.size() + ":" + stepsKey + "\u0001"
                + plan.risk + "\u0001" + statusText();
    }

    /** 摘要原文（转义后），详情面板用；卡片上的版本末尾多一个「展开」。 */
    static String summaryText(ApiPlan plan) {
        return plan == null ? "" : YumoAiInlineHtml.toHtml(plan.summary);
    }

    /** 摘要行，末尾挂一个行内「展开」（同文本流，不是按钮控件）。 */
    static String summaryHtml(ApiPlan plan) {
        if (plan == null) {
            return "";
        }
        return "<span class=\"ya-plan-summary-text\">" + YumoAiInlineHtml.toHtml(plan.summary)
                + "</span><span class=\"ya-plan-expand\">展开</span>";
    }

    /** 卡片上的节点链预览：只看前几步，后面的点开详情看。 */
    static String previewChainHtml(ApiPlan plan) {
        return chainHtml(plan, PREVIEW_STEPS, plan.steps.size() > PREVIEW_STEPS);
    }

    /** 详情面板的完整节点链：每步一行，中间用单独一行的「→」往下指。 */
    static String chainHtml(ApiPlan plan) {
        return chainHtml(plan, MAX_STEPS, false);
    }

    private static String chainHtml(ApiPlan plan, int maxSteps, boolean more) {
        if (plan == null || plan.steps.isEmpty()) {
            return "";
        }
        int limit = Math.min(plan.steps.size(), maxSteps);
        StringBuilder sb = new StringBuilder(256);
        sb.append("<div class=\"ya-plan-chain\">");
        for (int i = 0; i < limit; i++) {
            ApiPlan.Step step = plan.steps.get(i);
            if (i > 0) {
                // 箭头单独占一行往下指，始终贴在步骤左边。
                sb.append("<div class=\"ya-plan-arrow\">→</div>");
            }
            sb.append("<div class=\"ya-plan-node\">")
                    .append("<span class=\"ya-plan-node-mark\">")
                    .append(connector(i, limit))
                    .append("</span>")
                    .append("<span class=\"ya-plan-node-text\">")
                    .append("<strong class=\"ya-plan-step-title\">")
                    .append(YumoAiInlineHtml.toHtml(step.title))
                    .append("</strong>");
            if (step.detail != null && !step.detail.isBlank()) {
                sb.append("<span class=\"ya-plan-step-detail\">")
                        .append(YumoAiInlineHtml.toHtml(step.detail))
                        .append("</span>");
            }
            sb.append("</span></div>");
        }
        if (more) {
            sb.append("<div class=\"ya-plan-arrow\">…</div>")
                    .append("<div class=\"ya-plan-node ya-plan-node-more\">")
                    .append("<span class=\"ya-plan-node-text\">还有 ")
                    .append(plan.steps.size() - limit)
                    .append(" 步，点开看全的</span></div>");
        }
        sb.append("</div>");
        return sb.toString();
    }

    /** 节点前的口语连接词：先 / 然后 / 再 / 最后。 */
    static String connector(int index, int total) {
        if (total <= 1) {
            return "先";
        }
        if (index == 0) {
            return "先";
        }
        if (index == total - 1) {
            return "最后";
        }
        if (index == 1) {
            return "然后";
        }
        return "再";
    }

    /** 状态行；没计划时返回空串。 */
    static String statusHtml() {
        return current == null ? "" : "<span class=\"ya-plan-state\">" + YumoAiInlineHtml.toHtml(statusText()) + "</span>";
    }

    /** 风险行；没风险返回空串。 */
    static String riskHtml(ApiPlan plan) {
        if (plan == null || plan.risk == null || plan.risk.isBlank()) {
            return "";
        }
        return "<span class=\"ya-plan-risk-label\">可能要留个心</span>"
                + YumoAiInlineHtml.toHtml(plan.risk);
    }
}
