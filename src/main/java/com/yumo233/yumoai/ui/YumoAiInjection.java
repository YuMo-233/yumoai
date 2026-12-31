package com.yumo233.yumoai.ui;

import java.util.Locale;

import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.element.AbstractText;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.screen.ApricityScreen;
import com.yumo233.yumoai.YumoAiMod;

import net.minecraft.client.Minecraft;

/**
 * 把「外面塞进来的合成输入」翻译成 AUI 页面里的一次真实编辑 / 一次真实点击。
 *
 * <p>为什么需要这一层：界面是 AUI 自己用 HTML 画的，输入框和按钮都<b>不在</b>原版
 * {@code Screen} 的控件树里。所以</p>
 * <ul>
 *   <li>聊天页支持聚焦时的 {@code Screen#charTyped}，这里还可整段注入并主动聚焦；</li>
 *   <li>合成点击走 {@code Screen#mouseClicked} 也点不到——AUI 的点击链路只认真实光标
 *       （{@code Operation.onMouseDown} 用 {@code getMousePositionDirectly()} 取坐标，
 *       没有坐标入参），所以必须自己 hitTest + 自己派发 DOM 事件。</li>
 * </ul>
 *
 * <h2>两条硬约束</h2>
 * <ol>
 *   <li><b>灌字之前光标必须先落末尾。</b>{@code AbstractText.insertText} 里面是
 *       {@code value.substring(0, cursor)}，光标越界直接
 *       {@code StringIndexOutOfBoundsException} 把客户端崩掉。所以这里一律先用
 *       {@code setSelectionRange(MAX, MAX, "none")} 把 cursor clamp 到 {@code value.length()}。</li>
 *   <li><b>点击必须 mousedown + mouseup 连着同步派发。</b>AUI 的 click 事件是在 mouseup
 *       的后续处理里、用 {@code document.getPressedElement()} 合成的，中间插一个 tick 就会
 *       丢 pressedElement，监听器永远不响。</li>
 * </ol>
 *
 * <p>调用方（软依赖桥 {@code client.ScaffoldInputBridge}）保证已经在渲染线程上。</p>
 */
public final class YumoAiInjection {

    /** 页面里输入框的元素 id（见 {@code chat-screen.html}）。 */
    private static final String INPUT_ID = "ya-input";

    /** 沿父链找可交互元素时最多往上爬几层，防 DOM 有环。 */
    private static final int MAX_ROUTE_DEPTH = 32;

    /** 自身就代表「可以点」的标签。 */
    private static final String[] INTERACTIVE_TAGS = {
            "INPUT", "TEXTAREA", "BUTTON", "SELECT", "OPTION", "A", "LABEL", "SUMMARY"
    };

    /** 挂了这些监听器就算可交互（AUI 的点击只看这些类型）。 */
    private static final String[] POINTER_EVENTS = {
            "click", "mousedown", "mouseup", "pointerdown", "pointerup", "touchstart"
    };

    private YumoAiInjection() {
    }

