package com.yumo233.yumoai.client.voice;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SenseVoiceSmall（sherpa-onnx 导出的 int8 ONNX）在 ONNX Runtime Java 上的纯 CPU 推理。
 *
 * <p>前端（80 维 log-mel fbank → LFR → CMVN）全部用纯 Java 实现，线程数 2~4，不占显存，
 * 录音与识别结果都不出本机。</p>
 */
public final class SenseVoiceOnnx implements SpeechRecognizer {

    private static final String INPUT_X = "x";
    private static final String INPUT_LEN = "x_length";
    private static final String INPUT_LANG = "language";
    private static final String INPUT_NORM = "text_norm";
    private static final String OUTPUT_LOGITS = "logits";
    private static final int FEATURE_DIM = 80;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String[] tokens;
    private final int blankId;
    private final int windowSize;
    private final int windowShift;
    private final float[] negMean;
    private final float[] invStddev;
    private final boolean normalizeSamples;
    private final int languageId;
    private final int textNormId;

    private SenseVoiceOnnx(OrtEnvironment env, OrtSession session, String[] tokens, Map<String, String> meta) {
        this.env = env;
        this.session = session;
        this.tokens = tokens;
        this.blankId = metaInt(meta, "blank_id", 0);
        int win = metaInt(meta, "lfr_window_size", metaInt(meta, "window_size", 7));
        int shift = metaInt(meta, "lfr_window_shift", metaInt(meta, "window_shift", 6));
        if (win <= 0 || shift <= 0) {
            throw metadataError("LFR 参数不合法（window_size=" + win + ", window_shift=" + shift + "）");
        }
        this.windowSize = win;
        this.windowShift = shift;
        int dim = FEATURE_DIM * win;
        this.negMean = requiredFloats(meta, "neg_mean", dim);
        this.invStddev = requiredFloats(meta, "inv_stddev", dim);
        String norm = meta.get("normalize_samples");
        this.normalizeSamples = norm == null || !norm.trim().equals("0");
        this.languageId = metaInt(meta, "lang_auto", 0);
        this.textNormId = metaInt(meta, "without_itn", 0);
    }

    private static IllegalStateException metadataError(String detail) {
        return new IllegalStateException("这个 ONNX 模型不是 sherpa-onnx 导出的 SenseVoice 模型（" + detail
                + "）。请下载 sherpa-onnx 的 SenseVoiceSmall int8 模型放到模型目录；下载：" + VoicePaths.MODEL_DOWNLOAD_URL);
    }

