package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;

import com.yumo233.yumoai.core.YumoAiHistory;
import com.yumo233.yumoai.core.YumoAiInlineHtml;

/**
 * 把「历史 + 待发的 + 工具记录 + 错误 + 计划提示 + 流式中那句」拼成 {@code #ya-log} 的整块 HTML。
 *
 * <p>抽成纯函数（不碰 AUI / Minecraft）有两个原因：</p>
 * <ul>
 *   <li>测试能直接钉住<b>顺序</b>——工具记录要穿插在消息之间，AI 回答落进历史后
 *       也不能被挤到最前或最后（G37）；</li>
 *   <li>{@code renderChat} 的内容指纹也在这里算，指纹里必须带上工具记录，
 *       否则「工具结束了但历史没变」时 DOM 不会重建，界面上那行会一直停在「进行中」。</li>
 * </ul>
 */
public final class ChatLogHtml {

    private ChatLogHtml() {
    }

    /**
     * 整块消息区 HTML。
     *
     * <p>插入规则：历史第 {@code i} 条之前，先画所有 {@code anchor == i} 的工具记录；
     * 剩下的（{@code anchor >= size}，也就是本轮正在跑的）排在待发用户消息后面。</p>
     *
     * <p>计划状态（待确认 / 已确认 / 已取消 / 处理失败）只在计划卡和详情面板里显示，
     * 消息区不再打「计划已确认」这类回执 —— 所以这里没有 notice 参数。</p>
     */
    public static String build(List<YumoAiHistory.Entry> snapshot,
                               String pendingUser,
                               String errorText,
                               String liveText,
                               List<ToolCallLog.Entry> tools,
                               String emptyHint) {
        List<YumoAiHistory.Entry> history = snapshot == null ? List.of() : snapshot;
        List<ToolCallLog.Entry> records = tools == null ? List.of() : tools;
        int size = history.size();

        List<ToolCallLog.Entry> tail = new ArrayList<>();
        StringBuilder sb = new StringBuilder(256);

        if (size == 0 && pendingUser == null && errorText == null
                && records.isEmpty() && (liveText == null || liveText.isEmpty())) {
            sb.append("<div class=\"ya-empty\">").append(emptyHint == null ? "" : emptyHint).append("</div>");
        }

        for (int i = 0; i < size; i++) {
            appendRecordsAt(sb, records, i);
            YumoAiHistory.Entry e = history.get(i);
            appendBubbleHtml(sb, e.user ? "ya-user" : "ya-ai", e.text);
        }
        for (ToolCallLog.Entry record : records) {
            if (record.anchor >= size) {
                tail.add(record);
            }
        }
        if (pendingUser != null) {
            appendBubbleHtml(sb, "ya-user", pendingUser);
        }
        for (ToolCallLog.Entry record : tail) {
            sb.append(record.html());
        }
        if (errorText != null) {
            appendBubbleHtml(sb, "ya-error", errorText);
        }
        if (liveText != null && !liveText.isEmpty()) {
            sb.append("<div id=\"ya-live\" class=\"ya-msg ya-ai ya-live\">")
                    .append(YumoAiInlineHtml.toHtml(liveText))
                    .append("</div>");
        }
        return sb.toString();
    }

    /**
     * 消息区的内容指纹：这一串变了才重画 DOM。
     *
     * <p>比原来的版本多带一个工具记录指纹（条数 + 每行的状态），所以
     * 「工具刚结束、历史没动」也会触发一次重画，记录行能就地变成成功/失败。</p>
     */
    public static String key(List<YumoAiHistory.Entry> snapshot,
                             String pendingUser,
                             String errorText,
                             ToolCallLog log) {
        List<YumoAiHistory.Entry> history = snapshot == null ? List.of() : snapshot;
        String lastText = history.isEmpty() ? "" : history.get(history.size() - 1).text;
        return history.size()
                + "\u0001" + lastText
                + "\u0001" + pendingUser
                + "\u0001" + errorText
                + "\u0001" + (log == null ? "" : log.fingerprint());
    }

    private static void appendRecordsAt(StringBuilder sb, List<ToolCallLog.Entry> records, int index) {
        for (ToolCallLog.Entry record : records) {
            if (record.anchor == index) {
                sb.append(record.html());
            }
        }
    }

    private static void appendBubbleHtml(StringBuilder sb, String classes, String text) {
        sb.append("<div class=\"ya-msg ").append(classes).append("\">")
                .append(YumoAiInlineHtml.toHtml(text == null ? "" : text))
                .append("</div>");
    }
}
