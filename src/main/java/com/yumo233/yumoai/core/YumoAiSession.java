package com.yumo233.yumoai.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import com.yumo233.yumoai.ChatTurn;
import com.yumo233.yumoai.ContextProvider;
import com.yumo233.yumoai.ContextSource;
import com.yumo233.yumoai.PhotoAim;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 当前这一局对话的共享状态：历史、系统提示词、上下文来源。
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

    /** 老接口 {@link ContextProvider} 的最近一次设置值，只给兼容 getter 用。 */
    private static volatile ContextProvider contextProvider;

    /** 老接口 {@code setContextProvider(Supplier)} 的最近一次设置值，只给兼容 getter 用。 */
    private static volatile Supplier<String> worldContextProvider;

    /** 老接口转成的来源 id：同名再设 = 覆盖，等价于原来的「后设置覆盖先设置」。 */
    public static final String DEFAULT_SOURCE_ID = "default";

    /** 注册顺序就是合并顺序；同 id 覆盖时保留原位（{@link LinkedHashMap#put} 的行为）。 */
    private static final Map<String, ContextSource> SOURCES = new LinkedHashMap<>();

    /** 上下文来源表的锁：注册/注销在客户端线程，取文本在请求线程。 */
    private static final Object SOURCES_LOCK = new Object();

    /** 交计划时的写法规则（有计划接收方时拼在基础提示后面）。 */
    private static final String PLAN_SPOKEN_RULE =
            "## 交计划时怎么写\n"
                    + "需要玩家确认动作时，用游戏提供的确认卡。动作已经准备好就直接出卡，无需在聊天里另问。\n"
                    + "计划会原样显示给玩家看，所以每一句都要是人话：每一步一句话，"
                    + "说清做什么、对谁做、会有什么结果，步骤之间要有先后顺序。\n"
                    + "不要写工具名、参数名、英文字段名，也不要写代码式的括号和引号；"
                    + "比如不要写「使用 send_mail 工具给 #2 号国发送 kind 为 declare_war 的信件」，"
                    + "要写「向赤岩王国发出宣战书」。";

    /** 世界状态段的标题行，玩法模组和玩家都能一眼看出这段不是历史。 */
    public static final String WORLD_CONTEXT_HEADER = "## 当前世界状态（每轮刷新，不是历史）";

    /** 拍照轮的小节标题；普通对话轮一个字都不出现。 */
    public static final String PHOTO_TURN_HEADER = "本轮是拍照轮，玩家刚拍了一张截图";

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

    /**
     * 注册一个上下文来源；同一个 id 再注册会覆盖前一个（保持原来的合并位置）。
     *
     * @throws IllegalArgumentException id 为 {@code null} 或空白
     */
    public static void registerContextSource(ContextSource source) {
        if (source == null) {
            throw new IllegalArgumentException("上下文来源不能是 null");
        }
        String id = source.id();
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("上下文来源的 id 不能为空");
        }
        String key = id.trim();
        synchronized (SOURCES_LOCK) {
            SOURCES.put(key, source);
        }
    }

    /** 注销一个来源；没有这个 id 就什么都不做。 */
    public static void unregisterContextSource(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        String key = id.trim();
        synchronized (SOURCES_LOCK) {
            ContextSource removed = SOURCES.remove(key);
            if (removed != null && DEFAULT_SOURCE_ID.equals(key)) {
                contextProvider = null;
                worldContextProvider = null;
            }
        }
    }

    /** 清掉所有上下文来源（含老接口注册的 default）。 */
    public static void clearContextSources() {
        synchronized (SOURCES_LOCK) {
            SOURCES.clear();
            contextProvider = null;
            worldContextProvider = null;
        }
    }

    /** 当前注册表的一份只读快照，按注册顺序；拍照取坐标时用。 */
    public static List<ContextSource> contextSources() {
        synchronized (SOURCES_LOCK) {
            return new ArrayList<>(SOURCES.values());
        }
    }

    /**
     * 按下快门那一刻问一遍来源：谁先给出坐标就用谁的。
     *
     * <p>yumoai 自己不做任何地形射线 —— 它不知道玩法模组怎么算地面；来源
     * （例如沙盘）在自己的 {@link ContextSource#aimForPhoto()} 里算好交出来。
     * 来源抛异常按「这轮不贡献」处理，不影响别的来源。</p>
     *
     * @return 第一个非 {@code null} 的坐标；没人给就是 {@code null}（调用方自己兜底）
     */
    public static PhotoAim aimFromSources() {
        for (ContextSource source : contextSources()) {
            try {
                PhotoAim aim = source.aimForPhoto();
                if (aim != null) {
                    return aim;
                }
            } catch (Throwable t) {
                LOGGER.warn("[yumoai-ai] 上下文来源 {} 取景坐标时抛异常，这次忽略：{}",
                        sourceIdOf(source), t.toString());
            }
        }
        return null;
    }

    /**
     * 老接口：等价于注册 id 为 {@value #DEFAULT_SOURCE_ID} 的来源，文本原样拼在末尾、不带标题。
     *
     * @deprecated 用 {@link #registerContextSource(ContextSource)}，多个模组才不会互相覆盖。
     */
    @Deprecated
    public static void setContextProvider(ContextProvider provider) {
        contextProvider = provider;
        if (provider == null) {
            unregisterContextSource(DEFAULT_SOURCE_ID);
            return;
        }
        registerContextSource(new ContextSource() {
            @Override
            public String id() {
                return DEFAULT_SOURCE_ID;
            }

            @Override
            public String textFor(ChatTurn turn) {
                return provider.contextFor(turn.userMessage());
            }
        });
    }

    /** 老接口最近设置的那个 {@link ContextProvider}；不是它占着 default 就是 null。 */
    @Deprecated
    public static ContextProvider contextProvider() {
        return contextProvider;
    }

    /**
     * 老接口：等价于注册 id 为 {@value #DEFAULT_SOURCE_ID} 的来源，返回值带世界状态标题、忽略轮次类型。
     *
     * <p>全局只有一个 default 来源，后设置的覆盖先设置的；传 {@code null} 取消。</p>
     *
     * @deprecated 用 {@link #registerContextSource(ContextSource)}。
     */
    @Deprecated
    public static void setContextProvider(Supplier<String> provider) {
        worldContextProvider = provider;
        if (provider == null) {
            unregisterContextSource(DEFAULT_SOURCE_ID);
            return;
        }
        registerContextSource(new ContextSource() {
            @Override
            public String id() {
                return DEFAULT_SOURCE_ID;
            }

            @Override
            public String textFor(ChatTurn turn) {
                String text = provider.get();
                if (text == null || text.isBlank()) {
                    return null;
                }
                return WORLD_CONTEXT_HEADER + "\n" + text.trim();
            }
        });
    }

    /** 老接口最近设置的那个世界状态 {@link Supplier}；不是它占着 default 就是 null。 */
    @Deprecated
    public static Supplier<String> worldContextProvider() {
        return worldContextProvider;
    }

    /** 普通对话轮：{@link #resolveSystemPrompt(ChatTurn)} 的简写。 */
    public static String resolveSystemPrompt(String userMessage) {
        return resolveSystemPrompt(ChatTurn.chat(userMessage));
    }

    /**
     * 组装这次请求实际要用的系统提示词：基础提示词 + 计划规则 + 本轮类型说明 + 各来源文本。
     *
     * <p>在请求线程上调用（不是客户端线程），来源的 {@link ContextSource#textFor(ChatTurn)}
     * 也都在这个线程执行。什么都没有时返回的就是 {@link #baseSystemPrompt()} 本身。</p>
     *
     * @param turn 这一轮的类型（普通对话 / 拍照轮）和玩家说的话
     * @return 拼好的系统提示词，永不为 null
     */
    public static String resolveSystemPrompt(ChatTurn turn) {
        return resolveSystemPrompt(turn, 1);
    }

    static String resolveSystemPrompt(ChatTurn turn, int photoCount) {
        ChatTurn t = turn == null ? ChatTurn.chat("") : turn;
        String base = baseSystemPrompt();
        String plan = planRuleText();
        String photo = photoTurnText(t, photoCount);
        List<String> extras = sourceTexts(t);
        if (plan == null && photo == null && extras.isEmpty()) {
            return base;
        }
        StringBuilder sb = new StringBuilder(base.length() + 400);
        sb.append(base);
        if (plan != null) {
            sb.append("\n\n").append(plan);
        }
        if (photo != null) {
            sb.append("\n\n").append(photo);
        }
        for (String extra : extras) {
            sb.append("\n\n").append(extra);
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

    /** 拍照轮的小节；普通对话轮返回 null（这一句不能漏进普通对话）。 */
    private static String photoTurnText(ChatTurn turn, int photoCount) {
        if (!turn.isPhoto()) {
            return null;
        }
        if (photoCount > 1) {
            return "本轮玩家发送了 " + photoCount + " 张截图，图片按发送顺序排列。";
        }
        PhotoAim aim = turn.aim();
        if (aim == null || !aim.hasPoint()) {
            return PHOTO_TURN_HEADER + "，没打到地面";
        }
        return PHOTO_TURN_HEADER + "，取景是" + aim.text();
    }

    /** 按注册顺序问一遍所有来源；抛异常/空白都当这轮没说话，不影响别人。 */
    private static List<String> sourceTexts(ChatTurn turn) {
        List<ContextSource> snapshot;
        synchronized (SOURCES_LOCK) {
            snapshot = new ArrayList<>(SOURCES.values());
        }
        List<String> texts = new ArrayList<>(snapshot.size());
        for (ContextSource source : snapshot) {
            String text;
            try {
                text = source.textFor(turn);
            } catch (Throwable t) {
                LOGGER.warn("[yumoai-ai] 上下文来源 {} 抛异常，这次忽略：{}", sourceIdOf(source), t.toString());
                continue;
            }
            if (text == null || text.isBlank()) {
                continue;
            }
            texts.add(text.trim());
        }
        return texts;
    }

    /** 日志里用的 id；连 id() 都抛异常也不能把整轮带崩。 */
    private static String sourceIdOf(ContextSource source) {
        try {
            String id = source.id();
            return id == null ? "?" : id;
        } catch (Throwable t) {
            return "?";
        }
    }
}
