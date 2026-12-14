package com.yumo233.yumoai.plan;

import com.yumo233.yumoai.api.ApiPlan;

/**
 * 模型交出来的一份「计划」。
 *
 * <p>字段都是 public 的，玩法模组直接读就行：</p>
 * <pre>{@code
 * YumoAi.setPlanListener(plan -> {
 *     System.out.println(plan.summary);
 *     for (AiPlan.Step step : plan.steps) {
 *         System.out.println("- " + step.title + "：" + step.detail);
 *     }
 *     System.out.println("风险：" + plan.risk);
 * });
 * }</pre>
 *
 * @deprecated 已迁到 {@link ApiPlan}，新代码请用后者；本类只是它的子类，
 *             字段、{@code Step}、{@code toJson()} 全部继承自父类，为兼容老 addon 保留。
 */
@Deprecated
public class AiPlan extends ApiPlan {

    /**
     * 从 JSON 读回一份计划。
     *
     * @throws IllegalArgumentException JSON 不合法或关键字段缺失，消息是可以直接给人看的中文
     */
    public static AiPlan parse(String json) {
        ApiPlan p = ApiPlan.parse(json);
        AiPlan a = new AiPlan();
        a.summary = p.summary;
        a.steps = p.steps;
        a.risk = p.risk;
        return a;
    }
}
