# 硬件判定配置拆分（yumoai-hardware.toml）实测报告

- 仓库：`D:/app/yumoai`（GitHub `YuMo-233/yumoai`），基线 `origin/main` = `465025ede86cc8556463a0550f7d3f5444ab29fb`
- 分支：`YuMo-233/hardware-config-split`
- 环境：Windows 11，Minecraft 1.21.1，NeoForge 21.1.268，mod 版本 1.0.2
- 客户端实测端口：25620；所有客户端实测均通过 `mcgate` 取得 visual 槽后执行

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

### H2–H7 真机项：本轮未跑（本机视觉槽被占）

**状态：未跑。** 这六条都要开真客户端看窗口/看文件，本机 `mcgate` 只有一个 visual 槽，整个时段被另一个任务（`item69-sprites`）占着：01:03 查时 `remaining=708s`，到点后对方又续了一轮（`pid` 从 25948 换成 12384，`remaining=4745s`）。按协调者 01:03 的排期指令「到 01:15 拿不到槽就别再等，直接汇报」，我方排队进程（`--holder hardware-cfg --kind visual --hold 30 --run-dir .../featherstar/run`）在 901s 后 `TIMEOUT`（`WAITING holder=hardware-cfg occupied: item69-sprites(=4745s)`），随即停手，没抢、没杀别人进程。这六条交回统一排期。

下面列出每条**已经拿到的静态/单测证据**，以及拿到槽后要跑的步骤（脚本已备好，都在 worktree 的 `.tmp-hw/`，不进仓库）。

#### H2 首次生成（待真机）

要验的：删掉 `yumoai-hardware.toml` 后首次启动会按本机硬件生成六键，`probed=true`，`vramTotalMb`/`source`/三个判定值与本机对得上。

已备证据：

- 本机探测事实（`nvidia-smi --query-gpu=name,memory.total --format=csv,noheader` 实测）：`NVIDIA GeForce RTX 4050 Laptop GPU, 6141 MiB`；内存 16077 MB；逻辑核 20。按 `HardwarePreset.decide` 的档位（4096–6143 段）应得 `engineAutoStart=true, shareEnabled=false, shareMaxSlots=1`，`source=nvidia-smi`（本机没有 `llama-server.exe`）。
- 六键契约由 `YumoAiHardwareConfigTest.fileAndKeysMatchContract` 实测钉住（见 H8）；空文件/缺字段的默认值 `probed=false, vramTotalMb=0, source="", engineAutoStart=true, shareEnabled=false, shareMaxSlots=1` 由 `emptyFileFallsBackToDefaults`、`missingFieldsFallBackToOneByOne`、`newHardwareSpecStartsWithNoProbe` 实测钉住。
- 写回路径：`YumoAiClientSetup.applyHardwarePresetOnce()`（`src/main/java/com/yumo233/yumoai/client/YumoAiClientSetup.java`，由 `ModConfigEvent` 过滤 `CLIENT` + 本 SPEC 后触发一次）→ `HardwareProbe.probe()` → `HardwarePreset.decide()` → 日志 `[yumoai-ai] 首次硬件探测：…` → `YumoAiHardwareConfig.applyPreset(...)` → `SPEC.save()` 落盘。

#### H3 主配置不被动（部分由单测覆盖）

要验的：主配置里手写 `engine.port=11999` + 老键 `[hardware]`、`engine.autoStart`、`share.enabled`、`share.maxSlots`，跑一次客户端后端口还是 11999，老键被清掉，玩家设置（hud、modelFile、dir、idleMinutes、manualNodes）一个不少。

已拿到的实测（单测，真实跑过，见 H1/H8 输出）：`YumoAiConfigMigrationTest` 4/4：

