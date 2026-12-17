package com.yumo233.yumoai.core;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;

/**
 * 引擎空闲自动停：每 tick 节流判空闲、请求计数、空闲停用标记与再次使用时唤醒。
 */
final class EngineIdleController {
    /** 空闲自动停的计时器：引擎就绪、对话开始、对话结束都会刷新它。 */
    private static final EngineIdleTracker IDLE = new EngineIdleTracker();

    /** 上一次空闲检查的时间，tick 里拿它做 1 秒节流。 */
    private static volatile long lastIdleCheckMs;

    /** 这次 STOPPED 是不是「空闲自动停」造成的：HUD 靠它区分「空闲已停」和「已停止」。 */
    private static volatile boolean idleStopped;

    /**
     * 空闲自动停：客户端每 tick 调一次，内部最多每秒查一回。
     *
     * <p>「无请求窗口」从引擎就绪或上一轮对话结束时算起；超过 {@code [engine] idleMinutes}
     * 分钟就收掉 llama-server，把 ~1.7GB 显存/内存还回去。下次用（按 V、发消息、{@code /yumoai on}）
     * 走原来的 {@link EngineProcessController#ensureStarted} 路径重新拉起。</p>
     */
    public static void tickIdle() {
        if (EngineProcessController.state() != YumoAiRuntime.State.READY) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastIdleCheckMs < 1000L) {
            return;
        }
        lastIdleCheckMs = now;
        int minutes = YumoAiConfig.engineIdleMinutes();
        if (IDLE.shouldStop(now, minutes * 60_000L)) {
            EngineProcessController.close("引擎空闲 " + minutes + " 分钟无请求，已自动关闭（下次用时会自动重启）", true);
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
     * <p>走的是原来的 {@link EngineProcessController#ensureStarted} 路径，不另起一条启动逻辑；手动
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
        EngineProcessController.ensureStarted(() -> { },
                err -> YumoAiMod.LOGGER.warn("[yumoai-ai] 空闲后重启引擎失败：{}", err));
    }

    /** 引擎起停时同步「这次是不是空闲自动停的」。 */
    static void setStopped(boolean v) {
        idleStopped = v;
    }

    /** 引擎就绪时刷新空闲计时。 */
    static void markActivity(long now) {
        IDLE.markActivity(now);
    }
}
