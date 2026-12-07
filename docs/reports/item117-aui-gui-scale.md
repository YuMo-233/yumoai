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
4. HUD 面板宽度 380 → **320**（按原版聊天框宽定，主人二次核对时拍的），底边给快捷栏让位 26px。

## 尺寸表（GUI px；乘档位 = 物理像素）

| 位置 | 旧 | 新 | 说明 |
|---|---|---|---|
| chat-screen 面板 | 720 × 520，四周留白 24 | **360 × 250**，留白 8 | 约背包两倍宽；3 档下 1080×750 物理，占屏 70%×87% |
| chat-hud 面板 | 宽 380、日志区 126、留白 10 | **宽 320**、日志区 **76**、留白 4/底边 **26** | 76 = 6 行 × 11 + 5 × 2 间距；320 = 原版聊天框宽；底边 26 = 快捷栏 22 + 4 |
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
- chat-hud：`min(320, 100vw - 8)`，高度只给 `max-height: calc(100vh - 6)`，日志区自己滚；底边固定留 26px 给快捷栏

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
- 宽度 320、字号 9、底边 26；`version.txt` 8 → 9 让已在跑的实例重刷页面资源。

## HUD 缩到 320 并给快捷栏让位（item 117 追加）

主人按「原版控件锚点表」二次核对时定的两处：HUD 宽按原版聊天框（320）收，底边把快捷栏让出来。

| 项 | 改前 | 改后 | 依据 |
|---|---|---|---|
| `--ya-hud-w` | 380px | **320px** | 原版聊天框 320 宽；380 比背包（176）两倍还宽，压在左下角太抢戏 |
| 面板底边 | `--ya-hud-margin` 4px | **`--ya-hud-bottom` 26px** | 快捷栏 182×22 居中贴底 + 4 留白；3 档实测面板 `y=226..278`、快捷栏 `y=266..288`，重叠 12 GUI px |

3 档（1536×864 窗口 → 512×288 GUI 视口）的实测重叠：

```
HUD 面板   x=10  y=226  w=380  h=52  bottom=278
快捷栏     x=165 y=266  w=182  h=22  bottom=288
重叠带     y=266..278（12 GUI px），x=165..347 里 182 px 宽全被压住
```

改后的算术（同一组）：

```
视口高 288 - 快捷栏 22 - 留白 4 = 262  →  面板底边 y_base = 262
面板顶 = 262 - 52 = 210，与快捷栏带 y ≥ 266 不相交（间距 4）
```

**坑：只改 CSS 不生效。** `positionHud()` 每帧给面板写 inline style
（`position:fixed;left:...;bottom:...;right:auto;top:auto;`），inline 优先级高于样式表，
所以 `--ya-hud-bottom` 只是给「没有 inline style 的那一帧」兜底。真正的下限写在代码里：
`YumoAiUi.HUD_BOTTOM_CLEARANCE_PX = 26`，`positionHud()` 对下边锚点（`BOTTOM_LEFT` / `BOTTOM_RIGHT`）
把 `hudOffsetY` 兜到 ≥26，上边锚点不动（顶端不需要给快捷栏让位）。
`AuiPageCssTest.hudWidthAndHotbarClearance` 钉死 CSS token（320 / 26）与 Java 常量（26）一致，
免得以后只改一边。

门禁：117-G23（HUD 宽 320、`bottom ≤ guiHeight-24` 且不与快捷栏带 `y∈[guiHeight-22, guiHeight]` 相交）。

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

## 计划卡片下方两串字叠在一起（复核缺陷，同 item 117）

### 现象：状态行上有两条字

`/yumoai plandemo` 之后（面板开着、计划卡片出现、状态行是「出错了，看下面那条红框。」），
状态行那一行有两条字：白色亮字是 `#ya-status` 自己的那句，灰色暗字是**原版 MC 聊天 HUD** 那行
（`[Yumo AI] 塞了一份示例计划，聊天面板开着，矩形已写日志（搜 uirects）。` 的第二行）。

六张 `*-plan.png` 里 **3 张有、3 张没有**（判据见下，全部程序化统计，没看图）：

