package com.yumo233.yumoai;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;

/**
 * YumoAI —— 郁子酱 AI 核心模组。
 *
 * <p>这个模组本身不做玩法，只提供一套「本地大模型对话能力」给别的模组复用：
 * 起停本机 llama-server 进程、维护对话上下文、流式返回文字、带一个默认聊天界面。
 *
 * <p>mod id 必须是 {@code yumoai}，且与 neoforge.mods.toml 里的 modId 一致。
 */
@Mod(YumoAiMod.MODID)
public final class YumoAiMod {
    /** 模组 id。 */
    public static final String MODID = "yumoai";
    /** 日志。 */
    public static final Logger LOGGER = LogUtils.getLogger();

    public YumoAiMod(IEventBus modEventBus, ModContainer modContainer) {
        LOGGER.info("YumoAI 已加载");
    }
}