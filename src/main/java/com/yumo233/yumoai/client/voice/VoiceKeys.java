package com.yumo233.yumoai.client.voice;

import com.mojang.blaze3d.platform.InputConstants;
import com.yumo233.yumoai.command.YumoAiKeys;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.InputEvent;
import org.lwjgl.glfw.GLFW;

/** 按住说话的按键：默认 B（原版未占用），可在「控制 → 按键绑定」里改。 */
public final class VoiceKeys {

    public static final String HOLD_TO_TALK_KEY = "key.yumoai.voice_hold";

    public static final KeyMapping HOLD_TO_TALK = new KeyMapping(
            HOLD_TO_TALK_KEY,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_B,
            YumoAiKeys.CATEGORY);

    private VoiceKeys() {
    }

    /** 按下开始录音、松开结束；只在没有任何界面打开时开始（避免打字时误触）。 */
    public static void onKeyInput(InputEvent.Key event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        int bound = HOLD_TO_TALK.getKey().getValue();
        if (event.getKey() != bound) {
            return;
        }
        if (event.getAction() == InputConstants.PRESS) {
            if (mc.screen == null) {
                VoiceController.onPress();
            }
        } else if (event.getAction() == InputConstants.RELEASE) {
            VoiceController.onRelease();
        }
    }
}
