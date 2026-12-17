package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.model.PngSize;
import com.yumo233.yumoai.core.YumoAiHistory;

/**
 * G-AICORE-65 / 66：气泡中文换行（Item 187）。
 *
 * <p>缺陷现象（云端真机截图）：玩家气泡的字写到右缘被切、后半句没画出来；AI 气泡的字跑出圆角边、
 * 压在面板底色上。根因在 AUI 1.3.2：折行宽由 {@code Text.resolveWrapWidth} 定，
 * 它只认<b>显式 width</b>，{@code max-width} 不参与 —— 气泡只写了 {@code max-width: 68%}，
 * 于是盒子被收到 68%、文字却按整行宽折，画到盒子外面去。</p>
 *
 * <p>所以修法分两层，两边各管一半，这里各钉几条：</p>
 * <ul>
 *   <li><b>Java 层</b>（{@link BubbleSizing}）：按消息区内容宽 × 68% / 86% 算出裸 px 上限，
 *       短句按内容收缩、长句顶到上限，写进气泡的内联 {@code width}；</li>
 *   <li><b>CSS 层</b>：{@code white-space: normal}（AUI 的折行开关）+ {@code word-break: break-all}
 *       （西文长串兜底）+ 不写死高度（否则折出来的行会被内容高截掉）。</li>
 * </ul>
 *
 * <p>云端真机读数（气泡内文字行宽 vs 气泡内容宽）见 {@code docs/reports/item187-bubble-wrap.md}。</p>
 */
class BubbleWrapTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";

    /** 360 面板：`#ya-log` 左右各 8px 内边距，内容宽 344；再减滚动条预留，取 342 保守算。 */
    private static final int LOG_CONTENT = 342;

    /** 一串够长、一定能顶到上限的中文（每字约 9px，40 字 = 360px > 86% 的 294px）。 */
    private static final String LONG_CN =
            "把这条规矩记一下以后每次改完城防都要顺手把城门关上不然晚上刷怪的时候村民会往外面跑上次就是没关门丢了两个村民";

    private static String read(String path) throws IOException {
        try (InputStream in = BubbleWrapTest.class.getResourceAsStream(path)) {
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
        int depth = 0;
        for (int i = open; i < css.length(); i++) {
            char c = css.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return css.substring(open + 1, i);
                }
            }
        }
        return null;
    }

    /** 假度量：中文每字 9px（和 {@code --ya-font: 9px} 同一套），西文每字 6px。 */
    private static int fakeWidth(String text) {
        int widest = 0;
        for (String line : text.split("\n", -1)) {
            int w = 0;
            for (int i = 0; i < line.length(); i++) {
                w += line.charAt(i) < 0x2E80 ? 6 : 9;
            }
            widest = Math.max(widest, w);
        }
        return widest;
    }

    private static BubbleSizing sizing() {
        return BubbleSizing.of(
                BubbleSizing.maxWidthFor(ChatLogHtml.BUBBLE_WIDTH_RATIO, LOG_CONTENT),
                BubbleSizing.maxWidthFor(ChatLogHtml.OTHER_BUBBLE_WIDTH_RATIO, LOG_CONTENT),
                BubbleWrapTest::fakeWidth);
    }

    private static String styleOf(String html, String rowClass) {
        // <div class="ya-row ya-self"><div class="ya-bubble" style="width:232px">
        Pattern p = Pattern.compile(
                "<div class=\"ya-row " + Pattern.quote(rowClass) + "\"><div class=\"ya-bubble\"(?: style=\"([^\"]*)\")?>");
        Matcher m = p.matcher(html);
        assertTrue(m.find(), "找不到 " + rowClass + " 的气泡：" + html);
        return m.group(1);
    }

    private static int widthOf(String style) {
        assertNotNull(style, "这段气泡该带内联宽度，实际没有");
        Matcher m = Pattern.compile("width:(\\d+)px").matcher(style);
        assertTrue(m.find(), "内联样式里没有裸 px 宽度（不能是百分比）：" + style);
        return Integer.parseInt(m.group(1));
    }

    // --------------------------------------------------------------- 百分比换算

    @Test
    @DisplayName("G65：68% / 86% 按消息区内容宽折成裸 px（向下取整），不是把 68 当像素")
    void ratioTurnsIntoRawPixels() {
        assertEquals(232, BubbleSizing.maxWidthFor(0.68, LOG_CONTENT), "0.68 × 342 = 232.56 → 232");
        assertEquals(294, BubbleSizing.maxWidthFor(0.86, LOG_CONTENT), "0.86 × 342 = 294.12 → 294");

        // 面板还没排版时一律回 0，交给 CSS 兜底，别下发 width:0px 把气泡压没。
        assertEquals(0, BubbleSizing.maxWidthFor(0.68, 0));
        assertEquals(0, BubbleSizing.maxWidthFor(0, LOG_CONTENT));
        assertEquals(0, BubbleSizing.maxWidthFor(-0.68, LOG_CONTENT));

        // AUI 对 width:68% 取的是数值前缀 68（CssLength.numberValue），所以这个换算必须做在 Java 侧。
        assertTrue(sizing().measured(), "有内容宽 + 有度量 = 量到了");
        assertFalse(BubbleSizing.NONE.measured(), "空实现 = 没量到");
        assertEquals("", BubbleSizing.NONE.key(), "没量到不参与指纹");
        assertEquals("232x294", sizing().key(), "量到了就进指纹（空间变了要重画）");
    }

    @Test
    @DisplayName("G65：超长中文顶到上限，短句按内容收缩（不会整条拉成通栏色块）")
    void longTextHitsCapShortTextShrinks() {
        BubbleSizing s = sizing();
        assertEquals(232, s.widthPx(LONG_CN, true), "玩家气泡超长 → 68% 上限");
        assertEquals(294, s.widthPx(LONG_CN, false), "AI 气泡超长 → 86% 上限");

        // 「好」= 9px + 内边距边框 20 + 余量 2 = 31，远小于上限。
        assertEquals(31, s.widthPx("好", true));
        assertEquals(9 + BubbleSizing.BUBBLE_INSET + 2, s.widthPx("好", false), "短句两侧算法一致");

        // 空文本 / 没量到 → 0（调用方据此不下发宽度）。
        assertEquals(0, s.widthPx("", true));
        assertEquals(0, s.widthPx(null, true));
        assertEquals(0, BubbleSizing.NONE.widthPx(LONG_CN, true));
        assertEquals("", BubbleSizing.NONE.inlineStyle(LONG_CN, true), "没量到就不下发内联宽度");
    }

    @Test
    @DisplayName("G65：多行文本按最长行量（不然换行那句会被当成一行超长句）")
    void multiLineMeasuresTheLongestLine() {
        BubbleSizing s = sizing();
        String longest = "把这条规矩记一下";
        String twoLines = "短句\n" + longest;
        assertEquals(s.widthPx(longest, true), s.widthPx(twoLines, true),
                "多行取最长行的宽，跟单行同长的那句一致");
        assertTrue(s.widthPx(twoLines, true) < s.widthPx(LONG_CN, true),
                "没顶到上限的那句，宽度要真的比超长句窄");
    }

    // --------------------------------------------------------------- 两侧对齐 / 不越界

    @Test
    @DisplayName("G66：玩家气泡靠右、AI 靠左，宽度都不超过各自上限，也不会超出消息区内容宽")
    void bothSidesStayInside() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser(LONG_CN);
        h.addAssistant(LONG_CN + "，然后等他们走开我再试一次");
        BubbleSizing s = sizing();
        String html = ChatLogHtml.build(h.snapshot(), null, null, "", "", List.<ToolCallLog.Entry>of(),
                "", PhotoSizing.NONE, s);

        int self = widthOf(styleOf(html, "ya-self"));
        int other = widthOf(styleOf(html, "ya-other"));
        assertTrue(self <= s.selfMaxWidth(), "玩家气泡 " + self + "px 超过 68% 上限 " + s.selfMaxWidth());
        assertTrue(other <= s.otherMaxWidth(), "AI 气泡 " + other + "px 超过 86% 上限 " + s.otherMaxWidth());
        assertTrue(self < other, "谁也长不过 AI 的上限：68% < 86%");
        assertTrue(other <= LOG_CONTENT, "AI 气泡再宽也不能超出消息区内容宽");

        // 左右靠行容器的 justify-content 分，不是靠气泡自己 margin（G53 那条继续守着）。
        String css = readUnchecked();
        String row = blockAfter(css, "#ya-log .ya-row {");
        assertNotNull(row, "chat.css 里要有 #ya-log .ya-row");
        assertTrue(row.contains("display: flex") && row.contains("width: 100%"), "行容器吃满宽度：" + row);
        String selfRow = blockAfter(css, "#ya-log .ya-row.ya-self {");
        assertNotNull(selfRow, "chat.css 里要有 .ya-row.ya-self");
        assertTrue(selfRow.contains("justify-content: flex-end"), "玩家靠右：" + selfRow);
    }

    @Test
    @DisplayName("G65：量不到空间时不写内联宽度（退回 CSS max-width 兜底，绝不写 width:0）")
    void unmeasuredFallsBackToCss() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("在吗");
        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        assertEquals(null, styleOf(html, "ya-self"), "没量到空间时气泡不带内联宽度：" + html);
        assertFalse(html.contains("width:0px"), "任何时候都不许下发 0 宽：" + html);
    }

    // --------------------------------------------------------------- CSS 契约

    @Test
    @DisplayName("G65：气泡与工具块的文字都走 normal + break-all，且不许写死高度")
    void cssOpensTheWrappingSwitch() {
        String css = readUnchecked();

        String bubble = blockAfter(css, "#ya-log .ya-bubble {");
        assertNotNull(bubble, "chat.css 里要有 #ya-log .ya-bubble");
        assertTrue(bubble.contains("white-space: normal"),
                "AUI 只在 normal/pre-wrap/pre-line/break-spaces 下允许软换行：" + bubble);
        assertFalse(bubble.contains("white-space: pre-wrap"), "pre-wrap 会保留模板空白，改用 normal + <br>：" + bubble);
        assertTrue(bubble.contains("word-break: break-all"), "西文长串也要能断：" + bubble);
        assertTrue(bubble.contains("max-width: 68%"), "Java 没量到时的兜底上限：" + bubble);
        assertFalse(Pattern.compile("(?m)^\\s*height\\s*:").matcher(bubble).find(),
                "气泡高度必须随内容长高，写死就会把第二行裁掉：" + bubble);

        String otherBubble = blockAfter(css, "#ya-log .ya-row.ya-other .ya-bubble,");
        assertNotNull(otherBubble, "AI 气泡那条要单独一块");
        assertTrue(otherBubble.contains("max-width: 86%"), "AI 侧 86% 兜底：" + otherBubble);

        // 工具调用三段块：正文标签与深底结果区都要能折行，头行仍是单行省略号。
        String tool = blockAfter(css, "#ya-log .ya-tool {");
        assertNotNull(tool, "chat.css 里要有 #ya-log .ya-tool");
        assertTrue(tool.contains("white-space: normal"), "工具块文字要能换行：" + tool);
        assertTrue(tool.contains("word-break: break-all"), tool);
        assertFalse(Pattern.compile("(?m)^\\s*height\\s*:").matcher(tool).find(),
                "工具块高度随内容长高：" + tool);

        String label = blockAfter(css, "#ya-log .ya-tool .ya-tool-label {");
        assertNotNull(label, "工具块要有正文标签规则");
        assertTrue(label.contains("white-space: normal") && label.contains("word-break: break-all"),
                "正文标签也要换行：" + label);

        String result = blockAfter(css, "#ya-log .ya-tool .ya-tool-result {");
        assertNotNull(result, "工具块要有结果区规则");
        assertTrue(result.contains("white-space: normal") && result.contains("word-break: break-all"),
                "结果区也要换行：" + result);

        String head = blockAfter(css, "#ya-log .ya-tool .ya-tool-head {");
        assertNotNull(head, "工具块要有头行规则");
        assertTrue(head.contains("white-space: nowrap") && head.contains("text-overflow: ellipsis"),
                "头行保持单行省略：" + head);
    }

    @Test
    @DisplayName("G65：Java 的 68% / 86% 与 chat.css 两条 max-width 是同一组数")
    void ratiosMatchTheStylesheet() {
        String css = readUnchecked();
        String bubble = blockAfter(css, "#ya-log .ya-bubble {");
        Matcher m = Pattern.compile("max-width:\\s*([0-9.]+)%").matcher(bubble);
        assertTrue(m.find(), "气泡块里要有一条百分比上限：" + bubble);
        assertEquals(ChatLogHtml.BUBBLE_WIDTH_RATIO * 100, Double.parseDouble(m.group(1)), 1e-9,
                "玩家气泡 68% 两边要一致");

        String otherBubble = blockAfter(css, "#ya-log .ya-row.ya-other .ya-bubble,");
        Matcher m2 = Pattern.compile("max-width:\\s*([0-9.]+)%").matcher(otherBubble);
        assertTrue(m2.find(), "AI 气泡块里要有一条百分比上限：" + otherBubble);
        assertEquals(ChatLogHtml.OTHER_BUBBLE_WIDTH_RATIO * 100, Double.parseDouble(m2.group(1)), 1e-9,
                "AI 气泡 86% 两边要一致");
    }

    @Test
    @DisplayName("G65：内边距 + 边框的横向占位与 CSS 的 padding: 7px 9px / border: 1px 对得上")
    void insetMatchesTheStylesheet() {
        String bubble = blockAfter(readUnchecked(), "#ya-log .ya-bubble {");
        assertNotNull(bubble);
        assertTrue(bubble.contains("padding: 7px 9px"), "左右各 9px：" + bubble);
        assertTrue(bubble.contains("border: 1px solid"), "左右各 1px：" + bubble);
        assertEquals(9 * 2 + 1 * 2, BubbleSizing.BUBBLE_INSET, "BUBBLE_INSET 要跟着 CSS 改");
        assertTrue(bubble.contains("box-sizing: border-box"),
                "border-box 下 width 才是外框宽，BUBBLE_INSET 这个算法才成立：" + bubble);
    }

    // --------------------------------------------------------------- 换行文本

    @Test
    @DisplayName("G65：气泡里的硬换行变成 <br>（normal 会把 \\n 折成空格）")
    void hardBreaksSurviveAsBr() {
        YumoAiHistory h = new YumoAiHistory();
        h.addAssistant("第一行\n第二行");
        String html = ChatLogHtml.build(h.snapshot(), null, null, "", "", List.<ToolCallLog.Entry>of(),
                "", PhotoSizing.NONE, sizing());
        assertTrue(html.contains("第一行<br>第二行"), "硬换行要变成 <br>：" + html);
    }

    @Test
    @DisplayName("G65：照片气泡的说明文字跟图片同宽（不然它会按整行宽折、跑出图片右边）")
    void photoCaptionTakesThePhotoWidth() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser(LONG_CN, "photos/shot-1-1.png");
        // 原图 1000x400 → 按 68% 上限 232 缩到 232x93。
        PhotoSizing photos = PhotoSizing.of(232, 400, path -> new PngSize.Size(1000, 400));
        String html = ChatLogHtml.build(h.snapshot(), null, null, "", "", List.<ToolCallLog.Entry>of(),
                "", photos, sizing());

        assertTrue(html.contains("class=\"ya-photo\"") && html.contains("width:232px;height:93px"),
                "图片仍按原图比例缩：" + html);
        Matcher m = Pattern.compile("<div class=\"ya-photo-caption\" style=\"width:(\\d+)px\">").matcher(html);
        assertTrue(m.find(), "说明文字要有内联宽度（跟图片同宽）：" + html);
        assertEquals(232, Integer.parseInt(m.group(1)), "caption 宽度 = 图片宽度");
    }

    // --------------------------------------------------------------- 行高（截行数）

    @Test
    @DisplayName("G65：气泡行高是整数 px，AUI 按 floor(内容高/行高) 截行时不会少画一行")
    void lineHeightIsIntegralSoNoLineIsDropped() {
        String bubble = blockAfter(readUnchecked(), "#ya-log .ya-bubble {");
        assertNotNull(bubble, "chat.css 里要有 #ya-log .ya-bubble");
        Matcher m = Pattern.compile("line-height:\\s*(\\d+(?:\\.\\d+)?)(px)?").matcher(bubble);
        assertTrue(m.find(), "气泡块里要有 line-height：" + bubble);
        assertEquals("px", m.group(2), "行高要写 px（无单位会被 AUI 当成字号倍数，乘出小数）：" + bubble);
        double lineHeight = Double.parseDouble(m.group(1));

        // AUI 的 Element.resolveRenderedLines：heightLineCount = floor(内容高 / lineHeight)。
        // 内容高 = 行数 × 行高（padding 上下各 7px、边框上下各 1px 在 innerSize 里已经减掉）。
        // 行高不是整数、或者整数乘出来的高再除回去带浮点尾巴，floor 就会把最后一行吃掉。
        for (int lines = 1; lines <= 6; lines++) {
            double contentHeight = lines * lineHeight;
            int visible = (int) Math.floor(contentHeight / lineHeight);
            assertEquals(lines, visible,
                    lines + " 行的气泡要能画出 " + lines + " 行（行高 " + lineHeight + "px）");
        }

        // 反例守门：1.35 这种倍数在 9px 字号下是 12.15px。真机上气泡高 = 行数×行高 + 上下内边距 14
        // + 上下边框 2，再减回 16 才拿到内容高，这一来一回会带浮点尾巴：2 行算出 24.299999999999997，
        // 除回去是 1.9999999999999998，floor 成 1 —— 第二行整行画不出来，这就是要防的坑。
        double bad = 9 * 1.35;
        double badContent = (2 * bad + 7 * 2 + 1 * 2) - 7 * 2 - 1 * 2;
        assertEquals(1, (int) Math.floor(badContent / bad), "12.15px 行高下 2 行只剩 1 行，是本用例的反例基线");
    }

    // --------------------------------------------------------------- 指纹

    @Test
    @DisplayName("G65：气泡宽度进内容指纹（空间变了要重画，否则停在旧折行宽上）")
    void widthIsPartOfTheKey() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("在吗");
        BubbleSizing narrow = BubbleSizing.of(100, 150, BubbleWrapTest::fakeWidth);
        BubbleSizing wide = BubbleSizing.of(232, 294, BubbleWrapTest::fakeWidth);
        String a = ChatLogHtml.key(h.snapshot(), null, null, "", null, PhotoSizing.NONE, narrow);
        String b = ChatLogHtml.key(h.snapshot(), null, null, "", null, PhotoSizing.NONE, wide);
        String c = ChatLogHtml.key(h.snapshot(), null, null, "", null, PhotoSizing.NONE, narrow);
        assertFalse(a.equals(b), "宽度变了指纹必须变：" + a);
        assertEquals(a, c, "宽度没变指纹不该变（别每帧重画）");
    }

    private static String readUnchecked() {
        try {
            return read(CHAT_CSS);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
