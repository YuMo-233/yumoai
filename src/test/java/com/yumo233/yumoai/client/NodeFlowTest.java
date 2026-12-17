package com.yumo233.yumoai.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.model.NodeEntry;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;
import com.yumo233.yumoai.net.protocol.NodePayloads;
import com.yumo233.yumoai.server.NodeRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * N5–N7 的纯逻辑版：把「客户端上报 → 服务端入库 → 下发 → 客户端选点」整条链串起来跑一遍，
 * 只是把 MC 的网络与玩家对象换成了直接调用。
 *
 * <p>真机上这四步之间隔着一次包往返，但包体就是 {@link NodePayloads} 写的这批字节，
 * 所以链路上真断了（字段漏传、过滤条件写反、把自己当别人选上）这里一定红。</p>
 */
class NodeFlowTest {

    private static final UUID SELF = UUID.fromString("99999999-9999-9999-9999-999999999999");
    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static final String MODEL = "Qwen3.5-4B-Q4_K_M.gguf|2740937888|0a1b2c3d4e5f6071";
    private static final String OTHER = "Qwen3.5-4B-Q4_K_M.gguf|2740937888|ffffffffffffffff";

    private NodeRegistry registry;

    @BeforeEach
    void setUp() {
        registry = NodeRegistry.get();
        registry.clear();
        registry.setPolicy(NodeRegistry.Policy.DEFAULT);
        registry.setChangeListener(null);
    }

    @AfterEach
    void tearDown() {
        registry.clear();
        registry.setPolicy(NodeRegistry.Policy.DEFAULT);
        registry.setChangeListener(null);
    }

    private static NodeEntry entry(UUID id, String name, String model, boolean sharing) {
        return new NodeEntry(id, name, "10.0.0.9", 11434, "key-" + name, model, 2, sharing);
    }

    /** 服务端下发的那一份 → 线上字节 → 客户端解出来那一份。 */
    private static List<NodeEntry> throughWire(List<NodeEntry> view) {
        return NodePayloads.decodeTable(NodePayloads.encodeTable(view));
    }

    @Test
    @DisplayName("N5：上报后服务端表里有这条，下发到客户端还能原样解开并被选中")
    void announceReachesClient() {
        assertTrue(registry.announce(ALICE, "Alice", entry(ALICE, "Alice", MODEL, true)),
                "第一次上报必须算变化");

        List<NodeEntry> onClient = throughWire(registry.snapshotFor(SELF, false));
        assertEquals(1, onClient.size());

        NodeEntry got = onClient.get(0);
        assertEquals(ALICE, got.playerId());
        assertEquals("Alice", got.playerName());
        assertEquals("10.0.0.9", got.host());
        assertEquals(11434, got.port());
        assertEquals("key-Alice", got.apiKey());
        assertEquals(MODEL, got.modelId());
        assertEquals(2, got.slots());
        assertTrue(got.sharing());
        assertTrue(got.borrowable());

        // 客户端拿到这条之后，本机起不来时应该挑它。
        NodeStatus picked = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF, onClient,
                List.of(), baseUrl -> 12L);
        assertEquals(NodeStatus.Source.REMOTE, picked.source());
        assertEquals("http://10.0.0.9:11434", picked.baseUrl());
        assertEquals("key-Alice", picked.apiKey());
        assertEquals("AI 跑在：玩家Alice", picked.hudText());
    }

    @Test
    @DisplayName("N6：共享关掉后下发的那条 sharing=false，别人不会选它")
    void sharingOffIsNotBorrowable() {
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", MODEL, false));

        List<NodeEntry> onClient = throughWire(registry.snapshotFor(SELF, false));
        assertEquals(1, onClient.size());
        assertFalse(onClient.get(0).sharing());
        assertFalse(onClient.get(0).borrowable());

        NodeStatus picked = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF, onClient,
                List.of(), baseUrl -> 1L);
        assertEquals(NodeStatus.Source.NONE, picked.source());
        assertEquals("暂无可用算力", picked.hudText());
    }

    @Test
    @DisplayName("N7：下线后服务端移除，下一轮下发就没有这条了")
    void logoutRemovesEntry() {
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", MODEL, true));
        registry.announce(BOB, "Bob", entry(BOB, "Bob", OTHER, true));
        assertEquals(2, registry.size());

        assertTrue(registry.remove(ALICE));

        List<NodeEntry> onClient = throughWire(registry.snapshotFor(SELF, false));
        assertEquals(1, onClient.size());
        assertEquals(BOB, onClient.get(0).playerId());
    }

    @Test
    @DisplayName("N7 补：上下线都会把表标脏，不用干等定时刷新")
    void changeListenerFiresOnJoinAndLeave() {
        int[] changes = { 0 };
        registry.setChangeListener(() -> changes[0]++);

        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", MODEL, true));
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", MODEL, true)); // 内容没变
        registry.remove(ALICE);
        registry.remove(ALICE); // 已经不在表里

        assertEquals(2, changes[0], "只有真变化才算脏");
    }

    @Test
    @DisplayName("N6 补：allowBorrow=false 时下发的地址和 key 都被抹掉，客户端借不到")
    void borrowDisabledHidesEndpoint() {
        registry.setPolicy(new NodeRegistry.Policy() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public boolean allowBorrow() {
                return false;
            }

            @Override
            public boolean shareVisibleToAll() {
                return true;
            }
        });
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", MODEL, true));

        NodeEntry got = throughWire(registry.snapshotFor(SELF, false)).get(0);
        assertEquals("", got.host());
        assertEquals(0, got.port());
        assertEquals("", got.apiKey());
        assertFalse(got.borrowable());

        NodeStatus picked = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF, List.of(got),
                List.of(), baseUrl -> 1L);
        assertEquals(NodeStatus.Source.NONE, picked.source());
    }

    @Test
    @DisplayName("N5 补：包里谎称自己是别人也没用，服务端只认连接上的玩家")
    void registryIgnoresPayloadIdentity() {
        // payload 里写的是 BOB 的 UUID/名字，服务端按连接身份 ALICE 入库。
        registry.announce(ALICE, "Alice", entry(BOB, "Bob", MODEL, true));

        assertEquals(1, registry.size());
        assertEquals(ALICE, registry.all().get(0).playerId());
        assertEquals("Alice", registry.all().get(0).playerName());
        assertNull(registry.get(BOB));
    }

    @Test
    @DisplayName("N6 补：shareVisibleToAll=false 时普通玩家拿到空表，op 照常看到")
    void visibilityGate() {
        registry.setPolicy(new NodeRegistry.Policy() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public boolean allowBorrow() {
                return true;
            }

            @Override
            public boolean shareVisibleToAll() {
                return false;
            }
        });
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", MODEL, true));

        assertTrue(registry.snapshotFor(SELF, false).isEmpty());
        assertEquals(1, registry.snapshotFor(SELF, true).size());
    }

    @Test
    @DisplayName("rtt 探测：没人监听的端口算不通，这样的节点不会被选上")
    void probeRejectsClosedPort() {
        assertTrue(NodeSelector.probeHealth("http://127.0.0.1:1") < 0,
                "端口 1 上不该有东西在听");

        NodeStatus picked = NodeSelector.pick(false, 11434, "localkey", MODEL, SELF,
                List.of(entry(ALICE, "Alice", MODEL, true)), List.of(),
                NodeSelector::probeHealth);
        assertEquals(NodeStatus.Source.NONE, picked.source(), "探不通的节点不能被选上");
    }
}
