# 覆盖层尺寸预算接线（PR #18 的后续）

把 `OverlayBudget` 从「算得出」变成「三页真吃」：`AuiViewportCompensation` 每 tick 按
「窗口像素 ÷ GUI 档位」算 GUI 视口，查预算得到形态，把形态宽度**裸 px**写进页面
`<body>` 的内联 CSS 变量，同时给 body 挂 `form-<形态>` 类；CSS 只做两件事 —— 面板宽高吃变量、
形态类折叠内容。PR #18 的报告 `docs/reports/aui-overlay-budget.md` §8 第 3 条写的
「只给了规则与工具，没接线」到这里收口。

## 1. 改动清单

| 文件 | 改了什么 | 为什么 |
|---|---|---|
| `src/main/java/com/yumo233/yumoai/ui/AuiViewportCompensation.java` | 加 `KINDS`（hud→PERSISTENT，screen/config→MODAL）、`record Plan`、纯函数 `plan(path, vw, vh)`、`viewportOf(mc, doc, guiScale)`、`applyBudget`、`appliedPlan/appliedForm`；`applyTo` 在文档建好时立刻补一次 | 一个地方同时管三页；纯函数留给单测，不碰 Minecraft / DOM |
| `src/main/resources/yumoai-ai/pages/chat.css` | token 里加 `--ya-ov-w/--ya-ov-h: 9999px`；对话面板 `width: min(var(--ya-panel-w), var(--ya-ov-w), calc(100vw - 16px))`、高同理；HUD 原来的 `max-height: calc(100vh - 6px)`（AUI 里是空规则）换成 `height: min(var(--ya-hud-h), var(--ya-ov-h))`；新增形态类规则 | 预算值必须是裸 px；首帧 9999px 等于「不设上限」，外观与接线前一致 |
| `src/main/resources/yumoai-ai/pages/config.css` | 设置面板宽高同样插入 `var(--ya-ov-*)` | 设置页与对话页同为 MODAL |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java` | HUD 行数按**预算高度**分档（&lt;40 留 1 行、&lt;80 留 2 行、其余 6 行）；`rebuildLog` 里 `trimForForm` 同样按高度裁历史（&lt;140 留 2 条、&lt;170 留 4 条）；日志重画的 key 拼上当前形态 | 22 高的 HUD 塞不下 6 行；小对话框不裁会把整页顶出去。按高度而不是按形态名，预算表加档不用改接线 |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiUiProbe.java` | `uirects` 的 doc 行追加 `form= / ov= / bodyClass= / fits=` | 云端判据只读日志，日志里必须能看见形态 |
| `src/main/resources/yumoai-ai/pages/version.txt`、`src/main/resources/yumoai-ai/version.txt` | 同步 +1（14） | 页面资源有实质改动 |
| `.github/workflows/visual.yml` | 加 `window_width / window_height / gui_scale` 三个 dispatch 输入（留空=按场景映射） | 通用层没有窗口尺寸输入，客户端起来后也没有改窗口的接口 |
| `ci/visual/scenario/yumoai/{overlay-wire.sh, overlay-wire-spec.sh, overlay-wire-gate.sh, overlay-{1536x864-1,1536x864-3,854x480-2,1024x768-2}.sh, prep.sh}` | 场景脚本拍三页、判据脚本只读日志、`prep.sh` 写 `run/config/fml.toml` 与 `run/options.txt` | 真机取证链路，判据与 `OverlayBudget` 的 cap 表同值 |

形态类规则（只加类、不改任何现有 id/class 名）：

- `form-modal-compact`：藏计划步骤 `#ya-plan-steps`，工具调用压成单行省略。
- `form-modal-small`：藏工具明细，计划卡 `max-height: 44px`，历史按高度裁到最近 2 轮（4 条）。
- `form-modal-tiny`：藏工具明细、计划卡与状态行，历史裁到最近 1 轮（2 条）。
- `form-persistent-micro`：藏提示行 `#ya-hud-hint`，日志不滚动。

## 1.5 基线变更：`7ea2537 小视口收窄上限`（PR #22 rebase 时并入）

