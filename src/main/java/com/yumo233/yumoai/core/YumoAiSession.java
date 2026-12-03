package com.yumo233.yumoai.core;

import java.util.concurrent.atomic.AtomicLong;

import com.yumo233.yumoai.ContextProvider;
import com.yumo233.yumoai.YumoAiMod;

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

    /** 没设置系统提示词时的默认值：中文、简短、不吐 Markdown。 */
    public static final String DEFAULT_SYSTEM_PROMPT =
            "你是一个游戏内的聊天助手。请始终使用简体中文回答，回答尽量简短直接，不要使用 Markdown 语法。";

    private static final YumoAiHistory HISTORY = new YumoAiHistory();

    /** 由 {@code YumoAi.setSystemPrompt} 覆盖；null 表示用默认值。 */
    private static volatile String systemPromptOverride;

    private static volatile ContextProvider contextProvider;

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
     * 组装这次请求实际要用的系统提示词：默认/自定义提示词 + 上下文钩子的返回值。
     *
     * <p>在请求线程上调用（不是客户端线程），钩子也在这个线程执行。</p>
     *
     * @param userMessage 这一轮玩家发的话，原样转给 {@link ContextProvider#contextFor(String)}
     * @return 拼好的系统提示词，永不为 null
     */
    public static String resolveSystemPrompt(String userMessage) {
        String base = baseSystemPrompt();
        ContextProvider provider = contextProvider;
        if (provider == null) {
            return base;
        }
        String extra;
        try {
            extra = provider.contextFor(userMessage);
        } catch (Throwable t) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 上下文钩子抛异常，这次忽略：{}", t.toString());
            return base;
        }
        if (extra == null || extra.isBlank()) {
            return base;
        }
        return base + "\n\n" + extra.trim();
    }
}