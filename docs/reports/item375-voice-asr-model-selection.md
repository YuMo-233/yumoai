# Item 375：AI core 语音识别选型 + 主体文字模型选型调研（只出文档）

> 范围：只做调研与设计。未改任何 `src/`、`build.gradle`，未跑 gradle。
> 现役事实取自仓库：`docs/adr/0001-distributed-inference.md`、`docs/adr/0002-engine-distribution.md`、`docs/reports/tool-calling.md`、`docs/debug_md/yumoai_debug.md`、`docs/reports/node-sharing.md`、`src/.../core/EnginePaths.java`、`ModelIdentity.java`、`docs/reports/vision-mmproj.md`。

## 一句话结论

- **语音识别（ASR）**：推荐 **SenseVoiceSmall（int8 ONNX，客户端本地 CPU 推理，约 0.24 GB 内存、零显存占用）** 作为主力，中文准确率证据明显强于 Whisper 系；需要逐字流式时补一个 **流式 Paraformer / Zipformer（sherpa-onnx）**。
- **纠错**：采用「**规则层（本地 MC 词库 + 同音/近音替换 + 拼音模糊匹配）常驻零延迟**」+「**LLM 语义层只在低置信/命中未知专名时触发**」两段式，不做每次全量 LLM 重写。
- **主体文字模型**：**不建议换谷歌 Gemma 系**。社区 Q4_K_M 工具调用横评里现役 **Qwen3.5-4B 以 97.5% 排第一**，Gemma 3 4B QAT 仅 55%；更新的 Gemma 4 是 30B 级，本机 4GB 显存根本跑不动。先做的不是换模型，而是**把现役 `-rea off` 关掉的思考按需打开 + 规范工具 schema**。
- **分布式**：ASR 留在**客户端本地**（音频不出本机，省带宽省隐私）；LLM 纠错/推理沿用 ADR 0001 的借算力（Anthropic `/v1/messages`）。音频包本身只有约 3–4 KB/s，做「借用节点识别」在带宽上完全可行，作为 Stage 2 备选。

---

## 0. 现状基线与硬边界（先对齐事实）

| 项 | 事实 | 出处 |
|---|---|---|
| 推理引擎 | `llama-server.exe`（llama.cpp，CUDA，随整合包放 `yumoai-ai/bin/`） | ADR 0002 |
| 现役主体模型 | `Qwen3.5-4B-Q4_K_M.gguf`，**2,740,937,888 B ≈ 2.55 GiB**；另有 `mmproj-F16.gguf` 视觉投影 **≈0.64 GB** | `ModelIdentity` / `node-sharing.md` / `vision-mmproj` |
| 启动参数（共享节点形态） | `-c 8192 -ngl 99 -t 10 --parallel 2 -fa on --no-context-shift -rea off`，走 Anthropic `/v1/messages` | `node-sharing.md`、ADR 0001 |
| 模型放哪 | `<游戏目录>/yumoai-ai/models/*.gguf`；根目录由 `engine.dir` / 环境变量 `YUMOAI_AI_HOME` 解析，相对游戏目录 | `EnginePaths.java`、ADR 0002 |
| 模型一致性 | 节点上报 `文件名｜字节数｜短哈希`，不一致不许连 | ADR 0001、`ModelIdentity.java` |
| 工具调用 | Anthropic `tools` 原生支持，本机 Qwen3.5-4B 链式任务 3/3 成功 | `docs/reports/tool-calling.md` |
| 实测显存 | 8K 上下文 4B Q4_K_M 吃 **4.1–4.3 GB**；带 mmproj 实测约 **4.3 / 6 GB** | ADR 0001、`debug_md` |

**本机预算（任务口径）**：i5-13500HX / 15.7 GB RAM / RTX 4050 Laptop（任务写 4GB VRAM；llama-server `--list-devices` 实测 6140 MiB、空闲 5073 MiB，WMI 会溢出报 4GB）——游戏本身约 2.4 GB 内存 + 1–2 GB 显存。**下面所有「能不能跑」以 4GB 可用显存为红线**，6GB 实机只是多一口余量。

---

## A. 语音识别（ASR）选型（中文优先）

### A1. 候选池

