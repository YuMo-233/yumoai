package com.yumo233.yumoai.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.model.ModelIdentity;
import com.yumo233.yumoai.model.NodeKey;

import net.minecraft.client.Minecraft;

/**
 * llama-server 引擎的起停、端口探测、健康轮询、协议自检、进程回收。
 *
 * <p>全部跑在后台 daemon 线程上，玩家点一下「开启」最多等 180 秒（大 gguf 首次加载），
 * 期间界面照常能看历史、点关闭；就绪 / 失败都会通过回调回到客户端线程。</p>
 *
 * <p>运行时目录结构（{@link #home()}）：</p>
 * <pre>
 *   bin/llama-server.exe   ← 引擎本体 + 它依赖的 dll
 *   models/xxx.gguf        ← 模型文件
 *   logs/llama-server.log  ← 引擎日志（排障用）
 * </pre>
 */
public final class YumoAiRuntime {

    public enum State { NOT_STARTED, STARTING, READY, FAILED, STOPPED }

    private static final Object LOCK = new Object();
    private static final long HEALTH_TIMEOUT_SECONDS = 180L;

    /** 引擎日志最多回看这么多行，拼给玩家看。 */
    private static final int LOG_TAIL_LINES = 6;

    /**
     * 每张图最少给这么多 token。
     *
     * <p>Qwen-VL 系列在动态分辨率下每图至少 1024 tokens 才能正常做定位类任务；引擎自己
     * 加载 mmproj 时也会打这条提示（{@code --image-min-tokens 1024}）。上限仍用模型默认
     * （约 4096），截图长边已经限到 1024px，单图实际也就一千 tokens 上下，8192 上下文放得下。</p>
     */
    private static final int IMAGE_MIN_TOKENS = 1024;

    private static volatile State state = State.NOT_STARTED;
    /** 最近一次检查缺了什么：{@link EnginePaths.Missing#NONE} 表示引擎和模型都齐了。 */
    private static volatile EnginePaths.Missing missing = EnginePaths.Missing.NONE;
    private static volatile int port = -1;
    private static volatile long startedAtMs;
    private static volatile String lastError = "";
    private static volatile Process process;
    private static volatile HttpClient http;

    /** 共享密钥，懒加载一次。 */
    private static volatile String key;
    /** 模型身份缓存 + 它对应的（路径@size）戳，换模型就重算。 */
    private static volatile String modelId;
    private static volatile String modelIdStamp;

    /** 启动中排队的回调。 */
    private static final List<Runnable> PENDING_READY = new CopyOnWriteArrayList<>();
    private static final List<Consumer<String>> PENDING_FAIL = new CopyOnWriteArrayList<>();

    /** 空闲自动停的计时器：引擎就绪、对话开始、对话结束都会刷新它。 */
    private static final EngineIdleTracker IDLE = new EngineIdleTracker();
    /** 上一次空闲检查的时间，tick 里拿它做 1 秒节流。 */
    private static volatile long lastIdleCheckMs;
    /** 这次 STOPPED 是不是「空闲自动停」造成的：HUD 靠它区分「空闲已停」和「已停止」。 */
    private static volatile boolean idleStopped;
    /** 当前引擎进程是用哪份（模型 | mmproj）路径拉起来的；配置变了要重启。 */
    private static volatile String launchedStamp = "";

    private YumoAiRuntime() {
    }

    // ------------------------------------------------------------------ 目录

    /**
     * 引擎根目录：环境变量 {@code YUMOAI_AI_HOME} &gt; 配置 {@code engine.dir} &gt; {@code <gameDir>/yumoai-ai}。
     *
     * <p>相对值相对游戏目录解析，支持 {@code ..}。所有解析都走 {@link EnginePaths}，
     * 别在这里自己拼路径。这里刻意不创建目录：目录不存在本身就是一种要报给玩家的错误
     * （否则永远都报不出「没找到引擎」了）。</p>
     *
     * @return 绝对、normalize 过的路径（不存在也会返回）
     */
    public static Path home() {
        return EnginePaths.resolveHome(gameDir(), YumoAiConfig.engineDir(), System.getenv(EnginePaths.ENV_HOME));
    }

