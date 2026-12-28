package com.yumo233.yumoai.ui;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.yumo233.yumoai.core.YumoAiHistory;
import com.yumo233.yumoai.core.YumoAiInlineHtml;

/**
 * 把「历史 + 待发的 + 工具记录 + 错误 + 计划提示 + 流式中那句」拼成 {@code #ya-log} 的整块 HTML。
 *
 * <p>抽成纯函数（不碰 AUI / Minecraft）有两个原因：</p>
 * <ul>
 *   <li>测试能直接钉住<b>顺序</b>——工具记录要穿插在消息之间，AI 回答落进历史后
 *       也不能被挤到最前或最后（G37）；</li>
 *   <li>{@code renderChat} 的内容指纹也在这里算，指纹里必须带上工具记录和图片路径，
 *       否则「工具结束了但历史没变」「同样的 caption 连发两张照片」时 DOM 不会重建。</li>
 * </ul>
 *
 * <h2>布局：一行一条消息（G-AICORE-53）</h2>
 *
 * <p>每个可见元素都是 {@code #ya-log} 这个纵向 flex 容器的子项，一行一条：</p>
 * <pre>
 * &lt;div class="ya-row ya-self"&gt;&lt;div class="ya-bubble"&gt;玩家的话&lt;/div&gt;&lt;/div&gt;
 * &lt;div class="ya-row ya-other"&gt;&lt;div class="ya-bubble"&gt;AI 的话&lt;/div&gt;&lt;/div&gt;
 * &lt;div class="ya-time"&gt;14:03&lt;/div&gt;
 * </pre>
 *
 * <p>左右靠行容器的 {@code justify-content} 分（{@code ya-self} 靠右、{@code ya-other} 靠左）。
 * 气泡宽度由 {@link BubbleSizing} 算成裸 px 写进内联 {@code width}（G-AICORE-65）：
 * AUI 1.3.2 的折行宽只认显式 {@code width}，只写 {@code max-width} 的话文字会在整行宽处折、
 * 画到气泡圆角外面。没有头像——主人点名不要。</p>
 *
 * <p>{@code ya-self} / {@code ya-other} <b>只出现在行容器上</b>，一条消息各一次：
 * 气泡上也挂一遍的话「数出现次数」那条门禁（G-AICORE-56）就会翻倍。</p>
 *
 * <h2>时间分隔（G-AICORE-55）</h2>
 *
 * <p>相邻两条消息（历史里的顺序，不含工具记录与待发那条）时间差<b>超过</b> 5 分钟才在中间插一条
 * 居中的 {@code ya-time}，格式 {@code HH:mm}。时间戳为 0（不知道时间的老条目 / 回放）
 * 一律不参与判定，也就不会有时间行。</p>
 */
public final class ChatLogHtml {

    /** 时间分隔阈值：间隔超过这么久才插一条时间（毫秒）。 */
    static final long TIME_GAP_MILLIS = 5 * 60 * 1000L;

    /** 时间行格式：{@code HH:mm}，24 小时制（跟微信 / 豆包一致）。 */
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    /**
     * 玩家气泡与照片的宽度上限占「消息区内容宽」的比例。
     *
     * <p>和 {@code chat.css} 里 {@code #ya-log .ya-bubble} 的 {@code max-width: 68%} 是同一个数
     * （CSS 那条只在 Java 还没量到空间时兜底）：气泡最宽就那么多，照片跟着气泡走才不会把气泡顶出去。
     * 两边必须一起改（G-AICORE-60 读 CSS 对账）。</p>
     */
    public static final double BUBBLE_WIDTH_RATIO = 0.68;

    /**
     * AI 气泡的宽度上限占「消息区内容宽」的比例。
     *
     * <p>和 {@code chat.css} 里 {@code #ya-log .ya-row.ya-other .ya-bubble} 的 {@code max-width: 86%}
     * 是同一个数（G-AICORE-66 对账）。AI 的回答通常比玩家长，给宽一点少折几行。</p>
     */
    public static final double OTHER_BUBBLE_WIDTH_RATIO = 0.86;

