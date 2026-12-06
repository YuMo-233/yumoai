# 开发者性能模组档（REPORT-perfmods）

> 分支：`YuMo/perf-mods`（基于 `main` / `b7eff96`）
> 日期：2026-12-04
> 环境：Windows 11 + Git Bash + JDK 21（`C:/Program Files/Java/jdk-21.0.11`）+ Gradle 9.2.1
> Minecraft 1.21.1 / NeoForge 21.1.268 / ModDevGradle 2.0.149

## 一句话

`./gradlew runClient` 现在默认带 **Sodium + FerriteCore + C2ME** 启动，加 `-PnoPerfMods` 一键回到纯净环境；
发布 jar 在两档下**逐字节相同**（`sha256 556d9291…`，`META-INF/jarjar/` 仍是 26 条，jar 内性能模组 class 为 0）。

## 怎么用

```bash
./gradlew runClient                  # 客户端：Sodium + FerriteCore + C2ME
./gradlew runData                    # 数据生成：FerriteCore + C2ME（无 Sodium）
./gradlew runGameTestServer          # 游戏测试服：FerriteCore + C2ME（无 Sodium）
./gradlew runServer                  # 专用服务器：FerriteCore + C2ME（无 Sodium）

./gradlew runClient -PnoPerfMods     # 逃生开关：三个模组全部不加载，回到纯净环境
```

`-PnoPerfMods` 只影响 `run*` 任务，对 `build` / `publishToMavenLocal` 没有任何影响
（P1 已实测两档产物逐字节相同）。它存在的唯一目的是：门禁红了的时候用来归因——
「是我们的 bug，还是优化模组的锅」。**不是**用来长期停留在纯净档的。

一个副作用要说清楚：`-PnoPerfMods` 是 Gradle 属性，IDE（IntelliJ 的 ModDevGradle 运行配置）
直接点绿色三角跑客户端时拿不到这个参数，所以 IDE 里默认也是性能档。要在 IDE 里关，
得在 IDE 的 Gradle 运行配置里加 `-PnoPerfMods`，或者临时往 `gradle.properties` 里加一行
`noPerfMods=true`（记得删）。

## 技术路线

### 硬约束与落点

| 约束 | 落法 |
|---|---|
| 不许 `implementation` | 三个模组都不在 `compileClasspath` 上，业务代码碰不到它们（编译通过即证明） |
| 不许进 `jarJar` | `jarJar` 配置一个字没动；成品 jar 里 `META-INF/jarjar/` 仍是 26 条，全是 anthropic-java 那套 |
| 不许出现在发布 jar | `unzip -l build/libs/yumoai-1.0.2.jar \| grep -icE 'sodium\|ferrite\|c2me'` = 0 |
| Sodium 仅客户端 | 只挂 `clientAdditionalRuntimeClasspath`，server / gameTestServer / data / runServer 的 classpath 里没有它 |
| 两档 jar 完全一样 | 两档 clean build 出的 jar `cmp` = IDENTICAL |
| 不能污染发布 POM | `publishToMavenLocal` 出来的 POM 里 `<dependencies>` 只有 ApricityUI，`grep -ci modrinth` = 0 |

### 为什么分成两种配置（这是本次最费劲的地方）

直觉写法是把三个模组全塞进 ModDevGradle 的 per-run 配置：

```groovy
clientAdditionalRuntimeClasspath          "maven.modrinth:sodium:…"
clientAdditionalRuntimeClasspath          "maven.modrinth:ferrite-core:…"
clientAdditionalRuntimeClasspath          "maven.modrinth:c2me-neoforge:…"
```

**这样写，只有 Sodium 能加载，FerriteCore 和 C2ME 根本不出现。** 实测日志
（`.tmp-perf/logs/perf-runClient.log`，走的就是这条老写法）：

