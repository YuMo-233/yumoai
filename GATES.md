# 验收记录（GATES）

yumoai 核心模组 v1 的验收清单。自动项谁都跑得出来，人工项要在装了 ApricityUI 的客户端里进世界看。

- 版本：`1.0.2`
- 环境：Windows 10/11 + Git Bash + JDK 21（`gradle.properties` 里的 `org.gradle.java.home`）
- Minecraft 1.21.1 / NeoForge 21.1.268 / ModDevGradle
- 依赖：ApricityUI 1.3.2（必需，客户端）、anthropic-java 3.16.0（jarJar 内嵌）
- 开发环境默认带性能模组（Sodium + FerriteCore + C2ME），`-PnoPerfMods` 一键回纯净档，
  只影响 `run*` 任务，对 `build` 产物零影响。详见 [`docs/reports/perf-mods.md`](docs/reports/perf-mods.md)。

## 自动项

| # | 命令 | 期望 | 结果 |
|---|---|---|---|
| G1 | `./gradlew build --console=plain` | 输出含 `BUILD SUCCESSFUL` | ✅ 通过 |
| G2 | `ls build/libs/yumoai-*.jar` | 文件存在 | ✅ `build/libs/yumoai-1.0.2.jar`（约 55 MB，含内嵌 SDK） |
| G3 | `unzip -p build/libs/yumoai-1.0.2.jar META-INF/neoforge.mods.toml` | 含 `modId="yumoai"` 与 `authors="郁子酱社区 (YuMo233)"` | ✅ 通过（中文作者名按 UTF-8 写入，字节核对无误） |
| G4 | `unzip -l build/libs/yumoai-1.0.2.jar \| grep -c "META-INF/jarjar/"` | ≥ 15 | ✅ 26 |
| G5 | `unzip -l build/libs/yumoai-1.0.2.jar \| grep "chat-hud.html"` | 有输出 | ✅ `yumoai-ai/pages/chat-hud.html`（同目录还有 `chat-screen.html` / `chat.css` / `config.html` / `config.css` / `version.txt`） |
| G6 | `./gradlew publishToMavenLocal --console=plain` | 输出含 `BUILD SUCCESSFUL`，且 `~/.m2/repository/com/yumo233/yumoai/1.0.2/` 下有 jar | ✅ 通过（目录内有 `yumoai-1.0.2.jar`、`.pom`、`.module`） |
| G13 | `./gradlew runData --console=plain` | 输出含 `BUILD SUCCESSFUL` | ✅ 通过（1.0.1 排掉 slf4j-api、1.0.2 排掉 error_prone_annotations 两道门禁：内嵌依赖与 NeoForge 自带模块撞名时，这一步会先崩） |

一次性复跑全部自动项：

```bash
./gradlew build publishToMavenLocal --console=plain
ls build/libs/yumoai-*.jar
unzip -p build/libs/yumoai-1.0.2.jar META-INF/neoforge.mods.toml | grep -E 'modId|authors'
unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/"
unzip -l build/libs/yumoai-1.0.2.jar | grep "chat-hud.html"
ls ~/.m2/repository/com/yumo233/yumoai/1.0.2/
```

## 人工项

前置：`./gradlew runClient`（或把 jar 丢进正式的 mods 目录），并且机器上要有：

- `llama-server.exe`（跟 `llama.cpp` 一起发布的那个二进制）
- 至少一个 `.gguf` 模型文件，放引擎目录下的 `models/`（默认是 `gameDir/yumoai-ai/models/`，目录可以用配置 `[engine] dir` 改），或者在 `/yumoai model` 里写相对引擎目录的路径 / 绝对路径

| # | 怎么验 | 期望 |
|---|---|---|
| G7 | 进一个世界，看左下角 | 有只读 HUD 条；HUD 上能看到引擎状态从「启动中」变「就绪」；发一句话（按 V 或在面板里发），回复逐字出现且中文正常，没有方块字 |
| G8 | 按 V | 居中 720×520 半透明面板弹出，输入框自动聚焦；打字有字，Enter 发送，回复流式逐字；Esc 关掉回 HUD |
| G9 | 关游戏再开，按 V | 对话是空的（历史只在内存里，不落盘） |
| G10 | 退出游戏后开任务管理器 | 没有残留的 `llama-server.exe`（游戏退出会 `destroy()` → 3 秒 → `taskkill /PID <pid> /T /F`；进程死在游戏崩溃时也可能留，这时重进游戏会自动复用已占用端口或换端口重启） |
| G11 | `/yumoai hud off` → `/yumoai hud on` → `/yumoai hud pos top-right 8 8` | off 立即消失、on 立即回来；pos 立即搬家到右上角，重开游戏后仍在右上角（写进 `config/yumoai-client.toml`） |
| G12 | `/yumoai config`；以及模组列表里点 yumoai 的 Config 按钮 | 两条路打开同一个配置页；改完点保存立即生效（HUD 位置/开关当场变；端口或模型改了会提示需要重启引擎，页面上有重启按钮） |

## 其他自检（可选，看日志）

- 进游戏后 `logs/latest.log` 里应有 `[yumoai-ai] 页面资源已更新到 …\apricity\yumoai\ai，AUI 已重载`
- `run/apricity/yumoai/ai/` 下应出现 `chat-hud.html`、`chat-screen.html`、`chat.css`、`config.html`、`config.css`、`version.txt`
- 引擎自己的 stdout/stderr 在 `run/logs/llama-server.log`
- 没放模型时会看到中文提示「找不到模型文件…」而不是异常栈

## 已实测的运行时证据（`./gradlew runClient`，2026-12-04）

在开发环境里真的把客户端跑起来验过（用的是临时冒烟钩子，验完已从源码删掉）：

| 验的东西 | 结果 |
|---|---|
| 模组加载 | 日志有 `Yumo AI 1.0.0 (yumoai)`，客户端初始化完成，无异常 |
| 页面解压 | `run/apricity/yumoai/ai/` 下 6 个文件全部就位（chat-hud/chat-screen/chat.css/config.html/config.css/version.txt），日志 `[yumoai-ai] 页面资源已更新到 …，AUI 已重载` |
| AUI 能读到页面 | 打开 `ApricityScreen("yumoai/ai/chat-screen.html")` 后 `getLinkedDocument()` 非空，页面里 5 个 id（`ya-log`/`ya-input`/`ya-send`/`ya-status`/`ya-close`）全部找得到 |
| 配置页 | 打开配置页后 `getLinkedDocument()` 非空，15 个 id（端口/模型/自动启动/HUD 开关/偏移/四个锚点/保存/关闭/状态/启动引擎……）全部找得到 |

也就是说 **G8 和 G12 里最容易翻车的「AUI 找不到页面」「元素 id 对不上」这两点已经排除**，
剩下的是肉眼看的显示效果（字体、布局、流式刷新观感）和要真模型才能验的对话链路。
HUD（G7）依赖世界内文档，跑不到世界里没法自动验，留给人工。

## 开发性能模组档（P1–P5）

开发环境的 `run*` 任务默认加载性能模组；`-PnoPerfMods` 一键关掉。门禁照常在**装模组的环境**下跑，
每条都同时给出两档结果，任一条出现「带模组红 / 纯净绿」必须两个结果并列照抄，不许改测试迁就。

- Sodium `0.8.13+mc1.21.1`（`sodium` / `AANobbMI`，**仅客户端**）
- FerriteCore `7.0.3`（`ferrite-core` / `uXXizFIs`，双端）
- C2ME `0.4.0-alpha.0.124+1.21.1`（`c2me-neoforge` / `COlSi5iR`，双端）

| # | 命令 | 期望 | 结果 |
|---|---|---|---|
| P1 | `./gradlew clean build` 与 `./gradlew clean build -PnoPerfMods` | 两档 jar 逐字节相同；`META-INF/jarjar/` 计数相同（**基线是 26**，不是 0）；jar 内无性能模组条目 | ✅ 两档 54,680,754 B / sha256 `556d9291…951c3c94` / jarjar 26 / 性能模组条目 0 / `cmp` = IDENTICAL |
| P2 | `./gradlew runClient` → 再 `./gradlew runClient -PnoPerfMods` | 默认档日志读到三个模组版本；纯净档三个都 0 命中 | ✅ 默认档 `Sodium 0.8.13+mc1.21.1` / `Ferrite Core 7.0.3` / `Concurrent Chunk Management Engine 0.4.0-alpha.0.124+1.21.1`；纯净档 `grep -cE 'Sodium [0-9]\|Ferrite Core [0-9]\|Concurrent Chunk Management Engine [0-9]'` = 0 |
| P3 | `./gradlew runData` / `runData -PnoPerfMods` / `runGameTestServer` / `runGameTestServer -PnoPerfMods` | 四条都 `BUILD SUCCESSFUL`，两档游戏内行为一致 | ✅ 14s / 16s / 15s / 16s，全 EXIT=0。默认档加载 FerriteCore + C2ME（无 Sodium），纯净档 0 命中；`No test functions were given!`（本仓库无 GameTest 用例）**两档各 1 条，基线既有** |
| P4 | 默认档 `runClient` 里目视 AUI 小窗 + 打字 + HUD | 小窗正常显示、输入框能进字、HUD 还在 | ✅ `docs/debug_shots/perf-client-03-typing.png`（输入框里有 `SODIUMOK`、HUD 在）、`perf-client-04-sent.png`（Enter 后清空）。打字走真键盘（GLFW → `KeyboardHandler.charTyped` → AUI mixin）；`/api/input/text` 对 AUI 天然无效，不能当证据。**AI 流式回复没验**（本机无 `llama-server.exe` / 模型） |
| P5 | 默认档客户端跑着，`curl -s -o shot.png http://127.0.0.1:25599/api/screen/shot` | 返回非全黑 PNG | ✅ HTTP 200，347,761 B，854×480，平均 RGB `[82.9, 96.2, 95.8]`，非黑像素 405,815/409,920 = 99.0%，`docs/debug_shots/api-screen-shot.png` |

两个必须记住的坑：

- `runData` 会生成空目录 `src/generated/resources/.cache`，它会被打进 jar 成一条目录条目，
  让 jar 从 54,680,754 变 54,680,846 字节。比 P1 之前先 `rm -rf src/generated/resources/.cache`。
- P5 依赖的 `/api/screen/shot` 不在本仓库，在 `mc-ai-scaffold/aiscaffold`（端口 25599）。
  测的时候要把它的 jar 放进 `run/mods/`；`run/` 已在 `.gitignore` 里，不会被提交。

复跑 P1–P3：

```bash
rm -rf src/generated/resources/.cache
./gradlew clean build --console=plain && cp build/libs/yumoai-1.0.2.jar /tmp/perf.jar
./gradlew clean build -PnoPerfMods --console=plain && cmp /tmp/perf.jar build/libs/yumoai-1.0.2.jar && echo IDENTICAL
./gradlew runData --console=plain
./gradlew runData -PnoPerfMods --console=plain
./gradlew runGameTestServer --console=plain
./gradlew runGameTestServer -PnoPerfMods --console=plain
```

## HUD 修复门禁（Item #56）

背景：1.0.2 之前 HUD 页面是用「世界内文档」建的（`ApricityUI.createInWorldDocument`），
AUI 只有 `WorldWindow` 那条路会画世界内文档，本模组没有那条路，所以页面建出来了却永远不显示。
1.0.2 的 HUD 修复改用平面文档 `Document.create` + AUI 自己的 `Client.drawOverlay`（`RenderGuiEvent.Post`，
`mc.screen == null` 时画），HUD 于是真的能画，且天然不叠在背包/暂停界面上。

| # | 怎么验 | 期望 | 结果 |
|---|---|---|---|
| H1 | `rm -rf src/generated/resources/.cache && ./gradlew build --console=plain`；再 `unzip -l build/libs/yumoai-1.0.2.jar \| grep -c META-INF/jarjar/`；`unzip -p … META-INF/neoforge.mods.toml \| grep modId` | `BUILD SUCCESSFUL`；jarjar 计数与改动前一致（**26**）；`modId="yumoai"` | ✅ `BUILD SUCCESSFUL`（配置缓存命中，6 tasks up-to-date，退出码 0）；`build/libs/yumoai-1.0.2.jar` **54,683,339 B** / sha256 `8c4992bc6e173ee034c2e78efab6cb5c08177dadb4544450beaff75bb8f2778d` / zip 条目 **78** / `META-INF/jarjar/` **26**（改动前基线同为 26）/ `modId="yumoai"` `version="1.0.2"` `authors="郁子酱社区 (YuMo233)"` / jar 内 `yumoai-ai/pages/chat-hud.html` 命中 1 |
| H2 | `./gradlew runData --console=plain` | `BUILD SUCCESSFUL` | ✅ `BUILD SUCCESSFUL in 19s`（8 actionable tasks: 1 executed, 7 up-to-date），进程退出码 0 |
| H3 | 进世界 `/yumoai hud on` 截图；`/yumoai hud off` 同一机位再截图 | 两张图对照，on 有面板、off 没有 | ✅ `docs/debug_shots/h3-on.png`（313,021 B，左下 `bottom-left 10 10`，面板与「按 V 说话」清晰可见）/ `h3-off.png`（298,851 B，同机位同朝向，面板整体消失，与远景逐像素无面板残留）。切换靠 `POST /api/clientcommand {"command":"/yumoai hud off"}`，聊天栏回「HUD 已隐藏。」 |
| H4 | `/yumoai hud pos top-left/top-right/bottom-left/bottom-right <x> <y>` 各截一张，拼 2×2 | 四张位置各不相同 | ✅ 四角 `corner-top-left.png`(317,592 B) / `corner-top-right.png`(316,488 B) / `corner-bottom-left.png`(308,928 B) / `corner-bottom-right.png`(318,295 B) → 拼图 `h4-corners.png`（1712×964，608,966 B，2×2 四格位置各异）；偏移 `off-bl10.png`(312,688) / `off-bl400.png`(315,978) / `off-tr10.png`(316,603) / `off-tr300.png`(311,914) → 拼图 `h4-offsets.png`（1712×964，643,403 B，x/y 位移肉眼可辨） |
| H5 | 三种状态各截一次：引擎未启动 / 问话过程中 / 平常 | 文案分别为 `引擎：未启动`、`AI 正在想…`、`按 V 说话` | ✅ `h5-idle2.png`(343,672 B) + 放大 `h5-idle2-crop.png`：金色「引擎：未启动」，日志区空；`h5-ready2.png`(413,004 B) + `h5-ready2-crop.png`：「按 V 说话」；`h5-busy-hud3.png`(385,080 B) + `h5-busy-hud3-crop.png`、`h5-busy-real.png`(388,047 B) + `h5-busy-real-crop.png`：「AI 正在想…」，同屏日志区有「你：…」「AI：…」。注：平面文档只在 `mc.screen == null` 时绘制，所以「想的过程中」这张必须先按 Esc 关掉面板再截 |
| H6 | HUD 显示时：真鼠标转视角、点物品栏、按 V 开面板 | 视角跟着转、物品栏能点、面板能开（HUD 不吃鼠标） | ✅ 见下方「H6 实测原文」 |
| H7 | 静止 10 秒后 `/yumoai hud off`，读 `logs/latest.log` 的 `[yumoai-ai] HUD 统计：…` | 整页重建次数不随帧增长；渲染耗时给出量级 | ✅ 见下方「H7 实测原文」 |
| H8 | 原 G1–G12 复跑一遍 | 不回退 | ✅ 自动项 G1–G6、G13 全部复跑通过（见下表「H8 复跑」）；人工项 G7/G8/G10/G11 在本轮 HUD 实测中顺带验到，G9/G12 本轮未复跑（见报告「已知还没修的」） |

