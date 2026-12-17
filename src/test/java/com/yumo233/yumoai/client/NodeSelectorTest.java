package com.yumo233.yumoai.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.model.NodeEntry;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * N2：四级选点（本地 → 表内远端 → 手动节点 → 没有）。
 *
 * <p>rtt 用假探测器注入，不碰真网络。
 */
class NodeSelectorTest {

    private static final UUID SELF = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static final String MODEL = "Qwen3.5-4B-Q4_K_M.gguf|2740937888|0a1b2c3d4e5f6071";
    private static final String OTHER_MODEL = "Qwen3.5-4B-Q4_K_M.gguf|2740937888|ffffffffffffffff";

    private static NodeEntry node(UUID id, String name, String host, int port, String model) {
        return new NodeEntry(id, name, host, port, "key-" + name, model, 2, true);
    }

    /** 固定 rtt 的探测器：按 baseUrl 查表，查不到就是不可用。 */
    private static NodeSelector.Health rtt(java.util.Map<String, Long> table) {
        return baseUrl -> table.getOrDefault(baseUrl, -1L);
    }

    @Test
    @DisplayName("本机 ready 时永远选本地，哪怕远端更快")
    void localAlwaysWins() {
        NodeStatus s = NodeSelector.pick(true, 11434, "localkey", MODEL, SELF,
                List.of(node(ALICE, "Alice", "10.0.0.1", 11434, MODEL)),
                List.of(),
                rtt(java.util.Map.of("http://10.0.0.1:11434", 1L)));

        assertEquals(NodeStatus.Source.LOCAL, s.source());
        assertEquals("http://127.0.0.1:11434", s.baseUrl());
        assertEquals("localkey", s.apiKey());
        assertEquals("AI 跑在：本机", s.hudText());
    }

    @Test
    @DisplayName("本机不可用时选 rtt 最低且模型一致的远端")
    void picksLowestRtt() {
        NodeStatus s = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(node(ALICE, "Alice", "10.0.0.1", 11434, MODEL),
                        node(BOB, "Bob", "10.0.0.2", 11434, MODEL)),
                List.of(),
                rtt(java.util.Map.of("http://10.0.0.1:11434", 30L, "http://10.0.0.2:11434", 8L)));