- `build/moddev/clientLegacyClasspath.txt` 里三个 jar 都在（第 56/57/58 行），
- 但游戏 JVM 的真实 `-cp` 里一个都没有（`jcmd <pid> VM.command_line` 的 142 条 jar 里 `maven.modrinth` 只匹配到 `org.apache.maven:maven-artifact`），
- FML 的 `ModFileParser` 只对 `neoforge-21.1.268.jar` / `build/classes/java/main` / `ApricityUI` 打了
  `Considering mod file candidate <有路径>`，FerriteCore 和 C2ME 连候选都没进，
- 而 Sodium 冒出来了，因为它的 `META-INF/services/net.neoforged.neoforgespi.locating.IModFileCandidateLocator`
  里注册了 `net.caffeinemc.mods.sodium.service.SodiumServiceModLocator` —— 它自己把自己从 legacy classpath 里捞出来。

根因：`<runName>AdditionalRuntimeClasspath` 最终只写进 `-DlegacyClassPath.file`，那批 jar 不在 JVM 的 `-cp` 上；
FML 的 `UserdevLocator`（权重 -1000，排在最后）靠 `DevEnvUtils.findFileSystemRootsOfFileOnClasspath`
扫**上下文类加载器**可见的 classpath 来找模组，legacy classpath 不在这层里。
所以「per-run classpath = 模组能加载」是个错觉，它只适合放纯库。

对症的写法是把没有自带 locator 的两个模组挂到 `localRuntime` 上——
本仓库第 157 行本来就有 `runtimeClasspath.extendsFrom localRuntime`，
于是它们进了 `sourceSet.runtimeClasspath` → 进了 JavaExec 的真实 `-cp` → `UserdevLocator` 扫得到。

```groovy
if (perfModsEnabled) {
    // Sodium 自带 IModFileCandidateLocator，走 legacy classpath 就能被捞出来，且天然 client-only
    clientAdditionalRuntimeClasspath "maven.modrinth:sodium:${perf_sodium_version}"
    // FerriteCore / C2ME 没有自带 locator，必须进真实 -cp 才能被 UserdevLocator 发现
    localRuntime "maven.modrinth:ferrite-core:${perf_ferritecore_version}"
    localRuntime "maven.modrinth:c2me-neoforge:${perf_c2me_version}"
}
```

改完的实测证据（`.tmp-perf/logs/p4-runClient.log`）：

```
[08:25:35] [main/DEBUG] [ne.ne.fm.lo.mo.ModFileParser/LOADING]: Considering mod file candidate E:\.gradle\caches\modules-2\files-2.1\maven.modrinth\ferrite-core\7.0.3-neoforge\9563692e…\ferrite-core-7.0.3-neoforge.jar
[08:25:35] [main/DEBUG] [ne.ne.fm.lo.mo.ModFileParser/LOADING]: Considering mod file candidate E:\.gradle\caches\modules-2\files-2.1\maven.modrinth\c2me-neoforge\0.4.0-alpha.0.124+1.21.1\469497c2…\c2me-neoforge-0.4.0-alpha.0.124+1.21.1.jar
[08:25:35] [main/DEBUG] [ne.ne.fm.lo.mo.ModFileInfo/LOADING]: Found valid mod file ferrite-core-7.0.3-neoforge.jar with {ferritecore} mods - versions {7.0.3}
[08:25:35] [main/DEBUG] [ne.ne.fm.lo.mo.ModFileInfo/LOADING]: Found valid mod file c2me-neoforge-0.4.0-alpha.0.124+1.21.1.jar with {c2me} mods - versions {0.4.0-alpha.0.124+1.21.1}
```

顺带一提 `localRuntime` 的语义正好合身：它是「运行期要、但不传递给下游」的配置，
本仓库注释（第 152–155 行）原本就是给 JEI 这类可选运行期依赖准备的。它不进 `compileClasspath`，
也不进 `jarJar`，更不会出现在发布的 POM 里——三条硬约束同时满足。

### 发布 jar 为什么不会变

