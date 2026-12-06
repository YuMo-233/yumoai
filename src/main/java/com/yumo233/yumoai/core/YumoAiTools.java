package com.yumo233.yumoai.core;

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

import com.yumo233.yumoai.plan.AiPlan;
import com.yumo233.yumoai.plan.PlanListener;
import com.yumo233.yumoai.tool.AiTool;
import com.yumo233.yumoai.tool.ToolReply;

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
 * {@code submit_plan} 不放在注册表里：只有挂了 {@link PlanListener} 时才会出现在快照末尾。</p>
 */
public final class YumoAiTools {

    private static final Logger LOGGER = LoggerFactory.getLogger("yumoai-ai");

    /** 一次工具调用最多等多久。 */
    public static final long TOOL_TIMEOUT_MS = 15_000L;

    /** 一轮对话里最多做几次工具往返；第 5 次还要调就报错停下。 */
    public static final int MAX_TOOL_ROUNDS = 4;

    /** 内置计划工具的名字。这个名字被保留，玩法模组不能注册同名的工具。 */
    public static final String PLAN_TOOL_NAME = "submit_plan";

    /** 工具名 → 工具；按注册顺序。所有读写都在 {@code this} 上同步。 */
    private static final Map<String, AiTool> TOOLS = new LinkedHashMap<>();

    private static volatile PlanListener planListener;

    /** 内置计划工具，无状态，只有挂了监听器时才进快照。 */
    private static final AiTool PLAN_TOOL = new PlanTool();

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
    public static synchronized void register(AiTool tool) {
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
    public static List<AiTool> snapshot() {
        List<AiTool> out = new ArrayList<>();
        synchronized (YumoAiTools.class) {
            out.addAll(TOOLS.values());
        }
        if (planListener != null) {
            out.add(PLAN_TOOL);
        }
        return List.copyOf(out);
    }

    /** 按名字找工具；内置计划工具只在挂了监听器时找得到。 */
    public static AiTool find(String name) {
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
    public static void setPlanListener(PlanListener listener) {
        planListener = listener;
    }

    /** 现在挂着计划监听器吗。 */
    public static boolean planEnabled() {
        return planListener != null;
    }

    // ------------------------------------------------------------------ 执行

    /** 工具执行结果：给模型看的文本 + 成功与否。 */
    public static final class Outcome {
        public final boolean ok;
        public final String text;

        public Outcome(boolean ok, String text) {
            this.ok = ok;
            this.text = text == null ? "" : text;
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
    public static Outcome execute(AiTool tool, String inputJson, long timeoutMs) {
        if (tool == null) {
            return new Outcome(false, "没有这个工具。");
        }
        String input = inputJson == null ? "{}" : inputJson;
        CompletableFuture<Outcome> future = new CompletableFuture<>();
        ToolReply reply = new ToolReply() {
            @Override
            public void ok(String resultJson) {
                future.complete(new Outcome(true, resultJson == null ? "{}" : resultJson));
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

    /**
     * 跑内置计划工具：解析模型给的 JSON，把 {@link AiPlan} 交给监听器。
     *
     * <p>解析失败会把人话原因原样回去，模型可以改一版再交。</p>
     */
    public static Outcome submitPlan(String inputJson) {
        PlanListener listener = planListener;
        if (listener == null) {
            return new Outcome(false, "现在没有配置计划接收方，先别交计划。");
        }
        AiPlan plan;
        try {
            plan = AiPlan.parse(inputJson);
        } catch (IllegalArgumentException e) {
            return new Outcome(false, e.getMessage());
        }
        try {
            dispatch(() -> {
                try {
                    listener.onPlan(plan);
                } catch (Throwable t) {
                    LOGGER.warn("计划监听器抛异常", t);
                }
            });
        } catch (Throwable t) {
            LOGGER.warn("投递计划失败", t);
            return new Outcome(false, "计划收到但没交出去，出了点问题。");
        }
        return new Outcome(true, "计划已收到，本轮结束。");
    }

    // ------------------------------------------------------------------ 内置计划工具

    private static final class PlanTool implements AiTool {

        private static final String SCHEMA = "{"
                + "\"type\":\"object\","
                + "\"properties\":{"
                + "\"summary\":{\"type\":\"string\",\"description\":\"一句话说清要干什么，用大白话\"},"
                + "\"steps\":{\"type\":\"array\",\"minItems\":3,\"maxItems\":6,\"items\":{"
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

        @Override
        public String description() {
            return "把一份干活计划交给游戏。玩家让你做一件多步骤的事时，先想清楚再调这个工具，"
                    + "不要直接动手；把 summary、3~6 个 steps、risk 填好。交完这一轮就结束。";
        }

        @Override
        public String inputSchemaJson() {
            return SCHEMA;
        }

        @Override
        public void execute(String inputJson, ToolReply reply) {
            Outcome out = submitPlan(inputJson);
            if (out.ok) {
                reply.ok(out.text);
            } else {
                reply.fail(out.text);
            }
        }
    }

    // ------------------------------------------------------------------ 小工具

    private static String safeName(AiTool tool) {
        try {
            return tool.name();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 切回客户端线程；没有客户端（单测 / 服务端）就直接跑。 */
    private static void dispatch(Runnable r) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            r.run();
            return;
        }
        mc.execute(r);
    }
}
