package com.yumo233.yumoai.command;

import org.lwjgl.glfw.GLFW;

import com.mojang.blaze3d.platform.InputConstants;
import com.yumo233.yumoai.ui.YumoAiUi;

import net.minecraft.client.KeyMapping;

/**
 * 按键：V 打开聊天面板。
 *
 * <p>{@code KeyMapping} 必须在 mod 事件总线的 {@code RegisterKeyMappingsEvent} 里注册，
 * 然后在客户端每 tick 里 {@code consumeClick()} 取触发。</p>
 */
public final class YumoAiKeys {

    public static final String CATEGORY = "key.categories.yumoai";
    public static final String OPEN_CHAT_KEY = "key.yumoai.open_chat";

    public static final KeyMapping OPEN_CHAT = new KeyMapping(
            OPEN_CHAT_KEY,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_V,
            CATEGORY);

    private YumoAiKeys() {
    }

    /** 每 tick 调一次：按了 V 就开面板。 */
    public static void handleTick() {
        while (OPEN_CHAT.consumeClick()) {
            if (!YumoAiUi.isChatOpen()) {
                YumoAiUi.openChat();
            }
        }
    }
}