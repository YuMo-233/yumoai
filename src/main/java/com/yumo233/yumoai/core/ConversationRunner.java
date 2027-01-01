package com.yumo233.yumoai.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.yumo233.yumoai.ChatTurn;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.memory.ChatMemory;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;

/** 跑一条对话/改计划：提交、失败重试、借用节点、收尾。 */
final class ConversationRunner {

    private static final AtomicLong SEQ = new AtomicLong();

    private ConversationRunner() {
    }

    /**
     * 一轮请求的结局。{@code null} 表示已经收尾（成功 / 报错 / 取消），不用再换节点；
     * 非 {@code null} 表示这个节点死了，里面是给判死表和界面的原因。
     */
    record Dead(String reason) {
    }

    private record Scope(long generation, long epoch, boolean strictToolResults, boolean narration) {
        static Scope capture() {
            return new Scope(YumoAiSession.generation(), ChatMemory.epoch(), YumoAiTools.strictToolResults(), false);
        }

        boolean current() {
            return YumoAiSession.generation() == generation && ChatMemory.epoch() == epoch;
        }

        boolean current(long id) {
            return current() && !YumoAiClient.isCancelled(id);
        }
    }

    /**
     * 把一整轮对话跑完：必要时先拉起引擎，成功才把这一轮写进会话历史。
     *
     * <p>取消、报错、引擎没起来的情况这一轮<b>不进历史</b>，上下文保持干净。</p>
     *
     * <p>全局同时只跑一轮：新的一轮会把还在跑的旧一轮顶掉（旧那轮的增量直接丢弃，
     * 不再回调）。默认面板自己用 {@code isBusy()} 拦着，不会撞上；别的模组也别并发发。</p>
     *
     * <p>算力从哪来由 {@code NodeSelector} 决定：本机引擎能起就本机，起不来（没装模型 / 没显卡）
     * 就去借节点表里或 {@code share.manualNodes} 里模型一致的节点；都借不到回调
     * {@code 暂无可用算力}，不拿小模型兜底。</p>
     */
    static YumoAiClient.Request converse(String text, YumoAiClient.Listener listener) {
        String userText = text == null ? "" : text.trim();
        if (userText.isEmpty()) {
            YumoAiClient.Request req = new YumoAiClient.Request();
            req.markDone();
            YumoAiClient.onClient(() -> listener.onError("消息是空的，先写点什么吧。"));
            return req;
        }
        return submit(new PromptComposer.UserTurn(userText, ChatTurn.chat(userText), null, null, null), listener);
    }

    /**
     * 让 AI 在<b>现有计划</b>上改一版。
     *
     * <p>和 {@link #converse} 的区别只有一个：把当前计划原文塞进系统提示的附加段落，
     * 并要求模型用 {@code submit_plan} 交回完整的新计划。历史里只留玩家那句原话。</p>
     *
     * @param text     玩家要求怎么改（就是他打在输入框里的话）
     * @param planJson 当前计划原文（{@code ApiPlan#toJson()}，已清洗过人话）
     * @param listener 回调
     */
    static YumoAiClient.Request revisePlan(String text, String planJson, YumoAiClient.Listener listener) {
        String userText = text == null ? "" : text.trim();
        if (userText.isEmpty()) {
            YumoAiClient.Request req = new YumoAiClient.Request();
            req.markDone();
            YumoAiClient.onClient(() -> listener.onError("要先说一句想怎么改，比如「别打仗，先攒粮」。"));
            return req;
        }
        return submit(new PromptComposer.UserTurn(userText, ChatTurn.chat(userText), null,
                PromptComposer.revisionExtra(planJson), null), listener);
    }

