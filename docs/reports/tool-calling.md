# 本地 llama-server 能不能做 agent 式工具调用

> 仓库：`YuMo-233/yumoai` ／ worktree `C:\Users\Administrator\orca\workspaces\yumoai\cichlid`
> 分支：`YuMo-233/tool-calling-probe`
> 采样：2026-12-05，Windows 11 + Git Bash + JDK 21
> 引擎：`llama-server.exe` 1.1.0-dev（build 12972，commit 8c9895f1b）
> 模型：`D:\app\yumoai\models\Qwen3.5-4B-Q4_K_M.gguf`（Qwen3.5-4B，Q4_K_M，2.6 GB）
> 测试实例：`--host 127.0.0.1 --port 25700 -c 8192 -ngl 99 --no-webui -np 1 -t 8 -fa on --no-context-shift`，其中生产形态那轮额外带 `-rea off` 与 `--api-key`

## 一句话

能走原生工具调用。llama.cpp 的 Anthropic 兼容层确实是「薄壳」——内部把 Anthropic 请求转成 OpenAI chat completions 再转回来——但 **`tools` 没有丢**：`tool_use` / `tool_result` / `stop_reason: "tool_use"` / 流式 `input_json_delta` 全部支持。本机 Qwen3.5-4B 实测 3 轮、2 次工具调用的链式任务 **3/3 成功**。推荐直接走 Anthropic `tools`，不需要双协议，也不需要文本协议兜底。

---

## 1. Anthropic 兼容层：`/v1/messages` 支持 `tools` 吗？

### 结论

**支持，而且是完整双向支持**，不是只把工具描述当普通文本塞进 prompt：

| 能力 | 支持情况 | 说明 |
|---|---|---|
| 请求 `tools: [{name, description, input_schema}]` | ✅ | 转成 OpenAI `tools[].function`，`input_schema` → `parameters` |
| 响应 `tool_use` 内容块 | ✅ | `{"type":"tool_use","id","name","input":{...}}`，`input` 是解析好的对象 |
| `stop_reason: "tool_use"` | ✅ | 有 tool_calls 时返回 `tool_use`，否则 `end_turn` |
| 回灌 `tool_result` 内容块 | ✅ | `{"type":"tool_result","tool_use_id","content"}`，转成 `role: tool` 消息；支持 text / image / error |
| 流式 `content_block_start` 里的 `tool_use` | ✅ | 带 `id`、`name` |
| 流式 `input_json_delta.partial_json` | ✅ | 参数按片段流式下发，拼起来是合法 JSON |
| `tool_choice` | ✅ | `auto` / `any`（→ required）/ `tool`（指定工具） |
| 并行工具调用 | ✅ | 模板声明 `supports_parallel_tool_calls: true`；一次可返回多个 tool_use 块 |

### 版本要求

- Anthropic Messages API 支持是 llama.cpp PR **#17570**（commit `ddf9f9438`，2025-11-28）合入的；此后陆续补了 thinking 内容块（#18551，2026-01-06）、prefix caching 修复（#21793，2026-04-23）、`id_slot` 透传（2026-10-20）、timings（2026-11-30）。
- **`--jinja` 必须开**：官方 `tools/server/README.md:1845` 明确写 “Tool use requires `--jinja` flag”。本机 build 的 help 显示 `--jinja` 默认 enabled（`default: enabled`），所以生产启动命令里没写也能用；换更老的 build 或手动关过 `--no-jinja` 的话必须补上。
- 本机 build `b12972-8c9895f1b` 包含上述全部特性。

### 证据

**源码（commit 8c9895f1b，走 GitHub API 读）**

