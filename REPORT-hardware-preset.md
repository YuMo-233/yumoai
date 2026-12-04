# 按硬件自动决定是否共享算力（Item #59）

> 仓库：`YuMo-233/yumoai` ／ worktree `C:\Users\Administrator\orca\workspaces\yumoai\seadevil`
> 分支：`YuMo/yumoai-hardware-preset`（基于 `main`）
> 采样：2026-12-04，Windows 11 + Git Bash + JDK 21
> 环境：Minecraft 1.21.1 / NeoForge 21.1.268 / ModDevGradle 2.0.149
> 依赖：ApricityUI 1.3.2（客户端必需）、anthropic-java 3.16.0（jarJar 内嵌）

## 一句话

首次启动探一次本机显卡，按档位把「要不要自动起引擎、要不要把算力共享出去、允许几个并发」写成默认值；
探过就把 `hardware.probed` 置 true，以后手改的值重启也不会被覆盖。

## 怎么用

装上就有默认值，不用配置：

- 想看探到了什么：游戏里敲 `/yumoai hardware`，聊天栏出三行——硬件、来源、判定（判定值与当前配置值并列摆着）。
- 想重新探一次：把配置里 `[hardware] probed` 改回 `false` 再重启。
- 想自己说了算：探过之后直接改 `[engine] autoStart`、`[share] enabled`、`[share] maxSlots`，重启不会被改回去。

档位表：

| 显存总量 | 自动起引擎 | 共享算力 | 并发槽 |
|---|---|---|---|
| ≥ 8192 MB | 开 | 开 | 2 |
| 6144–8191 MB | 开 | 开 | 1 |
| 4096–6143 MB | 开 | 关 | 1 |
| < 4096 MB 或探不到 | 关 | 关 | 1 |

另外两条压条：总内存不到 12 GB、或逻辑核不到 8 个，就算显存再大也只判到「共享关」——
共享要同时伺候别人的请求，内存和核数跟不上，开了只会一起卡。

## 1. 为什么要做

分布式推理（`docs/adr/0001-distributed-inference.md`）里，玩家之间互相借算力是核心玩法，
但「默认把算力共享出去」对硬件不够的机器是灾难：4B Q4_K_M 跑 8K 上下文吃 4.1–4.3 GB 显存，
MC 客户端自己还要 1–2 GB，一台 6 GB 显存的笔记本开共享就是自己先卡死。

所以默认值不能写死，得看机器。看机器就得探，探就得在「启动流程里跑外部进程」和「别把启动搞崩」之间找平衡。

约束是三条：

1. 探测不能拖慢启动、不能因为探测失败把游戏搞崩——四个来源里任何一个都可能不存在、可能超时。
2. 探到的数字必须**诚实**。本机 WMI 的 `AdapterRAM` 是 32 位字段，实测溢出成 `4293918720`（约 4.1 PB），
   拿它当 8 GB 以上判共享开，等于把最不该共享的机器判成共享。
3. 探过一次就该定下来。玩家手改的值不能被下次启动再刷掉，否则「可配置」就是句空话。

## 2. 实现路线

### 2.1 探测（`core/HardwareProbe`）

四步，前一步成功就停：

| 顺序 | 来源 | 命令 | `source` 值 |
|---|---|---|---|
| 1 | 引擎自带 | `bin/llama-server.exe --list-devices` | `llama-server` |
| 2 | NVIDIA 驱动工具 | `nvidia-smi --query-gpu=memory.total --format=csv,noheader,nounits` | `nvidia-smi` |
| 3 | 显卡驱动注册表 | `reg query <GPU 类键> /s /v HardwareInformation.qwMemorySize` | `registry` |
| 4 | WMI | `wmic path Win32_VideoController get AdapterRAM /value` | `wmi-suspect` |

第一条用的是引擎自己的设备枚举（`CUDA0: <名字> (6140 MiB, 5073 MiB free)`），最可信，还能白拿空闲显存；
注册表那条不引 JNA，走 `reg query` 命令行；WMI 那条**只许**判到「自动起引擎开、共享关」，
它的数字连档位分界都不参与。

