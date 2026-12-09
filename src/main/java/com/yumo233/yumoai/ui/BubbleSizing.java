package com.yumo233.yumoai.ui;

/**
 * 气泡宽度的下发值：Java 侧按「消息区内容宽 × 比例」算成裸 px，写进气泡的内联 {@code width}。
 *
 * <h2>为什么宽度必须由 Java 下发（Item 187 的根因）</h2>
 *
 * <p>AUI 1.3.2 里决定文本在哪折行的是 {@code Text.resolveWrapWidth(Element, Text)}，它只认三种宽度：
 * 显式 {@code width}、表格单元格分到的宽、以及「包含块宽」（{@code Size.getScaleWidth} 沿祖先链
 * 找最近一个已排版祖先的内容宽）。{@code max-width} <b>完全不参与</b>折行宽计算。</p>
 *
 * <p>气泡过去只写了 {@code max-width: 68%}，于是出现两个现象同时成立：盒子被 flex 收到 68%，
 * 折行宽却取成整行宽（≈100%）——文字在整行宽处折，画到气泡圆角外面；而可绘制的行数又按
 * 窄盒子的内容高截断，所以气泡下方明明还有空高，后半句却没画出来。</p>
 *
 * <p>修法就是给气泡一个显式 {@code width}。宽度不能写成通栏：短句也要按内容收缩，
 * 所以这里先量文本最宽那一行的像素宽，再加上左右内边距与边框，最后用面板算出的上限钳住。</p>
 *
 * <h2>为什么要「量」而不是直接给上限</h2>
 *
 * <p>显式 {@code width} 是硬宽度：一律给上限的话，一句「好」的气泡也会拉成 68% 宽的通栏色块。
 * 量出来的自然宽 &lt; 上限时按自然宽给，只有超长句才顶到上限、在上限内折行。</p>
 *
 * <p>纯数据 + 注入度量函数：不引 AUI / Minecraft，单测可以直接喂假的 {@link Measurer}。</p>
 */
public final class BubbleSizing {

    /**
     * 气泡内边距 + 边框占掉的横向总宽（像素）。
     *
     * <p>和 {@code chat.css} 里 {@code #ya-log .ya-bubble} 的 {@code padding: 7px 9px}（左右各 9）
     * + {@code border: 1px}（左右各 1）对上：{@code 9 × 2 + 1 × 2 = 20}。
     * 改那边就得改这里（{@code BubbleWrapTest} 拿 CSS 对账）。</p>
     */
    public static final int BUBBLE_INSET = 20;

    /**
     * 量出来的自然宽与真实排版之间留的余量（像素）。
     *
     * <p>AUI 的 {@code getDefaultFontWidth} 是 {@code ceil(font.width(text))}，逐行累加；
     * 我们在 Java 侧量的是同一套字体，但取整顺序不同，可能差 1~2px。留这点余量，
     * 免得算得刚好卡线时最后一个字被挤到下一行（那样更难看）。</p>
     */
    static final int WIDTH_SLACK = 2;

    /** 量不到可用空间时的空实现：不下发内联宽度，退回 CSS 的 {@code max-width} 兜底。 */
    public static final BubbleSizing NONE = new BubbleSizing(0, 0, null);

    /** 文本度量：返回这段文字<b>不折行时最宽那一行</b>的像素宽（多行按最长行算）。 */
    @FunctionalInterface
    public interface Measurer {
        int width(String text);
    }

    private final int selfMaxWidth;
    private final int otherMaxWidth;
    private final Measurer measurer;

    private BubbleSizing(int selfMaxWidth, int otherMaxWidth, Measurer measurer) {
        this.selfMaxWidth = selfMaxWidth;
        this.otherMaxWidth = otherMaxWidth;
        this.measurer = measurer;
    }

    /**
     * @param selfMaxWidth  玩家气泡外框最大宽（border-box，含内边距与边框）
     * @param otherMaxWidth AI / 流式 / 错误气泡外框最大宽（同上）
     * @param measurer      文本度量；{@code null} 等于量不到
     * @return 任一上限 ≤ 0 或度量为空时返回 {@link #NONE}
     */
    public static BubbleSizing of(int selfMaxWidth, int otherMaxWidth, Measurer measurer) {
        if (selfMaxWidth <= 0 || otherMaxWidth <= 0 || measurer == null) {
            return NONE;
        }
        return new BubbleSizing(selfMaxWidth, otherMaxWidth, measurer);
    }

    /**
     * 比例 → 外框裸 px 上限（向下取整）。
     *
     * <p>百分比必须在这里折成裸长度再下发：AUI 的 {@code Text.resolveWrapWidth} 对
     * {@code width: 68%} 取的是 {@code CssLength.numberValue()}（数值前缀 68），
     * 不是按包含块解析的 0.68×宽 —— 百分比宽度在这里会变成一个 68px 的窄条。</p>
     *
     * @param ratio           气泡占消息区内容宽的比例（{@code ChatLogHtml.BUBBLE_WIDTH_RATIO} / {@code OTHER_BUBBLE_WIDTH_RATIO}）
     * @param logContentWidth 消息区内容宽（{@code getClientWidth() - 左右 padding}）
     */
    public static int maxWidthFor(double ratio, int logContentWidth) {
        if (logContentWidth <= 0 || ratio <= 0) {
            return 0;
        }
        return (int) Math.floor(ratio * logContentWidth);
    }

    /** 量到可用空间了吗；没量到时 {@link #inlineStyle} 一律返回空串。 */
    public boolean measured() {
        return measurer != null && selfMaxWidth > 0 && otherMaxWidth > 0;
    }

    public int selfMaxWidth() {
        return selfMaxWidth;
    }

    public int otherMaxWidth() {
        return otherMaxWidth;
    }

    /** 指纹：可用空间变了就得重画（跟 {@link PhotoSizing#key()} 一个用法）。 */
    public String key() {
        return measured() ? selfMaxWidth + "x" + otherMaxWidth : "";
    }

    /**
     * 给气泡算内联样式；量不到、文本为空、或算出来不足一个字时返回空串（交给 CSS 兜底）。
     *
     * @param text 气泡里的文本（含换行时按最长行量）
     * @param self 是不是玩家那一侧（靠右、68%）；否则 AI 侧（靠左、86%）
     */
    public String inlineStyle(String text, boolean self) {
        int width = widthPx(text, self);
        return width <= 0 ? "" : "width:" + width + "px";
    }

    /**
     * 气泡外框宽（裸 px，含内边距与边框）；量不到或文本为空时返回 0。
     *
     * <p>流式气泡每帧都在改字，宽度也要跟着改（否则一直停在第一次量到的宽度），
     * 所以单独暴露这个数，给 {@code Element.setInlineStyleProperty("width", ...)} 用。</p>
     */
    public int widthPx(String text, boolean self) {
        if (!measured() || text == null || text.isEmpty()) {
            return 0;
        }
        int max = self ? selfMaxWidth : otherMaxWidth;
        if (max <= 0) {
            return 0;
        }
        int natural = measurer.width(text);
        if (natural <= 0) {
            return 0;
        }
        return Math.min(max, natural + BUBBLE_INSET + WIDTH_SLACK);
    }

    @Override
    public String toString() {
        return measured() ? "BubbleSizing[" + selfMaxWidth + "x" + otherMaxWidth + "]" : "BubbleSizing[none]";
    }
}