- 路由：`tools/server/server.cpp:196` `ctx_http.post("/v1/messages", ... routes.post_anthropic_messages)`；`:214` `/v1/messages/count_tokens`
- 转换：`tools/server/server-chat.cpp:391` `json server_chat_convert_anthropic_to_oai(const json & body)`
  - `content` 块：`text` / `thinking`（→ `reasoning_content`）/ `image`（base64 或 url → `image_url`）/ `tool_use`（→ `tool_calls`，`arguments = input.dump()`）/ `tool_result`（→ `role: tool`，支持 text、image、`tool_reference`）
  - `tools` 数组 → OpenAI tools（`name` / `description` / `input_schema` → `parameters`，透传 `defer_loading`）
  - `tool_choice`：`auto` → auto，`any`/`tool` → required
  - 透传 `temperature` / `top_p` / `top_k` / `stream` / `chat_template_kwargs` / `id_slot`；`extra_params` 合并进 body
- 响应（非流式）：`tools/server/server-task.cpp:734` `to_json_anthropic()`
  - `stop_reason = oaicompat_msg.tool_calls.empty() ? "end_turn" : "tool_use"`
  - `tool_use` 块：`{"type":"tool_use","id",name,"input":json::parse(arguments)}`
- 响应（流式）：`tools/server/server-task.cpp:804` `to_json_anthropic_stream()`
  - 块顺序：thinking(0) → text(0/1) → tool_use(n+)
  - `content_block_start` 带 id/name；参数以 `{"type":"input_json_delta","partial_json":...}` 分块；`message_delta` 带 `stop_reason`
- 官方单测 `tools/server/tests/unit/test_compat_anthropic.py`（1167 行）覆盖：`test_anthropic_tool_use_basic`（断言 `stop_reason=="tool_use"`、恰好一个 tool_use 块、id/name/input 正确）、`test_anthropic_tool_result`、tool_result with text/image/error、`test_anthropic_tool_reference`、`test_anthropic_tool_streaming`（断言 `input_json_delta` 拼起来能 `json.loads`、`message_delta.stop_reason=="tool_use"`）、vision、stop_sequences、thinking、`output_config.effort`、metadata。

**本机实测（非流式，端口 25700）**

请求体（节选，完整文件 `.tmp-toolcalling/req-anthropic-basic.json`）：

```json
{
  "model": "qwen3.5-4b",
  "max_tokens": 200,
  "system": "你是一个策略游戏里的参谋。需要世界信息时必须调用工具，不要凭空编造。",
  "tools": [{"name": "get_city_info", "description": "查询某个城市的人口和粮食储备",
             "input_schema": {"type": "object", "properties": {"city": {"type": "string"}}, "required": ["city"]}}],
  "messages": [{"role": "user", "content": "帮我查一下铁脊城现在有多少人口、粮食够不够。"}]
}
```

响应 `HTTP 200`（`.tmp-toolcalling/res-anthropic-basic.json`）：

```json
{"id":"chatcmpl-g8RLhuCIIb88GBwOAep2RBiop3B0DlNp","type":"message","role":"assistant",
 "content":[
   {"type":"thinking","thinking":"用户想查询铁脊城的人口和粮食储备信息。我需要使用get_city_info工具，传入城市名\"铁脊城\"来查询这些信息。","signature":""},
   {"type":"tool_use","id":"duASaWkDU65gw7jwTQ3LYliY1gCDgmsW","name":"get_city_info","input":{"city":"铁脊城"}}
 ],
 "model":"D:/app/yumoai/models/Qwen3.5-4B-Q4_K_M.gguf",
 "stop_reason":"tool_use","stop_sequence":null,
 "usage":{"cache_read_input_tokens":0,"input_tokens":388,"output_tokens":63},
 "timings":{"predicted_per_second":39.33}}
```

关键点：`input` 是对象 `{"city":"铁脊城"}` 而不是字符串；`stop_reason` 是 `tool_use`；模型没有把工具描述复述成普通文本。

**本机实测（流式，`.tmp-toolcalling/stream-tool.sse`）**

请求 `stream: true` 后，SSE 事件拼装结果：

