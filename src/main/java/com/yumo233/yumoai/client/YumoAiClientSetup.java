package com.yumo233.yumoai.client;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.memory.ChatMemory;
import com.yumo233.yumoai.client.photo.PhotoModeClient;
import com.yumo233.yumoai.client.voice.VoiceController;
import com.yumo233.yumoai.command.YumoAiCommands;
import com.yumo233.yumoai.command.YumoAiKeys;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.core.HardwarePreset;
import com.yumo233.yumoai.core.HardwareProbe;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.YumoAiTools;
import com.yumo233.yumoai.ui.YumoAiConfigScreen;
import com.yumo233.yumoai.ui.YumoAiUi;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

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

        // ---- 配置：config/yumoai-client.toml（玩家设置）----
        container.registerConfig(ModConfig.Type.CLIENT, YumoAiConfig.spec(), YumoAiConfig.FILE_NAME);
        // ---- 配置：config/yumoai-hardware.toml（本机硬件判定，整合包分发时删掉即可）----
        // 注册前先确认这个文件「读得到」或「建得出」：NeoForge 的 ConfigTracker 在加载期
        // 遇到不可读/建不出的文件会直接抛 RuntimeException，那一步在 mod 代码之前，兜不住。
        // 实在读不了就干脆不注册，全部按默认值跑（probed=false，不影响游戏启动）。
        if (hardwareConfigAvailable()) {
            container.registerConfig(ModConfig.Type.CLIENT, YumoAiHardwareConfig.SPEC, YumoAiHardwareConfig.FILE_NAME);
        } else {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 硬件判定配置不可读或配置目录不可写，本次按默认值运行：{}",
                    FMLPaths.CONFIGDIR.get().resolve(YumoAiHardwareConfig.FILE_NAME));
        }

        // ---- 模组列表里那个 Config 按钮：直接开我们自己的 AUI 设置页 ----
        container.registerExtensionPoint(IConfigScreenFactory.class,
                (IConfigScreenFactory) (modContainer, modListScreen) -> new YumoAiConfigScreen(modListScreen));

        // ---- 按键（加载期，必须挂 mod 总线）----
        modEventBus.addListener(YumoAiClientSetup::onRegisterKeys);

        // ---- 配置刚加载完、引擎还没被用到之前，按硬件把默认值定下来 ----
        modEventBus.addListener(YumoAiClientSetup::onConfigLoading);

        // ---- 运行期事件（游戏总线）----
        NeoForge.EVENT_BUS.addListener(YumoAiClientSetup::onClientTick);
        NeoForge.EVENT_BUS.addListener(YumoAiClientSetup::onLoggingIn);
        NeoForge.EVENT_BUS.addListener(YumoAiClientSetup::onLoggingOut);
        NeoForge.EVENT_BUS.addListener(YumoAiCommands::register);

        // ---- 拍照模式（yumoai 自带的默认能力，任何装了本模组的玩法模组都能用）----
        // 界面上的「拍照」按钮 → 关面板 → 取景框 → 左键拍 → 回面板 → 发图，
        // 全部在 PhotoModeClient 里，玩法模组不用自己写界面。
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST,
                (InputEvent.MouseButton.Pre event) -> {
                    if (event.getAction() == org.lwjgl.glfw.GLFW.GLFW_PRESS) YumoAiUi.beforePointerDown();
                    PhotoModeClient.onMouseButton(event);
                });
        NeoForge.EVENT_BUS.addListener((InputEvent.Key event) -> PhotoModeClient.onKeyInput(event));
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST,
                (ScreenEvent.Opening event) -> PhotoModeClient.onScreenOpening(event));
        NeoForge.EVENT_BUS.addListener((RenderGuiLayerEvent.Post event) -> PhotoModeClient.onGuiLayer(event));
        NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Post event) -> PhotoModeClient.onRenderFrame(event));

        // ---- 退出游戏时把 llama-server 收掉 ----
        // NeoForge 21.1 没有可靠的「游戏退出」事件能覆盖崩溃/强退，
        // JVM 关闭钩子是唯一稳妥的地方；不这么做就会留下孤儿进程占着显存。
        Runtime.getRuntime().addShutdownHook(new Thread(YumoAiRuntime::shutdown, "yumoai-engine-exit"));

        // ---- 如果装了「脚手架」，把界面输入接过去（没装就什么都不做）----
        // 单独包一层：桥接自己catch了所有异常，这里再兜一次，
        // 保证哪怕桥接类哪天写坏了，也只是少个功能，不会让客户端起不来。
        try {
            ScaffoldInputBridge.arm();
        } catch (Throwable t) {
            YumoAiMod.LOGGER.warn("[yumoai] 合成输入桥接挂接失败，忽略：{}", t.toString());
        }

        // ---- 计划卡片：玩法模组交出来的计划，默认界面负责显示成卡片 ----
        // 只挂「显示」这一路，玩家自己的 setPlanListener 不受影响；没人挂 ApiPlanListener 时
        // submit_plan 根本不会出现在工具列表里，这里也就永远不会被调到。
        YumoAiTools.setPlanCardListener(YumoAiUi::showPlan);

        // ---- 工具调用记录：聊天区里每调一次工具留一行 ----
        // 走「内置观察者」这一路，不占玩家/下游模组挂的 setToolObserver：
        // worldbox 那边自己挂了一个（只写日志），记录不能因为别人也挂了就消失。
        YumoAiTools.setBuiltinObserver(YumoAiUi.toolRecordObserver());

        YumoAiMod.LOGGER.info("[yumoai] 客户端初始化完成。");
    }

    private static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(YumoAiKeys.OPEN_CHAT);
    }

    /**
     * 硬件判定配置文件能否交给 NeoForge 的配置加载器。
     *
     * <p>文件存在时只要求「读得到」；文件不存在时要求配置目录「建得出、写得了」。
     * 任何一项不满足就返回 false，调用方跳过注册、全部按默认值跑，避免 FML 在
     * 加载阶段抛 {@code RuntimeException} 把客户端带崩。</p>
     */
    private static boolean hardwareConfigAvailable() {
        try {
            Path dir = FMLPaths.CONFIGDIR.get();
            Path file = dir.resolve(YumoAiHardwareConfig.FILE_NAME);
            if (Files.exists(file)) {
                try (var ignored = Files.newInputStream(file)) {
                    return true;
                }
            }
            Files.createDirectories(dir);
            return Files.isWritable(dir);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void onConfigLoading(ModConfigEvent event) {
        if (event.getConfig().getType() != ModConfig.Type.CLIENT) {
            return;
        }
        if (!YumoAiHardwareConfig.SPEC.equals(event.getConfig().getSpec())) {
            return;
        }
        applyHardwarePresetOnce();
    }

    /**
     * 首次启动时按本机硬件定一档默认值，写进配置后就不再动。
     *
     * <p>只有 {@code probed == false} 才写：写进去的 {@code engineAutoStart}、
     * {@code shareEnabled}、{@code shareMaxSlots} 之后就是玩家的值了，手改过重启不会被覆盖。
     * 探测本身任何异常都吞掉——配置留着默认值照样能跑。</p>
     */
    static void applyHardwarePresetOnce() {
        try {
            if (YumoAiHardwareConfig.probed()) {
                return;
            }
            HardwareProbe.ProbeResult result = HardwareProbe.probe();
            HardwarePreset.Preset preset = HardwarePreset.decide(result);
            YumoAiMod.LOGGER.info(
                    "[yumoai-ai] 首次硬件探测：{}，显存 {} MB（空闲 {} MB），内存 {} MB，逻辑核 {}，来源 {}"
                            + " → 自动启动={}，共享={}，并发槽={}",
                    result.deviceName().isEmpty() ? "没认出显卡" : result.deviceName(),
                    result.vramTotalMb(), result.vramFreeMb(), result.ramTotalMb(), result.logicalCores(),
                    result.source(), preset.engineAutoStart(), preset.shareEnabled(), preset.shareSlots());
            YumoAiHardwareConfig.applyPreset(result.vramTotalMb(), result.source(),
                    preset.engineAutoStart(), preset.shareEnabled(), preset.shareSlots());
        } catch (Throwable t) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 硬件探测出错，跳过自动预设：{}", t.toString());
        }
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        YumoAiKeys.handleTick();
        YumoAiUi.onClientTick(event);
        ScaffoldInputBridge.tick();
        PhotoModeClient.onClientTick(event);
    }

    private static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        var local = mc.getSingleplayerServer();
        var remote = mc.getCurrentServer();
        String endpoint = local != null
                ? local.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toAbsolutePath().normalize().toString()
                : remote != null ? remote.ip : event.getConnection().getRemoteAddress().toString();
        ChatMemory.connect(FMLPaths.GAMEDIR.get().resolve("yumoai/memory"),
                event.getPlayer().getUUID().toString(), endpoint);
        ChatMemory.switchWorld("default");
        YumoAiUi.onLoggingIn(event);
    }

    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        VoiceController.cancel();
        // 取景状态挂在客户端上，换世界必须清干净：否则 HUD 会一直保持被藏起来的样子
        PhotoModeClient.reset();
        ChatMemory.disconnect();
        YumoAiUi.onLoggingOut(event);
    }
}
