package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link EnginePaths} 的路径解析。全部用 {@link TempDir} 里的真目录，不加载游戏。
 *
 * <p>覆盖工单 P2 要求的六种：相对、绝对、{@code ..}、纯文件名、留空、目录不存在。</p>
 */
class EnginePathsTest {

    private static void touch(Path file) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, "x", StandardCharsets.UTF_8);
    }

    /** 造一个能起引擎的最小目录：bin/llama-server.exe + models/a.gguf。 */
    private static Path makeEngineHome(Path root) throws IOException {
        touch(root.resolve("bin").resolve(EnginePaths.ENGINE_EXE));
        touch(root.resolve("models").resolve("a.gguf"));
        return root;
    }

    @Test
    void relativeDirResolvesAgainstGameDir(@TempDir Path gameDir) {
        Path home = EnginePaths.resolveHome(gameDir, "yumoai-ai", null);
        assertEquals(gameDir.resolve("yumoai-ai").normalize(), home);
        assertTrue(home.isAbsolute(), "解析结果必须是绝对路径");
    }

    @Test
    void absoluteDirIsUsedAsIs(@TempDir Path gameDir, @TempDir Path engineDir) {
        Path home = EnginePaths.resolveHome(gameDir, engineDir.toString(), null);
        assertEquals(engineDir.toAbsolutePath().normalize(), home);
    }

    @Test
    void dotDotCanEscapeGameDir(@TempDir Path gameDir) throws IOException {
        Path sub = Files.createDirectories(gameDir.resolve("instances").resolve("one"));
        Path home = EnginePaths.resolveHome(sub, "../../shared-ai", null);
        assertEquals(gameDir.resolve("shared-ai").normalize(), home);
    }

    @Test
    void envHomeWinsOverConfigAndDefault(@TempDir Path gameDir, @TempDir Path envDir) {
        Path home = EnginePaths.resolveHome(gameDir, "ignored-dir", envDir.toString());
        assertEquals(envDir.toAbsolutePath().normalize(), home);

        Path fromDefault = EnginePaths.resolveHome(gameDir, "", null);
        assertEquals(gameDir.resolve(EnginePaths.DEFAULT_DIR).normalize(), fromDefault);
    }

    @Test
    void plainFileNameLooksInsideModelsAndIgnoresCase(@TempDir Path root) throws IOException {
        Path home = makeEngineHome(root);
        touch(root.resolve("models").resolve("Qwen-7B.GGUF"));

        Path picked = EnginePaths.resolveModel(home, "qwen-7b.gguf");
        assertNotNull(picked);
        assertTrue(Files.isRegularFile(picked), "大小写不同也要落到真文件上");
        assertEquals("qwen-7b.gguf", picked.getFileName().toString().toLowerCase(java.util.Locale.ROOT));
    }

    @Test
    void relativeModelPathResolvesAgainstEngineHome(@TempDir Path root) throws IOException {
        Path home = makeEngineHome(root.resolve("engine"));
        Path shared = root.resolve("shared").resolve("b.gguf");
        touch(shared);

        Path picked = EnginePaths.resolveModel(home, "../shared/b.gguf");
        assertNotNull(picked);
        assertEquals(shared.normalize(), picked);
        assertTrue(Files.isRegularFile(picked));
    }

    @Test
    void absoluteModelPathIsUsedAsIs(@TempDir Path root, @TempDir Path elsewhere) throws IOException {
        Path home = makeEngineHome(root);
        Path model = elsewhere.resolve("c.gguf");
        touch(model);

        Path picked = EnginePaths.resolveModel(home, model.toString());
        assertEquals(model.toAbsolutePath().normalize(), picked);
    }

    @Test
    void blankModelFileTakesFirstSortedGguf(@TempDir Path root) throws IOException {
        Path home = makeEngineHome(root);
        Path models = root.resolve("models");
        Files.delete(models.resolve("a.gguf"));
        touch(models.resolve("b-model.gguf"));
        touch(models.resolve("z-model.gguf"));
        touch(models.resolve("MMPROJ-F16.gguf"));
        assertEquals("MMPROJ-F16.gguf", EnginePaths.resolveMmproj(home, "MMPROJ-F16.gguf").getFileName().toString());
        touch(models.resolve("readme.txt"));

        assertEquals("b-model.gguf", EnginePaths.resolveModel(home, "").getFileName().toString());
        assertEquals("b-model.gguf", EnginePaths.resolveModel(home, "   ").getFileName().toString());
        assertEquals(java.util.List.of("b-model.gguf", "z-model.gguf"), EnginePaths.listModels(models));
    }

    @Test
    void automaticChatModelSelectionSkipsDedicatedFunctionGemma(@TempDir Path root) throws IOException {
        Path models = root.resolve("models");
        Path functionGemma = models.resolve("FUNCTIONGEMMA-270M-IT.GGUF");
        touch(functionGemma);
        assertNull(EnginePaths.resolveModel(root, ""));
        assertTrue(Files.isSameFile(functionGemma, EnginePaths.resolveModel(root, EnginePaths.FUNCTION_GEMMA_MODEL)));

        Path qwen = models.resolve("qwen.gguf");
        touch(qwen);
        assertEquals(qwen, EnginePaths.resolveModel(root, ""));
    }

    @Test
    void missingModelReturnsNull(@TempDir Path root) throws IOException {
        Path home = makeEngineHome(root);
        Files.delete(root.resolve("models").resolve("a.gguf"));

        assertNull(EnginePaths.resolveModel(home, ""), "一个 .gguf 都没有时必须是 null");
        assertFalse(Files.isRegularFile(EnginePaths.resolveModel(home, "nope.gguf")));

        EnginePaths.Layout layout = EnginePaths.inspect(root.getParent(), root.getFileName().toString(),
                null, "");
        assertEquals(EnginePaths.Missing.MODEL_FILE, layout.missing());
        assertEquals("", layout.detail());
    }

    @Test
    void missingHomeIsReportedNotThrown(@TempDir Path gameDir) {
        EnginePaths.Layout layout = EnginePaths.inspect(gameDir, "not-there", null, "");
        assertEquals(EnginePaths.Missing.HOME_DIR, layout.missing());
        assertFalse(layout.ok());
        assertEquals(gameDir.resolve("not-there").normalize(), layout.home());
    }

    @Test
    void missingExeIsReported(@TempDir Path root) throws IOException {
        touch(root.resolve("models").resolve("a.gguf"));
        EnginePaths.Layout layout = EnginePaths.inspect(root.getParent(), root.getFileName().toString(),
                null, "");
        assertEquals(EnginePaths.Missing.ENGINE_EXE, layout.missing());
    }

    @Test
    void completeLayoutIsOkAndMatchesRuntimePieces(@TempDir Path root) throws IOException {
        makeEngineHome(root);
        EnginePaths.Layout layout = EnginePaths.inspect(root.getParent(), root.getFileName().toString(),
                null, "a.gguf");
        assertTrue(layout.ok(), "目录、引擎、模型齐全时不能报缺");
        assertEquals(EnginePaths.Missing.NONE, layout.missing());
        assertEquals(root.resolve("bin").resolve(EnginePaths.ENGINE_EXE), layout.exe());
        assertEquals(root.resolve("models").resolve("a.gguf"), layout.model());
    }
}