    /** 照片高度上限占「日志区可视高度」的比例：一张竖照片再高就把历史挤出视野了。 */
    public static final double LOG_HEIGHT_RATIO = 0.60;

    private ChatLogHtml() {
    }

    /** 兼容旧调用：没有待发图片。 */
    public static String build(List<YumoAiHistory.Entry> snapshot,
                               String pendingUser,
                               String errorText,
                               String liveText,
                               List<ToolCallLog.Entry> tools,
                               String emptyHint) {
        return build(snapshot, pendingUser, null, errorText, liveText, tools, emptyHint);
    }

    /**
     * 整块消息区 HTML。
     *
     * <p>插入规则：历史第 {@code i} 条之前，先画所有 {@code anchor == i} 的工具记录；
     * 剩下的（{@code anchor >= size}，也就是本轮正在跑的）排在待发用户消息后面。</p>
     *
     * <p>计划状态（待确认 / 已确认 / 已取消 / 处理失败）只在计划卡和详情面板里显示，
     * 消息区不再打「计划已确认」这类回执 —— 所以这里没有 notice 参数。</p>
     *
     * @param pendingImage 正在发的那张截图的相对路径，没有就 {@code null}
     */
    public static String build(List<YumoAiHistory.Entry> snapshot,
                               String pendingUser,
                               String pendingImage,
                               String errorText,
                               String liveText,
                               List<ToolCallLog.Entry> tools,
                               String emptyHint) {
        return build(snapshot, pendingUser, pendingImage, errorText, liveText, tools, emptyHint,
                PhotoSizing.NONE);
    }

    /**
     * 整块消息区 HTML，照片带上显式尺寸。
     *
     * <p>尺寸按 {@code photos} 算好写进 {@code <img style="width:..;height:..">}：
     * AUI 1.3.2 不按固有比例解 {@code height:auto}，靠 CSS 只会画出一条扁条（G-AICORE-57）。
     * {@code photos} 量不到可用空间时（面板刚开、还没排版）退回不带尺寸的 {@code <img>}，
     * 下一轮量到了指纹会变、自然重画。</p>
     */
    public static String build(List<YumoAiHistory.Entry> snapshot,
                               String pendingUser,
                               String pendingImage,
                               String errorText,
                               String liveText,
                               List<ToolCallLog.Entry> tools,
                               String emptyHint,
                               PhotoSizing photos) {
        return build(snapshot, pendingUser, pendingImage, errorText, liveText, tools, emptyHint,
                photos, BubbleSizing.NONE);
    }

    /**
     * 整块消息区 HTML，气泡带显式宽度。
     *
     * <p>{@code bubbles} 是 Java 侧量到的可用空间 + 文本度量，{@code inlineStyle} 会算出
     * 「按内容收缩、最多顶到上限」的裸 px 写进气泡。量不到时退回 CSS 的 {@code max-width} 兜底，
     * 下一轮量到了指纹会变、自然重画。</p>
     */
    public static String build(List<YumoAiHistory.Entry> snapshot,
                               String pendingUser,
                               String pendingImage,
                               String errorText,
                               String liveText,
                               List<ToolCallLog.Entry> tools,
                               String emptyHint,
                               PhotoSizing photos,
                               BubbleSizing bubbles) {
        List<String> paths = pendingImage == null || pendingImage.isBlank() ? List.of() : List.of(pendingImage);
        return buildWithPhotos(snapshot, pendingUser, paths, errorText, liveText, tools, emptyHint, photos, bubbles);
    }

