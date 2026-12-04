package com.yumo233.yumoai.net;

import java.util.Locale;
import java.util.UUID;

/**
 * 一个共享节点的完整描述。
 *
 * <p>玩家自己的 UUID 由服务端从连接上下文取，客户端上报的那份不可信。{@code apiKey} 只允许出现在
 * 服务端下发通道里，打印时 {@link #toString()} 一律打码。
 */
public record NodeEntry(UUID playerId, String playerName, String host, int port,
                        String apiKey, String modelId, int slots, boolean sharing) {

    public NodeEntry {
        playerId = playerId == null ? new UUID(0L, 0L) : playerId;
        playerName = playerName == null ? "" : playerName;
        host = host == null ? "" : host;
        apiKey = apiKey == null ? "" : apiKey;
        modelId = modelId == null ? "" : modelId;
        port = Math.max(0, Math.min(65535, port));
        slots = Math.max(0, Math.min(64, slots));
    }

    /** 能否被别的玩家借：在共享、地址齐全、模型标识有效。 */
    public boolean borrowable() {
        return sharing && port > 0 && !host.isBlank() && !apiKey.isBlank() && modelIdValid() && slots > 0;
    }

    public boolean modelIdValid() {
        return !modelId.isBlank() && !modelId.equals(com.yumo233.yumoai.core.ModelIdentity.UNKNOWN);
    }

    /** 这个节点能拿来连的 base url。 */
    public String baseUrl() {
        return "http://" + host + ":" + port;
    }

    /** 密钥只露前 4 位，用于日志与指令输出。 */
    public String maskedApiKey() {
        if (apiKey.isEmpty()) {
            return "****";
        }
        String head = apiKey.length() <= 4 ? apiKey : apiKey.substring(0, 4);
        return head + "****";
    }

    /** 把 host/port/apiKey 抹掉，只留「这个人在共享」这一事实。 */
    public NodeEntry withoutEndpoint() {
        return new NodeEntry(playerId, playerName, "", 0, "", modelId, slots, sharing);
    }

    @Override
    public String toString() {
        return "NodeEntry[" + playerName + " " + playerId.toString().substring(0, 8).toLowerCase(Locale.ROOT)
                + " " + (host.isEmpty() ? "-" : host + ":" + port)
                + " key=" + maskedApiKey()
                + " model=" + modelId
                + " slots=" + slots
                + " sharing=" + sharing + "]";
    }
}