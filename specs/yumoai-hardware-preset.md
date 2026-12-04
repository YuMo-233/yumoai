# 工单：yumoai 按硬件自动决定是否共享算力

对应 ADR：`docs/adr/0001-distributed-inference.md`（决定 6：共享默认值按硬件自动决定）
依赖：无。本单是「多人共享推理」的前置，先做这一件，独立可验收。

## 要做什么

首次启动时探测本机硬件，按固定档位决定两个开关的默认值，写进客户端配置；
之后以配置为准，不再覆盖玩家手改的值。同时给一条 `/yumoai hardware` 指令，
把「探到了什么、据此判成什么、依据来自哪个来源」打印出来——没有这条指令，出问题没法查。

## 档位（与 ADR 一致）

| 显存 | `engine.autoStart` | `share.enabled` | `share.maxSlots` |
|---|---|---|---|
| ≥ 8192 MB | true | true | 2 |
| 6144–8191 MB | true | true | 1 |
| 4096–6143 MB | true | false | 1 |
| < 4096 MB 或无 CUDA 设备 | false | false | 1 |

附加条件：总内存 < 12288 MB 或逻辑核 < 8 时，`share.enabled` 一律降为 false（其余不变）。
理由：没有独显/内存不够的机器当节点，只会把双方都拖卡。

## 探测顺序（前一个成功就不往后走）

1. `bin/llama-server.exe --list-devices`
   实测输出形如 `  CUDA0: NVIDIA GeForce RTX 4050 Laptop GPU (6140 MiB, 5073 MiB free)`。
   正则建议：`^\s*(\w+):\s+(.+?)\s+\((\d+)\s*MiB,\s*(\d+)\s*MiB free\)`。
   source 记 `llama-server`。设备名取第一个 CUDA 设备。
2. `nvidia-smi --query-gpu=memory.total --format=csv,noheader,nounits`（单位 MiB）。source 记 `nvidia-smi`。
3. 注册表 `HKLM\SYSTEM\CurrentControlSet\Control\Class\{4d36e968-e325-11ce-bfc1-08002be10318}\<子键>\HardwareInformation.qwMemorySize`（REG_QWORD，字节）。source 记 `registry`。用 `reg query` 读，不引 JNA。
4. WMI `Win32_VideoController | AdapterRAM`。**这是 32 位字段，会把 6 GB 报成 4 GB（本机实测 `4293918720`）**，
   所以 source 必须记 `wmi-suspect`，且判定时把该值视为「≥ 4096 不确定」：
   只允许它把机器判到 `engine.autoStart=true / share.enabled=false` 这一档，**绝不允许**凭它判 `share.enabled=true`。

全部失败：`vramTotalMb = 0`，source 记 `none`，两个开关都按最低档（false/false）。任何一步异常都不许抛出到启动流程，
只记日志。

## 实现要点

- 新增 `com.yumo233.yumoai.core.HardwareProbe`：
  `record ProbeResult(String deviceName, int vramTotalMb, int vramFreeMb, long ramTotalMb, int logicalCores, String source)`
  - `static ProbeResult probe()`：执行上面的探测，结果缓存在内存。
  - 探测耗时必须有上限：每个外部进程 5 秒超时，超时就当该步失败往下走（不能卡启动）。
- 新增 `com.yumo233.yumoai.core.HardwarePreset`：
  `static Preset decide(ProbeResult r)`，`record Preset(boolean engineAutoStart, boolean shareEnabled, int shareSlots)`。
  纯函数，不吃 IO，便于单测。
- `YumoAiConfig` 新增客户端配置项（`b.push("hardware")`）：
  - `probed`（boolean，默认 false）
  - `vramTotalMb`（int，默认 0，范围 0..262144）
  - `source`（string，默认 `""`）
  并新增 `b.push("share")`：`enabled`（默认 false）、`maxSlots`（默认 1，范围 1..4）。
  **不要新增共享端口**：共享时是同一个 llama-server 进程，只是把 `--host 127.0.0.1` 换成 `0.0.0.0`
  并加上 `--api-key`（本机自用也带同一把 key），端口仍用 `engine.port`。开第二个进程要双份显存，不行。
  注意：`share.*` 本单只需要「存在且能被写入/读到」，真正开启监听是下一张单的事。
