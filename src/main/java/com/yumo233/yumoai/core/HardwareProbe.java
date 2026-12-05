package com.yumo233.yumoai.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;

import net.neoforged.fml.loading.FMLPaths;

/**
 * 首次启动时探测本机硬件（显存 / 内存 / 逻辑核），只探一次，结果缓存在内存。
 *
 * <p>探测顺序，前一个成功就不往后走：</p>
 * <ol>
 *   <li>{@code bin/llama-server.exe --list-devices} —— 引擎自带，报的是真实显存，最可信；</li>
 *   <li>{@code nvidia-smi --query-gpu=memory.total,name}；</li>
 *   <li>注册表 {@code HardwareInformation.qwMemorySize}（REG_QWORD，字节）；</li>
 *   <li>WMI {@code Win32_VideoController.AdapterRAM} —— 32 位字段，6 GB 卡会报成 4 GB，
 *       来源记 {@code wmi-suspect}，只许判到「自用开、共享关」档。</li>
 * </ol>
 *
 * <p>任何一个外部进程最多等 {@link #STEP_TIMEOUT_SECONDS} 秒，超时就当该步失败往下走；
 * 任何异常都只记日志，不许抛到启动流程里。全部失败时 {@code source = "none"}、显存记 0。</p>
 */
public final class HardwareProbe {

    /**
     * 一次探测的结果。
     *
     * @param deviceName 设备名，探不到时为空串
     * @param vramTotalMb 显存总量（MB），探不到时为 0
     * @param vramFreeMb  显存空闲（MB），来源报不出时为 -1
     * @param ramTotalMb  物理内存总量（MB），读不到时为 -1
     * @param logicalCores 逻辑核数
     * @param source      来源：{@code llama-server} / {@code nvidia-smi} / {@code registry} /
     *                    {@code wmi-suspect} / {@code none}
     */
    public record ProbeResult(String deviceName, int vramTotalMb, int vramFreeMb,
                              long ramTotalMb, int logicalCores, String source) {
    }

    /** {@code llama-server --list-devices} 的设备行，如 {@code CUDA0: NVIDIA ... (6140 MiB, 5073 MiB free)}。 */
    private static final Pattern DEVICE_LINE =
            Pattern.compile("^\\s*(\\w+):\\s+(.+?)\\s+\\((\\d+)\\s*MiB,\\s*(\\d+)\\s*MiB free\\)\\s*$");

    /** 显示适配器类注册表键，里面每个子键（0000、0001…）对应一块显卡。 */
    private static final String GPU_CLASS_KEY =
            "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Class\\{4d36e968-e325-11ce-bfc1-08002be10318}";

    /** 每个外部进程最多等这么久，超时就当失败，不能卡住客户端启动。 */
    private static final long STEP_TIMEOUT_SECONDS = 5L;

    /** nvidia-smi 不在 PATH 时的常见位置。 */
    private static final List<String> NVIDIA_SMI_CANDIDATES = List.of(
            "nvidia-smi",
            "C:\\Windows\\System32\\nvidia-smi.exe",
            "C:\\Program Files\\NVIDIA Corporation\\NVSMI\\nvidia-smi.exe");

    private static volatile ProbeResult cached;

    private HardwareProbe() {
    }

    /** 探测一次（结果缓存在内存，重复调用不再跑外部进程）。永不抛异常。 */
    public static ProbeResult probe() {
        ProbeResult r = cached;
        if (r != null) {
            return r;
        }
        synchronized (HardwareProbe.class) {
            if (cached == null) {
                cached = doProbe();
            }
            return cached;
        }
    }

    // ------------------------------------------------------------------ 探测主流程