### H6 实测原文

环境：`./gradlew runClient`（脚手架 mod 端口 25599；`/api/screen/state` 返回 `"width":427,"height":240,"scale":2.0`），HUD `bottom-left 10 10` 常亮。

- **转视角**：`focus.ps1 -ProcId 48112` → `POST /api/control {"state":"human"}`（返回 `"label":"未接管"`，`mouseGrabbed` 转 true）→ 真鼠标相对位移 `mouse-real.ps1 -Dx 260 -Dy -70 -Steps 14 -StepMs 14`（Win32 `SendInput` MOUSEEVENTF_MOVE）→ `/api/screen/state` 里 `yaw` **61.05 → 98.1**、`pitch` **8.25 → -1.5**，`mouseGrabbed` 始终 true。截图 `h6-HUD-on-before.png`(317,048 B) / `h6-HUD-on-after.png`(316,138 B)。
- **按 V 开面板**：`POST /api/input/key {"key":"V"}` → `{"ok":true,"key":"V","code":86,"mode":"keyboard"}` → `/api/screen/state` 的 `screen` 变 `com.yumo233.yumoai.ui.YumoAiUi$ChatScreen`；`{"key":"ENTER"}` → `{"ok":true,"key":"ENTER","code":257,"mode":"screen"}` 能发送；`{"key":"ESC"}` 关面板回世界、`mouseGrabbed` 回 true。
- **点物品栏**：真键盘 `E`（`key1.ps1 -Vk 0x45 -Scan 0x12`）→ `screen` 变 `net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen`、`mouseGrabbed` false，截图 `h6-inv-open.png`(174,692 B)：背包正常打开，**HUD 不叠在背包界面上**（平面文档只在 `mc.screen == null` 时画）。世界里按数字键 3（`-Vk 0x33 -Scan 0x04`）后 `heldItem` 从 stone 变 null，截图 `h6-key3.png`(399,396 B) 里 hotbar 高亮移到第 3 格 —— 键鼠对物品栏操作正常。
- **不挡聊天输入**：`POST /api/input/key {"key":"T"}` → `screen` 变 `net.minecraft.client.gui.screens.ChatScreen`，截图 `h6-chat-input2.png`(283,360 B)：原版聊天输入框在最下方，HUD 不覆盖它。
- **不挡接管胶囊**：胶囊画在 `RenderFrameEvent.Post`、订阅优先级 `LOWEST`（`aiscaffold/.../AiscaffoldClient.java:43`），是整帧最后一个绘制者；AUI 的 HUD 走 `RenderGuiEvent.Post`（`apricityui/client/Client.java:222`），比它早。所以胶囊永远画在 HUD 之上，不会被 HUD 盖住。实测同帧桌面截屏 `desk-caps-tl.png`（854×480，HUD 锚 top-left 10 10、`/api/control {"state":"ai"}` 返回 `"label":"AI 操作中 · 点击接管"`）里两样同时在画；像素扫描胶囊强调条位置 = `bbox=(246,12)-(605,13)`（物理像素，对应 GUI 坐标 x 123–303、y 6–26，与 `TakeoverOverlay.java:28-32` 的 `WIDTH=180 / HEIGHT=20 / TOP_MARGIN=6` 一致）。胶囊不在游戏内截图接口里出现，因为截图钩子挂在同一事件的 `HIGHEST`，比胶囊先跑。

### H7 实测原文

测法：`/yumoai hud on` → 静置 **10.00 s**（`python time.time()` 前后差）→ `/yumoai hud off`，关的时候模组自己把统计打进日志（`YumoAiUi.removeHud` → `LOGGER.info("[yumoai-ai] HUD 统计：{}", stats)`）。原文（`run/logs/latest.log`，GBK，`iconv -f GBK -t UTF-8` 后）：

```
[0412月2026 15:28:29.957] [aiscaffold-client-flow-1/INFO] [com.yumo233.yumoai.YumoAiMod/]: [yumoai-ai] HUD 统计：存在 10.3 秒，整页重建 0 次，日志重排 2 次，DOM 更新 54 次 / 累计 1.231 ms（avg 0.0228 ms）；AUI 绘制耗时 max/min/avg = max 0.48 ms  min 0.18 ms  avg 0.22 ms  g 13 img 7 sb 22  ly 0 tf 0
```

同会话里挂得最久的一次（1513.3 秒）：

```
[0412月2026 15:28:19.025] [aiscaffold-client-flow-3/INFO] [com.yumo233.yumoai.YumoAiMod/]: [yumoai-ai] HUD 统计：存在 1513.3 秒，整页重建 0 次，日志重排 8 次，DOM 更新 7574 次 / 累计 83.211 ms（avg 0.0110 ms）；AUI 绘制耗时 max/min/avg = max 0.39 ms  min 0.19 ms  avg 0.24 ms  g 13 img 7 sb 22  ly 0 tf 0
```

结论：静止 10 秒 **整页重建 0 次**（1513 秒那次也是 0），单次 DOM 更新 0.0228 ms、AUI 每帧总绘制 0.22–0.24 ms 量级；`ly 0` = 布局 0 次。

### H8 复跑

| 原项 | 本轮结果 |
|---|---|
| G1 `./gradlew build` | ✅ `BUILD SUCCESSFUL`，退出码 0 |
| G2 `ls build/libs/yumoai-*.jar` | ✅ `build/libs/yumoai-1.0.2.jar` 54,683,339 B |
| G3 `unzip -p … neoforge.mods.toml \| grep authors` | ✅ `modId="yumoai"` / `authors="郁子酱社区 (YuMo233)"` |
| G4 jarjar 计数 | ✅ 26（≥15） |
| G5 jar 内 `chat-hud.html` | ✅ 命中 1 条 `yumoai-ai/pages/chat-hud.html` |
| G6 `./gradlew publishToMavenLocal` | ✅ `BUILD SUCCESSFUL in 4s`；`~/.m2/repository/com/yumo233/yumoai/1.0.2/` 下 `yumoai-1.0.2.jar` **54,683,339 B**、`.pom` 992 B、`.module` 2,075 B（15:31 写入） |
| G13 `./gradlew runData` | ✅ `BUILD SUCCESSFUL in 19s`（同 H2） |
| G7 左下 HUD 条 + 引擎状态 | ✅ HUD 见 H3/H5 图；本轮 `/yumoai on` 后日志 `14:48:24.218` 启动引擎、`14:48:27.648`「引擎就绪，端口 11439」，HUD 提示从「引擎：启动中」变「按 V 说话」；AI 中文回复逐字出现在 `#ya-hud-log`（`h5-busy-real.png`），无方块字 |
| G8 按 V 面板 | ✅ 见 H6：面板弹出、输入框可打字（真键盘 `SendInput KEYEVENTF_UNICODE`）、`ENTER` 发送、`ESC` 关闭 |
| G9 重开对话为空 | ⏳ 本轮未复跑（要关掉整个客户端再起一次；与本次改动无关，逻辑在 `YumoAiConversation` 内存态，未触碰） |
| G10 无残留 llama-server | ✅ 客户端退出后 `netstat -ano \| grep 11439` 无监听；`wmic` 里剩下的 3 个 `llama-server.exe`（pid 24812 / 26200 / 50032）是本轮之前就在跑的别人实例，不是本仓库起的 |
| G11 `hud off` → `on` → `pos top-right 8 8` | ✅ 本轮反复切过（`hud pos top-left 10 10` / `bottom-left 10 10` / `off` / `on`），每次聊天栏回执与画面位置同步变化，见 H3/H4 图 |
| G12 `/yumoai config` 两路 | ⏳ 本轮未复跑（同上，HUD 改动没碰 `openConfig`）→ 后续 item 58 已修好并复跑，见下面「设置页门禁（Item #58）」C3–C5 |

## 设置页门禁（Item #58）

背景：G12 记的「`/yumoai config` 走命令通道会让客户端崩」。根因是命令通道在 aiscaffold 的线程池线程里执行
（`ClientThread.lambda$callLong$3`），回调里直接 `mc.setScreen(...)` 触发 `java.lang.IllegalStateException:
Rendersystem called from wrong thread`，紧接着 `mc.screen` 上留了个 `minecraft` 字段没填完的界面，下一帧
`Screen.handleDelayedNarration` 抛 `NullPointerException: Cannot invoke "Minecraft.getNarrator()" because
"this.minecraft" is null` 直接 FATAL。修法：`YumoAiUi` 新增 `runOnClientThread`（已在主线程就地跑，否则 `mc.execute`），
`openChat` / `closeChat` / `openConfigScreen` 三个界面入口全部经它调度；`openConfigScreen` 里再加 try/catch 兜底，
建页面失败时把 `mc.screen` 清回 parent，不把半初始化界面留给叙述回调。

| # | 怎么验 | 期望 | 结果 |
|---|---|---|---|
| C1 | `./gradlew build --console=plain`；`unzip -l build/libs/yumoai-1.0.2.jar \| grep -c META-INF/jarjar/`；`unzip -p … META-INF/neoforge.mods.toml \| grep modId` | `BUILD SUCCESSFUL`；jarjar 计数与改动前一致（**26**）；`modId="yumoai"` | ✅ `BUILD SUCCESSFUL`（退出码 0）；`build/libs/yumoai-1.0.2.jar` **54,683,818 B** / sha256 `db9651be129efb5680feac64bbd771c6e70a1860ced99b8d9443a2fb27eeb123` / zip 条目 **78** / `META-INF/jarjar/` **26**（改动前基线同为 26）/ `modId="yumoai"` `version="1.0.2"` `authors="郁子酱社区 (YuMo233)"` |
| C2 | `./gradlew runData --console=plain` | `BUILD SUCCESSFUL` | ✅ 退出码 **0**，末行 `[minecraft/DataGenerator]: All providers took: 0 ms` |
| C3 | `POST /api/clientcommand {"command":"/yumoai config"}`（复现原崩溃的那条路，非渲染线程）+ `GET /api/screen/state` | 设置页打开、客户端不崩、日志无 `wrong thread`、无新 crash-report | ✅ 返回 `{"ok":true,"executed":"client","command":"yumoai config"}`；`screen.name` = `com.yumo233.yumoai.ui.YumoAiConfigScreen`；`grep -ac "wrong thread" run/logs/latest.log` = **0**；`run/crash-reports/` 仍只有 2 个老文件（14:38、15:35），无新增；AUI 日志 `[AUI Open] id=16 path=yumoai/ai/config.html source=screen … status=ready totalMs=230.959 maxRenderMs=5.929`，全在 `Render thread` 上 |
| C4 | 页内点 HUD 开关 / 贴角 / 偏移 → 点保存 → 看 `run/config/yumoai-client.toml` | 配置文件真的变 | ✅ 见下方「C4 实测原文」 |
| C5 | ESC 与页内「关闭」按钮两条路各连开合 3 轮；HUD 开着时再开一次设置页 | 每轮 `screen.name` 正确切换、进程存活、无新 crash；HUD 不叠在设置页上、关页后恢复 | ✅ 见下方「C5 实测原文」 |

### C4 实测原文

输入通道：脚手架 jar 是 11:58 的新版（`run/mods/aiscaffold-1.0.0.jar`，197,136 B，含 `HumanPathInjector`），
点 AUI 元素用 `run/hudtest/atap.sh <guiX> <guiY>`（先真光标 `mouse-real.ps1 -X guiX*2 -Y guiY*2 -Activate` 挪到位，
再 `POST /api/input/tap`，AUI 靠 `GLFW.glfwGetCursorPos` 读真光标位置派发）。物理客户区 854×480 = GUI 427×240（scale 2）。

- HUD 开关：`atap.sh 159 175`（`#ya-hud-enabled`）→ `atap.sh 298 198`（`#ya-save`）→ `run/config/yumoai-client.toml`
  mtime 15:34:48 → **17:19:00**、size 927 → 928、`enabled = true` → **`enabled = false`**。
- 贴角：滚轮 `wheel.ps1 -ProcId 29100 -X 400 -Y 340 -Delta -300 -Times 4` 把 HUD 组滚进可视区 →
  `atap.sh 157 156`（点「左下」，高亮边框从「左上」移过来）→ `atap.sh 298 198` 保存 → **`anchor = "BOTTOM_LEFT"`**；
  再 `atap.sh 122 156`（「左上」）+ 保存 → 复原 `anchor = "TOP_LEFT"`。
