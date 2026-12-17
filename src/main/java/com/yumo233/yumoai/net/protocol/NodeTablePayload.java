package com.yumo233.yumoai.net.protocol;

import com.yumo233.yumoai.model.NodeEntry;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** S2C：服务端下发的节点表快照。表变化或每 {@code net.tableRefreshSeconds} 秒广播一次。 */
public record NodeTablePayload(List<NodeEntry> entries) implements CustomPacketPayload {

    public static final Type<NodeTablePayload> TYPE =
            PayloadSupport.type("node_table");

    public static final StreamCodec<RegistryFriendlyByteBuf, NodeTablePayload> CODEC =
            PayloadSupport.bytes(
                    p -> NodePayloads.encodeTable(p.entries()),
                    raw -> new NodeTablePayload(NodePayloads.decodeTable(raw)));

    public NodeTablePayload {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}