# 硬件判定配置拆分（yumoai-hardware.toml）实测报告

- 仓库：`D:/app/yumoai`（GitHub `YuMo-233/yumoai`），基线 `origin/main` = `6f656e3`
- 分支：`YuMo-233/hardware-config-split`
- 环境：Windows 11，Minecraft 1.21.1，NeoForge 21.1.268，mod 版本 1.0.2
- 客户端实测端口：本机 25620（`mcgate` 拿 visual 槽）；云端走 GitHub Actions 视觉场景（`visual.yml` → `visual-shot.yml@visual-v4`），端口 25599

## 一句话

`config/yumoai-hardware.toml` 现在单独存放「首次启动按本机硬件探测出来的六项判定」，`config/yumoai-client.toml` 只留玩家自己的设置。整合包作者分发时删掉 `yumoai-hardware.toml`，玩家下次启动会按自己的机器重新探测，主配置一个字不动。

## 为什么要做

原先 `yumoai-client.toml` 里混着两类东西：

- 玩家自己的设置（HUD、引擎端口、模型文件名、引擎目录、空闲自停分钟数、`share.manualNodes`）——整合包作者分发时要带着走；
- 首次启动按本机硬件探测出来的结论（`hardware.probed` / `hardware.vramTotalMb` / `hardware.source`，以及被它写死的 `engine.autoStart` / `share.enabled` / `share.maxSlots`）——这些是某台机器专属的，塞进整合包会把打包者那台机器的判定带给所有玩家（显存 6141MB 的笔记本判定被搬到 4090 上，或者副本里带着 `probed=true` 让新机器永远不再探测）。

主人原话：「把配置检测决定开不开 llm 的那个配置移到一个单独的配置文件，和主配置文件分开，这样我分发整合包时，只要单独把它删掉，就可以让他们自动生成了，还不用影响主配置文件」。

## 实现

### 新文件：`config/yumoai-hardware.toml`

扁平根级六键，`ModConfig.Type.CLIENT` 的独立 `ModConfigSpec`，由 `YumoAiHardwareConfig`（`src/main/java/com/yumo233/yumoai/config/YumoAiHardwareConfig.java`）持有：

```toml
probed = true
vramTotalMb = 6141
source = "nvidia-smi"
engineAutoStart = true
shareEnabled = false
shareMaxSlots = 1
```

- 读取：`probed()` / `vramTotalMb()` / `source()` / `engineAutoStart()` / `shareEnabled()` / `shareMaxSlots()`；
- 写入并立即落盘：`applyPreset(...)` / `setEngineAutoStart(...)` / `setShareEnabled(...)` / `setShareMaxSlots(...)`；
- 默认值：`probed=false, vramTotalMb=0, source="", engineAutoStart=true, shareEnabled=false, shareMaxSlots=1`；
- `probed=true` 之后启动不再覆盖任何值，玩家手改的 `engineAutoStart` 等会被尊重；删掉整个文件才会重新探测。

NeoForge 21.1 的 `ModContainer` 确实有带文件名的重载，`javap` 实测：

```
> javap -classpath ...loader-4.0.45.jar net.neoforged.fml.ModContainer | grep registerConfig
  public void registerConfig(net.neoforged.fml.config.ModConfig$Type, net.neoforged.fml.config.IConfigSpec);
  public void registerConfig(net.neoforged.fml.config.ModConfig$Type, net.neoforged.fml.config.IConfigSpec, java.lang.String);
```

所以走 `container.registerConfig(ModConfig.Type.CLIENT, YumoAiHardwareConfig.SPEC, "yumoai-hardware.toml")`，没有引第三方库。注册前会先做一个轻量可用性检查：文件存在且读得到、或文件不存在但配置目录可建可写，才交给 NeoForge；否则跳过注册、六项全按默认值跑（`probed=false`），避免 FML 的 `ConfigTracker` 在加载期直接抛异常。

### 主配置：`config/yumoai-client.toml`

从 `YumoAiConfig` 删掉了 `[hardware]` 整段（`probed` / `vramTotalMb` / `source`）、`engine.autoStart`、`share.enabled`、`share.maxSlots`；`[hud]`、`engine.port` / `engine.modelFile` / `engine.dir` / `engine.idleMinutes`、`share.manualNodes` 原样保留。`YumoAiConfig` 里原来的 `engineAutoStart()`、`hardwareProbed()`、`hardwareVramTotalMb()`、`hardwareSource()`、`shareEnabled()`、`shareMaxSlots()` 及对应 setter/apply 全部删除，所有调用点改到 `YumoAiHardwareConfig`。

