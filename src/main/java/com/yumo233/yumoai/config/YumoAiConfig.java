package com.yumo233.yumoai.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * 客户端配置 {@code config/yumoai-client.toml}。
 *
 * <p>NeoForge 自带 {@link ModConfigSpec}，不引第三方配置库。全部键都带中文说明和范围限制，
 * 玩家直接改 toml 也读得懂。</p>
 *
 * <p>改了值调 {@link #save()} 立即落盘 + 让 NeoForge 重新加载；UI 里则直接 set 后 save，
 * 再手动调对应的即时生效逻辑（比如 HUD 位置）。</p>
 */
public final class YumoAiConfig {

    /** HUD 贴哪个角。 */
    public enum HudAnchor {
        TOP_LEFT("左上"),
        TOP_RIGHT("右上"),
        BOTTOM_LEFT("左下"),
        BOTTOM_RIGHT("右下");

        private final String cn;

        HudAnchor(String cn) {
            this.cn = cn;
        }

        /** 中文名，给配置页按钮用。 */
        public String label() {
            return cn;
        }
    }

    /** 配置文件名，{@code registerConfig(Type, SPEC, FILE)} 用。 */
    public static final String FILE_NAME = "yumoai-client.toml";

    public static final ModConfigSpec SPEC;

    /** 注册到 {@code ModContainer} 的 spec，{@code IConfigScreenFactory} 要用同一个实例。 */
    public static ModConfigSpec spec() {
        return SPEC;
    }

    private static final ModConfigSpec.BooleanValue HUD_ENABLED;
    private static final ModConfigSpec.EnumValue<HudAnchor> HUD_ANCHOR;
    private static final ModConfigSpec.IntValue HUD_OFFSET_X;
    private static final ModConfigSpec.IntValue HUD_OFFSET_Y;
    private static final ModConfigSpec.IntValue ENGINE_PORT;
    private static final ModConfigSpec.BooleanValue ENGINE_AUTO_START;
    private static final ModConfigSpec.ConfigValue<String> ENGINE_MODEL_FILE;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.comment(
                "Yumo AI 客户端设置。",
                "改完保存立即生效，不用重启游戏。",
                "这个文件由 NeoForge 自动维护，缺了会按下面的默认值补回来。");
        b.push("hud");

        HUD_ENABLED = b
                .comment("左下角 HUD 是否显示（按 V 的聊天面板不受这一项影响）")
                .define("enabled", true);
        HUD_ANCHOR = b
                .comment("HUD 贴哪个角", "可选 TOP_LEFT / TOP_RIGHT / BOTTOM_LEFT / BOTTOM_RIGHT")
                .defineEnum("anchor", HudAnchor.BOTTOM_LEFT);
        HUD_OFFSET_X = b
                .comment("水平偏移（像素，0-2000）")
                .defineInRange("offsetX", 10, 0, 2000);
        HUD_OFFSET_Y = b
                .comment("垂直偏移（像素，0-2000）")
                .defineInRange("offsetY", 10, 0, 2000);

        b.pop();
        b.push("engine");

        ENGINE_PORT = b
                .comment("本地 llama-server 的端口", "改了要重开引擎（/yumoai off 再 /yumoai on）才生效")
                .defineInRange("port", 11434, 1024, 65535);
        ENGINE_AUTO_START = b
                .comment("进游戏自动拉起引擎")
                .define("autoStart", true);
        ENGINE_MODEL_FILE = b
                .comment("要加载的模型文件名，留空就用 models/ 目录里第一个 .gguf")
                .define("modelFile", "");

        b.pop();

        SPEC = b.build();
    }

    private YumoAiConfig() {
    }

    private static boolean loaded() {
        return SPEC.isLoaded();
    }

    private static void save() {
        try {
            SPEC.save();
        } catch (Exception e) {
            com.yumo233.yumoai.YumoAiMod.LOGGER.warn("[yumoai-ai] 保存配置失败：{}", e.toString());
        }
    }

    // ------------------------------------------------------------------ 读取

    public static boolean hudEnabled() {
        return !loaded() || HUD_ENABLED.get();
    }

    public static HudAnchor hudAnchor() {
        return !loaded() ? HudAnchor.BOTTOM_LEFT : HUD_ANCHOR.get();
    }

    public static int hudOffsetX() {
        return !loaded() ? 10 : HUD_OFFSET_X.get();
    }

    public static int hudOffsetY() {
        return !loaded() ? 10 : HUD_OFFSET_Y.get();
    }

    /** 引擎端口。引擎没起来时读这个值。 */
    public static int enginePort() {
        return !loaded() ? 11434 : ENGINE_PORT.get();
    }

    public static boolean engineAutoStart() {
        return !loaded() || ENGINE_AUTO_START.get();
    }

    public static String engineModelFile() {
        if (!loaded()) {
            return "";
        }
        String s = ENGINE_MODEL_FILE.get();
        return s == null ? "" : s.trim();
    }

    // ------------------------------------------------------------------ 写入（供配置页用）

    public static void setHudEnabled(boolean value) {
        HUD_ENABLED.set(value);
        save();
    }

    public static void setHudAnchor(HudAnchor value) {
        HUD_ANCHOR.set(value);
        save();
    }

    /** 钳到 0-2000，写进去。 */
    public static void setHudOffset(int x, int y) {
        HUD_OFFSET_X.set(clampOffset(x));
        HUD_OFFSET_Y.set(clampOffset(y));
        save();
    }

    public static void setEnginePort(int value) {
        ENGINE_PORT.set(clampPort(value));
        save();
    }

    public static void setEngineAutoStart(boolean value) {
        ENGINE_AUTO_START.set(value);
        save();
    }

    public static void setEngineModelFile(String value) {
        ENGINE_MODEL_FILE.set(value == null ? "" : value.trim());
        save();
    }

    private static int clampOffset(int v) {
        return Math.max(0, Math.min(2000, v));
    }

    private static int clampPort(int v) {
        return Math.max(1024, Math.min(65535, v));
    }
}
