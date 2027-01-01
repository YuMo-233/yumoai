package com.yumo233.yumoai.core;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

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
 *
 * <p>本类是委托壳：公开常量、{@link State} 留在这里，实现按职责拆到同包的
 * {@link EngineHome}（目录与路径）、{@link EngineModelCatalog}（模型命名）、
 * {@link EngineProcessController}（进程起停与状态字段）、{@link EngineIdleController}（空闲自停）、
 * {@link PagesExtractor}（页面资源解包）、{@link EngineStatusView}（只读状态视图）、
 * {@link RuntimeLog}（HTTP / 端口 / 日志尾 / 文案工具）。</p>
 */
public final class YumoAiRuntime {

    public enum State { NOT_STARTED, STARTING, READY, FAILED, STOPPED }

    /** 页面文件清单（jar 里要同步的那些），实现在 {@link PagesExtractor}。 */
    static final String[] PAGE_FILES = PagesExtractor.PAGE_FILES;

    private YumoAiRuntime() {
    }

    // ------------------------------------------------------------------ 目录

    /** 引擎根目录：环境变量 {@code YUMOAI_AI_HOME} &gt; 配置 {@code engine.dir} &gt; {@code <gameDir>/yumoai-ai}。 */
    public static Path home() {
        return EngineHome.home();
    }

    /** 游戏根目录。 */
    public static Path gameDir() {
        return EngineHome.gameDir();
    }

    /** {@code models/} 目录。 */
    public static Path modelsDir() {
        return EngineHome.modelsDir();
    }

    /** 引擎可执行文件：{@code <home>/bin/llama-server.exe}。 */
    public static Path engineExe() {
        return EngineHome.engineExe();
    }

    /** 一次路径快照：目录、引擎、模型缺什么，都在这。 */
    public static EnginePaths.Layout layout() {
        return EngineHome.layout();
    }

    /** 这次实际要加载的模型文件；一个都找不到时返回 {@code null}。 */
    public static Path modelPath() {
        return EngineHome.modelPath();
    }

    /** 这次的视觉投影文件（mmproj）路径；没配返回 {@code null}。 */
    public static Path mmprojPath() {
        return EngineHome.mmprojPath();
    }

    /** 页面解压目标：{@code <gameDir>/apricity/yumoai/ai/}。 */
    public static Path pagesDir() {
        return EngineHome.pagesDir();
    }

    // ------------------------------------------------------------------ 模型

    /** 这次要用哪个模型（只给文件名 / 末段名字）；一个都没有时返回空串。 */
    public static String resolveModelName() {
        return EngineModelCatalog.resolveModelName();
    }

    /** 发给引擎的模型别名（{@code -a} 参数），SDK 的 {@code .model(...)} 用同一个。 */
    public static String modelAlias() {
        return EngineModelCatalog.modelAlias();
    }

    /** 列出 {@code models/} 下所有 .gguf（解析规则见 {@link EnginePaths#listModels}）。 */
    public static List<String> listModels() {
        return EngineModelCatalog.listModels();
    }

    // ------------------------------------------------------------------ 状态

    public static State state() {
        return EngineStatusView.state();
    }

    /** 面向玩家的状态词：就绪 / 启动中 / 未启动 / 启动失败 / 已停止。 */
    public static String stateText() {
        return EngineStatusView.stateText();
    }

    /** 缺引擎 / 缺模型时给玩家看的状态词；文件齐全时是空串。 */
    public static String missingText() {
        return EngineStatusView.missingText();
    }

    public static String lastError() {
        return EngineStatusView.lastError();
    }

    public static int port() {
        return EngineStatusView.port();
    }

    /** 引擎根地址（始终跟着实际端口走）。 */
    public static String baseUrl() {
        return EngineStatusView.baseUrl();
    }

    /** 引擎监听地址：共享开着就 {@code 0.0.0.0}（别人能连），否则只给本机。 */
    public static String shareHost() {
        return EngineStatusView.shareHost();
    }

    /** 共享用的密钥（32 位 hex），没共享时本机自用也走同一个。 */
    public static String nodeKey() {
        return EngineStatusView.nodeKey();
    }

    /** 当前模型的身份串（{@code 文件名|字节数|短哈希}），算一次缓存起来。 */
    public static String modelIdentity() {
        return EngineStatusView.modelIdentity();
    }

    /** 期望的模型标识：缺失时返回 unknown（此时只能走本机）。 */
    public static String expectedModelId(String modelFile, Path home, Path cacheFile) {
        return EngineStatusView.expectedModelId(modelFile, home, cacheFile);
    }

    /** 已运行秒数；没跑返回 -1。 */
    public static long uptimeSeconds() {
        return EngineStatusView.uptimeSeconds();
    }

    // ------------------------------------------------------------------ 启动

    /** 确保引擎已就绪：已就绪立刻回调，正在启动则排队，没启动过则开线程拉起。 */
    public static void ensureStarted(Runnable ready, Consumer<String> fail) {
        EngineProcessController.ensureStarted(ready, fail);
    }

    /** 关掉引擎（连子进程）。{@code /yumoai off} 和退游戏都走这里。 */
    public static void shutdown() {
        FunctionGemmaClient.shutdown();
        EngineProcessController.shutdown();
    }

    /** 关掉再允许重新拉起（换模型 / 改 engine.dir 用）。 */
    public static void restart() {
        FunctionGemmaClient.shutdown();
        EngineProcessController.restart();
    }

    // ------------------------------------------------------------------ 空闲自动停

    /** 空闲自动停：客户端每 tick 调一次，内部最多每秒查一回。 */
    public static void tickIdle() {
        EngineIdleController.tickIdle();
    }

    /** 一轮对话开始：空闲计时刷新，并且这一轮没跑完之前不许停引擎。 */
    public static void beginRequest() {
        EngineIdleController.beginRequest();
    }

    /** 一轮对话结束：从这一刻重新计空闲。 */
    public static void endRequest() {
        EngineIdleController.endRequest();
    }

    /** 引擎是不是因为空闲被自动停的（HUD / 状态文案用）。 */
    public static boolean idleStopped() {
        return EngineIdleController.idleStopped();
    }

    /** 空闲停了之后又被使用（按 V 开面板、{@code /yumoai on}）：顺手重新拉起引擎。 */
    public static void wakeIfIdleStopped() {
        EngineIdleController.wakeIfIdleStopped();
    }

    // ------------------------------------------------------------------ 页面资源

    /**
     * 把 jar 里的页面资源同步到 {@code <gameDir>/apricity/yumoai/ai/}。
     *
     * @return 是否真的写了文件（写了就需要调 {@code ClientLoader.reloadResources()}）
     */
    public static boolean extractPages() {
        return PagesExtractor.extractPages();
    }

    // ------------------------------------------------------------------ 小工具

    /** 读日志最后几行，拼进报错里给人看。 */
    public static String tail(Path logFile) {
        return RuntimeLog.tail(logFile);
    }

    public static String brief(Throwable t) {
        return RuntimeLog.brief(t);
    }

    /** 转义成 JSON 字符串，用于拼 /v1/messages 的请求体。 */
    public static String quote(String s) {
        return RuntimeLog.quote(s);
    }

    /** 把一行日志追加进引擎日志文件（引擎自己也会写，这是给配置页之类的记录留的入口）。 */
    public static void appendLog(Path logFile, String line) {
        RuntimeLog.appendLog(logFile, line);
    }

    /** 引擎日志路径，给 /yumoai status 和排障用。 */
    public static Path logFile() {
        return RuntimeLog.logFile();
    }
}