    /** 打开模型目录（里面放 model.onnx 或 model.int8.onnx 以及 tokens.txt）。 */
    public static SenseVoiceOnnx open(Path modelDir, int threads) {
        if (modelDir == null) {
            throw new IllegalArgumentException(VoicePaths.missingModelHint(null));
        }
        Path modelFile = VoicePaths.findModelFile(modelDir);
        if (modelFile == null) {
            throw new IllegalStateException(VoicePaths.missingModelHint(modelDir));
        }
        Path tokensFile = modelDir.resolve(VoicePaths.TOKENS_FILE);
        if (!Files.isRegularFile(tokensFile)) {
            throw new IllegalStateException("语音识别模型目录缺少 tokens.txt：" + tokensFile
                    + "。请把模型包里的 tokens.txt 和 ONNX 文件放在同一个目录；下载：" + VoicePaths.MODEL_DOWNLOAD_URL);
        }
        String[] tokens;
        try {
            tokens = VoiceCtc.parseTokens(Files.readAllLines(tokensFile, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("读取 tokens.txt 失败：" + describe(e) + "（文件：" + tokensFile + "）", e);
        }
        int useThreads = Math.max(2, Math.min(4, threads));
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        OrtSession session = null;
        try {
            options.setIntraOpNumThreads(useThreads);
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
            session = env.createSession(modelFile.toString(), options);
            Map<String, String> meta = session.getMetadata().getCustomMetadata();
            if (meta == null || meta.isEmpty()) {
                throw metadataError("模型里没有自定义元数据");
            }
            return new SenseVoiceOnnx(env, session, tokens, meta);
        } catch (IllegalStateException e) {
            closeQuietly(session);
            throw e;
        } catch (Exception e) {
            closeQuietly(session);
            throw new IllegalStateException("加载语音识别模型失败：" + describe(e) + "。模型目录：" + modelDir
                    + "；下载：" + VoicePaths.MODEL_DOWNLOAD_URL, e);
        } finally {
            try {
                options.close();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public synchronized String transcribe(float[] samples16k) throws Exception {
        if (samples16k == null || samples16k.length < VoiceFbank.FRAME_LENGTH) {
            return "";
        }
        float[] input = samples16k;
        if (!normalizeSamples) {
            input = new float[samples16k.length];
            for (int i = 0; i < samples16k.length; i++) {
                input[i] = samples16k[i] * 32768f;
            }
        }
        float[][] fbank = VoiceFbank.compute(input);
        if (fbank.length == 0) {
            return "";
        }
        float[][] lfr = VoiceLfr.apply(fbank, windowSize, windowShift);
        VoiceLfr.applyCmvn(lfr, negMean, invStddev);
        int frames = lfr.length;
        int dim = lfr[0].length;
        float[] flat = new float[frames * dim];
        for (int i = 0; i < frames; i++) {
            System.arraycopy(lfr[i], 0, flat, i * dim, dim);
        }
        try (OnnxTensor x = OnnxTensor.createTensor(env, FloatBuffer.wrap(flat), new long[]{1L, frames, dim});
                OnnxTensor xLength = integerInput(INPUT_LEN, frames);
                OnnxTensor language = integerInput(INPUT_LANG, languageId);
                OnnxTensor textNorm = integerInput(INPUT_NORM, textNormId)) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put(INPUT_X, x);
            inputs.put(INPUT_LEN, xLength);
            inputs.put(INPUT_LANG, language);
            inputs.put(INPUT_NORM, textNorm);
            try (OrtSession.Result result = session.run(inputs)) {
                OnnxValue value = result.get(OUTPUT_LOGITS).orElse(null);
                if (value == null) {
                    value = result.get(0);
                }
                if (!(value instanceof OnnxTensor tensor)) {
                    throw new IllegalStateException("模型输出不是张量");
                }
                long[] shape = ((TensorInfo) tensor.getInfo()).getShape();
                float[] logits = flattenFloats(tensor.getValue());
                int vocab = shape.length >= 3 && shape[2] > 0 ? (int) shape[2] : tokens.length;
                int outFrames = shape.length >= 2 && shape[1] > 0 ? (int) shape[1]
                        : (vocab > 0 ? logits.length / vocab : 0);
                if (vocab <= 0 || outFrames <= 0) {
                    return "";
                }
                return VoiceCtc.decode(logits, outFrames, vocab, blankId, tokens);
            }
        }
    }

    // 不同导出版本的长度与控制参数可能分别使用 int32 或 int64。
    private OnnxTensor integerInput(String name, int value) throws ai.onnxruntime.OrtException {
        var node = session.getInputInfo().get(name);
        if (node == null || !(node.getInfo() instanceof TensorInfo info)) {
            throw new IllegalStateException("语音模型缺少输入 " + name);
        }
        return switch (info.type) {
            case INT32 -> OnnxTensor.createTensor(env, IntBuffer.wrap(new int[]{value}), new long[]{1L});
            case INT64 -> OnnxTensor.createTensor(env, LongBuffer.wrap(new long[]{value}), new long[]{1L});
            default -> throw new IllegalStateException("语音模型输入类型不支持 " + name + " " + info.type);
        };
    }

    @Override
    public synchronized void close() {
        closeQuietly(session);
    }

    private static void closeQuietly(OrtSession session) {
        if (session != null) {
            try {
                session.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static float[] flattenFloats(Object value) {
        if (value instanceof float[] a) {
            return a;
        }
        if (value instanceof float[][] a2) {
            int len = 0;
            for (float[] row : a2) {
                len += row.length;
            }
            float[] out = new float[len];
            int p = 0;
            for (float[] row : a2) {
                System.arraycopy(row, 0, out, p, row.length);
                p += row.length;
            }
            return out;
        }
        if (value instanceof float[][][] a3) {
            int len = 0;
            for (float[][] m : a3) {
                for (float[] row : m) {
                    len += row.length;
                }
            }
            float[] out = new float[len];
            int p = 0;
            for (float[][] m : a3) {
                for (float[] row : m) {
                    System.arraycopy(row, 0, out, p, row.length);
                    p += row.length;
                }
            }
            return out;
        }
        throw new IllegalStateException("模型输出不是 float 张量："
                + (value == null ? "null" : value.getClass().getName()));
    }

    private static int metaInt(Map<String, String> meta, String key, int def) {
        String v = meta.get(key);
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static float[] requiredFloats(Map<String, String> meta, String key, int expected) {
        String raw = meta.get(key);
        if (raw == null || raw.isBlank()) {
            throw metadataError("缺少 " + key);
        }
        String[] parts = raw.trim().split(",");
        if (parts.length != expected) {
            throw metadataError(key + " 长度不对（期望 " + expected + "，实际 " + parts.length + "）");
        }
        float[] out = new float[expected];
        for (int i = 0; i < expected; i++) {
            try {
                out[i] = Float.parseFloat(parts[i].trim());
            } catch (NumberFormatException e) {
                throw metadataError(key + " 不是数字");
            }
        }
        return out;
    }

    private static String describe(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }
}
