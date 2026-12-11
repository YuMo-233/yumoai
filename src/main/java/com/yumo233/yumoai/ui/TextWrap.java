package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 纯文本折行：只做字符与宽度的数学，不认识任何渲染库。
 *
 * <p>宽度由调用方通过 {@link Measurer} 提供，因此同一套折行逻辑可以配任何字体使用。
 * 中文按字断、西文按空格断；单个西文单词比可用宽度还宽时按字符硬断。</p>
 *
 * <p>折行只插入行边界，不删字符：把返回的每一行按顺序拼起来，等于原文（原文已有的
 * {@code \n} 变成强制行边界）。</p>
 */
public final class TextWrap {

    /** 文本宽度度量：返回这段文字在调用方字体下的像素宽。 */
    @FunctionalInterface
    public interface Measurer {
        int width(String text);
    }

    private TextWrap() {
    }

    /**
     * 把文本折成若干行。
     *
     * @param text     原文；{@code null} 或空串返回空列表
     * @param maxWidth 每行可用宽度（像素）；小到放不下一个字符时仍逐字符成行，不会丢字
     * @param measurer 宽度度量，不能为 {@code null}
     * @return 按顺序排列的行；原文非空时至少一行
     */
    public static List<String> wrap(String text, int maxWidth, Measurer measurer) {
        Objects.requireNonNull(measurer, "measurer");
        if (text == null || text.isEmpty()) {
            return List.of();
        }

        List<String> lines = new ArrayList<>();
        int start = 0;
        while (true) {
            int newline = text.indexOf('\n', start);
            if (newline < 0) {
                wrapParagraph(text.substring(start), maxWidth, measurer, lines);
                return lines;
            }
            wrapParagraph(text.substring(start, newline), maxWidth, measurer, lines);
            start = newline + 1;
        }
    }

    /** 不折行时，整段文字是否放得下。 */
    public static boolean fits(String text, int maxWidth, Measurer measurer) {
        Objects.requireNonNull(measurer, "measurer");
        return text == null || text.isEmpty() || measurer.width(text) <= maxWidth;
    }

    /**
     * 折一个不含 {@code \n} 的段落。
     *
     * <p>逐字符扩张当前行；放不下时退回最近一个断点（空格之后或汉字之后）。没有断点可退，
     * 说明是一个放不下的长单词，就在当前字符前硬断；行首字符本身都放不下时仍然单独成行，
     * 保证每次循环至少前进一个字符。</p>
     */
    private static void wrapParagraph(String paragraph, int maxWidth, Measurer measurer, List<String> lines) {
        if (paragraph.isEmpty()) {
            lines.add("");
            return;
        }

        int length = paragraph.length();
        int start = 0;
        int index = 0;
        int lastBreak = -1;

        while (index < length) {
            char current = paragraph.charAt(index);
            if (measurer.width(paragraph.substring(start, index + 1)) <= maxWidth) {
                index++;
                if (isBreakAfter(current)) {
                    lastBreak = index;
                }
                continue;
            }

            int end;
            if (index == start) {
                // 单个字符比整行还宽：仍然吃下它，避免空行与死循环。
                end = index + 1;
            } else if (Character.isWhitespace(current)) {
                // 分隔空格放在上一行末尾，下一行从单词开头起，不产生只剩空格的行。
                end = index + 1;
            } else if (lastBreak > start) {
                end = lastBreak;
            } else {
                // 没有可退的断点：长单词按字符硬断。
                end = index;
            }

            lines.add(paragraph.substring(start, end));
            start = end;
            index = end;
            lastBreak = -1;
        }

        if (start < length) {
            lines.add(paragraph.substring(start, length));
        }
    }

    /** 字符之后是否允许断行：空白之后、汉字及常见中日韩标点之后。 */
    private static boolean isBreakAfter(char c) {
        return Character.isWhitespace(c)
                || Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN
                || (c >= '\u3000' && c <= '\u303f')
                || (c >= '\uff00' && c <= '\uffef');
    }
}