PR #18 合进 main 之后，main 又加了一个 `7ea2537`：`OverlayBudget` 对小视口（宽 &lt;512 **或** 高 &lt;300）
改用独立上限表（MODAL 0.50/0.55、PERSISTENT 0.42/0.10、RAIL 0.38/0.30），并在形态表里插入
`modal-tiny 200×128`。本 PR rebase 到 main 后，**预算语义一律以 main 为准**（本分支不再带任何
`OverlayBudget.java` 改动），接线侧只做两件事：

- 形态名与尺寸全部读 `Budget` 返回值；内容折叠改成按**预算高度**分档，不再认形态名
  （`G-WIRE-04h` 用正则守住接线源码里不出现 `"modal-*" / "persistent-*" / "rail-*"` 字面量）。
- 受影响的映射（与 `G-WIRE-04c/04d/04e` 单测一致）：

| 窗口×档位 | GUI 视口 | 旧（7ea2537 之前） | 新（main 语义） |
|---|---|---|---|
| 1536×864@3 | 512×288 | `modal-compact` 300×180 / `persistent-compact` 240×52 | `modal-tiny` 200×128 / `persistent-micro` 176×22 |
| 854×480@2 | 427×240 | `modal-small` 240×160 / `persistent-micro` 176×22 | `modal-tiny` 200×128 / `persistent-micro` 176×22 |
| 320×240@1 | 320×240 | `modal-small` 240×160，fits=true | `modal-sheet` 304×224、`persistent-micro` 176×22，fits=false（main 的「地板允许降级」语义） |

§2 的四组真机读数已在**这条新基线上重拍**（2026-12-09，分支 `YuMo-233/aui-overlay-wire`
head `d40bcc0`，四个 run 全 `success`、判据全 `verdict=0`），第 2、3 组形态名即上表的
`modal-tiny` / `persistent-micro`。判据脚本 `overlay-wire-gate.sh` 的期望表按 main 语义更新
（含 `SMALL=1` 的小视口上限分支）。

## 2. 四组真机读数（云端 `visual.yml`，reusable workflow 钉 `visual-v3`）

四组各自一次 `workflow_dispatch`，**在 main 的 `7ea2537` 小视口语义基线上重拍**
（2026-12-09，head `d40bcc0`）：四个 run 全 `success`、判据全 `verdict=0`
（每组 34 条 PASS、0 FAIL、3 条只记录的 SOFT）。窗口尺寸走 dispatch 输入 → `prep.sh`
写 `fml.toml` 的 `earlyWindowWidth/Height` 与 `options.txt` 的 `guiScale`。

| 组 | run id | artifact | 窗口 | 档位 | GUI 视口 | 对话面板 | 设置面板 | HUD 条 | 占屏比（对话 / 设置 / HUD） |
|---|---|---|---|---|---|---|---|---|---|
| 1 | 48116554697 | `visual-yumoai-62` | 1536×864 | 1 | 1536×864 | `modal-full` 360×250 @588,307 | `modal-full` 320×220 @608,322 | `persistent-full` 320×104 @10,734 | 23.4%×28.9% / 20.8%×25.5% / 20.8%×12.0% |
| 2 | 48116569481 | `visual-yumoai-63` | 1536×864 | 3 | 512×288 | `modal-tiny` 200×128 @156,80 | `modal-tiny` 200×128 @156,80 | `persistent-micro` 176×22 @10,240 | 39.1%×44.4% / 39.1%×44.4% / 34.4%×7.6% |
| 3 | 48116584717 | `visual-yumoai-64` | 854×480 | 2 | 427×240 | `modal-tiny` 200×128 @114,56 | `modal-tiny` 200×128 @114,56 | `persistent-micro` 176×22 @10,192 | 46.8%×53.3% / 46.8%×53.3% / 41.2%×9.2% |
| 4 | 48116600689 | `visual-yumoai-65` | 1024×768 | 2 | 512×384 | `modal-compact` 300×180 @106,102 | `modal-compact` 300×180 @106,102 | `persistent-compact` 240×52 @10,306 | 58.6%×46.9% / 58.6%×46.9% / 46.9%×13.5% |

