package com.yumo233.yumoai.model;

import java.util.List;

/**
 * 客户端节点表的纯存储：服务端每次广播的节点表就塞这里。
 *
 * <p>只有数据，不碰 Minecraft、不发包 —— 自身条目与上报在 client 包的
 * {@code ClientNodeTable} 里，那边把读写委托到这里。</p>
 *
 * <p>放 core 是因为选点（{@link NodeSelector}）要读它，而选点本身是纯函数、
 * 属于 core 之下；若表留在 client，core 就得反向 import client。</p>
 */
public final class NodeTable {

    private static final NodeTable INSTANCE = new NodeTable();

    private volatile List<NodeEntry> entries = List.of();
    private volatile long lastUpdateMillis;

    private NodeTable() {
    }

    public static NodeTable get() {
        return INSTANCE;
    }

    public List<NodeEntry> entries() {
        return entries;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public long lastUpdateMillis() {
        return lastUpdateMillis;
    }

    public void replace(List<NodeEntry> next) {
        entries = next == null ? List.of() : List.copyOf(next);
        lastUpdateMillis = System.currentTimeMillis();
    }

    public void clear() {
        entries = List.of();
        lastUpdateMillis = 0L;
    }
}
