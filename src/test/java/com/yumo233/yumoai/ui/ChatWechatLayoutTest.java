package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.core.YumoAiHistory;

/**
 * G-AICORE-53 / 54 / 55 / 56：聊天界面的布局（豆包 / 通义千问 / 腾讯元宝桌面端那种）。
 *
 * <p>四道门禁各管一层，互不重叠：</p>
 * <ul>
 *   <li><b>G53</b> 结构 —— 玩家消息在 {@code .ya-row.ya-self} 里、AI 在 {@code .ya-row.ya-other} 里，
 *       一条消息一个行容器（靠右 / 靠左交给行容器的 {@code justify-content}）；</li>
 *   <li><b>G54</b> 图片 —— 带图消息出 {@code <img class="ya-photo">}，宽度上限 68% 落在气泡上
 *       （图片是气泡里的 100%），旧的通栏气泡类（{@code ya-msg / ya-photo-msg / ya-user / ya-ai}）彻底没了；</li>
 *   <li><b>G55</b> 时间 —— 相邻消息相差不超过 5 分钟不画，超过 5 分钟画一条居中的 {@code HH:mm}；</li>
 *   <li><b>G56</b> 计数 —— 41 条消息时 {@code ya-self} 次数 == 玩家条数、{@code ya-other} == AI 条数。</li>
 * </ul>
 *
 * <p>门禁之外还有一组 CSS 读数：颜色 / 圆角 / 内外边距 / 行高都按工单上写死的值核一遍，
 * 免得改样式时「看着还行」就悄悄跑偏。</p>
 */
class ChatWechatLayoutTest {

    private static final String CHAT_CSS = "/yumoai-ai/pages/chat.css";

    private static final long MINUTE = 60_000L;

    // ------------------------------------------------------------ G53：左右分侧

    @Test
    @DisplayName("G53：玩家消息在 ya-row ya-self 里，AI 消息在 ya-row ya-other 里")
    void userAndAssistantGetTheirOwnRow() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("左边种点小麦");
        h.addAssistant("好，先围一圈栅栏。");

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");

