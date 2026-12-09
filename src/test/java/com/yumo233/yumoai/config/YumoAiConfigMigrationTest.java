package com.yumo233.yumoai.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 旧版主配置的迁移用例：拆分后 {@link YumoAiConfig} 的 spec 里已经没有硬件键了，
 * NeoForge 加载时会用 {@code correct(...)} 把它们删掉，同时玩家自己的设置一个都不能少。
 */
class YumoAiConfigMigrationTest {

    private static CommentedConfig parse(String toml) {
        return new TomlParser().parse(new StringReader(toml));
    }

    private static Object get(Config config, String table, String key) {
        Config section = config.get(table);
        return section == null ? null : section.get(key);
    }

    private static final String OLD_STYLE = """
            [hud]
            	enabled = false
            	anchor = "TOP_RIGHT"
            	offsetX = 42
            	offsetY = 24

            [engine]
            	port = 11999
            	autoStart = false
            	modelFile = "old-model.gguf"
            	dir = "../shared-ai"
            	idleMinutes = 3

            [share]
            	enabled = true
            	maxSlots = 3
            	manualNodes = ["127.0.0.1:25616|key|model"]

            [hardware]
            	probed = true
            	vramTotalMb = 6141
            	source = "nvidia-smi"
            """;

    @Test
    void oldHardwareKeysAreDropped() {
        CommentedConfig config = parse(OLD_STYLE);
        YumoAiConfig.SPEC.correct(config);

        assertNull(config.get("hardware"), "整段 [hardware] 应被删掉");
        assertNull(get(config, "engine", "autoStart"), "engine.autoStart 应被删掉");
        assertNull(get(config, "share", "enabled"), "share.enabled 应被删掉");
        assertNull(get(config, "share", "maxSlots"), "share.maxSlots 应被删掉");
    }

    @Test
    void playerSettingsSurviveMigration() {
        CommentedConfig config = parse(OLD_STYLE);
        YumoAiConfig.SPEC.correct(config);

        assertEquals(false, get(config, "hud", "enabled"));
        assertEquals("TOP_RIGHT", get(config, "hud", "anchor"));
        assertEquals(42, get(config, "hud", "offsetX"));
        assertEquals(24, get(config, "hud", "offsetY"));

        assertEquals(11999, get(config, "engine", "port"));
        assertEquals("old-model.gguf", get(config, "engine", "modelFile"));
        assertEquals("../shared-ai", get(config, "engine", "dir"));
        assertEquals(3, get(config, "engine", "idleMinutes"));

        assertEquals(List.of("127.0.0.1:25616|key|model"),
                get(config, "share", "manualNodes"));
    }

    @Test
    void newHardwareSpecStartsWithNoProbe() {
        CommentedConfig hardware = CommentedConfig.inMemory();
        YumoAiHardwareConfig.SPEC.correct(hardware);

        assertEquals(6, hardware.size(), "correct 之后应有完整六键");
        assertEquals(false, hardware.get("probed"));
        assertEquals(0L, ((Number) hardware.get("vramTotalMb")).longValue());
        assertEquals("", hardware.get("source"));
        assertEquals(true, hardware.get("engineAutoStart"));
        assertEquals(false, hardware.get("shareEnabled"));
        assertEquals(1L, ((Number) hardware.get("shareMaxSlots")).longValue());
    }

    @Test
    void deprecatedMainSpecHasNoHardwareKeys() {
        assertFalse(YumoAiConfig.SPEC.getSpec().valueMap().keySet().stream()
                .anyMatch(k -> k.startsWith("hardware")));
        assertFalse(YumoAiConfig.SPEC.getSpec().valueMap().keySet().stream()
                .anyMatch(k -> k.startsWith("engine.autoStart")));
        assertFalse(YumoAiConfig.SPEC.getSpec().valueMap().keySet().stream()
                .anyMatch(k -> k.startsWith("share.enabled")));
        assertFalse(YumoAiConfig.SPEC.getSpec().valueMap().keySet().stream()
                .anyMatch(k -> k.startsWith("share.maxSlots")));
    }
}
