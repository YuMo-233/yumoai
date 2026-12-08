package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 小形态（modal-tiny / modal-small）文字适配的静态门禁，对应 G-TINY-03 / G-TINY-04。
 *
 * <p>为什么这些必须是静态门禁而不是像素判据：云端判据只量矩形（面板、按钮、页脚的
 * x/y/w/h），量不到「按钮里那两个字是不是被拆成了两行」。本轮三处病象里，
 * 「保存被裁」「空态右缘被裁」还能靠矩形咬住，「启动→启/动」只能靠样式表咬住——
 * 只要规则块里没有 {@code white-space: nowrap}，AUI 迟早会挑一个字折行。</p>
 *
 * <p>G-TINY-05（无改名）也在这一份里：id 列表写死，少一个就红。</p>
 */
class AuiTinyTextTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";
    private static final String CONFIG_CSS = "/yumoai-ai/pages/config.css";
    private static final String CONFIG_HTML = "/yumoai-ai/pages/config.html";
    private static final String CHAT_HTML = "/yumoai-ai/pages/chat-screen.html";

    /** 三页共用的 id；改版可以挪位置、加 class，但这批名字不许消失。 */
    private static final String[] REQUIRED_IDS = {
            "ya-config-close", "ya-port", "ya-engine-start", "ya-engine-restart", "ya-save",
            "ya-config-status", "ya-input", "ya-send", "ya-close", "ya-log", "ya-status",
    };

    // ---------------------------------------------------------------- G-TINY-03

    @Test
    @DisplayName("G-TINY-03a 设置页页脚是面板的直接子元素，不在滚动区里面")
    void configFooterIsOutsideScroll() throws IOException {
        String html = read(CONFIG_HTML);

        int scrollOpen = indexOfClassDiv(html, "ya-config-scroll");
        assertTrue(scrollOpen >= 0, "config.html 里找不到 <div class=\"ya-config-scroll\">");
        int scrollClose = matchingDivEnd(html, scrollOpen);
        assertTrue(scrollClose > scrollOpen, "config.html 的 .ya-config-scroll 没有配对的 </div>");

        int footerOpen = indexOfClassDiv(html, "ya-config-footer");
        // 页脚没有独立 id，只能按 class 找；indexOfClassDiv 用 class 属性整词匹配。
        assertTrue(footerOpen >= 0, "config.html 里找不到 <div class=\"ya-config-footer\">");

        assertFalse(footerOpen > scrollOpen && footerOpen < scrollClose,
                "G-TINY-03a：.ya-config-footer 不能是 .ya-config-scroll 的后代（它必须跟 header 一样是"
                        + " .ya-config-panel 的直接子元素，否则面板只有 128 高时页脚会被滚动内容顶出面板）。"
                        + " footer@" + footerOpen + " scroll=[" + scrollOpen + "," + scrollClose + "]");

        // 再确认它在面板里面：面板的 div 区间要包住页脚。
        int panelOpen = indexOfClassDiv(html, "ya-config-panel");
        assertTrue(panelOpen >= 0, "config.html 里找不到 <div class=\"ya-config-panel\">");
        int panelClose = matchingDivEnd(html, panelOpen);
        assertTrue(footerOpen > panelOpen && footerOpen < panelClose,
                "G-TINY-03a：.ya-config-footer 必须在 .ya-config-panel 之内");
    }

    @Test
    @DisplayName("G-TINY-03b 设置页页脚不再用 position: sticky")
    void configFooterIsNotSticky() throws IOException {
        String css = read(CONFIG_CSS);
        String footer = blockAfter(css, ".ya-config-footer {", CONFIG_CSS);
        assertNotNull(footer, "config.css 里要有 .ya-config-footer 规则块");
        assertFalse(footer.contains("position: sticky"),
                "G-TINY-03b：页脚既然已经移出滚动区，就不该再 sticky（sticky 在容器高度不足时"
                        + "保证不了可见性，正是「保存」被裁的根因）：" + footer);
        assertTrue(footer.contains("flex: 0 0 auto"),
                "G-TINY-03b：页脚要 flex: 0 0 auto（不参与压缩，高度按内容）：" + footer);
    }

    // ---------------------------------------------------------------- G-TINY-04

    @Test
    @DisplayName("G-TINY-04a 面板按钮钉死 white-space: nowrap，中文不许被拆行")
    void buttonsNeverWrapText() throws IOException {
        String css = read(CHAT_CSS);
        String button = blockAfter(css, ".ya-panel .button,", CHAT_CSS);
        assertNotNull(button, "chat.css 里要有 .ya-panel .button / .ya-config-panel .button 规则块");
        assertTrue(button.contains("white-space: nowrap"),
                "G-TINY-04a：按钮必须 white-space: nowrap，否则 200 宽面板会把「启动」压成「启/动」：" + button);
        assertTrue(css.contains(".ya-config-panel .button"),
                "G-TINY-04a：同一条规则要同时覆盖设置页按钮（.ya-config-panel .button）");
    }

    @Test
    @DisplayName("G-TINY-04b 小形态下控件行允许整块换行，按钮不被压窄")
    void smallFormsWrapRowInsteadOfSqueezing() throws IOException {
        String css = read(CONFIG_CSS);
        for (String form : new String[] {"form-modal-small", "form-modal-tiny"}) {
            String row = blockAfter(css, "body." + form + " .ya-row {", CONFIG_CSS);
            // 两个选择器写在同一条规则里，blockAfter 命中第一个；漏了第二个也要红。
            if (row == null) {
                row = blockAfter(css, "body." + form + " .ya-row,", CONFIG_CSS);
            }
            assertNotNull(row, "G-TINY-04b：config.css 里缺 body." + form + " .ya-row 的小形态规则");
            assertTrue(row.contains("flex-wrap: wrap"),
                    "G-TINY-04b：body." + form + " .ya-row 必须 flex-wrap: wrap（放不下就整块换行，"
                            + "而不是把按钮压成两行字）：" + row);
        }
        String button = blockAfter(css, "body.form-modal-tiny .ya-row .button {", CONFIG_CSS);
        if (button == null) {
            button = blockAfter(css, "body.form-modal-tiny .ya-row .button,", CONFIG_CSS);
        }
        assertNotNull(button, "G-TINY-04b：config.css 里缺小形态按钮 .button 规则");
        assertTrue(button.contains("flex: 0 0 auto"),
                "G-TINY-04b：小形态按钮要 flex: 0 0 auto（不吃压缩）：" + button);
    }

    @Test
    @DisplayName("G-TINY-04c 空态引导语铺满日志区宽度并在内部折行")
    void emptyHintWrapsInsideLog() throws IOException {
        String css = read(CHAT_CSS);
        String empty = blockAfter(css, "#ya-log .ya-empty {", CHAT_CSS);
        assertNotNull(empty, "chat.css 里要有 #ya-log .ya-empty 规则块");
        assertTrue(empty.contains("width: 100%"), "G-TINY-04c：空态要 width: 100%（自然宽度会超出日志区被裁）：" + empty);
        assertTrue(empty.contains("box-sizing: border-box"),
                "G-TINY-04c：width:100% 必须配 box-sizing: border-box（否则内边距撑破日志区）：" + empty);
        assertTrue(empty.contains("align-self: stretch"),
                "G-TINY-04c：空态要 align-self: stretch（居中交给 text-align）：" + empty);
        assertFalse(empty.contains("white-space: nowrap"),
                "G-TINY-04c：空态必须允许折行，不许 nowrap：" + empty);
        assertTrue(empty.contains("word-break: break-all") || empty.contains("overflow-wrap: break-word"),
                "G-TINY-04c：中文长句要有断行策略（word-break: break-all / overflow-wrap: break-word）：" + empty);
    }

    @Test
    @DisplayName("G-TINY-04d 标签可收缩并自带省略号，不再钉死 56px")
    void labelsCanShrink() throws IOException {
        String css = read(CONFIG_CSS);
        String label = blockAfter(css, ".ya-label {", CONFIG_CSS);
        assertNotNull(label, "config.css 里要有 .ya-label 规则块");
        assertFalse(label.contains("min-width: 56px"),
                "G-TINY-04d：标签不许再钉死 min-width: 56px（小面板里会把按钮挤没）：" + label);
        assertTrue(label.contains("flex: 0 1 auto"), "G-TINY-04d：标签要 flex: 0 1 auto（可收缩）：" + label);
        assertTrue(label.contains("text-overflow: ellipsis"),
                "G-TINY-04d：收缩后要省略号收口，不许把标签也折成两行：" + label);
    }

    // ---------------------------------------------------------------- G-TINY-05

    @Test
    @DisplayName("G-TINY-05 页面原有 id 一个都没少")
    void pageIdsArePreserved() throws IOException {
        StringBuilder all = new StringBuilder();
        all.append(read(CONFIG_HTML)).append('\n');
        all.append(read(CHAT_HTML)).append('\n');

        List<String> missing = new ArrayList<>();
        for (String id : REQUIRED_IDS) {
            if (!all.toString().contains("id=\"" + id + "\"")) {
                missing.add(id);
            }
        }
        assertTrue(missing.isEmpty(), "G-TINY-05：这些 id 在 pages/*.html 里消失了：" + missing);
    }

    // ------------------------------------------------------------------ 工具

    private static String read(String resource) throws IOException {
        try (InputStream in = AuiTinyTextTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "类路径上找不到 " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 找 class 恰好含 {@code cls} 的那个 <div>，返回它的起始下标。 */
    private static int indexOfClassDiv(String html, String cls) {
        Matcher m = Pattern.compile("<div\\b[^>]*class=\"([^\"]*)\"").matcher(html);
        while (m.find()) {
            for (String token : m.group(1).trim().split("\\s+")) {
                if (token.equals(cls)) {
                    return m.start();
                }
            }
        }
        return -1;
    }

    /** 从某个 <div 起始位置往后数配对，返回与它配对的 </div> 的结束下标。 */
    private static int matchingDivEnd(String html, int divStart) {
        Matcher m = Pattern.compile("<div\\b|</div>").matcher(html);
        m.region(divStart, html.length());
        int depth = 0;
        while (m.find()) {
            if (m.group().startsWith("</")) {
                depth--;
                if (depth == 0) {
                    return m.end();
                }
            } else {
                depth++;
            }
        }
        return -1;
    }

    /** 取 `header { ... }` 里的块内容（按花括号配对）。 */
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
        return null;
    }
}
