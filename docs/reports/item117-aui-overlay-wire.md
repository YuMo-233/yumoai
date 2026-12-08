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

云端 §2 的四组真机读数**拍摄于 7ea2537 之前**，第 2、3 组的形态名因此是旧值；本 PR 尚未在新
基线重拍截图（本轮约束：只做本地编译 + 单测，不起客户端）。判据脚本 `overlay-wire-gate.sh`
的期望表已按 main 语义更新（含 `SMALL=1` 的小视口上限分支），下次云端复跑即按新值判定。

## 2. 四组真机读数（云端 `visual.yml`，reusable workflow 钉 `visual-v3`）

四组各自一次 `workflow_dispatch`，四个 run 的判据都是 `verdict=0`（每组 34 条 PASS、0 FAIL）。
窗口尺寸走 dispatch 输入 → `prep.sh` 写 `fml.toml` 的 `earlyWindowWidth/Height` 与 `options.txt` 的 `guiScale`。

| 组 | run id | 窗口 | 档位 | GUI 视口 | 对话面板 | 设置面板 | HUD 条 | 占屏比（对话 / HUD） |
|---|---|---|---|---|---|---|---|---|
| 1 | 48058763452 | 1536×864 | 1 | 1536×864 | `modal-full` 360×250 @588,307 | `modal-full` 320×220 @608,322 | `persistent-full` 320×104 @10,734 | 23.4%×28.9% / 20.8%×12.0% |
| 2 | 48061335542 | 1536×864 | 3 | 512×288 | `modal-compact` 300×180 @106,54 | `modal-compact` 300×180 @106,54 | `persistent-compact` 240×52 @10,210 | 58.6%×62.5% / 46.9%×18.1% |
| 3 | 48061359436 | 854×480 | 2 | 427×240 | `modal-small` 240×160 @94,40 | `modal-small` 240×160 @94,40 | `persistent-micro` 176×22 @10,192 | 56.2%×66.7% / 41.2%×9.2% |
| 4 | 48063124101 | 1024×768 | 2 | 512×384 | `modal-compact` 300×180 @106,102 | `modal-compact` 300×180 @106,102 | `persistent-compact` 240×52 @10,306 | 58.6%×46.9% / 46.9%×13.5% |

每组三张截图（只存盘，未回看），artifact 内路径 `ci-visual-out/yumoai/overlay-<组>/shots/{chat,hud,config}.png`：

| 组 | artifact 名 | 非黑像素比（hud / chat / config） |
|---|---|---|
| 1 | `visual-yumoai-57` | 0.9988 / 0.9989 / 0.9950 |
| 2 | `visual-yumoai-58` | 0.9931 / 0.9930 / 0.9637 |
| 3 | `visual-yumoai-59` | 0.9888 / 0.9897 / 0.9700 |
| 4 | `visual-yumoai-60` | 0.9944 / 0.9947 / 0.9727 |

复跑一组：

```bash
gh workflow run visual.yml -R YuMo-233/yumoai --ref <分支> \
  -f scene=yumoai/overlay-854x480-2 \
  -f gate_script=ci/visual/scenario/yumoai/overlay-wire-gate.sh \
  -f window_width=854 -f window_height=480 -f gui_scale=2
```

判据只认 `gate-overlay-wire.txt` 末尾的 `verdict=`；`conclusion=success` 不算绿
（step 的 exit code 会被吞）。

## 3. 前后对比（旧读数 = `docs/reports/aui-overlay-budget.md` §5 的截图 bbox 实测）

旧读数是不设上限时三块面板在对应视口上的实测尺寸；新读数是同一窗口×档位下接上预算后的实测。

