# 聊天区工具记录 + 计划面板改版（1.1.3）

## 一句话
工具调用现在会在聊天记录里留一行 `⚙ {标签} · 成功/失败：{简述}`，玩家能看见 AI 到底动没动手；计划卡片改成状态化 + 竖排节点链 + 独立详情页。

## 交付物
| 文件 | 作用 |
| --- | --- |
| `src/main/java/com/yumo233/yumoai/ui/ToolCallLog.java` | 工具记录的内存模型：开始建行、结束**原地改状态**，80 条上限 |
| `src/main/java/com/yumo233/yumoai/ui/ChatLogHtml.java` | 聊天区 HTML 拼装 + 重建指纹（记录进指纹，重建不丢） |
| `src/main/java/com/yumo233/yumoai/ui/PlanDetailScreen.java` | 计划详情屏（AUI 子页面，三按钮都在这里） |
| `src/main/java/com/yumo233/yumoai/plan/PlanText.java` | 计划文字清洗：工具名 / 字段名 / 空括号剃掉 |
| `src/main/resources/yumoai-ai/pages/plan-detail.html` | 详情页骨架 |
| `chat-screen.html` / `chat.css` | 卡片去按钮、加状态行；记录行样式；详情面板样式 |

## 记录行怎么工作的
- 观察者分两路：`YumoAiTools.setBuiltinObserver(...)` 是模组内自用的记录器，不占用下游模组的 `setToolObserver(...)`，两边互不影响。
- `onToolStart` 建一行，`onToolResult` 按「最早的、还在进行中的同名调用」配对改状态 —— 一次改三座城就是三行，各自结束各自变色。
- 标签取 `AiTool.humanLabel()`，空就用工具名；`submit_plan` 的标签固定「提交计划」，所以计划卡旁边一定有一行痕迹。
- 行是 `UI-only`：不进 `YumoAiHistory`、不进 `contextProvider`、不进请求体（G36 钉死）。

## 为什么不给开关
记录行的成本是「聊天区多一行灰字」，收益是「玩家能确认 AI 没只说不做」。加开关等于给「默认不信 AI」留后门，且多一个「开关关了以后出问题怎么排查」的维度的坑。要少看几行，清空聊天就够了。

## 门禁读数（2026-12-07）

### G-AICORE-35 工具记录：两条调用两条行、原地更新、无重复
`./gradlew test --tests '*ToolCallLogTest'`
- `tests=10 failures=0`。
- 两工具两行、状态从「进行中」变「成功/失败」：通过；`html()` 里同一行不会同时挂着「进行中」与「成功」。
- 同名连调三次：`size()` 保持 3，结果按先来后到配对（第 1 成功、第 2 失败、第 3 仍进行中）。
- 空标签退化用工具名、`submit_plan` 显示「提交计划」、长文本截断但 `title` 里是全文（`count(html, 长文本)==1`，只在 title 出现）。
- 无 start 直接 result 也会补一条完整记录；`clear()` 清空；80 条上限挤掉最老。

### G-AICORE-36 记录不进模型上下文
`./gradlew test --tests '*ToolRecordsStayOutOfContextTest'`
- `tests=3 failures=0`。
- 走真实 `YumoAiClient.buildRequest(...)` 再 `JSON.writeValueAsString(params._body())`，请求体不含 `⚙`、不含探针标签 `记录探针标记-甲乙丙`、不含 `进行中` / `· 成功`。
- 同上请求体的 `system` 段与 `messages` 段都不含记录文本；不装观察者时同样不含。

### G-AICORE-37 重建后记录仍在、顺序不变
`./gradlew test --tests '*ChatLogHtmlTest'`
- `tests=7 failures=0`。
- 夹角：两次工具调用记在「用户问」与「AI 答」之间，重建两次产出的 HTML 逐字节相同（`assertEquals(twice, later)`）。
- 本轮开始的记录（`anchor >= 历史条数`）排在待发用户消息之后、错误/通知/流式之前；新消息进来不会把记录挤到末尾。
- 指纹 `ChatLogHtml.key(...)` 含 `ToolCallLog.fingerprint()`（`条数#revision|anchor:state:brief长度…`），有记录时不显示空态。
- `PlanCardTest`（`tests=17`）、`PlanDetailWiringTest`（`tests=5`）同批通过，覆盖卡片无按钮、详情页登记进 `PAGE_FILES`、页面版本号 ≥13。

