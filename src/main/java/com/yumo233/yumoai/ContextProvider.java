package com.yumo233.yumoai;

/**
 * 往系统提示词里塞动态上下文的钩子。
 *
 * <p>玩法模组用它把「自己那边的情况」告诉模型，比如玩家在哪个关卡、血量多少、
 * 正在做什么任务。每轮请求前调用一次，返回值拼到系统提示词末尾。</p>
 *
 * <pre>{@code
 * YumoAi.setContextProvider(msg -> {
 *     LocalPlayer p = Minecraft.getInstance().player;
 *     if (p == null) return null;
 *     return "玩家当前坐标 " + p.getBlockX() + ", " + p.getBlockY() + ", " + p.getBlockZ()
 *             + "，所在维度 " + p.level().dimension().location();
 * });
 * }</pre>
 *
 * <p><b>调用线程：</b>在请求发出前、于后台请求线程上调用，不是客户端线程。
 * 只读数据就行，别在里面碰里面 UI / 别调 {@code Minecraft.setScreen}。
 * 实现里抛异常不影响对话，只会记一条日志当没返回。</p>
 *
 * <p>全局只有一个，后设置的覆盖先设置的；传 {@code null} 取消注入。</p>
 */
@FunctionalInterface
public interface ContextProvider {

    /**
     * @param userMessage 这一轮玩家发的话（已经 trim，非空），可以按关键词决定要不要给上下文
     * @return 要追加到系统提示词末尾的一段话；{@code null} 或空白表示这轮不追加
     */
    String contextFor(String userMessage);
}