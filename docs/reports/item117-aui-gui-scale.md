# item 117 — AUI 三个页面跟随 MC 界面缩放

分支 `YuMo-233/aui-gui-scale`。改动范围：`src/main/resources/yumoai-ai/pages/*` 的三个页面与样式、
`ui/AuiGuiScale`（纯函数）、`ui/AuiViewportCompensation`（接线）、`ui/YumoAiUiProbe` + `/yumoai uirects`（只读探针）。

## 一句话

三个 AUI 页面从 `mode=browser`（按显示器物理像素排版，界面缩放怎么调都不变）换成 `mode=gui`
（1 CSS px = 1 个 MC GUI px），尺寸与字号按**原版控件的 GUI px** 重新设计，字号统一 9 / 行高 11；
AUI 把文档档位封顶在 5 档，所以档位 > 5 时由 Java 端补 `zoom = 档位/5`。

## 根因

AUI 1.3.2 `ApricityViewport.resolveBase()`：

- `mode=browser`：`cssScale = 1`（CSS px 恒等于物理像素），窗口 1536×864 时 CSS 视口就是 1536×864。
  页面里写 720×520 等于 720 物理像素 —— 玩家把界面缩放从 1 调到 3，页面一个像素都不变。
- `mode=gui`：`documentGuiScale = min(档位, 5)`，`nodeScale = documentGuiScale/档位`，
  CSS 视口 = `round(窗口像素 / documentGuiScale)`。1 CSS px 的物理大小 = `min(档位,5) × zoom`，
  档位 ≤5 时正好等于档位 —— 和原版 UI 同一套 GUI 像素。档位 >5 时页面会被 AUI 封顶压小，
  于是有了 `zoom = 档位/5` 的补偿（`AuiGuiScale`）。

## 设计契约（主人 2026-12-07 拍板）

1. 大小参考原版控件：聊天框 320 宽、背包 176×166、快捷栏 182×22。
2. 字号统一 **9px**、行高 **11px**（= 原版一行提示字的高度），不再有 13/14/15/16/19/20 六种混排。
3. 档位 ≤ 5 不做任何整体缩放；只有档位 > 5 才用 `档位/5` 补偿 AUI 的 5 档封顶。
4. HUD 面板宽度保持 380（主人看着「大小差不多」），只缩字号。

## 尺寸表（GUI px；乘档位 = 物理像素）

| 位置 | 旧 | 新 | 说明 |
|---|---|---|---|
| chat-screen 面板 | 720 × 520，四周留白 24 | **360 × 250**，留白 8 | 约背包两倍宽；3 档下 1080×750 物理，占屏 70%×87% |
| chat-hud 面板 | 宽 380、日志区 126、留白 10 | **宽 380（不动）**、日志区 **76**、留白 4 | 76 = 6 行 × 11 + 5 × 2 间距 |
| chat-hud（矮视口） | 日志区 76 | 日志区 **24**（2 行）、面板总高 **≤100** | 视口高 ≤400 时另加 `@media`，见「矮视口 HUD 收高」 |
| 计划卡片 `#ya-plan`（main 带进来） | 字号 14/15/12、高 ≤206、留白 16/9/12 | 字号 **9**（走 `--ya-font`）、高 **≤96**、步骤区 **≤44**、留白 8/3/5 | 卡片夹在日志和状态行之间，太高会把 `#ya-log` 压到 0 |
| config 面板 | 660 × 540，留白 20 | **320 × 220**，留白 8 | 原版选项屏/快捷栏那一档；3 档下 960×660 |
| 字号 | 13 / 14 / 15 / 16 / 19 / 20 | **9**（统一） | 走 `--ya-font` |
| 行高 | 1.2–1.6 倍不等 | **11px**（统一） | 走 `--ya-line` |

控件级（同样 9px 一档）：

| 元素 | 值 |
|---|---|
| 标题行 / 设置页头 | `min-height: 16`，padding `2 4 2 6` |
| 关闭按钮 | `min-width: 24`；主题 `.button` 的 42 高、7/16 内边距被压到 `min-height:16`、`padding 1 5 3`、边框 2 |
| 发送 / 保存 | `min-width: 0` / `min-width: 30` |
| 消息气泡 | padding `2 4`、边框 2、宽度 78%（`width` 参与折行，`max-width` 不参与） |
| 状态行 | padding `1 6 2`，字体 9/11 |
| 输入行 | padding `3 6 4`、gap 4；输入框 `min-height: 16`、padding `1 4`、边框 2 |
| 设置页行 | `min-height: 14`；标签宽 56；数字框 48；端口框 44 |

视口收窄规则（任何 GUI 视口都不撑破）：