    /**
     * 把一段文字打进当前聊天面板的输入框（追加在末尾，等价于用键盘敲进去）。
     *
     * @return 真的写进去了返回 {@code true}；面板没开 / 找不到输入框返回 {@code false}，
     *         让调用方自己走原路。
     */
    public static boolean injectText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread()) {
            // 防御：AUI 的一切 DOM 操作都只能在客户端线程做。
            YumoAiMod.LOGGER.warn("[yumoai] 注入文本不在客户端线程，已忽略。");
            return false;
        }
        Document doc = activeDocument();
        if (doc == null) {
            return false;
        }
        boolean memory = ChatMemoryPanel.isOpen(doc);
        Element element = memory ? doc.getFocusedElement() : doc.getElementById(INPUT_ID);
        if (memory && element != doc.getElementById(ChatMemoryPanel.SEARCH)
                && element != doc.getElementById(ChatMemoryPanel.EDITOR)) return false;
        if (!memory && !(element instanceof AbstractText)) {
            // 设置页这类没有 #ya-input 的页面，退到当前有焦点的输入框。
            element = doc.getFocusedElement();
        }
        if (!(element instanceof AbstractText editable) || !editable.canEditText()) {
            return false;
        }

        // 光标压到末尾：setSelectionRange 内部会 clamp，越界的 cursor 就此被救回来。
        editable.focus();
        editable.setSelectionRange(Integer.MAX_VALUE, Integer.MAX_VALUE, "none");

        boolean[] inserted = { false };
        Event.runTrustedAction(() -> {
            editable.insertText(text);
            inserted[0] = true;
        });
        // 再压一次：insertText 里 cursor += 长度，理论上已经在末尾，这里只是兜底。
        editable.setSelectionRange(Integer.MAX_VALUE, Integer.MAX_VALUE, "none");

        String value = editable.getValue();
        if (value != null && value.length() < text.length()) {
            // 输入框有 maxlength（默认 256），超了会被静默截断，留个痕方便排查。
            YumoAiMod.LOGGER.debug("[yumoai] 注入文本被输入框长度上限截断：写入 {} 字，框里 {} 字。",
                    text.length(), value.length());
        }
        return inserted[0];
    }

    /**
     * 在页面上做一次合成点击。
     *
     * @param guiX   GUI 缩放后的界面坐标（与 {@code Screen#mouseClicked} 同一套）
     * @param guiY   GUI 缩放后的界面坐标
     * @param button GLFW 的键号：0 左键 / 1 右键 / 2 中键
     * @return 命中了页面上的可交互元素并派发了事件返回 {@code true}；其余一律 {@code false}
     */
    public static boolean injectClick(double guiX, double guiY, int button) {
        if (button < 0 || button > 2) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread()) {
            YumoAiMod.LOGGER.warn("[yumoai] 注入点击不在客户端线程，已忽略。");
            return false;
        }
        Document doc = activeDocument();
        if (doc == null) {
            return false;
        }

        Position gui = new Position(guiX, guiY);
        YumoAiUi.beforePointerDown();
        Position docPoint = doc.guiToDocumentPosition(gui);
        Element target = doc.hitTest(docPoint);
        boolean interactive = target != null && isInteractive(target);
        if (YumoAiLayoutDump.on()) {
            // 只在调试开关打开时打：用来查「为什么这个按钮点不到」。
            YumoAiMod.LOGGER.info("[yumoai-ai] 点击探测 gui=({}, {}) doc=({}, {}) 命中={} 可交互={}",
                    guiX, guiY, docPoint == null ? "?" : Math.round(docPoint.x),
                    docPoint == null ? "?" : Math.round(docPoint.y),
                    YumoAiLayoutDump.describe(target), interactive);
        }
        if (!interactive) {
            return false;
        }

        // 成对派发，中间不能插入任何 tick：click 是在 mouseup 的后续处理里合成的。
        // readEnvironmentState=false —— 别把玩家此刻按着的修饰键带进来。
        // 坐标给 GUI 坐标，AUI 自己按 viewport 换算（adaptToDocumentViewport）。
        MouseEvent down = new MouseEvent("mousedown", gui, button, false);
        down.setTrusted(true);
        MouseEvent.tiggerEvent(down, doc);

        MouseEvent up = new MouseEvent("mouseup", gui, button, false);
        up.setTrusted(true);
        MouseEvent.tiggerEvent(up, doc);

        return true;
    }

    /**
     * 当前该操作的文档：谁开着就用谁的。
     *
     * <p>聊天面板和设置页都是 {@link ApricityScreen} 的子类，各自持有一张文档，
     * 所以这里直接问当前的 {@code Screen}，而不是写死聊天面板 —— 否则设置页上的
     * 按钮（比如「重启引擎」）在自动化下一律点不到。</p>
     */
    private static Document activeDocument() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.screen instanceof ApricityScreen screen) {
            Document doc = screen.getLinkedDocument();
            if (doc != null && doc.isActive()) {
                return doc;
            }
        }
        return YumoAiUi.currentChatDocument();
    }

    /**
     * 从这个元素本身沿父链往上找：只要有一层算「可交互」就认。
     *
     * <p>hitTest 命中的常常是按钮里的文字层，点它的效果和点按钮一样——
     * AUI 的 {@code Event.tiggerEvent} 会把事件沿 route 冒泡上去，所以只要链上有可交互元素就行。</p>
     */
    private static boolean isInteractive(Element target) {
        Element current = target;
        for (int depth = 0; current != null && depth < MAX_ROUTE_DEPTH; depth++) {
            String tag = current.tagName == null ? "" : current.tagName.toUpperCase(Locale.ROOT);
            for (String candidate : INTERACTIVE_TAGS) {
                if (candidate.equals(tag)) {
                    return true;
                }
            }
            if (hasPointerListener(current)) {
                return true;
            }
            if (current instanceof AbstractText text && text.canEditText()) {
                return true;
            }
            current = current.parentElement;
        }
        return false;
    }

    /** 这个元素自己身上有没有挂非内部的指针类监听器（yumoai 给 {@code #ya-send} 挂的就是 click）。 */
    private static boolean hasPointerListener(Element element) {
        try {
            var listeners = element.EventListener;
            if (listeners == null || listeners.isEmpty()) {
                return false;
            }
            for (Event.ListenerRecord record : listeners) {
                if (record == null || record.internal()) {
                    continue;
                }
                String type = record.type();
                for (String candidate : POINTER_EVENTS) {
                    if (candidate.equals(type)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 拿不到监听器列表就当没有，不影响别的判定。
        }
        return false;
    }
}
