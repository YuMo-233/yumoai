package com.yumo233.yumoai.core;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.MessageCountTokensParams;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.RawContentBlockDelta;
import com.anthropic.models.messages.RawContentBlockDeltaEvent;
import com.anthropic.models.messages.RawMessageDeltaEvent;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.anthropic.models.messages.StopReason;
import com.yumo233.yumoai.ChatHandle;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.client.ClientNodeTable;
import com.yumo233.yumoai.client.NodeSelector;
import com.yumo233.yumoai.client.NodeStatus;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;

import net.minecraft.client.Minecraft;

/**
 * 走官方 anthropic-java SDK 调本地 llama-server 的 Anthropic 兼容端点。
 *
 * <p>SDK 没有 temperature / topP / topK 的强类型方法，一律走
 * {@code putAdditionalBodyProperty}；流式只取 {@code delta().isText()}，
 * thinking / tool_use / 引用等 delta 一律忽略。</p>
 *
 * <p>所有回调都切到客户端线程再交给 UI。</p>
 */
public final class YumoAiClient {

    /** 一次回复最多输出多少 token，撞满就当作被截断。 */
    public static final int MAX_TOKENS = 512;

    /** 上下文窗口，与引擎 -c 保持一致。 */
    public static final int CONTEXT_SIZE = 8192;

    /** 历史最多占用的 token 数：上下文窗口的 85%。 */
    public static final long HISTORY_BUDGET = Math.round(CONTEXT_SIZE * 0.85d);

    /**
     * 从请求发出去到开始读流（含读响应头）的最长允许时间。
     *
     * <p>和 {@link NodeSelector#NODE_DEAD_MS} 分工不同：那一个盯的是「流已经开了、多久没收到
     * 第一个事件」，这一个盯的是「流还没开、连响应头都没拿到」。节点进程被挂起时 TCP 还连着、
     * 一个字节都不回也不发 RST，只有这一档能在 10 秒内把它判死换掉。</p>
     */
    public static final long NODE_STALL_MS = 10_000L;

    /** 判死原因：节点进程挂着不动（首字看门狗和读响应头兜底共用同一句话）。 */
    static final String NODE_STALL_REASON = "节点进程无响应";

    /** 流式回调，全部已切到客户端线程。{@code onDelta} 给的是<b>累计</b>文本。 */
    public interface Listener {
        /** 累计文本更新（不是增量）。 */
        void onDelta(String accumulated);

        /**
         * 正常收流结束。
         *
         * @param full      完整回复
         * @param truncated 是否因为 max_tokens 被截断
         */
        void onDone(String full, boolean truncated);

        /** 出错，参数是可以直接给玩家看的中文。 */
        void onError(String friendly);

        /**
         * 借来的节点槽满了，正在排队。默认什么都不做。
         *
         * <p>只有远端节点会收到（本机不排队），第 5 秒还没出字时来一次。</p>
         */
        default void onQueueHint(String friendly) {
        }
    }

    private static final Object CLIENT_LOCK = new Object();
    private static volatile AnthropicClient client;
    private static volatile String clientKey;
    private static volatile String clientBase;

    private static final AtomicLong SEQ = new AtomicLong();
    /** 当前有效的请求号，换请求时把它顶掉即视为取消。 */
    private static volatile long activeId = -1L;

    private YumoAiClient() {
    }

    // ------------------------------------------------------------------ 客户端

    /**
     * 按（baseUrl, apiKey, 超时档）缓存底层客户端。节点会在这两句话之间掉线，
     * 所以每次请求前都重新算一遍 key，key 变了就重建。
     */
    private static AnthropicClient client(String baseUrl, String apiKey, int timeoutSeconds) {
        String key = timeoutSeconds + "|" + baseUrl + "|" + apiKey;
        AnthropicClient c = client;
        if (c != null && key.equals(clientKey)) {
            return c;
        }
        synchronized (CLIENT_LOCK) {
            if (client == null || !key.equals(clientKey)) {
                client = AnthropicOkHttpClient.builder()
                        .baseUrl(baseUrl)
                        .apiKey(apiKey)
                        .timeout(Duration.ofSeconds(timeoutSeconds))
                        // SDK 默认失败重试 2 次：节点排队超时时会连着等 3 轮，
                        // 60 秒的档位实测拖到 180 秒才报错，玩家以为卡死了。
                        .maxRetries(0)
                        .build();
                clientBase = baseUrl;
                clientKey = key;
                YumoAiMod.LOGGER.info("[yumoai-ai] 建立客户端，baseUrl={}（超时 {} 秒）", baseUrl, timeoutSeconds);
            }
            return client;
        }
    }

