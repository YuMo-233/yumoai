package com.yumo233.yumoai.client.voice;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.TargetDataLine;

/** 麦克风录音：16 kHz 单声道 16 bit PCM；设备不支持 16 kHz 时改录 48 kHz/44.1 kHz 再转 16 kHz。 */
public final class AudioCapture {

    public static final int TARGET_RATE = 16000;
    public static final int MAX_SECONDS = 30;
    private static final float FALLBACK_RATE_1 = 48000f;
    private static final float FALLBACK_RATE_2 = 44100f;

    private final AtomicBoolean recording = new AtomicBoolean(false);
    private final Object bufferLock = new Object();
    private volatile String error = "";
    private volatile float usedRate = TARGET_RATE;
    private AudioFormat format;
    private TargetDataLine line;
    private Thread reader;
    private ByteArrayOutputStream buffer;

    /** 开始录音；失败返回 false 并设置 {@link #error()}。 */
    public synchronized boolean start() {
        if (recording.get()) {
            return true;
        }
        error = "";
        try {
            format = new AudioFormat(TARGET_RATE, 16, 1, true, false);
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);
            if (!AudioSystem.isLineSupported(info)) {
                format = new AudioFormat(FALLBACK_RATE_1, 16, 1, true, false);
                info = new DataLine.Info(TargetDataLine.class, format);
                if (!AudioSystem.isLineSupported(info)) {
                    format = new AudioFormat(FALLBACK_RATE_2, 16, 1, true, false);
                    info = new DataLine.Info(TargetDataLine.class, format);
                    if (!AudioSystem.isLineSupported(info)) {
                        error = "这台电脑没有找到可用的麦克风。请检查系统声音设置里的输入设备，或者插好麦克风后再试。";
                        return false;
                    }
                }
            }
            usedRate = format.getSampleRate();
            line = (TargetDataLine) AudioSystem.getLine(info);
            line.open(format, (int) (format.getFrameRate() * format.getFrameSize()));
            buffer = new ByteArrayOutputStream(32 * 1024);
            line.start();
            recording.set(true);
            reader = new Thread(this::readLoop, "yumoai-voice-capture");
            reader.setDaemon(true);
            reader.start();
            return true;
        } catch (Exception e) {
            error = "打不开麦克风：" + describe(e) + "。请确认麦克风没被别的程序占用。";
            recording.set(false);
            closeLine();
            return false;
        }
    }

    /** 停止录音，返回原始 PCM 字节（16 bit 小端单声道，采样率看 {@link #sampleRateUsed()}）。 */
    public synchronized byte[] stop() {
        recording.set(false);
        if (line != null) {
            try {
                line.stop();
            } catch (Exception ignored) {
            }
        }
        // 先关线路再等读线程：read 阻塞时 close 会让它立刻退出，不用干等超时。
        closeLine();
        Thread t = reader;
        if (t != null) {
            try {
                t.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        ByteArrayOutputStream buf;
        synchronized (bufferLock) {
            buf = buffer;
            buffer = null;
        }
        reader = null;
        return buf == null ? new byte[0] : buf.toByteArray();
    }

    public String error() {
        return error;
    }

    public boolean isRecording() {
        return recording.get();
    }

    /** 本次（或上一次）录音实际使用的采样率。 */
    public float sampleRateUsed() {
        return usedRate;
    }

    private void closeLine() {
        TargetDataLine l = line;
        line = null;
        if (l != null) {
            try {
                l.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void readLoop() {
        byte[] chunk = new byte[3200];
        AudioFormat fmt = format;
        TargetDataLine l = line;
        if (fmt == null || l == null) {
            recording.set(false);
            return;
        }
        int limit = (int) (MAX_SECONDS * fmt.getFrameRate() * fmt.getFrameSize());
        try {
            while (recording.get()) {
                int read = l.read(chunk, 0, chunk.length);
                if (read <= 0) {
                    continue;
                }
                synchronized (bufferLock) {
                    ByteArrayOutputStream buf = buffer;
                    if (buf == null) {
                        break;
                    }
                    int remain = limit - buf.size();
                    if (remain <= 0) {
                        recording.set(false);
                        break;
                    }
                    buf.write(chunk, 0, Math.min(read, remain));
                }
            }
        } catch (Exception e) {
            if (recording.get()) {
                error = "录音出错：" + describe(e);
            }
        } finally {
            recording.set(false);
        }
    }

    private static String describe(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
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
