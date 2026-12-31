package com.yumo233.yumoai.core;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yumo233.yumoai.PhotoAttachment;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.model.NodeKey;

/**
 * 引擎进程控制：启动与排队回调、健康轮询、协议自检、失败回填、停止与重启、进程树回收。state/port/missing/lastError 等字段的唯一 owner。
 */
final class EngineProcessController {
    private static final long HEALTH_TIMEOUT_SECONDS = 180L;

    /**
     * 每张图最少给这么多 token。
     *
     * <p>Qwen-VL 系列在动态分辨率下每图至少 1024 tokens 才能正常做定位类任务；引擎自己
     * 加载 mmproj 时也会打这条提示（{@code --image-min-tokens 1024}）。上限仍用模型默认
     * （约 4096），截图长边已经限到 1024px，每张通常占一千多个 token。</p>
     */
    private static final int IMAGE_MIN_TOKENS = 1024;

    /** 只给本地视觉引擎单独留照片空间。历史预算保持不变，防止旧对话占用这部分。 */
    static int contextSize(boolean vision) {
        return YumoAiClient.CONTEXT_SIZE + (vision ? PhotoAttachment.MAX_PER_MESSAGE * IMAGE_MIN_TOKENS : 0);
    }

    private static volatile YumoAiRuntime.State state = YumoAiRuntime.State.NOT_STARTED;

    /** 最近一次检查缺了什么：{@link EnginePaths.Missing#NONE} 表示引擎和模型都齐了。 */
    private static volatile EnginePaths.Missing missing = EnginePaths.Missing.NONE;

    private static volatile int port = -1;

    private static volatile long startedAtMs;

    private static volatile String lastError = "";

    private static volatile Process process;

    /** 启动中排队的回调。 */
    private static final List<Runnable> PENDING_READY = new CopyOnWriteArrayList<>();

    private static final List<Consumer<String>> PENDING_FAIL = new CopyOnWriteArrayList<>();

    /** 当前引擎进程是用哪份（模型 | mmproj）路径拉起来的；配置变了要重启。 */
    private static volatile String launchedStamp = "";

    /**
     * 确保引擎已就绪。已就绪立刻回调；正在启动则排队；没启动过则开线程拉起。
     *
     * @param ready 就绪回调（已切到客户端线程）
     * @param fail  失败回调（已切到客户端线程），参数是中文人话
     */
    public static void ensureStarted(Runnable ready, Consumer<String> fail) {
        YumoAiRuntime.State s = state;
        if (s == YumoAiRuntime.State.READY) {
            if (EngineModelCatalog.launchStamp().equals(launchedStamp)) {
                RuntimeLog.onClient(ready);
                return;
            }
            // 模型或视觉投影路径被改了：照着「换模型 / 改 engine.dir」的现有做法重启引擎。
            synchronized (RuntimeLog.lock()) {
                if (state == YumoAiRuntime.State.READY && !EngineModelCatalog.launchStamp().equals(launchedStamp)) {
                    YumoAiMod.LOGGER.info("[yumoai-ai] 模型或视觉投影路径有变化，重启引擎");
                    restart();
                }
            }
            s = state;
        }
        if (s == YumoAiRuntime.State.READY) {
            RuntimeLog.onClient(ready);
            return;
        }
        if (s == YumoAiRuntime.State.STARTING) {
            if (ready != null) {
                PENDING_READY.add(ready);
            }
            if (fail != null) {
                PENDING_FAIL.add(fail);
            }
            return;
        }
        synchronized (RuntimeLog.lock()) {
            if (state == YumoAiRuntime.State.STARTING) {
                if (ready != null) {
                    PENDING_READY.add(ready);
                }
                if (fail != null) {
                    PENDING_FAIL.add(fail);
                }
                return;
            }
            if (state == YumoAiRuntime.State.READY) {
                RuntimeLog.onClient(ready);
                return;
            }
            if (ready != null) {
                PENDING_READY.add(ready);
            }
            if (fail != null) {
                PENDING_FAIL.add(fail);
            }
            state = YumoAiRuntime.State.STARTING;
            lastError = "";
            Thread t = new Thread(EngineProcessController::doStart, "yumoai-ai-runtime");
            t.setDaemon(true);
            t.start();
        }
    }

