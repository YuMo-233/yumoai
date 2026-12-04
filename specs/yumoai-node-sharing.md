# 工单：yumoai 多人共享推理（服务端协调 + 借算力）

对应 ADR：`docs/adr/0001-distributed-inference.md`（决定 1–5、7–9）
前置：Item 59「按硬件自动决定是否共享算力」先合入 `main`，本单在它的基础上做（要复用 `HardwareProbe`、
`share.enabled` / `share.maxSlots` 那几个配置项）。**开始前先 `git log --oneline main -5` 确认它已经在 main 上。**

## 一句话

同一 MC 服务器里，没有显卡的玩家借别人的 llama-server 来跑自己的 AI；谁有算力、谁能借谁的，由 MC 服务端维护的一张节点表决定。
玩家不用填任何地址，界面上只看得到「AI 跑在：本机 / 玩家 X」。

## 硬性口径（已拍板，不要改）

- **共享复用同一个 llama-server 进程**：不另起进程、不开第二个端口。共享时启动参数从
  `--host 127.0.0.1` 变成 `--host 0.0.0.0`，追加 `--api-key <key>` 与 `--parallel <share.maxSlots>`；
  端口仍是 `engine.port`。本机自用也带同一把 key（`YumoAiRuntime` 现在写的 `x-api-key: local-key` 改成这把真 key）。
- **密钥**：首启生成 32 位十六进制随机串，存 `config/yumoai-node.key`，之后固定。
- **节点无状态**：节点只吃一段文字吐一段文字，不留会话、不记队伍、不知道游戏状态。上下文由发起方拼。
- **模型必须一致**：节点上报的模型标识与客户端不一致就不连，宁可排队。
- **借不到就排队**，不带小模型兜底。

## 一、模型标识

`core/ModelIdentity`：

- `static String compute(Path ggufFile)`：返回 `文件名|字节数|短哈希`，短哈希 = SHASum(前 4 MiB + 后 4 MiB) 取前 8 字节十六进制。
  （2.7 GB 全量哈希要好几秒，首启一次也不行，所以只取头尾。）
- 结果缓存到 `config/yumoai-model.id`，文件大小与修改时间没变就直接复用缓存。
- 模型文件路径取现有配置 `engine.modelFile`；为空或文件不存在时返回 `unknown`，此时不允许共享、也不允许借（只走本机）。

## 二、网络协议

新增 `com.yumo233.yumoai.net`：

```java
record NodeEntry(UUID playerId, String playerName, String host, int port,
                 String apiKey, String modelId, int slots, boolean sharing) {}
```

- `NodeAnnouncePayload(NodeEntry payload)`：C2S，玩家上线/能力变化/被查询时上报。
  玩家自己的 UUID 由服务端从连接上下文取，**不信任 payload 里的 playerId**。
- `NodeTablePayload(List<NodeEntry> entries)`：S2C，服务端每次表变化或每 `net.tableRefreshSeconds` 秒广播一次。
- `NodeQueryPayload()`：S2C，客户端收到后重新上报（服务端后启动、客户端先连上时会漏掉首轮广播）。
- `YumoAiNetwork`：`RegisterPayloadHandlerEvent` 注册，`VERSION = 1`，走 `StreamCodec`。
  payload 全部用 `StreamCodec.composite` 或手写 `encode/decode`，不许传大对象。

服务端：

- `server/NodeRegistry`：`Map<UUID, NodeEntry>`，方法 `announce(ServerPlayer, NodeEntry)`、`remove(UUID)`、
  `snapshotFor(ServerPlayer requester)`、`broadcast(MinecraftServer)`。**纯数据结构 + 一个静态实例，便于单测**。
- `server/YumoAiServerEvents`：`ServerEvent`/玩家上下线事件里驱动上面两个动作（用 `@EventBusSubscriber` 或
  `NeoForge.EVENT_BUS.addListener`，注意只在服务端线程操作）。
- 新配置类 `config/YumoAiServerConfig`（`ModConfig.Type.SERVER`）：
  - `net.enabled`（默认 true）：关掉就完全不注册不下发（单人/不信任的服务器用）
  - `net.allowBorrow`（默认 true）：关掉则不下发别人的 host/port/apiKey，但本机共享照旧
  - `net.tableRefreshSeconds`（默认 5，范围 1..60）
  - `net.shareVisibleToAll`（默认 true）：false 时只把节点信息下发给 op

安全口径：**服务端只有在 `net.enabled && net.allowBorrow` 时才把别人的 host/port/apiKey 放进表里下发**；
客户端上报的 apiKey 只允许出现在这条通道里，不许写日志。日志里密钥一律打成 `****` 前 4 位。

## 三、客户端选节点

`client/NodeSelector`，每次请求前调用 `pick()`，严格按序：

1. 本机引擎 `ready` → `http://127.0.0.1:<engine.port>` + 本机 key。source = `LOCAL`
2. 表里的条目：`sharing == true` 且 `modelId` 与本机期望的模型标识完全相等 且 rtt 最低 → `http://<host>:<port>` + 对方 key。source = `REMOTE`
3. `share.manualNodes` 里配的手动节点（见下），同样要求模型标识一致。source = `MANUAL`
4. 都没有 → source = `NONE`，返回 `null`，调用方给出「暂无可用算力」并等待表更新。

rtt 探测：对 `GET <base>/health` 做一次超时 500 ms 的请求，结果缓存 30 秒；探测失败视为不可用。
模型标识不一致的远端节点直接跳过，不要拿它当兜底。