    private static ProbeResult doProbe() {
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        long ramMb = totalRamMb();

        ProbeResult fromEngine = probeByLlamaServer(cores, ramMb);
        if (fromEngine != null) {
            return fromEngine;
        }
        ProbeResult fromSmi = probeByNvidiaSmi(cores, ramMb);
        if (fromSmi != null) {
            return fromSmi;
        }
        ProbeResult fromRegistry = probeByRegistry(cores, ramMb);
        if (fromRegistry != null) {
            return fromRegistry;
        }
        ProbeResult fromWmi = probeByWmi(cores, ramMb);
        if (fromWmi != null) {
            return fromWmi;
        }
        log("所有探测方式都失败，按最低档处理");
        return new ProbeResult("", 0, 0, ramMb, cores, "none");
    }

    /** 第一步：引擎自带探测，最可信。 */
    private static ProbeResult probeByLlamaServer(int cores, long ramMb) {
        Path exe = EnginePaths.resolveExe(engineHome());
        if (!Files.isRegularFile(exe)) {
            log("没有 {}，跳过 llama-server 探测", exe.toAbsolutePath());
            return null;
        }
        String out = runCapture(List.of(exe.toAbsolutePath().toString(), "--list-devices"), exe.getParent());
        if (out == null) {
            return null;
        }
        String device = null;
        int total = -1;
        int free = -1;
        for (String line : out.split("\\R")) {
            Matcher m = DEVICE_LINE.matcher(line);
            if (!m.matches()) {
                continue;
            }
            if (!m.group(1).toUpperCase(Locale.ROOT).startsWith("CUDA")) {
                continue;
            }
            device = m.group(2).trim();
            total = parseInt(m.group(3));
            free = parseInt(m.group(4));
            break;
        }
        if (device == null || total <= 0) {
            log("llama-server 输出里没有 CUDA 设备，继续往下探");
            return null;
        }
        return new ProbeResult(device, total, free, ramMb, cores, "llama-server");
    }

    /** 第二步：NVIDIA 驱动工具。 */
    private static ProbeResult probeByNvidiaSmi(int cores, long ramMb) {
        for (String smi : NVIDIA_SMI_CANDIDATES) {
            String out = runCapture(List.of(smi, "--query-gpu=memory.total,name",
                    "--format=csv,noheader,nounits"), null);
            if (out == null) {
                continue;
            }
            for (String line : out.split("\\R")) {
                String t = line.trim();
                if (t.isEmpty()) {
                    continue;
                }
                String[] parts = t.split(",", 2);
                int mb = parseInt(parts[0]);
                if (mb <= 0) {
                    continue;
                }
                String name = parts.length > 1 && !parts[1].isBlank() ? parts[1].trim() : "NVIDIA GPU";
                return new ProbeResult(name, mb, -1, ramMb, cores, "nvidia-smi");
            }
        }
        return null;
    }

    /** 第三步：显卡驱动注册表，REG_QWORD 单位字节。 */
    private static ProbeResult probeByRegistry(int cores, long ramMb) {
        String out = runCapture(List.of("reg", "query", GPU_CLASS_KEY, "/s", "/v",
                "HardwareInformation.qwMemorySize"), null);
        if (out == null) {
            return null;
        }
        long bestBytes = -1L;
        for (String line : out.split("\\R")) {
            String t = line.trim();
            if (!t.startsWith("HardwareInformation.qwMemorySize")) {
                continue;
            }
            for (String part : t.split("\\s+")) {
                if (part.length() > 2 && (part.startsWith("0x") || part.startsWith("0X"))) {
                    long bytes = parseHexLong(part.substring(2));
                    if (bytes > bestBytes) {
                        bestBytes = bytes;
                    }
                }
            }
        }
        if (bestBytes <= 0L) {
            return null;
        }
        int mb = (int) Math.round(bestBytes / (1024.0 * 1024.0));
        if (mb <= 0) {
            return null;
        }
        return new ProbeResult("显卡（注册表）", mb, -1, ramMb, cores, "registry");
    }

