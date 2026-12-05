# 空闲自动停（Item #72）

## 问题

yumoai 的 llama-server 只在退出游戏时收（G10）。开着客户端不玩，引擎进程也一直占着约
1.7GB 内存 / 显存。工单要求：开着不用也会自动停，下次用时再启动。

## 交付

| # | 交付物 | 落在哪 |
|---|---|---|
| 1 | `[engine] idleMinutes` 配置项，默认 10，范围 0–1440，`0` = 不自动停 | `src/main/java/com/yumo233/yumoai/config/YumoAiConfig.java`（`ENGINE_IDLE_MINUTES` + `engineIdleMinutes()`） |
| 2 | 「无请求窗口」超过该时间 → 自动停 llama-server | `core/YumoAiRuntime.java` `tickIdle()` + `EngineIdleTracker` |
| 3 | 下次用时（按 V / 发消息 / `/yumoai on`）自动重启，走现有 autoStart 路径 | `YumoAiRuntime.wakeIfIdleStopped()` → `ensureStarted(...)`；`YumoAiClient.run()` 首尾 `beginRequest/endRequest`；`YumoAiUi.openChat()` |
| 4 | HUD 三态：启动中 / 就绪 / 空闲已停（其余状态照旧） | `ui/YumoAiUi.hudHint()`、`YumoAiRuntime.stateText()` |
| 5 | 停/启都写日志 | 游戏日志 `run/logs/latest.log`（`引擎空闲 N 分钟无请求，已自动关闭…` / `引擎空闲停用后被使用，重新启动`）+ 引擎自己的 `run/yumoai-ai/logs/llama-server.log` |

## 设计

**为什么把「在途请求」也计进去**：只按时间停，会在模型加载完、用户刚打字的那一两秒里
把引擎收掉，用户看到的是「发消息→引擎没了→再转一圈」。`beginRequest()/endRequest()` 把
`inFlight` 抬到 ≥1，`shouldStop` 在 `inFlight > 0` 时直接返回 false；`endRequest` 才重新起算空闲窗口。

**为什么复用 `close()` 而不是新写一套 kill**：退出游戏（G10）、`shutdown()`、`restart()`
都走同一个「取进程 → `destroy()` → 3 秒 → `taskkill /PID <pid> /T /F`」的收尾，
空闲自动停只是把 `state` 记成「空闲已停」并把 `idleStopped` 置真。`startedAtMs` 清零让
`uptimeSeconds()` 自然回 0。

**为什么唤醒走 `ensureStarted`**：`ensureStarted` 已经处理了 READY / STARTING / 起线程 /
等待就绪 / 失败回调的全部分支，`wakeIfIdleStopped` 只是替它把「引擎已停」这个前提补上，
没另起一条启动逻辑（约束：不新加接口、不删字段）。

## 没动的东西

- `client/ScaffoldInputBridge.java`、`ui/YumoAiInjection.java`（Item 57）零改动
- 协议参数零改动：`engine.modelFile` / `engine.port` / `[share] manualNodes` 里的 apiKey、modelId
- 未新增任何 REST 端点（只往 `YumoAiRuntime` 加了 5 个静态方法：`tickIdle` / `beginRequest` / `endRequest` / `idleStopped` / `wakeIfIdleStopped`）
- 单测只碰 `core` 包，不引 MC、不联网

## 门禁

| # | 门禁 | 结果 |
|---|---|---|
| E1 | `./gradlew build --console=plain` | ✅ BUILD SUCCESSFUL（8 actionable tasks，含全量单测） |
| E2 | `./gradlew test --tests "...EngineIdleTrackerTest"` | ✅ 6 PASSED（纯逻辑，不碰 MC） |
| E3 | 真机：启引擎 → 等超时 → 确认 llama-server.exe 已退 → 发消息 → 确认重启并回复 | ✅ 见下面「实测时间线」 |
| E4 | G7–G12 不回退 | ✅ G7 ✅ G8 ✅ G9 ✅ G10 ✅ G11 ✅ G12 ✅ |
| E5 | jarjar 计数 | ✅ 26 |

### 实测时间线（2026-12-05，`runClient`，引擎端口 25616，`idleMinutes = 1`）