    /** 配置变了（换端口 / 换节点）要把缓存的客户端丢掉。 */
    public static void invalidateClient() {
        synchronized (CLIENT_LOCK) {
            client = null;
            clientKey = null;
            clientBase = null;
        }
    }

    // ------------------------------------------------------------------ 选节点

    /** 本机 key 的引用；{@link #resolveNode} 会跳过表里自己那条。 */
    private static java.util.UUID selfId() {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        return mc == null || mc.player == null ? null : mc.player.getUUID();
    }

    /** 手动节点列表（配置里那几行）。 */
    private static List<NodeStatus.ManualNode> manualNodes() {
        return NodeStatus.parseManualNodes(YumoAiConfig.shareManualNodes());
    }

    /** 从本机引擎状态和客户端节点表里选一个能跑的算力；{@link NodeStatus#NONE} 表示没有。 */
    public static NodeStatus resolveNode() {
        return NodeSelector.get().pick(YumoAiRuntime.state() == YumoAiRuntime.State.READY,
                YumoAiRuntime.port(), YumoAiRuntime.nodeKey(), YumoAiRuntime.modelIdentity(),
                selfId(), ClientNodeTable.get().entries(), manualNodes());
    }

    /** 直接跳过本机引擎，去借别人的（本机引擎没开或已被关掉时用）。 */
    private static NodeStatus resolveBorrow() {
        return NodeSelector.get().pick(false, YumoAiRuntime.port(), YumoAiRuntime.nodeKey(),
                YumoAiRuntime.modelIdentity(), selfId(), ClientNodeTable.get().entries(), manualNodes());
    }


    // ------------------------------------------------------------------ 计 token

    /**
     * 服务端数 token；引擎不支持时抛异常，由调用方退回字符估算。
     *
     * <p>必须带上节点：借来的算力在别人的机器上，问本机是问不到的。</p>
     */
    public static long countTokens(NodeStatus node, List<MessageParam> messages) throws Exception {
        if (node == null || !node.available()) {
            throw new IllegalStateException("没有可用节点");
        }
        MessageCountTokensParams params = MessageCountTokensParams.builder()
                .model(YumoAiRuntime.modelAlias())
                .messages(messages)
                .build();
        return client(node.baseUrl(), node.apiKey(), 10).messages().countTokens(params).inputTokens();
    }

    // ------------------------------------------------------------------ 发送

