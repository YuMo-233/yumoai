# yumoai 核心模组 · 调试手册

> 模块范围：对话面板、HUD、设置页、`/yumoai` 客户端指令、本地推理引擎（llama.cpp 侧车进程）。
> 采样基线：Minecraft 1.21.1 / NeoForge，yumoai 1.0.2，客户端窗口 854×480（GUI 缩放 2，界面坐标空间 427×240），单人世界 `dbg-1`，采样日期 2026-12-04。
> 通用方法（怎么观察、怎么操作、怎么判定卡住）见使用方的 `docs/debug_md/common_debug.md`。

---

## 1. 入口

| 想干什么 | 最短路径 |
|---|---|
| 打开对话面板 | 在世界里按 <kbd>V</kbd>（键位可改，键位名 `key.yumoai.open_chat`）；也可由使用方模组直接唤起 |
| 关闭对话面板 | 面板右上「关闭」，或按 <kbd>Esc</kbd> |
| 打开设置页 | 标题界面 → Mods → 搜「Yumo」→ 选中「Yumo AI」→ Config（走原版模组列表，能在标题界面用） |
| 设置页返回 | 右上「关闭」或 <kbd>Esc</kbd>；回来的是打开它的那个界面（从模组列表进就回模组列表） |
| 开关引擎 | `/yumoai on` / `/yumoai off` |
| 看状态 | `/yumoai status` |
| 换模型 | `/yumoai model <文件名或裸名>`（自动补 `.gguf`，大小写不敏感） |
| HUD 开关 / 挪位置 | `/yumoai hud on｜off`、`/yumoai hud pos <左上｜右上｜左下｜右下> <x> <y>` |
| 看本机硬件判定 | `/yumoai hardware`（三行：硬件数字、数字来源、判定值与当前配置值） |
| 打开设置页（指令版） | `/yumoai config` —— **只适合人手敲**，走自动化通道会崩，见 §6 |

指令都是客户端指令，不需要作弊权限，输出前缀 `[Yumo AI] `。

## 2. 锚点

本模组所有界面都是页面渲染（DOM 式），**不在原版控件树里** —— 自动化通道 dump 出来的控件清单是空的，锚点只能按「元素 id + 文本」认，或者看图。

### 2.1 对话面板

| 元素 | id | 文本 |
|---|---|---|
| 标题 | — | `YUMO AI` |
| 关闭 | `#ya-close` | `关闭` |
| 消息区 | `#ya-log` | 空态提示：`还没有聊天，说点什么吧，比如『讲个冷笑话』。` |
| 状态行 | `#ya-status` | 初值 `按 Enter 发送，Esc 关闭`；忙碌/出错时换成别的提示 |
| 输入框 | `#ya-input` | 占位 `输入想说的话，按 Enter 发送` |
| 发送 | `#ya-send` | `发送` |

### 2.2 HUD

| 元素 | id | 文本 |
|---|---|---|
| 面板 | `#ya-hud-panel` | — |
| 消息区 | `#ya-hud-log` | — |
| 提示行 | `#ya-hud-hint` | 引擎没就绪时 `引擎：未启动`；请求进行中 `AI 正在想…`；其余 `按 V 说话` |

面板不拦截鼠标，位置由配置（贴哪个角 + 偏移）决定。

### 2.3 设置页

分组标题 `引擎`、`HUD`，页面标题 `YUMO AI 设置`。

| 元素 | id | 文本 / 形态 |
|---|---|---|
| 关闭 | `#ya-config-close` | `关闭` |
| 引擎状态 | `#ya-engine-status` | `未启动` / `启动中` / `就绪` / `启动失败` / `已停止`，每 10 tick 刷一次 |
| 进游戏自动启动 | `#ya-autostart` | 开关，`开` / `关` |
| 端口 | `#ya-port` | 数字，占位 `11434` |
| 立即启动 | `#ya-engine-start` | `立即启动`（小窗口下会被挤出可视区，见 §5-P6） |
| 模型文件 | `#ya-model` | 占位 `留空 = models 目录里第一个 .gguf` |
| 现有模型 | `#ya-models` | 一行一个模型名的芯片，点一下填进上一栏 |
| 显示 HUD | `#ya-hud-enabled` | 开关，`开` / `关` |
| 贴哪个角 | `#ya-anchor-top-left` / `-top-right` / `-bottom-left` / `-bottom-right` | `左上` `右上` `左下` `右下`，选中的那个高亮 |
| 偏移 | `#ya-offset-x` / `#ya-offset-y` | 数字，范围 0–2000 |
| 状态行 | `#ya-config-status` | 保存/启动的结果提示 |
| 保存 | `#ya-save` | `保存` |