每组三张截图（只存盘，未回看），artifact 内路径
`ci-visual-out/yumoai/overlay-<组>/shots/{chat,hud,config}.png`：

| 组 | artifact 名 | 非黑像素比（hud / chat / config） |
|---|---|---|
| 1 | `visual-yumoai-62` | 0.9987 / 0.9988 / 0.9949 |
| 2 | `visual-yumoai-63` | 0.9918 / 0.9924 / 0.9780 |
| 3 | `visual-yumoai-64` | 0.9896 / 0.9896 / 0.9690 |
| 4 | `visual-yumoai-65` | 0.9944 / 0.9946 / 0.9727 |

复跑一组：

```bash
gh workflow run visual.yml -R YuMo-233/yumoai --ref <分支> \
  -f scene=yumoai/overlay-854x480-2 \
  -f gate_script=ci/visual/scenario/yumoai/overlay-wire-gate.sh \
  -f window_width=854 -f window_height=480 -f gui_scale=2
```
## 3. 前后对比（旧读数 = `docs/reports/aui-overlay-budget.md` §5 的截图 bbox 实测）

旧读数是不设上限（接线前）时三块面板在同一窗口×档位上的实测尺寸；新读数是接上预算后重拍的实测。
旧读数里没有 1536×864@2 与 1536×864@3 的设置页、以及 854×480@2 的设置页，标「无旧读数」。

| 组 | 视口 | 对话：旧 → 新 | 设置：旧 → 新 | HUD：旧 → 新 | 变化 |
|---|---|---|---|---|---|
| 1536×864@1 | 1536×864 | 353×219 = 23%×25% → 360×250 = 23.4%×28.9% | 775×261（口径存疑）→ 320×220 = 20.8%×25.5% | 313×97 = 20%×11% → 320×104 = 20.8%×12.0% | 低档基本不动（相对误差 ≤ 2%，差在 bbox 不含边框与标题条），符合「低档不改外观」的设计 |
| 1536×864@2 | 768×432 | 707×441 = 46%×51% → 360×250 = 46.9%×57.9%（单测钉住，未单独真机） | 无旧读数 → 320×220（同上，单测钉住） | 629×197 = 41%×23% → 320×104 = 41.7%×24.1% | 同上，仍在 `modal-full` 档 |
| 1536×864@3 | 512×288 | 1061×661 = 69%×77% → 200×128 = 39.1%×44.4% | 无旧读数 → 200×128 = 39.1%×44.4% | 977×139 = 64%×16% → 176×22 = 34.4%×7.6% | 收窄最狠的一组：视口掉到 512×288 触发小视口上限表，对话面板从占 2/3 屏退到不足四成，HUD 压成一行 22 高 |
| 854×480@2 | 427×240 | 707×389 = 83%×81% → 200×128 = 46.8%×53.3% | 无旧读数 → 200×128 = 46.8%×53.3% | 651×93 = 76%×19% → 176×22 = 41.2%×9.2% | 变化最大：从「几乎满屏」变成不到一半，HUD 压成一行 |
| 1024×768@2 | 512×384 | 707×441 = 69%×57% → 300×180 = 58.6%×46.9% | 779×429（口径存疑）→ 300×180 = 58.6%×46.9% | 629×93 = 61%×12% → 240×52 = 46.9%×13.5% | 同档位不同纵横比：视口高 384（≥300）不触发小视口表，仍走 `modal-compact`；高度富余时形态不再变大 |

三块面板的占屏比全部落在 `OverlayBudget` 的 cap 之内（MODAL full 0.60/0.70、compact 0.75/0.70、
小视口 0.50/0.55；PERSISTENT full 0.45/0.25、compact 0.55/0.20、micro 0.75/0.15），判据逐条核过。
设置页旧报告里 1536×864@1 = 775×261、1024×768@2 = 779×429 两格口径存疑（判为测到外层容器），
本 PR 真机重拍两格都是预算给的值（320×220 / 300×180），与 token 契约一致。

## 4. 落地时踩到的坑（结论，别重踩）

