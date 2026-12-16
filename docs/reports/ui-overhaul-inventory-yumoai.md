# yumoai AUI 界面盘点（ui-overhaul 前置调查）

> 调查对象：仓库 yumoai（https://github.com/YuMo-233/yumoai），基线分支 origin/main（提交 f83ed3bbe505deeb01a96a8f128c72a95a03ab10，mod_version=1.2.0）。
> 本报告只做调查与记录：不写产品代码、不改界面、不做设计判断。每条结论都带 file:line。
> 仓库内 `file:line` 相对仓库根；worldbox 侧引用按 GitHub 仓库 YuMo-233/worldbox 的 master 分支。

## 0. 调查口径与 AUI 边界

- 「AUI 界面」= 由 ApricityUI（`com.sighs.apricityui`）渲染的页面：`Document.create(...)` 创建的 Document 与 `extends ApricityScreen` 的屏幕。判定依据见 `YumoAiUi.java:326`、`YumoAiUi.java:792`、`PlanDetailScreen.java:24`、`YumoAiConfigScreen.java:27`、`YumoAiUi.java:1415`。
- 全仓只有 4 个 AUI 页面模板，都在 `src/main/resources/yumoai-ai/pages/`：`chat-hud.html`、`chat-screen.html`、`config.html`、`plan-detail.html`（路径常量 `api/AuiPaths.java:7-11`）。
- 非 AUI 的界面（拍照取景框）：`client/photo/PhotoOverlay.java:8-19`、`client/photo/ShutterHud.java:12`，用原版 `GuiGraphics` 画矩形/文字，颜色硬编码在 `PhotoOverlay.java:21-24`（`0xE6FFFFFF`/`0xFFFFFFFF`/`0xFFFFC24A`/`0xA0000000`），不走 CSS。本报告正文只盘 AUI，拍照层在 §6 末尾单列一句边界说明。
- 页面从 jar 解压到 `<gameDir>/apricity/yumoai/ai/` 后由 AUI 读取：`core/YumoAiRuntime.java:763-787`（`apricity` 目录见 `core/PhotoStore.java:112`、`core/YumoAiRuntime.java:765`）。

## 1. 界面清单

| 名字 | 玩家怎么打开 | 源码 file:line | 关联资源文件 |
|---|---|---|---|
| 对话面板（ChatScreen） | 按 V 键（默认键位）；`/yumoai on`；`YumoAiUi.openChat()` | Screen 类：`ui/YumoAiUi.java:1415`；打开：`ui/YumoAiUi.java:643`；V 键：`command/YumoAiKeys.java:21-24`（`GLFW_KEY_V`）、触发 `command/YumoAiKeys.java:31-34`；命令：`command/YumoAiCommands.java:331`、`:368` | `yumoai-ai/pages/chat-screen.html`（全文 37 行）、`yumoai-ai/pages/chat.css` |
| HUD 悬浮条（只读） | 进游戏后按配置自动显示；`/yumoai hud on|off`；`YumoAiUi.setHudVisible()` | 创建：`ui/YumoAiUi.java:766-817`（`Document.create(HUD_PATH)` 在 `:792`）；显隐开关：`ui/YumoAiUi.java:732`；定位：`ui/YumoAiUi.java:869`；命令：`command/YumoAiCommands.java:176` | `yumoai-ai/pages/chat-hud.html`（21 行）、`chat.css`（HUD 段 `:784` 起） |
| 设置页（YumoAiConfigScreen） | 模组列表里的 Config 按钮；`/yumoai config`；`YumoAiUi.openConfig()` | Screen 类：`ui/YumoAiConfigScreen.java:27`；注册：`client/YumoAiClientSetup.java:77-78`；打开：`ui/YumoAiUi.java:681-717`；命令：`command/YumoAiCommands.java:306` | `yumoai-ai/pages/config.html`（89 行）、`chat.css`、`config.css`（231 行） |
| 计划详情页（PlanDetailScreen） | 点聊天面板里的计划卡（`#ya-plan`）；或 `/yumoai plandemo` 后在卡上点 | Screen 类：`ui/PlanDetailScreen.java:24`；打开：`ui/PlanDetailScreen.java:52`；从卡打开：`ui/YumoAiUi.java:543-557`、`ui/YumoAiUi.java:1108-1114` | `yumoai-ai/pages/plan-detail.html`（31 行）、`chat.css`（详情段 `:700` 起） |
| 计划卡（对话面板内嵌件，非独立页面） | 模型返回 submit_plan 时由 Java 填入并显示；`/yumoai plandemo` 演示 | 渲染：`ui/YumoAiUi.java:593-634`（`renderPlanCard`）；组件：`ui/PlanCard.java:16`（`summaryHtml:129`/`chainHtml:143`/`riskHtml:210`）；DOM：`chat-screen.html:24-28` | `chat.css:553-698`（`#ya-plan` 段）、`chat-screen.html:24-28` |

