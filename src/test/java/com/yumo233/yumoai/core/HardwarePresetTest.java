package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link HardwarePreset#decide} 的档位判定：把工单上的表逐行喂进去，断言三个值。
 *
 * <p>纯函数，不碰配置、不启动游戏、不跑外部进程。</p>
 */
class HardwarePresetTest {

    /** 内存和核数都够 8 GB 档的机器，用来隔离「显存」这一个变量。 */
    private static final long RAM_OK_MB = 32768L;
    private static final int CORES_OK = 16;

    private static HardwareProbe.ProbeResult probe(String source, int vramMb, long ramMb, int cores) {
        return new HardwareProbe.ProbeResult("测试显卡", vramMb, vramMb / 2, ramMb, cores, source);
    }

    private static HardwareProbe.ProbeResult engine(int vramMb) {
        return probe("llama-server", vramMb, RAM_OK_MB, CORES_OK);
    }

    private static void assertPreset(HardwarePreset.Preset p, boolean autoStart, boolean share, int slots) {
        assertEquals(autoStart, p.engineAutoStart(), "engineAutoStart");
        assertEquals(share, p.shareEnabled(), "shareEnabled");
        assertEquals(slots, p.shareSlots(), "shareSlots");
    }

    // ------------------------------------------------------------------ 显存档位

    @Test
    @DisplayName("8192 MB 及以上：自用开、共享开、两槽")
    void vramHighGetsTwoSlots() {
        assertPreset(HardwarePreset.decide(engine(8192)), true, true, 2);
        assertPreset(HardwarePreset.decide(engine(12288)), true, true, 2);
        assertPreset(HardwarePreset.decide(engine(24576)), true, true, 2);
    }

    @Test
    @DisplayName("6144-8191 MB：自用开、共享开、一槽")
    void vramMidGetsOneSlot() {
        assertPreset(HardwarePreset.decide(engine(6144)), true, true, 1);
        assertPreset(HardwarePreset.decide(engine(6145)), true, true, 1);
        assertPreset(HardwarePreset.decide(engine(8191)), true, true, 1);
    }

    @Test
    @DisplayName("4096-6143 MB：自用开、共享关、一槽")
    void vramLowNoShare() {
        assertPreset(HardwarePreset.decide(engine(4096)), true, false, 1);
        assertPreset(HardwarePreset.decide(engine(4097)), true, false, 1);
        assertPreset(HardwarePreset.decide(engine(6143)), true, false, 1);
    }

    @Test
    @DisplayName("低于 4096 MB 或探不到：自用关、共享关、一槽")
    void vramTooLowOrNone() {
        assertPreset(HardwarePreset.decide(engine(4095)), false, false, 1);
        assertPreset(HardwarePreset.decide(engine(3000)), false, false, 1);
        assertPreset(HardwarePreset.decide(engine(0)), false, false, 1);
        assertPreset(HardwarePreset.decide(probe("none", 0, RAM_OK_MB, CORES_OK)), false, false, 1);
    }

    // ------------------------------------------------------------------ WMI 兜底

    @Test
    @DisplayName("wmi-suspect 只判到自用开、共享关，绝不分享")
    void wmiSuspectNeverShares() {
        // 本机实测：6141 MB 的卡被 WMI 报成 4293918720 字节 ≈ 4094 MB。
        assertPreset(HardwarePreset.decide(probe("wmi-suspect", 4094, RAM_OK_MB, CORES_OK)), true, false, 1);
        // 就算 WMI 报出很大的数也不许开共享。
        for (int vram : new int[] {0, 1024, 4096, 8192, 16384, 4094}) {
            HardwarePreset.Preset p = HardwarePreset.decide(probe("wmi-suspect", vram, RAM_OK_MB, CORES_OK));
            assertFalse(p.shareEnabled(), "wmi-suspect 的显存 " + vram + " MB 不许判共享");
        }
    }

    // ------------------------------------------------------------------ 附加条件

    @Test
    @DisplayName("总内存 8192 MB 时，显存再大也不分享")
    void lowRamBlocksShare() {
        HardwarePreset.Preset p = HardwarePreset.decide(probe("llama-server", 8192, 8192L, CORES_OK));
        assertPreset(p, true, false, 2);
        assertPreset(HardwarePreset.decide(probe("llama-server", 6144, 8192L, CORES_OK)), true, false, 1);
    }

    @Test
    @DisplayName("逻辑核 4 时，显存再大也不分享")
    void lowCoresBlockShare() {
        HardwarePreset.Preset p = HardwarePreset.decide(probe("llama-server", 8192, RAM_OK_MB, 4));
        assertPreset(p, true, false, 2);
        assertPreset(HardwarePreset.decide(probe("llama-server", 6144, RAM_OK_MB, 4)), true, false, 1);
    }

    @Test
    @DisplayName("内存和核数都刚好到线就照常判")
    void exactlyAtThresholdsStillShares() {
        assertPreset(HardwarePreset.decide(probe("llama-server", 8192, 12288L, 8)), true, true, 2);
        assertPreset(HardwarePreset.decide(probe("llama-server", 6144, 12288L, 8)), true, true, 1);
    }

    @Test
    @DisplayName("内存读不到（-1）当不够用，不分享")
    void unknownRamBlocksShare() {
        HardwarePreset.Preset p = HardwarePreset.decide(probe("llama-server", 8192, -1L, CORES_OK));
        assertTrue(p.engineAutoStart());
        assertFalse(p.shareEnabled());
    }

    @Test
    @DisplayName("null 输入回落到最低档")
    void nullInputFallsBack() {
        assertPreset(HardwarePreset.decide(null), false, false, 1);
    }
}