    private static void doStart() {
        Process proc = null;
        Path logFile = EngineHome.home().resolve("logs").resolve("llama-server.log");
        try {
            // 先探一遍路径：缺文件就按情况报中文原因，不去起进程。
            EnginePaths.Layout layout = EngineHome.layout();
            missing = layout.missing();
            if (!layout.ok()) {
                fail(missingMessage(layout));
                return;
            }
            Path exe = layout.exe();
            Path model = layout.model();
            if (!Files.isRegularFile(exe)) {
                missing = EnginePaths.Missing.ENGINE_EXE;
                fail(missingMessage(layout));
                return;
            }
            if (!Files.isRegularFile(model)) {
                missing = EnginePaths.Missing.MODEL_FILE;
                fail(missingMessage(layout));
                return;
            }

            int chosen = RuntimeLog.pickPort();
            port = chosen;

            // 共享时同一个进程既服务本机也服务别人：监听 0.0.0.0、带 api-key、开多槽。
            boolean sharing = YumoAiHardwareConfig.shareEnabled();
            String apiKey = EngineStatusView.nodeKey();

            List<String> cmd = new ArrayList<>();
            cmd.add(exe.toAbsolutePath().toString());
            cmd.add("-m");
            cmd.add(model.toAbsolutePath().toString());
            cmd.add("--host");
            cmd.add(EngineStatusView.shareHost());
            cmd.add("--port");
            cmd.add(Integer.toString(chosen));
            cmd.add("--api-key");
            cmd.add(apiKey);
            cmd.add("--parallel");
            cmd.add(Integer.toString(sharing ? YumoAiHardwareConfig.shareMaxSlots() : 1));
            Path mmproj = EngineHome.mmprojPath();
            cmd.add("-c");
            cmd.add(Integer.toString(contextSize(mmproj != null)));
            cmd.add("-ngl");
            cmd.add("99");
            cmd.add("-t");
            cmd.add(Integer.toString(RuntimeLog.workerThreads()));
            cmd.add("-a");
            cmd.add(EngineModelCatalog.modelAlias());
            // 配了视觉投影才带 --mmproj；没配就还是纯文本模型，请求里也不会有图。
            if (mmproj != null) {
                cmd.add("--mmproj");
                cmd.add(mmproj.toAbsolutePath().toString());
                cmd.add("--image-min-tokens");
                cmd.add(Integer.toString(IMAGE_MIN_TOKENS));
            }
            cmd.add("--no-webui");
            // -fa 在新版 llama.cpp 里带可选值 [on|off|auto]，
            // 不显式给值会把后面的 --no-context-shift 当成它的值，引擎直接起不来。
            cmd.add("-fa");
            cmd.add("on");
            cmd.add("--no-context-shift");
            cmd.add("-rea");
            cmd.add(YumoAiTools.reasoningEnabled() ? "on" : "off");
            if (YumoAiTools.reasoningEnabled()) {
                cmd.add("--reasoning-format");
                cmd.add("deepseek");
                cmd.add("--reasoning-budget");
                cmd.add("512");
            }

            // 日志里不能出现明文密钥。
            String printable = String.join(" ", cmd).replace(apiKey, NodeKey.mask(apiKey));
            YumoAiMod.LOGGER.info("[yumoai-ai] 启动引擎：{}（工作目录 {}，共享 {}）",
                    printable, exe.getParent(), sharing ? "开" : "关");
            Files.createDirectories(logFile.getParent());
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(exe.getParent().toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.to(logFile.toFile()));
            proc = pb.start();
            process = proc;

            String healthError = waitHealthy(proc, chosen, HEALTH_TIMEOUT_SECONDS);
            if (healthError != null) {
                fail(healthError + RuntimeLog.tail(logFile));
                return;
            }
            String protoError = selfCheck(chosen);
            if (protoError != null) {
                fail(protoError);
                return;
            }
            long now = System.currentTimeMillis();
            startedAtMs = now;
            state = YumoAiRuntime.State.READY;
            launchedStamp = EngineModelCatalog.launchStamp();
            EngineIdleController.setStopped(false);
            EngineIdleController.markActivity(now);
            YumoAiMod.LOGGER.info("[yumoai-ai] 引擎就绪，端口 {}", chosen);
            flushReady();
            // 引擎换了，视觉能力得重新问一遍：在后台查，别把启动这一秒卡住。
            VisionCapability.noteEngineReady(EngineStatusView.baseUrl(), EngineStatusView.nodeKey(), EngineHome.mmprojPath() != null);
        } catch (IOException e) {
            YumoAiMod.LOGGER.error("[yumoai-ai] 启动引擎异常", e);
            fail("本地模型引擎启动失败：" + RuntimeLog.brief(e));
        } catch (Throwable t) {
            YumoAiMod.LOGGER.error("[yumoai-ai] 启动引擎异常", t);
            fail("本地模型引擎启动失败：" + RuntimeLog.brief(t));
        } finally {
            if (state != YumoAiRuntime.State.READY && proc != null) {
                killTree(proc);
            }
        }
    }

