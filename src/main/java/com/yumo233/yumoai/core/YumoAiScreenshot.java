package com.yumo233.yumoai.core;

import java.io.IOException;

import com.mojang.blaze3d.platform.NativeImage;
import com.yumo233.yumoai.YumoAiMod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/**
 * 把当前画面拍成 PNG 字节。
 *
 * <p>只做三件事：读主渲染目标、按长边缩到最多 {@value #MAX_EDGE} 像素、编码 PNG。
 * 读显卡缓冲必须在客户端渲染线程上，调用方（{@code YumoAi.captureScreenshotPng}）
 * 负责保证这一点；跑错线程直接返回 {@code null}，不会把客户端搞崩。</p>
 */
public final class YumoAiScreenshot {

    /** 长边最多多少像素。再大模型也看不清，白白吃 token。 */
    public static final int MAX_EDGE = 1024;

    private YumoAiScreenshot() {
    }

    /** 拍一张；失败返回 {@code null}。 */
    public static byte[] capturePng() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread()) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 截图只能在客户端渲染线程上拍，这次跳过。");
            return null;
        }
        NativeImage source = null;
        NativeImage scaled = null;
        try {
            // 原版这个方法已经做过垂直翻转，不用再翻一次。
            source = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
                return null;
            }
            int width = source.getWidth();
            int height = source.getHeight();
            NativeImage output = source;
            int longEdge = Math.max(width, height);
            if (longEdge > MAX_EDGE) {
                double ratio = (double) MAX_EDGE / longEdge;
                int newWidth = Math.max(1, (int) Math.round(width * ratio));
                int newHeight = Math.max(1, (int) Math.round(height * ratio));
                scaled = new NativeImage(newWidth, newHeight, false);
                source.resizeSubRectTo(0, 0, width, height, scaled);
                output = scaled;
            }
            return output.asByteArray();
        } catch (IOException | RuntimeException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 截图失败：{}", e.toString());
            return null;
        } finally {
            if (scaled != null) {
                scaled.close();
            }
            if (source != null) {
                source.close();
            }
        }
    }
}
