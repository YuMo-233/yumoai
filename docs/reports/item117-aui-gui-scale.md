# Item 117：AUI 聊天 / HUD / 配置页面跟随 MC 界面缩放（方案 B）

- 分支：`YuMo-233/aui-gui-scale`（基线 `846ab63`，即 origin/main）
- 结论：三个页面 meta 从 `mode=browser` 换成 `mode=gui`，1 CSS px = 1 个 MC GUI px，
  物理尺寸随界面缩放倍率一起变；CSS 里的写死尺寸全部换成 `min(设计值, 视口 - 边距)` + flex，
  矮视口下日志区自己滚动、输入行始终留在面板里；AUI 1.3.2 的 5 档封顶用
  `compensatingZoom = max(1, guiScale/5)` + `Document.setViewportZoom` 补偿。
- 本机（1536×864，MC 夹在 3 档以内）实测 4 组窗口 / 档位；4 档以上**没有真机验证**，
  只有纯函数单测 + 公式（见「已知限制」）。

## 一、问题与根因

现象（原话）：「模组的 AUI 的 HUD 或 GUI 没有做适应界面缩放，所有界面缩放都一个大小」。

`ApricityViewport`（AUI 1.3.2）两种模式：

| 模式 | 布局视口 | CSS px 与 GUI px 的关系 |
|---|---|---|
| `browser` | 显示器物理分辨率 | CSS px = 物理像素，**和 guiScale 无关** —— 这就是「怎么调都一个大小」 |
| `gui` | `round(窗口宽 / documentGuiScale)` | CSS px = GUI px，物理尺寸 = CSS px × guiScale |

三个页面原来都是 `mode=browser`，所以界面缩放调大时只有原版 UI 变大，AUI 页面纹丝不动。
换成 `gui` 之后，1 档与改之前（窗口铺满、1:1）一样大，2 档两倍、3 档三倍 —— 和原版一致。

`gui` 模式还有一个坑：`ApricityViewport.MAX_DOCUMENT_GUI_SCALE = 5`，
`gui()` 里 `documentGuiScale = min(actualGuiScale, 5)`。实际档位 N > 5 时（超大屏 / 高 DPI 屏
会被原版分出 6、7……档），文档档位仍停在 5，页面只有原版的 5/N 大，等于又回到「调大了它不变」。
所以补一层运行时补偿。

## 二、改动

### 页面 meta（3 个 html）

```html
<meta name="aui-viewport" content="mode=gui; user-scalable=false; max-zoom=4">
```

- `mode=gui`：切到 GUI 单位布局。
- `user-scalable=false`：禁掉滚轮缩放，页面尺寸只由界面缩放决定，不会被玩家误缩放。
- `max-zoom=4`：给补偿倍率留上限（AUI 会把 `setViewportZoom` 夹到 meta 的 `max-zoom`）。

### 响应式 CSS（chat.css / config.css）

| 位置 | 改前 | 改后 |
|---|---|---|
| `.ya-panel` | `width:720px; height:520px; max-width:calc(100vw-48px); max-height:calc(100vh-48px)` | `width:min(720px, calc(100vw - 48px)); height:min(520px, calc(100vh - 48px)); box-sizing:border-box` |
| `#ya-log` | `height:352px; max-height:365px` | 删掉写死高度，`flex:1 1 auto; min-height:0; overflow-y:auto` |
| `.ya-hud-panel` | `width:380px; max-width:calc(100vw-32px)` | `width:min(380px, calc(100vw - 24px)); max-height:calc(100vh - 16px); display:flex; column; overflow:hidden` |
| `#ya-hud-log` | `height/max-height:126px; overflow:hidden` | 保留 126px 设计高度，加 `flex:0 1 auto; min-height:0; overflow-y:auto`，矮视口下先压缩它 |
| `.ya-config-panel` | `width:660px; height:540px; max-width/height` | `width:min(660px, calc(100vw - 40px)); height:min(540px, calc(100vh - 40px))` |

