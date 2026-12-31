package com.yumo233.yumoai.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.yumo233.yumoai.plan.PlanText;

/**
 * 模型交出来的一份「计划」。
 *
 * <p>模型通过内置工具 {@code submit_plan} 交计划，{@link ApiPlanListener} 可以在展示前
 * 标记这份计划是否有可执行的动作。</p>
 *
 * <p>字段都是 public 的，玩法模组直接读就行：</p>
 * <pre>{@code
 * YumoAi.setApiPlanListener(plan -> {
 *     System.out.println(plan.summary);
 *     for (ApiPlan.Step step : plan.steps) {
 *         System.out.println("- " + step.title + "：" + step.detail);
 *     }
 *     System.out.println("风险：" + plan.risk);
 * });
 * }</pre>
 *
 * <p>可以直接序列化成 JSON 存起来，也能从 JSON 读回来：
 * {@link #toJson()} / {@link #parse(String)}。</p>
 */
public class ApiPlan {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** 一句话说清要干什么，大白话。 */
    public String summary = "";

    /** 计划步骤，建议 3~6 步。 */
    public List<Step> steps = new ArrayList<>();

    /** 一行风险提示；没有风险就写「没什么特别的风险」。 */
    public String risk = "";

    private String confirmationProblem = "";

    /** 当前不能提交动作的原因。只有客户端处理方能设置，计划 JSON 不包含它。 */
    public String confirmationProblem() {
        return confirmationProblem;
    }

    /** 在展示前标记参考计划，或在确认处理方拒绝提交时给出具体原因。 */
    public void blockConfirmation(String reason) {
        String text = Objects.requireNonNull(reason).strip();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("需要说明为什么不能提交计划。");
        }
        confirmationProblem = text;
    }

    /** 一步。 */
    public static final class Step {
        /** 这一步做什么，短语。 */
        public String title = "";

        /** 具体怎么做，一两句话。 */
        public String detail = "";

        public Step() {
        }

        public Step(String title, String detail) {
            this.title = title == null ? "" : title;
            this.detail = detail == null ? "" : detail;
        }
    }

    /** 序列化成 JSON 原文。 */
    public String toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("summary", summary == null ? "" : summary);
        JsonArray arr = new JsonArray();
        if (steps != null) {
            for (Step step : steps) {
                if (step == null) {
                    continue;
                }
                JsonObject o = new JsonObject();
                o.addProperty("title", step.title == null ? "" : step.title);
                o.addProperty("detail", step.detail == null ? "" : step.detail);
                arr.add(o);
            }
        }
        root.add("steps", arr);
        root.addProperty("risk", risk == null ? "" : risk);
        return GSON.toJson(root);
    }

    /**
     * 从 JSON 读回一份计划。
     *
     * @throws IllegalArgumentException JSON 不合法或关键字段缺失，消息是可以直接给人看的中文
     */
    public static ApiPlan parse(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("计划是空的，没有内容可以解析。");
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("计划不是合法的 JSON，没法解析。");
        }
        if (parsed == null || !parsed.isJsonObject()) {
            throw new IllegalArgumentException("计划应该是一个 JSON 对象，比如 {\"summary\":...,\"steps\":[...]}。");
        }
        JsonObject root = parsed.getAsJsonObject();

        String summary = string(root.get("summary"));
        if (summary.isBlank()) {
            throw new IllegalArgumentException("计划缺少 summary：要用一句话说清想干什么。");
        }

        JsonElement stepsEl = root.get("steps");
        if (stepsEl == null || !stepsEl.isJsonArray()) {
            throw new IllegalArgumentException("计划缺少 steps：要给出一步步行不通的步骤列表。");
        }
        JsonArray arr = stepsEl.getAsJsonArray();
        if (arr.isEmpty()) {
            throw new IllegalArgumentException("计划的 steps 是空的，至少要给一步。");
        }
        List<Step> steps = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonElement el = arr.get(i);
            if (el == null || !el.isJsonObject()) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 步不是 JSON 对象，每一步要有 title 和 detail。");
            }
            JsonObject o = el.getAsJsonObject();
            String title = string(o.get("title"));
            if (title.isBlank()) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 步缺少 title：每一步都要有个短标题。");
            }
            steps.add(new Step(title, string(o.get("detail"))));
        }

        // 展示用清洗：模型偶尔照抄工具名/字段名，玩家看不懂。这里统一剃成人话再交出去。
        List<Step> spoken = new ArrayList<>(steps.size());
        for (Step step : steps) {
            String cleanTitle = PlanText.clean(step.title);
            String cleanDetail = PlanText.clean(step.detail);
            if (cleanTitle.isEmpty() && cleanDetail.isEmpty()) {
                // 这一步整句都是内部名字：不展示，也算一步都说不清。
                continue;
            }
            if (cleanTitle.isEmpty()) {
                cleanTitle = cleanDetail;
                cleanDetail = "";
            }
            spoken.add(new Step(cleanTitle, cleanDetail));
        }
        if (spoken.isEmpty()) {
            throw new IllegalArgumentException("计划里全是工具名和字段名，玩家看不懂，用人话重写一遍。");
        }

        ApiPlan plan = new ApiPlan();
        String cleanSummary = PlanText.clean(summary);
        plan.summary = cleanSummary.isEmpty() ? spoken.get(0).title : cleanSummary;
        plan.steps = spoken;
        plan.risk = PlanText.clean(string(root.get("risk")));
        return plan;
    }

    /** 读字符串字段；不是字符串、不存在、null 都当空串，不因为一个可选字段缺了就不给过。 */
    private static String string(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return "";
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        return p.isString() ? p.getAsString().trim() : p.getAsString();
    }
}