工程上的几条硬规定：

- 每个外部进程独立 `ProcessBuilder`，`redirectErrorStream(true)`，`waitFor(5, SECONDS)`，超时 `destroyForcibly()`，
  输出用 daemon 线程读，读线程 `join(1000)` 兜底——不会有子进程把启动卡死。
- `engineHome()` 先读 `YUMOAI_AI_HOME` 环境变量（跟引擎实际用的目录一致），否则退回 `gameDir()/yumoai-ai`；
  取路径本身包 `try/catch(Throwable)`，取不到就退回相对路径。
- 结果 `volatile` 缓存 + 双重检查，一次进程内只探一次。
- 任何异常只记 `LOGGER.info/warn`，**不往上抛**——启动流程里探测失败最多是没探到，不能是崩。

### 2.2 判定（`core/HardwarePreset`）

纯函数，`decide(ProbeResult) → Preset(engineAutoStart, shareEnabled, shareSlots)`，不吃 IO、不读配置，
所以能整段单测。判定顺序：

1. 输入 `null` → 最低档 `(false, false, 1)`。
2. `source == "wmi-suspect"` → 直接返回 `(true, false, 1)`，后面的显存数字不参与。
3. 按上表的显存分档。
4. 最后一道压条：`ramTotalMb < 12288` 或 `logicalCores < 8` → `shareEnabled = false`（并发槽不动）。

内存读不到时返回 `-1`，按 `< 12288` 处理——读不到就是不敢开。

### 2.3 落地时机（`client/YumoAiClientSetup`）

挂在 `ModConfigEvent` 上，判 `Type.CLIENT` 且 `spec()` 是同一个才继续。NeoForge 的 `ModConfig.setConfig`
是「先 `spec.acceptConfig`（此时 `isLoaded()` 已为 true）再 `acceptEvent`，全程在同一把可重入锁里」，
所以在 Loading 回调里 `set` + `save` 不会死锁，`Reloading` 再进来时被 `probed == true` 直接短路。

`applyHardwarePresetOnce()` 的顺序是：`probed` 已 true 就 return → `probe()` → `decide()` → 打一行 INFO → 一次写六个键
（`hardware.probed=true` / `hardware.vramTotalMb` / `hardware.source` / `engine.autoStart` / `share.enabled` / `share.maxSlots`）→ `save()`。
整段包 `try/catch(Throwable)`，出错只打 `硬件探测出错，跳过自动预设：…`。

### 2.4 配置（`config/YumoAiConfig`）

新增两组：

```toml
[hardware]
	probed = false            # 探过没有
	vramTotalMb = 0           # 0 ~ 262144
	source = ""               # llama-server / nvidia-smi / registry / wmi-suspect / none

[share]
	enabled = false
	maxSlots = 1              # 1 ~ 4
```

**没有 `share.port`**：共享复用同一个 `llama-server` 进程（把 `--host 127.0.0.1` 换成 `0.0.0.0`、加 `--api-key` 和 `--parallel`，
端口仍是 `engine.port`），开第二个进程等于双份显存，不可行。这一单只把 `share.*` 落成可读可写，真正监听是下一单的事。

写入集中在 `applyHardwarePreset(...)` 一个方法里，显存钳 `0..262144`、并发槽钳 `1..4`，最后统一 `save()`。

### 2.5 查看（`command/YumoAiCommands`）

客户端指令 `/yumoai hardware`，跟 `on/off/status/model/hud/config` 同一个注册位置。三行：

```
[Yumo AI] 硬件：NVIDIA GeForce RTX 4050 Laptop GPU｜显存 6140 MB（空闲 5073 MB）｜内存 16077 MB｜逻辑核 20
[Yumo AI] 来源：llama-server（引擎自带探测，最可信）
[Yumo AI] 判定：自动启动 开，共享 关，并发槽 1｜当前配置：自动启动 开，共享 关，并发槽 1
```