    /** 游戏根目录。 */
    public static Path gameDir() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gameDirectory != null) {
            return mc.gameDirectory.toPath().toAbsolutePath().normalize();
        }
        return Paths.get(".").toAbsolutePath().normalize();
    }

    /** {@code models/} 目录。 */
    public static Path modelsDir() {
        return EnginePaths.resolveModelsDir(home());
    }

    /** 引擎可执行文件：{@code <home>/bin/llama-server.exe}。 */
    public static Path engineExe() {
        return EnginePaths.resolveExe(home());
    }

    /**
     * 一次路径快照：目录、引擎、模型缺什么，都在这。
     *
     * <p>每次现算，改配置立刻生效；缺文件不抛异常，看 {@link EnginePaths.Layout#missing()}。</p>
     */
    public static EnginePaths.Layout layout() {
        return EnginePaths.inspect(gameDir(), YumoAiConfig.engineDir(),
                System.getenv(EnginePaths.ENV_HOME), YumoAiConfig.engineModelFile());
    }

    /**
     * 这次实际要加载的模型文件。
     *
     * <p>解析规则看 {@link EnginePaths#resolveModel}：配置里可以是纯文件名、带分隔符的相对路径，
     * 也可以是绝对路径；留空取 {@code models/} 里按名字排序后的第一个 {@code .gguf}。</p>
     *
     * @return 模型路径；一个都找不到时返回 {@code null}
     */
    public static Path modelPath() {
        return EnginePaths.resolveModel(home(), YumoAiConfig.engineModelFile());
    }

    /** 这次的视觉投影文件（mmproj）路径；没配返回 {@code null}。 */
    public static Path mmprojPath() {
        return EnginePaths.resolveMmproj(home(), YumoAiConfig.engineMmproj());
    }

    /** 引擎启动依赖的路径指纹：模型和 mmproj 任一变化都要重启。 */
    private static String launchStamp() {
        Path model = modelPath();
        Path mmproj = mmprojPath();
        return (model == null ? "" : model.toAbsolutePath().normalize().toString())
                + "|" + (mmproj == null ? "" : mmproj.toAbsolutePath().normalize().toString());
    }

    /**
     * 这次要用哪个模型（只给文件名 / 末段名字）。
     *
     * @return 模型名；一个都没有时返回空串
     */
    public static String resolveModelName() {
        Path p = modelPath();
        if (p == null || p.getFileName() == null) {
            return "";
        }
        return p.getFileName().toString();
    }

    /**
     * 发给引擎的模型别名（{@code -a} 参数），SDK 的 {@code .model(...)} 用同一个。
     *
     * <p>从模型文件名推出来，比写死一个名字靠谱：模型换了名字对不上，
     * llama-server 可能就会挑一个不认识的模型来回答。</p>
     */
    public static String modelAlias() {
        String name = resolveModelName();
        if (name.isEmpty()) {
            return "local-model";
        }
        String base = name;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        int dot = base.toLowerCase().lastIndexOf(".gguf");
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        StringBuilder sb = new StringBuilder();
        for (char c : base.toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            }
            if (sb.length() >= 48) {
                break;
            }
        }
        String out = sb.toString();
        return out.isEmpty() ? "local-model" : out;
    }

    /** 列出 {@code models/} 下所有 .gguf（解析规则见 {@link EnginePaths#listModels}）。 */
    public static List<String> listModels() {
        return EnginePaths.listModels(modelsDir());
    }

    // ------------------------------------------------------------------ 状态

    public static State state() {
        return state;
    }

    /**
     * 面向玩家的状态词：就绪 / 启动中 / 未启动 / 启动失败 / 已停止。
     *
     * <p>文件缺失时（还没启动或启动失败）直接说「未找到引擎 / 未找到模型」，
     * 别让玩家对着「启动中」干等。</p>
     */
    public static String stateText() {
        String missingText = missingText();
        if (!missingText.isEmpty() && (state == State.FAILED || state == State.NOT_STARTED)) {
            return missingText;
        }
        return switch (state) {
            case READY -> "就绪";
            case STARTING -> "启动中";
            case FAILED -> "启动失败";
            case STOPPED -> idleStopped ? "空闲已停" : "已停止";
            case NOT_STARTED -> "未启动";
        };
    }

    /** 缺引擎 / 缺模型时给玩家看的状态词；文件齐全时是空串。 */
    public static String missingText() {
        return switch (missing) {
            case HOME_DIR, ENGINE_EXE -> "未找到引擎";
            case MODELS_DIR, MODEL_FILE -> "未找到模型";
            case NONE -> "";
        };
    }

    public static String lastError() {
        return lastError;
    }

    public static int port() {
        return port;
    }

    /** 引擎根地址（始终跟着实际端口走）。 */
    public static String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    /**
     * 引擎监听地址：共享开着就 {@code 0.0.0.0}（别人能连），否则只给本机。
     *
     * <p>开共享等于把端口暴露到局域网，玩家自己的 Windows 防火墙要放行一次。</p>
     */
    public static String shareHost() {
        return YumoAiHardwareConfig.shareEnabled() ? "0.0.0.0" : "127.0.0.1";
    }

    /** 共享用的密钥（32 位 hex），没共享时本机自用也走同一个。 */
    public static String nodeKey() {
        String k = key;
        if (k != null) {
            return k;
        }
        synchronized (LOCK) {
            if (key == null) {
                key = NodeKey.loadOrCreate(gameDir().resolve("config").resolve("yumoai-node.key"));
            }
            return key;
        }
    }

    /** 当前模型的身份串（{@code 文件名|字节数|短哈希}），算一次缓存起来。 */
    public static String modelIdentity() {
        String id = modelId;
        Path p = modelPath();
        String stamp = p == null ? "none" : p.toAbsolutePath() + "@" + sizeOrZero(p);
        if (id != null && stamp.equals(modelIdStamp)) {
            return id;
        }
        synchronized (LOCK) {
            if (modelId == null || !stamp.equals(modelIdStamp)) {
                modelId = ModelIdentity.compute(p, gameDir().resolve("config").resolve("yumoai-model.id"));
                modelIdStamp = stamp;
            }
            return modelId;
        }
    }

    /**
     * 期望的模型标识：模型名怎么落到文件上，统一交给 {@link EnginePaths}，
     * 算哈希交给 {@link ModelIdentity}。缺失时返回 unknown（此时只能走本机）。
     *
     * @param modelFile 配置里的模型名 / 路径（规则同 {@link EnginePaths#resolveModel}）
     * @param home      引擎根目录
     * @param cacheFile 模型标识缓存文件
     */
    public static String expectedModelId(String modelFile, Path home, Path cacheFile) {
        Path resolved = EnginePaths.resolveModel(home, modelFile);
        String id = ModelIdentity.compute(resolved, cacheFile);
        return id == null ? ModelIdentity.UNKNOWN : id;
    }

    private static long sizeOrZero(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.size(p) : 0L;
        } catch (IOException e) {
            return 0L;
        }
    }

    /** 已运行秒数；没跑返回 -1。 */
    public static long uptimeSeconds() {
        long t = startedAtMs;
        return t == 0L ? -1L : (System.currentTimeMillis() - t) / 1000L;
    }

    // ------------------------------------------------------------------ 启动

    /**
     * 确保引擎已就绪。已就绪立刻回调；正在启动则排队；没启动过则开线程拉起。
     *
     * @param ready 就绪回调（已切到客户端线程）
     * @param fail  失败回调（已切到客户端线程），参数是中文人话
     */
    public static void ensureStarted(Runnable ready, Consumer<String> fail) {
        State s = state;
        if (s == State.READY) {
            if (launchStamp().equals(launchedStamp)) {
                onClient(ready);
                return;
            }
            // 模型或视觉投影路径被改了：照着「换模型 / 改 engine.dir」的现有做法重启引擎。
            synchronized (LOCK) {
                if (state == State.READY && !launchStamp().equals(launchedStamp)) {
                    YumoAiMod.LOGGER.info("[yumoai-ai] 模型或视觉投影路径有变化，重启引擎");
                    restart();
                }
            }
            s = state;
        }
        if (s == State.READY) {
            onClient(ready);
            return;
        }
        if (s == State.STARTING) {
            if (ready != null) {
                PENDING_READY.add(ready);
            }
            if (fail != null) {
                PENDING_FAIL.add(fail);
            }
            return;
        }
        synchronized (LOCK) {
            if (state == State.STARTING) {
                if (ready != null) {
                    PENDING_READY.add(ready);
                }
                if (fail != null) {
                    PENDING_FAIL.add(fail);
                }
                return;
            }
            if (state == State.READY) {
                onClient(ready);
                return;
            }
            if (ready != null) {
                PENDING_READY.add(ready);
            }
            if (fail != null) {
                PENDING_FAIL.add(fail);
            }
            state = State.STARTING;
            lastError = "";
            Thread t = new Thread(YumoAiRuntime::doStart, "yumoai-ai-runtime");
            t.setDaemon(true);
            t.start();
        }
    }

    private static void doStart() {
        Process proc = null;
        Path logFile = home().resolve("logs").resolve("llama-server.log");
        try {
            // 先探一遍路径：缺文件就按情况报中文原因，不去起进程。
            EnginePaths.Layout layout = layout();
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

            int chosen = pickPort();
            port = chosen;

            // 共享时同一个进程既服务本机也服务别人：监听 0.0.0.0、带 api-key、开多槽。
            boolean sharing = YumoAiHardwareConfig.shareEnabled();
            String apiKey = nodeKey();

            List<String> cmd = new ArrayList<>();
            cmd.add(exe.toAbsolutePath().toString());
            cmd.add("-m");
            cmd.add(model.toAbsolutePath().toString());
            cmd.add("--host");
            cmd.add(shareHost());
            cmd.add("--port");
            cmd.add(Integer.toString(chosen));
            cmd.add("--api-key");
            cmd.add(apiKey);
            cmd.add("--parallel");
            cmd.add(Integer.toString(sharing ? YumoAiHardwareConfig.shareMaxSlots() : 1));
            cmd.add("-c");
            cmd.add(Integer.toString(YumoAiClient.CONTEXT_SIZE));
            cmd.add("-ngl");
            cmd.add("99");
            cmd.add("-t");
            cmd.add(Integer.toString(workerThreads()));
            cmd.add("-a");
            cmd.add(modelAlias());
            // 配了视觉投影才带 --mmproj；没配就还是纯文本模型，请求里也不会有图。
            Path mmproj = mmprojPath();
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
            cmd.add("off");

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
                fail(healthError + tail(logFile));
                return;
            }
            String protoError = selfCheck(chosen);
            if (protoError != null) {
                fail(protoError);
                return;
            }
            long now = System.currentTimeMillis();
            startedAtMs = now;
            state = State.READY;
            launchedStamp = launchStamp();
            idleStopped = false;
            IDLE.markActivity(now);
            YumoAiMod.LOGGER.info("[yumoai-ai] 引擎就绪，端口 {}", chosen);
            flushReady();
            // 引擎换了，视觉能力得重新问一遍：在后台查，别把启动这一秒卡住。
            VisionCapability.noteEngineReady(baseUrl(), nodeKey(), mmprojPath() != null);
        } catch (IOException e) {
            YumoAiMod.LOGGER.error("[yumoai-ai] 启动引擎异常", e);
            fail("本地模型引擎启动失败：" + brief(e));
        } catch (Throwable t) {
            YumoAiMod.LOGGER.error("[yumoai-ai] 启动引擎异常", t);
            fail("本地模型引擎启动失败：" + brief(t));
        } finally {
            if (state != State.READY && proc != null) {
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
                        .header("x-api-key", nodeKey())
                        .GET()
                        .build();
                HttpResponse<String> resp = http().send(req, HttpResponse.BodyHandlers.ofString());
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
            String body = "{\"model\":" + quote(modelAlias())
                    + ",\"max_tokens\":8,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + chosen + "/v1/messages"))
                    .timeout(Duration.ofSeconds(60))
                    .header("content-type", "application/json")
                    .header("x-api-key", nodeKey())
                    .header("anthropic-version", "2023-06-01")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http().send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = resp.statusCode();
            if (code == 404) {
                return "引擎版本太旧，缺少 /v1/messages 接口，AI 功能已停用。请换一个支持 Anthropic Messages API 的 llama-server。";
            }
            if (code < 200 || code >= 300) {
                return "引擎自检失败（HTTP " + code + "）：" + shorten(resp.body());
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
            return "引擎自检失败：" + brief(e);
        }
    }

    private static void flushReady() {
        List<Runnable> ready = new ArrayList<>(PENDING_READY);
        PENDING_READY.clear();
        PENDING_FAIL.clear();
        for (Runnable r : ready) {
            onClient(r);
        }
    }

    /**
     * 缺文件时的中文提示。要说清楚三件事：缺什么、该放到哪、整合包里怎么写。
     *
     * <p>整合包必须写相对路径：写死别人机器上的绝对路径，装完必然报错。</p>
     */
    private static String missingMessage(EnginePaths.Layout layout) {
        Path defaultHome = gameDir().resolve(EnginePaths.DEFAULT_DIR);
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
        state = State.FAILED;
        // 起失败了就别再留着这个端口：baseUrl() 会跟着端口走，留着会让人以为引擎还活着。
        port = -1;
        if (!repeat) {
            // 同一个原因别反复刷日志：自动启动、重试、玩家再点一次按钮都会走到这里。
            YumoAiMod.LOGGER.warn("[yumoai-ai] {}", lastError);
        }
        List<Consumer<String>> fails = new ArrayList<>(PENDING_FAIL);
        PENDING_READY.clear();
        PENDING_FAIL.clear();
        for (Consumer<String> c : fails) {
            onClient(() -> c.accept(lastError));
        }
    }

    // ------------------------------------------------------------------ 关闭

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
    private static void close(String reason, boolean idle) {
        Process p;
        synchronized (LOCK) {
            p = process;
            process = null;
        }
        idleStopped = idle;
        if (p == null) {
            state = State.STOPPED;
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
        state = State.STOPPED;
        startedAtMs = 0L;
        // 引擎没了，上次问到的视觉能力不算数。
        VisionCapability.reset();
        YumoAiMod.LOGGER.info("[yumoai-ai] {}", reason);
    }

    /** 关掉再允许重新拉起（换模型 / 改 engine.dir 用）。 */
    public static void restart() {
        shutdown();
        state = State.NOT_STARTED;
        lastError = "";
        missing = EnginePaths.Missing.NONE;
        // 引擎要换了：视觉能力作废，起来以后重新问。
        VisionCapability.reset();
    }

    // ------------------------------------------------------------------ 空闲自动停

    /**
     * 空闲自动停：客户端每 tick 调一次，内部最多每秒查一回。
     *
     * <p>「无请求窗口」从引擎就绪或上一轮对话结束时算起；超过 {@code [engine] idleMinutes}
     * 分钟就收掉 llama-server，把 ~1.7GB 显存/内存还回去。下次用（按 V、发消息、{@code /yumoai on}）
     * 走原来的 {@link #ensureStarted} 路径重新拉起。</p>
     */
    public static void tickIdle() {
        if (state != State.READY) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastIdleCheckMs < 1000L) {
            return;
        }
        lastIdleCheckMs = now;
        int minutes = YumoAiConfig.engineIdleMinutes();
        if (IDLE.shouldStop(now, minutes * 60_000L)) {
            close("引擎空闲 " + minutes + " 分钟无请求，已自动关闭（下次用时会自动重启）", true);
        }
    }

    /** 一轮对话开始：空闲计时刷新，并且这一轮没跑完之前不许停引擎。 */
    public static void beginRequest() {
        IDLE.requestStarted(System.currentTimeMillis());
    }

    /** 一轮对话结束：从这一刻重新计空闲。 */
    public static void endRequest() {
        IDLE.requestFinished(System.currentTimeMillis());
    }

    /** 引擎是不是因为空闲被自动停的（HUD / 状态文案用）。 */
    public static boolean idleStopped() {
        return idleStopped;
    }

    /**
     * 空闲停了之后又被使用（按 V 开面板、{@code /yumoai on}）：顺手重新拉起引擎。
     *
     * <p>走的是原来的 {@link #ensureStarted} 路径，不另起一条启动逻辑；手动
     * {@code /yumoai off} 停的情况不会在这里被拉起。</p>
     */
    public static void wakeIfIdleStopped() {
        if (!idleStopped) {
            return;
        }
        idleStopped = false;
        if (!YumoAiHardwareConfig.engineAutoStart()) {
            return;
        }
        YumoAiMod.LOGGER.info("[yumoai-ai] 引擎空闲停用后被使用，重新启动");
        ensureStarted(() -> { },
                err -> YumoAiMod.LOGGER.warn("[yumoai-ai] 空闲后重启引擎失败：{}", err));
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

    // ------------------------------------------------------------------ 页面资源

    private static final String PAGES_RES_PREFIX = "yumoai-ai/pages/";
    static final String[] PAGE_FILES = { "chat-hud.html", "chat-screen.html", "plan-detail.html", "chat.css", "config.html", "config.css" };
    private static final String VERSION_FILE = "version.txt";

    /** 页面解压目标：{@code <gameDir>/apricity/yumoai/ai/}。 */
    public static Path pagesDir() {
        return gameDir().resolve("apricity").resolve("yumoai").resolve("ai");
    }

    /**
     * 把 jar 里的页面资源同步到 {@code <gameDir>/apricity/yumoai/ai/}。
     *
     * @return 是否真的写了文件（写了就需要调 {@code ClientLoader.reloadResources()}）
     */
    public static boolean extractPages() {
        Path dest = pagesDir();
        try {
            Files.createDirectories(dest);
        } catch (IOException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 创建页面目录失败：{}", e.toString());
            return false;
        }

        String jarVersion = readTextResource(PAGES_RES_PREFIX + VERSION_FILE);
        String localVersion = readTextFile(dest.resolve(VERSION_FILE));

        // 判据要「逐文件内容 sha1」为主、version.txt 为辅：只比版本号不够，
        // 上一轮真机就是 pages/version.txt 忘了跟着改（停在 8），
        // 于是 run/apricity/yumoai/ai/ 里的旧 CSS 一直没被覆盖，HUD 宽度实测还是 380。
        int changed = 0;
        for (String name : PAGE_FILES) {
            changed += syncResource(PAGES_RES_PREFIX + name, dest.resolve(name));
        }
        if (jarVersion == null) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] jar 内没有 {}，页面资源可能不完整（本分支未包含页面文件时属正常）",
                    PAGES_RES_PREFIX + VERSION_FILE);
        } else if (changed > 0 || !jarVersion.equals(localVersion)) {
            changed += syncResource(PAGES_RES_PREFIX + VERSION_FILE, dest.resolve(VERSION_FILE));
        }
        if (changed == 0) {
            return false;
        }
        YumoAiMod.LOGGER.info("[yumoai-ai] 已同步 {} 个页面文件到 {}（jar version={}，本地 version={}）",
                changed, dest.toAbsolutePath(), jarVersion, localVersion);
        return true;
    }

    /**
     * 只在内容不同才覆盖：返回 1 表示这次真的写了。
     *
     * <p>用 sha1 比较（页面文件最大几 KB，成本可忽略），这样改了 CSS / HTML 但漏改
     * {@code version.txt} 的分支也能自愈，不会出现「改了样式真机却还读旧副本」。</p>
     */
    private static int syncResource(String resource, Path target) {
        try {
            byte[] want = readResourceBytes(resource);
            if (want == null) {
                return 0;
            }
            if (Files.isRegularFile(target)
                    && sha1(Files.readAllBytes(target)) == sha1(want)
                    && Files.size(target) == want.length) {
                return 0;
            }
            return copyResource(resource, target);
        } catch (IOException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 同步 {} 失败：{}", resource, e.toString());
            return 0;
        }
    }

    private static byte[] readResourceBytes(String resource) {
        try (InputStream in = YumoAiRuntime.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    private static String sha1(byte[] bytes) {
        try {
            return toHex(java.security.MessageDigest.getInstance("SHA-1").digest(bytes));
        } catch (Exception e) {
            return Integer.toHexString(bytes.hashCode());
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static int copyResource(String resource, Path target) {
        try (InputStream in = YumoAiRuntime.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return 0;
            }
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return 1;
        } catch (IOException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 解压 {} 失败：{}", resource, e.toString());
            return 0;
        }
    }

    private static String readTextResource(String resource) {
        try (InputStream in = YumoAiRuntime.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static String readTextFile(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            return Files.readString(file, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 小工具

    private static HttpClient http() {
        HttpClient c = http;
        if (c == null) {
            synchronized (LOCK) {
                if (http == null) {
                    http = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(2))
                            .version(HttpClient.Version.HTTP_1_1)
                            .build();
                }
                c = http;
            }
        }
        return c;
    }

    /** 从首选端口往上试 4 个。 */
    private static int pickPort() {
        int base = YumoAiConfig.enginePort();
        for (int i = 0; i < 4; i++) {
            int p = base + i;
            try (ServerSocket socket = new ServerSocket(p)) {
                socket.setReuseAddress(true);
                return p;
            } catch (IOException ignored) {
                // 被占了，试下一个。
            }
        }
        YumoAiMod.LOGGER.warn("[yumoai-ai] 端口 {}~{} 都被占用，仍然用 {}", base, base + 3, base);
        return base;
    }

    /** 物理核数估算：逻辑核数的一半，至少 1。 */
    private static int workerThreads() {
        int logical = Runtime.getRuntime().availableProcessors();
        return Math.max(1, logical / 2);
    }

    /** 读日志最后几行，拼进报错里给人看。 */
    public static String tail(Path logFile) {
        try {
            List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - LOG_TAIL_LINES);
            StringBuilder sb = new StringBuilder();
            for (String s : lines.subList(from, lines.size())) {
                sb.append(s).append('\n');
            }
            return sb.length() == 0 ? "" : "\n日志最后几行：\n" + sb;
        } catch (IOException e) {
            return "";
        }
    }

    public static String brief(Throwable t) {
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
        return one.length() > 200 ? one.substring(0, 200) + "…" : one;
    }

    /** 转义成 JSON 字符串，用于拼 /v1/messages 的请求体。 */
    public static String quote(String s) {
        if (s == null) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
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

    /** 把一行日志追加进引擎日志文件（引擎自己也会写，这是给配置页之类的记录留的入口）。 */
    public static void appendLog(Path logFile, String line) {
        try {
            Files.writeString(logFile, line + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 日志写不进就算了，别影响对话。
        }
    }

    /** 引擎日志路径，给 /yumoai status 和排障用。 */
    public static Path logFile() {
        return home().resolve("logs").resolve("llama-server.log");
    }
}
