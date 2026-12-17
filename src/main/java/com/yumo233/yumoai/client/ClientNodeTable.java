package com.yumo233.yumoai.client;

import com.yumo233.yumoai.model.ModelIdentity;
import com.yumo233.yumoai.model.NodeEntry;
import com.yumo233.yumoai.model.NodeKey;
import com.yumo233.yumoai.model.NodeStatus;
import com.yumo233.yumoai.model.NodeTable;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.net.protocol.NodeAnnouncePayload;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;

/**
 * 客户端侧的节点表缓存 + 上报。
 *
 * <p>服务端每次广播 {@code NodeTablePayload} 就往这里塞一份；{@link com.yumo233.yumoai.model.NodeSelector} 从
 * {@link NodeTable} 里取表。
 * 上下线、能力变化、收到 {@code NodeQueryPayload} 时都走 {@link #announceNow()} 上报一次。
 */
public final class ClientNodeTable {

    private static final ClientNodeTable INSTANCE = new ClientNodeTable();

    /** 表本体在 core（选点要读它），这里只负责上报与自身条目。 */
    private static NodeTable table() {
        return NodeTable.get();
    }

    private ClientNodeTable() {
    }

    public static ClientNodeTable get() {
        return INSTANCE;
    }

    public List<NodeEntry> entries() {
        return table().entries();
    }

    public boolean isEmpty() {
        return table().isEmpty();
    }

    public long lastUpdateMillis() {
        return table().lastUpdateMillis();
    }

    public void replace(List<NodeEntry> next) {
        table().replace(next);
    }

    public void clear() {
        table().clear();
    }

    /**
     * 把自己的能力上报给服务端。没连服务器、没装服务端模组、配置关掉时不发。
     *
     * <p>必须在客户端线程调用（用到 {@code Minecraft.getInstance()}）。
     */
    public void announceNow() {
        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener connection = mc.getConnection();
        if (connection == null || mc.player == null) {
            return;
        }
        NodeEntry entry = selfEntry();
        try {
            connection.send(new NodeAnnouncePayload(entry));
        } catch (RuntimeException e) {
            // 服务端没注册这个通道（没装模组 / net.enabled=false）时 NeoForge 会抛，
            // 这属于正常退化，客户端照常走本机。
            com.yumo233.yumoai.YumoAiMod.LOGGER.debug("[yumoai-ai] 上报节点失败：{}", e.toString());
        }
    }

    /** 自己当前的能力描述。未在共享时 host/port/key 都空着。 */
    public NodeEntry selfEntry() {
        Minecraft mc = Minecraft.getInstance();
        UUID id = mc.player == null ? new UUID(0L, 0L) : mc.player.getUUID();
        String name = mc.player == null ? "" : mc.player.getGameProfile().getName();
        boolean sharing = YumoAiHardwareConfig.shareEnabled() && YumoAiRuntime.state() == YumoAiRuntime.State.READY;
        String host = sharing ? YumoAiRuntime.shareHost() : "";
        int port = sharing ? YumoAiRuntime.port() : 0;
        String apiKey = sharing ? YumoAiRuntime.nodeKey() : "";
        String modelId = sharing ? YumoAiRuntime.modelIdentity() : ModelIdentity.UNKNOWN;
        if (!NodeStatus.modelUsable(modelId)) {
            sharing = false;
            host = "";
            port = 0;
            apiKey = "";
        }
        int slots = YumoAiHardwareConfig.shareMaxSlots();
        return new NodeEntry(id, name, host, port, apiKey, modelId, slots, sharing);
    }

    /** 本机 key 的打码串，给指令输出用。 */
    public String selfMaskedKey() {
        return NodeKey.mask(YumoAiRuntime.nodeKey());
    }

    /** 表里第一条自己的条目（服务端回显用），没有就 null。 */
    @Nullable
    public NodeEntry selfFromTable() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return null;
        }
        UUID id = mc.player.getUUID();
        for (NodeEntry entry : table().entries()) {
            if (id.equals(entry.playerId())) {
                return entry;
            }
        }
        return null;
    }

    /** 上次上报的内容，用来判断要不要重发（每 tick 都发会很吵）。 */
    private volatile NodeEntry lastAnnounced;

    /**
     * 能力变了才上报（引擎刚 ready / 关了共享 / 换了槽数）。
     *
     * <p>{@link #announceNow()} 是无条件发，只在进服务器和收到 Query 时用；
     * 这个每 tick 调都没关系。</p>
     */
    public void announceIfChanged() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() == null || mc.player == null) {
            lastAnnounced = null;
            return;
        }
        NodeEntry now = selfEntry();
        if (now.equals(lastAnnounced)) {
            return;
        }
        lastAnnounced = now;
        announceNow();
    }

    /** 把上报直接推到服务端连接上（供 packet distributor 之外的路径复用）。 */
    public void sendToServer(NodeEntry entry) {
        PacketDistributor.sendToServer(new NodeAnnouncePayload(entry));
    }
}