package com.yumo233.yumoai.client.photo;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Item 198：快门期间藏原版 HUD，拍完必须恢复原值，没拍时不许乱动。 */
class ShutterHudTest {

    @Test
    @DisplayName("原本显示 HUD：快门时隐藏，拍完恢复显示")
    void restoresVisibleState() {
        AtomicBoolean hidden = new AtomicBoolean(false);
        ShutterHud hud = new ShutterHud(hidden::set);

        hud.hideForShutter(false);
        assertTrue(hidden.get(), "按下快门后 hideGui 必须是 true");
        assertTrue(hud.active());

        assertTrue(hud.restore(), "进入过快门，恢复应当发生");
        assertFalse(hidden.get(), "拍完必须恢复成原来的「显示」");
        assertFalse(hud.active());
    }

    @Test
    @DisplayName("原本已隐藏 HUD：拍完仍保持隐藏，不强行打开")
    void preservesHiddenState() {
        AtomicBoolean hidden = new AtomicBoolean(false);
        ShutterHud hud = new ShutterHud(hidden::set);

        hud.hideForShutter(true);
        hud.restore();

        assertTrue(hidden.get(), "拍完必须恢复成原来的「隐藏」");
    }

    @Test
    @DisplayName("没进入快门就退出模式：不能动玩家的 HUD 设置")
    void restoreWithoutShutterDoesNothing() {
        AtomicInteger writes = new AtomicInteger();
        ShutterHud hud = new ShutterHud(hidden -> writes.incrementAndGet());

        assertFalse(hud.restore());
        assertFalse(hud.active());
        assertTrue(writes.get() == 0, "恢复动作不能凭空写一次 hideGui");
    }

    @Test
    @DisplayName("连续两次快门：每次都从当次的原值恢复")
    void restoresLatestOriginalValue() {
        AtomicBoolean hidden = new AtomicBoolean(false);
        ShutterHud hud = new ShutterHud(hidden::set);

        hud.hideForShutter(false);
        hud.restore();
        hud.hideForShutter(true);
        assertTrue(hidden.get());
        hud.restore();
        assertTrue(hidden.get());
    }
}
