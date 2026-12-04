# 验收记录（GATES）

yumoai 核心模组 v1 的验收清单。自动项谁都跑得出来，人工项要在装了 ApricityUI 的客户端里进世界看。

- 版本：`1.0.2`
- 环境：Windows 10/11 + Git Bash + JDK 21（`gradle.properties` 里的 `org.gradle.java.home`）
- Minecraft 1.21.1 / NeoForge 21.1.268 / ModDevGradle
- 依赖：ApricityUI 1.3.2（必需，客户端）、anthropic-java 3.16.0（jarJar 内嵌）
- 开发环境默认带性能模组（Sodium + FerriteCore + C2ME），`-PnoPerfMods` 一键回纯净档，
  只影响 `run*` 任务，对 `build` 产物零影响。详见 [`REPORT-perfmods.md`](REPORT-perfmods.md)。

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
- 至少一个 `.gguf` 模型文件，放默认目录（`gameDir/llama/`，见 `YumoAiRuntime` 的模型查找逻辑），或者在 `/yumoai config` 里把 `engine.modelFile` 填成绝对路径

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

## 已知边界（v1 故意不做）

- 历史不落盘，重开游戏就清空（G9 就是这么设计的）
- 同一时刻只跑一轮对话，新的一轮会把旧的顶掉
- 只支持 llama-server 的 Anthropic 兼容端点（`POST /v1/messages`），不支持别的后端
- `ContextProvider` 的返回内容会拼到系统提示词后面，但 v1 里默认面板不留注入入口，留给玩法模组自己接线
