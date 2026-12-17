package com.yumo233.yumoai.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.model.ModelIdentity;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * N8–N11：拿一台真的 llama-server 当「别人的节点」，走 {@code share.manualNodes} 这条路借算力。
 *
 * <p>一台机器只能开一个 MC 实例，所以这里不经过游戏：手动节点的解析、选点、真实 HTTP 调用
 * 都用模组里同一批类，缺的只有 MC 的界面壳子。</p>
 *
 * <p>默认跳过（CI 上没有模型也没有节点）。要跑先起节点再带环境变量：</p>
 *
 * <pre>
 * bin/llama-server.exe -m &lt;模型&gt; --host 0.0.0.0 --port 11437 --api-key testkey --jinja
 * YUMOAI_E2E_MODEL=D:/app/yumoai/models/Qwen3.5-4B-Q4_K_M.gguf ./gradlew test --tests '*ManualNodeE2ETest'
 * </pre>
 */
class ManualNodeE2ETest {

    private static final String MODEL_PATH = System.getenv("YUMOAI_E2E_MODEL");
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 11437;
    private static final String KEY = "testkey";
    private static final String ENDPOINT = HOST + ":" + PORT;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .callTimeout(Duration.ofSeconds(90))
            .readTimeout(Duration.ofSeconds(90))
            .build();

    private static String modelId;
    private static boolean modelReady;

    private static synchronized String modelId() {
        if (!modelReady) {
            modelReady = true;
            if (MODEL_PATH != null && !MODEL_PATH.isBlank() && Files.isRegularFile(Path.of(MODEL_PATH))) {
                modelId = ModelIdentity.compute(Path.of(MODEL_PATH));
            }
        }
        return modelId;
    }

    private static void requireModel() {
        Assumptions.assumeTrue(modelId() != null,
                "没配 YUMOAI_E2E_MODEL（或模型文件不存在），跳过真节点端到端");
        Assumptions.assumeTrue(!ModelIdentity.UNKNOWN.equals(modelId()), "模型标识算不出来");
    }

    private static void requireNode() {
        Assumptions.assumeTrue(NodeSelector.probeHealth("http://" + ENDPOINT) >= 0,
                "11437 上没有 llama-server 在跑，跳过");
    }

    /** 用模组同一套解析 + 选点，看这台手动节点会不会被选中。 */
    private static NodeStatus pickManual(String apiKey, String model) {
        List<NodeStatus.ManualNode> manual = NodeStatus.parseManualNodes(
                List.of(ENDPOINT + "|" + apiKey + "|" + model));
        assertEquals(1, manual.size(), "手动节点这一行应该能解析出来");
        return NodeSelector.pick(false, 11434, "localkey", modelId(), null, List.of(), manual,
                NodeSelector::probeHealth);
    }

    /** 真发一次非流式请求，返回 [HTTP 状态码, 正文]。 */
    private static Object[] post(String apiKey) throws Exception {
        String body = JSON.writeValueAsString(java.util.Map.of(
                "model", "qwen3.5-4b",
                "max_tokens", 16,
                "messages", List.of(java.util.Map.of("role", "user", "content", "说三个字"))));
        Request req = new Request.Builder()
                .url("http://" + ENDPOINT + "/v1/messages")
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .post(RequestBody.create(body, MediaType.get("application/json")))
                .build();
        try (Response resp = HTTP.newCall(req).execute()) {
            return new Object[] { resp.code(), resp.body() == null ? "" : resp.body().string() };
        }
    }

    @Test
    @DisplayName("N8：share.manualNodes 指向真节点，选点成功并且真拿到回复")
    void borrowsFromRealNode() throws Exception {
        requireModel();
        requireNode();

        NodeStatus node = pickManual(KEY, modelId());
        assertEquals(NodeStatus.Source.MANUAL, node.source(), "模型一致的手动节点应该被选中");
        assertEquals("http://" + ENDPOINT, node.baseUrl());
        assertEquals(KEY, node.apiKey());
        assertEquals("AI 跑在：手动节点", node.hudText());
        assertFalse(node.describe().contains(KEY), "状态文案里不能出现密钥");

        Object[] got = post(KEY);
        assertEquals(200, got[0], "带对 key 的请求应该成功");
        JsonNode json = JSON.readTree((String) got[1]);
        String text = json.path("content").path(0).path("text").asText("");
        assertFalse(text.isBlank(), "应该拿到非空回复，实际：" + got[1]);

        // 顺手记一笔：这条断言失败说明节点返回的模型名变了，报告里要改。
        assertEquals("qwen3.5-4b", json.path("model").asText());
    }

    @Test
    @DisplayName("N9：modelId 改错一个字符，就不再连它，状态回到暂无可用算力")
    void wrongModelIdIsRejected() {
        requireModel();

        String broken = modelId().substring(0, modelId().length() - 1)
                + (modelId().endsWith("0") ? "1" : "0");
        NodeStatus node = pickManual(KEY, broken);
        assertEquals(NodeStatus.Source.NONE, node.source(), "模型标识不一致绝不能借");
        assertEquals("暂无可用算力", node.hudText());
    }

    @Test
    @DisplayName("N10：api-key 错了只报错不崩，且任何文案里都没有明文密钥")
    void wrongKeyFailsSoftly() throws Exception {
        requireModel();
        requireNode();

        // 选点只看模型一致性，key 对不对要真发一次才知道。
        NodeStatus node = pickManual("wrong-key", modelId());
        assertEquals(NodeStatus.Source.MANUAL, node.source());

        Object[] got = post("wrong-key");
        assertEquals(401, got[0], "错的 key 必须被节点拒绝");

        // 模组侧对外的文案只带 host:port，不带 key。
        assertFalse(node.describe().contains("wrong-key"), "describe 不能泄露密钥");
        assertFalse(node.hudText().contains("wrong-key"), "HUD 文案不能泄露密钥");
        assertTrue(node.describe().contains(ENDPOINT), "describe 要能指出是哪台节点");
    }

    @Test
    @DisplayName("N11：手动节点没起，选点立刻落到暂无可用算力，不会卡住")
    void deadManualNodeIsSkipped() {
        requireModel();

        // 11438 上没人监听，模拟「手动节点进程被杀了」。
        List<NodeStatus.ManualNode> manual = NodeStatus.parseManualNodes(
                List.of("127.0.0.1:11438|" + KEY + "|" + modelId()));
        long started = System.nanoTime();
        NodeStatus node = NodeSelector.pick(false, 11434, "localkey", modelId(), null, List.of(),
                manual, NodeSelector::probeHealth);
        long ms = (System.nanoTime() - started) / 1_000_000L;

        assertEquals(NodeStatus.Source.NONE, node.source(), "连不上的节点不能被选中");
        assertTrue(ms < NodeSelector.PROBE_TIMEOUT_MS + 2_000L,
                "探测必须有超时上限，实际耗时 " + ms + "ms");
        assertEquals("节点排队超时，换一个节点或稍后再试",
                NodeSelector.queueText(NodeSelector.QUEUE_TIMEOUT_MS));
        assertEquals("节点忙，排队中", NodeSelector.queueText(NodeSelector.QUEUE_HINT_MS));
    }
}
