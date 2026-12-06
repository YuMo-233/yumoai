# 多人共享推理：服务端节点表 + 借算力（Item #60）

> 仓库：`YuMo-233/yumoai` ／ worktree `C:\Users\Administrator\orca\workspaces\yumoai\sabrefish`
> 分支：`YuMo-233/yumo-item60-shared-inference`（基于 `main` 2e14336，Item #59 已在内）
> 采样：2026-12-05，Windows 11 + Git Bash + JDK 21
> 环境：Minecraft 1.21.1 / NeoForge 21.1.268 / ModDevGradle 2.0.149
> 依赖：ApricityUI 1.3.2（客户端必需）、anthropic-java 3.16.0（jarJar 内嵌）

## 一句话

一个玩家开着的 llama-server，可以被同一台服务器上别的玩家借用：服务端只维护一张「谁有算力」的节点表，
客户端自己决定连本机还是连谁，借用对聊天 API 完全透明。

## 怎么用

- 想共享自己的显卡：配置里 `[share] enabled = true`（Item #59 已按硬件给默认值），进服后别的玩家就能借。
  共享复用同一个 llama-server 进程，`--host 0.0.0.0` + `--api-key` + `--parallel <槽数>`，不额外占显存。
- 自己机器起不来引擎 / 没装模型：什么都不用配，进服后客户端会自动挑一个模型一致、延迟最低的节点。
- 想手动指定节点：`[share] manualNodes = ["192.168.1.7:11434|密钥|模型标识"]`，一行一个。
- 想看现在跑在哪：HUD 左下角那行会显示 `AI 跑在：本机 / 玩家X / 手动节点 / 暂无可用算力`，
  敲 `/yumoai node` 能看到本机共享状态、当前选中节点、整张节点表。
- 服务端管理员：`config/yumoai-server.toml` 的 `[net]` 四项——`enabled`（关掉整张表）、
  `allowBorrow`（允许看到别人的算力）、`tableRefreshSeconds`（广播间隔，默认 5）、
  `shareVisibleToAll`（关掉就只对 OP 可见）。

## 1. 这次加了什么

| 层 | 文件 | 干什么 |
|---|---|---|
| 模型标识 | `core/ModelIdentity.java` | `文件名\|字节数\|短哈希`，短哈希是头尾各 4 MiB 的 SHA-256 前 8 字节；缓存进 `config/yumoai-model.id`，命中就不重读文件 |
| 网络协议 | `net/NodeEntry.java`、`net/NodePayloads.java`、`net/NodeAnnouncePayload.java`、`net/NodeTablePayload.java`、`net/NodeQueryPayload.java`、`net/YumoAiNetwork.java` | 上报 / 下发 / 索要三种包，协议版本 `VERSION = 2`（Item #59 时代是 1） |
| 服务端 | `server/NodeRegistry.java`、`server/YumoAiServerEvents.java`、`config/YumoAiServerConfig.java` | 节点表数据结构（纯 Java，无 MC 依赖）+ 事件接线 + `ModConfig.Type.SERVER` 四项 |
| 客户端选点 | `client/NodeSelector.java`、`client/NodeStatus.java`、`client/ClientNodeTable.java` | 四级选法 + 打码后的节点描述 + 本地缓存的节点表 |
| 密钥 | `core/NodeKey.java` | 32 位 hex，存 `config/yumoai-node.key`（首次启动生成，Windows 上不设 POSIX 权限） |
| 接线 | `core/YumoAiRuntime.java`、`core/YumoAiClient.java`、`ui/YumoAiUi.java`、`command/YumoAiCommands.java`、`YumoAiMod.java`、`YumoAi.java` | 引擎参数、请求发到哪个 baseUrl、HUD 文案、`/yumoai node`、服务端加载 |

共享时 `doStart()` 拼出来的命令行（日志原文，密钥已打码）：

```
llama-server.exe -m <...>\Qwen3.5-4B-Q4_K_M.gguf --host 0.0.0.0 --port 25612 --api-key 201a****
  --parallel 2 -c 8192 -ngl 99 -t 10 -a Qwen3.5-4B-Q4_K_M --no-webui -fa on --no-context-shift -rea off
```

不共享时 `--host 127.0.0.1`、`--parallel 1`。端口仍是 `engine.port`，一个进程两种身份。

选点四级（`NodeSelector.pick`）：