## 3. 引擎（侧车进程）

### 3.1 目录与端口

- 引擎家目录 = 游戏目录下的 `yumoai-ai/`（可用环境变量覆盖）：`bin/` 放引擎可执行文件，`models/` 放模型，`logs/llama-server.log` 是引擎日志。
- 端口来自客户端配置 `engine.port`，默认 `11434`。**被占会自己往上找一个空端口**（实测另一实例占着 11434 时，本实例落到 11435）。
- 引擎只绑 `127.0.0.1`。

### 3.2 怎么判断引擎起没起来（按顺序看）

1. `/yumoai status` 的第一段：`引擎：未启动（端口 -1）` / `引擎：启动中（端口 -1）` / `引擎：就绪（端口 11435）`。
   **没起来时端口显示 `-1`，那不是配置值**，别拿它判断端口。
2. 引擎日志 `logs/llama-server.log` 末尾出现两行才算真的好了：`model loaded` 和 `listening on http://127.0.0.1:<端口>`。
   注意日志的时间戳是「引擎进程启动后经过的秒数」，不是墙上时间；引擎空闲时日志不追加，文件修改时间会停在最后一次对话。
3. 拿端口直接探活：`/health` 返回 `{"status":"ok"}` 即引擎在听。

模型是 4B 的 Q4 量化（约 2.7 GB），首次加载到 `model loaded` 要一到两分钟，期间状态一直是「启动中」，不是卡死。

### 3.3 引擎启动参数（换引擎/换模型时要对齐）

实测启动命令行：模型路径、`--host 127.0.0.1`、`--port <选中的端口>`、`-c 8192`（上下文）、`-ngl 99`（全下显卡）、`-t 10`（线程）、`-a <模型别名>`、`--no-webui`、`-fa on`、`--no-context-shift`、`-rea off`。工作目录是 `yumoai-ai/bin`。
配了 `[engine] mmproj` 时还会多两项：`--mmproj <mmproj 绝对路径>`、`--image-min-tokens 1024`（见 §5-P9）。

其中三件事必须保持：
- `-fa on` 里的 `on` 不能省（见 §5-P5）。
- `-rea off` 是关掉模型的思考过程（见 §5-P4）。
- `--no-context-shift` 保证上下文满了不偷偷挪窗口，改上下文长度要重启引擎。

### 3.4 换模型 / 换端口

改模型文件或端口都要重启引擎才生效：设置页把它们存下来后提示「端口或模型变了，点『立即启动』重启引擎后生效」，点「立即启动」才会真的停旧进程、起新进程。`/yumoai model` 只改配置，不重启。

## 4. 关键行为

- 对话是「一问一答」，同时只跑一轮；新一轮会顶掉旧的一轮。
- 空消息、在服务端环境下调用，都会直接在面板里回一句错误文案，不会崩。
- 对话历史在内存里，关面板不清空；换世界也不清空，只有显式清空才归零（`/yumoai status` 里的「对话 n 轮」）。
- HUD 状态：`/yumoai hud on` 会显示「HUD 已打开。」并**真的画出来**（2026-12-04 修好，见 §5-P3）。只在 `mc.screen == null`（游戏画面、没有开任何界面）时画，所以开着面板 / 背包 / 暂停界面时看不到 HUD，这是故意让位，不是坑。
- 设置页不铺默认背景，上一帧的画面会残留在它背后（打开时还能看到模组列表），属正常现象。

## 5. 专属坑