| 组 | 视口 | 对话：旧 → 新 | HUD：旧 → 新 | 变化 |
|---|---|---|---|---|
| 1536×864@1 | 1536×864 | 353×219 = 23%×25% → 360×250 = 23.4%×28.9% | 313×97 = 20%×11% → 320×104 = 20.8%×12.0% | 低档基本不动（相对误差 ≤ 2%，差在 bbox 不含边框与标题条），符合「低档不改外观」的设计 |
| 1536×864@2 | 768×432 | 707×441 = 46%×51% → 360×250 = 46.9%×57.9%（单测钉住，未单独真机） | 629×197 = 41%×23% → 320×104 = 41.7%×24.1% | 同上，仍在 `modal-full` 档 |
| 1536×864@3 | 512×288 | 1061×661 = 69%×77% → 300×180 = 58.6%×62.5% | 977×139 = 64%×16% → 240×52 = 46.9%×18.1% | 明显收窄：对话面板从占 2/3 屏退到 58%，HUD 退到紧凑形态（宽 240、高 52） |
| 854×480@2 | 427×240 | 707×389 = 83%×81% → 240×160 = 56.2%×66.7% | 651×93 = 76%×19% → 176×22 = 41.2%×9.2% | 变化最大：从「半个屏幕」变成不到六成，HUD 压成一行 |
| 1024×768@2 | 512×384 | 707×441 = 69%×57% → 300×180 = 58.6%×46.9% | 629×93 = 61%×12% → 240×52 = 46.9%×13.5% | 同档位不同纵横比，高度富余时形态不再变大 |

设置页：旧报告里 1536×864@1 = 775×261、1024×768@2 = 779×429 两格口径存疑（判为测到外层容器），
本 PR 真机实测两格都是 320×220，与 token 契约一致。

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

`GATES.md` 的 `G-WIRE-01..09`（本机维护，不进 git）。九条都是真实跑出来的读数：

| 编号 | 一句话结论 |
|---|---|
| G-WIRE-01 | `./gradlew clean build` → `BUILD SUCCESSFUL in 7s`，产出 `yumoai-1.1.5.jar` |
| G-WIRE-02 | `files=29 tests=233 failures=0 errors=0 skipped=4` |
| G-WIRE-03 | 矩阵正例 `verdict=PASS (failures=0, cap-scale=1.0)` exit 0；`--cap-scale=0.5` → `verdict=FAIL (failures=28)` exit 1 |
| G-WIRE-04 | 六组窗口×档位 → 形态的 7 条单测全 PASSED |
| G-WIRE-05 | CSS 不吃死数字、下发值裸 px 的 3 条单测全 PASSED |
| G-WIRE-06 | 把 `modal-full` 的 cap 改 0.30 后 `G-WIRE-04b` 判红（`expected: <modal-full> but was: <modal-compact>`），改回转绿 |
| G-WIRE-07 | 四组云端真机，四份 `verdict=0`，截图各三张 |
| G-WIRE-08 | 判据脚本正例 34 PASS / 负向（改坏面板矩形）3 FAIL `verdict=1` exit 1 |
| G-WIRE-09 | 22 个文件、2143 增 37 删，目录只在 ui / pages / test / docs / ci-visual / visual.yml |

## 6. 已知限制

1. **@4、@5 档没有真机**：云端四组只覆盖 @1/@2/@3；@4/@5 由 `OverlayBudgetMatrix` 的穷举矩阵
   和 `AuiOverlayWireTest` 的地板用例（320×240@1）覆盖，没有截图。
2. **本机终验未做**：本轮按约束不起本机客户端，像素观感（发虚、字重、图标对齐）只有云端软件渲染。
3. **`#ya-config-status` 的 rect 高为 0**：设置页状态行没内容时不占位，探针里
   `insideViewport=false`，属既有行为；判据只量面板与滚动区，不受影响。
4. **`modal-small` 是硬裁历史**：只留最近 2 轮，往上滚看不到更早消息；要看全文得把窗口开大。
5. **形态类只折叠内容，不调字号与间距**：字号恒 9 CSS px（旧报告 §3③ 的结论），小形态下的可读性靠真机判断。
6. **窗口尺寸只能整数像素 × 档位组合**：视口由 `窗口像素 ÷ 档位` 取整得到，
   像 1280×548@2 这种会在取整时差 1px，判据有 ±1 容差。
