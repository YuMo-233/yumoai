package com.yumo233.yumoai.config;

import java.util.List;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * 客户端配置 {@code config/yumoai-client.toml}。
 *
 * <p>NeoForge 自带 {@link ModConfigSpec}，不引第三方配置库。全部键都带中文说明和范围限制，
 * 玩家直接改 toml 也读得懂。</p>
 *
 * <p>改了值调 {@link #save()} 立即落盘 + 让 NeoForge 重新加载；UI 里则直接 set 后 save，
 * 再手动调对应的即时生效逻辑（比如 HUD 位置）。</p>
 *
 * <p>这里只放「玩家自己说了算」的设置。第一次启动按本机硬件探测出来的结论
 * （是否自动启动引擎、是否共享算力、几个并发槽）单独放在
 * {@link YumoAiHardwareConfig}（{@code yumoai-hardware.toml}），整合包分发时删掉那个文件即可，
 * 本文件不用动。</p>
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
    private static final ModConfigSpec.ConfigValue<String> ENGINE_MODEL_FILE;
    private static final ModConfigSpec.ConfigValue<String> ENGINE_DIR;
    private static final ModConfigSpec.ConfigValue<String> ENGINE_MMPROJ;
    private static final ModConfigSpec.IntValue ENGINE_IDLE_MINUTES;
    private static final ModConfigSpec.ConfigValue<List<? extends String>> SHARE_MANUAL_NODES;
    private static final ModConfigSpec.BooleanValue VOICE_ENABLED;
    private static final ModConfigSpec.ConfigValue<String> VOICE_MODEL_DIR;
    private static final ModConfigSpec.IntValue VOICE_THREADS;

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
        ENGINE_MODEL_FILE = b
                .comment("要加载的模型文件名，留空就用 models/ 目录里第一个 .gguf")
                .define("modelFile", "");
        ENGINE_DIR = b
                .comment("引擎与模型所在的目录",
                        "相对游戏目录，可以写绝对路径，也可以用 .. 指到别处（多个实例共用一份引擎）。",
                        "整合包分发时请写相对路径，别写死别人机器上的绝对路径。")
                .define("dir", "yumoai-ai");
        ENGINE_MMPROJ = b
                .comment("视觉投影文件（mmproj）的路径，留空 = 这个模型看不了图。",
                        "可以写相对引擎目录的路径、models/ 下的文件名，或者绝对路径。",
                        "例如 models/ 里放了 mmproj-F16.gguf，这里写 mmproj-F16.gguf 就行。",
                        "配上之后引擎启动会带 --mmproj；改了这一项，下次对话前会自动重启引擎。",
                        "只有配了它，玩法模组才能用 YumoAi.sendPhoto 发截图给 AI 看。")
                .define("mmproj", "");
        ENGINE_IDLE_MINUTES = b
                .comment("引擎空闲多少分钟自动停：超过这个时间没有对话请求就关掉 llama-server",
                        "下次发消息、按 V 或 /yumoai on 时会自动重启，0 = 不自动停（一直常驻）")
                .defineInRange("idleMinutes", 10, 0, 1440);

        b.pop();
        b.push("voice");

        VOICE_ENABLED = b
                .comment("语音识别总开关（按住语音键说话，松开后识别结果填进聊天输入框）")
                .define("enabled", true);
        VOICE_MODEL_DIR = b
                .comment("语音识别模型目录，只写相对引擎目录的路径（写绝对路径会退回默认值）",
                        "目录里放 SenseVoiceSmall int8 模型（model.onnx 或 model.int8.onnx 和 tokens.txt）")
                .define("modelDir", "models/asr/sensevoice-small-int8");
        VOICE_THREADS = b
                .comment("语音识别 CPU 线程数（2-4，不占显存）")
                .defineInRange("threads", 2, 2, 4);

        b.pop();
        b.push("share");

        SHARE_MANUAL_NODES = b
                .comment("手动指定的可用节点，一行一个，格式 host:port|apiKey|modelId",
                        "节点表里没有合适的人（比如不在同一个服务器），或者自己调试时用。",
                        "modelId 必须和本机模型标识完全一致，否则不会连；留空表示不用手动节点。")
                .defineListAllowEmpty("manualNodes", List.of(), () -> "",
                        o -> o instanceof String s && (s.isBlank() || s.contains("|")));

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

    public static String engineModelFile() {
        if (!loaded()) {
            return "";
        }
        String s = ENGINE_MODEL_FILE.get();
        return s == null ? "" : s.trim();
    }

    /**
     * 引擎与模型所在的目录。
     *
     * <p>相对值相对游戏目录；也可以写绝对路径。环境变量 {@code YUMOAI_AI_HOME}
     * 存在时优先于这里（开发和自动化验收用）。</p>
     */
    public static String engineDir() {
        if (!loaded()) {
            return "yumoai-ai";
        }
        String s = ENGINE_DIR.get();
        return s == null || s.isBlank() ? "yumoai-ai" : s.trim();
    }

    /** 引擎空闲自动停的分钟数，0 表示不自动停。 */
    public static int engineIdleMinutes() {
        return !loaded() ? 10 : ENGINE_IDLE_MINUTES.get();
    }

    /**
     * 视觉投影文件（mmproj）的路径；空串表示没配，模型看不了图。
     *
     * <p>相对路径的解析规则见 {@code EnginePaths.resolveMmproj}。</p>
     */
    public static String engineMmproj() {
        if (!loaded()) {
            return "";
        }
        String s = ENGINE_MMPROJ.get();
        return s == null ? "" : s.trim();
    }

    /** 手动节点原始行，格式 {@code host:port|apiKey|modelId}；空列表表示不用。 */
    public static List<String> shareManualNodes() {
        if (!loaded()) {
            return List.of();
        }
        List<? extends String> raw = SHARE_MANUAL_NODES.get();
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return List.copyOf(raw);
    }

    /** 语音识别总开关。 */
    public static boolean voiceEnabled() {
        return !loaded() || VOICE_ENABLED.get();
    }

    /** 语音识别模型目录（相对引擎目录）。 */
    public static String voiceModelDir() {
        if (!loaded()) {
            return "models/asr/sensevoice-small-int8";
        }
        String s = VOICE_MODEL_DIR.get();
        return s == null || s.isBlank() ? "models/asr/sensevoice-small-int8" : s.trim();
    }

    /** 语音识别 CPU 线程数（2-4）。 */
    public static int voiceThreads() {
        int v = !loaded() ? 2 : VOICE_THREADS.get();
        return Math.max(2, Math.min(4, v));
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

    public static void setEngineModelFile(String value) {
        ENGINE_MODEL_FILE.set(value == null ? "" : value.trim());
        save();
    }

    public static void setEngineDir(String value) {
        ENGINE_DIR.set(value == null || value.isBlank() ? "yumoai-ai" : value.trim());
        save();
    }

    /** 设置视觉投影文件（mmproj）；空值表示不支持图片。引擎会在下次使用前自动重启。 */
    public static void setEngineMmproj(String value) {
        ENGINE_MMPROJ.set(value == null ? "" : value.trim());
        save();
    }

    /** 整行替换手动节点列表。 */
    public static void setShareManualNodes(List<String> lines) {
        List<String> sane = lines == null ? List.of() : lines.stream()
                .map(s -> s == null ? "" : s.trim())
                .filter(s -> !s.isEmpty())
                .toList();
        SHARE_MANUAL_NODES.set(sane);
        save();
    }

    /** 追加一条手动节点（重复的不加）。 */
    public static void addShareManualNode(String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        List<String> current = new java.util.ArrayList<>(shareManualNodes());
        String trimmed = line.trim();
        if (current.contains(trimmed)) {
            return;
        }
        current.add(trimmed);
        setShareManualNodes(current);
    }

    private static int clampOffset(int v) {
        return Math.max(0, Math.min(2000, v));
    }

    private static int clampPort(int v) {
        return Math.max(1024, Math.min(65535, v));
    }
}
