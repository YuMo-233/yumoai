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

    /** 只有图、没有字的那条 user 消息，发给模型时补的占位文本。 */
    public static final String PHOTO_PLACEHOLDER = "[发了一张截图]";

    /** 一条消息。{@code user=true} 是玩家说的，{@code false} 是模型回的。 */
    public static final class Entry {
        public final boolean user;
        public final String text;
        /**
         * 截图落在面板目录下的相对路径（{@code photos/shot-1-123.png}），没有图就是 {@code null}。
         *
         * <p>聊天栏按这个路径画 {@code <img>}；历史里只存路径，不存 base64。
         * 重新打开面板、滚动重建日志时照片还在（G-AICORE-45）。</p>
         */
        public final String imagePath;
        /** 这一条里的所有图片路径，按发送顺序排列。 */
        public final List<String> imagePaths;
        /**
         * 这条消息进来的时刻（{@link System#currentTimeMillis()}），只给聊天栏画时间分隔用。
         *
         * <p>{@code 0} 表示「不知道时间」（直接 new 出来的老条目 / 回放），
         * 这种条目不参与「间隔超 5 分钟」的判定，也不画时间行。</p>
         */
        public final long timeMillis;

        public Entry(boolean user, String text) {
            this(user, text, null);
        }

        public Entry(boolean user, String text, String imagePath) {
            this(user, text, imagePath, 0L);
        }

        public Entry(boolean user, String text, String imagePath, long timeMillis) {
            this(user, text, pathsOf(imagePath), timeMillis);
        }

        private Entry(boolean user, String text, List<String> imagePaths, long timeMillis) {
            this.user = user;
            this.text = text == null ? "" : text;
            this.imagePaths = List.copyOf(imagePaths);
            this.imagePath = this.imagePaths.isEmpty() ? null : this.imagePaths.getFirst();
            this.timeMillis = timeMillis;
        }

        /**
         * 发给模型时用的文字：纯图那条（给玩家的气泡只有图）补一句占位，
         * 免得历史里出现空的 user 消息。
         */
        public String modelText() {
            if (text.isEmpty() && imagePath != null && user) {
                return imagePaths.size() == 1 ? PHOTO_PLACEHOLDER : "[发了" + imagePaths.size() + "张截图]";
            }
            return text;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public void addUser(String text) {
        addUser(text, null);
    }

    /**
     * 加一条玩家消息。
     *
     * <p>有图时文字可以为空（界面上只显示照片）；两者都空才忽略。</p>
     */
    public void addUser(String text, String imagePath) {
        addUser(text, imagePath, System.currentTimeMillis());
    }

    /**
     * 加一条玩家消息，并钉死它的时刻。
     *
     * <p>只给测试 / 回放用：时间分隔按「上一条与本条相差多少」画，测试得能造出确定的间隔。</p>
     */
    public void addUser(String text, String imagePath, long timeMillis) {
        addUserWithImages(text, pathsOf(imagePath), timeMillis);
    }

    public void addUserWithImages(String text, List<String> imagePaths) {
        addUserWithImages(text, imagePaths, System.currentTimeMillis());
    }

    private void addUserWithImages(String text, List<String> imagePaths, long timeMillis) {
        if ((text == null || text.isBlank()) && imagePaths.isEmpty()) {
            return;
        }
        entries.add(new Entry(true, text, imagePaths, timeMillis));
    }

    static List<String> pathsOf(String imagePath) {
        return imagePath == null || imagePath.isBlank() ? List.of() : List.of(imagePath);
    }

    public void addAssistant(String text) {
        addAssistant(text, System.currentTimeMillis());
    }

    /** 加一条模型消息，并钉死它的时刻（测试 / 回放用，理由同 {@link #addUser(String, String, long)}）。 */
    public void addAssistant(String text, long timeMillis) {
        if (text == null || text.isEmpty()) {
            return;
        }
        entries.add(new Entry(false, text, List.of(), timeMillis));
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
            out.add(e.user ? MessageParam.ofUser(e.modelText()) : MessageParam.ofAssistant(e.text));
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
            chars += e.modelText().length();
        }
        return (long) Math.ceil(chars / 1.6d);
    }
}
