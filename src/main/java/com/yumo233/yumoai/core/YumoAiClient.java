package com.yumo233.yumoai.core;

import java.util.List;
import java.util.function.Consumer;

import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.yumo233.yumoai.ChatHandle;
import com.yumo233.yumoai.PhotoAim;
import com.yumo233.yumoai.PhotoAttachment;
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;

import net.minecraft.client.Minecraft;

/**
 * 走官方 anthropic-java SDK 调本地 llama-server 的 Anthropic 兼容端点。
 *
 * <p>SDK 没有 temperature / topP / topK 的强类型方法，一律走
 * {@code putAdditionalBodyProperty}；流式取 {@code delta().isText()} 和
 * {@code delta().isInputJson()}（工具调用的参数增量），thinking / 引用等 delta 忽略。</p>
 *
 * <p>所有回调都切到客户端线程再交给 UI。</p>
 *
 * <p>本类是委托壳：公开常量、{@link Listener}、{@link Request} 留在这里，实现按职责拆到同包的
 * {@link AnthropicTransport}（客户端生命周期）、{@link NodeRouting}（选节点 / 数 token）、
 * {@link PromptComposer}（提示词组装）、{@link PhotoTurnBuilder}（拍照轮次构造）、
 * {@link ConversationRunner}（会话编排）、{@link RequestAssembler}（请求装配）、
 * {@link StreamPump}（流读取与卡死检测）。</p>
 */
public final class YumoAiClient {

    /** 一次回复最多输出多少 token，撞满就当作被截断。工具调用的 JSON 也要吃这个额度，512 太紧。 */
    public static final int MAX_TOKENS = 1024;