补充入口：`/yumoai uirects` 把三/四个页面的视口与元素矩形写进客户端日志（取证用），命令注册在 `command/YumoAiCommands.java:93`，实现 `command/YumoAiCommands.java:312` 起 → `ui/YumoAiUiProbe.java:141-146`。

## 2. 样式与 token

### 2.1 样式文件

| 文件 | 行数 | 作用 | 谁引用 |
|---|---|---|---|
| `src/main/resources/yumoai-ai/pages/chat.css` | 935 | 唯一 token 定义处 + 对话面板/HUD/计划卡/计划详情全部样式 | `chat-screen.html:12`、`chat-hud.html:11`、`plan-detail.html:10`、`config.html:12` |
| `src/main/resources/yumoai-ai/pages/config.css` | 231 | 设置页专属布局（面板尺寸、滚动区、footer、按钮选中态） | `config.html:13` |
| `/apricityui/theme/ore/ore.css`（AUI 自带，不在本仓） | — | `ore-theme` 基色与控件皮（`.button`、`.form-input`、`.input-group`） | `chat-screen.html:11`、`chat-hud.html:11`、`plan-detail.html:9`、`config.html:11` |
| `docs/preview/chat-layout/preview-frame.css`、`preview-theme.css` | — | 只给文档里的静态预览用，不进游戏 | `docs/preview/chat-layout/index.html:9-11` |

### 2.2 token 定义处（全部集中在 chat.css 顶部 `:root`）

尺寸/字号 token —— `chat.css:22-56`：

- `--ya-font: 9px` → `chat.css:22`（全局字号唯一来源）
- `--ya-line: 11px` → `chat.css:23`（全局行高唯一来源）
- `--ya-panel-w: 320px` → `chat.css:30`；`--ya-panel-h: 200px` → `chat.css:31`（面板设计尺寸）
- `--ya-hud-w: 170px` → `chat.css:33`；`--ya-hud-h: 26px` → `chat.css:34`
- `--ya-radius-sm: 3px` → `chat.css:36`；`--ya-gap: 8px` → `chat.css:37`（唯一间距单位）

配色 token —— `chat.css:64-90`（本节全部值即 §5 脚本统计里 `:64-:90` 那一批）：

| token | 值 | 行 |
|---|---|---|
| `--ya-surface` | `#101216` | `chat.css:64` |
| `--ya-chat-bg` | `rgba(6,8,12,0.55)` | `chat.css:69` |
| `--ya-bubble-self` | `#2a3240` | `chat.css:70` |
| `--ya-bubble-self-edge` | `#3d4a5e` | `chat.css:71` |
| `--ya-bubble-other` | `#1a1e24` | `chat.css:72` |
| `--ya-bubble-edge` | `#2c333c` | `chat.css:73` |
| `--ya-bubble-ink` | `#e4e7ec` | `chat.css:74` |
| `--ya-bubble-muted` | `#7f8894` | `chat.css:75` |
| `--ya-bubble-radius` | `10px` | `chat.css:76` |
| `--ya-bubble-tail` | `4px` | `chat.css:77` |
| `--ya-photo-radius` | `6px` | `chat.css:78` |
| `--ya-tool-bg` | `#171b21` | `chat.css:81` |
| `--ya-tool-edge` | `#1e242c` | `chat.css:82` |
| `--ya-tool-head` | `#2f3742` | `chat.css:83` |
| `--ya-tool-ink` | `#0e1218` | `chat.css:84` |
| `--ya-detail-ink` | `#c7ced8` | `chat.css:85` |
| `--ya-detail-muted` | `#9fb0c0` | `chat.css:86` |
| `--ya-accent` | `#5aa9ff` | `chat.css:87` |
| `--ya-ok` | `#63b981` | `chat.css:88` |
| `--ya-bad` | `#e27a72` | `chat.css:89` |
| `--ya-warn` | `#d9a94a` | `chat.css:90` |

### 2.3 全局可复用 vs 界面内硬编码

**可复用（token 或统一类）：** 字号/行高/间距/面板尺寸/气泡圆角/强调色，全部经 `var(--ya-*)` 取（例：`chat.css:157`、`:180`、`:204`、`:163`）；正文字色走 AUI 主题 `var(--ore-ink)`（`chat.css:157`、`:182`）；按钮与输入框走主题类 `.button` / `.button-small` / `.button-tertiary` / `.form-input`（`chat-screen.html:19,32,33,34`、`config.html:20,35,41,42`）。

**硬编码（未 token 化，改版时要盯）：**

