package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class VoiceWaveformTest {
    @Test void transparentBarsScrollAndEraseAtThreeScales() {
        for (int scale = 1; scale <= 3; scale++) {
            var wave = new VoiceWaveform();
            var image = new java.awt.image.BufferedImage(180 * scale, 24 * scale, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int tick = 0; tick < 3; tick++) {
                wave.sample(tick * 35, tick == 0 ? 1 : 0);
                var g = image.createGraphics();
                try {
                    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                    wave.paint(g, 180, 24, image.getWidth(), image.getHeight(), 0);
                } finally {
                    g.dispose();
                }
                int x = (176 - tick * 4) * scale;
                int alpha = image.getRGB(x, 4 * scale) >>> 24;
                assertTrue(alpha > 0 && alpha < 128);
                assertEquals(0, image.getRGB(x, 0));
                if (tick > 0) assertEquals(0, image.getRGB(176 * scale, 4 * scale));
                assertTrue((image.getRGB(12 * scale, 11 * scale) >>> 24) > 0);
            }
        }
    }

    @Test void volumeDrivesBarsAndSilenceReturnsToBaseline() {
        var wave = new VoiceWaveform();
        wave.sample(0, 0);
        assertEquals(1, wave.height(0, 20));
        wave.sample(35, 0.055f);
        wave.sample(70, 1);
        wave.sample(72, 0);
        assertEquals(20, wave.height(0, 20));
        assertTrue(wave.height(1, 20) > 1 && wave.height(1, 20) < 20);
        wave.sample(140, 0);
        assertEquals(1, wave.height(0, 20));
        assertEquals(20, wave.height(2, 20));
        wave.sample(50000, 0);
        assertEquals(1, wave.height(2, 20));
        wave.sample(50035, 1);
        wave.reset();
        assertEquals(1, wave.height(0, 20));
    }
}