### 触发时机

`YumoAiClientSetup.applyHardwarePresetOnce()` 改为判 `YumoAiHardwareConfig.probed()`，写回也写新类；仍由 `ModConfigEvent`（CLIENT + 本 SPEC）在配置加载完后触发一次，不是每 tick。

## 行为变更（刻意的破坏性变更）

老玩家的 `config/yumoai-client.toml` 里原有的 `[hardware]`、`engine.autoStart`、`share.enabled`、`share.maxSlots` 会被 NeoForge 当作未知键自动清掉（配置加载器会打 `removed` 提示）；因为新文件不存在，下一次启动会重新探测一次并生成 `yumoai-hardware.toml`。mod 尚未正式发布，不做迁移代码。

## 门禁实测（H1–H9）

说明：H2–H7 六条要开真客户端（看窗口、点设置页、改文件权限），本机只有一个 visual 槽且全程被别的任务占着，到排期时限仍未拿到，**本轮未跑**；每条下面写的是已经拿到的单测/源码/实测证据和待跑步骤。H1、H8、H9 三条是完整实测。

### H1 `./gradlew build --rerun-tasks`

命令与结果：

```
> ./gradlew build --rerun-tasks --console=plain
BUILD SUCCESSFUL in 6s
8 actionable tasks: 8 executed
```

单测统计（`build/test-results/test/*.xml` 汇总）：

```
classes=14 tests=114 failures=0 errors=0 skipped=4
  com.yumo233.yumoai.client.ManualNodeE2ETest: 4
  com.yumo233.yumoai.client.NodeFailoverTest: 13
  com.yumo233.yumoai.client.NodeFlowTest: 8
  com.yumo233.yumoai.client.NodeSelectorTest: 12
  com.yumo233.yumoai.config.YumoAiConfigMigrationTest: 4
  com.yumo233.yumoai.config.YumoAiHardwareConfigTest: 9
  com.yumo233.yumoai.core.EngineIdleTrackerTest: 6
  com.yumo233.yumoai.core.EnginePathsTest: 12
  com.yumo233.yumoai.core.HardwarePresetTest: 10
  com.yumo233.yumoai.core.InlineMarkupTest: 10
  com.yumo233.yumoai.core.ModelIdentityTest: 6
  com.yumo233.yumoai.core.NodeTimeoutTierTest: 4
  com.yumo233.yumoai.net.PayloadCodecTest: 8
  com.yumo233.yumoai.server.NodeRegistryTest: 8
```

114 个测试，去掉本次新增的 `YumoAiHardwareConfigTest`（9 个）和 `YumoAiConfigMigrationTest`（4 个）后为 101 个，与基线要求（不小于 101）持平。产物 `build/libs/yumoai-1.0.2.jar` 54,787,476 字节，sha256 `472a452a747a2444287a163054d4c51e6c26c3486550c4f39db6fa163497dd3b`。

### H2–H7 真机项：云端视觉场景实测通过（verdict=0）

**状态：六条全部跑过，全绿。** 本机 `mcgate` 只有一个 visual 槽、排期赶不上，改走本仓库自己的云端视觉场景：`ci/visual/scenario/yumoai/hardware.sh`（场景）+ `ci/visual/scenario/yumoai/hardware-gate.sh`（门禁），由 `visual.yml` 薄壳调用 `visual-shot.yml@visual-v4` 在 GitHub Actions 上跑真客户端（Linux + Xvfb），场景脚本自己停掉 workflow 起的客户端、按需改 `run/config/` 里的文件、再起客户端，一共重启 5 次（reprobe / h4a / h5 / h6 / h7），全程不启动引擎、不 `/yumoai on`。

最近一次通过：run **48373307551**（`gh run download 48373307551 -R YuMo-233/yumoai -D <dir>` 可取得全量 artifact），`gate-hardware.txt` 末尾 `verdict=0`。

下面每小节先给「要验的」，再给云端实测读数。

#### H2 首次生成

要验的：删掉 `yumoai-hardware.toml` 后首次启动会按本机硬件生成六键，`probed=true`，`vramTotalMb`/`source`/三个判定值与本机对得上。

实测（run 48373307551，阶段 reprobe）：

- 文件重建 `reprobe.file_recreated=yes`，`probed=true`，含 `vramTotalMb` / `source` 两键；
- 日志探测行：`[18:25:54] [modloading-sync-worker/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 首次硬件探测：没认出显卡，显存 0 MB（空闲 0 MB），内存 15700 MB，逻辑核 4，来源 none → 自动启动=false，共享=false，并发槽=1`，与文件里 `vram=0`、`source="none"`、`autostart=false`、`share=false`、`slots=1` 逐项对得上（云端 runner 无 GPU，`source=none` 正是预期）；

