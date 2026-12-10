package com.yumo233.yumoai.client.photo;

import java.util.function.Consumer;

/**
 * 快门这一帧跨帧隐藏原版 HUD 的状态夹具。
 *
 * <p>截图读的是「已经画好的那一帧」，所以不能在截图函里临时改 {@code hideGui}：
 * 那时 HUD 的像素早就画进渲染目标了。必须在按下快门时就隐藏，等下一帧画完、截图读完再恢复。
 * 本类只管这段状态的开始和结束；取景阶段的帧不经过它，取景框照常画。</p>
 */
public final class ShutterHud {

    private final Consumer<Boolean> setHidden;
    private boolean originallyHidden;
    private boolean active;

    public ShutterHud(Consumer<Boolean> setHidden) {
        this.setHidden = setHidden;
    }

    /** 按下快门：记住玩家原来的设置，并开始隐藏原版 HUD。 */
    public void hideForShutter(boolean originallyHidden) {
        this.originallyHidden = originallyHidden;
        this.active = true;
        setHidden.accept(true);
    }

    /** 截图读完（含失败路径）恢复原值；没进入快门时什么都不做。返回本次是否真的恢复了。 */
    public boolean restore() {
        if (!active) {
            return false;
        }
        active = false;
        setHidden.accept(originallyHidden);
        return true;
    }

    /** 调试/门禁用：快门是否仍处在隐藏状态。 */
    public boolean active() {
        return active;
    }
}