1. **开发态 `fml.toml` 的 `earlyWindow*` 只在没关早期窗时生效**。写 `earlyWindowProvider = "fml:empty"`
   等于关掉早期窗口，日志报 `Failed to find ImmediateWindowProvider fml:empty, disabling`，
   客户端自己按原版 854×480 开窗 —— 首轮三个组的窗口都落在这里。去掉该键、只留
   `earlyWindowWidth/Height` + `earlyWindowControl = true`，窗口才是 dispatch 要的尺寸。
2. **`run/options.txt` 只能改一行，不能整文件重写**。客户端会重写这个文件，其它键丢了会连带
   改掉玩家的设置；`prep.sh` 用「过滤掉 `guiScale:` 行再追加」的方式写。
3. **AUI 1.3.2 的 `max-width/max-height` 只认裸长度**，写 `calc()/min()/clamp()` 会静默跳过。
   所以下发的变量值必须是 `360px` 这种裸 px（`G-WIRE-05c` 用正则守住），
   CSS 里原来的 `max-height: calc(100vh - 6px)` 是条空规则，已删。
4. **变量必须写在 `<body>` 的內联样式上**。`VarResolver` 从元素自身沿 `parentElement` 往上找，
   `body.ya-screen` 样式表里定义的同名 token 会先命中；只有 body 的内联声明能压过它。
   同理，`Element.setInlineStyleProperty` 才是写变量的正确入口（`getStyle().setProperty` 是它的转调）。
5. **同值重复写不会重排**（`commitInlineDeclarations` 先比 style 串），但仍只在形态或尺寸变了才写，
   省掉每 tick 的 class 串操作。
6. **AUI 没有结构性伪类**，「只留最近 N 轮」不能在 CSS 里做：Java 侧按当前形态裁历史后重画
   （`trimForForm`），日志的 key 里拼上形态，形态一变就重画一次。
7. **云端只有 llvmpipe 软件渲染**，判据一律量日志矩形，观感（9px 字在小形态下的清晰度、字体发虚）
   只能本机终验。

## 5. 门禁

`GATES.md` 的 `G-WIRE-01..09`（本机维护，不进 git），外加复跑新基线时追加的 `G-WIRE-10` 与
`G-TINY-09`。
前十条都是真实跑出来的读数（2026-12-09 在 rebase 后的 `d40bcc0` 上复跑）；末一条是 PR rebase 到
`origin/main` 之后的复拍（head `8ab5312`），口径与 G-TINY-08 一致。

| 编号 | 一句话结论 |
|---|---|
| G-WIRE-01 | `./gradlew clean build --console=plain` → `BUILD SUCCESSFUL in 8s`，产出 `build/libs/yumoai-1.1.5.jar` |
| G-WIRE-02 | `files=29 tests=238 failures=0 errors=0 skipped=4`（rebase 前 233；+5 是 `G-WIRE-04h` 与随 main 语法调整的映射断言） |
| G-WIRE-03 | 矩阵正例 `verdict=PASS (failures=0, cap-scale=1.0)` exit 0；`--cap-scale=0.5` → `verdict=FAIL (failures=31)` exit 1（旧条目记 28，小视口形态表变长后失败项增多） |
| G-WIRE-04 | `*AuiOverlayWireTest*` 11 条全 PASSED：`04a`..`04h` 八条映射 + `05a`..`05c` 三条 CSS 约束 |
| G-WIRE-05 | 三页最外层面板宽高吃变量、下发值裸 px 的 3 条单测全 PASSED |
| G-WIRE-06 | 把 `modal-full` 的 cap 改 0.30 后 `G-WIRE-04b` 判红（`expected: <modal-full> but was: <modal-compact>`），改回转绿 |
| G-WIRE-07 | 四组云端真机（**在 main 的 `7ea2537` 小视口语义新基线上重拍**，head `d40bcc0`），四份 `verdict=0`、每份 34 PASS / 0 FAIL / 3 SOFT，截图各三张：1536×864@1 run 48116554697（`visual-yumoai-62`）、1536×864@3 run 48116569481（`visual-yumoai-63`）、854×480@2 run 48116584717（`visual-yumoai-64`）、1024×768@2 run 48116600689（`visual-yumoai-65`） |
| G-WIRE-08 | 判据脚本正例 34 PASS / 负向（改坏面板矩形）3 FAIL `verdict=1` exit 1 |
| G-WIRE-09 | `git diff --stat origin/main...HEAD` = 19 个文件、1359 增 54 删；目录只在 ui / pages / test / docs / ci-visual / visual.yml |
| G-WIRE-10 | 新基线复跑（本次）：构建 8s、238 测试 0 失败、矩阵正负例、`AuiOverlayWireTest` 11 条、云端四组 `verdict=0` —— 逐项读数见 `GATES.md` |
| G-TINY-01..08 | 小形态文字适配的门禁（见 §7）：构建 15s、`files=30 tests=245 failures=0 errors=0 skipped=4`、`AuiTinyTextTest` 7 条全绿、矩阵正负例不变、云端四组各 `verdict=0` —— 逐项读数见 `GATES.md` 的 G-TINY 段 |
| G-TINY-09 | **rebase 后四组云端复拍**（新基线 `7ea2537` 语义下），head `8ab5312`：构建 2s 出 `yumoai-1.1.6.jar`、`files=31 tests=248 failures=0 errors=0 skipped=4`、矩阵正负例不变、四 run 全 `conclusion=success` 且 `verdict=0`（46/56 PASS、0 FAIL、3 SOFT） |