另外的契约证据（代码/单测侧，与此条实测并不冲突）：

- 本机探测事实（`nvidia-smi --query-gpu=name,memory.total --format=csv,noheader` 实测）：`NVIDIA GeForce RTX 4050 Laptop GPU, 6141 MiB`；内存 16077 MB；逻辑核 20。按 `HardwarePreset.decide` 的档位（4096–6143 段）应得 `engineAutoStart=true, shareEnabled=false, shareMaxSlots=1`，`source=nvidia-smi`（本机没有 `llama-server.exe`）。云端 runner 无 GPU，判定成 `false/none`，说明档位跟着本机硬件走，不是写死的。
- 六键契约由 `YumoAiHardwareConfigTest.fileAndKeysMatchContract` 实测钉住（见 H8）；空文件/缺字段的默认值 `probed=false, vramTotalMb=0, source="", engineAutoStart=true, shareEnabled=false, shareMaxSlots=1` 由 `emptyFileFallsBackToDefaults`、`missingFieldsFallBackToOneByOne`、`newHardwareSpecStartsWithNoProbe` 实测钉住。
- 写回路径：`YumoAiClientSetup.applyHardwarePresetOnce()`（`src/main/java/com/yumo233/yumoai/client/YumoAiClientSetup.java`，由 `ModConfigEvent` 过滤 `CLIENT` + 本 SPEC 后触发一次）→ `HardwareProbe.probe()` → `HardwarePreset.decide()` → 日志 `[yumoai-ai] 首次硬件探测：…` → `YumoAiHardwareConfig.applyPreset(...)` → `SPEC.save()` 落盘。

#### H3 主配置不被动

要验的：主配置里手写 `engine.port=11999`，删掉 hardware 文件重启后端口还是 11999，玩家设置一个不少。

实测（run 48373307551，阶段 reprobe）：改前 `port = 11434`，改后 `11999`；改前键集合 `anchor dir enabled idleMinutes manualNodes mmproj modelFile offsetX offsetY port`，改后一模一样，一条没少（改前改后两份 `yumoai-client.toml` 都随 artifact 落盘：`client-toml-before.toml` / `client-toml-after.toml`）。

单测侧的补充（`YumoAiConfigMigrationTest` 4/4）：`oldHardwareKeysAreDropped`（旧 `[hardware]`/`engine.autoStart`/`share.enabled`/`share.maxSlots` 被 `correct()` 清掉）、`playerSettingsSurviveMigration`（玩家设置全部原样）、`newHardwareSpecStartsWithNoProbe`、`deprecatedMainSpecHasNoHardwareKeys`。

#### H4 删文件即重探 + 手改不被覆盖

要验的：(a) 手改 `probed=true` + `engineAutoStart=false` 重启不被覆盖；(b) 删掉整个文件再启动会重探、`engineAutoStart` 回到本机判定值。

实测（run 48373307551）：

- (a) 阶段 h4a：重启后 `probed=true`、`engineAutoStart=false`、`vram=4096`、`source="h4a-test"` 全保持，日志里没有新的探测行（`h4a.reprobed=no`）；
- (b) 阶段 reprobe：文件重建、`probed=true`、`engineAutoStart=false`（= 探测行里的「自动启动=false」，门禁拿探测行解析出的值交叉比对，不硬编期望值）。

代码层面的保证：`applyHardwarePresetOnce()` 第一行就是 `if (YumoAiHardwareConfig.probed()) return;`——`probed=true` 时启动流程连探测都不跑；文件被删后加载器生成默认 `probed=false`，于是重新探测。单测侧 `roundTripKeepsEveryValue` 证明 `engineAutoStart=false` 写得进、读得回。

#### H5 坏文件不崩

要验的：`probed = ` 这种坏行不崩客户端，并且文件被重写成合法内容。

实测（run 48373307551，阶段 h5）：

- 客户端存活（`/api/health` 回 `"client":true`），`/api/state` 200；
- 日志恰一条硬件配置相关 warn：`[18:26:33] [modloading-sync-worker/WARN] [ne.ne.fm.co.ConfigTracker/CONFIG]: Failed to load config yumoai-hardware.toml: com.electronwill.nightconfig.core.io.ParsingException: Invalid value containing only whitespaces. Attempting to recreate`；
- 文件被重写为合法内容且**六键齐全**（`engineAutoStart probed shareEnabled shareMaxSlots source vramTotalMb`），`probed=true`。

