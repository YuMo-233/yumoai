package com.yumo233.yumoai.server;

import com.yumo233.yumoai.model.NodeEntry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 服务端维护的节点表：谁有算力、谁能借谁的。
 *
 * <p>刻意做成**纯数据结构**：不引用任何 Minecraft 类，MC 那边（{@code YumoAiServerEvents}）只负责把
 * {@code ServerPlayer} 拆成 {@code (UUID, 名字, 是否 op)} 再喂进来。这样 N1 的门禁能脱离游戏跑。
 *
 * <p>安全口径：别人的 host/port/apiKey 只有 {@code enabled && allowBorrow} 时才会出现在下发的快照里，
 * 否则条目被 {@link NodeEntry#withoutEndpoint()} 抹掉。
 */
public final class NodeRegistry {

    /** 服务端配置对外暴露的三项开关，注入进来以便单测替换。 */
    public interface Policy {
        boolean enabled();

        boolean allowBorrow();

        boolean shareVisibleToAll();

        Policy DEFAULT = new Policy() {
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
                return true;
            }
        };
    }

    private static final NodeRegistry INSTANCE = new NodeRegistry();

    private final Map<UUID, NodeEntry> entries = new LinkedHashMap<>();

    private Policy policy = Policy.DEFAULT;

    /** 表变化时的回调，服务端用来触发广播。 */
    private volatile Runnable changeListener;

    private NodeRegistry() {
    }

    public static NodeRegistry get() {
        return INSTANCE;
    }

    public void setPolicy(Policy policy) {
        this.policy = policy == null ? Policy.DEFAULT : policy;
    }

    public Policy policy() {
        return policy;
    }

    public void setChangeListener(Runnable listener) {
        this.changeListener = listener;
    }

    /**
     * 玩家上报自己的能力。{@code playerId}/{@code playerName} 由调用方从连接上下文取，
     * payload 里的同名字段一律不采信。
     *
     * @return 表是否真的变过
     */
    public synchronized boolean announce(UUID playerId, String playerName, NodeEntry entry) {
        if (playerId == null) {
            return false;
        }
        NodeEntry sane = sanitize(playerId, playerName, entry);
        NodeEntry old = entries.get(playerId);
        if (old != null && old.equals(sane)) {
            return false;
        }
        entries.put(playerId, sane);
        notifyChanged();
        return true;
    }

    public synchronized boolean remove(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        if (entries.remove(playerId) == null) {
            return false;
        }
        notifyChanged();
        return true;
    }

    public synchronized void clear() {
        if (entries.isEmpty()) {
            return;
        }
        entries.clear();
        notifyChanged();
    }

    public synchronized NodeEntry get(UUID playerId) {
        return entries.get(playerId);
    }

    public synchronized int size() {
        return entries.size();
    }

    /** 全量表，测试与日志用（含密钥，别直接打日志）。 */
    public synchronized List<NodeEntry> all() {
        return List.copyOf(entries.values());
    }

    /**
     * 给某个请求者看的快照。
     *
     * <ul>
     *   <li>{@code enabled == false} → 空表，服务端等于不参与共享</li>
     *   <li>{@code shareVisibleToAll == false} 且请求者不是 op → 空表</li>
     *   <li>{@code allowBorrow == false} → 保留「谁在共享」但抹掉 host/port/apiKey</li>
     * </ul>
     */
    public synchronized List<NodeEntry> snapshotFor(UUID requesterId, boolean requesterOp) {
        Policy p = policy;
        if (!p.enabled()) {
            return List.of();
        }
        if (!p.shareVisibleToAll() && !requesterOp) {
            return List.of();
        }
        boolean borrow = p.allowBorrow();
        List<NodeEntry> out = new ArrayList<>(entries.size());
        for (NodeEntry entry : entries.values()) {
            out.add(borrow ? entry : entry.withoutEndpoint());
        }
        out.sort(Comparator
                .comparing(NodeEntry::sharing).reversed()
                .thenComparing(NodeEntry::playerName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(e -> e.playerId().toString()));
        return List.copyOf(out);
    }

    /** 广播用：只发得出去的条目（在共享、地址齐全）。 */
    public synchronized List<NodeEntry> broadcastView(UUID requesterId, boolean requesterOp) {
        return snapshotFor(requesterId, requesterOp);
    }

    /** 遍历所有需要收到表的人。服务端适配层用它逐个下发。 */
    public synchronized void forEachTarget(Consumer<NodeEntry> sink) {
        for (NodeEntry entry : entries.values()) {
            sink.accept(entry);
        }
    }

    private NodeEntry sanitize(UUID playerId, String playerName, NodeEntry entry) {
        NodeEntry e = entry == null
                ? new NodeEntry(playerId, playerName, "", 0, "", "", 0, false)
                : entry;
        String name = playerName == null || playerName.isBlank() ? e.playerName() : playerName;
        return new NodeEntry(playerId, name, e.host().trim(), e.port(), e.apiKey().trim(),
                e.modelId().trim(), e.slots(), e.sharing());
    }

    private void notifyChanged() {
        Runnable listener = changeListener;
        if (listener != null) {
            listener.run();
        }
    }
}