| 时间 | 发生了什么 | 证据 |
|---|---|---|
| 10:55:14 | 进世界后 autoStart 拉起 llama-server（pid 35316） | `e3-timeline.log` 启动命令行 |
| 10:55:25 | 引擎就绪，HUD「引擎：就绪｜按 V 说话」 | `e3-1-ready.png`、`e3-timeline.log` |
| 10:56:05 | 按 V 开面板、发一条消息，引擎 `task 10` 处理（49 prompt tokens / 8 tokens） | `run/yumoai-ai/logs/llama-server.log` |
| 10:57:07 | 请求结束后 60 秒 → 「引擎空闲 1 分钟无请求，已自动关闭（下次用时会自动重启）」 | `e3-timeline.log` |
| 10:59:47 | `tasklist` 无 llama-server.exe；HUD「引擎：空闲已停」 | `e3-3-idle-stopped.png` |
| 11:00:24 | 按 V → 「引擎空闲停用后被使用，重新启动」→ 11:00:32 就绪（pid 30800，8 秒） | `e3-timeline.log` |
| 11:01:00 | 发 `hello` → 回复「哈喽！今天玩得开心吗？」 | `e3-4-restart-reply.png` |
| 11:01:55 | 再次空闲自动停（同样是请求结束后 60 秒） | `e3-timeline.log` |
| 11:02:58–11:03:02 | 按 V 重启，期间 HUD 显示「引擎：启动中」→「引擎：就绪」 | `e3-6-starting-hud.png`、`e3-5-ready-hud.png` |
| 11:05 | G11：`/yumoai hud off` / `pos top-right 8 8` / `on` 即时生效，`run/config/yumoai-client.toml` 同步落盘 | `e3-7-hud-off.png`、`e3-8-hud-pos.png` |
| 11:06 | G12：`/yumoai config` 打开设置页，状态行显示「空闲已停」 | `e3-9-config-page.png` |

### E4 说明

- G7（HUD 就绪 + 流式回复）、G8（面板打开/输入/Enter/Esc）、G11（hud off / pos / on 落盘）、G12（`/yumoai config` 打开同一页）都在上面时间线里。
- G9（重开游戏历史为空）：第二次真机开局按 V，面板显示「还没有聊过。说点什么吧…」，`e4-2-panel-fresh.png`。
- G10（退出游戏后任务管理器无残留 llama-server.exe）：11:31:25 引擎就绪（pid 5220，25616）→ 11:33:09 暂停菜单「保存并退出」回标题屏（世界下线，引擎按设计继续跑）→ 11:33:38 点「退出游戏」，日志 `Stopping!` 同毫秒 `[yumoai-engine-exit] 引擎已关闭`，`tasklist` 查无 llama-server.exe，25616 也不再监听。证据 `e4-1-ready.png`、`e4-2-panel-fresh.png`、`e4-g10-quit.log`、`e3-runclient2.log`。
- 上一轮（11:07）那次客户端跑着跑着被外部原因中断（`runClient` 退出码 1、无 crash-report、日志停在 11:06:53，同时机器只剩约 1GB 空闲内存），所以当时没测成 G9/G10；本轮内存空出来（3.3GB）后重跑一遍补齐。

## 证据

- `docs/evidence-idle/e1-build.log`：E1 `./gradlew build` 输出
- `docs/evidence-idle/e2-idle-tracker.log`：E2 单测输出（6 用例）
- `docs/evidence-idle/e5-jarjar.log`：E5 jarjar 计数 = 26
- `docs/evidence-idle/e3-timeline.log`：`latest.log` 里的 yumoai 相关行 + 引擎日志关键行（就绪 / 自动停 / 重启）
- `docs/evidence-idle/e3-runclient.log`：第一次真机跑的完整控制台输出
- `docs/evidence-idle/e3-1-ready.png` … `e3-9-config-page.png`：各阶段截图（引擎三态、回复、HUD 命令、设置页）
- `docs/evidence-idle/e3-runclient2.log`：补测 G9/G10 那一次的完整控制台输出（退出码 0）
- `docs/evidence-idle/e4-1-ready.png`：补测时引擎就绪的 HUD
- `docs/evidence-idle/e4-2-panel-fresh.png`：新会话面板「还没有聊过」（G9）
- `docs/evidence-idle/e4-g10-quit.log`：退出游戏前后的日志行 + 退出后 tasklist / 端口检查（G10）

