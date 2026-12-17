package com.yumo233.yumoai.net.protocol;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 四个 payload 共用的样板：类型常量 + 把字节数组塞进 buf 的 codec。
 *
 * <p>网络协议版本号 {@link YumoAiNetwork#VERSION} 不匹配时 NeoForge 会直接拒绝握手，所以字段布局
 * 一旦变化必须同时把版本号 +1。
 */
final class PayloadSupport {

    private PayloadSupport() {
    }

    static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(Protocol.NAMESPACE, path);
    }

    /**
     * 类型常量。
     *
     * <p>不能用 {@code CustomPacketPayload.createType("yumoai:xxx")} —— 它内部走
     * {@code ResourceLocation.withDefaultNamespace}，会把整串当成 path 再补上 {@code minecraft:} 前缀，
     * 变成 {@code minecraft:yumoai:node_announce} 然后因为冒号非法直接抛
     * {@code ResourceLocationException}。这里自己构造，命名空间才是真的 {@code yumoai}。</p>
     */
    static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> type(String path) {
        return new CustomPacketPayload.Type<>(id(path));
    }

    /** 包一层「bytes in / bytes out」的 codec。 */
    static <T extends CustomPacketPayload> StreamCodec<RegistryFriendlyByteBuf, T> bytes(
            java.util.function.Function<T, byte[]> encoder,
            java.util.function.Function<byte[], T> decoder) {
        return StreamCodec.of(
                (buf, value) -> buf.writeByteArray(encoder.apply(value)),
                buf -> decoder.apply(buf.readByteArray(NodePayloads.MAX_BYTES)));
    }
}