```
stop_reason: tool_use
block[0] type=tool_use id=gSJcMOywJqPgoWRLYiC4g3BGSyyGG9Vm name=get_city_info
  partial_json 片段拼接: {"city":"铁脊城"}
  解析结果: {'city': '铁脊城'}
```

之前一次带 thinking 的流式请求事件计数：`content_block_delta` 46、`content_block_start` 2、`content_block_stop` 2、`input_json_delta` 7、`thinking_delta` 38、`message_start/message_delta/message_stop` 各 1、`signature_delta` 1。混合块顺序也实测过（`.tmp-toolcalling/test_stream_mixed.py`）：`[(0,'text'), (1,'tool_use')]`，text 先流完再流 tool_use 参数，`stop_reason` 仍然是 `tool_use`。

---

## 2. OpenAI 兼容层（备选路线）：`/v1/chat/completions` 的 tools

### 结论

同样支持，且是 llama-server 的原生路径。响应用 `finish_reason: "tool_calls"` + `message.tool_calls[]`：

```json
{"choices":[{"finish_reason":"tool_calls","index":0,"message":{"role":"assistant","content":"",
  "reasoning_content":"用户想查询铁脊城的人口和粮食储备信息。我需要使用get_city_info工具来获取这些信息，参数需要城市名\"铁脊城\"。",
  "tool_calls":[{"type":"function","function":{"name":"get_city_info","arguments":"{\"city\":\"铁脊城\"}"},
                 "id":"P53uSZTbC1vYdwDH7obmaqJ4uUbMpGlW"}]}}],
 "usage":{"completion_tokens":63,"prompt_tokens":388,"total_tokens":451}}
```

差异只在协议形状：`arguments` 是 JSON **字符串**（要自己 `json.loads`），工具结果要回成 `{"role":"tool","tool_call_id":...}`。

### 要不要双协议？

**不需要。** 两条路底层是同一套实现（Anthropic 层转成 OpenAI 层），能力完全一样；项目已经全走 Anthropic 协议，接真 Claude 时也不用换，所以只保留 Anthropic 一条即可。OpenAI 层只在「拿老 SDK / curl 调试」时有用。

---

## 3. 本机实测：模型、模板、真实行为

### 3.1 模型与模板

`GET /props`（`.tmp-toolcalling/props.json`）：

- `build_info`: `b12972-8c9895f1b`
- `model_path`: `D:/app/yumoai/models/Qwen3.5-4B-Q4_K_M.gguf`
- `n_ctx`: 8192
- `chat_template`: 7816 字符，含 6 处 `tools`、22 处 `tool_call`、2 处 `tojson` → 模板本身有工具调用语法
- `chat_template_caps`:
  ```json
  {"supports_object_arguments":true,"supports_parallel_tool_calls":true,
   "supports_preserve_reasoning":false,"supports_reasoning_effort":false,
   "supports_string_content":true,"supports_system_role":true,
   "supports_tool_calls":true,"supports_tools":true,"supports_typed_content":true}
  ```
- `modalities`: `{"vision":false,"video":false,"audio":false}`（这是没加载 mmproj 时的状态，见第 5 节）

### 3.2 多轮链式（核心验收）

脚本 `probe/tool_calling_probe.py`：3 个工具（查城市、发外交辞令、下城市命令），模型自己决定调哪个；工具结果用 `tool_result` 塞回，最多 4 轮直到 `end_turn`。生产形态（`-rea off`，关思考）连跑 3 次：

| 次数 | 轮数 | 工具调用 | 结果 |
|---|---|---|---|
| run1 | 3 | `get_city_info` → `send_diplomatic_message` | 最终 `end_turn` 给出正确总结 |
| run2 | 3 | 同上 | 同上 |
| run3 | 3 | 同上 | 同上 |

单次实测输出（run1）：

