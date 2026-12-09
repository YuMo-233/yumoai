package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * G-AICORE-67：输入条焦点态的样式契约（Item 187 绿框）。
 *
 * <p>绿框不是我们加的，是 Ore 主题 {@code .ore-theme .form-input:focus}（ore.css:462-467）在
 * 输入框自身上画的 2px 直角 outline（{@code --green} = #3c8527）。改法是把这圈关掉，改画在
 * 有 16px 圆角的胶囊 {@code .ya-input-row} 上，颜色取我们自己的强调色。</p>
 *
 * <p>这里锁的是「样式表现状」——CSS 文本能证明的只有这些：权重足够压过主题的 id 选择器、
 * 焦点伪类挂在胶囊上、圈的颜色和偏移、没有残留的主题绿。伪类到底命不命中、圈是不是真的
 * 跟着圆角画出来，只能靠运行时探针（{@code /yumoai uirects} 的 {@code uifocus} 行）量。</p>
 */
class InputFocusStyleTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";
    private static final String CHAT_HTML = "/yumoai-ai/pages/chat-screen.html";

    @Test
    @DisplayName("输入框自己永远不画 outline（压过主题的 .form-input:focus）")
    void inputNeverDrawsItsOwnOutline() {
        String css = stripComments(read(CHAT_CSS));
        String input = blockAfter(css, "\n#ya-input {");
        assertNotNull(input, "chat.css 里找不到 #ya-input 规则块");
        assertTrue(Pattern.compile("outline:\\s*none").matcher(input).find(),
                "#ya-input 必须无条件 outline: none，否则主题的直角绿框还在：" + input);
        // id 选择器 (1,0,0) 压过主题 `.ore-theme .form-input:focus` 的 (0,3,0)：
        // 只要这条规则存在，不需要 :focus 变体，也不用管状态。
        assertFalse(input.contains(":focus"), "#ya-input 不需要 ::focus 变体，id 权重已经够：" + input);
    }

    @Test
    @DisplayName("焦点圈画在有 16px 圆角的胶囊上，且跟着圆角走")
    void focusRingLivesOnTheRoundedCapsule() {
        String css = stripComments(read(CHAT_CSS));
        String row = blockAfter(css, ".ya-screen .ya-input-row {");
        assertNotNull(row, "找不到 .ya-input-row 规则块");
        assertTrue(Pattern.compile("border-radius:\\s*16px").matcher(row).find(),
                "胶囊必须保留 16px 圆角，焦点圈才有形状可贴：" + row);

        assertTrue(Pattern.compile("border:\\s*1px solid").matcher(row).find(),
                "胶囊自身边框固定 1px，焦点态不许把它加粗：" + row);

        String ring = blockAfter(css, ".ya-screen .ya-input-row:focus-within {");
        assertNotNull(ring, "焦点圈必须用 .ya-input-row:focus-within 挂在胶囊上：" + css);
        assertTrue(Pattern.compile("outline:\\s*1px solid var\\(--ya-accent\\)").matcher(ring).find(),
                "焦点圈用 1px 强调色实线（2px 时与边框叠成 3px，偏粗）：" + ring);
        assertTrue(Pattern.compile("outline-offset:\\s*0").matcher(ring).find(),
                "offset 必须为 0，圈才贴着胶囊外缘：" + ring);
        assertFalse(Pattern.compile("border(?:-width)?\\s*:").matcher(ring).find(),
                "焦点态只许改 border-color，不许顺手改边框宽度：" + ring);
    }

    @Test
    @DisplayName("焦点圈不许再用主题绿 #3c8527")
    void ringColourComesFromOurPalette() {
        String css = stripComments(read(CHAT_CSS));
        assertFalse(css.toLowerCase().contains("3c8527"), "样式表里不该再出现主题绿 #3c8527");
        assertFalse(css.contains("var(--green)"), "不该再引用主题的 --green");
        Matcher accent = Pattern.compile("--ya-accent\\s*:\\s*([^;]+);").matcher(css);
        assertTrue(accent.find(), "找不到 --ya-accent token");
        assertEquals("#5aa9ff", accent.group(1).trim(), "焦点圈/发送键用的是同一个强调色");
    }

    @Test
    @DisplayName("焦点态不改几何：不写 border-radius/width/height，避免小形态面板里撑变形")
    void focusRingKeepsTheCapsuleGeometry() {
        String css = stripComments(read(CHAT_CSS));
        String ring = blockAfter(css, ".ya-screen .ya-input-row:focus-within {");
        assertNotNull(ring, "缺少 .ya-input-row:focus-within 规则块");
        for (String forbidden : new String[] {"width:", "height:", "padding:", "border-radius:"}) {
            assertFalse(ring.contains(forbidden),
                    "焦点态不许改几何（" + forbidden + "），小形态里胶囊会被撑歪：" + ring);
        }
    }

    @Test
    @DisplayName("输入框仍然挂着 form-input 类（主题的聚焦/输入行为还靠它）")
    void inputStillWearsTheThemeClass() {
        String html = read(CHAT_HTML);
        assertTrue(Pattern.compile("<input id=\"ya-input\" class=\"form-input\"").matcher(html).find(),
                "输入框的 form-input 类不能去掉（焦点/输入行为都挂在它上面）：" + html);
    }

    private static String read(String resource) {
        try (InputStream in = InputFocusStyleTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "缺少资源 " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("读不到 " + resource, e);
        }
    }

    /** 去掉注释再断言：否则解释性注释里的「outline: 1px」会把门禁顶红，或者反过来糊过门禁。 */
    private static String stripComments(String css) {
        return css.replaceAll("(?s)/\\*.*?\\*/", "");
    }

    /** 取 `header { ... }` 里的块内容（按花括号配对）。 */
    private static String blockAfter(String css, String header) {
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
        throw new AssertionError(header + " 的花括号没闭合");
    }
}