1. 本机 `READY` → `LOCAL`
2. 节点表里 `borrowable` + 模型标识一致 + `/health` 探得通，取 rtt 最低 → `REMOTE`
3. `share.manualNodes` 里同样条件 → `MANUAL`
4. 都没有 → `NONE`（聊天直接报「暂无可用算力」，不拿小模型兜底）

## 2. 门禁结果

N1–N14 的原文与复跑命令见 `GATES.md` 的「多人共享推理门禁（Item #60）」一节。汇总：

| 门禁 | 结果 | 证据 |
|---|---|---|
| N1 `NodeRegistry` | 绿 | `NodeRegistryTest` 8 例；另有 `NodeFlowTest` 覆盖「payload 谎称别人 UUID 不采信」 |
| N2 `NodeSelector` | 绿 | `NodeSelectorTest` 12 例 |
| N3 `ModelIdentity` | 绿 | `ModelIdentityTest` 6 例，含「缓存命中时 `hashReads() == 0`」 |
| N4 payload roundtrip | 绿 | `PayloadCodecTest` 8 例，含中文玩家名「郁子酱」 |
| N5 专用服务器 + 客户端 | 绿 | 服务端日志 `NodeAnnounce：玩家=Dev 共享=true 地址=0.0.0.0:25612 槽=2 模型=Qwen3.5-4B-Q4_K_M.gguf\|2740937888\|e0e25a7e0ef435b0 key=201a****`，客户端 `/yumoai node` 看得到这条 |
| N6 `share.enabled=false` | 绿 | 改配置重启客户端 → `NodeAnnounce：玩家=Dev 共享=false 地址=-:0 模型=unknown key=****` |
| N7 下线移除 | 绿 | `Dev left the game` 后紧跟 `节点下线：380df991-…`，即时移除，不等 5 秒 |
| N8 借手动节点聊天 | 绿 | `baseUrl=http://127.0.0.1:11437（超时 60 秒）`，AI 气泡回真内容，HUD 显示 `AI 跑在：手动节点` |
| N9 modelId 改错 | 绿 | 末位 `…b0`→`…b1`，`/yumoai node` 出 `暂无可用算力` |
| N10 api-key 改错 | 绿 | 聊天红框 `引擎拒绝了请求（HTTP 401）…`，客户端不崩；`grep -c "wrong-key" latest.log` = 0，`grep -c "testkey"` = 0 |
| N11 排队与超时 | 绿 | 槽满第 8 秒状态行 `节点忙，排队中`；第 60 秒红框 `节点排队超时，换一个节点或稍后再试` |
| N12 不回退 | 绿 | `build` / `runData` SUCCESSFUL，`META-INF/jarjar/` 26 条 |
| N13 单人 | 绿 | 单人存档里 `/yumoai node` 显示 `AI 跑在：本机`，聊天正常 |
| N14 HUD / 设置页 | 绿 | HUD 三行日志 + `AI 跑在：本机｜按 V 说话`；`/yumoai config` 页面与 C1–C5 一致 |

单测汇总：`./gradlew test` → **56 tests / 4 skipped / 0 failures**。
4 个 skipped 是 `ManualNodeE2ETest`（需要真 llama-server，默认用 Assumptions 跳过）；
带上 `YUMOAI_E2E_MODEL` 环境变量单独跑时 N8/N9/N10/N11 四条全 PASSED。

## 3. 实测踩出来的三个真 bug

这三个都是「单测绿、一上真机就炸」的类型，记下来给以后省时间。

### 3.1 `CustomPacketPayload.createType` 不接受带命名空间的字符串

第一次 `./gradlew runServer` 直接 Failed to start：

```
Caused by: net.minecraft.ResourceLocationException:
  Non [a-z0-9/._-] character in path of location: minecraft:yumoai:node_announce
    at com.yumo233.yumoai.net.NodeAnnouncePayload.<clinit>(NodeAnnouncePayload.java:15)
```

`createType(String)` 内部是 `new Type<>(ResourceLocation.withDefaultNamespace(id))`，
会把整串当 path 再补 `minecraft:` 前缀，于是 `"yumoai:node_announce"` 变成
`minecraft:yumoai:node_announce`，冒号非法。改成自己 new 一个 Type：

```java
static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> type(String path) {
    return new CustomPacketPayload.Type<>(id(path));   // id() = fromNamespaceAndPath("yumoai", path)
}
```

### 3.2 匿名 `Policy` 里裸写同名方法 = 无限递归

第一个玩家进服的瞬间专用服务器 `StackOverflowError` 崩掉：