```
[turn1] stop_reason=tool_use  tools=['get_city_info']
        input={"city": "铁脊城"}
[turn2] stop_reason=tool_use  tools=['send_diplomatic_message']
        text='铁脊城目前人口为 12,000 人，粮食储备为 3,200 单位。\n\n由于粮食储备低于 5,000 单位，我现在将代表您向铁砧王国发送一条客气的外交消息，请求粮食支援。'
        input={"target_kingdom": "铁砧王国", "message": "尊敬的铁砧王国君主：我方铁脊城近日粮食储备告急，目前仅存三千二百单位，难以维持当前人口的生计。仰仗贵国与铁脊城友谊深厚，恳请贵国慷慨解囊，赐予我城粮食援助。铁脊城定当铭记贵国盛情，并全力回报。"}
[turn3] stop_reason=end_turn
        text='消息已成功发送至铁砧王国，请求粮食援助。'
```

结论：**3 轮 × 2 次工具调用的链式流程 3/3 成功**，模型会在拿到 `tool_result` 后正确继续下一步，没有提前结束、没有编造工具结果。响应时间：turn1 1.28s、turn2 4.51s、turn3 0.44s（turn2 要生成 150+ 字外交辞令）。

**深链（3 个工具 + 并行调用）**：另一个场景要求「查人口粮食 → 粮食低于 5000 就先下 `build_farm` 命令 → 再发外交消息请援」，3 次全部 3 轮完成、共 3 次工具调用：turn1 单独调 `get_city_info`；turn2 **一次返回两个 `tool_use` 块**（`issue_city_command` 与 `send_diplomatic_message`，各自独立 id），`stop_reason` 仍是 `tool_use`；turn3 `end_turn` 总结。也就是说并行工具调用不只是模板声明支持，4B 模型实际会发，客户端按块逐个执行即可。证据 `.tmp-toolcalling/deep1-summary.json`、`deep2-summary.json`、`deep3-summary.json` 与原始响应 `chain-deep*-turn*.json`；耗时 turn1 0.6–1.3s、turn2 3.8–4.5s、turn3 0.7–1.6s。

复杂 schema 也测了：`command` 字段带 `enum: ["build_farm","train_soldiers","hold_festival"]`，说「让铁脊城赶紧造农田」时返回 `{"city":"铁脊城","command":"build_farm"}`，没有越界取值。

### 3.3 开关思考模式对比（重点）

背景：项目现状是**关思考**——`YumoAiClient.extraParams()` 每次请求都塞 `"chat_template_kwargs": {"enable_thinking": false}`（`src/main/java/com/yumo233/yumoai/core/YumoAiClient.java:720`），引擎启动也带 `-rea off`（`src/main/java/com/yumo233/yumoai/core/YumoAiRuntime.java:400-401`）。

脚本 `probe/thinking_compare.py`，同一个「查铁脊城」单轮请求，每档 3 次，两种引擎形态各测一轮：

| 引擎形态 | 思考设置 | tool_use 成功 | 平均 output tokens | 平均耗时 | thinking 字符数 |
|---|---|---|---|---|---|
| 默认（`-rea auto`，即模板自动=开） | `enable_thinking: true` | 3/3 | 75.0 | 2.04s | 82 / 56 / 110 |
| 默认 | `enable_thinking: false` | 3/3 | 29.0 | 0.83s | 0 |
| 默认 | 不传（auto→开） | 3/3 | 70.7 | 1.89s | 85 / 74 / 60 |
| `-rea off`（生产形态） | `enable_thinking: true` | 3/3 | 63.3 | 1.90s | 59 / 75 / 47 |
| `-rea off`（生产形态） | `enable_thinking: false` | 3/3 | **29.0** | **0.80s** | 0 |
| `-rea off`（生产形态） | 不传（引擎默认 off） | 3/3 | 29.0 | 0.80s | 0 |

结论：

