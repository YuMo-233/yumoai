package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import com.yumo233.yumoai.PhotoAim;
import com.yumo233.yumoai.PhotoAttachment;
import com.yumo233.yumoai.model.PngSize;

class ComposerTest {
    @Test void followsOnlyWhileReadingTheBottom() {
        var scroll = new TranscriptScroll();
        assertEquals(80, scroll.update(200, 120, 0, false));
        assertEquals(90, scroll.update(210, 120, 80, false));
        assertEquals(42, scroll.update(230, 120, 42, false));
        assertEquals(42, scroll.update(255, 120, 42, false));
        assertEquals(136, scroll.update(256, 120, 135, false));
        assertEquals(160, scroll.update(280, 120, 136, false));
    }

    @Test void draggingAndHiddenPanesDoNotPullTheReaderDown() {
        var scroll = new TranscriptScroll();
        assertEquals(0, scroll.update(300, 0, 0, false));
        assertEquals(200, scroll.update(300, 100, 0, false));
        assertEquals(15, scroll.update(300, 100, 15, true));
        assertEquals(15, scroll.update(318, 100, 15, false));
        assertFalse(scroll.following());
        scroll.follow();
        assertTrue(scroll.following());
        assertEquals(218, scroll.update(318, 100, 15, false));
        assertEquals(0, scroll.update(80, 100, 0, false));
    }

    @Test void shrinkingContentAndGrowingRepliesKeepTheReadingPosition() {
        var scroll = new TranscriptScroll();
        assertEquals(62, scroll.update(210, 148, 0, false));
        assertEquals(12, scroll.update(210, 148, 12, false));
        assertEquals(12, scroll.update(231, 148, 12, false));
        assertEquals(12, scroll.update(256, 0, 12, false));
        assertEquals(12, scroll.update(256, 148, 12, false));
        assertEquals(124, scroll.update(272, 148, 108, false));
        assertEquals(136, scroll.update(284, 148, 124, false));
        assertEquals(0, scroll.update(140, 148, 0, false));
        assertEquals(16, scroll.update(164, 148, 0, false));
    }

    @Test void draftSurvivesRejectionAndRestoresAfterTransportFailure() {
        PhotoDraft draft = new PhotoDraft();
        for (int i = 0; i < 4; i++) assertTrue(draft.add(photo(i)));
        assertFalse(draft.add(photo(4)));
        assertTrue(draft.remove(draft.photos().get(1)));
        var photos = draft.photos();
        assertNull(draft.failed());
        assertEquals(photos, draft.photos());
        draft.accepted("拍完后改的文案", List.of("p0", "p2", "p3"));
        assertTrue(draft.empty());
        assertEquals("拍完后改的文案", draft.failed());
        assertEquals(photos, draft.photos());
        draft.accepted("", List.of("p0", "p2", "p3"));
        draft.finished();
        assertNull(draft.failed());
        assertTrue(draft.empty());
    }

    @Test void unrelatedPhotoSendsLeaveTheCurrentDraftAlone() {
        var draft = new PhotoDraft();
        assertFalse(draft.accepted("别的消息", List.of("external")));
        assertTrue(draft.add(photo(1)));
        assertTrue(draft.add(photo(2)));
        var pending = draft.photos();
        assertFalse(draft.accepted("别的消息", List.of("external")));
        assertFalse(draft.accepted("顺序不同", List.of("p2", "p1")));
        draft.finished();
        assertEquals(pending, draft.photos());
        assertTrue(draft.accepted("玩家的文案", List.of("p1", "p2")));
        assertEquals("玩家的文案", draft.failed());
        assertEquals(pending, draft.photos());
    }

    @Test void oneBubbleShowsAllImagesAndOneCaption() {
        var html = ChatLogHtml.buildWithPhotos(List.of(), "说明", List.of("a.png", "b.png"),
                null, "", List.of(), "", null, null);
        assertTrue(html.indexOf("a.png") >= 0 && html.indexOf("a.png") < html.indexOf("b.png"));
        assertEquals(1, html.split("ya-photo-bubble", -1).length - 1);
        assertEquals(1, html.split("说明", -1).length - 1);
    }

    @Test void galleryPairsKeepTheAspectRatioAndOneFullWidthCaption() {
        var sizes = PhotoSizing.of(203, 140, name -> new PngSize.Size(1600, 800));
        var html = ChatLogHtml.buildWithPhotos(List.of(), "对比", List.of("a", "b", "c"),
                null, "", List.of(), "", sizes, null);
        assertEquals(2, html.split("ya-photo-pair", -1).length - 1);
        assertEquals(3, html.split("width:100px;height:50px", -1).length - 1);
        assertTrue(html.contains("ya-photo-caption\" style=\"width:203px\">对比"));
    }

    private static PhotoAttachment photo(int i) {
        return new PhotoAttachment(new byte[]{1}, "p" + i, PhotoAim.none());
    }
}
