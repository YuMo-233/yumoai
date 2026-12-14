package com.yumo233.yumoai.api;

/**
 * 工具执行过程的旁观者：模型调工具时，把「开始跑了」「跑完了」摊给玩家看。
 *
 * <p>用 {@code YumoAi.setToolObserver(...)} 注册；全局只有一个，后设置的覆盖先设置的，
 * 传 {@code null} 取消。没注册时工具照常执行，行为和一个字都没加之前完全一样。</p>
 *
 * <p>两个方法都在<b>客户端线程</b>上被调用（内部用 {@code Minecraft.execute} 派发，
 * 单测 / 服务端没有客户端时直接内联），可以直接改界面。
 * 回调里抛异常只会记一条日志，不影响工具结果和对话。</p>
 */
public interface ApiToolObserver {

    /**
     * 工具要开始跑了。
     *
     * @param toolName   工具名，例如 {@code query_world}
     * @param humanLabel 给玩家看的一句话，例如「正在查局势」
     */
    void onToolStart(String toolName, String humanLabel);

    /**
     * 工具跑完了（成功、失败、超时都算）。
     *
     * @param toolName 工具名
     * @param ok       是否办成
     * @param brief    一句话结果，大白话，最多 60 字
     */
    void onToolResult(String toolName, boolean ok, String brief);
}