- **关思考不影响工具调用成功率**：6 档全是 3/3，开关都正常返回 `tool_use`，参数也正确。
- **开思考的代价**：单轮多花约 34–46 output tokens（这里是 63–75 vs 29，约 2.2–2.6 倍），耗时约 2.0s vs 0.8s（约 2.4 倍）。原因是思考内容本身要生成（56–110 字符），且它占 `MAX_TOKENS=512` 的预算。
- 引擎 `-rea off` 只是把默认值改成关；请求里显式 `enable_thinking: true` 仍然能开（表格里 `-rea off` + true 那行 3/3 有 thinking 输出）。所以生产「双保险」确实让思考完全关掉，这与工具的可用性无关。
- 对 512 token 的预算来说：关思考时单次工具调用只要 29 tokens，余量很大；开思考时 63–75 tokens，也够，但如果以后加长 system prompt 或让模型一次输出多个工具调用，就要留意。

**代码侧提醒**：`src/main/java/com/yumo233/yumoai/core/YumoAiClient.java:39` 的类注释写着「流式只取 `delta().isText()`，thinking / tool_use / 引用等 delta 一律忽略」。现状是流式解析只处理 `delta.isText()`（`YumoAiClient.java:452-453`），`stop_reason` 只看 `MAX_TOKENS`（`YumoAiClient.java:464`）。也就是说：**即使引擎已经把 `tool_use` 流式发过来，现在这层客户端也会把它整个丢掉**——工具调用要落地，必须改这块（见第 6 节改造清单）。

### 3.4 备选：文本协议（无 tools 字段）

脚本 `probe/text_protocol_probe.py`：system 里约定「需要调用工具时只输出 ```json 代码块 {"tool":..., "args":{...}}```」，不带 `tools` 字段。3 次都输出了干净代码块、可 `json.loads`，格式合规 **3/3**。

但要清楚它的可靠性代价：模型可能夹带解释文字、代码块标记写错、JSON 转义出错；流式下必须等整个代码块结束才能解析（不能像原生 `input_json_delta` 那样边流边攒）；多轮时还要自己维护「这是工具调用还是普通回复」的状态机。它只适合当兜底，原生工具调用已经可用的情况下没必要选。

---

## 4. anthropic-java 3.16.0 能不能表达这些？

**能，全部有强类型 API，不需要自己拼 JSON。** 已用 `javap` 核对本机 Gradle 缓存里的 `anthropic-java-core-3.16.0.jar`：

| 需要的东西 | 3.16.0 里的类 / 方法 |
|---|---|
| 请求带工具 | `MessageCreateParams.Builder.tools(List<ToolUnion>)`、`addTool(Tool)`、`addTool(ToolUnion)` |
| 工具定义 | `Tool.Builder.name(String)` / `description(String)` / `inputSchema(Tool.InputSchema)`；`Tool.InputSchema.Builder.type(JsonValue)` / `properties(...)` / `required(List<String>)` / `additionalProperties(Map<String, JsonValue>)` |
| 工具选择 | `MessageCreateParams.Builder.toolChoice(ToolChoice)`；`ToolChoiceAuto` / `ToolChoiceAny` / `ToolChoiceTool` / `ToolChoiceNone` |
| 响应里的 tool_use | `ContentBlock.toolUse(): Optional<ToolUseBlock>`；`ToolUseBlock.id()` / `name()` / `_input(): JsonValue` |
| 回灌工具结果 | `ToolResultBlockParam.Builder.toolUseId(String)` / `content(String)` / `contentAsJson(Object)` / `isError(boolean)` |
| 构造 assistant 的 tool_use 历史 | `ToolUseBlockParam.Builder.id(String)` / `name(String)` / `input(ToolUseBlockParam.Input)`；`AssistantMessageParam.Builder.contentOfContentBlockParams(List<ContentBlockParam>)` |
| 构造 user 的 tool_result 历史 | `UserMessageParam.Builder.contentOfContentBlockParams(List<ContentBlockParam>)` |
| 流式：工具块开始 | `RawContentBlockStartEvent.ContentBlock.toolUse(): Optional<ToolUseBlock>`（带 id/name） |
| 流式：参数增量 | `RawContentBlockDelta.inputJson(): Optional<InputJsonDelta>`；`InputJsonDelta.partialJson(): String` |
| 停止原因 | `StopReason.TOOL_USE` 常量（还有 `END_TURN` / `MAX_TOKENS` / `STOP_SEQUENCE` / `PAUSE_TURN` / `REFUSAL` / `MODEL_CONTEXT_WINDOW_EXCEEDED`） |