`jar` / `jarJar` 两个任务的输入只有 `sourceSets.main.output` 和 `jarJar` 配置，
性能模组两条路（`clientAdditionalRuntimeClasspath`、`localRuntime`）都不在其中任何一条上。
所以开关只改 `run*` 的 classpath 结构，不改打包输入。这一条不是推理，是实测（P1）。

## 三个模组的精确版本

取版本的接口：

```
https://api.modrinth.com/v2/project/<slug>/version?game_versions=%5B%221.21.1%22%5D&loaders=%5B%22neoforge%22%5D
```

| 模组 | Modrinth slug / 项目 ID | 钉的 version_number | 通道 | version id | 文件名 | 大小 | sha1 |
|---|---|---|---|---|---|---|---|
| Sodium | `sodium` / `AANobbMI` | `mc1.21.1-0.8.13-neoforge` | release | `uMOpc5uV` | `sodium-neoforge-0.8.13+mc1.21.1.jar` | 1,292,934 | `1757289be21ed18db5b0d90703fa3db1b2de5693` |
| FerriteCore | `ferrite-core` / `uXXizFIs` | `7.0.3-neoforge` | release | `x7kQWVju` | `ferritecore-7.0.3-neoforge.jar` | 121,559 | `9563692efb708b6b568df27a01ec52f6311928ef` |
| C2ME | `c2me-neoforge` / `COlSi5iR` | `0.4.0-alpha.0.124+1.21.1` | alpha | `VACgDPOc` | `c2me-neoforge-mc1.21.1-0.4.0-alpha.0.124.jar` | 3,717,706 | `469497c209e77742a85020845a361851f14d99e2` |

来源：Modrinth CDN，`https://cdn.modrinth.com/data/<项目ID>/versions/<version id>/<文件名>`；
Gradle 侧走 Modrinth 官方 Maven 镜像 `https://api.modrinth.com/maven`，坐标
`maven.modrinth:<slug>:<version_number>`（注意 FerriteCore 的 artifact 是 `ferrite-core`，不是 `ferritecore`，
后者 404）。三个 POM 都实测 200。

版本选择理由：

- Sodium 钉 **0.8.13（release）** 而不是 API 里更新的 `0.8.14-beta.3`（2026-11-28，beta 通道）。
  门禁基线只吃 release 通道，beta 会让「红了是谁的锅」变糊涂。
- FerriteCore 钉 **7.0.3**，依赖要求 `neoforge [21.1.218,)`，本工程 21.1.268 满足。
  Sodium 要求 `neoforge [21.1.82,)`，C2ME 要求 `minecraft [1.21.1,1.21.2)`，都满足。
- C2ME 在 1.21.1 NeoForge 上**只有 alpha 通道**（上游 0.4.x 一直 alpha），没有 release 可选，只能钉最新的 `alpha.0.124`。
  这一点在「测不出来的东西」里再提一次。

三个 `mods.toml` 的 side 声明（决定端划分）：

- Sodium：`side = "CLIENT"`，`incompatible` 里有 embeddium → 只进客户端，天经地义。
- FerriteCore：`side = "BOTH"`。
- C2ME：`side = "BOTH"`，并在 `discouraged` 里列了 `dynview` / `betterchunkloading`（本工程都没装）。

C2ME 的 jar 里自带一层 `META-INF/jars/*.jar`（`c2me-base`、`c2me-opts-*`、`c2me-rewrites-*` 等 20 个子模块），
那是它自己的 jarJar 子模块，正常；Mod List 里会看到 20 条 `c2me_*`，不是我们嵌进去的。

## P1 — 纯净档与性能档打的 jar 逐字节相同

命令（每次都先 `rm -rf src/generated/resources/.cache`，原因见下）：

```bash
./gradlew clean build --console=plain                 # 性能档
./gradlew clean build -PnoPerfMods --console=plain    # 纯净档
```

