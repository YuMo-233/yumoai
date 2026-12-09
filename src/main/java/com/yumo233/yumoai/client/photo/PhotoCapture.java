package com.yumo233.yumoai.client.photo;

/**
 * 按快门：把「哪儿拍」和「怎么拍」隔开。
 *
 * <p>拍照流程只知道「要一张 PNG」，不知道它是从主渲染目标读的还是别处来的；
 * 真实现是 {@code YumoAi::captureScreenshotPng}。这样单测能塞一个假快门，
 * 验证空图会被换成一句人话而不是把 {@code null} 往上传。</p>
 *
 * <p>和 worldbox 那版的区别：那边模型没视觉投影就<b>不拍</b>（{@code NO_VISION}），
 * yumoai 这边改成「照拍，看不了图就走降级」——截图要落盘、聊天栏要显示照片气泡，
 * 所以快门这里不再过问视觉能力。</p>
 */
public final class PhotoCapture {

    /** 一张都没拍出来时给玩家看的话。 */
    public static final String EMPTY_SHOT = "截图没拍到，再试一次。";

    /** 取一张 PNG 的真正动作。 */
    @FunctionalInterface
    public interface Shooter {
        /** @return PNG 字节；拍不到返回 {@code null} 或空数组 */
        byte[] capture();
    }

    /**
     * 一次快门的结果。
     *
     * @param png     拍到的 PNG，失败为 {@code null}
     * @param problem 失败时给玩家看的一句话，成功为 {@code null}
     */
    public record Result(byte[] png, String problem) {
        /** 拍成了没有。 */
        public boolean ok() {
            return problem == null && png != null && png.length > 0;
        }
    }

    private final Shooter shooter;

    public PhotoCapture(Shooter shooter) {
        this.shooter = shooter;
    }

    /**
     * 按一次快门。
     *
     * <p>快门自己抛异常也当成没拍到 —— 拍照是玩家点出来的动作，不能因为截图失败把客户端带崩。</p>
     */
    public Result shoot() {
        byte[] png;
        try {
            png = shooter.capture();
        } catch (Throwable t) {
            return new Result(null, EMPTY_SHOT);
        }
        if (png == null || png.length == 0) {
            return new Result(null, EMPTY_SHOT);
        }
        return new Result(png, null);
    }
}