现有代码的改造点（只列位置，不改生产代码）：

- `src/main/java/com/yumo233/yumoai/core/YumoAiClient.java:414-422`：`MessageCreateParams.builder()` 后加 `.tools(...)` / `.toolChoice(...)`。
- `src/main/java/com/yumo233/yumoai/core/YumoAiClient.java:447-470`：流式循环加 `event.isContentBlockStart()`（记录 tool_use 的 id/name）和 `delta.isInputJson()`（拼 `partialJson`）；`message_delta` 里按 `StopReason.TOOL_USE` 决定是否进入工具执行分支。
- `src/main/java/com/yumo233/yumoai/core/YumoAiHistory.java`：历史里要能存 `tool_use` / `tool_result` 内容块（现在是纯文本历史），否则第二轮塞回去会被序列化成字符串。
- `MAX_TOKENS = 512`（`YumoAiClient.java:44`）与 8192 上下文：单次工具调用 29–75 tokens 够用；但工具结果如果很长（例如返回整个世界状态 JSON），要在 `tool_result` 里做截断或摘要。

---

## 5. 多模态实测（`/v1/messages` image block 与 `/v1/chat/completions` image_url）

### 结论

**当前模型文件本身没有视觉塔，但补上官方 `mmproj` 后两个端点都能看图，且视觉 + tools 可以同时用。** 本机 GGUF 是纯文本权重：`Qwen3.5-4B-Q4_K_M.gguf` 的 GGUF 元数据 `general.architecture = qwen35`、426 个 tensor 里 0 个视觉相关 tensor（`vision` / `patch` / `image` / `visual` 全部没有）。Qwen3.5-4B 官方发布是 image-text-to-text 多模态模型，但本机这份量化文件只量化了语言部分，视觉塔要单独加载 `mmproj`。

从 hf-mirror 下载 `mmproj-Qwen3.5-4B-Q8_0.gguf`（366,894,560 字节，与 HF 仓库 LFS size 完全一致）并以 `-mm` 启动后：

- `/props` 的 `modalities` 从 `{"vision":false,"video":false,"audio":false}` 变为 `{"vision":true,"video":true,"audio":false}`；
- Anthropic `/v1/messages` 的 image block 和 OpenAI `/v1/chat/completions` 的 image_url 都返回 HTTP 200，模型能准确描述图片内容；
- 带图 + 带 tools 的请求实测返回正确 `tool_use`，说明「看图 + 调工具」可并存。

### 启动方式与资源占用

```bash
./llama-server.exe -m "D:/app/yumoai/models/Qwen3.5-4B-Q4_K_M.gguf" \
  -mm ".tmp-toolcalling/mmproj-Qwen3.5-4B-Q8_0.gguf" \
  --host 127.0.0.1 --port 25700 --api-key dummy-key --parallel 1 -c 8192 -ngl 99 \
  -t 8 -a qwen3.5-4b --no-webui -fa on --no-context-shift -rea off
```

加载日志：`loaded multimodal model, '...mmproj-Qwen3.5-4B-Q8_0.gguf'`，整个 `model loaded` 约 5.5 秒。显存占用从无 mmproj 时的约 3550 MiB 增至 4271 MiB（+约 721 MiB；total 6141 MiB，空余 1651 MiB，且包含系统其他进程约 385 MiB 基线占用）；磁盘 +350 MB。BF16 版为 644 MB，显存会更高。加载时还有一条警告原文：`Qwen-VL models require at minimum 1024 image tokens to function correctly on grounding tasks / if you encounter problems with accuracy, try adding --image-min-tokens 1024`。