注：只查 `probed` 会漏——实测重写后如果只查单键会漏掉其余五键是否还在，所以门禁把六键逐项验了。单测侧另有 `wrongTypesFallBackToDefaultsInsteadOfThrowing`、`commentsOnlyFileFallsBackToDefaults`、`unknownKeysAreDropped`。

#### H6 文件/目录不可写不崩

要验的：文件不可写时仍能进游戏，写判定时只打 warn、不崩。

实测（run 48373307551，阶段 h6）：拿客户端自己生成的合法档（注释齐全 → 加载器不认为需要纠正）把 `probed` 改成 `false`，再 `chmod 444` 文件 + `chmod 555` 目录，重启：

- 客户端存活，`/api/state` 200；
- 写保护真生效：`dir_writable=no`（往目录里 touch 失败）——只 chmod 文件挡不住，NeoForge 走 `REPLACE_ATOMIC`（写临时文件再 rename，只要目录可写就能替换），所以必须连目录一起锁；
- mod 自己的 fail 路径被触发：一条 `[18:26:52] [modloading-sync-worker/WARN] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 保存硬件判定配置失败：com.electronwill.nightconfig.core.io.WritingException: Failed to write (REPLACE_ATOMIC) the config to: /home/runner/work/yumoai/yumoai/run/config/yumoai-hardware.toml`，客户端照常跑完；
- 文件没被动：md5 前后都是 `7aa156a5aa0680ec3c69348a8fde45dd`，`probed` 仍 `false`。

代码层面的保证：`YumoAiHardwareConfig.save()` 把 `SPEC.save()` 整个包在 `try/catch (Exception e)` 里，失败只打 `[yumoai-ai] 保存硬件判定配置失败：{}`；另外注册前还有一层 `hardwareConfigAvailable()`：文件存在但打不开、或文件不存在且配置目录建不出时，干脆跳过注册、六项全默认值跑。

#### H7 指令/设置写入新文件

要验的：从设置入口改一次硬件项，变化写进 `yumoai-hardware.toml`，`yumoai-client.toml` 里不再出现 `share.enabled` 这类键。

实测（run 48373307551，阶段 h7）——**动态路径真跑通了**：

- 起点 `engineAutoStart=true`；建世界 `hw7`、`/yumoai config` 开配置页成功（回包 `{"ok":true,"executed":"client","command":"yumoai config"}`），布局 dump 出来，`ya-autostart` 矩形 `(127,147)-(297,166) gui=(212,157)`、`ya-save` 矩形 `(279,160)-(312,179) gui=(295,170)`；
- 点 `#ya-autostart`：矩形中心 `(212,157)` 命中的是外层 `.ya-row` 的 `DIV`（不可交互），所以场景脚本改成按 `injectClick` 的「点击探测」日志自适应竖向扫描，往上挪到 `y=154` 命中 `BUTTON#ya-autostart`（`可交互=true`），tap 回包 `{"ok":true,"x":212,"y":154,"button":0,"mode":"hook"}`；再点 `#ya-save`（`mode":"hook"`）落盘；
- 结果：`yumoai-hardware.toml` 的 `engineAutoStart` 由 `true` 翻成 `false`；
- 静态断言：`yumoai-client.toml` 的 `[share]` 段没有 `enabled` 键，但仍保留 `manualNodes`；`yumoai-hardware.toml` 含 `shareEnabled` 键。

做法说明：本基线没有单独的「共享开关」控件和 `/yumoai` 共享开关指令（`setShareEnabled` / `setShareMaxSlots` 只有定义、无调用点），所以动态项用配置页的 `#ya-autostart` 开关作为「改硬件项」的载体——它和共享开关一样写的是新 SPEC、落的是 `yumoai-hardware.toml`，验证目标（设置写入新文件、主配置不出现 share.* 键）不受影响。若以后补了共享控件，把场景脚本里点的 id 换掉即可。

### H8 单测

`YumoAiHardwareConfigTest` 9/9 通过（`./gradlew test --tests com.yumo233.yumoai.config.YumoAiHardwareConfigTest --rerun-tasks`）：

