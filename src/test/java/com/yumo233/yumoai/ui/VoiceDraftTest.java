package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class VoiceDraftTest {
    @Test void previewsReviseOnlyCurrentSegment() {
        var d = new VoiceDraft("先守桥。明天", 4, 4);
        d.update("调冰", false);
        d.update("调兵", false);
        assertEquals("先守桥。调兵明天", d.text());
        d.update("调兵。", true);
        d.update("向北", false);
        assertEquals("先守桥。调兵。向北明天", d.text());
        d.update("", true);
        assertEquals("先守桥。调兵。明天", d.text());
        assertEquals(7, d.cursor());
    }

    @Test void manualEditSurvivesLatePreviewAndResult() {
        var d = new VoiceDraft("先守桥。", 4, 4);
        d.update("调兵去北门", false);
        d.takeOver();
        d.update("晚到的预览", false);
        d.update("调兵去北城", true);
        assertEquals("先守桥。调兵去北门", d.text());
        assertEquals("调兵去北城", d.candidate());
        assertEquals("先守桥。调兵去北城", d.replacement("先守桥。调兵去东门"));
        assertNull(d.replacement("先撤退。调兵去北门"));
        assertNull(d.replacement("先守桥。调兵去北门。过桥"));
        assertNull(d.replacement("先守桥。"));
    }

    @Test void noPreviewDoesNotReplaceNewTyping() {
        var d = new VoiceDraft("原文", 2, 2);
        d.takeOver();
        d.update("尾句", true);
        assertNull(d.replacement("原文新写的"));
        assertEquals("原文尾句", d.replacement("原文"));
    }
}
