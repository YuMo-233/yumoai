package com.yumo233.yumoai.config;

import com.yumo233.yumoai.server.NodeRegistry;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * 服务端配置 {@code config/yumoai-server.toml}：控制这台服务器参不参与算力共享。
 *
 * <p>只有 {@code net.enabled} 打开时服务端才注册节点表网络通道；{@code net.allowBorrow} 关掉时
 * 只保留「谁在共享」这一事实，不下发别人的 host/port/apiKey。单人游戏永远按默认值走，不受影响。
 */
public final class YumoAiServerConfig {

    /** 配置文件名。 */
    public static final String FILE_NAME = "yumoai-server.toml";

    public static final ModConfigSpec SPEC;

    private static final ModConfigSpec.BooleanValue NET_ENABLED;
    private static final ModConfigSpec.BooleanValue NET_ALLOW_BORROW;
    private static final ModConfigSpec.IntValue NET_TABLE_REFRESH_SECONDS;
    private static final ModConfigSpec.BooleanValue NET_SHARE_VISIBLE_TO_ALL;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.comment(
                "Yumo AI 服务端设置：这台服务器上的玩家能不能互相借算力。",
                "关掉 net.enabled 就完全不注册节点表通道，单人服/不信任的服可以这么用。");
        b.push("net");

        NET_ENABLED = b
                .comment("是否启用节点表（玩家之间互相发现算力）")
                .define("enabled", true);
        NET_ALLOW_BORROW = b
                .comment("是否允许把别人的地址和密钥下发给客户端",
                        "关掉则只告诉客户端「谁在共享」，本机共享照旧。")
                .define("allowBorrow", true);
        NET_TABLE_REFRESH_SECONDS = b
                .comment("节点表广播间隔（秒，1-60）")
                .defineInRange("tableRefreshSeconds", 5, 1, 60);
        NET_SHARE_VISIBLE_TO_ALL = b
                .comment("节点表是否对所有玩家可见",
                        "false 时只下发给 op，普通玩家看不到别人有没有算力。")
                .define("shareVisibleToAll", true);

        b.pop();

        SPEC = b.build();
    }

    private YumoAiServerConfig() {
    }

    public static ModConfigSpec spec() {
        return SPEC;
    }

    private static boolean loaded() {
        return SPEC.isLoaded();
    }

    public static boolean netEnabled() {
        return !loaded() || NET_ENABLED.get();
    }

    public static boolean allowBorrow() {
        return !loaded() || NET_ALLOW_BORROW.get();
    }

    public static int tableRefreshSeconds() {
        return !loaded() ? 5 : Math.max(1, Math.min(60, NET_TABLE_REFRESH_SECONDS.get()));
    }

    public static boolean shareVisibleToAll() {
        return !loaded() || NET_SHARE_VISIBLE_TO_ALL.get();
    }

    /** 把当前配置拍成 {@link NodeRegistry.Policy}，服务端启动时注入一次。 */
    public static NodeRegistry.Policy policy() {
        return new NodeRegistry.Policy() {
            @Override
            public boolean enabled() {
                // 必须写类名前缀：匿名类里的 allowBorrow()/shareVisibleToAll() 会解析到 Policy
                // 自己的同名抽象方法，直接无限递归（实测有玩家进服时 StackOverflowError 把服务端打崩）。
                return YumoAiServerConfig.netEnabled();
            }

            @Override
            public boolean allowBorrow() {
                return YumoAiServerConfig.allowBorrow();
            }

            @Override
            public boolean shareVisibleToAll() {
                return YumoAiServerConfig.shareVisibleToAll();
            }
        };
    }

    public static void save() {
        try {
            SPEC.save();
        } catch (Exception e) {
            com.yumo233.yumoai.YumoAiMod.LOGGER.warn("[yumoai-ai] 保存服务端配置失败：{}", e.toString());
        }
    }
}