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
    private static final ModConfigSpec.ConfigValue<String> ENGINE_DIR;
    private static final ModConfigSpec.ConfigValue<String> ENGINE_MMPROJ;
    private static final ModConfigSpec.IntValue ENGINE_IDLE_MINUTES;
    private static final ModConfigSpec.BooleanValue HARDWARE_PROBED;
    private static final ModConfigSpec.IntValue HARDWARE_VRAM_TOTAL_MB;
    private static final ModConfigSpec.ConfigValue<String> HARDWARE_SOURCE;
    private static final ModConfigSpec.BooleanValue SHARE_ENABLED;
    private static final ModConfigSpec.IntValue SHARE_MAX_SLOTS;
    private static final ModConfigSpec.ConfigValue<List<? extends String>> SHARE_MANUAL_NODES;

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
        b.push("hardware");

        HARDWARE_PROBED = b
                .comment("是否已经探测过本机硬件",
                        "首次启动时自动探测一次，把结果写进下面几项，然后把这项置 true。",
                        "这项已经是 true 就不会再覆盖——想重新探测就把它改回 false 再重启。")
                .define("probed", false);
        HARDWARE_VRAM_TOTAL_MB = b
                .comment("探测到的显存总量（MB），0 表示没探到")
                .defineInRange("vramTotalMb", 0, 0, 262144);
        HARDWARE_SOURCE = b
                .comment("显存数字的来源，排障用",
                        "llama-server = 引擎自带探测，最可信；nvidia-smi = 驱动工具；",
                        "registry = 显卡驱动注册表；wmi-suspect = WMI 的 32 位字段，可能溢出；",
                        "none = 全部探测失败，按最低档处理。")
                .define("source", "");

        b.pop();
        b.push("share");

        SHARE_ENABLED = b
                .comment("是否把本地算力共享给别的玩家",
                        "共享用的是同一个 llama-server 进程，不额外占显存。")
                .define("enabled", false);
        SHARE_MAX_SLOTS = b
                .comment("共享时允许的并发请求数（1-4）")
                .defineInRange("maxSlots", 1, 1, 4);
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

    /** 首次启动是否已经探测过本机硬件。 */
    public static boolean hardwareProbed() {
        return loaded() && HARDWARE_PROBED.get();
    }

    /** 探测到的显存总量（MB），0 表示没探到。 */
    public static int hardwareVramTotalMb() {
        return !loaded() ? 0 : HARDWARE_VRAM_TOTAL_MB.get();
    }

    /** 显存数字的来源，见 {@link #hardwareSource() 说明}。 */
    public static String hardwareSource() {
        if (!loaded()) {
            return "";
        }
        String s = HARDWARE_SOURCE.get();
        return s == null ? "" : s.trim();
    }

    /** 是否把本地算力共享给别的玩家。 */
    public static boolean shareEnabled() {
        return loaded() && SHARE_ENABLED.get();
    }

    /** 共享时的并发请求数上限。 */
    public static int shareMaxSlots() {
        return !loaded() ? 1 : SHARE_MAX_SLOTS.get();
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

    public static void setEngineDir(String value) {
        ENGINE_DIR.set(value == null || value.isBlank() ? "yumoai-ai" : value.trim());
        save();
    }

    /** 设置视觉投影文件（mmproj）；空值表示不支持图片。引擎会在下次使用前自动重启。 */
    public static void setEngineMmproj(String value) {
        ENGINE_MMPROJ.set(value == null ? "" : value.trim());
        save();
    }

    /**
     * 把首次硬件探测的结果一次性写进配置并存盘。
     *
     * <p>只在 {@code hardware.probed == false} 时由启动流程调用；写完之后 probed 变 true，
     * 玩家手改过的值重启也不会再被覆盖。</p>
     *
     * @param vramTotalMb     探测到的显存总量（MB）
     * @param source          显存数字的来源
     * @param engineAutoStart 判定出来的「自动拉起引擎」
     * @param shareEnabled    判定出来的「共享算力」
     * @param maxSlots        判定出来的共享并发槽
     */
    public static void applyHardwarePreset(int vramTotalMb, String source,
                                           boolean engineAutoStart, boolean shareEnabled, int maxSlots) {
        HARDWARE_VRAM_TOTAL_MB.set(Math.max(0, Math.min(262144, vramTotalMb)));
        HARDWARE_SOURCE.set(source == null ? "" : source.trim());
        ENGINE_AUTO_START.set(engineAutoStart);
        SHARE_ENABLED.set(shareEnabled);
        SHARE_MAX_SLOTS.set(Math.max(1, Math.min(4, maxSlots)));
        HARDWARE_PROBED.set(true);
        save();
    }

    /** 只改共享开关，给指令/设置页用。 */
    public static void setShareEnabled(boolean value) {
        SHARE_ENABLED.set(value);
        save();
    }

    /** 只改共享并发槽，钳到 1-4。 */
    public static void setShareMaxSlots(int value) {
        SHARE_MAX_SLOTS.set(Math.max(1, Math.min(4, value)));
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
