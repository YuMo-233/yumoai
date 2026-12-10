# 引擎与模型路径可配置：云端真机取证（Item #73 的 P4 后半）

> 仓库：`YuMo-233/yumoai` ／ 分支 `YuMo-233/engine-path-cloud` ／ PR #34
> 基线：`origin/main` `eeffe44`（工单里写的 `f007248` 已过期，`eeffe44` 是当时的 main）
> 场景：`ci/visual/scenario/yumoai/engine-path.sh` + `engine-path-gate.sh`（本轮新增）
> 采样：2026-12-10，GitHub Actions `ubuntu` runner，无本机 JVM

## 一句话

`[engine] dir` / `modelFile` 三条路径形态在云端真客户端里都跑通了：相对名 + 目录联接起得来、
绝对路径 + 纯文件名拼得对、指到不存在的目录时只给中文原因且客户端不崩。两轮 run 各自
`verdict=0`。

## 为什么必须上云

主人 2026-12-09 定「视觉取图一律走云端」，2026-12-10 加严「本机连 JVM 都不许起」。
所以 P4 剩下的真机两件事（真发一条消息拿非空回复、缺目录时给中文原因）全部挪到
`.github/workflows/visual.yml` 跑，本机只做静态检查和读日志。

## 怎么跑（原样）

```bash
# run A：默认窗口 854x480 / guiScale=2（工单要求的那条命令，一个字没改）
gh workflow run visual.yml -R YuMo-233/yumoai --ref YuMo-233/engine-path-cloud \
  -f scene=yumoai/engine-path \
  -f gate_script=ci/visual/scenario/yumoai/engine-path-gate.sh

# run B：同场景，只把窗口放大到 1536x864 / guiScale=2
gh workflow run visual.yml -R YuMo-233/yumoai --ref YuMo-233/engine-path-cloud \
  -f scene=yumoai/engine-path \
  -f gate_script=ci/visual/scenario/yumoai/engine-path-gate.sh \
  -f window_width=1536 -f window_height=864 -f gui_scale=2
```

- **`gate_script` 必须显式传**：默认值是 `chat-panel-gate.sh`，漏了就是拿错判据。
- 跑两次是因为 E2 的中文提示在小视口下被 CSS 收起来（见下文「E2 提示的落点」）。默认窗口那轮
  是主证据，大窗那轮补一张「提示行真的画出来了」的图。两轮 `headSha` 都是 `0220c53`。
- 一轮约 4–6 分钟：构建 ~2 分钟，引擎 23.7 MB + 模型 491 MB 下载 ~4 秒（runner 网很快），
  三段各约 35 秒。

## 结果