    /** 文本上下文预算。视觉引擎另为图片预留空间。 */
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
     * 只要还在出字就不能被总期限掐断，真正的判死交给 {@link StreamPump#firstByteWatch} 的
     * 空闲探活。以前这里是 30 秒，一次预填 2–3k 上下文的正常请求会被它拦腰砍掉。</p>
     */
    static final int LOCAL_STREAM_FALLBACK_SECONDS = 30 * 60;

    /**
     * 单测钩子：拍照「发送」时把这轮要发的东西交给它，不碰引擎。
     *
     * <p>正式运行永远是 {@code null}，走真正的 {@link ConversationRunner#submit}。留着是因为降级路径必须
     * 证明「请求照发、只是不带图」，而单测里起不了引擎。</p>
     */
    static volatile Consumer<PromptComposer.UserTurn> PHOTO_TURN_SINK;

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

    /** 当前有效的请求号，换请求时把它顶掉即视为取消（包可见：单测直接模拟「这一轮已在跑」）。 */
    static volatile long activeId = -1L;

    private YumoAiClient() {
    }

    // ------------------------------------------------------------------ 客户端

    /** 配置变了（换端口 / 换节点）要把缓存的客户端丢掉。 */
    public static void invalidateClient() {
        AnthropicTransport.invalidateClient();
    }

    static int timeoutSeconds(NodeStatus node) {
        return AnthropicTransport.timeoutSeconds(node);
    }

    // ------------------------------------------------------------------ 选节点

    /** 从本机引擎状态和客户端节点表里选一个能跑的算力；{@link NodeStatus#NONE} 表示没有。 */
    public static NodeStatus resolveNode() {
        return NodeRouting.resolveNode();
    }

    /**
     * 服务端数 token；引擎不支持时抛异常，由调用方退回字符估算。
     *
     * <p>必须带上节点：借来的算力在别人的机器上，问本机是问不到的。</p>
     */
    public static long countTokens(NodeStatus node, List<MessageParam> messages) throws Exception {
        return NodeRouting.countTokens(node, messages);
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
        return ConversationRunner.converse(text, listener);
    }

    /** 根据实际结果生成简报，既不发送给其他节点，也不追加模型的提示词到聊天记录。 */
    public static Request narrateLocal(String instruction, String facts, Listener listener) {
        return ConversationRunner.narrate(instruction, facts, listener);
    }

    /** 只读看图。由调用方负责话题和历史，图片不交给工具模型或后备节点。 */
    public static Request narrateLocal(String instruction, String facts, java.util.List<PhotoAttachment> photos,
                                       Listener listener) {
        return ConversationRunner.narrate(instruction, facts, java.util.List.copyOf(photos), listener);
    }

    /**
     * 让 AI 在<b>现有计划</b>上改一版。
     *
     * @param text     玩家要求怎么改（就是他打在输入框里的话）
     * @param planJson 当前计划原文（{@code ApiPlan#toJson()}，已清洗过人话）
     * @param listener 回调
     */
    public static Request revisePlan(String text, String planJson, Listener listener) {
        return ConversationRunner.revisePlan(text, planJson, listener);
    }

    /** 改计划时的附加系统段落：计划原文 + 一通要求。 */
    static String revisionExtra(String planJson) {
        return PromptComposer.revisionExtra(planJson);
    }

    /** 拼系统提示：基础提示在前，附加段落空就原样返回基础提示。 */
    static String composeSystemPrompt(String base, String extra) {
        return PromptComposer.composeSystemPrompt(base, extra);
    }

    /** 包可见：给单测按这一轮算出实际要发的系统提示（含上下文来源）。 */
    static String systemPromptOf(PromptComposer.UserTurn turn) {
        return PromptComposer.systemPromptOf(turn);
    }

    /** 发一张截图 + 一句话。 */
    public static Request sendPhoto(String text, byte[] png, String extraContext, Listener listener) {
        return PhotoTurnBuilder.sendPhoto(text, png, extraContext, listener);
    }

    /** 带图片落盘路径的入口：聊天栏和历史都按这个路径画照片。 */
    public static Request sendPhoto(String text, byte[] png, String extraContext, String imagePath, Listener listener) {
        return PhotoTurnBuilder.sendPhoto(text, png, extraContext, imagePath, listener);
    }

    /** 带落盘路径 + 取景坐标的入口：默认聊天面板的拍照按钮走这条。 */
    public static Request sendPhoto(String text, byte[] png, String extraContext, String imagePath,
                                    Listener listener, PhotoAim aim) {
        return PhotoTurnBuilder.sendPhoto(text, png, extraContext, imagePath, listener, aim);
    }

    /** 内部/单测入口：mmproj 由调用方给定，避免单测加载配置类。 */
    static Request sendPhoto(String text, byte[] png, String extraContext, Listener listener, String configuredMmproj) {
        return PhotoTurnBuilder.sendPhoto(text, png, extraContext, listener, configuredMmproj);
    }

    /** 内部/单测入口：mmproj 与图片落盘路径都由调用方给定。 */
    static Request sendPhoto(String text, byte[] png, String extraContext, Listener listener,
                             String configuredMmproj, String imagePath) {
        return PhotoTurnBuilder.sendPhoto(text, png, extraContext, listener, configuredMmproj, imagePath);
    }

    /** 最内层入口：取景坐标也一起带上（拍照流程用）。 */
    static Request sendPhoto(String text, byte[] png, String extraContext, Listener listener,
                             String configuredMmproj, String imagePath, PhotoAim aim) {
        return PhotoTurnBuilder.sendPhoto(text, png, extraContext, listener, configuredMmproj, imagePath, aim);
    }

    /** 把已保存的截图按顺序装在同一个用户回合里。 */
    public static Request sendPhotos(String text, List<PhotoAttachment> photos, String extraContext,
                                     Listener listener, Consumer<List<String>> onStarted) {
        return PhotoTurnBuilder.sendPhotos(text, photos, extraContext, listener, onStarted, NodeRouting::resolveNode);
    }

    /** 截图这一轮在历史 / 聊天栏里留的文字。 */
    static String photoHistoryText(String userText, String imagePath) {
        return PhotoTurnBuilder.photoHistoryText(userText, imagePath);
    }

    /** 这一轮会不会降级：能看图返回 {@code null}，看不了返回一句降级说明。 */
    public static String photoGuardMessage() {
        return PhotoTurnBuilder.photoGuardMessage();
    }

    /** 内部/单测入口：按给定的 mmproj 配置判断；{@code YumoAi} 门面也走这条。 */
    public static String photoGuardMessage(String mmproj) {
        return PhotoTurnBuilder.photoGuardMessage(mmproj);
    }

    /** 降级时那句话的开头；文案和断言都认这一句。 */
    public static final String DEGRADED_PHOTO_PREFIX = "玩家拍了一张截图，但当前模型看不了图。";

    /** 看不了图时发出去的纯文本 user 消息。 */
    static MessageParam buildTextOnlyPhotoMessage(String text, String extraContext) {
        return PhotoTurnBuilder.buildTextOnlyPhotoMessage(text, extraContext);
    }

    /** 组一条「截图 + 说话」的 user 消息：image 块 + text 块。 */
    static MessageParam buildPhotoMessage(String text, byte[] png, String extraContext) {
        return PhotoTurnBuilder.buildPhotoMessage(text, png, extraContext);
    }

    // ------------------------------------------------------------------ 会话

    /** 借不到算力时的统一文案。 */
    public static final String NO_CAPACITY = "暂无可用算力：本机引擎起不来，服务器里也没有模型一致的节点在共享。";
    /** 换节点也换不到时的统一文案。 */
    public static final String NO_CAPACITY_FAILOVER =
            "暂无可用算力：借你的节点已下线，也没有别的模型一致的节点能换。";
    /** 排队超时的统一文案。 */
    public static final String NODE_TIMEOUT = "节点排队超时，换一个节点或稍后再试";

    /** 跑一次；返回 {@code null} 表示这轮已经结束（含取消）。 */
    static ConversationRunner.Dead attempt(long id, PromptComposer.UserTurn turn, NodeStatus node,
                                           Listener listener) {
        return ConversationRunner.attempt(id, turn, node, listener);
    }

    // ------------------------------------------------------------------ 请求装配

    /**
     * 组一条请求体。没注册工具时<b>不加</b> {@code tools} 字段，行为和以前完全一致。
     *
     * <p>包可见，单测直接拿它检查请求体里有没有 {@code tools}，不联网。</p>
     */
    static MessageCreateParams buildRequest(String modelAlias, String systemPrompt,
            List<MessageParam> messages, List<ApiTool> tools) {
        return RequestAssembler.buildRequest(modelAlias, systemPrompt, messages, tools);
    }

    // ------------------------------------------------------------------ 取消判定与线程切换

    static boolean isCancelled(long id) {
        return id != activeId;
    }

    static void postDelta(Runnable r) {
        onClient(r);
    }

    static void onClient(Runnable r) {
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

        Request() {
        }

        /** 引擎还没起来时先把请求号挂上，取消就能立刻生效。 */
        void bind(long id) {
            this.id = id;
            if (cancelled) {
                YumoAiClient.cancel(id);
            }
        }

        void markDone() {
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
