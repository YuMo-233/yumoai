# 云端真 LLM 引擎对话拍图（2026-12-08）

## 一句话

云端拍图场景里**真的起了 llama-server**（llama.cpp b12972 + Qwen2.5-0.5B-Instruct q4_k_m，CPU 推理），
在对话面板里发了 3 句话、拿到 3 条非空回复、把面板连回复一起拍下来，判据实得
**`verdict=0`（41 条 PASS / 0 条 FAIL）**；比纯拍图多花 **约 14 秒**，比纯拍图总耗时区间没多出去。

- 终版 run：<https://github.com/YuMo-233/yumoai/actions/runs/48012974179>（`conclusion=success`）
- 产物 artifact：`visual-yumoai-50`（60,511,176 字节）
- 拍到回复的那张图：artifact 里 `yumoai/chat-panel-e2e/shots/chat-panel-e2e.png`（112,384 字节，854x480）

复跑：

```sh
gh workflow run visual.yml -R YuMo-233/yumoai --ref <分支> \
  -f scene=yumoai/chat-panel-e2e \
  -f gate_script=ci/visual/scenario/yumoai/chat-panel-e2e-gate.sh
```

## 交付物

| 文件 | 作用 |
| --- | --- |
| `ci/visual/scenario/yumoai/chat-panel-e2e.sh` | 新场景：摆引擎与模型 → 进世界 → `/yumoai on` 起引擎 → V 开面板 → 发 3 句 → 等 3 条非空回复 → 探针 + 拍图 |
| `ci/visual/scenario/yumoai/chat-panel-e2e-gate.sh` | 配套门禁：引擎侧 6 条 + 回复侧 5 条 + 结构侧 30 条硬判据，末尾 `verdict=` |
| `src/main/java/com/yumo233/yumoai/core/YumoAiClient.java` | `wrap().onDone` 里加一条 `[yumoai-ai] 本轮回复 N 字（截断=…）` 日志，作为「非空回复」的唯一锚点 |
| `ci/visual/scenario/yumoai/chat-panel.sh` | **未改**，默认场景语义仍是「没引擎面板也能开」 |

工具层（mc-ai-scaffold 的 `.github/visual/*`、`visual-shot.yml`）一行没动；`GATES.md` 按工单要求一行没动。

## 引擎怎么接（选了 LOCAL 分支）

模组把「本机引擎」固定解析成 `<gameDir>/yumoai-ai/bin/llama-server.exe`，模型取
`<gameDir>/yumoai-ai/models/` 里按名字排序第一个 `.gguf`。场景做的事：

1. 从 llama.cpp release 下 `llama-b12972-bin-ubuntu-x64.tar.gz`（23,771,043 字节，解压后是扁平的）；
2. 整包摊进 `<runDir>/yumoai-ai/bin/`，把 `llama-server` 改名成客户端硬编码的 `llama-server.exe`
   （ELF 靠 magic 跑，跟扩展名无关），原文件留作 `llama-server.real`，外面套一个设好
   `LD_LIBRARY_PATH=$DIR` 的壳脚本；
3. 从 HuggingFace 下 `qwen2.5-0.5b-instruct-q4_k_m.gguf`（491,400,032 字节）到 `models/`；
4. 场景里 `/yumoai on`，让**模组自己**起进程、自己 waitHealthy、自己 selfCheck。

**为什么不走 `share.manualNodes`（MANUAL）**：MANUAL 要求模型标识（文件名｜字节数｜短哈希）跟客户端现算的
完全一致，模型还得在客户端启动前摆好并被配置认到，绕的环节多；LOCAL 链路更短，而且验的正是产品在 Linux 上
真能拉起引擎这条主路径。云端 runner 没 CUDA，`HardwarePreset` 把 `autoStart` 判成 false，所以场景必须显式 `/yumoai on`。

## 门禁原文（run 48012974179，逐条照抄）

