package com.yumo233.yumoai.client.voice;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;

/** 麦克风录制 16 bit 单声道 PCM，在录音线程交付 20 毫秒的音频窗。 */
public final class AudioCapture {

    public static final int TARGET_RATE = 16000;
    static final int SAMPLE_BYTES = Short.BYTES;
    static final int WINDOW_MS = 20;
    private static final float[] SAMPLE_RATES = {TARGET_RATE, 48000f, 44100f};
    private static final int POLL_MS = 10;

    private final CountDownLatch stopped = new CountDownLatch(1);
    private volatile boolean cancelled;
    private volatile float latestLevel;

    @FunctionalInterface
    interface WindowConsumer {
        void accept(byte[] pcm, int bytes, int rate, float level) throws IOException;
    }

    static FileChannel openTemporaryPcm() throws IOException {
        Path path = Files.createTempFile("yumoai-voice-", ".pcm");
        try {
            return FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    StandardOpenOption.DELETE_ON_CLOSE);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException cleanupError) {
                e.addSuppressed(cleanupError);
            }
            throw e;
        }
    }

    /** 在录音线程读取麦克风，返回实际使用的采样率。 */
    float record(FileChannel pcm) throws IOException, InterruptedException {
        return record((samples, bytes, rate, level) -> {
            ByteBuffer data = ByteBuffer.wrap(samples, 0, bytes);
            while (data.hasRemaining()) {
                pcm.write(data);
            }
        });
    }

    float record(WindowConsumer consumer) throws IOException, InterruptedException {
        if (stopped.getCount() == 0) {
            return TARGET_RATE;
        }
        try (TargetDataLine line = openLine()) {
            int rate = (int) line.getFormat().getSampleRate();
            if (stopped.getCount() == 0) {
                return rate;
            }
            line.start();
            byte[] window = new byte[rate * WINDOW_MS / 1000 * SAMPLE_BYTES];
            int buffered = 0;
            while (stopped.getCount() != 0) {
                if (!line.isOpen()) {
                    throw new IllegalStateException("麦克风连接断开了，请重新连接后再试。");
                }
                int read = readAvailable(line, window, buffered, line.available());
                if (read == 0) {
                    stopped.await(POLL_MS, TimeUnit.MILLISECONDS);
                } else {
                    buffered = addToWindow(window, buffered + read, rate, consumer);
                }
            }
            // 只再取停止时驱动已缓存的字节，补上最后一小段。
            int remaining = cancelled ? 0 : line.available();
            while (!cancelled && remaining >= SAMPLE_BYTES) {
                int read = readAvailable(line, window, buffered, remaining);
                if (read == 0) {
                    break;
                }
                buffered = addToWindow(window, buffered + read, rate, consumer);
                remaining -= read;
            }
            if (!cancelled && buffered > 0) {
                emitWindow(window, buffered, rate, consumer);
            }
            return rate;
        }
    }

    /** 通知后台停录，调用线程可以立即继续。 */
    void stop() {
        stopped.countDown();
    }

    void cancel() {
        cancelled = true;
        stop();
    }

    float latestLevel() {
        return latestLevel;
    }

    private static int readAvailable(TargetDataLine line, byte[] window, int offset, int available) {
        int bytes = Math.min(available, window.length - offset);
        bytes -= bytes % SAMPLE_BYTES;
        return bytes == 0 ? 0 : Math.max(0, line.read(window, offset, bytes));
    }

    private int addToWindow(byte[] window, int bytes, int rate, WindowConsumer consumer) throws IOException {
        if (bytes < window.length) {
            return bytes;
        }
        emitWindow(window, bytes, rate, consumer);
        return 0;
    }

    private void emitWindow(byte[] window, int bytes, int rate, WindowConsumer consumer) throws IOException {
        float level = rms(window, bytes);
        latestLevel = level;
        consumer.accept(window, bytes, rate, level);
    }

    static float rms(byte[] pcm, int bytes) {
        long sum = 0;
        for (int i = 0; i + 1 < bytes; i += SAMPLE_BYTES) {
            int sample = sampleAt(pcm, i);
            sum += (long) sample * sample;
        }
        int frames = bytes / SAMPLE_BYTES;
        return frames == 0 ? 0 : (float) (Math.sqrt(sum / (double) frames) / 32768);
    }

    private static short sampleAt(byte[] pcm, int offset) {
        return (short) ((pcm[offset + 1] << 8) | (pcm[offset] & 0xff));
    }

    private static TargetDataLine openLine() {
        Exception openError = null;
        for (float rate : SAMPLE_RATES) {
            AudioFormat format = new AudioFormat(rate, 16, 1, true, false);
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);
            if (!AudioSystem.isLineSupported(info)) {
                continue;
            }
            TargetDataLine line = null;
            try {
                line = (TargetDataLine) AudioSystem.getLine(info);
                line.open(format, (int) (rate * SAMPLE_BYTES));
                return line;
            } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
                openError = e;
                if (line != null) {
                    line.close();
                }
            }
        }
        if (openError != null) {
            throw new IllegalStateException("打不开麦克风，请检查麦克风权限和占用情况。", openError);
        }
        throw new IllegalStateException("找不到可用的麦克风，请检查系统声音设置里的输入设备。");
    }

    /**
     * PCM 16 bit 小端单声道 → 16 kHz float [-1,1]。16 kHz 原样转，48 kHz 三合一取平均，
     * 其它采样率线性插值。
     */
    public static float[] toFloat16k(byte[] pcm, float srcRate) {
        if (pcm == null || pcm.length < 2) {
            return new float[0];
        }
        int n = pcm.length / SAMPLE_BYTES;
        float[] src = new float[n];
        for (int i = 0; i < n; i++) {
            src[i] = sampleAt(pcm, SAMPLE_BYTES * i) / 32768f;
        }
        if (srcRate <= 0f || Math.abs(srcRate - TARGET_RATE) < 1f) {
            return src;
        }
        if (Math.abs(srcRate - 48000f) < 1f) {
            int outLen = n / 3;
            float[] out = new float[outLen];
            for (int i = 0; i < outLen; i++) {
                out[i] = (src[3 * i] + src[3 * i + 1] + src[3 * i + 2]) / 3f;
            }
            return out;
        }
        double ratio = srcRate / (double) TARGET_RATE;
        int outLen = (int) Math.floor(n / ratio);
        if (outLen <= 0) {
            return new float[0];
        }
        float[] out = new float[outLen];
        for (int i = 0; i < outLen; i++) {
            double pos = i * ratio;
            int idx = (int) pos;
            double frac = pos - idx;
            float a = src[Math.min(idx, n - 1)];
            float b = idx + 1 < n ? src[idx + 1] : a;
            out[i] = (float) (a + (b - a) * frac);
        }
        return out;
    }
}