| 检查项 | 性能档（默认） | 纯净档（`-PnoPerfMods`） |
|---|---|---|
| 输出 | `BUILD SUCCESSFUL in 15s` | `BUILD SUCCESSFUL in 4s` |
| 退出码 | 0 | 0 |
| jar | `build/libs/yumoai-1.0.2.jar` | 同 |
| 字节数 | **54,680,754** | **54,680,754** |
| sha256 | **`556d92910e402f11ee6f528491335ffe57b7769a57ee87f167529e3a951c3c94`** | **同** |
| `META-INF/jarjar/` 计数 | **26** | **26** |
| jar 内 `sodium\|ferrite\|c2me` 条目 | **0** | **0** |
| `cmp perf.jar pure.jar` | **IDENTICAL** | — |

日志：`.tmp-perf/logs/final-perf-build.log`、`.tmp-perf/logs/final-pure-build.log`。

**有一条验收要求与实际基线不符，必须说清楚**：要求写的是「`META-INF/jarjar/` 计数必须还是 0」，
但这个仓库的基线**本来就不是 0，是 26**——anthropic-java 那一整棵传递依赖（jackson / kotlin / okhttp /
opentelemetry / jsonschema / swagger-annotations 等 24 个 jar + `metadata.json` + 目录项）靠 jarJar 内嵌，
这是 1.0.x 既有的设计（GATES.md 的 G4 也记着「≥ 15，实测 26」）。
所以本次的可交付事实是：**两档都仍是 26，逐条相同，没有新增任何性能模组条目**，
清单里没有任何一项指向 sodium / ferritecore / c2me。要真做到 0，得先把 anthropic-java 从 jarJar 里拆出去，
那是另一个任务，不该混在这次里。

这个 sha256 与**本次改动之前的基线完全相同**（改动前实测同为 `556d9291…` / 54,680,754 B），
也就是说这个改动对发布产物是零影响。

### 一个会咬人的坑：`src/generated/resources/.cache`

`runData` 跑完会创建空目录 `src/generated/resources/.cache`。它会被打进 jar，成一条
`0 1980-02-01 00:00 .cache/` 条目，jar 就从 54,680,754 变成 54,680,846 字节。
`build.gradle` 里 `sourceSets.main.resources` 已经排了 `src/generated/**/.cache`，
但通配排除挡不住**目录条目本身**（里面没文件，排除规则匹配不到它）。
所以：跑过 `runData` 之后再比 jar 字节数，先 `rm -rf src/generated/resources/.cache`。
报告里所有 P1 数字都是删掉 `.cache` 之后测的。

## P2 — 默认档读到三个模组版本；关掉后三个都没有

### 默认档：`./gradlew runClient --console=plain`

日志 `.tmp-perf/logs/p4-runClient.log`（2,260 行，已过 `Sound engine started`，不崩）。Mod List 照抄：

```
     Mod List:
		Name Version (Mod Id)

		AI Scaffold 1.0.0 (aiscaffold)
		ApricityUI 1.3.2 (apricityui)
		Concurrent Chunk Management Engine 0.4.0-alpha.0.124+1.21.1 (c2me)
		Concurrent Chunk Management Engine (Base) 0.4.0-alpha.0.124+1.21.1 (c2me_base)
		…（20 条 c2me_* 子模块，省略）
		Ferrite Core 7.0.3 (ferritecore)
		Forgified Fabric API Base 0.4.42+d1308ded19 (fabric_api_base)
		Forgified Fabric BlockView API (v2) 1.0.10+9afaaf8c19 (fabric_block_view_api_v2)
		Forgified Fabric Renderer API (v1) 3.4.1+9125b6dc19 (fabric_renderer_api_v1)
		Forgified Fabric Rendering Data Attachment (v1) 0.3.48+73761d2e19 (fabric_rendering_data_attachment_v1)
		Minecraft 1.21.1 (minecraft)
		NeoForge 21.1.268 (neoforge)
		Sodium 0.8.13+mc1.21.1 (sodium)
		Yumo AI 1.0.2 (yumoai)
```

