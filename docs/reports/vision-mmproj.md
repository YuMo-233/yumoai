# 拍照看图上真机：本地 GGUF 配 mmproj

> 日期：2026-12-06　分支：`YuMo-233/vision-mmproj`　版本：1.1.1
> 环境：Windows 11 / RTX 4050 Laptop 6 GB / llama.cpp `1.1.0-dev (build 12972, commit 8c9895f1b)`

## 1. 结论先说

本机原来的 `models/Qwen3.5-4B-Q4_K_M.gguf` 是**纯文本量化**，里面没有视觉 tensor，
所以 `llama-server` 的 `/props` 里 `modalities.vision=false`，`sendPhoto` 永远回
「当前模型看不了图（没有视觉投影文件）」。这不是模型不会看图，是部署少了一个文件。

补上**主权重同仓库**的 `mmproj-F16.gguf` 后，引擎启动命令带 `--mmproj`，
`modalities.vision` 变 `true`，游戏内拍照 → 问「图里有什么」→ 模型能按画面回答。
mmproj 清空后回到原来的提示，客户端不崩。

## 2. 文件从哪来

### 2.1 先确认本机主权重的来源

`D:/app/yumoai/models/` 下没有来源说明文件，按主权重特征反查：

| 项 | 值 |
|---|---|
| 文件 | `Qwen3.5-4B-Q4_K_M.gguf` |
| 大小 | 2,740,937,888 B |
| 本地 sha256 | `00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4` |
| 匹配仓库 | `unsloth/Qwen3.5-4B-GGUF`（HF LFS oid 完全一致） |

### 2.2 同仓库逐个看 mmproj

用 HF API（`https://huggingface.co/api/models/unsloth/Qwen3.5-4B-GGUF/tree/main`）查，
该仓库有：

| 文件 | 大小（B） | sha256 | 合用？ |
|---|---|---|---|
| `mmproj-F16.gguf` | 672,423,616 | `cd88edcf8d031894960bb0c9c5b9b7e1fea6ebee02b9f7ce925a00d12891f864` | ✅ 选它 |
| `mmproj-BF16.gguf` | 675,569,344 | `302b92d565080b9cc0281186979ae75a7429ec23d14f6f7607a035539b21f3a6` | 也能用，精度/体积和 F16 基本一样，没必要 |
| `mmproj-F32.gguf` | 1,334,075,072 | — | 体积翻倍，6 GB 卡不划算 |

其他仓库也翻过，作为对照：

- `ggml-org/Qwen3.5-4B-GGUF`：`mmproj-Qwen3.5-4B-Q8_0.gguf`（366,894,560 B）与
  `mmproj-Qwen3.5-4B-BF16.gguf`（675,569,120 B）。Q8_0 更小，旧实验（`docs/reports/tool-calling.md` §5）
  用它验过能看图；但它的 Q4_K_M 是 3,032,091,584 B，和本机主权重不是同一个量化文件，所以只作备选。
- `lmstudio-community/Qwen3.5-4B-GGUF`：`mmproj-Qwen3.5-4B-BF16.gguf`（675,568,768 B）；
  它的 Q4_K_M 是 2,707,513,696 B，同样与主权重对不上。
- `Qwen/Qwen3.5-4B-GGUF`：API 返回 `Invalid username or password`（仓库不存在或私有），跳过。

结论：**mmproj 和主权重同基座、同仓库、同量化者**才最稳，选 `unsloth/Qwen3.5-4B-GGUF` 的
`mmproj-F16.gguf`。Ollama 不支持外挂 mmproj，这条路线只能走 `llama-server`。

## 3. 下载与校验

直连 `huggingface.co` 只有约 450 KB/s，改走 `hf-mirror.com`（实测 3.3 MB/s）：

```bash
curl -L -C - -o models/mmproj-F16.gguf.part \
  https://hf-mirror.com/unsloth/Qwen3.5-4B-GGUF/resolve/main/mmproj-F16.gguf
mv models/mmproj-F16.gguf.part models/mmproj-F16.gguf
```

校验结果：

```text
672423616  models/mmproj-F16.gguf
cd88edcf8d031894960bb0c9c5b9b7e1fea6ebee02b9f7ce925a00d12891f864  models/mmproj-F16.gguf
```

大小与 sha256 都与 HF 仓库 LFS 元数据一致（不是 LFS 指针页）。

## 4. 配置与代码改动

### 4.1 配置

`run/config/yumoai-client.toml`（引擎家目录指向主 checkout，模型和 bin 都在那里）：

```toml
[engine]
port = 11434
autoStart = true
modelFile = "Qwen3.5-4B-Q4_K_M.gguf"
dir = ".."                     # run/ 的上一级 = D:/app/yumoai
mmproj = "mmproj-F16.gguf"     # 纯文件名会在 <engine.dir>/models/ 里找
idleMinutes = 0
```

`EnginePaths.resolveMmproj` 的规则：绝对路径原样、带分隔符相对引擎目录、纯文件名先找
`models/`（大小写不敏感）再找引擎目录。这里写纯文件名即可。

### 4.2 运行时

`YumoAiRuntime` 原有的 `--mmproj` 逻辑保留，并补一个引擎自己要求的参数：

```java
// 配了视觉投影才带 --mmproj；没配就还是纯文本模型，请求里也不会有图。
Path mmproj = mmprojPath();
if (mmproj != null) {
    cmd.add("--mmproj");
    cmd.add(mmproj.toAbsolutePath().toString());
    cmd.add("--image-min-tokens");
    cmd.add(Integer.toString(IMAGE_MIN_TOKENS));   // 1024
}
```

