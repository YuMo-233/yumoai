package com.yumo233.yumoai.client.voice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** CTC 贪心解码与 tokens.txt 解析（纯 Java，不需要 ORT 和模型）。 */
class VoiceCtcTest {

    private static float[] logits(int frames, int vocab, int[] winners) {
        float[] out = new float[frames * vocab];
        for (int t = 0; t < frames; t++) {
            out[t * vocab + winners[t]] = 10f;
        }
        return out;
    }

    @Test
    void parseTokensSupportsBothColumnOrders() {
        String[] a = VoiceCtc.parseTokens(List.of("<unk> 0", "▁hello 1", "你 2"));
        assertEquals(3, a.length);
        assertEquals("<unk>", a[0]);
        assertEquals("▁hello", a[1]);
        assertEquals("你", a[2]);
        String[] b = VoiceCtc.parseTokens(List.of("0 <unk>", "1 ▁hi"));
        assertArrayEquals(new String[]{"<unk>", "▁hi"}, b);
    }

    @Test
    void greedyDecodeCollapsesRepeatsSkipsBlankAndStripsTags() {
        String[] tokens = {"<unk>", "▁你好", "▁世界", "<|zh|>", "<|NEUTRAL|>"};
        int[] winners = {3, 1, 1, 0, 2, 2, 4, 1};
        String text = VoiceCtc.decode(logits(8, tokens.length, winners), 8, tokens.length, 0, tokens);
        assertEquals("你好 世界 你好", text);
    }

    @Test
    void tagsOnlyDecodeToEmpty() {
        String[] tokens = {"<unk>", "<|zh|>", "<|Speech|>"};
        int[] winners = {1, 2, 0};
        assertEquals("", VoiceCtc.decode(logits(3, tokens.length, winners), 3, tokens.length, 0, tokens));
    }

    @Test
    void cleanReplacesWordPieceMarkerAndTrims() {
        assertEquals("你好 世界", VoiceCtc.clean("<|zh|>▁你好▁世界<|NEUTRAL|>"));
        assertEquals("", VoiceCtc.clean(null));
        assertEquals("", VoiceCtc.clean("<|zh|>  "));
    }

    @Test
    void decodeToleratesBadShape() {
        assertEquals("", VoiceCtc.decode(new float[0], 0, 5, 0, new String[]{"a"}));
        assertEquals("", VoiceCtc.decode(new float[2], 1, 5, 0, new String[]{"a"}));
    }
}