- 应用时机：配置加载完成后（`ModConfigEvent.Loading` 之后、首次用到之前），若 `hardware.probed == false`：
  调 `HardwareProbe.probe()` → `HardwarePreset.decide()` → 用 `ConfigValue#set(...)` 写入
  `engine.autoStart` / `share.enabled` / `share.maxSlots` / `hardware.probed=true` / `hardware.vramTotalMb` / `hardware.source`
  → 存盘。**只在 `probed == false` 时写**，手改过的配置重启不许被覆盖。
- 新增客户端指令 `/yumoai hardware`：打印 device 名、显存总量/空闲、总内存、逻辑核、来源、判定结果三行。
  走现有的指令注册方式（`command/` 包），不许新增服务端依赖。
- 探测失败、`bin/` 缺失、进程超时、解析不出数字，都必须安然降级，不允许 NPE、不允许卡住客户端启动。

## 门禁（每条都要能跑出结果）

- H1 本机 `/yumoai hardware` 输出里 `vramTotalMb` 落在 5800–6500，`source` 为 `llama-server`；
  若某台机器第一步失败，`source` 必须如实是 `nvidia-smi` / `registry` / `wmi-suspect`，不许硬写成 `llama-server`。
- H2 单元测试覆盖 `HardwarePreset.decide()` 六种输入：8192+/6144/4096/3000/0、以及 `wmi-suspect` 来源；
  断言与上表完全一致，且 `wmi-suspect` 永远不产生 `shareEnabled=true`。
- H3 单元测试：总内存 8192 或逻辑核 4 时，即使显存 8 GB 也是 `shareEnabled=false`。
- H4 删掉 `run/config/yumoai-client.toml` 后启动，配置文件里 `engine.autoStart`、`share.enabled`、
  `share.maxSlots`、`hardware.probed=true` 与 `decide()` 结果一致（截图或贴文本）。
- H5 手改 `share.maxSlots=3` 后重启，值仍是 3（`probed=true` 时不再覆盖）。
- H6 把 `bin/llama-server.exe` 临时改名后启动，不崩、不卡（启动到主界面耗时与平时差 < 2 秒），
  `/yumoai hardware` 的 source 变成 `nvidia-smi` 或更低档并如实显示。
- H7 `./gradlew build` 与 `./gradlew runData` 均 SUCCESSFUL；jar 内 `META-INF/jarjar/` 条目数与基线一致（26）。
- H8 yumoai 原有门禁（HUD H1–H8 里与 HUD 无关的 C1–C5 等）不回退：至少复跑 `runClient` 启动无崩溃、无 crash-report 新增。

## 交付物

- 代码：`core/HardwareProbe.java`、`core/HardwarePreset.java`、`config/YumoAiConfig.java`（改动）、`command/`（新增 `/yumoai hardware`）
- 单测：`src/test/java/.../HardwarePresetTest.java`
- 报告：探测实测输出原文、各门禁运行结果、改了哪些文件
- 分支 `YuMo/yumoai-hardware-preset`，PR 交我合并；本仓库默认分支是 **`main`**（不是 master）

## 环境

- 客户端测试端口 **25611**（25600–25609 已被占用，25602 是主人的开发客户端，绝对不许动）
- 开游戏窗口前必须走机器闸：`C:\Users\Administrator\.orca\bots\bot\bin\mcgate.cmd acquire --holder yumoai-hardware --kind visual --hold 20`，用完 `release --kind visual`
- 本机实测参考：RTX 4050 Laptop GPU（6141 MiB / 5073 MiB free），i5-13500HX 14 核 20 线程，内存 15.7 GB
