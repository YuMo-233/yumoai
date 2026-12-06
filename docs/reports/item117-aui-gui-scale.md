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
6. **文档**：`GATES.md` 新增 117-G13…117-G21；本报告。

## 门禁读数

| # | 命令 | 实际读数 |
|---|---|---|
| 117-G13 | `./gradlew build --console=plain` | `BUILD SUCCESSFUL` |
| 117-G14 | `./gradlew test --rerun-tasks --console=plain` | `tests=107 failures=0 errors=0 skipped=4`（main 基线 101，本次 +6） |
| 117-G15 | 三页 `mode=gui` + 全仓 `mode=browser` | ✅ 均 `mode=gui`；`mode=browser` 0 命中 |
| 117-G16 | `/yumoai uirects`：视口 vs `getGuiScaledWidth/Height` | 待真机 |
| 117-G17 | 同上 rect 越界判定 | 待真机 |
| 117-G18 | `mcadb shot` ≥10 张，覆盖 6 组 | 待真机 |
| 117-G19 | `git diff --stat` | 3 html + 2 css + `version.txt` + 补偿/探针/命令接线 + 新增 3 类 + 1 单测 + GATES/报告 |
| 117-G20 | 日志 `stage=READY_PAINT` + `[yumoai-ai] viewport` | 待真机 |
| 117-G21 | `./gradlew test --tests '*AuiGuiScaleTest'` | 6 条全 PASSED；5 档内 zoom=1、6/9/15/20→1.2/1.8/3/4、>20 夹 4、单调、1 CSS px=1 GUI px、4K 屏公式 |

真机四项（117-G16/G17/G18/G20）尚未执行：本机唯一 visual 槽被并行的另一个 worker 占用，
`mcadb launch` 被门禁拒绝（见「已知限制」第 5 条）。取证脚本已备好，拿到槽后按 6 组窗口/档位补齐。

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

截图只存盘、不回看（遵守取证纪律）。

## 已知限制

1. **4 档以上没有真机验证**：本机 1536×864 被 MC 夹在 3 档，854×480 最多 2 档；
   6/7/9/15/20 档只有纯函数单测 + 公式核对。
2. 补偿上限 4.0（对应 20 档），20 档以上 1 CSS px 会小于 1 GUI px，页面比原版略小 —— 刻意不给 zoom 无限涨。
3. 9px 字号下按钮文字若在实机上被挤，需要单独调 `.button` 的 padding，不动字号（等真机读数）。
4. 页面视觉（颜色、字重）没改，只改尺寸、字号与溢出策略；视觉回归靠截图存档。
5. **真机取证被机器资源卡住**：本机只有 1 个 visual 槽（`mcgate`，1 路窗口客户端），
   取证期间被并行的另一个 worker 占用并持续续期，`mcadb launch` 直接拒绝启动。
   按调度方指示不抢槽、不并行，117-G16/G17/G18/G20 留待槽空后补跑；
   不需要客户端的 117-G13/G14/G15/G19/G21 已全部跑通。