- `oldHardwareKeysAreDropped`：`YumoAiConfig.SPEC.correct(OLD_STYLE)` 之后 `config.get("hardware")==null`、`engine.autoStart==null`、`share.enabled==null`、`share.maxSlots==null`；
- `playerSettingsSurviveMigration`：`hud.enabled=false`、`anchor=TOP_RIGHT`、`offsetX=42`、`offsetY=24`、`engine.port=11999`、`modelFile=old-model.gguf`、`dir=../shared-ai`、`idleMinutes=3`、`manualNodes=["127.0.0.1:25616|key|model"]` 全部原样；
- `newHardwareSpecStartsWithNoProbe`：新 SPEC `correct` 后整好六键、默认 `probed=false`；
- `deprecatedMainSpecHasNoHardwareKeys`：主 SPEC 的 `valueMap()` 里没有 `hardware*` / `engine.autoStart` / `share.enabled` / `share.maxSlots`。

缺的一半（真机）：客户端启动时 NeoForge 的 `ConfigTracker` 实际会打 `Configuration file … is not correct. Correcting` 并重写主配置——这一句要跑客户端才能看到。

#### H4 删文件即重探（待真机）

要验的：手改 `engineAutoStart=false` 且留着 `probed=true` 重启不被覆盖；删掉整个文件再启动会重探。

代码层面的保证：`applyHardwarePresetOnce()` 第一行就是 `if (YumoAiHardwareConfig.probed()) return;`——`probed=true` 时启动流程连探测都不跑，不会碰 `engineAutoStart`；`probed()` 实现为 `loaded() && PROBED.get()`，文件被删后加载器生成默认 `probed=false`，于是重新探测。单测侧 `roundTripKeepsEveryValue` 证明 `engineAutoStart=false` 写得进、读得回（`Snapshot(true, 6141, "nvidia-smi", false, true, 2)` 往返相等）。

#### H5 坏文件不崩（解析层已由单测覆盖）

要验的：`probed = ` 这种坏行不崩客户端，并且文件被重写成合法六键。

已拿到的实测（单测）：`wrongTypesFallBackToDefaultsInsteadOfThrowing`（类型不对不抛异常）、`commentsOnlyFileFallsBackToDefaults`（只剩注释也不炸）、`unknownKeysAreDropped`（未知键丢弃）——走的是游戏里同一个 NightConfig 解析器 + 同一套 `SPEC.correct(...)`。加载器侧重写行为由 NeoForge 源码确认：`ConfigTracker.loadConfig` 读失败打 `Failed to load config {}: {}. Attempting to recreate` 后备份、删、重建，重建再失败才抛 `Failed to recreate config file …`。

#### H6 只读文件不崩（待真机）

要验的：`yumoai-hardware.toml` 设只读后仍能进游戏，写判定时只打 warn。

代码层面的保证：`YumoAiHardwareConfig.save()` 把 `SPEC.save()` 整个包在 `try/catch (Exception e)` 里，失败只打 `[yumoai-ai] 保存硬件判定配置失败：{}`（`e.toString()`），内存值照常生效、游戏继续；`LoadedConfig.save()` 是 `if (path != null) ConfigTracker.writeConfig(path, config);` 直接抛，正好被这层接住。另外注册前还有一层 `hardwareConfigAvailable()`：文件存在但打不开、或文件不存在且配置目录建不出时，干脆跳过注册、六项全默认值跑，不让 FML 在 mod 代码之前抛异常。

#### H7 指令/设置写入新文件（待真机）

要验的：从设置入口改一次硬件项，变化写进 `yumoai-hardware.toml`，`yumoai-client.toml` 里不再出现 `share.enabled` 这类键。

代码层面的保证：设置页的自动启动开关（`src/main/resources/yumoai-ai/pages/config.html` 的 `#ya-autostart`）在 `YumoAiConfigScreen.java:111` 读 `YumoAiHardwareConfig.engineAutoStart()`、`:214` 保存时调 `YumoAiHardwareConfig.setEngineAutoStart(...)`、`:276` 再读回刷新——写的目标是新 SPEC，新 SPEC 的 `save()` 落的就是 `yumoai-hardware.toml`。主配置侧已无这些键（H3 的 `deprecatedMainSpecHasNoHardwareKeys` 实测）。`/yumoai hardware` 指令（`YumoAiCommands.java:213-218`）只回显 `probed`/`vramTotalMb`/`source` 与当前生效值，不写盘。

