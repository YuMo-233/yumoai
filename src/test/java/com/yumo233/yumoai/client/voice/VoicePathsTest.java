package com.yumo233.yumoai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 语音模型与词库路径解析：只认相对引擎目录的路径，绝对路径退回默认。 */
class VoicePathsTest {

    @Test
    void defaultModelDirIsUnderEngineHome(@TempDir Path home) {
        Path p = VoicePaths.resolveModelDir(home, "");
        assertEquals(home.resolve("models/asr/sensevoice-small-int8").normalize(), p);
        assertEquals(p, VoicePaths.resolveModelDir(home, null));
    }

    @Test
    void relativeModelDirIsResolvedAgainstHome(@TempDir Path home) {
        assertEquals(home.resolve("models/asr/custom").normalize(),
                VoicePaths.resolveModelDir(home, "models/asr/custom"));
    }

    @Test
    void absoluteOrEscapingPathFallsBackToDefault(@TempDir Path home) {
        Path def = home.resolve(VoicePaths.DEFAULT_MODEL_DIR).normalize();
        assertEquals(def, VoicePaths.resolveModelDir(home, Path.of("/etc/asr").toString()));
        assertEquals(def, VoicePaths.resolveModelDir(home, "../outside"));
    }

    @Test
    void findsModelOnnxOrInt8Fallback(@TempDir Path dir) throws IOException {
        assertNull(VoicePaths.findModelFile(dir));
        Files.writeString(dir.resolve(VoicePaths.MODEL_INT8_FILE), "x");
        assertEquals(dir.resolve(VoicePaths.MODEL_INT8_FILE), VoicePaths.findModelFile(dir));
        Files.writeString(dir.resolve(VoicePaths.MODEL_FILE), "x");
        assertEquals(dir.resolve(VoicePaths.MODEL_FILE), VoicePaths.findModelFile(dir));
    }

    @Test
    void lexiconDirIsConfigYumoAiAiVoiceLexicon(@TempDir Path configDir) {
        assertEquals(configDir.resolve("yumoai-ai/voice-lexicon").normalize(),
                VoicePaths.resolveLexiconDir(configDir));
    }

    @Test
    void missingModelHintIsChineseAndActionable(@TempDir Path dir) {
        String hint = VoicePaths.missingModelHint(dir);
        assertNotNull(hint);
        assertTrue(hint.contains(dir.toString()));
        assertTrue(hint.contains("model.onnx"));
        assertTrue(hint.contains("tokens.txt"));
        assertTrue(hint.contains("https://"));
    }
}
