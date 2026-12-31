package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class VoiceWaveformTest {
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
