package com.yumo233.yumoai.client.photo;

import com.yumo233.yumoai.ui.YumoAiUi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/** 快门前只在画面边缘标出取景范围。快门帧隐藏整层。 */
@OnlyIn(Dist.CLIENT)
public final class PhotoOverlay {
    private static final int PAPER = 0xFAF7F1E3;
    private static final int INK = 0xFF2B2419;
    private static final int MINT = 0xFFD1EAD9;
    private static final int GREEN = 0xFF244C3C;

    private PhotoOverlay() { }

    public static void render(GuiGraphics g, Minecraft mc, boolean hidingOverlay) {
        if (mc.screen != null || hidingOverlay) return;
        int w = g.guiWidth(), h = g.guiHeight();
        int pad = Math.clamp(h / 25, 7, 18);
        for (int x : new int[]{pad, w - pad}) {
            for (int y : new int[]{pad, h - pad}) {
                int dx = x == pad ? 1 : -1, dy = y == pad ? 1 : -1;
                g.fill(x, y, x + dx * 14, y + dy * 2, PAPER);
                g.fill(x, y, x + dx * 2, y + dy * 14, PAPER);
            }
        }
        String action = "左键拍照";
        String hint = "右键返回  ·  仅加入草稿";
        int a = mc.font.width(action) + 16;
        int b = mc.font.width(hint) + 16;
        int x = (w - a - b) / 2, y = h - pad - 21;
        g.fill(x, y, x + a, y + 21, MINT);
        g.fill(x + a, y, x + a + b, y + 21, PAPER);
        g.drawString(mc.font, action, x + 8, y + 6, GREEN, false);
        g.drawString(mc.font, hint, x + a + 8, y + 6, INK, false);
        String count = "照片  " + (YumoAiUi.draftPhotoCount() + 1) + " / " + com.yumo233.yumoai.PhotoAttachment.MAX_PER_MESSAGE;
        int left = (w - mc.font.width(count)) / 2;
        g.fill(left - 7, pad, w - left + 7, pad + 18, PAPER);
        g.drawString(mc.font, count, left, pad + 5, INK, false);
    }
}