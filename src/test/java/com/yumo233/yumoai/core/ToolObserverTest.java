package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.api.ApiToolObserver;
import com.yumo233.yumoai.api.ApiToolReply;

/**
 * 工具过程可见（G-AICORE-26）。
 *
 * <p>验的是：挂上 observer 后，一次工具执行能收到「开始 → 结果」两次回调，
 * 参数对得上；没挂 observer 时执行照旧、不炸。全部离线。</p>
 */
class ToolObserverTest {

    @AfterEach
    void cleanup() {
        YumoAiTools.clear();
        YumoAiTools.setToolObserver(null);
        YumoAiTools.setPlanListener(null);
        YumoAiTools.setPlanCardListener(null);
    }

    /** 记下每次回调，顺便校验线程/顺序。 */
    private static final class Recorder implements ApiToolObserver {
        final List<String> events = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        final List<Boolean> oks = new ArrayList<>();
        final List<String> briefs = new ArrayList<>();

        @Override
        public void onToolStart(String toolName, String humanLabel) {
            events.add("start:" + toolName);
            labels.add(humanLabel);
        }

        @Override
        public void onToolResult(String toolName, boolean ok, String brief) {
            events.add("result:" + toolName);
            oks.add(ok);
            briefs.add(brief);
        }
    }

    private static ApiTool tool(String name, String label, String resultText, boolean ok) {
        return new ApiTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "测试工具";
            }

            @Override
            public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{}}";
            }

            @Override
            public String humanLabel() {
                return label;
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                if (ok) {
                    reply.ok(resultText);
                } else {
                    reply.fail(resultText);
                }
            }
        };
    }

    // ------------------------------------------------------------------ G-AICORE-26

    @Test
    void observer_gets_start_then_result() {
        Recorder recorder = new Recorder();
        YumoAiTools.setToolObserver(recorder);

        YumoAiTools.Outcome outcome = YumoAiTools.execute(
                tool("query_world", "正在查局势", "{\"peace\":true}", true), "{}", 5_000L);

        assertTrue(outcome.ok, "工具本身应该成功：" + outcome.text);
        assertEquals(List.of("start:query_world", "result:query_world"), recorder.events, "顺序必须是 start→result");
        assertEquals("正在查局势", recorder.labels.get(0), "humanLabel 要原样传下去");
        assertEquals(1, recorder.oks.size());
        assertTrue(recorder.oks.get(0), "结果回调要说是成功");
        assertTrue(recorder.briefs.get(0).contains("peace"), "brief 要带结果内容：" + recorder.briefs.get(0));
    }

    @Test
    void failing_tool_reports_false_and_short_brief() {
        Recorder recorder = new Recorder();
        YumoAiTools.setToolObserver(recorder);

        String longText = "第一行\n第二行" + "啊".repeat(200);
        YumoAiTools.execute(tool("boom", "正在试", longText, false), "{}", 5_000L);

        assertFalse(recorder.oks.get(0), "失败的工具要报 false");
        String brief = recorder.briefs.get(0);
        assertNotNull(brief);
        assertTrue(brief.length() <= 60, "brief 不能超过 60 字，实际：" + brief.length());
        assertFalse(brief.contains("\n"), "brief 要压成一行：" + brief);
    }

    @Test
    void no_observer_means_no_callback_and_no_npe() {
        // 故意不挂 observer：执行路径必须和以前一样，一次回调都没有、也不炸。
        YumoAiTools.Outcome outcome = YumoAiTools.execute(
                tool("quiet", "悄悄跑", "{\"ok\":1}", true), "{}", 5_000L);
        assertTrue(outcome.ok, "没 observer 工具照样跑：" + outcome.text);

        // 参数为 null 的工具也不能因为 observer 为空而炸。
        YumoAiTools.Outcome nullTool = YumoAiTools.execute(null, "{}", 5_000L);
        assertFalse(nullTool.ok);
    }
}
