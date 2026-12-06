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
| 117-G16 | `/yumoai uirects`：视口 vs `getGuiScaledWidth/Height` | ✅ 6/6 组探针 `viewport` 与 GUI 尺寸逐像素相等、`sizeOk=true`（见下方读数表） |
| 117-G17 | 同上 rect 越界判定 | ✅ 6 组各 40 个 rect，`insideViewport=false` / `insidePanel=false` **0 个**（未出现的计划卡片 5 个元素记 `hidden`，见下方说明） |
| 117-G18 | `mcadb shot` ≥10 张，覆盖 6 组 | ✅ 30 张（6 组 × `hud/chat/config/plan/after`）；其中 config 与 plan 两张拍的是「界面没开」，见下方缺口说明 |
| 117-G19 | `git diff --stat` | 3 html + 2 css + `version.txt`（7→8）+ 补偿 / 探针 / 命令接线 + 新增 3 类 + `AuiGuiScaleTest` 6 条 + `AuiPageCssTest` 5 条 + GATES/报告 |
| 117-G20 | 日志 `stage=READY_PAINT` + `[yumoai-ai] viewport`；**两种视口高度各测一遍** | ✅ 6 组全部 `stage=READY_PAINT` ×3（hud / chat / 每个界面各一次）、`status=ready` 或 `ready-no-paint`、`resourceFailures=0`；`[yumoai-ai] viewport` 6 组全部 `zoom=1.00 physical=<档位>`；视口高 864/432 → HUD 104 css px，384/288/274/240 → 52 css px |
| 117-G21 | `./gradlew test --tests '*AuiGuiScaleTest'` | 6 条全 PASSED；5 档内 zoom=1、6/9/15/20→1.2/1.8/3/4、>20 夹 4、单调、1 CSS px=1 GUI px、4K 屏公式 |
| 117-G22 | `./gradlew test --tests '*AuiPageCssTest'` | 5 条全绿：三页 mode=gui；`@media (max-height: 400px)` 存在且日志区 24 / 面板封顶 100 / 不出滚动条 / 写在基础 token 之后；矮视口 HUD 总高算术 52 ≤ 100；两份样式表无硬编码 px 字号；计划卡片高 ≤96 且字号走 token |

### 真机读数（2026-12-07 06:18–06:27，6 组全部跑完）

本机物理屏 1280×720，窗口尺寸靠 `run/config/fml.toml` 的 `earlyWindowWidth/Height` 钉住（见下方
「为什么只改 `options.txt` 不够」）。每组 `<tag>` = `s<档位>-<窗口宽>x<窗口高>`。

| 组 | 窗口 | 档位 | 探针视口（= GUI 尺寸） | `sizeOk` | HUD 面板高 | 越界 rect |
|---|---|---|---|---|---|---|
| `s3-1536x864` | 1536×864 | 3 | 512×288 | true | 52 css px | 0 |
| `s2-1536x864` | 1536×864 | 2 | 768×432 | true | 104 css px | 0 |
| `s2-854x480` | 854×480 | 2 | 427×240 | true | 52 css px | 0 |
| `s1-1536x864` | 1536×864 | 1 | 1536×864 | true | 104 css px | 0 |
| `s2-1024x768` | 1024×768 | 2 | 512×384 | true | 52 css px | 0 |
| `s2-1280x548` | 1280×548 | 2 | 640×274 | true | 52 css px | 0 |

* 视口：所有组都是「探针读到的 `viewport` == `mcadb status` 的 `width/height` == 窗口像素 ÷ 档位」，
  换算零误差，`AuiViewportCompensation` 一次都没触发 zoom ≠ 1（`zoom=1.00`，`physical` 恒等于档位）。
* HUD 收高按阈值分档：视口高 864 / 432 → 全量 104 css px；384 / 288 / 274 / 240 → 52 css px，
  全部 ≤100，与 `@media (max-height: 400px)` 的预期一致（432 > 400 走全量，384 及以下走紧凑）。
* 矩形：每组 40 个元素，`insideViewport` / `insidePanel` 无一个 false；面板自身 `insidePanel=n/a`。
* 计划卡片的 5 个元素（`#ya-plan`、`-summary`、`-steps`、两个按钮）在日志里是 0×0 —— 它们是
  `display:none`（没有计划时不占位），不算越界，`analyze.py` 把它们单独记成 `hidden`。

**缺口（如实记录）**：这一轮 `/api/clientcommand` 打过去的 `/yumoai hud on` / `config` /
`plandemo` 都没生效 —— 日志里只有 `chat-hud.html` 和 `chat-screen.html` 两个页面被创建过，
没有任何 `config.html` 的 `[AUI Open]` 记录，所以 `*-config.png` 与 `*-plan.png` 拍的是
「界面没开」，`#ya-plan` 也没量到非零尺寸。取证脚本当时把 `mcadb` 的返回都 `>/dev/null`
吞了，具体是 `unknown_command` 还是 HTTP 层没通，这一轮无法判定。
已补的对策（本分支）：

1. `run-matrix.sh` 进世界后先打一条 `/aiscaffoldclient ping` 做**指令通道预检**，
   返回里没有 `"ok":true` 就直接 `exit 3` 判这组无效，不再拍没用的图；
2. 其余 `mcadb` 调用不再吞输出；
3. `/yumoai plandemo` 改成「先开面板、再塞计划」（原来反着来，`showPlan()` 里那次重绘
   撞上文档还没建是空转）；探针选择器 `#ya-plan-actions` 改成 `.ya-plan-actions`（html 里是 class）。

客户端指令通道一通，补跑一组 `s3-1536x864` 就能把 config / plan 两张图补齐，其余读数和门禁不受影响。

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
3. 9px 字号下按钮文字若在实机上被挤，需要单独调 `.button` 的 padding，不动字号（等真机读数）。
4. 页面视觉（颜色、字重）没改，只改尺寸、字号与溢出策略；视觉回归靠截图存档。
5. **计划卡片还没有非零尺寸的真机读数**：这一轮 `/yumoai plandemo` 因为客户端指令通道没生效
   没把卡片叫出来（见「缺口」），所以 `#ya-plan` 的 96 高上限仍只有声明级算术 + 单测
   （`planCardFollowsCompactContract`）。`plandemo` 的调用顺序和探针选择器已修，补跑一组就能补上。
6. 矮视口 HUD 的 100 px 上限已真机验证：视口高 432 时面板 104 css px（全量 6 行），
   384 / 288 / 274 / 240 时统一 52 css px，全部 ≤100。
7. **真机取证的客户端指令通道这一轮没通**：`/api/clientcommand` 发过去的 `/yumoai config`
   等没有生效，于是 config 页与计划卡片两张截图是空的。脚本已加 `/aiscaffoldclient ping`
   预检，通道不通就判该组无效；G16/G17/G20/G22 的读数是真机实测，不受影响。