| 组 | GUI 视口 | `#ya-status` y..bottom | 原版聊天带（视口高-58 .. -40） | 面板左外墨（状态行带内，物理 px） | 结论 |
|---|---|---|---|---|---|
| s3-1536x864 | 512×288 | 226..241 | 230..248 | **1450** | 叠了 |
| s2-854x480 | 427×240 | 189..204 | 182..200 | **392** | 叠了 |
| s2-1280x548 | 640×274 | 219..234 | 216..234 | **1229** | 叠了 |
| s2-1536x864 | 768×432 | 298..313 | 374..392 | 0 | 干净 |
| s1-1536x864 | 1536×864 | 514..529 | 806..824 | 0 | 干净 |
| s2-1024x768 | 512×384 | 274..289 | 326..344 | 0 | 干净 |

「面板左外墨」= 在状态行带（`#ya-status` 的 y-1 .. bottom+1，物理）里、`.ya-panel` 左边界以左的墨量
（`docs/debug_shots/ui-scale/overlap-check.py`，亮度 > 110 计一个像素）。同一带的 `chat.png`
（没开计划卡片，状态行只有一行默认提示）**六组左外墨都是 0**；`plan.png` 只有上面三组有。
面板左边界以左的墨**不可能是我们页面里的任何元素** —— 页面元素全在 `.ya-panel` 里，
而面板外还留着 8 px 页边距。

### 根因：面板半透明，把原版聊天 HUD 放进来了（不是日志溢出）

三条证据链：

1. **布局没问题**。同组 rect：s3 的 `#ya-log` 45..126、`#ya-plan` 126..222、`#ya-status` 226..241，
   三块互不重叠，日志也没越框。「`#ya-log` 被压矮后内容没裁住、最后一行画到状态行位置」这个假设
   可以否掉：`#ya-log` 是 `flex: 1 1 auto; min-height: 0; overflow-y: auto`，AUI 在 `Drawer`
   里对 `clipsOverflow()` 的元素压 MaskPushNode 裁剪区，实测 81 高只显示 3 行多、没有越界。
2. **墨在面板外**。上面 1450 / 392 / 1229 个像素全落在 x < 面板左边（s3 是 x < 76 GUI），
   页面元素到不了那里 —— 画上去的不是我们的字。
3. **那团墨锚在屏幕底、行距是原版字高**。面板左边界以左整幅高度扫描，那团墨只出现在
   GUI y **230.0..247.7**（s3）、**182.0..199.5**（854 组）、**216.0..233.5**（1280 组），
   下沿**恒等于「GUI 视口高 - 40」**（288-40、240-40.5、274-40.5），行距约 9 GUI px ——
   MC 的 `Font.lineHeight`（原版聊天每行字高），而我们页面 `--ya-line` 是 11。
   它只出现在 `plan.png`、不出现在 `chat.png`，而 `tell()` 那条消息是 `/yumoai plandemo` 自己
   发的、走原版聊天通道 —— 来源就是原版聊天 HUD。

机制一句话：`.ya-panel` 当时是 `background: rgba(0, 0, 0, 0.55)`（45% 透光），而 MC 的 `ChatHud`
在任意界面打开时照样画在左下角（底边 = GUI 视口高 - 40，每行 9 px，往上堆）。3 档 512×288 时
面板 y=19..269、状态行 226..241，正好落进聊天带 230..248 —— 原版那行白字被打过对折，透过面板
和 `#ya-status` 的亮字叠在同一行（实测我们的状态字在 GUI 229.3..237.7、原版那行在 230..238.7，
9 行里差 8 行，肉眼就是一条基线）。

为什么只有三组：面板垂直居中（`height: min(250, 100vh-16)`），3 档和两个矮视口下状态行正好落进
聊天带；档位高的两组（768×432、1536×864）面板被推到屏幕中部，状态行离聊天带还有 60–280 px。
**这不是靠视口算位置能补掉的** —— 聊天带随消息条数往上长，按当前视口算好一处，换个窗口尺寸
或聊天多几行就复发。

### 修法：把面板底做实心

`chat.css` 新增 token `--ya-surface: #0e1013`，三页最外层的面全部改走它（不再半透明）：

| 选择器 | 原背景 | 现在 | 说明 |
|---|---|---|---|
| `.ya-panel` | `rgba(0,0,0,0.55)` | `var(--ya-surface)` | 聊天页，本轮缺陷就在这 |
| `.ya-hud-panel` | `rgba(0,0,0,0.45)` | `var(--ya-surface)` | HUD 也在左下角、跟原版聊天同一块地，同一个漏法（只是还没人报） |
| `.ya-config-panel`（config.css） | `rgba(0,0,0,0.62)` | `var(--ya-surface)` | 设置页同理 |