三个要读的版本行，逐字：

```
		Sodium 0.8.13+mc1.21.1 (sodium)
		Ferrite Core 7.0.3 (ferritecore)
		Concurrent Chunk Management Engine 0.4.0-alpha.0.124+1.21.1 (c2me)
```

`Forgified Fabric *` 那 4 条不是我们装的，是 Sodium 外层 jar 里 `META-INF/jars/` 的 Fabric API 兼容层，随 Sodium 一起来。
`AI Scaffold 1.0.0 (aiscaffold)` 是为了 P4/P5 临时丢进 `run/mods/` 的（见下），不属于性能档，`run/` 已在 `.gitignore` 里。

日志里还有一条与显卡相关的提示（非致命，与本次改动无关）：

```
[Sodium-Workarounds/]: Sodium has applied one or more workarounds to ensure proper functioning with the current OpenGL context, or because of a known driver bug. Reason(s): [NVIDIA_THREADED_OPTIMIZATIONS_BROKEN]
```

### 纯净档：`./gradlew runClient -PnoPerfMods --console=plain`

日志 `.tmp-perf/logs/p2-pure-runClient.log`（631 行，`Sound engine started` @ 08:32:06）。Mod List 照抄，全表就这 5 条：

```
     Mod List:
		Name Version (Mod Id)

		AI Scaffold 1.0.0 (aiscaffold)
		ApricityUI 1.3.2 (apricityui)
		Minecraft 1.21.1 (minecraft)
		NeoForge 21.1.268 (neoforge)
		Yumo AI 1.0.2 (yumoai)
```

```
$ grep -cE 'Sodium [0-9]|Ferrite Core [0-9]|Concurrent Chunk Management Engine [0-9]' .tmp-perf/logs/p2-pure-runClient.log
0
```

两档 Mod List 唯一的差别就是那三条（外加 c2me 的 20 个子模块和 Sodium 的 4 个 Fabric 兼容层）。

## P3 — `runData` 与 `runGameTestServer` 两档各跑一次，输出并列

### `runData`

| | 默认档 | `-PnoPerfMods` |
|---|---|---|
| 日志 | `.tmp-perf/logs/p3-perf-runData.log` | `.tmp-perf/logs/p3-pure-runData.log` |
| 结果 | `BUILD SUCCESSFUL in 14s`，EXIT=0 | `BUILD SUCCESSFUL in 16s`，EXIT=0 |
| Mod List 里的性能模组 | `Ferrite Core 7.0.3 (ferritecore)`、`Concurrent Chunk Management Engine 0.4.0-alpha.0.124+1.21.1 (c2me)` | 无 |
| `grep -cE 'c2me\|ferritecore'` | **693** | **0** |
| Sodium | 无（正确，Sodium 是 CLIENT-only） | 无 |

### `runGameTestServer`

| | 默认档 | `-PnoPerfMods` |
|---|---|---|
| 日志 | `.tmp-perf/logs/p3-perf-gametest.log` | `.tmp-perf/logs/p3-pure-gametest.log` |
| 结果 | `BUILD SUCCESSFUL in 15s`，EXIT=0 | `BUILD SUCCESSFUL in 16s`，EXIT=0 |
| Mod List 里的性能模组 | `Ferrite Core 7.0.3`、`Concurrent Chunk Management Engine 0.4.0-alpha.0.124+1.21.1` | 无 |
| `grep -cE 'c2me\|ferritecore'` | **700** | **0** |
| Sodium | 无（正确） | 无 |
| 游戏内异常 | 1 条 `java.lang.IllegalArgumentException: No test functions were given!`（第 1317 行） | **同样 1 条**（第 458 行） |

**两档的游戏内行为完全一致，没有任何「带模组红 / 纯净绿」的差异。**

