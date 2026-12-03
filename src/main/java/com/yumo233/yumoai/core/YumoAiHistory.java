package com.yumo233.yumoai.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.anthropic.models.messages.MessageParam;
import com.yumo233.yumoai.YumoAiMod;

/**
 * 一局游戏内的对话记忆，纯内存。
 *
 * <p>设计书第八节：重开一局就是新实例（{@link YumoAiSession#clear()}），关游戏自然没了，不落盘。</p>
 *
 * <p>超预算时按「成对丢弃最老的 user + assistant」的方式收缩，直到装得下。</p>
 */
public final class YumoAiHistory {

    /** 数 token 的方式。优先用服务端 countTokens，异常时由调用方给个估算实现。 */
    public interface TokenCounter {
        long count(List<MessageParam> messages) throws Exception;
    }

    /** 一条消息。{@code user=true} 是玩家说的，{@code false} 是模型回的。 */
    public static final class Entry {
        public final boolean user;
        public final String text;

        public Entry(boolean user, String text) {
            this.user = user;
            this.text = text == null ? "" : text;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public void addUser(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        entries.add(new Entry(true, text));
    }

    public void addAssistant(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        entries.add(new Entry(false, text));
    }

    /** 清空。 */
    public void clear() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }

    /** 已加载的轮次数（一问一答算一轮）。 */
    public int turns() {
        int user = 0;
        for (Entry e : entries) {
            if (e.user) {
                user++;
            }
        }
        return user;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** 只读快照，给 UI 重绘用。 */
    public List<Entry> snapshot() {
        return Collections.unmodifiableList(new ArrayList<Entry>(entries));
    }

    /** 最近一条 assistant 的文本，没有就空串。 */
    public String lastAssistant() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            if (!e.user) {
                return e.text;
            }
        }
        return "";
    }

    /** 最近一条 user 的文本，没有就空串。给 {@link YumoAiSession} 拼上下文用。 */
    public String lastUser() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            if (e.user) {
                return e.text;
            }
        }
        return "";
    }

    /** 内容相同的独立副本：给「先试发、失败就不算数」的请求体用。 */
    public YumoAiHistory copy() {
        YumoAiHistory h = new YumoAiHistory();
        h.entries.addAll(this.entries);
        return h;
    }

    /** 转成 SDK 的 MessageParam 列表。 */
    public List<MessageParam> toParams() {
        List<MessageParam> out = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            out.add(e.user ? MessageParam.ofUser(e.text) : MessageParam.ofAssistant(e.text));
        }
        return out;
    }

    /**
     * 把历史收缩到预算以内。
     *
     * @param counter 计数器（可为 null，null 就用字符估算）
     * @param budget  预算 token
     * @return 丢掉的对数
     */
    public int trim(TokenCounter counter, long budget) {
        int dropped = 0;
        while (entries.size() >= 2 && estimate(counter) > budget) {
            entries.remove(0);
            if (!entries.isEmpty() && !entries.get(0).user) {
                entries.remove(0);
            }
            dropped++;
        }
        // 万一剩下一条孤零零的 assistant 打头，也丢掉，保证对话从 user 开始。
        while (!entries.isEmpty() && !entries.get(0).user) {
            entries.remove(0);
        }
        if (dropped > 0) {
            YumoAiMod.LOGGER.info("[yumoai-ai] 历史超预算，丢掉最老的 {} 轮对话", dropped);
        }
        return dropped;
    }

    /** 估算当前历史的 token 数：先问服务端，失败退回 {@code ceil(字符数 / 1.6)}。 */
    public long estimate(TokenCounter counter) {
        if (counter != null) {
            try {
                long v = counter.count(toParams());
                if (v > 0) {
                    return v;
                }
            } catch (Exception ignored) {
                // 服务端数不了就自己估。
            }
        }
        long chars = 0;
        for (Entry e : entries) {
            chars += e.text.length();
        }
        return (long) Math.ceil(chars / 1.6d);
    }
}