    static String buildWithPhotos(List<YumoAiHistory.Entry> snapshot,
                               String pendingUser,
                               List<String> pendingImages,
                               String errorText,
                               String liveText,
                               List<ToolCallLog.Entry> tools,
                               String emptyHint,
                               PhotoSizing photos,
                               BubbleSizing bubbles) {
        PhotoSizing sizing = photos == null ? PhotoSizing.NONE : photos;
        BubbleSizing widths = bubbles == null ? BubbleSizing.NONE : bubbles;
        List<YumoAiHistory.Entry> history = snapshot == null ? List.of() : snapshot;
        List<ToolCallLog.Entry> records = tools == null ? List.of() : tools;
        int size = history.size();

        List<ToolCallLog.Entry> tail = new ArrayList<>();
        StringBuilder sb = new StringBuilder(256);

        if (size == 0 && pendingUser == null && pendingImages.isEmpty() && errorText == null
                && records.isEmpty() && (liveText == null || liveText.isEmpty())) {
            sb.append("<div class=\"ya-empty\">").append(emptyHint == null ? "" : emptyHint).append("</div>");
        }

        for (int i = 0; i < size; i++) {
            appendRecordsAt(sb, records, i);
            YumoAiHistory.Entry e = history.get(i);
            if (showsTime(history, i)) {
                sb.append("<div class=\"ya-time\">").append(formatTime(e.timeMillis)).append("</div>");
            }
            if (e.user) {
                appendUserBubbleHtml(sb, e.text, e.imagePaths, sizing, widths);
            } else {
                appendBubbleHtml(sb, "ya-other", e.text, widths);
            }
        }
        for (ToolCallLog.Entry record : records) {
            if (record.anchor >= size) {
                tail.add(record);
            }
        }
        if (pendingUser != null || !pendingImages.isEmpty()) {
            appendUserBubbleHtml(sb, pendingUser, pendingImages, sizing, widths);
        }
        for (ToolCallLog.Entry record : tail) {
            sb.append(record.html());
        }
        if (errorText != null) {
            sb.append("<div class=\"ya-row ya-notice\">")
                    .append("<div class=\"ya-bubble ya-error\"").append(bubbleStyle(widths, errorText, false)).append('>')
                    .append(bubbleText(errorText))
                    .append("</div></div>");
        }
        if (liveText != null && !liveText.isEmpty()) {
            // 流式那条不是「已定的 AI 消息」：行容器不挂 ya-other，
            // 免得把 G-AICORE-56 的「ya-other 次数 == assistant 条数」带偏。
            sb.append("<div class=\"ya-row ya-live-row\">")
                    .append("<div id=\"ya-live\" class=\"ya-bubble ya-live\"")
                    .append(bubbleStyle(widths, liveText, false)).append('>')
                    .append(bubbleText(liveText))
                    .append("</div></div>");
        }
        return sb.toString();
    }

    /** 兼容旧调用：没有待发图片。 */
    public static String key(List<YumoAiHistory.Entry> snapshot,
                             String pendingUser,
                             String errorText,
                             ToolCallLog log) {
        return key(snapshot, pendingUser, null, errorText, log);
    }

    /**
     * 消息区的内容指纹：这一串变了才重画 DOM。
     *
     * <p>比原来的版本多带工具记录指纹（条数 + 每行的状态）和<b>全部图片路径</b>：
     * 同样的 caption 连发两张照片时，只比最后一条文本会漏判，第二张图就画不出来。</p>
     */
    public static String key(List<YumoAiHistory.Entry> snapshot,
                             String pendingUser,
                             String pendingImage,
                             String errorText,
                             ToolCallLog log) {
        return key(snapshot, pendingUser, pendingImage, errorText, log, PhotoSizing.NONE);
    }

    /**
     * 消息区的内容指纹（带照片可用空间）。
     *
     * <p>照片尺寸是由可用空间算出来的，面板换形态、窗口缩放都会让它变；
     * {@code photos.key()} 不进指纹的话，空间变了 DOM 不重建，照片就停在旧尺寸上。</p>
     */
    public static String key(List<YumoAiHistory.Entry> snapshot,
                             String pendingUser,
                             String pendingImage,
                             String errorText,
                             ToolCallLog log,
                             PhotoSizing photos) {
        return key(snapshot, pendingUser, pendingImage, errorText, log, photos, BubbleSizing.NONE);
    }

