package com.yumo233.yumoai.net.protocol;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * S2C：让客户端重新上报一次（服务端后启动、客户端先连上时会漏掉首轮广播）。
 *
 * <p>没有字段，但仍然走一个显式的空 codec，方便将来加参数时不用换类型。
 */
public record NodeQueryPayload() implements CustomPacketPayload {

    public static final Type<NodeQueryPayload> TYPE =
            PayloadSupport.type("node_query");

    public static final StreamCodec<ByteBuf, NodeQueryPayload> CODEC =
            StreamCodec.unit(new NodeQueryPayload());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}