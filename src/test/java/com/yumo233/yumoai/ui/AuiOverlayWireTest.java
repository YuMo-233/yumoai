package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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
    @DisplayName("G-WIRE-04c 1536×864@3（512×288）：modal-compact 300×180 / persistent-compact 240×52")
    void maps1536x864At3() {
        assertPlan(YumoAiUi.SCREEN_PATH, 1536, 864, 3, "modal-compact", 300, 180);
        assertPlan(YumoAiUi.CONFIG_PATH, 1536, 864, 3, "modal-compact", 300, 180);
        assertPlan(YumoAiUi.HUD_PATH, 1536, 864, 3, "persistent-compact", 240, 52);
    }

    @Test
    @DisplayName("G-WIRE-04d 854×480@2（427×240）：modal-small 240×160 / persistent-micro 176×22")
    void maps854x480At2() {
        assertPlan(YumoAiUi.SCREEN_PATH, 854, 480, 2, "modal-small", 240, 160);
        assertPlan(YumoAiUi.CONFIG_PATH, 854, 480, 2, "modal-small", 240, 160);
        assertPlan(YumoAiUi.HUD_PATH, 854, 480, 2, "persistent-micro", 176, 22);
    }

    @Test
    @DisplayName("G-WIRE-04e 320×240@1（原版地板）：最小形态且 fits 判定与实际一致")
    void maps320x240At1() {
        assertPlan(YumoAiUi.SCREEN_PATH, 320, 240, 1, "modal-small", 240, 160);
        assertPlan(YumoAiUi.CONFIG_PATH, 320, 240, 1, "modal-small", 240, 160);
        assertPlan(YumoAiUi.HUD_PATH, 320, 240, 1, "persistent-micro", 176, 22);

        // 地板视口下两种类的最小形态都必须放得下（fits=true），退化形态不能是「装不下还硬上」。
        AuiViewportCompensation.Plan modal = AuiViewportCompensation.plan(YumoAiUi.SCREEN_PATH, 320, 240);
        AuiViewportCompensation.Plan hud = AuiViewportCompensation.plan(YumoAiUi.HUD_PATH, 320, 240);
        assertTrue(modal != null && modal.fits());
        assertTrue(hud != null && hud.fits());
        // 320×240 是 MC 的 GUI 地板，modal-small 的 240 宽 ≤ 0.90×320、160 高 ≤ 0.80×240。
        assertTrue(modal.width() <= 240, "地板视口宽预算不该超过 240：" + modal.width());
        assertTrue(modal.height() <= 160, "地板视口高预算不该超过 160：" + modal.height());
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
    @DisplayName("G-WIRE-05b 设计 token 保留：面板 360×250 / HUD 320×104 / 设置 320×220")
    void designTokensPreserved() throws IOException {
        String chat = read(CHAT_CSS);
        assertEquals(360, pxNear(chat, "--ya-panel-w: "), "--ya-panel-w");
        assertEquals(250, pxNear(chat, "--ya-panel-h: "), "--ya-panel-h");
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