### `runServer` 的 classpath（没真起服务器，只看依赖解析）

`runServer` 与 `runData` / `runGameTestServer` 共用 `sourceSet.main` 的 `runtimeClasspath`，所以直接查它：

```
$ ./gradlew dependencies --configuration runtimeClasspath --console=plain | grep -i modrinth
+--- maven.modrinth:ferrite-core:7.0.3-neoforge
+--- maven.modrinth:c2me-neoforge:0.4.0-alpha.0.124+1.21.1

$ ./gradlew dependencies --configuration runtimeClasspath -PnoPerfMods --console=plain | grep -icE "modrinth|sodium|ferrite|c2me"
0
```

Sodium 不在这条 classpath 上（它只挂 `clientAdditionalRuntimeClasspath`），
所以专用服务器不可能加载它——这是结构上的保证，不是靠 side 声明兜底。

那条 `No test functions were given!` 是**本次改动之前就存在的基线行为**：
`net.minecraft.gametest.framework.GameTestServer.create(GameTestServer.java:78)` 在
`src/` 里找不到任何 `@GameTest` 方法时抛这个异常（本仓库确实没有 GameTest 用例）。
改动前的纯净基线日志 `.tmp-perf/logs/baseline-runGameTestServer.log` 里也是同一条，退出码同样是 0。
它说明的是「这个仓库还没有 GameTest 用例」，不是性能模组导致的。

专用服务器侧还有几条 mixin WARN，两档都有，也是既有现象（客户端专属类在 DEDICATED_SERVER 被探测）：

```
Error loading class: ca/spottedleaf/starlight/common/thread/SchedulingUtil (java.lang.ClassNotFoundException)
Error loading class: me/jellysquid/mods/sodium/client/gui/SodiumGameOptionPages (java.lang.ClassNotFoundException)
net/minecraft/client/OptionInstance ... invalid dist DEDICATED_SERVER
```

`SchedulingUtil` / `OptionInstance` 那两条与性能模组无关（纯净档同样出现）；`SodiumGameOptionPages`
那条是别的 mixin（C2ME 相关探测）去照 Sodium 的客户端类名，在服务端自然找不到，无害。

## P4 — 性能档下 AUI 小窗显示 / 打字 / HUD

**验了**。截图都在 `docs/debug_shots/`，全部来自默认档（三个模组已加载）的客户端：

| 截图 | 内容 |
|---|---|
| `perf-client-03-typing.png` | AUI 小窗正常显示：YUMO AI 面板、消息气泡、输入框里已经有 **`SODIUMOK`** 七个字符、发送按钮、左下 HUD 快捷栏、右上角操作提示 `Move with W, A, S and D / Jump with Space` 都在，位置正确、没有错位/拉伸/黑块 |
| `perf-client-04-sent.png` | 按 Enter 后：输入框已清空、面板出现红框提示，HUD 仍在 |
| `perf-client-01.png` | 世界内 HUD + 面板首次打开的整屏照 |

打字这条路走的是**真键盘**：GLFW 收键 → `KeyboardHandler.charTyped` → ApricityUI 的
`CommonKeyboardHandlerMixin`（`@Inject(method = "charTyped", at = @At("HEAD"), cancellable = true)`）
→ `Operation.onCharTyped(codePoint)` → 输入框。也就是说 Sodium 装载后的字符输入链路是通的。

需要交代清楚的两件事：

1. **`/api/input/text` 这种「注入式打字」对 AUI 天然无效**，所以本次没用它、也不能用它当证据。
   它只调 `Screen.charTyped(...)`，而 AUI 的字符输入挂在 `KeyboardHandler.charTyped` 的 mixin 上，
   `ApricityScreen` 并没有 override `charTyped`。这是两条不同的路。真正能证明「能打字」的只有真键盘事件，
   本次用的是 OS 级 `SendKeys`（先 `AttachThreadInput` + 模拟 ALT 解前台锁 + `SetForegroundWindow`，
   再用 `GetClientRect`/`ClientToScreen` 按客户区比例点到输入框），事件从 GLFW 进游戏，和人手敲是同一条链路。
