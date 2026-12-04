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

## 已知边界（v1 故意不做）

- 历史不落盘，重开游戏就清空（G9 就是这么设计的）
- 同一时刻只跑一轮对话，新的一轮会把旧的顶掉
- 只支持 llama-server 的 Anthropic 兼容端点（`POST /v1/messages`），不支持别的后端
- `ContextProvider` 的返回内容会拼到系统提示词后面，但 v1 里默认面板不留注入入口，留给玩法模组自己接线