第三行故意把「判定值」和「当前配置值」并列——两个不一样就说明有人手改过（H5 的门禁正是靠这个一眼看出来）。
`source` 带中文解释（`llama-server` = 引擎自带探测，最可信；`nvidia-smi` = 驱动工具；`registry` = 显卡驱动注册表；
`wmi-suspect` = WMI 的 32 位字段，可能溢出，只作兜底；其余 = 全部探测失败，按最低档处理），
免得玩家看到 `wmi-suspect` 一头雾水。

## 3. 门禁结果

全部通过，细节与原始输出在 `GATES.md` 的「硬件预设门禁（Item #59）」。

| # | 内容 | 结果 |
|---|---|---|
| H1 | 本机 `/yumoai hardware` 显存 5800–6500、source = llama-server | ✅ 6140 MB / `llama-server` |
| H2 | 单测 `decide()` 六类输入，`wmi-suspect` 永不共享 | ✅ 10 用例全 PASSED |
| H3 | 总内存 8192 或逻辑核 4 时显存再大也不共享 | ✅ 两个用例 PASSED |
| H4 | 删配置后启动，四项与 `decide()` 一致 | ✅ `autoStart=true` / `enabled=false` / `maxSlots=1` / `probed=true` / `vramTotalMb=6140` / `source="llama-server"` |
| H5 | 手改 `share.maxSlots=3` 重启仍是 3 | ✅ 仍是 3，且日志无「首次硬件探测」行 |
| H6 | 改名 `llama-server.exe` 后启动不崩不卡、耗时差 < 2 秒、source 降档 | ✅ 8 轮交替均值差 +1.04 s（http）/ +0.95 s（sound）；source 降为 `nvidia-smi` |
| H7 | `build` + `runData` 成功、jarjar 条目数不变 | ✅ 都 `BUILD SUCCESSFUL`；jar 54,697,485 B / zip 83 条目 / jarjar **26** |
| H8 | 原门禁不回退：启动无崩溃、无新 crash-report | ✅ 9 轮起停正常；`run/crash-reports/` 不存在；`wrong thread` 全 0；yumoai 自身 0 条 ERROR/Exception |

## 4. 实测

### 4.1 本机探测链路（四步全跑）

```
### 1 llama-server --list-devices            (391 ms)
Available devices:
  CUDA0: NVIDIA GeForce RTX 4050 Laptop GPU (6140 MiB, 5073 MiB free)
### 2 nvidia-smi                              (93 ms)
6141, NVIDIA GeForce RTX 4050 Laptop GPU
### 3 registry
错误: 系统找不到指定的注册表值          ← 本机无 HardwareInformation.qwMemorySize
### 4 wmic
AdapterRAM=2147479552
AdapterRAM=4293918720                    ← 32 位字段溢出（约 4.1 PB）
```

三级降档都真实存在，所以 H1 的「不许硬写 llama-server」不是纸面要求：本机第一步成功就走 `llama-server`，
把 exe 改名后自动落到 `nvidia-smi`，写进配置的 `source` 也跟着变。

### 4.2 八轮启动耗时对照（H6）

交替跑 4 轮正常档（A/D/F/H）与 4 轮改名档（C/E/G/I），锚点取 `ModLauncher running` → `本地 HTTP 服务已启动` / `Sound engine started`：

| 轮次 | 档位 | 探测来源 | 探测段 | http 锚点 | sound 锚点 |
|---|---|---|---|---|---|
| A | 正常 | llama-server | 1.056 s | 18.747 s | 18.260 s |
| D | 正常 | llama-server | 2.582 s | 22.190 s | 21.763 s |
| F | 正常 | llama-server | 0.979 s | 21.864 s | 21.458 s |
| H | 正常 | llama-server | 0.968 s | 20.924 s | 20.479 s |
| C | 改名 | nvidia-smi | 0.621 s | 21.376 s | 20.928 s |
| E | 改名 | nvidia-smi | 0.835 s | 24.827 s | 24.048 s |
| G | 改名 | nvidia-smi | 0.602 s | 21.784 s | 21.279 s |
| I | 改名 | nvidia-smi | 0.752 s | 19.904 s | 19.513 s |