        assertTrue(html.contains("<div class=\"ya-row ya-self\"><div class=\"ya-bubble\">左边种点小麦</div></div>"),
                "玩家消息要裹在自己的行容器里（靠右）：" + html);
        assertTrue(html.contains("<div class=\"ya-row ya-other\"><div class=\"ya-bubble\">好，先围一圈栅栏。</div></div>"),
                "AI 消息要裹在自己的行容器里（靠左）：" + html);
        assertFalse(html.contains("ya-msg"), "旧的通栏气泡类不该再出现：" + html);
    }

    @Test
    @DisplayName("G53：文字气泡不带自己的宽度（照片的显式尺寸是另一条门禁，见 G57）")
    void bubbleDoesNotCarryItsOwnWidth() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("在吗");
        h.addAssistant("在。");
        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");

        // 气泡自己带 width 就等于通栏色块，这次的丑就是从那儿来的（照片的内联尺寸不在这一条管）。
        assertFalse(html.contains("style="), "文字气泡不许带内联宽度/样式：" + html);
        assertEquals(2, count(html, "<div class=\"ya-row "), "两条消息 = 两个行容器：" + html);
        assertEquals(2, count(html, "<div class=\"ya-bubble\">"), "两条消息 = 两个气泡：" + html);
    }

    @Test
    @DisplayName("G53：行容器靠右/靠左是真的在 CSS 里分开写的，不是靠气泡自己 margin")
    void rowsAreAlignedByJustifyContent() {
        String css = read(CHAT_CSS);
        String row = blockAfter(css, "#ya-log .ya-row {", CHAT_CSS);
        assertNotNull(row, "chat.css 里要有 #ya-log .ya-row 规则块");
        assertTrue(row.contains("display: flex"), "行容器得是 flex：" + row);
        assertTrue(row.contains("width: 100%"), "行容器得吃满消息区宽度，否则靠右靠左都无从谈起：" + row);
        assertTrue(row.contains("justify-content: flex-start"), "默认（AI）靠左：" + row);

        String self = blockAfter(css, "#ya-log .ya-row.ya-self {", CHAT_CSS);
        assertNotNull(self, "chat.css 里要有 #ya-log .ya-row.ya-self 规则块");
        assertTrue(self.contains("justify-content: flex-end"), "玩家消息靠右：" + self);
    }

    // ------------------------------------------------------------ G54：图片

    @Test
    @DisplayName("G54：带图消息输出 <img class=\"ya-photo\">，宽度上限 68% 落在气泡上")
    void photoFillsBubbleAndBubbleIsCapped() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("这是哪儿", "photos/shot-7-1.png");
        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");

        assertTrue(html.contains("<img class=\"ya-photo\" src=\"photos/shot-7-1.png\" alt=\"照片加载失败\">"), html);
        assertFalse(html.contains("ya-msg"), "旧的通栏容器类不该再出现：" + html);
        assertFalse(html.contains("ya-photo-msg"), "旧的图片通栏类不该再出现：" + html);

        String css = read(CHAT_CSS);
        String bubble = blockAfter(css, "#ya-log .ya-bubble {", CHAT_CSS);
        assertNotNull(bubble, "chat.css 里要有 #ya-log .ya-bubble 规则块");
        assertTrue(bubble.contains("max-width: 68%"), "气泡宽度上限 68%：" + bubble);

        String photo = blockAfter(css, "#ya-log .ya-photo {", CHAT_CSS);
        assertNotNull(photo, "chat.css 里要有 #ya-log .ya-photo 规则块");
        String photoDecl = stripComments(photo);
        assertTrue(photoDecl.contains("max-width: 100%"), "图片在气泡里填满可用宽度：" + photo);
        // 尺寸不归 CSS 管了：AUI 1.3.2 不替 height:auto 解固有比例，靠它就是 1.1.7 那条扁条。
        // 宽高由 HTML 内联 style 显式给，见 G-AICORE-57（ChatPhotoSizeTest）。
        assertFalse(photoDecl.contains("height: auto"), "图片高度由 HTML 给，样式表里不许再写 height:auto：" + photo);
        assertFalse(photoDecl.contains("max-height"), "不许再给图片写死高度上限（160px 那套会把长图截扁）：" + photo);
        // object-fit: contain 留着当兜底：内联尺寸比气泡还宽时（旧历史 + 窗口缩小）按比例收窄不变形；
        // 但 cover 是裁切，不许用。
        assertFalse(photoDecl.contains("object-fit: cover"), "不许用 object-fit 裁切：" + photo);

        // 图片气泡内边距归零，图才真的贴满气泡；图与字之间靠 caption 的 padding-top: 6px。
        String photoBubble = blockAfter(css, "#ya-log .ya-bubble.ya-photo-bubble {", CHAT_CSS);
        assertNotNull(photoBubble, "chat.css 里要有 #ya-log .ya-bubble.ya-photo-bubble 规则块");
        assertTrue(photoBubble.contains("padding: 0"), "图片气泡内边距归零：" + photoBubble);
        assertTrue(photoBubble.contains("flex-direction: column"), "图片与文案应分别占高");
        assertFalse(photoBubble.contains("overflow: hidden"), "多行文案的末尾应保持可见");

        String caption = blockAfter(css, "#ya-log .ya-photo-caption {", CHAT_CSS);
        assertNotNull(caption, "chat.css 里要有 #ya-log .ya-photo-caption 规则块");
        assertTrue(caption.contains("padding: 6px"), "图在上、字在下，中间隔 6px：" + caption);
    }

    @Test
    @DisplayName("G54：旧的通栏气泡选择器全清掉了（.ya-msg / ya-user / ya-ai / ya-photo-msg）")
    void oldBubbleSelectorsAreGone() {
        String css = read(CHAT_CSS);
        for (String dead : List.of(".ya-msg", "ya-photo-msg", ".ya-user", ".ya-ai ")) {
            assertFalse(css.contains(dead), "chat.css 里不该再留着旧选择器 " + dead);
        }
    }

    // ------------------------------------------------------------ G55：时间分隔

    @Test
    @DisplayName("G55：相差不到 5 分钟不画时间行")
    void shortGapDrawsNoTimeRow() {
        YumoAiHistory h = new YumoAiHistory();
        long base = at(14, 0);
        h.addUser("早上好", null, base);
        h.addAssistant("早。", base + 4 * MINUTE);

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        assertFalse(html.contains("ya-time"), "4 分钟不到 5 分钟，不该有时间行：" + html);
    }

    @Test
    @DisplayName("G55：正好 5 分钟也不算超时（判据是「超过」）")
    void exactlyFiveMinutesDrawsNoTimeRow() {
        YumoAiHistory h = new YumoAiHistory();
        long base = at(14, 0);
        h.addUser("先挖个坑", null, base);
        h.addAssistant("挖好了。", base + 5 * MINUTE);

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        assertFalse(html.contains("ya-time"), "正好 5 分钟不画（超过才画）：" + html);
    }

    @Test
    @DisplayName("G55：超过 5 分钟画一条居中的 HH:mm")
    void longGapDrawsOneTimeRow() {
        YumoAiHistory h = new YumoAiHistory();
        long base = at(14, 0);
        h.addUser("我去转一圈", null, base);
        h.addAssistant("路上小心。", base + 6 * MINUTE);

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        assertEquals(1, count(html, "<div class=\"ya-time\">"), "6 分钟要画一条时间行：" + html);
        assertTrue(html.contains("<div class=\"ya-time\">14:06</div>"), "格式是 HH:mm：" + html);
        int time = html.indexOf("ya-time");
        assertTrue(html.indexOf("我去转一圈") < time && time < html.indexOf("路上小心。"),
                "时间行要夹在两条消息中间：" + html);

        String css = read(CHAT_CSS);
        String timeRow = blockAfter(css, "#ya-log .ya-time {", CHAT_CSS);
        assertNotNull(timeRow, "chat.css 里要有 #ya-log .ya-time 规则块");
        assertTrue(timeRow.contains("align-self: center"), "时间行居中：" + timeRow);
        assertTrue(timeRow.contains("color: var(--ya-bubble-time)"), "时间行是灰字：" + timeRow);
    }

    @Test
    @DisplayName("G55：同一分钟连发的几条只出一行时间")
    void sameMinuteBurstDrawsTimeOnce() {
        YumoAiHistory h = new YumoAiHistory();
        long base = at(9, 30);
        h.addUser("第一句", null, base);
        h.addAssistant("第一回", base + 5000L);
        h.addUser("第二句", null, base + 9000L);
        h.addAssistant("第二回", base + 20000L);

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        // 第一条不画（上面没有「上一条」），后面几条都在 5 分钟内 —— 整段一条时间行都没有。
        assertEquals(0, count(html, "ya-time"), "同一分钟内连发不该有时间行：" + html);
    }

    @Test
    @DisplayName("G55：分组的第二组才出时间行（第一组组头不画）")
    void secondGroupDrawsItsHeader() {
        YumoAiHistory h = new YumoAiHistory();
        long base = at(8, 5);
        h.addUser("早上第一句", null, base);
        h.addAssistant("嗯。", base + 10_000L);
        h.addUser("十点我回来了", null, at(10, 0));
        h.addAssistant("欢迎回来。", at(10, 0) + 10_000L);

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        assertEquals(1, count(html, "<div class=\"ya-time\">"), "只有第二组的组头画时间：" + html);
        assertTrue(html.contains("<div class=\"ya-time\">10:00</div>"), "组头时间取该组第一条的时刻：" + html);
    }

    @Test
    @DisplayName("G55：不知道时间的条目（timeMillis=0）不参与判定，也不画时间行")
    void unknownTimeNeverDraws() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("老条目");
        h.addAssistant("老回复", System.currentTimeMillis());

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        assertFalse(html.contains("ya-time"), "一方时间未知就不画：" + html);
    }

    // ------------------------------------------------------------ G56：计数

    @Test
    @DisplayName("G56：41 条消息 → ya-self 次数 == 玩家条数、ya-other == AI 条数")
    void fortyOneMessagesKeepOneMarkerPerMessage() {
        YumoAiHistory h = new YumoAiHistory();
        long base = at(12, 0);
        int users = 0;
        int assistants = 0;
        for (int i = 0; i < 41; i++) {
            long when = base + i * MINUTE;
            if (i % 2 == 0) {
                // 每 5 条玩家消息带一张图，顺便把图片行也数进去。
                String image = users % 5 == 0 ? "photos/shot-" + users + "-" + i + ".png" : null;
                h.addUser("玩家第 " + i + " 句", image, when);
                users++;
            } else {
                h.addAssistant("模型第 " + i + " 句", when);
                assistants++;
            }
        }
        assertEquals(41, h.size(), "历史条数不对，后面的计数就没意义了");
        assertEquals(21, users);
        assertEquals(20, assistants);

        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        assertEquals(users, count(html, "ya-self"), "ya-self 次数必须等于玩家条数（每条一次，气泡上不许再挂一遍）");
        assertEquals(assistants, count(html, "ya-other"), "ya-other 次数必须等于 AI 条数");
        assertEquals(41, count(html, "<div class=\"ya-row "), "每条消息一个行容器：" + html);
    }

    @Test
    @DisplayName("G56：待发消息 / 流式中 / 出错这三条都不带偏计数")
    void transientRowsDoNotInflateCounts() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("一");
        h.addAssistant("二");
        String plain = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        String busy = ChatLogHtml.build(h.snapshot(), "三", null, "出错了", "正在说", List.of(), "");

        assertEquals(count(plain, "ya-self") + 1, count(busy, "ya-self"), "待发那一句算一条玩家消息（+1）");
        assertEquals(count(plain, "ya-other"), count(busy, "ya-other"), "流式那条不挂 ya-other，AI 计数不变");
        assertTrue(busy.contains("ya-notice"), "出错那一行单独一类：" + busy);
        assertTrue(busy.contains("ya-live-row"), "流式那条单独一类：" + busy);
    }

    // ------------------------------------------------------------ 样式读数

    @Test
    @DisplayName("样式：暗色磨砂 / 双气泡 / 圆角 / 内外边距按新规格写死")
    void bubbleStyleMatchesTheSpec() {
        String css = read(CHAT_CSS);

        assertEquals("rgba(6, 8, 12, 0.55)", tokenValue(css, "ya-chat-bg"), "消息区近黑半透明底");
        assertEquals("#2a3240", tokenValue(css, "ya-bubble-self"), "玩家气泡深蓝灰");
        assertEquals("#1a1e24", tokenValue(css, "ya-bubble-other"), "AI 气泡深灰");
        assertEquals("#e4e7ec", tokenValue(css, "ya-bubble-ink"), "气泡文字近白");
        assertEquals("10px", tokenValue(css, "ya-bubble-radius"), "气泡圆角 10px");
        assertEquals("4px", tokenValue(css, "ya-bubble-tail"), "靠说话人那一角 4px");
        assertEquals("6px", tokenValue(css, "ya-photo-radius"), "图片圆角 6px");

        String log = blockAfter(css, "#ya-log {", CHAT_CSS);
        assertNotNull(log, "chat.css 里要有 #ya-log 规则块");
        assertTrue(log.contains("background: var(--ya-chat-bg)"), "消息区底色：" + log);
        assertTrue(log.contains("gap: 8px"), "行距 8px：" + log);
        assertTrue(log.contains("padding: 8px"), "首尾/左右内边距 8px：" + log);
        assertTrue(log.contains("flex-direction: column"), "一行一条，纵向排：" + log);

        String bubble = blockAfter(css, "#ya-log .ya-bubble {", CHAT_CSS);
        assertTrue(bubble.contains("padding: 7px 9px"), "气泡内边距 7px 9px：" + bubble);
        assertTrue(bubble.contains("border-radius: var(--ya-bubble-radius)"), "气泡圆角走 token：" + bubble);
        assertTrue(bubble.contains("border: 1px solid var(--ya-bubble-other-edge)"), "气泡要有 1px 亮边：" + bubble);
        // 行高必须是无单位倍数以外的东西也不能是小数：AUI 按 floor(内容高 / 行高) 截行数，
        // 9px × 1.35 = 12.15 会让 2 行的 24.3 除出 1.9999…，最后一行被 floor 掉。
        assertTrue(Pattern.compile("line-height:\\s*\\d+px").matcher(bubble).find(),
                "气泡行高必须写成整数 px（AUI 截行数用 floor，小数行高会少画最后一行）：" + bubble);
        assertFalse(bubble.contains("line-height: 1.35"), "不许用 1.35 这种倍数行高：" + bubble);
        assertTrue(bubble.contains("font-size: var(--ya-font)"), "字号走 token（AUI 里写死 px 会被小屏适配绕开）：" + bubble);
        assertTrue(bubble.contains("white-space: normal"), "长中文要换行（normal 才是 AUI 的折行开关）：" + bubble);
        assertTrue(bubble.contains("word-break: break-all"), "长中文要能任意处断开：" + bubble);
        assertTrue(bubble.contains("overflow-wrap: break-word"), "西文长串兜底：" + bubble);

        String selfBubble = blockAfter(css, "#ya-log .ya-row.ya-self .ya-bubble {", CHAT_CSS);
        assertNotNull(selfBubble, "玩家气泡要单独一条规则块");
        assertTrue(selfBubble.contains("background: var(--ya-bubble-self)"), "玩家气泡深蓝灰底：" + selfBubble);
        assertTrue(selfBubble.contains("border-bottom-right-radius: var(--ya-bubble-tail)"), "玩家尾巴在右下：" + selfBubble);

        String otherBubble = blockAfter(css, "#ya-log .ya-row.ya-other .ya-bubble,", CHAT_CSS);
        assertNotNull(otherBubble, "AI 那条要单独一条规则块");
        assertTrue(otherBubble.contains("max-width: 86%"), "AI 气泡可用宽度 86%：" + otherBubble);
        assertTrue(otherBubble.contains("background: var(--ya-bubble-other)"), "AI 也要有气泡底色：" + otherBubble);
        assertFalse(otherBubble.contains("padding: 0"), "AI 气泡不再裸文本，得有内边距：" + otherBubble);
        assertFalse(otherBubble.contains("background: transparent"), "AI 气泡不许透明：" + otherBubble);

        String panel = blockAfter(css, ".ya-panel {", CHAT_CSS);
        assertNotNull(panel, "chat.css 里要有 .ya-panel 规则块");
        assertTrue(panel.contains("border-radius: var(--ya-bubble-radius)"), "面板圆角走 token：" + panel);
        assertTrue(panel.contains("border: 1px solid rgba(255, 255, 255, 0.16)"), "面板 1px 亮边：" + panel);
    }

    // ------------------------------------------------------------------ 工具

    private static long at(int hour, int minute) {
        return LocalDateTime.of(2026, 12, 9, hour, minute)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while (true) {
            int at = text.indexOf(needle, from);
            if (at < 0) {
                return found;
            }
            found++;
            from = at + needle.length();
        }
    }

    private static String read(String resource) {
        try (InputStream in = ChatWechatLayoutTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "缺少资源 " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("读不到 " + resource, e);
        }
    }

    /** 取 `header { ... }` 里的块内容（按花括号配对，能吃掉嵌套规则）。 */
    private static String blockAfter(String css, String header, String name) {
        int at = css.indexOf(header);
        if (at < 0) {
            return null;
        }
        int open = css.indexOf('{', at);
        if (open < 0) {
            return null;
        }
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
        throw new AssertionError(name + " 的花括号没闭合");
    }

    /** 从样式表里取一个 token 的值（`--ya-bubble-self: #95ec69;`）。 */
    private static String tokenValue(String css, String name) {
        Matcher matcher = Pattern.compile("--" + Pattern.quote(name) + "\\s*:\\s*([^;]+);").matcher(css);
        if (!matcher.find()) {
            throw new AssertionError("样式表里找不到 --" + name + " token");
        }
        return matcher.group(1).trim();
    }

    /**
     * 去掉 {@code /* ... *}{@code /} 注释再断言。
     *
     * <p>规则块里的注释会写明「为什么不用 height:auto」，要是不断言原文，
     * 一句解释就把门禁顶红了（或者反过来，把违禁写法藏进注释也能糊过去）。</p>
     */
    static String stripComments(String css) {
        return css.replaceAll("(?s)/\\*.*?\\*/", "");
    }
}
