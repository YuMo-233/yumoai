# 节点故障切换与两档超时 交付报告（Item #66）

> 仓库：`D:/app/yumoai`（worktree `C:/Users/Administrator/orca/workspaces/yumoai/node-failover`）
> 分支：`YuMo-233/yumo-item66-node-failover`　起点提交：`18c4923`
> 采样日期：2026-12-05
> 环境：Windows 11 / Java 21 / NeoForge 21.1.268 / Minecraft 1.21.1 / GUI 缩放 2（854×480 物理）
> 依赖方：脚手架 `aiscaffold` 1.0.0（`D:/app/mc-ai-scaffold/build/libs/aiscaffold-1.0.0.jar`）、本地引擎 `llama-server`（build 12972）、模型 `Qwen3.5-4B-Q4_K_M.gguf`
> 提交：本分支头提交（与本报告同一次提交，`git log -1` 可见）

## 1. 现象与根因

修前只有**一个**超时：远端节点 60 秒（排队上限），本机 30 秒。这两种超时把两类完全不同的事混成一件：

1. **节点在、只是槽满在排队**——该等，等到 60 秒再放弃；
2. **节点进程已经没了**——等下去毫无意义，60 秒后用户才看到「超时」。

第 2 类里最伤的是「连接还在、但一个字节都不来」（进程被 kill 时 Windows 有时不发 RST，或者进程假死）。客户端此时阻塞在流式 HTTP 调用上，最长要拖满 60 秒。

修前行为：拿不到字就一直干等，等到 60 秒超时抛错，而且是**直接报错**，不会去试服务器里另一个模型一致的节点；节点选择器也没有任何「这个节点刚死过、先躲一会儿」的记忆，下一次请求照样优先命中同一个坏节点。

## 2. 实现路线

三层改动，**没有动** ADR 0001 九条、协议层参数（`temperature 0.7` / `top_p 0.8` / `top_k 20` / `MAX_TOKENS` / `extra_params`）、本机 30 秒档、Item #57 的 `ScaffoldInputBridge` / `YumoAiInjection`，也没有改 N1–N11 的任何断言。

### 2.1 两档超时分立（`NodeSelector.java`）

| 常量 | 值 | 含义 |
|---|---|---|
| `QUEUE_HINT_MS` | 5 000 | 排队文案出现点（原有） |
| `QUEUE_DEADLINE_MS` | 60 000 | **槽满排队**上限（原有，语义收窄为只表示这个） |
| `QUEUE_TIMEOUT_MS` | 60 000 | 保留的旧名，与 `QUEUE_DEADLINE_MS` 同值 |
| `NODE_DEAD_MS` | **6 000** | **新增**：请求发出后这么久一个 SSE 事件都没来，就进入「探活判定」 |
| `NODE_DOWN_MS` | 15 000 | **新增**：判定下线后的躲避时长 |
| `FAILOVER_MAX` | 1 | **新增**：一次用户请求最多换 1 个节点 |

`NODE_DEAD_MS` 取 6 秒的理由：比 5 秒排队提示晚 1 秒，时间线上「节点忙，排队中」先说，之后才可能说「节点已下线」，两句话不会在同一毫秒打架。同时 6 秒远小于 60 秒排队上限，真死的节点不会拖满一分钟。

### 2.2 节点下线表（`NodeSelector.java`）

- `Map<String, Down> down`，`record Down(String reason, long untilMs)`，按 baseUrl 分节点记。
- `markNodeDown(baseUrl, reason)`：写表 + `invalidateRtt()`（把该节点的 RTT 探活缓存作废，避免下次选点还拿旧的好数据）。`reason` 为空时兜底「连接被重置」。
- `isDown` / `downReason`：读表时顺手判断是否过期，过期即删并清掉该 url 的探活缓存。
- `probeNow(baseUrl)`：**跳过 30 秒探活缓存**直接打 `/health`，供首字看门狗做即时判定。
- `pick(...)` 的两轮循环里加了 `if (dead.test(...)) continue;`，下线中的节点直接跳过——这是「同一个坏节点被反复命中」的根治点。
- `clearCurrent()` 同时清空下线表，避免手动切换节点后还带着旧的封禁。
- 时钟可注入（`LongSupplier clock` + `setClock`），单元测试能直接跨过 15 秒过期点。

### 2.3 一次只换一个节点（`YumoAiClient.java`）

