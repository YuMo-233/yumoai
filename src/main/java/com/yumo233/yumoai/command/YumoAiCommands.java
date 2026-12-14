package com.yumo233.yumoai.command;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.yumo233.yumoai.YumoAi;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.client.ClientNodeTable;
import com.yumo233.yumoai.core.NodeSelector;
import com.yumo233.yumoai.core.NodeStatus;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.core.NodeKey;
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.core.YumoAiClient;
import com.yumo233.yumoai.core.YumoAiHistory;
import com.yumo233.yumoai.core.YumoAiSession;
import com.yumo233.yumoai.core.EnginePaths;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.HardwarePreset;
import com.yumo233.yumoai.core.HardwareProbe;
import com.yumo233.yumoai.core.NodeEntry;
import com.yumo233.yumoai.ui.ToolCallLog;
import com.yumo233.yumoai.ui.YumoAiUi;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/**
 * 客户端指令根 {@code /yumoai}。
 *
 * <p>全部是客户端指令（{@code RegisterClientCommandsEvent}），不需要作弊权限，
 * 单人存档里也能直接敲。</p>
 *
 * <pre>
 * /yumoai on | off | status
 * /yumoai model &lt;名字&gt;
 * /yumoai hud on | off
 * /yumoai hud pos &lt;锚点&gt; &lt;x&gt; &lt;y&gt;
 * /yumoai config
 * /yumoai hardware
 * /yumoai uirects
 * /yumoai plandemo
 * </pre>
 */
public final class YumoAiCommands {

    /** 模型名的候选表：models 目录里的 .gguf。 */
    private static final SuggestionProvider<CommandSourceStack> MODEL_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(YumoAiRuntime.listModels(), builder);

    /** 锚点的候选表。 */
    private static final SuggestionProvider<CommandSourceStack> ANCHOR_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggest(List.of(
                    "top-left", "top-right", "bottom-left", "bottom-right"), builder);

    private YumoAiCommands() {
    }

    public static void register(RegisterClientCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("yumoai")
                .then(Commands.literal("on").executes(YumoAiCommands::start))
                .then(Commands.literal("off").executes(YumoAiCommands::stop))
                .then(Commands.literal("status").executes(YumoAiCommands::status))
                .then(Commands.literal("model")
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .suggests(MODEL_SUGGESTIONS)
                                .executes(YumoAiCommands::model)))
                .then(Commands.literal("hud")
                        .then(Commands.literal("on").executes(ctx -> hudOnOff(ctx, true)))
                        .then(Commands.literal("off").executes(ctx -> hudOnOff(ctx, false)))
                        .then(Commands.literal("pos")
                                .then(Commands.argument("anchor", StringArgumentType.word())
                                        .suggests(ANCHOR_SUGGESTIONS)
                                        .then(Commands.argument("x", IntegerArgumentType.integer(0, 2000))
                                                .then(Commands.argument("y", IntegerArgumentType.integer(0, 2000))
                                                        .executes(YumoAiCommands::hudPos))))))
                .then(Commands.literal("config").executes(YumoAiCommands::config))
                .then(Commands.literal("hardware").executes(YumoAiCommands::hardware))
                // 只读探针：把三个页面的视口 / 元素矩形写进客户端日志（界面缩放门禁取证用）。
                .then(Commands.literal("uirects").executes(YumoAiCommands::uirects))
                // 取证用：塞一份固定计划再开聊天面板，让 #ya-plan 能被截图 / 量矩形。
                .then(Commands.literal("plandemo").executes(YumoAiCommands::planDemo))
                // 取证用：塞一段固定对话（玩家 / AI 气泡 + 两条工具记录）再开面板。
                .then(Commands.literal("chatdemo").executes(YumoAiCommands::chatDemo))
                .then(Commands.literal("node").executes(YumoAiCommands::node));

