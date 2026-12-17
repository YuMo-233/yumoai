# yumoai 剩余耦合解耦设计（Item 282 · 阶段1）

> 仓库 `YuMo-233/yumoai` ｜ 设计基线 `main` = `1b5e092`（「AUI 界面盘点报告 (#45)」）
> 取证命令：`python scripts/interface-audit/audit.py --commits 200`（原文见附录 A）
> 性质：**只出设计**，不动 `src` 一行、不跑构建。落地时每个 PR base=main、走云端 CI、由监工 review，设计者不自合。
> 依据：`docs/reports/yumoai-interface-review.md`（上一轮审查报告）。

## 0. 结论速览

- **P1-3（八包 import 环）**：串行 4 个 PR 即可让 `cycle-groups-without-root-facade` 从 **1 → 0**。四个 PR 分别砍 `config→server`、`client↔net` 与 `server↔net`、`client.photo→ui`、`command→client` 四组回边。可选第 5 个 PR（纯数据下沉 `model`）把 `core` fan-in 7→5，并为 P2 铺路。
- **P2（三个巨型类）**：每个类都用同一套手法——「把实现抽进同包的新协作者类，原类保留公开静态方法做**委托壳**」，`god-class-count(>=600)` 从 **3 → 0**，`YumoAi` 门面与全部契约类型零改动。
- **不动的东西**：`YumoAi.java`（521 行 / 36 个 public 方法）、`api` 契约、根公开面 7 类、`ChatCallbacks` 等**全程不编辑**。这是「worldbox 不受伤」的硬保证。

> 注：`cycle-groups`（含 root 门面）在 P1-3 完成后仍为 **1**，因为门面 / `YumoAiMod` 与各包相互 import 属 **P1-2** 范围，不在本设计。本设计的验收指标是 `cycle-groups-without-root-facade`。

## 1. 现状复跑（以当前 main 为准，非旧报告）

命令：`python scripts/interface-audit/audit.py --commits 200`。关键读数（原文来自附录 A）：

```
yumoai interface audit | java files=74 | public api files=12 | git window=200 commits
cycle-groups=1
CYCLE  <root> <-> client <-> client.photo <-> command <-> config <-> core <-> net <-> server <-> ui
cycle-groups-without-root-facade=1
CYCLE  client <-> client.photo <-> command <-> config <-> core <-> net <-> server <-> ui
  1600 lines  com/yumo233/yumoai/core/YumoAiClient.java
  1486 lines  com/yumo233/yumoai/ui/YumoAiUi.java
  1011 lines  com/yumo233/yumoai/core/YumoAiRuntime.java
god-class-count(>=600)=3
```

**与旧审查报告的漂移（重要）**：旧报告基线更早（`public api files=7`、`internal-pkg-leak-count=13`、`plan`/`tool` 仍是内部包、`YumoAiUi=1460`）。`PR #43 api-contract-wall` 合入后：

| 读数 | 旧报告 | 当前 main | 说明 |
|---|---|---|---|
| public api files | 7 | **12** | `plan`/`tool` 契约上提为 `api.Api*`，api 包新增 5 个文件 |
| internal-pkg-leak-count | 13 | **10** | `YumoAi.java` 里 plan/tool 的 import 没了，只剩 core/config/ui 9 条 + `ApiPlan→plan.PlanText` 1 条 |
| `plan` 文件 / `tool` 文件 | 3 / 3 | **1 / 0** | 只剩 `plan/PlanText`；`tool` 整包消失 |
| `YumoAiUi` 行数 | 1460 | **1486** | 后续提交 +26 行 |
| `YumoAi.java` 行数 | 520 | **521** | +1 |

即：**P1-1（工具/计划契约上提 api）已由 PR #43 完成**；本设计只处理仍未动的 **P1-3 环** 与 **P2 巨型类**。所有数字以本次复跑为准。

## 2. 目标依赖图

### 2.1 分层 DAG（箭头只许由上层指向下层；同层禁止互相 import）

> 只列 `com.yumo233.yumoai` 下的内部包。`root`（门面 + `YumoAiMod`）在 P1-2 前是顶层 hub，本设计不碰，单列在最后。

| 层 | 包 | 允许依赖（只许向下） | 说明 |
|---|---|---|---|
| L0 | `config` | （无内部依赖） | 纯配置读取：`YumoAiConfig`/`YumoAiHardwareConfig`，只依赖 java/nightconfig/ModConfigSpec |
| L0 | `net.protocol`（新） | `core`（仅 `NodeEntry`） | 纯协议载荷：payload 记录 + StreamCodec + 协议常量 `NAMESPACE`/`VERSION` |
| L0 | `api` + `plan` | `plan`（`PlanText`） | 公开契约（本轮不动） |
| L1 | `core` | `config`, `net.protocol`, `api`, `plan`, root 契约类型 | 引擎/运行时/工具/历史/会话 + 纯节点数据（`NodeEntry`/`NodeTable`/`NodeSelector` 等） |
| L2 | `server` | `core`, `net.protocol` | `NodeRegistry` + `YumoAiServerEvents` + `YumoAiServerConfig`（PR1 迁入） |
| L2 | `client.photo` | `core`, root | 拍照客户端（PR3 后不再依赖 `ui`） |
| L3 | `ui` | `client.photo`, `config`, `core`, `api`, root | 界面 |
| L4 | `command` | `ui`, `config`, `core`, `api`, root | 指令/按键（PR4 后不再依赖 `client`） |
| L5 | `client` | `command`, `ui`, `client.photo`, `config`, `core`, `net.protocol`, root | 客户端装配（`YumoAiClientSetup`/`ScaffoldInputBridge`/`ClientNodeTable`） |
| L6 | `net` | `client`, `server`, `net.protocol`, `core`, root | 传输装配（`YumoAiNetwork` 把客户端/服务端处理器接到协议，天然在顶） |
| — | `root` | 各包（P1-2 另行收敛） | 门面 `YumoAi` + `YumoAiMod`（`LOGGER` 被各包引用） |

> `net` 在顶是当前结构的既定结果：`YumoAiNetwork` 同时 import `client.ClientNodeTable` 与 `server.NodeRegistry/YumoAiServerEvents`。若要 `net` 降到 L1，需要再做「handler 注入」改造，属可选加强（本设计不做，见 §3.6）。

### 2.2 禁止 import 矩阵（目标态必须为空）

| 源包 ＼ 禁止 import | 理由 |
|---|---|
| `config` → 任意内部包 | L0 叶，配置不许反向依赖 server |
| `net.protocol` → 除 `core.NodeEntry` 外任何内部包 | L0 叶 |
| `core` → `client` / `client.photo` / `command` / `net` / `server` / `ui` | L1 只许向下（`core→net.protocol` 属向下，允许） |
| `server` → `net` / `client` / `command` / `ui` / `client.photo` | L2 |
| `client.photo` → `ui` / `command` / `client` / `net` / `server` | L2 |
| `ui` → `client` / `command` / `net` / `server` | L3 |
| `command` → `client` / `client.photo` / `net` / `server` | L4 |
| `client` → `net` / `server` | L5 |

> 允许的向下载荷：`net.protocol→core`（NodeEntry）、`core→config/api`、`server→core/net.protocol` 等。

## 3. P1-3 八包破环（4 必做 + 1 可选）

现状回边共 **5 组二节点环**（外加由此串成的大环）：

- `config ↔ server`：`config/YumoAiServerConfig` 返回 `server/NodeRegistry.Policy`，`server/YumoAiServerEvents` 又用 `YumoAiServerConfig`。
- `client ↔ net`：`client/ClientNodeTable` 用 `net/NodeAnnouncePayload`，`net/YumoAiNetwork` 用 `ClientNodeTable`。
- `server ↔ net`：`server/YumoAiServerEvents` 用 `net` 载荷 + `YumoAiNetwork`，`net/YumoAiNetwork` 用 `server/NodeRegistry`、`YumoAiServerEvents`。
- `client ↔ command`：`client/YumoAiClientSetup` 注册 `command`，`command/YumoAiCommands` 用 `client/ClientNodeTable`。
- `client.photo ↔ ui`：`ui/YumoAiUi` 调 `client/photo/PhotoModeClient`，`client/photo/PhotoModeClient` 调 `ui/YumoAiUi.noteFailed`。

### PR1 —— 让 `config` 成为叶子（砍 `config ↔ server`）

- **动边**：`config→server`（唯一一条）、`server→config`（随迁）。
- **手段**：`git mv config/YumoAiServerConfig.java → server/YumoAiServerConfig.java`，改 `package` 行为 `com.yumo233.yumoai.server`；删掉 `server/YumoAiServerEvents.java:4` 的 import（已同包）；`YumoAiMod.java:48-50` 的 FQN `com.yumo233.yumoai.config.YumoAiServerConfig` 改成 `...server.YumoAiServerConfig`。`NodeRegistry.Policy` 留在 server 不动。
- **动文件**：`server/YumoAiServerConfig.java`（迁入）、`server/YumoAiServerEvents.java`、`YumoAiMod.java`。`config` 包只剩 `YumoAiConfig`/`YumoAiHardwareConfig`（均无内部 import）。
- **风险 / 回滚**：只动包位置与 FQN，无签名/语义变化；config 类不是 worldbox 契约。回滚 = revert 该 PR。唯一注意：`ModConfig.Type.SERVER` 注册路径要跟着改，漏改会在启动期 NPE。
- **验收（audit）**：`config` 行 `out 1→0`、`depends on` 由 `server` 变空；`server` 行 `depends on` 不再含 `config`；两条 CYCLE 里 `config`/`core` 不再出现（大环裂成 2 个小环，`cycle-groups-without-root-facade 1→2`，见 §6 说明）。

### PR2 —— 协议载荷下沉 `net.protocol`（砍 `client ↔ net`、`server ↔ net`）

- **动边**：`client→net`、`server→net`；新增 `client→net.protocol`、`server→net.protocol`、`net→net.protocol`、`net.protocol→core`。
- **手段**：新建包 `net.protocol`，`git mv` 这 5 个文件迁入：`NodePayloads`、`NodeAnnouncePayload`、`NodeTablePayload`、`NodeQueryPayload`、`PayloadSupport`；把 `YumoAiNetwork` 里的 `NAMESPACE`/`VERSION` 两个常量提到 `net.protocol/Protocol`（新约 15 行类），`YumoAiNetwork.NAMESPACE/VERSION` 保留为指向它的 `public static final` 别名（这样 `net` 内部不破，但 server 改指 `Protocol`）。改 import：`net/YumoAiNetwork`、`client/ClientNodeTable`、`server/YumoAiServerEvents`（`YumoAiServerEvents.java:137` 的 `YumoAiNetwork.NAMESPACE/VERSION` 改指 `net.protocol.Protocol`）。`YumoAiNetwork` 留 `net` 包（传输装配）。`YumoAiMod.java:32` 的 javadoc `{@link ...YumoAiNetwork#VERSION}` 同指 `net.protocol.Protocol`（**仅改一行注释**）。
- **动文件**：`net/protocol/*`（5 迁入 + Protocol）、`net/YumoAiNetwork.java`、`client/ClientNodeTable.java`、`server/YumoAiServerEvents.java`、`YumoAiMod.java`（仅一行 javadoc）。
- **风险 / 回滚**：纯数据搬家 + 常量搬家，不碰协议字段布局、不改 `VERSION`（改布局才 +1，这里不）。回滚 = revert。注意 `net.protocol` 里的 payload 仍实现 MC `CustomPacketPayload`，所以它**不是**纯 java 叶——它依赖 MC 网络 API 与 `core.NodeEntry`，但不依赖本公司其它业务包。
- **验收（audit）**：出现新行 `net.protocol  out=1  in=3  depends on core`；`client`/`server` 的 `depends on` 不再含 `net`（改含 `net.protocol`）；CYCLE 只剩两对：`client <-> command`、`client.photo <-> ui`（`cycle-groups-without-root-facade=2`）。

### PR3 —— 反转 `client.photo ↔ ui`（砍 `client.photo→ui`）

- **动边**：`client.photo→ui`（`ui→client.photo` 保留，方向为上→下）。
- **手段**：`client/photo/PhotoModeClient.java:277` 的 `YumoAiUi.noteFailed(...)` 改为不 import `ui`——走门面已存在的静态回调或新增一个 `ChatCallbacks` 侧的通知入口（二选一，见下）。删掉 `PhotoModeClient:9` 的 `import ...ui.YumoAiUi`。`ui/YumoAiUi.java:1100` 调 `PhotoModeClient.requestPhoto` 保留。
- **两种落法**（择一，PR 描述写清）：
  1. 若 `YumoAi` 门面已有等价失败通知静态方法，直接改调门面；`ui` 只需实现该回调。
  2. 否则在 `ChatCallbacks`（已在 root，全 default，加方法不破实现）加一个 `default void onPhotoFailed(String)`，`PhotoModeClient` 走它，`YumoAiUi` 在 chat 流程里注册。
- **动文件**：`client/photo/PhotoModeClient.java`、（择一）`ChatCallbacks.java` 或 `YumoAi.java` 一行。**不改** `YumoAiUi` 的公开方法。
- **风险 / 回滚**：若选方案 2 会新增一个 `ChatCallbacks` default 方法（**公开面追加、不破坏**，worldbox 现有实现照常编译）。这是本设计里唯一可能碰公开面的点，务必只加 default、不改既有方法。回滚 = revert。
- **验收（audit）**：`client.photo` 行 `depends on ui` 消失（`out 3→2`）；CYCLE 仅剩 `client <-> command`（`cycle-groups-without-root-facade=1`）。

### PR4 —— `command` 改看 `core.NodeTable`（砍 `client ↔ command`）

- **动边**：`command→client`。
- **手段**：`command/YumoAiCommands.java:268` 的 `ClientNodeTable.get().entries()` 改成 `core.NodeTable.get().entries()`（`ClientNodeTable.entries()` 本就只是委派 `NodeTable.get().entries()`，数据同一份）；删 `:17` import，补 `import core.NodeTable`。`client/YumoAiClientSetup` 注册指令的 `client→command` 方向保留（正常的上层装配）。
- **动文件**：`command/YumoAiCommands.java`（1 行调用 + import）。
- **风险 / 回滚**：数据源等价（都读同一个 `core.NodeTable` 单例），行为不变。回滚 = revert。
- **验收（audit）**：`command` 行 `depends on client` 消失（`out 6→5`）；**`cycle-groups-without-root-facade=0`**，脚本不再打印任何 `CYCLE`（inner）。这是 P1-3 的收官指标。

### PR5（可选，推荐）—— 纯节点数据下沉 `model`，为 P2 铺路

- **动边**：不新增环；把 `net.protocol→core`、`server→core` 改为 `net.protocol→model`、`server→model`，并让 `client`/`command`/`ui` 对纯数据的 import 走 `model`。
- **手段**：新建 `model` 包，把 `core` 里的纯数据/纯函数 `git mv` 进去：`NodeEntry`、`NodeStatus`、`NodeKey`、`ModelIdentity`、`NodeTable`、`NodeSelector`、`PngSize`（都是零 Minecraft、PR #38 已判定为纯类型）。`core` 只留业务（`YumoAiClient`/`YumoAiRuntime`/`YumoAiTools`/`YumoAiSession`/`YumoAiHistory`/`YumoAiScreenshot`/`HardwareProbe`/`HardwarePreset`/`EnginePaths`/`EngineIdleTracker`/`VisionCapability`/`PhotoStore`/`YumoAiInlineHtml`）。
- **收益**：`core` fan-in **7 → 5**（`net.protocol`、`server` 改依赖 `model`）；`core` 行数从 6150 减一截；P2-A 拆分 `YumoAiClient` 时纯数据已不在同一包。
- **风险 / 回滚**：纯类型搬家，改 import 面较大（client/command/ui/net.protocol/server 多处 import），但零语义变化；`NodeSelector` 的 `probeHealth/downCount` 可见性已是 public（PR #38 留的）。回滚 = revert。**注意**：`model` 是新的 L0 叶，必须确保它不 import `core`（否则反而造环）。
- **验收（audit）**：新增 `model` 行（L0 叶）；`core` 行 `in 7→5`；`cycle-groups-without-root-facade` 仍为 **0**（不退化）。**此 PR 不是 P1-3 达标的必要条件**，只为 P2 与内聚。

## 4. P2 三个巨型类拆分

统一原则（三个类都适用）：
1. **保留原类为委托壳**：所有现有 `public static` 方法、`public` 常量、`public` 嵌套类型原样保留在原类，方法体改成一行委托到新类。这样**外部调用点（含另外两个巨型类、门面、`command`、`ui`）一行都不用改**，每个巨型类的拆分可独立合并。
2. **新协作者放同包**（`core` / `ui`），先不建子包，避免动 P1-3 已收敛的包图。
3. **一个 PR 只拆一个类**；`YumoAi.java`、`api`、根公开面、`ChatCallbacks` 全程不动。
4. `Listener`（`YumoAiClient` 内 74 方法）等**包内匿名回调接口先原地不动**，新类以参数接收它。

### 4.1 `core/YumoAiClient.java`（1600 行）→ 引擎链路拆分

现状职责分区（行号来自大纲）：

| 职责 | 代表方法（行） |
|---|---|
| SDK 客户端生命周期 | `client()`(165), `invalidateClient()`(190), `timeoutSeconds`(1382), 字段 `client/clientKey/clientBase`(148-150) |
| 节点选择 | `selfId`(201), `manualNodes`(207), `resolveNode`(212), `resolveBorrow`(219), `countTokens`(232) |
| 提示词组装 | `systemPrompt`(313), `composeSystemPrompt`(322), `systemPromptOf`(330), `revisionExtra`(301), `UserTurn`(349) |
| 拍照轮次构造 | `sendPhoto` 重载(361-398), `photoHistoryText`(443), `photoGuardMessage`(459/464), `buildTextOnlyPhotoMessage`(479), `buildPhotoMessage`(494), `DEGRADED_PHOTO_PREFIX`(472) |
| 会话编排 | `converse`(264), `revisePlan`(285), `submit`(514), `run`(673), `attempt`(719), `wrap`(596), `startBorrowed`(578), `localStartable`(563), `Dead`(664) |
| 请求装配 | `buildRequest`(881), `toSdkTool`(903), `ToolCall`/`RoundResult`(956/960), `streamRound`(967), `BlockBuilder`(1069), `jsonValue/serializeInput/capResult/trimHistoryPrefix/approxChars/finish`(1090-1158) |
| 流读取与卡死检测 | `NodeStalled`(1159), `openStream`(1183), `firstByteWatch`(1303), `nowOrNull`(1256), `closeQuietly`(1265), `ioReason/isTimeout/ioMessage`(1355-1426), `queueWatcher/stopWatcher/purgeWatchers`(1426-1483) |
| `ChatHandle` 实现 | `Request`(1560) |
| 回调接口 | `Listener`(102, 74 方法) |

拆分后（新增 7 个同包类 + 保留壳）：

| 新类 | 职责边界（一句话） | 承接的方法 |
|---|---|---|
| `core/AnthropicTransport` | 管理 Anthropic SDK 客户端实例与其失效重建、超时。 | `client`, `invalidateClient`, `timeoutSeconds` + client 字段 |
| `core/NodeRouting` | 从节点状态里选出可用节点（本地/借用）。 | `selfId`,`manualNodes`,`resolveNode`,`resolveBorrow`,`countTokens` |
| `core/PromptComposer` | 把历史/照片/额外系统提示装配成 system prompt。 | `systemPrompt`,`composeSystemPrompt`,`systemPromptOf`,`revisionExtra`,`UserTurn` |
| `core/PhotoTurnBuilder` | 把一次拍照请求装配成 `MessageParam`（含降级文案）。 | `sendPhoto` 重载、`photoHistoryText`、`photoGuardMessage`、`buildText*`、`buildPhotoMessage`、`DEGRADED_PHOTO_PREFIX` |
| `core/ConversationRunner` | 跑一条对话/改计划：提交、失败重试、借用节点、收尾。 | `converse`,`revisePlan`,`submit`,`run`,`attempt`,`wrap`,`startBorrowed`,`localStartable`,`Dead` |
| `core/RequestAssembler` | 把一次轮次装配成 SDK 请求并跑流式轮，收集工具调用。 | `buildRequest`,`toSdkTool`,`ToolCall`/`RoundResult`,`streamRound`,`BlockBuilder`,`jsonValue` 等 |
| `core/StreamPump` | 打开流、看首字节/队首超时、卡死判定与收尾。 | `NodeStalled`,`openStream`,`firstByteWatch`,`nowOrNull`,`closeQuietly`,`io*`,`queueWatcher`,`stopWatcher`,`purgeWatchers` |
| `core/YumoAiClient`（保留壳） | 只做字段 + `Listener` + 公开静态方法委托 + `Request`。 | 公开 static 方法体改一行委托 |

协作：`YumoAiClient.chat/…` → `ConversationRunner.submit` → `NodeRouting.resolveNode` → `AnthropicTransport.client` → `StreamPump.openStream` 循环 → `RequestAssembler.streamRound` → 回填 `Request`(`ChatHandle`)。`PromptComposer`/`PhotoTurnBuilder` 在装配阶段被 `ConversationRunner` 调用。

公开面处理：`YumoAiClient` 的全部 `public static`（`invalidateClient`/`resolveNode`/`countTokens`/`cancel`/`converse`/`revisePlan`/`sendPhoto`×3/`photoGuardMessage`×2）与 `public static final` 常量、`public class Request` **签名不变**，实现改委托。**对 worldbox 零影响、对 `YumoAiUi`/`command` 调用点零影响。**

验收：`audit [7]` 里 `YumoAiClient.java` 行数降到 **<600**（预期 ~250-350：字段 + Listener + 委托 + Request）；`god-class-count` 递减；`audit [4]` 的 `internal-pkg-leak-count` 仍为 10（门面没动）；云端构建 + 现有单测全绿。

### 4.2 `ui/YumoAiUi.java`（1486 行）→ 界面拆分

现状职责分区：

| 职责 | 代表方法（行） |
|---|---|
| 聊天状态/回调 | 字段 94-104；`noteUserSent/noteDelta/noteFinished/noteFailed/notePhotoDegraded/noteStartupFailed/noteQueued/noteHistoryCleared/resetChatState`(342-445) |
| 计划面板 | `showPlan`,`confirmCurrentPlan`,`cancelCurrentPlan`,`submitPlanRevision`,`openPlanDetail`,`captureChatDraft`,`restoreChatDraft`,`renderPlanCard`(470-636) |
| 开关/配置页 | `isBusy`,`openChat`,`closeChat`,`isChatOpen`,`openConfigScreen`,`openConfig`,`runOnClientThread`(636-732) |
| HUD | `setHudVisible`…`hudLines`(732-1024) + HUD 字段 155-179 |
| 聊天文档渲染 | `chatDoc`,`renderChatNow`,`bindChatDocument`,`onChatScreenGone`,`sendFromInput`,`renderChat`,`rebuildLog`,`bubbleSizing`,`photoSizing`,`trimForForm`,`displayText`,`oneLine` 等(1024-1415) |
| 客户端 tick/登录事件 | `onClientTick`,`onLoggingIn`,`onLoggingOut`,`ensurePages`(222-342) |
| 工具调用日志胶水 | `toolRecordObserver`,`toolCallLog`(144-155) |
| Chat 屏 | 内部类 `ChatScreen`(1415) |

拆分后（新增 5 个同包类 + 保留壳）：

| 新类 | 职责边界 | 承接 |
|---|---|---|
| `ui/HudController` | 维护 HUD 的创建/定位/渲染/显隐与统计。 | 全部 `hud*` + HUD 字段 |
| `ui/ChatTranscriptView` | 把历史快照渲染成聊天气泡（含换行/图片尺寸）。 | `chatDoc`,`renderChat`…`oneLine`,`bubbleSizing`,`photoSizing` |
| `ui/PlanPanelController` | 计划卡片与详情页的展示/确认/取消/修订。 | `showPlan`…`renderPlanCard`,`capture/restoreChatDraft` |
| `ui/ChatSessionController` | 维护单次对话的即时状态（进行中/增量/失败提示/输入草稿）。 | `note*`,`resetChatState`,`isBusy`,`onClientTick`,`onLoggingIn/Out` |
| `ui/UiPages` | 面板/配置页的打开关闭、页面资源就绪、客户端线程切换、`ChatScreen`。 | `ensurePages`,`openChat/closeChat/isChatOpen`,`openConfig*`,`runOnClientThread`,`ChatScreen` |
| `ui/YumoAiUi`（保留壳） | 公开静态方法委托 + `toolRecordObserver/toolCallLog` 转发。 | 公开 static 改一行委托 |

协作：`YumoAiUi.onClientTick`（保留壳）→ `ChatSessionController` 拉 `YumoAiClient`/`YumoAiRuntime` 状态 → `ChatTranscriptView` 渲染 → `HudController` 更新 HUD；`PlanPanelController` 处理计划事件；`UiPages` 管视图生命周期。`ToolCallLog` 仍单独存在（已是 267 行，不在巨型类内）。

公开面处理：`YumoAiUi` 被 `command`、`client/YumoAiClientSetup`、`client/photo`、门面调用（`noteFailed`/`noteDelta`/`openChat`/`setHudVisible`/`toolCallLog` 等）。**全部公开静态方法保留、改委托**，`ChatScreen` 公开嵌套类保留（可移入 `UiPages` 但保持可访问名）。零调用点改动。

验收：`YumoAiUi.java` 降到 **<600**；`god-class-count` 递减；`audit [4]` 的 `ui` 内部泄漏不变（`YumoAiUi` 仍 import core/config/api 属正常，非公开面文件）；云端构建 + 单测全绿。

### 4.3 `core/YumoAiRuntime.java`（1011 行）→ 引擎进程管理拆分

现状职责分区：

| 职责 | 代表方法（行） |
|---|---|
| 路径/布局 | `home`,`gameDir`,`modelsDir`,`engineExe`,`layout`,`modelPath`,`mmprojPath`(106-157) |
| 模型命名 | `launchStamp`,`resolveModelName`,`modelAlias`,`listModels`(157-217) |
| 状态视图 | `state`,`stateText`,`missingText`,`lastError`,`port`,`baseUrl`,`shareHost`,`nodeKey`,`modelIdentity`,`uptimeSeconds`(217-325) |
| 启动/健康 | `ensureStarted`,`doStart`,`waitHealthy`,`selfCheck`,`flushReady`,`missingMessage`,`fail`(325-625) |
| 停止/空闲 | `shutdown`,`close`,`restart`,`tickIdle`,`beginRequest`,`endRequest`,`idleStopped`,`wakeIfIdleStopped`,`killTree`(625-759) |
| 页面资源解包 | `pagesDir`,`extractPages`,`syncResource`,`readResourceBytes`,`sha1`,`toHex`,`copyResource`,`readTextResource`,`readTextFile`,`PAGE_FILES`,`VERSION_FILE`(759-896) |
| HTTP/工具 | `http`,`pickPort`,`workerThreads`,`tail`,`brief`,`shorten`,`quote`,`onClient`,`appendLog`,`logFile`(896-1011) |

拆分后（新增 6 个同包类 + 保留壳）：

| 新类 | 职责边界 | 承接 |
|---|---|---|
| `core/EngineHome` | 引擎目录/模型路径/布局解析。 | `home`…`mmprojPath`,`layout`,`pagesDir` |
| `core/EngineModelCatalog` | 模型别名解析与列表。 | `launchStamp`,`resolveModelName`,`modelAlias`,`listModels` |
| `core/EngineProcessController` | 进程启动/健康检查/自我检查/停止/重启。 | `ensureStarted`,`doStart`,`waitHealthy`,`selfCheck`,`flushReady`,`fail`,`shutdown`,`close`,`restart`,`killTree` + 进程/状态字段 |
| `core/EngineIdleController` | 空闲自停与请求计数（可复用现有 `EngineIdleTracker`）。 | `tickIdle`,`beginRequest`,`endRequest`,`idleStopped`,`wakeIfIdleStopped` |
| `core/PagesExtractor` | 从 jar 资源同步/解包页面文件（含 sha1 增量）。 | `extractPages`,`syncResource`,`readResourceBytes`,`sha1`,`toHex`,`copyResource`,`readTextResource`,`readTextFile` |
| `core/EngineStatusView` | 只读状态快照（state/port/key/identity 等）。 | `state`…`uptimeSeconds`,`sizeOrZero` |
| `core/RuntimeLog` | HTTP 客户端/端口/线程数/日志尾/文案工具。 | `http`,`pickPort`,`workerThreads`,`tail`,`brief`,`shorten`,`quote`,`onClient`,`appendLog`,`logFile` |
| `core/YumoAiRuntime`（保留壳） | 公开静态方法委托。 | 公开 static 改一行委托 |

协作：`EngineProcessController` 启动时用 `EngineHome` 定位、`EngineModelCatalog` 定模型、`PagesExtractor` 解包页面；运行期 `EngineIdleController` 每 tick 判空闲；`EngineStatusView` 给 `ClientNodeTable`/`ui`/`command` 读 `state/port/nodeKey/modelIdentity`。

公开面处理：`YumoAiRuntime` 的公开静态方法被 `client/ClientNodeTable`、`ui/YumoAiUi`、`ui/YumoAiConfigScreen`、`command/YumoAiCommands`、`client/YumoAiClientSetup`、门面大量调用。**全部保留、改委托**，零调用点改动。

验收：`YumoAiRuntime.java` 降到 **<600**；`god-class-count(>=600)=0`（三类全部达标）；云端构建 + 单测全绿。

## 5. 总路线图（顺序 / 并行 / 禁并行文件）

### 5.1 顺序

串行脊柱（P1-3 四个破环 + 可选纯数据）：

```
PR1 config叶 → PR2 载荷下沉 → PR3 client.photo↛ui → PR4 command↛client → (PR5 纯数据→model)
```

- PR1 必须最先：`server/YumoAiServerEvents.java` 同时被 PR1、PR2 改，串行。
- PR4 与 PR1-3 无直接依赖，但为让 audit 数字好读，排在 PR3 后。
- PR5 动 `core` 多处 import，必须排在 PR1-4 后（那时包图已稳），且在 P2 之前（给 P2-A 让路）。

P2 三个类拆分（在 PR5 之后）：

```
P2-A YumoAiClient(core)  ∥  P2-B YumoAiUi(ui)  ∥  P2-C YumoAiRuntime(core)
```

- 三者互不改对方文件（都保留公开静态委托壳，外部调用点不动）；`P2-A` 与 `P2-C` 同在 `core` 但改的是不同文件、新增不同文件，可并行。
- `P2-B` 必须晚于 PR3（都碰 `ui`/`client.photo` 边界）。

### 5.2 不能并行编辑的文件（硬约束）

| 文件 | 冲突的 PR | 处理 |
|---|---|---|
| `server/YumoAiServerEvents.java` | PR1, PR2 | 串行（PR2 在 PR1 后 rebase） |
| `ui/YumoAiUi.java` | PR3, P2-B | 串行（P2-B 在 PR3 后） |
| `core/YumoAiClient.java` | P2-A | 独占 |
| `core/YumoAiRuntime.java` | P2-C | 独占 |
| `command/YumoAiCommands.java` | PR4 | 独占 |
| `client/photo/PhotoModeClient.java` | PR3 | 独占 |
| `YumoAi.java` / `api/*` / 根公开面 | **不许改** | 全程冻结；唯一例外：PR2 在 `YumoAiMod.java:32` 改一行 javadoc `{@link}`（不涉代码/公开面） |

## 6. 验收汇总表（audit `--commits 200` 期望读数）

每个 PR 合并后，`python scripts/interface-audit/audit.py --commits 200` 应看到：

| 阶段 | `cycle-groups-without-root-facade` | 关键行/环变化 | 巨型类 |
|---|---|---|---|
| 现状 | 1 | `config out=1 in=6 depends server`；大环含全部 8 包 | 1600 / 1486 / 1011，count=3 |
| PR1 | 2（1 大环裂成 2 小环） | `config out→0 depends 空`；`server depends` 去 `config`；CYCLE 不再含 `config`/`core` | 不变 |
| PR2 | 2 | 出现 `net.protocol out=1 in=3 depends core`；`client`/`server depends` 去 `net`；CYCLE 只剩 `client<->command`、`client.photo<->ui` | 不变 |
| PR3 | 1 | `client.photo` 去 `ui`；CYCLE 只剩 `client<->command` | 不变 |
| PR4 | **0** | `command` 去 `client`；**无 CYCLE（inner）** | 不变 |
| PR5（可选） | 0（不退化） | 出现 `model` L0 叶；`core in 7→5` | 不变 |
| P2-A/B/C | 0 | 包图不变（新类同包） | `god-class-count(>=600)` **3→0**，三文件均 <600 |

> **说明**：`cycle-groups`（含 root 门面）在 P1-3 后仍为 **1**——`<root>` 与 `core/client/net/server/ui/command/client.photo` 因门面 import 与 `YumoAiMod.LOGGER` 互指，属 **P1-2（门面拆分）** 范围。本设计验收只看 `cycle-groups-without-root-facade`。若将来做 P1-2，把 `YumoAiMod.LOGGER` 抽到 `log` 叶、门面按能力拆接口后，这个数才可能归零。

## 7. worldbox 影响面（YUMOAI_REF 钉的 sha）

worldbox 通过 `YUMOAI_REF` 钉 yumoai 的 sha，消费的是**公开契约类型**（上一轮 `core-decouple.md` 口径 7 类）：
`YumoAi`、`ChatTurn`、`ContextSource`、`PhotoAim`（root）＋ `api.ApiPlan`、`api.ApiTool`、`api.ApiToolObserver`、`api.ApiToolReply`（api）＋ `ChatCallbacks`、`ChatHandle`、`ContextProvider`。

| 阶段 | 是否碰 worldbox 用到的类型 | 说明 |
|---|---|---|
| PR1 | 否 | 迁移 `config/YumoAiServerConfig`（非契约，内部配置） |
| PR2 | 否 | 迁移 `net` payload（内部协议） |
| PR3 | **可能** | 若选方案 2，给 `ChatCallbacks` **新增一个 default 方法**——追加、不破坏实现；worldbox 现有匿名实现照常编译。**不改既有方法** |
| PR4 | 否 | `command` 内部改数据源 |
| PR5 | 否 | 迁移纯数据（`NodeEntry` 等，非契约） |
| P2-A/B/C | 否 | 只拆内部类，保留 `YumoAiClient`/`YumoAiUi`/`YumoAiRuntime` 公开静态签名；`YumoAi` 门面零改动 |

**额外提醒（已发生、非本轮引入）**：`PR #43 api-contract-wall` 已把 `plan.AiPlan`→`api.ApiPlan`、`tool.AiTool`→`api.ApiTool` 并把 `plan`/`tool` 旧包删除。若 worldbox 钉的是该 PR **之前**的 sha，把 `YUMOAI_REF` 升到含本轮改动的 sha 时，worldbox 必须同步把 `plan.AiPlan`/`tool.AiTool`/`tool.ToolObserver`/`tool.ToolReply` 换成对应的 `api.Api*`。**本轮 P1-3/P2 自身不再动这些契约类型。**

## 8. 风险与回滚点

- **公开面唯一风险点 = PR3 方案 2**：只允许给 `ChatCallbacks` 追加 `default` 方法；一旦改成抽象方法就破 worldbox。评审时重点看这一处 diff。
- **PR5 造环风险**：`model` 必须零出边（不 import `core`），否则把叶子变成新环源。合并前用 audit 确认 `cycle-groups-without-root-facade` 仍为 0。
- **PR1 启动期风险**：`ModConfig.Type.SERVER` 注册的 FQN 漏改会在启动 NPE；用云端 `runClient`/单测兜。
- **P2 行为回归风险**：纯搬移 + 委托，理论等价；但 `YumoAiClient` 流式/超时路径最脆弱，P2-A 必须跑现有单测 + 云端构建。
- **回滚粒度**：每个 PR 独立可 revert；P2-A/B/C 互不依赖，单个失败不影响另两个。
- **不并行的文件**见 §5.2；`YumoAi.java` 与契约类型任何一步都不许动。

---

## 附录 A：`python scripts/interface-audit/audit.py --commits 200` 真实输出（基线 main = 1b5e092）

（下列为本次复跑原文，未做二次汇总。）

```
yumoai interface audit | java files=74 | public api files=12 | git window=200 commits

========================================================================
[1] 公开类型按包分布（public class/interface/record/enum 计数）
========================================================================
package                                       files  public types
<root>                                            8             9
api                                               7             6
client                                            4             4
client.photo                                      5             9
command                                           2             2
config                                            3             4
core                                             20            34
net                                               6             5
plan                                              1             1
server                                            2             3
ui                                               16            24

========================================================================
[2] 公开面类型清单（api/package-info.java 声明的公开面）
========================================================================
file                                                  lines  pub methods
com/yumo233/yumoai/ChatCallbacks.java                    80            0
com/yumo233/yumoai/ChatTurn.java                         47            4
com/yumo233/yumoai/ContextSource.java                    57            0
com/yumo233/yumoai/PhotoAim.java                         51            5
com/yumo233/yumoai/YumoAi.java                          521           36
com/yumo233/yumoai/api/ApiPlan.java                     168            2
com/yumo233/yumoai/api/ApiPlanListener.java              15            0
com/yumo233/yumoai/api/ApiTool.java                      58            0
com/yumo233/yumoai/api/ApiToolObserver.java              31            0
com/yumo233/yumoai/api/ApiToolReply.java                 27            0
com/yumo233/yumoai/api/AuiPaths.java                     15            0
com/yumo233/yumoai/api/package-info.java                 19            0
TOTAL                                                                 47

========================================================================
[3] 外部库类型泄漏扫描：公开面文件里出现的非本模组 import
========================================================================
LEAK  com/yumo233/yumoai/YumoAi.java:20  NeoForge 类型  net.neoforged.fml.loading.FMLEnvironment
OTHER com/yumo233/yumoai/api/ApiPlan.java:6  com.google.gson.Gson
OTHER com/yumo233/yumoai/api/ApiPlan.java:7  com.google.gson.GsonBuilder
OTHER com/yumo233/yumoai/api/ApiPlan.java:8  com.google.gson.JsonArray
OTHER com/yumo233/yumoai/api/ApiPlan.java:9  com.google.gson.JsonElement
OTHER com/yumo233/yumoai/api/ApiPlan.java:10  com.google.gson.JsonObject
OTHER com/yumo233/yumoai/api/ApiPlan.java:11  com.google.gson.JsonParser
OTHER com/yumo233/yumoai/api/ApiPlan.java:12  com.google.gson.JsonPrimitive
external-leak-count=1

========================================================================
[4] 内部包泄漏到公开面：公开面文件中 import 的自身包 + public 声明行引用
========================================================================
IMPORT com/yumo233/yumoai/YumoAi.java:6  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.PhotoStore
IMPORT com/yumo233/yumoai/YumoAi.java:7  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiClient
IMPORT com/yumo233/yumoai/YumoAi.java:8  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiRuntime
IMPORT com/yumo233/yumoai/YumoAi.java:9  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiScreenshot
IMPORT com/yumo233/yumoai/YumoAi.java:10  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiSession
IMPORT com/yumo233/yumoai/YumoAi.java:11  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiTools
IMPORT com/yumo233/yumoai/YumoAi.java:12  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.VisionCapability
IMPORT com/yumo233/yumoai/YumoAi.java:13  internal pkg com.yumo233.yumoai.config  <- com.yumo233.yumoai.config.YumoAiConfig
IMPORT com/yumo233/yumoai/YumoAi.java:18  internal pkg com.yumo233.yumoai.ui  <- com.yumo233.yumoai.ui.YumoAiUi
IMPORT com/yumo233/yumoai/api/ApiPlan.java:13  internal pkg com.yumo233.yumoai.plan  <- com.yumo233.yumoai.plan.PlanText
internal-pkg-leak-count=10

========================================================================
[5] 接口稳定性：公开面文件近 200 次提交的改动频率
========================================================================
file                                            touched  sig-changed   refs
com/yumo233/yumoai/YumoAi.java                       69           18     22
com/yumo233/yumoai/api/package-info.java             11            0      0
com/yumo233/yumoai/ChatCallbacks.java                 6            1      4
com/yumo233/yumoai/api/ApiPlan.java                   6            1      0
com/yumo233/yumoai/api/ApiPlanListener.java           6            1      0
com/yumo233/yumoai/ChatTurn.java                      3            1      9
com/yumo233/yumoai/ContextSource.java                 3            1      7
com/yumo233/yumoai/PhotoAim.java                      3            1      9
com/yumo233/yumoai/api/ApiTool.java                   3            1      0
com/yumo233/yumoai/api/ApiToolObserver.java           3            1      0
com/yumo233/yumoai/api/ApiToolReply.java              3            1      0
com/yumo233/yumoai/api/AuiPaths.java                  3            1      0

com/yumo233/yumoai/YumoAi.java 近 200 次提交里新增的 public 成员行（按提交次数倒序，最多 14 条）:
  x2  public static void registerTool(com.yumo233.yumoai.api.ApiTool tool) {
  x2  public static void setPlanConfirmHandler(Consumer<AiPlan> handler) {
  x1  public String description() {
  x1  public String humanLabel() {
  x1  public String inputSchemaJson() {
  x1  public String name() {
  x1  public boolean isCancelled() {
  x1  public boolean isDone() {
  x1  public final class YumoAi {
  x1  public static ChatHandle chat(String userMessage, ChatCallbacks callbacks) {
  x1  public static ChatHandle revisePlan(String instruction, String planJson) {
  x1  public static ChatHandle sendPhoto(String text, byte[] png, String extraContext, ChatCallbacks callbacks) {
  x1  public static ChatHandle sendPhoto(String text, byte[] png, String extraContext, PhotoAim aim,
  x1  public static String currentNodeText() {

========================================================================
[6] 包级依赖图（import 推导）与循环依赖
========================================================================
package                   out   in  depends on
<root>                      5    7  api client config core ui
core                        4    7  <root> api config core.NodeStatus
config                      1    6  server
api                         1    4  plan
ui                          5    4  <root> api client.photo config core
client                      7    3  <root> client.photo command config core net ui
client.photo                3    2  <root> core ui
net                         4    2  <root> client core server
server                      4    2  <root> config core net
command                     6    1  <root> api client config core ui
cycle-groups=1
CYCLE  <root> <-> client <-> client.photo <-> command <-> config <-> core <-> net <-> server <-> ui
cycle-groups-without-root-facade=1
CYCLE  client <-> client.photo <-> command <-> config <-> core <-> net <-> server <-> ui

========================================================================
[7] 超大单类（>=600 行）
========================================================================
  1600 lines  com/yumo233/yumoai/core/YumoAiClient.java
  1486 lines  com/yumo233/yumoai/ui/YumoAiUi.java
  1011 lines  com/yumo233/yumoai/core/YumoAiRuntime.java
god-class-count(>=600)=3

========================================================================
[8] 接口实现数（加一个抽象方法要改几处）
========================================================================
interface                 declared in                                    abstract default impls
ChatHandle                com/yumo233/yumoai/ChatHandle.java                    3       0     2
                            - com/yumo233/yumoai/YumoAi.java
                            - com/yumo233/yumoai/core/YumoAiClient.java
ApiTool                   com/yumo233/yumoai/api/ApiTool.java                   4       1     1
                            - com/yumo233/yumoai/core/YumoAiTools.java
ApiToolObserver           com/yumo233/yumoai/api/ApiToolObserver.java           2       0     1
                            - com/yumo233/yumoai/ui/ToolCallLog.java
Listener                  com/yumo233/yumoai/core/YumoAiClient.java            74       3     0
Health                    com/yumo233/yumoai/core/NodeSelector.java            24       0     0
AnchorSource              com/yumo233/yumoai/ui/ToolCallLog.java               22       1     0
Policy                    com/yumo233/yumoai/server/NodeRegistry.java          22       0     0
TokenCounter              com/yumo233/yumoai/core/YumoAiHistory.java           18       0     0
Fetcher                   com/yumo233/yumoai/core/VisionCapability.java        13       0     0
Measurer                  com/yumo233/yumoai/ui/BubbleSizing.java              10       0     0
Source                    com/yumo233/yumoai/ui/PhotoSizing.java               10       0     0
Shooter                   com/yumo233/yumoai/client/photo/PhotoCapture.java        3       0     0
ApiToolReply              com/yumo233/yumoai/api/ApiToolReply.java              2       0     0
ContextSource             com/yumo233/yumoai/ContextSource.java                 2       1     0
ApiPlanListener           com/yumo233/yumoai/api/ApiPlanListener.java           1       0     0
ContextProvider           com/yumo233/yumoai/ContextProvider.java               1       0     0
ChatCallbacks             com/yumo233/yumoai/ChatCallbacks.java                 0       6     0

========================================================================
[9] 消费端：worldbox 里 import com.yumo233.yumoai 的地方
========================================================================
SKIPPED: gh search code 无结果（本机 token scopes: gist/read:org/repo/workflow，
         代码搜索索引未覆盖私有仓库），按任务约定跳过消费端计数
```

## 附录 B：复核命令

```
python scripts/interface-audit/audit.py --commits 200
python scripts/interface-audit/audit.py --commits 400
# 只看包依赖与环
python scripts/interface-audit/audit.py --commits 200 | sed -n '/\[6\]/,/\[7\]/p'
# 只看巨型类
python scripts/interface-audit/audit.py --commits 200 | sed -n '/\[7\]/,/\[8\]/p'
```
