package com.yumo233.yumoai.server;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiServerConfig;
import com.yumo233.yumoai.core.NodeEntry;
import com.yumo233.yumoai.net.NodeQueryPayload;
import com.yumo233.yumoai.net.NodeTablePayload;
import com.yumo233.yumoai.net.YumoAiNetwork;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 服务端协调器的接线：把玩家上下线、每 tick 的广播节奏接到 {@link NodeRegistry} 上。
 *
 * <p>所有操作都在服务端主线程（这些事件本来就在主线程触发），所以不加额外锁。下发前按
 * {@link YumoAiServerConfig} 拍一次策略，客户端自己的 {@code net.enabled} 关掉时整条链路直接不注册。
 */
@EventBusSubscriber(modid = YumoAiMod.MODID)
public final class YumoAiServerEvents {

    /** 距离上次广播多少 tick 再刷一次（20 tick = 1 秒，配置以秒计）。 */
    private static int tickCounter;

    /** 表变过就立刻广播一次，别等下一个刷新点。 */
    private static boolean dirty;

    private YumoAiServerEvents() {
    }

    public static void init() {
        NodeRegistry.get().setPolicy(YumoAiServerConfig.policy());
        NodeRegistry.get().setChangeListener(() -> dirty = true);
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        NodeRegistry.get().clear();
        NodeRegistry.get().setPolicy(YumoAiServerConfig.policy());
        tickCounter = 0;
        dirty = false;
        if (!YumoAiServerConfig.netEnabled()) {
            YumoAiMod.LOGGER.info("[yumoai-ai] 服务端节点表已关闭（net.enabled=false）");
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        NodeRegistry.get().clear();
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (!YumoAiServerConfig.netEnabled()) {
            return;
        }
        // 客户端先连上、服务端后启动时会漏掉首轮广播，这里主动问一次。
        PacketDistributor.sendToPlayer(player, new NodeQueryPayload());
        broadcast(event.getEntity().getServer());
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!YumoAiServerConfig.netEnabled()) {
            return;
        }
        if (NodeRegistry.get().remove(event.getEntity().getUUID())) {
            YumoAiMod.LOGGER.info("[yumoai-ai] 节点下线：{}", event.getEntity().getUUID());
        }
        broadcast(event.getEntity().getServer());
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!YumoAiServerConfig.netEnabled()) {
            return;
        }
        MinecraftServer server = event.getServer();
        int period = YumoAiServerConfig.tableRefreshSeconds() * 20;
        tickCounter++;
        if (dirty || tickCounter >= period) {
            tickCounter = 0;
            dirty = false;
            broadcast(server);
        }
    }

    /** 把当前表按每个人的可见性分别下发。 */
    public static void broadcast(MinecraftServer server) {
        if (server == null || !YumoAiServerConfig.netEnabled()) {
            return;
        }
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) {
            return;
        }
        for (ServerPlayer player : players) {
            List<NodeEntry> view = NodeRegistry.get().snapshotFor(player.getUUID(), isOp(player));
            PacketDistributor.sendToPlayer(player, new NodeTablePayload(view));
        }
    }

    /** 收到 C2S 上报后打到日志（不含明文密钥）。 */
    public static void logAnnounce(ServerPlayer player, NodeEntry entry) {
        YumoAiMod.LOGGER.info("[yumoai-ai] NodeAnnounce：玩家={} 共享={} 地址={}:{} 槽={} 模型={} key={}",
                player.getGameProfile().getName(),
                entry.sharing(),
                entry.host().isEmpty() ? "-" : entry.host(),
                entry.port(),
                entry.slots(),
                entry.modelId(),
                entry.maskedApiKey());
    }

    private static boolean isOp(ServerPlayer player) {
        return player.hasPermissions(2);
    }

    /** 给 /yumoai node 用的服务端快照（客户端在集成服务器里也能走这条路）。 */
    public static List<NodeEntry> localSnapshot(java.util.UUID requesterId, boolean op) {
        return new ArrayList<>(NodeRegistry.get().snapshotFor(requesterId, op));
    }

    /** 协议 id，日志里用。 */
    public static String protocolId() {
        return YumoAiNetwork.NAMESPACE + "@" + YumoAiNetwork.VERSION;
    }
}