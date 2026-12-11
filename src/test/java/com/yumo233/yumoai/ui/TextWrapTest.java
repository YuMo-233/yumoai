package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 纯文本折行：中文按字、西文按词、混排、极窄宽度、空串、换行符与不丢字符。
 */
class TextWrapTest {

    /** 等宽假字体：每个 UTF-16 单元 10px。 */
    private static final TextWrap.Measurer MONO = text -> text.length() * 10;

    private static void assertEveryLineFits(List<String> lines, int maxWidth) {
        for (String line : lines) {
            assertTrue(MONO.width(line) <= maxWidth, "行超宽：" + line);
        }
    }

    /** 没有原始换行时，拼回去必须逐字相等。 */
    private static void assertNoCharacterLost(String original, List<String> lines) {
        assertEquals(original, String.join("", lines));
    }

    /** 有原始换行时，去掉换行符后拼回去必须逐字相等，且行数不少于强制断行数 + 1。 */
    private static void assertNewlinesForced(String original, List<String> lines) {
        assertEquals(original.replace("\n", ""), String.join("", lines));
        long forcedBreaks = original.chars().filter(c -> c == '\n').count();
        assertTrue(lines.size() >= forcedBreaks + 1, "换行没有被当成强制断行：" + lines);
    }

    @Test
    @DisplayName("中文没有空格也按字断行，整段不会溢出")
    void wrapsChineseByCharacter() {
        String text = "把这条规矩记一下";
        List<String> lines = TextWrap.wrap(text, 30, MONO);

        assertEquals(List.of("把这条", "规矩记", "一下"), lines);
        assertEveryLineFits(lines, 30);
        assertNoCharacterLost(text, lines);
    }

    @Test
    @DisplayName("英文优先在空格处断，空格留在上一行，不丢字符")
    void wrapsEnglishAtSpaces() {
        String text = "hello world";
        List<String> lines = TextWrap.wrap(text, 100, MONO);

        assertEquals(List.of("hello ", "world"), lines);
        assertEveryLineFits(lines, 100);
        assertNoCharacterLost(text, lines);
    }

    @Test
    @DisplayName("单个英文单词本身就超宽时按字符硬断，整词不溢出")
    void hardBreaksLongWordByCharacter() {
        String text = "internationalization";
        List<String> lines = TextWrap.wrap(text, 50, MONO);

        assertEquals(List.of("inter", "natio", "naliz", "ation"), lines);
        assertEveryLineFits(lines, 50);
        assertNoCharacterLost(text, lines);
    }

    @Test
    @DisplayName("中英混排：中文按字、英文按词，两边都成立")
    void wrapsMixedChineseAndEnglish() {
        String chineseThenEnglish = "你好world";
        List<String> first = TextWrap.wrap(chineseThenEnglish, 50, MONO);
        assertEquals(List.of("你好", "world"), first);
        assertEveryLineFits(first, 50);
        assertNoCharacterLost(chineseThenEnglish, first);

        String englishThenChinese = "hello世界";
        List<String> second = TextWrap.wrap(englishThenChinese, 50, MONO);
        assertEquals(List.of("hello", "世界"), second);
        assertEveryLineFits(second, 50);
        assertNoCharacterLost(englishThenChinese, second);
    }

    @Test
    @DisplayName("极窄宽度：放不下一个字符也不崩、不为空，逐字成行且不丢字")
    void survivesImpossiblyNarrowWidth() {
        for (int maxWidth : new int[]{0, -10}) {
            String text = "中a";
            List<String> lines = TextWrap.wrap(text, maxWidth, MONO);

            assertFalse(lines.isEmpty(), "宽度 " + maxWidth + " 返回了空列表");
            assertEquals(List.of("中", "a"), lines);
            assertNoCharacterLost(text, lines);
        }
    }

    @Test
    @DisplayName("空串和 null 返回空列表，不抛异常")
    void emptyAndNullReturnEmptyList() {
        assertTrue(TextWrap.wrap("", 100, MONO).isEmpty());
        assertTrue(TextWrap.wrap(null, 100, MONO).isEmpty());
    }

    @Test
    @DisplayName("不丢字符：各种例子逐行拼回去都与原文相同")
    void neverLosesCharacters() {
        List<String> samples = List.of(
                "中文测试没有空格",
                "hello world",
                "hello世界mixed 文本",
                "a  b",
                "把这条规矩记一下");

        for (String text : samples) {
            List<String> lines = TextWrap.wrap(text, 40, MONO);
            assertNoCharacterLost(text, lines);
        }
    }

    @Test
    @DisplayName("原文已有的换行符当强制断行处理，空行也保留")
    void keepsForcedNewlines() {
        String twoLines = "hello\nworld";
        List<String> first = TextWrap.wrap(twoLines, 100, MONO);
        assertEquals(List.of("hello", "world"), first);
        assertNewlinesForced(twoLines, first);

        String blankLine = "a\n\nb";
        List<String> second = TextWrap.wrap(blankLine, 100, MONO);
        assertEquals(List.of("a", "", "b"), second);
        assertNewlinesForced(blankLine, second);

        String trailingNewline = "a\n";
        List<String> third = TextWrap.wrap(trailingNewline, 100, MONO);
        assertEquals(List.of("a", ""), third);
        assertNewlinesForced(trailingNewline, third);
    }

    @Test
    @DisplayName("fits 只看整段文字的宽度")
    void fitsChecksWholeTextWidth() {
        assertTrue(TextWrap.fits("hello", 50, MONO));
        assertFalse(TextWrap.fits("hello", 40, MONO));
        assertTrue(TextWrap.fits("", -1, MONO));
        assertTrue(TextWrap.fits(null, -1, MONO));
    }
}
