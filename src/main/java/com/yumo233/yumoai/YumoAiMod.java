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
 * <h2>为什么这里只有主类</h2>
 * <p>全部功能都是客户端的：引擎是本地子进程、界面用 ApricityUI、请求走 Anthropic SDK。
 * 所以只有在 {@link Dist#CLIENT} 下才会去 {@link YumoAiClientSetup#init}，
 * 服务端连这段代码都不加载（见 {@code src/main/java/com/yumo233/yumoai/} 里那批
 * {@code *Client*}/{@code *Ui*} 的引用全部在这个分支里），
 * 装上服务端也不会炸。</p>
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
        if (FMLEnvironment.dist == Dist.CLIENT) {
            YumoAiClientSetup.init(modEventBus, modContainer);
        }
    }
}