- 发送键蓝色 `background: #1f6fd0` + `border: 1px solid #57a8ff` + `border-radius: 12px` → `chat.css:528-530`（强调色没用 `--ya-accent`）
- 输入胶囊底色 `#1a1f27`、边 `#2f3742`、圆角 `16px` → `chat.css:485-487`（圆角 16 与 `--ya-bubble-radius:10` 并存）
- 头部遮罩 `rgba(0,0,0,0.25)` → `chat.css:174`；面板 1px 亮边 `rgba(255,255,255,0.16)` → `chat.css:160`
- 错误气泡 `#3a1f1d`/`#6b3733`/`#f2b8b2` → `chat.css:344-345`、`:343`；工具失败 `#5a3230`/`#7a3b37`/`#f6c9c5` → `chat.css:424-428`、`:437`、`:688`、`:759`
- 计划卡连接线 `#08111d` → `chat.css:532`、`:548`；浅字 `#ffffff` → `chat.css:547`
- 流式光标 `▌` 的深色字 `#0e1218` → 经 `--ya-tool-ink`，见 `chat.css:84`

### 2.4 「一眼黑」来自哪几行

1. 面板底色不透明近黑 `--ya-surface: #101216`（`chat.css:64`），由 `.ya-panel{background:var(--ya-surface)}`（`chat.css:158`）铺满整块面板；设置页同源：`config.css:33`。
2. 消息区再叠一层近黑半透明 `--ya-chat-bg: rgba(6,8,12,0.55)`（`chat.css:69`），由 `#ya-log{background:var(--ya-chat-bg)}`（`chat.css:204`）铺在面板底上——两层近黑相加，大面积就是「一眼黑」的主因。
3. 头部再压一道 `rgba(0,0,0,0.25)`（`chat.css:174`），HUD 面板 `rgba(6,9,14,0.72)`（`chat.css:849`）与提示行 `rgba(0,0,0,0.65)`（`chat.css:885`）同理。
4. 极端例：HUD 空态修复前的纯黑框 —— `chat.css:919-931`（注释原文「整块 176×22 纯黑」在 `chat.css:925`），Java 侧同一现象记在 `ui/YumoAiUi.java:909`。

## 3. 与 worldbox 的关系（谁改哪一侧）

### 3.1 依赖关系

- worldbox 通过 Maven 消费 yumoai 的 jar：`build.gradle:259` `implementation "com.yumo233:yumoai:1.2.0"`（`build.gradle:257-265` 是该依赖块）。
- 版本由 CI 固定到某个 yumoai 提交：`.github/workflows/build.yml:35` `YUMOAI_REPO: YuMo-233/yumoai`，`.github/workflows/build.yml:36` `YUMOAI_REF: 31a09dc7340834706679cc9b142212dcae5782ab`；随后把该提交 checkout 到 `yumoai-src` 并 `publishToMavenLocal`（`.github/workflows/build.yml:75-96`、`:148-167`）。
- 该 ref 的 `gradle.properties` 里 `mod_version=1.2.0`（`31a09dc` 实测），与 `build.gradle:259` 的坐标一致。
- 页面资源**不复制**，worldbox 直接从 yumoai jar 里读：`src/test/java/com/yumo233/worldbox/client/ui/AuiArtifactPinTest.java:49`（读 jar 内 `yumoai-ai/pages/chat.css`）。

### 3.2 worldbox 侧对 yumoai UI 的引用点

| worldbox 文件:行 | 引用了什么 |
|---|---|
| `src/test/java/com/yumo233/worldbox/client/ui/AuiArtifactPinTest.java:14` | `import com.yumo233.yumoai.api.AuiPaths` |
| `AuiArtifactPinTest.java:35` | 断言 `AuiPaths.HUD_PATH` 的字面值仍是 `yumoai/ai/chat-hud.html` |
| `AuiArtifactPinTest.java:39-44` | 断言 jar 内 `yumoai-ai/pages/chat.css` 含 HUD 空态规则；错误文案要求 `YUMOAI_REF` 含 `6dc7fbb6` |
| `AuiArtifactPinTest.java:49` | 从 jar 读 `yumoai-ai/pages/chat.css` 做文本断言 |
| `src/main/java/com/yumo233/worldbox/client/AuiHud.java:32` | `import com.yumo233.yumoai.api.AuiPaths` |
| `AuiHud.java:571-574` | 把 `AuiPaths.HUD_PATH` 映射到选择器 `List.of("ya-hud-panel","ya-hud-hint")` 做遮挡探针（`:573` 注释称其为 yumoai 的引擎提示行） |
| `AuiHud.java:133-134`、`:156-157` | worldbox 自己的状态/选中页 `Document.create`/`removeDocument`，与 yumoai 页面共用 AUI 运行时但页面独立 |
| `src/test/java/com/yumo233/worldbox/advisor/PlanCardPageTest.java:20-21,32,47-48` | 断言 yumoai jar 内 `chat-screen.html` 有 `#ya-plan` 容器、`plan-detail.html` 有详情结构 |
| `src/test/java/com/yumo233/yumoai/ui/PlanCardBodyTest.java:15,18-20,49`；`PlanCardChainTest.java` | 测试 yumoai jar 内 `PlanCard.summaryHtml/chainHtml/riskHtml`（因 `PlanCard` 包私有，测试只能放在 `com.yumo233.yumoai.ui` 包下） |
| `ci/visual/scenario/worldbox/prep-yumoai.sh` | CI 里准备 yumoai 源码/本地 Maven 件（配合 `.github/workflows/build.yml:36` 的 ref） |