    /** 公共入口：空消息 / 缺 mmproj 等检查都过了之后，走这里决定用本机还是借节点。 */
    static YumoAiClient.Request submit(PromptComposer.UserTurn turn, YumoAiClient.Listener listener) {
        YumoAiClient.Request req = new YumoAiClient.Request();
        Scope scope = Scope.capture();
        long id = SEQ.incrementAndGet();
        if (YumoAiRuntime.state() != YumoAiRuntime.State.READY && !localStartable()) {
            // 本机压根起不来：直接借别人的算力，别让玩家白等两分钟。
            startBorrowed(req, id, turn, scope, listener);
            return req;
        }

        YumoAiRuntime.ensureStarted(() -> {
            if (req.isCancelled() || !scope.current()) {
                req.markDone();
                return;
            }
            NodeStatus node = NodeRouting.resolveNode();
            startOnNode(req, id, turn, scope, node, listener);
        }, err -> {
            if (req.isCancelled() || !scope.current()) {
                req.markDone();
                return;
            }
            // 本机没起来：还有节点就借，没节点才把启动失败的原因告诉玩家。
            NodeStatus node = NodeRouting.resolveBorrow();
            if (!req.isCancelled() && node.available()) {
                YumoAiMod.LOGGER.info("[yumoai-ai] 本机引擎不可用（{}），改借 {}",
                        err, node.describe());
                startOnNode(req, id, turn, scope, node, listener);
                return;
            }
            req.markDone();
            if (!scope.current()) {
                return;
            }
            listener.onError(err);
        });
        return req;
    }

    /** 只在本机生成文字。不挂工具、聊天历史或计划回调，结果由调用方按回执时序发布。 */
    static YumoAiClient.Request narrate(String instruction, String facts, YumoAiClient.Listener listener) {
        return narrate(instruction, facts, List.of(), listener);
    }

    static YumoAiClient.Request narrate(String instruction, String facts,
                                        List<com.yumo233.yumoai.PhotoAttachment> photos, YumoAiClient.Listener listener) {
        var request = new YumoAiClient.Request();
        if (photos.size() > com.yumo233.yumoai.PhotoAttachment.MAX_PER_MESSAGE
                || photos.stream().anyMatch(photo -> photo.png() == null || photo.png().length == 0)) {
            request.markDone();
            YumoAiClient.onClient(() -> listener.onError("照片缺失或数量过多，未发送。"));
            return request;
        }
        var scope = new Scope(YumoAiSession.generation(), ChatMemory.epoch(), true, true);
        long previous = YumoAiClient.activeId;
        if (YumoAiRuntime.state() != YumoAiRuntime.State.READY && !localStartable()) {
            request.markDone();
            YumoAiClient.onClient(() -> listener.onError("本机模型不可用。"));
            return request;
        }
        YumoAiRuntime.ensureStarted(() -> {
            if (request.isCancelled() || !scope.current() || previous != YumoAiClient.activeId) {
                request.markDone();
                return;
            }
            var node = NodeStatus.local(YumoAiRuntime.baseUrl(), YumoAiRuntime.nodeKey());
            PromptComposer.UserTurn turn;
            if (photos.isEmpty()) {
                turn = new PromptComposer.UserTurn(facts, ChatTurn.chat(facts), null, instruction, null);
            } else {
                if (YumoAiRuntime.mmprojPath() == null) {
                    request.markDone();
                    listener.onError("本机未配置视觉模型，无法查看照片。");
                    return;
                }
                var image = PhotoTurnBuilder.photosTurn(facts, photos, null);
                turn = new PromptComposer.UserTurn(facts, image.chatTurn(), image.photoMessage(),
                        instruction + "\n" + image.extraSystem(), image.imagePaths(), true);
            }
            startOnNode(request, SEQ.incrementAndGet(), turn, scope, node, listener);
        }, err -> {
            request.markDone();
            if (!request.isCancelled() && scope.current()) listener.onError(err);
        });
        return request;
    }