```
== 真引擎对话面板门禁（读日志断言，不写死文案、不读像素）==
---- 断言 1：真 LLM 引擎在云端起过（LOCAL 分支，走模组自己的 waitHealthy + selfCheck）----
PASS  引擎就绪日志｜实得=[07:44:29] ... [yumoai-ai] 引擎就绪，端口 11434｜期望=至少一条 [yumoai-ai] 引擎就绪，端口 N
PASS  启动命令行带模型与密钥｜实得=[07:44:27] ... [yumoai-ai] 启动引擎：/home/runner/work/yumoai/yumoai/run/yumoai-ai/bin/llama-server.exe -m /home/runner/work/yumoai/yumoai/run/yumoai-ai/models/qwen2.5-0.5b-instruct-q4_k_m.gguf --host 127.0.0.1 --port 11434 --api-key 99a6**** --parallel 1 -c 8192 -ngl 99 -t 2 -a qwen2.5-0.5b-instruct-q4_k_m --no-webui -fa on --no-context-shift -rea off｜期望=含 -m 模型与 --api-key
PASS  引擎端口可解析｜实得=11434｜期望=> 1024
PASS  无启动失败日志｜实得=（无）｜期望=没有 [yumoai-ai] 启动引擎失败
PASS  无服务端错误日志｜实得=（无）｜期望=没有 [yumoai-ai] 服务端返回错误
PASS  引擎与模型摆位｜实得=/home/runner/work/yumoai/yumoai/run/yumoai-ai/bin/llama-server.exe（模型 491400032 字节）｜期望=摆好 llama-server + >100MB gguf

---- 断言 2：3 轮对话各拿到一条非空回复（不写死文案）----
PASS  回复完成日志条数｜实得=3｜期望=>= 3
PASS  每条回复非空（字长>0）｜实得=全部 3 条都 >0 字｜期望=每条 > 0
PASS  第 1 轮回复字数｜实得=31 字｜期望=> 0
PASS  第 2 轮回复字数｜实得=1 字｜期望=> 0
PASS  第 3 轮回复字数｜实得=72 字｜期望=> 0

---- 断言 3：面板没崩、布局没超视口（同 chat-panel-gate.sh 的结构判据）----
PASS  探针块存在｜实得=[07:44:38] ... [yumoai-ai] uirects window=854x480 guiScale=2 gui=427x240｜期望=至少一条 uirects window=
PASS  三轮对话后面板仍开着｜实得={"ok":true,"result":{"name":"com.yumo233.yumoai.ui.YumoAiUi$ChatScreen",...}}｜期望=含 ChatScreen
INFO  探针头｜实得=window=854x480 guiScale=2 gui=427x240
PASS  选择器 .ya-panel｜实得=present｜期望=state=present
PASS  选择器 #ya-log｜实得=present｜期望=state=present
PASS  选择器 #ya-status｜实得=present｜期望=state=present
PASS  选择器 .ya-input-row｜实得=present｜期望=state=present
PASS  选择器 #ya-input｜实得=present｜期望=state=present
PASS  选择器 #ya-send｜实得=present｜期望=state=present
PASS  选择器 #ya-close｜实得=present｜期望=state=present
PASS  尺寸 .ya-panel（w）｜实得=360；PASS 尺寸 .ya-panel（h）｜实得=224
PASS  尺寸 #ya-log（w/h）｜实得=356/155；PASS 尺寸 #ya-input（w/h）｜实得=315/17
PASS  尺寸 #ya-send（w/h）｜实得=25/19；PASS 尺寸 #ya-close（w/h）｜实得=25/19
PASS  insideViewport/insidePanel｜实得=#ya-log、#ya-input、#ya-send、#ya-close 全 true
PASS  面板在 GUI 画面内｜实得=x=34 y=8 right=394 bottom=232 ∈ [0,0]-[427,240]｜期望=整条 rect 不出界
PASS  send/close 不重叠｜实得=x 区间 [361,386] vs [363,388]｜期望=并集不交叠

SOFT  截图非黑比例 nonblack_ratio｜实得=0.9920｜（只记录，不判红）
SOFT  面板占屏比例｜实得=78.7%（360x224 / 427x240）｜（只记录，不判红）

verdict=0
```

判据只断言「有非空回复 + 面板没崩 + 布局没超视口」，**没有一条写死模型文案**。

## 截图里能看到什么

拍到的帧（854x480）里，面板 3 问 3 答。第 2 问 `1+1=? Answer with the digit only.` → 回复 `2`；
第 3 问 `In one short English sentence, what can you do?` → 回复
`I can answer questions, provide information, and engage in conversation.`（在气泡里换行显示）。
引擎侧同时留了 token 统计：`prompt eval time = 393.90 ms / 20 tokens`、`eval time = 51.95 ms / 2 tokens`
（就是那个 `2`）等 4 次请求，证明是真推理出来的字，不是回放。