    /** 取消某一轮；之后的增量、收尾都不再回调。 */
    public static void cancel(long id) {
        if (activeId == id) {
            activeId = -1L;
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
    public static Request converse(String text, Listener listener) {
        Request req = new Request();
        String userText = text == null ? "" : text.trim();
        if (userText.isEmpty()) {
            req.markDone();
            onClient(() -> listener.onError("消息是空的，先写点什么吧。"));
            return req;
        }

        long generation = YumoAiSession.generation();
        long id = SEQ.incrementAndGet();

        if (YumoAiRuntime.state() != YumoAiRuntime.State.READY && !localStartable()) {
            // 本机压根起不来：直接借别人的算力，别让玩家白等两分钟。
            startBorrowed(req, id, userText, generation, listener);
            return req;
        }

        YumoAiRuntime.ensureStarted(() -> {
            if (req.isCancelled()) {
                req.markDone();
                return;
            }
            activeId = id;
            req.bind(id);
            Listener inner = wrap(req, id, userText, generation, listener);
            NodeStatus node = resolveNode();
            // 注意：ready 回调跑在客户端线程上，这里绝不能做网络请求 / 数 token，
            // 全部丢进后台线程（早先版本在这里 trim 历史，会卡住客户端线程）。
            Thread t = new Thread(() -> run(id, userText, node, inner), "yumoai-ai-chat");
            t.setDaemon(true);
            t.start();
        }, err -> {
            // 本机没起来：还有节点就借，没节点才把启动失败的原因告诉玩家。
            NodeStatus node = resolveBorrow();
            if (!req.isCancelled() && node.available()) {
                YumoAiMod.LOGGER.info("[yumoai-ai] 本机引擎不可用（{}），改借 {}",
                        err, node.describe());
                activeId = id;
                req.bind(id);
                Listener inner = wrap(req, id, userText, generation, listener);
                Thread t = new Thread(() -> run(id, userText, node, inner), "yumoai-ai-chat");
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

    /** 完全不碰本机引擎，直接用借到的节点开跑。 */
    private static void startBorrowed(Request req, long id, String userText, long generation, Listener listener) {
        NodeStatus node = resolveBorrow();
        if (!node.available()) {
            req.markDone();
            if (YumoAiSession.generation() == generation) {
                listener.onError(NO_CAPACITY);
            }
            return;
        }
        activeId = id;
        req.bind(id);
        Listener inner = wrap(req, id, userText, generation, listener);
        Thread t = new Thread(() -> run(id, userText, node, inner), "yumoai-ai-chat");
        t.setDaemon(true);
        t.start();
    }

    /** 包一层：处理取消 / 代数变化 / 成功才写历史。 */
    private static Listener wrap(Request req, long id, String userText, long generation, Listener listener) {
        return new Listener() {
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
                YumoAiSession.history().addUser(userText);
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
        };
    }

    /** 借不到算力时的统一文案。 */
    public static final String NO_CAPACITY = "暂无可用算力：本机引擎起不来，服务器里也没有模型一致的节点在共享。";
    /** 换节点也换不到时的统一文案。 */
    public static final String NO_CAPACITY_FAILOVER =
            "暂无可用算力：借你的节点已下线，也没有别的模型一致的节点能换。";
    /** 排队超时的统一文案。 */
    public static final String NODE_TIMEOUT = "节点排队超时，换一个节点或稍后再试";

    /**
     * 一轮请求的结局。{@code null} 表示已经收尾（成功 / 报错 / 取消），不用再换节点；
     * 非 {@code null} 表示这个节点死了，里面是给判死表和界面的原因。
     */
    record Dead(String reason) {
    }

    /**
     * 跑完一轮：节点死了就判死并换一个（最多 {@link NodeSelector#FAILOVER_MAX} 个）。
     *
     * <p>全灭时直接报「暂无可用算力」，绝不回退本机——模型标识对不上还假装在跑，
     * 比报错更坑（ADR 0001）。</p>
     */
    private static void run(long id, String userMessage, NodeStatus node, Listener listener) {
        // 这一轮从进门到出门都算「引擎有活干」，空闲自动停不许插队。
        // 换节点也在同一次 beginRequest 里：整轮请求只算一次占用。
        YumoAiRuntime.beginRequest();
        try {
            NodeStatus current = node;
            int switched = 0;
            while (true) {
                Dead dead = attempt(id, userMessage, current, listener);
                if (dead == null) {
                    return;
                }
            if (isCancelled(id)) {
                return;
            }
            // 首字看门狗是靠 interrupt 打断读流的；中断位不清掉，下面的探活会被
            // HttpClient.send 立即打断，所有候选都拿 -1，活着的节点也会被误判成下线。
            Thread.interrupted();
            if (current.source() == NodeStatus.Source.LOCAL) {
                // 本机的 30 秒档保持存量行为：不换节点、不改文案。
                onClient(() -> listener.onError(dead.reason()));
                return;
            }
            // 判死：15 秒内选点跳过它，并把 rtt 缓存清掉让它下次重探。
            NodeSelector.get().markNodeDown(current.baseUrl(), dead.reason());
            NodeStatus next = resolveBorrow();
            YumoAiMod.LOGGER.info("[yumoai-ai] 换节点候选：{}（可用={}，modelId={}，手动节点数={}）",
                    next.describe(), next.available(), YumoAiRuntime.modelIdentity(), manualNodes().size());
            boolean sameNode = next.baseUrl() != null && next.baseUrl().equals(current.baseUrl());
            if (sameNode || !NodeSelector.canFailover(switched, next.available())) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] {} 已下线（{}），没有可换的节点", current.describe(), dead.reason());
                onClient(() -> listener.onError(NO_CAPACITY_FAILOVER));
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
    static Dead attempt(long id, String userMessage, NodeStatus node, Listener listener) {
        try {
            if (isCancelled(id)) {
                return null;
            }
            if (node == null || !node.available()) {
                onClient(() -> listener.onError(NO_CAPACITY));
                return null;
            }
            // 远端节点可能槽满排队：5 秒还没出字就切文案，60 秒由读超时兜底。
            java.util.concurrent.ScheduledExecutorService queueWatch = queueWatcher(id, node, listener);

            // 用历史的一份副本当本次请求体：这一轮没成功就不算数。
            YumoAiHistory history = YumoAiSession.history().copy();
            history.addUser(userMessage);
            // 数 token 要走当前节点（借来的算力在别人机器上），失败自动退回字符估算。
            history.trim(msgs -> countTokens(node, msgs), HISTORY_BUDGET);

            List<MessageParam> messages = history.toParams();
            if (messages.isEmpty()) {
                stopWatcher(queueWatch);
                onClient(() -> listener.onError("还没有可以发送的内容。"));
                return null;
            }

            MessageCreateParams params = MessageCreateParams.builder()
                    .model(YumoAiRuntime.modelAlias())
                    .maxTokens(MAX_TOKENS)
                    .system(YumoAiSession.resolveSystemPrompt(userMessage))
                    .messages(messages)
                    .putAdditionalBodyProperty("extra_params", JsonValue.from(extraParams()))
                    .putAdditionalBodyProperty("temperature", JsonValue.from(0.7d))
                    .putAdditionalBodyProperty("top_p", JsonValue.from(0.8d))
                    .putAdditionalBodyProperty("top_k", JsonValue.from(20))
                    .build();

            StringBuilder acc = new StringBuilder();
            // lambda 里要用，所以放进数组（不能是可变局部变量）。
            boolean[] truncated = { false };

            // 首字看门狗：NODE_DEAD_MS 内一个事件都没回来、且探活也不通，就判节点死了。
            // 读流仍然是本线程在跑（不另起线程读流），看门狗只负责 close + interrupt。
            // 开流本身走 openStream：那一步卡在读响应头上，本线程只等到 NODE_STALL_MS 为止。
            java.util.concurrent.atomic.AtomicReference<StreamResponse<RawMessageStreamEvent>> streamRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            firstByteWatch(id, node, streamRef);

            try (StreamResponse<RawMessageStreamEvent> stream = openStream(node, params)) {
                streamRef.set(stream);
                for (RawMessageStreamEvent event : stream) {
                    if (isCancelled(id)) {
                        YumoAiMod.LOGGER.info("[yumoai-ai] 本轮已取消，丢弃剩余增量");
                        return null;
                    }
                    String killed = FIRST_BYTE_REASON.get();
                    if (killed != null) {
                        // 看门狗已经判死并 close 了流，别再往下读。
                        return new Dead(killed);
                    }
                    FIRST_BYTE_AT.set(System.nanoTime());
                    if (event.isContentBlockDelta()) {
                        RawContentBlockDeltaEvent deltaEvent = event.asContentBlockDelta();
                        RawContentBlockDelta delta = deltaEvent.delta();
                        if (delta.isText()) {
                            String chunk = delta.asText().text();
                            if (chunk != null && !chunk.isEmpty()) {
                                acc.append(chunk);
                                stopWatcher(queueWatch);
                                String snapshot = acc.toString();
                                postDelta(() -> listener.onDelta(snapshot));
                            }
                        }
                    } else if (event.isMessageDelta()) {
                        RawMessageDeltaEvent messageDelta = event.asMessageDelta();
                        Optional<StopReason> stop = messageDelta.delta().stopReason();
                        if (stop.isPresent() && StopReason.MAX_TOKENS.equals(stop.get())) {
                            truncated[0] = true;
                        }
                    }
                }
            }

            if (isCancelled(id)) {
                return null;
            }
            String full = acc.toString();
            boolean cut = truncated[0];
            onClient(() -> listener.onDone(full, cut));
            return null;
        } catch (NodeStalled e) {
            // 响应头没在 NODE_STALL_MS 内拿到（或看门狗已经判死）：这个节点就是死了，换。
            return new Dead(e.getMessage());
        } catch (AnthropicServiceException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 服务端返回错误 {}：{}", e.statusCode(), e.getMessage());
            String msg = serviceMessage(e.statusCode(), e.getMessage());
            onClient(() -> listener.onError(msg));
            return null;
        } catch (AnthropicIoException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 网络错误", e);
            String killed = FIRST_BYTE_REASON.get();
            if (killed != null) {
                return new Dead(killed);
            }
            if (isCancelled(id)) {
                return null;
            }
            String msg = isTimeout(e) ? NODE_TIMEOUT : ioMessage(node);
            if (node.source() == NodeStatus.Source.LOCAL) {
                onClient(() -> listener.onError(msg));
                return null;
            }
            // 远端连不上 / 被重置 / 超时：这个节点就是死了，判死 + 换。
            return new Dead(isTimeout(e) ? "响应超时" : ioReason(e));
        } catch (AnthropicException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 调用失败", e);
            String msg = "调用模型失败：" + brief(e);
            onClient(() -> listener.onError(msg));
            return null;
        } catch (Throwable t) {
            YumoAiMod.LOGGER.error("[yumoai-ai] 未预期的错误", t);
            String killed = FIRST_BYTE_REASON.get();
            if (killed != null && node.source() != NodeStatus.Source.LOCAL) {
                return new Dead(killed);
            }
            String msg = "AI 出了点问题：" + brief(t);
            onClient(() -> listener.onError(msg));
            return null;
        } finally {
            // 走到这里这轮就结束了，排队计时器必须停，否则会一直往后叫。
            purgeWatchers(id);
            YumoAiRuntime.endRequest();
        }
    }

    // ------------------------------------------------------------------ 打开流

    /**
     * 读响应头超时（{@link #NODE_STALL_MS} 到点）或看门狗判死后抛这个，
     * 由 {@link #attempt} 的 catch 转成 {@link Dead} 去换节点。
     */
    private static final class NodeStalled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NodeStalled() {
            super(NODE_STALL_REASON, null, false, false);
        }
    }

    /**
     * 打开响应流的可打断版本。
     *
     * <p>{@code createStreaming} 在对方进程被挂起时会一直阻塞在读响应头上：SDK 的
     * {@link StreamResponse#close()} 和 {@code AnthropicOkHttpClient.close()} 都打断不了
     * 已经卡在 socket 读里的调用（实测过，关流要等读超时才回来）。所以把这一段丢进一条
     * daemon 线程，本线程只有界地等 {@link #NODE_STALL_MS}；到点就把它丢下、判节点死了
     * 去换下一个。首字看门狗的 interrupt 现在打在 {@code Future.get} 上，能立刻醒。</p>
     *
     * <p>被丢下的线程不会泄漏：SDK 自己的读超时（{@link #timeoutSeconds}，远端 60 秒）到了
     * 它会结束；它要是晚一步才把流开出来，也由它自己就地关掉，绝不留一条没人消费的流。</p>
     *
     * <p>排队不受影响：槽满时服务端已经回了响应头和 SSE 帧头，{@code createStreaming} 早就
     * 返回了，20 秒、60 秒的排队照旧由 {@link #timeoutSeconds} 那档兜。</p>
     */
    private static StreamResponse<RawMessageStreamEvent> openStream(NodeStatus node, MessageCreateParams params)
            throws AnthropicServiceException, AnthropicIoException, AnthropicException {
        java.util.concurrent.CompletableFuture<StreamResponse<RawMessageStreamEvent>> opening =
                new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.ExecutorService opener =
                java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "yumoai-ai-stream-open");
                    t.setDaemon(true);
                    return t;
                });
        try {
            opener.execute(() -> {
                try {
                    StreamResponse<RawMessageStreamEvent> stream =
                            client(node.baseUrl(), node.apiKey(), timeoutSeconds(node))
                                    .messages().createStreaming(params);
                    // 本线程已经放弃等待了（超时 / 被判死）：这条流没人用，开出来就地关掉。
                    if (!opening.complete(stream)) {
                        closeQuietly(stream);
                    }
                } catch (Throwable t) {
                    opening.completeExceptionally(t);
                }
            });
            return opening.get(NODE_STALL_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            NodeStalled stalled = new NodeStalled();
            if (opening.completeExceptionally(stalled)) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] {} {} ms 内没读到响应头，判为节点进程无响应",
                        node.describe(), NODE_STALL_MS);
                throw stalled;
            }
            // 刚好压在到点那一刻开出来了：取消不成功说明它已经完成，那就接着用。
            StreamResponse<RawMessageStreamEvent> late = nowOrNull(opening);
            if (late != null) {
                return late;
            }
            throw stalled;
        } catch (InterruptedException e) {
            // 首字看门狗判死后 interrupt 读线程，就从这里醒过来（中断位已由 get 清掉）。
            NodeStalled stalled = new NodeStalled();
            opening.completeExceptionally(stalled);
            StreamResponse<RawMessageStreamEvent> late = nowOrNull(opening);
            if (late != null) {
                return late;
            }
            throw stalled;
        } catch (java.util.concurrent.ExecutionException e) {
            // 开流本身失败了：把原因原样交回本线程，让 attempt 的 catch 按老规矩处理。
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof AnthropicServiceException service) {
                throw service;
            }
            if (cause instanceof AnthropicIoException io) {
                throw io;
            }
            if (cause instanceof AnthropicException api) {
                throw api;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new AnthropicIoException("打开模型响应流失败", cause);
        } finally {
            // 只 shutdown 不 shutdownNow：已经开出来的流归调用方用，被丢下的那条线程
            // 由 SDK 自己的读超时结束，daemon 身份保证它不拖住 JVM。
            opener.shutdown();
        }
    }

    private static StreamResponse<RawMessageStreamEvent> nowOrNull(
            java.util.concurrent.CompletableFuture<StreamResponse<RawMessageStreamEvent>> future) {
        try {
            return future.getNow(null);
        } catch (java.util.concurrent.CompletionException | java.util.concurrent.CancellationException e) {
            return null;
        }
    }

    private static void closeQuietly(StreamResponse<?> stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (RuntimeException ignored) {
            // 关不掉就算了，这条线程本来就要结束。
        }
    }

    // ------------------------------------------------------------------ 首字看门狗

    /** 看门狗最近一次「收到事件」的纳秒时刻。 */
    private static final java.util.concurrent.atomic.AtomicLong FIRST_BYTE_AT =
            new java.util.concurrent.atomic.AtomicLong();
    /** 看门狗判死原因；非 null 表示这一轮已经判死。 */
    private static final java.util.concurrent.atomic.AtomicReference<String> FIRST_BYTE_REASON =
            new java.util.concurrent.atomic.AtomicReference<>();

    /**
     * 远端节点的首字看门狗：{@link NodeSelector#NODE_DEAD_MS} 内一个 SSE 事件都没回来时，
     * 先探一次活——
     *
     * <ul>
     *   <li>探不通（进程没了）→ 判死，{@code stream.close()} + interrupt 读线程，立刻换节点；</li>
     *   <li>探得通（槽满排队）→ 不杀，继续等 60 秒的排队上限。</li>
     * </ul>
     *
     * <p>本机节点没有这一档（30 秒档不动）。读流始终在当前线程，这里只负责 close 和 interrupt；
     * 如果这会儿流还没开出来（{@link #openStream} 正卡在读响应头），interrupt 打在
     * {@code Future.get} 上，同样能立刻醒过来去换节点。</p>
     */
    private static java.util.concurrent.ScheduledExecutorService firstByteWatch(
            long id, NodeStatus node,
            java.util.concurrent.atomic.AtomicReference<StreamResponse<RawMessageStreamEvent>> streamRef) {
        // 每一轮都要清干净，否则上一轮留下的判死原因会误伤这一轮。
        FIRST_BYTE_REASON.set(null);
        FIRST_BYTE_AT.set(System.nanoTime());
        if (node == null || node.source() == NodeStatus.Source.LOCAL
                || node.source() == NodeStatus.Source.NONE) {
            return null;
        }
        final Thread reader = Thread.currentThread();
        java.util.concurrent.ScheduledExecutorService ses =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "yumoai-ai-first-byte-watch");
                    t.setDaemon(true);
                    return t;
                });
        ses.scheduleWithFixedDelay(() -> {
            if (isCancelled(id) || FIRST_BYTE_REASON.get() != null) {
                ses.shutdownNow();
                return;
            }
            long idleMs = (System.nanoTime() - FIRST_BYTE_AT.get()) / 1_000_000L;
            if (idleMs < NodeSelector.NODE_DEAD_MS) {
                return;
            }
            long rtt = NodeSelector.get().probeNow(node.baseUrl());
            if (rtt >= 0) {
                // 还活着，只是槽满不吐字：不杀，继续等排队上限。
                FIRST_BYTE_AT.set(System.nanoTime());
                return;
            }
            if (!FIRST_BYTE_REASON.compareAndSet(null, NODE_STALL_REASON)) {
                return;
            }
            YumoAiMod.LOGGER.warn("[yumoai-ai] {} 首字超时 {} ms 且探活不通，判为节点已下线",
                    node.describe(), idleMs);
            StreamResponse<RawMessageStreamEvent> stream = streamRef.get();
            if (stream != null) {
                try {
                    stream.close();
                } catch (RuntimeException ignored) {
                    // 关不掉就靠 interrupt / 总超时兜底。
                }
            }
            reader.interrupt();
        }, 200L, 250L, java.util.concurrent.TimeUnit.MILLISECONDS);
        DOGS.put(id, ses);
        return ses;
    }

    /** 连接类错误的短原因，进判死表和界面。 */
    private static String ioReason(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String m = t.getMessage();
            if (m == null) {
                continue;
            }
            String low = m.toLowerCase(java.util.Locale.ROOT);
            if (low.contains("reset")) {
                return "连接被重置";
            }
            if (low.contains("refused")) {
                return "连接被拒绝";
            }
            if (low.contains("closed")) {
                return "连接已断开";
            }
        }
        return "连接被重置";
    }


    /** 超时档：本机 30 秒（存量行为），远端按工单 60 秒（槽满排队的上限）。 */
    static int timeoutSeconds(NodeStatus node) {
        return node.source() == NodeStatus.Source.LOCAL ? 30 : (int) (NodeSelector.QUEUE_TIMEOUT_MS / 1000L);
    }

    private static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.http.HttpTimeoutException
                    || t instanceof java.net.SocketTimeoutException
                    || t instanceof java.io.InterruptedIOException) {
                return true;
            }
            String m = t.getMessage();
            if (m != null) {
                String low = m.toLowerCase(java.util.Locale.ROOT);
                if (low.contains("timeout") || low.contains("timed out")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String ioMessage(NodeStatus node) {
        if (node != null && node.source() != NodeStatus.Source.LOCAL) {
            return "连不上" + node.label() + "（连接被拒绝），它可能已经下线了。换一个节点或等节点表刷新。";
        }
        return "连不上本地模型引擎（连接被拒绝），它可能已经退出了。可以用 /yumoai status 看看。";
    }

    /** 存活的排队计时器，按请求号索引，收尾时统一停掉。 */
    private static final java.util.Map<Long, java.util.concurrent.ScheduledExecutorService> WATCHERS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 存活的首字看门狗，跟排队计时器分开存（同一个请求号下两者共存）。 */
    private static final java.util.Map<Long, java.util.concurrent.ScheduledExecutorService> DOGS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 5 秒没出字就把界面切成「节点忙，排队中」。只对远端节点开，本机不排队。
     *
     * <p>返回的线程池不需要调用方持有，{@link #run} 收尾时会按 id 统一回收。</p>
     */
    private static java.util.concurrent.ScheduledExecutorService queueWatcher(long id, NodeStatus node,
                                                                             Listener listener) {
        if (node == null || node.source() == NodeStatus.Source.LOCAL
                || node.source() == NodeStatus.Source.NONE) {
            return null;
        }
        java.util.concurrent.ScheduledExecutorService ses =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "yumoai-ai-queue-watch");
                    t.setDaemon(true);
                    return t;
                });
        ses.schedule(() -> {
            if (isCancelled(id)) {
                return;
            }
            String down = NodeSelector.get().downReason(node.baseUrl());
            String text = NodeSelector.queueText(NodeSelector.QUEUE_HINT_MS, down);
            if (text != null) {
                onClient(() -> listener.onQueueHint(text));
            }
        }, NodeSelector.QUEUE_HINT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        WATCHERS.put(id, ses);
        return ses;
    }

    private static void stopWatcher(java.util.concurrent.ScheduledExecutorService ses) {
        if (ses != null) {
            ses.shutdownNow();
        }
    }

    private static void purgeWatchers(long id) {
        java.util.concurrent.ScheduledExecutorService ses = WATCHERS.remove(id);
        if (ses != null) {
            ses.shutdownNow();
        }
        java.util.concurrent.ScheduledExecutorService dog = DOGS.remove(id);
        if (dog != null) {
            dog.shutdownNow();
        }
        // 顶掉旧一轮时旧 id 的计时器就没人回收了，顺手清一遍。
        WATCHERS.entrySet().removeIf(e -> {
            if (e.getKey() != activeId) {
                e.getValue().shutdownNow();
                return true;
            }
            return false;
        });
        DOGS.entrySet().removeIf(e -> {
            if (e.getKey() != activeId) {
                e.getValue().shutdownNow();
                return true;
            }
            return false;
        });
    }

    private static Map<String, Object> extraParams() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("min_p", 0.0d);
        extra.put("presence_penalty", 1.5d);
        extra.put("chat_template_kwargs", Map.of("enable_thinking", Boolean.FALSE));
        return extra;
    }

    private static boolean isCancelled(long id) {
        return id != activeId;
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

    // ------------------------------------------------------------------ 线程切换

    private static void postDelta(Runnable r) {
        onClient(r);
    }

    private static void onClient(Runnable r) {
        if (r == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        mc.execute(r);
    }

    // ------------------------------------------------------------------ 句柄

    /**
     * 一轮对话的请求句柄，可以直接当 {@code YumoAi.chat(...)} 的返回值用。
     *
     * <p>取消是线程安全的：{@code cancel()} 可能在任意线程被调用，
     * 取消后 SDK 那条流会在下一次读取时被打断，回调不再触发。</p>
     */
    public static final class Request implements ChatHandle {

        private volatile long id = -1L;
        private volatile boolean cancelled;
        private volatile boolean done;

        private Request() {
        }

        /** 引擎还没起来时先把请求号挂上，取消就能立刻生效。 */
        private void bind(long id) {
            this.id = id;
            if (cancelled) {
                YumoAiClient.cancel(id);
            }
        }

        private void markDone() {
            this.done = true;
        }

        @Override
        public void cancel() {
            cancelled = true;
            long i = id;
            if (i > 0) {
                YumoAiClient.cancel(i);
            }
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isDone() {
            return done;
        }
    }
}