```
java.lang.StackOverflowError: null
  at TRANSFORMER/yumoai@1.0.2/com.yumo233.yumoai.config.YumoAiServerConfig$1.shareVisibleToAll
```

`policy()` 返回的匿名类里三个方法写的是 `return allowBorrow();` / `return shareVisibleToAll();` /
`return netEnabled();`，前两个在匿名类作用域内解析到 **Policy 自己的同名抽象方法**，自己调自己。
改成显式 `YumoAiServerConfig.xxx()`。

### 3.3 手动节点的 modelId 被 `split("\\|")` 切碎

`NodeSelectorTest` 里「手动节点模型标识不一致也跳过」首跑 FAILED，暴露的是 `ManualNode.parse`
的解析 bug：模型标识本身就是 `文件名|字节数|哈希`，里面带 `|`，无限 split 会把第三段切掉，
于是手动节点永远匹配不上模型。改成 `split("\\|", 3)`。

### 3.4 SDK 默认重试把 60 秒拖成 180 秒

排队超时实测 02:49:10 发请求、02:52:11 才报错——`AnthropicOkHttpClient` 默认 `maxRetries=2`，
失败一次等满 60 秒再重试两轮。加 `.maxRetries(0)` 后正好 60 秒。

## 4. 与工单文字的偏差

- 工单写「60 秒无响应报错 `node_timeout`，界面显示『节点排队超时，换一个节点或稍后再试』」——
  文案照做，但内部没有一个叫 `node_timeout` 的枚举/错误码：`YumoAiClient.isTimeout()` 逐层查 cause 里的
  `HttpTimeoutException` / `SocketTimeoutException` / `InterruptedIOException`，命中就换成这句中文。
  `ChatCallbacks.onError` 对外只给中文，没给错误码的口子，所以没造一个假枚举。
- 工单写 5 秒后状态「已连接，排队中」，实现用「节点忙，排队中」（`NodeSelector.queueText`）。
  意思一样，字数少两个字，HUD 一行放得下。
- 工单 N2 写「无可用时返回 null」，实现返回 `NodeStatus.NONE`（`source() == NONE`）——
  调用方少一层判空，`NodeStatus.NONE.hudText()` 直接就是「暂无可用算力」。
- 分支名：工单写 `YuMo/yumoai-node-sharing`，本次按派单要求在自己 worktree 的
  `YuMo-233/yumo-item60-shared-inference` 上提交，PR 时再从它拉。

## 5. 已知边界

- 节点表只认「同一台 MC 服务器上的玩家」。跨服务器、局域网直连发现都不做（ADR 决定②：不做 UDP 广播）。
- 密钥经 MC 通道明文下发，服务端日志里只有前 4 位；但同一局域网的抓包能看到全量。
- 一台节点的槽位是真抢显存的：`--parallel 2` 在 6 GB 卡上跑 8K 上下文，两个并发请求会明显变慢。
- 借来的节点掉线后，正在跑的那一轮不会自动换节点重试，只报错；下一句话才会重新选点。
- 服务端现在会加载 yumoai 的代码（协调器部分），Item #59 之前「服务端不加载任何代码」的说法已改
  （`docs/for-addon-mods.md` 同步改了）。
- 离线模式服务器里玩家名可伪造，节点表按 UUID 认人，所以改名不影响，但冒充 OP 的风险仍在（ADR 代价一节）。

## 6. 涉及文件

新增 16 个、改动 9 个：

```
新增  core/ModelIdentity.java  core/NodeKey.java
      net/{NodeEntry,NodePayloads,NodeAnnouncePayload,NodeTablePayload,NodeQueryPayload,
           PayloadSupport,YumoAiNetwork}.java
      server/{NodeRegistry,YumoAiServerEvents}.java
      config/YumoAiServerConfig.java
      client/{NodeSelector,NodeStatus,ClientNodeTable}.java
      src/test/java/com/yumo233/yumoai/{server/NodeRegistryTest,client/NodeSelectorTest,
           client/NodeFlowTest,client/ManualNodeE2ETest,core/ModelIdentityTest,net/PayloadCodecTest}.java
改动  YumoAi.java  YumoAiMod.java  command/YumoAiCommands.java  config/YumoAiConfig.java
      core/YumoAiClient.java  core/YumoAiRuntime.java  ui/YumoAiUi.java
      docs/for-addon-mods.md  .gitignore（忽略 .tmp-e2e/ 与 .tmp-node/）
```
