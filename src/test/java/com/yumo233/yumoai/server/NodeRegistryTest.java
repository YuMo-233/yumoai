package com.yumo233.yumoai.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.model.NodeEntry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * N1：服务端节点表的行为。
 *
 * <p>只在纯数据层测 —— 这一层刻意不引用任何 Minecraft 类，所以门禁能脱离游戏跑。
 */
class NodeRegistryTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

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

    private static NodeEntry entry(UUID id, String name, boolean sharing) {
        return new NodeEntry(id, name, "192.168.1.10", 11434, "abcdef0123456789",
                "Qwen3.5-4B-Q4_K_M.gguf|2740937888|0a1b2c3d4e5f6071", 2, sharing);
    }

    @Test
    @DisplayName("announce 写入、get 读到、remove 删掉")
    void announceGetRemove() {
        assertTrue(registry.announce(ALICE, "Alice", entry(ALICE, "Alice", true)));
        assertEquals(1, registry.size());
        assertNotNull(registry.get(ALICE));
        assertEquals("Alice", registry.get(ALICE).playerName());

        assertTrue(registry.remove(ALICE));
        assertEquals(0, registry.size());
        assertNull(registry.get(ALICE));
        // 再删一次没变化，返回 false，不该触发广播。
        assertFalse(registry.remove(ALICE));
    }

    @Test
    @DisplayName("同名内容重复上报不触发变更；内容变了才触发")
    void announceDedup() {
        assertTrue(registry.announce(ALICE, "Alice", entry(ALICE, "Alice", true)));
        assertFalse(registry.announce(ALICE, "Alice", entry(ALICE, "Alice", true)));

        // 换 slot 数就是变化。
        NodeEntry changed = new NodeEntry(ALICE, "Alice", "192.168.1.10", 11434, "abcdef0123456789",
                "Qwen3.5-4B-Q4_K_M.gguf|2740937888|0a1b2c3d4e5f6071", 4, true);
        assertTrue(registry.announce(ALICE, "Alice", changed));
        assertEquals(4, registry.get(ALICE).slots());
    }

    @Test
    @DisplayName("playerId 与名字以服务端连接上下文为准，不采信 payload 里的")
    void announceIgnoresClaimedIdentity() {
        // payload 里谎称自己是 BOB，服务端仍按 ALICE 记账。
        NodeEntry spoofed = new NodeEntry(BOB, "Bob", "10.0.0.1", 11434, "keykeykeykeykey1",
                "m.gguf|1|deadbeefdeadbeef", 1, true);
        registry.announce(ALICE, "Alice", spoofed);

        assertNull(registry.get(BOB), "不该按 payload 里的 UUID 建条目");
        assertNotNull(registry.get(ALICE));
        assertEquals("Alice", registry.get(ALICE).playerName(), "名字要用服务端那边的");
    }

    @Test
    @DisplayName("snapshot 按共享状态排序，共享的排前面")
    void snapshotSorted() {
        registry.announce(BOB, "Bob", new NodeEntry(BOB, "Bob", "10.0.0.2", 11434, "k2k2k2k2k2k2k2k2",
                "m.gguf|1|aaaabbbbccccdddd", 1, false));
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", true));

        List<NodeEntry> view = registry.snapshotFor(BOB, false);
        assertEquals(2, view.size());
        assertEquals("Alice", view.get(0).playerName(), "在共享的排第一");
        assertEquals("Bob", view.get(1).playerName());
    }

    @Test
    @DisplayName("allowBorrow=false 时快照里没有别人的 host/port/apiKey")
    void snapshotHidesEndpointWhenBorrowDisabled() {
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", true));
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

        List<NodeEntry> view = registry.snapshotFor(BOB, false);
        assertEquals(1, view.size(), "「谁在共享」这个事实仍然可见");
        NodeEntry only = view.get(0);
        assertEquals("", only.host());
        assertEquals(0, only.port());
        assertEquals("", only.apiKey());
        assertTrue(only.sharing(), "sharing 标记保留");
        assertFalse(only.borrowable(), "但借不了");
    }

    @Test
    @DisplayName("enabled=false 时快照为空表")
    void snapshotEmptyWhenDisabled() {
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", true));
        registry.setPolicy(new NodeRegistry.Policy() {
            @Override
            public boolean enabled() {
                return false;
            }

            @Override
            public boolean allowBorrow() {
                return true;
            }

            @Override
            public boolean shareVisibleToAll() {
                return true;
            }
        });

        assertTrue(registry.snapshotFor(BOB, false).isEmpty());
        assertTrue(registry.snapshotFor(BOB, true).isEmpty(), "关掉之后 op 也看不到");
        assertEquals(1, registry.size(), "表本身还在，只是不下发");
    }

    @Test
    @DisplayName("shareVisibleToAll=false 时只有 op 能看到表")
    void snapshotOpOnly() {
        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", true));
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

        assertTrue(registry.snapshotFor(BOB, false).isEmpty(), "普通玩家看不到");
        assertEquals(1, registry.snapshotFor(BOB, true).size(), "op 看得到");
    }

    @Test
    @DisplayName("表变化时通知监听者")
    void changeListenerFires() {
        int[] hits = { 0 };
        registry.setChangeListener(() -> hits[0]++);

        registry.announce(ALICE, "Alice", entry(ALICE, "Alice", true));
        assertEquals(1, hits[0]);
        registry.remove(ALICE);
        assertEquals(2, hits[0]);
        registry.remove(ALICE);
        assertEquals(2, hits[0], "没变化就不通知");
    }
}
