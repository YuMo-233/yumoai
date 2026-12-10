package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.client.NodeSelector;
import com.yumo233.yumoai.client.NodeStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 超时档：本机只留 30 分钟兜底（判死交给首字看门狗），借来的节点走 60 秒排队上限。
 *
 * <p>纯常量/纯函数断言，不建客户端、不发请求、不碰真网络。</p>
 */
class NodeTimeoutTierTest {

    private static final String KEY = "testkey";

    @Test
    @DisplayName("本机不再有 30 秒总期限，改成足够大的兜底")
    void localHasLargeFallbackOnly() {
        NodeStatus local = NodeStatus.local("http://127.0.0.1:11434", KEY);
        assertEquals(30 * 60, YumoAiClient.timeoutSeconds(local));
        assertEquals(YumoAiClient.LOCAL_STREAM_FALLBACK_SECONDS, YumoAiClient.timeoutSeconds(local));
        assertTrue(YumoAiClient.timeoutSeconds(local) * 1000L >= 30 * 60_000L,
                "本机兜底必须远大于一次慢生成的时长，否则慢节点会被总期限拦腰砍断");
    }

    @Test
    @DisplayName("借来的节点（远端 / 手动）仍是 60 秒排队上限")
    void borrowedKeepsQueueDeadline() {
        NodeStatus remote = NodeStatus.remote("http://10.0.0.2:11434", KEY, "Bob");
        NodeStatus manual = NodeStatus.manual("http://127.0.0.1:11437", KEY);
        assertEquals(60, YumoAiClient.timeoutSeconds(remote));
        assertEquals(60, YumoAiClient.timeoutSeconds(manual));
    }

    @Test
    @DisplayName("两档确实不同，而且都是整秒")
    void tiersAreDistinct() {
        int local = YumoAiClient.timeoutSeconds(NodeStatus.local("http://127.0.0.1:11434", KEY));
        int remote = YumoAiClient.timeoutSeconds(NodeStatus.remote("http://10.0.0.2:11434", KEY, "Bob"));
        assertNotEquals(local, remote);
        assertEquals(NodeSelector.QUEUE_DEADLINE_MS, remote * 1000L,
                "远端档必须跟 QUEUE_DEADLINE_MS 对齐，不许各写一个数");
        assertTrue(local > remote, "本机的兜底要比远端排队上限宽松得多");
    }

    @Test
    @DisplayName("首字超时比排队上限小得多，才能几秒内换节点而不是干等")
    void firstByteTimeoutIsMuchShorter() {
        assertEquals(6_000L, NodeSelector.NODE_DEAD_MS);
        assertTrue(NodeSelector.NODE_DEAD_MS < NodeSelector.QUEUE_DEADLINE_MS / 4,
                "首字超时必须在 15 秒以内，否则「几秒内换节点」不成立");
    }
}
