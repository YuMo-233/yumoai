package com.yumo233.yumoai.core;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import com.yumo233.yumoai.ContextProvider;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 当前这一局对话的共享状态：历史、系统提示词、上下文钩子。
 *
 * <p>整个模组只有一份会话（v1 的约定），默认界面和附属模组的
 * {@code YumoAi.chat(...)} 用的是同一份历史，所以「玩家在面板里聊的」
 * 和「模组程序化发的」是连续的同一段对话。</p>
 *
 * <p>退出世界 / 重开一局时 {@link #clear()}，关游戏自然就没了，不落盘。</p>
 */
public final class YumoAiSession {

    /** 走 slf4j，不经过 {@code YumoAiMod}，这样纯 Java 单测也能加载这个类。 */
    private static final Logger LOGGER = LoggerFactory.getLogger("yumoai-ai");


    /** 没设置系统提示词时的默认值：中文、简短、不吐 Markdown。 */
    public static final String DEFAULT_SYSTEM_PROMPT =
            "你是一个游戏内的聊天助手。请始终使用简体中文回答，回答尽量简短直接，不要使用 Markdown 语法。";

    private static final YumoAiHistory HISTORY = new YumoAiHistory();

    /** 由 {@code YumoAi.setSystemPrompt} 覆盖；null 表示用默认值。 */
    private static volatile String systemPromptOverride;

    private static volatile ContextProvider contextProvider;

    /**
     * 世界状态钩子：每轮请求前取一次，作为独立段落拼在系统提示词后面。
     *
     * <p>和 {@link #contextProvider} 分开存：老钩子的行为（直接拼在末尾、无标题）
     * 一个字都不改，新钩子单独成段、带固定标题。</p>
     */
    private static volatile Supplier<String> worldContextProvider;

    /** 交计划时的写法规则（有计划接收方时拼在基础提示后面）。 */
    private static final String PLAN_SPOKEN_RULE =
            "## 交计划时怎么写\n"
                    + "计划会原样显示给玩家看，所以每一句都要是人话：每一步一句话，"
                    + "说清做什么、对谁做、会有什么结果，步骤之间要有先后顺序。\n"
                    + "不要写工具名、参数名、英文字段名，也不要写代码式的括号和引号；"
                    + "比如不要写「使用 send_mail 工具给 #2 号国发送 kind 为 declare_war 的信件」，"
                    + "要写「向赤岩王国发出宣战书」。";

    /** 世界状态段的标题行，玩法模组和玩家都能一眼看出这段不是历史。 */
    public static final String WORLD_CONTEXT_HEADER = "## 当前世界状态（每轮刷新，不是历史）";

    /**
     * 会话代数。每次 {@link #clear()} 自增，用来把「清空之前发出的请求」
     * 的回调挡在门外——否则清空后过几秒又冒出一条上一局的回复。
     */
    private static final AtomicLong GENERATION = new AtomicLong();

    private YumoAiSession() {
    }

    public static YumoAiHistory history() {
        return HISTORY;
    }

    public static long generation() {
        return GENERATION.get();
    }

    /** 清空会话：历史清空 + 代数自增，上一局的迟到回调会被丢掉。 */
    public static void clear() {
        GENERATION.incrementAndGet();
        HISTORY.clear();
    }

    /** 设置系统提示词；传 null 或空白就恢复默认。 */
    public static void setSystemPrompt(String prompt) {
        systemPromptOverride = (prompt == null || prompt.isBlank()) ? null : prompt;
    }

    public static String baseSystemPrompt() {
        String p = systemPromptOverride;
        return (p == null || p.isBlank()) ? DEFAULT_SYSTEM_PROMPT : p;
    }

    /** 全局只有一个上下文钩子，后设置的覆盖先设置的；null 取消。 */
    public static void setContextProvider(ContextProvider provider) {
        contextProvider = provider;
    }

    public static ContextProvider contextProvider() {
        return contextProvider;
    }

    /**
     * 世界状态钩子：每轮请求前在请求线程上调用一次，返回值单独成段拼进系统提示词。
     *
     * <p>全局只有一个，后设置的覆盖先设置的；传 {@code null} 取消。
     * 抛异常或返回空文本时这一段直接跳过，对话照常发。</p>
     */
    public static void setContextProvider(Supplier<String> provider) {
        worldContextProvider = provider;
    }

    public static Supplier<String> worldContextProvider() {
        return worldContextProvider;
    }

    /**
     * 组装这次请求实际要用的系统提示词：默认/自定义提示词 + 世界状态段 + 上下文钩子的返回值。
     *
     * <p>在请求线程上调用（不是客户端线程），两个钩子也都在这个线程执行。
     * 什么都没挂时返回的就是 {@link #baseSystemPrompt()} 本身，和 1.1.1 逐位相同。</p>
     *
     * @param userMessage 这一轮玩家发的话，原样转给 {@link ContextProvider#contextFor(String)}
     * @return 拼好的系统提示词，永不为 null
     */
    public static String resolveSystemPrompt(String userMessage) {
        String base = baseSystemPrompt();
        String plan = planRuleText();
        String world = worldContextText();
        String legacy = legacyContextText(userMessage);
        if (world == null && legacy == null && plan == null) {
            return base;
        }
        StringBuilder sb = new StringBuilder(base.length() + 400);
        sb.append(base);
        if (plan != null) {
            sb.append("\n\n").append(plan);
        }
        if (world != null) {
            sb.append("\n\n").append(WORLD_CONTEXT_HEADER).append('\n').append(world);
        }
        if (legacy != null) {
            sb.append("\n\n").append(legacy);
        }
        return sb.toString();
    }

    /**
     * 交计划时的写法规则：只有真的有计划接收方（面板 / 玩法模组）时才拼进系统提示。
     *
     * <p>玩家会直接看到计划卡和详情面板，所以这里把「用人话写」写死 ——
     * 工具描述里也有一份，两条路都拦一遍，模型少照抄工具名。</p>
     */
    private static String planRuleText() {
        return YumoAiTools.planEnabled() ? PLAN_SPOKEN_RULE : null;
    }

    /** 取世界状态文本；没挂、抛异常、空白都当没有。 */
    private static String worldContextText() {
        Supplier<String> provider = worldContextProvider;
        if (provider == null) {
            return null;
        }
        String text;
        try {
            text = provider.get();
        } catch (Throwable t) {
            LOGGER.warn("[yumoai-ai] 世界上下文钩子抛异常，这次忽略：{}", t.toString());
            return null;
        }
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.trim();
    }

    /** 老钩子（{@link ContextProvider}）的返回值；没挂、抛异常、空白都当没有。 */
    private static String legacyContextText(String userMessage) {
        ContextProvider provider = contextProvider;
        if (provider == null) {
            return null;
        }
        String extra;
        try {
            extra = provider.contextFor(userMessage);
        } catch (Throwable t) {
            LOGGER.warn("[yumoai-ai] 上下文钩子抛异常，这次忽略：{}", t.toString());
            return null;
        }
        if (extra == null || extra.isBlank()) {
            return null;
        }
        return extra.trim();
    }
}