- 偏移：`atap.sh 172 172`（`#ya-offset-x`）聚焦 → `/api/control {"state":"human"}` + `focus.ps1 -ProcId 29100` →
  真键盘 Backspace ×3（`key1.ps1 -Vk 0x08 -Scan 0x0E`）清空 → `type-real.ps1 -ProcId 29100 -Text "60" -DelayMs 90` →
  `state=ai` → `atap.sh 298 198` 保存 → **`offsetX = 60`**（mtime 17:57:00）；ESC 回世界截图
  `docs/debug_shots/c-hud-offset60.png`(232,947 B) 里面板明显左移。同套路改回 `offsetX = 10`。
- 端口：`atap.sh 240 100` 聚焦 → 真键盘清空 + `type-real.ps1 -Text "11439"` → 保存 → `port = 11439`（基线复原）。
- 收工时 `run/config/yumoai-client.toml` = `enabled = true` / `anchor = "TOP_LEFT"` / `offsetX = 10` / `offsetY = 10` /
  `port = 11439` / `autoStart = false` / `modelFile = ""`（与开工前一致）。

> 输入通道的坑（与 item 58 自身无关，属脚手架）：AI 接管状态下 `AiControl.onScreenKeyPressed/CharTyped/MouseButton*`
> 会把 ScreenEvent 全掐掉（`AiControl.java:228-248`），所以「点输入框 + 真键盘打字」必须先切 `state=human`；
> 而 `/api/input/tap` 与 `/api/input/text` 只在 `state=ai` 下能用。文本框只能「追加」，清空得靠真键盘 Backspace。

### C5 实测原文

客户端 java pid **29100**（第 12 次 `./gradlew runClient`，干净构建，脚手架 25607，世界 `hudshot-2`）。

- ESC 路：`/api/clientcommand {"command":"/yumoai config"}` → `POST /api/input/key {"key":"ESC"}`（`{"ok":true,"key":"ESC","code":256,"mode":"screen"}`）
  → `screen.name` 从 `com.yumo233.yumoai.ui.YumoAiConfigScreen` 变 `null`。连做 5 轮全部正常。
- 「关闭」按钮路：同样开页后 `atap.sh 310 40`（`#ya-config-close`，返回 `"mode":"screen-event","eventPress":true`）
  → `screen.name` 变 `null`。连做 3 轮，逐轮回显：
  `round1 open -> YumoAiConfigScreen` / `round1 close-btn -> null` / `round2 open -> …` / `round2 close-btn -> null` /
  `round3 open -> …` / `round3 close-btn -> null`。
- 全程 `Get-Process -Id 29100` 存活；`ls run/crash-reports/*.txt \| wc -l` = **2**（无新增）；`grep -ac "wrong thread"` = **0**。
- HUD 开着（`enabled = true`）时开设置页：`docs/debug_shots/c-cfg-with-hud.png`(208,966 B) —— 设置页完整显示，
  **HUD 面板不叠在页面上**（平面文档只在 `mc.screen == null` 时由 `Client.drawOverlay` 画），左上只剩 AUI 自带的
  FrameTimingHud 绿字；ESC 回世界的 `c-closed-world.png`(194,189 B) 里 HUD 面板照常出现在左上。⇒ HUD 那次改动与本缺陷互不加重。
- 另：设置页正常态截图 `c-ready.png`(210,871 B)、保存后 `c-saved.png`(211,103 B)、贴左下角验证 `c-hud-bottom-left.png`(179,693 B)。

## 硬件预设门禁（Item #59）

背景：分布式推理（`docs/adr/0001-distributed-inference.md`）把「要不要把本机算力共享出去」变成默认值问题——
4B Q4_K_M 跑 8K 上下文吃 4.1–4.3 GB 显存，客户端自己还要 1–2 GB，小显存机器开了就卡。所以首次启动探一次硬件，
按档位写默认值，探过一次就不再覆盖（手改值重启仍然保留）。

档位（`HardwarePreset.decide`，纯函数，不吃 IO）：

| 显存总量 | `engine.autoStart` | `share.enabled` | `share.maxSlots` |
|---|---|---|---|
| ≥ 8192 MB | 开 | 开 | 2 |
| 6144–8191 MB | 开 | 开 | 1 |
| 4096–6143 MB | 开 | 关 | 1 |
| < 4096 MB 或探不到 | 关 | 关 | 1 |

附加压条：总内存 < 12288 MB 或逻辑核 < 8 时 `share.enabled` 一律关（其余不动）。
`wmi-suspect`（WMI 的 32 位 `AdapterRAM`，本机实测溢出成 4293918720）只许判到「自动启动开 / 共享关」这一档，绝不判共享开。

探测顺序（前一步成功就停）：`llama-server --list-devices` → `nvidia-smi` → 显卡驱动注册表 `HardwareInformation.qwMemorySize`
→ WMI `AdapterRAM`。每步独立进程、5 秒超时、任何异常只记日志，绝不抛到启动流程。

| # | 怎么验 | 期望 | 结果 |
|---|---|---|---|
| H1 | 本机客户端里 `/yumoai hardware` | `vramTotalMb` 落在 5800–6500、`source` = `llama-server`；第一步失败时 source 必须如实降档 | ✅ `显存 6140 MB（空闲 5073 MB）`、`来源：llama-server（引擎自带探测，最可信）`；降档见下方 H6 实测原文（`nvidia-smi`） |
| H2 | 单测 `decide()` 六类输入（8192+/6144/4096/3000/0、`wmi-suspect`） | 与档位表一致；`wmi-suspect` 永不 `shareEnabled=true` | ✅ `10 tests, 0 failures, 0 errors`（`./gradlew test`）；`wmi-suspect` 六个显存值全部 `share=false` |
| H3 | 单测：总内存 8192 MB / 逻辑核 4 时显存给到 8 GB | 仍然 `shareEnabled=false` | ✅ 同上，`lowRamBlocksShare` 与 `lowCoresBlockShare` 两个用例 PASSED |
| H4 | 删 `run/config/yumoai-client.toml` 后启动，进世界 | 四项与 `decide()` 一致 | ✅ 见下方「H4 实测原文」：`autoStart=true` / `enabled=false` / `maxSlots=1` / `probed=true` / `vramTotalMb=6140` / `source="llama-server"`，与本机档位（6140 < 6144 → 4096–6143 档）完全一致 |
| H5 | 手改 `share.maxSlots=3` 后重启 | 仍是 3，不被覆盖 | ✅ 见下方「H5 实测原文」：重启后 `maxSlots = 3`、日志无「首次硬件探测」行（`probed=true` 直接短路） |
| H6 | 把 `bin/llama-server.exe` 临时改名后启动 | 不崩不卡，启动耗时与平时差 < 2 秒；source 如实降档 | ✅ 见下方「H6 实测原文」：4 轮正常档 vs 4 轮改名档交替对照，平均差 **+1.04 秒**（http 锚点）/ **+0.95 秒**（sound 锚点）；探测段本身 0.60–2.58 秒；source 降为 `nvidia-smi` |
| H7 | `./gradlew build`、`./gradlew runData` | 都 `BUILD SUCCESSFUL`；jar 内 `META-INF/jarjar/` 条目数与基线一致（26） | ✅ `build` `BUILD SUCCESSFUL in 950ms`；`runData` `BUILD SUCCESSFUL in 13s`（末行 `All providers took: 0 ms`）；`build/libs/yumoai-1.0.2.jar` **54,697,485 B** / sha256 `995eb650…0843` / zip 条目 **83** / `META-INF/jarjar/` **26** |
| H8 | 原门禁不回退：A/B/C/D/E/F/G/H/I 共 9 轮 `runClient` 启动 | 无崩溃、无新 crash-report | ✅ 9 轮全部正常起停；`run/crash-reports/` 不存在（基线 0 == 结果 0）；9 份日志 `grep -ac "wrong thread"` 全为 **0**；`grep -ac "Exception\|ERROR"` 稳定在 **18–28** 行，全部是既有噪声（ApricityUI 的 `Invalid path in pack: … SKILL.md`、mixin `ClassNotFoundException`、AUI 调试器 `BindException 25321`），yumoai 自身 0 条 |

### H1 + H4 + H6 探测实测原文

四步探测链路（在本 worktree 下直接跑，`run/yumoai-ai/bin/llama-server.exe --list-devices` 391 ms、`nvidia-smi` 93 ms）：

```
### 1 llama-server --list-devices
Available devices:
  CUDA0: NVIDIA GeForce RTX 4050 Laptop GPU (6140 MiB, 5073 MiB free)
### 2 nvidia-smi
6141, NVIDIA GeForce RTX 4050 Laptop GPU
### 3 registry
错误: 系统找不到指定的注册表值          ← 本机无 HardwareInformation.qwMemorySize，必降档
### 4 wmic
AdapterRAM=2147479552
AdapterRAM=4293918720                    ← 32 位字段溢出，只能当 wmi-suspect
```

进世界后 `/yumoai hardware` 的三行（从 `latest.log` 的 `[CHAT]` 行取回，同时 `shot-A.png` 可见）：

```
[Yumo AI] 硬件：NVIDIA GeForce RTX 4050 Laptop GPU｜显存 6140 MB（空闲 5073 MB）｜内存 16077 MB｜逻辑核 20
[Yumo AI] 来源：llama-server（引擎自带探测，最可信）
[Yumo AI] 判定：自动启动 开，共享 关，并发槽 1｜当前配置：自动启动 开，共享 关，并发槽 1
```

首次探测日志行（`run/logs/latest.log`，删配置后重启的那一轮）：

```
[0412月2026 23:08:56.005] [modloading-sync-worker/INFO] [com.yumo233.yumoai.YumoAiMod/]:
  [yumoai-ai] 首次硬件探测：NVIDIA GeForce RTX 4050 Laptop GPU，显存 6140 MB（空闲 5073 MB），
  内存 16077 MB，逻辑核 20，来源 llama-server → 自动启动=true，共享=false，并发槽=1
```

### H4 实测原文

删掉 `run/config/yumoai-client.toml` 后启动客户端、进世界，配置被写回（截取相关行）：

```toml
[engine]
	port = 11434
	autoStart = true
	modelFile = ""

[hardware]
	probed = true
	vramTotalMb = 6140
	source = "llama-server"

[share]
	enabled = false
	maxSlots = 1
```

本机显存 6140 MB < 6144，落 4096–6143 档 ⇒ `(autoStart=true, shareEnabled=false, shareSlots=1)`，与实际写入完全一致；
总内存 16077 MB > 12288、逻辑核 20 ≥ 8，附加压条不生效。旁证：`run/yumoai-ai/models` 里没有 `.gguf`，
`autoStart=true` 让引擎走了预期内的降级 WARN（`没找到模型文件，AI 功能已停用。…`），客户端不崩。

### H5 实测原文

把 `share.maxSlots` 手改成 `3` 后重启：

```toml
[hardware]
	probed = true
	source = "llama-server"

[share]
	enabled = false
	maxSlots = 3
```

日志里**没有**「首次硬件探测」行（`probed=true` 短路，不重探）。`/yumoai hardware` 第三行正好把「判定值」与
「当前配置值」并列摆出来，这条证据最直接：

```
[Yumo AI] 判定：自动启动 开，共享 关，并发槽 1｜当前配置：自动启动 开，共享 关，并发槽 3
```

### H6 实测原文

把 `run/yumoai-ai/bin/llama-server.exe` 改名成 `.bak`、删配置重探，交替跑 4 轮正常档（A/D/F/H）与 4 轮改名档（C/E/G/I），
启动锚点取 `ModLauncher running` 到 `本地 HTTP 服务已启动` / `Sound engine started`：

| 轮次 | 档位 | 探测来源 | 探测段（初始化完成→首次探测） | http 锚点 | sound 锚点 |
|---|---|---|---|---|---|
| A | 正常 | llama-server | 1.056 s | 18.747 s | 18.260 s |
| D | 正常 | llama-server | 2.582 s | 22.190 s | 21.763 s |
| F | 正常 | llama-server | 0.979 s | 21.864 s | 21.458 s |
| H | 正常 | llama-server | 0.968 s | 20.924 s | 20.479 s |
| C | 改名 | nvidia-smi | 0.621 s | 21.376 s | 20.928 s |
| E | 改名 | nvidia-smi | 0.835 s | 24.827 s | 24.048 s |
| G | 改名 | nvidia-smi | 0.602 s | 21.784 s | 21.279 s |
| I | 改名 | nvidia-smi | 0.752 s | 19.904 s | 19.513 s |

- 正常档均值 20.93 s / 21.97 s（http），改名档 20.49 s / 21.44 s（sound）—— **平均差 +1.04 s（http）/ +0.95 s（sound）**。
  单看某一对（如 A vs E）会差到 6 秒，那是机器抖动（同一时刻还有别人的客户端在跑，闸方差本身就有 ±2 秒），
  所以用交替 8 轮的均值判定。
- 探测段本身 0.60–2.58 秒，**改名档反而更快**（没有起 llama-server 进程）⇒ 改名不会带来额外等待。
- 降档日志原文：

```
[0412月2026 23:19:57.085] [modloading-sync-worker/INFO] [com.yumo233.yumoai.YumoAiMod/]:
  [yumoai-ai] 硬件探测：没有 …\run\yumoai-ai\bin\llama-server.exe，跳过 llama-server 探测
[0412月2026 23:19:57.153] [modloading-sync-worker/INFO] [com.yumo233.yumoai.YumoAiMod/]:
  [yumoai-ai] 首次硬件探测：NVIDIA GeForce RTX 4050 Laptop GPU，显存 6141 MB（空闲 -1 MB），
  内存 16077 MB，逻辑核 20，来源 nvidia-smi → 自动启动=true，共享=false，并发槽=1
```

进世界后三行（`shot-G.png` 同屏）：

```
[Yumo AI] 硬件：NVIDIA GeForce RTX 4050 Laptop GPU｜显存 6141 MB｜内存 16077 MB｜逻辑核 20
[Yumo AI] 来源：nvidia-smi（NVIDIA 驱动工具）
[Yumo AI] 判定：自动启动 开，共享 关，并发槽 1｜当前配置：自动启动 开，共享 关，并发槽 1
```