- **P1 页面元素先追加再写文本会画成空块。** 页面渲染里的「设置文本内容」只对已经挂在页面上、并且已经排过版的元素可靠；新建一个元素、先追加到页面、紧接着设置文本，会出现「版面算得出、画出来是空方块」。整块重建请用「直接替换这一段 HTML」，不要逐个元素拼。
- **P2 回车键被页面层吃掉了。** 页面渲染会先把按键转成页面内的 `keydown`，再对文本类元素执行「提交它所在的表单」；页面上没有表单时，它清掉焦点并把这次按键吃掉。所以游戏层界面里的回车分支永远进不去 —— 想在输入框里回车发送，必须在页面层自己挂 `keydown` 监听并阻止默认行为。
- **P3 HUD 永远不显示（已修，2026-12-04）。** 旧根因：HUD 用 `ApricityUI.createInWorldDocument(HUD_PATH)` 建，文档带 `inWorld = true`；AUI 的平面渲染只收 `Base.isFlatDocument`（`Base.java:299`，要求 `!doc.inWorld && !doc.isManuallyRendered`），`Client.drawScreen` / `Client.drawOverlay` 都会跳过它，`inWorld` 文档只有塞进 `ApricityUI.createWorldWindow(...)` 才有人画，本模组从没建过世界窗口 —— 于是文档被建、被排版、被更新，就是没人画。
  现做法：`YumoAiUi.ensureHud` 改走 `Document.create(HUD_PATH)`（非 persistent 平面文档），由 `Client.drawOverlay`（`RenderGuiEvent.Post`，`Client.java:222-249` 的 `if (screen == null)` 分支 → `Base.drawOverlayDocument`，`Base.java:110-142`）每帧画；只在没有界面时画，天然不挡聊天输入/背包/暂停界面。锚点：`YumoAiUi.ensureHud`（建文档，`Document.create`）、`YumoAiUi.positionHud`（四角定位）、`YumoAiUi.removeHud`（`ApricityUI.removeDocument(HUD_PATH)`）。定位坑：`chat.css` 里 `.ya-hud-panel{position:fixed;left:10px;bottom:10px}` 自带默认 `left`，而 AUI 的 `Position.resolveOutOfFlowOffset`（`Position.java:186` 起）里 `left` 永远压过 `right` —— 所以贴右/下角时必须把不用的方向显式写成 `auto`（`positionHud` 现在是四向全写）。
  证据截图（`docs/debug_shots/`，已 gitignore）：`h3-on.png` / `h3-off.png`（同机位开/关）、`h4-corners.png` / `h4-offsets.png`（2×2 四角与偏移）、`h5-idle2.png` / `h5-ready2.png` / `h5-busy-hud3.png`（三态文案）、`desk-caps-tl.png`（HUD 与接管胶囊同屏，胶囊永远在上）。
  判定方法（以后新加叠层页面）：画面上看不见时，先看这份文档是不是 `inWorld`；是的话要么改成 `Document.create`，要么真去建世界窗口。
- **P4 模型默认先吐思考过程。** Qwen3.5-4B 默认会先输出一段推理再给答案，首字延迟很长且内容混着思考。启动参数用 `-rea off`（等价于请求里带 `enable_thinking=false`）关掉；自己手起引擎或换模型时同样要关。
- **P5 `-fa` 不给值会把后一个参数吃掉。** llama.cpp 新版的 `-fa/--flash-attn` 是「可选值」参数，必须显式写 `-fa on`，否则它会把后面的 `--no-context-shift` 当成自己的值，引擎直接起不来。
- **P6 设置页在小窗口下横向溢出。** 整页按 660×540 设计，窗口 854×480 + GUI 缩放 2 时面板被压缩，「端口」那一行右侧的「立即启动」被挤出可视区；想点它得放大窗口或调小 GUI 缩放。
- **P7 自动化打不进字、也点不到按钮（已修，2026-12-05）。** 旧根因：脚手架的合成文本走的是游戏层的字符输入回调（`Screen#charTyped`），合成点击直接调界面对象的点击方法（`Screen#mouseClicked`）—— 页面渲染的输入框和按钮都不在那条路上，所以输入框一直显示占位文本、按钮点了没反应。按键（<kbd>Esc</kbd>、<kbd>V</kbd>）能到，因为按键会走界面对象的按键回调。
  现做法：脚手架本来就在 `Screen` 之前留了一层 `InjectionHooks.Handler`，返回 `true` 就由模组自己接管。本模组在 `ScaffoldInputBridge`（`client/`）里用**纯反射 + 动态代理**挂上这个钩子（不写 compileOnly、不引脚手架任何类型，没装脚手架时 `Class.forName` 之前就 `ModList.get().isLoaded("aiscaffold")` 早退），真正干活的是 `YumoAiInjection`（`ui/`）：`injectText` 直接把字 `insertText` 进 `#ya-input`，**动手前先 `setSelectionRange(MAX, MAX, "none")` 把光标顶到末尾**（AUI 的 `insertText` 内部是 `value.substring(0, cursor)`，光标越界直接 `StringIndexOutOfBoundsException` 崩客户端）；`injectClick` 用 `doc.hitTest(doc.guiToDocumentPosition(...))` 自己命中，再同步成对派发 `mousedown` + `mouseup`（AUI 的 `click` 只在 `mouseup` 的后续派发里发出，且要求 `getPressedElement()` 还在）。
  接管胶囊（`TakeoverOverlay`）不在页面 DOM 里，所以 `ScaffoldInputBridge.isTakeoverCapsule` 先按 `(guiWidth-180)/2, 6, 180×20` 判一次矩形，命中就**返回 `true` 吞掉**——既不派发给页面，也不让脚手架回落到真实鼠标路线（回落会触发 `AiControl.tryTakeover` 把控制权交给人类）。
  验证（2026-12-05，`docs/reports/item57-aui-input.md`）：`POST /api/input/text` 返回 `mode:"hook"`、`openedChat:false`，输入框出现文字且两段能顺序追加；`POST /api/input/tap {"x":294,"y":180}` 点 `#ya-send` 返回 `mode:"hook"` 并发出了消息、收到助手回复；全屏 132 点扫描 + 胶囊矩形 66 点扫描后 `GET /api/control` 的 `state` 恒为 `ai`。参考截图（`docs/debug_shots/item57/`，已 gitignore）：`a4-text-injected.png` / `a4-cursor-append.png` / `a5-after-send-tap.png` / `a5-reply.png`。
  判定方法（以后新加页面/新加注入层）：注入口的返回值是「我吃掉了」的语义，凡是界面上不属于页面 DOM 的叠层（胶囊、HUD、toast）都得先判矩形再决定吞不吞；在 AUI 里改文本一律「先把光标钉到末尾再插」，别信当前光标。
