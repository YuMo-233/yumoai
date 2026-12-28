package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yumo233.yumoai.PhotoAim;
import com.yumo233.yumoai.PhotoAttachment;
import com.yumo233.yumoai.model.NodeStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PhotoBatchHttpTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MESSAGE_START = """
            {"type":"message_start","message":{"id":"msg_test","type":"message","role":"assistant",
            "model":"local-model","content":[],"stop_reason":null,"stop_sequence":null,
            "usage":{"input_tokens":1,"output_tokens":0}}}
            """;

    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final List<List<String>> started = new CopyOnWriteArrayList<>();
    private final Recorder listener = new Recorder();
    private HttpServer server;

    @BeforeEach
    void setUp() {
        YumoAiClient.INLINE_CALLBACKS = true;
        YumoAiSession.history().clear();
        VisionCapability.setFetcher(null);
    }

    @AfterEach
    void cleanUp() {
        if (server != null) {
            server.stop(0);
        }
        YumoAiClient.activeId = -1L;
        YumoAiClient.INLINE_CALLBACKS = false;
        YumoAiSession.history().clear();
        VisionCapability.setFetcher(null);
    }

    @Test
    void postsCompleteOrderedPngsInOneUserTurnAndKeepsThemThroughToolRound() throws Exception {
        NodeStatus node = startServer(true, false);
        List<PhotoAttachment> photos = List.of(photo(0x112233, 1), photo(0x445566, 2),
                photo(0x778899, 3), photo(0x00aaee, 4));
        String text = "  看第一张和第四张。\n把区别说清楚。  ";
        List<String> paths = photos.stream().map(PhotoAttachment::imagePath).toList();

        YumoAiClient.Request request = PhotoTurnBuilder.sendPhotos(text, photos, "背景信息", listener,
                started::add, () -> node);

        assertEquals(List.of(paths), started, "发起通知必须在返回句柄前完成");
        assertTrue(listener.finished.await(8, TimeUnit.SECONDS));
        assertTrue(request.isDone());
        assertNull(listener.error.get());
        assertEquals("收到", listener.reply.get());
        assertEquals(2, requests.size());
        JsonNode first = requests.get(0).path("messages");
        JsonNode second = requests.get(1).path("messages");
        assertEquals(1, first.size(), "四张图只算一个玩家消息");
        assertEquals(3, second.size());
        assertEquals("user", first.get(0).path("role").asText());
        assertEquals(first.get(0), second.get(0));
        assertEquals("tool_use", second.get(1).path("content").get(0).path("type").asText());
        assertEquals("tool_result", second.get(2).path("content").get(0).path("type").asText());
        assertEquals("toolu_photo", second.get(2).path("content").get(0).path("tool_use_id").asText());

        JsonNode content = first.get(0).path("content");
        assertEquals(5, content.size());
        for (int i = 0; i < photos.size(); i++) {
            JsonNode block = content.get(i);
            assertEquals("image", block.path("type").asText());
            assertEquals("image/png", block.path("source").path("media_type").asText());
            byte[] png = Base64.getDecoder().decode(block.path("source").path("data").asText());
            assertArrayEquals(photos.get(i).png(), png);
            assertNotNull(ImageIO.read(new ByteArrayInputStream(png)));
        }
        assertEquals("text", content.get(4).path("type").asText());
        assertEquals(text + "\n背景信息", content.get(4).path("text").asText());

        List<YumoAiHistory.Entry> entries = YumoAiSession.history().snapshot();
        assertEquals(2, entries.size());
        assertTrue(entries.getFirst().user);
        assertEquals(text, entries.getFirst().text);
        assertEquals(paths, entries.getFirst().imagePaths);
        assertEquals(paths.getFirst(), entries.getFirst().imagePath);
        assertEquals(paths, PhotoStore.referencedPaths(entries));
    }

    @Test
    void unavailableOrNonVisionNodeDoesNotAnnounceSend() throws Exception {
        NodeStatus node = startServer(false, false);
        List<PhotoAttachment> photos = List.of(photo(0, 1));
        YumoAiClient.Request noModel = PhotoTurnBuilder.sendPhotos("玩家的话", photos, null, listener,
                started::add, () -> NodeStatus.NONE);
        assertTrue(noModel.isDone());
        assertTrue(listener.error.get().contains("没有可用模型"));
        YumoAiClient.Request noVision = PhotoTurnBuilder.sendPhotos("玩家的话", photos, null, listener,
                started::add, () -> node);
        assertTrue(noVision.isDone());
        assertTrue(listener.error.get().contains("不支持看图"));
        assertTrue(requests.isEmpty());
        assertTrue(started.isEmpty());
        assertTrue(YumoAiSession.history().isEmpty());
    }

    @Test
    void localVisionWindowReservesRoomForEachAttachment() {
        assertEquals(YumoAiClient.CONTEXT_SIZE, EngineProcessController.contextSize(false));
        assertEquals(YumoAiClient.CONTEXT_SIZE + PhotoAttachment.MAX_PER_MESSAGE * 1024,
                EngineProcessController.contextSize(true));
    }

    @Test
    void httpErrorDoesNotRecordSuccessfulTurn() throws Exception {
        NodeStatus node = startServer(true, true);
        YumoAiClient.Request request = PhotoTurnBuilder.sendPhotos("玩家的话", List.of(photo(0, 1)),
                null, listener, started::add, () -> node);
        assertTrue(listener.finished.await(8, TimeUnit.SECONDS));
        assertTrue(request.isDone());
        assertNotNull(listener.error.get());
        assertNull(listener.reply.get());
        assertEquals(1, requests.size());
        assertTrue(YumoAiSession.history().isEmpty());
    }

    private NodeStatus startServer(boolean vision, boolean requestError) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/props", exchange -> respond(exchange, 200, "application/json",
                "{\"modalities\":{\"vision\":" + vision + "}}"));
        server.createContext("/v1/messages/count_tokens", exchange ->
                respond(exchange, 200, "application/json", "{\"input_tokens\":4}"));
        server.createContext("/v1/messages", exchange -> {
            requests.add(JSON.readTree(exchange.getRequestBody()));
            if (requestError) {
                respond(exchange, 400, "application/json",
                        "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"bad picture\"}}");
                return;
            }
            respond(exchange, 200, "text/event-stream", responseStream(requests.size() == 1));
        });
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        NodeStatus node = new NodeStatus(NodeStatus.Source.MANUAL, baseUrl, "photo-key", "假引擎", null);
        assertEquals(vision ? VisionCapability.State.YES : VisionCapability.State.NO, VisionCapability.confirmFor(node));
        return node;
    }

    private static String responseStream(boolean tool) {
        String startBlock = tool
                ? "{\"type\":\"tool_use\",\"id\":\"toolu_photo\",\"name\":\"no_such_tool\",\"input\":{}}"
                : "{\"type\":\"text\",\"text\":\"\"}";
        String delta = tool
                ? "{\"type\":\"input_json_delta\",\"partial_json\":\"{}\"}"
                : "{\"type\":\"text_delta\",\"text\":\"收到\"}";
        return event("message_start", MESSAGE_START.replace("\n", ""))
                + event("content_block_start", "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":" + startBlock + "}")
                + event("content_block_delta", "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":" + delta + "}")
                + event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}")
                + event("message_delta", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\""
                        + (tool ? "tool_use" : "end_turn") + "\",\"stop_sequence\":null},\"usage\":{\"output_tokens\":2}}")
                + event("message_stop", "{\"type\":\"message_stop\"}");
    }

    private static String event(String type, String data) {
        return "event: " + type + "\ndata: " + data + "\n\n";
    }

    private static void respond(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static PhotoAttachment photo(int rgb, int index) throws IOException {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, rgb);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", png));
        return new PhotoAttachment(png.toByteArray(), "photos/shot-" + index + "-100.png", PhotoAim.none());
    }

    private static final class Recorder implements YumoAiClient.Listener {
        private final CountDownLatch finished = new CountDownLatch(1);
        private final AtomicReference<String> reply = new AtomicReference<>();
        private final AtomicReference<String> error = new AtomicReference<>();

        @Override
        public void onDelta(String accumulated) {
        }

        @Override
        public void onDone(String full, boolean truncated) {
            reply.set(full);
            finished.countDown();
        }

        @Override
        public void onError(String friendly) {
            error.set(friendly);
            finished.countDown();
        }
    }
}
