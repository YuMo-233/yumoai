package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import com.yumo233.yumoai.core.YumoAiInlineHtml;
import com.yumo233.yumoai.api.ApiToolObserver;

/**
 * 聊天区里的「工具调用记录」——纯状态容器，不碰 DOM、不碰模型上下文。
 *
 * <p>为什么要有这东西：玩家只看见 AI 回一句「已全部改成征兵」，看不见它到底调没调工具，
 * 也就没法判断它是不是只说不做。所以每次工具调用都在消息区留一行
 * {@code ⚙ 标签 · 进行中}，结束了<b>就地</b>改成 {@code · 成功} / {@code · 失败：原因}，
 * 绝不新增第二行。</p>
 *
 * <h2>三条硬约束</h2>
 * <ol>
 *   <li><b>只给眼睛看。</b>记录只在这里存、只在 {@code #ya-log} 里画，不写
 *       {@code YumoAiHistory}、不进请求体（{@code ToolRecordsStayOutOfContextTest} 钉死）。</li>
 *   <li><b>开始/结束必须落到同一行。</b>{@link #onToolResult} 找的是「同名且还在跑」的那条，
 *       找到就原地改状态；找不到（比如先收到结果）才补一条完整的。</li>
 *   <li><b>顺序靠 anchor。</b>每条记录记下开始那一刻「历史里已经有多少条 ++ 有没有待发的用户消息」，
 *       重画时按这个数把记录插回历史两条之间，AI 回答进场后也不会把记录挤到最前面或最末尾。</li>
 * </ol>
 *
 * <p>行内标记跟气泡走同一套（{@link YumoAiInlineHtml}）：模型参数里塞进来的 {@code **粗体**}
 * 在工具块里也渲染成 {@code <strong>}（粗体靠页面 CSS），HTML 注入照样只留文本；
 * {@code title} 属性只存原文、不掺标签，所以那边仍然只做转义。</p>
 */
public final class ToolCallLog implements ApiToolObserver {

    /** 行首的齿轮；不好看的终端字体请直接用原文。 */
    public static final String ICON = "⚙";

    /** 最多留这么多条，再多就把最老的挤掉（聊天面板只有 250px 高）。 */
    static final int MAX_ENTRIES = 80;

    /** 标签一行最多显示这么多字，超了截断加省略号，全文进 title。 */
    static final int LABEL_MAX_CHARS = 32;

    /** 失败原因一行最多显示这么多字，同上。 */
    static final int BRIEF_MAX_CHARS = 36;

    /** 行尾状态（含「失败：」前缀）最多显示这么多字。 */
    static final int STATE_MAX_CHARS = BRIEF_MAX_CHARS + 4;

    static final String STATE_RUNNING = "进行中";
    static final String STATE_OK = "成功";
    static final String STATE_FAIL = "失败";

    /**
     * 记录该插在哪儿：返回「当前历史条数 + 待发用户消息是否占位」。
     *
     * <p>默认恒 0（纯单测里没界面），由 {@link YumoAiUi} 在初始化时换成真实现。</p>
     */
    public interface AnchorSource {
        int anchor();
    }

    /** 一次工具调用的一行记录。字段可变：开始 → 结束是原地更新，不是换一条。 */
    public static final class Entry {
        /** 开始时算出来的插入位置（见 {@link AnchorSource}）。 */
        public final int anchor;
        /** 工具名，用来配对 start / result。 */
        public final String toolName;
        /** 给人看的标签；工具没给就用工具名。 */
        public final String label;
        private final boolean query;

        private String state = STATE_RUNNING;
        private String brief = "";
        /** 结果摘要（成功也留），画在工具块的结果区；brief 只装失败原因。 */
        private String detail = "";

        Entry(int anchor, String toolName, String label) {
            this.anchor = anchor;
            this.toolName = toolName;
            this.label = label;
            this.query = com.yumo233.yumoai.core.YumoAiTools.isQuery(toolName);
        }

        public boolean running() {
            return STATE_RUNNING.equals(state);
        }

        public boolean failed() {
            return STATE_FAIL.equals(state);
        }

        public String state() {
            return state;
        }

        /** 行尾那半句：「进行中」/「成功」/「失败：原因」。 */
        public String stateText() {
            if (STATE_FAIL.equals(state)) {
                return brief.isEmpty() ? STATE_FAIL : STATE_FAIL + "：" + brief;
            }
            return state;
        }

        /** 悬停/无障碍用的全文（标签 + 未截断的原因）。 */
        public String title() {
            return brief.isEmpty() ? label : label + " · " + stateText();
        }

        /** 结果摘要（成功/失败都有；可能为空）。 */
        public String detail() {
            return detail;
        }

