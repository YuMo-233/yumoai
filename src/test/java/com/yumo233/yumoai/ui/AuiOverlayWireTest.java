package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 覆盖层预算接线（G-WIRE-04 / G-WIRE-05）的单测。
 *
 * <p>G-WIRE-04 守「窗口×档位 → 三页形态」的映射：期望值全部写死，
 * 不许在测试里调 {@code OverlayBudget.budget} 再拿它的结果去断言
 * {@code AuiViewportCompensation.plan} 的结果——那样两边一起错就永远绿。</p>
 *
 * <p>G-WIRE-05 守 CSS 侧契约：面板宽高只能走变量；Java 下发的值必须是
 * 裸 px（AUI 1.3.2 的 max-width/max-height 解析遇到 calc/min/clamp 会
 * 静默返回 null 并跳过，所以下发端不许带函数）。</p>
 */
class AuiOverlayWireTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";
    private static final String CONFIG_CSS = "/yumoai-ai/pages/config.css";

    /** 门禁矩阵：{窗口宽, 窗口高, 档位}。 */
    private static final int[][] MATRIX = {
            {1536, 864, 1},
            {1536, 864, 2},
            {1536, 864, 3},
            {854, 480, 2},
            {1024, 768, 2},
            {320, 240, 1},
    };

    private static AuiViewportCompensation.Plan planFromWindow(String path, int windowWidth, int windowHeight, int guiScale) {
        return AuiViewportCompensation.plan(path,
                OverlayBudget.guiViewportWidth(windowWidth, guiScale),
                OverlayBudget.guiViewportHeight(windowHeight, guiScale));
    }

    @Test void largerCoreKeepsHostPreviewAndFitsWindows() {
        assertEquals(509, AuiViewportCompensation.expandedDimension(360, 1024));
        assertEquals(354, AuiViewportCompensation.expandedDimension(250, 576));
        assertEquals(284, AuiViewportCompensation.expandedDimension(250, 300));
        assertEquals(0.75, AuiViewportCompensation.previewZoom(0.5, false));
        assertEquals(0.5, AuiViewportCompensation.previewZoom(0.5, true));
    }

    private static void assertPlan(String path, int windowWidth, int windowHeight, int guiScale,
                                   String form, int width, int height) {
        AuiViewportCompensation.Plan plan = planFromWindow(path, windowWidth, windowHeight, guiScale);
        assertNotNull(plan, path + " 应该参与预算映射");
        assertEquals(form, plan.form(), path + " 形态");
        assertEquals(width, plan.width(), path + " 预算宽");
        assertEquals(height, plan.height(), path + " 预算高");
        assertEquals("form-" + form, plan.bodyClass(), path + " body 形态类");
        assertTrue(plan.fits(), path + " 该档位应该装得下");
        assertEquals(width + "px", plan.vars().get(AuiViewportCompensation.VAR_WIDTH), path + " 下发宽");
        assertEquals(height + "px", plan.vars().get(AuiViewportCompensation.VAR_HEIGHT), path + " 下发高");
    }

    // ==================== G-WIRE-04：窗口 × 档位 → 三页形态 ====================

    @Test
    @DisplayName("G-WIRE-04a 1536×864@1（1536×864）：三页全部 full")
    void maps1536x864At1() {
        assertPlan(YumoAiUi.SCREEN_PATH, 1536, 864, 1, "modal-full", 360, 250);
        assertPlan(YumoAiUi.CONFIG_PATH, 1536, 864, 1, "modal-full", 360, 250);
        assertPlan(YumoAiUi.HUD_PATH, 1536, 864, 1, "persistent-full", 320, 104);
    }

    @Test
    @DisplayName("G-WIRE-04b 1536×864@2（768×432）：三页全部 full（大屏外观与现在一致）")
    void maps1536x864At2() {
        assertPlan(YumoAiUi.SCREEN_PATH, 1536, 864, 2, "modal-full", 360, 250);
        assertPlan(YumoAiUi.CONFIG_PATH, 1536, 864, 2, "modal-full", 360, 250);
        assertPlan(YumoAiUi.HUD_PATH, 1536, 864, 2, "persistent-full", 320, 104);
    }

    @Test
    @DisplayName("G-WIRE-04c 1536×864@3（512×288）：modal-tiny 200×128 / persistent-micro 176×22（小视口收窄档）")
    void maps1536x864At3() {
        // main 的 7ea2537 加了小视口上限：高 <300 进收窄档（MODAL 0.50/0.55、PERSISTENT 0.42/0.10），
        // modal-compact 300 宽占 512 的 59% > 50%，modal-small 160 高占 288 的 55.6% > 55%，都轮不到。
        assertPlan(YumoAiUi.SCREEN_PATH, 1536, 864, 3, "modal-tiny", 200, 128);
        assertPlan(YumoAiUi.CONFIG_PATH, 1536, 864, 3, "modal-tiny", 200, 128);
        assertPlan(YumoAiUi.HUD_PATH, 1536, 864, 3, "persistent-micro", 176, 22);
    }

    @Test
    @DisplayName("G-WIRE-04d 854×480@2（427×240）：modal-tiny 200×128 / persistent-micro 176×22（小视口收窄档）")
    void maps854x480At2() {
        assertPlan(YumoAiUi.SCREEN_PATH, 854, 480, 2, "modal-tiny", 200, 128);
        assertPlan(YumoAiUi.CONFIG_PATH, 854, 480, 2, "modal-tiny", 200, 128);
        assertPlan(YumoAiUi.HUD_PATH, 854, 480, 2, "persistent-micro", 176, 22);
    }

    @Test
    @DisplayName("G-WIRE-04e 320×240@1（原版 GUI 地板）：退化形态 modal-sheet / persistent-micro，fits=false")
    void maps320x240At1() {
        // 地板视口进小视口档且任何形态都装不下（modal-tiny 200/320 = 62.5% > 50%），
        // OverlayBudget 报最后一名形态 + fits=false；接线照样下发，页面只是被裁到可用区。
        AuiViewportCompensation.Plan modal = AuiViewportCompensation.plan(YumoAiUi.SCREEN_PATH, 320, 240);
        AuiViewportCompensation.Plan hud = AuiViewportCompensation.plan(YumoAiUi.HUD_PATH, 320, 240);
        assertEquals("modal-sheet", modal.form(), "地板下的退化形态是最后一档 modal-sheet");
        assertEquals(304, modal.width(), "modal-sheet 是 fill(16,16)，宽 = 320 - 16");
        assertEquals(224, modal.height(), "modal-sheet 高 = 240 - 16");
        assertFalse(modal.fits(), "地板视口下弹窗必然 degraded，这是 main 的语义");
        assertEquals("persistent-micro", hud.form());
        assertFalse(hud.fits(), "地板视口下 HUD 也必然 degraded");
        assertEquals(176, hud.width());
        assertEquals(22, hud.height());
        // 退化也得是「不越界」的大小：宽不超视口，高不超视口。
        assertTrue(modal.width() <= 320 && modal.height() <= 240, "退化弹窗不能比视口还大");
        assertTrue(hud.width() <= 320 && hud.height() <= 240, "退化 HUD 不能比视口还大");
    }

    @Test
    @DisplayName("G-WIRE-04f 1024×768@2（512×384）：modal-compact / persistent-compact（云端第四组）")
    void maps1024x768At2() {
        assertPlan(YumoAiUi.SCREEN_PATH, 1024, 768, 2, "modal-compact", 300, 180);
        assertPlan(YumoAiUi.CONFIG_PATH, 1024, 768, 2, "modal-compact", 300, 180);
        assertPlan(YumoAiUi.HUD_PATH, 1024, 768, 2, "persistent-compact", 240, 52);
    }

    @Test
    @DisplayName("G-WIRE-04g 不在预算表里的页面（计划详情）不参与映射")
    void unknownPageHasNoPlan() {
        assertNull(AuiViewportCompensation.plan("yumoai/ai/plan-detail.html", 512, 288));
    }

    @Test
    @DisplayName("G-WIRE-04h 接线代码只认 OverlayBudget 返回值，不写死形态名")
    void wiringCodeHasNoHardCodedFormNames() throws IOException {
        // 预算表加档 / 改名（例如 main 的 7ea2537 插入 modal-tiny）时，接线不该跟着改：
        // 形态名只许从 Budget.form() 来，尺寸只许从 Budget.width()/height() 来。
        List<String> wiring = List.of(
                "src/main/java/com/yumo233/yumoai/ui/AuiViewportCompensation.java",
                "src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java",
                "src/main/java/com/yumo233/yumoai/ui/YumoAiUiProbe.java");
        Pattern literalForm = Pattern.compile("\"(?:modal|persistent|rail)-[a-z]+\"");
        for (String path : wiring) {
            String src = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
            Matcher matcher = literalForm.matcher(src);
            boolean found = matcher.find();
            assertFalse(found, path + " 里写死了形态名：" + (found ? matcher.group() : ""));
        }
    }

    // ==================== G-WIRE-05：CSS 静态检查 ====================

    @Test
    @DisplayName("G-WIRE-05a 三页最外层面板宽高必须走变量，不许写死数字 px")
    void panelSizesUseVariables() throws IOException {
        String chat = read(CHAT_CSS);
        for (String header : List.of(".ya-panel {", ".ya-hud-panel {")) {
            String block = blockAfter(chat, header);
            assertNotNull(block, "chat.css 里要有 " + header);
            assertNoNumericSize(block, header);
            assertTrue(block.contains("var(--ya-ov-w)"), header + " 宽度要读运行期预算变量");
        }

        String config = read(CONFIG_CSS);
        String panel = blockAfter(config, ".ya-config-panel {");
        assertNotNull(panel, "config.css 里要有 .ya-config-panel");
        assertNoNumericSize(panel, ".ya-config-panel {");
        assertTrue(panel.contains("var(--ya-ov-w)"), ".ya-config-panel 宽度要读运行期预算变量");
        assertTrue(panel.contains("var(--ya-ov-h)"), ".ya-config-panel 高度要读运行期预算变量");
    }

    @Test
    @DisplayName("G-WIRE-05b 设计尺寸：面板 509×354 / HUD 320×104 / 设置 320×220")
    void designTokensPreserved() throws IOException {
        String chat = read(CHAT_CSS);
        assertEquals(509, pxNear(chat, "--ya-panel-w: "), "--ya-panel-w");
        assertEquals(354, pxNear(chat, "--ya-panel-h: "), "--ya-panel-h");
        assertEquals(320, pxNear(chat, "--ya-hud-w: "), "--ya-hud-w");
        assertEquals(104, pxNear(chat, "--ya-hud-h: "), "--ya-hud-h");
        assertEquals(320, pxNear(chat, "--ya-config-w: "), "--ya-config-w");
        assertEquals(220, pxNear(chat, "--ya-config-h: "), "--ya-config-h");
        // 首帧还没下发预算时的初值：9999 = 不设上限，尺寸回到设计值。
        assertEquals(9999, pxNear(chat, "--ya-ov-w: "), "--ya-ov-w 初值");
        assertEquals(9999, pxNear(chat, "--ya-ov-h: "), "--ya-ov-h 初值");

        // --ya-hud-h 必须等于矮视口之外的 HUD 自然高：边框 4 + 内边距 6 + 日志 76 + 提示 18。
        assertEquals(104, 4 + 6 + 76 + (3 + 3 + 1 + 11), "--ya-hud-h 要与分项加总一致");
    }

    @Test
    @DisplayName("G-WIRE-05c 下发值必须是裸 px：不带 calc / min / clamp / var")
    void dispatchedValuesAreBarePixels() {
        Pattern barePx = Pattern.compile("\\d+px");
        for (int[] cell : MATRIX) {
            int vw = OverlayBudget.guiViewportWidth(cell[0], cell[2]);
            int vh = OverlayBudget.guiViewportHeight(cell[1], cell[2]);
            for (String path : List.of(YumoAiUi.SCREEN_PATH, YumoAiUi.CONFIG_PATH, YumoAiUi.HUD_PATH)) {
                AuiViewportCompensation.Plan plan = AuiViewportCompensation.plan(path, vw, vh);
                assertNotNull(plan);
                for (Map.Entry<String, String> var : plan.vars().entrySet()) {
                    String value = var.getValue();
                    assertTrue(barePx.matcher(value).matches(),
                            path + " " + var.getKey() + "=" + value + " 不是裸 px");
                    assertFalse(value.contains("calc"), "下发值不许带 calc：" + value);
                    assertFalse(value.contains("min("), "下发值不许带 min()：" + value);
                    assertFalse(value.contains("clamp"), "下发值不许带 clamp()：" + value);
                    assertFalse(value.contains("var("), "下发值不许带 var()：" + value);
                }
            }
        }
    }

    // ==================== 工具 ====================

    private static void assertNoNumericSize(String block, String label) {
        Matcher matcher = Pattern.compile("(?m)^\\s*(width|height)\\s*:\\s*\\d").matcher(block);
        if (matcher.find()) {
            throw new AssertionError(label + " 里还有写死的宽高：" + matcher.group());
        }
    }

    private static int pxNear(String text, String needle) {
        int index = text.indexOf(needle);
        assertTrue(index >= 0, "找不到 " + needle);
        Matcher matcher = Pattern.compile("(-?\\d+)px").matcher(text.substring(index + needle.length()));
        assertTrue(matcher.find(), needle + " 后面没有 px 值");
        return Integer.parseInt(matcher.group(1));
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

    private static String read(String resource) throws IOException {
        try (InputStream in = AuiOverlayWireTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "类路径上找不到 " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
