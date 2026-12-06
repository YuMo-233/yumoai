# HUD 修复交付报告（Item #56）

> 仓库：`D:\app\yumoai`（worktree：`C:\Users\Administrator\orca\workspaces\yumoai\YumoAI-HUD-修复`）
> 分支：`YuMo/hud-fix`（工作树分支 `YuMo-233/YumoAI-HUD-修复`）
> 采样日期：2026-12-04　环境：Minecraft 1.21.1 / NeoForge 21.1.268 / ApricityUI 1.3.2 / yumoai 1.0.2

## 1. 现象与根因

现象：`/yumoai hud on` 聊天栏回「HUD 已打开。」、`config/yumoai-client.toml` 里 `hud.enabled=true`，但画面里永远看不到 HUD，改贴角、改偏移也没有任何变化。

根因（到 AUI 1.3.2 源码里核过）：

- 旧实现用 `ApricityUI.createInWorldDocument(HUD_PATH)` 建 HUD 页面，落到 `Document.create(path, true)`，文档标记 `inWorld = true`。
- AUI 的普通界面渲染只收「平面文档」：`Base.isFlatDocument`（`Base.java:299`）要求 `doc != null && !doc.inWorld && !doc.isManuallyRendered`；`Client.drawScreen` / `Client.drawOverlay` 都不会画 `inWorld` 文档。
- `inWorld` 文档只有一种画法：被塞进 `ApricityUI.createWorldWindow(...)` 的窗口列表，由 `WorldWindowRenderer` 在世界里画。本模组从来没建过世界窗口，所以这份 HUD 文档被创建、被排版、被更新，就是没人画。

结论：不是配置没存、不是文案没刷、不是 DOM 没更新，是**页面类型选错了**——HUD 要的是「叠在游戏画面上的平面文档」，不是「画在世界里的文档」。

## 2. 实现路线

改动只在一处：`src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java`。

1. `ensureHud` 里把 `ApricityUI.createInWorldDocument(HUD_PATH)` 换成 `Document.create(HUD_PATH)`。
   - `Document.create` → `DocumentRegistry.createInternal(path, timing, deferInitialCommit=false)`，同步建文档、同步 refresh，建完就能取到 `#ya-hud-panel`。
   - 不用 `ApricityUI.createDocument(...)`：它会顺手 `setReloadPersistent(true)`，persistent 平面文档在「有界面」时也会画（会叠在背包 / 暂停界面之上）。
   - 非 persistent 的平面文档只在 `screen == null` 时由 `Client.drawOverlay`（`RenderGuiEvent.Post`）绘制：只画在游戏画面上，界面一开就自动让位，天然不挡聊天输入，也不进服务端、不影响别的客户端。
2. 关闭路径不变：`removeHud()` → `ApricityUI.removeDocument(HUD_PATH)` → `DocumentRegistry.remove(path)` 把同 path 的文档 `disposeLifecycle` 并移出列表，下一帧起不再参与绘制。
3. 加了统计（H7）：整页重建次数取 `Document.getRefreshGeneration()` 的增量，日志重排次数、DOM 更新次数与累计耗时自己计数，AUI 绘制耗时取 `FrameTimingHud.frameStatsText()`（AUI 配置 `debug.frameTimingHud=true` 时才采样）。HUD 关掉 / 退出世界时把一行 `[yumoai-ai] HUD 统计：…` 打进 `logs/latest.log`。
4. 去重：`#ya-hud-hint` 文本没变就不再 `setTextContent`（这个方法即使内容相同也会先清子节点、让文本缓存失效）；`#ya-hud-log` 也只在内容 key 变化时整段重建。

页面、CSS、元素 id（`#ya-hud-panel` / `#ya-hud-log` / `#ya-hud-hint`）、用户可见文案全部没改。

## 3. 门禁结果（H1–H8）

逐条原文在 [`GATES.md`](GATES.md) 的「HUD 修复门禁（Item #56）」，这里只列关键数：

- 改动前 jar：**54,680,754 B**，`META-INF/jarjar/` **26** 条（这是 jarjar 计数基线，先记下来再动代码）
- 改动后 jar：**54,683,339 B**，sha256 `8c4992bc6e173ee034c2e78efab6cb5c08177dadb4544450beaff75bb8f2778d`，zip 条目 78，`META-INF/jarjar/` **26** 条（与改动前一致）
- `mods.toml`：`modId="yumoai"`、`version="1.0.2"`、`authors="郁子酱社区 (YuMo233)"`
- jar 内 `yumoai-ai/pages/chat-hud.html` 命中 1 条
- `publishToMavenLocal`：`BUILD SUCCESSFUL in 4s`，`~/.m2/repository/com/yumo233/yumoai/1.0.2/yumoai-1.0.2.jar` = **54,683,339 B**（`.pom` 992 B、`.module` 2,075 B），与 `build/libs/` 那份同尺寸
- `runData`：`BUILD SUCCESSFUL in 19s`，退出码 0

