# 云端拍图薄壳 + 对话面板结构门禁（2026-12-08）

## 一句话
yumoai 现在是 mc-ai-scaffold 云端拍图的第二个调用方：一条 `workflow_dispatch` 就在 GitHub 的
软件渲染机器上起客户端、按 V 开对话面板、把七条选择器的实时矩形写进日志、拍一张干净帧，
判据脚本按结构判红/绿 —— 本轮实得 **`verdict=0`（32 条 PASS / 0 条 FAIL）**。

- 成功 run：<https://github.com/YuMo-233/yumoai/actions/runs/47879388629>（`conclusion=success`，`headSha=ec5446f`）
- 产物 artifact：`visual-yumoai-2`（169 KB）＝ `shots/chat-panel.png`、`client.log`、
  `gate-chat-panel.txt`、`scene.txt`、`timing.txt`、`timing.tsv`、`png-stats.txt`、`resample.tsv`、`java-before.txt`

## 交付物

| 文件 | 作用 |
| --- | --- |
| `.github/workflows/visual.yml` | 薄壳：只有 `workflow_dispatch`，`uses: YuMo-233/mc-ai-scaffold/.github/workflows/visual-shot.yml@visual-v1`（钉 tag） |
| `ci/visual/scenario/yumoai/prep.sh` | 删掉 `gradle.properties` 里写死的 `org.gradle.java.home`；AUI 走 gradle 依赖，不构造发布件 |
| `ci/visual/scenario/yumoai/chat-panel.sh` | 建固定种子世界 → 按 V 开面板 → `/yumoai uirects` → 拍干净帧 |
| `ci/visual/scenario/yumoai/chat-panel-gate.sh` | 五条结构断言 + 两条软判据，末尾 `verdict=` 并 exit |

复跑（`gh workflow run` 要求工作流文件已在默认分支，见「踩坑 1」）：

```sh
gh workflow run visual.yml -R YuMo-233/yumoai --ref <分支> -f scene=yumoai/chat-panel
```

## 门禁原文（run 47879388629 的 `gate-chat-panel.txt`，逐条照抄）

