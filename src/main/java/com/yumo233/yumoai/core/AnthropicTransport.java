package com.yumo233.yumoai.core;

import java.time.Duration;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;

/** 管理 Anthropic SDK 客户端实例与其失效重建、超时。 */
final class AnthropicTransport {

    private static final Object CLIENT_LOCK = new Object();
    private static volatile AnthropicClient client;
    private static volatile String clientKey;
    private static volatile String clientBase;

    private AnthropicTransport() {
    }

    /**
     * 按（baseUrl, apiKey, 超时档）缓存底层客户端。节点会在这两句话之间掉线，
     * 所以每次请求前都重新算一遍 key，key 变了就重建。
     */
    static AnthropicClient client(String baseUrl, String apiKey, int timeoutSeconds) {
        String key = timeoutSeconds + "|" + baseUrl + "|" + apiKey;
        AnthropicClient c = client;
        if (c != null && key.equals(clientKey)) {
            return c;
        }
        synchronized (CLIENT_LOCK) {
            if (client == null || !key.equals(clientKey)) {
                client = AnthropicOkHttpClient.builder()
                        .baseUrl(baseUrl)
                        .apiKey(apiKey)
                        .timeout(Duration.ofSeconds(timeoutSeconds))
                        // SDK 默认失败重试 2 次：节点排队超时时会连着等 3 轮，
                        // 60 秒的档位实测拖到 180 秒才报错，玩家以为卡死了。
                        .maxRetries(0)
                        .build();
                clientBase = baseUrl;
                clientKey = key;
                YumoAiMod.LOGGER.info("[yumoai-ai] 建立客户端，baseUrl={}（超时 {} 秒）", baseUrl, timeoutSeconds);
            }
            return client;
        }
    }

    /** 配置变了（换端口 / 换节点）要把缓存的客户端丢掉。 */
    static void invalidateClient() {
        synchronized (CLIENT_LOCK) {
            client = null;
            clientKey = null;
            clientBase = null;
        }
    }

    /**
     * 超时档：本机只留 30 分钟的兜底（判死靠首字看门狗），远端按工单 60 秒（槽满排队的上限）。
     *
     * <p>这个值同时被 SDK 映射成 OkHttp 的 callTimeout / readTimeout，所以对本机来说
     * 它<b>不能</b>是「整轮请求的总期限」那样的量级——一次慢而正常的生成会被直接掐断。</p>
     */
    static int timeoutSeconds(NodeStatus node) {
        return node.source() == NodeStatus.Source.LOCAL
                ? YumoAiClient.LOCAL_STREAM_FALLBACK_SECONDS
                : (int) (NodeSelector.QUEUE_TIMEOUT_MS / 1000L);
    }
}