- **P8 用指令打开设置页曾经必崩（已修，2026-12-04）。** 旧根因：脚手架的命令通道（`POST /api/clientcommand` → `ClientCommandHandler.runCommand`）在 `aiscaffold-client-flow-N` 线程池线程里跑客户端指令，`YumoAiCommands.config` 的回调里直接 `mc.setScreen(...)`，`Minecraft.setScreen` 要动 GL 状态（`BufferUploader.reset` → `VertexBuffer.unbind` → `GlStateManager._glBindVertexArray`）→ 抛 `java.lang.IllegalStateException: Rendersystem called from wrong thread`；异常发生在 `setScreen` 中途，`mc.screen` 上留了个 `minecraft` 字段还是 null 的半初始化界面，下一帧 `GameRenderer.render` → `Screen.handleDelayedNarration` → `Screen.shouldRunNarration` 读 `this.minecraft.getNarrator()` 抛 `NullPointerException` 直接 FATAL。人手敲同一条指令不崩，是因为聊天栏那条路本来就在渲染线程上。
  现做法（`YumoAiUi.java`）：新增 `runOnClientThread(Minecraft, Runnable)` —— `mc.isSameThread()` 为真就地跑，否则 `mc.execute(action)` 丢回客户端主线程队列下一帧执行；`openChat()` / `closeChat()` / `openConfigScreen(Screen)` 三个界面入口全部经它调度，回调里重新取 `Minecraft.getInstance()` 再判空。`openConfigScreen` 外面再包 try/catch(Throwable)，建页面失败时打 `[yumoai-ai] 打开设置页失败` 并把 `mc.screen` 清回 parent ——「界面上留半初始化对象」才是致命的第二击，不能再留给叙述回调。
  验证（2026-12-04，`docs/reports/config-page.md` + `GATES.md` C1–C5）：走命令通道打开设置页 `screen.name` 正常变 `YumoAiConfigScreen`；`grep -ac "wrong thread" logs/latest.log` = 0；`run/crash-reports/` 无新增；页内点开关/贴角/偏移/端口都能改并保存进 `config/yumoai-client.toml`；ESC 与「关闭」按钮两条路各连开合 3 轮无崩溃。参考截图（`docs/debug_shots/`，已 gitignore）：`c-ready.png`（设置页正常）、`c-saved.png`（保存后）、`c-closed-world.png`（ESC 回世界、HUD 照常）、`c-cfg-with-hud.png`（HUD 开着时开设置页，HUD 不叠在页上）。
  判定方法（以后新加界面入口）：只要入口可能从命令通道 / 网络线程 / 事件回调外被调用，就必须走 `runOnClientThread`；报错若是 `Rendersystem called from wrong thread`，先查是谁在非渲染线程碰了 `setScreen`。