## 6. 已知限制

1. **@4、@5 档没有真机**：云端四组只覆盖 @1/@2/@3；@4/@5 由 `OverlayBudgetMatrix` 的穷举矩阵
   和 `AuiOverlayWireTest` 的地板用例（320×240@1）覆盖，没有截图。
2. **本机终验未做**：本轮按约束不起本机客户端，像素观感（发虚、字重、图标对齐）只有云端软件渲染。
3. **`#ya-config-status` 的 rect 高为 0**：设置页状态行没内容时不占位，探针里
   `insideViewport=false`，属既有行为；判据只量面板与滚动区，不受影响。
4. **小形态是硬裁历史**：`modal-small` 只留最近 2 轮、`modal-tiny` 只留最近 1 轮，
   往上滚看不到更早消息；要看全文得把窗口开大。
5. **形态类只折叠内容，不调字号与间距**：字号恒 9 CSS px（旧报告 §3③ 的结论），小形态下的可读性靠真机判断。
6. **窗口尺寸只能整数像素 × 档位组合**：视口由 `窗口像素 ÷ 档位` 取整得到，
   像 1280×548@2 这种会在取整时差 1px，判据有 ±1 容差。
7. **`modal-tiny`（200×128）的文字几何只靠云端探针**：§7 修完三处病象后，判据能断「按钮单行高、
   页脚不出面板、按钮不出右缘、空态不超宽」，但断不了字形/字重/抗锯齿；且 AUI 1.3.2 不支持
   `::placeholder`，小形态下占位文案没法换成短的，只能靠输入框 36px 宽截断显示。

## 7. 小形态文字适配（`modal-tiny` 200×128）

### 7.1 三处病象（改前）

| 位置 | 病象 | 机制 |
|---|---|---|
| 设置页「启动 / 重启引擎」 | 按钮被压成竖排单字（「启」「动」各占一行，按钮高 38） | 端口那行是 `.ya-row`（flex 单行不折），`.ya-label` 早先是 `flex: 0 0 auto; min-width: 56px` 不肯让位，200 宽面板里 label + 输入框 + 两个按钮挤不下，按钮被压到最小内容宽度，中文按字折行 |
| 设置页「保存」 | 贴住面板底边、下缘被裁 | `.ya-config-footer` 是 `.ya-config-scroll` 的子元素 + `position: sticky; bottom: 0`；面板只有 128 高时它被滚动内容的高度顶到面板外，sticky 只保证「滚到哪贴到哪」，不保证在本体内 |
| 对话页空态提示 | 文案右缘被裁 | `#ya-log .ya-empty` 是 `align-self: center` + 无宽度约束，9px 字号下文案比日志区宽，超出的部分被日志区裁掉 |