## 4. 实测

环境：`./gradlew runClient`（`run/mods/aiscaffold-1.0.0.jar`，HTTP 在 25599），GUI 缩放 2（427×240 GUI / 854×480 物理），世界 `hudshot-2`（创造），本地引擎 `llama-server.exe` 端口 11439。截图全在 `docs/debug_shots/`（该目录已 gitignore）。

### 4.1 看得见 / 关得掉（H3、需求 1、6）

| 图 | 字节 | 说明 |
|---|---|---|
| `h3-on.png` | 313,021 | `bottom-left 10 10`，面板与「按 V 说话」清晰可见 |
| `h3-off.png` | 298,851 | 同机位，`/yumoai hud off` 后面板整体消失，无残留 |
| `h4-corners.png` | 608,966 | 2×2 拼图（1712×964）：左上 / 右上 / 左下 / 右下，四格位置各异 |
| `h4-offsets.png` | 643,403 | 2×2 拼图（1712×964）：`bottom-left 10 10` / `bottom-left 400 10` / `top-right 10 300` / `top-right 300 10`，x/y 位移肉眼可辨 |

单张 `corner-*.png` 各约 308–318 KB，`off-*.png` 各约 311–316 KB。

### 4.2 三种文案（H5、需求 2）

| 图 | 字节 | 文案 |
|---|---|---|
| `h5-idle2.png` / `h5-idle2-crop.png` | 343,672 / 39,263 | `引擎：未启动`（金色，日志区空） |
| `h5-ready2.png` / `h5-ready2-crop.png` | 413,004 / 39,353 | `按 V 说话` |
| `h5-busy-hud3.png` / `h5-busy-hud3-crop.png` | 385,080 / 45,517 | `AI 正在想…`，同屏日志区有「你：…」「AI：…」 |
| `h5-busy-real.png` / `h5-busy-real-crop.png` | 388,047 / 48,017 | 同上，另一次采样 |

提示：平面文档只在 `mc.screen == null` 时绘制，所以「想的过程中」这张必须先 Esc 关掉面板再截 —— 这不是 bug，正是「HUD 不叠在界面上」的结构保证。

### 4.3 不抢鼠标、不拦点击（H6、需求 4）

- 转视角：真鼠标 `SendInput MOUSEEVENTF_MOVE` 相对位移 260/-70，`yaw` **61.05 → 98.1**、`pitch` **8.25 → -1.5**，`mouseGrabbed` 全程 true。图 `h6-HUD-on-before.png` / `h6-HUD-on-after.png`。
- 点物品栏：真键盘 `E` 开出创造背包（`screen=CreativeModeInventoryScreen`，`mouseGrabbed=false`），图 `h6-inv-open.png`；世界里按数字键 3 后 `heldItem` 从 stone 变 null、hotbar 高亮移到第 3 格，图 `h6-key3.png`。
- 按 V 开面板：`POST /api/input/key {"key":"V"}` → `code=86`，`screen=com.yumo233.yumoai.ui.YumoAiUi$ChatScreen`；`ENTER`（`code=257`、`mode=screen`）能发送，`ESC`（`code=256`）关面板回世界。
- 不挡聊天输入：`T` 开出原版 `ChatScreen`，图 `h6-chat-input2.png`（283,360 B），聊天输入框在最下方，HUD 不覆盖（界面开着时 HUD 根本不画）。
- 不挡接管胶囊：胶囊在 `RenderFrameEvent.Post` 以 `LOWEST` 订阅（`AiscaffoldClient.java:43`），是整帧最后画的；AUI 的 HUD 走 `RenderGuiEvent.Post`（`Client.java:222`），比它早，**胶囊永远盖在 HUD 之上**。同帧桌面截屏 `desk-caps-tl.png` 里两样同时在画；像素扫描出的胶囊强调条 `bbox=(246,12)-(605,13)`（物理像素）与 `TakeoverOverlay.java:28-32` 的 `WIDTH=180/HEIGHT=20/TOP_MARGIN=6` 完全对上（GUI 坐标 x 123–303、y 6–26）。