```
YumoAiHardwareConfigTest > commentsOnlyFileFallsBackToDefaults() PASSED
YumoAiHardwareConfigTest > fileAndKeysMatchContract() PASSED
YumoAiHardwareConfigTest > unknownKeysAreDropped() PASSED
YumoAiHardwareConfigTest > readKeepsWhitespaceOutOfSource() PASSED
YumoAiHardwareConfigTest > roundTripKeepsEveryValue() PASSED
YumoAiHardwareConfigTest > outOfRangeNumbersAreClamped() PASSED
YumoAiHardwareConfigTest > emptyFileFallsBackToDefaults() PASSED
YumoAiHardwareConfigTest > missingFieldsFallBackToOneByOne() PASSED
YumoAiHardwareConfigTest > wrongTypesFallBackToDefaultsInsteadOfThrowing() PASSED
```

9 个用例覆盖：序列化/反序列化往返、缺字段逐项回退、类型不对不抛异常、空文件、只剩注释、未知键丢弃、超范围数字钳制、source 去空白、文件键名与契约一致。

### H9 服务端不炸

用 `./gradlew runServer --console=plain` 起专用服务端，RCON 执行 `stop` 正常关闭：

```
> Task :runServer
[00:22:44] [Server thread/INFO] [minecraft/DedicatedServer]: Done (3.016s)! For help, type "help"
...
BUILD SUCCESSFUL in 23s
8 actionable tasks: 1 executed, 7 up-to-date
```

对整份日志（`.tmp-hw/h9-final.log`）检索：

```
NoClassDefFoundError: 0
NullPointerException: 0
```

新配置类没有在专用服务端路径上引发任何类加载或空指针问题。

## 已知边界

- `YumoAiHardwareConfig` 的写盘失败（文件存在但只读、或运行中目录变只读）会在 `save()` 里被捕获并打一条 warn，内存值仍生效，游戏继续跑，见 H6。
- 文件完全读不出来、或文件不存在且配置目录建不出时，客户端初始化会跳过注册，六项全按默认值跑，同样不崩。唯一兜不住的是「文件存在且可读、但内容不合法且不可写」：NeoForge 的加载器纠正内容时要在自己的代码里写盘，异常发生在 mod 代码之前，mod 层没有拦截点。正常玩家的配置目录不会处于这种状态。
- H6 实测用的是「文件 444 + config 目录 555」，因为 NeoForge 写配置走 `REPLACE_ATOMIC`（写临时文件再 rename），
  只锁文件挡不住。整个 `config` 目录只读且文件不存在的情况，由上面的注册前检查跳过，不会走到 FML 抛异常那一步。

## 云端视觉场景（H2–H7 的落地与复跑）

### 交付物（不改 `visual.yml`、不改 `prep.sh`）

- `ci/visual/scenario/yumoai/hardware.sh`：场景脚本，`set -uo pipefail`。自己停掉 workflow 起的客户端再起（`VB_XVFB_PID= bash "$VB_LIB_DIR/client.sh" stop`，传空保持 Xvfb 存活），重启 5 次（reprobe / h4a / h5 / h6 / h7），每次 `start` 换新 `VB_RUN_LOG` 名（start 会 `: >$VB_RUN_LOG` 清空），各段日志路径写进 `scene.txt` 供门禁读。配置在 `<run>/config/` 上直接 `cat`/`sed` 读写，不走 HTTP；全程不启动引擎、不 `/yumoai on`。
- `ci/visual/scenario/yumoai/hardware-gate.sh`：门禁，抄 `chat-panel-e2e-gate.sh` 的 `say/ok/bad/info/soft`，末尾 `verdict=N`。
- `ci/visual/scenario/yumoai/README.md`：仓库原先没有场景清单，本 PR 新建，登记了 12 个场景（chat-panel 系 6 个 + overlay 系 4 个 + hardware）以及约定。

### 复跑

```
gh workflow run visual.yml -R YuMo-233/yumoai \
  --ref YuMo-233/hardware-config-split \
  -f scene=yumoai/hardware \
  -f gate_script=ci/visual/scenario/yumoai/hardware-gate.sh
# 跑完 gh run download <id> -R YuMo-233/yumoai -D <dir>（不带 --name 取不到 artifact，
# 要带 --name visual-yumoai-NN），gate-hardware.txt 在 <dir>/yumoai/hardware/
```

### 场景脚本自己踩出来的三个坑（都已修进脚本）