        event.getDispatcher().register(root);
    }

    // ------------------------------------------------------------------ 引擎

    private static int start(CommandContext<CommandSourceStack> ctx) {
        if (YumoAi.isReady()) {
            return tell(ctx, "引擎已经就绪了，端口 " + YumoAi.enginePort() + "。");
        }
        if (YumoAi.isStarting()) {
            return tell(ctx, "引擎正在启动中，模型大的话要等一两分钟。");
        }
        YumoAi.startEngine();
        return tell(ctx, "开始拉起引擎（端口 " + YumoAi.enginePort() + "），就绪后就能聊了。");
    }

    private static int stop(CommandContext<CommandSourceStack> ctx) {
        YumoAiRuntime.State s = YumoAiRuntime.state();
        if (s != YumoAiRuntime.State.READY && s != YumoAiRuntime.State.STARTING) {
            return tell(ctx, "引擎本来就没在跑。");
        }
        YumoAi.stopEngine();
        return tell(ctx, "引擎已停止。");
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("引擎：").append(YumoAi.engineStateText())
          .append("（端口 ").append(YumoAi.enginePort()).append("）");
        String err = YumoAi.engineError();
        if (err != null && !err.isBlank()) {
            sb.append("，问题：").append(err);
        }
        sb.append("｜模型：").append(YumoAiRuntime.resolveModelName());
        sb.append("｜对话 ").append(YumoAi.historyTurns()).append(" 轮");
        sb.append("｜HUD ").append(YumoAi.isHudVisible() ? "开" : "关");
        return tell(ctx, sb.toString());
    }

    private static int model(CommandContext<CommandSourceStack> ctx) {
        String raw = StringArgumentType.getString(ctx, "name").trim();
        if (raw.isEmpty()) {
            return tell(ctx, "得给我一个模型名或路径，比如 /yumoai model Qwen2.5-7B.gguf。");
        }
        Path home = YumoAiRuntime.home();
        // 路径解析统一走 EnginePaths：纯文件名在 models/ 里找，带分隔符的按引擎目录解析。
        Path picked = EnginePaths.resolveModel(home, raw);
        if ((picked == null || !Files.isRegularFile(picked))
                && !raw.toLowerCase(Locale.ROOT).endsWith(".gguf")) {
            // 没写扩展名就先补一个再试一次（/yumoai model Qwen2.5-7B）。
            picked = EnginePaths.resolveModel(home, raw + ".gguf");
        }
        if (picked == null || !Files.isRegularFile(picked)) {
            return tell(ctx, "没找到“" + raw + "”。models 目录里现有：" + modelListText()
                    + "。也可以写相对引擎目录的路径，比如 ../models/x.gguf。");
        }
        // 纯文件名存磁盘上真实的写法（大小写兜底）；带路径的按玩家写的原样存。
        String storage = hasSeparator(raw) || Paths.get(raw).isAbsolute()
                ? raw
                : picked.getFileName().toString();
        YumoAiConfig.setEngineModelFile(storage);
        YumoAiClient.invalidateClient();
        YumoAiRuntime.restart();
        YumoAiRuntime.ensureStarted(
                () -> { },
                err -> { });
        return tell(ctx, "换成 " + storage + "（" + picked.toAbsolutePath() + "），正在重启引擎…");
    }

    private static boolean hasSeparator(String s) {
        return s.indexOf('/') >= 0 || s.indexOf('\\') >= 0;
    }

    // ------------------------------------------------------------------ HUD

    private static int hudOnOff(CommandContext<CommandSourceStack> ctx, boolean visible) {
        YumoAiMod.LOGGER.info("[yumoai-ai] 指令 /yumoai hud {} 收到", visible ? "on" : "off");
        YumoAiConfig.setHudEnabled(visible);
        YumoAiUi.setHudVisible(visible);
        YumoAiUi.applyHudConfig();
        return tell(ctx, visible ? "HUD 已打开。" : "HUD 已隐藏。");
    }

    private static int hudPos(CommandContext<CommandSourceStack> ctx) {
        String anchorText = StringArgumentType.getString(ctx, "anchor");
        int x = IntegerArgumentType.getInteger(ctx, "x");
        int y = IntegerArgumentType.getInteger(ctx, "y");
        YumoAiConfig.HudAnchor anchor = parseAnchor(anchorText);
        if (anchor == null) {
            return tell(ctx, "锚点只能写 top-left / top-right / bottom-left / bottom-right。");
        }
        YumoAiConfig.setHudAnchor(anchor);
        YumoAiConfig.setHudOffset(x, y);
        YumoAiUi.setHudVisible(true);
        YumoAiUi.applyHudConfig();
        return tell(ctx, "HUD 挪到 " + anchor.label() + "，偏移 " + x + ", " + y + "。");
    }

    private static YumoAiConfig.HudAnchor parseAnchor(String text) {
        if (text == null) {
            return null;
        }
        String key = text.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (YumoAiConfig.HudAnchor anchor : YumoAiConfig.HudAnchor.values()) {
            if (anchor.name().equals(key)) {
                return anchor;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 硬件

    /** {@code /yumoai hardware}：把探测到的硬件和判定结果如实摊开。 */
    private static int hardware(CommandContext<CommandSourceStack> ctx) {
        HardwareProbe.ProbeResult r = HardwareProbe.probe();
        HardwarePreset.Preset p = HardwarePreset.decide(r);

        String device = (r.deviceName() == null || r.deviceName().isBlank())
                ? "（没认出显卡）" : r.deviceName();
        String free = r.vramFreeMb() >= 0 ? "（空闲 " + r.vramFreeMb() + " MB）" : "";
        String ram = r.ramTotalMb() >= 0 ? r.ramTotalMb() + " MB" : "读不到";
        tell(ctx, "硬件：" + device + "｜显存 " + r.vramTotalMb() + " MB" + free
                + "｜内存 " + ram + "｜逻辑核 " + r.logicalCores());

        tell(ctx, "来源：" + r.source() + "（" + sourceLabel(r.source()) + "）");

        tell(ctx, "判定：自动启动 " + onOff(p.engineAutoStart())
                + "，共享 " + onOff(p.shareEnabled())
                + "，并发槽 " + p.shareSlots()
                + "｜当前配置：自动启动 " + onOff(YumoAiHardwareConfig.engineAutoStart())
                + "，共享 " + onOff(YumoAiHardwareConfig.shareEnabled())
                + "，并发槽 " + YumoAiHardwareConfig.shareMaxSlots());
        return 1;
    }

    private static String sourceLabel(String source) {
        return switch (source == null ? "" : source) {
            case "llama-server" -> "引擎自带探测，最可信";
            case "nvidia-smi" -> "NVIDIA 驱动工具";
            case "registry" -> "显卡驱动注册表";
            case "wmi-suspect" -> "WMI 的 32 位字段，可能溢出，只作兜底";
            default -> "全部探测失败，按最低档处理";
        };
    }

    private static String onOff(boolean value) {
        return value ? "开" : "关";
    }

    // ------------------------------------------------------------------ 节点

    /**
     * {@code /yumoai node}：把「我在共享什么」和「我现在借谁的算力」摊开。
     *
     * <p>密钥只打前 4 位，节点表里别人那条也只打码后的形状。</p>
     */
    private static int node(CommandContext<CommandSourceStack> ctx) {
        boolean sharing = YumoAiHardwareConfig.shareEnabled();
        tell(ctx, "本机共享：" + onOff(sharing)
                + "｜端口 " + YumoAi.enginePort()
                + "｜槽 " + (sharing ? YumoAiHardwareConfig.shareMaxSlots() : 1)
                + "｜密钥 " + NodeKey.mask(YumoAiRuntime.nodeKey())
                + "｜模型标识 " + YumoAiRuntime.modelIdentity());

        NodeStatus cur = NodeSelector.get().current();
        tell(ctx, cur.hudText() + (cur.available() ? "（" + cur.describe() + "）" : ""));

        List<NodeEntry> entries = ClientNodeTable.get().entries();
        if (entries.isEmpty()) {
            tell(ctx, "服务器节点表：空（服务端没装 yumoai，或者没人共享）。");
        } else {
            String mine = YumoAiRuntime.modelIdentity();
            tell(ctx, "服务器节点表 " + entries.size() + " 条：");
            for (NodeEntry e : entries) {
                StringBuilder line = new StringBuilder("· ").append(e.playerName());
                line.append(e.playerId().equals(selfId()) ? "（我）" : "");
                line.append("｜共享 ").append(onOff(e.sharing()));
                line.append("｜槽 ").append(e.slots());
                line.append("｜即可借用 ").append(e.borrowable() ? "是" : "否");
                line.append("｜模型 ").append(NodeStatus.modelUsable(e.modelId())
                        ? (e.modelId().equals(mine) ? "一致" : "不一致") : "未知");
                tell(ctx, line.toString());
            }
        }

        List<NodeStatus.ManualNode> manual = NodeStatus.parseManualNodes(YumoAiConfig.shareManualNodes());
        if (manual.isEmpty()) {
            tell(ctx, "手动节点：没配（share.manualNodes）。");
        } else {
            tell(ctx, "手动节点 " + manual.size() + " 条：" + String.join("、",
                    manual.stream().map(NodeStatus.ManualNode::endpoint).toList()));
        }
        return 1;
    }

    private static java.util.UUID selfId() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        return mc == null || mc.player == null ? null : mc.player.getUUID();
    }

    // ------------------------------------------------------------------ 设置页

    private static int config(CommandContext<CommandSourceStack> ctx) {
        // 指令通道取证要靠这行：日志里有没有它，决定「指令到底进没进来」。
        YumoAiMod.LOGGER.info("[yumoai-ai] 指令 /yumoai config 收到");
        YumoAiUi.openConfig();
        return 1;
    }

    // ------------------------------------------------------------------ 界面探针

    /** 只读：三个 AUI 页面的视口 / 元素矩形写进客户端日志，给界面缩放门禁取证。 */
    private static int uirects(CommandContext<CommandSourceStack> ctx) {
        YumoAiMod.LOGGER.info("[yumoai-ai] 指令 /yumoai uirects 收到");
        YumoAiUi.dumpUiRects();
        return tell(ctx, "视口/矩形已写进客户端日志（搜 uirects）。");
    }

    /**
     * 塞一份固定计划再打开聊天面板。
     *
     * <p>{@code #ya-plan} 平时要模型真的调 {@code submit_plan} 才出现，
     * 真机取证（界面缩放门禁）需要「有计划的聊天页」这张截图，
     * 所以留一条不需要引擎、不需要聊天的入口。只影响本机显示，
     * 玩家点「就这么干」走的是同一个确认链路。</p>
     */
    private static int planDemo(CommandContext<CommandSourceStack> ctx) {
        // 顺序要紧：先开面板再塞计划。反过来的话 showPlan() 里那次 renderChatNow()
        // 碰上「文档还没建」是空转，卡片要等下一次重绘才出现，取证时量到的是 0×0。
        YumoAiMod.LOGGER.info("[yumoai-ai] 指令 /yumoai plandemo 收到");
        YumoAiUi.openChat();
        YumoAiUi.showPlan(demoPlan());
        YumoAiUi.dumpUiRects();
        return tell(ctx, "塞了一份示例计划，聊天面板开着，矩形已写日志（搜 uirects）。");
    }

    /**
     * 塞一段固定对话再打开聊天面板：玩家两条、AI 两条、中间夹两条工具记录（一成功一失败）。
     *
     * <p>和 {@code plandemo} 一样只给取证用：云端截图要看到「两侧都有气泡」「工具调用是一块」
     * 「长中文换行不越界」，真发消息就得拖一套引擎和模型上云，太重。</p>
     *
     * <p>句子一律按「超过气泡一行宽」挑：360 面板下玩家气泡上限约 232px≈25 个汉字、AI 约 294px≈32 个，
     * 四句都远超这个数，才有机会量到折行（G-AICORE-65）。工具块的标签与结果同理。</p>
     */
    private static int chatDemo(CommandContext<CommandSourceStack> ctx) {
        YumoAiMod.LOGGER.info("[yumoai-ai] 指令 /yumoai chatdemo 收到");
        YumoAiHistory history = YumoAiSession.history();
        history.clear();
        ToolCallLog tools = YumoAiUi.toolCallLog();
        tools.clear();

        long now = System.currentTimeMillis();
        history.addUser("帮我把所有城堡的征兵都打开，再统计一下西边林子的木头还剩几组，顺手把北边那条路也修一下。",
                null, now - 4 * 60_000L);
        tools.onToolStart("set_recruit", "把所有城堡的征兵开关都改成开启，并回报每座城堡当前的人口占用");
        tools.onToolResult("set_recruit", true, "三座城堡的征兵都改成开启了，人口还够用，剩下的空位等你回头再看");
        history.addAssistant("三座城堡的征兵都开好了。西边林子还剩四组原木，北边那条被苦力怕炸坏的路也顺手补平了，等会儿我再派人去砍一轮。",
                now - 3 * 60_000L);

        history.addUser("把这条规矩记一下：以后每次改完城防都要顺手把城门关上，不然晚上刷怪的时候村民会往外面跑，上次就是没关门丢了两个村民。",
                null, now - 2 * 60_000L);
        tools.onToolStart("set_gate", "关闭所有城门并把吊桥收起来，再逐个确认没有村民卡在门洞里");
        tools.onToolResult("set_gate", false, "东门附近有村民挡着没关上，其他三座门都关好了，吊桥已经收起来");
        history.addAssistant("城门的规矩记下了：改完城防立刻关城门。刚才东门没关上，是因为门口有两个村民卡在门洞里，等他们走开我再试一次；晚上挂机前也建议把吊桥收起来。",
                now - 60_000L);

        YumoAiUi.openChat();
        YumoAiUi.refreshChat();
        YumoAiUi.dumpUiRects();
        return tell(ctx, "塞了一段示例对话，聊天面板开着，矩形已写日志（搜 uirects）。");
    }

    /** 一份够长的示例计划：摘要一行 + 6 步 + 风险一行，能把卡片内容撑满再量尺寸。 */
    private static ApiPlan demoPlan() {        ApiPlan plan = new ApiPlan();
        plan.summary = "把这块地改成自动浇水：挖沟、铺管道、接阀门、再接水源。";
        plan.steps = new ArrayList<>();
        plan.steps.add(new ApiPlan.Step("挖主沟", "从水源往东挖一条两格深的沟，长度先量一遍。"));
        plan.steps.add(new ApiPlan.Step("铺管道", "沟底铺主管道，接口要缠麻丝再拧死。"));
        plan.steps.add(new ApiPlan.Step("接阀门", "每六格装一个阀门，方便之后分区。"));
        plan.steps.add(new ApiPlan.Step("接水源", "把末端接回水井，注意留一格检修口。"));
        plan.steps.add(new ApiPlan.Step("回填压实", "回填土分层夯实，别把管道压扁。"));
        plan.steps.add(new ApiPlan.Step("试水验收", "开阀走一遍，看有没有渗漏点。"));
        plan.risk = "试水阶段地面会湿，先跟同队的说一声再开。";
        return plan;
    }

    // ------------------------------------------------------------------ 小工具

    private static String modelListText() {
        List<String> models = new ArrayList<>(YumoAiRuntime.listModels());
        return models.isEmpty() ? "（一个 .gguf 都没有）" : String.join("、", models);
    }

    private static int tell(CommandContext<CommandSourceStack> ctx, String message) {
        ctx.getSource().sendSuccess(() -> Component.literal("[Yumo AI] " + message), false);
        return 1;
    }
}