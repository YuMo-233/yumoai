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

    /** llama-server 本地不校验这个 key，给个占位符即可。 */
    private static final String API_KEY = "local-key";

    /** 一次回复最多输出多少 token，撞满就当作被截断。 */
    public static final int MAX_TOKENS = 512;

    /** 上下文窗口，与引擎 -c 保持一致。 */
    public static final int CONTEXT_SIZE = 8192;

    /** 历史最多占用的 token 数：上下文窗口的 85%。 */
    public static final long HISTORY_BUDGET = Math.round(CONTEXT_SIZE * 0.85d);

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
    }

    private static final Object CLIENT_LOCK = new Object();
    private static volatile AnthropicClient client;
    private static volatile String clientBaseUrl;

    private static final AtomicLong SEQ = new AtomicLong();
    /** 当前有效的请求号，换请求时把它顶掉即视为取消。 */
    private static volatile long activeId = -1L;

    private YumoAiClient() {
    }

    // ------------------------------------------------------------------ 客户端

    private static AnthropicClient client() {
        String baseUrl = YumoAiRuntime.baseUrl();
        AnthropicClient c = client;
        if (c != null && baseUrl.equals(clientBaseUrl)) {
            return c;
        }
        synchronized (CLIENT_LOCK) {
            if (client == null || !baseUrl.equals(clientBaseUrl)) {
                client = AnthropicOkHttpClient.builder()
                        .baseUrl(baseUrl)
                        .apiKey(API_KEY)
                        .timeout(Duration.ofSeconds(30))
                        .build();
                clientBaseUrl = baseUrl;
                YumoAiMod.LOGGER.info("[yumoai-ai] 建立客户端，baseUrl={}", baseUrl);
            }
            return client;
        }
    }

    /** 配置变了（换端口）要把缓存的客户端丢掉。 */
    public static void invalidateClient() {
        synchronized (CLIENT_LOCK) {
            client = null;
            clientBaseUrl = null;
        }
    }

    // ------------------------------------------------------------------ 计 token

    /** 服务端数 token；引擎不支持时抛异常，由调用方退回字符估算。 */
    public static long countTokens(List<MessageParam> messages) throws Exception {
        MessageCountTokensParams params = MessageCountTokensParams.builder()
                .model(YumoAiRuntime.modelAlias())
                .messages(messages)
                .build();
        return client().messages().countTokens(params).inputTokens();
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

        YumoAiRuntime.ensureStarted(() -> {
            if (req.isCancelled()) {
                req.markDone();
                return;
            }
            activeId = id;
            req.bind(id);
            Listener inner = new Listener() {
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
            };
            // 注意：ready 回调跑在客户端线程上，这里绝不能做网络请求 / 数 token，
            // 全部丢进后台线程（早先版本在这里 trim 历史，会卡住客户端线程）。
            Thread t = new Thread(() -> run(id, userText, inner), "yumoai-ai-chat");
            t.setDaemon(true);
            t.start();
        }, err -> {
            req.markDone();
            if (YumoAiSession.generation() != generation) {
                return;
            }
            listener.onError(err);
        });
        return req;
    }

    private static void run(long id, String userMessage, Listener listener) {
        try {
            if (isCancelled(id)) {
                return;
            }
            // 用历史的一份副本当本次请求体：这一轮没成功就不算数。
            YumoAiHistory history = YumoAiSession.history().copy();
            history.addUser(userMessage);
            history.trim(YumoAiClient::countTokens, HISTORY_BUDGET);

            List<MessageParam> messages = history.toParams();
            if (messages.isEmpty()) {
                onClient(() -> listener.onError("还没有可以发送的内容。"));
                return;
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

            try (StreamResponse<RawMessageStreamEvent> stream = client().messages().createStreaming(params)) {
                for (RawMessageStreamEvent event : stream) {
                    if (isCancelled(id)) {
                        YumoAiMod.LOGGER.info("[yumoai-ai] 本轮已取消，丢弃剩余增量");
                        return;
                    }
                    if (event.isContentBlockDelta()) {
                        RawContentBlockDeltaEvent deltaEvent = event.asContentBlockDelta();
                        RawContentBlockDelta delta = deltaEvent.delta();
                        if (delta.isText()) {
                            String chunk = delta.asText().text();
                            if (chunk != null && !chunk.isEmpty()) {
                                acc.append(chunk);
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
                return;
            }
            String full = acc.toString();
            boolean cut = truncated[0];
            onClient(() -> listener.onDone(full, cut));
        } catch (AnthropicServiceException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 服务端返回错误 {}：{}", e.statusCode(), e.getMessage());
            String msg = serviceMessage(e.statusCode(), e.getMessage());
            onClient(() -> listener.onError(msg));
        } catch (AnthropicIoException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 网络错误", e);
            onClient(() -> listener.onError("连不上本地模型引擎（连接被拒绝），它可能已经退出了。可以用 /yumoai status 看看。"));
        } catch (AnthropicException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 调用失败", e);
            String msg = "调用模型失败：" + brief(e);
            onClient(() -> listener.onError(msg));
        } catch (Throwable t) {
            YumoAiMod.LOGGER.error("[yumoai-ai] 未预期的错误", t);
            String msg = "AI 出了点问题：" + brief(t);
            onClient(() -> listener.onError(msg));
        }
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
