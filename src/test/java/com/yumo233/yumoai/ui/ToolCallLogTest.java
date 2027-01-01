package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 工具调用记录（G-AICORE-35）纯单测：一次调用只能占一行，结束了就地改状态。
 *
 * <p>不碰 AUI、不加载游戏，全部在 {@link ToolCallLog} 这一层钉死。</p>
 */
class ToolCallLogTest {

    private final ToolCallLog log = new ToolCallLog();
    private final AtomicInteger anchor = new AtomicInteger(3);

    @Test void queryUsesOneQuietLine() {
        com.yumo233.yumoai.core.YumoAiTools.setRecoveryQueries(java.util.Set.of("lookup"));
        try {
            log.onToolStart("lookup", "核对粮仓");
            assertTrue(log.entries().getFirst().html().contains("正在核对粮仓"));
            log.onToolResult("lookup", true, "账本原文");
            String html = log.entries().getFirst().html();
            assertTrue(html.contains("已查 · 核对粮仓"));
            assertFalse(html.contains("账本原文"));
            assertFalse(html.contains("ya-tool-head"));
        } finally { com.yumo233.yumoai.core.YumoAiTools.setRecoveryQueries(java.util.Set.of()); }
    }

    @BeforeEach
    void setUp() {
        log.setAnchorSource(anchor::get);
    }

    @Test
    @DisplayName("G35：两工具调用恰好两行，状态从「进行中」变成功/失败，不新增行")
    void twoCallsBecomeTwoRowsUpdatedInPlace() {
        log.onToolStart("set_recruit", "改成征兵");
        assertEquals(1, log.size(), "开始一次就只该有一行");
        assertTrue(log.entries().get(0).running());
        assertTrue(log.entries().get(0).html().contains("进行中"), "刚开始要写「进行中」");

        log.onToolResult("set_recruit", true, "3 座城已改");
        assertEquals(1, log.size(), "结束不许再冒第二行");
        ToolCallLog.Entry first = log.entries().get(0);
        assertFalse(first.running());
        assertEquals("成功", first.stateText());
        assertTrue(first.html().contains("成功"));
        assertFalse(first.html().contains("进行中"), "同一行不许同时挂着进行中");
        assertTrue(first.html().contains("class=\"ya-tool-head\""), "工具块要有头行：" + first.html());
        assertTrue(first.html().contains("class=\"ya-tool-result\">3 座城已改</div>"),
                "成功的结果也要落在结果区：" + first.html());

        log.onToolStart("send_chat", "喊话");
        log.onToolResult("send_chat", false, "第 2 座城没权限");
        List<ToolCallLog.Entry> all = log.entries();
        assertEquals(2, all.size());
        assertEquals("失败：第 2 座城没权限", all.get(1).stateText());
        assertTrue(all.get(1).html().contains("ya-tool-fail"), "失败行要单独上色");
        assertTrue(all.get(0).html().contains("ya-tool-ok"));

        String html = ChatLogHtml.build(List.of(), null, null, "", all, "");
        assertEquals(2, count(html, "class=\"ya-tool ya-tool-"), "画出来也只能是两行：" + html);
    }

    @Test
    @DisplayName("G35：连续三个同名工具调用各自单独一行，结果按先来后到配对")
    void sameToolThreeTimesPairsInOrder() {
        log.onToolStart("set_recruit", "改成征兵");
        log.onToolStart("set_recruit", "改成征兵");
        log.onToolStart("set_recruit", "改成征兵");
        assertEquals(3, log.size());

        log.onToolResult("set_recruit", true, "第一座好");
        log.onToolResult("set_recruit", false, "第二座不行");
        assertEquals(3, log.size(), "结果只能改已有行");

        List<ToolCallLog.Entry> all = log.entries();
        assertEquals("成功", all.get(0).stateText());
        assertEquals("失败：第二座不行", all.get(1).stateText());
        assertTrue(all.get(2).running(), "第三个还没回话，得留在进行中");
    }

    @Test
    @DisplayName("G35：submit_plan 也走同一条规则，显示成「提交计划」")
    void submitPlanShowsAsSubmitPlan() {
        log.onToolStart("submit_plan", "提交计划");
        log.onToolResult("submit_plan", true, "计划已收到，本轮结束。");
        ToolCallLog.Entry e = log.entries().get(0);
        assertTrue(e.html().startsWith("<div class=\"ya-tool ya-tool-ok\""), e.html());
        assertTrue(e.html().contains(ToolCallLog.ICON + "</span>"));
        assertTrue(e.html().contains("提交计划"), e.html());
        assertEquals("成功", e.stateText());
    }

    @Test
    @DisplayName("G35：humanLabel 为空退化用工具名")
    void blankLabelFallsBackToToolName() {
        log.onToolStart("query_world", "   ");
        String html = log.entries().get(0).html();
        assertTrue(html.contains("query_world"), html);
        assertFalse(html.contains("null"), html);
    }

