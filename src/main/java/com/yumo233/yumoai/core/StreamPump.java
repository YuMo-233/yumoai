package com.yumo233.yumoai.core;

import com.anthropic.core.http.StreamResponse;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.model.NodeSelector;
import com.yumo233.yumoai.model.NodeStatus;

/** 打开流、看首字节/队首超时、卡死判定与收尾。 */
final class StreamPump {

    /** 看门狗最近一次「收到事件」的纳秒时刻。 */
    static final java.util.concurrent.atomic.AtomicLong FIRST_BYTE_AT =
            new java.util.concurrent.atomic.AtomicLong();
    /** 看门狗判死原因；非 null 表示这一轮已经判死。 */
    static final java.util.concurrent.atomic.AtomicReference<String> FIRST_BYTE_REASON =
            new java.util.concurrent.atomic.AtomicReference<>();

    /** 存活的排队计时器，按请求号索引，收尾时统一停掉。 */
    private static final java.util.Map<Long, java.util.concurrent.ScheduledExecutorService> WATCHERS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 存活的首字看门狗，跟排队计时器分开存（同一个请求号下两者共存）。 */
    private static final java.util.Map<Long, java.util.concurrent.ScheduledExecutorService> DOGS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private StreamPump() {
    }

    /**
     * 读响应头超时（{@code NODE_STALL_MS} 到点）或看门狗判死后抛这个，
     * 由 {@code RequestAssembler.streamRound} 的 catch 转成 {@code RoundResult.dead(String)} 去换节点。
     */
    static final class NodeStalled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NodeStalled() {
            super(YumoAiClient.NODE_STALL_REASON, null, false, false);
        }
    }

    /**
     * 打开响应流的可打断版本。
     *
     * <p>{@code createStreaming} 在对方进程被挂起时会一直阻塞在读响应头上：SDK 的
     * {@link StreamResponse#close()} 和 {@code AnthropicOkHttpClient.close()} 都打断不了
     * 已经卡在 socket 读里的调用（实测过，关流要等读超时才回来）。所以把这一段丢进一条
     * daemon 线程，本线程只有界地等 {@link YumoAiClient#NODE_STALL_MS}；到点就把它丢下、判节点死了
     * 去换下一个。首字看门狗的 interrupt 现在打在 {@code Future.get} 上，能立刻醒。</p>
     *
     * <p>被丢下的线程不会泄漏：SDK 自己的读超时（{@link AnthropicTransport#timeoutSeconds}，本机 30 分钟兜底 /
     * 远端 60 秒）到了它会结束；它要是晚一步才把流开出来，也由它自己就地关掉，绝不留一条
     * 没人消费的流。</p>
     *
     * <p>排队不受影响：槽满时服务端已经回了响应头和 SSE 帧头，{@code createStreaming} 早就
     * 返回了，20 秒、60 秒的排队照旧由 {@link AnthropicTransport#timeoutSeconds} 那档兜。</p>
     */
    static StreamResponse<RawMessageStreamEvent> openStream(NodeStatus node, MessageCreateParams params)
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
                    // 本机引擎可能在两次聊天间关掉空闲连接。每次只打开一条新流，不重放带动作的请求。
                    var request = node.source() == NodeStatus.Source.LOCAL
                            ? params.toBuilder().putAdditionalHeader("Connection", "close").build() : params;
                    StreamResponse<RawMessageStreamEvent> stream =
                            AnthropicTransport.client(node.baseUrl(), node.apiKey(),
                                    AnthropicTransport.timeoutSeconds(node))
                                    .messages().createStreaming(request);
                    // 本线程已经放弃等待了（超时 / 被判死）：这条流没人用，开出来就地关掉。
                    if (!opening.complete(stream)) {
                        closeQuietly(stream);
                    }
                } catch (Throwable t) {
                    opening.completeExceptionally(t);
                }
            });
            return opening.get(YumoAiClient.NODE_STALL_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            NodeStalled stalled = new NodeStalled();
            if (opening.completeExceptionally(stalled)) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] {} {} ms 内没读到响应头，判为节点进程无响应",
                        node.describe(), YumoAiClient.NODE_STALL_MS);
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
     * <p>每个 SSE 事件都会刷新 {@link #FIRST_BYTE_AT}（见 {@code RequestAssembler.streamRound}），
     * 所以「连续吐字超过 60 秒」不会被误杀。</p>
     */
    static java.util.concurrent.ScheduledExecutorService firstByteWatch(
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
            if (YumoAiClient.isCancelled(id) || FIRST_BYTE_REASON.get() != null) {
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
            if (!FIRST_BYTE_REASON.compareAndSet(null, YumoAiClient.NODE_STALL_REASON)) {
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
    static String ioReason(Throwable e) {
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

    static boolean isTimeout(Throwable e) {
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

    static String ioMessage(NodeStatus node, Throwable error) {
        if (node != null && node.source() != NodeStatus.Source.LOCAL) {
            return "连不上" + node.label() + "（连接被拒绝），它可能已经下线了。换一个节点或等节点表刷新。";
        }
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.net.ConnectException) return "无法连接本地模型，请检查引擎是否正在运行。";
        }
        return "和本地模型的连接中断了。若刚才下了命令，请先核对回执，避免重复执行。";
    }

    /**
     * 5 秒没出字就把界面切成「节点忙，排队中」。只对远端节点开，本机不排队。
     *
     * <p>返回的线程池不需要调用方持有，{@code ConversationRunner.run} 收尾时会按 id 统一回收。</p>
     */
    static java.util.concurrent.ScheduledExecutorService queueWatcher(long id, NodeStatus node,
                                                                     YumoAiClient.Listener listener) {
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
            if (YumoAiClient.isCancelled(id)) {
                return;
            }
            String down = NodeSelector.get().downReason(node.baseUrl());
            String text = NodeSelector.queueText(NodeSelector.QUEUE_HINT_MS, down);
            if (text != null) {
                YumoAiClient.onClient(() -> listener.onQueueHint(text));
            }
        }, NodeSelector.QUEUE_HINT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        WATCHERS.put(id, ses);
        return ses;
    }

    static void stopWatcher(java.util.concurrent.ScheduledExecutorService ses) {
        if (ses != null) {
            ses.shutdownNow();
        }
    }

    static void purgeWatchers(long id) {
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
            if (e.getKey() != YumoAiClient.activeId) {
                e.getValue().shutdownNow();
                return true;
            }
            return false;
        });
        DOGS.entrySet().removeIf(e -> {
            if (e.getKey() != YumoAiClient.activeId) {
                e.getValue().shutdownNow();
                return true;
            }
            return false;
        });
    }
}