- chat-screen：`min(360, 100vw - 16)` × `min(250, 100vh - 16)`
- config：`min(320, 100vw - 16)` × `min(220, 100vh - 16)`
- chat-hud：`min(380, 100vw - 8)`，高度只给 `max-height: calc(100vh - 6)`，日志区自己滚

## 矮视口 HUD 收高（item 117 追加）

HUD 是常驻叠层，竖向吃太多会把事件日志和 LLM 面板挤掉。`chat.css` 末尾加了：

```css
@media (max-height: 400px) {
    body.ya-hud   { --ya-hud-log-h: 24px; }   /* 2 行 = 2 × 11 + 2 间距 */
    .ya-hud-panel { max-height: 100px; }      /* 总高硬上限 */
    #ya-hud-log   { overflow-y: hidden; }     /* 多出的行不画，不给滚动条 */
}
```

- 阈值是 GUI **CSS 视口高** ≤ 400：3 档（1536×864 → 512×288）、854×480@2（427×240）、
  1280×548@2（640×274）都属这一类；1536×864@2（768×432）及以上仍走 6 行全量 HUD。
- 算术：四边边框 2×2 → 4 + 上下内边距 3×2 → 6 + 日志区 24 + 提示行（3 + 3 + 1 + 11）→ **52 ≤ 100**，还有余量。
- 覆盖必须写在基础 token（`--ya-hud-log-h: 76px`）之后，同特异性下靠解析顺序赢；
  `AuiPageCssTest.compactHudMediaQueryOnShortViewport` 钉死这个顺序。
- AUI 的 `@media` 在**样式解析时**按文档视口求值（`CSS.evaluateMediaRules`），
  而视口尺寸 / 界面缩放变化时 `Document.applyViewport` → `StyleAsyncHandler.handleViewportChange`
  会整份重解析 CSS，所以改窗口、改界面缩放后会重新判，不会停在旧档位。
- 宽度 380、字号 9 都不动；`version.txt` 7 → 8 让已在跑的实例重刷页面资源。

## 合入 main 之后的计划卡片收口（同 item 117）

`origin/main` 带进来一批 G-AICORE 提交，其中 `#ya-plan` 计划确认卡片是按旧面板（720×520、16px 正文）
写的：字号 14/15/12、`max-height: 206`、`margin: 0 16px 10px`、`padding: 9px 12px 10px`。
直接合过来会在 360×250 的面板里占掉整个下半屏，把 `#ya-log` 压到 0。收口如下：

| 项 | main 原值 | 现在 | 理由 |
|---|---|---|---|
| `#ya-plan` 字号 / 行高 | 14 / 1.45 | `var(--ya-font)`（9）/ `var(--ya-line)`（11） | 跟全页一致 |
| `#ya-plan` 最大高 | 206 | **96** | 摘要 11 + 步骤 44 + 按钮 16 + 内边距 7 + 边框 4 ≈ 82，留余量 |
| `#ya-plan` 外边距 / 内边距 | `0 16px 10px` / `9px 12px 10px` | `0 8px 4px` / `3px 5px 4px` | 跟面板内边距（8 / 4）对齐 |
| `#ya-plan` 边框 / 内阴影 | 3 / 2 | 2 / 1 | 跟 `.ya-panel` 一致 |
| `#ya-plan-steps` 最大高 / gap | 104 / 4 | **44** / 1 | 4 行步骤，再多内部滚动 |
| `#ya-plan-summary` 字号 | 15 | `var(--ya-font)` | 标题靠字重，不靠放大 |
| `.ya-plan-step-detail` / `#ya-plan-risk` 字号 | 12 | `var(--ya-font)` | 同上 |
| 按钮间距 | 8 | 4 | 9px 按钮不需要那么宽的空 |

这不是顺手改的样式债：面板从 720×520 收到 360×250 之后，卡片按 main 的 206 高照样挤进来，
`#ya-log` 拿到的高度会变成 0 —— 玩家开着计划卡片就看不到聊天记录，等于计划一出来对话就瞎了。

卡片高度预算（全部 CSS px = GUI px）：

```
摘要行 11 + 步骤区 44 + 按钮行 16 + 上下内边距 7（3+4）+ 上下边框 4（2+2）= 82 ≤ 96
```

96 是硬上限（`max-height`），82 是内容撑满时的实际占用，中间 14 px 是给中文折行多出一行的余量。
步骤区 44 = 4 行 × 11，计划最多 6 步，第 5 步起在步骤区内部滚动，不再往面板要高度。

`AuiPageCssTest` 加了两条把这件事钉死，槽被占着也能拦住回退：
- `everyFontSizeUsesToken`：两份样式表里出现 `font-size: <数字>` 就红；
- `planCardFollowsCompactContract`：`#ya-plan` 字号走 token、`max-height` ≤96，
  且 `chat-screen.html` 里容器与确认 / 取消两个按钮都在。

