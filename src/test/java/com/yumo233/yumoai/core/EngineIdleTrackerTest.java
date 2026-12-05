package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 空闲自动停的纯逻辑单测（门禁 E2）：不碰 Minecraft。 */
class EngineIdleTrackerTest {

    private static final long MINUTE = 60_000L;

    @Test
    void boundaryIsInclusive() {
        EngineIdleTracker tracker = new EngineIdleTracker();
        long now = 1_000L;
        tracker.markActivity(now);

        // 差一毫秒不到阈值：不能停
        assertFalse(tracker.shouldStop(now + 10 * MINUTE - 1, 10 * MINUTE));
        // 正好到阈值：要停
        assertTrue(tracker.shouldStop(now + 10 * MINUTE, 10 * MINUTE));
    }

    @Test
    void zeroOrNegativeMinutesDisableAutoStop() {
        EngineIdleTracker tracker = new EngineIdleTracker();
        long now = 100L;
        tracker.markActivity(now);

        assertFalse(tracker.shouldStop(now + 60 * MINUTE, 0));
        assertFalse(tracker.shouldStop(now + 60 * MINUTE, -1));
    }

    @Test
    void neverArmedTrackerNeverStops() {
        EngineIdleTracker tracker = new EngineIdleTracker();
        assertFalse(tracker.shouldStop(24 * 3600 * 1000L, 10 * MINUTE));
    }

    @Test
    void inFlightRequestBlocksIdleStop() {
        EngineIdleTracker tracker = new EngineIdleTracker();
        long now = 1_000L;
        tracker.markActivity(now);
        tracker.requestStarted(now + 5 * MINUTE);

        // 请求挂着，哪怕过了 25 分钟也不能停
        assertFalse(tracker.shouldStop(now + 25 * MINUTE, 10 * MINUTE));

        tracker.requestFinished(now + 26 * MINUTE);
        // 结束后重新计时，还要再等 10 分钟
        assertFalse(tracker.shouldStop(now + 26 * MINUTE, 10 * MINUTE));
        assertFalse(tracker.shouldStop(now + 35 * MINUTE, 10 * MINUTE));
        assertTrue(tracker.shouldStop(now + 36 * MINUTE, 10 * MINUTE));
    }

    @Test
    void requestFinishedCanNotUnderflow() {
        EngineIdleTracker tracker = new EngineIdleTracker();
        tracker.requestFinished(1L);
        tracker.requestFinished(2L);
        assertEquals(0, tracker.inFlight());
    }

    @Test
    void markActivityResetsTheIdleWindow() {
        EngineIdleTracker tracker = new EngineIdleTracker();
        long now = 1_000L;
        tracker.markActivity(now);
        // 第 9 分钟又有动静（比如按 V 打开面板）
        tracker.markActivity(now + 9 * MINUTE);

        assertFalse(tracker.shouldStop(now + 18 * MINUTE, 10 * MINUTE));
        assertTrue(tracker.shouldStop(now + 19 * MINUTE, 10 * MINUTE));
    }
}