    @Test
    @DisplayName("G35：超长标签/原因截断加省略号，全文留在 title 上")
    void longTextIsClippedButTitleKeepsEverything() {
        String longLabel = "把主城三座城全部改成征兵并且顺手修好城墙".repeat(3);
        String longBrief = "第 2 座城没权限".repeat(6);
        log.onToolStart("set_recruit", longLabel);
        log.onToolResult("set_recruit", false, longBrief);

        ToolCallLog.Entry e = log.entries().get(0);
        String shown = ToolCallLog.clip(longLabel, ToolCallLog.LABEL_MAX_CHARS);
        assertEquals(ToolCallLog.LABEL_MAX_CHARS + 1, shown.length(), "截断后应是上限 + 省略号");
        assertTrue(shown.endsWith("…"));

        String html = e.html();
        assertTrue(html.contains("title=\"" + ToolCallLog.esc(e.title()) + "\""), "全文要留在 title 里");
        assertTrue(e.title().contains(longBrief), "title 里的原因不许截断");
        assertEquals(1, count(html, longBrief), "整段原因只该出现在 title 里一次：" + html);
        assertEquals(1, count(html, longLabel), "整段标签也只该出现在 title 里一次");
        assertTrue(html.contains("…"), "正文该带省略号");
        assertTrue(html.contains("失败"), html);
        assertTrue(html.contains("class=\"ya-tool-result\""), "失败原因要落在结果区：" + html);
    }

    @Test
    @DisplayName("G35：标签里的尖括号引号被转义，拼 HTML 不会破")
    void labelIsEscaped() {
        log.onToolStart("evil", "<script>alert(\"x\")</script>");
        String html = log.entries().get(0).html();
        assertFalse(html.contains("<script>"), html);
        assertTrue(html.contains("&lt;script&gt;"), html);
    }

    @Test
    @DisplayName("G69：工具块里的 **粗体** 跟气泡走同一套，不露裸星号也不放过标签")
    void boldMarkersAreRenderedNotLeaked() {
        log.onToolStart("set_recruit", "把**城东三座**改成征兵，**其余的**先不动");
        log.onToolResult("set_recruit", true, "**3 座城**已改，<img src=x onerror=alert(1)> 这条结果是假的");
        String html = log.entries().get(0).html();

        assertTrue(html.contains("<strong>城东三座</strong>"), "标签里的成对 ** 要变粗体：" + html);
        assertTrue(html.contains("<strong>3 座城</strong>"), "结果里的成对 ** 要变粗体：" + html);
        assertFalse(html.replaceAll("title=\"[^\"]*\"", "").contains("**"),
                "可见文字里不该再露裸 **（title 工具提示保留原文）：" + html);
        assertFalse(html.contains("<img"), "结果里的 HTML 必须还是文本：" + html);

        String title = log.entries().get(0).title();
        assertTrue(title.startsWith("把**城东三座**"), "title 存原文，不掺 HTML：" + title);
        assertTrue(html.contains("title=\"把**城东三座**改成征兵"), "属性里存原文：" + html);
        assertFalse(html.contains("title=\"把<strong>"), "属性里不许塞 <strong>：" + html);

        // 落单的 ** 原样保留，不吞后面的字。
        log.onToolStart("half", "半句**就没了");
        String half = log.entries().get(1).html();
        assertTrue(half.contains("半句**就没了"), "落单的 ** 要原样留字：" + half);
        assertFalse(half.contains("<strong>"), half);
    }

    @Test
    @DisplayName("G35：没见到开始就收到结果，也要补一行（不能吞掉）")
    void resultWithoutStartStillLeavesARow() {
        log.onToolResult("orphan_tool", false, "没人认领");
        assertEquals(1, log.size());
        assertEquals("失败：没人认领", log.entries().get(0).stateText());
    }

    @Test
    @DisplayName("G35：anchor 取的是开始那一刻的插入位置，跨轮不改写")
    void anchorIsCapturedAtStart() {
        anchor.set(0);
        log.onToolStart("a", "甲");
        anchor.set(5);
        log.onToolStart("b", "乙");
        log.onToolResult("a", true, "");
        assertEquals(0, log.entries().get(0).anchor);
        assertEquals(5, log.entries().get(1).anchor, "结束不会把锚点挪走");
    }

    @Test
    @DisplayName("G35：清空聊天时记录一起清")
    void clearDropsEverything() {
        log.onToolStart("a", "甲");
        log.onToolResult("a", true, "");
        assertFalse(log.isEmpty());
        log.clear();
        assertTrue(log.isEmpty());
        assertTrue(log.entries().isEmpty());
        String html = ChatLogHtml.build(List.of(), null, null, "", log.entries(), "空");
        assertTrue(html.contains("ya-empty"), "清完只剩空态：" + html);
    }

    @Test
    @DisplayName("G35：指纹随状态变化，条数上限不会被无限撑大")
    void fingerprintTracksStateAndLogIsCapped() {
        log.onToolStart("a", "甲");
        String running = log.fingerprint();
        log.onToolResult("a", true, "");
        assertFalse(running.equals(log.fingerprint()), "状态变了指纹必须变");

        for (int i = 0; i < ToolCallLog.MAX_ENTRIES + 10; i++) {
            log.onToolStart("tool_" + i, "第 " + i + " 次");
        }
        assertEquals(ToolCallLog.MAX_ENTRIES, log.size(), "超过上限要挤掉最老的");
        assertEquals("tool_10", log.entries().get(0).toolName, "留下的应该是最新的那批");
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        int at = 0;
        while ((at = haystack.indexOf(needle, at)) >= 0) {
            n++;
            at += needle.length();
        }
        return n;
    }
}