```
== 对话面板结构门禁（读探针日志，不读像素）==
日志：/home/runner/work/yumoai/yumoai/ci-visual-out/yumoai/chat-panel/client.log
PASS  探针块存在｜实得=[17:33:17] ... [yumoai-ai] uirects window=854x480 guiScale=2 gui=427x240｜期望=至少一条 uirects window=
---- 环境（探针头实测）----
PASS  窗口尺寸｜实得=854x480｜期望=854x480
PASS  界面缩放｜实得=2｜期望=2
PASS  GUI 视口｜实得=427x240｜期望=427x240
---- 断言 1：七条选择器 state=present ----
PASS  选择器 .ya-panel｜实得=present｜期望=state=present
PASS  选择器 #ya-log｜实得=present｜期望=state=present
PASS  选择器 #ya-status｜实得=present｜期望=state=present
PASS  选择器 .ya-input-row｜实得=present｜期望=state=present
PASS  选择器 #ya-input｜实得=present｜期望=state=present
PASS  选择器 #ya-send｜实得=present｜期望=state=present
PASS  选择器 #ya-close｜实得=present｜期望=state=present
---- 断言 2：关键元素宽高 > 0 ----
PASS  尺寸 .ya-panel（w）｜实得=360｜期望=> 0
PASS  尺寸 .ya-panel（h）｜实得=224｜期望=> 0
PASS  尺寸 #ya-log（w）｜实得=356｜期望=> 0
PASS  尺寸 #ya-log（h）｜实得=155｜期望=> 0
PASS  尺寸 #ya-input（w）｜实得=315｜期望=> 0
PASS  尺寸 #ya-input（h）｜实得=17｜期望=> 0
PASS  尺寸 #ya-send（w）｜实得=25｜期望=> 0
PASS  尺寸 #ya-send（h）｜实得=19｜期望=> 0
PASS  尺寸 #ya-close（w）｜实得=25｜期望=> 0
PASS  尺寸 #ya-close（h）｜实得=19｜期望=> 0
---- 断言 3：insideViewport=true，insidePanel=true ----
PASS  insideViewport .ya-panel｜实得=true｜期望=true
INFO  insidePanel .ya-panel（自身为参照系）｜实得=n/a（期望 n/a）
PASS  insideViewport #ya-log｜实得=true｜期望=true
PASS  insidePanel #ya-log｜实得=true｜期望=true
PASS  insideViewport #ya-input｜实得=true｜期望=true
PASS  insidePanel #ya-input｜实得=true｜期望=true
PASS  insideViewport #ya-send｜实得=true｜期望=true
PASS  insidePanel #ya-send｜实得=true｜期望=true
PASS  insideViewport #ya-close｜实得=true｜期望=true
PASS  insidePanel #ya-close｜实得=true｜期望=true
---- 断言 4：面板矩形完整落在 GUI 画面内 ----
    面板 rect：x=34 y=8 right=394 bottom=232，GUI=427x240
PASS  面板在 GUI 画面内｜实得=x=34 y=8 right=394 bottom=232 ∈ [0,0]-[427,240]｜期望=整条 rect 不出界
---- 断言 5：#ya-send 与 #ya-close 互不重叠 ----
    #ya-send rect：x=361 y=207 w=25 h=19
    #ya-close rect：x=363 y=12 w=25 h=19
PASS  send/close 不重叠｜实得=x 区间 [361,386] vs [363,388]｜期望=并集不交叠
---- 软判据（只记录，不改 verdict）----
SOFT  截图非黑比例 nonblack_ratio｜实得=0.9984｜（只记录，不判红）
SOFT  面板占屏比例｜实得=78.7%（360x224 / 427x240）｜（只记录，不判红）

verdict=0
```

判据全部读 `[yumoai-ai] uirects` 探针日志（`ui/YumoAiUiProbe.java`），不读像素：
AUI 在 llvmpipe 下的合成与真 GPU 不同，像素级观感留本机终验，云端只钉结构。

## 场景怎么跑通的

1. `/api/game/create` 建单人存档 `visual-chat-panel`、种子 `20261208`、creative、normal。
   建世界在脚手架侧最长 180 s，而 `lib.sh` 的 `VB_HTTP_TIMEOUT` 默认 60，场景脚本自己拧到 300。
2. 等 2 s（地形与出生点定位），确认 `/api/screen/state` 的 `name` 是 `null`，再 `/api/input/key V`。
   有界面时按键被界面吃掉，只有 `screen == null` 才走 `KeyMapping.consumeClick`
   （`InputInjector.keyInternal` → `keyboardHandler.keyPress` → `KeyMapping.click`）。
3. 轮询 `/api/screen/state` 命中 `com.yumo233.yumoai.ui.YumoAiUi$ChatScreen`——**第 1 次轮询就命中**。
4. `/yumoai uirects` 让探针把 window / viewport / 每个选择器的 `x y w h right bottom
   insideViewport insidePanel` 打进日志，再 `sleep 1` 让 AUI 完成一次布局与字体上传。
5. `vb_shot` 拍 `chat-panel.png`，非黑比例 < 0.99 就等 3 s 重拍（本轮 1 次即 0.9984）。

## 耗时拆解（同一分支两次 run，秒）

| 分段 | 首跑 47877718111 | 二跑 47879388629 |
| --- | --- | --- |
| 环境准备（checkout / JDK / Python / 缓存还原 / Xvfb） | 15.2 | 53.8 |
| 构建（工具层 jar + `./gradlew build`） | 124.0 | 105.4 |
| 客户端启动（`runClient` 起到 `/api/health` 就绪） | 39.0 | 34.6 |
| 场景 + 拍图（建世界 / 开面板 / 探针 / PNG） | 24.2 | 20.3 |
| 收尾（停客户端 + 统计 + 判据 + 上传） | 24.1 | 25.8 |
| 一轮总耗时 | 226.5 | 239.9 |