写进配置的 `source` 也随之变成 `"nvidia-smi"`——**没有硬写 llama-server**。跑完已还原（`llama-server.exe` 10,240 B 在位）。
单条噪声说明：B 轮出现过一次 `Failed to save chunk` + `Preparing crash report`，栈全在 `c2me$runOneChunkAutoSave`
→ `ChunkSerializer.packOffsets`，是开发档 C2ME 的既有问题、与本次改动无关，且没落进 `run/crash-reports/`
（只写了 `run/debug/chunk-hwB-…-server.txt`）。

## 多人共享推理门禁（Item #60）

工单：`specs/yumoai-node-sharing.md`。报告：`docs/reports/node-sharing.md`。
一句话：一个玩家开着的 llama-server 能被同服别的玩家借走，服务端只维护一张节点表。

复跑命令（Windows + Git Bash，工作目录为仓库根）：

```bash
# N1–N4、N5–N7 的纯逻辑部分（不需要 MC，也不需要真模型）
./gradlew test --rerun-tasks

# N8–N11：需要一台真 llama-server 当「别人的节点」
cd D:/app/yumoai && nohup ./bin/llama-server.exe \
  -m models/Qwen3.5-4B-Q4_K_M.gguf --host 0.0.0.0 --port 11437 \
  --api-key testkey --jinja -c 4096 -ngl 99 -t 8 -a qwen3.5-4b \
  --no-webui --parallel 1 -fa on --no-context-shift -rea off &
YUMOAI_E2E_MODEL="D:/app/yumoai/models/Qwen3.5-4B-Q4_K_M.gguf" \
  ./gradlew test --tests "com.yumo233.yumoai.client.ManualNodeE2ETest" --rerun-tasks

# N12
./gradlew build && ./gradlew runData
unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/"
```

### N1 NodeRegistry

`src/test/java/com/yumo233/yumoai/server/NodeRegistryTest.java`，8 例：
announce/get/remove、重复上报同值不算变化、`snapshotFor` 排序（共享在前）、
`allowBorrow=false` 时 host/port/apiKey 全被抹、`enabled=false` 时连 OP 也看不到、
`shareVisibleToAll=false` 时只 OP 可见、changeListener 只在真变化时触发。

### N2 NodeSelector

`src/test/java/com/yumo233/yumoai/client/NodeSelectorTest.java`，12 例：
本机 ready 永远赢、rtt 最低优先、模型不一致跳过、跳过自己、未共享不选、探不通不选、
手动节点兜底、远端优先于手动、模型 `unknown` 时绝不借、`queueText` 的 5 秒/60 秒阈值、
`ManualNode.parse` 正常/坏行/注释。

### N3 ModelIdentity

`src/test/java/com/yumo233/yumoai/core/ModelIdentityTest.java`，6 例：
9 MiB 稀疏假模型（头尾各 4 MiB 写实）；同文件两次结果相同；格式 `文件名|字节数|16位hex`；
改一字节结果变；**缓存命中时 `hashReads() == 0`**；坏缓存重算；文件不存在返回 `unknown`。

### N4 payload roundtrip

`src/test/java/com/yumo233/yumoai/net/PayloadCodecTest.java`，8 例：
全字段含中文玩家名 `郁子酱` roundtrip、整表 roundtrip（含空表/null）、超长字符串截断到 256、
截断后仍是合法字符、null 字段、>256 KiB 拒绝、端口/槽位钳制、流式 `writeEntry`/`readEntry` roundtrip。

### N5 专用服务器 + 一个客户端

`run/eula.txt` 置 `eula=true`，`run/server.properties` 用 `server-port=25577`（避开 25565 与 25599–25612）、
`online-mode=false`、`level-type=flat`、`difficulty=peaceful`、`spawn-protection=0`。
`./gradlew runServer` → `Done (1.024s)!`，然后 `./gradlew runClient` 点「多人游戏 → 直接连接 → 127.0.0.1:25577」。

服务端日志原文（进服瞬间，引擎还没起来）：

```
[yumoai-ai] NodeAnnounce：玩家=Dev 共享=false 地址=-:0 槽=2 模型=unknown key=****
```

引擎起来后自动重报（`announceIfChanged` 只在 `selfEntry()` 变了才发）：

```
[yumoai-ai] NodeAnnounce：玩家=Dev 共享=true 地址=0.0.0.0:25612 槽=2 模型=Qwen3.5-4B-Q4_K_M.gguf|2740937888|e0e25a7e0ef435b0 key=201a****
```

客户端 `/yumoai node` 五行：

```
[Yumo AI] 本机共享：开｜端口 25612｜槽 2｜密钥 201a****｜模型标识 Qwen3.5-4B-…
[Yumo AI] AI 跑在：本机（本机（127.0.0.1:25612））
[Yumo AI] 服务器节点表 1 条：
[Yumo AI] Dev（我）｜共享 开｜槽 2｜即可借用 是｜模型 一致
[Yumo AI] 手动节点：没配（share.manualNodes）。
```

### N6 share.enabled 改 false

改 `run/config/yumoai-client.toml` 的 `[share] enabled = false`，重启客户端重进服，
服务端新行：

```
[yumoai-ai] NodeAnnounce：玩家=Dev 共享=false 地址=-:0 槽=2 模型=unknown key=****
```

`sharing=false` 且 endpoint 三项全空。选点侧「不会被别人选中」由
`NodeFlowTest.sharingOffIsNotBorrowable` 与 `borrowDisabledHidesEndpoint` 覆盖（单测模拟第二个客户端）。

### N7 下线移除

`/api/game/leave` 后服务端日志：

```
[Server thread/INFO] [minecraft/MinecraftServer]: Dev left the game
[yumoai-ai] 节点下线：380df991-f603-344c-a090-369bad2a924a
```

即时移除，不等 `net.tableRefreshSeconds`（5 秒）。

另：`NodeFlowTest` 覆盖了「payload 里谎称别人的 UUID 也不采信（以连接上下文为准）」与
「changeListener 在进服/退服各触发一次」。

### N8 借手动节点聊天

`run/config/yumoai-client.toml`：`[engine] autoStart = false`，
`[share] manualNodes = ["127.0.0.1:11437|testkey|Qwen3.5-4B-Q4_K_M.gguf|2740937888|e0e25a7e0ef435b0"]`。
模型标识用 `ModelIdentity` 现算（另用 python 独立算 SHA-256(头 4 MiB + 尾 4 MiB) 前 8 字节，结果一致）。

客户端日志：

```
[yumoai-ai-chat] 建立客户端，baseUrl=http://127.0.0.1:11437（超时 60 秒）
```

界面：AI 气泡回真内容；HUD 左下角 `AI 跑在：手动节点｜按 V 说话`；
`/yumoai node` 显示 `AI 跑在：手动节点（手动节点（127.0.0.1:11437））`、`手动节点 1 条：127.0.0.1:11437`。

同一场景的单测版：`ManualNodeE2ETest.N8` 直接发 `POST /v1/messages`，断言 HTTP 200、回复非空、
返回 `model == "qwen3.5-4b"`。

### N9 modelId 改错一个字符

把 manualNodes 里末位 `…e0e25a7e0ef435b0` 改成 `…b1`，12 秒后 `/yumoai node`：

```
[Yumo AI] 暂无可用算力
```

（`NodeStatus.modelUsable` + `sameModel` 直接把它筛掉，连 `/health` 都不探。）

### N10 api-key 改错

把 manualNodes 的密钥改成 `wrong-key`，聊天红框：

```
引擎拒绝了请求（HTTP 401），检查引擎启动参数。
```

客户端不崩，状态行 `出错了，看下面那条红框。`。密钥不外泄：

```bash
grep -c "wrong-key" .tmp-e2e/client.log   # 0
grep -c "testkey"    .tmp-e2e/client.log   # 0
```

（所有打日志的地方都走 `NodeKey.mask()` / `NodeEntry.maskedApiKey()`，只留前 4 位。）

### N11 排队 → 60 秒超时

手动节点用 `--parallel 1` 起（`n_ctx_slot = 4096`），先用一个 `max_tokens: 4000` 的请求占满槽。
再在客户端发一句话：

- 第 8 秒：状态行 `节点忙，排队中`
- 第 60 秒：红框 `节点排队超时，换一个节点或稍后再试`，状态行 `出错了，看下面那条红框。`

客户端日志：`02:56:55 建立客户端，baseUrl=http://127.0.0.1:11437（超时 60 秒）` → `02:57:55 网络错误`，正好 60 秒。
（修 `.maxRetries(0)` 之前是 180 秒，见报告 3.4 节。）

直接把节点进程杀掉的那一轮，40 秒时界面仍停在「节点忙，排队中」——llama-server 被 kill 时 TCP 连接是被
RST 断的还是挂着，取决于它死在哪一步；挂住就一直等到 60 秒超时。这一条以「超时一定会到」为准。

### N12 不回退

```
./gradlew build     → BUILD SUCCESSFUL
./gradlew runData   → BUILD SUCCESSFUL
unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/" → 26
```

### N13 单人客户端

`/api/game/create` 建 `nodetest` 单人存档（创造，种子 42），`/yumoai node`：

```
[Yumo AI] 本机共享：关｜端口 25612｜槽 1｜密钥 201a****｜模型标识 Qwen3.5-4B-…
[Yumo AI] AI 跑在：本机（本机（127.0.0.1:25612））
[Yumo AI] 服务器节点表 1 条：
[Yumo AI] Dev（我）｜共享 关｜槽 2｜即可借用 否｜模型 未知
[Yumo AI] 手动节点：没配（share.manualNodes）。
```

聊天正常（问 `say hi in chinese` 回「你好！」）。单人里也会发 `NodeAnnounce`，但没服务端接，
`ClientNodeTable` 捕获 RuntimeException 只打 debug，不报错、不刷屏。

### N14 HUD 与设置页不回退

HUD（左下角三行 + 提示行）：

```
你：say hi in chinese
他：你好！
AI 跑在：本机｜按 V 说话
```

`/yumoai config` 打开设置页，「状态 就绪，端口 25612，已运行 2 秒 / 进游戏自动拉起引擎 开 / 端口 25612 /
模型文件 / 显示 HUD 开 / 吸附哪个角 左上|右上|左下|右下 / 保存」——与 Item #58 的 C1–C5 一致，无回退。

### 单测汇总

```
./gradlew test --rerun-tasks
→ tests 56, skipped 4, failures 0
```

56 = `HardwarePresetTest` 10 + `NodeRegistryTest` 8 + `NodeSelectorTest` 12 + `ModelIdentityTest` 6
+ `PayloadCodecTest` 8 + `NodeFlowTest` 8 + `ManualNodeE2ETest` 4（默认 skipped）。

带 `YUMOAI_E2E_MODEL` 时 `ManualNodeE2ETest` 四条全 PASSED。

### 运行时踩出来的三个坑（结论记这，细节见报告第 3 节）

1. `CustomPacketPayload.createType("yumoai:node_announce")` 会拼成 `minecraft:yumoai:node_announce`，
   冒号非法 → 服务端启动即 `ResourceLocationException`。改成自己 `new CustomPacketPayload.Type<>(id(path))`。
2. `YumoAiServerConfig.policy()` 的匿名类里 `return allowBorrow();` 自己调自己 → 第一个玩家进服时
   `StackOverflowError` 把服务端打崩。改成显式 `YumoAiServerConfig.allowBorrow()`。
3. `ManualNode.parse` 用无限 `split("\\|")` 把 `文件名|字节数|哈希` 的 modelId 切碎 → 手动节点永远匹配不上。
   改成 `split("\\|", 3)`。

## 节点失效切换门禁（Item #66）

工单：`specs/yumoai-node-failover.md`。报告：`docs/reports/item66-node-failover.md`。
一句话：借来的节点进程被 kill 时，客户端几秒内换到下一个可用节点，不再干等 60 秒。

### 做了什么（实现摘要）

| 项 | 改动 |
|---|---|
| 超时分档 | `QUEUE_TIMEOUT_MS`（60s，存量排队上限）保持不变；新增 `QUEUE_DEADLINE_MS = QUEUE_TIMEOUT_MS`（别名，给新代码读）、`NODE_DEAD_MS = 6_000`（首字超时）、`NODE_DOWN_MS = 15_000`（判死冷却）、`FAILOVER_MAX = 1`（最多换 1 个节点） |
| 判死表 | `NodeSelector.markNodeDown(baseUrl, reason)` + `isDown/downReason`；选点（static `pick` 与实例 `pick`）跳过判死节点；`clearCurrent()` 时一并清空 |
| 判死原因上界面 | `NodeStatus` 加 `nodeDownReason` 字段，`hudText()` 在 NONE 时显示「暂无可用算力（节点已下线：xxx）」；`queueText` 双参版在 `NODE_DEAD_MS` 后给出「节点已下线：xxx」 |
| 首字看门狗 | `YumoAiClient.firstByteWatch(...)`：读流仍在**当前线程**（不许另起线程读流），`scheduleWithFixedDelay(200ms, 250ms)` 检查 idle；到点先 `probeNow(baseUrl)`，通 → 重置计时继续等排队（不误杀槽满），不通 → 记死因 + `stream.close()` + `reader.interrupt()`；ses 存 `DOGS`，`finally { purgeWatchers(id) }` 回收 |
| 换节点 | `run(...)` 改成 while 换节点循环，`attempt(...)` 返回 `Dead(reason)` 就 `markNodeDown` + `resolveBorrow()` 重试；本机判死不换节点、只报原文案；换不到就 `NO_CAPACITY_FAILOVER`，**绝不回退本机** |

### N12 单测 · 判死表与选点

`src/test/java/com/yumo233/yumoai/client/NodeFailoverTest.java`（13 例）。用 `setHealth` 注入假探测器、`setClock` 控时，不碰真网络：

```
CHECK: ./gradlew test --offline --rerun-tasks --tests 'com.yumo233.yumoai.client.NodeFailoverTest'
EXPECT: BUILD SUCCESSFUL，13 例全 PASSED，0 failures / 0 errors
CWD: .
```

实测输出（`build/test-results/test/TEST-com.yumo233.yumoai.client.NodeFailoverTest.xml`，13 例 0 failure）：