### 3.3 改版时的归属划分

**属于 yumoai 侧（本仓）的改动：**

- 四个页面模板与 `chat.css`/`config.css` 的任何颜色、字号、间距、圆角（`src/main/resources/yumoai-ai/pages/*`）。
- `AuiPaths` 里的三个路径常量（`api/AuiPaths.java:7-11`）——改字符串会直接打掉 `AuiArtifactPinTest.java:35` 的断言。
- `#ya-hud-panel` / `#ya-hud-hint` 这两个 id 与 HUD 空态 CSS 规则（`chat-hud.html:16-18`、`chat.css:919-931`）——改 id 或删规则会打掉 `AuiArtifactPinTest.java:39-44` 与 `AuiHud.java:571-574` 的遮挡探针。
- `PlanCard` 的 `summaryHtml/chainHtml/riskHtml` 产出结构（`ui/PlanCard.java:129,143,210`）与 `#ya-plan*` 容器（`chat-screen.html:24-28`）——改结构会打掉 worldbox 的两条 `PlanCard*Test` 与 `PlanCardPageTest.java:20-21,32`。
- 交互接线（键位、Enter/Esc、点击派发）都在本仓 Java（见 §6），worldbox 不参与。

**属于 worldbox 侧的改动：**

- `YUMOAI_REF` 的升级（`.github/workflows/build.yml:36`）与 `build.gradle:259` 的坐标版本。
- worldbox 自己那套 AUI 页面与 HUD（`AuiHud.java`、`GodPanel`、状态/选中页），与本仓页面是并列关系，不是宿主关系。
- 若 yumoai 侧改了受 pin 的产出面（路径常量、HUD id、空态规则、`PlanCard` 结构），worldbox 侧必须先改对应测试/探针再升 `YUMOAI_REF`，否则 CI 红。

结论：worldbox 不托管也不重绘 yumoai 的 AUI 页面，只通过 jar 资源 + 路径常量 + 选择器字符串 + 测试断言去「钉」这些页面；因此**视觉改版全部落在 yumoai 侧，worldbox 侧只跟随升级 ref 并同步被 pin 的契约**。

## 4. 可复用资产

### 4.1 Java 组件 / 工具

| 资产 | 位置 | 说明 |
|---|---|---|
| `ChatLogHtml` 消息 HTML 构建器 | `ui/ChatLogHtml.java:80-146`（`build()`） | 纯函数式拼 HTML：`built():80`、`appendHtml:97`、`withCursor:106`、`attr:122`、`finish:134`；常量 `LIMIT=240`（`:74` 附近）、`LAZY=72` |
| `ToolCallLog` 工具调用条目 | `ui/ToolCallLog.java:33`（`empty()`）、`:114`（`Entry.html`）、`:149`（`html`）、`:228`（`Entry.empty`） | 状态图标 `⚙`/`⚠` 在 `:36`（`ICON`/`ICON_BAD`） |
| `PlanCard` 计划卡渲染 | `ui/PlanCard.java:16`（`render`）、`:129`（`summaryHtml`）、`:143`（`chainHtml`）、`:210`（`riskHtml`） | 连接符 `▼` 在 `:187`；气泡左右类判定 `:91` |
| HTML 转义 / 截断 | `ui/ToolCallLog.java:244`（`esc`）、`:232`（`clip`） | 消息与工具输出共用 |
| 文本宽度与换行 | `ui/TextWrap.java:11`、`:21`；`ui/YumoAiUi.java:1296`（`bubbleSizing`）、`:1310`（`measureTextWidth`）、`:1331`（`applyLiveWidth`）、`:1349`（`photoSizing`）、`:1363`（`trimForForm`） | 气泡宽度按文本量算成裸 px 写内联 width |
| DOM 取值适配 | `ui/YumoAiUi.java:975`（`dict`）、`:982`（`bom`）、`:992`（`str`）、`:999`（`num`）、`:1006`（`viewerRole`）、`:1047`（`logKey`） | 读 AUI 元素属性的统一入口 |
| 文本单行化 | `ui/YumoAiUi.java:1389`（`displayText`）、`:1396`（`oneLine`） | 与 CSS `.ya-1line` 配套 |
| GUI 缩放换算 | `ui/AuiGuiScale.java:12-27`；`ui/AuiViewportCompensation.java:21`（`setViewportZoom`，调用点 `YumoAiUi.java:713-715`） | 档位 ≤5 不缩放，>5 用 档位/5 补 |
| 覆盖层预算 | `ui/OverlayBudget.java:274`（矩阵）、`:410`（`budget`） | 面板/HUD 的运行期尺寸上限，CSS 里以 `--ya-ov-*` 消费（`chat.css:152-153`） |
| 合成输入桥 | `ui/YumoAiInjection.java:45`（`INPUT_ID="ya-input"`）、`:51-53`（`INTERACTIVE_TAGS`）、`:56-58`（`POINTER_EVENTS`）、`:69`（`injectText`） | 外部（软依赖 `client/ScaffoldInputBridge.java:360,369,387`）灌字/灌点击的唯一入口 |
| 元素矩形探针 | `ui/YumoAiUiProbe.java:45-62`（选择器表）、`:97`（`HUD_ANCHORS`）、`:141-146`（dump） | `/yumoai uirects` 门禁取证用 |

