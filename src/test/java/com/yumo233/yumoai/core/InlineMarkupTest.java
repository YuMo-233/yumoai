package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 气泡里的行内标记：{@code **加粗**} 转成 {@code <strong>}，其余一律按 HTML 转义。
 *
 * <p>这些用例直接钉住「AI 回复里的星号不能原样露出来」这条：模型偶尔会无视
 * 「不要用 Markdown」的系统提示，吐出来的 {@code **} 必须被我们自己吃掉。</p>
 *
 * <p>纯字符串拼接，不碰游戏、不碰 AUI、不读配置文件。</p>
 */
class InlineMarkupTest {

    @Test
    @DisplayName("成对的 ** 变成 strong")
    void boldBecomesStrong() {
        assertEquals("<strong>加粗</strong>", YumoAiInlineHtml.toHtml("**加粗**"));
    }

    @Test
    @DisplayName("一行里多处加粗都能转")
    void multipleBolds() {
        assertEquals("前<strong>中</strong>后<strong>再</strong>尾",
                YumoAiInlineHtml.toHtml("前**中**后**再**尾"));
    }

    @Test
    @DisplayName("加粗标记之间的内容照样转义")
    void escapesInsideBold() {
        assertEquals("<strong>&lt;b&gt;</strong>", YumoAiInlineHtml.toHtml("**<b>**"));
    }

    @Test
    @DisplayName("落单的 ** 原样保留，不吞掉后面的字")
    void unpairedMarkersAreKept() {
        assertEquals("**没闭合", YumoAiInlineHtml.toHtml("**没闭合"));
        assertEquals("前**", YumoAiInlineHtml.toHtml("前**"));
    }

    @Test
    @DisplayName("空的 **** 不算一对，整段原样")
    void emptyPairIsLiteral() {
        assertEquals("****", YumoAiInlineHtml.toHtml("****"));
    }

    @Test
    @DisplayName("五个特殊字符全部转义")
    void escapesSpecialChars() {
        assertEquals("&amp;&lt;&gt;&quot;&#39;", YumoAiInlineHtml.toHtml("&<>\"'"));
    }

    @Test
    @DisplayName("换行原样留着（由 white-space: pre-wrap 负责显示）")
    void keepsNewlines() {
        assertEquals("第一段\n\n第二段", YumoAiInlineHtml.toHtml("第一段\n\n第二段"));
    }

    @Test
    @DisplayName("空 / null 不炸，返回空串")
    void handlesEmpty() {
        assertEquals("", YumoAiInlineHtml.toHtml(null));
        assertEquals("", YumoAiInlineHtml.toHtml(""));
    }

    @Test
    @DisplayName("纯文本一个字符都不改（除了转义）")
    void plainTextUnchanged() {
        String plain = "你好，简单介绍一下你自己。";
        assertEquals(plain, YumoAiInlineHtml.toHtml(plain));
        assertFalse(YumoAiInlineHtml.toHtml(plain).contains("**"));
    }

    @Test
    @DisplayName("加粗和换行同时出现")
    void boldAndNewline() {
        String html = YumoAiInlineHtml.toHtml("**第一段**\n\n第二段");
        assertEquals("<strong>第一段</strong>\n\n第二段", html);
        assertTrue(html.contains("\n\n"));
    }
}
