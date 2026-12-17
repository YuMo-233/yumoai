package com.yumo233.yumoai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 纯 Java 前端：fbank、LFR、CMVN 的形状与边界（不需要模型文件）。 */
class VoiceFrontendTest {

    @Test
    void fbankFrameCountUsesSnipEdges() {
        assertEquals(0, VoiceFbank.numFrames(0));
        assertEquals(0, VoiceFbank.numFrames(399));
        assertEquals(1, VoiceFbank.numFrames(400));
        assertEquals(1, VoiceFbank.numFrames(559));
        assertEquals(2, VoiceFbank.numFrames(560));
        assertEquals(98, VoiceFbank.numFrames(16000));
    }

    @Test
    void silenceGivesLogFloorInEveryBin() {
        float[][] fb = VoiceFbank.compute(new float[1600]);
        assertEquals(8, fb.length);
        assertEquals(80, fb[0].length);
        float floor = (float) Math.log(VoiceFbank.LOG_FLOOR);
        for (float[] row : fb) {
            for (float v : row) {
                assertTrue(Float.isFinite(v));
                assertEquals(floor, v, 1e-3f);
            }
        }
    }

    @Test
    void sineToneProducesFiniteNonFlatFeatures() {
        int n = 16000;
        float[] samples = new float[n];
        for (int i = 0; i < n; i++) {
            samples[i] = (float) (0.5 * Math.sin(2.0 * Math.PI * 440.0 * i / 16000.0));
        }
        float[][] fb = VoiceFbank.compute(samples);
        assertEquals(98, fb.length);
        assertEquals(80, fb[0].length);
        float min = Float.MAX_VALUE;
        float max = -Float.MAX_VALUE;
        boolean differs = false;
        for (float[] row : fb) {
            for (int j = 0; j < row.length; j++) {
                float v = row[j];
                assertFalse(Float.isNaN(v) || Float.isInfinite(v));
                if (j > 0 && v != row[j - 1]) {
                    differs = true;
                }
                min = Math.min(min, v);
                max = Math.max(max, v);
            }
        }
        assertTrue(differs, "不同 mel 频带的能量不该全部相等");
        assertTrue(max - min > 0.1f, "正弦音的能量应有明显起伏");
    }

    @Test
    void lfrPadsLeftWithFirstFrameAndRightWithLast() {
        float[][] frames = new float[4][80];
        for (int t = 0; t < 4; t++) {
            for (int j = 0; j < 80; j++) {
                frames[t][j] = t + 1;
            }
        }
        float[][] out = VoiceLfr.apply(frames, 7, 6);
        assertEquals(1, out.length);
        assertEquals(560, out[0].length);
        for (int block = 0; block < 7; block++) {
            float expect = switch (block) {
                case 0, 1, 2, 3 -> 1f;
                case 4 -> 2f;
                case 5 -> 3f;
                default -> 4f;
            };
            assertEquals(expect, out[0][block * 80], "第 " + block + " 块应是帧 " + expect);
        }
    }

    @Test
    void lfrTailPadsWithLastFrame() {
        float[][] frames = new float[13][80];
        for (int t = 0; t < 13; t++) {
            for (int j = 0; j < 80; j++) {
                frames[t][j] = t + 1;
            }
        }
        float[][] out = VoiceLfr.apply(frames, 7, 6);
        assertEquals(3, out.length);
        float[] last = out[2];
        float[] expect = {10, 11, 12, 13, 13, 13, 13};
        for (int block = 0; block < 7; block++) {
            assertEquals(expect[block], last[block * 80], "尾块 " + block);
        }
    }

    @Test
    void emptyFramesStayEmpty() {
        assertEquals(0, VoiceLfr.apply(new float[0][80], 7, 6).length);
    }

    @Test
    void cmvnAppliesNegMeanThenInvStddev() {
        float[][] frames = {{1f, 2f}, {3f, 4f}};
        VoiceLfr.applyCmvn(frames, new float[]{0.5f, -1f}, new float[]{2f, 0.5f});
        assertEquals(3f, frames[0][0], 1e-6f);
        assertEquals(0.5f, frames[0][1], 1e-6f);
        assertEquals(7f, frames[1][0], 1e-6f);
        assertEquals(1.5f, frames[1][1], 1e-6f);
    }
}
