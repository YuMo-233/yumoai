package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Item 117 / G21：AUI gui 模式的档位补偿（{@link AuiGuiScale}）纯函数单测。
 *
 * <p>本机 1536×864 被 MC 夹在 3 档以内，4 档以上真机验证不了，
 * 所以 6/9/15/20/21 档只能靠这张表守住公式（报告里写明「只有纯函数单测 + 公式」）。</p>
 *
 * <p>契约（主人 2026-12-07 拍板）：1 CSS px = 1 GUI px，字号统一 9 / 行高 11，
 * 面板尺寸按原版控件比例设计；zoom 只在档位 &gt; 5 时用 档位/5，≤5 一律不动。</p>
 */
class AuiGuiScaleTest {

    @Test
    void hudStaysSmallerThanReadingPaneWithoutEnlargingNativeScaleOne() {
        assertEquals(1.0, AuiGuiScale.hudZoom(1, 1080));
        assertEquals(0.5, AuiGuiScale.hudZoom(3, 1080));
        assertEquals(2.0, 5 * AuiGuiScale.hudZoom(6, 1440));
        assertEquals(0.2, AuiGuiScale.hudZoom(5, 720));
    }

    @Test
    void readingPanePreservesTypeAndAvailableLinesAcrossGuiScales() {
        for (int height : new int[]{720, 864, 1080, 1440, 2160}) {
            double pixels = 1.5 * Math.max(1.0, height / 864.0);
            for (int scale : new int[]{1, 2, 3, 5, 6}) {
                double zoom = AuiGuiScale.readingZoom(scale, height);
                assertTrue(zoom >= 0.2 && zoom <= 4);
                assertEquals(pixels, Math.min(scale, 5) * zoom, 1e-6);
            }
        }
        assertEquals(24.375, 13 * 3 * AuiGuiScale.readingZoom(3, 1080), 1e-6);
    }

    @Test
    @DisplayName("G21：1/3/5 档不补偿，zoom 恒为 1.0")
    void upToAuiCeilingIsIdentity() {
        assertEquals(1.0d, AuiGuiScale.compensatingZoom(1), 1.0e-9);
        assertEquals(1.0d, AuiGuiScale.compensatingZoom(2), 1.0e-9);
        assertEquals(1.0d, AuiGuiScale.compensatingZoom(3), 1.0e-9);
        assertEquals(1.0d, AuiGuiScale.compensatingZoom(4), 1.0e-9);
        assertEquals(1.0d, AuiGuiScale.compensatingZoom(5), 1.0e-9);
        assertEquals(1.0d, AuiGuiScale.compensatingZoom(0), 1.0e-9);
        assertEquals(1.0d, AuiGuiScale.compensatingZoom(-3), 1.0e-9);
    }

    @Test
    @DisplayName("G21：6/9/15/20 档按 N/5 补偿")
    void aboveCeilingFollowsFormula() {
        assertEquals(1.2d, AuiGuiScale.compensatingZoom(6), 1.0e-9);
        assertEquals(1.8d, AuiGuiScale.compensatingZoom(9), 1.0e-9);
        assertEquals(3.0d, AuiGuiScale.compensatingZoom(15), 1.0e-9);
        assertEquals(4.0d, AuiGuiScale.compensatingZoom(20), 1.0e-9);
    }

    @Test
    @DisplayName("G21：20 档以上夹在 4.0，不无限放大")
    void aboveTwentyIsClamped() {
        assertEquals(4.0d, AuiGuiScale.compensatingZoom(21), 1.0e-9);
        assertEquals(4.0d, AuiGuiScale.compensatingZoom(30), 1.0e-9);
        assertEquals(AuiGuiScale.MAX_COMPENSATION_ZOOM, AuiGuiScale.compensatingZoom(9999), 1.0e-9);
    }

    @Test
    @DisplayName("G21：单调不减，且永远 ≥ 1（不会把页面缩得比 AUI 自己算的还小）")
    void monotonicAndNeverBelowOne() {
        double previous = 0.0d;
        for (int guiScale = 1; guiScale <= 40; guiScale++) {
            double zoom = AuiGuiScale.compensatingZoom(guiScale);
            assertTrue(zoom >= 1.0d - 1.0e-9, "zoom 必须 ≥ 1，实际 " + zoom + " @" + guiScale);
            assertTrue(zoom >= previous - 1.0e-9,
                    "zoom 应随档位单调不减，实际 " + previous + " → " + zoom + " @" + guiScale);
            previous = zoom;
        }
    }

    @Test
    @DisplayName("G21：补偿后 1 CSS px 恒等于 1 个 GUI px（档位 ≤20）")
    void oneCssPixelIsOneGuiPixel() {
        for (int guiScale = 1; guiScale <= 20; guiScale++) {
            assertEquals(guiScale, AuiGuiScale.guiPixelsPerCssPixel(guiScale), 1.0e-9,
                    "档位 " + guiScale + " 的 1 CSS px 应等于 1 GUI px");
        }
        assertEquals(20.0d, AuiGuiScale.guiPixelsPerCssPixel(9999), 1.0e-9);
    }

    @Test
    @DisplayName("G21：补偿后的 CSS 视口 = round(窗口像素 / 实际档位)，renderScale 回 1")
    void compensatedViewportMatchesVanillaGuiScale() {
        // 公式核对（不依赖 AUI 运行时）：layout = 窗口/5/zoom，renderScale = 5/N × zoom。
        int screenWidth = 3840;
        int screenHeight = 2160;
        for (int guiScale : new int[] { 1, 3, 5, 6, 9, 15, 20 }) {
            double zoom = AuiGuiScale.compensatingZoom(guiScale);
            double documentGuiScale = Math.min(guiScale, AuiGuiScale.AUI_MAX_DOCUMENT_GUI_SCALE);
            long layoutWidth = Math.round(Math.round((double) screenWidth / documentGuiScale) / zoom);
            double renderScale = documentGuiScale / (double) guiScale * zoom;
            assertEquals(Math.round((double) screenWidth / guiScale), layoutWidth,
                    "4K 屏 " + guiScale + " 档的 CSS 视口宽度");
            assertEquals(1.0d, renderScale, 1.0e-6,
                    "4K 屏 " + guiScale + " 档的 renderScale 应该回到 1");
        }
    }
}
