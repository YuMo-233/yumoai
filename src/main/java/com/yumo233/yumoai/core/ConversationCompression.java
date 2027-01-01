package com.yumo233.yumoai.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.BooleanSupplier;

import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageParam;
import com.yumo233.yumoai.PhotoAttachment;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.memory.ChatMemory;

/** 在请求线程里提取早期对话，把模型看到的消息限制在上下文预算内。 */
final class ConversationCompression {
    static final int RECENT_TURNS = 10;
    static final int SUMMARY_CHARS = 2_000;
    private static final int PRIORITY_TURNS = 2;
    private static final int EARLY_TURNS = 32;
    private static final int MEMORY_RESERVE = 900;
    private static final int IMAGE_TOKENS = 1_024;
    private static final int MESSAGE_TOKENS = 8;
    private static final int RESULT_BLOCK_TOKENS = 96;
    private static final int WEIGHT_PER_TOKEN = 6;
    private static final String MEMORY_HEADER = "\n\n## 长期记忆和较早对话\n";
    private static final String RESULT_TRUNCATED = "…（结果太长，截断了）";

    private ConversationCompression() {
    }

    record Context(List<YumoAiHistory.Turn> recent, String memory) {
    }

    /** 失败重试或并行请求不会重复推进同一份历史；切换存档由保存方核验 epoch。 */
    static synchronized Context prepare(YumoAiHistory history, long epoch, BooleanSupplier current) {
        YumoAiHistory.Window window = history.window(epoch, RECENT_TURNS, EARLY_TURNS);
        if (!current.getAsBoolean()) {
            return new Context(List.of(), "");
        }
        if (!window.early().isEmpty() && ChatMemory.worldAvailable()) {
            try {
                String previous = ChatMemory.summary();
                String updated = summarize(previous, window.early());
                if (current.getAsBoolean()) {
                    if (!updated.equals(previous)) {
                        ChatMemory.summary(epoch, updated);
                    }
                    history.markSummarized(epoch, window);
                }
            } catch (IllegalArgumentException | IllegalStateException e) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] 对话摘要暂未保存：{}", e.toString());
            }
        }
        String memory = current.getAsBoolean() ? ChatMemory.context() : "";
        var filter = YumoAiTools.historyFilter();
        if (filter == null) return new Context(window.recent(), memory);
        var recent = window.recent().stream().map(turn -> new YumoAiHistory.Turn(
                turn.entries().stream().map(e -> new YumoAiHistory.Entry(e.user,
                        filter.apply(e.modelText()))).toList())).toList();
        return new Context(recent, filter.apply(memory));
    }

    static String summarize(String previous, List<YumoAiHistory.Turn> early) {
        StringBuilder summary = new StringBuilder(previous == null ? "" : previous);
        for (YumoAiHistory.Turn turn : early) {
            if (!turn.completed()) {
                continue;
            }
            if (!summary.isEmpty()) {
                summary.append('\n');
            }
            summary.append("玩家：").append(excerpt(turn.user().modelText(), 140));
            if (turn.entries().size() > 1) {
                summary.append("｜回复：").append(excerpt(turn.entries().getLast().text, 220));
            }
        }
        int start = summary.length() - SUMMARY_CHARS;
        if (start <= 0) {
            return summary.toString();
        }
        int newline = summary.indexOf("\n", start);
        // 优先按整条淘汰；较早版本的单行摘要也能保留尾部。
        if (newline >= 0) {
            start = newline + 1;
        } else if (Character.isLowSurrogate(summary.charAt(start))) {
            start++;
        }
        return summary.substring(start);
    }

    private static String excerpt(String text, int maxChars) {
        int end = Math.min(text.length(), maxChars);
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        String snippet = text.substring(0, end).replaceAll("(?U)\\s+", " ").trim();
        return end < text.length() ? snippet + "…" : snippet;
    }

    /** 保留固定提示词的前缀，动态记忆跟在后面，超限时整行退让。 */
    static String withMemory(String system, String memory, long budget) {
        if (memory == null || memory.isBlank()) {
            return system;
        }
        int end = prefixEnd(memory, budget - textTokens(MEMORY_HEADER));
        if (end < memory.length()) {
            int newline = memory.lastIndexOf('\n', end - 1);
            if (newline >= 0) {
                end = newline;
            }
        }
        String excerpt = memory.substring(0, end);
        return excerpt.isBlank() ? system : system + MEMORY_HEADER + excerpt;
    }

    static String capToolResult(String text, long budget) {
        String capped = RequestAssembler.capResult(text);
        int end = prefixEnd(capped, budget);
        if (end == capped.length()) {
            return capped;
        }
        if (budget < textTokens(RESULT_TRUNCATED)) {
            return capped.substring(0, end);
        }
        return capped.substring(0, prefixEnd(capped, budget - textTokens(RESULT_TRUNCATED))) + RESULT_TRUNCATED;
    }

    private static int prefixEnd(String text, long budget) {
        long used = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            used += tokenWeight(cp);
            if (used > budget * WEIGHT_PER_TOKEN) {
                return i;
            }
            i += Character.charCount(cp);
        }
        return text.length();
    }

    /** 本地估算：ASCII 字母约三个一 token，标点约两个，常见中文约一字一 token。 */
    static long textTokens(String text) {
        long weight = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            weight += tokenWeight(cp);
            i += Character.charCount(cp);
        }
        return (weight + WEIGHT_PER_TOKEN - 1) / WEIGHT_PER_TOKEN;
    }

    private static int tokenWeight(int cp) {
        if (cp < 128) {
            return Character.isLetterOrDigit(cp) || Character.isWhitespace(cp) ? 2 : 3;
        }
        return cp <= 0xffff ? WEIGHT_PER_TOKEN : 2 * WEIGHT_PER_TOKEN;
    }

    private static long messageTokens(MessageParam message) {
        List<ContentBlockParam> blocks = message.content().contentBlockParams().orElse(List.of());
        if (blocks.isEmpty()) {
            return MESSAGE_TOKENS + textTokens(message.toString());
        }
        long tokens = MESSAGE_TOKENS;
        for (ContentBlockParam block : blocks) {
            tokens += block.isImage() ? IMAGE_TOKENS : textTokens(block.toString());
        }
        return tokens;
    }

    private record Group(List<MessageParam> messages, long tokens) {
        Group(List<MessageParam> messages) {
            this(messages, messages.stream().mapToLong(ConversationCompression::messageTokens).sum());
        }
    }

    /** 照片和当轮用户消息始终保留；工具请求与全部对应结果作为同一组。 */
    static final class RequestWindow {
        private final Deque<Group> recent = new ArrayDeque<>();
        private final Deque<Group> exchanges = new ArrayDeque<>();
        private final MessageParam current;
        private final long currentTokens;
        private final long budget;
        private long historyTokens;
        private long toolTokens;

        RequestWindow(List<YumoAiHistory.Turn> turns, MessageParam current, int photoCount, long fixedTokens) {
            this.current = current;
            this.currentTokens = messageTokens(current);
            int reservedPhotos = Math.min(photoCount, PhotoAttachment.MAX_PER_MESSAGE);
            this.budget = YumoAiClient.HISTORY_BUDGET + (long) reservedPhotos * IMAGE_TOKENS - fixedTokens;
            for (YumoAiHistory.Turn turn : turns) {
                Group group = new Group(turn.toParams());
                recent.addLast(group);
                historyTokens += group.tokens();
            }
        }

        void addExchange(MessageParam toolUse, MessageParam toolResult) {
            Group group = new Group(List.of(toolUse, toolResult));
            exchanges.addLast(group);
            toolTokens += group.tokens();
        }

        /** 保证当前消息和最新工具往返有空间，缺空间时随请求裁掉旧的完整组。 */
        long fit(String memory, long systemTokens) {
            long messageBudget = budget - systemTokens;
            while (currentTokens + toolTokens > messageBudget && exchanges.size() > 1) {
                toolTokens -= exchanges.removeFirst().tokens();
            }
            long available = messageBudget - currentTokens - toolTokens;
            if (available < 0) {
                return -1;
            }
            long memoryReserve = memory == null || memory.isBlank() ? 0
                    : Math.min(MEMORY_RESERVE, textTokens(MEMORY_HEADER) + textTokens(memory));
            while (historyTokens + memoryReserve > available && recent.size() > PRIORITY_TURNS) {
                historyTokens -= recent.removeFirst().tokens();
            }
            while (historyTokens > available && !recent.isEmpty()) {
                historyTokens -= recent.removeFirst().tokens();
            }
            return available - historyTokens;
        }

        long toolResultBudget(MessageParam toolUse, long systemTokens, int calls) {
            long resultBudget = budget - systemTokens - currentTokens - messageTokens(toolUse) - MESSAGE_TOKENS;
            return Math.max(0, resultBudget / calls - RESULT_BLOCK_TOKENS);
        }

        List<MessageParam> messages() {
            List<MessageParam> messages = new ArrayList<>();
            recent.forEach(group -> messages.addAll(group.messages()));
            messages.add(current);
            exchanges.forEach(group -> messages.addAll(group.messages()));
            return messages;
        }
    }
}