| 候选 | 参数/体积 | 中文与方言 | 流式 | 延迟/算力 | 结论 |
|---|---|---|---|---|---|
| **SenseVoiceSmall**（阿里 FunAudioLLM/FunASR） | 非自回归端到端；FP32 `model.pt` **936,291,369 B（≈0.94 GB）**，int8 ONNX 导出约 **0.24 GB**（估算） | 中/粤/英/日/韩；官方称多语理解+情感+事件；非自回归结构 | 否（按段识别，配 VAD 切句） | 官方：**比 Whisper-Small 快 >5×，比 Whisper-Large 快 >15×**；CPU 可近实时 | **主力推荐** |
| **Paraformer / FunASR**（含 Paraformer-Large） | 0.2B，int8 ONNX 约 0.2–0.3 GB；sherpa-onnx 有流式/离线多款（含川渝方言版） | 中文强；官方 CER 与 SenseVoice-L 接近 | **是**（sherpa-onnx 流式 paraformer/zipformer） | CPU 实时，低延迟 | **流式备选** |
| **FireRedASR-AED / -LLM**（小红书，2025） | AED **1.1B**、LLM **8.3B**（还要挂 Qwen2-7B） | 公开中文榜 SOTA，含方言 KeSpeech | 否 | AED 1.1B 可上 GPU；LLM 8.3B 本机跑不动 | 质量上限参照；AED 可作「质量档」备选 |
| **Whisper 系**（whisper.cpp / faster-whisper / large-v3 / turbo） | tiny 39M / base 73M / small 242M / large 1.6B | **中文 CER 明显差**（见 A2） | 否（30 秒窗口） | CPU RTF 0.03–0.30（见 A3）；large 吃显存 | **不推荐主力**，最多当多语兜底 |

### A2. 中文准确率证据（官方公开基准，CER% 越低越好）

FireRedASR 官方 README 汇总表（同一测试集、同一口径）：

| 模型 | 参数 | AISHELL-1 | AISHELL-2 | WenetSpeech net | WenetSpeech meeting | 平均 |
|---|---|---|---|---|---|---|
| FireRedASR-LLM | 8.3B | 0.76 | 2.15 | 4.60 | 4.67 | **3.05** |
| FireRedASR-AED | 1.1B | 0.55 | 2.52 | 4.88 | 4.76 | **3.18** |
| Paraformer-Large | 0.2B | 1.68 | 2.85 | 6.74 | 6.97 | 4.56 |
| SenseVoice-L | 1.6B | 2.09 | 3.04 | 6.01 | 6.73 | 4.47 |
| Whisper-Large-v3 | 1.6B | 5.14 | 4.96 | 10.48 | 18.87 | **9.86** |