1. **NeoForge 写配置走原子替换，只 chmod 文件挡不住。** `ConfigTracker.writeConfig` = `new TomlWriter().write(config, file, WritingMode.REPLACE_ATOMIC)`（写临时文件再 rename），只要目录可写就能替换掉 `chmod 444` 的文件。H6 因此要 `chmod 444` 文件 + `chmod 555` 目录。
2. **手写 TOML 就算六键齐全也会被判不正确。** `ModConfigSpec.correct` 除了查键缺失/值越界，还会比较注释（注释不一致算不正确，`dryRun` 时直接返回 1），于是 `ConfigTracker` 打 `Configuration file … is not correct. Correcting` 并写盘。要造「加载器不想纠正」的文件，只能用客户端自己生成的那份再改值——脚本里 reprobe 阶段会 `cp "$HW" "$VB_OUT_DIR/hw-generated.toml"` 留底，H6 从它起手。
3. **tap 的坐标不是矩形中心。** `YumoAiInjection.injectClick` 先 `hitTest` 再 `isInteractive`，中心落在不可交互的父容器上就返回 false。`ya-autostart` 的中心 `(212,157)` 命中外层 `.ya-row` 的 `DIV`（不可交互），开关不翻。改法：先开 `YUMOAI_DEBUG_UIRECTS`（`run/yumoai-debug-uirects.on`）拿按钮 rect，再按「点击探测」日志的自适应竖向扫描（dy=0/3/6/10/14）逐枪试，看日志里是否出现 `命中=BUTTON#ya-autostart … 可交互=true`，命中即停。

另外两个较小的坑：tap 请求体多一个双引号会让 gson 把 `y` 解成字符串、回 `param y must be int, got string`（已修）；旧 warn 正则太宽会把 mixin/字体的 warn 数进去，改成 `grep -cF 'yumoai-hardware.toml'` 精确计数。

### 各段日志里的关键行（run 48373307551）

- reprobe（H2/H3/H4b）：`[18:25:54] [modloading-sync-worker/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 首次硬件探测：没认出显卡，显存 0 MB（空闲 0 MB），内存 15700 MB，逻辑核 4，来源 none → 自动启动=false，共享=false，并发槽=1`
- h5：`[18:26:33] [modloading-sync-worker/WARN] [ne.ne.fm.co.ConfigTracker/CONFIG]: Failed to load config yumoai-hardware.toml: com.electronwill.nightconfig.core.io.ParsingException: Invalid value containing only whitespaces. Attempting to recreate`
- h6：`[18:26:52] [modloading-sync-worker/WARN] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 保存硬件判定配置失败：com.electronwill.nightconfig.core.io.WritingException: Failed to write (REPLACE_ATOMIC) the config to: /home/runner/work/yumoai/yumoai/run/config/yumoai-hardware.toml`
- h7 tap 命中：`[18:25:54] ... [yumoai-ai] 点击探测 gui=(212.0, 157.0) doc=(212, 157) 命中=DIV (116,157)-(312,182) 可交互=false` → 上移到 `y=154` 后 `命中=BUTTON#ya-autostart (127,147)-(297,166) 可交互=true`

### `gate-hardware.txt` 全文（run 48373307551，`verdict=0`）