底不透明之后，原版聊天字画在面板后面也透不上来 —— 之后无论聊天带画几行、落在哪一档，都不会再
字叠字。这是唯一不依赖视口尺寸的修法。面板内部的次级层（`.ya-header` 0.25、`#ya-status` 0.22、
`#ya-plan` 0.55、气泡 `--ore-surface-deep`）保持半透明：它们垫在不透底的面板之上，透不出原版聊天。
代价是面板不再「透出世界」，纯视觉取舍；可读性反而更好（字底下不再压着乱背景）。

两个 `version.txt` 同步 10 → 11（`pages/version.txt` 与顶层同号，`AuiPageCssTest.pageVersionFilesAgree` 钉着）。

### 门禁（这条为什么算数）

**117-G24（静态，本轮新增）** `AuiPageCssTest.panelSurfacesAreOpaqueAndStatusStaysBelowPlan`：
1. 三个最外层面板的 `background` 解开 `var()` 后必须完全不透明 —— 只认 `#rgb` / `#rrggbb` /
   `rgb()` / alpha=1 的 `rgba()`；带 alpha 的 4/8 位 hex、`transparent`、认不出来的颜色一律判红
   （认不出来就当没保证，宁红别放过）；
2. `#ya-log` 必须 `overflow-x: hidden` + `overflow-y: auto` + `flex: 1 1 auto` + `min-height: 0`
   （内容再长也只在框内滚）；
3. `#ya-plan` / `#ya-status` 都 `flex: 0 0 auto` 且不 `position: absolute|fixed`，
   且 `chat-screen.html` 里状态行排在卡片之后 —— 状态行 y 永远 ≥ 卡片 bottom。

**为什么必须静态**：像素判据分不清「我们的字」和「透上来的字」（两串在同一带、亮度相近，
截图只能看出糊），静态读样式表才分得清是哪一层漏的；而布局那半（rect 不重叠）已经是事实，
所以真正需要钉的是「面板底不透」这条不变量。

**变异自检**（证明门禁不空转）：把 `.ya-panel` 背景改回 `rgba(0,0,0,0.55)` 跑一次 → 红
（`8 tests completed, 1 failed`）；把 `.ya-config-panel` 改回 `rgba(0,0,0,0.62)` 跑一次 → 红；
改回即绿。

**117-G25（运行时，本轮新增）** `YumoAiUiProbe.emitChatStack`：每次 `uirects` dump 后对聊天页
多打一行，只拿已有 rect 做加减（不碰 DOM、不触发重排）：

```
[yumoai-ai] uistack doc=yumoai/ai/chat-screen.html planShown=true log=[45..126] plan=[126..222] status=[226..241] input=[242..265] noOverlap=true insidePanel=true
```

`noOverlap` = 日志底 ≤ 卡片顶 ≤ 卡片底 ≤ 状态行顶 ≤ 状态行底 ≤ 输入行顶；`insidePanel` = 四块都在
`.ya-panel` 里。它钉「布局半」，117-G24 钉「半透明那半」，两条合起来才把这个缺陷堵住。

**真机复拍（2026-12-07 09:31–09:43，六组全过）**：每组 `uistack` 都是
`planShown=true noOverlap=true insidePanel=true`，四块区间互不重叠：

| 组 | 面板（GUI） | log | plan | status | input |
|---|---|---|---|---|---|
| s3-1536x864（512×288） | x76 y19 360×250 | 45..126 | 126..222 | 226..241 | 241..267 |
| s2-1536x864（768×432） | x204 y91 360×250 | 117..198 | 198..294 | 298..313 | 313..339 |
| s2-854x480（427×240） | x34 y8 360×224 | 34..89 | 89..185 | 189..204 | 204..230 |
| s1-1536x864（1536×864） | x588 y307 360×250 | 333..414 | 414..510 | 514..529 | 529..555 |
| s2-1024x768（512×384） | x76 y67 360×250 | 93..174 | 174..270 | 274..289 | 289..315 |
| s2-1280x548（640×274） | x140 y12 360×250 | 38..119 | 119..215 | 219..234 | 234..260 |

### 复拍后的像素判读：叠字没了，面板变实心深灰黑

