package com.yumo233.yumoai.client.voice;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;

/** 语音识别相关路径解析（纯 Java，无 Minecraft 依赖，方便单测）。 */
public final class VoicePaths {

    /** 默认模型目录，相对引擎主目录（{@code <home>/models/asr/sensevoice-small-int8}）。 */
    public static final String DEFAULT_MODEL_DIR = "models/asr/sensevoice-small-int8";
    public static final String MODEL_FILE = "model.onnx";
    public static final String MODEL_INT8_FILE = "model.int8.onnx";
    public static final String TOKENS_FILE = "tokens.txt";
    /** 玩家词库目录：{@code <游戏目录>/config/yumoai-ai/voice-lexicon/}。 */
    public static final String CONFIG_OWNER_DIR = "yumoai-ai";
    public static final String LEXICON_DIR_NAME = "voice-lexicon";
    /** 模型下载地址（sherpa-onnx 官方发布包，int8 版约 0.24 GB）。 */
    public static final String MODEL_DOWNLOAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2";

    private VoicePaths() {
    }

    /**
     * 解析 ASR 模型目录。配置只接受相对引擎主目录的路径，绝对路径或越界路径一律退回默认值，
     * 这样整合包不会把别人机器上的路径带进来。
     */
    public static Path resolveModelDir(Path home, String configuredRelative) {
        if (home == null) {
            return null;
        }
        Path base = home.toAbsolutePath().normalize();
        String raw = configuredRelative == null ? "" : configuredRelative.trim();
        Path rel;
        try {
            rel = raw.isEmpty() ? Paths.get(DEFAULT_MODEL_DIR) : Paths.get(raw);
        } catch (InvalidPathException e) {
            rel = Paths.get(DEFAULT_MODEL_DIR);
        }
        if (rel.isAbsolute()) {
            rel = Paths.get(DEFAULT_MODEL_DIR);
        }
        Path resolved = base.resolve(rel).normalize();
        if (!resolved.startsWith(base)) {
            resolved = base.resolve(DEFAULT_MODEL_DIR).normalize();
        }
        return resolved;
    }

    /** 模型目录里的 ONNX 文件：优先 model.onnx，其次 model.int8.onnx，都没有返回 null。 */
    public static Path findModelFile(Path modelDir) {
        if (modelDir == null) {
            return null;
        }
        Path a = modelDir.resolve(MODEL_FILE);
        if (Files.isRegularFile(a)) {
            return a;
        }
        Path b = modelDir.resolve(MODEL_INT8_FILE);
        if (Files.isRegularFile(b)) {
            return b;
        }
        return null;
    }

    /** 玩家词库目录：{@code <configDir>/yumoai-ai/voice-lexicon}。 */
    public static Path resolveLexiconDir(Path configDir) {
        if (configDir == null) {
            return null;
        }
        return configDir.toAbsolutePath().normalize()
                .resolve(CONFIG_OWNER_DIR)
                .resolve(LEXICON_DIR_NAME)
                .normalize();
    }

    /** 模型缺失 / 不完整时给玩家看的中文提示。 */
    public static String missingModelHint(Path modelDir) {
        String dir = modelDir == null ? DEFAULT_MODEL_DIR : modelDir.toString();
        return "语音识别模型没找到。请把 SenseVoiceSmall int8 模型放到：" + dir
                + "（需要 model.onnx 与 tokens.txt，模型包里的 model.int8.onnx 也可以）。下载："
                + MODEL_DOWNLOAD_URL;
    }
}
