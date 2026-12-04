package com.yumo233.yumoai.core;

/**
 * 硬件探测结果 → 三个默认值（自用引擎 / 共享 / 并发槽）的档位判定。
 *
 * <p>纯函数：不吃 IO、不碰配置，单测直接喂 {@link HardwareProbe.ProbeResult} 就行。
 * 档位表与 ADR 决定 6 一致：</p>
 *
 * <table>
 *   <caption>显存档位</caption>
 *   <tr><th>显存</th><th>autoStart</th><th>share.enabled</th><th>maxSlots</th></tr>
 *   <tr><td>≥ 8192 MB</td><td>true</td><td>true</td><td>2</td></tr>
 *   <tr><td>6144–8191 MB</td><td>true</td><td>true</td><td>1</td></tr>
 *   <tr><td>4096–6143 MB</td><td>true</td><td>false</td><td>1</td></tr>
 *   <tr><td>&lt; 4096 MB 或无 CUDA 设备</td><td>false</td><td>false</td><td>1</td></tr>
 * </table>
 *
 * <p>附加条件：总内存 &lt; 12288 MB 或逻辑核 &lt; 8 时，{@code share.enabled} 一律降为 false
 * （其余不变）。理由：内存不够的机器当节点只会把双方都拖卡。</p>
 *
 * <p>WMI 来源（{@code wmi-suspect}）的显存是 32 位溢出值，只能当「≥ 4096 不确定」用：
 * 允许判到「自用开、共享关」档，<b>永远不许</b>凭它判 {@code share.enabled = true}。</p>
 */
public final class HardwarePreset {

    /** 高档下限：≥ 此值开两个共享槽。 */
    public static final int VRAM_HIGH_MB = 8192;
    /** 中档下限：≥ 此值开一个共享槽。 */
    public static final int VRAM_MID_MB = 6144;
    /** 低档下限：≥ 此值能自用，但不能共享。 */
    public static final int VRAM_LOW_MB = 4096;
    /** 共享附加条件：总内存下限（MB）。 */
    public static final long RAM_MIN_MB = 12288L;
    /** 共享附加条件：逻辑核下限。 */
    public static final int CORES_MIN = 8;

    /**
     * 判定结果。
     *
     * @param engineAutoStart 默认是否自动拉起本地引擎
     * @param shareEnabled    默认是否共享算力
     * @param shareSlots      共享并发槽（1-4）
     */
    public record Preset(boolean engineAutoStart, boolean shareEnabled, int shareSlots) {
    }

    private HardwarePreset() {
    }

    /** 按探测结果判定档位。任何异常输入都回落到最低档。 */
    public static Preset decide(HardwareProbe.ProbeResult r) {
        if (r == null) {
            return new Preset(false, false, 1);
        }
        String source = r.source() == null ? "" : r.source();

        // WMI 的 AdapterRAM 是 32 位字段，6 GB 卡实测报成 4 GB（4293918720 溢出）。
        // 只能判到「自用开、共享关」，绝不允许凭它开共享。
        if ("wmi-suspect".equals(source)) {
            return new Preset(true, false, 1);
        }

        int vram = r.vramTotalMb();
        boolean autoStart;
        boolean share;
        int slots;
        if (vram >= VRAM_HIGH_MB) {
            autoStart = true;
            share = true;
            slots = 2;
        } else if (vram >= VRAM_MID_MB) {
            autoStart = true;
            share = true;
            slots = 1;
        } else if (vram >= VRAM_LOW_MB) {
            autoStart = true;
            share = false;
            slots = 1;
        } else {
            autoStart = false;
            share = false;
            slots = 1;
        }

        // 内存或核数不够的机器不当节点，其余不变。
        if (r.ramTotalMb() < RAM_MIN_MB || r.logicalCores() < CORES_MIN) {
            share = false;
        }
        return new Preset(autoStart, share, slots);
    }
}