```
================ 硬件配置拆分验收 H2–H7 判据 ================
scene.txt = /home/runner/work/yumoai/yumoai/ci-visual-out/yumoai/hardware/scene.txt
INFO  场景收官标记｜实得=done

── H2 首次生成（删 yumoai-hardware.toml → 重启 → 重建）──
PASS  H2 文件重建｜实得=yes｜期望=yes
PASS  H2 probed=true｜实得=true｜期望=true
PASS  H2 含 vramTotalMb 键｜实得=yes｜期望=yes
PASS  H2 含 source 键｜实得=yes｜期望=yes
PASS  H2 日志首次探测行｜实得=yes｜期望=yes
INFO  H2 探测行原文｜实得=[18:25:54] [modloading-sync-worker/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 首次硬件探测：没认出显卡，显存 0 MB（空闲 0 MB），内存 15700 MB，逻辑核 4，来源 none → 自动启动=false，共享=false，并发槽=1
INFO  H2 vram/source｜实得=vram=0 source="none"

── H3 主配置不被动（改 engine.port=11999 → 删 hardware 重启 → 仍 11999）──
INFO  H3 改前端口｜实得=11434
PASS  H3 engine.port 存活｜实得=11999｜期望=11999
PASS  H3 玩家设置键一条没少｜实得=全在｜期望=改前键全在改后
INFO  H3 改前键｜实得=anchor dir enabled idleMinutes manualNodes mmproj modelFile offsetX offsetY port 
INFO  H3 改后键｜实得=anchor dir enabled idleMinutes manualNodes mmproj modelFile offsetX offsetY port 

── H4a 手改不被覆盖（probed=true+engineAutoStart=false → 重启 → 仍是）──
PASS  H4a probed 保持 true｜实得=true｜期望=true
PASS  H4a engineAutoStart 保持 false｜实得=false｜期望=false
PASS  H4a 未重探（无探测行）｜实得=no｜期望=no

── H4b 删档即重探（engineAutoStart 回到本机判定值，与探测行一致）──
PASS  H4b 文件重建｜实得=yes｜期望=yes
PASS  H4b probed=true｜实得=true｜期望=true
PASS  H4b autostart=本机判定值｜实得=false｜期望=false
INFO  H4b 本机判定 autostart（记录值，不硬编）｜实得=false

── H5 坏文件不崩（probed = 语法错 → 重启 → 不崩/文件重写/有 warn）──
PASS  H5 客户端存活｜实得=yes｜期望=yes
PASS  H5 /api/state 200｜实得=200｜期望=200
PASS  H5 文件被重写为合法｜实得=yes｜期望=yes
PASS  H5 重写后六项齐全｜实得=engineAutoStart probed shareEnabled shareMaxSlots source vramTotalMb ｜期望=六项都在
PASS  H5 日志有 yumoai-hardware.toml 的 warn｜实得=1 条：[18:26:33] [modloading-sync-worker/WARN] [ne.ne.fm.co.ConfigTracker/CONFIG]: Failed to load config yumoai-hardware.toml: com.electronwill.nightconfig.core.io.ParsingException: Invalid value containing only whitespaces. Attempting to recreate｜期望=>=1

── H6 文件/目录不可写不崩（客户端自生成的合法档 probed=false + 文件 444 + 目录 555 → 重启）──
PASS  H6 客户端存活｜实得=yes｜期望=yes
PASS  H6 /api/state 200｜实得=200｜期望=200
INFO  H6 起始档来源｜实得=generated（generated=客户端自己写的那份，加载器不会想纠正）
INFO  H6 权限｜实得=file=444 dir=555 uid=1001
INFO  H6 文件头｜实得=#这个文件由 Yumo AI 第一次启动时按本机硬件自动生成，换机器请直接删掉它，下次启动会重新探测。|#主配置在 yumoai-client.toml，删这个文件不会影响那…
PASS  H6 写保护真生效（config 目录不可写）｜实得=touch 失败，dir_writable=no｜期望=no
PASS  H6 save 失败被捕获（mod 自己的 warn，不崩）｜实得=1 条「保存硬件判定配置失败」｜期望=>=1
PASS  H6 写盘失败文件未被动（md5 不变）｜实得=7aa156a5aa0680ec3c69348a8fde45dd｜期望=7aa156a5aa0680ec3c69348a8fde45dd
PASS  H6 文件仍是合法内容（probed=false 原样）｜实得=false｜期望=false
INFO  H6 yumoai-hardware.toml 相关 warn｜实得=1 条：[18:26:52] [modloading-sync-worker/WARN] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 保存硬件判定配置失败：com.electronwill.nightconfig.core.io.WritingException: Failed to write (REPLACE_ATOMIC) the config to: /home/runner/work/yumoai/yumoai/run/config/yumoai-hardware.toml

── H7 设置写入新文件（配置页翻转 engineAutoStart → hardware；client.toml [share] 无 enabled）──
PASS  H7 client.toml [share] 无 enabled 键｜实得=无｜期望=无
PASS  H7 client.toml [share] 仍保留 manualNodes｜实得=在｜期望=在
PASS  H7 hardware 含 shareEnabled 键｜实得=在｜期望=在
INFO  H7 hardware 最终 engineAutoStart｜实得=false
INFO  H7 reprobe.share（删档重探后 hardware 里的共享开关）｜实得=false
INFO  H7 配置页到达（建世界/开页）｜实得=world=ok config_open=yes layout_dump=yes
INFO  H7 渲染帧｜实得=before=0 after=1
INFO  H7 ya-autostart rect｜实得=ya-autostart[vis=true,ptr=true,dis=false]=(127,147)-(297,166) gui=(212,157)  gui=212,157
INFO  H7 ya-save rect｜实得=ya-save[vis=true,ptr=true,dis=false]=(279,160)-(312,179) gui=(295,170)  gui=295,170
INFO  H7 uirects autostart/save｜实得= | 
INFO  H7 tap 路径与坐标｜实得=via=layout autostart=212,154 save=295,170
INFO  H7 tap 响应 1/2｜实得=tap1={"ok":true,"x":212,"y":154,"button":0,"mode":"hook"} tap2={"ok":true,"x":295,"y":170,"button":0,"mode":"hook"} uirects=
INFO  H7 tap 模式｜实得=tap1_mode=hook tap2_mode=hook（hook=模组自定义回调吃到）
INFO  H7 命中判定（按点击探测自适应扫描）｜实得=autostart_hit=yes save_hit=yes
INFO  H7 逐枪探测｜实得=try1=y=170 [18:27:42] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 点击探测 gui=(295.0, 170.0) doc=(295, 170) 命中=BUTTON#ya-save (279,160)-(312,179) 可交互=true | try2=y=154 [18:27:39] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 点击探测 gui=(212.0, 154.0) doc=(212, 154) 命中=BUTTON#ya-autostart (127,147)-(297,166) 可交互=true | try3=
INFO  H7 命中匹配｜实得=match1=yes | match2=yes | match3=
INFO  H7 点击探测｜实得=3 条 最后一条=[18:27:42] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 点击探测 gui=(295.0, 170.0) doc=(295, 170) 命中=BUTTON#ya-save (279,160)-(312,179) 可交互=true
INFO  H7 autostart 改前→改后｜实得=true -> false
PASS  H7 配置页翻转落盘 hardware｜实得=true->false｜期望=true->false

================ 判据结束 ================
verdict=0
```

