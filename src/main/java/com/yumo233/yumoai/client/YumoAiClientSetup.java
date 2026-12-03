package com.yumo233.yumoai.client;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.command.YumoAiCommands;
import com.yumo233.yumoai.command.YumoAiKeys;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.ui.YumoAiConfigScreen;
import com.yumo233.yumoai.ui.YumoAiUi;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;

/**
 * 客户端初始化。只在 {@code Dist.CLIENT} 下被 {@link YumoAiMod} 调用。
 *
 * <p>这里只做「挂东西」：注册配置、注册设置页、挂事件监听、注册退出钩子。
 * 真正的逻辑在 {@link YumoAiUi}（界面）、{@link YumoAiRuntime}（引擎）、
 * {@code core.YumoAiClient}（请求）里。</p>
 *
 * <p>事件挂在哪条总线上：</p>
 * <ul>
 *   <li>mod 事件总线（{@code modEventBus}）：{@code RegisterKeyMappingsEvent} 这类加载期事件。</li>
 *   <li>游戏事件总线（{@link NeoForge#EVENT_BUS}）：tick、进出世界、客户端指令注册。</li>
 * </ul>
 */
public final class YumoAiClientSetup {

    private static boolean registered;

    private YumoAiClientSetup() {
    }

    public static void init(IEventBus modEventBus, ModContainer container) {
        if (registered) {
            return;
        }
        registered = true;

        // ---- 配置：config/yumoai-client.toml ----
        container.registerConfig(ModConfig.Type.CLIENT, YumoAiConfig.spec(), YumoAiConfig.FILE_NAME);

        // ---- 模组列表里那个 Config 按钮：直接开我们自己的 AUI 设置页 ----
        container.registerExtensionPoint(IConfigScreenFactory.class,
                (IConfigScreenFactory) (modContainer, modListScreen) -> new YumoAiConfigScreen(modListScreen));

        // ---- 按键（加载期，必须挂 mod 总线）----
        modEventBus.addListener(YumoAiClientSetup::onRegisterKeys);

        // ---- 运行期事件（游戏总线）----
        NeoForge.EVENT_BUS.addListener(YumoAiClientSetup::onClientTick);
        NeoForge.EVENT_BUS.addListener(YumoAiClientSetup::onLoggingIn);
        NeoForge.EVENT_BUS.addListener(YumoAiClientSetup::onLoggingOut);
        NeoForge.EVENT_BUS.addListener(YumoAiCommands::register);

        // ---- 退出游戏时把 llama-server 收掉 ----
        // NeoForge 21.1 没有可靠的「游戏退出」事件能覆盖崩溃/强退，
        // JVM 关闭钩子是唯一稳妥的地方；不这么做就会留下孤儿进程占着显存。
        Runtime.getRuntime().addShutdownHook(new Thread(YumoAiRuntime::shutdown, "yumoai-engine-exit"));

        YumoAiMod.LOGGER.info("[yumoai] 客户端初始化完成。");
    }

    private static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(YumoAiKeys.OPEN_CHAT);
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        YumoAiKeys.handleTick();
        YumoAiUi.onClientTick(event);
    }

    private static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        YumoAiUi.onLoggingIn(event);
    }

    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        YumoAiUi.onLoggingOut(event);
    }
}