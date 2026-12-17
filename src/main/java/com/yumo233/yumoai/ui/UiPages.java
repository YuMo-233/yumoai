package com.yumo233.yumoai.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.loader.ClientLoader;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.core.YumoAiRuntime;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/**
 * 面板 / 设置页的开闭、页面资源就绪，以及界面创建的客户端线程切换。
 *
 * <p>由 {@link YumoAiUi} 的公开静态方法委托调用。</p>
 */
final class UiPages {

    private UiPages() {
    }

    /** 页面资源是否已经落盘并让 AUI 重扫过。首次 tick 做一次。 */
    static boolean pagesReady;
    /** 当前打开的聊天面板；没开时为 null。 */
    static YumoAiUi.ChatScreen chatScreen;

    /** 首次 tick 调用：把 jar 里的页面同步出去并重载一次，只做一次。 */
    static void ensurePagesOnce() {
        if (!pagesReady) {
            pagesReady = true;
            ensurePages();
        }
    }

    /** 由 {@link YumoAiUi#ensurePages()} 委托；供外部显式触发同步。 */
    public static void ensurePages() {
        try {
            if (YumoAiRuntime.extractPages()) {
                ClientLoader.reloadResources();
                YumoAiMod.LOGGER.info("[yumoai-ai] 页面资源已更新到 {}，AUI 已重载", YumoAiRuntime.pagesDir());
            }
        } catch (Throwable t) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 解压 / 重载页面资源失败：{}", t.toString());
        }
    }

    /**
     * 无条件让 AUI 重扫页面资源（已打开的 HUD / 面板会按新样式重建 DOM）。
     *
     * <p>和 {@link #ensurePages()} 的区别：这里不做 jar → 运行目录的同步、不看有没有文件变化，
     * 直接调 {@code ClientLoader.reloadResources()}；给 {@code YumoAiTheme} 写完 theme.css 后用。</p>
     */
    public static void reloadPages() {
        Minecraft mc = Minecraft.getInstance();
        Runnable reload = () -> {
            try {
                ClientLoader.reloadResources();
            } catch (Throwable t) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] 重载页面资源失败：{}", t.toString());
            }
        };
        if (mc == null) {
            reload.run();
        } else {
            runOnClientThread(mc, reload);
        }
    }

    /** 记录 / 清空当前聊天面板引用（登出时清 null）。 */
    static void setChatScreen(YumoAiUi.ChatScreen screen) {
        chatScreen = screen;
    }

    /** 打开聊天面板（V 键 / {@code /yumoai on} / {@code YumoAi.openChatScreen()}）。 */
    public static void openChat() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        // 引擎被空闲自动停过：一按 V 就顺手重新拉起，别等打字发出去才转圈。
        YumoAiRuntime.wakeIfIdleStopped();
        runOnClientThread(mc, () -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.screen instanceof YumoAiUi.ChatScreen) {
                return;
            }
            chatScreen = new YumoAiUi.ChatScreen();
            client.setScreen(chatScreen);
        });
    }

    /** 关掉聊天面板（如果开着）。 */
    public static void closeChat() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            Minecraft client = Minecraft.getInstance();
            if (client != null && client.screen instanceof YumoAiUi.ChatScreen screen) {
                screen.onClose();
            }
        });
    }

    /** 面板是不是开着。 */
    public static boolean isChatOpen() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.screen instanceof YumoAiUi.ChatScreen;
    }

    /** 打开设置页；{@code parent} 是关掉后要回去的界面（可以是 null）。 */
    public static void openConfigScreen(Screen parent) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            Minecraft client = Minecraft.getInstance();
            if (client == null) {
                return;
            }
            try {
                YumoAiConfigScreen screen = new YumoAiConfigScreen(parent);
                client.setScreen(screen);
            } catch (Throwable t) {
                // 兜底：AUI 建页面失败时别把半初始化的界面留在 mc.screen 上 ——
                // 那种界面 minecraft 字段是空的，下一帧叙述回调直接 NPE 崩客户端。
                YumoAiMod.LOGGER.error("[yumoai-ai] 打开设置页失败", t);
                if (client.screen instanceof YumoAiConfigScreen) {
                    client.setScreen(parent);
                }
            }
        });
    }

    /** 从指令里打开设置页：关掉直接回游戏，不需要回某个界面。 */
    public static void openConfig() {
        openConfigScreen(null);
    }

    /**
     * 保证界面创建跑在客户端主线程（也就是渲染线程）上。
     *
     * <p>界面这一层会碰 {@code RenderSystem} 和 AUI 的文档 / 字体，一旦从别的线程
     * 建界面，会抛 {@code IllegalStateException: Rendersystem called from wrong thread}，
     * 界面停在半初始化状态，下一帧 {@code GameRenderer.render} 里的叙述回调拿到
     * {@code minecraft == null} 直接把客户端崩掉。调用方可能是脚手架的命令通道、
     * 别的模组的网络线程，或者别的模组的 tick，所以这里统一兜一层。</p>
     *
     * <p>已经在客户端主线程时直接执行，不额外多等一帧 —— V 键那条路行为不变。</p>
     */
    static void runOnClientThread(Minecraft mc, Runnable action) {
        if (mc.isSameThread()) {
            action.run();
        } else {
            mc.execute(action);
        }
    }

    /** 语音识别完成后把文字填进聊天输入框；玩家确认或修改后按 Enter 走原来的发送路径。 */
    public static void submitVoiceText(String text) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            Document doc = ChatTranscriptView.chatDoc();
            if (doc != null) {
                Element input = doc.getElementById("ya-input");
                if (input != null) {
                    String existing = input.getValue();
                    String base = existing == null ? "" : existing;
                    String merged = base.isEmpty() ? clean : base + clean;
                    input.setValue(merged);
                    if (input instanceof com.sighs.apricityui.element.AbstractText t) {
                        t.setSelectionRange(merged.length(), merged.length(), "none");
                    }
                    ChatSessionController.draftInput = merged;
                    ChatSessionController.statusText = "语音识别完成，确认或修改后按 Enter 发送。";
                    ChatTranscriptView.setStatus(doc, ChatSessionController.statusText);
                    return;
                }
            }
            String current = ChatSessionController.draftInput == null ? "" : ChatSessionController.draftInput;
            ChatSessionController.draftInput = current.isEmpty() ? clean : current + clean;
            ChatSessionController.statusText = "语音识别完成，确认或修改后按 Enter 发送。";
            chatScreen = new YumoAiUi.ChatScreen();
            mc.setScreen(chatScreen);
        });
    }

    /** 语音输入的中文提示（模型缺失、录音失败等）：面板开着就写状态栏，没开就打开面板显示。 */
    public static void showVoiceMessage(String message) {
        String text = message == null ? "" : message;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        runOnClientThread(mc, () -> {
            ChatSessionController.statusText = text;
            Document doc = ChatTranscriptView.chatDoc();
            if (doc != null) {
                ChatTranscriptView.setStatus(doc, text);
                return;
            }
            chatScreen = new YumoAiUi.ChatScreen();
            mc.setScreen(chatScreen);
        });
    }
}