- 结论：**中文上 Whisper 系落后一个档次**（平均 CER 9.86 vs SenseVoice/Paraformer ~4.5，差 2 倍多），即使 SenseVoice-L 体积比 Whisper-Large-v3 还小一点也全面更强；归因：中文/方言训练数据与建模（非自回归 vs 30 秒窗口）。
- 方言（KeSpeech）：FireRedASR-LLM **3.56**、FireRedASR-AED **4.48**，对比此前 SOTA **6.70** —— 说明中文方言是这代中文 ASR 的主攻方向，但便宜的本地方案（SenseVoiceSmall/Paraformer）官方口径只给到普通话榜，方言/口齿不清要靠「词库 + 上下文纠错」兜底（见 A5）。
- 来源：[FireRedASR 仓库与评测表](https://github.com/FireRedTeam/FireRedASR)、[SenseVoice 仓库](https://github.com/QwenAudio/SenseVoice)、[SenseVoiceSmall 模型页](https://www.modelscope.cn/models/iic/SenseVoiceSmall)、[FireRedASR2S（2026-02）](https://github.com/FireRedTeam/FireRedASR2S)。

### A3. 延迟与运行开销（端侧/CPU 证据）

- SenseVoice 官方：非自回归、端到端，**比 Whisper-Small 快 >5×、比 Whisper-Large 快 >15×**（[SenseVoice README](https://github.com/QwenAudio/SenseVoice)）。
- 第三方 CPU 实测（OpenVoiceIndex，8 vCPU，同一段 10.1s 英文、beam 5）：

| 运行时 | 模型 | RTF | 首段 | 峰值内存 |
|---|---|---|---|---|
| faster-whisper int8 | tiny | 0.0291 | 0.294 s | 290 MB |
| faster-whisper int8 | base | 0.0410 | 0.413 s | 443 MB |
| faster-whisper int8 | small | 0.1008 | 1.017 s | 990 MB |
| whisper.cpp fp16 | tiny | 0.0457 | 0.461 s | 226 MB |
| whisper.cpp fp16 | small | 0.2958 | 2.984 s | 801 MB |

（来源：[faster-whisper vs whisper.cpp 实测](https://openvoiceindex.com/compare/faster-whisper-vs-whisper-cpp/)；RTF=处理耗时/音频时长，<1 即快于实时。）
- 结论：Whisper-Small 级在 CPU 上 RTF≈0.10–0.30，**whisper.cpp fp16 比 faster-whisper int8 慢约 2–3 倍**；而 SenseVoiceSmall 官方口径比 Whisper-Small 还快 5 倍 → **CPU 上 RTF 可压到 0.02–0.05 量级**（待本机实测确认，报告标为估算）。

### A4. 4GB 显存 / 中端 CPU 下谁能「近实时」

| 方案 | 放哪跑 | 内存占用 | 显存占用 | 一句话 |
|---|---|---|---|---|
| **SenseVoiceSmall int8 ONNX** | CPU（ONNX Runtime / sherpa-onnx） | **≈0.24–0.4 GB** | **0** | 留满显存给 LLM；近实时；**首选** |
| 流式 Paraformer / Zipformer int8 | CPU | ≈0.2–0.4 GB | 0 | 要逐字字幕时用；与 SenseVoice 二选一或并存 |
| FireRedASR-AED 1.1B int8 | GPU/CPU | ≈0.6–1 GB | ≈1.2–1.5 GB | 质量上限高但会挤占 LLM 的 4GB 显存 |
| Whisper-Small / large-v3 | CPU/GPU | 0.8–2 GB+ | large 需 ≥2–3 GB | 中文差、非流式 → 只作兜底 |

**硬结论**：在 4GB 显存 + 中端笔记本 CPU 下，**SenseVoiceSmall（int8，CPU 推理）是唯一同时满足「中文准 + 近实时 + 零显存 + 体积小」的方案**；中文方言鲁棒性在便宜档里也最好（官方专攻中/粤语，不是通用多语的顺带）。

### A5. 发音不标准 / MC 专有词误识的纠错设计（重点）

典型误识：「下界之星」→「下届之星」；「烈焰人」快读 →「恋人」。两条路都评估：

| 路线 | 做法 | 延迟/开销 | 能力边界 |
|---|---|---|---|
| ① 本地词库 + 后处理（规则层） | 常驻词表（MC 物品/方块/实体/附魔/生物群系 + 本模组工具名/指令词/参数枚举）；编辑距离 + **同音/近音替换表** + 拼音模糊匹配；命中即替换 | **微秒级、零模型、常驻 <5 MB**，说话时才跑 | 只能救「音近字错」，救不了整句听歪或语序乱 |
| ② LLM 语义纠错（语义层） | 把 ASR 原文 + 当前对话上下文/游戏状态交给现役 LLM，要求「只纠错、不改意、输出识别后的原句」 | 每次 +0.3–1.5 s 首字延迟、占一次 LLM 调用/槽位（已有 `--parallel` 排队） | 能处理口齿不清、语序乱、上下文指代；但慢、且可能「改过头」 |

**推荐组合（规则层常驻 + LLM 层按需）**：

1. **L0 规则层每次必跑**（零延迟）：ASR 出字 → 规范化 → 同音/近音/编辑距离匹配词表 → 专名替换（下届→下界、恋人→烈焰人）。**永远不阻塞**。
2. **L1 置信度门控**：ASR 若给 token 置信度/情感标签，低置信、或句子里出现词表外专名候选、或玩家语句含命令式意图 → 才把「已过 L0 的句子 + 最近 N 轮对话上下文」交给 LLM 做**受约束重述**（只许改专名与同音错字，禁止扩写）。
3. **L2 兜底**：LLM 不可用/超时 → 只发 L0 结果（绝不因纠错卡住交互）。
4. 词库来源：MC 原版 lang 文件 + 模组自身注册表/命令词 + 已出现过的玩家专有名词；**每句用拼音索引做 O(1) 候选**（拼音库可离线构建，不需联网）。
5. 延迟代价：规则层 ~0 ms；LLM 层按需 +0.3–1.5 s。为守住「不便秘」，默认**按键/松手才结算整句**（一句话一次 ASR，不做逐字纠错），LLM 纠错在提交前完成；若玩家已开启思考（`-rea` 打开）则纠错与正式推理合并为一次调用，不额外加一次。

### A6. 接入 Simple Voice Chat（SVC）：能不能拿到逐玩家音频？

查了 SVC 官方插件 API（`voicechat-api 2.1.12`）源码与 javadoc：

- **能拿到逐玩家音频**：`MicrophonePacketEvent`（`de.maxhenkel.voicechat.api.events`）在「麦克风包到达服务端」时触发；`PacketEvent` 带 `getSenderConnection()` / `getReceiverConnection()`，可**按玩家**区分。[MicrophonePacketEvent javadoc](https://maven.maxhenkel.de/javadoc/releases/de/maxhenkel/voicechat/voicechat-api/2.1.12/raw/de/maxhenkel/voicechat/api/events/MicrophonePacketEvent.html)
- **包格式**：`MicrophonePacket.getOpusEncodedData()` 返回 **byte[]（Opus 编码）**，另有 `isWhispering()`；可通过 `ConvertablePacket` 转成 `EntitySoundPacket / LocationalSoundPacket / StaticSoundPacket`。[MicrophonePacket javadoc](https://maven.maxhenkel.de/javadoc/releases/de/maxhenkel/voicechat/voicechat-api/2.1.12/raw/de/maxhenkel/voicechat/api/packets/MicrophonePacket.html)
- **采样格式**：SVC 客户端用 Java Sound 采麦，**48 kHz Opus**（编码配置决定，典型 48 kHz、单声道）。[DeepWiki：Audio Processing Pipeline](https://deepwiki.com/henkelmax/simple-voice-chat/4.1-audio-processing-pipeline)
- **服务端侧可拦截**：可以。事件是 `ServerEvent`，服务端插件监听即可拿到每个玩家的 `MicrophonePacket`（Opus 字节），也能经 `AudioChannel.send(byte[] opusData)` / `send(MicrophonePacket)` 转发或注入。[AudioChannel javadoc](https://maven.maxhenkel.de/javadoc/releases/de/maxhenkel/voicechat/voicechat-api/2.1.12/raw/de/maxhenkel/voicechat/api/audiochannel/AudioChannel.html)、[官方 Examples](https://modrepo.de/minecraft/voicechat/api/examples)
- **但要注意**：SVC 公开 API 的语音事件在**服务端**；客户端侧没有直接暴露「逐玩家 PCM 流」给第三方 mod（只有播放侧的 SoundPacketEvent）。所以两条接入点：

| 接入点 | 位置 | 拿到什么 | 优点 | 缺点 |
|---|---|---|---|---|
| **C1 客户端自采麦（推荐）** | 本模组客户端 | Java Sound / OpenAL 采原始 PCM（16/48 kHz 单声道） | 音频**完全不出本机**、可做本地 ASR、与 SVC 能否装无关；也最好做「按住说话」 | 与 SVC 同时打开麦克风（不同系统流，一般无冲突，需实测） |
| **C2 服务端拦截 SVC 包** | 服务端（或联机主机） | 每玩家 `MicrophonePacket` 的 Opus 字节 | 天然「逐玩家」、无需改 SVC 客户端；多人同局可分发 | 要 Opus 解码；音频要先上服务端（多一跳）；单机/无服务端插件时拿不到 |
| **C3 服务端拦截后本地/借节点 ASR** | 服务端 → 客户端/节点 | C2 的 Opus → PCM → ASR | 一人有模型全服可用 | 隐私（语音进服）、实现重、延迟多一跳 |

**推荐**：MVP 走 **C1 客户端自采**（客户端的语音能力正是「玩家用语音说话→识别后转发给 AI」），C2 留作「服务端统一代识别」阶段二。若玩家群都用 SVC 且希望不额外占麦克风，可选 C2 在服务端解 Opus 后推给客户端拿到的识别结果。

---

## B. 主体文字模型要不要换谷歌开源模型

### B1. 现役事实（先看有没有误判）

- 现役：**Qwen3.5-4B（Apache-2.0，2026-02-27 发布）**，4B 参数，Gated DeltaNet + 稀疏 MoE 混合架构，原生 262,144 上下文可扩到 1,010,000，201 种语言，带视觉编码器。[Qwen3.5-4B 模型卡](https://huggingface.co/Qwen/Qwen3.5-4B)
- 官方基准：MMLU-Pro **79.1**、MMLU-Redux **88.8**；第三方榜 BenchmarkList：Tau2-Bench Telecom **92.1%**、IFBench **59.2%**、Terminal-Bench Hard 18.2%。[BenchmarkList Qwen3.5-4B](https://benchmarklist.com/models/qwen-qwen3.5-4b/)
- 本仓库实测：Anthropic `/v1/messages` 的 `tools` 原生支持，链式工具调用 **3/3 成功**（[tool-calling.md](https://github.com/YuMo-233/yumoai/blob/main/docs/reports/tool-calling.md)）。
- **重要发现**：现役启动参数带 `-rea off`（关闭思考，见 `debug_md` §P4、`node-sharing.md`）。郁酱觉得「Qwen3.5 明显落后」，很可能一部分是**思考被关着 + 4B 上限**造成的体验，而不是模型本身不如 Gemma。

### B2. 候选池横评（聚焦推理/指令遵循/工具调用）

社区实测（JD Hodges 2026-03：13 个本地模型，统一 Q4_K_M、LM Studio、40 个 function calling 用例；转述见 [zenn 解读](https://zenn.dev/plasmon/articles/20260418-unknown-cdd28a)）：

| 排名 | 模型 | 加载后大小（Q4_K_M） | 工具调用正确率 | 4GB 显存 + 本机能否跑 |
|---|---|---|---|---|
| 1 | **Qwen3.5 4B（现役）** | **3.4 GB** | **97.5%（39/40）** | ✅ 短上下文可（8K 实践见 §D）；6GB 实机更宽裕 |
| 2 | GLM-4.7-Flash | 18 GB | 95.0% | ❌ |
| 2 | Nemotron 3 Nano 4B | 4.2 GB | 95.0% | ⚠️ 贴线，吃满显存 |
| 4 | Mistral Nemo 12B | 7.5 GB | 92.5% | ❌ 需 ≥8 GB |
| 5 | Qwen3 8B | 5.0 GB | 85.0% | ❌（4GB 不能，6GB 吃力） |
| 5 | GPT-OSS 20B | 12 GB | 85.0% | ❌ |
| 5 | Nemotron 3 Nano 30B-A3B | 25 GB | 85.0% | ❌ |
| 8 | DeepSeek-R1-Distill 14B | 9 GB | 57.5% | ❌ |
| 8 | Phi-4 Mini | 2.5 GB | 57.5% | ✅ 能跑但工具调用很差 |
| 10 | **Gemma 3 4B QAT** | **3.2 GB** | **55.0%** | ✅ 能跑，但工具调用只有现役一半 |
| 11 | Mistral Small 3.2 24B | 15 GB | 42.5% | ❌ |
| — | **Gemma 4（谷歌新一代，2026-04）** | 30B 级 | 未入本表 | ❌ 4GB 显存跑不动 |

补充证据与反证（不能只看一张表）：

- **llm-stats 同场对比**：Qwen3.5-4B 对 Gemma 3 4B，综合分 18.3 vs -2.8、4 项共有基准赢 3 项（GPQA / MMLU-Pro / WMT24++），Gemma 只在 IFEval 一项赢。[llm-stats 对比页](https://llm-stats.com/models/compare/gemma-3-4b-it-vs-qwen3.5-4b)
- **反证**：FreshContext 在 Mac Studio 实测 Qwen3.5-4B 时指出它「该调工具时只有约 1/3 会调、别信它说不知道」，而 3.7B 的 K2-Horizon 60/60 全中。[FreshContext Qwen3.5-4B](https://freshcontext.io/benchmarks/models/qwen3.5-4b/)
- **为什么两张表打架**：工具调用正确率高度依赖 **chat template / 工具 schema 写法 / 推理 harness**（JD Hodges 自己也说下位模型低分部分源于 LM Studio 模板不兼容；蒸馏/小模型尤其敏感）。这说明**「工具调用」这一项不是换个模型就一劳永逸，规范 prompt + schema 比换模型回报更大**。
- Gemini/Gemma 4 官方定位「purpose-built for advanced reasoning and agentic workflows」「30B 级」：[Gemma 4 官方页](https://deepmind.google/models/gemma/gemma-4/)；同量级只有 Gemma 3 4B QAT 能跑，而它工具调用 55%。

### B3. 结论：换 / 不换 / 换哪个

- **不换**。在「i5-13500HX + 15.7GB + RTX 4050 4GB（实机 6GB）」这条预算线上，**Qwen3.5-4B Q4_K_M 是同时满足「能跑 + 工具调用强 + 中文好」的少数解**：
  - 换谷歌：Gemma 4 30B 级 → **跑不动**；Gemma 3 4B QAT 能跑但工具调用 55%，**能力负收益**。
  - 换更大（9B / Nemo 12B / Mistral Small 24B / DeepSeek 14B）：显存 5–15 GB → **4GB 卡直接出局**，6GB 卡也只剩「单模型、无游戏余地」；且 DeepSeek-R1-Distill 14B 工具调用仅 57.5%。
  - 换更小（Phi-4 Mini / 0.5B）：工具调用更差。
- **如果就是想提升「思维能力」，性价比更高的三件事**（不换模型）：
  1. **把思考按需打开**：现役 `-rea off` 关了 reasoning；改为「默认关、玩家说复杂话时请求带 `enable_thinking=true`」，或加一个「深度思考」开关。代价是首字延迟变长 → 与「不能便秘」冲突，所以**按需**而非全开。
  2. **规范工具 schema + 少而准的工具**（证据：工具调用对模板/描述极敏感；现役仓库 3/3 成功说明这条路已通）。
  3. **上下文/记忆治理**：8K 上下文对长对话偏紧，优先做滚动摘要/检索，而不是上更大模型。
- **「值与不值」**：换 Gemma 3 4B = 省不了显存（3.2 vs 3.4 GB）、工具调用腰斩 → **不值**；等哪天真有 8GB+ 显存机器，再考虑 **Qwen3.5-9B**（同家族、上下文更长、可继续用现有 llama.cpp 管线），并且借算力池里让 8GB+ 节点跑 9B 更现实（ADR 0001 已支持按模型一致性组池）。

---

## C. 分布式架构可行性（语音与 LLM 都走「客户端本地推理 → 结果发服务端」）

### C1. 架构图

```
   玩家麦克风
        │ Java Sound / OpenAL（48kHz 单声道 PCM）
        ▼
 ┌──────────────────── 客户端（本地） ─────────────────────┐
 │ 按住说话 → 切句(VAD) → SenseVoiceSmall int8 ONNX (CPU)   │
 │        → L0 词库/同音替换（零延迟）                       │
 │        → [低置信?] LLM 语义纠错（可本地，也可借节点）      │
 │        → 文本 / 意图                                      │
 └──────────────┬──────────────────────────┬───────────────┘
                │ MC 插件消息（文本 <1KB）   │ （可选）音频 Opus 3–4KB/s
                ▼                          ▼
        ┌────────────── 服务端（协调者）──────────────┐
        │ 节点表 / 模型一致性校验 / 转发 / 排队        │
        │ 只管调度，不跑模型、不存对话                  │
        └──────────────┬──────────────────────────────┘
                ▼
   本地 llama-server（Anthropic /v1/messages，tools）
   或借来的节点（同 modelId，带 api-key）
```

### C2. 与现有分布式机制对齐

- **已有**（ADR 0001/0002）：客户端上报能力→服务端节点表→借算力时把 `baseUrl` 换成对方 IP + api-key，接口仍是 Anthropic `/v1/messages`；节点无状态；模型标识 `文件名｜字节数｜短哈希` 必须一致。**本调研建议完全复用，不新增协议。**
- ASR 结果只是**一段文本**（<1 KB/句），可以无缝喂给现有 LLM 管线；LLM 纠错如果要走借节点，也只多一次同接口调用（受节点 `--parallel` 槽位与排队约束）。
- **语音要不要也分布式？**
  - 本地 ASR（默认）：语音不离开本机、0 网络延迟、断线无感；代价是每个玩家客户端要装 0.24 GB ASR 模型 + 少量 CPU。**与现状最一致**（现状也是每人本地 `llama-server`，算力不够才借）。
  - 借用节点 ASR（可选 Stage 2）：把 Opus 包转发给有 ASR 能力的节点识别。**带宽算账**：Opus 约 24–32 kbps ≈ **3–4 KB/s/人**（16 kHz 16-bit PCM 才 32 KB/s）；8 人同局 < 32 KB/s 上行，家用宽带毫无压力。**延迟**：局域网 RTT 1–5 ms（可忽略），公网 20–80 ms（可接受但没必要），节点必须装同款 ASR 模型（沿用模型一致性校验）。
  - 结论：**语音本地优先**；只有「低端机 CPU 跑不动 ASR 但能上网」时才借节点，优先级低于 LLM 借算力。

### C3. 断线/失败降级

| 故障 | 降级 |
|---|---|
| 本地 ASR 模型缺失/加载失败 | 语音按钮置灰 + 中文提示（同 `EnginePaths` 缺模型文案风格），仍可打字 |
| ASR 超时/无结果 | 不提交，气泡提示「没听清，再说一次」，不阻塞聊天 |
| LLM 纠错不可用/超时 | 直接发 L0 规则层结果 |
| 节点断线（ADR 0001 已有换节点/排队） | 沿用现有：换节点 → 排队 → 本地引擎 → 纯 L0 |
| 服务端不支持/无插件 | 纯本地路径照跑（客户端 ASR + 本地 LLM） |

---

## D. 资源预算与落地形态（按本机级别）

预算：i5-13500HX（16 核/24 线程，性能核足够）、15.7 GB RAM（游戏约 2.4 GB）、RTX 4050 Laptop **按 4GB 可用显存**（实机 6GB）。

### D1. 组合占用表（Q4_K_M / int8；『合计』含游戏 2.4GB 内存、1–2GB 显存）

| 方案 | 常驻内存（ASR） | 显存（ASR） | 显存（LLM 8K） | 显存合计+游戏 | RAM 合计（含游戏） | 结论 |
|---|---|---|---|---|---|---|
| SenseVoiceSmall int8（CPU） + Qwen3.5-4B Q4_K_M | ≈0.3–0.5 GB | 0 | ≈2.7–3.4 GB（repo 实测 4.1–4.3） | 约 4–5.5 GB（1–2GB 游戏显存） | 约 3.2–4.3 GB | ✅ 可行（4GB 卡需降上下文/部分层放 CPU；6GB 实机稳） |
| 流式 Paraformer/Zipformer int8 + 同上 | ≈0.3 GB | 0 | 同上 | 同上 | 同上 | ✅ 可行 |
| FireRedASR-AED 1.1B int8 + Qwen3.5-4B | ≈0.2 GB | 1.2–1.5 GB | 2.7–3.4 GB | 约 5.5–7 GB | 同上 | ⚠️ 仅 6GB 实机勉强，4GB 卡 ❌ |
| Whisper-Small int8 + Qwen3.5-4B | ≈1 GB | 0–2 GB | 3.4 GB | 约 4.5–6.5 GB | 约 4.5 GB | ⚠️ 中文差，不推荐 |
| Gemma 3 4B QAT + SenseVoice | 0.3 GB | 0 | ≈3.2 GB | 约 4.5–5.5 GB | 约 4 GB | ⚠️ 能跑，但工具调用 55%，不值 |
| Qwen3.5-9B Q4_K_M（约 5.5–6 GB）+ SenseVoice | 0.3 GB | 0 | ≈5.5–6 GB | >8 GB | 约 4 GB | ❌ 4GB 卡；6GB 卡单跑都紧 |
| Gemma 4（30B 级） | — | — | ≥18 GB | — | — | ❌ |
| Mistral Nemo 12B / DeepSeek-Distill 14B / Mistral Small 24B | — | — | 7.5–15 GB | — | — | ❌ |

**共存策略（给直播/录屏留余量）**：
- ASR **只走 CPU**，线程上限 `2–4`（别占满 16 核），且**只在说话时激活**：静音/VAD 未触发不推理；说完一句立即释放编码器缓冲。
- **常驻 vs 懒加载**：SenseVoice int8 约 0.24 GB，可常驻内存（<0.5 GB）避免每次加载卡顿；也可以「首次说话加载、空闲 5 分钟卸载」。建议**常驻 + 空闲卸载**，内存峰值低、首句不卡。
- **不与 LLM 抢显存**：ASR 显存占用设计为 0；游戏、直播、LLM 共用显存时 ASR 不碰 GPU。
- **批量/句级而非逐字**：默认整句识别（一次前向），避免逐帧推理拉高 CPU。

### D2. 目录结构与加载方式（与 ADR 0002 一致，放游戏配置目录）

```
<游戏目录>/yumoai-ai/
├── bin/llama-server.exe                # 现有引擎，不动
├── models/
│   ├── Qwen3.5-4B-Q4_K_M.gguf           # 现役 LLM
│   ├── mmproj-F16.gguf                  # 视觉投影
│   └── asr/                             # 新增：语音识别模型
│       ├── sensevoice-small-int8/       # model.onnx + tokens.txt（约 0.24 GB）
│       └── streaming-paraformer-zh/     # 可选：流式备选
└── config/（MC 实例 config/yumoai-ai/ 或模组配置）
    ├── voice-lexicon/                   # 本地词库（可由 jar 内置 + 玩家扩展）
    └── yumoai-model.id                  # 模型标识缓存（已有）
```

- 路径解析沿用 `EnginePaths`：环境变量 `YUMOAI_AI_HOME` > 配置 > 默认 `yumoai-ai`；ASR 用相对 `engine.dir` 的 `models/asr/`，整合包可直接带进去。
- 玩家配置里只写相对路径（同 ADR 0002 验收要求：整合包不能写绝对路径）。
- 缺模型时给中文可操作提示（缺哪个目录、放哪），不崩不阻塞。

---

## E. 最终推荐与分期

### E1. 推荐组合

| 项 | 结论 |
|---|---|
| ASR 引擎 | **SenseVoiceSmall int8 ONNX，客户端本地 CPU**（sherpa-onnx / ONNX Runtime Java 绑定）；需要逐字字幕时加流式 Paraformer |
| 纠错 | **L0 本地 MC 词库 + 同音/近音 + 拼音模糊（常驻零延迟）** + L1 LLM 受约束纠错（低置信/未知专名时按需）+ L2 失败回退 L0 |
| 接入方式 | **客户端自采麦（C1）**；SVC 服务端拦截（C2）留阶段二 |
| 主体文字模型 | **不换**，保留 Qwen3.5-4B Q4_K_M；改动点 = 思考按需开 + 工具 schema 规范化 + 上下文治理 |
| 分布式 | 复用 ADR 0001/0002；ASR 本地，LLM 纠错/推理可借节点；音频借节点识别列阶段二 |

### E2. 最小可行第一阶段（MVP，先跑通「说话 → 文本 → 进现有 LLM 管线」）

1. 客户端加「按住说话」入口，Java Sound 采 48k/16k 单声道 PCM；松手切段。
2. 加载 `models/asr/sensevoice-small-int8`，CPU 2–4 线程推理，输出带标点中文文本。
3. 跑 L0 规则层：内置词库（MC 物品/方块/实体 + 本模组命令/工具名）+ 同音/近音替换表；输出纠错后文本，展示在输入框供玩家确认/修改。
4. 文本走现有 `YumoAiClient.ask()`（Anthropic `/v1/messages` + tools）。
5. 验收指标：本机 CPU 单句 RTF≤0.2；常驻内存增量 ≤0.5 GB；显存增量 0；不放音频出本机；LLM 不可用时 L0 结果仍能提交。

### E3. 之后分期

- **阶段二**：流式识别（逐字字幕，VAD+流式 Paraformer）；L1 LLM 语义纠错按需触发；SVC 服务端拦截（C2）拿到原 Opus 包。
- **阶段三**：语音借算力（节点跑 ASR，低端机可用）；有 8GB+ 节点时在借算力池引入 Qwen3.5-9B。
- 不做：换 Gemma 跑大模型；把 4B Q4 在 4GB 卡上铺长上下文；全量 LLM 重写每句（会便秘）。

---

## 阶段一 MVP 实现记录（代码见 `client/voice/`）

- 绑定选型：ONNX Runtime Java `com.microsoft.onnxruntime:onnxruntime:1.22.0`（Maven Central，无传递依赖，manifest 带 `Automatic-Module-Name`，走 `asrLibs` + `jarJar` 内嵌）。sherpa-onnx 的 JVM jar 不在 Maven Central，Gradle 取不到，故不用。
- 推理：纯 Java 移植 SenseVoice 前端（kaldi-native-fbank 80 维 fbank，25ms/10ms、hamming 窗、512 点 FFT、20–8000Hz 三角梅尔；LFR 7/6；CMVN 用模型 metadata 的 `neg_mean`/`inv_stddev`），ONNX 输入 `x [1,T,560]`、`x_length(int64)`、`language`、`text_norm`，输出 `logits` 做贪心 CTC。CPU `intraOp` 线程数取配置 2–4，`interOp=1`，零显存。
- 模型来源：上面的 sherpa-onnx `asr-models` release 包（`model.onnx` 或 `model.int8.onnx` + `tokens.txt`）。FunASR/ModelScope 原版导出缺 metadata，会提示改用 sherpa 版本。
- L0 纠错：`L0Corrector` 纯 Java，无需第三方拼音库。pinyin 表与内置词库由 `scripts/voice/gen_voice_data.mjs` 从 `mozillazg/pinyin-data` 与 `InventivetalentDev/minecraft-assets`（1.21.1 `zh_cn.json`）生成后入库。规则：显式规则 → 停用词保护 → 精确同音（至少一字相同）→ 同长度近音（≥3 字，声母/韵母近似）→ 增音节融合（如 恋人→烈焰人）。
- 路径沿用 `EnginePaths.resolveHome`，模型目录相对 engine home，写绝对路径或越界退回默认 `models/asr/sensevoice-small-int8`。
- 测试不碰真麦克风与真模型：L0、词库覆盖/追加、fbank/LFR、CTC 解码、流水线（假识别器）、路径规则均为纯 Java 单测。


## 引用与证据链接

- SenseVoice 仓库（架构/多语/速度宣称）：[github.com/QwenAudio/SenseVoice](https://github.com/QwenAudio/SenseVoice)
- SenseVoiceSmall 模型页（含文件清单与 936 MB 权重）：[modelscope iic/SenseVoiceSmall](https://www.modelscope.cn/models/iic/SenseVoiceSmall)
- FireRedASR 官方评测表（CER/方言/参数）：[github.com/FireRedTeam/FireRedASR](https://github.com/FireRedTeam/FireRedASR)
- FireRedASR2S（2026-02）：[github.com/FireRedTeam/FireRedASR2S](https://github.com/FireRedTeam/FireRedASR2S)
- sherpa-onnx（C++/Java 绑定、流式/离线模型、paraformer 含方言）：[github.com/k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
- Whisper 运行时对比（RTF/内存实测）：[openvoiceindex](https://openvoiceindex.com/compare/faster-whisper-vs-whisper-cpp/)
- Simple Voice Chat API：Getting Started [modrepo](https://modrepo.de/minecraft/voicechat/api/getting_started)、Examples [modrepo](https://modrepo.de/minecraft/voicechat/api/examples)、MicrophonePacketEvent [javadoc](https://maven.maxhenkel.de/javadoc/releases/de/maxhenkel/voicechat/voicechat-api/2.1.12/raw/de/maxhenkel/voicechat/api/events/MicrophonePacketEvent.html)、MicrophonePacket [javadoc](https://maven.maxhenkel.de/javadoc/releases/de/maxhenkel/voicechat/voicechat-api/2.1.12/raw/de/maxhenkel/voicechat/api/packets/MicrophonePacket.html)、AudioChannel [javadoc](https://maven.maxhenkel.de/javadoc/releases/de/maxhenkel/voicechat/voicechat-api/2.1.12/raw/de/maxhenkel/voicechat/api/audiochannel/AudioChannel.html)、音频管线 [DeepWiki](https://deepwiki.com/henkelmax/simple-voice-chat/4.1-audio-processing-pipeline)
- Qwen3.5-4B 模型卡：[huggingface.co/Qwen/Qwen3.5-4B](https://huggingface.co/Qwen/Qwen3.5-4B)（本环境经 [modelscope 镜像](https://www.modelscope.cn/models/Qwen/Qwen3.5-4B) 读取）
- Qwen3.5-4B 能力分榜：[BenchmarkList](https://benchmarklist.com/models/qwen-qwen3.5-4b/)；FreshContext 实测（反证）：[freshcontext.io](https://freshcontext.io/benchmarks/models/qwen3.5-4b/)
- Gemma 3 4B QAT vs 现役：JD Hodges 13 模型 Q4_K_M 工具调用横评（zenn 解读）[zenn](https://zenn.dev/plasmon/articles/20260418-unknown-cdd28a)；llm-stats 同场对比 [llm-stats](https://llm-stats.com/models/compare/gemma-3-4b-it-vs-qwen3.5-4b)
- Gemma 4 官方页（30B 级定位）：[deepmind.google/models/gemma/gemma-4](https://deepmind.google/models/gemma/gemma-4/)
- 仓库内证据：ADR 0001 `docs/adr/0001-distributed-inference.md`、ADR 0002 `docs/adr/0002-engine-distribution.md`、`docs/reports/tool-calling.md`、`docs/reports/vision-mmproj.md`、`docs/debug_md/yumoai_debug.md`