```
N12：判死会清掉 rtt 缓存，选点重新探活而不是拿旧结果
N12：markNodeDown 的坏参数不写表、不炸
N12：FAILOVER_MAX 是 1，一轮最多再换一个节点
N13：节点探不通时 6 秒就报「节点已下线」，不再骗人说排队中
N12：判死表按 baseUrl 记账，别的节点不受牵连
N12：退世界清缓存时判死表一起清空
N13：节点活着只是排队，文案和存量完全一致（5 秒排队中 / 60 秒超时）
N13：60 秒排队上限沿用 QUEUE_TIMEOUT_MS，没有偷偷改小
N12：原因留空时兜底成「连接被重置」，界面不显示空白
N12：判死期内的节点即使探得通也不选（防止同一条坏连接反复被挑中）
N12：判死的节点在冷却期内被选点跳过，换到下一个
N12：冷却期默认 15 秒，过期自动恢复并重新探测
N12：全灭时选点返回 NONE，并把下线原因带给界面
→ 13 PASSED / 0 FAILED
```

| # | 用例 | 断言要点 |
|---|---|---|
| 1 | `deadNodeIsSkipped` | A 被判死后 `pick` 落到 B；B 也死才 NONE |
| 2 | `markDownInvalidatesRttCache` | 判死顺手清掉该 url 的 rtt 缓存，不再拿旧「还活着」 |
| 3 | `downExpiresAfterCoolDown` | 14_999ms 仍跳过，+2ms 后 A 夺回最低 rtt |
| 4 | `allDownReportsReason` | 全灭 → `hudText() == "暂无可用算力（节点已下线：连接被重置）"` |
| 5 | `downIsPerNode` | 判死只影响被判的那条 |
| 6 | `clearCurrentWipesDownTable` | 退世界清判死表，免误判下一局 |
| 7 | `markDownIgnoresBlankUrl` | 空 url 直接 return，不写脏数据 |
| 8 | `markDownFillsDefaultReason` | 空原因兜底「连接被重置」 |
| 9 | `failoverMaxIsOne` | `canFailover(0,true)=true`、`canFailover(1,true)=false` |
| 10 | `deadNodeTextAfterSixSeconds` | 6_000ms 后给「节点已下线：连接被重置」 |
| 11 | `aliveNodeKeepsLegacyText` | 5_999ms 前仍是「节点忙，排队中」 |
| 12 | `queueDeadlineUnchanged` | 60s 排队超时文案没被改 |
| 13 | `downBeatsHealthyProbe` | 就算 probe 通，判死期内也不选（rtt 缓存失效点） |

### N13 单测 · 排队文案两档不互相污染

`NodeFailoverTest` 内（`deadNodeTextAfterSixSeconds` / `aliveNodeKeepsLegacyText` / `queueDeadlineUnchanged`）：
60 秒**前**的排队语义完全没变（存量断言 `queueText(0)=null`、`queueText(4_999)=null`、`queueText(5_000)="节点忙，排队中"`、`queueText(60_000)="节点排队超时…"` 全绿）；
双参版只在 `reason != null && elapsed >= NODE_DEAD_MS` 时给判死文案，reason 为 null 时逐字回落单参版。

### N14 单测 · 超时档

`src/test/java/com/yumo233/yumoai/core/NodeTimeoutTierTest.java`（4 例）：
`timeoutSeconds` 本机 30 / 远端 60 不变；两档不等且远端档 `== QUEUE_DEADLINE_MS/1000`；
`NODE_DEAD_MS < QUEUE_DEADLINE_MS/4`（首字超时必须在 15 秒内，否则「几秒内换节点」不成立）。

```
CHECK: ./gradlew test --offline --rerun-tasks --tests 'com.yumo233.yumoai.core.NodeTimeoutTierTest'
EXPECT: BUILD SUCCESSFUL，4 例全 PASSED
CWD: .
```

实测输出（`build/test-results/test/TEST-com.yumo233.yumoai.core.NodeTimeoutTierTest.xml`）：

```
N14：本机仍是 30 秒档，没有被首字超时改动
N14：首字超时比排队上限小得多，才能几秒内换节点而不是干等
N14：两档确实不同，而且都是整秒
N14：借来的节点（远端 / 手动）仍是 60 秒排队上限
→ 4 PASSED / 0 FAILED
```

### 单测汇总

```
./gradlew test --offline --rerun-tasks
→ tests 73, skipped 4, failures 0, errors 0
```

73 = 基线 56 + `NodeFailoverTest` 13 + `NodeTimeoutTierTest` 4；skipped 4 仍是 `ManualNodeE2ETest`（需 `YUMOAI_E2E_MODEL`）。

### N15 真机实测（必须项）

```
CHECK: mcgate acquire -Holder item66 -Kind visual -Hold 30 -Timeout 90
       ./gradlew runClient（两节点：25616 GPU / 25617 CPU，均为 manualNodes 借来的节点）
       发一条消息后 taskkill 当前节点 → 读 run/logs/latest.log
EXPECT: 出现「已下线（连接被重置），换到 手动节点（…）」，新节点把这条消息正常回完；
        两节点全 kill 时报「暂无可用算力：借你的节点已下线，也没有别的模型一致的节点能换。」
CWD: .
```

见 [`docs/reports/item66-node-failover.md`](docs/reports/item66-node-failover.md) 第 3 节完整过程与日志原文。三个场景的实测结论：

| 场景 | 判死方式 | 切换耗时 | 结果 |
|---|---|---|---|
| 当前节点进程被 kill（RST） | `已下线（连接被重置）` | **141 ms**（另一次 422 ms） | ✅ 换到另一节点并正常回完 |
| 两个节点全 kill | `已下线（连接被拒绝），没有可换的节点` | **14 ms**（另一次 65 ms） | ✅ 报「暂无可用算力」，不回退本机 |
| 节点进程被挂起（TCP 通但不响应） | `首字超时 6222 ms 且探活不通，判为节点已下线` | 判死 **6.2 s**，总耗时约 **40 s** | ⚠️ 见下方边界 |

kill 场景与全灭场景各留了一张截图：`run/screenshots/item66-n15-b-kill-switched.png`（222,910 B）、`run/screenshots/item66-n15-c-nocapacity.png`（221,606 B），另加基线 `item66-n15-a-baseline.png`（209,152 B），都是 854×480；像素统计见 REPORT 第 3.5 节（`run/` 是 gitignore 目录，PNG 不入库）。

- kill 场景走的是「连接被重置」这条信号，不到 1 秒就切完，远在工单要求的 10 秒内；
- 全灭场景直接报 `暂无可用算力：借你的节点已下线，也没有别的模型一致的节点能换。`，**没有**回退本机，也没有干等 60 秒；
- 本机档 30 秒文案与换节点行为未受影响（本机判死只报错，不换节点）；
- 假死场景看门狗 6.2 秒判定准确，但底层 HTTP 还卡在「等响应头」，总耗时约 40 秒不达「10 秒内切换」——属已知限制，取舍理由见 REPORT 第 5 节。

### 没做到的 / 边界

- 首字看门狗覆盖「连接在，但一个 SSE 事件都不来」的两类成因：进程已死（探活立刻不通）与进程假死（探活也不通，如被挂起的机器）。**纯排队**（进程健康、槽满）会被正确判定为「还活着」，继续等 60 秒排队上限，不会被 6 秒误杀。
- **假死场景的已知限制**：看门狗在 6.2 秒内能准确判死，但如果此时流式调用还卡在「等响应头」（`createStreaming` 尚未返回、拿不到 `StreamResponse`），`stream.close()` 落空，聊天线程要等对端恢复或底层超时才退出，实测总耗时约 40 秒。kill 发 RST 的场景不受影响（141–422 ms）。详见 REPORT 第 5 节。
- 看门狗在读循环外另起 `scheduleWithFixedDelay`，但**读流本身仍在客户端那条 `yumoai-ai-chat` 线程上**，满足「不许另起线程读流」。
- `NODE_DEAD_MS` 默认取 6 秒：比 5 秒排队提示晚 1 秒，让「排队中」和「已下线」在时间线上不打架。

## 合成输入桥接门禁（Item #57）

脚手架（`aiscaffold`）的 `POST /api/input/text` 与 `POST /api/input/tap` 要能打进 yumoai 自己的 AUI 对话面板。
实现见 [`docs/reports/item57-aui-input.md`](docs/reports/item57-aui-input.md)，证据在 `docs/evidence-item57/`。

| # | 检查 | 期望 | 结果 |
|---|---|---|---|
| A1 | `./gradlew build --console=plain` | `BUILD SUCCESSFUL` | ✅ jar 54,761,261 B（合并后本地复跑） |
| A2 | `grep -rn "InjectionHooks\|aiscaffold" src/main/java/` | 命中全部在 `client/ScaffoldInputBridge.java`，无链接期脚手架类型 | ✅ 9 处（5 javadoc + 4 字符串常量） |
| A3 | 不装脚手架 `./gradlew runClient` | `NoClassDefFoundError` 零次 | ✅ 见 `docs/evidence-item57/a3-nofacade-runclient.log` |
| A4 | 装脚手架后 `POST /api/input/text` | 返回 `mode:"hook"`，输入框出现文字、可顺序追加、客户端不崩 | ✅ `docs/evidence-item57/a4_responses.json` |
| A5 | `POST /api/input/tap` 点 `#ya-send` | 消息发出、输入框清空、助手回复出现 | ✅ `docs/evidence-item57/a5_responses.json` |
| A6 | 面板全屏扫点击（含接管胶囊矩形与纵向边界） | `AiControl.state` 恒为 `ai`，无一次被夺权 | ✅ 全屏 132 点 + 胶囊 66 点 + 边界 21 点（`a6_*.json`） |
| A7 | `./gradlew test --rerun-tasks` | 全绿；`META-INF/jarjar/` 计数仍为 26 | ✅ 52 PASSED（4 条 E2E 需 `YUMOAI_E2E_MODEL` 跳过）/ jarjar 26 |

三条与直觉相反的实测结论，以后改这块别再踩：

1. **不能用原版界面事件层**。`ApricityScreen` 不重写 `charTyped`/`mouseClicked`，页面元素也不在 `Screen` 控件树里。
2. **不能靠合成真实鼠标事件**。AUI 的 `Operation.onMouseDown` 用 `getMousePositionDirectly()` 读真实 OS 光标，没有坐标入参；`onCharTyped` 只认 `Document` 里的焦点元素。所以坐标必须走 `Document#hitTest` 自派 `mousedown`/`mouseup`，且两者之间不能插 tick（`getPressedElement()` 会被清掉）。
3. **灌文本前必须把光标顶到末尾**。AUI 1.3.2 的 `setValue("")` 不重置 `cursor`，`AbstractText.insertText` 内部 `value.substring(0, cursor)` 会越界崩客户端 → 先 `setSelectionRange(Integer.MAX_VALUE, Integer.MAX_VALUE, "none")`。

另：输入框与发送按钮的实际元素 id 是 **`#ya-input` / `#ya-send`**（`#wb-*` 是小游戏 mod 的契约，不是这里的）。

## 引擎与模型路径可配置门禁（Item #73，P1–P6）

背景：引擎根目录以前写死在 `YumoAiRuntime`，`HardwareProbe` 又自己拼了一遍，`engineHome()` 和
`bin/llama-server.exe` 各写一份；模型只能放在 `models/` 里按文件名挑，整合包换盘 / 多实例共用引擎都没法弄。
现在路径解析只剩**一个入口** `core/EnginePaths.java`，`YumoAiRuntime`、`HardwareProbe`、`YumoAiCommands`、
`NodeSelector` 全调它，谁都不许再自己拼路径。

> 本节 P1–P6 编号自成一节，和上面「开发性能模组档（P1–P5）」同名不同事，引用时按节内编号。

解析规则：

| 项 | 规则 |
|---|---|
| `home()` | `YUMOAI_AI_HOME`（**最高优先级**，验收脚本用）> `[engine] dir` > `yumoai-ai`；相对值相对 `gameDir`，绝对路径原样，`..` 可以 |
| `engineExe()` | `home()/bin/llama-server.exe` |
| 模型 | 绝对路径直接用；带 `/` 或 `\` 的相对路径相对 `home()`；纯文件名去 `home()/models/`（大小写不敏感兜底到磁盘真实写法）；`modelFile` 留空 → `models/` 里按名字排序第一个 `.gguf` |
| 缺文件 | `EnginePaths.inspect()` 只回报 `Missing`（`HOME_DIR` / `ENGINE_EXE` / `MODELS_DIR` / `MODEL_FILE`），不抛异常；调用方拿 `Layout#ok()` 判 |

缺文件时的表现（P4 要看的就这两处，纯逻辑部分已由 P2 覆盖）：

- HUD 状态：`未找到引擎` / `未找到模型`，**不卡在「启动中」**（`YumoAiRuntime.stateText()` 优先回 `missingText()`，`YumoAiUi.hudHint()` 直接显示，不再加「引擎：」前缀叠词）。
- 聊天面板：一条中文提示，说清「放哪（`<游戏目录>/yumoai-ai/` 或改 `[engine] dir`）、整合包里要写相对路径」；同一原因只提示一次，不覆盖玩家正在打的字，不刷日志、不无限重启引擎。