### 7.2 改法

| 文件 | 改动 |
|---|---|
| `src/main/resources/yumoai-ai/pages/config.html` | `.ya-config-footer`（`#ya-config-status` + `#ya-save`）从 `.ya-config-scroll` 里搬出，成为 `.ya-config-panel` 的直接子元素：header / scroll(`flex:1`) / footer 三段式，与 header 对称。只搬位置，不动任何 id/class |
| `src/main/resources/yumoai-ai/pages/config.css` | `.ya-label` 改 `flex: 0 1 auto; min-width: var(--ya-label-min, 0)` + nowrap / overflow hidden / text-overflow ellipsis（宽了先截标签，不挤控件）；`.ya-config-footer` 删 `position: sticky; bottom: 0` 改 `flex: 0 0 auto`；新增小形态段：`.ya-row` 允许 `flex-wrap: wrap`、行内按钮 `flex: 0 0 auto`、`#ya-port` 收到 36px |
| `src/main/resources/yumoai-ai/pages/chat.css` | `.ya-panel .button` / `.ya-config-panel .button` 加 `white-space: nowrap`（宁可整块折行，不许把「启动」拆成两个字）；`#ya-log .ya-empty` 改 `align-self: stretch; box-sizing: border-box; width: 100%` + `white-space: normal; word-break: break-all; overflow-wrap: break-word`（占满日志区宽度、在内部折行，居中仍靠 text-align） |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiUiProbe.java` | 新增 `dumpPageButtons`，把设置页每个 `.button` 的 id / x / y / w / h / right / bottom / insidePanel / 文案打进日志；`CONFIG_SELECTORS` 加 `.ya-config-footer`，`CHAT_SELECTORS` 加 `#ya-log .ya-empty` |
| `src/test/java/com/yumo233/yumoai/ui/AuiTinyTextTest.java`（新增） | 7 条静态门禁：`G-TINY-03a/03b`（页脚不是 scroll 后代、无 sticky）、`G-TINY-04a`..`04d`（按钮 nowrap、小形态 `.ya-row` 折行、空态折行、标签可收缩）、`G-TINY-05`（11 个原 id 全在） |
| `ci/visual/scenario/yumoai/overlay-wire-gate.sh` | 新增 `G-TINY-06` 段：小形态下每个按钮 `h ≤ 20`（单行）、页脚 `bottom ≤ panel bottom-2`、按钮 `right ≤ panel right-2`、空态 `w ≤ panel w-12` |

### 7.3 四组真机读数（云端 `visual.yml`，`scaffold_ref=visual-v4`，head `8ab5312`）

> head `2abcd78` 那一轮四组读数已作废：PR rebase 到 `origin/main` 时基线变更（`7ea2537` 小视口收窄上限），
> 且云端 `1024x768@2` 组出现一次「面板宽 512 / 高 97 / 输入框宽 0」的判红。查日志是探针抢跑，不是接线问题：
> 面板刚 open 就发 `/yumoai uirects`，AUI 只到 `FIRST_PAINT`（elapsedMs=327），样式要 `CSS_SETTLED`(413ms) / 
> `READY_PAINT`(597ms) 才落定，量到的是没套样式的布局。已在 `overlay-wire.sh` 的三处探针前加 `wait_paint`
（等对应文档的 `stage=READY_PAINT`，等不到只记一笔照常探针由门禁判红），提交 `8ab5312`，四组云端重拍。

四次 `workflow_dispatch` 全 `conclusion=success`，四份判据全 `verdict=0`：