**`/yumoai plandemo` 只是取证入口，不是新玩法**：它塞一份固定示例计划并打开聊天面板，
让门禁能截到「有计划卡片」的聊天页、能量到卡片矩形；不加任何玩法逻辑，也不改玩家路径 ——
玩家点「就这么干」走的还是 `PlanCard.confirm()` 那条原有链路。

换算示例：

| 窗口 / 档位 | GUI 视口 | 聊天面板 | 设置面板 |
|---|---|---|---|
| 1536×864 @3 | 512×288 | 360×250（物理 1080×750） | 320×220（物理 960×660） |
| 854×480 @2 | 427×240 | 360×224（高度被 min() 收到视口内） | 320×220 |
| 1024×768 @2 | 512×384 | 360×250 | 320×220 |

## 改动清单

1. **页面 meta**：三页统一 `content="mode=gui; user-scalable=false; max-zoom=4"`；
   `max-zoom=4` 只服务档位 >5 的补偿上限；`version.txt` 6 → 7（让已在跑的实例重刷页面资源）。
2. **设计尺寸 token**：`chat.css` 顶部一块 `--ya-*`，三个页面共用（config.css 也用它）；
   面板宽高、字号、行高、留白全在这里，改大小只改这一块。AUI 的 `calc()` 只支持加减，
   所以 token 之间不做乘除，需要随视口收窄的地方写 `min(token, calc(100vw - 常量))`。
3. **9px 控件覆盖**：主题的 `.button` / `.form-input` 是给 16px 正文设计的（`min-height:42`、
   padding `7 16 13`），在 `.ya-panel` / `.ya-config-panel` 作用域内压到 16 高、`padding 1 5 3`、边框 2。
4. **档位补偿**：`AuiGuiScale.compensatingZoom(档位) = clamp(max(1, 档位/5), 1, 4)`；
   `guiPixelsPerCssPixel(档位) = min(档位,5) × zoom`，1–20 档恒等于档位。
   `AuiViewportCompensation` 在文档创建、重载、改档位后统一 `setViewportZoom`，日志打
   `[yumoai-ai] viewport doc=… guiScale=… zoom=… physical=… viewport=WxH`。
5. **只读探针**：`/yumoai uirects` 把三个文档的视口、GUI 尺寸、zoom 和
   `.ya-panel` / `#ya-log` / `.ya-input-row` / `#ya-input` / `#ya-send` / `#ya-close`、
   `.ya-config-panel` / `.ya-config-scroll` / `#ya-save` / `#ya-config-close`、
   `.ya-hud-panel` / `#ya-hud-log` / `#ya-hud-hint` 的 rect 打进日志，并给 `insideViewport` / `insidePanel`
   判定；另有自动模式（`YUMOAI_DEBUG_UIRECTS=1`、`-Dyumoai.debugUirects=true` 或 `run/yumoai-debug-uirects.on`），
   每 40 tick 打一份。
6. **矮视口 HUD**：`@media (max-height: 400px)` 把 HUD 压到 2 行 + 总高 ≤100（详见下一节）。
7. **文档**：`GATES.md` 新增 117-G13…117-G21；本报告。

## 门禁读数

| # | 命令 | 实际读数 |
|---|---|---|
| 117-G13 | `./gradlew build --console=plain` | `BUILD SUCCESSFUL` |
| 117-G14 | `./gradlew test --rerun-tasks --console=plain` | 合入 main（`f997189`）后 `tests=137 failures=0 errors=0 skipped=4`（main 带进 25 条，本支 +11：`AuiGuiScaleTest` 6 + `AuiPageCssTest` 5） |
| 117-G15 | 三页 `mode=gui` + 全仓 `mode=browser` | ✅ 均 `mode=gui`；`mode=browser` 0 命中 |
| 117-G16 | `/yumoai uirects`：视口 vs `getGuiScaledWidth/Height` | 待真机 |
| 117-G17 | 同上 rect 越界判定 | 待真机 |
| 117-G18 | `mcadb shot` ≥10 张，覆盖 6 组 | 待真机 |
| 117-G19 | `git diff --stat` | 3 html + 2 css + `version.txt`（7→8）+ 补偿 / 探针 / 命令接线 + 新增 3 类 + `AuiGuiScaleTest` 6 条 + `AuiPageCssTest` 5 条 + GATES/报告 |
| 117-G20 | 日志 `stage=READY_PAINT` + `[yumoai-ai] viewport`；**两种视口高度各测一遍** | 待真机（vh≥400 时 HUD 面板 ≈104 高；vh<400 时 ≤100、HUD 日志区 24） |
| 117-G21 | `./gradlew test --tests '*AuiGuiScaleTest'` | 6 条全 PASSED；5 档内 zoom=1、6/9/15/20→1.2/1.8/3/4、>20 夹 4、单调、1 CSS px=1 GUI px、4K 屏公式 |
| 117-G22 | `./gradlew test --tests '*AuiPageCssTest'` | 5 条全绿：三页 mode=gui；`@media (max-height: 400px)` 存在且日志区 24 / 面板封顶 100 / 不出滚动条 / 写在基础 token 之后；矮视口 HUD 总高算术 52 ≤ 100；两份样式表无硬编码 px 字号；计划卡片高 ≤96 且字号走 token |

