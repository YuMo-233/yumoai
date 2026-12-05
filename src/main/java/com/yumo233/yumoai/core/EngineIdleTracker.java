package com.yumo233.yumoai.core;

/**
 * 引擎空闲自动停的判定逻辑：纯计算，不碰 Minecraft，方便单测（门禁 E2）。
 *
 * <p>「有请求在飞」时一律不许停，避免把说到一半的对话连引擎一起收了。</p>
 */
public final class EngineIdleTracker {

    /** 最后一次「有用」的时间戳：引擎就绪记一次，每个请求开始 / 结束再各记一次。 */
    private long lastActivityMs;

    /** 正在跑的请求数，只加到正数、减不下溢。 */
    private int inFlight;

    /** 引擎就绪：从这里开始计空闲。 */
    public synchronized void markActivity(long nowMs) {
        lastActivityMs = nowMs;
    }

    /** 一轮对话开始。 */
    public synchronized void requestStarted(long nowMs) {
        inFlight++;
        lastActivityMs = nowMs;
    }

    /** 一轮对话结束：从这一刻重新计空闲。 */
    public synchronized void requestFinished(long nowMs) {
        if (inFlight > 0) {
            inFlight--;
        }
        lastActivityMs = nowMs;
    }

    /**
     * 现在该不该把引擎停掉。
     *
     * @param nowMs      现在的时间戳（毫秒）
     * @param idleMillis 空闲阈值（毫秒）；{@code <= 0} 表示关闭自动停
     */
    public synchronized boolean shouldStop(long nowMs, long idleMillis) {
        if (idleMillis <= 0) {
            return false;
        }
        if (lastActivityMs <= 0) {
            return false;
        }
        if (inFlight > 0) {
            return false;
        }
        return nowMs - lastActivityMs >= idleMillis;
    }

    /** 正在跑的请求数（测试用）。 */
    public synchronized int inFlight() {
        return inFlight;
    }
}
