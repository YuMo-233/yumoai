package com.yumo233.yumoai.ui;

/**
 * AUI {@code mode=gui} 视口的档位补偿（纯函数，不碰任何客户端类，可直接单测）。
 *
 * <p>契约：1 CSS px = 1 个 MC GUI px。AUI 1.3.2 的 {@code ApricityViewport.gui()} 把文档档位
 * 封顶在 {@code MAX_DOCUMENT_GUI_SCALE = 5}，实际档位 N &gt; 5 时页面只有原版 UI 的 5/N 大，
 * 看起来就是「界面缩放调多大它都不变」。补偿办法是给文档设
 * {@code Document.setViewportZoom(N/5)}：zoom 会把 layout 缩小、renderScale 放大回来，
 * 于是
 * <pre>
 *   CSS 视口 = round(窗口像素 / min(N,5) / zoom) = round(窗口像素 / N)
 *   1 CSS px 的物理大小 = min(N,5) × zoom = N
 * </pre>
 * 正好等于原版 GUI 视口，1 CSS px 依旧等于 1 个 GUI px。
 *
 * <p>N ≤ 5 时一律不补（zoom = 1）：主人拍的是「大小参考原版控件」，
 * 页面尺寸与字号按 GUI px 直接设计（字号 9 / 行高 11），不做额外的整体放大。
 *
 * <p>本机 1536×864 被 MC 夹在 3 档以内，所以 4 档以上只有本函数单测能覆盖，
 * 真机验证不了（见 {@code docs/reports/item117-aui-gui-scale.md}）。
 */
public final class AuiGuiScale {

    /** AUI 1.3.2 gui 模式的文档档位上限，和 {@code ApricityViewport.MAX_DOCUMENT_GUI_SCALE} 对齐。 */
    public static final int AUI_MAX_DOCUMENT_GUI_SCALE = 5;

    /**
     * 补偿倍率上限，和三个页面 meta 里的 {@code max-zoom=4} 对齐。
     *
     * <p>对应实际档位 20 档：20/5 = 4，再高的档位在 AUI 里也夹到 4，
     * 极端情况下页面会比原版略小一点 —— 真出现 20 档以上的屏再谈，别让 zoom 无限涨。</p>
     */
    public static final double MAX_COMPENSATION_ZOOM = 4.0d;

    // Keep host-sized reading panes independent of the Minecraft hotbar scale.
    public static double readingZoom(int guiScale, int height) {
        double pixels = 1.5 * Math.clamp(height / 864.0, 1.0, 3.0);
        return Math.min(MAX_COMPENSATION_ZOOM, pixels / Math.clamp(guiScale, 1, AUI_MAX_DOCUMENT_GUI_SCALE));
    }

    /** 常驻面板预留更多地图空间，低档位不放大原版控件。 */
    public static double hudZoom(int guiScale, int height) {
        int scale = Math.max(1, guiScale);
        double pixels = Math.min(scale, Math.clamp(height / 720.0, 1.0, 3.0));
        return pixels / Math.min(scale, AUI_MAX_DOCUMENT_GUI_SCALE);
    }

    private AuiGuiScale() {
    }

    /**
     * 实际档位 → 文档补偿倍率：{@code max(1, N/5)}，上限 4。
     *
     * <ul>
     *   <li>1/2/3/4/5 档 → 1.0（不补偿；页面尺寸与字号就是 GUI px 设计值）</li>
     *   <li>6 档 → 1.2、9 档 → 1.8、15 档 → 3.0、20 档 → 4.0</li>
     *   <li>20 档以上 → 4.0（向上夹紧）</li>
     * </ul>
     *
     * @param guiScale 窗口实际档位（{@code Window#getGuiScale()}；「自动」档位它会给实际值）
     */
    public static double compensatingZoom(int guiScale) {
        double zoom = Math.max(1.0d, guiScale / (double) AUI_MAX_DOCUMENT_GUI_SCALE);
        return Math.min(MAX_COMPENSATION_ZOOM, zoom);
    }

    /**
     * 补偿后 1 个 CSS px 实际占几个 GUI px（{@code min(档位,5) × zoom}，用来核对公式）。
     *
     * <p>N ≤ 20 时应恒等于 N：页面和原版 UI 同一套 GUI 像素。
     */
    public static double guiPixelsPerCssPixel(int guiScale) {
        double documentGuiScale = Math.min(Math.max(1, guiScale), AUI_MAX_DOCUMENT_GUI_SCALE);
        return documentGuiScale * compensatingZoom(guiScale);
    }
}