| 组 | run id | artifact | 窗口×档位 | GUI 视口 | 形态（对话 / 设置 / HUD） | 设置页页脚 | 按钮 | 空态 | 非黑比（hud / chat / config） |
|---|---|---|---|---|---|---|---|---|---|
| 1 | 48170492564 | `visual-yumoai-75` | 1536×864@1 | 1536×864 | `modal-full` 360×250 / `modal-full` 320×220 / `persistent-full` 320×104 | 610,515 316×25，bottom=540 ≤ 542-2 | 10 个，全 h=19 | 344×13（panel 360） | 0.9983 / 0.9985 / 0.9983 |
| 2 | 48170512639 | `visual-yumoai-76` | 1536×864@3 | 512×288 | `modal-tiny` 200×128 / `modal-tiny` 200×128 / `persistent-micro` 176×22 | 158,181 196×25，bottom=206 ≤ 208-2 | 10 个，全 h=19 | 184×26（panel 200） | 0.9924 / 0.9926 / 0.9912 |
| 3 | 48170526951 | `visual-yumoai-77` | 854×480@2 | 427×240 | `modal-tiny` 200×128 / `modal-tiny` 200×128 / `persistent-micro` 176×22 | 116,157 196×25，bottom=182 ≤ 184-2 | 10 个，全 h=19 | 184×26（panel 200） | 0.9901 / 0.9901 / 0.9881 |
| 4 | 48170554143 | `visual-yumoai-78` | 1024×768@2 | 512×384 | `modal-compact` 300×180 / `modal-compact` 300×180 / `persistent-compact` 240×52 | 108,255 296×25，bottom=280 ≤ 282-2 | 10 个，全 h=19 | 284×13（panel 300） | 0.9948 / 0.9948 / 0.9933 |

判据条数：第 1、4 组各 46 PASS / 0 FAIL / 3 SOFT（非小形态，不跑按钮单行那 10 条）；第 2、3 组各
56 PASS / 0 FAIL / 3 SOFT。四份末行都是 `verdict=0`。SOFT 全是截图非黑比，只记录不判红。

关键对照（改前 → 改后，第 3 组 854×480@2 为例）：

| 指标 | 改前 | 改后 |
|---|---|---|
| 「保存」下缘 / 面板下缘 | 页脚在滚动区里被顶出，仅剩上半截 | footer bottom=182 = 面板 bottom-2 |
| 「启动」按钮高 | 38（两行字） | 19（单行） |
| 「保存」右缘 / 面板右缘 | 出框 | right=312 = 面板 right-2 |
| 空态提示宽度 / 日志区 | 260 > 188，右缘被裁 | 184 ≤ 188，两行折行完整显示 |

截图仍只存盘未回看：artifact 内 `ci-visual-out/yumoai/overlay-<组>/shots/{chat,hud,config}.png`，每组三张齐全。

### 7.4 判据自身正负例

同一脚本本机干跑（`VB_RUN_LOG` 指向上一轮 854×480@2 真机日志）：
正例 56 PASS / 0 FAIL、`verdict=0`、exit 0；负例（把按钮高改成 38、页脚越界 4px、保存右缘出框、空态 260 宽）
在这四条上判红、`verdict=1`、exit 1。说明这条几何断言真的会红，不是摆设。

### 7.5 仍存限制

1. **`::placeholder` 做不了**：AUI 1.3.2 的伪元素只支持 `::before/::after/::scrollbar` 一类，不支持
   `::placeholder`，小形态下没法换短占位文案；只能靠输入框收到 36px 宽截断显示。
2. **小形态按钮是整行宽**：`.ya-row` 折行后按钮独占一行、撑满 170px 行宽（`flex: 0 0 auto` 在 AUI 的
   flex 实现下仍被拉满）。视觉上是一排大按钮，不影响单行与不出框，但比自然宽度宽。
3. **滚动区内容仍可能 `insidePanel=false`**：`modal-tiny` 面板只有 128 高，设置页内容比它长，未滚到的
   行（`ya-engine-start/restart`、`ya-hud-enabled`、四个 anchor）矩形落在面板外属正常；判据只断横向不出框。
4. **本机终验未做**：按约束不起本机客户端，字形观感仍只有云端软件渲染。
5. **探针要等样式落定**：`/yumoai uirects` 必须在文档 `stage=READY_PAINT` 之后再发，否则量到的是没套样式的
   布局（面板占满整屏、输入框宽 0），门禁会假红。场景脚本已用 `wait_paint` 兜住，但将来加新页面探针时，
   仍然要等这一拍——别「open 完立刻量」。

