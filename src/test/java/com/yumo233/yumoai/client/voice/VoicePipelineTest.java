package com.yumo233.yumoai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** 识别管线纯逻辑：用假识别器，不碰麦克风也不碰真模型。 */
class VoicePipelineTest {

    private static final float[] ENOUGH = new float[VoicePipeline.MIN_SAMPLES];

    private static L0Corrector corrector() {
        return new L0Corrector(PinyinTable.loadDefault(), VoiceLexicon.builtin());
    }

    @Test
    void pipelineFeedsRecognizerTextThroughL0() {
        SpeechRecognizer fake = samples -> "给我一颗下届之星";
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, fake, corrector());
        assertTrue(r.ok());
        assertEquals("给我一颗下界之星", r.text());
        assertEquals("", r.error());
    }

    @Test
    void tooShortAudioGivesChineseHint() {
        SpeechRecognizer fake = samples -> "不该被调用";
        VoicePipeline.Result r = VoicePipeline.process(new float[100], fake, corrector());
        assertFalse(r.ok());
        assertTrue(r.error().contains("录音太短"));
    }

    @Test
    void emptyTranscriptGivesRetryHint() {
        SpeechRecognizer fake = samples -> "   ";
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, fake, corrector());
        assertFalse(r.ok());
        assertTrue(r.error().contains("没听清"));
    }

    @Test
    void recognizerExceptionBecomesErrorResult() {
        SpeechRecognizer broken = samples -> {
            throw new IllegalStateException("模型文件坏了");
        };
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, broken, corrector());
        assertFalse(r.ok());
        assertTrue(r.error().contains("语音识别失败"));
        assertTrue(r.error().contains("模型文件坏了"));
    }

    @Test
    void nullRecognizerGivesHintWithoutThrowing() {
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, null, corrector());
        assertFalse(r.ok());
        assertTrue(r.error().contains("引擎"));
    }

    @Test
    void nullCorrectorPassesRawText() {
        SpeechRecognizer fake = samples -> "下届之星";
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, fake, null);
        assertTrue(r.ok());
        assertEquals("下届之星", r.text());
    }

    @Test
    void longRecordingReadsEverySampleInOrderAndCorrectsAcrossSegmentBoundaries() throws IOException {
        int frames = 31 * AudioCapture.TARGET_RATE + 1;
        List<Integer> sizes = new ArrayList<>();
        AtomicInteger samplesRead = new AtomicInteger();
        String[] parts = {"给我一颗下", " ", "届之星"};
        SpeechRecognizer fake = samples -> {
            String text = parts[sizes.size()];
            sizes.add(samples.length);
            int first = samplesRead.getAndAdd(samples.length);
            assertEquals(frameValue(first) / 32768f, samples[0]);
            assertEquals(frameValue(first + samples.length - 1) / 32768f, samples[samples.length - 1]);
            return text;
        };
        try (FileChannel pcm = AudioCapture.openTemporaryPcm()) {
            ByteBuffer data = ByteBuffer.allocate(frames * AudioCapture.SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            for (int frame = 0; frame < frames; frame++) {
                data.putShort(frameValue(frame));
            }
            data.flip();
            while (data.hasRemaining()) {
                pcm.write(data);
            }
            VoicePipeline.Result result = VoicePipeline.processRecording(pcm, AudioCapture.TARGET_RATE,
                    () -> fake, VoicePipelineTest::corrector, () -> false);
            assertTrue(result.ok());
            assertEquals("给我一颗下界之星", result.text());
            assertEquals(3, sizes.size());
            assertEquals(frames, sizes.stream().mapToInt(Integer::intValue).sum());
            assertTrue(sizes.stream().allMatch(size -> size >= VoicePipeline.MIN_SAMPLES
                    && size <= VoicePipeline.MAX_SEGMENT_SECONDS * AudioCapture.TARGET_RATE));
        }
    }

    @Test
    void cancellationStopsBeforeTheNextSegmentAndSkipsCorrection() throws IOException {
        AtomicInteger recognized = new AtomicInteger();
        SpeechRecognizer fake = samples -> {
            recognized.incrementAndGet();
            return "已识别第一段";
        };
        try (FileChannel pcm = AudioCapture.openTemporaryPcm()) {
            sizeRecording(pcm, 25 * AudioCapture.TARGET_RATE);
            VoicePipeline.Result result = VoicePipeline.processRecording(pcm, AudioCapture.TARGET_RATE,
                    () -> fake, () -> fail("取消后无需加载词库"), () -> recognized.get() > 0);
            assertNull(result);
            assertEquals(1, recognized.get());
        }
    }

    @Test
    void tooShortRecordingAtDeviceRateSkipsModelLoading() throws IOException {
        try (FileChannel pcm = AudioCapture.openTemporaryPcm()) {
            sizeRecording(pcm, 9599);
            VoicePipeline.Result result = VoicePipeline.processRecording(pcm, 48000,
                    () -> fail("不到 0.2 秒不用加载模型"), () -> null, () -> false);
            assertFalse(result.ok());
            assertTrue(result.error().contains("录音太短"));
        }
    }

    private static void sizeRecording(FileChannel pcm, int frames) throws IOException {
        pcm.position((long) frames * AudioCapture.SAMPLE_BYTES - 1);
        pcm.write(ByteBuffer.wrap(new byte[1]));
    }

    private static short frameValue(int frame) {
        return (short) (frame % 30000);
    }
}
