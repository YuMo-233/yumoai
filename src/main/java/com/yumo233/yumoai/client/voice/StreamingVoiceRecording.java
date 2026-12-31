package com.yumo233.yumoai.client.voice;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 用临时 PCM 文件衔接录音和识别，识别变慢时录音仍能继续。 */
final class StreamingVoiceRecording implements AutoCloseable {

    private final FileChannel pcm;

    // 录音线程独占分段器和写入位置。识别线程独占读取位置。
    private SpeechSegments segmenter;
    private int rate = AudioCapture.TARGET_RATE;
    private long recordedBytes;
    private long written;
    private long read;

    // 只发布完整的段，文件读写和模型调用都在锁外。
    private long published;
    private boolean captureEnded;
    private boolean cancelled;
    private VoicePipeline.Result captureFailure;

    StreamingVoiceRecording() throws IOException {
        pcm = AudioCapture.openTemporaryPcm();
    }

    void accept(byte[] audio, int bytes, int sampleRate, float level) throws IOException {
        if (segmenter == null) {
            rate = sampleRate;
            segmenter = new SpeechSegments(rate, this::writeSegment);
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
        notifyAll();
    }

    synchronized void cancel() {
        cancelled = true;
        notifyAll();
    }

    VoicePipeline.Result transcribe(Supplier<SpeechRecognizer> loadRecognizer, Supplier<L0Corrector> loadCorrector,
            Consumer<VoicePipeline.Result> onSegment) throws Exception {
        SpeechRecognizer recognizer = null;
        boolean recognized = false;
        while (awaitSegment()) {
            float[] samples = readSegment();
            if (isCancelled()) {
                return null;
            }
            if (recognizer == null) {
                recognizer = loadRecognizer.get();
                if (recognizer == null) {
                    return VoicePipeline.failure("语音识别引擎还没准备好，请稍后再试。");
                }
            }
            if (isCancelled()) {
                return null;
            }
            String text = VoicePipeline.transcribe(samples, recognizer);
            if (!text.isEmpty() && !isCancelled()) {
                VoicePipeline.Result result = VoicePipeline.complete(text, loadCorrector.get());
                if (!isCancelled()) {
                    onSegment.accept(result);
                    recognized = true;
                }
            }
        }
        return resultAfterCapture(recognized);
    }

    private void writeSegment(byte[] audio, int bytes) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(Integer.BYTES).putInt(bytes).flip();
        write(header);
        write(ByteBuffer.wrap(audio, 0, bytes));
        synchronized (this) {
            published = written;
            notifyAll();
        }
    }

    private void write(ByteBuffer data) throws IOException {
        while (data.hasRemaining()) {
            written += pcm.write(data, written);
        }
    }

    private synchronized boolean awaitSegment() throws InterruptedException {
        while (read == published && !captureEnded && !cancelled) {
            wait();
        }
        return !cancelled && read < published;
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
