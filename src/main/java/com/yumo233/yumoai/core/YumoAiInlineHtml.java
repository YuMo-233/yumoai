package com.yumo233.yumoai.core;

/**
 * 气泡文本 → AUI 能吃的 HTML 片段。
 *
 * <p>模型偶尔无视「不要用 Markdown」的系统提示，把 {@code **粗体**} 原样吐出来；
 * 这里先整体转义，再把成对的 {@code **} 还原成 {@code <strong>}（AUI 认这个内联标签，
 * 粗体靠页面 CSS 里的 {@code font-weight: 700} 落效果）。落单或空的 {@code ****}
 * 原样保留，不做猜测。</p>
 *
 * <p>刻意放在 {@code core} 且不 import 任何 Minecraft 类：纯字符串处理，
 * 单测不用起游戏。</p>
 */
public final class YumoAiInlineHtml {

    private YumoAiInlineHtml() {
    }

    /**
     * @param text 模型给的原文本，可以为 {@code null}
     * @return 转义过的 HTML 片段；{@code null} / 空串返回空串
     */
    public static String toHtml(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        int i = 0;
        while (i < text.length()) {
            int open = text.indexOf("**", i);
            if (open < 0) {
                appendEscaped(sb, text, i, text.length());
                break;
            }
            int close = text.indexOf("**", open + 2);
            if (close < 0 || close == open + 2) {
                appendEscaped(sb, text, i, text.length());
                break;
            }
            appendEscaped(sb, text, i, open);
            sb.append("<strong>");
            appendEscaped(sb, text, open + 2, close);
            sb.append("</strong>");
            i = close + 2;
        }
        return sb.toString();
    }

    private static void appendEscaped(StringBuilder out, String text, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
    }
}
