package com.yumo233.yumoai.ui;

import java.util.List;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import com.yumo233.yumoai.YumoAiMod;

/**
 * 页面元素坐标 dump（只在调试时打开）。
 *
 * <p>为什么需要：页面是 AUI 自绘的，控件不在 {@code Screen} 的控件树里，
 * {@code GET /api/screen/ui} 永远是空的，脚手架 {@code POST /api/input/tap}
 * 要的是 GUI 缩放坐标 —— 想点某个按钮只能让页面自己把矩形说出来。
 * 打开方式（三选一）：环境变量 {@code YUMOAI_DEBUG_LAYOUT=1}、JVM 参数
 * {@code -Dyumoai.debugLayout=true}、或直接在游戏目录里放一个空文件
 * {@code yumoai-debug-layout.on}（客户端工作目录就是 {@code run/}，最省事）。
 * 每次面板 / 设置页绑上文档时打一行 {@code [yumoai-ai] 布局}，
 * 里面每个元素同时给「文档坐标矩形」和「可直接喂给 tap 的 GUI 中心坐标」。</p>
 *
 * <p>坐标换算：文档坐标系是物理像素（窗口像素），gui 坐标系是 GUI 缩放后的像素，
 * 两者用 {@link Document#guiToDocumentPosition(Position)} 的反向换算，
 * 所以日志里的 gui 数字和 {@code POST /api/input/tap} 的 x/y 是同一个口径。</p>
 */
final class YumoAiLayoutDump {

    /** 聊天的各种输入口，够定位发送按钮和输入框。 */
    static final List<String> CHAT_IDS = List.of("ya-log", "ya-input", "ya-send", "ya-close");

    /** 设置页里会被自动化点的控件。 */
    static final List<String> CONFIG_IDS = List.of(
            "ya-config-close", "ya-save", "ya-autostart", "ya-port",
            "ya-engine-start", "ya-engine-restart", "ya-engine-status", "ya-engine-model");

    private YumoAiLayoutDump() {
    }

    static boolean on() {
        // 开关三种写法都行：环境变量（要能传到客户端进程）、JVM 参数、或游戏目录里放个文件。
        // 文件那种最省事：客户端的工作目录就是 run/，touch 一下就能开、删了就关。
        String flag = System.getenv("YUMOAI_DEBUG_LAYOUT");
        if (flag != null && !flag.isEmpty() && !"0".equals(flag) && !"false".equalsIgnoreCase(flag)) {
            return true;
        }
        if (Boolean.getBoolean("yumoai.debugLayout")) {
            return true;
        }
        return new java.io.File("yumoai-debug-layout.on").isFile();
    }

    static void dump(String tag, Document doc, List<String> ids) {
        if (doc == null || !on()) {
            return;
        }
        StringBuilder sb = new StringBuilder("[yumoai-ai] 布局(").append(tag).append(")：");
        for (String id : ids) {
            Element element = doc.getElementById(id);
            if (element == null) {
                sb.append(' ').append(id).append("=缺 ");
                continue;
            }
            Element.DOMRect rect = element.getBoundingClientRect();
            if (rect == null) {
                sb.append(' ').append(id).append("=无矩形 ");
                continue;
            }
            double cx = (rect.x + rect.right) / 2.0;
            double cy = (rect.y + rect.bottom) / 2.0;
            Position gui = doc.documentToGuiPosition(new Position(cx, cy));
            sb.append(' ').append(id)
                    .append("[vis=").append(element.isVisible)
                    .append(",ptr=").append(element.isPointerEnabled)
                    .append(",dis=").append(element.isDisabled()).append(']')
                    .append("=(").append(fmt(rect.x)).append(',').append(fmt(rect.y))
                    .append(")-(").append(fmt(rect.right)).append(',').append(fmt(rect.bottom)).append(')')
                    .append(" gui=(").append(fmt(gui == null ? cx : gui.x))
                    .append(',').append(fmt(gui == null ? cy : gui.y)).append(')');
        }
        YumoAiMod.LOGGER.info(sb.toString());
    }

    /** 把一个元素描述成 {@code tag#id (x,y)-(x,y)}，给点击探测用。 */
    static String describe(Element element) {
        if (element == null) {
            return "无";
        }
        String id = element.id == null || element.id.isEmpty() ? "" : "#" + element.id;
        Element.DOMRect rect = element.getBoundingClientRect();
        String where = rect == null ? "无矩形"
                : "(" + fmt(rect.x) + "," + fmt(rect.y) + ")-(" + fmt(rect.right) + "," + fmt(rect.bottom) + ")";
        return element.tagName + id + " " + where;
    }

    private static String fmt(double value) {
        return Long.toString(Math.round(value));
    }
}
