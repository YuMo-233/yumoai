package com.yumo233.yumoai.client.photo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 拍照模式的屏幕覆盖层：取景框、四角折线、光标十字、提示行。
 *
 * <p>由 {@link PhotoModeClient} 在 {@code RenderGuiLayerEvent.Post} 里调，只在
 * 「没开任何界面 + 有世界 + 正处在拍照模式」时画。截图那一帧 {@code hidingOverlay} 为真，
 * 这里整层让路，照片里就不会带着取景框。</p>
 *
 * <p>颜色和尺寸照 worldbox 现版抄，两个仓库拍出来的画面才是一套观感：
 * 白框、琥珀色留给以后可能加的标记、半透明黑底给文字垫背。</p>
 */
@OnlyIn(Dist.CLIENT)
public final class PhotoOverlay {

    private static final int PHOTO_FRAME = 0xE6FFFFFF;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int AMBER = 0xFFFFC24A;
    private static final int BACKDROP = 0xA0000000;

    private static final int MARGIN = 16;
    private static final int CORNER = 30;
    private static final int THICK = 3;
    private static final int CROSS_RADIUS = 10;

    private PhotoOverlay() {
    }

    /**
     * 画一帧取景框。
     *
     * @param graphics    当前 GUI 的画笔
     * @param minecraft   客户端实例
     * @param hidingOverlay 这一帧要拍照片，别把框画进去
     */
    public static void render(GuiGraphics graphics, Minecraft minecraft, boolean hidingOverlay) {
        if (minecraft.screen != null || hidingOverlay) {
            return;
        }
        drawFrame(graphics, PHOTO_FRAME);
        drawCrosshair(graphics, minecraft, PHOTO_FRAME);

        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        drawLabel(graphics, minecraft, "拍照模式", width / 2, MARGIN + 10, WHITE);
        drawLabel(graphics, minecraft, "左键拍照 · 右键退出", width / 2, height - MARGIN - 22, WHITE);
    }

    // ------------------------------------------------------------------ 取景框

    private static void drawFrame(GuiGraphics graphics, int color) {
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        int left = MARGIN;
        int top = MARGIN;
        int right = width - MARGIN;
        int bottom = height - MARGIN;
        // 四角折线
        graphics.fill(left, top, left + CORNER, top + THICK, color);
        graphics.fill(left, top, left + THICK, top + CORNER, color);
        graphics.fill(right - CORNER, top, right, top + THICK, color);
        graphics.fill(right - THICK, top, right, top + CORNER, color);
        graphics.fill(left, bottom - THICK, left + CORNER, bottom, color);
        graphics.fill(left, bottom - CORNER, left + THICK, bottom, color);
        graphics.fill(right - CORNER, bottom - THICK, right, bottom, color);
        graphics.fill(right - THICK, bottom - CORNER, right, bottom, color);
        // 四边中点的小刻度：白框压在浅色画面上也还认得出边界
        int midX = width / 2;
        int midY = height / 2;
        graphics.fill(midX - CORNER / 2, top, midX + CORNER / 2, top + THICK, color);
        graphics.fill(midX - CORNER / 2, bottom - THICK, midX + CORNER / 2, bottom, color);
        graphics.fill(left, midY - CORNER / 2, left + THICK, midY + CORNER / 2, color);
        graphics.fill(right - THICK, midY - CORNER / 2, right, midY + CORNER / 2, color);
    }

    /** 光标处的十字：拍照时没有准星，补一个方便对景。 */
    private static void drawCrosshair(GuiGraphics graphics, Minecraft minecraft, int color) {
        double guiWidth = minecraft.getWindow().getGuiScaledWidth();
        double guiHeight = minecraft.getWindow().getGuiScaledHeight();
        double scaleX = guiWidth / Math.max(1, minecraft.getWindow().getScreenWidth());
        double scaleY = guiHeight / Math.max(1, minecraft.getWindow().getScreenHeight());
        int x = (int) Math.round(minecraft.mouseHandler.xpos() * scaleX);
        int y = (int) Math.round(minecraft.mouseHandler.ypos() * scaleY);
        graphics.fill(x - CROSS_RADIUS, y, x + CROSS_RADIUS + 1, y + 1, color);
        graphics.fill(x, y - CROSS_RADIUS, x + 1, y + CROSS_RADIUS + 1, color);
    }

    // ------------------------------------------------------------------ 文字

    private static void drawLabel(GuiGraphics graphics, Minecraft minecraft, String text,
                                  int centerX, int y, int color) {
        int width = minecraft.font.width(text);
        int x = centerX - width / 2;
        graphics.fill(x - 3, y - 2, x + width + 3, y + 10, BACKDROP);
        graphics.drawString(minecraft.font, text, x, y, color, false);
    }
}