package com.yumo233.yumoai.ui;

/**
 * AUI {@code mode=gui} 视口的档位补偿（纯函数，不碰任何客户端类，可直接单测）。
 *
 * <p>为什么需要：AUI 1.3.2 的 {@code ApricityViewport.gui()} 里写死了
 * {@code MAX_DOCUMENT_GUI_SCALE = 5}，文档档位取 {@code min(实际档位, 5)}。
 * 实际档位 N ≤ 5 时 CSS px = GUI px，页面和原版 UI 一样大；
 * 但 N &gt; 5（超大屏 / 高 DPI 屏会被原版分出 6、7 甚至更高档）时，
 * 文档档位仍停在 5，页面只有原版 UI 的 5/N 大，看起来就是「界面缩放调多大它都不变」。
 *
 * <p>补偿办法：把 AUI 的文档视口再按 {@link #compensatingZoom(int)} 除一次
 * （{@code Document.setViewportZoom}，它会把 layout 缩小、renderScale 放大回来），
 * 于是
 * <pre>
 *   CSS 视口 = round(窗口像素 / min(N,5) / zoom) = round(窗口像素 / N)
 *   renderScale = min(N,5)/N × zoom = 1
 * </pre>
 * 正好等于原版 GUI 视口，1 CSS px 依旧等于 1 个 GUI px。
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
     * 极端情况下页面会比原版略大一点 —— 真出现 20 档以上的屏再谈，别让 zoom 无限涨。</p>
     */
    public static final double MAX_COMPENSATION_ZOOM = 4.0d;

    private AuiGuiScale() {
    }

    /**
     * 实际档位 → 文档补偿倍率：{@code max(1, N/5)}，上限 4。
     *
     * <ul>
     *   <li>1/3/5 档 → 1.0（和以前完全一样，不加任何缩放）</li>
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
}