| # | 命令 / 做法 | 期望 | 结果 |
|---|---|---|---|
| P1 | `./gradlew build --console=plain` | `BUILD SUCCESSFUL` | ✅ `BUILD SUCCESSFUL in 10s`；`build/libs/yumoai-1.0.2.jar` **54,768,583 B** / sha256 `f63a2654fd405b8cf27ee859bb0201e8cdb1892e56b17e094bdda6eac53e5ca1` |
| P2 | `./gradlew test --rerun-tasks` | 全绿；路径解析六类（相对 / 绝对 / `..` / 纯文件名 / 留空 / 目录不存在）各至少一条 | ✅ 整套 **68 tests / 0 failed / 4 skipped**（4 条 E2E 要 `YUMOAI_E2E_MODEL`）；其中 `EnginePathsTest` **12 条全 PASSED**：`relativeDirResolvesAgainstGameDir` / `absoluteDirIsUsedAsIs` / `dotDotCanEscapeGameDir` / `envHomeWinsOverConfigAndDefault` / `plainFileNameLooksInsideModelsAndIgnoresCase` / `relativeModelPathResolvesAgainstEngineHome` / `absoluteModelPathIsUsedAsIs` / `blankModelFileTakesFirstSortedGguf` / `missingModelReturnsNull` / `missingHomeIsReportedNotThrown` / `missingExeIsReported` / `completeLayoutIsOkAndMatchesRuntimePieces` |
| P3 | `./gradlew runData --console=plain` | `BUILD SUCCESSFUL` | ✅ `BUILD SUCCESSFUL in 21s` |
| P4 | 真机：`[engine] dir` 指到目录联接（或别的盘）→ 能起引擎、能正常对话；再指到不存在的目录 → 出中文提示、客户端不崩 | 两条都符合 | ⏳ **待窗口**（协调者要求：本机空闲内存只有 1.3 GB，跑不了客户端，本 worker 未抢 mcgate visual 槽，实机部分统一由协调者补跑） |
| P5 | G7–G12 不回退 | 有窗口才跑；没窗口先跑纯逻辑部分 | ⏳ **部分**：自动项 G1–G6、G13 本轮全绿（见上）；G7–G12 是人工项，待窗口 |
| P6 | `unzip -l build/libs/yumoai-1.0.2.jar \| grep -c "META-INF/jarjar/"` | 仍为 **26** | ✅ 26（与改动前基线一致） |

P4 / G7–G12 补跑步骤（协调者拿到窗口后照做）：

```bash
# 目录联接当引擎目录（Windows，管理员或开发者模式）
mklink /J run\yumoai-ai-linked D:\yumoai-ai-shared
# run/config/yumoai-common.toml 里 [engine] dir = "yumoai-ai-linked"（或绝对路径）
./gradlew runClient --console=plain
# 反例：把 dir 改成 "no-such-dir"，看 HUD 是否「未找到引擎」、面板是否一条中文提示、日志是否只打一次、客户端是否还活着
```

复跑本节 P1–P3、P6：

```bash
rm -rf src/generated/resources/.cache
./gradlew build --console=plain
./gradlew test --rerun-tasks
./gradlew runData --console=plain
unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/"
```
## 空闲自动停门禁（Item #72）

背景：llama-server 以前只在退出游戏时收（G10），开着不玩也一直占约 1.7GB 内存。
现在超过「无请求窗口」（`[engine] idleMinutes`，默认 10 分钟）自动关掉，下次用（按 V、发消息、`/yumoai` 指令）再自动拉起。

| # | 怎么验 | 期望 | 结果 |
|---|---|---|---|
| E1 | `./gradlew build --console=plain` | `BUILD SUCCESSFUL` | ✅ 2026-12-05，8 actionable tasks，全量单测绿 |
| E2 | `./gradlew test --tests "com.yumo233.yumoai.core.EngineIdleTrackerTest"` | 单测全绿，纯逻辑不碰 MC | ✅ 6 用例 PASSED（边界含等号 / 0 关闭 / 未武装不停 / 在途不停 / 不下溢 / markActivity 刷新） |
| E3 | 真机：`runClient` 进世界 → 引擎就绪 → 等空闲超时 → 再发消息 | llama-server.exe 自己退、HUD 变「引擎：空闲已停」；发消息后自动重启并回复 | ✅ 引擎 10:55:25 就绪（pid 35316）→ 10:57:07 自动停（请求结束后 60 秒）→ tasklist 无进程 → 11:00:24 按 V 重启（8 秒就绪）→ 发 `hello` 得回复。证据 `docs/evidence-idle/` |
| E4 | G7–G12（含退出游戏后无残留 llama-server.exe） | 不回退 | ✅ G7（HUD 就绪 + 回复）/ G8（面板输入、Enter、Esc）/ G9（新会话面板写「还没有聊过」）/ G10（退出游戏 11:33:38 `Stopping!` → 11:33:38.729「引擎已关闭」，tasklist 无 llama-server.exe、25616 不再监听）/ G11（hud off / pos top-right 8 8 / on 即时生效并落盘）/ G12（设置页与模组 Config 按钮同一页，状态行显示「空闲已停」）。证据 `docs/evidence-idle/` |
| E5 | `unzip -l build/libs/yumoai-1.0.2.jar \| grep -c "META-INF/jarjar/"` | 仍为 26 | ✅ 26（jar 54,763,316 B） |

## 已知边界（v1 故意不做）

- 历史不落盘，重开游戏就清空（G9 就是这么设计的）
- 同一时刻只跑一轮对话，新的一轮会把旧的顶掉
- 只支持 llama-server 的 Anthropic 兼容端点（`POST /v1/messages`），不支持别的后端
- `ContextProvider` 的返回内容会拼到系统提示词后面，但 v1 里默认面板不留注入入口，留给玩法模组自己接线

## CI E2E（llama-server）

`.github/workflows/build.yml` 里有一个独立的 `e2e` job：在 GitHub runner 上真起一台 llama-server，
把 `ManualNodeE2ETest` 的 N8–N11 四条真跑一遍。**CI 上这 4 条不再算「默认跳过」**，只有不带
`YUMOAI_E2E_MODEL` 的本地跑法（以及 build job 的 Unit tests 步骤）才会照常 skipped。

- 触发：只在 `push` 到 `main`、或手动 `workflow_dispatch` 时跑；PR 不跑。
- 环境：`ubuntu-24.04`（固定版本，避开 GLIBC 漂移）+ llama.cpp `b12972`
  （与本地引擎同一 build，`llama-b12972-bin-ubuntu-x64.tar.gz`）+ Qwen2.5-0.5B-Instruct
  `q4_k_m` GGUF（约 491 MB，Qwen 官方仓库，Apache-2.0）。
- llama-server 启动参数：
  `-m models/qwen2.5-0.5b-instruct-q4_k_m.gguf --alias qwen3.5-4b --host 127.0.0.1 --port 11437 --api-key testkey --jinja -c 2048 -t 4 -ngl 0`
  （`--alias` 决定响应里的 `model` 字段；`/health` 是 public endpoint，不带 key 也能 200）。
- 跑测试：

```bash
YUMOAI_E2E_MODEL="$GITHUB_WORKSPACE/models/qwen2.5-0.5b-instruct-q4_k_m.gguf" \
  ./gradlew test --no-build-cache --console=plain --tests '*ManualNodeE2ETest'
```

- 断言：解析 `build/test-results/test/TEST-com.yumo233.yumoai.client.ManualNodeE2ETest.xml`，
  必须 `tests="4" skipped="0" failures="0" errors="0"`，否则 job 红（防「静默 skipped 但绿」）。
- 检查命令与期望：

```bash
gh run list --workflow build.yml --limit 5                 # 能看到 run
gh run view <run-id> --json conclusion --junit             # conclusion=success，junit 里有 ManualNodeE2ETest
gh run view <run-id> --log | grep "ManualNodeE2ETest: tests="   # tests=4 skipped=0 failures=0 errors=0
```

- 手动触发（分支上的 `workflow_dispatch` 也会跑，`if` 里只认事件类型）：

```bash
gh workflow run build.yml --ref <branch>
gh run watch <run-id> --exit-status
```

- 收尾：无论成功失败都 kill llama-server，并上传 `llama-server-log` artifact（`llama-server.log`）。
- 本地跑法不变（一行命令，不依赖 CI）：11437 上有 llama-server 时，
  `YUMOAI_E2E_MODEL=<模型路径> ./gradlew test --tests '*ManualNodeE2ETest'`。


## 通用能力三件套门禁（G-AICORE-1 ~ G-AICORE-8）

覆盖 1.1.0 新增的「工具调用 / 拍照 / 计划协议」：这三样是 AI 核心模组的自带能力，
玩法模组只通过 `YumoAi` 的静态方法使用。计划卡片等界面不在本批范围内。

| # | 命令 / 怎么验 | 期望 | 结果（2026-12-06） |
|---|---|---|---|
| G-AICORE-1 | `./gradlew build --console=plain` + `./gradlew test --rerun-tasks --console=plain` | 两次都 `BUILD SUCCESSFUL`；`build/test-results/test/*.xml` 聚合 `failures=0 errors=0` | ✅ 两次均 `BUILD SUCCESSFUL`；聚合 `classes=14 tests=109 failures=0 errors=0 skipped=4` |
| G-AICORE-2 | 既有单测一条不改全绿；条数不少于开工基线 | 聚合 `tests` ≥ 101（开工基线） | ✅ **109 ≥ 101**；既有 12 个测试类全部通过，新增 `ToolAbilitiesTest`（6 条）与 `PhotoRequestTest`（2 条） |
| G-AICORE-3 | 单测 `ToolAbilitiesTest.tool_registry_roundtrip` | 注册成功；同名再注册抛 `IllegalArgumentException`；注销不存在的名字静默返回；`clearTools()` 清空 | ✅ PASSED（另含 `reservedPlanNameIsRejected`：注册 `submit_plan` 被拒） |
| G-AICORE-4 | 单测 `ToolAbilitiesTest.tool_request_absent_when_no_tools` | 没注册工具时 `buildRequest(...)` 序列化结果不含 `"tools"`；注册后含工具名 | ✅ PASSED（纯字符串断言，不联网） |
| G-AICORE-5 | 单测 `ToolAbilitiesTest.tool_reply_first_wins_and_timeout` | `ok` 后再 `fail` 结果不变；超时返回「工具超时，没在规定时间内回话」；工具抛异常返回「工具执行出错：类名」 | ✅ PASSED（超时用 80ms 注入值，未真等 15 秒；正式路径 `TOOL_TIMEOUT_MS=15000`） |
| G-AICORE-6 | 单测 `PhotoRequestTest.photo_request_builds_image_block` + `photo_request_rejected_without_mmproj` | 请求体含 `image` 块、`media_type=image/png`、base64 与输入字节一致；没配 mmproj 时直接 `onError` 且不构造请求 | ✅ 两条均 PASSED |
| G-AICORE-7 | 单测 `ToolAbilitiesTest.plan_parse_roundtrip` + `submit_plan_only_when_listener_set` | `AiPlan.toJson()` → `parse()` 相等；坏 JSON 抛中文 `IllegalArgumentException`；`submit_plan` 只在设了 `PlanListener` 后出现 | ✅ 两条均 PASSED |
| G-AICORE-8 | `grep -rn "apricity\|com.anthropic" src/main/java/com/yumo233/yumoai/tool src/main/java/com/yumo233/yumoai/plan src/main/java/com/yumo233/yumoai/YumoAi.java` | 无命中 | ✅ 无命中（public API 未泄漏 AUI / anthropic-java 类型） |


## 界面缩放（item 117 / 方案 B：AUI mode=gui + 原版控件尺寸 + 只补 5 档以上）

> 编号沿用工单 item 117 的 G13–G21。**注意 G13 与上文自动项 G13（runData）同号**，
> 引用本表时写全 `117-G13`。报告：`docs/reports/item117-aui-gui-scale.md`。