### 实测结果

| 用例 | 协议 | HTTP | input tokens | 结果 |
|---|---|---|---|---|
| 64×64 红底白圆 PNG（246 B） | Anthropic image block | 200 | 32 | 「这张图片展示了一个红色背景上有一个白色圆形的简单设计。」 |
| 同上 | OpenAI image_url | 200 | 32 | 同义准确描述 |
| 512×512 场景（蓝天/绿草地/红房/棕顶/棕门/黄太阳） | Anthropic | 200 | 287 | 准确列出全部 6 个元素及颜色 |
| 512×512 场景 | OpenAI | 200 | 287 | 同样准确 |
| 1024×1024 场景 | Anthropic | 200 | 1048 | 准确 |
| 2048×2048 场景 | Anthropic | 200 | 4120 | 准确 |
| 4096×3072 场景（约 12.6 MP） | Anthropic | 200 | 4039 | 准确（默认单图 token 上限约 4096，不再随像素增长） |
| 两张 2048×2048 同请求 | Anthropic | **400** | 8214 | `{"error":{"code":400,"message":"request (8214 tokens) exceeds the available context size (8192 tokens), try increasing it","type":"exceed_context_size_error","n_prompt_tokens":8214,"n_ctx":8192}}` |
| 512×512 场景 + `record_scene` 工具 | Anthropic | 200 | 575 | `tool_use` 正确：`{"objects":["房子","太阳","草地"],"summary":"画面中有一座棕色的屋顶、红色墙体的房子，背景是蓝色的天空和黄色的太阳，底部是绿色的草地。"}` |

### 图片尺寸/体积上限与建议

- 支持 base64 和 URL 两种图片来源（源码 `image` 块支持 base64|url → `image_url`；`--media-path`、`--media-allow-private-urls` 控制本地/私有地址访问）。
- 默认每张图 token 上限约 **4096**：4096×3072 的大图也只算 4039 tokens；2048×2048 算 4120 tokens。**8192 上下文下两张 2048 图就爆**（实测 400）。
- `--image-max-tokens N` 实测有效：加 `--image-max-tokens 1024` 后，同一张 2048×2048 图的 input tokens 从 4120 降到 1045，描述质量仍准确（「红墙棕顶的小屋、绿草地、蓝天、黄色太阳」）。如果 yumoai 要接看图，建议 8192 上下文下单图限制 1024 tokens、一次只发一张。
- 图片文件体积：本次测试最大 233,658 字节的 PNG 正常；几十 MB 的超大文件未测。
- 视频：`modalities.video = true`，但未实测（需要 mp4/gif 素材）。
- 注意内存：本机跑 4B Q4_K_M + Q8_0 mmproj 时显存 4271/6141 MiB；空闲内存本来就只 2.5 GB 左右，加载 mmproj 前务必确认余量，和 MC 客户端同时跑要留意。

---

## 6. 路线对照表

| 路线 | 本机是否可用 | 需要什么版本 / 条件 | 可靠性 | 结论 |
|---|---|---|---|---|
| **Anthropic tools**（`/v1/messages` + `tools`） | ✅ 已实测 | llama.cpp PR #17570（2025-11-28）起；`--jinja` 必须开（本机默认开）；build 12972 全支持 | 高：原生结构化，`stop_reason`、流式 `input_json_delta` 都有；多轮 3/3 | **推荐** |
| OpenAI tools（`/v1/chat/completions` + `tools`） | ✅ 已实测 | llama.cpp 原生路径，老版本就支持；同样依赖 `--jinja` | 高：和 Anthropic 层同一实现；但协议形状是另一套（`tool_calls` / `function.arguments` 字符串） | 备选/调试用 |
| 文本协议（约定 JSON 代码块） | ✅ 已实测（3/3 格式合规） | 无版本要求；不需要 `tools`、不需要 `--jinja` | 中低：格式靠 prompt 约束，可能夹带解释/转义错/流式要等整块；多轮状态机自己维护 | 只在原生不可用时兜底 |

