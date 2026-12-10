# 节点卡死时 10 秒内换掉（Item 79）

分支 `YuMo-233/node-stall-failover`，基线 `main`（Item 80 的硬件判定拆分已合并，本分支不再依赖它）。
最初的实测是在合并 Item 80 之前的基线上做的，rebase 到当前 `main` 之后由云端 CI 复验，见文末「门禁实测」。

## 故障是什么样

远端节点的进程被挂起：TCP 连接还在，对端一个字节都不回，也不发 RST。这种状态下：

- 首字看门狗（`NodeSelector.NODE_DEAD_MS = 6_000`）是有效的，实测 6.2 秒就判了「节点进程无响应」；
- 但判死之后的收尾卡住了：`streamRound(...)` 里 `try (StreamResponse<RawMessageStreamEvent> stream = client(...).messages().createStreaming(params))`
  这一行在挂起的节点上阻塞在**读响应头**，等 JSON/SSE 头。看门狗里那次 `stream.close()` 手里根本没有流对象，
  `AnthropicOkHttpClient.close()` 也打不断一个已经在读 socket 的线程，于是 try-with-resources 退出卡住，
  总耗时被拖到 40 秒左右。

## 为什么没走「给 OkHttp 单独调小 callTimeout」这条路

反汇编 `anthropic-java 3.16.0` 的 `com.anthropic.client.okhttp.OkHttpClient` 可以确认四项超时的映射：
`connect → connectTimeout`、`read → readTimeout`、`write → writeTimeout`、`request → callTimeout`，
而 `AnthropicOkHttpClient.builder().timeout(Duration)` 是四项同一个值。也就是说 SDK 没有单独的「等响应头」超时，
`callTimeout` 覆盖整次 call（含读完响应体）——把它调小到 10 秒，「槽满排队 20 秒」也会被砍断，
跟本题的前提（排队不许误判）直接冲突。所以这条路不走，改成把「开流」整段挪到一个可以放弃等待的地方。

## 改了什么

只动 `YumoAiClient`，`client(...)` 一行未改。

1. **具名常量** `public static final long NODE_STALL_MS = 10_000L;`
   —— 从发请求到拿到流（含读响应头）的最长允许时间。和首字看门狗分工不同：`NODE_DEAD_MS` 管「流已经开了、
   多久没收到第一个事件」，`NODE_STALL_MS` 管「请求发出去了、连响应头都还没拿到」。
   顺手把判死文案提成 `NODE_STALL_REASON = "节点进程无响应"`，看门狗和开流超时用同一个常量。
2. **新增 `openStream(node, params)`**：每次开流起一个单线程 daemon executor（线程名 `yumoai-ai-stream-open`），
   `createStreaming` 丢进去跑，主线程 `opening.get(NODE_STALL_MS, MILLISECONDS)` 等：
   - 超时 → 抛 `NodeStalled`，并 `completeExceptionally`；如果开流线程晚一步把流开出来了，它自己 `close()` 掉，不留没人消费的流；
   - 看门狗 interrupt 打到这个 `get` 上 → 同样立刻醒，抛 `NodeStalled`（这是 40 秒变 6 秒的关键：以前 interrupt 打在 socket 读上没用）；
   - SDK 抛的异常（`AnthropicServiceException` / `AnthropicIoException` / `AnthropicException` / 运行时异常）原样往上抛，
     `streamRound` / `attempt` 里原有的 catch 分支照旧处理。
3. **`streamRound(...)`** 里的 `createStreaming` 换成 `openStream(...)`，新增一个 catch 把 `NodeStalled` 翻成
   `RoundResult.dead(reason)`（再由 `attempt(...)` 转成 `Dead`），后面走 `run(...)` 原有的 failover
   （markNodeDown → resolveBorrow → 换下一个）。读流、判死、排队文案全都没动。
4. `attempt(...)`、`Dead`、`UserTurn` 改成包可见，让同包测试能直接驱动它。
5. `build.gradle`：test 任务统一按 UTF-8 出中文输出（Windows 控制台默认 GBK，实测输出会乱码）。
   测试看到 NeoForge 类路径靠的是 `testImplementation files(sourceSets.main.compileClasspath)`。

`NODE_DEAD_MS`、`QUEUE_HINT_MS`、`QUEUE_TIMEOUT_MS`、`FAILOVER_MAX`、`NODE_DOWN_MS`、`queueText(...)` 全部原样未动。

## 门禁实测