        assertEquals(NodeStatus.Source.REMOTE, s.source());
        assertEquals("http://10.0.0.2:11434", s.baseUrl(), "rtt 8 比 30 快");
        assertEquals("key-Bob", s.apiKey());
        assertEquals("AI 跑在：玩家Bob", s.hudText());
    }

    @Test
    @DisplayName("模型标识不一致的远端被跳过")
    void skipsMismatchedModel() {
        NodeStatus s = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(node(ALICE, "Alice", "10.0.0.1", 11434, OTHER_MODEL)),
                List.of(),
                rtt(java.util.Map.of("http://10.0.0.1:11434", 5L)));

        assertEquals(NodeStatus.Source.NONE, s.source());
        assertFalse(s.available());
        assertEquals("暂无可用算力", s.hudText());
    }

    @Test
    @DisplayName("自己的条目被跳过（避免绕回 0.0.0.0）")
    void skipsSelf() {
        NodeStatus s = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(node(SELF, "Me", "10.0.0.9", 11434, MODEL)),
                List.of(),
                rtt(java.util.Map.of("http://10.0.0.9:11434", 1L)));

        assertEquals(NodeStatus.Source.NONE, s.source());
    }

    @Test
    @DisplayName("没在共享的远端不选")
    void skipsNotSharing() {
        NodeEntry idle = new NodeEntry(ALICE, "Alice", "10.0.0.1", 11434, "key", MODEL, 2, false);
        NodeStatus s = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(idle), List.of(),
                rtt(java.util.Map.of("http://10.0.0.1:11434", 1L)));

        assertEquals(NodeStatus.Source.NONE, s.source());
    }

    @Test
    @DisplayName("探不通（rtt<0）的远端不选")
    void skipsDeadNode() {
        NodeStatus s = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(node(ALICE, "Alice", "10.0.0.1", 11434, MODEL)),
                List.of(),
                rtt(java.util.Map.of()));

        assertEquals(NodeStatus.Source.NONE, s.source());
    }

    @Test
    @DisplayName("表里没有时才轮到手动节点")
    void fallsBackToManual() {
        NodeStatus.ManualNode manual = NodeStatus.ManualNode.parse("127.0.0.1:11437|testkey|" + MODEL);
        NodeStatus s = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(), List.of(manual),
                rtt(java.util.Map.of("http://127.0.0.1:11437", 4L)));

        assertEquals(NodeStatus.Source.MANUAL, s.source());
        assertEquals("http://127.0.0.1:11437", s.baseUrl());
        assertEquals("testkey", s.apiKey());
        assertEquals("AI 跑在：手动节点", s.hudText());
    }

    @Test
    @DisplayName("远端能用就不看手动节点")
    void remoteBeatsManual() {
        NodeStatus.ManualNode manual = NodeStatus.ManualNode.parse("127.0.0.1:11437|testkey|" + MODEL);
        NodeStatus s = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(node(ALICE, "Alice", "10.0.0.1", 11434, MODEL)),
                List.of(manual),
                rtt(java.util.Map.of("http://10.0.0.1:11434", 50L, "http://127.0.0.1:11437", 1L)));

        assertEquals(NodeStatus.Source.REMOTE, s.source(), "远端优先，哪怕手动节点更快");
    }

    @Test
    @DisplayName("手动节点模型标识不一致也跳过")
    void manualModelMismatch() {
        NodeStatus.ManualNode manual = NodeStatus.ManualNode.parse("127.0.0.1:11437|testkey|" + OTHER_MODEL);
        NodeStatus s = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(), List.of(manual),
                rtt(java.util.Map.of("http://127.0.0.1:11437", 4L)));

        assertEquals(NodeStatus.Source.NONE, s.source());
    }

    @Test
    @DisplayName("模型标识未知时只能走本机，绝不借")
    void unknownModelNeverBorrows() {
        NodeStatus s = NodeSelector.pick(false, 11434, "k", "unknown", SELF,
                List.of(node(ALICE, "Alice", "10.0.0.1", 11434, MODEL)),
                List.of(NodeStatus.ManualNode.parse("127.0.0.1:11437|testkey|" + MODEL)),
                rtt(java.util.Map.of("http://10.0.0.1:11434", 1L, "http://127.0.0.1:11437", 1L)));

        assertEquals(NodeStatus.Source.NONE, s.source());
    }

    @Test
    @DisplayName("排队文案：5 秒切排队中，60 秒报超时")
    void queueTextThresholds() {
        assertNull(NodeSelector.queueText(0));
        assertNull(NodeSelector.queueText(4_999));
        assertEquals("节点忙，排队中", NodeSelector.queueText(5_000));
        assertEquals("节点忙，排队中", NodeSelector.queueText(59_999));
        assertEquals("节点排队超时，换一个节点或稍后再试", NodeSelector.queueText(60_000));
    }

    @Test
    @DisplayName("手动节点行解析：正常 / 坏行 / 注释")
    void parseManualNode() {
        NodeStatus.ManualNode ok = NodeStatus.ManualNode.parse("192.168.1.5:11437|abc123|" + MODEL);
        assertEquals("192.168.1.5", ok.host());
        assertEquals(11437, ok.port());
        assertEquals("abc123", ok.apiKey());
        assertEquals("http://192.168.1.5:11437", ok.baseUrl());
        assertEquals("192.168.1.5:11437", ok.endpoint());

        assertNull(NodeStatus.ManualNode.parse("# 注释"));
        assertNull(NodeStatus.ManualNode.parse("192.168.1.5:11437|abc123"), "缺 modelId");
        assertNull(NodeStatus.ManualNode.parse("192.168.1.5|abc123|model"), "缺端口");
        assertNull(NodeStatus.ManualNode.parse("192.168.1.5:0|abc123|model"), "端口越界");
        assertNull(NodeStatus.ManualNode.parse("192.168.1.5:11437||model"), "空密钥");
    }
}