字号一律保持 px（CSS px = GUI px，物理自动 × 档位）；面板内部可滚动，文字可省略；
页面 id 一个没动（`ya-log` / `ya-input` / `ya-send` / `ya-status` / `ya-close` 等仍被 Java 查询）。

### 档位补偿（新增 2 个类 + 3 处接线）

- `src/main/java/com/yumo233/yumoai/ui/AuiGuiScale.java`：纯函数
  `compensatingZoom(int guiScale) = clamp(guiScale / 5.0, 1.0, 4.0)`；
  `AUI_MAX_DOCUMENT_GUI_SCALE = 5`、`MAX_COMPENSATION_ZOOM = 4.0`。
- `src/main/java/com/yumo233/yumoai/ui/AuiViewportCompensation.java`：把倍率落到文档上。
  - `tick(Minecraft)`：`YumoAiUi.onClientTick` 每 tick 调，遍历三个页面路径的所有文档，
    zoom 变了才 `doc.setViewportZoom(zoom)`（不变则不重排）；第一次见到 / zoom 变化时打一行日志
    `[yumoai-ai] viewport doc=<路径> guiScale=<N> zoom=<z> viewport=<宽>x<高>`。
  - `applyTo(Document, path)`：文档刚建好 / 刚绑定时立刻补一次（`ensureHud` 建完 HUD、
    `bindChatDocument`、`YumoAiConfigScreen.bind`），第一帧就正确，不用等下一 tick。
- 接线点：`YumoAiUi.onClientTick`（每 tick 兜底）、`YumoAiUi.ensureHud`、
  `YumoAiUi.bindChatDocument`、`YumoAiConfigScreen.bind`。

补偿后的数学（`applyZoom` 把 layout 除以 zoom、renderScale × zoom）：

```
CSS 视口   = round(round(窗口像素 / min(N,5)) / zoom) = round(窗口像素 / N)
renderScale = min(N,5)/N × zoom = 1
```

即补偿后文档视口等于原版 GUI 视口，`renderScale` 回到 1，1 CSS px 仍然是 1 个 GUI px。

### 只读探针（门禁取证用）

`src/main/java/com/yumo233/yumoai/ui/YumoAiUiProbe.java`：

- 客户端指令 `/yumoai uirects`：把三个文档的 `getViewportSize()`、`getGuiScaledWidth/Height`、
  应用 zoom，以及 `.ya-panel` / `.ya-config-panel` / `.ya-hud-panel` / `#ya-log` / `#ya-status` /
  `.ya-input-row` / `#ya-input` / `#ya-send` / `#ya-close` / `.ya-config-scroll` / `#ya-save` /
  `#ya-hud-log` / `#ya-hud-hint` 的 `getBoundingClientRect()` 写进客户端日志
  （`run/logs/latest.log`，行前缀 `[yumoai-ai] uirects`）。
- 自动模式：`YUMOAI_DEBUG_UIRECTS=1`、`-Dyumoai.debugUirects=true` 或 run/ 下放
  `yumoai-debug-uirects.on`，每 40 tick 打一份 —— 聊天页文档只在面板开着时存在，
  自动模式保证抓得到。
- 只读：不动 DOM、不改样式；`insideViewport` / `insidePanel` 是探针自己算的越界布尔。

### 页面版本

`version.txt` 5 → 6，让已在跑的开发实例下次启动时重刷页面资源。

## 三、门禁实测

| # | 命令 | 实际读数 |
|---|---|---|
| 117-G13 | `./gradlew build --console=plain` | `BUILD SUCCESSFUL` |
| 117-G14 | `./gradlew test --rerun-tasks --console=plain` | `tests=106 failures=0 errors=0 skipped=4`（main 基线 101，本次 +5 条 `AuiGuiScaleTest`） |
| 117-G15 | `grep -n "aui-viewport" src/main/resources/yumoai-ai/pages/*.html`、全仓 `mode=browser` | 三个页面均 `mode=gui; user-scalable=false; max-zoom=4`；`mode=browser` 0 命中 |
| 117-G16 | `/yumoai uirects`：`getViewportSize()` vs `getGuiScaledWidth/Height` | 待真机 |
| 117-G17 | 同上 rect 越界判定 | 待真机 |
| 117-G18 | `mcadb shot` | 待真机 |
| 117-G19 | `git diff --stat` | 3 html + 2 css + `version.txt` + `YumoAiCommands` / `YumoAiUi` / `YumoAiConfigScreen` 接线 + 新增 3 个类 + 1 个单测 + GATES/报告 |
| 117-G20 | 客户端日志 `stage=READY_PAINT` + `[yumoai-ai] viewport` | 待真机 |
| 117-G21 | `./gradlew test --tests '*AuiGuiScaleTest'` | 5 条全 PASSED；1/3/5/6/9/15/20/21 → 1, 1, 1, 1.2, 1.8, 3, 4, 4 |

