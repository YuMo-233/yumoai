package com.yumo233.yumoai;

/**
 * 往系统提示词里塞动态上下文的一个「来源」。
 *
 * <p>和老的 {@link ContextProvider} 是同一件事的多来源版：玩法模组各自注册一份，
 * 每轮请求前按<b>注册顺序</b>依次问一遍，返回的文本依次拼到系统提示词末尾。
 * 谁都不认识谁，一个来源坏了也不影响别人。</p>
 *
 * <pre>{@code
 * YumoAi.registerContextSource(new ContextSource() {
 *     public String id() { return "worldbox/world"; }
 *     public String textFor(ChatTurn turn) {
 *         return "现在是第 " + day + " 天，速度 " + speed + " 倍。";
 *     }
 * });
 * }</pre>
 *
 * <p><b>调用线程：</b>{@link #textFor(ChatTurn)} 在后台请求线程上调用，
 * 只读数据就行，别在里面碰 UI、别调 {@code Minecraft.setScreen}。
 * 抛异常不影响对话，只会记一条日志当这个来源这轮没说话。</p>
 *
 * <p><b>全局唯一的是 {@link #id()}：</b>同一个 id 再注册会覆盖前一个（保持原来的位置）。
 * 每个来源只能被注册一次，想换内容就重新注册同一个 id。</p>
 */
public interface ContextSource {

    /**
     * 全局唯一的来源标识，别用空串。
     *
     * <p>建议带上模组名前缀（{@code "worldbox/world"}），省得两个模组撞 id。</p>
     */
    String id();

    /**
     * 这一轮要追加的文本。
     *
     * <p>在后台请求线程上调用，每轮一次；上下文类数据（坐标、血量、局势）在这里现取。</p>
     *
     * @param turn 这一轮的类型（普通对话 / 拍照轮）和玩家说的话
     * @return 要拼进系统提示词的一段话；{@code null} 或空白表示这轮不贡献
     */
    String textFor(ChatTurn turn);

    /**
     * 拍照时这一张对准了哪儿（可选）。
     *
     * <p>在<b>客户端线程</b>、按下快门那一刻调用一次。返回非 {@code null} 时它就是
     * 这一轮的 {@link PhotoAim}，优先于默认的「准星打到的方块」。
     * 玩法模组自己知道俯视沙盘的格子怎么换算成坐标，就实现这个；不实现返回 {@code null} 就行。</p>
     *
     * <p>抛异常按「没给」处理，不影响拍照。</p>
     */
    default PhotoAim aimForPhoto() {
        return null;
    }
}