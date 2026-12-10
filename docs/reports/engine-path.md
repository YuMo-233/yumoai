# 引擎与模型路径可配置（Item #73）

> 仓库：`YuMo-233/yumoai` ／ worktree `C:\Users\Administrator\orca\workspaces\yumoai\engine-path`
> 分支：`YuMo-233/engine-path`（基于 `main` `5d37873`）
> 采样：2026-12-05，Windows 11 + Git Bash + JDK 21
> 环境：Minecraft 1.21.1 / NeoForge 21.1.268 / ModDevGradle 2.0.149

## 一句话

引擎目录不再是写死的 `<gameDir>/yumoai-ai/`：配置里加了 `[engine] dir`（可写绝对路径、可写
`..` 指到别处），所有路径解析收敛到**一个类** `core/EnginePaths.java`，缺文件时 HUD 直接说
「未找到引擎 / 未找到模型」+ 聊天面板给一句中文指路，不再卡在「启动中」。

## 怎么用

- 默认什么都不用做：`<游戏目录>/yumoai-ai/bin/llama-server.exe` + `<游戏目录>/yumoai-ai/models/*.gguf`。
- 想换个地方放引擎（整合包、别的盘、多个实例共用一份），在 `config/yumoai-common.toml` 写：
  ```toml
  [engine]
  dir = "yumoai-ai-linked"        # 相对游戏目录，目录联接或别的文件夹都行
  # dir = "D:/yumoai-shared"      # 也可以写绝对路径
  # dir = "../shared-ai"          # 也可以用 .. 指到游戏目录外面
  modelFile = "Qwen3.5-4B-Q4_K_M.gguf"   # 留空 = models/ 里按名字排序第一个 .gguf
  ```
- 模型也能写路径：`/yumoai model ../shared/x.gguf`（相对引擎目录，绝对路径也认）。
  不带分隔符还是老规矩：`models/` 里的文件名，大小写不敏感兜底。
- 环境变量 `YUMOAI_AI_HOME` 仍然**最高优先级**，开发 / 自动化验收照旧能用。

## 1. 这次加了什么

| 层 | 文件 | 干什么 |
|---|---|---|
| 路径解析 | `core/EnginePaths.java`（新，227 行） | 引擎根目录、引擎 exe、模型目录、模型文件、`inspect()` 一次探清缺什么。纯 Java，不引用任何 MC / NeoForge 类型，单测直接跑 |
| 配置 | `config/YumoAiConfig.java` | `[engine]` 节加 `dir = "yumoai-ai"`（注释说明相对 / 绝对 / `..` / 整合包要写相对）；`engineDir()` getter（未加载或空白 → 默认）与 `setEngineDir(String)`（用于配置页 / 指令写回） |
| 运行时 | `core/YumoAiRuntime.java` | `home()` / `modelsDir()` / `engineExe()` 全部委托 `EnginePaths`；新增 `layout()`（一次性快照）；`doStart()` 先 `inspect()` 预检，缺文件直接 `fail()` 不进 `ProcessBuilder`；`fail()` 加去重，同一条原因只 warn 一次；`stateText()` 在没就绪且有原因时返回 `missingText()`；`modelIdentity()` 对 `modelPath() == null` 用 `stamp="none"`，走 `ModelIdentity.UNKNOWN` 而不是 NPE |
| 硬件探测 | `core/HardwareProbe.java` | 删掉自己那套 `engineHome()`（原来还重复读了一遍 `YUMOAI_AI_HOME`），改成 `EnginePaths.resolveHome(safeGameDir(), YumoAiConfig.engineDir(), System.getenv(...))`；`probeByLlamaServer` 用 `EnginePaths.resolveExe()` |
| 指令 | `command/YumoAiCommands.java` | `/yumoai model` 改用 `EnginePaths.resolveModel(home, raw)`；没写扩展名先补 `.gguf` 再试一次；失败文案列出 `models/` 现有模型 + 提示可写相对路径；写回配置时：带分隔符 / 绝对路径存原样，纯文件名存磁盘上真实大小写 |
| 节点选点 | `client/NodeSelector.java` | `expectedModelId(modelFile, home, cacheFile)`：模型名怎么落到文件上交给 `EnginePaths`，自己只负责算标识 |
| 客户端 | `core/YumoAiClient.java` | `localStartable()` 先判 `modelPath() != null` 再判文件存在 |
| 界面 | `ui/YumoAiUi.java` | 自动起引擎失败不再只写日志：`noteStartupFailed()` 把中文提示送到聊天面板（同一原因只提示一次，不覆盖正在输入的内容）；`hudHint()` 在「引擎没就绪 + 没有可用节点」时优先显示 `missingText()`，不再叠出「引擎：未找到引擎」 |