- **P9 硬件探测的数字可能离谱，别拿它当真的。** 首次启动会探一次本机显卡来决定默认值（要不要自动起引擎、要不要共享算力、允许几个并发），探到就写进配置并把「已探测」置 true，之后不再覆盖。
  四个来源按可信度排：引擎自带的设备枚举（最准，还带空闲显存）→ 显卡驱动工具 → 显卡驱动注册表 → 系统的 32 位显存字段。最后那个字段在显存大于 4 GB 的机器上会溢出，实测在一台 6 GB 的笔记本上读出「4.1 PB」——所以它只许判到「自用开、共享关」，数字本身连分档都不参与。看到判定来源是这个，说明前三步都失败了，别信显存数字。
  排查入口是游戏里的硬件指令，输出的第三行把「判定值」和「当前配置值」并列摆着：两行不一样，就是有人手改过（这是设计如此，手改的值重启不会被覆盖）。想强制重探，把配置里那个「已探测」开关改回 false 再重启。
  坑：探测走的是外部进程，每步最多等 5 秒；引擎那个可执行文件被改名/删掉不会崩，只会降档——日志里会先出现一条「没有 …，跳过」再出现一条降档后的探测结果，两次的时间差就是探测真实的耗时（实测 0.6–2.6 秒，与有没有起引擎进程无关）。
  判定方法（以后新加「探测外部环境」这类逻辑）：任何一步失败只能降档不能抛异常；凡是会溢出/截断的数字（32 位字段、单精度浮点）一律只当兜底，不许参与分档；探测结果必须落盘留痕，否则事后没法判断「这机器的默认值是怎么来的」。
- **P10 气泡里的中文不换行、直接冲出灰底被面板右缘裁掉（已修，2026-12-05）。** 旧根因：折行宽度不是取自己的盒子，而是取「最近一层祖先的已用内宽」——AUI 1.3.2 的 `style/Text.resolveWrapWidth` 回落到 `Size.getScaleWidth(element)`，后者沿父链逐层 `clampScaleWidth` 取到父节点的内宽；写在本元素上的 `max-width` 只收窄背景盒子、**不参与折行**，于是背景是窄的、字却按整行排，两边对不上。
  现做法：`#ya-log .ya-msg` 用 `width: 78%; max-width: 78%;`（百分比宽度会进 `resolveWrapWidth` 的 `widthLength.resolveOr(...)` 参与折行），`white-space: pre-wrap` / `word-break: break-all` / `overflow-wrap: break-word` 放回 `.ya-msg` 本身。中途试过在外层再套一层 `.ya-text` 让折行宽取到外层内宽：横向对了，但内层文字高度长到 395、外层灰底只有 185，文字从灰底下方漏出去再被 `#ya-log` 裁掉 —— **AUI 里文字只有作为元素自身的直接文本节点时，元素高度才跟着折行行数长**，套子元素就不同步。
  顺带：AUI 没有 UA 默认样式表，`<strong>` 不会自带粗体（`style/Text.java:927` 用 `fontWeight >= 600` 判粗），页面 CSS 必须自己写 `font-weight: 700`。
  判定方法（以后调任何 AUI 文本盒子）：先确认「折行宽」和「背景宽」是不是同一个数；想让两者一致就用百分比 width，别用 max-width。
- **P11 上一轮失败后「点发送没反应」，重启客户端才好（2026-12-05 记录）。** `YumoAiUi.busy` 是静态标志，一轮请求失败/超时后不会被清，`sendFromInput` 看到 `busy` 就直接提示「上一句还没答完」早退；关面板、换世界都不重置它。排查时别怀疑注入链路 —— 先看日志有没有 `[yumoai-ai] 发送入口`（或输入框里文字明明在、`POST /api/input/text` 也返回 `mode:"hook"`），有字有 hook 但没发出，就是 `busy` 卡住了，重启客户端即可复现性归零。`

- **P12 AUI 页面里按钮「矩形在、人看不见、点不到」（2026-12-05 记录）。** 症状：`POST /api/input/tap` 打在按钮矩形内，返回 `mode:"screen-event"`（没被 hook 吃掉），像素图上那块只有面板底色。真因多是同一行被撑爆后按钮落到行外被裁剪：布局还留着矩形（`getBoundingClientRect` 有值），但既不绘制也不进命中表，`doc.hitTest(point)` 在该点返回 `BODY`。本仓库踩的具体是 ore 主题 `.form-input { width: 100% }` 盖掉了页面 `.ya-number { width: 88px }`（同权重类选择器、主题后加载），端口输入框吃掉整行，把「启动 / 重启引擎」挤出可视区 —— 修法是给输入框加 id 选择器 `#ya-port { width: 88px; flex: 0 0 88px; }`。排查手法：开 `YumoAiLayoutDump`（游戏目录放 `yumoai-debug-layout.on`）拿元素矩形和 GUI 坐标，再用 `injectClick` 的「点击探测」日志看命中的到底是哪个元素；`GET /api/screen/ui` 的 `widgets` 恒为空，别指望它。