---

## 7. 推荐路线

**一句话：直接用 Anthropic `/v1/messages` 的原生 `tools`。**

理由：协议层已经完整支持而且本机实测通过；anthropic-java 3.16.0 的强类型 API 全覆盖，不需要手拼 JSON；项目已经全走 Anthropic 协议，接真 Claude 时同一套代码不用换；关思考下 29 tokens / 0.8 秒就能完成一次工具调用，对 512 token 预算和 8192 上下文都很宽裕。不需要双协议，也不需要文本协议兜底。

改造工作量主要在客户端（不是协议）：`YumoAiClient` 加 tools 参数和 tool_use 流式解析、`YumoAiHistory` 支持内容块历史、新增工具执行循环（执行结果回灌成 `tool_result` 再请求），以及给模型写清工具说明和「必须调工具、不许编造」的 system prompt。

---

## 8. 未验证 / 局限

- **视频输入**：`modalities.video` 显示 true，但没有用 mp4/gif 实测。
- **超大图片文件 / URL 图片**：只测了 base64 PNG（最大 233 KB），几十 MB 的大图和远程 URL 拉取没测。
- **长工具结果 / 超长上下文**：没有压测 `tool_result` 塞满 8192 上下文的情况；带图时单图默认约 4096 tokens，两张 2048 图会直接 400，生产上要限 `--image-max-tokens`。
- **模型规模上限**：只测了 Qwen3.5-4B；更大或更小的模型没测。4B 在关思考下表现稳定，但复杂多工具任务（比如一次要连着调 3 个以上）没有系统扫。
- **`max_tokens` 与工具调用**：生产 `MAX_TOKENS=512`，实测单次工具调用 29–75 tokens；没有测「模型想在一次回复里同时输出长文本 + 多个工具调用」接近 512 的情况。

---

## 9. 复现命令

```bash
# 1) 起引擎（生产形态：-rea off + api-key；端口 25700 避开 25602/25599/25601）
cd "/c/Users/Administrator/orca/workspaces/yumoai/seadevil/run/yumoai-ai/bin"
./llama-server.exe -m "D:/app/yumoai/models/Qwen3.5-4B-Q4_K_M.gguf" \
  --host 127.0.0.1 --port 25700 --api-key dummy-key --parallel 1 -c 8192 -ngl 99 \
  -t 8 -a qwen3.5-4b --no-webui -fa on --no-context-shift -rea off

# 2) 多轮链式（3 个工具，最多 4 轮）
LLAMA_API_KEY=dummy-key python probe/tool_calling_probe.py --base http://127.0.0.1:25700

# 3) 开关思考对比（每档 3 次）
LLAMA_API_KEY=dummy-key python probe/thinking_compare.py --base http://127.0.0.1:25700 --runs 3 --label engine-rea-off

# 4) 流式 tool_use 分块重组
LLAMA_API_KEY=dummy-key python probe/stream_tool_probe.py --base http://127.0.0.1:25700

# 5) 文本协议备选
LLAMA_API_KEY=dummy-key python probe/text_protocol_probe.py

# 6) 看图（可选；先按第 5 节方式带 -mm 和 --image-max-tokens 1024 重启引擎）
LLAMA_API_KEY=dummy-key python probe/image_probe.py --base http://127.0.0.1:25700 \
  --image .tmp-toolcalling/test512-scene.png
```

原始请求/响应证据都在 `.tmp-toolcalling/`（未提交，按 `.gitignore` 忽略）：`req-anthropic-basic.json`、`res-anthropic-basic.json`、`res-anthropic-stream.sse`、`res-openai-basic.json`、`stream-tool.sse`、`thinking-compare-*.json`、`chain-summary-*.json`、`deep*-summary.json`、`textproto-*.json`、`image-probe-*.json`、`props-mmproj.json`、`server-mmproj*.log`。