    /** 轮询 /health，成功返回 null，失败返回中文原因。 */
    private static String waitHealthy(Process proc, int chosen, long timeoutSeconds) {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive()) {
                return "本地模型引擎刚启动就退出了（端口 " + chosen + "），可能是参数不被这个版本支持。日志：";
            }
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + chosen + "/health"))
                        .timeout(Duration.ofSeconds(3))
                        .header("x-api-key", EngineStatusView.nodeKey())
                        .GET()
                        .build();
                HttpResponse<String> resp = RuntimeLog.http().send(req, HttpResponse.BodyHandlers.ofString());
                int code = resp.statusCode();
                if (code >= 200 && code < 300) {
                    return null;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "启动过程被中断了。";
            } catch (Exception ignored) {
                // 还没起来，继续等。
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "启动过程被中断了。";
            }
        }
        return "本地模型启动超时（等了 " + timeoutSeconds + " 秒），看看日志。日志：";
    }

    /** 协议自检：POST /v1/messages，确认返回 type=message。成功返回 null。 */
    private static String selfCheck(int chosen) {
        try {
            String body = "{\"model\":" + RuntimeLog.quote(EngineModelCatalog.modelAlias())
                    + ",\"max_tokens\":8,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + chosen + "/v1/messages"))
                    .timeout(Duration.ofSeconds(60))
                    .header("content-type", "application/json")
                    .header("x-api-key", EngineStatusView.nodeKey())
                    .header("anthropic-version", "2023-06-01")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = RuntimeLog.http().send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = resp.statusCode();
            if (code == 404) {
                return "引擎版本太旧，缺少 /v1/messages 接口，AI 功能已停用。请换一个支持 Anthropic Messages API 的 llama-server。";
            }
            if (code < 200 || code >= 300) {
                return "引擎自检失败（HTTP " + code + "）：" + RuntimeLog.shorten(resp.body());
            }
            JsonObject obj = JsonParser.parseString(resp.body()).getAsJsonObject();
            String type = obj.has("type") ? obj.get("type").getAsString() : "";
            if (!"message".equals(type)) {
                return "引擎返回的格式不认识（type=" + (type.isEmpty() ? "空" : type) + "），AI 功能已停用。";
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "引擎自检被中断了。";
        } catch (Exception e) {
            return "引擎自检失败：" + RuntimeLog.brief(e);
        }
    }

    private static void flushReady() {
        List<Runnable> ready = new ArrayList<>(PENDING_READY);
        PENDING_READY.clear();
        PENDING_FAIL.clear();
        for (Runnable r : ready) {
            RuntimeLog.onClient(r);
        }
    }

    /**
     * 缺文件时的中文提示。要说清楚三件事：缺什么、该放到哪、整合包里怎么写。
     *
     * <p>整合包必须写相对路径：写死别人机器上的绝对路径，装完必然报错。</p>
     */
    private static String missingMessage(EnginePaths.Layout layout) {
        Path defaultHome = EngineHome.gameDir().resolve(EnginePaths.DEFAULT_DIR);
        return switch (layout.missing()) {
            case HOME_DIR -> "没找到本地模型引擎，AI 功能已停用。请把引擎文件夹（里面有 bin/llama-server.exe "
                    + "和它依赖的 dll）放到 " + defaultHome + "，或者在配置的 [engine] dir 里指到实际目录；"
                    + "当前解析到 " + layout.home() + "。整合包里要写相对路径。";
            case ENGINE_EXE -> "没找到本地模型引擎，AI 功能已停用。" + layout.exe().toAbsolutePath()
                    + " 不存在。请把 llama-server.exe 和它依赖的 dll 放到 " + layout.home().resolve("bin")
                    + "。整合包里要写相对路径。";
            case MODELS_DIR -> "没找到模型文件，AI 功能已停用。" + layout.modelsDir().toAbsolutePath()
                    + " 不存在。请把 .gguf 放到这里，或者在配置的 [engine] dir 里指到实际目录；"
                    + "当前解析到 " + layout.home() + "。整合包里要写相对路径。";
            case MODEL_FILE -> {
                String want = layout.detail();
                List<String> all = EnginePaths.listModels(layout.modelsDir());
                String hint = want.isEmpty()
                        ? "models 目录里一个 .gguf 都没有"
                        : "指定的模型“" + want + "”不在 models 目录里";
                String options = all.isEmpty() ? "" : "。现在可选的有：" + String.join("、", all);
                yield "没找到模型文件，AI 功能已停用。" + hint + "。请把 .gguf 放到 " + layout.modelsDir()
                        + options + "，也可以在 [engine] modelFile 里写模型相对引擎目录的路径（如 ../models/x.gguf）。整合包里要写相对路径。";
            }
            case NONE -> "";
        };
    }

    private static void fail(String friendly) {
        String message = friendly == null || friendly.isBlank() ? "本地模型引擎启动失败。" : friendly;
        boolean repeat = message.equals(lastError);
        lastError = message;
        state = YumoAiRuntime.State.FAILED;
        // 起失败了就别再留着这个端口：EngineStatusView.baseUrl() 会跟着端口走，留着会让人以为引擎还活着。
        port = -1;
        if (!repeat) {
            // 同一个原因别反复刷日志：自动启动、重试、玩家再点一次按钮都会走到这里。
            YumoAiMod.LOGGER.warn("[yumoai-ai] {}", lastError);
        }
        List<Consumer<String>> fails = new ArrayList<>(PENDING_FAIL);
        PENDING_READY.clear();
        PENDING_FAIL.clear();
        for (Consumer<String> c : fails) {
            RuntimeLog.onClient(() -> c.accept(lastError));
        }
    }

    /** 关掉引擎（连子进程）。{@code /yumoai off} 和退游戏都走这里。 */
    public static void shutdown() {
        close("引擎已关闭", false);
    }

    /**
     * 真的把进程收掉。
     *
     * @param reason 日志里那句话（含原因，方便事后看是手动关的还是空闲停的）
     * @param idle   是不是「空闲自动停」：是的话状态词显示「空闲已停」
     */
    static void close(String reason, boolean idle) {
        Process p;
        synchronized (RuntimeLog.lock()) {
            p = process;
            process = null;
        }
        EngineIdleController.setStopped(idle);
        if (p == null) {
            state = YumoAiRuntime.State.STOPPED;
            startedAtMs = 0L;
            return;
        }
        try {
            p.destroy();
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                killTree(p);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            killTree(p);
        }
        state = YumoAiRuntime.State.STOPPED;
        startedAtMs = 0L;
        // 引擎没了，上次问到的视觉能力不算数。
        VisionCapability.reset();
        YumoAiMod.LOGGER.info("[yumoai-ai] {}", reason);
    }

    /** 关掉再允许重新拉起（换模型 / 改 engine.dir 用）。 */
    public static void restart() {
        shutdown();
        state = YumoAiRuntime.State.NOT_STARTED;
        lastError = "";
        missing = EnginePaths.Missing.NONE;
        // 引擎要换了：视觉能力作废，起来以后重新问。
        VisionCapability.reset();
    }

    private static void killTree(Process p) {
        long pid;
        try {
            pid = p.pid();
        } catch (Throwable t) {
            pid = -1L;
        }
        if (pid > 0) {
            try {
                Process killer = new ProcessBuilder("taskkill", "/PID", Long.toString(pid), "/T", "/F")
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
                killer.waitFor(5, TimeUnit.SECONDS);
                return;
            } catch (Exception e) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] taskkill 失败：{}", e.toString());
            }
        }
        try {
            p.destroyForcibly();
        } catch (Throwable ignored) {
            // 已经没了就算了。
        }
    }

    // 状态字段的包内访问器：字段只在这一个类里，别处一律走这里读。

    static YumoAiRuntime.State state() {
        return state;
    }

    static EnginePaths.Missing missing() {
        return missing;
    }

    static int port() {
        return port;
    }

    static long startedAtMs() {
        return startedAtMs;
    }

    static String lastError() {
        return lastError;
    }
}
