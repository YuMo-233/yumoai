package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.model.NodeEntry;
import com.yumo233.yumoai.model.NodeTable;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 钉住节点表存储下沉后的行为：从 {@code ClientNodeTable} 搬到 {@code NodeTable} 时
 * 「同一个 List 实例、lastUpdateMillis 语义、replace/clear/isEmpty 逐字等价」这三条不能走样。
 *
 * <p>这些断言若哪天红了，说明存储语义变了 —— 选点（{@link NodeSelector}）与上报
 * （client 的 ClientNodeTable）都建在它上面。</p>
 */
class NodeTableTest {

    private static final String MODEL = "qwen3.5-4b|1|deadbeefdeadbeef";

    private NodeTable table() {
        return NodeTable.get();
    }

    @BeforeEach
    void reset() {
        table().clear();
    }

    private static NodeEntry node(String name) {
        return new NodeEntry(UUID.randomUUID(), name, "10.0.0.1", 11434, "key-" + name, MODEL, 2, true);
    }

    @Test
    @DisplayName("replace 后 entries 就是传进去的那批，且时间戳被打上")
    void replace_stores_entries_and_stamps_time() {
        long before = System.currentTimeMillis();
        List<NodeEntry> next = List.of(node("Alice"), node("Bob"));

        table().replace(next);

        assertEquals(next, table().entries(), "replace 之后 entries 必须与传入内容逐条相同");
        assertFalse(table().isEmpty(), "replace 了非空表就不能还是 empty");
        assertTrue(table().lastUpdateMillis() >= before, "replace 之后要走 System.currentTimeMillis() 打戳");
        assertTrue(table().lastUpdateMillis() <= System.currentTimeMillis(), "时间戳不能跑到未来");
    }

    @Test
    @DisplayName("entries 每次返回同一个 List 实例（存储侧不许每次复制）")
    void entries_returns_same_instance() {
        table().replace(List.of(node("Alice")));

        assertSame(table().entries(), table().entries(), "存储是同一个 List 实例，读两次不该拿到两个对象");
    }

    @Test
    @DisplayName("replace 传 null 当作空表，不留上一批的尾巴")
    void replace_null_means_empty() {
        table().replace(List.of(node("Alice")));

        table().replace(null);

        assertTrue(table().entries().isEmpty(), "replace(null) 必须落成空表");
        assertTrue(table().isEmpty());
    }

    @Test
    @DisplayName("clear 后 isEmpty，时间戳归零")
    void clear_empties_and_resets_time() {
        table().replace(List.of(node("Alice")));
        assertFalse(table().isEmpty());

        table().clear();

        assertTrue(table().isEmpty(), "clear 之后必须 isEmpty");
        assertTrue(table().entries().isEmpty(), "clear 之后 entries 必须空");
        assertEquals(0L, table().lastUpdateMillis(), "clear 要把时间戳归零，跟原来 ClientNodeTable 一致");
    }
}
