package com.yumo233.yumoai.config;

import com.electronwill.nightconfig.core.Config;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * 硬件判定配置 {@code config/yumoai-hardware.toml}。
 *
 * <p>只装「第一次启动按本机硬件探测出来的结论」：是否探过、显存多少、来源，
 * 以及由它们定下来的自动启动 / 共享开关 / 共享并发槽。玩家的其他设置仍在
 * {@link YumoAiConfig}（{@code yumoai-client.toml}）里，两者互不影响。</p>
 *
 * <p>整合包作者分发时把这个文件删掉即可：新机器下次启动会重新探测并重建它，
 * 主配置一个字都不会动。反过来，文件里 {@code probed = true} 时永远以文件里的值为准，
 * 玩家手改过（比如把 {@code engineAutoStart} 关掉）重启也不会被覆盖。</p>
 *
 * <p>读写都做了兜底：写盘失败（文件只读、目录不可写）会在 {@code save()} 里被捕获并只打一条
 * warn，内存值照常生效，游戏继续跑；文件完全读不出来、或文件不存在且配置目录建不出时，
 * 客户端初始化会跳过注册，六项全部按默认值算。唯独「文件能读但不可写、内容又不合法」这种
 * 组合，NeoForge 的配置加载器纠正时要写盘，异常发生在加载器内部，mod 层没有拦截点。</p>
 */
public final class YumoAiHardwareConfig {

    /** 配置文件名，{@code registerConfig(Type, SPEC, FILE)} 用。 */
    public static final String FILE_NAME = "yumoai-hardware.toml";

    public static final ModConfigSpec SPEC;

    private static final ModConfigSpec.BooleanValue PROBED;
    private static final ModConfigSpec.IntValue VRAM_TOTAL_MB;
    private static final ModConfigSpec.ConfigValue<String> SOURCE;
    private static final ModConfigSpec.BooleanValue ENGINE_AUTO_START;
    private static final ModConfigSpec.BooleanValue SHARE_ENABLED;
    private static final ModConfigSpec.IntValue SHARE_MAX_SLOTS;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.comment(
                "这个文件由 Yumo AI 第一次启动时按本机硬件自动生成，换机器请直接删掉它，下次启动会重新探测。",
                "主配置在 yumoai-client.toml，删这个文件不会影响那边任何设置。");
        PROBED = b
                .comment("是否已经探测过本机硬件",
                        "false 或文件不存在时，下次启动重新探测并覆盖下面几项。",
                        "已经是 true 就不会再覆盖——想重新探测就删掉整个文件。")
                .define("probed", false);
        VRAM_TOTAL_MB = b
                .comment("探测到的显存总量（MB），0 表示没探到")
                .defineInRange("vramTotalMb", 0, 0, 262144);
        SOURCE = b
                .comment("显存数字的来源，排障用",
                        "llama-server = 引擎自带探测，最可信；nvidia-smi = 驱动工具；",
                        "registry = 显卡驱动注册表；wmi-suspect = WMI 的 32 位字段，可能溢出；",
                        "none = 全部探测失败，按最低档处理。")
                .define("source", "");
        ENGINE_AUTO_START = b
                .comment("进游戏自动拉起本地引擎（探测判定，玩家可改）")
                .define("engineAutoStart", true);
        SHARE_ENABLED = b
                .comment("是否把本地算力共享给别的玩家（探测判定，玩家可改）",
                        "共享用的是同一个 llama-server 进程，不额外占显存。")
                .define("shareEnabled", false);
        SHARE_MAX_SLOTS = b
                .comment("共享时允许的并发请求数（1-4）（探测判定，玩家可改）")
                .defineInRange("shareMaxSlots", 1, 1, 4);

