package com.yumo233.yumoai.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.model.ModelIdentity;
import com.yumo233.yumoai.model.NodeKey;

/**
 * 只读状态视图：引擎状态词、缺失提示、端口与根地址、共享密钥、模型身份。字段都在 {@link EngineProcessController}，这里只读。
 */
final class EngineStatusView {
    /** 共享密钥，懒加载一次。 */
    private static volatile String key;

    /** 模型身份缓存 + 它对应的（路径@size）戳，换模型就重算。 */
    private static volatile String modelId;

    private static volatile String modelIdStamp;

    public static YumoAiRuntime.State state() {
        return EngineProcessController.state();
    }

    /**
     * 面向玩家的状态词：就绪 / 启动中 / 未启动 / 启动失败 / 已停止。
     *
     * <p>文件缺失时（还没启动或启动失败）直接说「未找到引擎 / 未找到模型」，
     * 别让玩家对着「启动中」干等。</p>
     */
    public static String stateText() {
        String missingText = missingText();
        if (!missingText.isEmpty()
                && (EngineProcessController.state() == YumoAiRuntime.State.FAILED
                        || EngineProcessController.state() == YumoAiRuntime.State.NOT_STARTED)) {
            return missingText;
        }
        return switch (EngineProcessController.state()) {
            case READY -> "就绪";
            case STARTING -> "启动中";
            case FAILED -> "启动失败";
            case STOPPED -> EngineIdleController.idleStopped() ? "空闲已停" : "已停止";
            case NOT_STARTED -> "未启动";
        };
    }

    /** 缺引擎 / 缺模型时给玩家看的状态词；文件齐全时是空串。 */
    public static String missingText() {
        return switch (EngineProcessController.missing()) {
            case HOME_DIR, ENGINE_EXE -> "未找到引擎";
            case MODELS_DIR, MODEL_FILE -> "未找到模型";
            case NONE -> "";
        };
    }

    public static String lastError() {
        return EngineProcessController.lastError();
    }

    public static int port() {
        return EngineProcessController.port();
    }

    /** 引擎根地址（始终跟着实际端口走）。 */
    public static String baseUrl() {
        return "http://127.0.0.1:" + EngineProcessController.port();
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
        synchronized (RuntimeLog.lock()) {
            if (key == null) {
                key = NodeKey.loadOrCreate(EngineHome.gameDir().resolve("config").resolve("yumoai-node.key"));
            }
            return key;
        }
    }

    /** 当前模型的身份串（{@code 文件名|字节数|短哈希}），算一次缓存起来。 */
    public static String modelIdentity() {
        String id = modelId;
        Path p = EngineHome.modelPath();
        String stamp = p == null ? "none" : p.toAbsolutePath() + "@" + sizeOrZero(p);
        if (id != null && stamp.equals(modelIdStamp)) {
            return id;
        }
        synchronized (RuntimeLog.lock()) {
            if (modelId == null || !stamp.equals(modelIdStamp)) {
                modelId = ModelIdentity.compute(p, EngineHome.gameDir().resolve("config").resolve("yumoai-model.id"));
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
        long t = EngineProcessController.startedAtMs();
        return t == 0L ? -1L : (System.currentTimeMillis() - t) / 1000L;
    }
}