机器 4 核 / 15.7 GB / `llvmpipe`。Gradle 缓存 key 含调用方仓库 + 场景，二跑环境准备反而慢
（缓存 zip 解压开销），构建则快了 18.6 s。想快就只动场景脚本：**改场景不碰 Java 也照样整轮重跑**。

## 云端差异与踩坑

1. **`workflow_dispatch` 要求工作流文件已在默认分支**。首推分支后直接 dispatch 拿到
   `HTTP 404: workflow visual.yml not found on the default branch`。所以先把本分支合进 `main`
   （PR #14，合并提交 `864b745`）让 `visual.yml` 上默认分支，之后 `--ref YuMo-233/alewife` 就能跑分支内容；
   worldbox 当年用「临时 push 触发」绕，本仓库不走那条路（私有库分钟数）。
2. **本机 `org.gradle.java.home` 必须删**：`gradle.properties` 里写的是 `C:/Program Files/Java/jdk-21.0.11`，
   runner 上没有这个路径，Gradle 直接 `Java home supplied is invalid`。`prep.sh` 照抄 `build.yml` 的做法。
3. **一次 `uirects` dump 里聊天页会出现两次**：先是七条主选择器，后是 `#ya-plan*` 五个子元素。
   没有计划时 plan 元素是 `x=0 y=0 w=0 h=0 insideViewport=false insidePanel=false` ——
   判据**不能**对 plan 断言，只能对七条主选择器断言（本门禁正是这么做的）。
4. **复合选择器会抢前缀匹配**：日志里同时有 `sel=#ya-log` 和 `sel=#ya-log .ya-tool state=absent`。
   第一版判据用 `grep -F "doc=... sel=$1 "` 命中后者、`tail -1` 拿到 `absent` 判红（本地桩测抓到的真 bug）。
   现版本按字段整词比对，且要求 `sel=` 后面紧跟的字段以 `x=` 或 `state=` 开头。
5. **没有引擎面板照样能开**：`YumoAiClientSetup` 只在 tick / 登入登出挂钩子，进世界不拉引擎，
   `/yumoai on` 是拉引擎而不是开面板。所以云端不下载模型、不起 `llama-server`，「未连接」状态可用。
6. **V 键注入这条路是通的**，不需要靠 `/yumoai plandemo` 替代（它只作「V 打不开」时的诊断：
   区分按键链路坏还是面板本身打不开；真打不开就 `exit 1` 并写进报告，不凑绿）。
7. **窗口尺寸恒定**：MDG `runClient` 吃不起 `--args`，默认窗口 854×480、`guiScale=2` → GUI 427×240。
   面板 `min(360px, 100vw-16px) × min(250px, 100vh-16px)` 落到 360×224，占屏 78.7%。
8. **`conclusion=success` 不等于门禁绿**：判据 step 是 `if: always()`，要认的是脚本自己打印的 `verdict=`。
   首跑正是如此：场景脚本在收尾处因 `kv scene=ok` 少传参数报 `$2: unbound variable`（`set -u`），
   step 红了但判据照样跑出 `verdict=0`——反过来说明两个 step 互不掩盖。

## 以后加一条场景（最小步骤）

1. 写 `ci/visual/scenario/yumoai/<scene>.sh`：`source "$VB_LIB_DIR/lib.sh"`，只用 `vb_*` 接口，
   固定种子、固定机位、别塞业务；证据写进 `$VB_OUT_DIR/scene.txt`。
2. 写 `ci/visual/scenario/yumoai/<scene>-gate.sh`：读 `${VB_RUN_LOG:-$VB_OUT_DIR/client.log}`，
   逐条打印 `PASS/FAIL + 实得值`，末尾 `echo "verdict=$VERDICT"` 并按它 `exit`。
