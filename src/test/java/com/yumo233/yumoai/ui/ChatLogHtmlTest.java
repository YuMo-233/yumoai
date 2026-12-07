package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.core.YumoAiHistory;

/**
 * G-AICORE-37：工具记录在 {@code #ya-log} 里的顺序，以及「重画之后还在」。
 *
 * <p>要防的是两种翻车：一是记录被排到所有消息前后（看着像 AI 先干活后提问），
 * 二是 {@code logKey} 指纹没带上记录，导致工具结束后 DOM 不重建、那行永远停在「进行中」。
 * 指纹算在 {@link ChatLogHtml#key} 里，重画走 {@link ChatLogHtml#build}，两边都是纯函数。</p>
 */
class ChatLogHtmlTest {

    private static YumoAiHistory history(String... texts) {
        YumoAiHistory h = new YumoAiHistory();
        for (int i = 0; i < texts.length; i++) {
            if (i % 2 == 0) {
                h.addUser(texts[i]);
            } else {
                h.addAssistant(texts[i]);
            }
        }
        return h;
    }

    @Test
    @DisplayName("G37：记录插在「玩家问」和「AI 答」之间，不在最前也不在最后")
    void recordsSitBetweenTheQuestionAndTheAnswer() {
        YumoAiHistory h = history("把我所有城改成征兵", "已全部改为征兵。");
        ToolCallLog log = new ToolCallLog();
        log.setAnchorSource(() -> 1); // 第 0 条（玩家的话）已经在历史里，答案还没到

        log.onToolStart("set_recruit", "改成征兵");
        log.onToolResult("set_recruit", true, "3 座城");

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", log.entries(), "");
        int question = html.indexOf("把我所有城改成征兵");
        int row = html.indexOf("class=\"ya-tool");
        int answer = html.indexOf("已全部改为征兵");
        assertTrue(question >= 0 && row >= 0 && answer >= 0, html);
        assertTrue(question < row, "记录得排在玩家的话后面：" + html);
        assertTrue(row < answer, "记录得排在 AI 的答话前面：" + html);
    }

    @Test
    @DisplayName("G37：本轮还没回答时，记录排在待发的用户消息之后（先问、再跑工具）")
    void recordsInFlightFollowThePendingUserMessage() {
        ToolCallLog log = new ToolCallLog();
        log.setAnchorSource(() -> 1); // 历史 0 条 + 待发那句占 1 位
        log.onToolStart("query_world", "看看世界");
        log.onToolResult("query_world", true, "晴天");

        String html = ChatLogHtml.build(List.of(), "把我所有城改成征兵", null, "", log.entries(), "");
        assertTrue(html.indexOf("把我所有城改成征兵") < html.indexOf("class=\"ya-tool"), html);
    }

    @Test
    @DisplayName("G37：三座城三次调用 → 三行，只改自己的状态，顺序不变")
    void threeCallsKeepOrder() {
        YumoAiHistory h = history("三座城改征兵", "改完了。");
        ToolCallLog log = new ToolCallLog();
        log.setAnchorSource(() -> 1);
        for (int i = 0; i < 3; i++) {
            log.onToolStart("set_recruit", "第 " + (i + 1) + " 座城");
        }
        log.onToolResult("set_recruit", true, "主城好了");
        log.onToolResult("set_recruit", false, "东城没权限");
        // 第三座还在跑

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", log.entries(), "");
        int first = html.indexOf("第 1 座城");
        int second = html.indexOf("第 2 座城");
        int third = html.indexOf("第 3 座城");
        assertTrue(first > 0 && first < second && second < third, html);
        assertEquals(3, count(html, "class=\"ya-tool ya-tool-"));
        assertTrue(html.contains("失败：东城没权限"));
        assertTrue(html.contains("进行中"), "第三座还该在进行中");
    }

    @Test
    @DisplayName("G37：指纹带上了记录；工具结束时历史没动，指纹也必须变")
    void fingerprintIncludesRecords() {
        YumoAiHistory h = history("把我所有城改成征兵", "已全部改为征兵。");
        ToolCallLog log = new ToolCallLog();
        log.setAnchorSource(() -> 1);

        String empty = ChatLogHtml.key(h.snapshot(), null, null, log);
        log.onToolStart("set_recruit", "改成征兵");
        String started = ChatLogHtml.key(h.snapshot(), null, null, log);
        log.onToolResult("set_recruit", true, "3 座城");
        String finished = ChatLogHtml.key(h.snapshot(), null, null, log);

        assertNotEquals(empty, started, "记录出现要换指纹，否则这行画不出来");
        assertNotEquals(started, finished, "记录结束也要换指纹，否则一直停在「进行中」");
        assertTrue(finished.contains(log.fingerprint()), "指纹里要能看见记录那一串：" + finished);
    }

    @Test
    @DisplayName("G37：重建两次结果一模一样（流式/新消息触发的重画不会打乱顺序或丢行）")
    void rebuildIsStableAndKeepsRecords() {
        YumoAiHistory h = history("把我所有城改成征兵", "已全部改为征兵。");
        ToolCallLog log = new ToolCallLog();
        log.setAnchorSource(() -> 1);
        log.onToolStart("set_recruit", "改成征兵");
        log.onToolResult("set_recruit", true, "3 座城");

        String once = ChatLogHtml.build(h.snapshot(), null, null, "", log.entries(), "");
        String twice = ChatLogHtml.build(h.snapshot(), null, null, "", log.entries(), "");
        assertEquals(once, twice, "同样的状态必须画出同样的 DOM 串");
        assertEquals(1, count(twice, "class=\"ya-tool ya-tool-"));

        // 模拟「新的一句话进来又答完」：历史长了，老记录仍留在原位。
        h.addUser("那西城呢");
        h.addAssistant("西城也改了。");
        String later = ChatLogHtml.build(h.snapshot(), null, null, "", log.entries(), "");
        assertTrue(later.indexOf("class=\"ya-tool") < later.indexOf("那西城呢"),
                "老记录不该被新消息冲到后面：" + later);
        assertEquals(1, count(later, "class=\"ya-tool ya-tool-"));
    }

    @Test
    @DisplayName("G37：空聊天 + 有记录时不出「还没有聊过」的空态")
    void recordsSuppressEmptyHint() {
        ToolCallLog log = new ToolCallLog();
        log.onToolStart("query_world", "看看世界");
        String html = ChatLogHtml.build(List.of(), null, null, "", log.entries(), "还没有聊过。");
        assertFalse(html.contains("ya-empty"), html);
        assertTrue(html.contains("看看世界"));
    }

    @Test
    @DisplayName("G37：流式中那条排在记录之后，错误也在后面")
    void liveAndErrorComeAfterRecords() {
        ToolCallLog log = new ToolCallLog();
        log.setAnchorSource(() -> 1);
        log.onToolStart("set_recruit", "改成征兵");
        String html = ChatLogHtml.build(List.of(), "改征兵", "出错了", "正在说", log.entries(), "");
        int pending = html.indexOf("改征兵");
        int row = html.indexOf("class=\"ya-tool");
        int live = html.indexOf("ya-live");
        int error = html.indexOf("出错了");
        assertTrue(pending < row, html);
        assertTrue(row < error && error < live,
                "顺序应是 记录 → 错误 → 流式：" + html);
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
