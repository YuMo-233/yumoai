package com.yumo233.yumoai.client;

import com.yumo233.yumoai.core.ModelIdentity;
import com.yumo233.yumoai.net.NodeEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 一次「这句话拿谁的算力跑」的答案。
 *
 * @param source           LOCAL / REMOTE / MANUAL / NONE
 * @param baseUrl          形如 {@code http://127.0.0.1:11434}；NONE 时为 null
 * @param apiKey           对应节点的 key；NONE 时为 null
 * @param label            给界面看的「本机 / 玩家X / 手动节点」；NONE 时为 null
 * @param nodeDownReason   节点被判定下线的原因；没有时为 null
 */
public record NodeStatus(Source source, String baseUrl, String apiKey, String label, String nodeDownReason) {

    public enum Source {
        LOCAL("本机"),
        REMOTE("远端玩家"),
        MANUAL("手动节点"),
        NONE("暂无");

        private final String text;

        Source(String text) {
            this.text = text;
        }

        public String text() {
            return text;
        }
    }

    public static final NodeStatus NONE = new NodeStatus(Source.NONE, null, null, null, null);

    public static NodeStatus local(String baseUrl, String apiKey) {
        return new NodeStatus(Source.LOCAL, baseUrl, apiKey, Source.LOCAL.text(), null);
    }

    public static NodeStatus remote(String baseUrl, String apiKey, String playerName) {
        String name = playerName == null || playerName.isBlank() ? "其他玩家" : playerName;
        return new NodeStatus(Source.REMOTE, baseUrl, apiKey, "玩家" + name, null);
    }

    public static NodeStatus manual(String baseUrl, String apiKey) {
        return new NodeStatus(Source.MANUAL, baseUrl, apiKey, Source.MANUAL.text(), null);
    }

    /** 拷一份并带上下线原因（判死表清空后返回一份干净的 NONE）。 */
    public NodeStatus withDownReason(String reason) {
        String why = reason == null || reason.isBlank() ? null : reason.trim();
        return new NodeStatus(source, baseUrl, apiKey, label, why);
    }

    /** 给界面看的下线文案；没有判死原因返回 {@code null}。 */
    public String downText() {
        if (nodeDownReason == null || nodeDownReason.isBlank()) {
            return null;
        }
        return "节点已下线：" + nodeDownReason;
    }

    public boolean available() {
        return source != Source.NONE && baseUrl != null && apiKey != null;
    }

    /** 聊天面板顶部那行字：{@code AI 跑在：本机}。 */
    public String hudText() {
        if (source == Source.NONE) {
            String why = downText();
            return why == null ? "暂无可用算力" : "暂无可用算力（" + why + "）";
        }
        return "AI 跑在：" + label;
    }

    /** 地址打码，只留 host:port，其它一律不进日志。 */
    public String describe() {
        if (source == Source.NONE) {
            return "暂无可用算力";
        }
        String host = baseUrl == null ? "-" : baseUrl.replace("http://", "");
        return label + "（" + host + "）";
    }

    /** 手动节点解析结果。 */
    public record ManualNode(String host, int port, String apiKey, String modelId) {

        /** 解析 {@code host:port|apiKey|modelId}，格式不对返回 null。 */
        public static ManualNode parse(String raw) {
            if (raw == null) {
                return null;
            }
            String text = raw.trim();
            if (text.isEmpty() || text.startsWith("#")) {
                return null;
            }
            // modelId 本身是「文件名|字节数|哈希」，里面就带 |，所以最多切成 3 段。
            String[] parts = text.split("\\|", 3);
            if (parts.length < 3) {
                return null;
            }
            String endpoint = parts[0].trim();
            String apiKey = parts[1].trim();
            String modelId = parts[2].trim();
            int colon = endpoint.lastIndexOf(':');
            if (colon <= 0 || colon == endpoint.length() - 1) {
                return null;
            }
            String host = endpoint.substring(0, colon).trim();
            int port;
            try {
                port = Integer.parseInt(endpoint.substring(colon + 1).trim());
            } catch (NumberFormatException e) {
                return null;
            }
            if (host.isEmpty() || port <= 0 || port > 65535 || apiKey.isEmpty()) {
                return null;
            }
            return new ManualNode(host, port, apiKey, modelId);
        }

        public String baseUrl() {
            return "http://" + host + ":" + port;
        }

        public String endpoint() {
            return host.toLowerCase(Locale.ROOT) + ":" + port;
        }
    }

    /** 批量解析配置里的字符串列表，坏项直接丢。 */
    public static List<ManualNode> parseManualNodes(List<? extends String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<ManualNode> out = new ArrayList<>(raw.size());
        for (String line : raw) {
            ManualNode node = ManualNode.parse(line);
            if (node != null) {
                out.add(node);
            }
        }
        return List.copyOf(out);
    }

    /** 模型标识是否可用于共享/借用。 */
    public static boolean modelUsable(String modelId) {
        return modelId != null && !modelId.isBlank() && !modelId.equals(ModelIdentity.UNKNOWN);
    }

    static boolean sameModel(String expected, String actual) {
        return modelUsable(expected) && expected.trim().equals(actual == null ? null : actual.trim());
    }

    static boolean entryUsable(NodeEntry entry) {
        return entry != null && entry.borrowable();
    }
}