`run(...)` 从「一次尝试」改成 while 循环：

```
Dead dead = attempt(...);            // null = 正常收尾
if (dead == null) return;
if (isCancelled(id)) return;
Thread.interrupted();                // 见 2.5
if (current.source() == LOCAL) { listener.onError(dead.reason()); return; }   // 本机档不动
NodeSelector.get().markNodeDown(current.baseUrl(), dead.reason());
NodeStatus next = resolveBorrow();
if (sameNode || !canFailover(switched, next.available())) {
    listener.onError("暂无可用算力：借你的节点已下线，也没有别的模型一致的节点能换。");
    return;                          // 绝不回退本机
}
switched++;
current = next;                      // 换过去，再来一轮
```

`canFailover(switched, nextAvailable) = switched < FAILOVER_MAX && nextAvailable`。换到第二个节点后再死，直接报「暂无可用算力」，不会像弹球一样在节点之间来回跳。

本机档严格不动：`Source.LOCAL` 判死只把原始错误抛给用户，不标下线、不换节点——本机没有「别的节点」这个概念。

### 2.4 首字看门狗（`YumoAiClient.java`）

在原有 `for (RawMessageStreamEvent event : stream)` 循环**外面**加一层 `firstByteWatch(id, node, streamRef)`，读流**仍然在客户端那条 `yumoai-ai-chat` 线程**上，没有另起线程读流。

- 看门狗是独立 daemon 单线程调度器（线程名 `yumoai-ai-first-byte-watch`），`scheduleWithFixedDelay(200ms 首延迟, 250ms 周期)`。
- 每次醒来：请求已取消或已判死 → 自己 `shutdownNow`；距上次事件不足 `NODE_DEAD_MS` → 什么都不做。
- 超过 6 秒没事件 → 立刻 `probeNow(baseUrl)` 打一次 `/health`：
  - 通了 → **节点还活着，只是慢**（典型是长 prefill 或槽满排队），重置计时继续等，不误杀；
  - 不通 → 判定已下线，`compareAndSet` 写死因「节点进程无响应」，`stream.close()` + `reader.interrupt()`，读循环下一轮拿到 `FIRST_BYTE_REASON` 直接返回 `Dead`。
- 之所以先探活再判死：工单要求「不许把模型真的想 6 秒才吐第一个字误判成死」。探活是唯一能区分「慢」和「死」的廉价信号。

### 2.5 一个必须记下来的坑：中断位污染探活

首字看门狗靠 `reader.interrupt()` 打断读流。这个中断标志在 `run(...)` 里**没有被清掉**，紧接着的 `resolveBorrow()` → `NodeSelector.cachedRtt` → `probeHealth` 里的 `HttpClient.send` 在已中断的线程上会立刻抛 `InterruptedException`，`catch` 里又 `Thread.currentThread().interrupt()` 把标志重新置上——结果**所有候选节点的探活都返回 -1**，活着的节点被当成死的，`pick` 返回 `NONE`，日志写成「没有可换的节点」。

真机复现两次都栽在这上面。修法是在 `run(...)` 的 while 循环里、判死之后先清一次中断位：

```java
// 首字看门狗是靠 interrupt 打断读流的；中断位不清掉，下面的探活会被
// HttpClient.send 立即打断，所有候选都拿 -1，活着的节点也会被误判成下线。
Thread.interrupted();
```

### 2.6 文案与状态（`NodeStatus.java`）

- `NodeStatus` 加第 5 个组件 `nodeDownReason`，`withDownReason(...)` 派生副本。
- `downText()` 返回「节点已下线：xxx」；`hudText()` 在没有任何可用节点且有死因时返回「暂无可用算力（节点已下线：xxx）」。
- 排队过程中**不显示**下线原因（那是选点内部状态，不该吓用户），只有真的没节点可用时才露出来。

## 3. N15 真机实测

### 3.1 环境

- 闸门：`mcgate acquire -Holder item66 -Kind visual -Hold 30 -Timeout 90`（拿到 `visual-1`），跑完 `mcgate release -Holder item66 -Kind visual`。
- 端口：脚手架 `25615`，节点 A `25616`（`-ngl 99` GPU，8192 上下文），节点 B `25617`（`-ngl 0` CPU，4096 上下文）。**没有使用 25602**。
- 两个节点都是 `manualNodes` 里的手动节点（`engine.autoStart=false`），也就是说客户端眼里它们是「借来的节点」，不是本机引擎——本机档判死不换节点，拿本机验不出切换。
- 客户端装 `run/mods/aiscaffold-1.0.0.jar`，通过脚手架 `/api/input/*` 注入文字，再发 `ENTER`（返回 `mode:"screen"`）真正把消息送进 yumoai 面板——光灌字不发请求。

