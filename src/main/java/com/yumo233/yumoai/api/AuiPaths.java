package com.yumo233.yumoai.api;

/** AUI 页面路径常量。外部模组要定位 yumoai 的页面，只该从这里取。 */
public final class AuiPaths {

    /** HUD 页面逻辑路径（相对于 {@code <gameDir>/apricity/}）。 */
    public static final String HUD_PATH = "yumoai/ai/chat-hud.html";
    /** 聊天面板页面逻辑路径。 */
    public static final String SCREEN_PATH = "yumoai/ai/chat-screen.html";
    /** 设置页页面逻辑路径。 */
    public static final String CONFIG_PATH = "yumoai/ai/config.html";

    private AuiPaths() {
    }
}
