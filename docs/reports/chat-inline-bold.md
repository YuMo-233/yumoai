# 聊天气泡里的 `**` Markdown：链路核查与工具块补漏

> 仓库：`YuMo-233/yumoai` ／ 分支 `YuMo-233/chat-bold-mark`
> 基于：`main` @ `b7738e2`（PR #28 合并后）

## 一句话

气泡正文的 `**粗体**` 早在 `d4c9d00` 就由 `core/YumoAiInlineHtml.toHtml()` 处理了，本轮逐处核查确认玩家/AI 气泡、照片 caption、错误气泡、流式气泡、计划卡片全部走它；**唯一绕过的是工具调用记录块**（`ToolCallLog` 自己的 `esc()`），已按「只修这一条路径」补上，其余未动。

## 链路清单（`ChatLogHtml` 拼 HTML 的每一处）

| 位置 | 走哪儿 | 结论 |
|---|---|---|
| 玩家/AI 气泡正文 `ChatLogHtml.java:349` | `bubbleText(text)` | ✅ 经 `toHtml` |
| 照片气泡 caption `ChatLogHtml.java:336` | `bubbleText(caption)` | ✅ |
| 错误气泡 `ChatLogHtml.java:187` | `bubbleText(errorText)` | ✅ |
| 流式气泡 `ChatLogHtml.java:196`、`YumoAiUi.java:1179` | `bubbleText(liveText)` | ✅ |
| 整块消息区 `YumoAiUi.java:1210` | `ChatLogHtml.build(...)` | ✅ |
| 照片 `src` `ChatLogHtml.java:320` | `YumoAiInlineHtml.toHtml(imagePath)` | ✅（路径也过一遍转义） |
| 计划卡片 `PlanCard.java:125,133,166,170,215` | `YumoAiInlineHtml.toHtml(...)` | ✅ |
| 计划详情页 `PlanDetailScreen.java:177` | `PlanCard` 产出的 HTML | ✅ |
| 空态提示 `ChatLogHtml.java:158` | 直接拼 `emptyHint` | ⚠️ 不转义，但内容是本插件写死的文案（如「还没有聊过。」），不含模型内容，不构成绕过 |
| **工具调用记录块 `ToolCallLog.java:122,126,129`** | 自己的 `esc()` | ❌ **绕过**（本轮已修） |
| HUD 行 / HUD 提示 / 状态行 `YumoAiUi.java:895,905,1136` | `setTextContent` | ⚠️ 纯文本节点，内容是节点名/引擎状态，不含模型回复，无需 HTML 化 |

`bubbleText` 本体在 `ChatLogHtml.java:374-378`：`YumoAiInlineHtml.toHtml(text)` 之后再把 `\r\n` / `\n` 换成 `<br>`，所以加粗与硬换行是同一条路径上的一前一后。

## 修了什么（只修绕过的那条）

1. `src/main/java/com/yumo233/yumoai/ui/ToolCallLog.java`
   - 工具名、标签、结果三处**可见文本**：`esc(clip(...))` → `YumoAiInlineHtml.toHtml(clip(...))`。
   - `title` 属性（`ToolCallLog.java:119`）与固定状态文案（`ToolCallLog.java:123`）仍用 `esc()`：属性里不能掺 `<strong>`，状态是写死的中文。
   - 顺序是「先截断、再转标记」：截断点正好把一对 `**` 切成两半时，那半个星号按不成对语义原样保留，不猜。
2. `src/main/resources/yumoai-ai/pages/chat.css:283`：补 `#ya-log .ya-tool strong { font-weight: 700; }`。原先只有 `#ya-log .ya-bubble strong`（`chat.css:278`），工具块不在 `.ya-bubble` 里，AUI 又没有 UA 默认样式表，不补这条 `<strong>` 不会真变粗。
3. `pages/version.txt` 与 `yumoai-ai/version.txt`：21 → 22（改了页面资源，两份必须同号）。

## 单测

- 新增 1 条：`ToolCallLogTest.boldMarkersAreRenderedNotLeaked`（`src/test/java/com/yumo233/yumoai/ui/ToolCallLogTest.java:131`），覆盖：成对加粗渲染成 `<strong>`、可见文字不露裸 `**`、`<img src=x onerror=...>` 仍只是文本、`title` 存原文且不掺 `<strong>`、落单 `**` 原样留字不吞字符。
- 算法本身的行为（成对/落单/空对/转义表）继续由 main 上已有的 `core/InlineMarkupTest` 10 条钉住，本轮不重复。
- CI 全量：**305 passed / 0 failed**。

## 验收

| 项 | 读数 |
|---|---|
| build job（Unit tests → Datagen → Build jar） | run `48433107314`，三步 `BUILD SUCCESSFUL` |
| e2e job（真节点 `ManualNodeE2ETest`） | success，`ManualNodeE2ETest: tests=4 skipped=0 failures=0 errors=0` |
| 首轮失败与原因 | run `48432634855` 挂在 `ToolCallLogTest.java:140`：断言写成了「整块 HTML 不含 `**`」，而 `title` 属性按设计保留原文，属断言过宽，改成剔除 `title` 属性后再断言 |
| 云端拍图 | 未跑：视觉场景 `/yumoai chatdemo` 的样例里没有带 `**` 的工具标签，拍图看不出新旧差异；要出图得往 demo fixture 加样例，超出本轮的「只修那条路径」范围 |

## 门禁

`GATES.md` 已不在仓库（`7c5cded` 之后移出 git），主检出 `D:/app/yumoai/` 下也没有该文件，本轮无法在其末尾追加。按仓库内现存最大号 `G-AICORE-68` 顺延，本轮占 **G-AICORE-69**：

> **G-AICORE-69**：聊天区可见文本的行内标记口径统一。工具调用记录块的工具名/标签/结果走 `YumoAiInlineHtml.toHtml()`（HTML 注入仍只留文本，`title` 属性只存原文，不成对的 `**` 原样保留），`chat.css` 补 `.ya-tool strong` 的 `font-weight: 700`。判据：`ToolCallLogTest.boldMarkersAreRenderedNotLeaked` 绿，且 `./gradlew test` 中 `ToolCallLogTest`、`InlineMarkupTest`、`ChatLogHtmlTest` 三组全绿。
