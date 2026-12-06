package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.core.YumoAiTools;
import com.yumo233.yumoai.plan.AiPlan;

/**
 * 计划确认卡片（G-AICORE-27）。
 *
 * <p>无头断言：页面资源里有卡片骨架和两个按钮；步骤/风险的 HTML 结构对；
 * 点「就这么干」会调 handler、点「算了」不会。卡片的状态机在 {@link PlanCard}
 * 里（刻意不碰 Minecraft 类），所以这里直接测它，不用起游戏。
 * 真正的截图验收归用户。</p>
 */
class PlanCardTest {

    @AfterEach
    void cleanup() {
        YumoAiTools.setPlanConfirmHandler(null);
        YumoAiTools.setPlanCardListener(null);
        YumoAiTools.setPlanListener(null);
        PlanCard.clear();
    }

    private static String readResource(String path) {
        try (InputStream in = PlanCardTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "找不到页面资源：" + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("读页面资源失败：" + path, e);
        }
    }

    private static AiPlan plan(String summary, int steps, String risk) {
        AiPlan plan = new AiPlan();
        plan.summary = summary;
        for (int i = 1; i <= steps; i++) {
            plan.steps.add(new AiPlan.Step("第" + i + "步", "说明" + i));
        }
        plan.risk = risk;
        return plan;
    }

    // ------------------------------------------------------------------ 结构

    @Test
    void chat_page_has_plan_card_skeleton() {
        String html = readResource("/yumoai-ai/pages/chat-screen.html");
        for (String id : List.of("ya-plan", "ya-plan-summary", "ya-plan-steps", "ya-plan-risk",
                "ya-plan-confirm", "ya-plan-cancel")) {
            assertTrue(html.contains("id=\"" + id + "\""), "页面里缺元素：" + id);
        }
        assertTrue(html.contains("就这么干"), "确认按钮文案");
        assertTrue(html.contains("算了"), "取消按钮文案");
        // 卡片在消息区和状态行之间：出现时不会盖住日志，也不会挡住输入框。
        assertTrue(html.indexOf("ya-log") < html.indexOf("ya-plan"), "卡片要在消息区后面");
        assertTrue(html.indexOf("ya-plan") < html.indexOf("ya-status"), "卡片要在状态行前面");
    }

    @Test
    void card_styles_keep_it_inside_the_panel() {
        String css = readResource("/yumoai-ai/pages/chat.css");
        assertTrue(css.contains("#ya-plan"), "样式表里要有卡片样式");
        assertTrue(css.contains("display: none"), "卡片默认要隐藏（Java 收到计划才显示）");
        assertTrue(css.contains(".ya-plan-step-title"), "步骤标题要有粗体样式");
        assertTrue(css.contains("font-weight: 700"), "AUI 没默认粗体，得自己给重量");
        assertTrue(css.contains("word-break: break-all"), "中文长串要能折行，不能溢出卡片");
    }

    @Test
    void steps_html_caps_at_six_and_marks_title_bold() {
        AiPlan plan = plan("跟木国结盟", 8, "可能被拒");
        String html = PlanCard.stepsHtml(plan);

        assertEquals(6, count(html, "class=\"ya-plan-step\""), "最多只列 6 步：" + html);
        assertFalse(html.contains("第7步"), "第 7 步不该出现");
        assertTrue(html.contains("<strong class=\"ya-plan-step-title\">第1步</strong>"), "标题要粗体：" + html);
        assertTrue(html.contains("<span class=\"ya-plan-step-detail\"> 说明1</span>"), "说明要小字：" + html);
    }

    @Test
    void step_text_is_escaped() {
        AiPlan plan = plan("搞定 <script>", 1, null);
        plan.steps.get(0).title = "<b>危险</b>";
        String html = PlanCard.stepsHtml(plan);
        assertFalse(html.contains("<b>"), "标题里的标签必须转义：" + html);
        assertTrue(html.contains("&lt;b&gt;"), "转义后的文本要在：" + html);
        assertFalse(PlanCard.summaryHtml(plan).contains("<script>"), "摘要也要转义");
    }

    @Test
    void risk_row_appears_only_when_present() {
        assertEquals("", PlanCard.riskHtml(plan("没事", 3, "")), "没风险就不给内容");
        assertEquals("", PlanCard.riskHtml(plan("没事", 3, null)), "null 风险也不给内容");
        assertEquals("可能亏钱", PlanCard.riskHtml(plan("有风险", 3, "可能亏钱")), "有风险就原样给文本");
    }

    // ------------------------------------------------------------------ 交互

    @Test
    void confirm_calls_handler_once_and_hides_card() {
        List<AiPlan> handled = new ArrayList<>();
        YumoAiTools.setPlanConfirmHandler(handled::add);

        AiPlan plan = plan("赶紧出兵", 3, "");
        PlanCard.show(plan);
        assertEquals(plan, PlanCard.current(), "收到计划后卡片上要有它");

        assertEquals(PlanCard.ConfirmOutcome.ACCEPTED, PlanCard.confirm(), "有处理方时确认要成功");
        assertEquals(1, handled.size(), "「就这么干」要把计划交出去一次");
        assertEquals(plan, handled.get(0), "交出去的就是卡片上那份");
        assertNull(PlanCard.current(), "点完确认卡片要收起");
    }

    @Test
    void cancel_does_not_call_handler_and_appends_notice() {
        List<AiPlan> handled = new ArrayList<>();
        YumoAiTools.setPlanConfirmHandler(handled::add);

        PlanCard.show(plan("先别动", 3, ""));
        assertTrue(PlanCard.cancel(), "有卡片时取消要生效");

        assertTrue(handled.isEmpty(), "「算了」不能触发 handler");
        assertNull(PlanCard.current(), "取消后卡片要收起");
        assertEquals("已取消", PlanCard.notice(), "聊天里要追加一条「已取消」");
    }

    @Test
    void new_plan_replaces_old_card_and_clears_notice() {
        PlanCard.show(plan("旧计划", 3, ""));
        PlanCard.cancel();
        assertEquals("已取消", PlanCard.notice());

        AiPlan next = plan("新计划", 2, "");
        PlanCard.show(next);
        assertEquals(next, PlanCard.current(), "新计划要替换旧卡片");
        assertNull(PlanCard.notice(), "新计划来了旧提示就收掉");
    }

    @Test
    void confirm_without_handler_keeps_card() {
        YumoAiTools.setPlanConfirmHandler(null);
        AiPlan plan = plan("没人接手", 3, "");
        PlanCard.show(plan);
        assertEquals(PlanCard.ConfirmOutcome.NO_HANDLER, PlanCard.confirm(), "没注册处理方要报 NO_HANDLER");
        assertEquals(plan, PlanCard.current(), "没有处理方时卡片别消失，玩家还能看见计划");
    }

    @Test
    void confirm_without_plan_reports_nothing_to_do() {
        assertEquals(PlanCard.ConfirmOutcome.NO_PLAN, PlanCard.confirm(), "没卡片时确认是空操作");
        assertFalse(PlanCard.cancel(), "没卡片时取消也是空操作");
        assertNull(PlanCard.notice(), "空操作不该留下提示");
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        int from = 0;
        while (true) {
            int at = haystack.indexOf(needle, from);
            if (at < 0) {
                return n;
            }
            n++;
            from = at + needle.length();
        }
    }
}