- **P9 纯文本 GGUF 拍照只会回「看不了图」。** GGUF 多模态是两件套：主权重 + `mmproj-*.gguf`（视觉投影，4B 的 F16 约 0.64 GB）；纯文本量化里没有视觉 tensor，`llama-server` 只有显式 `--mmproj` 才启用多模态，否则 `/props` 的 `modalities.vision=false`，图片请求直接被拒。本机 2026-12-06 实测：`Qwen3.5-4B-Q4_K_M.gguf`（2,740,937,888 B，sha256 `00fe7986…`）来自 `unsloth/Qwen3.5-4B-GGUF`，同仓库的 `mmproj-F16.gguf`（672,423,616 B，sha256 `cd88edcf…`）与它配套，放 `models/` 下、`[engine] mmproj = "mmproj-F16.gguf"` 即可。Ollama 不支持外挂 mmproj。判断链：`logs/llama-server.log` 出现 `loaded multimodal model, '<路径>'` → `/props` 的 `modalities.vision` 为 `true`。注意：
  - 启动指纹是「主权重绝对路径 + mmproj 绝对路径」，换 mmproj 文件会重启引擎，但只改 `[engine] mmproj` 不点重启不会自己换。
  - Qwen-VL 动态分辨率下每图至少 1024 tokens 才能正常定位（引擎加载时会打这条警告），运行时已默认带 `--image-min-tokens 1024`；上限仍用模型默认（约 4096），截图长边限 1024px，单图实际约 1k tokens，8192 上下文放得下一张。
  - 显存：4B Q4 + F16 mmproj 实测约 4.3 / 6 GB，比纯文本多约 0.7 GB。

- **P13 照片被压成扁条（AUI 不解 `height:auto` 的固有比例，2026-12-09 记录）。** 症状：拍照后的用户气泡里照片**宽对、高错** —— 源图 1.6:1，实拍只有 173×36 GUI。根因在 AUI 侧：`.ya-photo` 靠 `max-width:100%` + `height:auto` 撑比例，而 AUI 1.3.2 不给 `<img>` 按固有宽高解 `height:auto`，盒高直接等于 CSS 的 `min-height`（1.1.7 真机那条扁条就是这么来的）。
  **修法是不再指望样式表**：生成 HTML 时就把盒尺寸算成显式内联 `width/height`（`ChatLogHtml.build` 收一个 `PhotoSizing`，按 PNG 头读到的固有尺寸 × 可用空间取最小缩放比夹紧），`chat.css` 里删掉 `height:auto` 和那对 `min-width/min-height`。配套三条：① 可用空间要进内容指纹，面板换形态 / 窗口缩放后 DOM 才会重画；② 面板刚开那几帧日志区还没排版、`getClientWidth/Height` 量回 0，此时**不写**尺寸（宁可丑也不画错比例），靠 `photoSizeRetry` 催几 tick 量到了再写；③ 读不到原图（文件被 prune）也不写，别编一个比例。
  不要改成「按渲染结果反查图片高度」：那要等排版、晚一帧，还和内容指纹互相打架。判定方法：看到照片宽对高错，先查 `<img>` 上有没有内联 `width/height`，再看日志区 `getClientWidth` 是不是 0。

## 6. 卡住判定

通用判定见使用方 `common_debug.md`。本模组特有：