### 4.2 字体

- 展示字族：`font-family: OreDisplay, "Microsoft YaHei"` → `chat.css:179`（标题），HUD 用 `OreRegular, "Microsoft YaHei"` → `chat.css:796`。两者来自 AUI 的 ore 主题（`/apricityui/theme/ore/ore.css`，`chat-screen.html:11`），本仓不打包字体文件。
- 字号/行高统一走 `--ya-font`/`--ya-line`（`chat.css:22-23`），设计基准「9px / 11px」写在 `chat-screen.html:8`、`chat-hud.html:8`、`config.html:8` 的注释里。

### 4.3 图标

本仓没有图标图片资源（`src/main/resources/` 下只有 lang JSON 与 pages）。全部图标是文本字形：

- 工具调用 `⚙` / 失败 `⚠` → `ui/ToolCallLog.java:36`
- 计划链连接符 `▼` → `ui/PlanCard.java:187`
- 流式光标 `▌` → `chat.css:248`（`content:"▌"`）
- 关闭/发送/拍照等按钮全部是文字（`chat-screen.html:19,33,34`、`config.html:20`）

### 4.4 CSS 类与工具类

| 类别 | 类名 | 定义处 |
|---|---|---|
| 面板骨架 | `.ya-panel` `.ya-header` `.ya-title` `.ya-log` `.ya-row` | `chat.css:148,166,178,195,213` |
| 气泡 | `.ya-bubble` `.ya-bubble-text` `.ya-self` `.ya-other` `.ya-notice` `.streaming` | `chat.css:218,240,254`（自/他/通知分流在同段） |
| 计划卡 | `.ya-plan` `#ya-plan-summary/steps/state/risk` | `chat.css:553` 起；DOM `chat-screen.html:24-28` |
| 计划详情 | `.ya-detail-panel` `.ya-detail-chain` `.ya-detail-status` `.ya-detail-*` | `chat.css:704,744,758` 起 |
| HUD | `.ya-hud` `.ya-hud-panel` `.ya-hud-log` `.ya-hud-hint` | `chat.css:789,795,838,853`；DOM `chat-hud.html:16-18` |
| 设置页 | `.ya-config-panel` `.ya-config-header` `.ya-config-scroll` `.ya-config-footer` `.ya-group` `.ya-label` `.ya-value` `.ya-models` `.ya-anchors` `.ya-number` | `config.css:24,44,64,177,86,95,108,120,157,196` |
| 主题类（复用 AUI） | `.button` `.button-small` `.button-tertiary` `.form-input` `.input-group` `.ore-theme` | 定义在 `ore.css`；使用见 `chat-screen.html:15,19,32-34`、`config.html:16,20,35,40-42` |
| 状态类 | `.is-on`（按钮开启态） | `config.css:228-232` |
| 工具类 | `.ya-1line`（单行省略） | `chat.css:392` 附近（与 `YumoAiUi.oneLine:1396` 配套） |

### 4.5 文本资源

- 键位描述：`src/main/resources/assets/yumoai/lang/zh_cn.json:1-4`（`key.categories.yumoai`、`key.yumoai.open_chat`），英文同键在 `en_us.json:1-4`。
- 页面内的中文文案直接写死在 HTML（如 `chat-screen.html:30` 的状态提示、`chat-hud.html:18` 的「按 V 说话」），未走 lang。

## 5. 现有配色实测（脚本 + 输出）

统计口径：只扫 `chat.css` 与 `config.css` 两个本仓样式文件；先剔除 `/* ... */` 注释（保留行号），再匹配 `#rgb` / `#rrggbb` / `rgb()` / `rgba()`。一条声明算一次（同一行多个值分别计）。

脚本（Python 3，工作目录 = 仓库根）：

```python
import os, re
ROOT = os.path.dirname(os.path.abspath(__file__))
FILES = ['src/main/resources/yumoai-ai/pages/chat.css',
         'src/main/resources/yumoai-ai/pages/config.css']
COLOR = re.compile(r'#[0-9a-fA-F]{6}\b|#[0-9a-fA-F]{3}\b|rgba?\([^)]*\)')
COMMENT = re.compile(r'/\*.*?\*/', re.S)
hits = []
for rel in FILES:
    with open(os.path.join(ROOT, rel), encoding='utf-8') as f:
        text = f.read()
    blank = lambda m: '\n' * m.group(0).count('\n')
    stripped = COMMENT.sub(blank, text)
    for i, line in enumerate(stripped.split('\n'), 1):
        for m in COLOR.finditer(line):
            hits.append((m.group(0).lower(), rel, i))
agg = {}
for val, rel, ln in hits:
    agg.setdefault(val, []).append(rel + ':' + str(ln))
print('== yumoai AUI 配色统计（chat.css + config.css，已剔除注释）==')
print('颜色声明总数: %d    不同值: %d' % (len(hits), len(agg)))
print()
print('%4s  %-28s  位置(file:line)' % ('次数', '颜色值'))
for val in sorted(agg, key=lambda v: (-len(agg[v]), v)):
    locs = agg[val]
    print('%4d  %-28s  %s' % (len(locs), val, ', '.join(locs)))
```

