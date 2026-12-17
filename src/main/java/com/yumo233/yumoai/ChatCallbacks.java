package com.yumo233.yumoai;

/**
 * AI 流式对话的回调集合。
 *
 * <p>所有回调都只在<b>客户端线程</b>（Minecraft client thread）被调用，
 * 所以直接在里面操作界面是安全的，不需要自己再切线程。</p>
 *
 * <p>全部是 default 空实现，附属模组只覆写自己关心的那几个：</p>
 * <pre>{@code
 * YumoAi.chat("今天天气怎么样", new ChatCallbacks() {
 *     public void onDelta(String chunk) {  // 逐字追加
 *     }
 *     public void onDone(String fullText) {  // 收尾
 *     }
 *     public void onError(String humanMessage) {  // 提示玩家
 *     }
 * });
 * }</pre>
 *
 * <p>一次请求保证只以 {@link #onDone} 或 {@link #onError} 之一结束，不会两个都来。
 * 取消（{@link ChatHandle#cancel()}）之后两个都不会再来。</p>
 */
public interface ChatCallbacks {

    /**
     * 流式到达的<b>新增</b>文本。
     *
     * <p>参数是增量不是累计值：直接 {@code 显示.text += chunk} 即可，
     * 每次回调的内容互不重叠。</p>
     */
    default void onDelta(String chunk) {
    }

    /**
     * 这轮回复说完了。
     *
     * @param fullText 本轮全部文本拼起来的完整结果（可能为空串，模型什么都没说）。
     *                 和逐个 onDelta 拼出来的完全一致，直接用这个就行。
     */
    default void onDone(String fullText) {
    }

    /**
     * 出错了。参数是可以直接念给玩家听的中文，不是异常堆栈。
     *
     * <p>常见原因：模型文件缺失、引擎没起来、引擎版本太旧、连接被拒、
     * 请求太频繁、引擎内部错误。</p>
     */
    default void onError(String humanMessage) {
    }

    /**
     * 可选：拍照模式下取景或截图失败，这张照片没拍成。
     *
     * <p>参数是可以直接念给玩家听的中文，不是异常堆栈。默认什么都不做——
     * 默认界面在聊天流程里注册自己的实现，把提示显示在消息区。</p>
     */
    default void onPhotoFailed(String humanMessage) {
    }

    /**
     * 可选：回复被 {@code max_tokens} 截断了（说不完）。
     *
     * <p>只在你覆写了这个方法时才有意义。它会在 {@link #onDone} <b>之前</b>
     * 立刻触发一次，{@code fullText} 是已经拿到的部分。默认什么都不做。</p>
     */
    default void onTruncated(String fullText) {
    }

    /**
     * 可选：模型要调一个工具（{@code name} 是注册时声明的名字，{@code inputJson} 是模型给的参数 JSON）。
     *
     * <p>只是通知，不需要你在这里做任何事——工具会由 {@code YumoAi} 自动执行，
     * 结果自动回给模型。想显示「正在查天气…」之类可以覆写这个方法。</p>
     */
    default void onToolCall(String name, String inputJson) {
    }

    /**
     * 可选：一个工具执行完了。
     *
     * @param name   工具名
     * @param ok     {@code true} 表示工具回了 {@code ok(...)}，{@code false} 表示失败 / 超时 / 被取消
     * @param detail 结果或错误的人话摘要（可能被截断）
     */
    default void onToolDone(String name, boolean ok, String detail) {
    }
}