`core/YumoAiClient` 改动：构造 `AnthropicOkHttpClient` 时把 `baseUrl` 与 `apiKey` 从 `NodeSelector` 拿，
不再写死 `127.0.0.1` 与 `local-key`。请求前重新取一次（节点可能在这句话之间掉线），取不到就回调错误
`no_capacity`，不要抛异常到 UI 线程。

**手动节点**（调试与「不在同一服务器」的场景，必须有）：客户端配置 `share.manualNodes = []`，
每项格式 `host:port|apiKey|modelId`。它是端到端验证的唯一手段，见下面的验证方式。

## 四、状态可见

- 新指令 `/yumoai node`：打印本机共享状态（开/关、端口、槽数、密钥前 4 位）、当前选中节点（source + 地址）、
  节点表全部条目（玩家名、共享与否、槽数、模型标识是否匹配）。
- 聊天面板顶部一行状态文案（复用一个已有的文本节点，不要新建页面）：`AI 跑在：本机` / `AI 跑在：玩家X` /
  `AI 跑在：手动节点` / `节点忙，排队中` / `暂无可用算力`。这句文案要能被截图验收。
- 排队：llama-server 槽满时请求会挂住。客户端在 5 秒后把状态切成「已连接，排队中」，60 秒无响应报错
  `node_timeout`，界面显示「节点排队超时，换一个节点或稍后再试」。不许无限转圈。

## 五、门禁

服务端/纯逻辑（可无 MC 跑）：

- N1 `NodeRegistry` 单测：announce/remove/snapshot 正确；`allowBorrow=false` 时 snapshot 不含别人的 host/port/apiKey；`enabled=false` 时 snapshot 为空。
- N2 `NodeSelector` 单测：本机 ready 时永远选本地；本机不可用时选 rtt 最低且模型一致的远端；模型不一致的远端被跳过；无可用时返回 null。
- N3 `ModelIdentity` 单测：同一文件两次结果相同；改一个字节后结果变化；缓存命中时不重新读文件（用调用计数断言）。
- N4 payload 编解码 roundtrip：`NodeEntry` 全字段（含中文玩家名）编码再解码后相等。

协议层（服务端 + 一个客户端，不需要两个客户端）：

- N5 起专用服务器（`./gradlew runServer`，端口自定但避开 25565/25599–25612）并放一个客户端进去：
  服务端日志出现该玩家的 `NodeAnnounce` 记录；客户端 `/yumoai node` 的节点表里能看到这一条。
- N6 把客户端 `share.enabled` 改 false 再上线：节点表里该玩家的 `sharing=false`，其他客户端（用单测模拟）不会选它。
- N7 客户端下线后，服务端节点表在 `net.tableRefreshSeconds` 内移除该条目（日志或 `/yumoai node` 证明）。

借算力端到端（一台机器即可）：

- N8 另起一个真 llama-server 当「别人的节点」：
  `bin/llama-server.exe -m <模型> --host 0.0.0.0 --port 11437 --api-key testkey --jinja`，
  客户端配置 `share.manualNodes = ["127.0.0.1:11437|testkey|<本机 modelId>"]`，
  `/yumoai node` 显示 `AI 跑在：手动节点`，在聊天框发一句话能收到真回复（截图 + 日志）。
- N9 把 `share.manualNodes` 里的 modelId 改错一个字符：不再连它，状态显示 `暂无可用算力`。
- N10 把 `--api-key` 改错：请求失败但客户端不崩，显示错误文案，`latest.log` 里没有明文密钥。
- N11 手动节点进程杀掉：60 秒内状态从「排队中」变成错误文案，不卡死界面。

不回退：

- N12 `./gradlew build` 与 `./gradlew runData` SUCCESSFUL；jar 内 `META-INF/jarjar/` 仍是 26 条。
- N13 单人开客户端（不起任何服务器）：一切照旧，AI 正常对话，`/yumoai node` 显示 `本机`。
- N14 原有 HUD 门禁（H1–H8 里与 HUD 表现有关的部分）与设置页 C1–C5 不回退。

## 六、交付物

- `net/`（4 个类）、`server/`（2 个类）、`client/NodeSelector.java`、`client/NodeStatus.java`、
  `core/ModelIdentity.java`、`config/YumoAiServerConfig.java`、`YumoAiConfig`（加 `share.manualNodes`）、
  `core/YumoAiClient.java` 与 `core/YumoAiRuntime.java`（baseUrl/apiKey/host 改造）、`command/`（`/yumoai node`）、
  `YumoAiMod.java`（服务端侧注册）、`docs/for-addon-mods.md` 与 `YumoAiMod` 里「服务端不加载任何代码」的表述修正
- 单测：`NodeRegistryTest`、`NodeSelectorTest`、`ModelIdentityTest`、`PayloadCodecTest`
- 报告：探测/构造的每个门禁实测输出原文、改了哪些文件、遗留问题
- 分支 `YuMo/yumoai-node-sharing`，开 PR 交我合并（仓库默认分支 **`main`**）

## 七、环境

- 客户端测试端口 **25612**；专用服务器端口自定并写进报告（避开 25565、25599–25612）
- 开窗口/跑 gradle 前先走机器闸：`C:\Users\Administrator\.orca\bots\bot\bin\mcgate.cmd acquire --holder yumoai-node --kind visual --hold 30`，
  用完 `release --kind visual`。这台机器内存只有 15.7 GB，**任何时刻只跑一个 MC 实例**。
- 模型文件：`run/models/Qwen3.5-4B-Q4_K_M.gguf`（若不在，先报告，不要自己去下）
