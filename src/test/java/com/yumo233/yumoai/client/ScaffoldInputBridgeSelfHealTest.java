package com.yumo233.yumoai.client;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.aiscaffold.client.InjectionHooks;
import java.net.URL;
import java.net.URLClassLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 输入桥自愈：{@code InjectionHooks} 是单槽位，被别的模组（worldbox 对局设置页）顶掉后，
 * 只要聊天面板在前台，{@link ScaffoldInputBridge#tick()} 就要把我们的处理器重新注册回去。
 *
 * <p>测试 classpath 上有一份同 FQN 的假 {@code com.yumo233.aiscaffold.client.InjectionHooks}，
 * 反射路径整条是真的，只有「面板在不在前台」用 {@link ScaffoldInputBridge#chatForegroundProbe}
 * 注入假实现，不碰 Minecraft。</p>
 */
class ScaffoldInputBridgeSelfHealTest {

    private static final String OUR_HANDLER_NAME = "YumoAiScaffoldBridgeHandler";

    @BeforeEach
    void setUp() {
        ScaffoldInputBridge.resetForTest();
        InjectionHooks.reset();
    }

    @AfterEach
    void tearDown() {
        ScaffoldInputBridge.resetForTest();
        InjectionHooks.reset();
    }

    @Test
    @DisplayName("被顶掉后聊天面板在前台 → 自动重新注册我们的处理器")
    void reRegistersWhenChatPanelInForeground() {
        assertTrue(ScaffoldInputBridge.install(ScaffoldInputBridge.class.getClassLoader()), "假脚手架在场，挂接应成功");
        assertEquals(OUR_HANDLER_NAME, InjectionHooks.handler().toString(), "首次挂接后槽位里应是我们");

        // worldbox 设置页开页：整个槽位被它顶掉。
        InjectionHooks.Handler foreign = InjectionHooks.registerForeign();
        assertSame(foreign, InjectionHooks.handler(), "假设置页应已占住槽位");

        // 聊天面板在前台，客户端 tick 一拍。
        ScaffoldInputBridge.chatForegroundProbe = () -> true;
        ScaffoldInputBridge.tick();

        assertNotSame(foreign, InjectionHooks.handler(), "被顶掉后应重新注册我们的处理器");
        assertEquals(OUR_HANDLER_NAME, InjectionHooks.handler().toString(), "槽位里应重新变回我们");
        assertEquals(3, InjectionHooks.REGISTERED.size(), "注册记录：我们 → 设置页 → 我们");
    }

    @Test
    @DisplayName("聊天面板不在前台 → 别人的处理器保持不动")
    void leavesForeignHandlerAloneWhenChatPanelNotInForeground() {
        assertTrue(ScaffoldInputBridge.install(ScaffoldInputBridge.class.getClassLoader()));

        InjectionHooks.Handler foreign = InjectionHooks.registerForeign();

        // 面板不在前台（比如正开着设置页），连跑 40 tick 也不许抢槽位。
        ScaffoldInputBridge.chatForegroundProbe = () -> false;
        for (int i = 0; i < 40; i++) {
            ScaffoldInputBridge.tick();
        }

        assertSame(foreign, InjectionHooks.handler(), "面板不在前台时，别人的处理器必须原样保留");
        assertEquals(2, InjectionHooks.REGISTERED.size(), "除了首次挂接和设置页注册，不应再有注册动作");
    }

    @Test
    @DisplayName("没装脚手架（类找不到）→ 挂接和自愈都不抛异常")
    void doesNotThrowWhenScaffoldMissing() throws Exception {
        try (URLClassLoader emptyLoader = new URLClassLoader(new URL[0], ClassLoader.getPlatformClassLoader())) {
            assertDoesNotThrow(() -> assertFalse(ScaffoldInputBridge.install(emptyLoader), "类找不到时挂接应安静失败"));
        }
        // 挂接失败后 tick 什么都不做，更不能抛。
        assertDoesNotThrow(ScaffoldInputBridge::tick);
        // 没装脚手架时连 ModList 都没有，arm() 也必须安静退出。
        assertDoesNotThrow(ScaffoldInputBridge::arm);
    }
}