    /**
     * 消息区的内容指纹（带照片可用空间与气泡宽度）。
     *
     * <p>照片尺寸和气泡宽度都是由可用空间算出来的，面板换形态、窗口缩放都会让它变；
     * 这两项不进指纹的话，空间变了 DOM 不重建，照片停在旧尺寸、气泡停在旧折行宽上。</p>
     */
    public static String key(List<YumoAiHistory.Entry> snapshot,
                             String pendingUser,
                             String pendingImage,
                             String errorText,
                             ToolCallLog log,
                             PhotoSizing photos,
                             BubbleSizing bubbles) {
        List<YumoAiHistory.Entry> history = snapshot == null ? List.of() : snapshot;
        StringBuilder images = new StringBuilder();
        for (YumoAiHistory.Entry e : history) {
            images.append('\u0002').append(String.join("\u0003", e.imagePaths));
        }
        String lastText = history.isEmpty() ? "" : history.get(history.size() - 1).text;
        return history.size()
                + "\u0001" + lastText
                + "\u0001" + pendingUser
                + "\u0001" + (pendingImage == null ? "" : pendingImage)
                + "\u0001" + images
                + "\u0001" + errorText
                + "\u0001" + (log == null ? "" : log.fingerprint())
                + "\u0001" + (photos == null ? "" : photos.key())
                + "\u0001" + (bubbles == null ? "" : bubbles.key());
    }

    /**
     * 第 {@code index} 条消息前面要不要画时间行。
     *
     * <p>规矩：跟<b>上一条历史消息</b>相隔超过 5 分钟才画，第一条不画（上面没有「上一条」），
     * 任一方时间戳为 0 也不画。所以同一分钟里连发的几条只会在组头出现一次时间。</p>
     */
    static boolean showsTime(List<YumoAiHistory.Entry> history, int index) {
        if (index <= 0 || index >= history.size()) {
            return false;
        }
        long now = history.get(index).timeMillis;
        long previous = history.get(index - 1).timeMillis;
        if (now <= 0 || previous <= 0) {
            return false;
        }
        return now - previous > TIME_GAP_MILLIS;
    }

    /** 时间行文字：{@code HH:mm}，按本机时区（玩家看到的钟点就是自己系统的钟点）。 */
    static String formatTime(long timeMillis) {
        return TIME_FORMAT.format(Instant.ofEpochMilli(timeMillis).atZone(ZoneId.systemDefault()));
    }

    private static void appendRecordsAt(StringBuilder sb, List<ToolCallLog.Entry> records, int index) {
        for (ToolCallLog.Entry record : records) {
            if (record.anchor == index) {
                sb.append(record.html());
            }
        }
    }

