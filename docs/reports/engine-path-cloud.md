# 引擎与模型路径可配置：云端真机取证（Item #73 的 P4 后半）

> 仓库：`YuMo-233/yumoai` ／ 分支 `YuMo-233/engine-path-cloud` ／ PR [#34](https://github.com/YuMo-233/yumoai/pull/34)
> 基线：`origin/main` `eeffe44`（工单里写的 `f007248` 已过期）
> 场景：`ci/visual/scenario/yumoai/engine-path.sh` + `engine-path-gate.sh`（本轮新增）
> 采样：2026-12-10，GitHub Actions `ubuntu` runner，无本机 JVM

## 一句话

`[engine] dir` / `modelFile` 的四种形态在云端真客户端里都跑通了：相对名 + 目录联接起得来、
绝对路径 + 纯文件名拼得对、缺引擎与缺模型各自给出对得上的中文原因且客户端不崩。
一个场景四段、三次重启、一条命令跑完，`verdict=0`（85 条 PASS / 0 条 FAIL）。

## 为什么必须上云

主人 2026-12-09 定「视觉取图一律走云端」，2026-12-10 加严「本机连 JVM 都不许起」。
所以 P4 剩下的真机两件事（真发一条消息拿非空回复、缺件时给中文原因）全部挪到
`.github/workflows/visual.yml` 跑，本机只做静态检查、读日志和本地干跑判据。

## 怎么跑（原样）

```bash
gh workflow run visual.yml -R YuMo-233/yumoai --ref YuMo-233/engine-path-cloud \
  -f scene=yumoai/engine-path \
  -f gate_script=ci/visual/scenario/yumoai/engine-path-gate.sh \
  -f window_width=1536 -f window_height=864 -f gui_scale=2
```

- **`gate_script` 必须显式传**：默认值是 `chat-panel-gate.sh`，漏了就是拿错判据。
- **窗口必须 1536×864 / guiScale=2**（GUI 视口 768×432）：HUD 提示行 `#ya-hud-hint` 在
  GUI 视口 427×240 下按设计 `display:none`（`chat.css` 的 `body.form-persistent-micro`），
  默认 854×480 跑的话这条判据永远是 0×0。walkthrough 见下文「缺件提示落在哪」。
- 一轮约 5 分 50 秒（`03:21:22Z → 03:27:12Z`）：构建 ~1 分半，引擎 23,771,043 B +
  模型 491,400,032 B 下载到 3.9 s，四段各约 45–50 秒。

## 结果

run：[48463712066](https://github.com/YuMo-233/yumoai/actions/runs/48463712066)（head `cc54eab`），
gate 原文 `verdict=0`，85 条 `PASS`、0 条 `FAIL`。

| 段 | 验什么 | 实得 |
|---|---|---|
| E1a | `dir="ai-link"`（相对名 + 目录联接）、`modelFile` 留空 | 启动行 `.../run/ai-link/bin/llama-server.exe -m .../run/ai-link/models/qwen2.5-0.5b-instruct-q4_k_m.gguf`；工作目录 `.../run/ai-link/bin`；`引擎就绪，端口 11434`；`本轮回复 16 字（截断=false）` |
| E1b | `dir=<run>/ai-home`（绝对路径）、`modelFile="qwen2.5-0.5b-instruct-q4_k_m.gguf"`（纯文件名） | 启动行 `.../run/ai-home/bin/llama-server.exe`；`-m .../run/ai-home/models/qwen2.5-0.5b-instruct-q4_k_m.gguf`；端口 11434；`本轮回复 20 字` |
| E2 | `dir="no-such-dir-xyz"`（目录不存在） | 启动引擎行 **0** 条；中文原因带 `no-such-dir-xyz`；health `"client":true`；`/api/state` 200；面板 `ChatScreen` 360×250 在视口内；拍图前后 alive=yes；无崩溃标记 |
| E3 | `dir="nomodel"`（`bin/` 在、`models/` 空） | 启动引擎行 **0** 条；中文原因带 `nomodel`；`nomodel_gguf_count=0`；health / state / 面板 / 存活 / 无崩溃同 E2 |

E1a 启动行全文（端口、api-key 打码、工作目录都在一行里）：

```
[yumoai-ai] 启动引擎：/home/runner/work/yumoai/yumoai/run/ai-link/bin/llama-server.exe
  -m /home/runner/work/yumoai/yumoai/run/ai-link/models/qwen2.5-0.5b-instruct-q4_k_m.gguf
  --host 127.0.0.1 --port 11434 --api-key 5a44**** --parallel 1 -c 8192 -ngl 99 -t 2
  -a qwen2.5-0.5b-instruct-q4_k_m --no-webui -fa on --no-context-shift -rea off
  （工作目录 /home/runner/work/yumoai/yumoai/run/ai-link/bin，共享 关）
```

工作目录也落在 `ai-link/bin` 上，说明联接不是只骗过了路径拼接，是真按联接目录起的进程。

E2 的中文原因原文：

```
[yumoai-ai] 启动引擎失败：没找到本地模型引擎，AI 功能已停用。请把引擎文件夹（里面有 bin/llama-server.exe
和它依赖的 dll）放到 /home/runner/work/yumoai/yumoai/run/yumoai-ai，或者在配置的 [engine] dir 里指到实际
目录；当前解析到 /home/runner/work/yumoai/yumoai/run/no-such-dir-xyz。整合包里要写相对路径。
```

E3 的中文原因原文（文案是「缺模型」不是「缺引擎」，判据两边互相排他）：

```
[yumoai-ai] 启动引擎失败：没找到模型文件，AI 功能已停用。models 目录里一个 .gguf 都没有。请把 .gguf 放到
/home/runner/work/yumoai/yumoai/run/nomodel/models，也可以在 [engine] modelFile 里写模型相对引擎目录的路径
（如 ../models/x.gguf）。整合包里要写相对路径。
```

## scene.txt 关键 kv

```
env.no_yumoai_ai_home=yes
engine_pkg_bytes=23771043
model_bytes=491400032
link_path=/home/runner/work/yumoai/yumoai/run/ai-link
link_target=ai-home
link_engine_exe_resolves=yes
config.generated_dir=yumoai-ai          # 客户端自己生成的默认值
config.engine_dir=ai-link               # 段 1：相对路径 + 联接，modelFile 留空
config.engine_dir=/home/runner/work/yumoai/yumoai/run/ai-home   # 段 2：绝对路径
config.engine_modelFile=qwen2.5-0.5b-instruct-q4_k_m.gguf       # 段 2：纯文件名
config.engine_dir=no-such-dir-xyz       # 段 3
config.engine_dir=nomodel               # 段 4
e1a.reply_chars=16   e1b.reply_chars=20
e2.engine_start_count=0   e3.engine_start_count=0
e3.nomodel_bin_exists=yes   e3.nomodel_gguf_count=0
e2.panel_closed=1   e3.panel_closed=1            # Esc 确实关掉了面板
e2.client_alive_after_shot=yes   e3.client_alive_after_shot=yes
e2.hud_hint_closed=… sel=#ya-hud-hint x=17 y=386 w=306 h=15 … insideViewport=true
e3.hud_hint_closed=… sel=#ya-hud-hint x=17 y=386 w=306 h=15 … insideViewport=true
scene=ok
```

## 图在哪、各证明什么

远端都在 `ci-visual-out/yumoai/engine-path/shots/`，已拉到本机
`C:\Users\Administrator\Desktop\item73-engine-path-shots\D-cc54eab-四段-1536x864\`。

| 本机文件 | 证明什么 |
|---|---|
| `engine-path-link.png` | E1a：`dir="ai-link"` 起的真引擎回了一句话（16 字），面板里看得到正文 |
| `engine-path-abs.png` | E1b：`dir` 写绝对路径 + `modelFile` 写纯文件名的同一效果（20 字） |
| `engine-path-missing.png` | E2：缺目录时面板照常打开、客户端活着 |
| `engine-path-missing-hud.png` | E2（Esc 关面板后 3 秒拍）：HUD 上那行「未找到引擎」——这是唯一能证明**文字上屏**的图 |
| `engine-path-nomodel.png` | E3：`models/` 空时面板照常打开、客户端活着 |
| `engine-path-nomodel-hud.png` | E3（同上拍法）：HUD 上的「未找到模型」 |

像素只作软判据，不参与 verdict：六张 `nonblack` 0.9966–0.9969（1536×864），都进 `png-stats.txt`
记一笔。图本身只当给人眼复核的凭据，脚本不读像素判红。

## 缺件提示落在哪（纠正上一版的说法）

上一版报告写过「大窗下 HUD 提示行真的画出来，`未找到引擎` 在 HUD 上可见」，依据是面板开着时
探针给到 `#ya-hud-hint 306×15` —— **这条推理是错的**：探针给的是布局矩形，不管元素是否被遮挡；
面板开着那张图里根本没法确认 HUD 那行字有没有露出来。现在按下面的事实写：

- HUD 是独立文档 `yumoai/ai/chat-hud.html`（不是 `hud.html`）。它的显示只看 `shouldShowHud()`，
  与 ChatScreen 开没开无关；但**面板盖在上面时能不能看见，只有截图能回答**。
- `#ya-hud-hint` 在面板开、面板关两种状态下布局矩形都是 `x=17 y=386 w=306 h=15`，
  **矩形相同 ≠ 都看得见**，所以场景改成「关面板后等 3 秒单独拍一张」。
- 判定「这行在画」用的是结构事实：面板关掉后 `.ya-hud-panel` 320×104 `insideViewport=true`，
  `#ya-hud-hint` 宽高都 >0；文字内容对不对交给人眼看那张 HUD 图。
- GUI 视口 427×240（默认 854×480 / guiScale=2）时 HUD 落 `form-persistent-micro`，
  `body.form-persistent-micro #ya-hud-hint { display: none }` 是设计，探针实测 0×0；
  这个尺寸下本场景判据必红，所以固定用 1536×864。

## 为什么四段挤在一个场景

四段共用一份引擎与模型（23.7 MB + 491 MB），拆开就要重复下载、多起一次客户端。
实测段间 `stop → 改 config → start` 到世界可用约 35–38 秒，四段总计 4 分 3 秒
（`e1a.begin 3933 → e3.done 243610` ms），没出现存档或世界没恢复的问题——每段都用
`/api/world` 新建世界（`visual-engine-path-a/-b/-c/-d`），不依赖上一段的世界。
每段在 stop 之前把日志快照一份（`client-<段>-snapshot.log`），避免收尾杀进程的行混进
「无崩溃 / 无启动失败」判据。

## 踩过的坑

- **HUD 页面路径是 `yumoai/ai/chat-hud.html`**。按 `hud.html` grep 会一直拿到空，
  看起来像「HUD 不存在」，实际 HUD 一直在画。
- **手写 TOML 会被加载器判 `is not correct` 并覆盖**：只能先让客户端自己生成
  `config/yumoai-client.toml`，再按行精确改 `dir` / `modelFile`。
- **`YUMOAI_AI_HOME` 优先级高于配置**，场景开头必须 `unset`，否则改 `[engine] dir` 看不出效果
  （scene.txt 里 `env.no_yumoai_ai_home=yes` 就是这条的凭据）。
- **`client.sh start` 会清空 `VB_RUN_LOG`**：每段 start 必须换一个日志名，否则上一段证据被冲掉。
- **一段里探两次 `uirects` 要按头部条数增量等**：头部 `uirects window=` 每次 dump 只有一条，
  按「等到出现某条 rect」会把上一块的旧 rect 当成新结果（面板关的那次顶掉面板开的断言）。
- **探针给的是布局矩形，不是可见性**（见上一节）。
- **判据红先怀疑脚本自己**：`4d3ae4d` 那轮内容断言全 PASS，只有两条
  「拍图后客户端还活着 实得=空」——不是产品崩了，是场景脚本漏写 `client_alive_after_shot` 这条 kv。
  修在 `cc54eab`。判据读 kv 时，kv 缺失和「值为空」长得一样，加 kv 的地方要和读的地方成对检查。
- `gh run watch` 管道接 `tail` 会把退出码吃掉，判绿只看 gate 自己打的 `verdict=`。

## 历史 run（已被上面这条取代）

- `48455508824` / `48455560514`（head `0220c53`）：三段版，两轮 `verdict=0`，
  E2 只有面板开着的一张图（即上面纠正掉的说法）。
- `48462352993`（head `4d3ae4d`）：四段首跑，内容全 PASS，判红于脚本漏 kv（见上）。
