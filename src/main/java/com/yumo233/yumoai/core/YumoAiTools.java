package com.yumo233.yumoai.core;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.api.ApiPlanListener;
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.api.ApiToolObserver;
import com.yumo233.yumoai.api.ApiToolReply;

import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 工具注册表 + 工具执行器 + 内置的计划工具。
 *
 * <p>对 {@code YumoAi} 提供注册 / 注销 / 清空 / 快照；对 {@link YumoAiClient} 提供
 * 「拿到这一轮要发的工具表」和「跑一个工具、最多等 15 秒」。</p>
 *
 * <p>注册表用名字做键，保持注册顺序（模型看到的工具顺序稳定）。内置的
 * {@code submit_plan} 不放在注册表里：只有挂了 {@link ApiPlanListener} 时才会出现在快照末尾。</p>
 */
public final class YumoAiTools {

    private static final Logger LOGGER = LoggerFactory.getLogger("yumoai-ai");

    /** 一次工具调用最多等多久。 */
    public static final long TOOL_TIMEOUT_MS = 15_000L;

    /** 一轮对话里最多做几次工具往返；第 5 次还要调就报错停下。 */
    public static final int MAX_TOOL_ROUNDS = 4;

    /** 内置计划工具的名字。这个名字被保留，玩法模组不能注册同名的工具。 */
    public static final String PLAN_TOOL_NAME = "submit_plan";

    private static final int MAX_PLAN_STEPS = 6;

    /** 观察者看到的结果摘要最多这么多个字。 */
    private static final int OBSERVER_BRIEF_MAX = 60;

    /** 工具名 → 工具；按注册顺序。所有读写都在 {@code this} 上同步。 */
    private static final Map<String, ApiTool> TOOLS = new LinkedHashMap<>();

    private static volatile boolean strictToolResults;
    private static volatile java.util.function.UnaryOperator<String> historyFilter;

    /** 仅处理模型读取的历史副本和记忆，当前输入和工具回执保持原样。 */
    public static void setHistoryFilter(java.util.function.UnaryOperator<String> filter) {
        historyFilter = filter;
    }

    static java.util.function.UnaryOperator<String> historyFilter() { return historyFilter; }
    private static volatile java.util.Set<String> recoveryQueries = java.util.Set.of();

    /** 明确受阻后，严格模式只允许宿主指定的查询工具。 */
    public static void setRecoveryQueries(java.util.Set<String> names) {
        recoveryQueries = java.util.Set.copyOf(names);
    }

    static java.util.Set<String> recoveryQueries() { return recoveryQueries; }

    public static boolean isQuery(String name) { return name != null && recoveryQueries.contains(name); }

    private static volatile java.util.Set<String> receiptTools = java.util.Set.of();
    private static volatile java.util.function.BiFunction<String, String, String> unverifiedReply = (question, text) -> text;

    /** 仅严格模式使用。写操作只发布工具原始回执，其他答复交宿主核对。 */
    public static void setReceiptPolicy(java.util.Set<String> names, java.util.function.BiFunction<String, String, String> validate) {
        receiptTools = java.util.Set.copyOf(names);
        unverifiedReply = java.util.Objects.requireNonNull(validate);
    }

    static boolean reasoningEnabled() {
        return strictToolResults && !receiptTools.isEmpty() && !Boolean.getBoolean("yumoai.disableReasoning");
    }

    static boolean hasReceipt(String name) { return name != null && receiptTools.contains(name); }
    static String validateReply(String question, String text) { return unverifiedReply.apply(question, text); }

    private static volatile ApiPlanListener planListener;

    /** 工具过程观察者；null 表示没人要看，执行路径不会多做事。 */
    private static volatile ApiToolObserver toolObserver;

    /** 模组自带的观察者（聊天区的工具记录）；和玩家那份并存。 */
    private static volatile ApiToolObserver builtinObserver;