    /**
     * 玩家那一行：行容器靠右，里面是气泡。
     *
     * <p>有图就先画图再画字（图在上、字在下）：caption 为空只输出 {@code <img>}，
     * 不生成空文字节点（G-AICORE-48）；图加载不出来时有 alt 文案和边框占位，不会留一片空白。</p>
     *
     * <p>图片盒尺寸按原图比例算好写成内联 {@code width/height}（G-AICORE-57）：
     * AUI 1.3.2 不会替 {@code height:auto} 解固有比例，只靠 CSS 会画成扁条。
     * 读不到原图尺寸时就不写——宁可尺寸由样式表兜，也不编一个比例。</p>
     */
    private static void appendUserBubbleHtml(StringBuilder sb, String text, List<String> paths,
                                             PhotoSizing photos, BubbleSizing bubbles) {
        if (paths.isEmpty()) {
            appendBubbleHtml(sb, "ya-self", text, bubbles);
            return;
        }
        sb.append("<div class=\"ya-row ya-self\"><div class=\"ya-bubble ya-photo-bubble\">");
        boolean pairs = paths.size() > 1 && photos != null && photos.maxWidth() >= 48;
        PhotoSizing cell = pairs ? photos.halfRow() : photos;
        int widest = pairs ? photos.maxWidth() : 0;
        for (int i = 0; i < paths.size(); i++) {
            if (pairs && i % 2 == 0) {
                sb.append("<div class=\"ya-photo-pair\" style=\"width:").append(widest).append("px\">");
            }
            String imagePath = paths.get(i);
            PhotoSizing.Box box = cell == null ? null : cell.box(imagePath);
            sb.append("<img class=\"ya-photo\" src=\"")
                    .append(YumoAiInlineHtml.toHtml(imagePath)).append("\" alt=\"照片加载失败\"");
            if (box != null) {
                widest = Math.max(widest, box.width());
                sb.append(" style=\"").append(box.inlineStyle()).append('"');
            }
            sb.append('>');
            if (pairs && (i % 2 == 1 || i == paths.size() - 1)) sb.append("</div>");
        }
        String caption = text == null ? "" : text;
        if (!caption.isEmpty()) {
            // 照片气泡自己没写宽度（宽度由图片撑开），caption 不钉宽度就会按日志整行宽折、跑出图片右边。
            // 有图尺寸就跟图同宽，量不到就退回气泡上限（G-AICORE-65）。
            int captionWidth = widest > 0 ? widest : bubbleWidth(bubbles, caption, true);
            sb.append("<div class=\"ya-photo-caption\"");
            if (captionWidth > 0) {
                sb.append(" style=\"width:").append(captionWidth).append("px\"");
            }
            sb.append('>')
                    .append(bubbleText(caption))
                    .append("</div>");
        }
        sb.append("</div></div>");
    }

    /**
     * 一行消息：行容器带 {@code side}（{@code ya-self} / {@code ya-other} / {@code ya-notice}），
     * 气泡在行里，宽度由 {@link BubbleSizing} 算成内联 {@code width}（G-AICORE-65）。
     */
    private static void appendBubbleHtml(StringBuilder sb, String side, String text, BubbleSizing bubbles) {
        sb.append("<div class=\"ya-row ").append(side).append("\">")
                .append("<div class=\"ya-bubble\"").append(bubbleStyle(bubbles, text, "ya-self".equals(side))).append('>')
                .append(bubbleText(text))
                .append("</div></div>");
    }

    /** 气泡的内联样式属性片段（带前导空格）；算不出宽度时是空串。 */
    private static String bubbleStyle(BubbleSizing bubbles, String text, boolean self) {
        int width = bubbleWidth(bubbles, text, self);
        return width > 0 ? " style=\"width:" + width + "px\"" : "";
    }

    /** 气泡该用多宽（裸 px）；算不出就是 0，由样式的 {@code max-width} 兜底。 */
    private static int bubbleWidth(BubbleSizing bubbles, String text, boolean self) {
        BubbleSizing sizing = bubbles == null ? BubbleSizing.NONE : bubbles;
        return sizing.widthPx(text == null ? "" : text, self);
    }

    /**
     * 气泡里的文本：先按 {@link YumoAiInlineHtml} 转义（{@code **} → {@code <strong>}），
     * 再把硬换行换成 {@code <br>}。
     *
     * <p>CSS 里气泡的 {@code white-space} 是 {@code normal}（G-AICORE-65 换掉 {@code pre-wrap} 的理由：
     * {@code pre-wrap} 在 AUI 里会把模板空白也保留成空格），{@code normal} 会把 {@code \n}
     * 折成空格 —— AUI 支持 {@code <br>}（{@code dom/InnerText} 与 {@code parser/HTML} 都把 br 当 void 元素），
     * 所以硬换行要在 HTML 层补回来。</p>
     */
    static String bubbleText(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return YumoAiInlineHtml.toHtml(text).replace("\r\n", "\n").replace("\n", "<br>");
    }
}