协议参数（`port` / `host` / `api-key` / `--parallel` / 隐私 key）、Item #57 的注入桥
（`ScaffoldInputBridge` / `YumoAiInjection`）一个字没动；聊天交互、气泡样式没动。

## 2. 路径解析规则（都在 `EnginePaths.java`）

| 项 | 规则 | 行 |
|---|---|---|
| `ENV_HOME` | `YUMOAI_AI_HOME`，非空最高优先 | `EnginePaths.java:34` |
| `DEFAULT_DIR` | `yumoai-ai` | `EnginePaths.java:37` |
| `ENGINE_EXE` | `llama-server.exe`（固定，不单独配置） | `EnginePaths.java:40` |
| `Missing` | `NONE` / `HOME_DIR` / `ENGINE_EXE` / `MODELS_DIR` / `MODEL_FILE` | `EnginePaths.java:43` |
| `Layout` | `home, exe, modelsDir, model, missing, detail` + `ok()` | `EnginePaths.java:66` |
| `resolveHome` | env > 配置 > 默认；`anchor()` 相对值相对 `gameDir`、绝对路径原样、`InvalidPathException` 退回默认目录 | `EnginePaths.java:87`、`EnginePaths.java:207` |
| `resolveExe` | `home/bin/llama-server.exe` | `EnginePaths.java:98` |
| `resolveModelsDir` | `home/models` | `EnginePaths.java:103` |
| `resolveModel` | 留空 → `models/` 里排序第一个 `.gguf`（无则 `null`）；绝对 → 原样 normalize；带分隔符 → 相对 `home()`；纯文件名 → `models/` 下找，大小写不敏感兜底到磁盘真实写法；非法路径 → `null` | `EnginePaths.java:119` |
| `listModels` | `.gguf` 过滤 + 自然排序，目录不存在 / 读不了都返回空表，不抛 | `EnginePaths.java:153` |
| `inspect` | 按 HOME_DIR → ENGINE_EXE → MODELS_DIR → MODEL_FILE 顺序判断，返回 `Layout` | `EnginePaths.java:175` |

调用方只剩这几处：

- `YumoAiRuntime.home()` `YumoAiRuntime.java:87`、`modelsDir()` `:101`、`engineExe()` `:106`、`layout()` `:115`、`modelPath()` `:128`、`listModels()` `:179`、`stateText()` `:195`、`missingText()` `:210`、`doStart()` 预检 `:342`、`missingMessage()` `:517`
- `HardwareProbe.engineHome()` `HardwareProbe.java:239`（新私有，只负责拿游戏目录，解析全委托）、`:116`
- `YumoAiCommands.model()` / `hasSeparator()`
- `NodeSelector.expectedModelId()`

grep 自查过全仓库：`YUMOAI_AI_HOME` 只剩 `EnginePaths` 一处读、`llama-server.exe` 只剩 `EnginePaths.ENGINE_EXE` 一处拼，`resolve("bin").resolve("llama-server.exe")` 已无第二份。

## 3. 缺文件时的表现

| 场景 | HUD | 聊天面板 | 客户端 |
|---|---|---|---|
| 引擎目录不存在 | `未找到引擎` | 「没找到本地模型引擎，AI 功能已停用。请把引擎文件夹（里面有 bin/llama-server.exe 和它依赖的 dll）放到 `<游戏目录>/yumoai-ai`，或者在配置的 `[engine] dir` 里指到实际目录；当前解析到 `…`。整合包里要写相对路径。」 | 不崩，`localStartable()` 直接 false，`ensureStarted` 不进 `doStart` |
| 有引擎 exe、缺模型 | `未找到模型` | 「没找到模型文件，AI 功能已停用。…请把 .gguf 放到 `<home>/models`。…（列出 models 里现有的 .gguf）…整合包里要写相对路径。」 | 同上 |
| 有 exe、有 gguf，但引擎自己起失败（端口占用等） | `启动失败：…` | 同一条中文提示 | 进程失败被 `catch (IOException | InterruptedException)` 收住，`missing` 保持 NONE 不重试 |
| 正常起好 | `就绪（端口 25612）` | 不发提示 | — |

