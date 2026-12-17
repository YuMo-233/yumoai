package com.yumo233.yumoai.client.voice;

/** SenseVoice 的 LFR（低帧率拼接）与 CMVN 归一化，纯 Java。 */
public final class VoiceLfr {

    private VoiceLfr() {
    }

    /**
     * LFR：窗口 m 帧、步长 n 帧，左侧补首帧、右侧补末帧，按行展开成 dim*m 维。
     * 帧数公式与 sherpa-onnx ApplyLfr 一致：{@code 1 + (frames - 1) / shift}。
     */
    public static float[][] apply(float[][] frames, int windowSize, int windowShift) {
        if (frames == null || frames.length == 0) {
            return new float[0][];
        }
        if (windowSize <= 0 || windowShift <= 0) {
            throw new IllegalArgumentException("LFR window_size/window_shift 必须大于 0");
        }
        int inputFrames = frames.length;
        int dim = frames[0].length;
        int leftContext = (windowSize - 1) / 2;
        int outputFrames = 1 + (inputFrames - 1) / windowShift;
        int outputDim = dim * windowSize;
        float[][] out = new float[outputFrames][outputDim];
        for (int i = 0; i < outputFrames; i++) {
            int center = i * windowShift;
            for (int j = 0; j < windowSize; j++) {
                int idx = center + j - leftContext;
                if (idx < 0) {
                    idx = 0;
                }
                if (idx >= inputFrames) {
                    idx = inputFrames - 1;
                }
                System.arraycopy(frames[idx], 0, out[i], j * dim, dim);
            }
        }
        return out;
    }

    /** CMVN：{@code x = (x + neg_mean) * inv_stddev}，原地改写。 */
    public static void applyCmvn(float[][] frames, float[] negMean, float[] invStddev) {
        if (frames == null || frames.length == 0 || negMean == null || invStddev == null) {
            return;
        }
        for (float[] row : frames) {
            for (int i = 0; i < row.length; i++) {
                row[i] = (row[i] + negMean[i]) * invStddev[i];
            }
        }
    }
}
