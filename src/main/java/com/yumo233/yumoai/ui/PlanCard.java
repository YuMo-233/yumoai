package com.yumo233.yumoai.ui;

import com.yumo233.yumoai.core.YumoAiInlineHtml;
import com.yumo233.yumoai.core.YumoAiTools;
import com.yumo233.yumoai.plan.AiPlan;

/**
 * 计划卡片的纯逻辑：当前挂着哪份计划、「已取消」提示、确认/取消怎么走，
 * 以及卡片里那几段 HTML 怎么拼。
 *
 * <p>刻意不 import 任何 Minecraft / ApricityUI 类：界面那一层只负责把这里的
 * 字符串塞进 DOM，所以单测可以直接调这个类，不用起游戏。</p>
 */
final class PlanCard {

    /** 卡片上最多列这么多步；模型的 submit_plan 本来就只给 3~6 步。 */
    static final int MAX_STEPS = 6;

    /** 点了「算了」之后聊天里显示的那句话。 */
    static final String CANCEL_NOTICE = "已取消";

    /** 「就这么干」的三种结果。 */
    enum ConfirmOutcome {
        /** 卡片上本来就没有计划。 */
        NO_PLAN,
        /** 有计划，但没人注册确认处理方。 */
        NO_HANDLER,
        /** 计划已经交给处理方。 */
        ACCEPTED
    }

    private static AiPlan current;
    private static String notice;

    private PlanCard() {
    }

    static AiPlan current() {
        return current;
    }

    static String notice() {
        return notice;
    }

    /** 收到新计划：替换旧卡片，顺手收掉「已取消」。 */
    static void show(AiPlan plan) {
        if (plan == null) {
            return;
        }
        current = plan;
        notice = null;
    }

    /** 点「就这么干」：有计划就交给处理方，交出去之后卡片收起。 */
    static ConfirmOutcome confirm() {
        AiPlan plan = current;
        if (plan == null) {
            return ConfirmOutcome.NO_PLAN;
        }
        if (!YumoAiTools.confirmPlan(plan)) {
            return ConfirmOutcome.NO_HANDLER;
        }
        current = null;
        return ConfirmOutcome.ACCEPTED;
    }

    /** 点「算了」：收起卡片并记下「已取消」。返回 false 表示本来就没卡片。 */
    static boolean cancel() {
        if (current == null) {
            return false;
        }
        current = null;
        notice = CANCEL_NOTICE;
        return true;
    }

    /** 开始新一轮对话时收掉一次性提示（卡片本身留着等玩家表态）。 */
    static void clearNotice() {
        notice = null;
    }

    /** 清空全部状态（退世界 / 清历史）。 */
    static void clear() {
        current = null;
        notice = null;
    }

    /** 卡片内容指纹：内容没变就不用重写 DOM。 */
    static String key(AiPlan plan) {
        if (plan == null) {
            return "";
        }
        String stepKey = plan.steps == null ? "0" : plan.steps.size() + ":" + plan.steps.hashCode();
        return plan.summary + "\u0001" + stepKey + "\u0001" + riskHtml(plan);
    }

    /** 计划摘要那一行。 */
    static String summaryHtml(AiPlan plan) {
        return plan == null ? "" : YumoAiInlineHtml.toHtml(plan.summary == null ? "" : plan.summary.trim());
    }

    /** 步骤列表：最多 6 行，每行粗体标题 + 小字说明。 */
    static String stepsHtml(AiPlan plan) {
        if (plan == null || plan.steps == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(256);
        int shown = 0;
        for (AiPlan.Step step : plan.steps) {
            if (shown >= MAX_STEPS) {
                break;
            }
            if (step == null) {
                continue;
            }
            sb.append("<div class=\"ya-plan-step\">")
                    .append("<strong class=\"ya-plan-step-title\">")
                    .append(YumoAiInlineHtml.toHtml(step.title))
                    .append("</strong>");
            String detail = step.detail == null ? "" : step.detail.trim();
            if (!detail.isEmpty()) {
                sb.append("<span class=\"ya-plan-step-detail\"> ")
                        .append(YumoAiInlineHtml.toHtml(detail))
                        .append("</span>");
            }
            sb.append("</div>");
            shown++;
        }
        return sb.toString();
    }

    /** 风险那一行；没有风险返回空串，界面据此隐藏该行。 */
    static String riskHtml(AiPlan plan) {
        if (plan == null || plan.risk == null || plan.risk.isBlank()) {
            return "";
        }
        return YumoAiInlineHtml.toHtml(plan.risk.trim());
    }
}