    /** 本机引擎有没有可能起来：模型文件在、可执行文件在、配置允许自动拉起。 */
    private static boolean localStartable() {
        if (!YumoAiHardwareConfig.engineAutoStart()) {
            return false;
        }
        try {
            java.nio.file.Path model = YumoAiRuntime.modelPath();
            return model != null
                    && java.nio.file.Files.isRegularFile(model)
                    && java.nio.file.Files.isRegularFile(YumoAiRuntime.engineExe());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 照片在调用方确认了节点的视觉能力，直接在该节点发起这轮。 */
    static YumoAiClient.Request submitToNode(PromptComposer.UserTurn turn, NodeStatus node,
                                             YumoAiClient.Listener listener) {
        YumoAiClient.Request req = new YumoAiClient.Request();
        Scope scope = Scope.capture();
        long id = SEQ.incrementAndGet();
        startOnNode(req, id, turn, scope, node, listener);
        return req;
    }

    /** 完全不碰本机引擎，直接用借到的节点开跑。 */
    private static void startBorrowed(YumoAiClient.Request req, long id, PromptComposer.UserTurn turn,
                                      Scope scope, YumoAiClient.Listener listener) {
        NodeStatus node = NodeRouting.resolveBorrow();
        if (!node.available()) {
            req.markDone();
            if (scope.current()) {
                listener.onError(YumoAiClient.NO_CAPACITY);
            }
            return;
        }
        startOnNode(req, id, turn, scope, node, listener);
    }

    private static void startOnNode(YumoAiClient.Request req, long id, PromptComposer.UserTurn turn,
                                    Scope scope, NodeStatus node, YumoAiClient.Listener listener) {
        if (req.isCancelled() || !scope.current()) {
            req.markDone();
            return;
        }
        YumoAiClient.activeId = id;
        req.bind(id);
        YumoAiClient.Listener inner = wrap(req, id, turn, scope, listener);
        // 历史、记忆、请求预算和网络操作都留在请求线程。
        Thread t = new Thread(() -> {
            try {
                run(id, turn, node, scope, inner);
            } finally {
                if (!scope.current(id)) {
                    req.markDone();
                }
            }
        }, "yumoai-ai-chat");
        t.setDaemon(true);
        t.start();
    }

    /** 包一层：处理取消 / 代数变化 / 成功才写历史。 */
    private static YumoAiClient.Listener wrap(YumoAiClient.Request req, long id,
                                              PromptComposer.UserTurn turn, Scope scope,
                                              YumoAiClient.Listener listener) {
        return new YumoAiClient.Listener() {
            @Override
            public void onDelta(String accumulated) {
                if (scope.current(id)) {
                    listener.onDelta(accumulated);
                }
            }

            @Override
            public void onDone(String full, boolean truncated) {
                if (req.isCancelled() || !scope.current(id)) {
                    req.markDone();
                    return;
                }
                req.markDone();
                // 观测用：这轮回复真的落进历史时才记一条，日志里能直接看出「有没有非空回复」。
                YumoAiMod.LOGGER.info("[yumoai-ai] 本轮回复 {} 字（截断={}）", full.length(), truncated);
                if (!scope.narration()) YumoAiSession.history().addCompletedTurn(turn.historyText(), turn.imagePaths(), full);
                listener.onDone(full, truncated);
            }

            @Override
            public void onError(String friendly) {
                req.markDone();
                if (!scope.current(id)) {
                    return;
                }
                listener.onError(friendly);
            }

            @Override
            public void onQueueHint(String friendly) {
                if (req.isCancelled() || !scope.current(id)) {
                    return;
                }
                listener.onQueueHint(friendly);
            }

            @Override
            public void onToolCall(String name, String inputJson) {
                if (req.isCancelled() || !scope.current(id)) {
                    return;
                }
                listener.onToolCall(name, inputJson);
            }

            @Override
            public void onToolDone(String name, boolean ok, String detail) {
                if (req.isCancelled() || !scope.current(id)) {
                    return;
                }
                listener.onToolDone(name, ok, detail);
            }
        };
    }

    /**
     * 跑完一轮：节点死了就判死并换一个（最多 {@link NodeSelector#FAILOVER_MAX} 个）。
     *
     * <p>全灭时直接报「暂无可用算力」，绝不回退本机——模型标识对不上还假装在跑，
     * 比报错更坑（ADR 0001）。</p>
     */
    private static void run(long id, PromptComposer.UserTurn turn, NodeStatus node,
                            Scope scope, YumoAiClient.Listener listener) {
        // 这一轮从进门到出门都算「引擎有活干」，空闲自动停不许插队。
        // 换节点也在同一次 beginRequest 里：整轮请求只算一次占用。
        YumoAiRuntime.beginRequest();
        try {
            NodeStatus current = node;
            int switched = 0;
            while (scope.current(id)) {
                Dead dead = attempt(id, turn, current, scope, listener);
                if (dead == null) {
                    return;
                }
            if (!scope.current(id)) {
                return;
            }
            // 首字看门狗是靠 interrupt 打断读流的；中断位不清掉，下面的探活会被
            // HttpClient.send 立即打断，所有候选都拿 -1，活着的节点也会被误判成下线。
            Thread.interrupted();
            if (current.source() == NodeStatus.Source.LOCAL) {
                // 本机判死（看门狗探活不通 / 读响应头超时）：不换节点、不改文案，
                // 直接把原因交回界面，等玩家重开引擎。
                YumoAiClient.onClient(() -> listener.onError(dead.reason()));
                return;
            }
            // 判死：15 秒内选点跳过它，并把 rtt 缓存清掉让它下次重探。
            NodeSelector.get().markNodeDown(current.baseUrl(), dead.reason());
            NodeStatus next = NodeRouting.resolveBorrow();
            YumoAiMod.LOGGER.info("[yumoai-ai] 换节点候选：{}（可用={}，modelId={}，手动节点数={}）",
                    next.describe(), next.available(), YumoAiRuntime.modelIdentity(),
                    NodeRouting.manualNodes().size());
            boolean sameNode = next.baseUrl() != null && next.baseUrl().equals(current.baseUrl());
            if (sameNode || !NodeSelector.canFailover(switched, next.available())) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] {} 已下线（{}），没有可换的节点", current.describe(), dead.reason());
                YumoAiClient.onClient(() -> listener.onError(YumoAiClient.NO_CAPACITY_FAILOVER));
                return;
            }
            if (!scope.current(id)) {
                return;
            }
            if (turn.requiresVision() && VisionCapability.confirmFor(next) != VisionCapability.State.YES) {
                YumoAiClient.onClient(() -> listener.onError("备用节点的视觉能力未确认，这轮图片发送未完成。"));
                return;
            }
            switched++;
            YumoAiMod.LOGGER.warn("[yumoai-ai] {} 已下线（{}），换到 {}", current.describe(), dead.reason(), next.describe());
            current = next;
            }
        } finally {
            // 换节点、报错、取消、成功都从这里出去，占用计数必须成对归还。
            YumoAiRuntime.endRequest();
        }
    }

