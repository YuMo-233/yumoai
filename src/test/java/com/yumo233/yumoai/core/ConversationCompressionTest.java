package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlockParam;
import com.yumo233.yumoai.memory.ChatMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConversationCompressionTest {
    @TempDir Path directory;

    @AfterEach
    void disconnect() {
        YumoAiTools.setHistoryFilter(null);
        ChatMemory.disconnect();
    }

    @Test void filtersOnlyModelCopiesIncludingOldSummary() {
        connect("projection");
        var history = new YumoAiHistory();
        history.addCompletedTurn("等到50再出发", List.of(), "人口47");
        ChatMemory.summary("人口47，先往东");
        YumoAiTools.setHistoryFilter(s -> s.replace("人口47", "旧读数"));
        var ctx = ConversationCompression.prepare(history, ChatMemory.epoch(), () -> true);
        assertFalse(ctx.memory().contains("47"));
        assertTrue(ctx.memory().contains("先往东"));
        var turn = ctx.recent().getFirst();
        assertEquals("等到50再出发", turn.user().text);
        assertEquals("旧读数", turn.entries().getLast().text);
        assertEquals("人口47", history.snapshot().getLast().text);
        assertTrue(ChatMemory.summary().contains("47"));
    }

    @Test
    void archivesCompletedEarlyTurnsOnceAndKeepsTheFullTranscript() {
        connect("first");
        YumoAiHistory history = new YumoAiHistory();
        history.addUser("没有完成的输入");
        history.addCompletedTurn("只有工具的成功轮", List.of(), "");
        addTurns(history, 12);
        var transcript = history.snapshot();
        long epoch = ChatMemory.epoch();
        var context = ConversationCompression.prepare(history, epoch, () -> ChatMemory.epoch() == epoch);

        assertEquals(10, context.recent().size());
        assertEquals("问题第2轮", context.recent().getFirst().user().text);
        assertEquals("问题第11轮", context.recent().getLast().user().text);
        assertEquals(transcript, history.snapshot());
        String summary = ChatMemory.summary();
        assertTrue(summary.contains("只有工具的成功轮"));
        assertTrue(summary.contains("问题第0轮｜回复：答复第0轮"));
        assertTrue(summary.contains("问题第1轮｜回复：答复第1轮"));
        assertFalse(summary.contains("没有完成的输入"));
        assertFalse(summary.contains("问题第2轮"));
        assertTrue(context.memory().contains(summary));

        ConversationCompression.prepare(history, epoch, () -> true);
        assertEquals(summary, ChatMemory.summary());
        history.addCompletedTurn("刚完成的当前轮", List.of(), "刚答完");
        ConversationCompression.prepare(history, epoch, () -> true);
        assertEquals(summary + (char) 10 + "玩家：问题第2轮｜回复：答复第2轮", ChatMemory.summary());
        assertFalse(ChatMemory.summary().contains("刚完成的当前轮"));
    }

    @Test
    void retainsSavedSummaryAfterReconnectAndRejectsAnOldWorldRequest() {
        connect("first");
        YumoAiHistory history = new YumoAiHistory();
        addTurns(history, 12);
        long oldEpoch = ChatMemory.epoch();
        ConversationCompression.prepare(history, oldEpoch, () -> true);
        String saved = ChatMemory.summary();
        assertFalse(saved.isBlank());

        ChatMemory.disconnect();
        connect("first");
        var reloaded = ConversationCompression.prepare(new YumoAiHistory(), ChatMemory.epoch(), () -> true);
        assertTrue(reloaded.memory().contains(saved));
        assertTrue(reloaded.recent().isEmpty());
        ChatMemory.switchWorld("second");
        var stale = ConversationCompression.prepare(history, oldEpoch, () -> ChatMemory.epoch() == oldEpoch);
        assertTrue(stale.recent().isEmpty());
        assertTrue(stale.memory().isEmpty());
        assertTrue(ChatMemory.summary().isEmpty());
    }

    @Test
    void boundsTheSizeOfOlderConversationExtracts() {
        YumoAiHistory history = new YumoAiHistory();
        for (int i = 0; i < 500; i++) {
            history.addCompletedTurn("问题" + i + "甲".repeat(300), List.of(), "乙".repeat(400));
        }
        var window = history.window(7, ConversationCompression.RECENT_TURNS, 32);
        String summary = ConversationCompression.summarize("以前的摘要", window.early());
        assertEquals(500, history.turns());
        assertEquals(10, window.recent().size());
        assertEquals(32, window.early().size());
        assertTrue(summary.length() <= ConversationCompression.SUMMARY_CHARS);
        assertTrue(summary.startsWith("玩家："));
        assertTrue(summary.contains("问题489"));
        assertFalse(summary.contains("问题490"));
    }

    @Test
    void prioritizesTwoRecentTurnsAndTrimsMemoryAfterTheFixedSystemPrefix() {
        YumoAiHistory history = new YumoAiHistory();
        for (int i = 0; i < 4; i++) {
            history.addCompletedTurn("甲".repeat(200), List.of(), "乙".repeat(200));
        }
        var recent = history.window(7, 10, 32).recent();
        MessageParam current = MessageParam.ofUser("现在请回答");
        var window = new ConversationCompression.RequestWindow(
                recent, current, 0, YumoAiClient.HISTORY_BUDGET - 1_100);
        String memory = "丙".repeat(2000);
        long memoryBudget = window.fit(memory, 0);
        String system = ConversationCompression.withMemory("固定提示和当前世界", memory, memoryBudget);
        assertEquals(5, window.messages().size());
        assertEquals(current, window.messages().getLast());
        assertTrue(system.startsWith("固定提示和当前世界"));
        assertTrue(system.contains("丙"));
        assertFalse(system.contains(memory));
        assertTrue(ConversationCompression.textTokens(system.substring("固定提示和当前世界".length())) <= memoryBudget);
    }

    @Test
    void dropsOlderToolUseAndResultTogetherAndRejectsAnOversizedRequiredMessage() {
        MessageParam current = MessageParam.ofUser("现在的请求");
        MessageParam useA = toolUse("a");
        MessageParam resultA = toolResult("a");
        MessageParam useB = toolUse("b");
        MessageParam resultB = toolResult("b");
        var window = new ConversationCompression.RequestWindow(
                List.of(), current, 0, YumoAiClient.HISTORY_BUDGET - 1_000);
        window.addExchange(useA, resultA);
        window.addExchange(useB, resultB);
        assertTrue(window.fit("", 0) >= 0);
        assertEquals(List.of(current, useB, resultB), window.messages());

        var oversized = new ConversationCompression.RequestWindow(
                List.of(), MessageParam.ofUser("大".repeat((int) YumoAiClient.HISTORY_BUDGET + 1)), 0, 0);
        assertEquals(-1, oversized.fit("", 0));

        String capped = ConversationCompression.capToolResult("结".repeat(6_000), 500);
        assertTrue(capped.endsWith("…（结果太长，截断了）"));
        assertTrue(ConversationCompression.textTokens(capped) <= 500);
    }

    private void connect(String world) {
        ChatMemory.connect(directory, "player", "local");
        ChatMemory.switchWorld(world);
    }

    private static void addTurns(YumoAiHistory history, int count) {
        for (int i = 0; i < count; i++) {
            history.addCompletedTurn("问题第" + i + "轮", List.of(), "答复第" + i + "轮");
        }
    }

    private static MessageParam toolUse(String id) {
        var block = ToolUseBlockParam.builder().id(id).name("test_tool").input(JsonValue.from(Map.of())).build();
        return MessageParam.ofAssistantOfContentBlockParams(List.of(ContentBlockParam.ofToolUse(block)));
    }

    private static MessageParam toolResult(String id) {
        var block = ToolResultBlockParam.builder().toolUseId(id).content("结".repeat(600)).build();
        return MessageParam.ofUserOfContentBlockParams(List.of(ContentBlockParam.ofToolResult(block)));
    }
}
