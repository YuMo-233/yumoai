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
        long generation = YumoAiSession.generation();
        long id = SEQ.incrementAndGet();
        if (YumoAiRuntime.state() != YumoAiRuntime.State.READY && !localStartable()) {
            // 本机压根起不来：直接借别人的算力，别让玩家白等两分钟。
            startBorrowed(req, id, turn, generation, listener);
            return req;
        }

        YumoAiRuntime.ensureStarted(() -> {
            if (req.isCancelled()) {
                req.markDone();
                return;
            }
            YumoAiClient.activeId = id;
            req.bind(id);
            YumoAiClient.Listener inner = wrap(req, id, turn, generation, listener);
            NodeStatus node = NodeRouting.resolveNode();
            // 注意：ready 回调跑在客户端线程上，这里绝不能做网络请求 / 数 token，
            // 全部丢进后台线程（早先版本在这里 trim 历史，会卡住客户端线程）。
            Thread t = new Thread(() -> run(id, turn, node, inner), "yumoai-ai-chat");
            t.setDaemon(true);
            t.start();
        }, err -> {
            // 本机没起来：还有节点就借，没节点才把启动失败的原因告诉玩家。
            NodeStatus node = NodeRouting.resolveBorrow();
            if (!req.isCancelled() && node.available()) {
                YumoAiMod.LOGGER.info("[yumoai-ai] 本机引擎不可用（{}），改借 {}",
                        err, node.describe());
                YumoAiClient.activeId = id;
                req.bind(id);
                YumoAiClient.Listener inner = wrap(req, id, turn, generation, listener);
                Thread t = new Thread(() -> run(id, turn, node, inner), "yumoai-ai-chat");
                t.setDaemon(true);
                t.start();
                return;
            }
            req.markDone();
            if (YumoAiSession.generation() != generation) {
                return;
            }
            listener.onError(err);
        });
        return req;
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
        long generation = YumoAiSession.generation();
        long id = SEQ.incrementAndGet();
        startOnNode(req, id, turn, generation, node, listener);
        return req;
    }

    /** 完全不碰本机引擎，直接用借到的节点开跑。 */
    private static void startBorrowed(YumoAiClient.Request req, long id, PromptComposer.UserTurn turn,
                                      long generation, YumoAiClient.Listener listener) {
        NodeStatus node = NodeRouting.resolveBorrow();
        if (!node.available()) {
            req.markDone();
            if (YumoAiSession.generation() == generation) {
                listener.onError(YumoAiClient.NO_CAPACITY);
            }
            return;
        }
        startOnNode(req, id, turn, generation, node, listener);
    }

    private static void startOnNode(YumoAiClient.Request req, long id, PromptComposer.UserTurn turn,
                                    long generation, NodeStatus node, YumoAiClient.Listener listener) {
        YumoAiClient.activeId = id;
        req.bind(id);
        YumoAiClient.Listener inner = wrap(req, id, turn, generation, listener);
        Thread t = new Thread(() -> run(id, turn, node, inner), "yumoai-ai-chat");
        t.setDaemon(true);
        t.start();
    }

    /** 包一层：处理取消 / 代数变化 / 成功才写历史。 */
    private static YumoAiClient.Listener wrap(YumoAiClient.Request req, long id,
                                              PromptComposer.UserTurn turn, long generation,
                                              YumoAiClient.Listener listener) {
        return new YumoAiClient.Listener() {
            @Override
            public void onDelta(String accumulated) {
                listener.onDelta(accumulated);
            }

            @Override
            public void onDone(String full, boolean truncated) {
                if (req.isCancelled() || YumoAiSession.generation() != generation) {
                    req.markDone();
                    return;
                }
                req.markDone();
                // 观测用：这轮回复真的落进历史时才记一条，日志里能直接看出「有没有非空回复」。
                YumoAiMod.LOGGER.info("[yumoai-ai] 本轮回复 {} 字（截断={}）", full.length(), truncated);
                YumoAiSession.history().addUserWithImages(turn.historyText(), turn.imagePaths());
                YumoAiSession.history().addAssistant(full);
                listener.onDone(full, truncated);
            }

            @Override
            public void onError(String friendly) {
                req.markDone();
                if (YumoAiSession.generation() != generation) {
                    return;
                }
                listener.onError(friendly);
            }

            @Override
            public void onQueueHint(String friendly) {
                if (req.isCancelled() || YumoAiSession.generation() != generation) {
                    return;
                }
                listener.onQueueHint(friendly);
            }

            @Override
            public void onToolCall(String name, String inputJson) {
                if (req.isCancelled() || YumoAiSession.generation() != generation) {
                    return;
                }
                listener.onToolCall(name, inputJson);
            }

            @Override
            public void onToolDone(String name, boolean ok, String detail) {
                if (req.isCancelled() || YumoAiSession.generation() != generation) {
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
                            YumoAiClient.Listener listener) {
        // 这一轮从进门到出门都算「引擎有活干」，空闲自动停不许插队。
        // 换节点也在同一次 beginRequest 里：整轮请求只算一次占用。
        YumoAiRuntime.beginRequest();
        try {
            NodeStatus current = node;
            int switched = 0;
            while (true) {
                Dead dead = attempt(id, turn, current, listener);
                if (dead == null) {
                    return;
                }
            if (YumoAiClient.isCancelled(id)) {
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
        long generation = YumoAiSession.generation();
        try {
            if (YumoAiClient.isCancelled(id)) {
                return null;
            }
            if (node == null || !node.available()) {
                YumoAiClient.onClient(() -> listener.onError(YumoAiClient.NO_CAPACITY));
                return null;
            }
            // 远端节点可能槽满排队：5 秒还没出字就切文案，60 秒由读超时兜底。
            java.util.concurrent.ScheduledExecutorService queueWatch =
                    StreamPump.queueWatcher(id, node, listener);

            // 用历史的一份副本当本次请求体：这一轮没成功就不算数。
            YumoAiHistory history = YumoAiSession.history().copy();
            history.addUserWithImages(turn.historyText(), turn.imagePaths());
            // 数 token 要走当前节点（借来的算力在别人机器上），失败自动退回字符估算。
            history.trim(msgs -> NodeRouting.countTokens(node, msgs), YumoAiClient.HISTORY_BUDGET);

            List<MessageParam> messages = history.toParams();
            if (messages.isEmpty()) {
                StreamPump.stopWatcher(queueWatch);
                YumoAiClient.onClient(() -> listener.onError("还没有可以发送的内容。"));
                return null;
            }
            if (turn.photoMessage() != null) {
                // 最后一条是这一轮的 user：换成带图的消息；历史里仍然只留文字。
                messages.set(messages.size() - 1, turn.photoMessage());
            }

            // 这一轮要发的工具表（没有工具就是空表，请求里不带 tools 字段）。
            List<ApiTool> tools = YumoAiTools.snapshot();
            List<MessageParam> working = new ArrayList<>(messages);
            // 历史部分的结束位置（不含工具往返块）；工具往返只往后追加，裁剪只碰前面。
            int historyEnd = working.size();

            StringBuilder acc = new StringBuilder();
            // lambda / 循环里要用，所以放进数组（不能是可变局部变量）。
            boolean[] truncated = { false };
            int toolRounds = 0;

            while (true) {
                if (YumoAiClient.isCancelled(id)) {
                    return null;
                }
                // 工具往返会让请求体长大：超预算时成对丢最老的文字历史，绝不丢半截工具块。
                historyEnd = RequestAssembler.trimHistoryPrefix(working, historyEnd);

                MessageCreateParams params = RequestAssembler.buildRequest(
                        YumoAiRuntime.modelAlias(), PromptComposer.systemPrompt(turn), working, tools);

                RequestAssembler.RoundResult round = RequestAssembler.streamRound(
                        id, node, params, listener, acc, truncated, queueWatch);
                if (round == null) {
                    return null;
                }
                if (round.dead() != null) {
                    return round.dead();
                }
                if (round.calls().isEmpty()) {
                    finish(acc, truncated[0], listener);
                    return null;
                }
                if (toolRounds >= YumoAiTools.MAX_TOOL_ROUNDS) {
                    YumoAiMod.LOGGER.warn("[yumoai-ai] 工具往返超过 {} 轮，停下", YumoAiTools.MAX_TOOL_ROUNDS);
                    YumoAiClient.onClient(() -> listener.onError("AI 一直在调工具，先停下来了"));
                    return null;
                }
                toolRounds++;

                List<ContentBlockParam> results = new ArrayList<>(round.calls().size());
                for (RequestAssembler.ToolCall call : round.calls()) {
                    if (YumoAiClient.isCancelled(id)) {
                        return null;
                    }
                    String name = call.name();
                    YumoAiClient.onClient(() -> listener.onToolCall(name, call.inputJson()));

                    boolean planTool = YumoAiTools.PLAN_TOOL_NAME.equals(name) && YumoAiTools.planEnabled();
                    YumoAiTools.Outcome outcome;
                    if (planTool) {
                        outcome = YumoAiTools.submitPlan(call.inputJson());
                    } else {
                        ApiTool tool = YumoAiTools.find(name);
                        if (tool == null) {
                            // 未知工具不报错退出：回一条 tool_result，让模型自己纠正。
                            outcome = new YumoAiTools.Outcome(false, "没有这个工具：" + name);
                        } else {
                            outcome = YumoAiTools.execute(tool, call.inputJson(), YumoAiTools.TOOL_TIMEOUT_MS);
                        }
                    }

                    YumoAiTools.Outcome out = outcome;
                    YumoAiClient.onClient(() -> listener.onToolDone(name, out.ok, shorten(out.text)));
                    if (out.confirmationPlan != null) {
                        // 确认卡由宿主准备完成后直接派发，多工具批次在这里停下。
                        BooleanSupplier isCurrent = () -> !YumoAiClient.isCancelled(id)
                                && YumoAiSession.generation() == generation;
                        if (!isCurrent.getAsBoolean()) {
                            return null;
                        }
                        YumoAiTools.Outcome submitted = YumoAiTools.submitPreparedPlan(out.confirmationPlan, isCurrent);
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
                    if (planTool && out.ok) {
                        finish(acc, truncated[0], listener);
                        return null;
                    }
                    results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                            .toolUseId(call.id())
                            .content(RequestAssembler.capResult(out.text))
                            .isError(!out.ok)
                            .build()));
                }

                // 助手的 tool_use 块和工具结果必须成对进请求体，engine 不接受孤儿块。
                working.add(MessageParam.ofAssistantOfContentBlockParams(round.assistantBlocks()));
                working.add(MessageParam.ofUserOfContentBlockParams(results));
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
            if (YumoAiClient.isCancelled(id)) {
                return null;
            }
            String msg = StreamPump.isTimeout(e) ? YumoAiClient.NODE_TIMEOUT : StreamPump.ioMessage(node);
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
            YumoAiRuntime.endRequest();
        }
    }

    private static void finish(StringBuilder acc, boolean truncated, YumoAiClient.Listener listener) {
        String full = acc.toString();
        YumoAiClient.onClient(() -> listener.onDone(full, truncated));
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
