package com.yumo233.yumoai.core;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.Base64ImageSource;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageCountTokensParams;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.RawContentBlockDelta;
import com.anthropic.models.messages.RawContentBlockDeltaEvent;
import com.anthropic.models.messages.RawContentBlockStartEvent;
import com.anthropic.models.messages.RawMessageDeltaEvent;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUnion;
import com.anthropic.models.messages.ToolUseBlock;
import com.anthropic.models.messages.ToolUseBlockParam;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.ChatHandle;
import com.yumo233.yumoai.ChatTurn;
import com.yumo233.yumoai.PhotoAim;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.client.ClientNodeTable;
import com.yumo233.yumoai.client.NodeSelector;
import com.yumo233.yumoai.client.NodeStatus;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.tool.AiTool;

import net.minecraft.client.Minecraft;

/**
 * 走官方 anthropic-java SDK 调本地 llama-server 的 Anthropic 兼容端点。
 *
 * <p>SDK 没有 temperature / topP / topK 的强类型方法，一律走
 * {@code putAdditionalBodyProperty}；流式取 {@code delta().isText()} 和
 * {@code delta().isInputJson()}（工具调用的参数增量），thinking / 引用等 delta 忽略。</p>
 *
 * <p>所有回调都切到客户端线程再交给 UI。</p>
 */
public final class YumoAiClient {

    /** 一次回复最多输出多少 token，撞满就当作被截断。工具调用的 JSON 也要吃这个额度，512 太紧。 */
    public static final int MAX_TOKENS = 1024;

    /** 上下文窗口，与引擎 -c 保持一致。 */
    public static final int CONTEXT_SIZE = 8192;

    /** 历史最多占用的 token 数：上下文窗口的 85%。 */
    public static final long HISTORY_BUDGET = Math.round(CONTEXT_SIZE * 0.85d);

    /** 单测用：没有 Minecraft 实例时同步执行回调。正式运行保持 false。 */
    static volatile boolean INLINE_CALLBACKS = false;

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

    /**
     * 本机流式调用的兜底总期限：30 分钟。
     *
     * <p>它只防「线程永远不回来」，<b>不是</b>判死依据：本机慢（预填几分钟、吐字慢）时
     * 只要还在出字就不能被总期限掐断，真正的判死交给 {@link #firstByteWatch} 的
     * 空闲探活。以前这里是 30 秒，一次预填 2–3k 上下文的正常请求会被它拦腰砍掉。</p>
     */
    static final int LOCAL_STREAM_FALLBACK_SECONDS = 30 * 60;

    /**
     * 单测钩子：拍照「发送」时把这轮要发的东西交给它，不碰引擎。
     *
     * <p>正式运行永远是 {@code null}，走真正的 {@link #submit}。留着是因为降级路径必须
     * 证明「请求照发、只是不带图」，而单测里起不了引擎。</p>
     */
    static volatile Consumer<UserTurn> PHOTO_TURN_SINK;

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

        /**
         * 模型要调一个工具。默认什么都不做。
         *
         * @param name      工具名
         * @param inputJson 模型给的参数（JSON 原文）
         */
        default void onToolCall(String name, String inputJson) {
        }

        /**
         * 一个工具跑完了。默认什么都不做。
         *
         * @param name   工具名
         * @param ok     成功还是失败
         * @param detail 成功时是结果文本（可能截短），失败时是人话原因
         */
        default void onToolDone(String name, boolean ok, String detail) {
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Object CLIENT_LOCK = new Object();
    private static volatile AnthropicClient client;
    private static volatile String clientKey;
    private static volatile String clientBase;

    private static final AtomicLong SEQ = new AtomicLong();
    /** 当前有效的请求号，换请求时把它顶掉即视为取消（包可见：单测直接模拟「这一轮已在跑」）。 */
    static volatile long activeId = -1L;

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
        String userText = text == null ? "" : text.trim();
        if (userText.isEmpty()) {
            Request req = new Request();
            req.markDone();
            onClient(() -> listener.onError("消息是空的，先写点什么吧。"));
            return req;
        }
        return submit(new UserTurn(userText, ChatTurn.chat(userText), null, null, null), listener);
    }

