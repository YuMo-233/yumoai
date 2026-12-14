package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.anthropic.models.messages.MessageCreateParams;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.api.ApiToolReply;
import com.yumo233.yumoai.ui.ToolCallLog;

/**
 * G-AICORE-36：工具记录只给眼睛看，一个字都不许进模型上下文。
 *
 * <p>做法：装一个真的记录器 → 跑两次真工具调用 → 拿此刻的历史 / 系统提示 / 工具表组一份
 * 真请求体，然后在序列化后的 JSON 里找记录的痕迹。记录一旦漏进 {@code messages}，
 * 模型下一轮就会看到「⚙ 改成征兵 · 成功」这种旁白，越聊越怪。</p>
 */
class ToolRecordsStayOutOfContextTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 记录里才会出现的一串字，用来在请求体里搜。 */
    private static final String MARK = "记录探针标记-甲乙丙";

    @AfterEach
    void cleanup() {
        YumoAiTools.clear();
        YumoAiTools.setPlanListener(null);
        YumoAiTools.setPlanCardListener(null);
        YumoAiTools.setPlanConfirmHandler(null);
        YumoAiTools.setToolObserver(null);
        YumoAiTools.setBuiltinObserver(null);
        YumoAiSession.clear();
    }

    @Test
    @DisplayName("G36：带工具的对话结束后，请求体里没有记录文本")
    void recordsNeverEnterTheRequestBody() throws Exception {
        ToolCallLog log = new ToolCallLog();
        YumoAiTools.setBuiltinObserver(log);

        YumoAiTools.register(new ApiTool() {
            @Override
            public String name() {
                return "set_recruit";
            }

            @Override
            public String description() {
                return "把城改成征兵";
            }

            @Override
            public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{}}";
            }

            @Override
            public String humanLabel() {
                return MARK;
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                reply.ok("{\"changed\":3}");
            }
        });

        YumoAiTools.Outcome first = YumoAiTools.execute(YumoAiTools.find("set_recruit"), "{}", 5_000L);
        YumoAiTools.Outcome second = YumoAiTools.execute(YumoAiTools.find("set_recruit"), "{}", 5_000L);
        assertTrue(first.ok && second.ok);
        assertEquals(2, log.size(), "两次调用该留两行记录");

        // 对话正常收尾：只有玩家那句和 AI 的答话进历史。
        YumoAiSession.history().addUser("把我所有城改成征兵");
        YumoAiSession.history().addAssistant("已全部改为征兵。");

        MessageCreateParams params = YumoAiClient.buildRequest("test-model",
                YumoAiSession.resolveSystemPrompt("把我所有城改成征兵"),
                YumoAiSession.history().toParams(),
                YumoAiTools.snapshot());
        String body = JSON.writeValueAsString(params._body());

        assertTrue(body.contains("把我所有城改成征兵"), "玩家的原话当然要在请求里：" + body);
        assertTrue(body.contains("set_recruit"), "工具定义本身要在请求里，模型才知道能调");
        assertFalse(body.contains("⚙"), "记录行不许进请求体：" + body);
        assertFalse(body.contains(MARK), "记录里的标签不许进请求体：" + body);
        assertFalse(body.contains("进行中"), "记录状态不许进请求体：" + body);
        assertFalse(body.contains("· 成功"), "记录状态不许进请求体：" + body);
    }

    @Test
    @DisplayName("G36：记录不进历史条目，也不进系统提示")
    void recordsStayOutOfHistoryAndSystemPrompt() {
        ToolCallLog log = new ToolCallLog();
        YumoAiTools.setBuiltinObserver(log);
        YumoAiTools.register(new ApiTool() {
            @Override
            public String name() {
                return "noop";
            }

            @Override
            public String description() {
                return "什么都不做";
            }

            @Override
            public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{}}";
            }

            @Override
            public String humanLabel() {
                return MARK;
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                reply.fail("没办成，原因写在这里");
            }
        });

        YumoAiTools.execute(YumoAiTools.find("noop"), "{}", 5_000L);
        assertEquals(1, log.size());
        assertTrue(log.entries().get(0).failed(), "失败也得记下来");

        assertTrue(YumoAiSession.history().isEmpty(), "记录不许往历史里塞条目");
        String prompt = YumoAiSession.resolveSystemPrompt("随便说点什么");
        assertFalse(prompt.contains("⚙"), prompt);
        assertFalse(prompt.contains(MARK), prompt);
        assertFalse(prompt.contains("没办成，原因写在这里"), prompt);
        for (YumoAiHistory.Entry e : YumoAiSession.history().snapshot()) {
            assertFalse(e.text.contains("⚙"), "历史条目里不许有记录：" + e.text);
        }
    }

    @Test
    @DisplayName("G36：不装观察者时行为与以前完全一样（请求体也不多东西）")
    void withoutObserverNothingChanges() throws Exception {
        YumoAiTools.register(new ApiTool() {
            @Override
            public String name() {
                return "noop";
            }

            @Override
            public String description() {
                return "什么都不做";
            }

            @Override
            public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{}}";
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                reply.ok("{}");
            }
        });
        YumoAiTools.execute(YumoAiTools.find("noop"), "{}", 5_000L);

        MessageCreateParams params = YumoAiClient.buildRequest("test-model", "系统提示",
                java.util.List.of(), YumoAiTools.snapshot());
        String body = JSON.writeValueAsString(params._body());
        assertFalse(body.contains("⚙"), body);
    }
}
