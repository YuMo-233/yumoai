package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.client.NodeSelector;
import com.yumo233.yumoai.client.NodeStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * N14（Item #66）：超时档没有被动过——本机 30 秒，借来的节点走 60 秒排队上限。
 *
 * <p>纯常量/纯函数断言，不建客户端、不发请求、不碰真网络。</p>
 */
class NodeTimeoutTierTest {

    private static final String KEY = "testkey";

    @Test
    @DisplayName("N14：本机仍是 30 秒档，没有被首字超时改动")
    void localKeepsThirtySeconds() {
        NodeStatus local = NodeStatus.local("http://127.0.0.1:11434", KEY);
        assertEquals(30, YumoAiClient.timeoutSeconds(local));
    }

    @Test
    @DisplayName("N14：借来的节点（远端 / 手动）仍是 60 秒排队上限")
    void borrowedKeepsQueueDeadline() {
        NodeStatus remote = NodeStatus.remote("http://10.0.0.2:11434", KEY, "Bob");
        NodeStatus manual = NodeStatus.manual("http://127.0.0.1:11437", KEY);
        assertEquals(60, YumoAiClient.timeoutSeconds(remote));
        assertEquals(60, YumoAiClient.timeoutSeconds(manual));
    }

    @Test
    @DisplayName("N14：两档确实不同，而且都是整秒")
    void tiersAreDistinct() {
        int local = YumoAiClient.timeoutSeconds(NodeStatus.local("http://127.0.0.1:11434", KEY));
        int remote = YumoAiClient.timeoutSeconds(NodeStatus.remote("http://10.0.0.2:11434", KEY, "Bob"));
        assertNotEquals(local, remote);
        assertEquals(30_000L, local * 1000L);
        assertEquals(NodeSelector.QUEUE_DEADLINE_MS, remote * 1000L,
                "远端档必须跟 QUEUE_DEADLINE_MS 对齐，不许各写一个数");
    }

    @Test
    @DisplayName("N14：首字超时比排队上限小得多，才能几秒内换节点而不是干等")
    void firstByteTimeoutIsMuchShorter() {
        assertEquals(6_000L, NodeSelector.NODE_DEAD_MS);
        assertTrue(NodeSelector.NODE_DEAD_MS < NodeSelector.QUEUE_DEADLINE_MS / 4,
                "首字超时必须在 15 秒以内，否则「几秒内换节点」不成立");
    }
}
