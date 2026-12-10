# 云端视觉场景清单（yumoai）

`.github/workflows/visual.yml` 是薄壳，通用能力（Xvfb/llvmpipe、起停客户端、HTTP 拍图、
统计耗时）全在 mc-ai-scaffold 的 reusable workflow `visual-shot.yml@visual-v4`。
本目录只放**场景脚本**（`<scene>.sh`）与**判据脚本**（`<scene>-gate.sh`）。

## 怎么跑

```sh
# scene = 本目录里去掉 .sh 的路径；gate_script = 对应判据
gh workflow run visual.yml -R YuMo-233/yumoai --ref <分支> \
  -f scene=yumoai/<场景> \
  -f gate_script=ci/visual/scenario/yumoai/<场景>-gate.sh
# 跑完取产物看判据
gh run download <run-id> -R YuMo-233/yumoai -D /tmp/out
```

**绿不绿只看判据脚本自己打印的 `verdict=0`**，不看 workflow 的 `conclusion=success`
（step 的 exit 会被 workflow 吞掉）。判据末尾必打 `verdict=N`。

## 约定

- 场景脚本跑在 workflow 已 `client.sh start` 的客户端之上；判据脚本跑在 workflow 的
  `client.sh stop` 之后。需要多次重启的场景（如 `hardware`）由**场景脚本自管客户端**：
  开头 `VB_XVFB_PID= bash "$VB_LIB_DIR/client.sh" stop`（传空保 Xvfb），之后每段
  `stop → 改文件 → start`，每次 `start` 换一个 `VB_RUN_LOG` 名字（`start` 会清空它）。
- 配置在 `$VB_RUN_DIR/config/` 下，runner 上直接 `cat`/`sed` 读写，不走 HTTP。
- 场景读数写 `$VB_OUT_DIR/scene.txt`（`key=value`），判据按 kv 名读；各段客户端日志留在
  `$VB_OUT_DIR/client-<阶段>.log`。
- `prep.sh` 是场景级准备（删 `gradle.properties` 的本机 `java.home`、覆盖层场景写
  `fml.toml`/`options.txt`）。workflow 对两个 checkout 各跑一遍，留着是为了本地复跑等价。
- `overlay-wire-spec.sh` 是覆盖层场景「窗口尺寸 × 界面档位」的唯一出处，不是场景脚本。

## 场景一览

| scene | 场景脚本 | 判据脚本 | 验什么 |
|---|---|---|---|
| `yumoai/chat-panel` | `chat-panel.sh` | `chat-panel-gate.sh` | 对话面板结构（V 键开面板、布局/锚点） |
| `yumoai/chat-panel-e2e` | `chat-panel-e2e.sh` | `chat-panel-e2e-gate.sh` | 对话面板 + 真 LLM 引擎端到端（建世界、起引擎、发消息、看回复） |
| `yumoai/hardware` | `hardware.sh` | `hardware-gate.sh` | 硬件判定配置拆分 `yumoai-hardware.toml` 的 H2–H7 真机验收（多次重启、直接读写 config，不碰引擎） |
| `yumoai/engine-path` | `engine-path.sh` | `engine-path-gate.sh` | `[engine] dir` / `modelFile` 可配置：相对路径（目录联接）、绝对路径 + 纯文件名各起一次真引擎并拿到非空回复；缺引擎 / 缺模型各拍「面板开 + 面板关」两张，HUD 提示行要真有尺寸（一个场景四段、三次重启，需 1536×864 窗口） |
| `yumoai/overlay-<宽>x<高>-<档>` | `overlay-wire.sh` | `overlay-wire-gate.sh` | 覆盖层尺寸预算接线（按 `overlay-wire-spec.sh` 的档位组合） |

### 已固化的覆盖层档位（`overlay-wire-spec.sh` 映射）

- `overlay-1024x768-2`（GUI 视口 512×384）
- `overlay-1536x864-1`（GUI 视口 1536×864）
- `overlay-1536x864-3`（GUI 视口 512×288，预算收成 compact）
- `overlay-854x480-2`（GUI 视口 427×240）

## hardware 场景要点

验「首次按本机硬件探测的结论」从主配置拆到独立 `yumoai-hardware.toml` 后行为正确。
全程**不 `/yumoai on`、不起引擎、不下载模型**，只读写 config 下的两个 toml。
六条（H2–H7）用多次客户端重启来验，细节见判据脚本头部注释。两个坑已经踩过、写进脚本：