### 4.4 性能（H7、需求 7）

测法：`/yumoai hud on` → 静置 10.00 s（`python time.time()` 前后差）→ `/yumoai hud off`，模组在关的时候把一行统计打进 `logs/latest.log`（`YumoAiUi.removeHud`）。

```
HUD 统计：存在 10.3 秒，整页重建 0 次，日志重排 2 次，DOM 更新 54 次 / 累计 1.231 ms（avg 0.0228 ms）；AUI 绘制耗时 max/min/avg = max 0.48 ms  min 0.18 ms  avg 0.22 ms  g 13 img 7 sb 22  ly 0 tf 0
HUD 统计：存在 1513.3 秒，整页重建 0 次，日志重排 8 次，DOM 更新 7574 次 / 累计 83.211 ms（avg 0.0110 ms）；AUI 绘制耗时 max/min/avg = max 0.39 ms  min 0.19 ms  avg 0.24 ms  g 13 img 7 sb 22  ly 0 tf 0
```

- **静止 10 秒页面重建次数：0**（整页重建 = `Document.getRefreshGeneration()` 的增量；挂 1513 秒那次也是 0，说明不是每帧重建）
- 单次 DOM 更新 0.0228 ms / 0.0110 ms；AUI 每帧绘制 avg **0.22–0.24 ms**、最慢帧 **0.48 ms**（`FrameTimingHud` 120 帧滑窗）
- `ly 0` = 布局 0 次，静止时不重排版
- 面板开着时 AUI 整体（HUD + 面板 + 光标）`max 0.84 ms min 0.30 ms avg 0.46 ms`（`g9-panel-after-restart.png` 左上角那行绿字）

内存（同一客户端会话，`Get-Process` 读数）：HUD off → `ws=1558 MB / private=2571 MB`；`hud on` 后 → `ws=1568 MB / private=2580 MB`，即 HUD 文档常驻大约 **+10 MB**（一次采样，含 AUI 文档与绘制缓存，不是精确增量）。

### 4.5 关掉就没了（需求 6）

`hud off` → `removeHud()` → `ApricityUI.removeDocument(HUD_PATH)`，文档 `disposeLifecycle` 并从列表移除；同一机位截图对比见 4.1，`h3-off.png` 与开之前的世界画面一致，没有残影，也不再进绘制循环（日志里统计行只在关的那一刻打一次）。

## 5. 已知还没修的

- **G12 `/yumoai config` 走命令通道打开界面会把客户端崩掉**（本轮 15:35 复现：`java.lang.NullPointerException: Cannot invoke "net.minecraft.client.Minecraft.getNarrator()" because "this.minecraft" is null` at `Screen.shouldRunNarration(Screen.java:536)` ← `GameRenderer.render`，崩溃报告 `run/crash-reports/crash-2026-12-04_15.35.16-client.txt`）。这是 `docs/debug_md/yumoai_debug.md` 里既有的「走命令通道开界面」缺陷（该模组自己从键位/按钮开界面没问题），不在本单范围内，没动。因此 G12 本轮只验到「配置页能打开」这条既有结论，没有重新截图。
- **G9（重启后对话为空）**本轮补验了：客户端重启后按 V，面板显示「还没有聊过。说点什么吧，比如『讲个冷笑话』。」，图 `g9-panel-after-restart.png`（215,208 B）。
- **顶角贴着胶囊时会和它共处一屏**：把 HUD 锚到 `top-left` / `top-right` 且偏移很小时，面板的顶栏与胶囊水平方向会重叠。胶囊由脚手架模组以 `LOWEST` 优先级最后绘制，所以**它永远看得见、不会被 HUD 盖住**；被盖住的是 HUD 面板自己的那一角。默认锚点是 `bottom-left`，完全不相交。要做干净得让 HUD 自己认「顶部中间预留一条带子」，那要引入跨模组知识，这轮没做。
- **AUI 面板输入框光标越界崩溃**（`code` 未随 `setValue("")` 归零 → `AbstractText.insertText` 里 `value.substring(0, cursor)` 越界）已修：发送后调用 `editable.setSelectionRange(0,0,"none")`，清空内容时一并归零光标。实测「发一句 20 字 → 再开面板打第二句并发送」不再崩。
- **`-fa on` 这类引擎参数**、`runData` 会生成 `src/generated/resources/.cache` 让 jar 变大的老坑仍然存在，见 GATES.md 里那两条。
- HUD 的日志区固定 6 行（`HUD_LINES=6`），更早的内容不滚动保留 —— 这是 v1 故意不做。
