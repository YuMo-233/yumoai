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

/**
 * Item 117：页面静态自检（不需要客户端）。
 *
 * <p>真机取证要占唯一 visual 槽，所以「三页都是 mode=gui」和「矮视口 HUD 收高」这两条
 * 先用读文件的方式钉死，改坏了立即红；真机门禁（117-G16/G17/G18/G20）再补实际读数。</p>
 *
 * <p>矮视口契约（2026-12-07 主人拍板）：GUI 视口高 &lt; 400（3 档 512×288、854×480@2 的 427×240
 * 都属这类）时，HUD 面板总高必须 ≤ 100 CSS px，只留 2 行历史 + 提示行，超出部分不画（不给滚动条）。</p>
 *
 * <p>字号契约：三个页面所有字号都必须走 {@code var(--ya-font)}，不许再出现硬编码 px ——
 * 计划卡片是 main 分支带进来的，原先按 14/15/12px 写，合并后必须跟 9px 统一。</p>
 */
class AuiPageCssTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";
    private static final List<String> PAGES =
            List.of("/yumoai-ai/pages/chat-screen.html", "/yumoai-ai/pages/chat-hud.html", "/yumoai-ai/pages/config.html");

    /**
     * 页面副本的版本闸门：{@code pages/version.txt} 与顶层 {@code yumoai-ai/version.txt} 必须同号。
     *
     * <p>上一轮真机就栽在这：改了 CSS 只把顶层版本号从 8 加到 9，{@code pages/version.txt} 停在 8，
     * 于是 {@code run/apricity/yumoai/ai/} 的旧副本一直没被覆盖，HUD 实测还是 380 宽。
     * 现在 {@code YumoAiRuntime.extractPages()} 改成逐文件 sha1 比对能自愈，这条测试守住版本号一端。</p>
     */
    @Test
    void pageVersionFilesAgree() throws IOException {
        String nested = read("/yumoai-ai/pages/version.txt").trim();
        String top = read("/yumoai-ai/version.txt").trim();
        assertFalse(nested.isEmpty(), "yumoai-ai/pages/version.txt 是空的");
        assertEquals(top, nested,
                "顶层 version.txt=" + top + " 与 pages/version.txt=" + nested + " 不同号，"
                        + "改了页面就得两边一起加，不然 run/apricity/yumoai/ai/ 会留旧副本");
    }

    @Test
    @DisplayName("三个页面都是 mode=gui，没有 mode=browser")
    void pagesUseGuiViewport() throws IOException {
        for (String page : PAGES) {
            String html = read(page);
            assertTrue(html.contains("mode=gui"), page + " 应该用 mode=gui");
            assertFalse(html.contains("mode=browser"), page + " 不该再出现 mode=browser");
        }
    }

    @Test
    @DisplayName("矮视口 HUD：@media (max-height: 400px) 把日志区压到 2 行、面板封顶 100")
    void compactHudMediaQueryOnShortViewport() throws IOException {
        String css = read(CHAT_CSS);
        String block = blockAfter(css, "@media (max-height: 400px)", CHAT_CSS);
        assertNotNull(block, "chat.css 里应有 @media (max-height: 400px)");

        assertTrue(block.contains("--ya-hud-log-h: 24px"), "矮视口日志区应是 2 行 = 24px，实际块：" + block);
        assertTrue(block.contains("max-height: 100px"), "矮视口面板总高应封顶 100px");
        assertTrue(block.contains("overflow-y: hidden"), "矮视口不该出滚动条：超出的行直接不画");

        // 级联顺序：覆盖必须写在高视口基准值之后，否则同特异性下会被 76px 盖回去。
        assertTrue(css.indexOf("--ya-hud-log-h: 76px") < css.indexOf("@media (max-height: 400px)"),
                "媒体查询要写在基础 token 之后");
    }

    @Test
    @DisplayName("矮视口 HUD 总高（含边框内边距与提示行）算出来 ≤ 100")
    void compactHudFitsUnderHundredCssPixels() throws IOException {
        String css = read(CHAT_CSS);
        String block = blockAfter(css, "@media (max-height: 400px)", CHAT_CSS);
        assertNotNull(block);

        int line = pxNear(css, "--ya-line: ", "行高");
        int logHeight = pxNear(block, "--ya-hud-log-h: ", "矮视口日志区高");
        int panelPaddingTopBottom = 3 * 2;
        int panelBorder = 2 * 2;
        int hintMarginTop = pxNear(css, "margin-top: 3px", "提示行上外边距");
        int hintPaddingTop = pxNear(css, "padding-top: 3px", "提示行上内边距");
        int hintBorder = 1;
        int cap = pxNear(block, "max-height: 100px", "面板总高上限");

        assertTrue(logHeight >= 2 * line, "2 行至少要放得下：" + logHeight + " < " + (2 * line));

        // 面板 = 上下边框 + 上下内边距 + 日志区 + 提示行（上外边距 / 上内边距 / 上边框 / 一行字）
        int total = panelBorder + panelPaddingTopBottom
                + logHeight
                + hintMarginTop + hintPaddingTop + hintBorder + line;
        assertTrue(total <= cap, "矮视口 HUD 总高 " + total + " 超过硬上限 " + cap);
    }

    @Test
    @DisplayName("所有字号都走 var(--ya-font)，没有硬编码 px 字号")
    void everyFontSizeUsesToken() throws IOException {
        for (String sheet : List.of(CHAT_CSS, "/yumoai-ai/pages/config.css")) {
            String css = read(sheet);
            Matcher hardcoded = Pattern.compile("font-size\\s*:\\s*\\d").matcher(css);
            if (hardcoded.find()) {
                int from = Math.max(0, hardcoded.start() - 40);
                int to = Math.min(css.length(), hardcoded.end() + 10);
                throw new AssertionError(sheet + " 里有硬编码字号：" + css.substring(from, to));
            }
        }
    }

    @Test
    @DisplayName("计划卡片按 9px 契约收口，卡片总高不挤掉输入行")
    void planCardFollowsCompactContract() throws IOException {
        String css = read(CHAT_CSS);
        String card = blockAfter(css, "#ya-plan {", CHAT_CSS);
        assertNotNull(card, "chat.css 里要有 #ya-plan");
        assertTrue(card.contains("font-size: var(--ya-font)"), "#ya-plan 字号要走 token");
        int cardHeight = pxNear(card, "max-height: ", "#ya-plan 高度上限");
        // 面板 250 = 标题 16 + 日志（最少 3 行 = 33）+ 卡片 96 + 状态 15 + 输入行 24 + 边框内边距，
        // 卡片 96 是「摘要 + 4 行步骤 + 两个按钮」的量，再大就会把 #ya-log 压到 0。
        assertTrue(cardHeight <= 96, "计划卡片高 " + cardHeight + " 太大，会把聊天记录挤没");

        String steps = blockAfter(css, "#ya-plan-steps {", CHAT_CSS);
        assertNotNull(steps, "chat.css 里要有 #ya-plan-steps");
        assertTrue(steps.contains("font-size") == false || !steps.contains("font-size: 12px"),
                "步骤区不该再有 12px 字号");

        String toggle = read("/yumoai-ai/pages/chat-screen.html");
        assertTrue(toggle.contains("id=\"ya-plan\""), "chat-screen.html 要有计划卡片容器");
        assertTrue(toggle.contains("id=\"ya-plan-confirm\"") && toggle.contains("id=\"ya-plan-cancel\""),
                "计划卡片要有确认 / 取消两个按钮");
    }

    @Test
    @DisplayName("HUD 宽 320、底边给快捷栏让位（CSS 写 26、Java 侧下限同值）")
    void hudWidthAndHotbarClearance() throws IOException {
        String css = read(CHAT_CSS);
        int width = pxNear(css, "--ya-hud-w: ", "HUD 面板宽");
        assertTrue(width == 320, "HUD 宽应等于原版聊天框宽 320，实际 " + width);

        int bottom = pxNear(css, "--ya-hud-bottom: ", "HUD 底边留白");
        // 快捷栏 22 高 + 4 留白 = 26；底边比这个还小就会被快捷栏压住。
        assertTrue(bottom >= 26, "HUD 底边留白 " + bottom + " < 26，会压到快捷栏");

        String panel = blockAfter(css, ".ya-hud-panel {", CHAT_CSS);
        assertNotNull(panel, "chat.css 里要有 .ya-hud-panel");
        assertTrue(panel.contains("bottom: var(--ya-hud-bottom)"),
                "面板要真的用上 --ya-hud-bottom：" + panel);
        assertTrue(panel.contains("width: min(var(--ya-hud-w), calc(100vw - 8px))"),
                "宽度要按视口收窄");

        // Java 侧写的 inline style 优先级高于样式表，所以下限必须在代码里也兜一遍。
        assertTrue(YumoAiUi.HUD_BOTTOM_CLEARANCE_PX >= 26,
                "positionHud 的下边下限 " + YumoAiUi.HUD_BOTTOM_CLEARANCE_PX + " < 26");
        assertTrue(YumoAiUi.HUD_BOTTOM_CLEARANCE_PX == bottom,
                "CSS 与 Java 的下边留白要一致：" + bottom + " vs " + YumoAiUi.HUD_BOTTOM_CLEARANCE_PX);
    }

    // ------------------------------------------------------------------ 工具

    private static String read(String resource) throws IOException {
        try (InputStream in = AuiPageCssTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "缺少资源 " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 取 `header { ... }` 里的块内容（按花括号配对，能吃掉嵌套规则）。 */
    private static String blockAfter(String css, String header, String name) {
        int at = css.indexOf(header);
        if (at < 0) {
            return null;
        }
        int open = css.indexOf('{', at);
        if (open < 0) {
            return null;
        }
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
        throw new AssertionError(name + " 的花括号没闭合");
    }

    /** 读 `--ya-line: 11px` 这种声明里的数字（从 needle 所在位置往后取第一个 px 值）。 */
    private static int pxNear(String text, String needle, String label) {
        int at = text.indexOf(needle);
        if (at < 0) {
            throw new AssertionError("找不到 " + label + "：" + needle);
        }
        Matcher matcher = Pattern.compile("(\\d+)px").matcher(text.substring(at));
        if (!matcher.find()) {
            throw new AssertionError(label + " 不是 px：" + needle);
        }
        return Integer.parseInt(matcher.group(1));
    }
}