18 张截图（`docs/debug_shots/ui-scale/s{档}-{宽}x{高}-{hud,plan,config}.png`，09:32–09:43 全部重拍；
只存盘没回看，下面是程序化读数）：

1. **状态行带里只剩一行字**。阈值 60 的墨列段，六组**完全一致**：相对面板左边界
   `(8.5..34.0) / (36.5..37.0) / (44.0..109.5)` GUI px —— 总宽约 101 px，正好是状态行那 12 个字
   （"出错了，看下面那条红框。"，9 px 字号 ≈ 108 px）加标点间隙。修之前那串灰字更长
   （"…矩形已写日志（搜 uirects）"约 20 字 ≈ 180 px），如果还透上来，落在重叠组里的墨段一定会
   往右伸出到 200+ px、而且和有叠加的组（s2-1536x864 / s1 / s2-1024x768，本轮墨段同样是 109.5）
   不一样 —— 六组一模一样，说明面板里已经没有第二串字。
2. **面板底实测就是 token 色**。HUD 面板内部取样（面板顶端往下 4 GUI px 的横带）众数 RGB
   **(14, 16, 19) = `#0e1013`**，75% 像素落在 ±3 内；设置面板众数 (10, 12, 14)、69.8%。
   没有再出现「世界颜色透上来」那种每行都变的斑（修之前同样取样的亮度极差 26 左右）。
3. **面板左边界以左还有原版聊天**（1642 / 392 / 1229 个亮像素，另外三组 0）—— 不变的遗留，
   原因见已知限制第 10 条：那几行在面板外，面板裁不到。

**观感（程序化，没看图）**：三页最外层现在是一块平铺的 `#0e1013` 深灰黑，比主题消息气泡底
`#313233` 更暗一档，跟背后的世界（草地/天空亮度 80–200）反差明显；但内部层次还在 ——
`.ya-header` 白字、消息气泡 `#313233`、计划卡片 `#0e1013` 上再叠 45% 深、状态行底色再压 22%，
所以不是一整块死黑。好不好看要人眼看，图在 `docs/debug_shots/ui-scale/`，判断权交给主人/协调方。

复拍过程里踩到一个坑并已修进脚本：`run-all.sh` 的内存红线原来写 1.2 GB，而一台客户端自己就要
1.2–2 GB，第一遍六组全被判「内存不足收手」（而且是在上一组客户端还活着时测的）。改成 0.8 GB 后
六组连跑通过，最低一组实测 free=0.9 GB（1024×768@2）。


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
7. **页面副本同步**：`YumoAiRuntime.extractPages()` 从「只比 `pages/version.txt`」改成
   **逐文件 sha1 比对**（`syncResource`：内容相同就跳过，不同才覆盖），日志打
   `已同步 N 个页面文件到 …（jar version=…，本地 version=…）`。两个 `version.txt` 同步到 10，
   新增测试 `pageVersionFilesAgree` 钉住两者同号 —— 上一轮真机白拍就是栽在这（详见「真机读数」末尾）。
8. **面板底改实心**（复核缺陷，详见上一节）：`chat.css` 新增 `--ya-surface: #0e1013`，
   `.ya-panel` / `.ya-hud-panel` / `.ya-config-panel` 由半透明改走它；`version.txt` 10 → 11（两处同号）。
9. **探针加 `uistack`**：`YumoAiUiProbe.emitChatStack` 每次 dump 后多打一行聊天页的四块 rect 关系
   （`noOverlap` / `insidePanel`），`AuiPageCssTest` 新增第 8 条钉住「面板不透 + 日志裁剪 + 状态行在卡片后」。
10. **文档**：`GATES.md` 新增 117-G24（静态）/ 117-G25（运行时，待复拍）+「原版聊天 HUD 半透明漏字」坑；本报告新增复核缺陷一节、已知限制第 10/11 条。

## 门禁读数