2. **AI 回复没验成**：这台机器上没有 `llama-server.exe` 和 `.gguf` 模型，Enter 之后面板给的是中文提示
   「没找到本地模型引擎，AI 功能已停用，请把 llama-server.exe 放到 …」。
   所以「Sodium 下流式回复逐字渲染」这条**没验**——缺的是模型，不是模组。

## P5 — `/api/screen/shot` 返回非全黑 PNG

**验了**。`/api/screen/shot` 不在本仓库，在 `mc-ai-scaffold/aiscaffold`（端口 25599）。
为了测它，把它的构建产物 `aiscaffold-1.0.0.jar`（185,517 B）放进了 `run/mods/`，
默认档客户端启动后日志里有 `Found valid mod file aiscaffold-1.0.0.jar`，Mod List 里 `AI Scaffold 1.0.0 (aiscaffold)`。

```
$ curl --ssl-no-revoke -s -o docs/debug_shots/api-screen-shot.png http://127.0.0.1:25599/api/screen/shot
HTTP 200
```

| 指标 | 值 |
|---|---|
| 字节数 | **347,761** |
| 尺寸 | **854 × 480** |
| 平均 RGB | `[82.9, 96.2, 95.8]` |
| 非黑像素（`max(R,G,B) > 8`） | **405,815 / 409,920 = 99.0%** |

图是白天世界 + AUI 小窗 + HUD，**非全黑、非倒置**（天空在上、快捷栏在下、面板在中间）。
这也顺带说明 Sodium 换了渲染后端之后，读主渲染目标颜色附件这条路仍然拿得到正确画面。

## 这个档测不出来的东西

老实列，别把「没验」写成「应该没问题」：

1. **真实整合包环境**。本档只装 3 个模组。玩家实际环境是几十上百个模组、可能还叠 Iris/光影、
   别的优化模组（Embeddium、ModernFix、BadOptimizations…）。Sodium 的 `mods.toml` 明确写着与 embeddium 不兼容，
   这类冲突本档一律测不出来。
2. **收益的量化**。没测 FPS、1% low、内存峰值、区块加载耗时。原因有两个：一是本机同时还有另一个
   Minecraft 客户端（`D:\app\游戏mod` 的 worldbox 项目）在跑，抢 GPU 和桌面，测出来不准；
   二是这类数字要在固定场景、固定视距、固定存档下对比才有意义，不是「装上去看一眼」能得出的。
   本报告只证明「装上去不崩、加载得上」，**不证明变快**。
3. **C2ME 长时间跑图的边界**。C2ME 主要是并发世界生成/区块 IO 重写，它的问题（区块空洞、
   `ConcurrentModificationException`、生成结果与 vanilla 不一致）要在长时间、大范围跑图后才暴露。
   本次只跑到进世界看到画面，没做长跑图、没做大规模新区块生成、没做存档兼容性回归。
4. **专用服务器真跑**。`runServer` 只验了 classpath 里有 FerriteCore + C2ME、没有 Sodium，
   **没有**真的起一个 dedi 服务器让多人连进去。多人、玩家加入/离开、跨维度传送这些都没测。
5. **强制加载 / 视距相关的分支**。C2ME 的 `notickvd`（No Tick View Distance）和 `uncapvd`
   （Client/Uncap View Distance）两个子模块在正常运行里几乎不触发，需要在 **worldbox 项目**里复测
   （那边才是真正的强制加载 / 视距玩法场景）。本次没验。
6. **Sodium 与光影（Iris/ShaderPack）**。没装 Iris，没测光影开启后 Sodium 的渲染路径。
7. **AUI 交互的深度**。只验了「面板显示 / 输入框打字 / Enter 发送 / HUD 在」。
   没验：鼠标滚动长对话、拖拽、面板内点击按钮、配置页、GUI scale 换值（本次固定 scale 2.0）、
   窗口拉伸/全屏切换、多显示器。Sodium 换的是渲染后端，理论上影响面很小，但没验就是没验。
