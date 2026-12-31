package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * G38：工具记录行的排版契约。
 *
 * <p>真机布局 dump（{@code YumoAiLayoutDump}）要跑 MC 客户端、要占机器槽位，<b>本机跑不了</b>；
 * 这里改成两条能离线复现的证据：</p>
 * <ol>
 *   <li>CSS 契约：宽度铺满 + box-sizing + break-all，也就是「不会横向溢出」的充分条件；</li>
 *   <li>盒模型算术：按面板宽度和字号算出最长一条记录要折几行、多高，读数必须 &gt; 0。</li>
 * </ol>
 * <p>真机读数见 {@code docs/reports/chat-tool-records.md} 的「未做」一节。</p>
 */
class ToolRecordLayoutTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";

    private static String read(String path) throws IOException {
        try (InputStream in = ToolRecordLayoutTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "找不到资源 " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String blockAfter(String css, String header) {
        int start = css.indexOf(header);
        if (start < 0) {
            return null;
        }
        int open = css.indexOf('{', start);
        int close = css.indexOf('}', open);
        return close < 0 ? null : css.substring(open + 1, close);
    }

    /** 自己写了 height（不是 line-height）就会把折行藏起来。 */
    private static boolean hasOwnHeight(String block) {
        return java.util.regex.Pattern.compile("(?m)^\\s*height\\s*:").matcher(block).find();
    }

    /** 只看真正的 border 声明，别被 box-sizing: border-box 误判。 */
    private static boolean hasBorder(String block) {
        return java.util.regex.Pattern.compile("(?m)^\\s*border[-a-z]*\\s*:").matcher(block).find();
    }

    private static double pxValue(String css, String token) {
        int i = css.indexOf(token);
        assertTrue(i >= 0, "chat.css 里找不到 " + token);
        int semi = css.indexOf(';', i);
        String value = css.substring(i + token.length(), semi).trim();
        return Double.parseDouble(value.replace("px", "").trim());
    }

    @Test
    @DisplayName("G38：工具块铺满宽度、头行省略、正文与结果都能任意断行")
    void recordLineStretchesAndWrapsAnywhere() throws IOException {
        String css = read(CHAT_CSS);
        String block = blockAfter(css, "#ya-log .ya-tool {");
        assertNotNull(block, "chat.css 里要有 #ya-log .ya-tool");
        assertTrue(block.contains("width: 100%"), "#ya-tool 要 width:100%：" + block);
        assertTrue(block.contains("box-sizing: border-box"), "box-sizing 不写，100% 会算上边框：" + block);
        assertTrue(block.contains("align-self: stretch"), block);
        assertTrue(block.contains("white-space: normal"), block);
        assertTrue(block.contains("word-break: break-all"), "长中文正文要能在任意处断开：" + block);
        assertTrue(block.contains("overflow-wrap: break-word"), block);
        assertTrue(block.contains("font-size: var(--ya-font)"), "字号必须走 token（AuiPageCssTest 也钉）：" + block);
        assertTrue(block.contains("line-height: var(--ya-line)"), block);
        assertFalse(hasOwnHeight(block), "不许写死高度，折行就露不出来：" + block);
        assertTrue(block.contains("background: var(--ya-tool-bg)"), "工具块要有底色：" + block);
        assertTrue(block.contains("border: 1px solid var(--ya-tool-edge)"), "工具块要有 1px 边框：" + block);
        assertTrue(block.contains("border-radius: 8px"), "工具块要圆角：" + block);

        String head = blockAfter(css, "#ya-log .ya-tool .ya-tool-head {");
        assertNotNull(head, "工具块要有头行规则");
        assertTrue(head.contains("white-space: nowrap"), "头行不折行：" + head);
        assertTrue(head.contains("text-overflow: ellipsis"), "头行超长省略：" + head);
        assertTrue(head.contains("border-bottom: 1px solid var(--ya-tool-edge)"), "头行与内容区要有分隔线：" + head);

        String body = blockAfter(css, "#ya-log .ya-tool .ya-tool-body {");
        assertNotNull(body, "工具块要有内容区规则");
        assertTrue(body.contains("padding: 4px 6px 5px"), body);

        String result = blockAfter(css, "#ya-log .ya-tool .ya-tool-result {");
        assertNotNull(result, "工具块要有结果区规则");
        assertTrue(result.contains("background: var(--ya-tool-code-bg)"), "结果区要垫深底：" + result);
        assertTrue(result.contains("border-left: 2px solid var(--ya-tool-edge)"), "结果区要有左边框：" + result);
        assertTrue(result.contains("white-space: normal") && result.contains("word-break: break-all"),
                "结果区也要能换行（normal 才是 AUI 的折行开关，G-AICORE-65）：" + result);
    }

    @Test
    @DisplayName("G38：按 509 面板 + 9px 字算 —— 头行与标签都在 1~2 行内，块高不为 0")
    void longestRecordWrapsToTwoLinesInsideThePanel() throws IOException {
        String css = read(CHAT_CSS);
        double panelW = pxValue(css, "--ya-panel-w: ");
        double font = pxValue(css, "--ya-font: ");
        double line = pxValue(css, "--ya-line: ");
        double logPadX = 8;     // #ya-log { padding: 8px }
        double blockBorderX = 2; // 工具块左右各 1px 边框
        double headPadX = 12;   // 头行 padding: 3px 6px
        double bodyPadX = 12;   // 内容区 padding: 4px 6px 5px
        double contentW = panelW - 2 * logPadX - blockBorderX - bodyPadX;

        // 头行最多：⚙ + 工具名（截断 24）+ " · " + 状态（失败/成功/进行中）
        int headChars = 1 + 24 + 3 + 3;
        double headPx = headChars * font;
        assertTrue(headPx < panelW - 2 * logPadX - blockBorderX - headPadX,
                "头行超宽，状态会被省略号吃掉：" + headPx);

        // 标签一行最多 LABEL_MAX_CHARS 字；最长的失败结果按 BRIEF_MAX_CHARS 截断。
        double labelPx = ToolCallLog.LABEL_MAX_CHARS * font;
        long labelLines = (long) Math.ceil(labelPx / contentW);
        double height = line + labelLines * line;

        assertTrue(height > 0, "块高算出来是 0，等于没显示");
        assertTrue(labelLines >= 1 && labelLines <= 2,
                "最长标签折 " + labelLines + " 行（内容宽 " + contentW + "px、字宽 " + labelPx + "px）");
        assertEquals(22.0, height, 0.001, "头行 + 1 行标签 = 2 × 11px = 22px");

        // 854×480、GUI 2 档下仍留出左右边距。
        int narrow = AuiViewportCompensation.expandedDimension(360, 427);
        assertEquals(411, narrow);
        assertTrue(narrow < panelW);
        assertTrue(read(CHAT_CSS).contains("calc(100vw - 16px)"));
    }

    @Test
    @DisplayName("G38：工具块有头行/正文/结果三段，带全文 title，失败色偏红")
    void recordLineHtmlIsNotABubbleAndFailLineIsRed() throws IOException {
        ToolCallLog log = new ToolCallLog();
        log.onToolStart("set_recruit", "把我所有城改成征兵");
        log.onToolResult("set_recruit", false, "第 3 座城没权限");
        String html = log.entries().get(0).html();

        assertFalse(html.contains("ya-msg"), "别复用气泡样式：" + html);
        assertTrue(html.contains("class=\"ya-tool ya-tool-fail"), html);
        assertTrue(html.contains("class=\"ya-tool-head\""), "要有头行：" + html);
        assertTrue(html.contains("class=\"ya-tool-name\">set_recruit</span>"), "头行要有工具名：" + html);
        assertTrue(html.contains("class=\"ya-tool-label\">把我所有城改成征兵</div>"), "正文区要在：" + html);
        assertTrue(html.contains("class=\"ya-tool-result\">第 3 座城没权限</div>"), "结果区要单独放：" + html);
        assertTrue(html.contains("title=\"把我所有城改成征兵 · 失败：第 3 座城没权限\""), "悬停要给全文：" + html);

        String css = read(CHAT_CSS);
        String failRule = blockAfter(css, "#ya-log .ya-tool.ya-tool-fail {");
        assertNotNull(failRule, "chat.css 里要有失败块的红色边框规则");
        assertTrue(failRule.contains("#5a3230"), failRule);

        String failText = blockAfter(css, "#ya-log .ya-tool.ya-tool-fail .ya-tool-state,");
        assertNotNull(failText, "失败块的状态/结果要有单独规则");
        assertTrue(failText.contains("color: var(--ya-fail)"), failText);

        String token = "#e27a72";
        assertTrue(css.contains("--ya-fail: " + token), "失败色 token 应为 " + token);
        int r = 0xe2;
        int g = 0x7a;
        int b = 0x72;
        assertTrue(r > g && g > b, "失败色要偏红：#e27a72 的 R/G/B 不满足 R>G>B");
        assertTrue(r - g >= 30, "红色分量要明显压过绿色分量，否则看着不发红");
    }
}