`fail()` 现在会比对 `lastError`，同一条原因不再 `LOGGER.warn`，重启引擎（`restart()` 里重置
`missing`）也不会被同一句旧错误刷屏。

## 4. 门禁结果

| # | 结果 |
|---|---|
| P1 | ✅ `./gradlew build --console=plain` `BUILD SUCCESSFUL in 10s`；jar **54,768,583 B** / sha256 `f63a2654fd405b8cf27ee859bb0201e8cdb1892e56b17e094bdda6eac53e5ca1` |
| P2 | ✅ `./gradlew test --rerun-tasks`：整套 **68 tests / 0 failed / 4 skipped**（4 条 E2E 要 `YUMOAI_E2E_MODEL`）；`EnginePathsTest` **12 条全 PASSED**（覆盖相对目录、绝对目录、`..` 跨出游戏目录、env 最高优先、纯文件名大小写兜底、相对模型路径、绝对模型路径、留空取第一个、模型缺失返回 null、目录不存在只报原因不抛、缺 exe、完整 Layout `ok()`） |
| P3 | ✅ `./gradlew runData --console=plain` `BUILD SUCCESSFUL in 21s` |
| P4 | ✅ 两个半段：本机目录联接起引擎（本机）；真发消息拿非空回复 + 缺引擎 / 缺模型各给一条对得上的中文原因（云端，见 `docs/reports/engine-path-cloud.md`，一条场景四段 `verdict=0`） |
| P5 | ⏳ **部分**：自动项 G1–G6、G13 全绿（`build` / `publishToMavenLocal` / jar 内 `neoforge.mods.toml` modId 正确 / G5 页面资源在 / jarjar 26 / `runData`）；人工项 G7–G12 待窗口 |
| P6 | ✅ `unzip -l build/libs/yumoai-1.0.2.jar \| grep -c "META-INF/jarjar/"` = **26**（改动前基线同为 26） |

`GATES.md` 里新增了一节「引擎与模型路径可配置门禁（Item #73，P1–P6）」，编号和
「开发性能模组档（P1–P5）」同名不同节，已在节内注明。顺手把 G7 那节里过时的
「默认目录 `gameDir/llama/`」改成了「引擎目录下的 `models/`，目录可用 `[engine] dir` 改」。

## 5. 没做 / 后来补上

- **P4 当时没跑**（本机空闲内存只有约 1.3 GB，跑不动客户端）。两件真机事已在 2026-12-10 全部补完，
  但走的是云端而非本机（主人定「本机连 JVM 都不许起」）：场景 `ci/visual/scenario/yumoai/engine-path.sh`，
  四段（E1a 相对路径+联接 / E1b 绝对路径+纯文件名 / E2 缺引擎 / E3 缺模型），一次 dispatch、
  `verdict=0`。缺件提示的 HUD 证据是「Esc 关面板后再拍一张」，结果与图在 `docs/reports/engine-path-cloud.md`。
- G7–G12 的人工项同理待窗口。

## 6. 并发

同一 worktree 体系里还有另一个 worker 在做 `[engine] idleMinutes`（Item #72），两边都会动
`config/YumoAiConfig.java`。这次只加了：

- 字段声明 `ENGINE_DIR` 紧跟 `ENGINE_MODEL_FILE` 之后（`YumoAiConfig.java:53`）
- `b.push("engine")` 块里 `modelFile` 之后追加 `define("dir", "yumoai-ai")`（`YumoAiConfig.java:95`–`:99`）
- getter / setter（`YumoAiConfig.java:197`、`:280`）

没重排别人的行，合并时按 hunk 取即可。`idleMinutes` 的 getter 若也插在 `engineDir()` 附近，
取任一顺序都不影响编译（两边都是独立字段）。

## 7. 复跑

```bash
rm -rf src/generated/resources/.cache
./gradlew build --console=plain
./gradlew test --rerun-tasks
./gradlew runData --console=plain
./gradlew publishToMavenLocal --console=plain
unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/"
```