        SPEC = b.build();
    }

    private YumoAiHardwareConfig() {
    }

    private static boolean loaded() {
        return SPEC.isLoaded();
    }

    private static void save() {
        try {
            SPEC.save();
        } catch (Exception e) {
            com.yumo233.yumoai.YumoAiMod.LOGGER.warn("[yumoai-ai] 保存硬件判定配置失败：{}", e.toString());
        }
    }

    // ------------------------------------------------------------------ 读取

    /** 是否已经探测过本机硬件；文件缺失或没加载都算没探过。 */
    public static boolean probed() {
        return loaded() && PROBED.get();
    }

    /** 探测到的显存总量（MB），0 表示没探到。 */
    public static int vramTotalMb() {
        return !loaded() ? 0 : VRAM_TOTAL_MB.get();
    }

    /** 显存数字的来源，见 {@link #source() 说明}。 */
    public static String source() {
        if (!loaded()) {
            return "";
        }
        String s = SOURCE.get();
        return s == null ? "" : s.trim();
    }

    /** 进游戏是否自动拉起本地引擎。 */
    public static boolean engineAutoStart() {
        return !loaded() || ENGINE_AUTO_START.get();
    }

    /** 是否把本地算力共享给别的玩家。 */
    public static boolean shareEnabled() {
        return loaded() && SHARE_ENABLED.get();
    }

    /** 共享时的并发请求数上限。 */
    public static int shareMaxSlots() {
        return !loaded() ? 1 : SHARE_MAX_SLOTS.get();
    }

    // ------------------------------------------------------------------ 写入

    /**
     * 把首次硬件探测的结果一次性写进文件并存盘。
     *
     * <p>只在 {@link #probed()} 为 false 时由启动流程调用；写完之后 probed 变 true，
     * 玩家手改过的值重启也不会再被覆盖。</p>
     *
     * @param vramMb    探测到的显存总量（MB）
     * @param source    显存数字的来源
     * @param autoStart 判定出来的「自动拉起引擎」
     * @param share     判定出来的「共享算力」
     * @param slots     判定出来的共享并发槽
     */
    public static void applyPreset(int vramMb, String source, boolean autoStart, boolean share, int slots) {
        if (!loaded()) {
            warnNotLoaded();
            return;
        }
        VRAM_TOTAL_MB.set(Math.max(0, Math.min(262144, vramMb)));
        SOURCE.set(source == null ? "" : source.trim());
        ENGINE_AUTO_START.set(autoStart);
        SHARE_ENABLED.set(share);
        SHARE_MAX_SLOTS.set(clampSlots(slots));
        PROBED.set(true);
        save();
    }

    /** 只改自动启动开关，给设置页用。 */
    public static void setEngineAutoStart(boolean value) {
        if (!loaded()) {
            warnNotLoaded();
            return;
        }
        ENGINE_AUTO_START.set(value);
        save();
    }

    /** 只改共享开关，给指令/设置页用。 */
    public static void setShareEnabled(boolean value) {
        if (!loaded()) {
            warnNotLoaded();
            return;
        }
        SHARE_ENABLED.set(value);
        save();
    }

    /** 只改共享并发槽，钳到 1-4。 */
    public static void setShareMaxSlots(int value) {
        if (!loaded()) {
            warnNotLoaded();
            return;
        }
        SHARE_MAX_SLOTS.set(clampSlots(value));
        save();
    }

    private static void warnNotLoaded() {
        com.yumo233.yumoai.YumoAiMod.LOGGER.warn(
                "[yumoai-ai] 硬件判定配置还没加载，忽略本次修改：{}", FILE_NAME);
    }

    // ------------------------------------------------------------------ 测试辅助

    /**
     * 从一份已经解析（并修正）过的 TOML 里读出六项，给单测用。
     *
     * <p>游戏里走 NeoForge 的加载路径，读的是 {@link #SPEC} 的活跃值；
     * 这个函数只是把同一套键名/默认值暴露出来，方便不启 MC 就能验序列化与坏输入。</p>
     */
    static Snapshot read(Config config) {
        return new Snapshot(
                bool(config, PROBED),
                intValue(config, VRAM_TOTAL_MB),
                string(config, SOURCE),
                bool(config, ENGINE_AUTO_START),
                bool(config, SHARE_ENABLED),
                intValue(config, SHARE_MAX_SLOTS));
    }

    /** 六项判定的快照，单测用。 */
    record Snapshot(boolean probed, int vramTotalMb, String source,
                    boolean engineAutoStart, boolean shareEnabled, int shareMaxSlots) {
    }

    private static boolean bool(Config config, ModConfigSpec.ConfigValue<Boolean> value) {
        return Boolean.TRUE.equals(value.getRaw(config, value.getPath(), value::getDefault));
    }

    private static int intValue(Config config, ModConfigSpec.ConfigValue<Integer> value) {
        Integer v = value.getRaw(config, value.getPath(), value::getDefault);
        return v == null ? value.getDefault() : v;
    }

    private static String string(Config config, ModConfigSpec.ConfigValue<String> value) {
        String v = value.getRaw(config, value.getPath(), value::getDefault);
        return v == null ? "" : v.trim();
    }

    private static int clampSlots(int v) {
        return Math.max(1, Math.min(4, v));
    }
}
