package com.yumo233.yumoai.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** 本机专用工具模型入口。调用方负责渲染模板，并解析原生回复。 */
public final class FunctionGemmaClient {
    public enum State { MISSING_ENGINE, MISSING_MODEL, STOPPED, STARTING, READY, FAILED }

    public record Status(State state, Path model, String detail) {
        public boolean ready() {
            return state == State.READY;
        }
    }

    interface Server {
        boolean isAlive();

        void awaitReady() throws IOException, InterruptedException;

        String complete(String prompt) throws IOException, InterruptedException;

        void stop();
    }

    @FunctionalInterface
    interface ServerFactory {
        Server start(Path executable, Path model) throws IOException;
    }

    private static final ScheduledThreadPoolExecutor TIMEOUTS = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("yumoai-functiongemma-timeouts").factory());
    private static final FunctionGemmaClient LOCAL = new FunctionGemmaClient(
            EngineHome::home, Duration.ofSeconds(60), FunctionGemmaServer::start);

    static {
        TIMEOUTS.setRemoveOnCancelPolicy(true);
        Runtime.getRuntime().addShutdownHook(new Thread(LOCAL::stop, "yumoai-functiongemma-stop"));
    }

    private final Supplier<Path> engineHome;
    private final Duration timeout;
    private final ServerFactory factory;
    private Server server;
    private Path loadedModel;
    private Request active;
    private String failure;

    FunctionGemmaClient(Supplier<Path> engineHome, Duration timeout, ServerFactory factory) {
        this.engineHome = engineHome;
        this.timeout = timeout;
        this.factory = factory;
    }

    /**
     * 异步接收已渲染的 FunctionGemma 模板，原样返回生成文本。
     * 包含冷启动在内最多等 60 秒。同一时刻接收一个请求，撤回可调用返回值的 cancel。
     */
    public static CompletableFuture<String> complete(String prompt) {
        return LOCAL.submit(prompt);
    }

    /** 只探测本地文件和本进程已知状态，供状态页或命令使用。 */
    public static Status status() {
        return LOCAL.snapshot();
    }

    /** 取消当前请求并回收专用进程，下一次显式请求仍可冷启动。 */
    public static void shutdown() {
        LOCAL.stop();
    }

    synchronized Status snapshot() {
        Path home = engineHome.get();
        Path model = EnginePaths.resolveModelsDir(home).resolve(EnginePaths.FUNCTION_GEMMA_MODEL);
        if (!Files.isRegularFile(model) || !Files.isReadable(model)) {
            return new Status(State.MISSING_MODEL, model, "缺少可读的 FunctionGemma 模型");
        }
        if (!Files.isRegularFile(EnginePaths.resolveExe(home))) {
            return new Status(State.MISSING_ENGINE, model, "缺少 llama-server 可执行文件");
        }
        if (model.equals(loadedModel) && server != null) {
            if (!server.isAlive()) {
                return new Status(State.FAILED, model, "FunctionGemma 进程已退出");
            }
            boolean starting = active != null && !active.ready;
            return new Status(starting ? State.STARTING : State.READY, model, "");
        }
        if (active != null && model.equals(active.model)) {
            return new Status(State.STARTING, model, "");
        }
        if (model.equals(loadedModel) && failure != null) {
            return new Status(State.FAILED, model, failure);
        }
        return new Status(State.STOPPED, model, "");
    }

    synchronized CompletableFuture<String> submit(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("FunctionGemma 模板不能为空"));
        }
        if (active != null) {
            return CompletableFuture.failedFuture(new IllegalStateException("FunctionGemma 正在处理上一条请求"));
        }
        Status status = snapshot();
        if (status.state() == State.MISSING_MODEL || status.state() == State.MISSING_ENGINE) {
            return CompletableFuture.failedFuture(new IOException(status.detail()));
        }

        Request request = new Request(status.model(), prompt);
        active = request;
        request.worker = Thread.ofVirtual().name("yumoai-functiongemma-request").unstarted(() -> run(request));
        request.deadline = TIMEOUTS.schedule(() -> abort(request, new TimeoutException("FunctionGemma 请求超时")),
                timeout.toNanos(), TimeUnit.NANOSECONDS);
        request.worker.start();
        return request;
    }

    private void run(Request request) {
        try {
            Server current = serverFor(request);
            if (current == null) {
                return;
            }
            if (!request.ready) {
                current.awaitReady();
                synchronized (this) {
                    if (active != request) {
                        return;
                    }
                    request.ready = true;
                }
            }
            String content = current.complete(request.prompt);
            if (release(request, null, false)) {
                request.complete(content);
            }
        } catch (IOException | InterruptedException | RuntimeException error) {
            if (release(request, error, false)) {
                request.completeExceptionally(error);
            }
        }
    }

    private synchronized Server serverFor(Request request) throws IOException {
        if (active != request) {
            return null;
        }
        if (server != null && server.isAlive() && request.model.equals(loadedModel)) {
            request.ready = true;
            return server;
        }
        stopServer();
        loadedModel = request.model;
        failure = null;
        Path home = request.model.getParent().getParent();
        server = factory.start(EnginePaths.resolveExe(home), request.model);
        return server;
    }

    private void abort(Request request, TimeoutException timeoutError) {
        if (release(request, timeoutError, true)) {
            request.completeExceptionally(timeoutError);
        }
    }

    private synchronized boolean release(Request request, Exception error, boolean interrupt) {
        if (active != request) {
            return false;
        }
        active = null;
        request.deadline.cancel(false);
        if (interrupt) {
            request.worker.interrupt();
        }
        if (error != null || interrupt) {
            stopServer();
            loadedModel = request.model;
            failure = error == null ? null : error.getMessage();
        }
        return true;
    }

    void stop() {
        Request request;
        synchronized (this) {
            request = active;
            if (request != null) {
                release(request, null, true);
            }
            stopServer();
            loadedModel = null;
            failure = null;
        }
        if (request != null) {
            request.markCancelled();
        }
    }

    private void stopServer() {
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    private final class Request extends CompletableFuture<String> {
        private final Path model;
        private final String prompt;
        private Thread worker;
        private ScheduledFuture<?> deadline;
        private boolean ready;

        private Request(Path model, String prompt) {
            this.model = model;
            this.prompt = prompt;
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            if (release(this, null, true)) {
                return markCancelled();
            }
            return isCancelled();
        }

        private boolean markCancelled() {
            return super.cancel(false);
        }
    }
}