| # | 命令 | 实际读数（2026-12-07 07:39–07:58 复跑） |
|---|---|---|
| 117-G13 | `./gradlew build --console=plain` | `BUILD SUCCESSFUL`（3s） |
| 117-G14 | `./gradlew test --rerun-tasks --console=plain` | `tests=139 failures=0 errors=0 skipped=4`（main 基线 101，本支 +12 → 本轮又 +1 条版本一致性测试，共 +13：`AuiGuiScaleTest` 6 + `AuiPageCssTest` 7） |
| 117-G15 | 三页 `mode=gui` + 全仓 `mode=browser` | ✅ 均 `mode=gui`；`mode=browser` 0 命中 |
| 117-G16 | `/yumoai uirects`：视口 vs `getGuiScaledWidth/Height` | ✅ 6/6 组 `viewport` 与 GUI 尺寸逐像素相等、`sizeOk=true`（读数表在下面） |
| 117-G17 | 同上 rect 越界判定 | ✅ 6 组各 40 个 rect，`insideViewport=false` / `insidePanel=false` **0 个**；`#ya-plan` 等 5 个元素这轮不再是 0×0（见 G18） |
| 117-G18 | `mcadb shot` ≥10 张，覆盖 6 组 | ✅ **30 张，全部是这一轮重拍**（6 组 × `hud/chat/config/plan/after`，文件时间 07:40–07:52）；`*-config.png`、`*-plan.png` 这次是真开着的界面 |
| 117-G19 | `git diff --stat` | 3 html + 2 css + 两处 `version.txt` + 补偿 / 探针 / 命令接线 / 页面解压同步 + 新增 3 类 + 测试 13 条 + GATES/报告 |
| 117-G20 | 日志 `stage=READY_PAINT` + `[yumoai-ai] viewport`；两种视口高度各测一遍 | ✅ 6 组全部 `stage=READY_PAINT` ×5（hud / chat / config / 计划卡片各触发一次）、`status=ready` 或 `ready-no-paint`、`resourceFailures=0`；`[yumoai-ai] viewport` 6 组全部 `zoom=1.00 physical=<档位>`；视口高 864/432 → HUD 104 css px，384/288/274/240 → 52 css px |
| 117-G21 | `./gradlew test --tests '*AuiGuiScaleTest'` | 6 条全 PASSED：5 档内 zoom=1、6/9/15/20→1.2/1.8/3/4、>20 夹 4、单调、1 CSS px=1 GUI px、4K 屏公式 |
| 117-G22 | `./gradlew test --tests '*AuiPageCssTest'` | **7 条**全绿：三页 mode=gui；`@media (max-height: 400px)` 存在且日志区 24 / 面板封顶 100 / 不出滚动条 / 写在基础 token 之后；矮视口 HUD 总高算术 52 ≤ 100；两份样式表无硬编码 px 字号；计划卡片高 ≤96 且字号走 token；HUD 宽 320 / 底边 26 与 Java 常量一致；两处 `version.txt` 同号 |
| 117-G23 | 真机 `#ya-hud-panel` 矩形 vs 快捷栏带 | ✅ 6/6 组 `面板 bottom = guiHeight - 26`、`≤ guiHeight-24`、且不与快捷栏带 `y ∈ [guiHeight-22, guiHeight]` 相交（读数表在下面） |

### 真机读数（2026-12-07 07:40–07:52，6 组全部重跑）

本机物理屏 1280×720，窗口尺寸靠 `run/config/fml.toml` 的 `earlyWindowWidth/Height` 钉住（见「真机取证计划」里的根因）。
每组 `<tag>` = `s<档位>-<窗口宽>x<窗口高>`。**这一轮是改了 HUD 宽 320 / 底边 26 之后、页面副本也真的换新之后拍的全部 6 组，上一轮（06:18–06:27）的读数已作废。**

| 组 | 窗口 | 档位 | 探针视口（= GUI 尺寸） | `sizeOk` | HUD `w×h` | HUD `bottom` | `guiHeight-26` | 越界 rect |
|---|---|---|---|---|---|---|---|---|
| `s3-1536x864` | 1536×864 | 3 | 512×288 | true | 320×52 | 262 | 262 | 0 |
| `s2-1536x864` | 1536×864 | 2 | 768×432 | true | 320×104 | 406 | 406 | 0 |
| `s2-854x480` | 854×480 | 2 | 427×240 | true | 320×52 | 214 | 214 | 0 |
| `s1-1536x864` | 1536×864 | 1 | 1536×864 | true | 320×104 | 838 | 838 | 0 |
| `s2-1024x768` | 1024×768 | 2 | 512×384 | true | 320×52 | 358 | 358 | 0 |
| `s2-1280x548` | 1280×548 | 2 | 640×274 | true | 320×52 | 248 | 248 | 0 |