`--image-min-tokens 1024` 来自引擎加载 Qwen-VL 时的原始警告：

```text
Qwen-VL models require at minimum 1024 image tokens to function correctly on grounding tasks
if you encounter problems with accuracy, try adding --image-min-tokens 1024
```

上限仍用模型默认（约 4096）；截图长边已经限到 1024px，单图实际约 1k tokens，8192 上下文放得下一张。
引擎启动指纹 `launchStamp()` 本来就是「主权重绝对路径 + `|` + mmproj 绝对路径」，
换 mmproj 文件会触发重启，不需要额外改。

### 4.3 版本

动了 jar 内代码（`YumoAiRuntime`、`YumoAiConfig` 注释），版本 `1.1.0 → 1.1.1`，
`publishToMavenLocal` 已重发。

## 5. 四条真机验证

### 5.1 引擎命令行带 `--mmproj`

客户端用 `bin/mcadb.cmd launch --project D:/app/yumoai --port 25630` 起（`mcgate visual` 槽持锁），
配 `mmproj = "mmproj-F16.gguf"` 后引擎启动日志原文（`run/logs/latest.log`）：

```text
[yumoai-ai] 启动引擎：D:\app\yumoai\bin\llama-server.exe -m D:\app\yumoai\models\Qwen3.5-4B-Q4_K_M.gguf --host 127.0.0.1 --port 11434 --api-key 68d3**** --parallel 1 -c 8192 -ngl 99 -t 10 -a Qwen3.5-4B-Q4_K_M --mmproj D:\app\yumoai\models\mmproj-F16.gguf --image-min-tokens 1024 --no-webui -fa on --no-context-shift -rea off（工作目录 D:\app\yumoai\bin）
```

清空 mmproj 后同一条日志里 `--mmproj` 与 `--image-min-tokens` 都消失，只剩纯文本参数。

### 5.2 `/props` 的 `modalities.vision`

```text
$ curl -s http://127.0.0.1:11434/props -H "Authorization: Bearer <key>"
{"modalities": {"vision": true, "video": true, "audio": false},
 "model_path": "D:\\app\\yumoai\\models\\Qwen3.5-4B-Q4_K_M.gguf"}
```

原始片段另存 `docs/debug_shots/props-with-mmproj.json`；清空 mmproj 后同一接口返回
`{"vision": false, "video": false, "audio": false}`（`props-no-mmproj.json`）。

### 5.3 游戏内拍照问答

测试场景：白混凝土地板上四色混凝土墙（前方红墙、后方蓝墙、左黄右绿），正午、晴天，玩家站在中间。
截图 `docs/debug_shots/vision-arena-final2.png`（854×480，像素统计：红 40.8% / 黄 19.2% /
蓝 4.9% / 白 20.6%）。

用临时调试指令 `/yumoai photo 图里有什么？` 走的是真实 `sendPhoto` 链路（截图 → PNG →
Anthropic image block → 引擎），mod 自己保存的截图是 `docs/debug_shots/vision-photo-final.png`。
该调试指令只在验证时临时加过，**提交前已删除**，交付代码里没有它。
模型回答原文（`docs/debug_shots/vision-answer4.txt`）：

```text
这是一个 Minecraft（我的世界）游戏的截图。画面中显示了一个由不同颜色方块搭建的场景，
有红色、黄色和蓝色的方块。右上角有操作提示：“Move with W, A, S and D”以及“Jump with Space”。
左上角有一个对话框写着“AI 操作中 - 点击接管”。
```

红色/黄色/蓝色与画面一致（白地板未提，未编造画面里没有的物体）。同一场景连问三次，
前两次分别回答「绿色、红色、蓝色、黄色。」和「…画面中央有三个不同颜色的方块：蓝色、黄色和红色…」
（`vision-answer.txt`、`vision-answer2.txt`），颜色都对得上。

### 5.4 清空 mmproj 后

把 `run/config/yumoai-client.toml` 的 `[engine] mmproj` 改回空串，`/yumoai off` → `/yumoai on` 重启引擎：

- 启动命令无 `--mmproj`，`/props` 的 `modalities.vision=false`；
- 再点拍照，mod 截图正常落盘，随后日志：

```text
[yumoai-photo] saved .\vision-photo.png (205187 bytes)
[yumoai-photo] ERROR 当前模型看不了图（没有视觉投影文件），先在设置里配上再拍
```

- 请求结束后 `GET /api/health` 仍返回 `"world":true,"client":true`，客户端没崩、没卡死；
  之后把配置改回 `mmproj-F16.gguf` 再重启，`modalities.vision` 又回到 `true`。


## 6. 备选方案

没走备选：同仓库 mmproj 命中并验证通过。若以后换模型，按同样方法去新模型的主权重同仓库找
`mmproj-*.gguf`；仓库没提供就换一个带 mmproj 的仓库重下主权重，不要混用不同基座的 mmproj。

## 7. 已知边界

- Ollama 不支持外挂 mmproj，只能 `llama-server`。
- 视觉会多占约 0.7 GB 显存（4B Q4 + F16 mmproj 实测约 4.3 / 6 GB）。
- 8192 上下文下建议一次只发一张图；再多要调 `-c` 或 `--image-max-tokens`。
- 改 `[engine] mmproj` 后要点「立即启动」/重开引擎才生效，只改配置不会自己换文件。