| # | 命令 / 操作 | 期望 | 结果 |
|---|---|---|---|
| 117-G13 | `./gradlew build --console=plain` | 含 `BUILD SUCCESSFUL` | ✅ `BUILD SUCCESSFUL` |
| 117-G14 | `./gradlew test --rerun-tasks --console=plain` | failures=0 / errors=0，总数 ≥ main 基线 | ✅ 07:39–07:58 复跑（含 HUD 320 / 底边 26、页面 sha1 同步、版本号一致性测试）`tests=139 failures=0 errors=0 skipped=4`；main 基线 101 + 本支 `AuiGuiScaleTest` 6 条 + `AuiPageCssTest` 7 条 |
| 117-G15 | `grep -n "aui-viewport" src/main/resources/yumoai-ai/pages/*.html` + 全仓 `grep -rn "mode=browser"` | 三个页面都是 `mode=gui`，全仓无 `mode=browser` | ✅ 三个页面均 `content="mode=gui; user-scalable=false; max-zoom=4"`；`mode=browser` 0 命中 |
| 117-G16 | `/yumoai uirects`：每档 `getViewportSize()` vs `getGuiScaledWidth/Height` | 四组窗口/档位一致（±1） | ✅ 6 组实测逐像素相等、`sizeOk=true`：1536×864@1→1536×864、1536×864@2→768×432、1536×864@3→512×288、854×480@2→427×240、1024×768@2→512×384、1280×548@2→640×274 |
| 117-G17 | 同上 6 组下聊天页 / 设置页 / HUD 的 rect | 全部 `x≥0,y≥0,x+w≤视口宽,y+h≤视口高`；输入区与发送按钮高 >0 且完整在面板内 | ✅ 6 组各 40 个 rect，`insideViewport` / `insidePanel` 无一 false；`#ya-plan` 六组都是非零 `340×96`（上一轮的 0×0 已修），`#ya-log` 55–81 高 |
| 117-G18 | `mcadb shot -o docs/debug_shots/ui-scale/<档>-<宽>x<高>-<页面>.png` | ≥10 张，覆盖 6 组窗口/档位 | ✅ 30 张，**全部 07:40–07:52 重拍**（6 组 × `hud/chat/config/plan/after`），`*-config.png` 与 `*-plan.png` 这次是真开着的界面。前提：脚本 `export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'`，否则 `/` 开头的命令被 Git Bash 转成 Windows 路径 |
| 117-G19 | `git diff --stat` | 只含 3 html + 2 css + version.txt + 探针/补偿接线 + GATES/报告 | ✅ 3 html + 2 css + `version.txt` + `YumoAiCommands`（`/yumoai uirects`）+ `YumoAiUi` / `YumoAiConfigScreen`（补偿接线）+ 新增 `AuiGuiScale` / `AuiViewportCompensation` / `YumoAiUiProbe` / `AuiGuiScaleTest` + 本表 + 报告 |
| 117-G20 | 客户端日志 `stage=READY_PAINT status=ready resourceFailures=0` + `[yumoai-ai] viewport` 每文档一行；**两种视口高度各测一遍** | 页面加载无资源失败；1/2/3 档 zoom 都是 1.0、physical=档位；vh≥400（1536×864@2 的 768×432）HUD 面板 ≈104 高、vh<400（512×288 / 427×240）HUD ≤100 且日志区 24 | ✅ 6 组全部 `stage=READY_PAINT` ×3、`resourceFailures=0`、`[yumoai-ai] viewport … zoom=1.00 physical=<档位>`；视口高 864/432 → HUD 104 css px，384/288/274/240 → 52 css px |
| 117-G21 | `./gradlew test --tests '*AuiGuiScaleTest'` | 6 条全绿：5 档内 zoom=1、6/9/15/20 → 1.2/1.8/3/4、>20 夹 4、单调不减、1 CSS px=1 GUI px、4K 屏公式 | ✅ 6 条全 PASSED |
| 117-G22 | `./gradlew test --tests '*AuiPageCssTest'` | 8 条全绿：三页 `mode=gui`；`@media (max-height: 400px)` 日志区 24 / `max-height: 100px` / `overflow-y: hidden` / 覆盖写在 76px 之后；矮视口 HUD 总高 52 ≤ 100；样式表无硬编码 px 字号；计划卡片 `#ya-plan` ≤96 且字号走 token；HUD 宽 320 且底边 CSS/Java 同为 26；两处 `version.txt` 同号 | ✅ 8 条全 PASSED（本轮 + `panelSurfacesAreOpaqueAndStatusStaysBelowPlan` = 第 8 条） |
| 117-G23 | HUD 面板底边给快捷栏让位 + HUD 缩到 320（真机 `#ya-hud-panel` 读数） | 每组 HUD 宽 320；`bottom ≤ guiHeight-24` 且不与快捷栏带 `y∈[guiHeight-22, guiHeight]` 相交；样式表 `--ya-hud-w: 320px` / `--ya-hud-bottom: 26px`，Java `YumoAiUi.positionHud` 对下边锚点兜到 `HUD_BOTTOM_CLEARANCE_PX = 26`（inline style 优先于样式表，下限必须在代码里兜） | ✅ 静态 1 条（`AuiPageCssTest.hudWidthAndHotbarClearance`）+ 真机 6 组：宽 320、`bottom = guiHeight-26`（262/406/214/838/358/248 六组精确吻合），与快捷栏带恒有 4 px 空隙；面板高 104（vh 864/432）/ 52（vh 384/288/274/240） |
| 117-G24 | 面板底必须完全不透明 + 日志必须裁剪 + 状态行必须排在卡片之后（`AuiPageCssTest.panelSurfacesAreOpaqueAndStatusStaysBelowPlan`） | ① `.ya-panel` / `.ya-hud-panel` / `.ya-config-panel` 的 `background` 解开 `var()` 后为完全不透明的 `#rgb` / `#rrggbb` / `rgb()` / alpha=1 的 `rgba()`（4/8 位 hex、`transparent`、认不出的颜色一律判红）；② `#ya-log` 有 `overflow-x: hidden` + `overflow-y: auto` + `flex: 1 1 auto` + `min-height: 0`；③ `#ya-plan` / `#ya-status` 为 `flex: 0 0 auto` 且不 `position: absolute|fixed`，`chat-screen.html` 里状态行排在卡片之后 | ✅ 1 条 PASSED；变异自检：把 `.ya-panel` 改回 `rgba(0,0,0,0.55)` → 红，改回 → 绿；把 `.ya-config-panel` 改回 `rgba(0,0,0,0.62)` → 红，改回 → 绿 |
| 117-G25 | 运行时布局不重叠：每次 `uirects` 的聊天页多打一行 `[yumoai-ai] uistack doc=… planShown=… log=[a..b] plan=[c..d] status=[e..f] input=[g..h] noOverlap=… insidePanel=…`（`YumoAiUiProbe.emitChatStack`，只读已有 rect 做加减，不碰 DOM） | `noOverlap` = 日志底 ≤ 卡片顶 ≤ 卡片底 ≤ 状态行顶 ≤ 状态行底 ≤ 输入行顶；`insidePanel` = 四块都在 `.ya-panel` 内。它钉「布局半」（117-G24 钉「面板底不透」那半，两条合起来才堵住状态行叠字） | ✅ 真机 6 组（2026-12-07 09:31–09:43）全部 `planShown=true noOverlap=true insidePanel=true`；四块区间 s3 45..126/126..222/226..241/241..267、s2-1536 117..198/198..294/298..313/313..339、s2-854 34..89/89..185/189..204/204..230、s1 333..414/414..510/514..529/529..555、s2-1024 93..174/174..270/274..289/289..315、s2-1280 38..119/119..215/219..234/234..260 |

尺寸契约（GUI px）：chat-screen 360×250（留白 8）、config 320×220（留白 8）、
chat-hud 宽 320（留白 4、底边 26 让开快捷栏，日志区 76）、字号统一 9 / 行高 11。旧值：720×520 / 660×540 / 字号 13–20。
矮视口（CSS 视口高 ≤400，如 512×288、427×240）：HUD 日志区 24（2 行）、面板总高硬上限 100、不出滚动条（`@media (max-height: 400px)`）。

**原版聊天 HUD 是跨界面的邻居，半透明面板会被它透上来**（2026-12-07 复核缺陷）：
MC 的 `ChatHud` 在任意 `Screen` 打开时照样画在左下角 —— 底边 = GUI 视口高 − 40、每行 9 px（`Font.lineHeight`，不是我们 `--ya-line` 的 11）、往上堆，且随消息条数往上长。
我们三个面板都在左下角/下半屏，面板底半透明（原先 `.ya-panel` 0.55、`.ya-hud-panel` 0.45、`.ya-config-panel` 0.62）时，
面板里的字底下就压着原版聊天那几行，实测 3 档 512×288 的状态行与聊天带差 8 个物理行 = 肉眼一条基线的叠字。
**规律**：面板底必须完全不透明（117-G24）；靠按视口算位置补不掉（聊天带随消息条数变长）。
面板外仍会看到原版聊天那几行 —— 那是设计层面遗留（要彻底干净只能藏原版聊天或挪面板），未在 item 117 内处理。


```bash
./gradlew build --console=plain
./gradlew test --rerun-tasks --console=plain
grep -n "aui-viewport" src/main/resources/yumoai-ai/pages/*.html
git grep -n "mode=browser" -- ':!build' || echo "0 命中"
./gradlew test --tests '*AuiGuiScaleTest' --console=plain
./gradlew test --tests '*AuiPageCssTest' --console=plain
python - <<'PY'
import glob, xml.etree.ElementTree as ET
n = f = e = s = 0
for p in glob.glob('build/test-results/test/*.xml'):
    r = ET.parse(p).getroot()
    n += int(r.get('tests', 0)); f += int(r.get('failures', 0))
    e += int(r.get('errors', 0)); s += int(r.get('skipped', 0))
print(f"tests={n} failures={f} errors={e} skipped={s}")
PY
grep -rn "apricity\|com.anthropic" \
  src/main/java/com/yumo233/yumoai/tool \
  src/main/java/com/yumo233/yumoai/plan \
  src/main/java/com/yumo233/yumoai/YumoAi.java || echo "no matches"
```

真机部分（117-G16/G17/G18/G20）的跑法：先
`mcgate.cmd acquire --holder "aui-scale-ya" --kind visual --hold 30 --run-dir <工作区>/run`，
再 `mcadb.cmd launch --project <工作区> --no-gate --gate-holder aui-scale-ya`，
然后对 6 组窗口/档位逐个跑 `docs/debug_shots/ui-scale/run-matrix.sh <宽> <高> <档>`
（整批用 `run-all.sh`，蹲槽用 `arm-and-run.sh`；读日志用 `analyze.py`），
收工 `mcadb.cmd stop --keep-gate` + `mcgate.cmd release --holder "aui-scale-ya" --kind visual`。

**取证脚本两个必踩的坑**（2026-12-07 07:39 那轮修掉，之前六组白拍）：
① Git Bash 的 MSYS 路径转换会把 `/` 开头的参数改写成 Windows 路径
（`mcadb command "/yumoai config"` 实际发出去是 `C:/Program Files/Git/yumoai config`，客户端回
`unknown_command`），脚本必须 `export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'`；
② 页面是被 `YumoAiRuntime.extractPages()` 复制到 `run/apricity/yumoai/ai/` 再读的，
只改了 CSS 而 `src/main/resources/yumoai-ai/pages/version.txt` 没跟着加号，真机读的还是旧副本
（实测 HUD 宽度停在 380）—— 现在改成逐文件 sha1 比对，并且两处 `version.txt` 必须同号（`AuiPageCssTest` 钉死）。
③ 内存红线要按「一台客户端自己就吃 1.2–2 GB」来定：`run-all.sh` 原本写 1.2 GB，且是在上一组客户端
还活着时测的，结果 2026-12-07 09:29 那遍六组全被判「内存不足收手」（跑完 0 组）；改成 0.8 GB 后六组连跑通过。
另外那遍的 `trap cleanup` 已经把槽 release 掉了，重启前必须重新 `mcgate acquire`。

**窗口尺寸必须写 `run/config/fml.toml` 的 `earlyWindowWidth/earlyWindowHeight`**：
NeoForge 开发运行时先起早期进度窗（默认 854×480），`DisplayWindow.positionWindow`
会把它的尺寸写回 MC 的 `Window`（`Minecraft.java:459` 按 options 造 displaydata 之后被覆盖），
只改 `run/options.txt` 的 `overrideWidth/Height` 不会生效、档位也会被 480 高的自动上限压成 2。

## 视觉投影（拍照看图）门禁（G-AICORE-20 ~ G-AICORE-24）

覆盖 1.1.1 的「本地 GGUF 配上 mmproj 后拍照真能看图」：mmproj 从主权重同仓库下载，
运行时用 `--mmproj` + `--image-min-tokens 1024` 起引擎，客户端 `sendPhoto` 走完整链路。

| # | 命令 / 怎么验 | 期望 | 结果（2026-12-06） |
|---|---|---|---|
| G-AICORE-20 | `./gradlew build --console=plain` + `./gradlew test --rerun-tasks --console=plain` | 两次都 `BUILD SUCCESSFUL`；`build/test-results/test/*.xml` 聚合 `failures=0 errors=0` | 通过：build 7s、test 13s 均 BUILD SUCCESSFUL；14 个结果文件聚合 `tests=109 failures=0 errors=0 skipped=4` |
| G-AICORE-21 | 游戏内引擎起来后 `curl -s http://127.0.0.1:<端口>/props -H "Authorization: Bearer <key>"` | `modalities.vision` 为 `true`，贴原始片段 | 通过：`{"vision": true, "video": true, "audio": false}`；启动命令含 `--mmproj D:\app\yumoai\models\mmproj-F16.gguf --image-min-tokens 1024`（证据 `docs/debug_shots/props-with-mmproj.json`、`engine-with-mmproj.log`） |
| G-AICORE-22 | 游戏里拍照 → 问「图里有什么」 | 截图文件 + 模型回答原文，内容与画面一致 | 通过：截图 `docs/debug_shots/vision-arena-final2.png`（红 40.8% / 黄 19.2% / 蓝 4.9% / 白 20.6%）+ mod 截图 `vision-photo-final.png`；回答「…有红色、黄色和蓝色的方块…」，原文见 `vision-answer4.txt` |
| G-AICORE-23 | 把 `[engine] mmproj` 清空后重启引擎再拍照 | 回「当前模型看不了图（没有视觉投影文件），先在设置里配上再拍」，客户端不崩、不卡死 | 通过：清空后 `/props` `{"vision": false, "video": false, "audio": false}`，启动命令无 `--mmproj`；拍照日志 `[yumoai-photo] ERROR 当前模型看不了图（没有视觉投影文件），先在设置里配上再拍`，随后 `/api/health` 仍 `world:true`（证据 `vision-no-mmproj.log`、`props-no-mmproj.json`） |
| G-AICORE-24 | `git diff --stat` | 只含 `config/`、`core/YumoAiRuntime.java`、`docs/`、`GATES.md`、`gradle.properties` 版本号 | 通过：7 个文件 `GATES.md`、`docs/debug_md/yumoai_debug.md`、`docs/for-addon-mods.md`、`docs/reports/vision-mmproj.md`、`gradle.properties`、`config/YumoAiConfig.java`、`core/YumoAiRuntime.java`，无其它路径 |

复跑：

```bash
./gradlew build --console=plain
./gradlew test --rerun-tasks --console=plain
# 引擎起来后（端口看 logs/llama-server.log 的 listening on）
curl -s http://127.0.0.1:11434/props -H "Authorization: Bearer <api-key>" | python -c "import sys,json;print(json.load(sys.stdin)['modalities'])"
git diff --stat
```

---

## AI 参谋底层三件套门禁（G-AICORE-25 ~ G-AICORE-28，2026-12-07）

覆盖 1.1.2：世界状态上下文注入（每轮刷新、不进历史）、工具过程可见（observer）、
计划确认卡片（展示 + 确认/取消回调）。三件都是纯新增钩子，不注册时行为与 1.1.1 逐位一致。

| # | 命令 / 怎么验 | 期望 | 结果（2026-12-07） |
|---|---|---|---|
| G-AICORE-25 | `./gradlew test --console=plain --tests '*ContextInjectionTest'` | 4 条全绿：provider 文本进 system 字段、历史不增长、provider 抛异常照发且无该段、换值下一轮跟着变 | 通过：`ContextInjectionTest` 4/4 绿（含抛异常时请求照发） |
| G-AICORE-26 | `./gradlew test --console=plain --tests '*ToolObserverTest'` | 全绿：一次执行收到 start→result 两次回调、参数对、brief ≤ 60 字一行；不挂 observer 不炸 | 通过：`ToolObserverTest` 3/3 绿 |
| G-AICORE-27 | `./gradlew test --console=plain --tests '*PlanCardTest'` | 全绿：页面有卡片骨架与两个按钮、steps 最多 6 行且标题粗体、有 risk 才显示、确认调一次 handler、取消不调 handler、新计划替换旧卡、没处理方不丢卡 | 通过：`PlanCardTest` 10/10 绿（含空确认/取消空操作） |
| G-AICORE-28 | `./gradlew build --console=plain` + `./gradlew publishToMavenLocal --console=plain` + 查 `~/.m2` + `gh pr create -R YuMo-233/yumoai --base docs-tidy` 后盯 GitHub Actions | `gradle.properties` 为 1.1.2；`~/.m2/repository/com/yumo233/yumoai/1.1.2/` 下有 jar 与 pom；PR CI（build + test）全绿 | 通过：`mod_version=1.1.2`；`~/.m2/repository/com/yumo233/yumoai/1.1.2/` 下 `yumoai-1.1.2.jar`、`.pom`、`.module` 齐全；PR #9 的 Build 工作流 `completed success`（build job 59s，含 Unit tests / Datagen / Build jar），e2e job 按设计只在 main 推送或手动触发，PR 上为 skipped |