- **别用矩形中心点按钮。** `injectClick` 先 `hitTest` 再判可交互，中心常落在不可交互的父容器上
  （`#ya-autostart` 的中心命中外层 `.ya-row` 的 `DIV`）。脚本改成拿布局 dump 的 `gui=` 坐标后，
  按 `点击探测 … 可交互=true` 日志竖向自适应扫描（dy=0/3/6/10/14），命中即停。
  开 dump 靠 `run/yumoai-debug-layout.on`（空文件即可）。
- **只 chmod 文件挡不住 NeoForge 写盘。** `writeConfig` 走 `REPLACE_ATOMIC`（写临时文件再 rename），
  只要目录可写就能替换；要造不可写场景得文件 `444` + 目录 `555`。同理，手写 TOML 就算六键齐全也会
  被判 `is not correct`（注释不一致也算），只能用客户端自己生成的那份改值。

拿不到按钮或点不动时记 SOFT 并在判据里写明原因，不当 PASS。
## engine-path 场景要点

验 `[engine] dir` / `modelFile` 可配置（Item 73）：引擎与模型只下载一次，摆在 `run/ai-home`，
再造 `run/ai-link` 目录联接供相对路径那段用，第三段再造 `run/nomodel`（只拷 `bin/`、`models/` 留空）。
四段（E1a 相对路径 / E1b 绝对路径 + 纯文件名 / E2 缺引擎 / E3 缺模型）挤在一个场景里，
主要是为了只下载一次引擎与模型。

- **`YUMOAI_AI_HOME` 优先级高于配置**，场景开头必须 `unset`，否则改 `[engine] dir` 看不出效果。
- 段间重启与 `hardware.sh` 同法：`VB_XVFB_PID= client.sh stop` 保 Xvfb，每段 `begin_phase` 换一个
  日志名（`client.sh start` 会清空 `VB_RUN_LOG`）。**停之前把当段日志快照一份**，否则收尾杀进程的
  行会混进「无崩溃 / 无启动失败」判据。
- **缺件提示只在 HUD 上，且 HUD 在面板开着时看不见。** 提示走 `YumoAiUi.hudHint()` →
  `YumoAiRuntime.missingText()`（`未找到引擎` / `未找到模型`），面板状态行 `#ya-status` 只放聊天流程
  的提示。所以 E2/E3 各拍两张：面板开着的一张证明客户端还能开面板，Esc 关掉面板后的一张才是
  HUD（`.ya-hud-panel` + `#ya-hud-hint`）。HUD 页面路径是 `yumoai/ai/chat-hud.html`，别写成 `hud.html`。
- **HUD 提示行在 micro 形态下按设计不画**（`chat.css` 里 `body.form-persistent-micro #ya-hud-hint`，
  `display:none`），所以本场景必须用非 micro 窗口跑：dispatch 时给
  `-f window_width=1536 -f window_height=864 -f gui_scale=2`（GUI 视口 768×432，HUD 落 `persistent-full`）。
  用默认 854×480 跑，`#ya-hud-hint` 是 0×0，判据必红。
- 探针 `uirects` 一次会 dump 多个页面，头部 `uirects window=` 只在该次 dump 开头打一条；
  同一段里探两次（面板开 / 面板关）时，场景按头部条数增量等新块，判据读 scene.txt 里的 kv 而不是
  「最后一块」，否则关面板那次会把面板开着的断言顶掉。
- E2/E3 的中文原因有两行：`doStart` 那行带完整原因和「当前解析到 <目录>」，回调用那行只有短原因，
  目录名只在前面那行。探针只打矩形不打文字：日志判「原因行 + 目录名 + 没起进程」，
  上屏文字对不对靠人眼看 HUD 那张图。
- 缺引擎 = `HOME_DIR`（目录不存在，文案「没找到本地模型引擎」）；缺模型 = `MODEL_FILE`
  （目录在、`models/` 里没有 `.gguf`，文案「没找到模型文件…models 目录里一个 .gguf 都没有」）。
  两段的文案必须各归各位，串了就说明路径预检的分支错了。
- 配置改法同 `hardware`：先让客户端自己生成 `config/yumoai-client.toml`，再按行精确改值。