    /** 跑一次；返回 {@code null} 表示这轮已经结束（含取消）。 */
    static Dead attempt(long id, PromptComposer.UserTurn turn, NodeStatus node,
                        YumoAiClient.Listener listener) {
        return attempt(id, turn, node, Scope.capture(), listener);
    }

    private static Dead attempt(long id, PromptComposer.UserTurn turn, NodeStatus node, Scope scope,
                                YumoAiClient.Listener listener) {
        try {
            if (!scope.current(id)) {
                return null;
            }
            if (node == null || !node.available()) {
                YumoAiClient.onClient(() -> listener.onError(YumoAiClient.NO_CAPACITY));
                return null;
            }
            MessageParam message = turn.photoMessage();
            if (message == null && turn.historyText() != null && !turn.historyText().isBlank()) {
                message = MessageParam.ofUser(turn.historyText());
            }
            if (message == null) {
                YumoAiClient.onClient(() -> listener.onError("还没有可以发送的内容。"));
                return null;
            }
            if (scope.narration()) {
                var params = RequestAssembler.buildRequest(YumoAiRuntime.modelAlias(), turn.extraSystem(),
                        List.of(message), List.of()).toBuilder().maxTokens(768L)
                        .putAdditionalBodyProperty("extra_params", com.anthropic.core.JsonValue.from(java.util.Map.of(
                                "chat_template_kwargs", java.util.Map.of("enable_thinking", false),
                                "reasoning_budget", 0, "min_p", 0.0d)))
                        .putAdditionalBodyProperty("temperature", com.anthropic.core.JsonValue.from(0.1d)).build();
                var text = new StringBuilder();
                boolean[] truncated = {false};
                var response = RequestAssembler.streamRound(id, node, params, listener, text, truncated, false,
                        StreamPump.queueWatcher(id, node, listener));
                if (response == null || !scope.current(id)) return null;
                if (response.dead() != null) return response.dead();
                if (!response.calls().isEmpty() || text.toString().isBlank()) {
                    YumoAiClient.onClient(() -> listener.onError("本机模型未给出文字汇报。"));
                    return null;
                }
                finish(text.toString(), truncated[0], false, listener);
                return null;
            }
            String singleTool = turn.requiresVision() ? null : YumoAiTools.singleTurnTool(turn.historyText());
            boolean standalone = singleTool != null;
            List<ApiTool> tools = YumoAiTools.snapshot(turn.historyText());
            if (standalone) {
                tools = tools.stream().filter(t -> t.name().equals(singleTool)).toList();
                if (tools.isEmpty()) {
                    YumoAiClient.onClient(() -> listener.onError("当前玩法已切换，未下令。"));
                    return null;
                }
            }
            ConversationCompression.Context context = standalone
                    ? new ConversationCompression.Context(List.of(), "")
                    : ConversationCompression.prepare(YumoAiSession.history(), scope.epoch(), () -> scope.current(id));
            if (!scope.current(id)) {
                return null;
            }
            MessageCreateParams base = RequestAssembler.buildRequest(
                    YumoAiRuntime.modelAlias(), "", List.of(), tools);
            if (standalone) {
                var choice = com.anthropic.models.messages.ToolChoiceTool.builder()
                        .name(singleTool).disableParallelToolUse(true).build();
                base = base.toBuilder().toolChoice(choice)
                        .putAdditionalBodyProperty("temperature", com.anthropic.core.JsonValue.from(0.1d)).build();
            }
            // 直接估算发给 SDK 的工具定义，不让计数依赖 SDK 内部对象的 Jackson 序列化。
            long toolDefinitionTokens = tools.stream().mapToLong(t -> 18L
                    + ConversationCompression.textTokens(t.name())
                    + ConversationCompression.textTokens(t.description())
                    + ConversationCompression.textTokens(t.inputSchemaJson())).sum();
            ConversationCompression.RequestWindow window = new ConversationCompression.RequestWindow(
                    context.recent(), message, turn.photoMessage() == null ? 0 : turn.imagePaths().size(),
                    toolDefinitionTokens);
            // 远端节点可能槽满排队：5 秒还没出字就切文案，60 秒由读超时兜底。
            java.util.concurrent.ScheduledExecutorService queueWatch = StreamPump.queueWatcher(id, node, listener);

            boolean strictToolResults = scope.strictToolResults();
            StringBuilder acc = new StringBuilder();
            // lambda / 循环里要用，所以放进数组（不能是可变局部变量）。
            boolean[] truncated = { false };
            int toolRounds = 0;
            var queries = YumoAiTools.recoveryQueries();
            var seen = new java.util.HashSet<String>();
            String obstruction = null;
            int checks = 0;

            while (true) {
                if (!scope.current(id)) {
                    return null;
                }
                String system = PromptComposer.systemPrompt(turn);
                if (obstruction != null) {
                    system += "\n本轮操作受阻，未执行。只允许查证。不要再试原操作。选另一项相关查询核实可行方案，"
                            + "再回答原因、具体下一步和代价。不得声称下令或替玩家作决定。";
                    var allowed = checks >= 2 || toolRounds >= YumoAiTools.MAX_TOOL_ROUNDS
                            ? List.<ApiTool>of() : tools.stream().filter(t -> queries.contains(t.name())).toList();
                    base = RequestAssembler.buildRequest(YumoAiRuntime.modelAlias(), "", List.of(), allowed);
                }
                long systemTokens = ConversationCompression.textTokens(system);
                long memoryBudget = window.fit(context.memory(), systemTokens);
                if (memoryBudget < 0) {
                    YumoAiClient.onClient(() -> listener.onError("当前请求超出模型上下文容量，请缩短本轮内容。"));
                    return null;
                }
                MessageCreateParams params = base.toBuilder()
                        .system(ConversationCompression.withMemory(system, context.memory(), memoryBudget))
                        .messages(window.messages())
                        .build();
                if (!scope.current(id)) {
                    return null;
                }

                RequestAssembler.RoundResult round = RequestAssembler.streamRound(
                        id, node, params, listener, acc, truncated, !strictToolResults, queueWatch);
                if (round == null || !scope.current(id)) {
                    return null;
                }
                if (round.dead() != null) {
                    return round.dead();
                }
                if (standalone && (round.calls().size() != 1 || !singleTool.equals(round.calls().getFirst().name()))) {
                    finish("本轮模型没有给出唯一可核实的安排，未下令。", false, true, listener);
                    return null;
                }
                if (round.calls().isEmpty()) {
                    String reply = strictToolResults ? YumoAiTools.validateReply(turn.historyText(), acc.toString()) : acc.toString();
                    if (obstruction != null && (reply.isBlank() || !reply.equals(acc.toString()))) reply = obstruction;
                    finish(reply, truncated[0], strictToolResults, listener);
                    return null;
                }
                if (strictToolResults) {
                    // 含工具调用的模型文字只供下一次模型请求使用。
                    acc.setLength(0);
                    truncated[0] = false;
                }
                if (toolRounds >= YumoAiTools.MAX_TOOL_ROUNDS) {
                    if (obstruction != null) {
                        finish(obstruction, false, true, listener);
                        return null;
                    }
                    YumoAiMod.LOGGER.warn("[yumoai-ai] 工具往返超过 {} 轮，停下", YumoAiTools.MAX_TOOL_ROUNDS);
                    YumoAiClient.onClient(() -> listener.onError("AI 一直在调工具，先停下来了"));
                    return null;
                }
                toolRounds++;

                MessageParam toolUse = MessageParam.ofAssistantOfContentBlockParams(round.assistantBlocks());
                long resultBudget = window.toolResultBudget(toolUse, systemTokens, round.calls().size());
                List<ContentBlockParam> results = new ArrayList<>(round.calls().size());
                for (RequestAssembler.ToolCall call : round.calls()) {
                    if (!scope.current(id)) {
                        return null;
                    }
                    String name = call.name();
                    String key = name + "\n" + call.inputJson();
                    if (obstruction != null && (checks >= 2 || name == null || !queries.contains(name) || seen.contains(key))) {
                        results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder().toolUseId(call.id())
                                .content("已跳过重复或非查询操作。根据已有证据回答。").isError(true).build()));
                        checks++;
                        continue;
                    }
                    seen.add(key);
                    if (obstruction != null) checks++;
                    YumoAiClient.onClient(() -> listener.onToolCall(name, call.inputJson()));

                    boolean offered = tools.stream().anyMatch(t -> t.name().equals(name));
                    boolean planTool = offered && YumoAiTools.PLAN_TOOL_NAME.equals(name) && YumoAiTools.planEnabled();
                    YumoAiTools.Outcome outcome;
                    if (planTool) {
                        outcome = YumoAiTools.submitPlan(call.inputJson());
                    } else {
                        ApiTool tool = !offered ? null : name.startsWith("memory_")
                                ? tools.stream().filter(it -> name.equals(it.name())).findFirst().orElse(null)
                                : YumoAiTools.find(name);
                        if (tool == null) {
                            // 未知工具不报错退出：回一条 tool_result，让模型自己纠正。
                            outcome = new YumoAiTools.Outcome(false, "没有这个工具：" + name);
                        } else {
                            outcome = YumoAiTools.execute(tool, call.inputJson(), YumoAiTools.TOOL_TIMEOUT_MS);
                        }
                    }

                    YumoAiTools.Outcome out = outcome;
                    YumoAiClient.onClient(() -> listener.onToolDone(name, out.ok, shorten(out.text)));
                    if (strictToolResults && out.blocked && !standalone && !queries.isEmpty()) {
                        if (obstruction == null) obstruction = out.text;
                    } else if (strictToolResults && !out.ok) {
                        finishToolFailure(name, out.text, listener);
                        return null;
                    }
                    if (out.confirmationPlan != null) {
                        // 确认卡由宿主准备完成后直接派发，多工具批次在这里停下。
                        BooleanSupplier isCurrent = () -> scope.current(id);
                        if (!isCurrent.getAsBoolean()) {
                            return null;
                        }
                        YumoAiTools.Outcome submitted = YumoAiTools.submitPreparedPlan(out.confirmationPlan, isCurrent);
                        if (strictToolResults && !submitted.ok) {
                            finishToolFailure(YumoAiTools.PLAN_TOOL_NAME, submitted.text, listener);
                            return null;
                        }
                        YumoAiClient.onClient(() -> {
                            if (!isCurrent.getAsBoolean()) {
                                return;
                            }
                            if (submitted.ok) {
                                listener.onDone("", false);
                            } else {
                                listener.onError(submitted.text);
                            }
                        });
                        return null;
                    }
                    if (out.ok && (standalone || strictToolResults && YumoAiTools.hasReceipt(name))) {
                        finish(out.text, false, true, listener);
                        return null;
                    }
                    if (planTool && out.ok) {
                        finish(acc.toString(), truncated[0], strictToolResults, listener);
                        return null;
                    }
                    results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                            .toolUseId(call.id())
                            .content(ConversationCompression.capToolResult(out.text, resultBudget))
                            .isError(!out.ok)
                            .build()));
                }

                // 助手的 tool_use 块和工具结果必须成对进请求体，engine 不接受孤儿块。
                window.addExchange(toolUse, MessageParam.ofUserOfContentBlockParams(results));
            }
        } catch (AnthropicServiceException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 服务端返回错误 {}：{}", e.statusCode(), e.getMessage());
            String msg = serviceMessage(e.statusCode(), e.getMessage());
            YumoAiClient.onClient(() -> listener.onError(msg));
            return null;
        } catch (AnthropicIoException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 网络错误", e);
            String killed = StreamPump.FIRST_BYTE_REASON.get();
            if (killed != null) {
                return new Dead(killed);
            }
            if (!scope.current(id)) {
                return null;
            }
            String msg = StreamPump.isTimeout(e) ? YumoAiClient.NODE_TIMEOUT : StreamPump.ioMessage(node, e);
            if (node.source() == NodeStatus.Source.LOCAL) {
                YumoAiClient.onClient(() -> listener.onError(msg));
                return null;
            }
            // 远端连不上 / 被重置 / 超时：这个节点就是死了，判死 + 换。
            return new Dead(StreamPump.isTimeout(e) ? "响应超时" : StreamPump.ioReason(e));
        } catch (AnthropicException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 调用失败", e);
            String msg = "调用模型失败：" + brief(e);
            YumoAiClient.onClient(() -> listener.onError(msg));
            return null;
        } catch (Throwable t) {
            YumoAiMod.LOGGER.error("[yumoai-ai] 未预期的错误", t);
            String killed = StreamPump.FIRST_BYTE_REASON.get();
            if (killed != null) {
                // 本机也要走判死：看门狗已经关流 + interrupt，别把它降级成「AI 出了点问题」。
                return new Dead(killed);
            }
            String msg = "AI 出了点问题：" + brief(t);
            YumoAiClient.onClient(() -> listener.onError(msg));
            return null;
        } finally {
            // 走到这里这轮就结束了，排队计时器必须停，否则会一直往后叫。
            StreamPump.purgeWatchers(id);
        }
    }

    private static void finishToolFailure(String name, String detail, YumoAiClient.Listener listener) {
        String reason = shorten(detail);
        if (reason.isEmpty()) {
            reason = "工具没有提供失败原因";
        }
        String full = "没有确认执行成功。" + reason;
        finish(full, false, true, listener);
    }

    private static void finish(String full, boolean truncated, boolean publishFinal, YumoAiClient.Listener listener) {
        YumoAiClient.onClient(() -> {
            if (publishFinal && !full.isEmpty()) {
                listener.onDelta(full);
            }
            listener.onDone(full, truncated);
        });
    }

    // ------------------------------------------------------------------ 错误翻译

    private static String serviceMessage(int status, String raw) {
        if (status == 404) {
            return "引擎版本太旧，缺少 /v1/messages 接口，AI 功能用不了。请换一个支持 Anthropic Messages API 的 llama-server。";
        }
        if (status == 401 || status == 403) {
            return "引擎拒绝了请求（HTTP " + status + "），检查引擎启动参数。";
        }
        if (status == 429) {
            return "请求太频繁了，等一会儿再发。";
        }
        if (status >= 500) {
            return "引擎内部出错了（HTTP " + status + "），看看 logs/llama-server.log。";
        }
        return "引擎返回了错误（HTTP " + status + "）：" + shorten(raw);
    }

    private static String brief(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.isBlank()) {
            return t.getClass().getSimpleName();
        }
        return shorten(m);
    }

    private static String shorten(String s) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ').replace('\r', ' ').trim();
        return one.length() > 180 ? one.substring(0, 180) + "…" : one;
    }
}