* **117-G16 / G20**：探针 `viewport` == `mcadb status` 的 `width/height` == 窗口像素 ÷ 档位，六组零误差；
  `[yumoai-ai] viewport` 六组全是 `zoom=1.00`、`physical=<档位>`（1/2/3），补偿逻辑一次都没动过。
* **117-G23（HUD 让位）**：六组 `bottom` 都精确等于 `guiHeight - 26`，快捷栏带从 `guiHeight-22` 起算，
  所以面板底边与快捷栏之间恒有 4 GUI px 空隙；宽度六组都是 320（原版聊天框宽），比改前的 380 少 60。
* **矮视口 HUD 收高**：视口高 864 / 432 → 全量 104 css px；384 / 288 / 274 / 240 → 52 css px，全部 ≤100，
  与 `@media (max-height: 400px)` 的预期一致（432 > 400 仍是全量，384 及以下走紧凑）。
* **117-G17**：每组 40 个元素，`insideViewport` / `insidePanel` 无一个 false。
* **config 页**（原先的缺口已补齐）：六组日志每组 `path=yumoai/ai/config.html` 出现 20 次 `[AUI Open]`，
  `CONFIG_SELECTORS` 的 rect 行 30–35 条，全部 `insideViewport=true`；`*-config.png` 六张都是真开着的设置页。
* **计划卡片**：`/yumoai plandemo` 六组都生效，`#ya-plan` 稳定 `340×96`、`#ya-plan-steps` `326×38`、
  `#ya-log` 55–81 高（`#ya-log` 在 427×240 那组降到 55，其余 81），全部 `insideViewport=true`、`insidePanel=true`；
  `*-plan.png` 六张都有卡片。
* **指令通道**：每组 `commands.log` 里 `ping / hud on / uirects×3 / config / plandemo` 全部
  `{"ok": true, "executed": "client"}`、`exit=0`（原文见 `docs/debug_shots/ui-scale/s3-1536x864-commands.log`）。

#### 上一轮为什么全白拍：两个真根因（都在这一轮修掉）

1. **Git Bash 的 MSYS 路径转换**把以 `/` 开头的参数改写成 Windows 路径：
   `mcadb command "/yumoai config"` 实际发到客户端的是 `C:/Program Files/Git/yumoai config`，
   客户端回 `{"ok": false, "error": "unknown_command"}`。（对照实验：去掉斜杠的
   `command "yumoai status"` 直接 `ok:true`；`MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'` 下带斜杠也 `ok:true`。）
   修法：取证脚本顶部 `export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'`。
   顺带修了脚本里 `"ok":true` 的匹配——`mcadb` 返回是 PowerShell 缩进序列化（`"ok":  true` 中间有空格），
   硬匹配会把成功的调用判成失败（`grep -Eq '"ok":[[:space:]]*true'`）。
2. **页面副本的版本闸门比的是 `pages/version.txt`，而我只改过顶层 `yumoai-ai/version.txt`**：
   `YumoAiRuntime.extractPages()` 读的是 `yumoai-ai/pages/version.txt`，它一直停在 8，
   于是 `run/apricity/yumoai/ai/` 里的旧 CSS 从没被覆盖，真机量到的 HUD 宽度还是 380。
   修法：`extractPages()` 改成**逐文件 sha1 比对**（`syncResource`），内容不同才覆盖，版本号只作为日志信息；
   两个 `version.txt` 都同步到 10，并加测试 `pageVersionFilesAgree` 钉住两者同号。
   教训：改样式只看 `./gradlew` 绿没用，**页面是被复制到游戏目录再读的**，复制闸门写错等于没改。

## 真机取证计划

三个脚本都在 `docs/debug_shots/ui-scale/`（该目录已被 `.gitignore` 忽略，不入仓库）：

* `run-matrix.sh <窗口宽> <窗口高> <档位>` —— 单组取证；
* `run-all.sh` —— 跑全部 6 组（顺序 3 档 → 2 档 → 1 档 → 其余），每组前后各续一次槽，
  结束由 `trap` 收尾：`mcadb stop --keep-gate` + `mcgate release`；
* `arm-and-run.sh` —— 蹲槽：只有「整机 0 个 MC 客户端」且 `visual-1` 槽是 free 或别人 deadline 已过
  时才 `mcgate acquire`（这样 acquire 里的 `Clear-Expired` 没有任何客户端可杀，不会误伤别人），
  拿到就立刻 launch（没客户端时空槽 240 秒 idle 会被回收，不能提前占着），跑完自动还槽。

