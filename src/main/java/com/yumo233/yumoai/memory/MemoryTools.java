package com.yumo233.yumoai.memory;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.api.ApiToolReply;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 写权限只来自本轮原话。工具实例绑定创建时的玩家和对局。 */
public final class MemoryTools {
    private MemoryTools() {}
    private static final Pattern SAVE = Pattern.compile("记住|记下|记着|记一下|保存到记忆|加入记忆|添加记忆|(?i:remember )");
    private static final Pattern EDIT = Pattern.compile("修改|改成|更新|更正|纠正|改为|(?i:update memory)");
    private static final Pattern REMOVE = Pattern.compile("忘掉|忘记|删除记忆|删掉|移除记忆|取消.*规矩|(?i:forget )");
    private static final Pattern NEGATIVE = Pattern.compile("(?:不要|别|禁止|不用|无需|不准).{0,6}(?:记|删|改|忘|保存)|[?？]|(?:吗|么)[。！!]*$|(?i:do not|don.t )");

    public static List<ApiTool> forTurn(String words) {
        if (!ChatMemory.available()) return List.of();
        List<ApiTool> result = new ArrayList<>();
        long epoch = ChatMemory.epoch();
        result.add(new Tool("memory_read", "查看记忆", "列出玩家偏好和本局记忆。可用 id 读单条。", epoch));
        result.add(new Tool("memory_search", "搜索记忆", "按关键词 query 搜索偏好和本局记忆。", epoch));
        if (words != null && !NEGATIVE.matcher(words).find()) {
            if (SAVE.matcher(words).find()) result.add(new Tool("memory_write", "添加记忆",
                    "仅记录玩家明确要求记住的内容。scope 为 world 表示本局，player 只用于跨局个人偏好。", epoch));
            if (EDIT.matcher(words).find() && words.matches("(?s).*(记忆|偏好|记住|规矩|memory).*"))
                result.add(new Tool("memory_update", "修改记忆", "先搜索，再按 id 修改指定记忆的 text。", epoch));
            if (REMOVE.matcher(words).find()) result.add(new Tool("memory_delete", "删除记忆",
                    "只删除玩家明确指定的记忆，先搜索确定 id，有歧义先问。", epoch));
        }
        return result;
    }

    private record Tool(String name, String humanLabel, String description, long epoch) implements ApiTool {
        @Override public String inputSchemaJson() {
            var schema = new JsonObject();
            schema.addProperty("type", "object");
            var properties = new JsonObject();
            var required = new com.google.gson.JsonArray();
            String fields = switch (name) {
                case "memory_write" -> "scope text";
                case "memory_update" -> "id text";
                case "memory_search" -> "query";
                default -> "id";
            };
            for (String field : fields.split(" ")) {
                var rule = new JsonObject();
                rule.addProperty("type", "string");
                if (field.equals("scope")) rule.add("enum", JsonParser.parseString("[\"world\",\"player\"]"));
                properties.add(field, rule);
                if (!name.equals("memory_read")) required.add(field);
            }
            schema.add("properties", properties);
            schema.add("required", required);
            schema.addProperty("additionalProperties", false);
            return schema.toString();
        }

        @Override public void execute(String json, ApiToolReply reply) {
            try {
                var args = JsonParser.parseString(json).getAsJsonObject();
                String result;
                synchronized (ChatMemory.class) {
                    if (epoch != ChatMemory.epoch()) throw new IllegalStateException("对话已切换，未操作记忆。");
                    result = switch (name) {
                        case "memory_write" -> ChatMemory.add(switch (field(args, "scope")) {
                            case "player" -> true;
                            case "world" -> false;
                            default -> throw new IllegalArgumentException("请选择 player 或 world");
                        }, field(args, "text"));
                        case "memory_update" -> ChatMemory.update(field(args, "id"), field(args, "text"));
                        case "memory_delete" -> ChatMemory.delete(field(args, "id"));
                        case "memory_search" -> find("", field(args, "query").toLowerCase(Locale.ROOT));
                        default -> find(args.has("id") ? field(args, "id") : "", "");
                    };
                }
                reply.ok(result);
            } catch (IllegalStateException | IllegalArgumentException e) {
                reply.fail(e.getMessage());
            } catch (RuntimeException invalid) {
                reply.fail("记忆参数无效。");
            }
        }

        private static String find(String id, String query) {
            var out = new StringBuilder();
            for (var item : ChatMemory.list()) {
                if (!id.isEmpty() && !item.id().equals(id)) continue;
                if (!item.text().toLowerCase(Locale.ROOT).contains(query)) continue;
                if (out.length() + item.text().length() > 1450) return out + "请用更具体的关键词搜索。";
                out.append(item.id()).append(item.global() ? " 偏好 " : " 本局 ").append(item.text()).append("\n");
            }
            return out.isEmpty() ? "没有匹配的记忆。" : out.toString();
        }

        private static String field(JsonObject args, String key) {
            var v = args.get(key);
            if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString() || v.getAsString().isBlank())
                throw new IllegalArgumentException("请提供有效的 " + key);
            return v.getAsString().strip();
        }
    }
}
