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

    private static boolean hasBackground(String block) {
        return java.util.regex.Pattern.compile("(?m)^\\s*background[-a-z]*\\s*:").matcher(block).find();
    }

    /** 只看真正的 border 声明，别被 box-sizing: border-box 误判。 */
    private static boolean hasBorder(String block) {
        return java.util.regex.Pattern.compile("(?m)^\\s*border[-a-z]*\\s*:").matcher(block).find();
    }

    private static double pxValue(String css, String token) {        int i = css.indexOf(token);
        assertTrue(i >= 0, "chat.css 里找不到 " + token);
        int semi = css.indexOf(';', i);
        String value = css.substring(i + token.length(), semi).trim();
        return Double.parseDouble(value.replace("px", "").trim());
    }

    @Test
    @DisplayName("G38：记录行铺满宽度且允许任意断行（AUI 只认祖先已用宽度，must 写 100% + border-box）")
    void recordLineStretchesAndWrapsAnywhere() throws IOException {
        String css = read(CHAT_CSS);
        String block = blockAfter(css, "#ya-log .ya-tool {");
        assertNotNull(block, "chat.css 里要有 #ya-log .ya-tool");
        assertTrue(block.contains("width: 100%"), "#ya-tool 要 width:100%：" + block);
        assertTrue(block.contains("box-sizing: border-box"), "box-sizing 不写，100% 会算上内边距：" + block);
        assertTrue(block.contains("align-self: stretch"), block);
        assertTrue(block.contains("white-space: pre-wrap"), block);
        assertTrue(block.contains("word-break: break-all"), "长中文标签要能在任意处断开：" + block);
        assertTrue(block.contains("overflow-wrap: break-word"), block);
        assertTrue(block.contains("font-size: var(--ya-font)"), "字号必须走 token（AuiPageCssTest 也钉）：" + block);
        assertTrue(block.contains("line-height: var(--ya-line)"), block);
        assertFalse(hasOwnHeight(block), "不许写死高度，折行就露不出来：" + block);
        assertFalse(block.contains("overflow: hidden"), "记录行自己不许裁剪，裁了就看不见全文：" + block);
        assertFalse(hasBackground(block), "记录行不要气泡底色：" + block);
        assertFalse(hasBorder(block), "记录行不要边框：" + block);
    }

    @Test
    @DisplayName("G38：按 360 面板 + 9px 字算 —— 最长一条记录折 2 行、行高 22px，不为 0")
    void longestRecordWrapsToTwoLinesInsideThePanel() throws IOException {
        String css = read(CHAT_CSS);
        double panelW = pxValue(css, "--ya-panel-w: ");
        double font = pxValue(css, "--ya-font: ");
        double line = pxValue(css, "--ya-line: ");
        double logPadX = 6;     // #ya-log { padding: 4px 6px } 左右各 6
        double toolPadX = 2;    // #ya-log .ya-tool { padding: 0 2px }
        double contentW = panelW - 2 * logPadX - 2 * toolPadX;

        // 一条记录最多装这些字：⚙ + 标签（截断到 32）+ " · " + 状态（失败时「失败：」+36 截断）
        int widestChars = 1 + ToolCallLog.LABEL_MAX_CHARS + 3 + ToolCallLog.STATE_MAX_CHARS;
        double widestPx = widestChars * font;
        long lines = (long) Math.ceil(widestPx / contentW);
        double height = lines * line;

        assertTrue(height > 0, "行高算出来是 0，等于没显示");
        assertTrue(lines >= 1 && lines <= 2, "最长一条折 " + lines + " 行（内容宽 " + contentW + "px、字宽合计 "
                + widestPx + "px），超过 2 行说明截断没生效");
        assertEquals(22.0, height, 0.001, "2 行 × 11px = 22px");

        // 窄窗口：854×480、GUI 缩放 2 → 427×240 的 GUI 坐标，360 的面板还塞得下
        double guiW = 854 / 2.0;
        assertTrue(panelW <= guiW, "面板 " + panelW + " 在缩放 2 的 854 宽窗口里塞不下（GUI 宽 " + guiW + "）");
    }

    @Test
    @DisplayName("G38：记录行画出来不是气泡（没有 ya-msg）、带全文 title、失败色偏红")
    void recordLineHtmlIsNotABubbleAndFailLineIsRed() throws IOException {
        ToolCallLog log = new ToolCallLog();
        log.onToolStart("set_recruit", "把我所有城改成征兵");
        log.onToolResult("set_recruit", false, "第 3 座城没权限");
        String html = log.entries().get(0).html();

        assertFalse(html.contains("ya-msg"), "别复用气泡样式：" + html);
        assertTrue(html.contains("class=\"ya-tool ya-tool-fail"), html);
        assertTrue(html.contains("title=\"把我所有城改成征兵 · 失败：第 3 座城没权限\""), "悬停要给全文：" + html);

        String css = read(CHAT_CSS);
        String failRule = blockAfter(css, "#ya-log .ya-tool.ya-tool-fail,");
        assertNotNull(failRule, "chat.css 里要有失败行的红色规则");
        assertTrue(failRule.contains("#f6c9c5"), failRule);
        int r = 0xf6;
        int g = 0xc9;
        int b = 0xc5;
        assertTrue(r > g && g > b, "失败色要偏红：#f6c9c5 的 R/G/B 不满足 R>G>B");
        assertTrue(r - g >= 30, "红色分量要明显压过绿色分量，否则看着不发红");
    }
}