    /** 第四步：WMI 兜底，32 位字段会溢出，来源如实记 {@code wmi-suspect}。 */
    private static ProbeResult probeByWmi(int cores, long ramMb) {
        String out = runCapture(List.of("wmic", "path", "Win32_VideoController", "get", "AdapterRAM",
                "/value"), null);
        if (out == null) {
            return null;
        }
        long bestBytes = -1L;
        for (String line : out.split("\\R")) {
            String t = line.trim();
            if (!t.startsWith("AdapterRAM=")) {
                continue;
            }
            long bytes = parseLong(t.substring("AdapterRAM=".length()).trim());
            if (bytes > bestBytes) {
                bestBytes = bytes;
            }
        }
        if (bestBytes <= 0L) {
            return null;
        }
        int mb = (int) Math.round(bestBytes / (1024.0 * 1024.0));
        if (mb <= 0) {
            return null;
        }
        return new ProbeResult("显卡（WMI）", mb, -1, ramMb, cores, "wmi-suspect");
    }

    // ------------------------------------------------------------------ 环境

    /**
     * 引擎运行目录：统一走 {@link EnginePaths}（{@code YUMOAI_AI_HOME} &gt; 配置 {@code engine.dir} &gt; 默认），
     * 和运行时用的是同一份解析，别再各拼一遍。
     */
    private static Path engineHome() {
        return EnginePaths.resolveHome(safeGameDir(), YumoAiConfig.engineDir(),
                System.getenv(EnginePaths.ENV_HOME));
    }

    /**
     * 游戏目录。FMLPaths 还没就绪时返回 {@code null}，{@link EnginePaths} 会退回当前工作目录，绝不抛。
     */
    private static Path safeGameDir() {
        try {
            return FMLPaths.GAMEDIR.get().toAbsolutePath().normalize();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 物理内存总量（MB）。读不到返回 -1。 */
    private static long totalRamMb() {
        try {
            java.lang.management.OperatingSystemMXBean bean =
                    java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean os) {
                long bytes = os.getTotalMemorySize();
                if (bytes > 0L) {
                    return bytes / (1024L * 1024L);
                }
            }
        } catch (Throwable t) {
            log("读总内存失败：{}", t.toString());
        }
        return -1L;
    }

    // ------------------------------------------------------------------ 外部进程

    /**
     * 跑一个外部命令并把合并后的输出读回来。
     *
     * <p>输出读取放在 daemon 线程里：就算进程卡死、超时被杀，读线程也不会拖住调用方。
     * 超时、启动失败一律返回 {@code null}，不抛异常。</p>
     */
    private static String runCapture(List<String> cmd, Path workDir) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            if (workDir != null && Files.isDirectory(workDir)) {
                pb.directory(workDir.toFile());
            }
            p = pb.start();
            final Process proc = p;
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(() -> {
                try (InputStream in = proc.getInputStream()) {
                    sb.append(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                } catch (IOException ignored) {
                    // 进程被杀时流会提前关闭，正常现象。
                }
            }, "yumoai-hw-probe-read");
            reader.setDaemon(true);
            reader.start();

            if (!p.waitFor(STEP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                log("探测命令超时（{} 秒）：{}", STEP_TIMEOUT_SECONDS, String.join(" ", cmd));
                return null;
            }
            reader.join(1000L);
            return sb.toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log("探测命令失败：{}（{}）", String.join(" ", cmd), e.toString());
            return null;
        } finally {
            if (p != null && p.isAlive()) {
                p.destroyForcibly();
            }
        }
    }

    // ------------------------------------------------------------------ 小工具

    private static int parseInt(String s) {
        if (s == null) {
            return -1;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static long parseLong(String s) {
        if (s == null) {
            return -1L;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static long parseHexLong(String s) {
        try {
            return Long.parseLong(s.trim(), 16);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static void log(String fmt, Object... args) {
        try {
            YumoAiMod.LOGGER.info("[yumoai-ai] 硬件探测：" + fmt, args);
        } catch (Throwable ignored) {
            // 日志系统还没起来也不影响探测。
        }
    }
}
