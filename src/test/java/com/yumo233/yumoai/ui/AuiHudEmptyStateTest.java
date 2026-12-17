package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * HUD 空态的可见性契约（「没有对话历史时不要留一块空黑框」）。
 *
 * <p>现象：micro 形态（persistent-micro 176×22）里日志区没有一条历史，提示行
 * {@code #ya-hud-hint} 又被 {@code body.form-persistent-micro} 那条规则 {@code display:none} 掉，
 * 面板里一个子元素都不剩，只剩实心底色 + 2px 边框 + 内阴影 —— 一整块空黑框。
 * 主人拍板按「空态整块隐藏」做，不塞占位文字。</p>
 *
 * <p>修法分两侧：Java 侧 {@code HudController#renderHud} 按 {@code hudLines} 是否为空切 body 上的
 * {@code hud-empty} 类；CSS 侧只对 {@code body.hud-empty.form-persistent-micro} 把
 * {@code .ya-hud-panel} 收掉。这个类把两侧都钉住，且<b>直接拿 chat.css 里真实的规则算</b>：
 * 用小号选择器匹配器对面板求一次 {@code display} 的级联结果，而不是在测试里复述一遍
 * 「应该是 none」——CSS 选择器写错、特异性不够、规则被挪进 @media，这里都会红。</p>
 *
 * <p>环境类只能给到「规则层面」的证据；像素级还有云端 visual 场景（yumoai/chat-panel）兜底。</p>
 */
class AuiHudEmptyStateTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";
    private static final String UI_SRC = "src/main/java/com/yumo233/yumoai/ui/HudController.java";

    /** 空态类名：CSS 与 Java 必须同一个 token，任一侧改名这里就红。 */
    private static final String EMPTY_CLASS = "hud-empty";

    /** 面板自身的选择器（本文件只判它的 display）。 */
    private static final String PANEL = ".ya-hud-panel";

    private static final String MICRO_FORM = "form-persistent-micro";
    private static final String COMPACT_FORM = "form-persistent-compact";
    private static final String FULL_FORM = "form-persistent-full";

    /** micro + 空态：body 上同时挂着形态类和空态类，这就是「没有历史」时的那一帧。 */
    private static final Set<String> MICRO_EMPTY = Set.of(MICRO_FORM, EMPTY_CLASS);
    /** micro + 有行：空态类已经在 renderHud 里被摘掉。 */
    private static final Set<String> MICRO_WITH_LINES = Set.of(MICRO_FORM);

    // ==================== 两面：空 → 整块隐藏；有 1 行 → 照常可见 ====================

    @Test
    @DisplayName("HUD 空态：micro 形态 + 没有历史行 → 面板 display:none（不留空黑框）")
    void microWithoutLinesHidesPanel() throws IOException {
        String css = read(CHAT_CSS);

        assertEquals("none", panelDisplay(css, MICRO_EMPTY),
                "micro 形态 + hud-empty 时，.ya-hud-panel 的级联结果必须是 display:none；"
                        + "否则面板里一个子元素都没有，玩家看到的就是一整块 176×22 的空黑框");
    }

    @Test
    @DisplayName("HUD 有行：micro 形态 + 1 行历史 → 面板可见，且那一行照常画")
    void microWithOneLineKeepsPanelAndRow() throws IOException {
        String css = read(CHAT_CSS);

        // 有历史时 renderHud 把 hud-empty 摘掉，级联回到 .ya-hud-panel 自己的 display:flex。
        assertEquals("flex", panelDisplay(css, MICRO_WITH_LINES),
                "micro 形态下有历史行时面板必须还是 display:flex —— 一行都不许少");

        // 那一行画在 #ya-hud-log 里；micro 形态可以收滚动条，但绝不能把日志区藏掉。
        String microLog = blockAfter(css, "body." + MICRO_FORM + " #ya-hud-log {");
        assertNotNull(microLog, "chat.css 里要有 micro 形态下的 #ya-hud-log 规则");
        assertFalse(displayValue(microLog, "none"),
                "micro 形态下 #ya-hud-log 不能被 display:none 掉，否则那 1 行历史就没了");
    }

    @Test
    @DisplayName("只隐藏空态：其余形态即使挂着空态类也照常显示（它们还有提示行）")
    void otherFormsStayVisibleWhenEmpty() throws IOException {
        String css = read(CHAT_CSS);

        // 空态类本身不藏面板，藏面板的是「空态 + micro」这个组合：
        // compact / full 面板里还有 #ya-hud-hint（「按 V 说话」），不是空框，不该跟着消失。
        assertEquals("flex", panelDisplay(css, Set.of(FULL_FORM, EMPTY_CLASS)),
                "persistent-full + 空态仍要显示（提示行还在）");
        assertEquals("flex", panelDisplay(css, Set.of(COMPACT_FORM, EMPTY_CLASS)),
                "persistent-compact + 空态仍要显示（提示行还在）");
    }

    // ==================== 判据与接线：类到底什么时候切、切的是不是同一个 token ====================

    @Test
    @DisplayName("空态判据：一条行都没有才算空，有 1 行就不算")
    void emptyPredicateFollowsLines() {
        assertTrue(YumoAiUi.hudEmpty(List.of()),
                "没有任何历史 / 待发 / 正在出 / 错误行时是空态，要藏面板");
        assertFalse(YumoAiUi.hudEmpty(List.of("你：在吗")),
                "有 1 行历史就不是空态，面板必须留着");
    }

    @Test
    @DisplayName("接线：Java 切的类名就是 CSS 里选的那个，且空态挂上有行摘掉")
    void wiringTogglesSameToken() throws IOException {
        assertEquals(EMPTY_CLASS, YumoAiUi.HUD_EMPTY_CLASS,
                "Java 侧的空态类名要和 chat.css 选择器里的 token 一致");

        String src = new String(Files.readAllBytes(Paths.get(UI_SRC)), StandardCharsets.UTF_8);
        assertTrue(src.contains("getClassList().add(HUD_EMPTY_CLASS)"),
                "空态时要把 hud-empty 挂到 body 上");
        assertTrue(src.contains("getClassList().remove(HUD_EMPTY_CLASS)"),
                "一旦有行就要把 hud-empty 摘掉，否则有历史也看不见面板");
    }

    // ==================== 迷你级联：按 chat.css 真规则求面板的 display ====================

    /** 顶层一条规则：原始选择器文本 + 声明块。@media 整块跳过（形态类已经由预算下发）。 */
    private record Rule(String selector, String body) {
    }

    /**
     * 求面板在给定 body 类集合下的 display 值（{@code null} = 没有规则命中）。
     *
     * <p>只实现本仓库用到的形状：目标选择器末段是 {@code .ya-hud-panel}，祖先段只能是
     * {@code body} 或 {@code body.cls.cls2}；特异性按 (id, class, tag) 比，同特异性后写的胜出
     * —— 这正好是 CSS 级联里唯一会让「加了规则却没生效」翻车的地方。</p>
     */
    private static String panelDisplay(String css, Set<String> bodyClasses) {
        String winner = null;
        int[] best = null;
        for (Rule rule : topLevelRules(css)) {
            for (String raw : rule.selector().split(",")) {
                String selector = raw.trim();
                if (!targetsPanel(selector) || !bodyMatches(selector, bodyClasses)) {
                    continue;
                }
                String display = declaration(rule.body(), "display");
                if (display == null) {
                    continue;
                }
                int[] spec = specificity(selector);
                if (best == null || compareSpecificity(spec, best) >= 0) {
                    best = spec;
                    winner = display;
                }
            }
        }
        return winner;
    }

    private static List<Rule> topLevelRules(String css) {
        List<Rule> rules = new ArrayList<>();
        int i = 0;
        while (i < css.length()) {
            if (Character.isWhitespace(css.charAt(i))) {
                i++;
            } else if (css.startsWith("/*", i)) {
                int end = css.indexOf("*/", i);
                i = end < 0 ? css.length() : end + 2;
            } else {
                int open = css.indexOf('{', i);
                if (open < 0) {
                    break;
                }
                int close = matchingBrace(css, open);
                String selector = css.substring(i, open).trim();
                if (!selector.startsWith("@")) {
                    rules.add(new Rule(selector, css.substring(open + 1, close)));
                }
                i = close + 1;
            }
        }
        return rules;
    }

    private static int matchingBrace(String css, int open) {
        int depth = 0;
        for (int i = open; i < css.length(); i++) {
            char c = css.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        throw new IllegalStateException("chat.css 里从位置 " + open + " 起的大括号没有配平");
    }

    private static boolean targetsPanel(String selector) {
        String[] parts = selector.split("\\s+");
        return parts[parts.length - 1].equals(PANEL);
    }

    private static boolean bodyMatches(String selector, Set<String> bodyClasses) {
        String[] parts = selector.split("\\s+");
        if (parts.length == 1) {
            return true;
        }
        if (parts.length != 2) {
            return false;
        }
        String ancestor = parts[0];
        if (ancestor.equals("body")) {
            return true;
        }
        if (!ancestor.startsWith("body.")) {
            return false;
        }
        for (String cls : ancestor.substring("body.".length()).split("\\.")) {
            if (!cls.isEmpty() && !bodyClasses.contains(cls)) {
                return false;
            }
        }
        return true;
    }

    private static int[] specificity(String selector) {
        int ids = 0;
        int classes = 0;
        for (int i = 0; i < selector.length(); i++) {
            char c = selector.charAt(i);
            if (c == '#') {
                ids++;
            } else if (c == '.') {
                classes++;
            }
        }
        // 唯一的标签选择器只会出现在祖先段，就是 body。
        int tags = selector.startsWith("body") ? 1 : 0;
        return new int[]{ids, classes, tags};
    }

    private static int compareSpecificity(int[] a, int[] b) {
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                return Integer.compare(a[i], b[i]);
            }
        }
        return 0;
    }

    private static String declaration(String block, String property) {
        Matcher matcher = Pattern.compile("(?m)(?:^|;)\\s*" + property + "\\s*:\\s*([^;]+)").matcher(block);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    private static boolean displayValue(String block, String expected) {
        String value = declaration(block, "display");
        return value != null && value.equals(expected);
    }

    // ==================== 工具 ====================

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

    private static String read(String resource) throws IOException {
        try (InputStream in = AuiHudEmptyStateTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "类路径上找不到 " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}