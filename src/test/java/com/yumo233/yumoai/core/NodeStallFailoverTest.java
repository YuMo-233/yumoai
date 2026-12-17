package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.yumo233.yumoai.model.NodeEntry;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * S1–S4（Item 79）：节点进程被挂起（TCP 连着、一个字节不回、也不发 RST）时必须 12 秒内换节点，
 * kill(RST) 的快速路径不许变慢，「槽满排队」不许被误判成死节点。
 *
 * <p>全部用 JDK 自带的 {@link HttpServer} 当假服务端，探活一律走 {@link NodeSelector#setHealth}
 * 注入，不碰真节点、不需要装模型。断言只看 {@code attempt(...)} 的返回值和耗时。</p>
 */
class NodeStallFailoverTest {

    private static final String KEY = "testkey";
    private static final String MODEL = "Qwen3.5-4B-Q4_K_M.gguf|2740937888|0a1b2c3d4e5f6071";
    private static final UUID SELF = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    /** 回调在单测里没有客户端线程可切，全部丢掉；断言只看返回值和耗时。 */
    private static final YumoAiClient.Listener NOOP = new YumoAiClient.Listener() {
        @Override
        public void onDelta(String accumulated) {
        }

        @Override
        public void onDone(String full, boolean truncated) {
        }

        @Override
        public void onError(String friendly) {
        }
    };

    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "fake-node-http");
        t.setDaemon(true);
        return t;
    });

    private HttpServer server;
    /** 服务端憋住的那些处理线程靠它放行，不然 stop() 会一直等。 */
    private CountDownLatch release;
    /** 请求真的被服务端读完了（证明是「连上了但不回」，不是没连上）。 */
    private CountDownLatch received;

    @BeforeEach
    void setUp() {
        release = new CountDownLatch(1);
        received = new CountDownLatch(1);
        NodeSelector selector = NodeSelector.get();
        selector.clearCurrent();
        selector.setClock(null);
    }

    @AfterEach
    void tearDown() {
        release.countDown();
        if (server != null) {
            server.stop(0);
            server = null;
        }
        pool.shutdownNow();
        NodeSelector selector = NodeSelector.get();
        selector.clearCurrent();
        selector.setHealth(null);
    }

    // ------------------------------------------------------------------ S1 卡死切换

    @Test
    @DisplayName("S1：进程挂起（读得到请求、一个字节不回）时 12 秒内判死并换到下一个节点")
    void stalledNodeFailsOverFast() throws Exception {
        // 服务端把请求读完就装死：不回响应头、不关连接。
        server = start(messages -> {
            drain(messages.getRequestBody());
            received.countDown();
            awaitQuietly(release);
        }, ok());
        String url = baseUrl(server);
        NodeStatus node = NodeStatus.manual(url, KEY);
        // 挂起的进程连 /health 都不应：探活一律探不通。
        NodeSelector.get().setHealth(baseUrl -> -1L);

        long t0 = System.nanoTime();
        ConversationRunner.Dead dead = YumoAiClient.attempt(-1L, new PromptComposer.UserTurn("在吗", com.yumo233.yumoai.ChatTurn.chat("在吗"), null, null, null), node, NOOP);
        long stalledMs = millisSince(t0);
        assertTrue(received.await(5, TimeUnit.SECONDS), "服务端必须真的收到请求，否则测的不是卡死");

        assertNotNull(dead, "卡死的节点必须被判定不可用");
        assertEquals(YumoAiClient.NODE_STALL_REASON, dead.reason(), "判死原因要能看出是节点不响应");

        // 走 run() 里那两步：判死拉黑 + 重新选点。
        NodeSelector.get().markNodeDown(url, dead.reason());
        long t1 = System.nanoTime();
        NodeSelector.get().setHealth(baseUrl -> baseUrl.equals(url) ? -1L : 10L);
        NodeStatus next = NodeSelector.get().pick(false, 11434, "localkey", MODEL, SELF, table(url), List.of());
        long switchMs = millisSince(t0);
        long pickMs = millisSince(t1);

        assertEquals(BOB_URL, next.baseUrl(), "必须切到下一个可用节点");
        assertTrue(next.available());
        assertTrue(switchMs < 12_000L,
                "整轮切换（判死 + 选下一个）必须 < 12 秒，实测 " + switchMs + " ms（判死 " + stalledMs
                        + " ms，选点 " + pickMs + " ms）");
        say("[S1a] 卡死判死 " + stalledMs + " ms，判死到换好节点共 " + switchMs + " ms，"
                + "选点 " + pickMs + " ms，原因=" + dead.reason());
    }

    @Test
    @DisplayName("S1：/health 还活、/v1/messages 卡死时，NODE_STALL_MS 兜底判死（看门狗不会误当排队）")
    void stalledMessagesWithAliveHealthHitsStallGuard() throws Exception {
        server = start(messages -> {
            drain(messages.getRequestBody());
            received.countDown();
            awaitQuietly(release);
        }, ok());
        String url = baseUrl(server);
        NodeStatus node = NodeStatus.manual(url, KEY);
        // 探活通 → 首字看门狗会一直当成「排队」，这时只剩 NODE_STALL_MS 这一档能判死。
        NodeSelector.get().setHealth(baseUrl -> 5L);

        long t0 = System.nanoTime();
        ConversationRunner.Dead dead = YumoAiClient.attempt(-1L, new PromptComposer.UserTurn("在吗", com.yumo233.yumoai.ChatTurn.chat("在吗"), null, null, null), node, NOOP);
        long elapsed = millisSince(t0);

        assertNotNull(dead, "读不到响应头就是不可用");
        assertEquals(YumoAiClient.NODE_STALL_REASON, dead.reason());
        assertTrue(elapsed >= YumoAiClient.NODE_STALL_MS - 500L,
                "判死的是 NODE_STALL_MS 这一档，不该更早，实测 " + elapsed + " ms");
        assertTrue(elapsed < 12_000L, "NODE_STALL_MS + 2 秒内必须判死，实测 " + elapsed + " ms");
        say("[S1b] 探活还活着但读不到响应头，判死耗时 " + elapsed + " ms");
    }

    // ------------------------------------------------------------------ S2 kill 快速路径

    @Test
    @DisplayName("S2：对端被 kill（请求读完立刻断开）时 1.5 秒内换节点，快速路径没被拖慢")
    void killedNodeStaysFast() throws Exception {
        server = start(messages -> {
            drain(messages.getRequestBody());
            received.countDown();
            messages.close();
        }, ok());
        String url = baseUrl(server);
        NodeStatus node = NodeStatus.manual(url, KEY);
        NodeSelector.get().setHealth(baseUrl -> -1L);

        long t0 = System.nanoTime();
        ConversationRunner.Dead dead = YumoAiClient.attempt(-1L, new PromptComposer.UserTurn("在吗", com.yumo233.yumoai.ChatTurn.chat("在吗"), null, null, null), node, NOOP);
        long elapsed = millisSince(t0);

        assertNotNull(dead, "连接断了就是不可用");
        assertTrue(elapsed < 1_500L, "kill 路径必须 1.5 秒内回来，实测 " + elapsed + " ms");

        NodeSelector.get().markNodeDown(url, dead.reason());
        NodeSelector.get().setHealth(baseUrl -> baseUrl.equals(url) ? -1L : 10L);
        NodeStatus next = NodeSelector.get().pick(false, 11434, "localkey", MODEL, SELF, table(url), List.of());
        assertEquals(BOB_URL, next.baseUrl());
        say("[S2] kill 路径判死并换节点耗时 " + millisSince(t0) + " ms（原因=" + dead.reason() + "）");
    }

    // ------------------------------------------------------------------ S3 排队不许误杀

    @Test
    @DisplayName("S3：槽满排队（响应头和 SSE 头已回、20 秒不发事件）不许被判死")
    void queuedRequestIsNotKilled() throws Exception {
        server = start(messages -> {
            drain(messages.getRequestBody());
            messages.getResponseHeaders().add("Content-Type", "text/event-stream");
            messages.getResponseHeaders().add("Cache-Control", "no-cache");
            // 响应头立刻回，正文用 chunked：流开好了，只是槽满不吐字。
            messages.sendResponseHeaders(200, 0);
            OutputStream out = messages.getResponseBody();
            out.flush();
            received.countDown();
            Thread.sleep(20_000L);
            writeSse(out, "message_start", "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_test\","
                    + "\"type\":\"message\",\"role\":\"assistant\",\"model\":\"local-model\","
                    + "\"content\":[],\"stop_reason\":null,\"stop_sequence\":null,"
                    + "\"usage\":{\"input_tokens\":1,\"output_tokens\":0}}}");
            writeSse(out, "content_block_delta", "{\"type\":\"content_block_delta\",\"index\":0,"
                    + "\"delta\":{\"type\":\"text_delta\",\"text\":\"嗨\"}}");
            writeSse(out, "message_stop", "{\"type\":\"message_stop\"}");
            out.flush();
            messages.close();
        }, ok());
        String url = baseUrl(server);
        NodeStatus node = NodeStatus.manual(url, KEY);
        // 节点活着（探活通），排队不许判死。
        NodeSelector.get().setHealth(baseUrl -> 8L);

        long t0 = System.nanoTime();
        ConversationRunner.Dead dead = YumoAiClient.attempt(-1L, new PromptComposer.UserTurn("在吗", com.yumo233.yumoai.ChatTurn.chat("在吗"), null, null, null), node, NOOP);
        long elapsed = millisSince(t0);

        assertTrue(received.await(1, TimeUnit.SECONDS));
        assertTrue(elapsed >= 19_000L, "排队 20 秒期间不许被 NODE_STALL_MS 判死，实测 " + elapsed + " ms");
        if (dead != null) {
            assertFalse(YumoAiClient.NODE_STALL_REASON.equals(dead.reason()),
                    "排队的节点被当成了进程无响应：" + dead.reason());
        }
        assertNull(NodeSelector.get().downReason(url), "排队中的节点不该被拉黑");
        say("[S3] 排队 20 秒后的结局 " + (dead == null ? "正常收流" : "Dead(" + dead.reason() + ")")
                + "，耗时 " + elapsed + " ms");
    }

    // ------------------------------------------------------------------ S4 常量可读可断言

    @Test
    @DisplayName("S4：NODE_STALL_MS 具名可读、比首字超时大、比排队上限小得多")
    void stallConstantIsSane() {
        assertEquals(10_000L, YumoAiClient.NODE_STALL_MS);
        assertTrue(YumoAiClient.NODE_STALL_MS > NodeSelector.NODE_DEAD_MS,
                "「读响应头」的上界必须比「首字」宽松，否则两条看门狗互相抢");
        assertTrue(YumoAiClient.NODE_STALL_MS < NodeSelector.QUEUE_DEADLINE_MS,
                "读响应头的上界必须小于排队上限，否则排队等槽会被它先砍断");
        assertTrue(YumoAiClient.NODE_STALL_MS < 12_000L, "工单要求 12 秒内换完节点");
        assertNotNull(YumoAiClient.NODE_STALL_REASON);
        assertFalse(YumoAiClient.NODE_STALL_REASON.isBlank());
    }

    // ------------------------------------------------------------------ 辅助

    /** 备用节点的 base url，跟 {@link #table(String)} 里 Bob 的 host/port 对得上。 */
    private static final String BOB_URL = "http://127.0.0.1:9";

    /**
     * 节点表：装死的那个直接用假服务端的真实 host/port，这样 {@code pick} 选出来的 url 和
     * {@code markNodeDown} 记下来的 url 一字不差；另一个随便找个不占的端口当备用。
     */
    private static List<NodeEntry> table(String stalledUrl) {
        java.net.URI uri = java.net.URI.create(stalledUrl);
        return List.of(
                new NodeEntry(ALICE, "Alice", uri.getHost(), uri.getPort(), "key-Alice", MODEL, 2, true),
                new NodeEntry(BOB, "Bob", "127.0.0.1", 9, "key-Bob", MODEL, 2, true));
    }

    @FunctionalInterface
    private interface MessagesHandler {
        void handle(HttpExchange exchange) throws Exception;
    }

    /** Windows 控制台默认 GBK、Gradle 按 UTF-8 收，直接 println 中文会乱成一团，统一走这里。 */
    private static void say(String line) {
        OUT.println(line);
        OUT.flush();
    }

    private static final java.io.PrintStream OUT =
            new java.io.PrintStream(System.out, true, StandardCharsets.UTF_8);

    private HttpServer start(MessagesHandler messages, HttpHandler health) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.setExecutor(pool);
        s.createContext("/v1/messages", exchange -> {
            try {
                messages.handle(exchange);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        s.createContext("/health", health);
        s.start();
        return s;
    }

    private static HttpHandler ok() {
        return exchange -> {
            byte[] body = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        };
    }

    private static String baseUrl(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void drain(InputStream in) throws IOException {
        byte[] buf = new byte[4096];
        while (in.read(buf) >= 0) {
            // 读干净：服务端确实收到了完整请求。
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void writeSse(OutputStream out, String event, String data) throws IOException {
        out.write(("event: " + event + "\ndata: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
    }

    private static long millisSince(long t0) {
        return (System.nanoTime() - t0) / 1_000_000L;
    }
}