| 项 | run A（854x480） | run B（1536x864） |
|---|---|---|
| run | [48455508824](https://github.com/YuMo-233/yumoai/actions/runs/48455508824) | [48455560514](https://github.com/YuMo-233/yumoai/actions/runs/48455560514) |
| 判据 | `verdict=0` | `verdict=0` |
| E1a 启动行 | `.../run/ai-link/bin/llama-server.exe -m .../run/ai-link/models/qwen2.5-0.5b-instruct-q4_k_m.gguf` | 同（`ai-link`） |
| E1a 就绪 / 回复 | 端口 11434 / **19 字** | 端口 11434 / **31 字** |
| E1b 启动行 | `.../run/ai-home/bin/llama-server.exe -m .../run/ai-home/models/qwen2.5-0.5b-instruct-q4_k_m.gguf` | 同（`ai-home`） |
| E1b 就绪 / 回复 | 端口 11434 / **46 字** | 端口 11434 / **20 字** |
| E2 启动行计数 | 0 | 0 |
| E2 客户端 | health `"client":true`、`/api/state` 200、ChatScreen、拍图前后都活着、无崩溃标记 | 同 |
| 面板矩形 | 200x128，`insideViewport=true` | 大窗，`insideViewport=true` |

`verdict=0` 原文两轮都有；gate 里除 verdict 外全是 `PASS`，没有一条 `FAIL`。
回复字数四组（19 / 46 / 31 / 20）都是模型对
`In one short English sentence, what can you do?` 的真实回答，非空即证「引擎是从非默认目录起来的
并且真能说话」——日志里的启动行和这行回复同属一次会话。

## scene.txt 关键 kv（run A）

```
env.no_yumoai_ai_home=yes
engine_pkg_bytes=23771043
model_bytes=491400032
link_path=/home/runner/work/yumoai/yumoai/run/ai-link
link_target=ai-home
link_engine_exe_resolves=yes
config.generated_dir=yumoai-ai          # 客户端自己生成的默认值
config.engine_dir=ai-link               # 段 1 改的相对路径（+ modelFile 留空）
config.engine_dir=/home/runner/work/yumoai/yumoai/run/ai-home   # 段 2 绝对路径
config.engine_modelFile=qwen2.5-0.5b-instruct-q4_k_m.gguf       # 段 2 纯文件名
config.engine_dir=no-such-dir-xyz       # 段 3
e1a.reply_chars=19   e1b.reply_chars=46
e2.engine_start_count=0   e2.state_code=200   e2.client_alive=yes
e2.client_alive_after_shot=yes
scene=ok
```

E1a 启动行全文（端口、api-key 打码、工作目录都在一行里）：

```
[yumoai-ai] 启动引擎：/home/runner/work/yumoai/yumoai/run/ai-link/bin/llama-server.exe
  -m /home/runner/work/yumoai/yumoai/run/ai-link/models/qwen2.5-0.5b-instruct-q4_k_m.gguf
  --host 127.0.0.1 --port 11434 --api-key be02**** --parallel 1 -c 8192 -ngl 99 -t 2
  -a qwen2.5-0.5b-instruct-q4_k_m --no-webui -fa on --no-context-shift -rea off
  （工作目录 /home/runner/work/yumoai/yumoai/run/ai-link/bin，共享 关）
```

工作目录也落在 `ai-link/bin` 上，说明联接不是只骗过了路径拼接，是真按联接目录起的进程。

## 图在哪、各证明什么

远端路径都在 `ci-visual-out/yumoai/engine-path/shots/`，已拉到本机：

| 本机路径 | 证明什么 |
|---|---|
| `C:\Users\Administrator\Desktop\item73-engine-path-shots\A-854x480\engine-path-link.png` | E1a：`dir="ai-link"` 起的引擎真回了一句话，面板里看得到正文 |
| `C:\Users\Administrator\Desktop\item73-engine-path-shots\A-854x480\engine-path-abs.png` | E1b：`dir` 写绝对路径 + `modelFile` 写纯文件名的同一效果 |
| `C:\Users\Administrator\Desktop\item73-engine-path-shots\A-854x480\engine-path-missing.png` | E2：缺目录时面板照常开、客户端活着，「未找到引擎」落在面板状态行 |
| `C:\Users\Administrator\Desktop\item73-engine-path-shots\B-1536x864\engine-path-missing.png` | E2 补充：大窗下 HUD 提示行 `#ya-hud-hint` 真的画出来（306x15），「未找到引擎」在 HUD 上可见 |
| `C:\Users\Administrator\Desktop\item73-engine-path-shots\B-1536x864\engine-path-link.png` | E1a 大窗对照（同结论，画面更清楚） |
| `C:\Users\Administrator\Desktop\item73-engine-path-shots\B-1536x864\engine-path-abs.png` | E1b 大窗对照 |

像素只作软判据：非黑比例 0.9893–0.9969，都进 `png-stats.txt` 记一笔，不参与 verdict。

## E2 的中文提示落在哪（跑之前没人写下来的事实）

缺引擎的两行日志：`doStart` 那句带完整原因 + 「当前解析到 …/no-such-dir-xyz」，回调用那句只有短原因，
**配置里的目录名只在前一句**，判据要按前一句 grep。

上屏位置取决于窗口大小，这是 CSS 写死的，不是 bug：

- 默认 854x480 / guiScale=2 → GUI 视口 427x240：HUD 落 `form-persistent-micro`，
  `body.form-persistent-micro #ya-hud-hint { display: none }`（`chat.css`），
  探针实测 `#ya-hud-hint x=0 y=0 w=0 h=0`；文字落在面板状态行 `#ya-status`（427x19，`insidePanel=true`）。
- 1536x864 / guiScale=2 → GUI 视口 768x432：提示行拿到真实矩形 `x=17 y=386 w=306 h=15`，
  HUD 上直接读得到「未找到引擎」。

所以判据里 E2 的硬条件只能是「没起引擎 + 中文原因日志 + health ok + 面板能开 + 拍图前后活着」，
文字是否上屏交给人眼复核（两轮截图都在上面表里）。

## 为什么不拆成两个场景

三段共用一份引擎与模型（23.7 MB + 491 MB），拆开就要下载两遍、多一轮客户端启动。实测三段之间
`stop → 改 config → start` 只要 19 秒，世界用 `/api/world` 按段新建（`visual-engine-path-a/-b/-c`），
没有出现存档或世界没恢复的问题，所以留在一条场景里。每段的日志在 start 之前就快照一份
（`client-<段>-snapshot.log`），避免收尾杀进程的行混进「无崩溃」判据。

## 踩过的坑

- **HUD 页面路径是 `yumoai/ai/chat-hud.html`**，不是 `hud.html`。按 `hud.html` grep 会一直拿到空，
  看起来像「HUD 不存在」，实际 HUD 一直在画。
- **手写 TOML 会被加载器判 `is not correct` 并覆盖**：只能先让客户端自己生成
  `config/yumoai-client.toml`，再按行精确改 `dir` / `modelFile`。
- **`YUMOAI_AI_HOME` 优先级高于配置**，场景开头必须 `unset`，否则改 `[engine] dir` 看不出效果
  （scene.txt 里 `env.no_yumoai_ai_home=yes` 就是这条的凭据）。
- **`client.sh start` 会清空 `VB_RUN_LOG`**：每段 start 必须换一个日志名，否则上一段证据被冲掉。
- `gh run watch` 管道接 `tail` 会把退出码吃掉，判绿只看 gate 自己打的 `verdict=`。
