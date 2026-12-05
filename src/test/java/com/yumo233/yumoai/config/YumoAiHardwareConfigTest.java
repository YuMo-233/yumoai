package com.yumo233.yumoai.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.electronwill.nightconfig.toml.TomlWriter;
import java.io.StringReader;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;

/**
 * {@link YumoAiHardwareConfig} 的纯 TOML 用例：不启 MC，只验键名、默认值与坏输入兜底。
 *
 * <p>走的是和 NeoForge 加载时同一套 {@code SPEC.correct(...)}：缺字段补默认、类型不对回默认、
 * 空文件不炸。解析用 NightConfig 的 TOML 解析器，和游戏里读文件是同一个实现。</p>
 */
class YumoAiHardwareConfigTest {

    private static CommentedConfig parse(String toml) {
        return new TomlParser().parse(new StringReader(toml));
    }

    private static YumoAiHardwareConfig.Snapshot snapshot(String toml) {
        CommentedConfig config = parse(toml);
        YumoAiHardwareConfig.SPEC.correct(config);
        return YumoAiHardwareConfig.read(config);
    }

    @Test
    void fileAndKeysMatchContract() {
        assertEquals("yumoai-hardware.toml", YumoAiHardwareConfig.FILE_NAME);
        assertEquals(6, YumoAiHardwareConfig.SPEC.getSpec().valueMap().size());
        assertTrue(YumoAiHardwareConfig.SPEC.getSpec().valueMap().keySet()
                .containsAll(java.util.List.of(
                        "probed", "vramTotalMb", "source",
                        "engineAutoStart", "shareEnabled", "shareMaxSlots")));
    }

    @Test
    void roundTripKeepsEveryValue() {
        CommentedConfig original = CommentedConfig.inMemory();
        original.set("probed", true);
        original.set("vramTotalMb", 6141);
        original.set("source", "nvidia-smi");
        original.set("engineAutoStart", false);
        original.set("shareEnabled", true);
        original.set("shareMaxSlots", 2);

        StringWriter out = new StringWriter();
        new TomlWriter().write(original, out);

        // 落盘再读回来，等价于「写文件 → 下次启动读文件」。
        String text = out.toString();
        assertTrue(text.contains("probed = true"), text);
        assertEquals(new YumoAiHardwareConfig.Snapshot(
                        true, 6141, "nvidia-smi", false, true, 2),
                snapshot(text));
    }

    @Test
    void emptyFileFallsBackToDefaults() {
        YumoAiHardwareConfig.Snapshot s = snapshot("");
        assertEquals(new YumoAiHardwareConfig.Snapshot(
                false, 0, "", true, false, 1), s);
    }

    @Test
    void commentsOnlyFileFallsBackToDefaults() {
        YumoAiHardwareConfig.Snapshot s = snapshot("""
                # 这个文件是空的，只有注释
                """);
        assertEquals(new YumoAiHardwareConfig.Snapshot(
                false, 0, "", true, false, 1), s);
    }

    @Test
    void missingFieldsFallBackToOneByOne() {
        YumoAiHardwareConfig.Snapshot s = snapshot("""
                probed = true
                vramTotalMb = 8192
                """);
        assertEquals(new YumoAiHardwareConfig.Snapshot(
                true, 8192, "", true, false, 1), s);
    }

    @Test
    void wrongTypesFallBackToDefaultsInsteadOfThrowing() {
        YumoAiHardwareConfig.Snapshot s = snapshot("""
                probed = "yes"
                vramTotalMb = "lots"
                source = 42
                engineAutoStart = "sure"
                shareEnabled = 3
                shareMaxSlots = "many"
                """);
        assertEquals(new YumoAiHardwareConfig.Snapshot(
                false, 0, "", true, false, 1), s);
    }

    @Test
    void outOfRangeNumbersAreClamped() {
        YumoAiHardwareConfig.Snapshot s = snapshot("""
                probed = true
                vramTotalMb = -5
                source = "none"
                engineAutoStart = true
                shareEnabled = false
                shareMaxSlots = 99
                """);
        assertEquals(new YumoAiHardwareConfig.Snapshot(
                true, 0, "none", true, false, 4), s);
    }

    @Test
    void unknownKeysAreDropped() {
        CommentedConfig config = parse("""
                probed = true
                engineAutoStart = true
                legacyHardwareKey = 1
                """);
        assertFalse(YumoAiHardwareConfig.SPEC.isCorrect(config));
        YumoAiHardwareConfig.SPEC.correct(config);
        assertTrue(YumoAiHardwareConfig.SPEC.isCorrect(config));
        assertNotNull(YumoAiHardwareConfig.read(config));
        assertFalse(config.contains("legacyHardwareKey"));
    }

    @Test
    void readKeepsWhitespaceOutOfSource() {
        YumoAiHardwareConfig.Snapshot s = snapshot("""
                probed = true
                source = "  registry  "
                """);
        assertEquals("registry", s.source());
    }
}