`src/test/java/com/yumo233/yumoai/core/NodeStallFailoverTest.java`，全部用 JDK 自带 `HttpServer` 当假服务端，
探活走 `NodeSelector.setHealth` 注入，不碰真网络、不需要装模型。

下面的数字是改动完成时在旧基线上跑出来的（当时还在本地跑 gradle），保留原样作对照；
rebase 到当前 `main` 之后的复验不再在本机跑，改由云端 CI 执行，结论以 PR 的 checks 为准。

```
[S1a] 卡死判死 6222 ms，判死到换好节点共 6223 ms，选点 0 ms，原因=节点进程无响应
[S1b] 探活还活着但读不到响应头，判死耗时 10016 ms
[S2] kill 路径判死并换节点耗时 20 ms（原因=连接被重置）
[S3] 排队 20 秒后的结局 正常收流，耗时 21651 ms
```

| 门禁 | 判定 |
| --- | --- |
| S1 卡死切换 | 通过。6222 ms 判死，6223 ms 内换到下一个可用节点，远小于 12000 ms |
| S2 kill 路径 | 通过。20 ms，远小于 1500 ms，快速路径没被拖慢 |
| S3 排队不许误杀 | 通过。假服务端立刻回 200 + SSE 头，20 秒后才发第一个事件；这 20 秒没被判死，正常收流 |
| S4 常量可读 | 通过。`NODE_STALL_MS` 公开常量 = 10000，`> NODE_DEAD_MS(6000)`，`< QUEUE_DEADLINE_MS(60000)` |
| S5 全量构建（旧基线） | `./gradlew build --rerun-tasks` → `BUILD SUCCESSFUL`；15 个测试类共 **119** 条（当时基线 114 + 新增 5），失败 0、错误 0，跳过 4 条（`ManualNodeE2ETest`，没有环境变量时按设计跳过）。rebase 后的总数以云端 CI 为准 |
| S6 不引新依赖 | `build/libs/yumoai-1.0.2.jar` 里 `META-INF/jarjar/` 条目仍是 **26** 条 |
| S7 异常字面量 | `grep -rn "NoClassDefFoundError\|NullPointerException" src/` 只有 1 处，是 `client/ScaffoldInputBridge.java:32` 里原有的注释，本次没新增 |

S1 为什么有两行：工单要求的「一个字节不回也不关」有两种可能的下游表现，两条都实测了：

- **S1a**：假服务端 `/health` 也不理 → 看门狗 6.2 秒探活不通，走原来的首字判死路径，确认这条路径没被改坏；
- **S1b**：`/health` 正常回、只有 `/v1/messages` 装死 → 看门狗会当成「槽满排队」而不杀，这时靠 `NODE_STALL_MS`
  兜底，实测 10016 ms 判死。这也证明新常量是真的在起作用，不是摆设。

## 如实说明

- **`openStream` 超时后被丢下的那条开流线程无法强杀**。socket 读不是可中断操作，interrupt 对它没用（这正是原来卡 40 秒的原因）。
  所以做法是让它继续跑、到 SDK 自己的读超时（远端 60 秒）后自然结束；线程是 daemon，不拖住 JVM；
  万一它晚一步把流开出来，会自己就地 `close()`，不会留一条没人消费的流。也就是说，极端情况下会有一条空转线程最多存活 60 秒。
- **S1a 走的不是 `NODE_STALL_MS`，是 6.2 秒的看门狗**。工单里 S1 的描述是「读不到响应头时 12 秒内换节点」，
  实际两条路径都落在 12 秒内（6.2 秒 / 10.0 秒），但「由哪一条判定」取决于 `/health` 通不通，这一点在报告里写清楚，免得误读。
- **测试总条数随基线变**：上面那个 119 是在 Item 80 还没合进 `main` 的分支上量的。现在 Item 80 已进 `main`，
  总数由云端 CI 报，本机不再跑 gradle（2026-12-10 起的规定），所以这里不给新数字。
- 排队的 60 秒上限完全没动：`timeoutSeconds(node)` 仍是本机 30 秒 / 远端 `QUEUE_TIMEOUT_MS / 1000`。
  排队期间服务端已经回了响应头和 SSE 帧头，`createStreaming` 早就返回了，`NODE_STALL_MS` 管不到它。

## 复跑

```sh
./gradlew test --tests "com.yumo233.yumoai.core.NodeStallFailoverTest"   # 单跑 S1–S4
./gradlew build --rerun-tasks                                          # 全量，S5
unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/"      # S6，应为 26
```