**云端客户端没装中文字体**：第 1 问是中文，界面把中文渲染成方块（截图上是一排 □），
所以第 2、3 问改成英文提问——回复正文才能在截图里读出来。这不是产品 bug，是云端镜像缺字体，
要拍中文画面得自己往镜像里塞字体，本轮没做。

## 多花多少秒

同一台 runner 类型，按「拍图段」算（`分段耗时` 里的「拍图」= 跑场景脚本那一步）：

| 轮次 | 场景 | 拍图段 | 一轮总耗时 |
| --- | --- | --- | --- |
| 47930687215 | 纯拍图（2026-12-07，冷缓存） | 17.0 s | 234 s |
| 48006028737 / 48006035428 / 48006044757 | 纯拍图（同日 main，热缓存） | 21 / 19 / 20 s | 119 / 147 / 133 s |
| **48012974179** | **真引擎对话** | **34.7 s** | **119.8 s** |

结论：**场景段多花约 14 秒**（34.7 vs 20）；**整轮总耗时落在纯拍图的区间内**（119.8 s 对 119–147 s）。
整轮没变多，是因为构建与 Gradle 缓存的波动本来就有 ±20 s，比引擎这点开销还大。

14 秒花在哪（场景脚本自己的 `phase-timing.tsv`，毫秒为中位，取 run 48012974179）：

| 环节 | 耗时 |
| --- | --- |
| 引擎 tar 下载（23.7 MB） | 0.25 s |
| 解压 + 摆位 + 改名 + 壳脚本 | 0.61 s |
| 模型下载（491 MB） | 1.01 s |
| 进世界（两场景共有，不计入增量） | 17.9 s |
| `/yumoai on` → 引擎就绪（含 waitHealthy + selfCheck） | 3.09 s |
| 第 1 轮问答 | 4.40 s |
| 第 2 轮问答 | 1.23 s |
| 第 3 轮问答 | 2.32 s |
| 发送/轮询/uirects 探针等零碎 | ≈ 0.5 s |
| **合计增量** | **≈ 13.4 s** |

引擎加载与推理都是 CPU（`-ngl 99` 但 runner 无 CUDA，实际回落到 CPU）：模型加载 ~1.3 s，
生成速度 11–19 token/s，prompt 处理 50–67 token/s。首轮最慢（4.4 s，冷 KV + 长提示），后面 1–2 s。

## 「非空回复」这条判据稳不稳（连跑 3 轮）

| run | 第 1 轮 | 第 2 轮 | 第 3 轮 | verdict |
| --- | --- | --- | --- | --- |
| 48008010800 | 21 字 | 1 字 | 19 字 | 0 |
| 48009816076 | 23 字 | 1 字 | 17 字 | 0 |
| 48012974179 | 31 字 | 1 字 | 72 字 | 0 |

**3 轮 9 条回复全部非空，0 条翻车**。观察：

- 第 2 轮（`1+1=?` 只准回数字）三轮都是**正好 1 个字**（`2`），字长最短但稳定 >0；
- 第 1 轮（中文自我介绍）21–31 字，第 3 轮（英文一句话）17–72 字，波动大但不会空；
- 真正的风险不是「空回复」，而是**0.5B 可能不守格式**（比如第 2 轮回一长串），所以判据只看字长 >0、
  不看内容，这条设计是对的；换成断言「回的是数字」会红。

## 踩过的坑

- **门禁脚本里 `grep -aqF '-m '` / `--api-key`**：模式以 `-` 开头被 grep 当选项，实得
  `grep: invalid max count` / `unrecognized option`，导致「命令行带模型与密钥」误判 FAIL →
  必须写 `grep -aqF -e '-m '`。
- **`"全部 $(REPLY_COUNT) 条"`**：`$(...)` 是命令替换，实得 `line 152: REPLY_COUNT: command not found`、
  打印成「全部  条」→ 用 `$REPLY_COUNT`。
- **artifact 下载**：`gh run download` 与单连接 curl 在本机都是 10 KB/s 级（60 MB 要 100 分钟）；
  改用「先用 token 请求 api 拿 302 签名 URL → 8 线程 Range 并发拉」2.5 分钟下完。
  注意签名 URL **不能再带 Authorization**，带了 Azure 直接 401 `Server failed to authenticate the request`。
- 云端 `conclusion=success` 不等于门禁绿：本轮终版 run 的判据脚本 step 是 success，但仍以
  日志里 `verdict=0` 为准（第 1 轮 run 47998088501 就是 step 全绿、`verdict=1`）。
