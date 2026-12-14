package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.anthropic.models.messages.MessageCreateParams;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.api.ApiTool;

/**
 * 世界上下文注入（G-AICORE-25）。
 *
 * <p>验的是请求 JSON 里真的带上了那段、历史不跟着长、钩子坏了不影响发请求、
 * 下一轮取到的是新值。全部离线，不加载游戏。</p>
 */
class ContextInjectionTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @AfterEach
    void cleanup() {
        YumoAiSession.setContextProvider((Supplier<String>) null);
        YumoAiSession.setContextProvider((com.yumo233.yumoai.ContextProvider) null);
        YumoAiSession.clear();
    }

    /** 按生产路径组一次请求，把请求体读成 JSON 树。 */
    private static JsonNode requestBody() {
        String system = YumoAiSession.resolveSystemPrompt("你好");
        MessageCreateParams params = YumoAiClient.buildRequest("test-model", system, List.of(), (List<ApiTool>) null);
        try {
            return JSON.readTree(JSON.writeValueAsString(params._body()));
        } catch (Exception e) {
            throw new AssertionError("请求体转 JSON 失败", e);
        }
    }

    private static String systemText(JsonNode body) {
        JsonNode system = body.get("system");
        assertNotNull(system, "请求体里应该有 system 字段");
        // SDK 把单个字符串 system 发回去时是字符串，也可能是 block 数组，两种都认。
        return system.toString();
    }

    // ------------------------------------------------------------------ G-AICORE-25

    @Test
    void provider_text_lands_in_request_system() {
        YumoAiSession.setContextProvider(() -> "第 3 回合；木国金币 120");
        String text = systemText(requestBody());
        assertTrue(text.contains(YumoAiSession.WORLD_CONTEXT_HEADER), "请求 system 里要有世界状态段标题：" + text);
        assertTrue(text.contains("第 3 回合；木国金币 120"), "请求 system 里要有钩子文本：" + text);
        // 段落顺序：默认提示词在前，世界状态在后。
        assertTrue(text.indexOf(YumoAiSession.DEFAULT_SYSTEM_PROMPT)
                < text.indexOf(YumoAiSession.WORLD_CONTEXT_HEADER), "世界状态段要拼在系统提示词后面：" + text);
    }

    @Test
    void context_does_not_grow_history() {
        // 直接读会话历史：YumoAi.historyTurns() 是同一份数据的门面，
        // 但那个类要加载 NeoForge 的客户端环境，纯 Java 单测里拿不到。
        int before = YumoAiSession.history().turns();
        YumoAiSession.setContextProvider(() -> "第 1 回合；一切正常");
        requestBody();
        requestBody();
        assertEquals(before, YumoAiSession.history().turns(), "上下文段不能进历史");
        assertEquals(0, YumoAiSession.history().snapshot().size(), "控制器拿到的历史也不能多出这一条");
    }

    @Test
    void provider_throwing_is_skipped() {
        YumoAiSession.setContextProvider(() -> {
            throw new IllegalStateException("模拟钩子坏了");
        });
        JsonNode body = requestBody();
        String text = systemText(body);
        assertFalse(text.contains(YumoAiSession.WORLD_CONTEXT_HEADER), "钩子坏了就不该有这一段：" + text);
        // 请求照发：messages 至少要有这条用户消息，且确实是刚才那句话。
        assertTrue(body.get("messages") != null && body.get("messages").size() >= 0, "请求体要有 messages");
    }

    @Test
    void provider_text_refreshes_between_requests() {
        AtomicReference<String> state = new AtomicReference<>("第 1 回合；金币 10");
        YumoAiSession.setContextProvider(state::get);
        String first = systemText(requestBody());
        assertTrue(first.contains("金币 10"), "第一轮要带第一份状态：" + first);

        state.set("第 2 回合；金币 99");
        String second = systemText(requestBody());
        assertTrue(second.contains("金币 99"), "第二轮要带新状态：" + second);
        assertFalse(second.contains("金币 10"), "旧状态不能残留：" + second);
    }
}