单组流程：改 `run/config/fml.toml` 的 `earlyWindowWidth/Height` + 改 `run/options.txt`
（`fullscreen:false` + `overrideWidth/Height` + `guiScale`）→ `mcadb stop` →
`mcadb launch --no-gate --gate-holder aui-scale-ya` → 进世界 `uiscale` → `/yumoai hud on` 截图 →
`V` 开聊天截图 → `/yumoai uirects` 打日志 → `ESC` → `/yumoai config` 截图 + `uirects` →
`/yumoai plandemo` 截图 + `uirects` → `ESC` → 拷 `run/logs/latest.log` 归档 → `after` 截图。
每组 5 张 PNG（`hud` / `chat` / `config` / `plan` / `after`），文件名前缀 `s<档位>-<窗口宽>x<窗口高>-`。

**为什么只改 `options.txt` 不够**：MC 开发运行时在 mod 加载前会先起一个「早期进度窗」
（`fmlearlywindow`，默认 854x480），加载完会把自己的尺寸写回 MC 的 `Window`
（`Minecraft.java:459` 先按 options 造 `displaydata`；`Window` 构造器第 90 行调
`ImmediateWindowHandler.positionWindow`，回调 `w->this.width=this.windowedWidth=w`；
`DisplayWindow.java:575-582` 直接 `widthSetter.accept(this.winWidth)`）。于是
`overrideWidth/Height` 白写，档位也被 480 高的自动上限压成 2。早期窗尺寸由
`config/fml.toml` 的 `earlyWindowWidth/earlyWindowHeight` 决定
（`FMLConfig.java:44-45` 定义默认 854/480；`DisplayWindow.java:120-131`
用 `parser.accepts("width").defaultsTo(EARLY_WINDOW_WIDTH)`）。该键是运行时配置，
`run/` 已被 gitignore，零仓库改动。**若真机上这条仍被写回**，就照协调方指示如实写
「窗口尺寸无法控制」，矩阵里做不到的组合写明，不凑数。

**取证纪律（硬保护，写进脚本，不靠口头约定）**：

1. `mcgate acquire` 前先 `mcgate verify --holder aui-scale-ya`，槽不是自己的就拒绝启动；
2. `mcadb launch` 的退出码必须 0，输出落盘成 `s*-launch.json` 方便排错 ——
   06:05 那轮正是失败被 `>/dev/null` 吞掉，脚本接着去驱动别人的客户端；
3. 启动后必须确认「整机只有 1 个 MC 客户端」且 `run/.mcadb-launch.json` 里的 `pid` 活着
   （`launch` 记录字段 `pid` / `port` / `project` / `holder` / `gate`）；
4. 只进本组的世界：`client.enterWorld world=uiscale || client.createWorld name=uiscale`，
   `wait_in_world` 轮 status，**世界名不等于 `uiscale` 就立刻放弃整组**；
5. 只对自己 `mcadb devices` 里那唯一一个实例发指令，出现第 2 个实例就拒绝继续。

**2026-12-07 06:05 事故（证据已作废）**：第 2、3 条当时还没写，`launch` 因「别人的客户端在跑」
退出 6 却被吞掉，脚本用 `devices` 里那个实例跑完了整组 —— 世界名
`_debug_war104_060719`、窗口 854x480，属于「画面图标」会话的 Item 104 调试世界。
那 5 张截图和探针日志都不是本工单的证据，已丢弃（截图文件仍在
`docs/debug_shots/ui-scale/s3-1536x864-*.png`，文件名会误导，读图时注意）；协调方已请对方重拍。

| 组 | 窗口 | 档位 | GUI 视口 | 文件 |
|---|---|---|---|---|
| 1 | 1536×864 | 1 | 1536×864 | `s1-1536x864-{hud,chat,config,plan,after}.png` |
| 2 | 1536×864 | 2 | 768×432 | `s2-1536x864-{hud,chat,config,plan,after}.png` |
| 3 | 1536×864 | 3 | 512×288 | `s3-1536x864-{hud,chat,config,plan,after}.png` |
| 4 | 854×480 | 2 | 427×240 | `s2-854x480-{hud,chat,config,plan,after}.png` |
| 5 | 1024×768 | 2 | 512×384 | `s2-1024x768-{hud,chat,config,plan,after}.png` |
| 6 | 1280×548 | 2 | 640×274 | `s2-1280x548-{hud,chat,config,plan,after}.png` |

