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

/** 麦克风录制 16 bit 单声道 PCM，后台用固定大小的缓冲写入临时文件。 */
public final class AudioCapture {

    public static final int TARGET_RATE = 16000;
    static final int SAMPLE_BYTES = Short.BYTES;
    private static final float[] SAMPLE_RATES = {TARGET_RATE, 48000f, 44100f};
    private static final int READ_BYTES = 3200;
    private static final int POLL_MS = 10;

    private final CountDownLatch stopped = new CountDownLatch(1);
    private volatile boolean cancelled;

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
        if (stopped.getCount() == 0) {
            return TARGET_RATE;
        }
        try (TargetDataLine line = openLine()) {
            float rate = line.getFormat().getSampleRate();
            if (stopped.getCount() == 0) {
                return rate;
            }
            line.start();
            ByteBuffer chunk = ByteBuffer.allocate(READ_BYTES);
            while (stopped.getCount() != 0) {
                if (!line.isOpen()) {
                    throw new IllegalStateException("麦克风连接断开了，请重新连接后再试。");
                }
                if (readAvailable(line, pcm, chunk, line.available()) == 0) {
                    stopped.await(POLL_MS, TimeUnit.MILLISECONDS);
                }
            }
            // 只再取停止时驱动已缓存的字节，补上最后一小段。
            int remaining = cancelled ? 0 : line.available();
            while (!cancelled && remaining >= SAMPLE_BYTES) {
                int read = readAvailable(line, pcm, chunk, remaining);
                if (read == 0) {
                    break;
                }
                remaining -= read;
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

    private static int readAvailable(TargetDataLine line, FileChannel pcm, ByteBuffer chunk, int available)
            throws IOException {
        int bytes = Math.min(available, chunk.capacity());
        bytes -= bytes % SAMPLE_BYTES;
        if (bytes <= 0) {
            return 0;
        }
        int read = line.read(chunk.array(), 0, bytes);
        if (read <= 0) {
            return 0;
        }
        chunk.clear().limit(read);
        while (chunk.hasRemaining()) {
            pcm.write(chunk);
        }
        return read;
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
        int n = pcm.length / 2;
        float[] src = new float[n];
        for (int i = 0; i < n; i++) {
            int lo = pcm[2 * i] & 0xff;
            int hi = pcm[2 * i + 1];
            short v = (short) ((hi << 8) | lo);
            src[i] = v / 32768f;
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
