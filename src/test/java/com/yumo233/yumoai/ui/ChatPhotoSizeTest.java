package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yumo233.yumoai.core.PhotoStore;
import com.yumo233.yumoai.model.PngSize;
import com.yumo233.yumoai.core.YumoAiHistory;

/**
 * G-AICORE-57 / 58 / 59 / 60：聊天照片按<b>原图比例</b>出尺寸。
 *
 * <p>背景：1.1.7 真机上 1.6:1 的截图被画成 173×36 的扁条 —— AUI 1.3.2 不会替
 * {@code height:auto} 按固有比例解高度，图片盒高就塌到 {@code min-height}。
 * 现在尺寸在生成 HTML 时算好、写进 {@code <img style="width:..;height:..">}：</p>
 * <ul>
 *   <li><b>G57</b> 比例 —— 1600×1000 的图在任意可用空间下宽高比都是 1.6；</li>
 *   <li><b>G58</b> 小图不放大 —— 原图比可用空间小时按原尺寸画；</li>
 *   <li><b>G59</b> 双上限 —— 宽 ≤ 气泡可用宽、高 ≤ 日志区可视高的六成，取小的缩放比夹紧；</li>
 *   <li><b>G60</b> 真文件 + 指纹 + 样式对账 —— PNG 头读得出真尺寸；读不到就不写尺寸；
 *       可用空间变了指纹要变（否则换了形态照片停在旧尺寸）。</li>
 * </ul>
 *
 * <p>这里全走 {@link PhotoSizing} 的纯函数入口（尺寸来源是假的），只有 G60 落盘读真 PNG。</p>
 */
class ChatPhotoSizeTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";
    private static final String IMAGE = "photos/shot-1-1.png";

    private static final Pattern INLINE_SIZE =
            Pattern.compile("style=\"width:(\\d+)px;height:(\\d+)px\"");

    // ------------------------------------------------------------ 工具

    /** 假的原图尺寸来源：不碰磁盘。 */
    private static PhotoSizing sizing(int maxWidth, int maxHeight, int naturalWidth, int naturalHeight) {
        return PhotoSizing.of(maxWidth, maxHeight, path -> new PngSize.Size(naturalWidth, naturalHeight));
    }

    /** 一条带图消息（caption 为空，只出 {@code <img>}）。 */
    private static YumoAiHistory photoHistory() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("", IMAGE);
        return h;
    }

    private static String photoHtml(PhotoSizing photos) {
        return ChatLogHtml.build(photoHistory().snapshot(), null, null, "", "", List.of(), "", photos);
    }

    /** 从 HTML 里抠出 {@code <img>} 的内联尺寸；没有内联尺寸时返回 {@code null}。 */
    private static PhotoSizing.Box inlineBox(String html) {
        Matcher m = INLINE_SIZE.matcher(html);
        if (!m.find()) {
            return null;
        }
        return new PhotoSizing.Box(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
    }

    // ------------------------------------------------------------ G57：比例

    @Test
    @DisplayName("G57：1600×1000 的图，HTML 里写出来的宽高比是 1.6")
    void widePhotoKeepsItsAspect() {
        String html = photoHtml(sizing(228, 143, 1600, 1000));

        PhotoSizing.Box box = inlineBox(html);
        assertNotNull(box, "带图消息必须写显式尺寸（不然 AUI 又画成扁条）：" + html);
        assertEquals(1.6, box.aspect(), 0.01, "宽高比要等于原图 1.6：" + box);
        assertEquals(228, box.width(), "横向顶到气泡可用宽：" + box);
        assertEquals(143, box.height(), "高度跟着原比例推出来，不是塌到 min-height：" + box);
        assertTrue(html.contains("<img class=\"ya-photo\" src=\"" + IMAGE + "\" alt=\"照片加载失败\" style="),
                "尺寸写在 img 自己的 style 上：" + html);
    }

    @Test
    @DisplayName("G57：一张方图（1000×1000）在横长的空间里仍是正方形")
    void squarePhotoStaysSquare() {
        PhotoSizing.Box box = inlineBox(photoHtml(sizing(228, 500, 1000, 1000)));
        assertNotNull(box);
        assertEquals(1.0, box.aspect(), 0.01, "方图不许被拉成长方形：" + box);
        assertEquals(228, box.width(), box.toString());
        assertEquals(228, box.height(), box.toString());
    }

    @Test
    @DisplayName("G57：竖图（800×1200）在被高度夹住时比例也不变")
    void portraitPhotoKeepsItsAspect() {
        PhotoSizing.Box box = inlineBox(photoHtml(sizing(228, 143, 800, 1200)));
        assertNotNull(box);
        assertEquals(800.0 / 1200.0, box.aspect(), 0.01, "竖图比例要保持：" + box);
        assertEquals(143, box.height(), "竖图先顶到高度上限：" + box);
        assertTrue(box.width() <= 228, "宽度不许超过气泡可用宽：" + box);
    }

    // ------------------------------------------------------------ G58：小图不放大

    @Test
    @DisplayName("G58：200×120 的小图按原尺寸画，不放大")
    void smallPhotoIsNotUpscaled() {
        PhotoSizing.Box box = inlineBox(photoHtml(sizing(228, 143, 200, 120)));
        assertNotNull(box);
        assertEquals(200, box.width(), "小图不放大：" + box);
        assertEquals(120, box.height(), "小图不放大：" + box);
        assertEquals(200.0 / 120.0, box.aspect(), 0.01, "比例仍是原图的：" + box);
    }

    @Test
    @DisplayName("G58：正好等于可用空间的小图也不放大")
    void photoExactlyFillingTheSpaceIsUntouched() {
        PhotoSizing.Box box = inlineBox(photoHtml(sizing(228, 143, 228, 143)));
        assertNotNull(box);
        assertEquals(new PhotoSizing.Box(228, 143), box);
    }

    // ------------------------------------------------------------ G59：双上限

    @Test
    @DisplayName("G59：宽高两个上限都压住（长竖图取小的缩放比）")
    void bothCapsApplyWithTheSmallerScale() {
        PhotoSizing photos = sizing(228, 143, 1600, 2000);
        PhotoSizing.Box box = inlineBox(photoHtml(photos));
        assertNotNull(box);
        assertEquals(143, box.height(), "高度顶到上限（60% 日志区）：" + box);
        assertTrue(box.width() <= 228, "宽度也在上限之内：" + box);
        assertEquals(1600.0 / 2000.0, box.aspect(), 0.02, "夹紧后比例不变：" + box);

        // 逐步核对：两个上限都真的成了边界，没有谁被放过。
        assertEquals(228, photos.maxWidth());
        assertEquals(143, photos.maxHeight());
    }

    @Test
    @DisplayName("G59：可用空间相同就得到相同尺寸；空间变了尺寸必须跟着变")
    void boxFollowsTheAvailableSpace() {
        PhotoSizing wide = sizing(228, 143, 1600, 1000);
        PhotoSizing narrow = sizing(150, 143, 1600, 1000);

        PhotoSizing.Box a = wide.box(IMAGE);
        assertEquals(a, wide.box(IMAGE), "同样输入必须同样输出（纯函数）");
        PhotoSizing.Box b = narrow.box(IMAGE);
        assertNotEquals(a, b, "气泡变窄了尺寸就要跟着小：");
        assertEquals(150, b.width(), "窄空间下宽度顶到上限：" + b);
        assertTrue(b.height() < a.height(), "高度随比例一起缩：" + b);
    }

    // ------------------------------------------------------------ G60：真 PNG + 指纹 + 样式对账

    @Test
    @DisplayName("G60：PhotoStore 从 PNG 头读出 1600×1000 的原图尺寸")
    void storeReadsPngHeader(@TempDir Path gameDir) throws IOException {
        Path dir = PhotoStore.photosDir(gameDir);
        Files.createDirectories(dir);
        writePng(dir.resolve("shot-1-1.png"), 1600, 1000);

        PngSize.Size size = PhotoStore.sizeOf(gameDir, IMAGE);
        assertNotNull(size, "写进去的 PNG 必须读得出尺寸");
        assertEquals(1600, size.width(), "读的是 PNG 头里的宽，不是文件大小");
        assertEquals(1000, size.height(), "读的是 PNG 头里的高");
        assertEquals(1.6, size.aspect(), 0.001, "宽高比 1.6");

        // 历史里存的是 photos/xxx.png；写成绝对路径也要能认（只取文件名）。
        assertEquals(size, PhotoStore.sizeOf(gameDir, dir.resolve("shot-1-1.png").toString()));
    }

    @Test
    @DisplayName("G60：读不到原图就不写尺寸——宁可交给样式表，也不编一个比例")
    void missingIntrinsicSizeWritesNoInlineStyle(@TempDir Path gameDir) throws IOException {
        // 文件不存在
        assertNull(PhotoStore.sizeOf(gameDir, IMAGE), "文件不在就是 null");
        // 文件在，但不是 PNG（截图链路出问题落了个空文件 / 半截文件）
        Path dir = PhotoStore.photosDir(gameDir);
        Files.createDirectories(dir);
        Files.write(dir.resolve("shot-1-1.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G'});
        assertNull(PhotoStore.sizeOf(gameDir, IMAGE), "截断的 PNG 也算读不到");
        Files.writeString(dir.resolve("shot-1-1.png"), "not a png");
        assertNull(PhotoStore.sizeOf(gameDir, IMAGE), "不是 PNG 就算读不到");

        // 界面那侧：来源读不到就不写 style，退回不带尺寸的 <img>。
        PhotoSizing blind = PhotoSizing.of(228, 143, path -> null);
        String html = photoHtml(blind);
        assertNull(inlineBox(html), "读不到原图尺寸时不许写内联尺寸：" + html);
        assertTrue(html.contains("<img class=\"ya-photo\" src=\"" + IMAGE + "\" alt=\"照片加载失败\">"),
                "退回最朴素的 img：" + html);
    }

    @Test
    @DisplayName("G60：没量到可用空间（面板刚开）也不写尺寸，等下一轮")
    void unmeasuredSpaceWritesNoInlineStyle() {
        assertFalse(PhotoSizing.NONE.measured(), "NONE 就是没量到");
        assertNull(PhotoSizing.NONE.box(IMAGE), "没量到空间就没尺寸");
        assertEquals("", PhotoSizing.NONE.key(), "没量到时指纹占位为空");
        assertNull(inlineBox(photoHtml(PhotoSizing.NONE)), "没量到时 HTML 里也不该有尺寸");

        // 宽或高 ≤ 0 也当没量到（面板还没排版时 getClientWidth 会返 0）。
        assertFalse(PhotoSizing.of(0, 143, p -> new PngSize.Size(1600, 1000)).measured());
        assertFalse(PhotoSizing.of(228, 0, p -> new PngSize.Size(1600, 1000)).measured());
        assertFalse(PhotoSizing.of(228, 143, null).measured(), "没有尺寸来源也当没量到");
    }

    @Test
    @DisplayName("G60：可用空间进了内容指纹——空间变了 DOM 才会重画")
    void availableSpaceIsPartOfTheLogKey() {
        YumoAiHistory h = photoHistory();
        String wide = ChatLogHtml.key(h.snapshot(), null, null, "", null, sizing(228, 143, 1600, 1000));
        String narrow = ChatLogHtml.key(h.snapshot(), null, null, "", null, sizing(150, 143, 1600, 1000));
        String again = ChatLogHtml.key(h.snapshot(), null, null, "", null, sizing(228, 143, 1600, 1000));

        assertNotEquals(wide, narrow, "可用空间变了，指纹必须变，否则照片停在旧尺寸上");
        assertEquals(wide, again, "空间没变就不许乱重建（每帧重写 DOM 会闪）");
    }

    @Test
    @DisplayName("G60：Java 的 68% 和 chat.css 的 max-width: 68% 是同一个数")
    void bubbleRatioMatchesTheStylesheet() {
        String css = read(CHAT_CSS);
        Matcher m = Pattern.compile("max-width:\\s*([0-9.]+)%").matcher(blockAfter(css, "#ya-log .ya-bubble {"));
        assertTrue(m.find(), "chat.css 里找不到气泡的 max-width 百分比");
        double cssRatio = Double.parseDouble(m.group(1)) / 100.0;
        assertEquals(cssRatio, ChatLogHtml.BUBBLE_WIDTH_RATIO, 1e-9,
                "照片宽度上限必须等于气泡宽度上限（改一边就得改另一边）");

        String photo = ChatWechatLayoutTest.stripComments(blockAfter(css, "#ya-log .ya-photo {"));
        assertNotNull(photo, "chat.css 里要有 #ya-log .ya-photo 规则块");
        assertFalse(photo.contains("height: auto"),
                "height:auto 在 AUI 1.3.2 下就是扁条的根因，尺寸改由 HTML 内联给：" + photo);
        assertTrue(photo.contains("max-width: 100%"), "图片不许顶出气泡：" + photo);
        assertFalse(photo.contains("max-height"), "不许写死高度上限（长图会被截扁）：" + photo);
        assertFalse(photo.contains("object-fit: cover"), "不许裁切：" + photo);
    }

    // ------------------------------------------------------------ 工具

    /** 落一张真 PNG（内容随意，只要头里的宽高对）。 */
    private static void writePng(Path file, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        assertTrue(ImageIO.write(image, "png", file.toFile()), "测试用的 PNG 没写出来");
    }

    private static String read(String resource) {
        try (InputStream in = ChatPhotoSizeTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "缺少资源 " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("读不到 " + resource, e);
        }
    }

    /** 取 `header { ... }` 里的块内容（按花括号配对）。 */
    private static String blockAfter(String css, String header) {
        int at = css.indexOf(header);
        assertTrue(at >= 0, "chat.css 里找不到 " + header);
        int open = css.indexOf('{', at);
        assertTrue(open >= 0, header + " 后面没有花括号");
        int depth = 0;
        for (int i = open; i < css.length(); i++) {
            char c = css.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return css.substring(open + 1, i);
                }
            }
        }
        throw new AssertionError(header + " 的花括号没闭合");
    }
}