实际输出（原样粘贴）：

```text
== yumoai AUI 配色统计（chat.css + config.css，已剔除注释）==
颜色声明总数: 58    不同值: 41

  次数  颜色值                           位置(file:line)
   4  rgba(0, 0, 0, 0.35)           src/main/resources/yumoai-ai/pages/chat.css:752, src/main/resources/yumoai-ai/pages/chat.css:820, src/main/resources/yumoai-ai/pages/config.css:36, src/main/resources/yumoai-ai/pages/config.css:71
   4  rgba(255, 255, 255, 0.10)     src/main/resources/yumoai-ai/pages/chat.css:719, src/main/resources/yumoai-ai/pages/chat.css:819, src/main/resources/yumoai-ai/pages/config.css:35, src/main/resources/yumoai-ai/pages/config.css:78
   2  #08111d                       src/main/resources/yumoai-ai/pages/chat.css:532, src/main/resources/yumoai-ai/pages/chat.css:548
   2  #2f3742                       src/main/resources/yumoai-ai/pages/chat.css:83, src/main/resources/yumoai-ai/pages/chat.css:486
   2  #5a3230                       src/main/resources/yumoai-ai/pages/chat.css:424, src/main/resources/yumoai-ai/pages/chat.css:428
   2  #f6c9c5                       src/main/resources/yumoai-ai/pages/chat.css:688, src/main/resources/yumoai-ai/pages/chat.css:759
   2  #ffffff                       src/main/resources/yumoai-ai/pages/chat.css:547, src/main/resources/yumoai-ai/pages/config.css:229
   2  rgba(0, 0, 0, 0.25)            src/main/resources/yumoai-ai/pages/chat.css:174, src/main/resources/yumoai-ai/pages/config.css:47
   2  rgba(0, 0, 0, 0.45)            src/main/resources/yumoai-ai/pages/chat.css:719, src/main/resources/yumoai-ai/pages/config.css:187
   2  rgba(0, 0, 0, 0.5)             src/main/resources/yumoai-ai/pages/chat.css:183, src/main/resources/yumoai-ai/pages/config.css:55
   2  rgba(0, 0, 0, 0.55)            src/main/resources/yumoai-ai/pages/chat.css:162, src/main/resources/yumoai-ai/pages/chat.css:573
   2  rgba(0, 0, 0, 0.65)            src/main/resources/yumoai-ai/pages/chat.css:849, src/main/resources/yumoai-ai/pages/chat.css:885
   2  rgba(255, 255, 255, 0.08)      src/main/resources/yumoai-ai/pages/chat.css:161, src/main/resources/yumoai-ai/pages/chat.css:575
   1  #0e1218                       src/main/resources/yumoai-ai/pages/chat.css:84
   1  #101216                       src/main/resources/yumoai-ai/pages/chat.css:64
   1  #171b21                       src/main/resources/yumoai-ai/pages/chat.css:81
   1  #1a1e24                       src/main/resources/yumoai-ai/pages/chat.css:72
   1  #1a1f27                       src/main/resources/yumoai-ai/pages/chat.css:485
   1  #1e242c                       src/main/resources/yumoai-ai/pages/chat.css:82
   1  #2a3240                       src/main/resources/yumoai-ai/pages/chat.css:70
   1  #2c333c                       src/main/resources/yumoai-ai/pages/chat.css:73
   1  #3a1f1d                       src/main/resources/yumoai-ai/pages/chat.css:344
   1  #3d4a5e                       src/main/resources/yumoai-ai/pages/chat.css:71
   1  #5aa9ff                       src/main/resources/yumoai-ai/pages/chat.css:87
   1  #63b981                       src/main/resources/yumoai-ai/pages/chat.css:88
   1  #6b3733                       src/main/resources/yumoai-ai/pages/chat.css:345
   1  #7a3b37                       src/main/resources/yumoai-ai/pages/chat.css:437
   1  #7f8894                       src/main/resources/yumoai-ai/pages/chat.css:75
   1  #9fb0c0                       src/main/resources/yumoai-ai/pages/chat.css:86
   1  #c7ced8                       src/main/resources/yumoai-ai/pages/chat.css:85
   1  #d9a94a                       src/main/resources/yumoai-ai/pages/chat.css:90
   1  #e27a72                       src/main/resources/yumoai-ai/pages/chat.css:89
   1  #e4e7ec                       src/main/resources/yumoai-ai/pages/chat.css:74
   1  #f2b8b2                       src/main/resources/yumoai-ai/pages/chat.css:343
   1  rgba(0, 0, 0, 0.06)            src/main/resources/yumoai-ai/pages/chat.css:305
   1  rgba(0, 0, 0, 0.22)            src/main/resources/yumoai-ai/pages/config.css:77
   1  rgba(255, 255, 255, 0.06)      src/main/resources/yumoai-ai/pages/chat.css:465
   1  rgba(255, 255, 255, 0.12)      src/main/resources/yumoai-ai/pages/chat.css:878
   1  rgba(255, 255, 255, 0.16)      src/main/resources/yumoai-ai/pages/chat.css:160
   1  rgba(255, 255, 255, 0.18)      src/main/resources/yumoai-ai/pages/chat.css:206
   1  rgba(6, 8, 12, 0.55)           src/main/resources/yumoai-ai/pages/chat.css:69
```

