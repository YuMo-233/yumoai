package com.yumo233.yumoai.client.voice;

import java.io.IOException;
import java.util.Arrays;

/** 按安静停顿切句，同时限制单段长度。输入是连续的 PCM 音频窗。 */
final class SpeechSegments {

    static final int PAUSE_MS = 600;
    static final int PADDING_MS = 120;
    static final int MIN_VOICED_MS = 60;
    static final int PREVIEW_MS = 800;
    static final float VOICE_LEVEL = 0.012f;

    @FunctionalInterface
    interface Consumer {
        void accept(byte[] pcm, int bytes) throws IOException;
    }

    private final Consumer emit;
    private final Consumer preview;
    private final byte[] pcm;
    private final int paddingBytes;
    private final int pauseBytes;
    private final int minVoicedBytes;
    private final int minBytes;
    private final int previewIntervalBytes;
    private int buffered;
    private int voiced;
    private int quiet;
    private int nextPreviewAt;
    private boolean continued;

    SpeechSegments(int rate, Consumer emit, Consumer preview) {
        this.emit = emit;
        this.preview = preview;
        pcm = new byte[bytesFor(rate, VoicePipeline.MAX_SEGMENT_SECONDS * 1000)];
        paddingBytes = bytesFor(rate, PADDING_MS);
        pauseBytes = bytesFor(rate, PAUSE_MS);
        minVoicedBytes = bytesFor(rate, MIN_VOICED_MS);
        minBytes = (int) Math.ceil(VoicePipeline.MIN_SAMPLES * (rate / (double) AudioCapture.TARGET_RATE))
                * AudioCapture.SAMPLE_BYTES;
        previewIntervalBytes = bytesFor(rate, PREVIEW_MS);
        nextPreviewAt = previewIntervalBytes;
    }

    void accept(byte[] audio, int bytes, float level) throws IOException {
        boolean speaking = level >= VOICE_LEVEL;
        if (!speaking && voiced == 0) {
            // 等待开口时只保留少量上下文，照顾音量较低的起始音。
            int keep = Math.min(buffered, paddingBytes - bytes);
            System.arraycopy(pcm, buffered - keep, pcm, 0, keep);
            System.arraycopy(audio, 0, pcm, keep, bytes);
            buffered = keep + bytes;
            if (continued) {
                quiet += bytes;
                continued = quiet < pauseBytes;
            }
            return;
        }

        System.arraycopy(audio, 0, pcm, buffered, bytes);
        buffered += bytes;
        if (speaking) {
            voiced += bytes;
            quiet = 0;
        } else {
            quiet += bytes;
        }
        if (quiet >= pauseBytes) {
            flush();
        } else if (buffered == pcm.length) {
            boolean nextContinues = quiet < paddingBytes;
            flush();
            continued = nextContinues;
        } else if (preview != null && voiced >= nextPreviewAt) {
            nextPreviewAt += previewIntervalBytes;
            preview.accept(pcm, buffered);
        }
    }

    void flush() throws IOException {
        int trimmed = buffered - Math.max(0, quiet - paddingBytes);
        if (voiced >= minVoicedBytes || continued && voiced > 0) {
            // 很短的结尾补安静样本给模型，保留前一次硬切段留下的声音。
            int length = Math.max(trimmed, minBytes);
            Arrays.fill(pcm, trimmed, length, (byte) 0);
            emit.accept(pcm, length);
        }
        buffered = 0;
        voiced = 0;
        quiet = 0;
        nextPreviewAt = previewIntervalBytes;
        continued = false;
    }

    private static int bytesFor(int rate, int milliseconds) {
        return rate * milliseconds / 1000 * AudioCapture.SAMPLE_BYTES;
    }
}