8. **性能档下的 AI 流式回复**。本机没有 `llama-server.exe` 和模型文件，只看到「没找到本地模型」提示。
   Sodium 下流式逐字渲染、字数多时的重排，**没验**。
9. **CI**。`.github/workflows/build.yml` 只跑 `./gradlew build`，不跑 `run*`。
   它天然不覆盖性能档，也不需要覆盖——两档 jar 逐字节相同（P1）。
   但要提醒：CI 上装不了这些模组，**任何只有在 `runClient` 里才炸的问题，CI 永远抓不到**。
10. **macOS / Linux 客户端**。Sodium 的渲染后端、C2ME 的线程调度在不同平台行为不同，本次只在 Windows 11 + NVIDIA + Intel 核显的机器上跑过。
11. **C2ME 是 alpha 通道**。1.21.1 上它没有 release 版本，钉的是 `0.4.0-alpha.0.124`。
    alpha 意味着上游自己都不承诺稳定，哪天它出问题，不该记到 yumoai 头上——这也是 `-PnoPerfMods` 存在的意义。
12. **退出重进 / 反复启动**。没做「装模组情况下连开连关 10 次」的稳定性回归。

## 复现命令

```bash
# P1：两档 jar 逐字节对比
rm -rf src/generated/resources/.cache
./gradlew clean build --console=plain
cp build/libs/yumoai-1.0.2.jar /tmp/perf.jar
./gradlew clean build -PnoPerfMods --console=plain
cp build/libs/yumoai-1.0.2.jar /tmp/pure.jar
cmp /tmp/perf.jar /tmp/pure.jar && echo IDENTICAL
unzip -l /tmp/perf.jar | grep -c "META-INF/jarjar/"          # 26
unzip -l /tmp/perf.jar | grep -icE 'sodium|ferrite|c2me'      # 0

# P2：客户端两档
./gradlew runClient --console=plain                     # 日志里应读到三个版本行
./gradlew runClient -PnoPerfMods --console=plain        # 三个版本行应为 0 命中

# P3：数据生成 / 游戏测试服两档
./gradlew runData --console=plain
./gradlew runData -PnoPerfMods --console=plain
./gradlew runGameTestServer --console=plain
./gradlew runGameTestServer -PnoPerfMods --console=plain

# P4 / P5 需要客户端真的跑起来
#   P5：先往 run/mods/ 放 aiscaffold-1.0.0.jar，然后
curl --ssl-no-revoke -s -o shot.png http://127.0.0.1:25599/api/screen/shot
```

所有原始日志留在工作树外的 `.tmp-perf/logs/`（未提交，`448 MB`，含构建日志、四个 run 日志、jar 副本、抓到的 JVM 命令行）。

## 改动清单

| 文件 | 改了什么 |
|---|---|
| `build.gradle` | repositories 加 Modrinth 镜像（`content { includeGroup 'maven.modrinth' }`）；`def perfModsEnabled = !project.hasProperty('noPerfMods')`；dependencies 里按端分发三个模组（Sodium → `clientAdditionalRuntimeClasspath`，FerriteCore/C2ME → `localRuntime`） |
| `gradle.properties` | 三条版本号 `perf_sodium_version` / `perf_ferritecore_version` / `perf_c2me_version`，附取版本接口注释 |
| `GATES.md` | 新增「性能模组档」一节：P1–P5 与实测数字 |
| `README.md` | 构建一节补上性能档与 `-PnoPerfMods` |
| `docs/debug_shots/*.png` | P4/P5 截图 |

没动：`src/`（一行没改，公开 API 与 AUI 相关代码零改动）、`docs/adr/`、`CONTEXT.md`。