    /**
     * 让 AI 在<b>现有计划</b>上改一版。
     *
     * <p>和 {@link #converse} 的区别只有一个：把当前计划原文塞进系统提示的附加段落，
     * 并要求模型用 {@code submit_plan} 交回完整的新计划。历史里只留玩家那句原话。</p>
     *
     * @param text     玩家要求怎么改（就是他打在输入框里的话）
     * @param planJson 当前计划原文（{@code AiPlan#toJson()}，已清洗过人话）
     * @param listener 回调
     */
    public static Request revisePlan(String text, String planJson, Listener listener) {
        String userText = text == null ? "" : text.trim();
        if (userText.isEmpty()) {
            Request req = new Request();
            req.markDone();
            onClient(() -> listener.onError("要先说一句想怎么改，比如「别打仗，先攒粮」。"));
            return req;
        }
        return submit(new UserTurn(userText, ChatTurn.chat(userText), null, revisionExtra(planJson), null), listener);
    }

    /**
     * 改计划时的附加系统段落：计划原文 + 一通要求。
     *
     * <p>单独拎出来是为了能单测「计划原文只在这里、不在消息里」这条。</p>
     */
    static String revisionExtra(String planJson) {
        String plan = planJson == null || planJson.isBlank()
                ? "（没有带计划原文，按玩家的要求重新出一份）"
                : planJson;
        return "## 正在改的计划（不是新对话，是改这一份）\n" + plan
                + "\n\n玩家对这份计划的修改要求写在用户消息里。"
                + "请按玩家的要求改，然后用 submit_plan 提交**完整的新计划**："
                + "summary 一句话说清干什么，steps 全部重写（别只说改了哪步），"
                + "照旧用玩家能看懂的人话，不要出现任何工具名、参数名、字段名。";
    }

    /** 系统提示 = 基础提示（+ 世界状态等）+ 本次请求的附加段落。 */
    private static String systemPrompt(UserTurn turn) {
        return composeSystemPrompt(YumoAiSession.resolveSystemPrompt(turn.chatTurn()), turn.extraSystem());
    }

    /**
     * 拼系统提示：基础提示在前，附加段落空就原样返回基础提示。
     *
     * <p>包可见，方便单测钉死「附加段落只进请求体」。</p>
     */
    static String composeSystemPrompt(String base, String extra) {
        if (extra == null || extra.isBlank()) {
            return base;
        }
        return base + "\n\n" + extra;
    }

    /** 包可见：给单测按这一轮算出实际要发的系统提示（含上下文来源）。 */
    static String systemPromptOf(UserTurn turn) {
        return systemPrompt(turn);
    }

    /**
     * 一轮要发给引擎的东西：历史里写什么、系统提示词按哪一轮算、是不是带图的 user 消息、
     * 以及只在本次请求里追加到系统提示后面的额外段落（例如玩家要改的那份计划原文）。
     *
     * <p>{@code extraSystem} 只进请求体，不进历史、不进聊天区 —— 注入的计划原文
     * 玩家不该在消息里看到（他看的是卡片和详情面板）。</p>
     *
     * <p>包可见，方便单测直接驱动 {@link #attempt}（main 侧把这条 record 从 private 提了上来）。</p>
     *
     * @param historyText 落进历史 / 聊天栏的文字
     * @param chatTurn    这一轮的类型（普通对话 / 拍照轮）和玩家说的话，上下文来源按它计算
     * @param photoMessage 带图的 user 消息；{@code null} = 纯文字
     * @param extraSystem 只进请求体的系统提示附加段
     * @param imagePath   截图落盘的相对路径，历史里按它画照片
     */
    record UserTurn(String historyText, ChatTurn chatTurn, MessageParam photoMessage, String extraSystem,
                    String imagePath) {
    }

    /**
     * 发一张截图 + 一句话。
     *
     * @param text         玩家说的话，可以为空
     * @param png          PNG 原始字节（{@code YumoAi.captureScreenshotPng()} 的返回值）
     * @param extraContext 玩法模组塞的世界信息，可以为空
     * @param listener     回调
     */
    public static Request sendPhoto(String text, byte[] png, String extraContext, Listener listener) {
        return sendPhoto(text, png, extraContext, listener, YumoAiConfig.engineMmproj(), "", PhotoAim.none());
    }

    /**
     * 带图片落盘路径的入口：聊天栏和历史都按这个路径画照片。
     */
    public static Request sendPhoto(String text, byte[] png, String extraContext, String imagePath, Listener listener) {
        return sendPhoto(text, png, extraContext, listener, YumoAiConfig.engineMmproj(),
                imagePath == null ? "" : imagePath, PhotoAim.none());
    }

