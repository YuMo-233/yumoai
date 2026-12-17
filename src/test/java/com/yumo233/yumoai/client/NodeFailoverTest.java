package com.yumo233.yumoai.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.model.NodeEntry;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * N12–N13（Item #66）：节点判死表、换节点次数上限、两档排队文案。
 *
 * <p>探测器一律用 {@link NodeSelector#setHealth} 注入假实现，时钟用 {@link NodeSelector#setClock}
 * 手动推进，全程不碰真网络、不依赖真实等待。
 */
class NodeFailoverTest {

    private static final UUID SELF = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static final String MODEL = "Qwen3.5-4B-Q4_K_M.gguf|2740937888|0a1b2c3d4e5f6071";
    private static final String URL_A = "http://10.0.0.1:11434";
    private static final String URL_B = "http://10.0.0.2:11434";

    private final AtomicLong now = new AtomicLong(1_000_000L);
    /** 每个 url 被探了多少次，用来验证「过期后确实重探了」。 */
    private final AtomicInteger probes = new AtomicInteger();
    /** url → rtt；不在表里视为探不通。 */
    private Map<String, Long> rtts = Map.of(URL_A, 10L, URL_B, 20L);

    @BeforeEach
    void setUp() {
        NodeSelector selector = NodeSelector.get();
        selector.clearCurrent();
        selector.setClock(now::get);
        selector.setHealth(baseUrl -> {
            probes.incrementAndGet();
            return rtts.getOrDefault(baseUrl, -1L);
        });
    }

    @AfterEach
    void tearDown() {
        NodeSelector selector = NodeSelector.get();
        selector.clearCurrent();
        selector.setClock(null);
        selector.setHealth(null);
    }

    private static NodeEntry node(UUID id, String name, String host, String model) {
        return new NodeEntry(id, name, host, 11434, "key-" + name, model, 2, true);
    }

    private static List<NodeEntry> table() {
        return List.of(node(ALICE, "Alice", "10.0.0.1", MODEL), node(BOB, "Bob", "10.0.0.2", MODEL));
    }

    private NodeStatus pick() {
        NodeSelector selector = NodeSelector.get();
        return selector.pick(false, 11434, "localkey", MODEL, SELF, table(), List.of());
    }

    // ------------------------------------------------------------------ N12 判死表

    @Test
    @DisplayName("N12：判死的节点在冷却期内被选点跳过，换到下一个")
    void deadNodeIsSkipped() {
        assertEquals(URL_A, pick().baseUrl(), "一开始 rtt 10 的 A 胜出");

        NodeSelector.get().markNodeDown(URL_A, "连接被重置");

        NodeStatus after = pick();
        assertEquals(URL_B, after.baseUrl(), "A 被判死后应换到 B");
        assertEquals(NodeStatus.Source.REMOTE, after.source());
        assertNull(after.nodeDownReason(), "还有可用节点时不该带下线原因");
    }

    @Test
    @DisplayName("N12：判死会清掉 rtt 缓存，选点重新探活而不是拿旧结果")
    void markDownInvalidatesRttCache() {
        pick();
        int afterFirst = probes.get();
        pick();
        assertEquals(afterFirst, probes.get(), "30 秒缓存内不该重复探测");

        NodeSelector.get().markNodeDown(URL_B, "连接被重置");
        pick();
        assertTrue(probes.get() > afterFirst, "判死之后必须重新探测");
    }

    @Test
    @DisplayName("N12：冷却期默认 15 秒，过期自动恢复并重新探测")
    void downExpiresAfterCoolDown() {
        assertEquals(NodeSelector.NODE_DOWN_MS, 15_000L, "工单定的冷却时间");
        NodeSelector selector = NodeSelector.get();
        selector.markNodeDown(URL_A, "节点进程无响应");
        assertEquals(URL_B, pick().baseUrl());

        // 还没到 15 秒，继续跳过。
        now.addAndGet(NodeSelector.NODE_DOWN_MS - 1);
        assertEquals(URL_B, pick().baseUrl(), "冷却期内继续跳过 A");
        assertEquals("节点进程无响应", selector.downReason(URL_A));

        // 过了 15 秒，A 重新参与竞争（它 rtt 更低，会直接夺回）。
        now.addAndGet(2);
        assertNull(selector.downReason(URL_A), "过期后不再算判死");
        assertEquals(URL_A, pick().baseUrl(), "过期后 A 重新可用且 rtt 更低");
    }

    @Test
    @DisplayName("N12：全灭时选点返回 NONE，并把下线原因带给界面")
    void allDownReportsReason() {
        NodeSelector selector = NodeSelector.get();
        selector.markNodeDown(URL_A, "连接被重置");
        rtts = Map.of();

        NodeStatus s = pick();
        assertEquals(NodeStatus.Source.NONE, s.source());
        assertFalse(s.available());
        assertEquals("连接被重置", s.nodeDownReason());
        assertEquals("节点已下线：连接被重置", s.downText());
        assertEquals("暂无可用算力（节点已下线：连接被重置）", s.hudText());
    }

    @Test
    @DisplayName("N12：判死表按 baseUrl 记账，别的节点不受牵连")
    void downIsPerNode() {
        NodeSelector selector = NodeSelector.get();
        selector.markNodeDown(URL_A, "连接被重置");
        assertTrue(selector.isDown(URL_A));
        assertFalse(selector.isDown(URL_B));
        assertEquals(1, selector.downCount());
        assertNull(selector.downReason(URL_B));
    }

    @Test
    @DisplayName("N12：退世界清缓存时判死表一起清空")
    void clearCurrentWipesDownTable() {
        NodeSelector selector = NodeSelector.get();
        selector.markNodeDown(URL_A, "连接被重置");
        assertEquals(1, selector.downCount());
        selector.clearCurrent();
        assertEquals(0, selector.downCount());
        assertEquals(URL_A, pick().baseUrl(), "清空后 A 又能用了");
    }

    @Test
    @DisplayName("N12：markNodeDown 的坏参数不写表、不炸")
    void markDownIgnoresBlankUrl() {
        NodeSelector selector = NodeSelector.get();
        selector.markNodeDown(null, "连接被重置");
        selector.markNodeDown("  ", "连接被重置");
        assertEquals(0, selector.downCount());
    }

    @Test
    @DisplayName("N12：原因留空时兜底成「连接被重置」，界面不显示空白")
    void markDownFillsDefaultReason() {
        NodeSelector selector = NodeSelector.get();
        selector.markNodeDown(URL_A, null);
        assertEquals("连接被重置", selector.downReason(URL_A));
    }

    // ------------------------------------------------------------------ N12 换节点上限

    @Test
    @DisplayName("N12：FAILOVER_MAX 是 1，一轮最多再换一个节点")
    void failoverMaxIsOne() {
        assertEquals(1, NodeSelector.FAILOVER_MAX);
        assertTrue(NodeSelector.canFailover(0, true), "还没换过且下一个可用 → 换");
        assertFalse(NodeSelector.canFailover(1, true), "换过一次就不再换");
        assertFalse(NodeSelector.canFailover(0, false), "下一个不可用 → 不换");
        assertFalse(NodeSelector.canFailover(2, true));
    }

    // ------------------------------------------------------------------ N13 两档文案

    @Test
    @DisplayName("N13：节点探不通时 6 秒就报「节点已下线」，不再骗人说排队中")
    void deadNodeTextAfterSixSeconds() {
        assertEquals(6_000L, NodeSelector.NODE_DEAD_MS, "工单定的首字超时");

        assertNull(NodeSelector.queueText(0, "连接被重置"), "刚发出去还不说话");
        // 5–6 秒这 1 秒的缝仍按「排队中」算：判死要等首字超时真正到点。
        assertEquals("节点忙，排队中", NodeSelector.queueText(5_999, "连接被重置"));
        assertEquals("节点已下线：连接被重置", NodeSelector.queueText(6_000, "连接被重置"));
        assertEquals("节点已下线：节点进程无响应", NodeSelector.queueText(10_000, "节点进程无响应"));
        // 死了就是死了，一直报到 60 秒之后也不变成「排队超时」。
        assertEquals("节点已下线：连接被重置", NodeSelector.queueText(90_000, "连接被重置"));
    }

    @Test
    @DisplayName("N13：节点活着只是排队，文案和存量完全一致（5 秒排队中 / 60 秒超时）")
    void aliveNodeKeepsLegacyText() {
        for (long ms : new long[] { 0L, 4_999L, 6_000L, 59_999L }) {
            String down = NodeSelector.queueText(ms, null);
            assertEquals(NodeSelector.queueText(ms), down, "没有判死原因时两版必须一致");
        }
        assertNull(NodeSelector.queueText(0, null));
        assertNull(NodeSelector.queueText(4_999, null));
        assertEquals("节点忙，排队中", NodeSelector.queueText(5_000, null));
        assertEquals("节点忙，排队中", NodeSelector.queueText(6_000, "  "), "空白原因不算判死");
        assertEquals("节点忙，排队中", NodeSelector.queueText(59_999, null));
        assertEquals("节点排队超时，换一个节点或稍后再试", NodeSelector.queueText(60_000, null));
        // 已知判死就一路显示「已下线」，不会退化成「排队超时」。
        assertEquals("节点已下线：连接被重置", NodeSelector.queueText(60_000, "连接被重置"));
    }

    @Test
    @DisplayName("N13：60 秒排队上限沿用 QUEUE_TIMEOUT_MS，没有偷偷改小")
    void queueDeadlineUnchanged() {
        assertEquals(60_000L, NodeSelector.QUEUE_TIMEOUT_MS);
        assertEquals(NodeSelector.QUEUE_TIMEOUT_MS, NodeSelector.QUEUE_DEADLINE_MS,
                "QUEUE_DEADLINE_MS 只是 QUEUE_TIMEOUT_MS 的正式名字");
        assertEquals(5_000L, NodeSelector.QUEUE_HINT_MS);
    }

    // ------------------------------------------------------------------ 判死节点不被探活救回

    @Test
    @DisplayName("N12：判死期内的节点即使探得通也不选（防止同一条坏连接反复被挑中）")
    void downBeatsHealthyProbe() {
        NodeSelector selector = NodeSelector.get();
        // A 探活依旧是 10 ms（对方 /health 还在应答），但已经被判死。
        selector.markNodeDown(URL_A, "节点进程无响应");
        assertEquals(URL_B, pick().baseUrl());

        List<NodeEntry> onlyA = new ArrayList<>(List.of(node(ALICE, "Alice", "10.0.0.1", MODEL)));
        NodeStatus s = selector.pick(false, 11434, "localkey", MODEL, SELF, onlyA, List.of());
        assertEquals(NodeStatus.Source.NONE, s.source(), "判死期内哪怕探得通也不选它");
        assertEquals("节点进程无响应", s.nodeDownReason());
    }
}
