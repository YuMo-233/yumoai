package com.yumo233.yumoai.net.protocol;

import com.yumo233.yumoai.model.NodeEntry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * C2S：玩家上报自己的节点能力。上线、能力变化、被 {@link NodeQueryPayload} 询问时各发一次。
 *
 * <p>payload 里的 {@code playerId} 一律不信任，服务端会用连接上下文里的 UUID 覆盖。
 */
public record NodeAnnouncePayload(NodeEntry entry) implements CustomPacketPayload {

    public static final Type<NodeAnnouncePayload> TYPE =
            PayloadSupport.type("node_announce");

    public static final StreamCodec<RegistryFriendlyByteBuf, NodeAnnouncePayload> CODEC =
            PayloadSupport.bytes(
                    p -> NodePayloads.encodeEntry(p.entry()),
                    raw -> new NodeAnnouncePayload(NodePayloads.decodeEntry(raw)));

    public NodeAnnouncePayload {
        entry = entry == null
                ? new NodeEntry(null, "", "", 0, "", "", 0, false)
                : entry;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}