    /** 带落盘路径 + 取景坐标的入口：默认聊天面板的拍照按钮走这条。 */
    public static Request sendPhoto(String text, byte[] png, String extraContext, String imagePath,
                                    Listener listener, PhotoAim aim) {
        return sendPhoto(text, png, extraContext, listener, YumoAiConfig.engineMmproj(),
                imagePath == null ? "" : imagePath, aim == null ? PhotoAim.none() : aim);
    }

    /** 内部/单测入口：mmproj 由调用方给定，避免单测加载配置类。 */
    static Request sendPhoto(String text, byte[] png, String extraContext, Listener listener, String configuredMmproj) {
        return sendPhoto(text, png, extraContext, listener, configuredMmproj, "", PhotoAim.none());
    }

    /** 内部/单测入口：mmproj 与图片落盘路径都由调用方给定。 */
    static Request sendPhoto(String text, byte[] png, String extraContext, Listener listener,
                             String configuredMmproj, String imagePath) {
        return sendPhoto(text, png, extraContext, listener, configuredMmproj, imagePath, PhotoAim.none());
    }

    /**
     * 最内层入口：取景坐标也一起带上（拍照流程用）。
     *
     * <p>模型看不了图时<b>不再拦截</b>：截图照旧落盘、聊天栏照旧显示照片气泡（这两步在
     * {@code YumoAi} 里），这里改成发一条纯文本请求，把「拍了一张截图但是看不了」和玩家的原话
     * 一起说清楚，而不是让玩家白拍一张。</p>
     */
    static Request sendPhoto(String text, byte[] png, String extraContext, Listener listener,
                             String configuredMmproj, String imagePath, PhotoAim aim) {
        Request req = new Request();
        if (png == null || png.length == 0) {
            req.markDone();
            onClient(() -> listener.onError("截图没拍到，再试一次。"));
            return req;
        }
        String userText = text == null ? "" : text.trim();
        String path = imagePath == null ? "" : imagePath;
        MessageParam message;
        if (photoGuardMessage(configuredMmproj) != null) {
            // 降级：请求照发，只是消息体里不带 image 块。
            message = buildTextOnlyPhotoMessage(userText, extraContext);
        } else {
            try {
                message = buildPhotoMessage(userText, png, extraContext);
            } catch (RuntimeException e) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] 组装截图消息失败", e);
                req.markDone();
                onClient(() -> listener.onError("截图处理失败，再试一次。"));
                return req;
            }
        }
        // 历史里留什么：有图就走 Entry.modelText() 补占位（界面上只显示图）；
        // 没图（落盘失败）时退回那句「发了一张截图」，至少留个文字气泡。
        String historyText = photoHistoryText(userText, path);
        UserTurn turn = new UserTurn(historyText, ChatTurn.photo(aim, userText), message, null, path);
        Consumer<UserTurn> sink = PHOTO_TURN_SINK;
        if (sink != null) {
            // 单测钩子：只把这轮要发的东西交出去，不碰引擎。
            sink.accept(turn);
            req.markDone();
            return req;
        }
        return submit(turn, listener);
    }

    /**
     * 截图这一轮在历史 / 聊天栏里留的文字。
     *
     * <p>只由玩家自己说的话决定：{@code extraContext} 是发给模型的世界信息，
     * 绝不参与这里，否则聊天栏又会冒出「第几天 · 坐标」那些后台注入（G-AICORE-46）。
     * 有图时纯图条目返回空串（界面只画照片），没图才退回占位。</p>
     */
    static String photoHistoryText(String userText, String imagePath) {
        String text = userText == null ? "" : userText.trim();
        if (!text.isEmpty()) {
            return text;
        }
        return imagePath != null && !imagePath.isBlank() ? "" : YumoAiHistory.PHOTO_PLACEHOLDER;
    }

    /**
     * 这一轮会不会降级：能看图返回 {@code null}，看不了返回一句降级说明。
     *
     * <p><b>这不是拦截</b>：返回非 {@code null} 时请求照发，只是不带图（见
     * {@link #sendPhoto(String, byte[], String, Listener, String, String, PhotoAim)}）。
     * 判定源是引擎自己报的 {@link VisionCapability#state()}；{@code mmproj} 为空时连查都不用查，
     * 直接按看不了处理。</p>
     */
    public static String photoGuardMessage() {
        return photoGuardMessage(YumoAiConfig.engineMmproj());
    }

    /** 内部/单测入口：按给定的 mmproj 配置判断；{@code YumoAi} 门面也走这条。 */
    public static String photoGuardMessage(String mmproj) {
        if (mmproj == null || mmproj.isBlank()) {
            return VisionCapability.DEGRADED_NOTICE;
        }
        return VisionCapability.guardMessage();
    }

    /** 降级时那句话的开头；文案和断言都认这一句。 */
    public static final String DEGRADED_PHOTO_PREFIX = "玩家拍了一张截图，但当前模型看不了图。";

    /**
     * 看不了图时发出去的纯文本 user 消息：说清「拍了但看不了」+ 玩家原话 + 本轮上下文。
     *
     * <p>不带 image 块 —— 模型看不见，塞进去只会换来一个 500 或者一段瞎编。</p>
     */
    static MessageParam buildTextOnlyPhotoMessage(String text, String extraContext) {
        String said = text == null ? "" : text.trim();
        StringBuilder body = new StringBuilder(DEGRADED_PHOTO_PREFIX);
        body.append("玩家写的话：").append(said.isEmpty() ? "（没写别的）" : said);
        if (extraContext != null && !extraContext.isBlank()) {
            body.append('\n').append(extraContext.trim());
        }
        return MessageParam.ofUser(body.toString());
    }

    /**
     * 组一条「截图 + 说话」的 user 消息：image 块 + text 块。
     *
     * <p>text 块是「玩家说的话 + 换行 + 玩法模组给的世界信息」，都空时给一句默认的看看图。</p>
     */
    static MessageParam buildPhotoMessage(String text, byte[] png, String extraContext) {
        String base64 = Base64.getEncoder().encodeToString(png);
        Base64ImageSource source = Base64ImageSource.builder()
                .data(base64)
                .mediaType(Base64ImageSource.MediaType.IMAGE_PNG)
                .build();
        String body = text == null ? "" : text.trim();
        if (extraContext != null && !extraContext.isBlank()) {
            body = body.isEmpty() ? extraContext.trim() : body + "\n" + extraContext.trim();
        }
        if (body.isEmpty()) {
            body = "看看这张截图，说说看到了什么。";
        }
        List<ContentBlockParam> blocks = new ArrayList<>(2);
        blocks.add(ContentBlockParam.ofImage(source));
        blocks.add(ContentBlockParam.ofText(TextBlockParam.of(body)));
        return MessageParam.ofUserOfContentBlockParams(blocks);
    }

    /** 公共入口：空消息 / 缺 mmproj 等检查都过了之后，走这里决定用本机还是借节点。 */
    private static Request submit(UserTurn turn, Listener listener) {
        Request req = new Request();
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
            activeId = id;
            req.bind(id);
            Listener inner = wrap(req, id, turn, generation, listener);
            NodeStatus node = resolveNode();
            // 注意：ready 回调跑在客户端线程上，这里绝不能做网络请求 / 数 token，
            // 全部丢进后台线程（早先版本在这里 trim 历史，会卡住客户端线程）。
            Thread t = new Thread(() -> run(id, turn, node, inner), "yumoai-ai-chat");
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
                Listener inner = wrap(req, id, turn, generation, listener);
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

    /** 完全不碰本机引擎，直接用借到的节点开跑。 */
    private static void startBorrowed(Request req, long id, UserTurn turn, long generation, Listener listener) {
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
        Listener inner = wrap(req, id, turn, generation, listener);
        Thread t = new Thread(() -> run(id, turn, node, inner), "yumoai-ai-chat");
        t.setDaemon(true);
        t.start();
    }

    /** 包一层：处理取消 / 代数变化 / 成功才写历史。 */
    private static Listener wrap(Request req, long id, UserTurn turn, long generation, Listener listener) {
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
                // 观测用：这轮回复真的落进历史时才记一条，日志里能直接看出「有没有非空回复」。
                YumoAiMod.LOGGER.info("[yumoai-ai] 本轮回复 {} 字（截断={}）", full.length(), truncated);
                YumoAiSession.history().addUser(turn.historyText(), turn.imagePath());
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
    private static void run(long id, UserTurn turn, NodeStatus node, Listener listener) {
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
            if (isCancelled(id)) {
                return;
            }
            // 首字看门狗是靠 interrupt 打断读流的；中断位不清掉，下面的探活会被
            // HttpClient.send 立即打断，所有候选都拿 -1，活着的节点也会被误判成下线。
            Thread.interrupted();
            if (current.source() == NodeStatus.Source.LOCAL) {
                // 本机判死（看门狗探活不通 / 读响应头超时）：不换节点、不改文案，
                // 直接把原因交回界面，等玩家重开引擎。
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
    static Dead attempt(long id, UserTurn turn, NodeStatus node, Listener listener) {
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
            history.addUser(turn.historyText(), turn.imagePath());
            // 数 token 要走当前节点（借来的算力在别人机器上），失败自动退回字符估算。
            history.trim(msgs -> countTokens(node, msgs), HISTORY_BUDGET);

            List<MessageParam> messages = history.toParams();
            if (messages.isEmpty()) {
                stopWatcher(queueWatch);
                onClient(() -> listener.onError("还没有可以发送的内容。"));
                return null;
            }
            if (turn.photoMessage() != null) {
                // 最后一条是这一轮的 user：换成带图的消息；历史里仍然只留文字。
                messages.set(messages.size() - 1, turn.photoMessage());
            }

            // 这一轮要发的工具表（没有工具就是空表，请求里不带 tools 字段）。
            List<AiTool> tools = YumoAiTools.snapshot();
            List<MessageParam> working = new ArrayList<>(messages);
            // 历史部分的结束位置（不含工具往返块）；工具往返只往后追加，裁剪只碰前面。
            int historyEnd = working.size();

            StringBuilder acc = new StringBuilder();
            // lambda / 循环里要用，所以放进数组（不能是可变局部变量）。
            boolean[] truncated = { false };
            int toolRounds = 0;

            while (true) {
                if (isCancelled(id)) {
                    return null;
                }
                // 工具往返会让请求体长大：超预算时成对丢最老的文字历史，绝不丢半截工具块。
                historyEnd = trimHistoryPrefix(working, historyEnd);

                MessageCreateParams params = buildRequest(
                        YumoAiRuntime.modelAlias(), systemPrompt(turn), working, tools);

                RoundResult round = streamRound(id, node, params, listener, acc, truncated, queueWatch);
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
                    onClient(() -> listener.onError("AI 一直在调工具，先停下来了"));
                    return null;
                }
                toolRounds++;

                List<ContentBlockParam> results = new ArrayList<>(round.calls().size());
                boolean planSubmitted = false;
                for (ToolCall call : round.calls()) {
                    if (isCancelled(id)) {
                        return null;
                    }
                    String name = call.name();
                    onClient(() -> listener.onToolCall(name, call.inputJson()));

                    YumoAiTools.Outcome outcome;
                    if (YumoAiTools.PLAN_TOOL_NAME.equals(name) && YumoAiTools.planEnabled()) {
                        // 计划交出去这一轮就算完事，不再往下调别的工具。
                        outcome = YumoAiTools.submitPlan(call.inputJson());
                        planSubmitted = true;
                    } else {
                        AiTool tool = YumoAiTools.find(name);
                        if (tool == null) {
                            // 未知工具不报错退出：回一条 tool_result，让模型自己纠正。
                            outcome = new YumoAiTools.Outcome(false, "没有这个工具：" + name);
                        } else {
                            outcome = YumoAiTools.execute(tool, call.inputJson(), YumoAiTools.TOOL_TIMEOUT_MS);
                        }
                    }

                    YumoAiTools.Outcome out = outcome;
                    onClient(() -> listener.onToolDone(name, out.ok, shorten(out.text)));
                    results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                            .toolUseId(call.id())
                            .content(capResult(out.text))
                            .isError(!out.ok)
                            .build()));
                    if (planSubmitted) {
                        break;
                    }
                }

                // 助手的 tool_use 块和工具结果必须成对进请求体，engine 不接受孤儿块。
                working.add(MessageParam.ofAssistantOfContentBlockParams(round.assistantBlocks()));
                working.add(MessageParam.ofUserOfContentBlockParams(results));
                if (planSubmitted) {
                    finish(acc, truncated[0], listener);
                    return null;
                }
            }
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
            if (killed != null) {
                // 本机也要走判死：看门狗已经关流 + interrupt，别把它降级成「AI 出了点问题」。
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

    // ------------------------------------------------------------------ 请求体与工具轮次

    /**
     * 组一条请求体。没注册工具时<b>不加</b> {@code tools} 字段，行为和以前完全一致。
     *
     * <p>包可见，单测直接拿它检查请求体里有没有 {@code tools}，不联网。</p>
     */
    static MessageCreateParams buildRequest(String modelAlias, String systemPrompt,
            List<MessageParam> messages, List<AiTool> tools) {
        MessageCreateParams.Builder builder = MessageCreateParams.builder()
                .model(modelAlias)
                .maxTokens(MAX_TOKENS)
                .system(systemPrompt)
                .messages(messages)
                .putAdditionalBodyProperty("extra_params", JsonValue.from(extraParams()))
                .putAdditionalBodyProperty("temperature", JsonValue.from(0.7d))
                .putAdditionalBodyProperty("top_p", JsonValue.from(0.8d))
                .putAdditionalBodyProperty("top_k", JsonValue.from(20));
        if (tools != null) {
            for (AiTool tool : tools) {
                if (tool != null) {
                    builder.addTool(ToolUnion.ofTool(toSdkTool(tool)));
                }
            }
        }
        return builder.build();
    }

    /** 把玩法模组的 JSON Schema 原文转成 SDK 的工具描述。 */
    private static Tool toSdkTool(AiTool tool) {
        String name = tool.name() == null ? "" : tool.name().trim();
        String description = tool.description() == null ? "" : tool.description();
        Tool.InputSchema.Builder schema = Tool.InputSchema.builder().type(JsonValue.from("object"));
        try {
            String raw = tool.inputSchemaJson();
            JsonNode root = JSON.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            if (root != null && root.isObject()) {
                JsonNode type = root.get("type");
                if (type != null && type.isTextual() && !type.asText().isBlank()) {
                    schema.type(JsonValue.from(type.asText()));
                }
                JsonNode properties = root.get("properties");
                if (properties != null && properties.isObject()) {
                    Map<String, JsonValue> map = new LinkedHashMap<>();
                    properties.fields().forEachRemaining(e ->
                            map.put(e.getKey(), JsonValue.fromJsonNode(e.getValue())));
                    schema.properties(Tool.InputSchema.Properties.builder()
                            .additionalProperties(map).build());
                }
                JsonNode required = root.get("required");
                if (required != null && required.isArray()) {
                    List<String> names = new ArrayList<>();
                    required.forEach(n -> {
                        if (n != null && n.isTextual()) {
                            names.add(n.asText());
                        }
                    });
                    if (!names.isEmpty()) {
                        schema.required(names);
                    }
                }
                // 其他关键字（additionalProperties / minItems / title…）原样带上，别丢模型给的约束。
                root.fields().forEachRemaining(e -> {
                    String key = e.getKey();
                    if ("type".equals(key) || "properties".equals(key) || "required".equals(key)) {
                        return;
                    }
                    schema.putAdditionalProperty(key, JsonValue.fromJsonNode(e.getValue()));
                });
            }
        } catch (Exception e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 工具 {} 的 inputSchema 不是合法 JSON，按空对象发：{}",
                    name, e.toString());
        }
        return Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(schema.build())
                .build();
    }

    /** 一次工具调用：模型给的 id / 名字 / 参数 JSON。 */
    private record ToolCall(String id, String name, String inputJson) {
    }

    /** 一轮流式的结果：要么判死，要么拿到工具调用列表和要回给模型的助手内容块。 */
    private record RoundResult(Dead dead, List<ToolCall> calls, List<ContentBlockParam> assistantBlocks) {
        static RoundResult dead(String reason) {
            return new RoundResult(new Dead(reason), List.of(), List.of());
        }
    }

    /** 流式读一轮，文本照常 onDelta；工具调用把 input_json_delta 拼成完整 JSON。 */
    private static RoundResult streamRound(long id, NodeStatus node, MessageCreateParams params,
            Listener listener, StringBuilder acc, boolean[] truncated,
            java.util.concurrent.ScheduledExecutorService queueWatch) {
        Map<Long, BlockBuilder> blocks = new LinkedHashMap<>();
        java.util.concurrent.atomic.AtomicReference<StreamResponse<RawMessageStreamEvent>> streamRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        // 首字看门狗：NODE_DEAD_MS 内一个事件都没回来、且探活也不通，就判节点死了（本机同样适用）。
        // 读流仍然是本线程在跑（不另起线程读流），看门狗只负责 close + interrupt。
        // 开流本身走 openStream：那一步卡在读响应头上，本线程只等到 NODE_STALL_MS 为止。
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
                    return RoundResult.dead(killed);
                }
                // 每个 SSE 事件（含心跳）都续时：只要还在出字，看门狗就不判死。
                FIRST_BYTE_AT.set(System.nanoTime());

                if (event.isContentBlockStart()) {
                    RawContentBlockStartEvent start = event.asContentBlockStart();
                    long index = start.index();
                    RawContentBlockStartEvent.ContentBlock content = start.contentBlock();
                    if (content.isToolUse()) {
                        ToolUseBlock use = content.asToolUse();
                        BlockBuilder block = new BlockBuilder(true, use.id(), use.name());
                        block.initialInput = use._input();
                        blocks.put(index, block);
                    } else if (content.isText()) {
                        blocks.putIfAbsent(index, new BlockBuilder(false, null, null));
                    }
                } else if (event.isContentBlockDelta()) {
                    RawContentBlockDeltaEvent deltaEvent = event.asContentBlockDelta();
                    RawContentBlockDelta delta = deltaEvent.delta();
                    long index = deltaEvent.index();
                    if (delta.isText()) {
                        String chunk = delta.asText().text();
                        if (chunk != null && !chunk.isEmpty()) {
                            acc.append(chunk);
                            blockAt(blocks, index).text.append(chunk);
                            stopWatcher(queueWatch);
                            String snapshot = acc.toString();
                            postDelta(() -> listener.onDelta(snapshot));
                        }
                    } else if (delta.isInputJson()) {
                        String part = delta.asInputJson().partialJson();
                        if (part != null && !part.isEmpty()) {
                            blockAt(blocks, index).input.append(part);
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
        } catch (NodeStalled e) {
            // 响应头没在 NODE_STALL_MS 内拿到（或看门狗已经判死）：这个节点就是死了，换。
            return RoundResult.dead(e.getMessage());
        } finally {
            stopWatcher(queueWatch);
            purgeWatchers(id);
        }

        // 看门狗判死会 close 流：有的实现让迭代「正常收尾」而不是抛异常，这里补一刀，
        // 免得「节点进程无响应」被吞成一条空回复。
        String killedAfter = FIRST_BYTE_REASON.get();
        if (killedAfter != null) {
            return RoundResult.dead(killedAfter);
        }

        List<ToolCall> calls = new ArrayList<>();
        List<ContentBlockParam> assistant = new ArrayList<>();
        List<Map.Entry<Long, BlockBuilder>> ordered = new ArrayList<>(blocks.entrySet());
        ordered.sort(Map.Entry.comparingByKey());
        for (Map.Entry<Long, BlockBuilder> entry : ordered) {
            BlockBuilder block = entry.getValue();
            if (block.tool) {
                String inputJson = block.input.length() > 0 ? block.input.toString() : serializeInput(block.initialInput);
                calls.add(new ToolCall(block.toolId, block.toolName, inputJson));
                assistant.add(ContentBlockParam.ofToolUse(ToolUseBlockParam.builder()
                        .id(block.toolId == null ? "" : block.toolId)
                        .name(block.toolName == null ? "" : block.toolName)
                        .input(jsonValue(inputJson))
                        .build()));
            } else if (block.text.length() > 0) {
                assistant.add(ContentBlockParam.ofText(TextBlockParam.of(block.text.toString())));
            }
        }
        return new RoundResult(null, calls, assistant);
    }

    /** 流式里正在拼的一个内容块。 */
    private static final class BlockBuilder {
        final boolean tool;
        final String toolId;
        final String toolName;
        final StringBuilder text = new StringBuilder();
        final StringBuilder input = new StringBuilder();
        /** 工具块开始时模型带的初始 input；没有 input_json_delta 时兜底用。 */
        JsonValue initialInput;

        BlockBuilder(boolean tool, String toolId, String toolName) {
            this.tool = tool;
            this.toolId = toolId;
            this.toolName = toolName;
        }
    }

    private static BlockBuilder blockAt(Map<Long, BlockBuilder> blocks, long index) {
        return blocks.computeIfAbsent(index, k -> new BlockBuilder(false, null, null));
    }

    /** 把 JSON 字符串转成 SDK 的 JsonValue；解析不了就当空对象，不把坏数据发给引擎。 */
    private static JsonValue jsonValue(String json) {
        try {
            Object parsed = JSON.readValue(json == null || json.isBlank() ? "{}" : json, Object.class);
            return JsonValue.from(parsed);
        } catch (Exception e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 工具参数不是合法 JSON，按空对象发：{}", e.toString());
            return JsonValue.from(Map.of());
        }
    }

    /** 工具块开始时的初始 input 转成 JSON 文本。 */
    private static String serializeInput(JsonValue value) {
        if (value == null) {
            return "{}";
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    /** 工具结果太长就截断，免得一次往返把上下文吃光。 */
    private static String capResult(String text) {
        String s = text == null ? "" : text;
        if (s.length() <= 6000) {
            return s;
        }
        return s.substring(0, 6000) + "…（结果太长，截断了）";
    }

    /** 超预算时成对丢最老的文字历史；返回新的历史结束位置。绝不碰最后一条 user 和工具块。 */
    private static int trimHistoryPrefix(List<MessageParam> working, int historyEnd) {
        long budgetChars = Math.round(HISTORY_BUDGET * 1.6d);
        int end = historyEnd;
        while (end >= 3 && approxChars(working) > budgetChars) {
            working.remove(0);
            end--;
            if (!working.isEmpty() && !working.get(0).isUser()) {
                working.remove(0);
                end--;
            }
        }
        if (!working.isEmpty() && !working.get(0).isUser()) {
            // 理论上不会发生；真发生了也保证请求从 user 开始，别让引擎 400。
            working.remove(0);
        }
        return Math.max(0, end);
    }

    private static long approxChars(List<MessageParam> messages) {
        long chars = 0;
        for (MessageParam message : messages) {
            chars += String.valueOf(message).length();
        }
        return chars;
    }

    private static void finish(StringBuilder acc, boolean truncated, Listener listener) {
        String full = acc.toString();
        onClient(() -> listener.onDone(full, truncated));
    }

    // ------------------------------------------------------------------ 打开流

    /**
     * 读响应头超时（{@link #NODE_STALL_MS} 到点）或看门狗判死后抛这个，
     * 由 {@link #streamRound} 的 catch 转成 {@link RoundResult#dead(String)} 去换节点。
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
     * <p>被丢下的线程不会泄漏：SDK 自己的读超时（{@link #timeoutSeconds}，本机 30 分钟兜底 /
     * 远端 60 秒）到了它会结束；它要是晚一步才把流开出来，也由它自己就地关掉，绝不留一条
     * 没人消费的流。</p>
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
            // 开流本身失败了：把原因原样交回本线程，让 streamRound / attempt 按老规矩处理。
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
     * 首字看门狗（本机和借来的节点都盯）：{@link NodeSelector#NODE_DEAD_MS} 内一个 SSE 事件
     * 都没回来时，先探一次活——
     *
     * <ul>
     *   <li>探不通（进程没了）→ 判死，{@code stream.close()} + interrupt 读线程，立刻换节点；</li>
     *   <li>探得通（本机在预填 / 远端槽满排队）→ 不杀，继续等（远端仍受 60 秒排队上限约束）。</li>
     * </ul>
     *
     * <p>本机也必须盯：本机慢是常态（预填几分钟），判死依据只能是「没事件且进程真的没了」，
     * 不能是「总时长超了」。反过来，本机进程被挂起 / 退出时也该在几秒内报错，而不是干等
     * 30 分钟的兜底期限。读流始终在当前线程，这里只负责 close 和 interrupt；
     * 如果这会儿流还没开出来（{@link #openStream} 正卡在读响应头），interrupt 打在
     * {@code Future.get} 上，同样能立刻醒过来。</p>
     *
     * <p>每个 SSE 事件都会刷新 {@link #FIRST_BYTE_AT}（见 {@link #streamRound}），
     * 所以「连续吐字超过 60 秒」不会被误杀。</p>
     */
    private static java.util.concurrent.ScheduledExecutorService firstByteWatch(
            long id, NodeStatus node,
            java.util.concurrent.atomic.AtomicReference<StreamResponse<RawMessageStreamEvent>> streamRef) {
        // 每一轮都要清干净，否则上一轮留下的判死原因会误伤这一轮。
        FIRST_BYTE_REASON.set(null);
        FIRST_BYTE_AT.set(System.nanoTime());
        // 本机和借来的节点都盯；只有「没有节点」才不需要看门狗。
        if (node == null || node.source() == NodeStatus.Source.NONE) {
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


    /**
     * 超时档：本机只留 30 分钟的兜底（判死靠首字看门狗），远端按工单 60 秒（槽满排队的上限）。
     *
     * <p>这个值同时被 SDK 映射成 OkHttp 的 callTimeout / readTimeout，所以对本机来说
     * 它<b>不能</b>是「整轮请求的总期限」那样的量级——一次慢而正常的生成会被直接掐断。</p>
     */
    static int timeoutSeconds(NodeStatus node) {
        return node.source() == NodeStatus.Source.LOCAL
                ? LOCAL_STREAM_FALLBACK_SECONDS
                : (int) (NodeSelector.QUEUE_TIMEOUT_MS / 1000L);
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
        if (INLINE_CALLBACKS) {
            // 单测没有 Minecraft 实例：直接同步跑，生产环境永远是 false。
            r.run();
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