### G-AICORE-38 记录行排版读数
`./gradlew test --tests '*ToolRecordLayoutTest'`：`tests=3 failures=0`
- CSS 契约：`width: 100%` + `box-sizing: border-box` + `align-self: stretch` + `word-break: break-all` + `overflow-wrap: break-word` + `white-space: pre-wrap`；无 `height`、无 `overflow: hidden`、无 `background`、无 `border`（AUI 折行只认祖先已用宽度，只写 max-width 中文会整行冲出容器）。
- 盒模型算术：面板 `--ya-panel-w: 360px`、`--ya-font: 9px`、`--ya-line: 11px`；`#ya-log` 左右 padding 各 6、记录行左右 padding 各 2 → 内容宽 `344px`；最长一条记录 `⚙`1 + 标签 32 + ` · `3 + 状态 40 = `76` 字 ≈ `684px` → 折 `2` 行 → 行高 `22px`（> 0，且不超 2 行说明截断生效）。
- 窄窗口：854×480、GUI 缩放 2 → GUI 宽 `427px` ≥ 面板 `360px`，面板塞得下。
- 画出来不是气泡：`ToolCallLog.Entry.html()` 不含 `ya-msg`、失败行带 `ya-tool-fail`、`title` 是全文；失败色 `#f6c9c5`，R(246) > G(201) > B(197) 且 R−G = 45 ≥ 30。

> 真机 `YumoAiLayoutDump` 读数**没跑**：需要起 MC 客户端、占机器槽位，本轮槽位不在手上。上面的读数是静态契约 + 盒模型推导，属于可复现的离线证据；真机终验按 GATES.md 里「界面变更验收顺序」留本机。

### G-AICORE-39 全量单测 + 构建
- `./gradlew test --console=plain` → `BUILD SUCCESSFUL`；`build/test-results/test/*.xml` 聚合 `tests=184 failures=0 errors=0 skipped=4`（4 skip 全是 `ManualNodeE2ETest`，要真引擎，一直 skip）。
- 新增 6 个测试类共 37 条：`ToolCallLogTest` 10、`ChatLogHtmlTest` 7、`PlanTextTest` 9、`PlanDetailWiringTest` 5、`ToolRecordsStayOutOfContextTest` 3、`ToolRecordLayoutTest` 3；另有 `PlanCardTest`（17）与 `AuiPageCssTest`（8）按新界面改写。
- `./gradlew build --console=plain` → `BUILD SUCCESSFUL`（`check` 含全量 test）。

### G-AICORE-40 版本与制品
- `gradle.properties`：`mod_version=1.1.3`。
- `./gradlew publishToMavenLocal` → `BUILD SUCCESSFUL`。
- `~/.m2/repository/com/yumo233/yumoai/1.1.3/yumoai-1.1.3.jar`：`54855747` 字节；同目录 `yumoai-1.1.3.pom`、`yumoai-1.1.3.module`。
- jar 内 `META-INF/neoforge.mods.toml`：`version="1.1.3"`；共 152 个条目，含 `yumoai-ai/pages/plan-detail.html`。

## 已知限制
- 真机布局 dump / 截图未做（槽位不在手上）；G38 是离线证据，真机读数等本机终验补。
- 记录行不参与 `hud` 那份简化文档，只在聊天屏 `#ya-log` 里。
- 记录 80 条封顶，超出挤掉最老的；清空聊天（`clearHistory` → `resetChatState`）时一起清。
- 计划文字清洗是正则拍平，模型要是写出「用某工具做某事」这种没英文名的中文工具描述，清洗不会动它（只认 snake_case 与固定字段词）。

## CI
PR `#12`（分支 `YuMo-233/chat-tool-records`）→ `build` pass 57s，`e2e` skipping（只在 main push 跑）。CI 日志：`Unit tests BUILD SUCCESSFUL in 23s`、`Datagen BUILD SUCCESSFUL in 14s`、`Build jar BUILD SUCCESSFUL in 3s`，三件套全过，跑的是同一套 `./gradlew test/build`（无 MC 客户端、不占槽位）。