均值：正常 20.93 / 20.49，改名 21.97 / 21.44，差 **+1.04 s / +0.95 s**，都在 2 秒内。
探测段本身 0.60–2.58 s，改名档反而更快（少起一个进程）——所以改名不会带来额外等待，
均值里那 1 秒是机器抖动（同一时刻还有别人的客户端在跑）。

### 4.3 配置实证

删配置重启（H4）：

```toml
[engine]
	autoStart = true
[hardware]
	probed = true
	vramTotalMb = 6140
	source = "llama-server"
[share]
	enabled = false
	maxSlots = 1
```

手改后再重启（H5）——`maxSlots` 保住 3，`probed` 仍是 true，日志无重探行：

```toml
[share]
	enabled = false
	maxSlots = 3
```

```
[Yumo AI] 判定：自动启动 开，共享 关，并发槽 1｜当前配置：自动启动 开，共享 关，并发槽 3
```

### 4.4 单测

`./gradlew test`：`10 tests, 0 failures, 0 errors`。覆盖 8192 / 12288 / 24576（两槽）、6144 / 6145 / 8191、
4096 / 4097 / 6143、4095 / 3000 / 0 / `none`、`wmi-suspect` 的六个显存值、内存 8192、核数 4、
内存 `-1`、内存 12288 + 核 8 刚好压线、输入 `null`。

## 5. 改动文件清单

新增：

| 文件 | 行数 | 作用 |
|---|---|---|
| `src/main/java/com/yumo233/yumoai/core/HardwareProbe.java` | 351 | 四步探测 + 缓存 + 超时/异常兜底 |
| `src/main/java/com/yumo233/yumoai/core/HardwarePreset.java` | 91 | 档位判定纯函数 |
| `src/test/java/com/yumo233/yumoai/core/HardwarePresetTest.java` | 121 | 10 个判定用例 |

改动（`git diff --stat`：4 files changed, 202 insertions(+), 1 deletion(-)）：

| 文件 | 变更 | 内容 |
|---|---|---|
| `src/main/java/com/yumo233/yumoai/config/YumoAiConfig.java` | +98 | `[hardware]` / `[share]` 两组、读写方法、`applyHardwarePreset` |
| `src/main/java/com/yumo233/yumoai/command/YumoAiCommands.java` | +45 −1 | `/yumoai hardware` 三行输出、来源中文说明 |
| `src/main/java/com/yumo233/yumoai/client/YumoAiClientSetup.java` | +43 | 挂 `ModConfigEvent`，首次探测一次 |
| `build.gradle` | +17 | JUnit 5（`junit-bom 5.10.2`）+ `test` 任务配置 |

文档：`GATES.md` 追加「硬件预设门禁（Item #59）」；`docs/debug_md/yumoai_debug.md` 追加坑位 P9。

## 6. 已知还没做的

- **共享本身还没实现**。这一单只把 `[share] enabled` / `maxSlots` 落成可读可写的默认值；
  真正把 `llama-server` 的 `--host` 换成 `0.0.0.0`、加 `--api-key` 和 `--parallel`、以及在 MC 服务端做节点表，是后续单的事。
- **`share.port` 不做**。原工单写过默认 11435，后来按「共享复用同一个进程」的口径推翻了，配置里没有这个键。
- **档位阈值没做实测标定**。8 GB / 6 GB / 4 GB 三条线是按 4B Q4_K_M 的显存占用估算的，
  只有本机 6 GB 这一档做了真机验证（显存 6140 MB → 4096–6143 档）。其他档位是单测保证逻辑一致，不是实测。
- **只认 CUDA**。`--list-devices` 的输出只取第一块 `CUDA*` 设备；纯 AMD / Intel 机器会直接落到 `nvidia-smi`（失败）→ 注册表 / WMI。
- **探测只在客户端跑一次**，换了显卡不会自动重探——要么手动把 `probed` 改回 `false`，要么等下一单加个「重新探测」入口。