        /** 这一块要画的 HTML，类名带状态方便上色。 */
        public String html() {
            if (query) {
                String progress = running() ? "正在" + label + "…" : failed() ? label + " · 受阻" : "已查 · " + label;
                return "<div class=\"ya-query-line\" title=\"" + esc(title()) + "\">" + esc(progress) + "</div>";
            }
            String cls = STATE_FAIL.equals(state) ? "ya-tool ya-tool-fail"
                    : running() ? "ya-tool ya-tool-running" : "ya-tool ya-tool-ok";
            String name = toolName.isEmpty() ? "工具" : toolName;
            StringBuilder sb = new StringBuilder(192);
            sb.append("<div class=\"").append(cls).append("\" title=\"").append(esc(title())).append("\">")
                    .append("<div class=\"ya-tool-head\">")
                    .append("<span class=\"ya-tool-icon\">").append(ICON).append("</span>")
                    .append("<span class=\"ya-tool-name\">").append(YumoAiInlineHtml.toHtml(clip(name, 24))).append("</span>")
                    .append("<span class=\"ya-tool-state\"> · ").append(esc(state)).append("</span>")
                    .append("</div>")
                    .append("<div class=\"ya-tool-body\">")
                    .append("<div class=\"ya-tool-label\">").append(YumoAiInlineHtml.toHtml(clip(label, LABEL_MAX_CHARS))).append("</div>");
            if (!detail.isEmpty()) {
                sb.append("<div class=\"ya-tool-result\">")
                        .append(YumoAiInlineHtml.toHtml(clip(detail, BRIEF_MAX_CHARS)))
                        .append("</div>");
            }
            sb.append("</div></div>");
            return sb.toString();
        }

        @Override
        public String toString() {
            return toolName + "@" + anchor + "[" + stateText() + "]";
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private volatile AnchorSource anchorSource = () -> 0;
    /** 内容变化的次数，用来做「变了才重画」的指纹。 */
    private long revision;

    /** 换插入位置来源；传 null 回到恒 0（纯单测用）。 */
    public void setAnchorSource(AnchorSource source) {
        this.anchorSource = source == null ? () -> 0 : source;
    }

    @Override
    public synchronized void onToolStart(String toolName, String humanLabel) {
        String name = toolName == null ? "" : toolName;
        String label = humanLabel == null || humanLabel.isBlank() ? name : humanLabel.trim();
        entries.add(new Entry(currentAnchor(), name, label));
        trimOldest();
        revision++;
    }

    @Override
    public synchronized void onToolResult(String toolName, boolean ok, String brief) {
        String name = toolName == null ? "" : toolName;
        String why = brief == null ? "" : brief;
        for (Entry e : entries) {
            if (e.running() && e.toolName.equals(name)) {
                // 原地改成终态：这就是「只有一行」的保证。
                e.state = ok ? STATE_OK : STATE_FAIL;
                e.brief = ok ? "" : why;
                e.detail = why;
                revision++;
                return;
            }
        }
        // 没配到开始事件（外部直接回报结果）也得留痕：补一条完整记录。
        Entry e = new Entry(currentAnchor(), name, name.isEmpty() ? "工具" : name);
        e.state = ok ? STATE_OK : STATE_FAIL;
        e.brief = ok ? "" : why;
        e.detail = why;
        entries.add(e);
        trimOldest();
        revision++;
    }

    /** 当前所有记录（不可变快照，重画时用）。 */
    public synchronized List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(entries));
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized boolean isEmpty() {
        return entries.isEmpty();
    }

    /** 内容指纹：条数 + 版本号 + 每条的锚点/状态，任何一行变化都会换指纹。 */
    public synchronized String fingerprint() {
        StringBuilder sb = new StringBuilder(32);
        sb.append(entries.size()).append('#').append(revision);
        for (Entry e : entries) {
            sb.append('|').append(e.anchor).append(':').append(e.state).append(':').append(e.brief.length());
        }
        return sb.toString();
    }

    /** 清空聊天时一起清（记录属于这副聊天面板，不跟着历史走）。 */
    public synchronized void clear() {
        if (entries.isEmpty()) {
            return;
        }
        entries.clear();
        revision++;
    }

    private int currentAnchor() {
        try {
            return Math.max(0, anchorSource.anchor());
        } catch (Throwable t) {
            return 0;
        }
    }

    private void trimOldest() {
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(0);
        }
    }

    /** 压成一行 + 截断；显示用。 */
    static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        String one = text.replace('\r', ' ').replace('\n', ' ').trim();
        if (one.length() <= max) {
            return one;
        }
        return one.substring(0, max) + "…";
    }

    /** HTML 转义（标签里可能带工具返回值，不能直接拼）。 */
    static String esc(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "ToolCallLog(%d)", entries.size());
    }
}
