package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.ui.ChatLogHtml;

/**
 * G-AICORE-45 / 46 / 48：聊天栏显示真实照片、extraContext 不进 UI、空 caption 不留空文字泡。
 *
 * <p>拍照气泡的结构（{@link ChatLogHtml#build}）：<code>&lt;div class="ya-row ya-self"&gt;
 * &lt;div class="ya-bubble ya-photo-bubble"&gt;&lt;img class="ya-photo" src="photos/shot-..." alt="照片加载失败"&gt;
 * [&lt;div class="ya-photo-caption"&gt;玩家的话&lt;/div&gt;]&lt;/div&gt;&lt;/div&gt;</code>。caption 为空时 caption 那一节根本不生成。</p>
 */
class PhotoBubbleTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final byte[] PNG = new byte[] { (byte) 0x89, 'P', 'N', 'G' };
    /** 世界信息探针：只应该出现在发给模型的 text 块里，任何气泡都不许有它。 */
    private static final String MARK = "第 7 天 · 已暂停 · 坐标 512, 41, 512";

    private static YumoAiHistory photoOnly() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("", "photos/shot-1-999.png");
        h.addAssistant("看到了。");
        return h;
    }

    @Test
    @DisplayName("G45：带图历史条目重建后照片还在（Entry 存路径、重建出 <img>）")
    void photoSurvivesRebuild() {
        List<YumoAiHistory.Entry> snapshot = photoOnly().snapshot();
        String first = ChatLogHtml.build(snapshot, null, null, "", List.of(), "");
        String second = ChatLogHtml.build(snapshot, null, null, "", List.of(), "");
        assertEquals(first, second, "同一快照两次渲染结果应一致");
        assertTrue(first.contains("<img class=\"ya-photo\" src=\"photos/shot-1-999.png\" alt=\"照片加载失败\">"),
                "重建后该有 <img>：" + first);
        assertTrue(first.contains("ya-photo-bubble"), "图片气泡要有独立样式类（CSS 靠它把内边距归零、让图贴满气泡）：" + first);
    }

    @Test
    @DisplayName("G45：同样 caption 连发两张图，指纹必须跟着变（否则第二张不重画）")
    void keyChangesWhenThePhotoChanges() {
        YumoAiHistory a = new YumoAiHistory();
        a.addUser("看这张", "photos/shot-1-1.png");
        YumoAiHistory b = new YumoAiHistory();
        b.addUser("看这张", "photos/shot-1-2.png");
        assertNotEquals(ChatLogHtml.key(a.snapshot(), null, null, null, null),
                ChatLogHtml.key(b.snapshot(), null, null, null, null),
                "图片路径不同就得算不同指纹");
        assertNotEquals(ChatLogHtml.key(a.snapshot(), "看这张", "photos/shot-9-9.png", null, null),
                ChatLogHtml.key(a.snapshot(), "看这张", "photos/shot-9-8.png", null, null),
                "待发图片换了也要算不同指纹");
    }

    @Test
    @DisplayName("G48：caption 为空 → 只有图，没有空文字节点")
    void emptyCaptionShowsPhotoOnly() {
        String html = ChatLogHtml.build(photoOnly().snapshot(), null, null, "", List.of(), "");
        assertTrue(html.contains("<img"), html);
        assertFalse(html.contains("ya-photo-caption"), "空 caption 不该生成文字节点：" + html);
        assertTrue(html.contains("<div class=\"ya-row ya-self\"><div class=\"ya-bubble ya-photo-bubble\"><img class=\"ya-photo\" src=\"photos/shot-1-999.png\""),
                "图片气泡里 img 应紧跟在气泡开头，中间没有空文字节点：" + html);
    }

    @Test
    @DisplayName("G48：caption 非空 → 图和玩家的话都在")
    void captionShowsPhotoAndWords() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser("帮我看看这是哪儿", "photos/shot-2-777.png");
        String html = ChatLogHtml.build(h.snapshot(), null, null, "", List.of(), "");
        assertTrue(html.contains("<img class=\"ya-photo\" src=\"photos/shot-2-777.png\""), html);
        assertTrue(html.contains("<div class=\"ya-photo-caption\">帮我看看这是哪儿</div>"), html);
    }

    @Test
    @DisplayName("G46：extraContext 只进发给模型的消息，不进任何气泡文本、不进历史")
    void extraContextNeverReachesTheUi() throws Exception {
        String imagePath = "photos/shot-3-555.png";
        // 1) 发给模型的那条确实带着世界信息（本活不动请求体）。
        var photo = YumoAiClient.buildPhotoMessage("看看这儿", PNG, MARK);
        String modelBody = JSON.writeValueAsString(
                YumoAiClient.buildRequest("m", "sys", List.of(photo), List.of())._body());
        assertTrue(modelBody.contains(MARK), "text 块要带 extraContext：" + modelBody);

        // 2) 历史里留的文字只有玩家的话。
        YumoAiHistory h = new YumoAiHistory();
        h.addUser(YumoAiClient.photoHistoryText("看看这儿", imagePath), imagePath);
        h.addAssistant("好的。");
        for (YumoAiHistory.Entry e : h.snapshot()) {
            assertFalse(e.text.contains(MARK), "历史条目不该有 extraContext：" + e.text);
            assertFalse(e.modelText().contains(MARK), "发给模型的文字也不该带 extraContext：" + e.modelText());
        }

        // 3) 聊天气泡、待发气泡、出错气泡都搜不到它（7 参重载：第三个是待发图片）。
        String html = ChatLogHtml.build(h.snapshot(), null, imagePath, "", "", List.of(), "");
        html += ChatLogHtml.build(h.snapshot(), "看看这儿", imagePath, "", "", List.of(), "");
        html += ChatLogHtml.build(h.snapshot(), null, null, "出错了：连接断了", "", List.of(), "");
        assertFalse(html.contains(MARK), "extraContext 不该出现在任何气泡里：" + html);
    }

    @Test
    @DisplayName("G46：空 caption + 有图时，历史文字是空的、发给模型的补占位")
    void emptyCaptionKeepsPlaceholderForModelOnly() {
        YumoAiHistory h = new YumoAiHistory();
        h.addUser(YumoAiClient.photoHistoryText("", "photos/shot-4-1.png"), "photos/shot-4-1.png");
        YumoAiHistory.Entry e = h.snapshot().get(0);
        assertEquals("", e.text, "界面不该拿到占位文字");
        assertEquals(YumoAiHistory.PHOTO_PLACEHOLDER, e.modelText(), "发给模型时才有占位");
    }
}