补充说明：当前设置页只有一个「自动启动」开关对应硬件项，没有单独的「共享开关」控件；`setShareEnabled` / `setShareMaxSlots` 在基线上也只有定义没有调用点。所以 H7 的真机走法是用 `#ya-autostart` 开关，验证「改硬件项 → 写新文件、主配置不出现 share.* 键」。若要求必须从共享开关走，需要先补控件，这超本轮范围。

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
- H6 按工单建议用「文件设成只读」实测；整个 `config` 目录 ACL 只读且文件不存在的情况，由上面的注册前检查跳过，不会走到 FML 抛异常那一步。

## 补跑步骤（拿到 visual 槽后照做，端口 25620）

前置：`mcgate status` 显示 0 个客户端且空闲内存 ≥3.5GB；`run/config/` 里只保留 `yumoai-server.toml`（`yumoai-client.toml`、`yumoai-hardware.toml` 按各步要求增删）。

```
# H2 首次生成
rm -f run/config/yumoai-hardware.toml run/config/yumoai-client.toml
./gradlew runClient --console=plain --args="--quickPlaySingleplayer hwtest"
# 看 run/client.log（或 gradle 输出）里的 `[yumoai-ai] 首次硬件探测：…`，
# 再 cat run/config/yumoai-hardware.toml（应 probed=true, vramTotalMb=6141,
# source="nvidia-smi", engineAutoStart=true, shareEnabled=false, shareMaxSlots=1）

# H7 设置页写入：进世界后 POST /api/clientcommand {"command":"/yumoai config"}
# 从 run/client.log 的 `布局(config)：…` 取 #ya-autostart / #ya-save 的 gui 坐标，
# atap 点开关再点保存；然后 grep -n "share.enabled\|autoStart\|maxSlots" run/config/yumoai-client.toml 应为空，
# yumoai-hardware.toml 的 engineAutoStart 翻转。

# H3 主配置不被动：见下文 prep-h3 等价脚本，删掉 hardware 文件后重启
python - <<'PY'
import pathlib, re
p = pathlib.Path("run/config/yumoai-client.toml")
t = p.read_text(encoding="utf-8")
t = re.sub(r"^port = \d+$", "port = 11999", t, flags=re.M)
t += "\n[engine]\nautoStart = true\n\n[share]\nenabled = true\nmaxSlots = 3\n\n[hardware]\nprobed = true\nvramTotalMb = 9999\nsource = \"hand\"\n"
p.write_text(t, encoding="utf-8")
PY
rm -f run/config/yumoai-hardware.toml
./gradlew runClient --args="--quickPlaySingleplayer hwtest"
# 期望：engine.port 仍是 11999；[hardware]/engine.autoStart/share.* 消失；
# 玩家设置（hud、modelFile、dir、idleMinutes、manualNodes）原样；hardware 文件重新生成。

# H4 手改不被覆盖：把 yumoai-hardware.toml 的 engineAutoStart 改成 false、probed 保持 true，重启
# → 文件原样不变，日志无 `首次硬件探测`。

# H5 坏文件：printf 'probed = \n' > run/config/yumoai-hardware.toml，重启
# → 客户端进游戏；NeoForge 打 `Failed to load config … Attempting to recreate`；
# 文件被重写成合法六键；我方日志出现 `[yumoai-ai] 硬件探测出错` 或正常首次探测。

# H6 只读：chmod 444 run/config/yumoai-hardware.toml（Windows 用 attrib +R），重启进世界
# → 不崩；再点一次设置页保存 → 日志出现 `[yumoai-ai] 保存硬件判定配置失败：…`，客户端存活。

# 每条的证据都要落 REPORT：文件原文（含 mtime）、日志行、客户端是否进世界。
```

CI：`gh pr checks 6` 两个 `build` 作业（push 与 pull_request）均 `pass`，49 秒。这轮只跑构建门禁，客户端真机项仍未跑。
