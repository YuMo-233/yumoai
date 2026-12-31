package com.yumo233.yumoai.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.anthropic.core.JsonValue;
import com.anthropic.core.http.StreamResponse;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.RawContentBlockDelta;
import com.anthropic.models.messages.RawContentBlockDeltaEvent;
import com.anthropic.models.messages.RawContentBlockStartEvent;
import com.anthropic.models.messages.RawMessageDeltaEvent;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolUnion;
import com.anthropic.models.messages.ToolUseBlock;
import com.anthropic.models.messages.ToolUseBlockParam;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.model.NodeStatus;

/** 把一次轮次装配成 SDK 请求并跑流式轮，收集工具调用。 */
final class RequestAssembler {

    private static final ObjectMapper JSON = new ObjectMapper();

    private RequestAssembler() {
    }

    /**
     * 组一条请求体。没注册工具时<b>不加</b> {@code tools} 字段，行为和以前完全一致。
     *
     * <p>包可见，单测直接拿它检查请求体里有没有 {@code tools}，不联网。</p>
     */
    static MessageCreateParams buildRequest(String modelAlias, String systemPrompt,
            List<MessageParam> messages, List<ApiTool> tools) {
        MessageCreateParams.Builder builder = MessageCreateParams.builder()
                .model(modelAlias)
                .maxTokens(YumoAiClient.MAX_TOKENS)
                .system(systemPrompt)
                .messages(messages)
                .putAdditionalBodyProperty("extra_params", JsonValue.from(extraParams()))
                .putAdditionalBodyProperty("temperature", JsonValue.from(0.7d))
                .putAdditionalBodyProperty("top_p", JsonValue.from(0.8d))
                .putAdditionalBodyProperty("top_k", JsonValue.from(20));
        if (tools != null) {
            for (ApiTool tool : tools) {
                if (tool != null) {
                    builder.addTool(ToolUnion.ofTool(toSdkTool(tool)));
                }
            }
        }
        return builder.build();
    }

