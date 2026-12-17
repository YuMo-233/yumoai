package com.yumo233.yumoai.net;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.client.ClientNodeTable;
import com.yumo233.yumoai.net.protocol.NodeAnnouncePayload;
import com.yumo233.yumoai.net.protocol.NodeQueryPayload;
import com.yumo233.yumoai.net.protocol.NodeTablePayload;
import com.yumo233.yumoai.net.protocol.Protocol;
import com.yumo233.yumoai.server.NodeRegistry;
import com.yumo233.yumoai.server.YumoAiServerEvents;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 节点表的网络层。
 *
 * <p>协议版本从 1 提到 2（v1 只有一个占位的握手字符串，从没真正下发过东西）。版本不一致时 NeoForge
 * 直接把两侧连接拒掉，所以字段布局一改就要 +1。
 */
@EventBusSubscriber(modid = YumoAiMod.MODID)
public final class YumoAiNetwork {

    /** 指向 {@link Protocol#NAMESPACE} 的别名，保 net 包内旧调用点不破。 */
    public static final String NAMESPACE = Protocol.NAMESPACE;

    /** 指向 {@link Protocol#VERSION} 的别名。 */
    public static final int VERSION = Protocol.VERSION;

    private YumoAiNetwork() {
    }

    @SubscribeEvent
    public static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(String.valueOf(VERSION))
                .optional();

        registrar.playToServer(NodeAnnouncePayload.TYPE, NodeAnnouncePayload.CODEC,
                YumoAiNetwork::handleAnnounce);
        registrar.playToClient(NodeTablePayload.TYPE, NodeTablePayload.CODEC,
                YumoAiNetwork::handleTable);
        registrar.playToClient(NodeQueryPayload.TYPE, NodeQueryPayload.CODEC,
                YumoAiNetwork::handleQuery);
    }

    private static void handleAnnounce(NodeAnnouncePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            // 集成服务器（单人/局域网）里 dist 仍是 CLIENT，但 player() 已经能拿到 ServerPlayer，
            // 所以这里不按 dist 拦，改为按「能不能拿到 ServerPlayer」判断。
            if (!(context.player() instanceof net.minecraft.server.level.ServerPlayer player)) {
                return;
            }
            if (NodeRegistry.get().announce(player.getUUID(), player.getGameProfile().getName(), payload.entry())) {
                YumoAiServerEvents.logAnnounce(player, payload.entry());
            }
        });
    }

    private static void handleTable(NodeTablePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            ClientNodeTable.get().replace(payload.entries());
        });
    }

    private static void handleQuery(NodeQueryPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (FMLEnvironment.dist != Dist.CLIENT) {
                return;
            }
            ClientNodeTable.get().announceNow();
        });
    }
}