1. 点按钮没反应 → 先看 `POST /api/input/tap` 的返回是不是 `mode:"hook"`；是 `hook` 但没反应，再看是不是 `mode` 都没到 hook、且日志里「点击探测」显示命中 `BODY`（那就是 §5-P12 的裁切坑）。点「发送」没反应 → 先看 `POST /api/input/tap` 的返回是不是 `mode:"hook"`。不是 `hook`，说明桥接没挂上（没装脚手架、或装的是旧版没有 `InjectionHooks` 的 jar），看日志有没有 `[yumoai] 已接上脚手架的合成输入钩子`；是 `hook` 却没反应，才是页面里那个按钮本身的问题（§5-P7）。
2. 输入框打了字不显示 → 同上先看 `mode`；`hook` 还不显示就去查 `#ya-input` 的元素 id 有没有改（§5-P7）。
3. 点一下就变成「人类接管」→ 点到了顶部那条胶囊，或者桥接没吃住胶囊矩形（§5-P7）。
4. 面板开着、发出去了一直不动 → `/yumoai status` 看引擎；未启动就 `/yumoai on`，等到日志出现 `listening on`。
5. 引擎一直「启动中」不转「就绪」 → 看 `logs/llama-server.log` 末尾；常见是参数被吃掉（§5-P5）、端口全占、显存不够（4B Q4 约占 2.7 GB）。
6. 客户端曾经崩在打开设置页 → 就是 §5-P8，**已经修好**（2026-12-04）。命令通道与模组列表两条路现在都能开；万一又崩，先看是不是又有人绕开 `YumoAiUi.runOnClientThread` 直接 `setScreen`。
7. 气泡里文字冲出灰底 / 被面板右边裁掉 → 折行宽没跟背景宽对齐（§5-P10），改动只许动 `chat.css` 的 `.ya-msg` 宽度写法和 `pages/version.txt`。
8. 「HUD 打开了但看不见」 → 先看是不是开着界面（面板 / 背包 / 暂停）：平面文档只在没有界面时画，属正常；`persistent-micro`（176×22）档下一条历史行都没有时面板按设计整块隐藏（body 上挂 `hud-empty`，规则在 `chat.css`），要看 HUD 先聊一句；确实在世界里也看不见 → §5-P3。
9. 照片宽对、高被压扁（或被拉长）→ §5-P13。

## 7. 缺口（还没验的）

- [x] 干净端口上跑一整轮对话：发一句 → 看到流式回复 → 气泡正确出现在 `#ya-log`（2026-12-05 已验：`docs/reports/item57-aui-input.md`，yumoai 自己的引擎在 `gameDir/yumoai-ai` 起在 11434，模型 `Qwen3.5-4B-Q4_K_M.gguf`，首字约 3 分钟是模型加载不是链路问题）。
- [x] 聊天气泡里长中文按气泡宽度折行、原文换行仍分段、`**加粗**` 渲染成粗体、用户气泡不溢出（2026-12-05 已验：`docs/reports/chat-wrap.md`，实机证据截图 + 像素检查全零越出白墨迹）。
- [x] Esc 关面板不弹原版暂停菜单（2026-12-05 已验：按 Esc 后 `/api/screen/state` 的 `screen.name` 由 `YumoAiUi$ChatScreen` 变 `null`）。
- [x] 拍照看图整条链路（2026-12-06 已验：`docs/reports/vision-mmproj.md`，mmproj-F16.gguf 配好后引擎带 `--mmproj`，`/props` `modalities.vision=true`，游戏内拍照问「图里有什么」回答与画面一致；清空 mmproj 回「看不了图」不崩）。
- [ ] 设置页「重启引擎」按钮的实际点击（按钮与绑定已有、截图已有，但 AUI 页面取不到控件坐标，点击没实测）。
- [ ] 换端口 / 换模型后点「立即启动」的重启流程（停旧进程、起新进程、状态回到「就绪」）。
- [x] HUD 修好后补真实锚点采样与截图。（2026-12-04 已完成，见 §5-P3 与 `docs/debug_shots/`）
- [ ] 英文界面下的设置页文本（目前只采样了中文）。
- [ ] 1.1.8 照片按原图比例显示的真机读数（面板 360×250 那档）：算法单测与静态预览已绿，真机截图待补。
- [ ] 多轮对话后历史条数、上下文截断的实际表现。
- [x] 硬件探测只在本机 6 GB 这一档验过（2026-12-04）；8 GB / 4 GB 两条分界线还只是逻辑覆盖，没在真机上落过。
- [ ] 关了「已探测」开关之后重新探测的入口还没做，只能改配置重启。
