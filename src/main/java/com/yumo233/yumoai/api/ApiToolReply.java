package com.yumo233.yumoai.api;

/**
 * 工具执行完之后的回话句柄。
 *
 * <p><b>可以从任何线程调用</b>：玩法模组要发网络包到服务端、等回执再回话，直接在
 * 回调线程里调就行，不用自己切线程。</p>
 *
 * <p><b>只有第一次调用生效</b>，之后再调 {@link #ok} / {@link #fail} 都静默忽略。
 * 一次工具调用最多等 15 秒，超时后模型会收到「工具超时」的提示，迟到的回话不会再影响结果。</p>
 */
public interface ApiToolReply {

    /**
     * 成功，把结果交给模型。
     *
     * <p>宿主准备好单条待确认动作后，可以返回 {@code {"status":"confirmation_required","plan":{...}}}。
     * {@code plan} 是 {@link ApiPlan#toJson()} 对应的一步计划对象。当前对话会派发确认卡并结束。
     * 宿主仍须在计划监听器中绑定已准备的动作，并在确认时校验。
     *
     * @param resultJson 结果，建议给 JSON 原文；模型会把它当工具结果读
     */
    void ok(String resultJson);

    /**
     * 失败，把原因交给模型。参数是人话，不是异常堆栈。
     *
     * @param humanMessage 给模型看的失败原因，例如「附近没有可选的方块」
     */
    void fail(String humanMessage);

    /** 确定没有执行，可继续查证。超时、部分执行或结果未知必须用 fail。 */
    default void blocked(String reason) { fail(reason); }
}
