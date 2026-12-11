# 拆掉 `core -> client` 反向依赖

> 仓库：`YuMo-233/yumoai` ／ 分支 `YuMo-233/core-decouple` ／ PR [#38](https://github.com/YuMo-233/yumoai/pull/38)
> 基线：`origin/main` `4e904ec`
> 取证：GitHub Actions `Build` run [48690760185](https://github.com/YuMo-233/yumoai/actions/runs/48690760185)，无本机 JVM

## 一句话

`core -> client` 这条反向依赖已断开，`core` 现在只往下依赖 `config` / `plan` / `tool`。
断法是把三个「放错包」的纯逻辑类型下沉到 `core`，并把节点表的纯存储从客户端类里拆出来，
不新增业务接口、不改任何公式与日志文案。

## 结论先摆：契约面零变化

worldbox 依赖的 7 个类型（YumoAi / ChatTurn / ContextSource / AiPlan / AiTool / ToolObserver / ToolReply）签名、包路径、语义均未变化。

取证（`git diff --stat origin/main..HEAD`）：

```
（空：7 个文件一行未改）
```

`plan` 与 `tool` 两个包整体也零改动：

```
（空：plan、tool 包零改动）
```

`YumoAi.java` 的 `public static` 方法：改前 33 条、改后 33 条，删除 0 条、新增 0 条（完全一致）。

## 依赖矩阵（包间 import，改前 vs 改后）

只列有跨包 import 的包；`plan`、`tool` 零跨包依赖，两轮都保持。

| 包 | 改前 | 改后 |
|---|---|---|
| `core` | client, config, plan, tool | **config, plan, tool** |
| `client` | command, config, core, net, ui | command, config, core, net, ui |
| `client.photo` | core, ui | core, ui |
| `ui` | client, config, core, plan, tool | client, config, core, plan, tool |
| `command` | client, config, core, net, plan, ui | client, config, core, plan, ui |
| `config` | server | server |
| `net` | client, server | **client, core, server** |
| `server` | config, net | **config, core, net** |

（`(root)` 即 `com.yumo233.yumoai` 包本身的类，如 `YumoAiMod`，上表省略。）

变化只有三处：`core -> client` **消失**；`net -> core`、`server -> core` **新增**（`NodeEntry` 下沉带来的朝下边）；`command -> net` 因 `NodeEntry` 迁走而消失。
新增的两条都指向 `core`，而 `core` 不反向 import `net` / `server`，**没有引入新环**。

## 实测清单：`core` 里 import `client` 的全部 3 行

都在 `src/main/java/com/yumo233/yumoai/core/YumoAiClient.java`，改前位置：

| 文件:行 | import | 用到的是什么 |
|---|---|---|
| `core/YumoAiClient.java:43` | `client.ClientNodeTable` | `resolveNode()` / `resolveBorrow()` 里只取 `.entries()`（`List<NodeEntry>`） |
| `core/YumoAiClient.java:44` | `client.NodeSelector` | `pick(...)`、`markNodeDown`、`canFailover`、`probeNow`、`downReason`、`queueText`、常量 `NODE_DEAD_MS` / `QUEUE_HINT_MS` / `QUEUE_TIMEOUT_MS` |
| `core/YumoAiClient.java:45` | `client.NodeStatus` | 方法返回类型与参数类型，以及 `source() == Source.LOCAL/NONE` 判断 |

`core` 里另外两组跨包 import 是 `config`（3 处）与 `plan` / `tool`（5 处，全在 `YumoAiTools.java`）。
改前 `core` 不 import `net`、不 import `server`。

## 为什么是「放错包」而不是「真依赖」

四个类型全读过全文，实际依赖如下：

| 类型 | 改前位置 | 依赖 | 结论 |
|---|---|---|---|
| `NodeStatus` | `client` | 只有 `core.ModelIdentity` + `NodeEntry` + `java.util` | 纯 record，零 Minecraft |
| `NodeSelector`（428 行） | `client` | 只有 `NodeStatus.ManualNode` + `core.ModelIdentity` + `NodeEntry` + `java.net.http` + `java.util` | 零 Minecraft，类注释自己写着「选点逻辑本身是纯函数，单测（N2）不碰 MC」 |
| `NodeEntry` | `net` | 只有 `java.util` + `core.ModelIdentity` | 纯 record |
| `ClientNodeTable` | `client` | `Minecraft`、`ClientPacketListener`、`PacketDistributor`、`NodeAnnouncePayload` | **真客户端**，必须留在 `client` |

前三个本来就在 `core` 之下，只是包放错了。所以**改调用点断不掉**——`core` 只要还用 `NodeStatus` 这个类型名，就得 import 它所在的包。只能下沉。

## 为什么必须连 `NodeEntry` 一起搬

`NodeStatus` 和 `NodeSelector` 都引用 `NodeEntry`。只搬前两个会出 `core -> net`，
而 `net` 又 import `client`（`YumoAiNetwork` 用 `ClientNodeTable` 上报），
合成 `core -> net -> client -> core` —— 把原来的单向依赖变成真环。

`NodeEntry` 只依赖 `core`，把它一起下沉后 `net -> core` 是朝下的既成方向，不成环。

## 落地改动

### 下沉的三个类型（`git mv`，保留历史）

| 改动 | 说明 |
|---|---|
| `net/NodeEntry.java` → `core/NodeEntry.java` | 改 `package` 行；`com.yumo233.yumoai.core.ModelIdentity.UNKNOWN` 改成同包短名 `ModelIdentity.UNKNOWN`。其余一字未动 |
| `client/NodeStatus.java` → `core/NodeStatus.java` | 改 `package` 行；删掉指向 `core.ModelIdentity` 和 `net.NodeEntry` 的两条 import（已同包） |
| `client/NodeSelector.java` → `core/NodeSelector.java` | 改 `package` 行并整理 import。另把两处单测要用的成员放开可见性（见下） |

### 新增 `core/NodeTable`：节点表纯存储下沉

`ClientNodeTable` 原第 26–56 行的存储部分（`entries` / `lastUpdateMillis` 两个字段 +
`entries()` / `isEmpty()` / `lastUpdateMillis()` / `replace()` / `clear()`）原样搬到
`core/NodeTable.java`，语义一字不改（同一份 `List.copyOf`、同样在 `replace` 时打时间戳）。

`ClientNodeTable` **保留全部原有公开方法**，内部改成委托 `NodeTable.get()`。
因此 `net` / `ui` / `command` 里调它的地方一行都不用动——这是把改动面压下来的关键：

- `net/YumoAiNetwork.java` 的 `ClientNodeTable.get().replace(...)` 不用改；
- `ui/YumoAiUi.java` 的 `clear()` / `announceIfChanged()` 不用改；
- `command/YumoAiCommands.java` 的 `entries()` 不用改。

`ClientNodeTable` 只剩真正客户端的那部分：`announceNow`、`selfEntry`、`selfMaskedKey`、
`selfFromTable`、`announceIfChanged`、`sendToServer` 和 `lastAnnounced` 判重缓存。
其中 `selfFromTable()` 里原来直接遍历字段 `entries`，改成 `table().entries()`。

### 引用修正（纯 import / 限定名）

| 文件 | 改什么 |
|---|---|
| `core/YumoAiClient.java` | 删掉 L43–45 三条 `client.*` import（现在都同包）；两处 `ClientNodeTable.get().entries()` 换成 `NodeTable.get().entries()` |
| `net/NodePayloads.java`、`net/NodeTablePayload.java`、`net/NodeAnnouncePayload.java` | 原来在同包直接引用 `NodeEntry`，现在补 `import com.yumo233.yumoai.core.NodeEntry;` |
| `server/NodeRegistry.java`、`server/YumoAiServerEvents.java` | `net.NodeEntry` → `core.NodeEntry` |
| `command/YumoAiCommands.java` | `NodeSelector` / `NodeStatus` / `NodeEntry` 三条 import 换成 `core.*`（`ClientNodeTable` 那条保持不变） |
| `ui/YumoAiUi.java` | 两条 import 换成 `core.*`；第 311 行的全限定名 `client.NodeSelector` 换成 `core.NodeSelector`（`ClientNodeTable` 那两处 FQN 不动） |
| `client/ClientNodeTable.java` | 补 `import core.NodeEntry` / `core.NodeStatus` / `core.NodeTable` |
| `client/NodeSelector.java` | 原地留成兼容壳（见下） |
| 测试 8 个 | `core` 包的 3 个测试（`LocalStreamKeepAliveTest`、`NodeTimeoutTierTest`、`NodeStallFailoverTest`）删掉多余的 import；`client` 包的 4 个（`NodeSelectorTest`、`NodeFlowTest`、`NodeFailoverTest`、`ManualNodeE2ETest`）补 `core.NodeSelector` / `core.NodeStatus` 的 import；`net/PayloadCodecTest` 补 `core.NodeEntry`；`server/NodeRegistryTest` 换 import |

### 唯一两处可见性调整

下沉后 `client` 包里的单测够不着原来的包内成员，所以：

- `NodeSelector.probeHealth(String)`：包内 static → `public static`
- `NodeSelector.downCount()`：包内 → `public`

两者都是「单测用」的探测/计数入口，不改行为、不改语义，只放宽可见性。

### 为什么留一个 `client.NodeSelector` 兼容壳

`YumoAi.java` 第 218 行按**全限定名**引用 `com.yumo233.yumoai.client.NodeSelector`，
而 `YumoAi` 属于对外契约、本轮硬约束是零改动（`git diff --stat` 必须为空）。
所以 `client/NodeSelector.java` 留成 6 行 `@Deprecated` 类，只提供
`get()` 返回 `core.NodeSelector` 单例，让那一行继续编译。

它**不**构成 `core -> client`：方向是 `client -> core`，`core` 里没有任何 `client` 引用。
门面哪天允许改动时，把 `YumoAi.java:218` 的 FQN 换成 `core.NodeSelector`，这个壳整份删掉即可。

## 验收

### 1. `core` 里已无 `client` 依赖

```
$ Select-String -Path src/main/java/com/yumo233/yumoai/core/*.java -Pattern 'yumoai\.client\.'
（空）
```

`core -> ?` 那一行：**`core -> config, plan, tool`**，不含 `client`。

### 2. `YumoAi.java` 签名 diff

改前 33 条 `public static`、改后 33 条，`Compare-Object` 结果：删除 0 条、新增 0 条。
`git diff --stat origin/main..HEAD -- src/main/java/com/yumo233/yumoai/YumoAi.java` 为空。

### 3. 7 个契约类型

见本文开头「结论先摆」，`git diff --stat` 对 7 个文件结果为空。

### 4. 云端构建与测试

run [48692327625](https://github.com/YuMo-233/yumoai/actions/runs/48692327625)（head `590526a`，
包含本 PR 全部代码与测试改动），`conclusion=success`。日志原文：

```
Unit tests   BUILD SUCCESSFUL in 1m 23s
Datagen      BUILD SUCCESSFUL in 14s
Build jar    BUILD SUCCESSFUL in 3s
```

测试：**350 条通过、4 条跳过、0 条失败**。

- 跳过的是 `ManualNodeE2ETest` 的 N8–N11（要 `YUMOAI_E2E_MODEL`，PR 不跑 e2e job，属既定行为）。
- 用例总数据源码静态核对：`src/test` 下 `@Test` 注解共 354 条 = 350 通过 + 4 跳过，对得上。
- `gradle test` 不打印汇总行，上述数字按日志里每条用例的 `PASSED` / `SKIPPED` 原文行统计。
- 本报告与 PR 描述本身的后续提交只动文档，不进构建产物。

### 5. 收口验收（逐条命令与输出）

| 验收项 | 命令 | 实得 |
|---|---|---|
| `core` 不再依赖 `client` | `grep -rn "com.yumo233.yumoai.client" src/main/java/com/yumo233/yumoai/core/` | **输出为空** |
| `core` 不许新增对 `net` 的依赖 | `grep -rn "com.yumo233.yumoai.net" src/main/java/com/yumo233/yumoai/core/` | **输出为空** |
| 门面签名不动 | 改前/改后各 33 条 `public static`，`Compare-Object` | **删除 0、新增 0** |
| 7 个契约类型不动 | `git diff --stat origin/main..HEAD -- <7 个文件>` | **空** |
| `.github/` 与 `gradle.properties` 不动 | `git diff --stat origin/main..HEAD -- .github gradle.properties` | **空** |
| `plan` / `tool` 包不动 | `git diff --stat origin/main..HEAD -- .../plan .../tool` | **空** |
| 云端绿跑 | `.github/workflows/build.yml` | run **48692327625**，`conclusion=success` |

两条 `grep` 都是空的，说明断法是「把类型下沉」，而不是「用 `core -> net` 换掉 `core -> client`」。

### 6. 存储拆分的单测

`src/test/java/com/yumo233/yumoai/core/NodeTableTest.java`（新增 4 条，run 48692327625 里四条全 PASSED）
钉住下沉后不能走样的语义：

- `replace` 后 `entries` 与传入内容逐条相同，且时间戳被打上（`>= 调用前`、`<= 现在`）；
- `entries()` 两次返回**同一个 List 实例**（存储侧不许每次读都复制）；
- `replace(null)` 落成空表，不留上一批的尾巴；
- `clear()` 后 `isEmpty()` 为真、时间戳归零（与原 `ClientNodeTable` 逐字一致）。


## 为什么没造 `core.NodeCandidates` 端口

曾有一份「段 1 只下沉 `NodeStatus`、段 2 给 core 造端口接口 + client 适配器」的两段式方案。
本轮按**下沉**落地，不造端口，理由是主管随后拍板作废了两段式，且下沉天然满足端口方案想要的验收：

- `core` 对 `client`、对 `net` 的两条 `grep` 都是空的 —— 没有为了断 `core -> client` 而引入 `core -> net`；
- 端口方案要新增 `core.NodeCandidate` 再造一层适配器，而 `NodeSelector` 本来就是纯函数、零 Minecraft，
  直接放到底层比隔一层接口更短；
- 少一层接口就少一处「注册了没」「注册成谁」的运行时不确定性。

如果以后 `NodeSelector` 真的需要绑客户端能力（比如探测要走客户端网络栈），那时再造端口才有意义。

## 没动的依赖，以及为什么

| 依赖 | 判断 | 理由 |
|---|---|---|
| `core -> config`（3 处） | **保留** | `config` 是纯配置读取（`YumoAiConfig` / `YumoAiHardwareConfig` 静态 getter），不依赖 `core`、不依赖 Minecraft 业务逻辑，是正经的下层。`core` 读配置不属于反向依赖 |
| `core -> plan`、`core -> tool`（5 处，全在 `YumoAiTools.java`） | **保留** | 工具注册表天然要在「谁调用模型、谁执行工具」这一层；这两个包零跨包依赖，保持叶子。而且 `AiPlan` / `AiTool` / `ToolObserver` / `ToolReply` 正是 worldbox 依赖的契约类型，按加码口径只许改 core 侧、不许动包内类——本轮**一处没碰** |
| `net -> client` | 保留 | `YumoAiNetwork` 收到 `NodeQueryPayload` 时要调 `ClientNodeTable.announceNow()`，那是客户端发包路径，天然属于 `client`。这是既成结构，且不构成环（`client -> core`，`core` 不回头） |
| `client -> command`、`command -> ui`、`ui -> client` 等 | 保留 | 不在本任务范围。本轮目标是且仅是 `core -> client` |
| `config -> server`、`server <-> net` | 保留 | 改前就有的互指，与本次目标无关；动它们要改业务编排，超出「只做结构」 |

## 遗留

1. `client.NodeSelector` 兼容壳（6 行，`@Deprecated`）：等门面允许改动时删除。
2. `NodeStatus.entryUsable(NodeEntry)` 全仓无调用（死代码）。本轮是「只做结构」，没有删，留待单独清理。
3. `build.yml` 第 33 行注释写「56 条 JUnit 5 单测」，实际已是 354 条，注释过期。本轮未改（`.github/` 属禁改范围）。