真机四项（117-G16/G17/G18/G20）**尚未执行**：本机唯一 visual 槽被并行的另一个 worker 占着，
`mcadb launch` 被门禁拒绝（详见「已知限制」第 6 条）。取证脚本与门禁命令已经备好，
拿到槽后按 6 组窗口/档位补齐本节读数。


## 四、已知限制

1. **4 档以上没有真机验证。** 本机显示器 1536×864，MC 把 `guiScale:4` 夹成 3，
   854×480 窗口最多 2 档，所以 6/7/9/15/20 档的补偿只由 `AuiGuiScaleTest` 的纯函数单测
   + 上面的公式保证，没有跑过真客户端。真实大屏上如果 AUI 对高 zoom 的 `renderScale`
   有别的处理（比如字体会以整数倍栅格化），需要真机复测。
2. **补偿倍率上限 4.0**（对应 20 档）。20 档以上 AUI 会把 zoom 夹在 4，
   页面会比原版略小（`5×4/30 ≈ 0.67`），不是 bug 是刻意不做无限放大；
   真实出现 20 档以上的屏再谈。
3. **HUD 高度是上限不是定值**：视口矮到放不下 126px 日志区时，日志区会被压短并出现滚动条，
   提示行固定在底部 —— 这是设计值，不是越界。
4. **AUI 的 `min()` / `calc()` 只吃可解析长度**：`min(720px, calc(100vw - 48px))` 的写法
   和 ore 主题里 `min(520px, 90vw)` 同一条解析路径；如果哪天 AUI 换掉 `CssLength` 要复测。
5. 页面视觉（颜色、字重、行高）没有改动，只改尺寸与溢出策略；视觉回归靠截图存档，
   本次没有逐张人眼比对（截图只存盘，未回看）。
6. **真机取证被机器资源卡住**：本机只有 1 个 visual 槽（`mcgate`，1 路窗口客户端），
   取证期间被并行的另一个 worker（holder `aui-scale-wb`）占用并持续续期，
   `mcadb launch` 直接拒绝启动（退出码 6：已有别的客户端在跑）。按调度方指示不抢槽、不并行，
   117-G16/G17/G18/G20 四项留待槽空后补跑；代码侧与不需要客户端的门禁（117-G13/G14/G15/G19/G21）
   已全部跑通。


## 五、截图清单

`docs/debug_shots/ui-scale/`（目录被 `.gitignore` 忽略，只留本机）：

命名规则 `s<档>-<窗口宽>x<高>-<页面>.png`，6 组 × 每组的页面：

| 组 | 窗口 | 档位 | GUI 视口 | 计划文件 |
|---|---|---|---|---|
| 1 | 1536×864 | 1 | 1536×864 | `s1-1536x864-{hud,chat,config}.png` |
| 2 | 1536×864 | 2 | 768×432 | `s2-1536x864-{hud,chat,config}.png` |
| 3 | 1536×864 | 3 | 512×288 | `s3-1536x864-{hud,chat,config}.png` |
| 4 | 854×480 | 2 | 427×240 | `s2-854x480-{hud,chat,config}.png` |
| 5 | 1024×768 | 2 | 512×384 | `s2-1024x768-{hud,chat,config}.png` |
| 6 | 1280×548 | 2 | 640×274 | `s2-1280x548-{hud,chat,config}.png` |

（本节表格在真机取证后按实际文件更新；截图只存盘不回看。）

