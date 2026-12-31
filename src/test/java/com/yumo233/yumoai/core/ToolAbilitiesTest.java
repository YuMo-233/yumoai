package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.api.ApiPlanListener;
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.api.ApiToolReply;

/**
 * 工具注册表与工具执行（G-AICORE-3 / G-AICORE-5）。
 *
 * <p>全部是纯 JUnit，不联网、不加载游戏。</p>
 */
class ToolAbilitiesTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @AfterEach
    void cleanup() {
        YumoAiTools.clear();
        YumoAiTools.setPlanListener(null);
        YumoAiTools.setPlanCardListener(null);
        YumoAiTools.setPlanConfirmHandler(null);
        YumoAiTools.setToolObserver(null);
    }

    /** 一个最小工具。 */
    private static ApiTool tool(String name) {
        return tool(name, reply -> reply.ok("{}"));
    }

    private static ApiTool tool(String name, Consumer<ApiToolReply> run) {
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
            public void execute(String inputJson, ApiToolReply reply) {
                run.accept(reply);
            }
        };
    }

    // ------------------------------------------------------------------ G-AICORE-3

    @Test
    void tool_registry_roundtrip() {
        YumoAiTools.clear();
        assertTrue(YumoAiTools.snapshot().isEmpty(), "一开始没有工具");

        YumoAiTools.register(tool("weather"));
        assertEquals(1, YumoAiTools.snapshot().size());
        assertNotNull(YumoAiTools.find("weather"));

        IllegalArgumentException duplicate = assertThrows(IllegalArgumentException.class,
                () -> YumoAiTools.register(tool("weather")));
        assertTrue(duplicate.getMessage().contains("重复"), "重名要说是重复：" + duplicate.getMessage());

        YumoAiTools.unregister("weather");
        assertNull(YumoAiTools.find("weather"));
        YumoAiTools.unregister("weather"); // 不存在：静默
        YumoAiTools.unregister(null);       // null：也不炸

        YumoAiTools.register(tool("a"));
        YumoAiTools.register(tool("b"));
        assertEquals(2, YumoAiTools.snapshot().size());
        YumoAiTools.clear();
        assertTrue(YumoAiTools.snapshot().isEmpty(), "clear 之后一个不剩");
    }

    @Test
    void reservedPlanNameIsRejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> YumoAiTools.register(tool(YumoAiTools.PLAN_TOOL_NAME)));
        assertTrue(e.getMessage().contains("submit_plan"), e.getMessage());
    }

    // ------------------------------------------------------------------ G-AICORE-5

    @Test
    void tool_reply_first_wins_and_timeout() {
        assertEquals(15_000L, YumoAiTools.TOOL_TIMEOUT_MS, "工单要求单次工具超时 15 秒");

        ApiTool twice = new ApiTool() {
            @Override
            public String name() {
                return "twice";
            }

            @Override
            public String description() {
                return "先 ok 再 fail";
            }

            @Override
            public String inputSchemaJson() {
                return "{}";
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                reply.ok("第一次的结果");
                reply.fail("第二次的失败");
            }
        };
        YumoAiTools.Outcome first = YumoAiTools.execute(twice, "{}", 1_000L);
        assertTrue(first.ok, "第一次 ok 应该赢");
        assertEquals("第一次的结果", first.text);

        ApiTool silent = new ApiTool() {
            @Override
            public String name() {
                return "silent";
            }

            @Override
            public String description() {
                return "永远不回话";
            }

            @Override
            public String inputSchemaJson() {
                return "{}";
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                // 故意不回复
            }
        };
        long started = System.nanoTime();
        YumoAiTools.Outcome timeout = YumoAiTools.execute(silent, "{}", 80L);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertFalse(timeout.ok);
        assertEquals("工具超时，没在规定时间内回话", timeout.text);
        assertTrue(elapsedMs < 5_000L, "测试用短超时，不该真等 15 秒，实际等了 " + elapsedMs + "ms");

        ApiTool boom = new ApiTool() {
            @Override
            public String name() {
                return "boom";
            }

            @Override
            public String description() {
                return "抛异常";
            }

            @Override
            public String inputSchemaJson() {
                return "{}";
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                throw new IllegalStateException("坏了");
            }
        };
        YumoAiTools.Outcome failed = YumoAiTools.execute(boom, "{}", 1_000L);
        assertFalse(failed.ok);
        assertEquals("工具执行出错：IllegalStateException", failed.text);
    }

    // ------------------------------------------------------------------ G-AICORE-4

    @Test
    void tool_request_absent_when_no_tools() throws Exception {
        MessageCreateParams params = YumoAiClient.buildRequest("m", "系统提示",
                List.of(MessageParam.ofUser("你好")), List.of());
        String json = JSON.writeValueAsString(params._body());
        assertFalse(json.contains("\"tools\""), "没注册工具时请求体里不许有 tools：\n" + json);

        MessageCreateParams with = YumoAiClient.buildRequest("m", "系统提示",
                List.of(MessageParam.ofUser("你好")), List.of(tool("weather")));
        String withJson = JSON.writeValueAsString(with._body());
        assertTrue(withJson.contains("\"tools\""), "注册了工具就要带 tools：\n" + withJson);
        assertTrue(withJson.contains("\"weather\""), withJson);
    }

    // ------------------------------------------------------------------ G-AICORE-7

    @Test
    void plan_parse_roundtrip() {
        com.yumo233.yumoai.api.ApiPlan plan = new com.yumo233.yumoai.api.ApiPlan();
        plan.summary = "去挖点木头";
        plan.risk = "晚上会有怪";
        plan.steps.add(new com.yumo233.yumoai.api.ApiPlan.Step("找树", "在附近找一棵树"));
        plan.steps.add(new com.yumo233.yumoai.api.ApiPlan.Step("砍树", "把树干全砍了"));
        plan.steps.add(new com.yumo233.yumoai.api.ApiPlan.Step("回家", "天黑前回基地"));

        String json = plan.toJson();
        com.yumo233.yumoai.api.ApiPlan back = com.yumo233.yumoai.api.ApiPlan.parse(json);
        assertEquals(plan.summary, back.summary);
        assertEquals(plan.risk, back.risk);
        assertEquals(plan.steps.size(), back.steps.size());
        for (int i = 0; i < plan.steps.size(); i++) {
            assertEquals(plan.steps.get(i).title, back.steps.get(i).title);
            assertEquals(plan.steps.get(i).detail, back.steps.get(i).detail);
        }

        IllegalArgumentException bad = assertThrows(IllegalArgumentException.class,
                () -> com.yumo233.yumoai.api.ApiPlan.parse("{这不是 JSON"));
        assertTrue(bad.getMessage().contains("JSON"), "坏 JSON 要给人话原因：" + bad.getMessage());

        IllegalArgumentException noSummary = assertThrows(IllegalArgumentException.class,
                () -> com.yumo233.yumoai.api.ApiPlan.parse("{\"steps\":[{\"title\":\"a\",\"detail\":\"b\"}]}"));
        assertTrue(noSummary.getMessage().contains("summary"), noSummary.getMessage());
    }

    @Test
    void submit_plan_only_when_listener_set() {
        assertFalse(YumoAiTools.planEnabled());
        assertNull(YumoAiTools.find(YumoAiTools.PLAN_TOOL_NAME));
        assertTrue(YumoAiTools.snapshot().isEmpty());

        YumoAiTools.setPlanListener(new ApiPlanListener() {
            @Override
            public void onPlan(com.yumo233.yumoai.api.ApiPlan plan) {
                // 空实现：只看工具在不在
            }
        });
        assertTrue(YumoAiTools.planEnabled());
        assertNotNull(YumoAiTools.find(YumoAiTools.PLAN_TOOL_NAME));
        assertEquals(1, YumoAiTools.snapshot().size());
        assertEquals(YumoAiTools.PLAN_TOOL_NAME, YumoAiTools.snapshot().get(0).name());

        YumoAiTools.setPlanListener(null);
        assertFalse(YumoAiTools.planEnabled());
        assertTrue(YumoAiTools.snapshot().isEmpty());
    }

    @Test
    void confirmationRequiresAnIntactSuccessfulToolReceipt() {
        String receipt = """
                {"status":"confirmation_required","plan":{"summary":"派开拓队","steps":[
                {"title":"出发","detail":"前往选定城址"}],"risk":"途中可能遇袭"}}
                """;
        ApiTool failed = tool("failed", reply -> reply.fail(receipt));
        assertNull(YumoAiTools.execute(failed, "{}", 1_000L).confirmationPlan);

        for (String text : List.of("请确认：" + receipt, receipt + "{}",
                receipt.replace("confirmation_required", "ready"))) {
            YumoAiTools.Outcome ordinary = YumoAiTools.execute(tool("ordinary", reply -> reply.ok(text)), "{}", 1_000L);
            assertTrue(ordinary.ok);
            assertEquals(text, ordinary.text);
            assertNull(ordinary.confirmationPlan);
        }

        ApiTool incomplete = tool("incomplete", reply -> reply.ok("""
                {"status":"confirmation_required","plan":{}}
                """));
        YumoAiTools.Outcome invalid = YumoAiTools.execute(incomplete, "{}", 1_000L);
        assertFalse(invalid.ok);
        assertNull(invalid.confirmationPlan);
    }

    @Test
    void submitPlanAcceptsOneStepAndRejectsOutOfRangePlans() throws Exception {
        AtomicReference<ApiPlan> shown = new AtomicReference<>();
        YumoAiTools.setPlanListener(shown::set);
        var stepsSchema = JSON.readTree(YumoAiTools.find("submit_plan").inputSchemaJson())
                .path("properties").path("steps");
        assertEquals(1, stepsSchema.path("minItems").asInt());
        assertEquals(6, stepsSchema.path("maxItems").asInt());

        ApiPlan plan = new ApiPlan();
        plan.summary = "派开拓队出发";
        plan.risk = "途中可能遇袭";
        assertFalse(YumoAiTools.submitPlan(plan.toJson()).ok);
        assertNull(shown.get());

        plan.steps.add(new ApiPlan.Step("派开拓队", "派队前往选定城址"));
        assertTrue(YumoAiTools.submitPlan(plan.toJson()).ok);
        ApiPlan oneStep = shown.get();
        assertEquals(plan.summary, oneStep.summary);
        assertEquals(1, oneStep.steps.size());

        for (int i = 0; i < 6; i++) {
            plan.steps.add(new ApiPlan.Step("核对城址", "核对城址资源"));
        }
        assertFalse(YumoAiTools.submitPlan(plan.toJson()).ok);
        assertEquals(oneStep, shown.get());
    }
}
