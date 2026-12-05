package com.yumo233.yumoai.client;

import com.yumo233.yumoai.client.NodeStatus.ManualNode;
import com.yumo233.yumoai.core.ModelIdentity;
import com.yumo233.yumoai.net.NodeEntry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 每次请求前决定「这句话拿谁的算力跑」，严格按序：
 *
 * <ol>
 *   <li>本机引擎 ready → 本机（{@link NodeStatus.Source#LOCAL}）</li>
 *   <li>节点表里在共享、模型标识完全一致、rtt 最低的远端（{@link NodeStatus.Source#REMOTE}）</li>
 *   <li>{@code share.manualNodes} 里模型标识一致、rtt 最低的（{@link NodeStatus.Source#MANUAL}）</li>
 *   <li>都没有 → {@link NodeStatus#NONE}</li>
 * </ol>
 *
 * <p>模型标识不一致的远端直接跳过，绝不拿来当兜底。rtt 探测结果缓存 30 秒，失败视为不可用。
 * 选点逻辑本身是纯函数，单测（N2）不碰 MC。
 */
public final class NodeSelector {

    /** 探测超时：工单定的 500 ms。 */
    public static final int PROBE_TIMEOUT_MS = 500;
    /** rtt 缓存时长。 */
    public static final long RTT_TTL_MS = 30_000L;
    /** 槽满后多久把界面切成「排队中」。 */
    public static final long QUEUE_HINT_MS = 5_000L;
    /** 排队多久报 node_timeout。 */
    public static final long QUEUE_TIMEOUT_MS = 60_000L;

    /** rtt 探测函数，返回毫秒；不可用返回 -1。 */
    public interface Health {
        long rttMillis(String baseUrl);
    }

    private static final NodeSelector INSTANCE = new NodeSelector();

    private final Map<String, Probe> probes = new HashMap<>();
    private volatile Health health = NodeSelector::probeHealth;

    /** 最近一次算出来的结果，界面直接读它（不能在做渲染的那条线程上探测网络）。 */
    private volatile NodeStatus current = NodeStatus.NONE;
    /** 后台刷新的节流时间戳。 */
    private volatile long lastRefreshMs;
    private volatile boolean refreshing;

    private NodeSelector() {
    }

    public static NodeSelector get() {
        return INSTANCE;
    }

    /** 界面用：上一次算出来的结果，永不阻塞。 */
    public NodeStatus current() {
        return current;
    }

    /**
     * 在后台线程重新算一次并记下来（最多 2 秒一次）。界面每次刷新都可以调，不会卡帧。
     */
    public void refreshAsync(java.util.function.Supplier<NodeStatus> supplier) {
        long now = System.currentTimeMillis();
        if (refreshing || now - lastRefreshMs < 2_000L) {
            return;
        }
        refreshing = true;
        lastRefreshMs = now;
        Thread t = new Thread(() -> {
            try {
                current = supplier.get();
            } catch (Throwable ignored) {
                current = NodeStatus.NONE;
            } finally {
                refreshing = false;
            }
        }, "yumoai-ai-node-probe");
        t.setDaemon(true);
        t.start();
    }

    /** 同步算一次并记下来（对话线程上用）。 */
    public NodeStatus refreshNow(java.util.function.Supplier<NodeStatus> supplier) {
        NodeStatus status = supplier.get();
        current = status == null ? NodeStatus.NONE : status;
        lastRefreshMs = System.currentTimeMillis();
        return current;
    }

    /** 退世界时把缓存清掉，免得下一局还显示上一局的人。 */
    public void clearCurrent() {
        current = NodeStatus.NONE;
        lastRefreshMs = 0L;
        invalidateRtt();
    }

    /** 单测替换探测器用。传 null 恢复默认。 */
    public void setHealth(Health health) {
        this.health = health == null ? NodeSelector::probeHealth : health;
    }

    /**
     * 客户端实际调用的入口：自己从配置和客户端节点表取输入。
     *
     * @param localReady 本机引擎是否 ready
     * @param localPort  本机引擎端口
     * @param localKey   本机引擎 key
     * @param selfId     自己的 UUID，用来跳过表里自己那一条（避免绕回 0.0.0.0）
     */
    public NodeStatus pick(boolean localReady, int localPort, String localKey, String expectedModelId,
                           UUID selfId, List<NodeEntry> table, List<ManualNode> manual) {
        // 走 30 秒缓存：HUD 每 2 秒刷一次，实时探测会把对方打爆。
        return pick(localReady, localPort, localKey, expectedModelId, selfId, table, manual, this::cachedRtt);
    }

    public static NodeStatus pick(boolean localReady, int localPort, String localKey, String expectedModelId,
                                  UUID selfId, List<NodeEntry> table, List<ManualNode> manual, Health health) {
        if (localReady) {
            return NodeStatus.local("http://127.0.0.1:" + localPort, localKey);
        }
        Health probe = health == null ? base -> -1L : health;

        NodeEntry bestEntry = null;
        long bestEntryRtt = Long.MAX_VALUE;
        if (table != null && NodeStatus.modelUsable(expectedModelId)) {
            for (NodeEntry entry : table) {
                if (entry == null || !entry.borrowable()) {
                    continue;
                }
                if (selfId != null && selfId.equals(entry.playerId())) {
                    continue;
                }
                if (!NodeStatus.sameModel(expectedModelId, entry.modelId())) {
                    continue;
                }
                long rtt = probe.rttMillis(entry.baseUrl());
                if (rtt < 0) {
                    continue;
                }
                if (rtt < bestEntryRtt) {
                    bestEntryRtt = rtt;
                    bestEntry = entry;
                }
            }
        }
        if (bestEntry != null) {
            return NodeStatus.remote(bestEntry.baseUrl(), bestEntry.apiKey(), bestEntry.playerName());
        }

        ManualNode bestManual = null;
        long bestManualRtt = Long.MAX_VALUE;
        if (manual != null && NodeStatus.modelUsable(expectedModelId)) {
            for (ManualNode node : manual) {
                if (node == null || !NodeStatus.sameModel(expectedModelId, node.modelId())) {
                    continue;
                }
                long rtt = probe.rttMillis(node.baseUrl());
                if (rtt < 0) {
                    continue;
                }
                if (rtt < bestManualRtt) {
                    bestManualRtt = rtt;
                    bestManual = node;
                }
            }
        }
        if (bestManual != null) {
            return NodeStatus.manual(bestManual.baseUrl(), bestManual.apiKey());
        }
        return NodeStatus.NONE;
    }

    /** 排队时长对应的界面文案；{@code null} 表示还不到切换的时候。 */
    public static String queueText(long elapsedMs) {
        if (elapsedMs >= QUEUE_TIMEOUT_MS) {
            return "节点排队超时，换一个节点或稍后再试";
        }
        if (elapsedMs >= QUEUE_HINT_MS) {
            return "节点忙，排队中";
        }
        return null;
    }

    /** 带 30 秒缓存的 rtt 查询，界面刷新时反复调用不会打爆对方。 */
    public long cachedRtt(String baseUrl) {
        if (baseUrl == null) {
            return -1L;
        }
        long now = System.currentTimeMillis();
        synchronized (probes) {
            Probe cached = probes.get(baseUrl);
            if (cached != null && now - cached.at < RTT_TTL_MS) {
                return cached.rtt;
            }
        }
        long rtt = health.rttMillis(baseUrl);
        synchronized (probes) {
            probes.put(baseUrl, new Probe(rtt, now));
            if (probes.size() > 64) {
                probes.entrySet().removeIf(e -> now - e.getValue().at >= RTT_TTL_MS);
            }
        }
        return rtt;
    }

    public void invalidateRtt() {
        synchronized (probes) {
            probes.clear();
        }
    }

    /** 默认探测器：{@code GET <base>/health}，500 ms 超时。 */
    static long probeHealth(String baseUrl) {
        long start = System.nanoTime();
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(PROBE_TIMEOUT_MS))
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/health"))
                    .timeout(Duration.ofMillis(PROBE_TIMEOUT_MS))
                    .GET()
                    .build();
            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() / 100 != 2) {
                return -1L;
            }
            return Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1L;
        } catch (Exception e) {
            return -1L;
        }
    }

    /**
     * 期望的模型标识：模型名怎么落到文件上，统一交给 {@link com.yumo233.yumoai.core.EnginePaths}，
     * 算哈希交给 {@link ModelIdentity}。缺失时返回 unknown（此时只能走本机）。
     *
     * @param modelFile 配置里的模型名 / 路径（规则同 {@code EnginePaths.resolveModel}）
     * @param home      引擎根目录
     * @param cacheFile 模型标识缓存文件
     */
    public static String expectedModelId(String modelFile, java.nio.file.Path home, java.nio.file.Path cacheFile) {
        java.nio.file.Path resolved = com.yumo233.yumoai.core.EnginePaths.resolveModel(home, modelFile);
        String id = ModelIdentity.compute(resolved, cacheFile);
        return id == null ? ModelIdentity.UNKNOWN : id;
    }

    private record Probe(long rtt, long at) {
    }
}