package com.yumo233.yumoai.ui;

/** 跟踪滚动目标而非仍在缓动的显示位置。只给框架合法的终点，避免越界回弹。 */
final class TranscriptScroll {
    private static final double EPSILON = 0.5;
    private boolean following = true;
    private double lastTarget = Double.NaN;
    private double lastBottom;

    boolean following() {
        return following;
    }

    void follow() {
        following = true;
        lastTarget = Double.NaN;
    }

    double update(double content, double viewport, double target, boolean dragging) {
        if (viewport <= 0) return target;
        double bottom = Math.max(0, content - viewport);
        double clamped = Math.clamp(target, 0, bottom);
        if (dragging || (!Double.isNaN(lastTarget) && clamped < Math.min(lastTarget, bottom) - EPSILON)) {
            following = false;
        } else if (!following && clamped > lastTarget + EPSILON
                && clamped >= Math.min(lastBottom, bottom) - EPSILON) {
            following = true;
        } else if (!dragging && clamped >= bottom - EPSILON) {
            following = true;
        }
        lastBottom = bottom;
        lastTarget = following ? bottom : clamped;
        return following && Math.abs(clamped - bottom) > EPSILON ? bottom : target;
    }
}
