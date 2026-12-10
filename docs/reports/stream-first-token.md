# 本机节点流式「首字就续命」（2026-12-10）

## 一句话
本机节点的流式请求不再被「整轮 30 秒」砍断：总期限换成 30 分钟兜底，判死交给首字看门狗——
6 秒没有任何 SSE 事件就探一次 `/health`，探得通继续等，探不通才报「节点进程无响应」。
云端 CI **341 条单测全过、0 失败**。

- PR：<https://github.com/YuMo-233/yumoai/pull/35>（分支 `YuMo-233/stream-first-token`）
- 代码 HEAD：`b4a91742941bf922bd8c667d0af09257339b1beb`
- 绿 run：<https://github.com/YuMo-233/yumoai/actions/runs/48459601812>
  （`conclusion=success`，`headSha=b4a9174`，build job 2m11s，Unit tests / Datagen / Build jar 全 ✓；
  push 事件 run 48459596192 同样 success）
- 本机没起任何 JVM，构建与测试全部在 GitHub Actions。

## 为什么要改（实测）

worldbox 云端 run 48445463762（head 9e062c9）里，本机 llama-server 预填 10.84 t/s、生成 4.67 t/s，
单轮 2–3k 上下文约 100 token 就要 52 秒。yumoai 侧四次请求都在 30.0 秒被掐
（task 10/13/16/19 的 launch→cancel 分别 30.007 / 30.015 / 30.010 / 30.140 秒，
release 时 n_tokens 2048 / 2827 / 3185 / 3376），玩家只看到「出错了」。

根因不是「读超时」而是**整轮 callTimeout**：anthropic-java 的 `.timeout(Duration)` 经
ClientOptions→Timeout 同时写 OkHttp 的 connect / read / write / callTimeout，
本机档的 30 秒覆盖整轮，首字出来了也照砍。

## 超时语义：改前 / 改后

| 场景 | 改前 | 改后 |
| --- | --- | --- |
| 本机节点流式整轮期限 | 30 秒（`timeoutSeconds`） | **1800 秒兜底**（`LOCAL_STREAM_FALLBACK_SECONDS`），只防线程泄漏，不做判死依据 |
| 本机节点无事件 | 整轮 30 秒一到直接失败 | 6 秒无事件探 `/health`：2xx 续等（多半在预填），非 2xx / 探不通判死 |
| 本机节点事件不断 | 照样 30 秒断 | 每个 SSE 事件（含心跳）刷新 `FIRST_BYTE_AT`，无限续命 |
| 本机读响应头 | 同 30 秒 | 6 秒仍判死（`NodeStalled`），没有事件的连接不该干等 |
| 远端 / 手动节点 | 60 秒排队语义 | **不变**，仍按 `NodeSelector.QUEUE_TIMEOUT_MS`；远端看门狗行为也不动 |
| 判死后收尾 | close 流 + interrupt 读线程 | **不变**；本机同样给「节点进程无响应」，不再降级成「AI 出了点问题」 |

## 交付物

| 文件 | 作用 |
| --- | --- |
| `src/main/java/com/yumo233/yumoai/core/YumoAiClient.java` | 本机超时档、`firstByteWatch` 覆盖 LOCAL、判死路径、关流后补判死检查、`activeId` 包可见（单测用） |
| `src/test/java/com/yumo233/yumoai/core/LocalStreamKeepAliveTest.java` | 新增：慢节点 / 死节点 / 工具拼接 / 取消四条用例，JDK HttpServer 当假引擎 |
| `src/test/java/com/yumo233/yumoai/core/NodeTimeoutTierTest.java` | 按新语义改断言：本机 1800 秒、远端 60 秒 |
| `gradle.properties` | `mod_version` 1.1.9 → 1.1.10 |
| `docs/reports/stream-first-token.md` | 本报告 |

复跑（本机要跑就这一条，测试不连真模型、不占 MC 客户端槽位）：

```sh
./gradlew test --tests 'com.yumo233.yumoai.core.LocalStreamKeepAliveTest'
```

## 单测读数（run 48459601812 的 Unit tests 步骤，照抄）

四条新用例 + `NodeTimeoutTierTest` 四条全部 PASSED，全量 341 条 PASSED / 0 FAILED。
`Datagen` 与 `Build jar` 各自 `BUILD SUCCESSFUL`。

```
[死节点] 判死耗时 6369 ms，原因=节点进程无响应，探活 1 次
[yumoai-ai-first-byte-watch/WARN] 本机（127.0.0.1:44565） 首字超时 6205 ms 且探活不通，判为节点已下线
[慢节点] 耗时 12512 ms，探活 1 次，正文=慢但活着
[工具拼接] tool=no_such_tool json={"text":"你好"} 正文=收到
[取消] 取消到线程收尾 102 ms，增量 0 次
```

| 用例 | 场景 | 实测 |
| --- | --- | --- |
| 慢本机节点 | 先回 SSE 头、静默 8 秒再吐字，`/health` 200 | 不判死，探活 1 次，12.5 秒收齐「慢但活着」；静默期已被看门狗探过并续命（52 秒级的真实请求靠这条链路活下来） |
| 死本机节点 | 回了 SSE 头后不出字，`/health` 503 | 6.369 秒判死，原因「节点进程无响应」，无 done |
| 工具拼接 | 三段 `input_json_delta` + 工具回合 | 拼出 `{"text":"你好"}`，两个请求，第二轮正文「收到」 |
| 取消路径 | 首个 delta 后 cancel | 102 ms 收尾，`attempt` 返回 null，0 次 delta / done / error |
| 超时档 | 本机 vs 远端 | 本机 1800 秒、远端 60 秒（= `QUEUE_DEADLINE_MS`），首字 6000 ms 远小于排队上限 |

日志里每次建客户端都打「超时 1800 秒」，可直接核对本机档已切换。

## 假红记录

首次 push 的 run 48458693632 红在工具拼接用例：假服务端把 `input_json_delta` 片段直接塞进
`"partial_json":"..."` 没转义片段里的引号，SSE 的 data 不是合法 JSON，SDK 抛
`AnthropicInvalidDataException: Unexpected character ('t')`。是测试脚手架的 bug，加 `jsonEsc`
转义后同一条用例变绿，产品代码未因此改动。

## 剩余风险 / 待终验

- **真机未验**：云端只有假引擎，本机没起 JVM。需要在本机 llama-server 上跑一次 2–3k 上下文的
  完整提问，确认 52 秒级请求能出全文、中途不再报「出错了」。
- **探活超时 500 ms**：沿用 `NodeSelector` 默认探活实现（工单要求 ≤2 秒，现值 0.5 秒）。
  llama-server 满载时 `/health` 若超过 500 ms 才回，会被判成死节点；这条只能靠真机观察，
  若误杀把探活超时单独放大，不要动 6 秒首字窗口。
- **30 分钟兜底不是 SLA**：它只保证线程不会无限泄漏；真正的判死是 6 秒无事件 + 探活不通。
  引擎活着但一直不出任何事件时，会一直等到兜底或玩家取消。
- **远端行为未动**：60 秒排队、远端看门狗、工具协议与 UI 都没改，远端排队慢的既有观感不变。
- `activeId` 从 private 放宽为包可见，仅为了让单测模拟「这一轮已在跑」，生产语义不变。
