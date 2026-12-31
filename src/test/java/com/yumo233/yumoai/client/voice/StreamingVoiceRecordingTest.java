package com.yumo233.yumoai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StreamingVoiceRecordingTest {

    private static final int RATE = AudioCapture.TARGET_RATE;
    private static final int WINDOW_FRAMES = RATE * AudioCapture.WINDOW_MS / 1000;
    private static final int TIMEOUT_SECONDS = 5;
    private static final short FIRST = 4096;
    private static final short SECOND = 8192;
    private static final short TAIL = 12288;

    @Test
    void pauseProducesTextBeforeStopAndStopOnlyTranscribesUnprocessedAudio() throws Exception {
        var delivered = new LinkedBlockingQueue<VoicePipeline.Result>();
        try (var worker = Executors.newSingleThreadExecutor(); var recording = new StreamingVoiceRecording()) {
            var finished = worker.submit(() -> recording.transcribe(() -> samples -> {
                float voice = 0;
                for (float sample : samples) {
                    voice = Math.max(voice, sample);
                }
                return voice == FIRST / 32768f ? "下届之星" : voice == SECOND / 32768f ? "第二句" : "尾句";
            }, () -> new L0Corrector(PinyinTable.loadDefault(), VoiceLexicon.builtin()), delivered::add));
            try {
                feed(recording, (short) 0, 1000);
                feed(recording, FIRST, 300);
                feed(recording, (short) 0, SpeechSegments.PAUSE_MS);
                var first = delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                assertNotNull(first);
                assertEquals("下界之星", first.text());

                feed(recording, SECOND, 300);
                feed(recording, (short) 0, SpeechSegments.PAUSE_MS);
                feed(recording, TAIL, 300);
                recording.flush();
                recording.endCapture(null);

                var result = finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                assertTrue(result.ok());
                assertEquals("", result.text());
                assertEquals(List.of("第二句", "尾句"), delivered.stream().map(VoicePipeline.Result::text).toList());
            } finally {
                recording.cancel();
            }
        }
    }

    @Test
    void previewCoversWholeOpenSentenceAndEmptyFinalClearsItBeforeTheNextPreview() throws Exception {
        var delivered = new LinkedBlockingQueue<String>();
        int interval = SpeechSegments.PREVIEW_MS;
        int previewFrames = RATE * interval / 1000;
        try (var worker = Executors.newSingleThreadExecutor(); var recording = new StreamingVoiceRecording(true)) {
            var finished = worker.submit(() -> recording.transcribe(() -> samples -> {
                if (samples[0] == FIRST / 32768f) {
                    if (samples.length == previewFrames * 2) {
                        assertEquals(SECOND / 32768f, samples[samples.length - 1]);
                        return "首句全文";
                    }
                    return samples.length == previewFrames ? "首句开头" : " ";
                }
                assertEquals(TAIL / 32768f, samples[0]);
                return samples.length == previewFrames ? "尾句预览" : "尾句定稿";
            }, () -> null, text -> delivered.add("预览 " + text), segment -> {
                assertTrue(segment.ok());
                delivered.add("定稿 " + segment.text());
            }));
            try {
                feed(recording, FIRST, interval);
                assertEquals("预览 首句开头", delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                feed(recording, SECOND, interval);
                assertEquals("预览 首句全文", delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                feed(recording, (short) 0, SpeechSegments.PAUSE_MS);
                feed(recording, TAIL, interval);
                assertEquals("定稿 ", delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                assertEquals("预览 尾句预览", delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));

                feed(recording, TAIL, AudioCapture.WINDOW_MS);
                recording.flush();
                recording.endCapture(null);
                assertTrue(finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).ok());
                assertEquals(List.of("定稿 尾句定稿"), List.copyOf(delivered));
            } finally {
                recording.cancel();
            }
        }
    }

    @Test
    void busyRecognizerKeepsOnlyTheLatestPendingPreview() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var delivered = new LinkedBlockingQueue<String>();
        int interval = SpeechSegments.PREVIEW_MS;
        int previewFrames = RATE * interval / 1000;
        try (var worker = Executors.newSingleThreadExecutor(); var recording = new StreamingVoiceRecording(true)) {
            var finished = worker.submit(() -> recording.transcribe(() -> samples -> {
                if (samples.length == previewFrames) {
                    started.countDown();
                    assertTrue(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                }
                return Integer.toString(samples.length);
            }, () -> null, delivered::add, segment -> fail("还没切句")));
            try {
                feed(recording, FIRST, interval);
                assertTrue(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                feed(recording, FIRST, interval * 2);
                release.countDown();
                assertEquals(Integer.toString(previewFrames), delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                assertEquals(Integer.toString(previewFrames * 3), delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                recording.cancel();
                assertNull(finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            } finally {
                recording.cancel();
                release.countDown();
            }
        }
    }

    @Test
    void finalSegmentDropsInFlightPreviewAndRunsBeforeNextSentencePreview() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var delivered = new LinkedBlockingQueue<String>();
        int interval = SpeechSegments.PREVIEW_MS;
        int previewFrames = RATE * interval / 1000;
        try (var worker = Executors.newSingleThreadExecutor(); var recording = new StreamingVoiceRecording(true)) {
            var finished = worker.submit(() -> recording.transcribe(() -> samples -> {
                if (samples[0] == SECOND / 32768f) {
                    return "次句";
                }
                if (samples.length == previewFrames) {
                    started.countDown();
                    assertTrue(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                    return "已切句的预览";
                }
                return "首句";
            }, () -> null, text -> delivered.add("预览 " + text),
                    segment -> delivered.add("定稿 " + segment.text())));
            try {
                feed(recording, FIRST, interval);
                assertTrue(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                feed(recording, FIRST, interval);
                feed(recording, (short) 0, SpeechSegments.PAUSE_MS);
                feed(recording, SECOND, interval);
                release.countDown();
                assertEquals("定稿 首句", delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                assertEquals("预览 次句", delivered.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                recording.cancel();
                assertNull(finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            } finally {
                recording.cancel();
                release.countDown();
            }
        }
    }

    @Test
    void cancellationDuringPreviewSkipsCallbacksAndQueuedFinal() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var worker = Executors.newSingleThreadExecutor(); var recording = new StreamingVoiceRecording(true)) {
            var finished = worker.submit(() -> recording.transcribe(() -> samples -> {
                calls.incrementAndGet();
                started.countDown();
                assertTrue(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                return "已取消";
            }, () -> fail("取消后无需做纠错"), text -> fail("取消后不得预览"),
                    segment -> fail("取消后不得回填")));
            try {
                feed(recording, FIRST, SpeechSegments.PREVIEW_MS);
                assertTrue(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                feed(recording, (short) 0, SpeechSegments.PAUSE_MS);
                recording.cancel();
                release.countDown();
                assertNull(finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                assertEquals(1, calls.get());
            } finally {
                recording.cancel();
                release.countDown();
            }
        }
    }

    @Test
    void cancellationDuringRecognitionDiscardsThatResultAndSkipsBufferedSegments() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var worker = Executors.newSingleThreadExecutor(); var recording = new StreamingVoiceRecording()) {
            var finished = worker.submit(() -> recording.transcribe(() -> samples -> {
                calls.incrementAndGet();
                started.countDown();
                assertTrue(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                return "已取消";
            }, () -> fail("取消后无需做纠错"), result -> fail("取消后不得回填")));
            try {
                feed(recording, FIRST, 300);
                feed(recording, (short) 0, SpeechSegments.PAUSE_MS);
                assertTrue(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                feed(recording, SECOND, 300);
                feed(recording, (short) 0, SpeechSegments.PAUSE_MS);
                recording.cancel();
                release.countDown();
                assertNull(finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                assertEquals(1, calls.get());
            } finally {
                recording.cancel();
                release.countDown();
            }
        }
    }

    @Test
    void pulseAndShortSilenceDoNotSplitContinuousSpeech() throws Exception {
        List<Integer> sizes = new ArrayList<>();
        try (var recording = new StreamingVoiceRecording()) {
            feed(recording, TAIL, 40);
            feed(recording, (short) 0, SpeechSegments.PAUSE_MS);
            feed(recording, FIRST, 300);
            feed(recording, (short) 0, SpeechSegments.PAUSE_MS - AudioCapture.WINDOW_MS);
            feed(recording, FIRST, 300);
            recording.flush();
            recording.endCapture(null);

            var result = recording.transcribe(() -> samples -> {
                sizes.add(samples.length);
                assertEquals(FIRST / 32768f, samples[samples.length - 1]);
                return "同一句";
            }, () -> null, segment -> assertEquals("同一句", segment.text()));
            assertTrue(result.ok());
            assertEquals(1, sizes.size());
            assertTrue(sizes.getFirst() > RATE);
        }
    }

    @Test
    void speechWithoutPauseIsCappedAndShortTailIsRetained() throws Exception {
        int maxMs = VoicePipeline.MAX_SEGMENT_SECONDS * 1000;
        List<Integer> sizes = new ArrayList<>();
        try (var recording = new StreamingVoiceRecording()) {
            feed(recording, FIRST, maxMs * 3);
            feed(recording, TAIL, AudioCapture.WINDOW_MS);
            recording.flush();
            recording.endCapture(null);

            var result = recording.transcribe(() -> samples -> {
                sizes.add(samples.length);
                assertEquals((sizes.size() <= 3 ? FIRST : TAIL) / 32768f, samples[0]);
                return "连续讲话";
            }, () -> null, segment -> assertTrue(segment.ok()));
            assertTrue(result.ok());
            int maxFrames = RATE * VoicePipeline.MAX_SEGMENT_SECONDS;
            assertEquals(List.of(maxFrames, maxFrames, maxFrames, VoicePipeline.MIN_SAMPLES), sizes);
        }
    }

    @Test
    void quietRecordingSkipsLoadingTheModel() throws Exception {
        try (var recording = new StreamingVoiceRecording()) {
            feed(recording, (short) 10, 2000);
            recording.flush();
            recording.endCapture(null);
            var result = recording.transcribe(() -> fail("没说话时无需加载模型"),
                    () -> fail("没说话时无需加载词库"), segment -> fail("没有可回填的文字"));
            assertEquals(VoicePipeline.noSpeech(), result);
        }
    }

    private static void feed(StreamingVoiceRecording recording, short sample, int milliseconds) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(WINDOW_FRAMES * AudioCapture.SAMPLE_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        while (data.hasRemaining()) {
            data.putShort(sample);
        }
        byte[] pcm = data.array();
        float level = AudioCapture.rms(pcm, pcm.length);
        for (int elapsed = 0; elapsed < milliseconds; elapsed += AudioCapture.WINDOW_MS) {
            recording.accept(pcm, pcm.length, RATE, level);
        }
    }
}
