package com.yumo233.yumoai.tool;

/**
 * 一个可以交给模型调用的工具。
 *
 * <p>玩法模组实现这个接口，用 {@code YumoAi.registerTool(...)} 注册，模型在对话里
 * 觉得需要时就会调用。名字、说明、参数结构都会原样发给模型，所以说明要写成
 * 模型能看懂的大白话，写清楚「什么时候该用」。</p>
 *
 * <p>所有方法都在后台请求线程上被调用（不是客户端线程），
 * 但 {@link ToolReply} 的两个方法可以从<b>任何线程</b>回话。</p>
 *
 * <pre>{@code
 * public final class WeatherTool implements AiTool {
 *     public String name() { return "get_weather"; }
 *     public String description() { return "查玩家所在位置的天气，玩家问天气时用。"; }
 *     public String inputSchemaJson() {
 *         return "{\"type\":\"object\",\"properties\":{},\"required\":[]}";
 *     }
 *     public void execute(String inputJson, ToolReply reply) {
 *         reply.ok("{\"weather\":\"晴\"}");
 *     }
 * }
 * }</pre>
 *
 * @deprecated 已迁到 {@link com.yumo233.yumoai.api.ApiTool}，新代码请用后者；本接口仅为兼容保留。
 */
@Deprecated
public interface AiTool {

    /**
     * 工具名，必须全局唯一，建议用小写加下划线的写法（{@code get_weather}）。
     *
     * <p>{@code submit_plan} 是内置的计划工具名，不能占用。</p>
     */
    String name();

    /** 给模型看的中文说明：这个工具是干什么的、什么情况下该用。 */
    String description();

    /** 输入参数的 JSON Schema 原文，就是一个字符串，SDK 会原样发给模型。 */
    String inputSchemaJson();

    /**
     * 给玩家看的一句话（比如「正在查局势」），工具执行时显示在界面上。
     *
     * <p>默认用「正在调用 工具名」，实现方觉得不顺口就覆盖掉。
     * 这个方法在后台线程被调用，实现要快、不要抛异常。</p>
     */
    default String humanLabel() {
        return "正在调用 " + name();
    }

    /**
     * 执行工具。
     *
     * @param inputJson 模型给的参数，是 JSON 原文（可能是空对象 {@code {}}）
     * @param reply     回话用的句柄；可以从任何线程调，只有第一次调用生效
     */
    void execute(String inputJson, ToolReply reply);
}
