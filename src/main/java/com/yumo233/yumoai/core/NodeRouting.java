package com.yumo233.yumoai.core;

import java.util.List;

import com.anthropic.models.messages.MessageCountTokensParams;
import com.anthropic.models.messages.MessageParam;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;
import com.yumo233.yumoai.model.NodeTable;

/** 从节点状态里选出可用节点（本地/借用）。 */
final class NodeRouting {

    private NodeRouting() {
    }

    /** 本机 key 的引用；{@link #resolveNode()} 会跳过表里自己那条。 */
    private static java.util.UUID selfId() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        return mc == null || mc.player == null ? null : mc.player.getUUID();
    }

    /** 手动节点列表（配置里那几行）。 */
    static List<NodeStatus.ManualNode> manualNodes() {
        return NodeStatus.parseManualNodes(YumoAiConfig.shareManualNodes());
    }

    /** 从本机引擎状态和客户端节点表里选一个能跑的算力；{@link NodeStatus#NONE} 表示没有。 */
    static NodeStatus resolveNode() {
        return NodeSelector.get().pick(YumoAiRuntime.state() == YumoAiRuntime.State.READY,
                YumoAiRuntime.port(), YumoAiRuntime.nodeKey(), YumoAiRuntime.modelIdentity(),
                selfId(), NodeTable.get().entries(), manualNodes());
    }

    /** 直接跳过本机引擎，去借别人的（本机引擎没开或已被关掉时用）。 */
    static NodeStatus resolveBorrow() {
        return NodeSelector.get().pick(false, YumoAiRuntime.port(), YumoAiRuntime.nodeKey(),
                YumoAiRuntime.modelIdentity(), selfId(), NodeTable.get().entries(), manualNodes());
    }

    /**
     * 服务端数 token；引擎不支持时抛异常，由调用方退回字符估算。
     *
     * <p>必须带上节点：借来的算力在别人的机器上，问本机是问不到的。</p>
     */
    static long countTokens(NodeStatus node, List<MessageParam> messages) throws Exception {
        if (node == null || !node.available()) {
            throw new IllegalStateException("没有可用节点");
        }
        MessageCountTokensParams params = MessageCountTokensParams.builder()
                .model(YumoAiRuntime.modelAlias())
                .messages(messages)
                .build();
        return AnthropicTransport.client(node.baseUrl(), node.apiKey(), 10)
                .messages().countTokens(params).inputTokens();
    }
}