    /** 内置聊天界面用的计划显示钩子，和玩家的 {@link #planListener} 各走各的。 */
    private static volatile ApiPlanListener planCardListener;

    /** 玩家点了「就这么干」之后真正执行计划的处理方。 */
    private static volatile Consumer<ApiPlan> planConfirmHandler;

    private static volatile Consumer<ApiPlan> planCancelHandler;

    /** 内置计划工具，无状态，只有挂了监听器时才进快照。 */
    private static final ApiTool PLAN_TOOL = new PlanTool();

    /** 跑工具的线程池：工具可能阻塞（等网络回执），不能占着对话线程。 */
    private static final ExecutorService WORKERS = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "yumoai-ai-tool");
        t.setDaemon(true);
        return t;
    });

    private YumoAiTools() {
    }

    // ------------------------------------------------------------------ 注册表

    /**
     * 注册一个工具。
     *
     * @throws IllegalArgumentException 名字为空、叫 {@code submit_plan}、或者已经注册过
     */
    public static synchronized void register(ApiTool tool) {
        if (tool == null) {
            throw new IllegalArgumentException("要注册的工具是空的。");
        }
        String name = tool.name() == null ? "" : tool.name().trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("工具名不能是空的。");
        }
        if (PLAN_TOOL_NAME.equals(name)) {
            throw new IllegalArgumentException("submit_plan 是内置的计划工具名，换一个名字。");
        }
        if (TOOLS.containsKey(name)) {
            throw new IllegalArgumentException("工具名重复了：" + name);
        }
        TOOLS.put(name, tool);
    }

    /** 注销一个工具；不存在就静默返回。 */
    public static synchronized void unregister(String name) {
        if (name == null) {
            return;
        }
        TOOLS.remove(name);
    }

    private static volatile java.util.function.Function<String, String> singleTurnTool;

    /** 宿主可指定单轮任务的结构化输出工具。选项、参数和回复均由当前模型生成。 */
    public static void setSingleTurnTool(java.util.function.Function<String, String> resolver) {
        singleTurnTool = resolver;
    }

    static String singleTurnTool(String words) {
        var resolver = singleTurnTool;
        return resolver == null ? null : resolver.apply(words);
    }

    /** 清空所有玩法模组注册的工具（内置计划工具不受影响）。 */
    public static synchronized void clear() {
        TOOLS.clear();
    }

    /**
     * 这一轮该发给模型的工具表快照。
     *
     * <p>没有注册任何工具、也没挂计划监听器时返回空表；调用方据此决定请求里
     * 要不要带 {@code tools} 字段。</p>
     */
    public static List<ApiTool> snapshot(String words) {
        var tools = new ArrayList<>(snapshot());
        tools.addAll(com.yumo233.yumoai.memory.MemoryTools.forTurn(words));
        return List.copyOf(tools);
    }

    public static List<ApiTool> snapshot() {
        List<ApiTool> out = new ArrayList<>();
        synchronized (YumoAiTools.class) {
            out.addAll(TOOLS.values());
        }
        if (planListener != null) {
            out.add(PLAN_TOOL);
        }
        return List.copyOf(out);
    }

    /** 按名字找工具；内置计划工具只在挂了监听器时找得到。 */
    public static ApiTool find(String name) {
        if (name == null) {
            return null;
        }
        if (PLAN_TOOL_NAME.equals(name)) {
            return planListener == null ? null : PLAN_TOOL;
        }
        synchronized (YumoAiTools.class) {
            return TOOLS.get(name);
        }
    }

    /** 挂 / 摘计划监听器；摘了之后内置工具也不见了。 */
    public static void setPlanListener(ApiPlanListener listener) {
        planListener = listener;
    }

    /** 现在挂着计划监听器吗。 */
    public static boolean planEnabled() {
        return planListener != null;
    }

    /** 挂 / 摘工具过程观察者；null 取消。 */
    public static void setToolObserver(ApiToolObserver observer) {
        toolObserver = observer;
    }

    public static ApiToolObserver toolObserver() {
        return toolObserver;
    }

    /**
     * 模组自己的观察者：聊天区那几行工具记录就靠它。
     *
     * <p>和玩家挂的 {@link #setToolObserver} 并存、各自收到同一份通知——玩家那份可能会被下游
     * 覆盖（worldbox 就自己挂了一个），界面记录不能跟着丢，所以单独留一路。</p>
     *
     * <p>由客户端初始化时挂上，默认一直开着；传 null 取消（只有单测会这么干）。</p>
     */
    public static void setBuiltinObserver(ApiToolObserver observer) {
        builtinObserver = observer;
    }

    public static ApiToolObserver builtinObserver() {
        return builtinObserver;
    }

    /**
     * 内置界面用的计划显示钩子：计划交出来时补一份给卡片显示。
     *
     * <p>和玩家的 {@link #setPlanListener} 并存，互不影响；传 null 取消。</p>
     */
    public static void setPlanCardListener(ApiPlanListener listener) {
        planCardListener = listener;
    }

    /**
     * 挂 / 摘「就这么干」的处理方：玩家在计划卡片上点确认时，把计划原样交过去。
     *
     * <p>传 null 取消；没挂处理方时点确认不会有任何执行。</p>
     */
    public static void setPlanConfirmHandler(Consumer<ApiPlan> handler) {
        planConfirmHandler = handler;
    }

    public static void setPlanCancelHandler(Consumer<ApiPlan> handler) {
        planCancelHandler = handler;
    }

    /** 把玩家已取消的计划交给客户端线程上的处理方。 */
    public static void notifyPlanCancelled(ApiPlan plan) {
        Consumer<ApiPlan> handler = planCancelHandler;
        if (handler == null) {
            return;
        }
        dispatch(() -> {
            try {
                handler.accept(plan);
            } catch (Throwable t) {
                LOGGER.warn("计划取消处理方抛异常", t);
            }
        });
    }

    /**
     * 把一份计划交给确认处理方。
     *
     * <p>在调用方线程上同步执行（界面点击时就是客户端线程），处理方抛异常会被记日志吞掉。</p>
     *
     * @return 处理方接受后返回 true；参考计划、处理方拒绝、缺失或出错时返回 false
     */
    public static boolean confirmPlan(ApiPlan plan) {
        Consumer<ApiPlan> handler = planConfirmHandler;
        if (handler == null || plan == null || !plan.confirmationProblem().isEmpty()) {
            return false;
        }
        try {
            handler.accept(plan);
            return plan.confirmationProblem().isEmpty();
        } catch (Throwable t) {
            LOGGER.warn("计划确认处理方抛异常", t);
            return false;
        }
    }

    // ------------------------------------------------------------------ 执行

    public static void setStrictToolResults(boolean enabled) {
        strictToolResults = enabled;
    }

    static boolean strictToolResults() {
        return strictToolResults;
    }

    /** 工具执行结果：给模型看的文本 + 成功与否。 */
    public static final class Outcome {
        public final boolean ok;
        public final String text;
        final ApiPlan confirmationPlan;
        final boolean blocked;

        public Outcome(boolean ok, String text) {
            this(ok, text, null);
        }

        private Outcome(boolean ok, String text, ApiPlan confirmationPlan) {
            this(ok, text, confirmationPlan, false);
        }

        private Outcome(boolean ok, String text, ApiPlan confirmationPlan, boolean blocked) {
            this.blocked = blocked;
            this.ok = ok;
            this.text = text == null ? "" : text;
            this.confirmationPlan = confirmationPlan;
        }
    }

    /**
     * 跑一个工具，最多等 {@code timeoutMs}。
     *
     * <p>超时参数单独传是为了能测：正式路径固定传 {@link #TOOL_TIMEOUT_MS}，
     * 单测传几十毫秒，不用真等 15 秒。</p>
     *
     * <p>第一次 {@code ok/fail} 生效，之后静默忽略；工具抛异常按
     * 「工具执行出错：异常类名」失败，不把堆栈交给模型。</p>
     */
    public static Outcome execute(ApiTool tool, String inputJson, long timeoutMs) {
        if (tool == null) {
            return new Outcome(false, "没有这个工具。");
        }
        String name = safeName(tool);
        notifyToolStart(name, humanLabelOf(tool));
        Outcome outcome = runTool(tool, inputJson, timeoutMs);
        notifyToolResult(name, outcome);
        return outcome;
    }

    /** 真正跑工具；观察者的前后通知放在 {@link #execute} 里，这里只算结果。 */
    private static Outcome runTool(ApiTool tool, String inputJson, long timeoutMs) {
        String input = inputJson == null ? "{}" : inputJson;
        CompletableFuture<Outcome> future = new CompletableFuture<>();
        ApiToolReply reply = new ApiToolReply() {
            @Override
            public void ok(String resultJson) {
                future.complete(toolSuccess(resultJson == null ? "{}" : resultJson));
            }

            @Override
            public void blocked(String reason) {
                future.complete(new Outcome(false, reason, null, true));
            }

            @Override
            public void fail(String humanMessage) {
                future.complete(new Outcome(false,
                        humanMessage == null || humanMessage.isBlank() ? "工具没办成，也没说原因。" : humanMessage));
            }
        };
        try {
            WORKERS.execute(() -> {
                try {
                    tool.execute(input, reply);
                } catch (Throwable t) {
                    LOGGER.warn("工具 {} 执行出错", safeName(tool), t);
                    future.complete(new Outcome(false, "工具执行出错：" + t.getClass().getSimpleName()));
                }
            });
            return future.get(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return new Outcome(false, "工具超时，没在规定时间内回话");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(false, "工具被打断了");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            return new Outcome(false, "工具执行出错：" + (cause == null ? "未知错误" : cause.getClass().getSimpleName()));
        } catch (RejectedExecutionException e) {
            return new Outcome(false, "工具执行出错：线程池忙");
        }
    }

    /** 只有注册工具的完整成功回执会触发宿主确认卡。 */
    private static Outcome toolSuccess(String text) {
        if (!hasConfirmationStatus(text)) {
            return new Outcome(true, text);
        }
        try {
            ApiPlan plan = ConfirmationReceipt.parse(text);
            return plan == null ? new Outcome(true, text) : new Outcome(true, "待玩家确认：" + plan.summary, plan);
        } catch (IllegalArgumentException e) {
            return new Outcome(false, e.getMessage());
        }
    }

    /** 先识别顶层状态，普通回执不加载确认卡的 JSON 校验器。 */
    private static boolean hasConfirmationStatus(String text) {
        if (!text.stripLeading().startsWith("{")) {
            return false;
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.beginObject();
            while (reader.hasNext()) {
                if ("status".equals(reader.nextName()) && reader.peek() == JsonToken.STRING) {
                    if (ConfirmationReceipt.STATUS.equals(reader.nextString())) {
                        return true;
                    }
                } else {
                    reader.skipValue();
                }
            }
        } catch (IOException | IllegalStateException e) {
            return false;
        }
        return false;
    }

    /**
     * 跑内置计划工具：解析模型给的 JSON，把 {@link ApiPlan} 交给监听器。
     *
     * <p>解析失败会把人话原因原样回去，模型可以改一版再交。</p>
     */
    public static Outcome submitPlan(String inputJson) {
        return publishPlan(() -> ApiPlan.parse(inputJson), () -> true);
    }

    static Outcome submitPreparedPlan(ApiPlan plan, BooleanSupplier isCurrent) {
        return publishPlan(() -> plan, isCurrent);
    }

    private static Outcome publishPlan(Supplier<ApiPlan> readPlan, BooleanSupplier isCurrent) {
        // 交计划也是一次工具调用：聊天区会留一行「⚙ 提交计划」，计划卡片旁边看得见痕迹。
        notifyToolStart(PLAN_TOOL_NAME, "提交计划");
        Outcome outcome = runSubmitPlan(readPlan, isCurrent);
        notifyToolResult(PLAN_TOOL_NAME, outcome);
        return outcome;
    }

    /** 解析并投递计划；观察者的前后通知放在 {@link #submitPlan} 里。 */
    private static Outcome runSubmitPlan(Supplier<ApiPlan> readPlan, BooleanSupplier isCurrent) {
        ApiPlanListener listener = planListener;
        if (listener == null) {
            return new Outcome(false, "现在没有配置计划接收方，先别交计划。");
        }
        ApiPlan plan;
        try {
            plan = readPlan.get();
        } catch (IllegalArgumentException e) {
            return new Outcome(false, e.getMessage());
        }
        if (plan.steps.size() > MAX_PLAN_STEPS) {
            return new Outcome(false, "计划最多写 " + MAX_PLAN_STEPS + " 步，请合并或删掉多余步骤。");
        }
        try {
            dispatch(() -> {
                if (!isCurrent.getAsBoolean()) {
                    return;
                }
                try {
                    listener.onPlan(plan);
                } catch (Throwable t) {
                    LOGGER.warn("计划监听器抛异常", t);
                }
                ApiPlanListener card = planCardListener;
                if (card != null) {
                    try {
                        card.onPlan(plan);
                    } catch (Throwable t) {
                        LOGGER.warn("计划卡片刷新失败", t);
                    }
                }
            });
        } catch (Throwable t) {
            LOGGER.warn("投递计划失败", t);
            return new Outcome(false, "计划收到但没交出去，出了点问题。");
        }
        return new Outcome(true, "计划已收到，本轮结束。");
    }

    // ------------------------------------------------------------------ 内置计划工具

    private static final class PlanTool implements ApiTool {

        private static final String SCHEMA = "{"
                + "\"type\":\"object\","
                + "\"properties\":{"
                + "\"summary\":{\"type\":\"string\",\"description\":\"一句话说清要干什么，用大白话\"},"
                + "\"steps\":{\"type\":\"array\",\"minItems\":1,\"maxItems\":" + MAX_PLAN_STEPS + ",\"items\":{"
                + "\"type\":\"object\","
                + "\"properties\":{"
                + "\"title\":{\"type\":\"string\",\"description\":\"这一步做什么，短语\"},"
                + "\"detail\":{\"type\":\"string\",\"description\":\"具体怎么做，一两句话\"}"
                + "},"
                + "\"required\":[\"title\",\"detail\"]"
                + "}},"
                + "\"risk\":{\"type\":\"string\",\"description\":\"一行风险提示，没有风险就写没什么特别的风险\"}"
                + "},"
                + "\"required\":[\"summary\",\"steps\",\"risk\"]"
                + "}";

        @Override
        public String name() {
            return PLAN_TOOL_NAME;
        }

        /** 人话规则写死在工具描述里：模型每次看到 submit_plan 都会看到这一段。 */
        private static final String SPOKEN_RULE = "写的时候必须像跟人说话，用玩家能看懂的人话，玩家会直接看到这份计划："
                + "每一步一句话，说清做什么、对谁做、会有什么结果；"
                + "绝对不许出现任何工具名、参数名、英文字段名（比如 send_mail、kind、declare_war），"
                + "也不许写代码式的括号和引号。计划会按顺序画成一条链，所以步骤之间要有先后关系。";

        @Override
        public String description() {
            return "提交一份给玩家看的计划。如果计划要执行游戏动作，且游戏提供专用工具，"
                    + "请先按游戏的指引准备动作并等工具返回成功，"
                    + "再按游戏指引提交计划。需要玩家确认时用卡片，动作准备好后无需在聊天里另问。"
                    + "填好 summary、1~" + MAX_PLAN_STEPS + " 个 steps 和 risk。单一动作只写一步。"
                    + "成功提交会结束本轮，不会继续调用工具。"
                    + SPOKEN_RULE;
        }

        @Override
        public String inputSchemaJson() {
            return SCHEMA;
        }

        @Override
        public void execute(String inputJson, ApiToolReply reply) {
            Outcome out = submitPlan(inputJson);
            if (out.ok) {
                reply.ok(out.text);
            } else {
                reply.fail(out.text);
            }
        }
    }

    // ------------------------------------------------------------------ 小工具

    private static String safeName(ApiTool tool) {
        try {
            return tool.name();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 工具给玩家看的一句话；工具没写或写坏了就用「正在调用 工具名」。 */
    private static String humanLabelOf(ApiTool tool) {
        String label = null;
        try {
            label = tool.humanLabel();
        } catch (Throwable t) {
            LOGGER.warn("工具 {} 的 humanLabel 出错", safeName(tool), t);
        }
        if (label == null || label.isBlank()) {
            label = "正在调用 " + safeName(tool);
        }
        return label.trim();
    }

    /** 通知观察者「要开始跑了」；没观察者时直接返回，执行路径和以前一模一样。 */
    private static void notifyToolStart(String name, String humanLabel) {
        ApiToolObserver external = toolObserver;
        ApiToolObserver builtin = builtinObserver;
        if (external == null && builtin == null) {
            return;
        }
        String toolName = name == null ? "" : name;
        String label = humanLabel == null || humanLabel.isBlank() ? "正在调用 " + toolName : humanLabel.trim();
        dispatch(() -> {
            if (external != null) {
                try {
                    external.onToolStart(toolName, label);
                } catch (Throwable t) {
                    LOGGER.warn("工具观察者 onToolStart 抛异常", t);
                }
            }
            if (builtin != null) {
                try {
                    builtin.onToolStart(toolName, label);
                } catch (Throwable t) {
                    LOGGER.warn("内置工具观察者 onToolStart 抛异常", t);
                }
            }
        });
    }

    /** 通知观察者「跑完了」；brief 压成一行并截到 60 字以内。 */
    private static void notifyToolResult(String name, Outcome outcome) {
        ApiToolObserver external = toolObserver;
        ApiToolObserver builtin = builtinObserver;
        if (external == null && builtin == null) {
            return;
        }
        String toolName = name == null ? "" : name;
        Outcome out = outcome == null ? new Outcome(false, "") : outcome;
        String brief = brief(out);
        dispatch(() -> {
            if (external != null) {
                try {
                    external.onToolResult(toolName, out.ok, brief);
                } catch (Throwable t) {
                    LOGGER.warn("工具观察者 onToolResult 抛异常", t);
                }
            }
            if (builtin != null) {
                try {
                    builtin.onToolResult(toolName, out.ok, brief);
                } catch (Throwable t) {
                    LOGGER.warn("内置工具观察者 onToolResult 抛异常", t);
                }
            }
        });
    }

    /** 观察者看到的结果摘要：一行、最多 60 字、别把 JSON 原文整段糊上去。 */
    static String brief(Outcome outcome) {
        String text = outcome == null || outcome.text == null ? "" : outcome.text;
        String one = text.replace('\n', ' ').replace('\r', ' ').trim();
        if (one.isEmpty()) {
            one = outcome != null && outcome.ok ? "办好了" : "没办成";
        }
        return one.length() <= OBSERVER_BRIEF_MAX ? one : one.substring(0, OBSERVER_BRIEF_MAX - 1) + "…";
    }

    /** 切回客户端线程；没有客户端（单测 / 服务端）就直接跑。 */
    private static void dispatch(Runnable r) {
        Minecraft mc;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable t) {
            // 单测 / 服务端根本没有客户端类，直接在当前线程跑，别把回调丢了。
            r.run();
            return;
        }
        if (mc == null) {
            r.run();
            return;
        }
        mc.execute(r);
    }
}
