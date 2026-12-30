package com.yumo233.yumoai.ui;

import com.yumo233.yumoai.model.PngSize;

/**
 * 聊天里照片的<b>显式</b>盒尺寸：原图按「气泡可用宽 / 日志区可视高」等比缩放，取小的那个比夹紧。
 *
 * <h2>为什么非得自己算</h2>
 * <p>AUI 1.3.2 不会替 {@code <img>} 按固有比例解 {@code height:auto}：图片盒高直接等于
 * CSS 里的 {@code min-height}，1.1.7 的真机就是这么把 1.6:1 的照片压成 173×36 的扁条。
 * 所以尺寸在生成 HTML 时算好、写成内联 {@code width/height}，不依赖 AUI 的比例推导，
 * 也不在运行期反查渲染结果（那要等排版，晚一帧还会和指纹打架）。</p>
 *
 * <h2>规则</h2>
 * <ul>
 *   <li>宽 ≤ {@link #maxWidth}（气泡可用宽），高 ≤ {@link #maxHeight}（日志区可视高的六成）；</li>
 *   <li>两个上限一起夹：{@code scale = min(1, maxWidth/原宽, maxHeight/原高)}，
 *       比例不变，不会出现「一边顶满、另一边溢出」；</li>
 *   <li>小图不放大：缩放比上限 1。</li>
 * </ul>
 *
 * <p>纯函数 + 一个读原图尺寸的 {@link Source}，单测可以完全脱离磁盘
 * （{@code ChatPhotoSizeTest}）。</p>
 */
public final class PhotoSizing {

    /**
     * 算好的盒尺寸（GUI px）。
     *
     * @param width  宽
     * @param height 高
     */
    public record Box(int width, int height) {

        /** 宽高比（宽 / 高），单测与预览核对用。 */
        public double aspect() {
            return height > 0 ? (double) width / height : 0.0;
        }

        /** 写进 {@code <img>} 的内联样式属性值。 */
        public String inlineStyle() {
            return "width:" + width + "px;height:" + height + "px";
        }
    }

    /**
     * 原图尺寸的来源：生产环境是 {@code PhotoStore.sizeOf(gameDir, path)}，
     * 单测直接给假尺寸。
     */
    @FunctionalInterface
    public interface Source {

        /**
         * @param imagePath 历史里存的相对路径（{@code photos/xxx.png}）
         * @return 原图尺寸；读不到返回 {@code null}
         */
        PngSize.Size read(String imagePath);
    }

    /** 量不出来时的形态：不写任何显式尺寸，{@link #box(String)} 一律返回 {@code null}。 */
    public static final PhotoSizing NONE = new PhotoSizing(0, 0, null);

    private final int maxWidth;
    private final int maxHeight;
    private final Source source;

    private PhotoSizing(int maxWidth, int maxHeight, Source source) {
        this.maxWidth = maxWidth;
        this.maxHeight = maxHeight;
        this.source = source;
    }

    /**
     * 造一个按给定可用空间夹紧的尺寸计算器。
     *
     * @param maxWidth  图片可用宽（GUI px，须 &gt; 0）
     * @param maxHeight 图片可用高（GUI px，须 &gt; 0）
     * @param source    原图尺寸来源，可为 {@code null}
     * @return 任一参数不可用时返回 {@link #NONE}
     */
    public static PhotoSizing of(int maxWidth, int maxHeight, Source source) {
        if (maxWidth <= 0 || maxHeight <= 0 || source == null) {
            return NONE;
        }
        return new PhotoSizing(maxWidth, maxHeight, source);
    }

    /** 多图按两列排，先扣掉列间距，再保留原图比例。 */
    PhotoSizing halfRow() {
        return of((maxWidth - 3) / 2, maxHeight, source);
    }

    /** 图片可用宽；未量出来时为 0。 */
    public int maxWidth() {
        return maxWidth;
    }

    /** 图片可用高；未量出来时为 0。 */
    public int maxHeight() {
        return maxHeight;
    }

    /** 是否量到了可用空间（量不到就不写尺寸，等下一轮量到了再画）。 */
    public boolean measured() {
        return maxWidth > 0 && maxHeight > 0;
    }

    /**
     * 指纹片段：可用空间变了（面板换形态、窗口缩放、日志区变高）就得重画，
     * 所以它要进 {@code ChatLogHtml.key()}。
     */
    public String key() {
        return measured() ? maxWidth + "x" + maxHeight : "";
    }

    /**
     * 算一张照片的盒尺寸。
     *
     * @param imagePath 历史里的相对路径
     * @return 盒尺寸；未量到空间、读不到原图、原图尺寸非法时返回 {@code null}（不写内联尺寸）
     */
    public Box box(String imagePath) {
        if (!measured() || imagePath == null || imagePath.isBlank()) {
            return null;
        }
        PngSize.Size intrinsic = source.read(imagePath);
        if (intrinsic == null || intrinsic.width() <= 0 || intrinsic.height() <= 0) {
            return null;
        }
        double scale = Math.min(1.0, Math.min(
                (double) maxWidth / intrinsic.width(),
                (double) maxHeight / intrinsic.height()));
        return new Box(
                Math.max(1, (int) Math.round(intrinsic.width() * scale)),
                Math.max(1, (int) Math.round(intrinsic.height() * scale)));
    }

    @Override
    public String toString() {
        return measured() ? "PhotoSizing[" + maxWidth + "x" + maxHeight + "]" : "PhotoSizing[none]";
    }
}