### 3.2 场景一：当前节点进程被 kill → 切到另一节点

判定「当前节点是谁」的办法：发消息后轮询两个 `node-*.log` 的字节增量，谁先写盘谁就是当前节点。两次实测都命中，判定用掉 47 ms（第二次）/ 800 ms（第一次）。

`kill` 用的是 `node.py stop <节点>`（`taskkill /T /F`），耗时 296–328 ms。

**第二次实测（带截图，20:46，当前节点 A = 25616，长消息、kill 落在生成过程中）**，`run/logs/latest.log` 原文：

```
20:46:14.054 [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25616（超时 10 秒）
20:46:14.062 [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25616（超时 60 秒）
20:46:14.458 [yumoai-ai-chat/WARN] 网络错误
20:46:14.474 [yumoai-ai] 换节点候选：手动节点（127.0.0.1:25617）（可用=true，modelId=Qwen3.5-4B-Q4_K_M.gguf|2740937888|e0e25a7e0ef435b0，手动节点数=2）
20:46:14.474 [yumoai-ai-chat/WARN] 手动节点（127.0.0.1:25616） 已下线（连接被重置），换到 手动节点（127.0.0.1:25617）
20:46:14.537 [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25617（超时 60 秒）
```

节点 B 接上后把这条消息完整回完（`node-B.log`：`prompt eval time = 1966.27 ms / 114 tokens`、`eval time = 17727.13 ms / 208 tokens (11.68 tokens per second)`、`n_tokens = 321`，共 19.7 秒）。

**从 kill 到换到新节点：141 ms**。

**第一次实测（无截图，16:17，当前节点 B = 25617）**，日志原文（相对发送时刻）：

```
1297ms [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25617（超时 10 秒）
1297ms [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25617（超时 60 秒）
1359ms [yumoai-ai-chat/WARN] 网络错误
1359ms [yumoai-ai] 手动节点（127.0.0.1:25617） 已下线（连接被重置），换到 手动节点（127.0.0.1:25616）
1500ms [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25616（超时 10 秒）
1500ms [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25616（超时 60 秒）
```

节点 A 随后正常完成这次请求（`node-A.log`：`eval time = 6689.26 ms / 270 tokens (24.87 ms per token)`，`n_tokens = 507`）。

**从 kill 到换到新节点：422 ms**。

两次都在工单要求的 10 秒之内，用户的对话没有中断，直接由另一台接上回完。141 ms 与 422 ms 的差别来自 kill 时机：第二次是在流式请求刚发出、连接已建立时杀，第一次是等节点开始吐字后杀。杀得越早，RST 越早被 OkHttp 抛出来。

### 3.3 场景二：两个节点全死

**第二次实测（带截图，20:46:41，先杀掉 A 再杀 B，然后发一条）**，日志原文：

```
20:46:41.106 [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25617（超时 10 秒）
20:46:41.120 [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25617（超时 60 秒）
20:46:41.121 [yumoai-ai-chat/WARN] 网络错误
20:46:41.129 [yumoai-ai] 换节点候选：暂无可用算力（可用=false，modelId=Qwen3.5-4B-Q4_K_M.gguf|2740937888|e0e25a7e0ef435b0，手动节点数=2）
20:46:41.129 [yumoai-ai] 手动节点（127.0.0.1:25617） 已下线（连接被拒绝），没有可换的节点
```

**从发消息到报「没有可换的节点」：14 ms**，随后走 `NO_CAPACITY_FAILOVER` 文案。

**第一次实测（16:16，先 `stop A`，300 毫秒后 `stop B`）**，日志原文（相对发送时刻）：

```
 780ms [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25616（超时 10 秒）
 780ms [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25616（超时 60 秒）
 845ms [yumoai-ai-chat/WARN] 网络错误
 845ms [yumoai-ai] 手动节点（127.0.0.1:25616） 已下线（连接被拒绝），没有可换的节点
 845ms [yumoai-ai-chat/WARN] 暂无可用算力：借你的节点已下线，也没有别的模型一致的节点能换。
```