    /** 把玩法模组的 JSON Schema 原文转成 SDK 的工具描述。 */
    private static Tool toSdkTool(ApiTool tool) {
        String name = tool.name() == null ? "" : tool.name().trim();
        String description = tool.description() == null ? "" : tool.description();
        Tool.InputSchema.Builder schema = Tool.InputSchema.builder().type(JsonValue.from("object"));
        try {
            String raw = tool.inputSchemaJson();
            JsonNode root = JSON.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            if (root != null && root.isObject()) {
                JsonNode type = root.get("type");
                if (type != null && type.isTextual() && !type.asText().isBlank()) {
                    schema.type(JsonValue.from(type.asText()));
                }
                JsonNode properties = root.get("properties");
                if (properties != null && properties.isObject()) {
                    Map<String, JsonValue> map = new LinkedHashMap<>();
                    properties.fields().forEachRemaining(e ->
                            map.put(e.getKey(), JsonValue.fromJsonNode(e.getValue())));
                    schema.properties(Tool.InputSchema.Properties.builder()
                            .additionalProperties(map).build());
                }
                JsonNode required = root.get("required");
                if (required != null && required.isArray()) {
                    List<String> names = new ArrayList<>();
                    required.forEach(n -> {
                        if (n != null && n.isTextual()) {
                            names.add(n.asText());
                        }
                    });
                    if (!names.isEmpty()) {
                        schema.required(names);
                    }
                }
                // 其他关键字（additionalProperties / minItems / title…）原样带上，别丢模型给的约束。
                root.fields().forEachRemaining(e -> {
                    String key = e.getKey();
                    if ("type".equals(key) || "properties".equals(key) || "required".equals(key)) {
                        return;
                    }
                    schema.putAdditionalProperty(key, JsonValue.fromJsonNode(e.getValue()));
                });
            }
        } catch (Exception e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 工具 {} 的 inputSchema 不是合法 JSON，按空对象发：{}",
                    name, e.toString());
        }
        return Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(schema.build())
                .build();
    }

    /** 一次工具调用：模型给的 id / 名字 / 参数 JSON。 */
    record ToolCall(String id, String name, String inputJson) {
    }

    /** 一轮流式的结果：要么判死，要么拿到工具调用列表和要回给模型的助手内容块。 */
    record RoundResult(ConversationRunner.Dead dead, List<ToolCall> calls,
                       List<ContentBlockParam> assistantBlocks) {
        static RoundResult dead(String reason) {
            return new RoundResult(new ConversationRunner.Dead(reason), List.of(), List.of());
        }
    }

    /** 流式读一轮；工具调用把 input_json_delta 拼成完整 JSON。 */
    static RoundResult streamRound(long id, NodeStatus node, MessageCreateParams params,
            YumoAiClient.Listener listener, StringBuilder acc, boolean[] truncated, boolean publishDeltas,
            java.util.concurrent.ScheduledExecutorService queueWatch) {
        Map<Long, BlockBuilder> blocks = new LinkedHashMap<>();
        java.util.concurrent.atomic.AtomicReference<StreamResponse<RawMessageStreamEvent>> streamRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        // 首字看门狗：NODE_DEAD_MS 内一个事件都没回来、且探活也不通，就判节点死了（本机同样适用）。
        // 读流仍然是本线程在跑（不另起线程读流），看门狗只负责 close + interrupt。
        // 开流本身走 openStream：那一步卡在读响应头上，本线程只等到 NODE_STALL_MS 为止。
        StreamPump.firstByteWatch(id, node, streamRef);

        try (StreamResponse<RawMessageStreamEvent> stream = StreamPump.openStream(node, params)) {
            streamRef.set(stream);
            for (RawMessageStreamEvent event : stream) {
                if (YumoAiClient.isCancelled(id)) {
                    YumoAiMod.LOGGER.info("[yumoai-ai] 本轮已取消，丢弃剩余增量");
                    return null;
                }
                String killed = StreamPump.FIRST_BYTE_REASON.get();
                if (killed != null) {
                    // 看门狗已经判死并 close 了流，别再往下读。
                    return RoundResult.dead(killed);
                }
                // 每个 SSE 事件（含心跳）都续时：只要还在出字，看门狗就不判死。
                StreamPump.FIRST_BYTE_AT.set(System.nanoTime());

                if (event.isContentBlockStart()) {
                    RawContentBlockStartEvent start = event.asContentBlockStart();
                    long index = start.index();
                    RawContentBlockStartEvent.ContentBlock content = start.contentBlock();
                    if (content.isThinking()) {
                        YumoAiMod.LOGGER.info("[yumoai-ai] 收到独立思考块，不显示或保存思考正文");
                    } else if (content.isToolUse()) {
                        ToolUseBlock use = content.asToolUse();
                        BlockBuilder block = new BlockBuilder(true, use.id(), use.name());
                        block.initialInput = use._input();
                        blocks.put(index, block);
                    } else if (content.isText()) {
                        blocks.putIfAbsent(index, new BlockBuilder(false, null, null));
                    }
                } else if (event.isContentBlockDelta()) {
                    RawContentBlockDeltaEvent deltaEvent = event.asContentBlockDelta();
                    RawContentBlockDelta delta = deltaEvent.delta();
                    long index = deltaEvent.index();
                    if (delta.isText()) {
                        String chunk = delta.asText().text();
                        if (chunk != null && !chunk.isEmpty()) {
                            acc.append(chunk);
                            blockAt(blocks, index).text.append(chunk);
                            StreamPump.stopWatcher(queueWatch);
                            if (publishDeltas) {
                                String snapshot = acc.toString();
                                YumoAiClient.postDelta(() -> listener.onDelta(snapshot));
                            }
                        }
                    } else if (delta.isInputJson()) {
                        String part = delta.asInputJson().partialJson();
                        if (part != null && !part.isEmpty()) {
                            blockAt(blocks, index).input.append(part);
                        }
                    }
                } else if (event.isMessageDelta()) {
                    RawMessageDeltaEvent messageDelta = event.asMessageDelta();
                    Optional<StopReason> stop = messageDelta.delta().stopReason();
                    if (stop.isPresent() && StopReason.MAX_TOKENS.equals(stop.get())) {
                        truncated[0] = true;
                    }
                }
            }
        } catch (StreamPump.NodeStalled e) {
            // 响应头没在 NODE_STALL_MS 内拿到（或看门狗已经判死）：这个节点就是死了，换。
            return RoundResult.dead(e.getMessage());
        } finally {
            StreamPump.stopWatcher(queueWatch);
            StreamPump.purgeWatchers(id);
        }

        // 看门狗判死会 close 流：有的实现让迭代「正常收尾」而不是抛异常，这里补一刀，
        // 免得「节点进程无响应」被吞成一条空回复。
        String killedAfter = StreamPump.FIRST_BYTE_REASON.get();
        if (killedAfter != null) {
            return RoundResult.dead(killedAfter);
        }

        List<ToolCall> calls = new ArrayList<>();
        List<ContentBlockParam> assistant = new ArrayList<>();
        List<Map.Entry<Long, BlockBuilder>> ordered = new ArrayList<>(blocks.entrySet());
        ordered.sort(Map.Entry.comparingByKey());
        for (Map.Entry<Long, BlockBuilder> entry : ordered) {
            BlockBuilder block = entry.getValue();
            if (block.tool) {
                String inputJson = block.input.length() > 0 ? block.input.toString() : serializeInput(block.initialInput);
                calls.add(new ToolCall(block.toolId, block.toolName, inputJson));
                assistant.add(ContentBlockParam.ofToolUse(ToolUseBlockParam.builder()
                        .id(block.toolId == null ? "" : block.toolId)
                        .name(block.toolName == null ? "" : block.toolName)
                        .input(jsonValue(inputJson))
                        .build()));
            } else if (block.text.length() > 0) {
                assistant.add(ContentBlockParam.ofText(TextBlockParam.of(block.text.toString())));
            }
        }
        return new RoundResult(null, calls, assistant);
    }

    /** 流式里正在拼的一个内容块。 */
    private static final class BlockBuilder {
        final boolean tool;
        final String toolId;
        final String toolName;
        final StringBuilder text = new StringBuilder();
        final StringBuilder input = new StringBuilder();
        /** 工具块开始时模型带的初始 input；没有 input_json_delta 时兜底用。 */
        JsonValue initialInput;

        BlockBuilder(boolean tool, String toolId, String toolName) {
            this.tool = tool;
            this.toolId = toolId;
            this.toolName = toolName;
        }
    }

    private static BlockBuilder blockAt(Map<Long, BlockBuilder> blocks, long index) {
        return blocks.computeIfAbsent(index, k -> new BlockBuilder(false, null, null));
    }

    /** 把 JSON 字符串转成 SDK 的 JsonValue；解析不了就当空对象，不把坏数据发给引擎。 */
    private static JsonValue jsonValue(String json) {
        try {
            Object parsed = JSON.readValue(json == null || json.isBlank() ? "{}" : json, Object.class);
            return JsonValue.from(parsed);
        } catch (Exception e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 工具参数不是合法 JSON，按空对象发：{}", e.toString());
            return JsonValue.from(Map.of());
        }
    }

    /** 工具块开始时的初始 input 转成 JSON 文本。 */
    private static String serializeInput(JsonValue value) {
        if (value == null) {
            return "{}";
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    /** 工具结果太长就截断，免得一次往返把上下文吃光。 */
    static String capResult(String text) {
        String s = text == null ? "" : text;
        if (s.length() <= 6000) {
            return s;
        }
        return s.substring(0, 6000) + "…（结果太长，截断了）";
    }

    /** 超预算时成对丢最老的文字历史；返回新的历史结束位置。绝不碰最后一条 user 和工具块。 */
    static int trimHistoryPrefix(List<MessageParam> working, int historyEnd) {
        long budgetChars = Math.round(YumoAiClient.HISTORY_BUDGET * 1.6d);
        int end = historyEnd;
        while (end >= 3 && approxChars(working) > budgetChars) {
            working.remove(0);
            end--;
            if (!working.isEmpty() && !working.get(0).isUser()) {
                working.remove(0);
                end--;
            }
        }
        if (!working.isEmpty() && !working.get(0).isUser()) {
            // 理论上不会发生；真发生了也保证请求从 user 开始，别让引擎 400。
            working.remove(0);
        }
        return Math.max(0, end);
    }

    private static long approxChars(List<MessageParam> messages) {
        long chars = 0;
        for (MessageParam message : messages) {
            List<ContentBlockParam> blocks = message.content().contentBlockParams().orElse(List.of());
            if (blocks.stream().noneMatch(ContentBlockParam::isImage)) {
                chars += String.valueOf(message).length();
                continue;
            }
            // 图片的 base64 是传输格式，不是模型输入中的文字。按本机每张图约 1024 token 估算。
            for (ContentBlockParam block : blocks) {
                chars += block.isImage() ? Math.round(1024 * 1.6d) : String.valueOf(block).length();
            }
        }
        return chars;
    }

    private static Map<String, Object> extraParams() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("min_p", 0.0d);
        extra.put("presence_penalty", 1.5d);
        extra.put("chat_template_kwargs", Map.of("enable_thinking", YumoAiTools.reasoningEnabled()));
        return extra;
    }
}
