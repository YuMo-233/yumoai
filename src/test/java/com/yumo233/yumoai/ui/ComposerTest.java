package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import com.yumo233.yumoai.PhotoAim;
import com.yumo233.yumoai.PhotoAttachment;
import com.yumo233.yumoai.model.PngSize;

class ComposerTest {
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