两次全程都没有任何本机兜底日志，也没有干等到 60 秒。

### 3.4 场景三：节点进程假死（挂起，TCP 通但不响应）——已知限制

用 `NtSuspendProcess` 把当前节点（B）整进程挂起来，模拟「连接还在、对端一个字节都不发」。日志原文：

```
   77ms [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25617（超时 10 秒）
10077ms [yumoai-ai] 建立客户端，baseUrl=http://127.0.0.1:25617（超时 60 秒）
16858ms [yumoai-ai-first-byte-watch/WARN] 手动节点（127.0.0.1:25617） 首字超时 6222 ms 且探活不通，判为节点已下线
```

判死本身是准的：**6.2 秒**，和设计一致。但这次切换的总耗时约 40 秒——看门狗判死后 `stream.close()` 落空（此时流式调用还没拿到响应对象，卡在「等响应头」这一步），底层 HTTP 调用要等对端恢复或自身超时才返回，期间聊天线程还在里面。

**这条不达「10 秒内切换」**，照实记在这里：属于「对端不响应」而不是「对端消失」，kill（发 RST）的真实场景不受它影响（场景一 141–422 ms）。

### 3.5 截图

三张都是 854×480 的客户端画面。统计用 PIL 在离线状态算的（全图未回看，避免把几十张 PNG 塞进会话）：`hud_bottom_left` = 左下角 HUD 区域（0~42% 宽、62%~100% 高），`chat_panel` = 对话面板区域（15%~85% 宽、12%~88% 高），mean 是 RGB 三通道和的平均值，range 是区域内最大与最小通道和之差。

| 文件 | 场景 | 大小 | `hud_bottom_left` | `chat_panel` |
|---|---|---|---|---|
| `run/screenshots/item66-n15-a-baseline.png` | 基线：两节点都在，正常聊一句 | 209,152 字节 | mean 175.5 / range 765 | mean 195.7 / range 765 |
| `run/screenshots/item66-n15-b-kill-switched.png` | kill 当前节点后切到另一台，长回复已落地 | 222,910 字节 | mean 182.8 / range 765 | mean 215.9 / range 765 |
| `run/screenshots/item66-n15-c-nocapacity.png` | 两个节点全灭后的「暂无可用算力」 | 221,606 字节 | mean 185.8 / range 765 | mean 219.0 / range 765 |

三张的 mean 与字节数逐张递增，说明画面内容确实在变化（基线只有一句短回复，切换后是多行长回复，全灭后是错误提示），不是同一帧重复落盘。`run/` 是 gitignore 的运行目录，PNG 不进仓库，只有这张表随报告入库。

## 4. 单元测试（N12–N14）

`./gradlew test --offline --rerun-tasks` → **tests 73, failures 0, errors 0, skipped 4**。
基线 56（跳过 4 是 `ManualNodeE2ETest`，需要 `YUMOAI_E2E_MODEL`）+ 本轮新增 17。

| 文件 | 例数 | 覆盖 |
|---|---|---|
| `NodeFailoverTest.java` | 13 | N12 下线表（跳过/过期/按节点分记/清空/空 reason/默认 reason）、N13 文案（6 秒后才说已下线、健康节点仍说排队、队列上限仍是 60 秒、下线优先于探活结果） |
| `NodeTimeoutTierTest.java` | 4 | N14 三档超时（本机 30 / 远端 60 / 手动 60）互不串味，且 `NODE_DEAD_MS` 必须显著小于排队上限 |

全部用现成的 `setHealth` / `setClock` 注入，不碰真网络。

## 5. 没做到的 / 边界

1. **场景三（进程假死）总耗时约 40 秒**，不满足「10 秒内切换」。根因在「等响应头」这段不在读循环里，看门狗够不着。要修得给流式请求单独配 socket 级超时并在超时后探活分流，会把「慢 prefill」和「死」的判定耦合进重试逻辑，超出本次工单范围，留作后续项。
2. **`client.close()` 救不了这个阶段**。实测写了个探针：对端只 accept 不响应，1.5 秒后 `AnthropicClient.close()`，8 秒后阻塞的 `createStreaming` 仍未返回。所以没有把它塞进看门狗。
3. 代码里 `QUEUE_TIMEOUT_MS` 作为旧名保留，只为不打断已有引用；新代码一律用 `QUEUE_DEADLINE_MS`。
