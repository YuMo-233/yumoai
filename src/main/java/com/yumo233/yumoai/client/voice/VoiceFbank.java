package com.yumo233.yumoai.client.voice;

/** Kaldi 风格 80 维 log-mel fbank（SenseVoice 前端），纯 Java 实现。 */
public final class VoiceFbank {

    public static final int SAMPLE_RATE = 16000;
    public static final int FRAME_LENGTH = 400;
    public static final int FRAME_SHIFT = 160;
    public static final int FFT_SIZE = 512;
    public static final int NUM_BINS = 80;
    public static final int NUM_FFT_BINS = FFT_SIZE / 2;
    public static final double LOW_FREQ = 20.0;
    public static final double HIGH_FREQ = 8000.0;
    public static final double PREEMPH_COEFF = 0.97;
    public static final float LOG_FLOOR = 1.1920929e-7f;

    private static final double TWO_PI = 2.0 * Math.PI;
    private static final VoiceFbank DEFAULT = new VoiceFbank();

    private final float[] window = new float[FRAME_LENGTH];
    private final int[][] binOffset = new int[NUM_BINS][];
    private final float[][] binWeight = new float[NUM_BINS][];

    public VoiceFbank() {
        double a = TWO_PI / (FRAME_LENGTH - 1);
        for (int i = 0; i < FRAME_LENGTH; i++) {
            window[i] = (float) (0.54 - 0.46 * Math.cos(a * i));
        }
        double melLow = melScale(LOW_FREQ);
        double melHigh = melScale(HIGH_FREQ);
        double delta = (melHigh - melLow) / (NUM_BINS + 1);
        double fftBinWidth = (double) SAMPLE_RATE / FFT_SIZE;
        for (int bin = 0; bin < NUM_BINS; bin++) {
            double left = melLow + bin * delta;
            double center = melLow + (bin + 1) * delta;
            double right = melLow + (bin + 2) * delta;
            int first = -1;
            int last = -1;
            float[] tmp = new float[NUM_FFT_BINS];
            for (int i = 0; i < NUM_FFT_BINS; i++) {
                double freq = fftBinWidth * i;
                double mel = melScale(freq);
                if (mel > left && mel < right) {
                    double weight;
                    if (mel <= center) {
                        weight = (mel - left) / (center - left);
                    } else {
                        weight = (right - mel) / (right - center);
                    }
                    tmp[i] = (float) weight;
                    if (first < 0) {
                        first = i;
                    }
                        last = i;
                    }
                }
            if (first < 0) {
                throw new IllegalStateException("mel 滤波器为空：bin=" + bin);
            }
            int len = last - first + 1;
            binOffset[bin] = new int[]{first};
            binWeight[bin] = new float[len];
            System.arraycopy(tmp, first, binWeight[bin], 0, len);
        }
    }

    public static double melScale(double freq) {
        return 1127.0 * Math.log(1.0 + freq / 700.0);
    }

    /** 采样数（16 kHz）→ 帧数，snip_edges=true：不足一帧返回 0。 */
    public static int numFrames(int numSamples) {
        if (numSamples < FRAME_LENGTH) {
            return 0;
        }
        return 1 + (numSamples - FRAME_LENGTH) / FRAME_SHIFT;
    }

    public static float[][] compute(float[] samples) {
        return DEFAULT.computeFrames(samples);
    }

    public float[][] computeFrames(float[] samples) {
        if (samples == null) {
            return new float[0][];
        }
        int frames = numFrames(samples.length);
        float[][] out = new float[frames][NUM_BINS];
        double[] re = new double[FFT_SIZE];
        double[] im = new double[FFT_SIZE];
        float[] buf = new float[FRAME_LENGTH];
        for (int f = 0; f < frames; f++) {
            int start = f * FRAME_SHIFT;
            System.arraycopy(samples, start, buf, 0, FRAME_LENGTH);
            // remove_dc_offset
            float mean = 0f;
            for (int i = 0; i < FRAME_LENGTH; i++) {
                mean += buf[i];
            }
            mean /= FRAME_LENGTH;
            for (int i = 0; i < FRAME_LENGTH; i++) {
                buf[i] -= mean;
            }
            // preemph：从后往前，最后一个 d[0] 也乘 (1-coeff)
            for (int i = FRAME_LENGTH - 1; i > 0; i--) {
                buf[i] -= (float) PREEMPH_COEFF * buf[i - 1];
            }
            buf[0] -= (float) PREEMPH_COEFF * buf[0];
            // window
            for (int i = 0; i < FRAME_LENGTH; i++) {
                buf[i] *= window[i];
            }
            for (int i = 0; i < FFT_SIZE; i++) {
                re[i] = i < FRAME_LENGTH ? buf[i] : 0.0;
                im[i] = 0.0;
            }
            fft(re, im);
            float[] power = new float[NUM_FFT_BINS];
            power[0] = (float) (re[0] * re[0]);
            for (int k = 1; k < NUM_FFT_BINS; k++) {
                power[k] = (float) (re[k] * re[k] + im[k] * im[k]);
            }
            for (int bin = 0; bin < NUM_BINS; bin++) {
                int first = binOffset[bin][0];
                float[] w = binWeight[bin];
                float energy = 0f;
                for (int k = 0; k < w.length; k++) {
                    energy += w[k] * power[first + k];
                }
                if (energy < LOG_FLOOR) {
                    energy = LOG_FLOOR;
                }
                out[f][bin] = (float) Math.log(energy);
            }
        }
        return out;
    }

    /** 原地基 2 FFT（长度必须是 2 的幂）。 */
    private static void fft(double[] re, double[] im) {
        int n = re.length;
        int j = 0;
        for (int i = 1; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) {
                j ^= bit;
            }
            j ^= bit;
            if (i < j) {
                double tr = re[i];
                re[i] = re[j];
                re[j] = tr;
                double ti = im[i];
                im[i] = im[j];
                im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -TWO_PI / len;
            double wRe = Math.cos(ang);
            double wIm = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double curRe = 1.0;
                double curIm = 0.0;
                for (int k = 0; k < len / 2; k++) {
                    int u = i + k;
                    int v = i + k + len / 2;
                    double xRe = re[v] * curRe - im[v] * curIm;
                    double xIm = re[v] * curIm + im[v] * curRe;
                    double evenRe = re[u];
                    double evenIm = im[u];
                    re[u] = evenRe + xRe;
                    im[u] = evenIm + xIm;
                    re[v] = evenRe - xRe;
                    im[v] = evenIm - xIm;
                    double nextRe = curRe * wRe - curIm * wIm;
                    curIm = curRe * wIm + curIm * wRe;
                    curRe = nextRe;
                }
            }
        }
    }
}