**另加一组计划卡片**（`<tag>-plan.png`）：计划卡片平时要模型真调 `submit_plan` 才出现，
真机取证不能等对话，所以加了客户端指令 `/yumoai plandemo` —— 塞一份固定示例计划
（1 行摘要 + 6 步 + 1 行风险）并直接打开聊天面板，同时打一份矩形日志。
要确认的是：`#ya-plan` 高度 ≤96、`#ya-log` 没被压成 0、中文步骤能折行、两个按钮在卡片里。
探针的 `CHAT_SELECTORS` 之外另加了一组 `PLAN_SELECTORS`
（`#ya-plan`、`#ya-plan-summary`、`#ya-plan-steps`、`#ya-plan-actions`、确认 / 取消两个按钮），
`uirects` 会把它们的矩形和 `insidePanel` 一起打出来。

截图只存盘、不回看（遵守取证纪律），看图和判读归协调方。

## 已知限制

1. **4 档以上没有真机验证**：本机 1536×864 被 MC 夹在 3 档，854×480 最多 2 档；
   6/7/9/15/20 档只有纯函数单测 + 公式核对。
2. 补偿上限 4.0（对应 20 档），20 档以上 1 CSS px 会小于 1 GUI px，页面比原版略小 —— 刻意不给 zoom 无限涨。
3. 9px 字号下按钮文字若在实机上被挤，需要单独调 `.button` 的 padding，不动字号。
   这一轮六组截图都存着，肉眼判断交给主人。
4. 页面视觉（颜色、字重）没改，只改尺寸、字号与溢出策略；视觉回归靠截图存档。
5. **计划卡片已有真机读数**（原缺口已补）：六组 `#ya-plan` 稳定 `340×96`、`#ya-plan-steps` `326×38`，
   全部 `insideViewport` / `insidePanel` 为 true；`#ya-log` 在最小视口（427×240）降到 55 高，
   仍能显示 3 行多历史 —— 96 的上限用满了但没有把对话压没。
6. 矮视口 HUD 的 100 px 上限已真机验证：视口高 432 时面板 104 css px（全量 6 行，>400 不走紧凑），
   384 / 288 / 274 / 240 时统一 52 css px，全部 ≤100。
7. **真机取证依赖客户端的 `/api/clientcommand`**：本轮通道是通的（每组 `commands.log` 全部 `ok:true`），
   但两个坑要记住 —— Git Bash 会把 `/` 开头的参数转成 Windows 路径（脚本必须
   `export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'`），`mcadb` 返回是 PowerShell 缩进 JSON
   （`"ok":  true` 中间有空格，别硬匹配 `"ok":true`）。
8. **本机 RAM 只有 15.7 GB、visual 槽只有 1 个**：一组客户端约吃 2–3 GB，六组连跑时中途会掉到
   1.1 GB，取证脚本为此带 `free < 1.2 GB 收手` 的闸门（这一轮就是被它切成 3+3 两批，不是失败）。
9. **窗口尺寸只能靠 `run/config/fml.toml`**：`options.txt` 的 `overrideWidth/Height` 会被 NeoForge
   早期进度窗（默认 854×480）在启动后写回，见「真机取证计划」里的根因链。
10. **面板改实心后，面板左侧仍会看到原版聊天那几行**：它画在面板外（`.ya-panel` 左边界以左的
   8 px 页边距 + 面板没盖到的左下角），面板裁不掉它 —— 要把那几行也藏干净，只能打开界面时隐藏
   原版聊天 HUD，或者把面板挪到别的位置/缩到不压聊天带。这是设计取舍，需要主人拍板，不在 item 117 内动。
    本轮只保证**面板里不再有字叠字**（117-G24/G25）。
11. **117-G25 `uistack` 已有真机读数（缺口已补）**：2026-12-07 09:31–09:43 六组全部
    `planShown=true noOverlap=true insidePanel=true`，四块区间见上一节表。
    真机六组其余的读数（视口逐像素相等、HUD 320 宽 + 底边 guiHeight−26、40 个 rect 0 越界、
    设置页 35 个 rect、`READY_PAINT ×5`、`zoom=1.00 physical=档位`）与上一轮完全一致。