复跑：

```bash
./gradlew test --console=plain
./gradlew build --console=plain
./gradlew publishToMavenLocal --console=plain
ls ~/.m2/repository/com/yumo233/yumoai/1.1.2/
grep -n "mod_version" gradle.properties
```

---

## 文档归位门禁（G14 ~ G27，2026-12-06）

三仓（世界盒子、yumoai、mc-ai-scaffold）的报告统一搬进 `docs/reports/`、统一命名；本组门禁三仓各跑一遍，只按仓库前缀换编号。实测机位：win32 / Git Bash，三仓检出分别是 `C:/Users/Administrator/orca/workspaces/小游戏mod/porcupinefish`、`D:/app/yumoai-docs-tidy`、`D:/app/mc-ai-scaffold-docs-tidy`（后两个是 `git worktree add -b docs-tidy` 的临时检出，主检出没动）。

> 注：G20 ~ G24 的「实测」记的是世界盒子侧 —— 构建、调试提醒 hook、项目 CLAUDE.md、硬链接都只落在世界盒子，本仓不重复跑；其余条目三仓同步。

- [x] G14: 三仓都在 docs-tidy 分支、工作树干净、有提交
  CHECK: `for r in <三仓路径>; do git -C "$r" branch --show-current; git -C "$r" status --porcelain; git -C "$r" log -1 --oneline; done`
  EXPECT: 三行分支全是 `docs-tidy`；`status --porcelain` 全空；每仓最后一条提交就是本次文档归位
  CWD: .
  实测（2026-12-06）：worldbox → `docs-tidy` / 空 / `64418fc 接调试提醒`；yumoai → `docs-tidy` / 空 / `aa19172 文档归位`；scaffold → `docs-tidy` / 空 / `a7b2d57 文档归位`。

- [x] G15: 三仓根目录只剩允许的 md
  CHECK: `for r in <三仓路径>; do git -C "$r" ls-tree --name-only HEAD | grep -E '^[^/]+\.md$'; done`
  EXPECT: worldbox `CONTEXT.md GATES.md README.md CLAUDE.md`；yumoai `CONTEXT.md GATES.md README.md`；scaffold `GATES.md README.md`；三仓都不能再有 `REPORT*`
  CWD: .
  实测（2026-12-06）：worldbox `CLAUDE.md CONTEXT.md GATES.md README.md`；yumoai `CONTEXT.md GATES.md README.md`；scaffold `GATES.md README.md`。

- [x] G16: 报告都在新路径上、命名不再带 REPORT/worldbox- 前缀
  CHECK: 按各仓映射表逐条 `test -f <新路径>`；再 `ls docs/reports | grep -E '^(REPORT|worldbox-)'`；再 `find docs/reports -name '*report*'`
  EXPECT: 映射表每条都 OK；前缀检查无输出；`find` 无文件命中
  CWD: .
  实测（2026-12-06）：映射表逐条 `OK` —— worldbox 34 条、yumoai 15 条、scaffold 12 条（含原地不动的 `item64-ortho-camera.md` / `vision-mmproj.md` 等）。前缀检查三仓均「(无 REPORT/worldbox- 前缀)」。`find docs/reports -name '*report*'` 只回显目录自身 `docs/reports`（目录名里带 reports），没有任何文件命中。

- [x] G17: 全仓没有断链引用
  CHECK: 扫 `.md` / `.java` 里形如 `specs/*.md`、`docs/reports/*.md`、`docs/adr/*.md` 的相对路径与 `X:/…` 绝对路径，逐个 `test -e`
  EXPECT: 断链数不比改动前多；改动引入的 0 条
  CWD: .
  实测（2026-12-06）：worldbox `refs=75 broken=10`（master 基线 `refs=53 broken=10`，同样 10 条；多出的引用来自本单新增的 世界盒子那份 docs-tidy 报告 清单，指向的都是新路径、全部存在）；yumoai `refs=12 broken=2`（main 基线 `refs=5 broken=2`，同样 2 条）；scaffold `refs=8 broken=1`（唯一一条是 `GATES.md:533` 那条 yumoai 侧 item57 报告的绝对路径，yumoai 主检出还停在 main 旧布局，合入 docs-tidy 后即通）。既有 10 条 = 5 份从未入库的工单（`specs/` 下 `dev-perf-sentinel`、`specs/` 下 `worldbox-m3b-look`、`specs/` 下 `aiscaffold-client-v1`、`specs/` 下 `worldbox-nameplate-readability`、`specs/` 下 `worldbox-sim-api`，工单在 `C:/Users/Administrator/.orca/bots/bot/specs/`）+ 5 份只存在于其它分支的报告（`item64-sandbox-controls`、`item104-war-visuals`、`item110-residents-a1`、`item114-sandbox-controls-v2`、`item115-transition-fade`（都在 `docs/reports/` 下，只是主干没有））。yumoai 的 2 条同理：`specs/` 下 `yumoai-node-failover`、`yumoai-ci-e2e-llama` 两份，主干的 `specs/` 里本来就没有。

- [x] G18: ADR 编号不重号
  CHECK: `ls docs/adr | cut -c1-4 | sort | uniq -d`；再 `grep -rn "0008-population-capacity\|0011-war-ignition"` 三仓
  EXPECT: 前一条无输出；后一条 0 命中（GATES.md 里这条规则自身、以及 世界盒子那份 docs-tidy 报告 的改名清单会命中这两个串，那是记录不是旧引用，实测时用 `grep -vE 'GATES\.md:|docs/reports/docs-tidy\.md:'` 排掉）
  CWD: .
  实测（2026-12-06）：三仓重复项均空；排掉那两处记录后三仓 0 命中（两份 ADR 已顺延到 0019 / 0020，`docs/adr` 现为 0001–0020 连号）。

- [x] G19: 代码注释里的报告路径同步
  CHECK: `grep -rn "REPORT-" src`
  EXPECT: 三仓 0 命中
  CWD: .
  实测（2026-12-06）：三仓均 0 命中（worldbox 4 个 Java 注释、scaffold 1 个 Java 注释里的旧路径已改成 `docs/reports/…`）。

- [x] G20: 世界盒子仍能构建
  CHECK: `./gradlew build --console=plain`；`ls build/libs/*.jar`；`unzip -l build/libs/worldbox-1.0.0.jar | grep -c worldbox.mixins.json`
  EXPECT: `BUILD SUCCESSFUL`；jar 存在；计数 ≥1
  CWD: worldbox 检出根
  实测（2026-12-06）：`BUILD SUCCESSFUL in 55s`，7 tasks executed；`build/libs/worldbox-1.0.0.jar` 894925 字节；`worldbox.mixins.json` 计数 `1`。

- [x] G21: 调试提醒 hook 实测五条命令
  CHECK:
  ```bash
  SID=gt
  printf '{"session_id":"%s","tool_name":"Bash","tool_input":{"command":"mcadb devices"}}' "$SID" | bash .claude/hooks/debug-hint/remind.sh
  printf '{"session_id":"%s","tool_name":"Bash","tool_input":{"command":"mcgate.cmd status"}}' "$SID" | bash .claude/hooks/debug-hint/remind.sh
  printf '{"session_id":"%s","tool_name":"Bash","tool_input":{"command":"./gradlew build"}}' "$SID" | bash .claude/hooks/debug-hint/remind.sh
  printf '{"session_id":"%s"}' "$SID" | bash .claude/hooks/debug-hint/reset.sh
  printf '{"session_id":"%s","tool_name":"Bash","tool_input":{"command":"mcadb devices"}}' "$SID" | bash .claude/hooks/debug-hint/remind.sh
  ```
  EXPECT: 第 1 条输出含 `docs/debug_md/INDEX.md` 的完整提醒；第 2、3 条在 15 分钟内静默（无输出）；`reset.sh` 后第 5 条又是完整提醒
  CWD: worldbox 检出根
  实测（2026-12-06）：第 1 条 `{"hookSpecificOutput":{"hookEventName":"PreToolUse","additionalContext":"⚠ 这看起来是要操作 Minecraft 实例。动手前先读 \`docs/debug_md/INDEX.md\`（入口、受控边界、已知坑），再打开 \`common_debug.md\` / \`sandbox_debug.md\`；起客户端或 GameTest 前先取机器槽位（mcgate），完事释放。"}}`；第 2、3 条无输出；`reset.sh` 无输出；第 5 条与第 1 条逐字相同。

- [x] G22: hook 挂载与可执行位
  CHECK: `grep -c '"PreToolUse"\|"PostCompact"' .claude/settings.json`；`git ls-files -s .claude/hooks/debug-hint/remind.sh`
  EXPECT: 计数 `2`；索引模式 `100755`
  CWD: worldbox 检出根
  实测（2026-12-06）：计数 `2`；`100755 b80195c43313ad865090144819d5d2f47ddb0f35 0	.claude/hooks/debug-hint/remind.sh`（`reset.sh` 同为 100755）。

- [x] G23: 项目 CLAUDE.md 结构齐
  CHECK: `grep -c '^## ' CLAUDE.md`；`grep -c 'docs/debug_md/INDEX.md\|GATES.md\|docs/adr/\|docs/reports/\|docs/debug_shots/\|硬规则\|事实分级\|冲突' CLAUDE.md`；`wc -l < CLAUDE.md`
  EXPECT: 二级标题 ≥4；关键条目都在；行数 ≤110
  CWD: worldbox 检出根
  实测（2026-12-06）：二级标题 `4` 个（硬规则 / 知识入口 / 验证与调试入口 / 文档与记忆同步规则）；关键词命中 `docs/debug_md/INDEX.md=2 GATES.md=3 docs/adr/=3 docs/reports/=3 docs/debug_shots/=1 硬规则=1 事实分级=1 冲突=4`；`68` 行。

- [x] G24: 两仓 debug-map.md 是同一份（硬链接）
  CHECK: `stat -c '%i %n'` 分别作用于 yumoai 侧与 scaffold 侧的 debug-map.md；`diff -q` 比两边；`head -3` 看任一份
  EXPECT: inode 相同；diff 无输出；首 3 行带「硬链接」说明行与原标题
  CWD: .
  实测（2026-12-06）：`65302194596993898 D:/app/yumoai-docs-tidy/docs/reports/debug-map.md` 与 `65302194596993898 D:/app/mc-ai-scaffold-docs-tidy/docs/reports/debug-map.md`；`diff -q` 后打印 `SAME`；首行 `> 同一份报告，yumoai 与 mc-ai-scaffold 各存一份（硬链接）；改一边必须同步另一边，验收跑 diff 确认。`，第 3 行 `# 调试地图交付报告（yumoai / mc-ai-scaffold）`。注意：硬链接建在两个临时工作树之间，主检出的那份 debug-map.md（`D:/app/yumoai` 下）要等 `docs-tidy` 合入 `main` 后才出现，届时需在主检出里重建同一条硬链接（工单 §5 已写明）。

- [x] G25: README 只剩事实更正
  CHECK: `grep -n "光滑 3D 地形网格\|黑虚空\|开发中" README.md`；`grep -c '^- \[x\] M[456]' README.md`
  EXPECT: 前一条 0 命中；后一条 `3`
  CWD: .
  实测（2026-12-06）：worldbox 前一条 0 命中、后一条 `3`（M4 / M5 / M6 三行都已是 `[x]`）。远景句已改成体素地形 + 像素精灵、盘外改成回字形海；「神级干预（开发中）」去掉「（开发中）」。yumoai 只把 `yumoai-1.0.2.jar`、`com.yumo233:yumoai:1.0.2` 更正成 `1.1.1`（`gradle.properties` 的 `mod_version=1.1.1`），scaffold README 核对后无事实错误、未改。

- [x] G26: 改动只碰文档
  CHECK: `git diff --stat <主干>...docs-tidy`
  EXPECT: 只出现 `.md`、`.claude/`、`CLAUDE.md`，以及仅注释路径变化的 `src/**/*.java`；不动 `build.gradle`、CI workflow、`src` 代码逻辑
  CWD: 各仓
  实测（2026-12-06）：worldbox `48 files changed, 210 insertions(+), 60 deletions(-)`（搬移多数是改名零改动；4 个 Java 全是注释路径：`client/ui/TerritoryBeam.java`、`client/ui/TerritoryClaim.java`、`far/FarTerrainRasterizer.java`、`sim/AllianceBonuses.java`）；yumoai `18 files changed, 15 insertions(+), 13 deletions(-)`；scaffold `14 files changed, 16 insertions(+), 14 deletions(-)`（1 个 Java 注释 `builtin/DiscoveryFunctions.java`）。三仓都没有 `build.gradle`、`.github/` 变动。

- [x] G27: 三仓分支已推 origin
  CHECK: `git rev-parse docs-tidy origin/docs-tidy`
  EXPECT: 两个哈希相同
  CWD: 各仓
  实测（2026-12-06）：worldbox 两行 `64418fc4c1218fcbabcdd4c3ee6f9ca54e730521`；yumoai 两行 `aa191725d0309ce07b26c4bc7ca602c131d28084`；scaffold 两行 `a7b2d57e0b84ec7187a1954009b9f16d092cb4ab`。只推 `docs-tidy`，没合主干。记录时是本条门禁所在提交之前一次提交；门禁条文提交后哈希自然前进一条，命令重跑仍是两行相同。
