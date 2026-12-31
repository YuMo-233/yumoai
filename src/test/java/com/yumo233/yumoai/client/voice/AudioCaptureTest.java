package com.yumo233.yumoai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.channels.FileChannel;
import org.junit.jupiter.api.Test;

/** PCM 转换与录音启动前取消，无需音频设备。 */
class AudioCaptureTest {

    private static byte[] pcm16(short... values) {
        byte[] out = new byte[values.length * 2];
        for (int i = 0; i < values.length; i++) {
            out[2 * i] = (byte) (values[i] & 0xff);
            out[2 * i + 1] = (byte) ((values[i] >> 8) & 0xff);
        }
        return out;
    }

    @Test
    void sixteenKhzPassesThroughScaled() {
        float[] s = AudioCapture.toFloat16k(pcm16((short) 16384, (short) -16384, (short) 0), 16000f);
        assertEquals(3, s.length);
        assertEquals(0.5f, s[0], 1e-4f);
        assertEquals(-0.5f, s[1], 1e-4f);
        assertEquals(0f, s[2], 1e-4f);
    }

    @Test
    void fortyEightKhzIsAveragedDownByThree() {
        float[] s = AudioCapture.toFloat16k(pcm16((short) 16384, (short) 16384, (short) 16384,
                (short) -16384, (short) -16384, (short) -16384), 48000f);
        assertEquals(2, s.length);
        assertEquals(0.5f, s[0], 1e-4f);
        assertEquals(-0.5f, s[1], 1e-4f);
    }

    @Test
    void emptyAndOddPcmDoNotThrow() {
        assertEquals(0, AudioCapture.toFloat16k(new byte[0], 16000f).length);
        assertEquals(0, AudioCapture.toFloat16k(null, 16000f).length);
        assertEquals(2, AudioCapture.toFloat16k(new byte[]{1, 2, 3, 4, 5}, 16000f).length);
    }

    @Test
    void audioWindowLevelIsNormalizedRmsOfValidBytes() {
        byte[] pcm = pcm16((short) -16384, (short) 16384, Short.MIN_VALUE);
        assertEquals(0.5f, AudioCapture.rms(pcm, 2 * Short.BYTES));
        assertEquals(1f, AudioCapture.rms(pcm16(Short.MIN_VALUE), Short.BYTES));
        assertEquals(0f, AudioCapture.rms(pcm, 0));
    }

    @Test
    void cancellingBeforeCaptureStartsLeavesNoAudio() throws IOException, InterruptedException {
        AudioCapture capture = new AudioCapture();
        capture.cancel();
        try (FileChannel pcm = AudioCapture.openTemporaryPcm()) {
            assertEquals(AudioCapture.TARGET_RATE, capture.record(pcm));
            assertEquals(0, pcm.size());
        }
    }
}
