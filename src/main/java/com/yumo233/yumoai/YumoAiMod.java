package com.yumo233.yumoai;

import com.yumo233.yumoai.client.YumoAiClientSetup;
import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

/**
 * yumoai —— 可复用的 AI 对话核心模组。
 *
 * <h2>这个模组对外是什么</h2>
 * 别的模组只要加一条依赖，就能：
 * <ul>
 *   <li>{@link YumoAi#isReady()} 看引擎是否就绪；</li>
 *   <li>{@link YumoAi#chat(String, ChatCallbacks)} 发一句话收流式回复，回调全在客户端线程；</li>
 *   <li>{@link YumoAi#setSystemPrompt(String)} / {@link YumoAi#setContextProvider(ContextProvider)} 定人设和喂上下文；</li>
 *   <li>不想要自带界面的模组完全不用调 UI 相关方法，只用数据。</li>
 * </ul>
 *
 * <h2>客户端和服务端各加载什么</h2>
 * <p>引擎是本地子进程、界面用 ApricityUI、请求走 Anthropic SDK —— 这些全是客户端的，
 * 只在 {@link Dist#CLIENT} 下才会去 {@link YumoAiClientSetup#init}。</p>
 *
 * <p>服务端只加载一个<b>协调器</b>：节点表（谁在共享、地址、槽位）和它的网络包。
 * 它不启动引擎、没有界面、也不读客户端配置。所以服务端可以放心装这个模组 ——
 * 装了只是多一张节点表，不装的话客户端会自动退化成「只用自己的本机引擎」。</p>
 *
 * <p>协议版本见 {@link com.yumo233.yumoai.net.protocol.Protocol#VERSION}：两侧版本不一致时
 * 节点表会自动断开（NeoForge 拒掉连接），但不影响各自单机用。</p>
 *
 * <p>对外 API 的契约写在 {@link YumoAi} 的 javadoc 里，配套示例在
 * {@code docs/for-addon-mods.md}。设计原则：签名里只有 {@code String}、基本类型和
 * 我们自己的接口 —— ApricityUI / Anthropic SDK 的类型一个都不许漏出去，
 * 这样以后换界面库或换协议不用动任何下游代码。</p>
 */
@Mod(YumoAiMod.MODID)
public final class YumoAiMod {

    public static final String MODID = "yumoai";
    public static final Logger LOGGER = LogUtils.getLogger();

    public YumoAiMod(IEventBus modEventBus, ModContainer modContainer) {
        // 服务端配置两侧都要注册：单人游戏的集成服务器也要读这张表。
        modContainer.registerConfig(net.neoforged.fml.config.ModConfig.Type.SERVER,
                com.yumo233.yumoai.server.YumoAiServerConfig.SPEC,
                com.yumo233.yumoai.server.YumoAiServerConfig.FILE_NAME);
        com.yumo233.yumoai.server.YumoAiServerEvents.init();

        if (FMLEnvironment.dist == Dist.CLIENT) {
            YumoAiClientSetup.init(modEventBus, modContainer);
        }
    }
}