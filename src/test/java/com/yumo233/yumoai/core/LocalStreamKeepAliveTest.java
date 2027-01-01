package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.yumo233.yumoai.YumoAi;
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.api.ApiToolReply;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 本机节点流式「首字就续命」：慢节点不许被总期限掐断，死节点仍要几秒内报「节点进程无响应」，
 * 工具参数拼接和取消路径不回归。
 *
 * <p>全部用 JDK 自带的 {@link HttpServer} 当假引擎，探活走真的 {@code /health} 请求
 * （{@link NodeSelector} 用默认探活实现），不碰真节点、不需要装模型。</p>
 */
class LocalStreamKeepAliveTest {

    private static final String KEY = "testkey";

    private static final String MESSAGE_START = "{\"type\":\"message_start\",\"message\":{"
            + "\"id\":\"msg_test\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"local-model\","
            + "\"content\":[],\"stop_reason\":null,\"stop_sequence\":null,"
            + "\"usage\":{\"input_tokens\":1,\"output_tokens\":0}}}";
    private static final String TEXT_BLOCK_START = "{\"type\":\"content_block_start\",\"index\":0,"
            + "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}";
    private static final String TOOL_BLOCK_START = "{\"type\":\"content_block_start\",\"index\":0,"
            + "\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"no_such_tool\",\"input\":{}}}";
    private static final String MESSAGE_STOP = "{\"type\":\"message_stop\"}";

    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "fake-local-engine");
        t.setDaemon(true);
        return t;
    });

    private HttpServer server;
    private CountDownLatch release;
    private final AtomicInteger healthHits = new AtomicInteger();
    private final AtomicInteger messageRequests = new AtomicInteger();
    private boolean inlineWas;

    @BeforeEach
    void setUp() {
        release = new CountDownLatch(1);
        healthHits.set(0);
        messageRequests.set(0);
        NodeSelector selector = NodeSelector.get();
        selector.clearCurrent();
        selector.setClock(null);
        selector.setHealth(null);
        inlineWas = YumoAiClient.INLINE_CALLBACKS;
        YumoAiClient.INLINE_CALLBACKS = true;
    }

    @AfterEach
    void tearDown() {
        release.countDown();
        if (server != null) {
            server.stop(0);
            server = null;
        }
        pool.shutdownNow();
        YumoAiClient.activeId = -1L;
        YumoAiClient.INLINE_CALLBACKS = inlineWas;
        Thread.interrupted();
        NodeSelector selector = NodeSelector.get();
        selector.clearCurrent();
        selector.setHealth(null);
    }

    @Test
    void separateLocalTurnsDoNotReuseIdleSocketsOrReplayRequests() throws Exception {
        var connections = new java.util.concurrent.CopyOnWriteArrayList<String>();
        server = start(messages -> {
            drain(messages.getRequestBody());
            connections.add(String.valueOf(messages.getRequestHeaders().getFirst("Connection")));
            OutputStream out = openSse(messages);
            writeSse(out, "message_start", MESSAGE_START);
            writeSse(out, "content_block_start", TEXT_BLOCK_START);
            writeSse(out, "content_block_delta", textDelta(0, "收到"));
            writeSse(out, "message_stop", MESSAGE_STOP);
            out.flush();
            messages.close();
        }, healthOk());
        NodeStatus node = NodeStatus.local(baseUrl(server), KEY);
        for (int turn = 0; turn < 2; turn++) {
            Recorder rec = new Recorder();
            assertNull(YumoAiClient.attempt(-1L, turn(), node, rec));
            assertNull(rec.error.get());
            assertEquals("收到", rec.done.get());
        }
        assertEquals(java.util.List.of("close", "close"), connections);
        assertTrue(StreamPump.ioMessage(node, new java.net.SocketException()).contains("中断"));
        assertTrue(StreamPump.ioMessage(node, new java.net.ConnectException()).contains("无法连接"));
    }

    // ------------------------------------------------------------------ 慢节点

    @Test
    @DisplayName("慢本机节点：8 秒不出字但 /health 活着，不许判死，续命后要把全文收完")
    void slowLocalNodeKeepsStreaming() throws Exception {
        server = start(messages -> {
            drain(messages.getRequestBody());
            OutputStream out = openSse(messages);
            // 模拟预填：响应头已经回了，但 8 秒内一个事件都没有（超过 NODE_DEAD_MS）。
            Thread.sleep(8_000L);
            writeSse(out, "message_start", MESSAGE_START);
            writeSse(out, "content_block_start", TEXT_BLOCK_START);
            // 之后按 1.5 秒一个事件慢慢吐，证明沉默期过后仍在正常续命。
            for (String chunk : new String[] { "慢", "但", "活着" }) {
                Thread.sleep(1_500L);
                writeSse(out, "content_block_delta", textDelta(0, chunk));
                out.flush();
            }
            writeSse(out, "message_stop", MESSAGE_STOP);
            out.flush();
            messages.close();
        }, healthOk());

        Recorder rec = new Recorder();
        NodeStatus node = NodeStatus.local(baseUrl(server), KEY);

        long t0 = System.nanoTime();
        ConversationRunner.Dead dead = YumoAiClient.attempt(-1L, turn(), node, rec);
        long elapsed = millisSince(t0);

        assertNull(dead, "慢但活着的本机节点不许判死");
        assertNull(rec.error.get(), "不该报错：" + rec.error.get());
        assertEquals("慢但活着", rec.done.get(), "像素级原文必须一字不差地收完");
        assertTrue(healthHits.get() >= 1,
                "8 秒沉默期里看门狗必须探过 /health；一次都没探说明本机没被看门狗覆盖");
        assertTrue(elapsed >= 11_000L, "这轮本来就该跑 11 秒以上，实测 " + elapsed + " ms");
        assertTrue(rec.deltas.get() >= 3, "每个 text_delta 都要回调，实测 " + rec.deltas.get() + " 次");
        say("[慢节点] 耗时 " + elapsed + " ms，探活 " + healthHits.get() + " 次，正文=" + rec.done.get());
    }

    // ------------------------------------------------------------------ 死节点

    @Test
    @DisplayName("死本机节点：/health 探不通 + 没有事件，约 6 秒判死并给「节点进程无响应」")
    void deadLocalNodeIsKilledInSeconds() throws Exception {
        server = start(messages -> {
            drain(messages.getRequestBody());
            // 响应头正常回，正文一个事件都不发：进程像被挂起了。
            openSse(messages);
            awaitQuietly(release);
        }, healthDown());

        Recorder rec = new Recorder();
        NodeStatus node = NodeStatus.local(baseUrl(server), KEY);

        long t0 = System.nanoTime();
        ConversationRunner.Dead dead = YumoAiClient.attempt(-1L, turn(), node, rec);
        long elapsed = millisSince(t0);

        assertNotNull(dead, "进程都没了的本机节点必须判死");
        assertEquals(YumoAiClient.NODE_STALL_REASON, dead.reason());
        assertTrue(healthHits.get() >= 1, "判死前必须探过 /health");
        assertTrue(elapsed >= 5_500L, "不许比 NODE_DEAD_MS 更早误杀，实测 " + elapsed + " ms");
        assertTrue(elapsed < 10_000L, "探活不通后必须几秒内判死，实测 " + elapsed + " ms");
        assertNull(rec.done.get(), "判死这一轮不该有完成回调");
        say("[死节点] 判死耗时 " + elapsed + " ms，原因=" + dead.reason() + "，探活 " + healthHits.get() + " 次");
    }

    // ------------------------------------------------------------------ 工具参数拼接

    @Test
    @DisplayName("工具 input_json_delta 分三段拼成完整 JSON，工具回合结束后第二轮照常收文")
    void toolInputJsonDeltasAreConcatenated() throws Exception {
        server = start(messages -> {
            drain(messages.getRequestBody());
            OutputStream out = openSse(messages);
            if (messageRequests.incrementAndGet() == 1) {
                writeSse(out, "message_start", MESSAGE_START);
                writeSse(out, "content_block_start", TOOL_BLOCK_START);
                writeSse(out, "content_block_delta", inputJsonDelta(0, "{\"te"));
                writeSse(out, "content_block_delta", inputJsonDelta(0, "xt\":\"你"));
                writeSse(out, "content_block_delta", inputJsonDelta(0, "好\"}"));
                writeSse(out, "content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}");
                writeSse(out, "message_delta", "{\"type\":\"message_delta\","
                        + "\"delta\":{\"stop_reason\":\"tool_use\",\"stop_sequence\":null},"
                        + "\"usage\":{\"output_tokens\":3}}");
            } else {
                writeSse(out, "message_start", MESSAGE_START);
                writeSse(out, "content_block_start", TEXT_BLOCK_START);
                writeSse(out, "content_block_delta", textDelta(0, "收到"));
                writeSse(out, "content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}");
                writeSse(out, "message_delta", "{\"type\":\"message_delta\","
                        + "\"delta\":{\"stop_reason\":\"end_turn\",\"stop_sequence\":null},"
                        + "\"usage\":{\"output_tokens\":2}}");
            }
            writeSse(out, "message_stop", MESSAGE_STOP);
            out.flush();
            messages.close();
        }, healthOk());

        Recorder rec = new Recorder();
        NodeStatus node = NodeStatus.local(baseUrl(server), KEY);

        ConversationRunner.Dead dead = YumoAiClient.attempt(-1L, turn(), node, rec);

        assertNull(dead);
        assertNull(rec.error.get(), "不该报错：" + rec.error.get());
        assertEquals("no_such_tool", rec.toolName.get());
        assertEquals("{\"text\":\"你好\"}", rec.toolJson.get(), "三段 input_json_delta 必须原样拼起来");
        assertEquals("收到", rec.done.get(), "工具回合结束后第二轮照常收文");
        assertEquals(2, messageRequests.get(), "一次工具往返应该正好两个请求");
        say("[工具拼接] tool=" + rec.toolName.get() + " json=" + rec.toolJson.get() + " 正文=" + rec.done.get());
    }

    @Test
    @DisplayName("可信工具回执直接派发单步确认卡，终止剩余工具及模型回复")
    void preparedActionShowsCardWithoutAnotherModelRound() throws Exception {
        var shown = new AtomicReference<ApiPlan>();
        var shownCard = new AtomicReference<ApiPlan>();
        var confirmAttempts = new AtomicInteger();
        var preparations = new AtomicInteger();
        ApiPlan plan = new ApiPlan();
        plan.summary = "向赤岩王国宣战";
        plan.steps.add(new ApiPlan.Step("发宣战书", "向赤岩王国递交宣战书"));
        plan.risk = "双方会进入战争状态";
        String receipt = """
                {"status":"confirmation_required","plan":%s}
                """.formatted(plan.toJson());
        String name = "prepare_test_action";
        YumoAiTools.setPlanListener(shown::set);
        YumoAiTools.setPlanCardListener(shownCard::set);
        YumoAiTools.setPlanConfirmHandler(card -> confirmAttempts.incrementAndGet());
        YumoAiTools.register(new ApiTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "准备测试动作";
            }

            @Override
            public String inputSchemaJson() {
                return """
                        {"type":"object","properties":{}}
                        """;
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                preparations.incrementAndGet();
                reply.ok(receipt);
            }
        });
        try {
            server = start(messages -> {
                drain(messages.getRequestBody());
                messageRequests.incrementAndGet();
                OutputStream out = openSse(messages);
                writeSse(out, "message_start", MESSAGE_START);
                writeSse(out, "content_block_start", TEXT_BLOCK_START);
                writeSse(out, "content_block_delta", textDelta(0, "陛下，要宣战吗？"));
                writeSse(out, "content_block_stop", """
                        {"type":"content_block_stop","index":0}
                        """.strip());
                for (int i = 1; i <= 2; i++) {
                    writeSse(out, "content_block_start", """
                            {"type":"content_block_start","index":%d,"content_block":{"type":"tool_use","id":"toolu_%d","name":"%s","input":{}}}
                            """.formatted(i, i, name).strip());
                    writeSse(out, "content_block_stop", """
                            {"type":"content_block_stop","index":%d}
                            """.formatted(i).strip());
                }
                writeSse(out, "message_delta", """
                        {"type":"message_delta","delta":{"stop_reason":"tool_use","stop_sequence":null},"usage":{"output_tokens":3}}
                        """.strip());
                writeSse(out, "message_stop", MESSAGE_STOP);
                messages.close();
            }, healthOk());
            Recorder rec = new Recorder();
            assertNull(YumoAiClient.attempt(-1L, turn(), NodeStatus.local(baseUrl(server), KEY), rec));
            assertNull(rec.error.get());
            assertEquals("", rec.done.get());
            assertEquals(1, preparations.get());
            assertEquals(1, messageRequests.get());
            assertEquals(plan.toJson(), shown.get().toJson());
            assertSame(shown.get(), shownCard.get());
            assertEquals(0, confirmAttempts.get());
        } finally {
            YumoAiTools.unregister(name);
            YumoAiTools.setPlanListener(null);
            YumoAiTools.setPlanCardListener(null);
            YumoAiTools.setPlanConfirmHandler(null);
        }
    }

    @Test
    void strictModeUsesFailureReceiptForDeltaCompletionAndHistory() throws Exception {
        assertStrictFailure(reply -> reply.fail("目标已经不存在"), "目标已经不存在");
    }

    @Test
    void strictModeUsesTimeoutReceiptForDeltaCompletionAndHistory() throws Exception {
        assertStrictFailure(reply -> { }, "工具超时，没在规定时间内回话");
    }

    private void assertStrictFailure(Consumer<ApiToolReply> runTool, String expectedReason) throws Exception {
        String name = "strict_test_action";
        var skippedCalls = new AtomicInteger();
        YumoAiSession.clear();
        YumoAi.registerTool(testTool(name, runTool));
        YumoAi.registerTool(testTool("strict_test_second_action", reply -> {
            skippedCalls.incrementAndGet();
            reply.ok("{}");
        }));
        YumoAi.setStrictToolResults(true);
        try {
            server = start(messages -> {
                drain(messages.getRequestBody());
                OutputStream out = openSse(messages);
                writeSse(out, "message_start", MESSAGE_START);
                if (messageRequests.incrementAndGet() == 1) {
                    writeText(out, "已全部完成。");
                    writeTool(out, 1, name);
                    writeTool(out, 2, "strict_test_second_action");
                } else {
                    writeText(out, "执行成功。");
                }
                writeSse(out, "message_stop", MESSAGE_STOP);
                messages.close();
            }, healthOk());

            Recorder rec = new Recorder();
            ConversationRunner.submitToNode(turn(), NodeStatus.local(baseUrl(server), KEY), rec);
            assertTrue(rec.finished.await(25, TimeUnit.SECONDS), "工具回执应结束本轮");
            assertNull(rec.error.get());
            String full = rec.done.get();
            assertNotNull(full);
            assertEquals("工具「" + name + "」未能确认成功（" + expectedReason + "）。本轮已停止继续调用工具。", full);
            assertEquals(full, rec.lastDelta.get());
            assertEquals(1, rec.deltas.get(), "只能发布程序生成的失败回执");
            assertEquals(full, YumoAiSession.history().lastAssistant());
            assertEquals(1, messageRequests.get(), "失败后不再调用模型");
            assertEquals(0, skippedCalls.get(), "失败后跳过同批的其余工具");
        } finally {
            YumoAi.setStrictToolResults(false);
            YumoAi.unregisterTool(name);
            YumoAi.unregisterTool("strict_test_second_action");
            YumoAiSession.clear();
        }
    }

    @Test
    void strictModeStopsAtConfirmedReceipt() throws Exception {
        String name = "strict_test_action";
        YumoAi.registerTool(testTool(name, reply -> reply.ok("真实回执")));
        YumoAi.setStrictToolResults(true);
        YumoAiTools.setReceiptPolicy(java.util.Set.of(name), (question, text) -> "无回执");
        try {
            server = start(messages -> {
                drain(messages.getRequestBody());
                OutputStream out = openSse(messages);
                writeSse(out, "message_start", MESSAGE_START);
                if (messageRequests.incrementAndGet() == 1) {
                    writeText(out, "我先检查一下。");
                    writeTool(out, 1, name);
                } else {
                    writeText(out, "已确认完成。");
                }
                writeSse(out, "message_stop", MESSAGE_STOP);
                messages.close();
            }, healthOk());

            Recorder rec = new Recorder();
            assertNull(YumoAiClient.attempt(-1L, turn(), NodeStatus.local(baseUrl(server), KEY), rec));
            assertNull(rec.error.get());
            assertEquals("真实回执", rec.done.get());
            assertEquals(rec.done.get(), rec.lastDelta.get());
            assertEquals(1, rec.deltas.get());
            assertEquals(1, messageRequests.get());
        } finally {
            YumoAiTools.setReceiptPolicy(java.util.Set.of(), (question, text) -> text);
            YumoAi.setStrictToolResults(false);
            YumoAi.unregisterTool(name);
        }
    }

    @Test
    void strictModeChecksUnsupportedClaim() throws Exception {
        String name = "strict_test_action";
        YumoAi.registerTool(testTool(name, reply -> reply.ok("真实回执")));
        YumoAi.setStrictToolResults(true);
        YumoAiTools.setReceiptPolicy(java.util.Set.of(name), (question, text) -> "无回执");
        try {
            server = start(messages -> {
                drain(messages.getRequestBody());
                OutputStream out = openSse(messages);
                writeSse(out, "message_start", MESSAGE_START);
                if (messageRequests.incrementAndGet() == 0) {
                    writeText(out, "我先检查一下。");
                    writeTool(out, 1, name);
                } else {
                    writeText(out, "已确认完成。");
                }
                writeSse(out, "message_stop", MESSAGE_STOP);
                messages.close();
            }, healthOk());

            Recorder rec = new Recorder();
            assertNull(YumoAiClient.attempt(-1L, turn(), NodeStatus.local(baseUrl(server), KEY), rec));
            assertNull(rec.error.get());
            assertEquals("无回执", rec.done.get());
            assertEquals(rec.done.get(), rec.lastDelta.get());
            assertEquals(1, rec.deltas.get());
            assertEquals(1, messageRequests.get());
        } finally {
            YumoAiTools.setReceiptPolicy(java.util.Set.of(), (question, text) -> text);
            YumoAi.setStrictToolResults(false);
            YumoAi.unregisterTool(name);
        }
    }

    @Test void strictModeRecoversByReadingOnly() throws Exception {
        recoverByReading(false);
    }

    @Test void strictModeKeepsVerifiedRecoveryInsteadOfRewritingIt() throws Exception {
        recoverByReading(true);
    }

    private void recoverByReading(boolean receipt) throws Exception {
        if (receipt) YumoAiTools.setReceiptPolicy(java.util.Set.of("inspect_city"), (question, text) -> text);
        var writes = new AtomicInteger();
        var reads = new AtomicInteger();
        YumoAi.registerTool(testTool("deploy", reply -> { writes.incrementAndGet(); reply.blocked("缺三兵，未派队"); }));
        YumoAi.registerTool(testTool("inspect_city", reply -> { reads.incrementAndGet(); reply.ok("征兵可得8人"); }));
        YumoAi.setStrictToolResults(true);
        YumoAiTools.setRecoveryQueries(java.util.Set.of("inspect_city"));
        try {
            server = start(messages -> {
                drain(messages.getRequestBody());
                OutputStream out = openSse(messages);
                writeSse(out, "message_start", MESSAGE_START);
                switch (messageRequests.incrementAndGet()) {
                    case 1 -> { writeTool(out, 0, "deploy"); writeTool(out, 1, "deploy"); }
                    case 2 -> writeTool(out, 0, "inspect_city");
                    default -> writeText(out, "可以先征兵，未派队。");
                }
                writeSse(out, "message_stop", MESSAGE_STOP);
                messages.close();
            }, healthOk());
            Recorder rec = new Recorder();
            assertNull(YumoAiClient.attempt(-1L, turn(), NodeStatus.local(baseUrl(server), KEY), rec));
            assertEquals(receipt ? "征兵可得8人" : "可以先征兵，未派队。", rec.done.get());
            assertEquals(1, writes.get());
            assertEquals(1, reads.get());
            assertEquals(receipt ? 2 : 3, messageRequests.get());
        } finally {
            YumoAiTools.setReceiptPolicy(java.util.Set.of(), (question, text) -> text);
            YumoAiTools.setRecoveryQueries(java.util.Set.of());
            YumoAi.setStrictToolResults(false);
            YumoAi.unregisterTool("deploy");
            YumoAi.unregisterTool("inspect_city");
        }
    }

    @Test
    void strictModePublishesFinalReplyAfterSuccessfulTool() throws Exception {
        String name = "strict_test_action";
        YumoAi.registerTool(testTool(name, reply -> reply.ok("{}")));
        YumoAi.setStrictToolResults(true);
        try {
            server = start(messages -> {
                drain(messages.getRequestBody());
                OutputStream out = openSse(messages);
                writeSse(out, "message_start", MESSAGE_START);
                if (messageRequests.incrementAndGet() == 1) {
                    writeText(out, "我先检查一下。");
                    writeTool(out, 1, name);
                } else {
                    writeText(out, "已确认完成。");
                }
                writeSse(out, "message_stop", MESSAGE_STOP);
                messages.close();
            }, healthOk());

            Recorder rec = new Recorder();
            assertNull(YumoAiClient.attempt(-1L, turn(), NodeStatus.local(baseUrl(server), KEY), rec));
            assertNull(rec.error.get());
            assertEquals("已确认完成。", rec.done.get());
            assertEquals(rec.done.get(), rec.lastDelta.get());
            assertEquals(1, rec.deltas.get());
            assertEquals(2, messageRequests.get());
        } finally {
            YumoAi.setStrictToolResults(false);
            YumoAi.unregisterTool(name);
        }
    }

    private static ApiTool testTool(String name, Consumer<ApiToolReply> execute) {
        return new ApiTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "测试工具回执";
            }

            @Override
            public String inputSchemaJson() {
                return "{\"type\":\"object\"}";
            }

            @Override
            public void execute(String inputJson, ApiToolReply reply) {
                execute.accept(reply);
            }
        };
    }

    private static void writeText(OutputStream out, String text) throws IOException {
        writeSse(out, "content_block_start", TEXT_BLOCK_START);
        writeSse(out, "content_block_delta", textDelta(0, text));
        writeSse(out, "content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}");
    }

    private static void writeTool(OutputStream out, int index, String name) throws IOException {
        writeSse(out, "content_block_start", """
                {"type":"content_block_start","index":%d,"content_block":{"type":"tool_use","id":"toolu_%d","name":"%s","input":{}}}
                """.formatted(index, index, name).strip());
        writeSse(out, "content_block_stop", "{\"type\":\"content_block_stop\",\"index\":" + index + "}");
    }

    // ------------------------------------------------------------------ 取消

    @Test
    @DisplayName("取消路径：流到一半 cancel 掉，attempt 返回 null，不再有 delta / done / error")
    void cancelStopsStreamWithoutCallbacks() throws Exception {
        CountDownLatch firstDelta = new CountDownLatch(1);
        server = start(messages -> {
            drain(messages.getRequestBody());
            OutputStream out = openSse(messages);
            writeSse(out, "message_start", MESSAGE_START);
            writeSse(out, "content_block_start", TEXT_BLOCK_START);
            writeSse(out, "content_block_delta", textDelta(0, "一"));
            out.flush();
            firstDelta.countDown();
            // 之后一直慢慢吐，直到客户端取消把流关掉。
            for (int i = 0; i < 40; i++) {
                Thread.sleep(250L);
                writeSse(out, "content_block_delta", textDelta(0, "二"));
                out.flush();
            }
            writeSse(out, "message_stop", MESSAGE_STOP);
            messages.close();
        }, healthOk());

        Recorder rec = new Recorder();
        NodeStatus node = NodeStatus.local(baseUrl(server), KEY);
        YumoAiClient.activeId = 42L;
        AtomicReference<ConversationRunner.Dead> result = new AtomicReference<>();
        try {
            Thread reader = new Thread(() -> result.set(YumoAiClient.attempt(42L, turn(), node, rec)),
                    "yumoai-ai-chat-test");
            reader.setDaemon(true);
            reader.start();

            assertTrue(firstDelta.await(5, TimeUnit.SECONDS), "第一个增量必须先到，才谈得上中途取消");
            long t0 = System.nanoTime();
            YumoAiClient.cancel(42L);
            reader.join(5_000L);
            long elapsed = millisSince(t0);

            assertTrue(!reader.isAlive(), "取消后读线程必须自己收尾，实测还活着");
            assertNull(result.get(), "取消不是判死，attempt 要返回 null");
            assertNull(rec.done.get(), "取消后不许再回调完成");
            assertNull(rec.error.get(), "取消后不许再回调报错");
            assertTrue(elapsed < 3_000L, "取消必须立刻生效，实测 " + elapsed + " ms");
            say("[取消] 取消到线程收尾 " + elapsed + " ms，增量 " + rec.deltas.get() + " 次");
        } finally {
            YumoAiClient.activeId = -1L;
        }
    }

    // ------------------------------------------------------------------ 辅助

    private static PromptComposer.UserTurn turn() {
        return new PromptComposer.UserTurn("在吗", com.yumo233.yumoai.ChatTurn.chat("在吗"), null, null, null);
    }

    private static String textDelta(int index, String text) {
        return "{\"type\":\"content_block_delta\",\"index\":" + index
                + ",\"delta\":{\"type\":\"text_delta\",\"text\":\"" + jsonEsc(text) + "\"}}";
    }

    private static String inputJsonDelta(int index, String partialJson) {
        return "{\"type\":\"content_block_delta\",\"index\":" + index
                + ",\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"" + jsonEsc(partialJson) + "\"}}";
    }

    /** SSE 的 data 得是合法 JSON：片段里的引号/反斜杠必须转义，否则 SDK 连事件都解不开。 */
    private static String jsonEsc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    @FunctionalInterface
    private interface MessagesHandler {
        void handle(HttpExchange exchange) throws Exception;
    }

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

    private HttpHandler healthOk() {
        return exchange -> {
            healthHits.incrementAndGet();
            respond(exchange, 200, "{\"status\":\"ok\"}");
        };
    }

    private HttpHandler healthDown() {
        return exchange -> {
            healthHits.incrementAndGet();
            respond(exchange, 503, "");
        };
    }

    private static void respond(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } else {
            exchange.close();
        }
    }

    private static OutputStream openSse(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        out.flush();
        return out;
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

    private static void writeSse(OutputStream out, String event, String data) throws IOException {
        out.write(("event: " + event + "\ndata: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
    }

    private void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static long millisSince(long t0) {
        return (System.nanoTime() - t0) / 1_000_000L;
    }

    private static void say(String line) {
        OUT.println(line);
        OUT.flush();
    }

    private static final java.io.PrintStream OUT =
            new java.io.PrintStream(System.out, true, StandardCharsets.UTF_8);

    /** 记录回调，断言只看这里（回调在单测里同步执行）。 */
    private static final class Recorder implements YumoAiClient.Listener {
        final AtomicReference<String> lastDelta = new AtomicReference<>();
        final AtomicReference<String> done = new AtomicReference<>();
        final AtomicReference<String> error = new AtomicReference<>();
        final AtomicReference<String> toolName = new AtomicReference<>();
        final AtomicReference<String> toolJson = new AtomicReference<>();
        final AtomicInteger deltas = new AtomicInteger();
        final CountDownLatch finished = new CountDownLatch(1);

        @Override
        public void onDelta(String accumulated) {
            lastDelta.set(accumulated);
            deltas.incrementAndGet();
        }

        @Override
        public void onDone(String full, boolean truncated) {
            done.set(full);
            finished.countDown();
        }

        @Override
        public void onError(String friendly) {
            error.set(friendly);
            finished.countDown();
        }

        @Override
        public void onToolCall(String name, String inputJson) {
            toolName.set(name);
            toolJson.set(inputJson);
        }
    }
}