读数（只陈述事实，不给设计判断）：
- 58 条颜色声明、41 个不同值；出现 ≥2 次的只有 10 个，其余 31 个值全是一次性硬编码。
- 语义色（成功 `#63b981` / 失败 `#e27a72` / 警告 `#d9a94a` / 强调 `#5aa9ff`）各只声明一次，却同时用于文字、气泡底、工具头、错误气泡四类表面（见 `chat.css:89,88,87` 与 `:424-428,:688,:759`）。
- 面板底 `#101216`（`chat.css:64`）与消息区底 `rgba(6,8,12,0.55)`（`chat.css:69`）合计 2 条，却分别作用于 `.ya-panel`（`chat.css:158`）与 `#ya-log`（`chat.css:204`）这两块最大面积。
- 主题色 `rgba(0,0,0,*)` 系列共 10 个不同透明度（`.06/.22/.25/.35/.45/.5/.55/.65` 加 `0.06` 等），其中 `rgba(0,0,0,0.35)` 在四个文件位置各用一次（`chat.css:752,820`、`config.css:36,71`）。

## 6. 可交互点基线（改版不得丢失）

「可交互点」= 玩家能操作的每个动作与它绑定的 DOM id / 事件 / 文件行号。改版若删掉下列任何一条即视为丢失。

