package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 拍照请求（G-AICORE-6）：image 块的 media type / base64 与输入一致；
 * 没配 mmproj 时直接 onError，不构造请求。
 */
class PhotoRequestTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @AfterEach
    void cleanup() {
        YumoAiClient.INLINE_CALLBACKS = false;
    }

    @Test
    void photo_request_builds_image_block() throws Exception {
        byte[] png = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4 };
        MessageParam photo = YumoAiClient.buildPhotoMessage("看看我在哪", png, "坐标 12 34 56，第 3 天");

        MessageCreateParams params = YumoAiClient.buildRequest("m", "sys", List.of(photo), List.of());
        String json = JSON.writeValueAsString(params._body());

        assertTrue(json.contains("\"type\":\"image\""), "要有 image 块：\n" + json);
        assertTrue(json.contains("\"media_type\":\"image/png\""), "media type 必须是 image/png：\n" + json);
        String expected = Base64.getEncoder().encodeToString(png);
        assertTrue(json.contains("\"" + expected + "\""), "base64 必须和输入字节一致：\n" + json);
        assertTrue(json.contains("看看我在哪"), "text 块要带玩家说的话：\n" + json);
        assertTrue(json.contains("坐标 12 34 56"), "text 块要带 extraContext：\n" + json);
    }

    @Test
    void photo_request_rejected_without_mmproj() {
        String guard = YumoAiClient.photoGuardMessage("");
        assertNotNull(guard, "没配 mmproj，guard 必须拦住");
        assertEquals("当前模型看不了图（没有视觉投影文件），先在设置里配上再拍", guard);
        assertNull(YumoAiClient.photoGuardMessage("D:/models/mmproj.gguf"), "配了 mmproj 不该拦");

        YumoAiClient.INLINE_CALLBACKS = true;
        final String[] errors = new String[1];
        final boolean[] done = new boolean[1];
        YumoAiClient.Listener listener = new YumoAiClient.Listener() {
            @Override
            public void onDelta(String accumulated) {
            }

            @Override
            public void onDone(String full, boolean truncated) {
                done[0] = true;
            }

            @Override
            public void onError(String friendly) {
                errors[0] = friendly;
            }
        };
        YumoAiClient.Request request = YumoAiClient.sendPhoto("拍一张", new byte[] { 1 }, null, listener, "");
        assertTrue(request.isDone(), "被拦下的请求要立即 markDone");
        assertEquals(guard, errors[0], "onError 要给同一条人话");
        assertFalse(done[0], "被拦下的请求不能走 onDone");
    }
}
