package com.yumo233.yumoai.client.voice;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 用临时 PCM 文件衔接录音和识别，识别变慢时录音仍能继续。 */
final class StreamingVoiceRecording implements AutoCloseable {

    private record Work(byte[] previewPcm, long segmentStart) { }

    private static final Work FINAL_SEGMENT = new Work(null, 0);

    private final FileChannel pcm;
    private final boolean previewsEnabled;

    // 录音线程独占分段器和写入位置。识别线程独占读取位置。
    private SpeechSegments segmenter;
    private int rate = AudioCapture.TARGET_RATE;
    private long recordedBytes;
    private long written;
    private long read;

    // 完整的段按顺序从文件读取，临时预览只保留最新一份。
    private long published;
    private Work pendingPreview;
    private boolean captureEnded;
    private boolean cancelled;
    private VoicePipeline.Result captureFailure;

    StreamingVoiceRecording() throws IOException {
        this(false);
    }

    StreamingVoiceRecording(boolean previewsEnabled) throws IOException {
        pcm = AudioCapture.openTemporaryPcm();
        this.previewsEnabled = previewsEnabled;
    }

    void accept(byte[] audio, int bytes, int sampleRate, float level) throws IOException {
        if (segmenter == null) {
            rate = sampleRate;
            segmenter = new SpeechSegments(rate, this::writeSegment, previewsEnabled ? this::publishPreview : null);
        }
        recordedBytes += bytes;
        segmenter.accept(audio, bytes, level);
    }

    void flush() throws IOException {
        if (segmenter != null && !isCancelled()) {
            segmenter.flush();
        }
    }

    synchronized void endCapture(VoicePipeline.Result failure) {
        captureFailure = failure;
        captureEnded = true;
        pendingPreview = null;
        notifyAll();
    }

    synchronized void cancel() {
        cancelled = true;
        pendingPreview = null;
        notifyAll();
    }

    VoicePipeline.Result transcribe(Supplier<SpeechRecognizer> loadRecognizer, Supplier<L0Corrector> loadCorrector,
            Consumer<VoicePipeline.Result> onSegment) throws Exception {
        return transcribe(loadRecognizer, loadCorrector, null, onSegment);
    }

    VoicePipeline.Result transcribe(Supplier<SpeechRecognizer> loadRecognizer, Supplier<L0Corrector> loadCorrector,
            Consumer<String> onPreview, Consumer<VoicePipeline.Result> onSegment) throws Exception {
        SpeechRecognizer recognizer = null;
        boolean recognized = false;
        boolean previewed = false;
        Work work;
        while ((work = awaitWork()) != null) {
            boolean preview = work != FINAL_SEGMENT;
            float[] samples = preview ? null : readSegment();
            if (isCancelled()) {
                return null;
            }
            if (recognizer == null) {
                recognizer = loadRecognizer.get();
                if (recognizer == null) {
                    return VoicePipeline.failure("语音识别引擎还没准备好，请稍后再试。");
                }
            }
            if (preview) {
                if (onPreview != null && canPreview(work)) {
                    String text = transcribePreview(work, recognizer);
                    if (!text.isEmpty() && canPreview(work)) {
                        onPreview.accept(text);
                        previewed = true;
                    }
                }
                continue;
            }

            if (isCancelled()) {
                return null;
            }
            String text = VoicePipeline.transcribe(samples, recognizer);
            if (isCancelled()) {
                return null;
            }
            if (!text.isEmpty()) {
                VoicePipeline.Result result = VoicePipeline.complete(text, loadCorrector.get());
                if (!isCancelled()) {
                    onSegment.accept(result);
                    recognized = true;
                }
            } else if (previewed) {
                onSegment.accept(new VoicePipeline.Result(true, "", ""));
            }
            previewed = false;
        }
        return resultAfterCapture(recognized);
    }

    private String transcribePreview(Work work, SpeechRecognizer recognizer) throws InterruptedException {
        try {
            return VoicePipeline.transcribe(AudioCapture.toFloat16k(work.previewPcm(), rate), recognizer);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception | LinkageError ignored) {
            // 临时识别失败时仍继续等待完整段。
            return "";
        }
    }

    private void publishPreview(byte[] audio, int bytes) {
        byte[] snapshot = Arrays.copyOf(audio, bytes);
        synchronized (this) {
            if (!cancelled) {
                pendingPreview = new Work(snapshot, published);
                notifyAll();
            }
        }
    }

    private void writeSegment(byte[] audio, int bytes) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(Integer.BYTES).putInt(bytes).flip();
        write(header);
        write(ByteBuffer.wrap(audio, 0, bytes));
        synchronized (this) {
            published = written;
            pendingPreview = null;
            notifyAll();
        }
    }

    private void write(ByteBuffer data) throws IOException {
        while (data.hasRemaining()) {
            written += pcm.write(data, written);
        }
    }

    private synchronized Work awaitWork() throws InterruptedException {
        while (read == published && pendingPreview == null && !captureEnded && !cancelled) {
            wait();
        }
        if (cancelled) {
            return null;
        }
        if (read < published) {
            return FINAL_SEGMENT;
        }
        Work work = pendingPreview;
        pendingPreview = null;
        return work;
    }

    private synchronized boolean canPreview(Work work) {
        return !cancelled && !captureEnded && work.segmentStart() == published;
    }

    private float[] readSegment() throws IOException {
        ByteBuffer header = ByteBuffer.allocate(Integer.BYTES);
        read(header);
        ByteBuffer data = ByteBuffer.allocate(header.flip().getInt());
        read(data);
        return AudioCapture.toFloat16k(data.array(), rate);
    }

    private void read(ByteBuffer data) throws IOException {
        while (data.hasRemaining()) {
            int bytes = pcm.read(data, read);
            if (bytes < 0) {
                throw new EOFException("录音数据意外中断。");
            }
            read += bytes;
        }
    }

    private synchronized boolean isCancelled() {
        return cancelled;
    }

    private synchronized VoicePipeline.Result resultAfterCapture(boolean recognized) {
        if (cancelled) {
            return null;
        }
        if (captureFailure != null) {
            return captureFailure;
        }
        if (recognized) {
            return new VoicePipeline.Result(true, "", "");
        }
        double samples16k = (recordedBytes / AudioCapture.SAMPLE_BYTES) * (AudioCapture.TARGET_RATE / (double) rate);
        return samples16k < VoicePipeline.MIN_SAMPLES ? VoicePipeline.tooShort() : VoicePipeline.noSpeech();
    }

    @Override
    public void close() throws IOException {
        pcm.close();
    }
}