### `scene.txt` 关键读数（同一 run）

```
```
```
scene=hardware  env_uid=1001  env_os=Linux
h3.keys_before=anchor dir enabled idleMinutes manualNodes mmproj modelFile offsetX offsetY port
h3.port_before=11434 → h3.port_after=11999
h3.keys_after=anchor dir enabled idleMinutes manualNodes mmproj modelFile offsetX offsetY port
reprobe.file_recreated=yes  reprobe.generated_copy=yes  reprobe.probed=true
reprobe.vram=0  reprobe.source="none"  reprobe.autostart=false  reprobe.share=false  reprobe.slots=1
reprobe.probe_log=yes
h4a.probed=true  h4a.autostart=false  h4a.vram=4096  h4a.source="h4a-test"  h4a.reprobed=no
h5.client_alive=yes  h5.state_code=200  h5.file_valid=yes  h5.probed=true
h5.file_fields=engineAutoStart probed shareEnabled shareMaxSlots source vramTotalMb
h5.warn_all=58  h5.warn_config=3  h5.warn_hw=1
h6.seed_from=generated  h6.file_mode=444  h6.dir_mode=555  h6.as_root=1001
h6.dir_writable=no  h6.dir_writable_after=no  h6.save_fail_warn=1
h6.md5_before=7aa156a5aa0680ec3c69348a8fde45dd  h6.md5_after=7aa156a5aa0680ec3c69348a8fde45dd
h6.probed=false  h6.client_alive=yes  h6.state_code=200  h6.warn_hw=1
h7.world=ok  h7.config_open=yes  h7.config_resp_final={"ok":true,"executed":"client","command":"yumoai config"}
h7.create_resp={"ok":true,"world":"hw7","gamemode":"creative","seed":20261208,"inputReady":true}
h7.layout_dump=yes  h7.render_frames_before=0  h7.render_frames_after=1
h7.rect_autostart=ya-autostart[vis=true,ptr=true,dis=false]=(127,147)-(297,166) gui=(212,157)
h7.rect_save=ya-save[vis=true,ptr=true,dis=false]=(279,160)-(312,179) gui=(295,170)
h7.try1=y=157 ... 命中=DIV (116,157)-(312,182) 可交互=false
h7.try2=y=154 ... 命中=BUTTON#ya-autostart (127,147)-(297,166) 可交互=true
h7.tap_autostart_xy=212,154  h7.autostart_hit=yes  h7.tap1_resp={"ok":true,"x":212,"y":154,"button":0,"mode":"hook"}
h7.tap_save_xy=295,170  h7.save_hit=yes  h7.tap2_resp={"ok":true,"x":295,"y":170,"button":0,"mode":"hook"}
h7.click_probe_count=3  h7.autostart_before=true  h7.autostart_after=false
scene=done
```

场景一共重启 5 次（`reprobe` / `h4a` / `h5` / `h6` / `h7`），对应日志 `client-<阶段>.log`，路径都记在 `scene.txt` 的 `<阶段>.log` 键里。整轮 workflow 用时 4 分 13 秒（run 48373307551）。

CI：`gh pr checks 6` 两个 `build` 作业（push 与 pull_request）均 `pass`。云端 `visual.yml`（workflow_dispatch）跑 `scene=yumoai/hardware` + `gate_script=ci/visual/scenario/yumoai/hardware-gate.sh`，run 48373307551 的 `gate-hardware.txt` 末尾 `verdict=0`，H2–H7 六条全绿（见上）。