3. 跑：`gh workflow run visual.yml -R YuMo-233/yumoai -f scene=yumoai/<scene> -f gate_script=ci/visual/scenario/yumoai/<scene>-gate.sh`
4. 看 artifacts 里的 `<scene>-gate.txt` 的 `verdict` 与 `shots/*.png`（图只存盘不回看），再写 `docs/reports/`。

## 云端场景清单

一条场景 = `ci/visual/scenario/yumoai/<scene>.sh`（跑）+ `<scene>-gate.sh`（判），都用
`gh workflow run visual.yml -R YuMo-233/yumoai --ref <分支> -f scene=yumoai/<scene> -f gate_script=ci/visual/scenario/yumoai/<scene>-gate.sh` 复跑。
**绿不绿只看 artifact 里 `<scene>-gate.txt` 末尾的 `verdict=0`**，不看 workflow 的 `conclusion`。

| 场景 | 覆盖 | 判据脚本 |
| --- | --- | --- |
| `yumoai/chat-panel` | 开面板 + 七条选择器矩形 + 一张干净帧 | `chat-panel-gate.sh` |
| `yumoai/chat-panel-e2e` | 云端真起 llama.cpp + 面板里发三句话（G7 常驻条之外的对话链路） | `chat-panel-e2e-gate.sh` |
| `yumoai/overlay-*` | AUI 覆盖层按窗口尺寸/缩放接线（四档分辨率） | `overlay-wire-gate.sh` |
| `yumoai/lifecycle` | 一个客户端进程里从头用到尾、重启一次：G8 Esc 关面板、G9 重开对话清空、G10 退出后 llama-server 消失、G11 hud off/on/pos 且重开后仍在 | `lifecycle-gate.sh` |

`lifecycle` 与前几条的两点不同，改它之前先知道：

- **它自己起客户端**：开头 `VB_XVFB_PID= bash "$VB_LIB_DIR/client.sh" stop`（传空保住 Xvfb），
  `export YUMOAI_DEBUG_UIRECTS=1` 后再 start。自动探针的开关只在客户端启动时读环境变量，
  而 workflow 起客户端那一步插不进变量，`prep.sh` 又是所有场景共用的，所以只能在场景里做。
  停客户端一律传空 `VB_XVFB_PID`，否则 Xvfb 被杀、下一段没显示器。
- **两段日志分开存**：`client.sh start` 会 `: > "$VB_RUN_LOG"`，所以段 A/段 B 各写
  `client-a.log` / `client-b.log`，再各抄一份 `client-seg1.log` / `client-seg2.log` 给门禁读。
- **G10 只能在门禁里判**：引擎进程要在 workflow 的 `client.sh stop` 之后才该消失，
  场景结束时只能证明「引擎还在跑」（写进 `scene.txt`），归零那一下由门禁数。
- **设置页里滚动区以下的控件云端点不到**：`config.html` 的 `.ya-config-scroll` 默认滚到顶，
  「重启引擎」与四个贴角按钮都在折叠线以下；AUI 的滚动只认真滚轮，脚手架没有滚轮注入接口
  （见 `docs/reports/config-page.md` §5）。所以门禁对 `#ya-engine-restart` 只硬判「按钮在场」，
  `insidePanel` 与 A11 的点击都记 SOFT——硬判会是假红。

## 没做的

- 没动 `GATES.md`（本轮范围外）。新门禁要不要登记成 `G-*-n` 由主人定。
- 没做像素级断言、没做基线图对比：云端 llvmpipe 的合成与真 GPU 不同，观感留本机。
- 计划卡（`#ya-plan*` / `plan-detail.html`）还没有云端场景：探针数据已在日志里，
  但「什么时候该出现计划卡」这条业务判据没定，先不凑一条只拍矩形的场景。