真机四项（117-G16/G17/G18/G20）尚未执行：本机唯一 visual 槽被并行的另一个 worker 占用，
`mcadb launch` 被门禁拒绝（见「已知限制」第 7 条）。取证脚本已备好，拿到槽后按 6 组窗口/档位补齐。

## 真机取证计划

`docs/debug_shots/ui-scale/run-matrix.sh <窗口宽> <窗口高> <档位>`：改 `run/options.txt`
（`fullscreen:false` + `overrideWidth/Height` + `guiScale`）→ 重启客户端 → 进世界 →
`/yumoai hud on` 截图 → `V` 开聊天截图 → `ESC` → `/yumoai config` 截图 → 抓 `uirects` 日志留档。

| 组 | 窗口 | 档位 | GUI 视口 | 文件 |
|---|---|---|---|---|
| 1 | 1536×864 | 1 | 1536×864 | `s1-1536x864-{hud,chat,config}.png` |
| 2 | 1536×864 | 2 | 768×432 | `s2-1536x864-{hud,chat,config}.png` |
| 3 | 1536×864 | 3 | 512×288 | `s3-1536x864-{hud,chat,config}.png` |
| 4 | 854×480 | 2 | 427×240 | `s2-854x480-{hud,chat,config}.png` |
| 5 | 1024×768 | 2 | 512×384 | `s2-1024x768-{hud,chat,config}.png` |
| 6 | 1280×548 | 2 | 640×274 | `s2-1280x548-{hud,chat,config}.png` |

**另加一组计划卡片**（`<tag>-plan.png`）：计划卡片平时要模型真调 `submit_plan` 才出现，
真机取证不能等对话，所以加了客户端指令 `/yumoai plandemo` —— 塞一份固定示例计划
（1 行摘要 + 6 步 + 1 行风险）并直接打开聊天面板，同时打一份矩形日志。
要确认的是：`#ya-plan` 高度 ≤96、`#ya-log` 没被压成 0、中文步骤能折行、两个按钮在卡片里。
探针的 `CHAT_SELECTORS` 之外另加了一组 `PLAN_SELECTORS`
（`#ya-plan`、`#ya-plan-summary`、`#ya-plan-steps`、`#ya-plan-actions`、确认 / 取消两个按钮），
`uirects` 会把它们的矩形和 `insidePanel` 一起打出来。

截图只存盘、不回看（遵守取证纪律）。

## 已知限制

1. **4 档以上没有真机验证**：本机 1536×864 被 MC 夹在 3 档，854×480 最多 2 档；
   6/7/9/15/20 档只有纯函数单测 + 公式核对。
2. 补偿上限 4.0（对应 20 档），20 档以上 1 CSS px 会小于 1 GUI px，页面比原版略小 —— 刻意不给 zoom 无限涨。
3. 9px 字号下按钮文字若在实机上被挤，需要单独调 `.button` 的 padding，不动字号（等真机读数）。
4. 页面视觉（颜色、字重）没改，只改尺寸、字号与溢出策略；视觉回归靠截图存档。
5. 计划卡片收口后没有真机截图：96 高的上限是按声明算的，实际中文折行后可能比预算多一行，真机要把带计划的对话截一张（117-G18 的截图清单已加 `-plan` 一组）。
6. 矮视口 HUD 的 100 px 上限现在只有**静态自检 + 算术**（`AuiPageCssTest`）；真机要跑两组视口高度：1536×864@2 的 768×432（全量 6 行 HUD）、1536×864@3 的 512×288（2 行 + 总高 ≤100）。
7. **真机取证被机器资源卡住**：本机只有 1 个 visual 槽（`mcgate`，1 路窗口客户端），
   取证期间被并行的另一个 worker 占用并持续续期，`mcadb launch` 直接拒绝启动。
   按调度方指示不抢槽、不并行，117-G16/G17/G18/G20 留待槽空后补跑；
   不需要客户端的 117-G13/G14/G15/G19/G21 已全部跑通。
