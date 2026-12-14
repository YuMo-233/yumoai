package com.yumo233.yumoai.api;

/**
 * 收到一份计划的回调。
 *
 * <p>用 {@code YumoAi.setApiPlanListener(...)} 挂上，模型通过内置工具 {@code submit_plan}
 * 交计划时被调用。回调在<b>客户端线程</b>上执行，可以直接改界面。</p>
 *
 * <p>传 {@code null} 给 {@code setApiPlanListener} 就取消，内置工具也会跟着消失。</p>
 */
public interface ApiPlanListener {

    /** 模型交出了一份计划。 */
    void onPlan(ApiPlan plan);
}