| # | 交互 | 触发方 | DOM id / 元素 | 绑定位置 file:line |
|---|---|---|---|---|
| 1 | 打开对话面板 | 键盘 V 键 | —（按键） | `command/YumoAiKeys.java:21-24`（`GLFW_KEY_V`）、`:31-34`（消费处） |
| 2 | 打开设置页 | 按钮 / 命令 | 按钮在模组列表 | `client/YumoAiClientSetup.java:77-78`（`IConfigScreenFactory`）；命令 `command/YumoAiCommands.java:306` → `ui/YumoAiUi.java:681-717` |
| 3 | 打开计划详情 | 点对话面板内计划卡 | `#ya-plan` | 绑定 `ui/YumoAiUi.java:1108-1114`（`click`）；打开 `ui/PlanDetailScreen.java:52`；由 `ui/YumoAiUi.java:543-557` 从卡上进入 |
| 4 | 关闭对话面板 | 点标题关闭按钮 / 按 Esc / 离开屏幕 | `#ya-close` | `chat-screen.html:19`；绑定 `ui/YumoAiUi.java:1074-1081`；Esc 处理 `ui/YumoAiUi.java:1442`；DOM 键 `ui/YumoAiUi.java:1130`；离开回调 `ui/YumoAiUi.java:1159` |
| 5 | 发送消息 | 点发送按钮 / 输入框内按 Enter | `#ya-send`、`#ya-input` | `chat-screen.html:34`、`:32`；绑定 `ui/YumoAiUi.java:1067-1072`（send click）、`:1129`（Enter）、`:1170`（`sendFromInput`）、`:1179`（取输入） |
| 6 | 输入框聚焦 | 点输入框 | `#ya-input` | 绑定 `ui/YumoAiUi.java:1117`（`mousedown` → `input.focus()`）；合成注入走 `ui/YumoAiInjection.java:69`（`injectText`）、`input id="ya-input"` 在 `ui/YumoAiInjection.java:45` |
| 7 | 拍照 | 点拍照按钮 | `#ya-photo` | `chat-screen.html:33`；绑定 `ui/YumoAiUi.java:1085-1093`；取景层 `client/photo/PhotoOverlay.java:31`（private ctor）、`client/photo/ShutterHud.java:12` |
| 8 | 对话消息滚动 | 滚轮 / 程序滚动到底 | `#ya-log` | `chat-screen.html:21`；滚动容器 CSS `chat.css:195-207`（`overflow-y:auto`）；滚到底 `ui/YumoAiUi.java:1376-1385`（`log.scrollTo(0, log.scrollHeight)`）；`ui/YumoAiUi.java:1259` |
| 9 | 计划卡内滚动（步骤/风险/详情链） | 滚轮 | `#ya-plan-steps`、`#ya-plan-risk`、`#ya-detail-chain` | `chat.css:744-753`（`.ya-detail-chain` overflow auto）；计划卡容器 `chat.css:553` 起 |
| 10 | 设置页：关闭 | 点关闭 | `#ya-config-close` | `config.html:20`；绑定 `ui/YumoAiConfigScreen.java:96-101` |
| 11 | 设置页：保存 | 点保存 | `#ya-save` | `config.html:85`；绑定 `ui/YumoAiConfigScreen.java:104-112` |
| 12 | 设置页：引擎开/关 | 点开关 | `#ya-autostart` | `config.html:35`；绑定 `ui/YumoAiConfigScreen.java:151-165` |
| 13 | 设置页：选贴边角 | 点四角之一 | `#ya-anchor-top-left/right/bottom-left/right` | `config.html:64-67`；绑定 `ui/YumoAiConfigScreen.java:118-126`；数值落点 `ui/YumoAiUi.java:869`（HUD 定位） |
| 14 | 设置页：启动/重启引擎 | 点按钮 | `#ya-engine-start`、`#ya-engine-restart` | `config.html:41-42`；绑定 `ui/YumoAiConfigScreen.java:128-139` |
| 15 | 设置页：端口/模型/偏移数字输入 | 键入数字 | `#ya-port`、`#ya-model`、`#ya-offset-x`、`#ya-offset-y` | `config.html:40,47,73,75`；输入处理 `ui/YumoAiConfigScreen.java:233`、`:364` |
| 16 | 设置页：模型文件列表选择 | 点列表项 | `#ya-models`（子项） | `config.html:48`；绑定 `ui/YumoAiConfigScreen.java:241-246`、`:258-262` |
| 17 | 设置页：状态显示（只读） | 自动刷新 | `#ya-engine-status`、`#ya-config-status` | `ui/YumoAiConfigScreen.java:340`、`:357` |
| 18 | 计划详情：关闭 | 点关闭 | `#ya-detail-close` | `plan-detail.html:17`；绑定 `ui/PlanDetailScreen.java:121-123` |
| 19 | 计划详情：取消计划 | 点取消 | `#ya-detail-cancel` | `plan-detail.html:25`；绑定 `ui/PlanDetailScreen.java:125-131` |
| 20 | 计划详情：继续规划 | 点继续 | `#ya-detail-revise` | `plan-detail.html:26`；绑定 `ui/PlanDetailScreen.java:133-139` |
| 21 | 计划详情：执行计划 | 点执行 | `#ya-detail-exec` | `plan-detail.html:27`；绑定 `ui/PlanDetailScreen.java:141-149` |
| 22 | HUD 显隐 | 命令 / 配置开关 | HUD 整块（只读，无内部按钮） | 命令 `command/YumoAiCommands.java:176`；显隐 `ui/YumoAiUi.java:732`（`setHudVisible`）；HUD 创建 `ui/YumoAiUi.java:766-817`；无按钮：见 `chat-hud.html:16-18` |

### 6.1 热键 / 命令（玩家入口）

- 热键：V = 打开对话面板（`command/YumoAiKeys.java:21-24`、`:31-34`）；默认键位描述在 `assets/yumoai/lang/zh_cn.json:1-4`。
- 命令 `/yumoai` 子命令（`command/YumoAiCommands.java:73-98`）：`on`(74)、`off`(75)、`status`(76)、`model <arg>`(77)、`hud`(81)、`hud on`(82)、`hud off`(83)、`hud pos <anchor> <x> <y>`(84)、`config`(90)、`hardware`(91)、`uirects`(93)、`plandemo`(95)、`chatdemo`(97)、`node`(98)。实现入口：`openConfig` 见 `command/YumoAiCommands.java:306`，`openChat` 见 `:331` 与 `:368`。

### 6.2 拖拽（明确结论：当前无）

全仓 `ui/` 与 `client/photo/` 下搜 `drag / Drag / mouseMove / onMouseMove / mousemove` **零命中**（本次核查命令输出为空）。因此现状不存在任何界面拖拽：HUD 只能靠 `/yumoai hud pos`（`command/YumoAiCommands.java:84`）或设置页四角（`config.html:64-67`）+ 偏移数字（`config.html:73-75`）间接调整。改版若要新增拖拽，属于新增能力；盘点结论只是「现在没有，别误删」，不构成要求。


## 附：复核方法

- 本报告的每个 file:line 均为 origin/main（f83ed3b）基线上、经 grep -n / awk 逐行核对的当前值；配色数字由第 5 节脚本实跑得到，非手工计数。
- worldbox 侧的引用行号按 GitHub 仓库 YuMo-233/worldbox 的 master 分支核对。
- 任务要求从 origin/master 派生，但本仓不存在 origin/master（默认分支为 main），故按最新 origin/main 头 f83ed3bbe505deeb01a96a8f128c72a95a03ab10（mod_version=1.2.0）建分支 ui-overhaul-inventory；分支已在 worktree 上切好，只加本报告一个文件，未改任何产品代码与界面。
