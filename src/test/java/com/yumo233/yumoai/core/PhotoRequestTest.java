package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.core.VisionCapability.State;

/**
 * 拍照请求（G-AICORE-6 / G189-05）。
 *
 * <p>看不了图时<b>不拦截</b>：请求照发、消息体里不带 image 块，只带「拍了一张截图但当前模型
 * 看不了图」+ 玩家原话 + 本轮上下文；截图照常落盘，历史里照常留着照片条目。</p>
 */
class PhotoRequestTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String PNG_HEADER =
            new String(new byte[] { (byte) 0x89, 'P', 'N', 'G', (byte) 0xFF, 0x0D, 0x0A, 0x1A, 0x0A });

    @AfterEach
    void cleanup() {
        YumoAiClient.INLINE_CALLBACKS = false;
        YumoAiClient.PHOTO_TURN_SINK = null;
        VisionCapability.setFetcher(null);
        VisionCapability.reset();
    }

    /** 把 VisionCapability 钉死成某个状态；传 {@code null} 表示 UNKNOWN。 */
    private void vision(State state) {
        if (state == null) {
            VisionCapability.reset();
            return;
        }
        String body = "{\"modalities\":{\"vision\":" + (state == State.YES ? "true" : "false") + "}}";
        VisionCapability.setFetcher((base, key) -> new VisionCapability.Props(200, body));
        assertEquals(state, VisionCapability.probeNow("http://127.0.0.1:9", "", true),
                "测试桩和 VisionCapability.parseProps 不一致，先修桩");
    }

    private YumoAiClient.Listener recordingListener(String[] errors, boolean[] done) {
        return new YumoAiClient.Listener() {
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
    }

    /** 拿这一轮真正要发的东西：{@code PHOTO_TURN_SINK} 截下来的。 */
    private PromptComposer.UserTurn sendPhotoTurn(String text, byte[] png, String extraContext, String imagePath) {
        List<PromptComposer.UserTurn> sink = new java.util.ArrayList<>(1);
        YumoAiClient.PHOTO_TURN_SINK = sink::add;
        YumoAiClient.Request request = YumoAiClient.sendPhoto(text, png, extraContext,
                new NoopListener(), "D:/models/mmproj.gguf", imagePath, com.yumo233.yumoai.PhotoAim.block(12, 64, 34));
        assertTrue(request.isDone(), "单测钩子只截这一轮，不做网络请求");
        assertEquals(1, sink.size(), "这一轮要发的东西必须被截到");
        return sink.get(0);
    }

    /** 这一轮真正要发出的请求体（system + 最后一条 user 消息）。 */
    private JsonNode requestBody(PromptComposer.UserTurn turn) throws Exception {
        YumoAiHistory history = YumoAiSession.history().copy();
        history.addUser(turn.historyText(), turn.imagePath());
        MessageCreateParams params = YumoAiClient.buildRequest("m", YumoAiClient.systemPromptOf(turn),
                List.of(turn.photoMessage()), List.of());
        return JSON.readTree(JSON.writeValueAsString(params._body()));
    }

    /** 请求体最后一条 user 消息的全部文本块拼一起。 */
    private String lastUserText(JsonNode body) {
        JsonNode content = body.get("messages").get(body.get("messages").size() - 1).get("content");
        if (content == null || content.isNull()) {
            return "";
        }
        // 只有文字时 SDK 序列化成一整个字符串，带了 image 才是块数组，两种都认。
        if (content.isTextual()) {
            return content.asText() + "\n";
        }
        StringBuilder out = new StringBuilder();
        for (JsonNode block : content) {
            String type = block.has("type") ? block.get("type").asText() : "";
            if ("text".equals(type)) {
                out.append(block.get("text").asText()).append('\n');
            }
        }
        return out.toString();
    }

    private boolean lastUserHasImage(JsonNode body) {
        JsonNode content = body.get("messages").get(body.get("messages").size() - 1).get("content");
        if (content == null || !content.isArray()) {
            return false;
        }
        for (JsonNode block : content) {
            if (block.has("type") && "image".equals(block.get("type").asText())) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 看不了图：降级

    @Test
    void photo_degraded_request_still_goes_out_without_image() throws Exception {
        vision(State.NO);
        PromptComposer.UserTurn turn = sendPhotoTurn("看看这边",
                (PNG_HEADER + "shot").getBytes(java.nio.charset.StandardCharsets.UTF_8), "坐标 12 34 56，第 3 天",
                "photos/shot-1-1.png");

        assertTrue(turn.photoMessage() != null, "看不了图也要把请求发出去");
        JsonNode body = requestBody(turn);
        assertFalse(lastUserHasImage(body), "降级请求的 user 消息里不能有 image 块：\n" + body);

        String text = lastUserText(body);
        assertTrue(text.contains(YumoAiClient.DEGRADED_PHOTO_PREFIX), "要说清楚为什么没有图：\n" + text);
        assertTrue(text.contains("看看这边"), "得带玩家写的话：\n" + text);
        assertTrue(text.contains("坐标 12 34 56"), "extraContext 也拼进降级请求里：\n" + text);
        assertTrue(body.get("system").asText().contains("本轮是拍照轮，玩家刚拍了一张截图"),
                "降级这一轮仍然是拍照轮，系统提示里要有拍照轮小节：\n" + body.get("system").asText());
        assertTrue(body.get("system").asText().contains("方块坐标 (12, 64, 34)"),
                "取景坐标要进拍照轮小节：\n" + body.get("system").asText());
    }

    @Test
    void photo_degraded_keeps_photo_entry_in_history() {
        vision(State.NO);
        PromptComposer.UserTurn turn = sendPhotoTurn("", (PNG_HEADER + "shot").getBytes(),
                null, "photos/shot-2-2.png");

        assertEquals("", turn.historyText(), "玩家没写字 → 历史条目是纯图（界面上只显示照片）");
        assertEquals("photos/shot-2-2.png", turn.imagePath(), "历史里的照片路径不能丢");
        YumoAiHistory.Entry entry = new YumoAiHistory.Entry(true, turn.historyText(), turn.imagePath());
        assertEquals(YumoAiHistory.PHOTO_PLACEHOLDER, entry.modelText(),
                "降级了历史里也得留着照片条目，换视觉模型后还能回看");
    }

    @Test
    void photo_degraded_stores_photo_on_disk() throws Exception {
        Path dir = Files.createTempDirectory("yumoai-photo-store");
        try {
            byte[] png = (PNG_HEADER + "shot").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            long before = PhotoStore.savedCount();
            String relative = PhotoStore.save(dir, png, List.of());
            assertNotNull(relative, "落盘失败会退化成纯文字，拍照不该因为这个整个失败");
            assertTrue(relative.startsWith("photos/"), "面板靠这个前缀画 <img>：" + relative);
            Path file = PhotoStore.photosDir(dir).resolve(PhotoStore.fileNameOf(relative));
            assertTrue(Files.isRegularFile(file), "PNG 真的要写下去：" + file);
            assertEquals(before + 1, PhotoStore.savedCount(), "「第几张」要用这个数");
        } finally {
            delete(dir);
        }
    }

    // ------------------------------------------------------------------ 能看图：照旧带图

    @Test
    void photo_with_vision_still_sends_image_block() throws Exception {
        vision(State.YES);
        byte[] png = (PNG_HEADER + "shot").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MessageParam photo = YumoAiClient.buildPhotoMessage("看看我在哪", png, "坐标 12 34 56");

        MessageCreateParams params = YumoAiClient.buildRequest("m", "sys", List.of(photo), List.of());
        String json = JSON.writeValueAsString(params._body());

        assertTrue(json.contains("\"type\":\"image\""), "要有 image 块：\n" + json);
        assertTrue(json.contains("\"media_type\":\"image/png\""), "media type 必须是 image/png：\n" + json);
        String expected = java.util.Base64.getEncoder().encodeToString(png);
        assertTrue(json.contains("\"" + expected + "\""), "base64 必须和输入字节一致：\n" + json);
        assertTrue(json.contains("看看我在哪"), "text 块要带玩家说的话：\n" + json);
        assertTrue(json.contains("坐标 12 34 56"), "text 块要带 extraContext：\n" + json);
    }

    // ------------------------------------------------------------------ guard 的语义

    @Test
    void photo_guard_degrades_instead_of_blocking() {
        assertNotNull(YumoAiClient.photoGuardMessage(""), "没配 mmproj 时给出降级说明（不是拦截）");

        vision(State.NO);
        assertNotNull(YumoAiClient.photoGuardMessage("D:/models/mmproj.gguf"),
                "引擎说看不了图时也给降级说明（不是拦截）");

        vision(State.YES);
        assertNull(YumoAiClient.photoGuardMessage("D:/models/mmproj.gguf"), "看得到图就不提示");
    }

    @Test
    void photo_request_degraded_sends_not_errors() throws Exception {
        vision(State.NO);
        final String[] errors = new String[1];
        List<PromptComposer.UserTurn> sink = new java.util.ArrayList<>(1);
        YumoAiClient.PHOTO_TURN_SINK = sink::add;
        YumoAiClient.Request request = YumoAiClient.sendPhoto("拍一张",
                (PNG_HEADER + "shot").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                null, recordingListener(errors, new boolean[1]), "D:/models/mmproj.gguf", "photos/shot-9-9.png");

        assertTrue(request.isDone(), "降级请求走的是同一轮收尾，不挂住");
        assertNull(errors[0], "降级不是失败，不能把错误甩给玩家");
        assertEquals(1, sink.size(), "这一轮的请求照样发出去了");
        assertNotNull(sink.get(0).photoMessage(), "发的是一条纯文本消息，不是空消息");
        assertFalse(JSON.writeValueAsString(
                        YumoAiClient.buildRequest("m", "s", List.of(sink.get(0).photoMessage()), List.of())._body())
                .contains("\"image\""), "降级这一轮不能带 image 块");
    }

    private static final class NoopListener implements YumoAiClient.Listener {
        @Override
        public void onDelta(String accumulated) {
        }

        @Override
        public void onDone(String full, boolean truncated) {
        }

        @Override
        public void onError(String friendly) {
        }
    }

    private static void delete(Path dir) throws Exception {
        try (var stream = Files.walk(dir)) {
            for (Path p : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
