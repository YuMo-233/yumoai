package com.yumo233.yumoai.ui;

import java.util.Arrays;

/** 只保存音量，按真实时间滚动，帧率不会改变波形速度。 */
final class VoiceWaveform {
    private static final int INTERVAL_MS = 35;
    private final float[] levels = new float[256];
    private int cursor;
    private long last = -1;

    void reset() {
        Arrays.fill(levels, 0);
        cursor = 0;
        last = -1;
    }

    void sample(long now, float level) {
        if (last < 0) last = now;
        long ticks = Math.max(0, (now - last) / INTERVAL_MS);
        last += ticks * INTERVAL_MS;
        for (long i = 0; i < Math.min(ticks, levels.length); i++) {
            cursor = (cursor + 1) % levels.length;
            levels[cursor] = 0;
        }
        if (Float.isFinite(level)) levels[cursor] = Math.max(levels[cursor], Math.clamp(level, 0f, 1f));
    }

    void paint(java.awt.Graphics2D g, int w, int h, int pixelsWide, int pixelsHigh, int ink) {
        g.setComposite(java.awt.AlphaComposite.Clear);
        g.fillRect(0, 0, pixelsWide, pixelsHigh);
        g.scale((double) pixelsWide / w, (double) pixelsHigh / h);
        g.setComposite(java.awt.AlphaComposite.SrcOver);
        g.setColor(new java.awt.Color((ink & 0xffffff) | 0x51000000, true));
        for (int x = w - 5, age = 0; x >= 3; x -= 4) {
            int bar = height(age++, h - 4);
            g.fillRoundRect(x, (h - bar) / 2, 2, bar, 2, 2);
        }
    }

    int height(int age, int limit) {
        if (age >= levels.length || limit <= 1) return 1;
        float amplitude = levels[Math.floorMod(cursor - age, levels.length)];
        // 麦克风正常说话远低于满量程，压低底噪，再拉开轻声与重音。
        double strength = Math.sqrt(Math.clamp((amplitude - 0.008) / 0.38, 0.0, 1.0));
        return 1 + (int) Math.round((limit - 1) * strength);
    }
}
