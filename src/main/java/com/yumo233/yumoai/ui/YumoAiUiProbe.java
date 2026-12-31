package com.yumo233.yumoai.ui;

import java.util.List;
import java.util.Locale;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.style.Text;
import com.sighs.apricityui.viewport.ApricityViewport;
import com.yumo233.yumoai.YumoAiMod;

import net.minecraft.client.Minecraft;

/**
 * AUI 页面视口 / 元素矩形的只读探针，给界面缩放门禁（item 117 / G16、G17）取证用。
 *
 * <p>指令入口：{@code /yumoai uirects}。每行都带 {@code [yumoai-ai] uirects} 前缀写进客户端日志
 * （{@code run/logs/latest.log}），门禁脚本直接 grep；聊天框只回一句「写进日志了」，
 * 免得把一屏数据糊到玩家脸上。</p>
 *
 * <p>输出口径：矩形来自 {@code Element#getBoundingClientRect()}，单位是文档 CSS px；
 * mode=gui 下 1 CSS px = 1 个 GUI px，所以和 {@code getGuiScaledWidth/Height} 是同一套坐标。
 * {@code insideViewport} / {@code insidePanel} 是探针自己算的越界判定，门禁只看这两个布尔。</p>
 *
 * <p>只读：不动 DOM、不改样式、不触发重排（{@code getBoundingClientRect} 会按需算几何，
 * 这是 AUI 自己的查询路径）。</p>
 */
final class YumoAiUiProbe {

    private static final String PREFIX = "[yumoai-ai] uirects";

    /** 自动打印的间隔（tick）：只在 {@link #autoOn()} 打开时走，2 秒一条够门禁抓。 */
    private static final int AUTO_INTERVAL_TICKS = 40;

    /** 开关重读的间隔（tick）：100 tick = 5 秒，删文件 / 改环境变量很快能生效。 */
    private static final int AUTO_CHECK_INTERVAL_TICKS = 100;

    private static int autoTicker;
    private static int autoCheckTicker;
    private static boolean autoEnabled;

    /** 聊天页要量的东西：面板、日志、状态行、输入行、输入框、拍照键、发送按钮、关闭按钮。 */
    private static final List<String> CHAT_SELECTORS = List.of(
            ".ya-panel", "#ya-log", "#ya-status", ".ya-input-row", "#ya-input", "#ya-send", "#ya-close",
            // 拍照键：云端场景要点它的矩形中心，也顺带验证它没被压成两行。
            "#ya-photo", "#ya-voice",
            // 工具记录行：只要有一条就能量；没有记录时 state=absent（门禁得先跑过工具调用）。
            "#ya-log .ya-tool",
            // 空历史引导语：G-TINY-06 要量它有没有被日志区的 overflow-x 裁掉（w ≤ 面板 w - 12）。
            "#ya-log .ya-empty");

    /** 设置页：面板、滚动区、底部条、底部状态、保存、关闭。 */
    private static final List<String> CONFIG_SELECTORS = List.of(
            ".ya-config-panel", ".ya-config-scroll", ".ya-config-footer",
            "#ya-config-status", "#ya-save", "#ya-config-close");

    /** HUD：面板、日志区、提示行。 */
    private static final List<String> HUD_SELECTORS = List.of(
            ".ya-hud-panel", "#ya-hud-log", "#ya-hud-hint");

    /** 计划确认卡片：只有 /yumoai plandemo 或模型真交计划时才出现，出现时也得守 360×250 的面板。 */
    private static final List<String> PLAN_SELECTORS = List.of(
            "#ya-plan", "#ya-plan-summary", "#ya-plan-steps", "#ya-plan-state", "#ya-plan-risk");

    /** 计划详情页：状态、摘要、节点链、风险、三个决定按钮。 */
    private static final List<String> DETAIL_SELECTORS = List.of(
            ".ya-detail-panel", "#ya-detail-close", "#ya-detail-status", "#ya-detail-summary",
            "#ya-detail-chain", "#ya-detail-risk", "#ya-detail-cancel", "#ya-detail-revise", "#ya-detail-exec");

    private YumoAiUiProbe() {
    }

    /** 打一份当前所有 AUI 页面的视口 / 矩形。渲染线程外调用会自动转回渲染线程。 */
    static void dump() {        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        if (!mc.isSameThread()) {
            mc.execute(YumoAiUiProbe::dump);
            return;
        }
        try {
            dumpNow(mc);
        } catch (Throwable t) {
            // 探针不能把客户端搞崩：出异常就打一行，门禁判失败即可。
            YumoAiMod.LOGGER.warn(PREFIX + " failed=" + t, t);
        }
    }

    /** 每 tick 由 {@link YumoAiUi} 调：开关打开时每 {@link #AUTO_INTERVAL_TICKS} tick 打一份。 */
    static void tickAuto() {
        // 开关每 AUTO_CHECK_INTERVAL_TICKS 个 tick 重读一次：删了文件、加了环境变量都能生效，
        // 又不用每 tick 做一次磁盘探测。
        if (++autoCheckTicker >= AUTO_CHECK_INTERVAL_TICKS) {
            autoCheckTicker = 0;
            autoEnabled = autoOn();
        }
        if (!autoEnabled) {
            return;
        }
        if (++autoTicker >= AUTO_INTERVAL_TICKS) {
            autoTicker = 0;
            dump();
        }
    }

    /**
     * 自动打印开关：和布局 dump 一样支持三种写法 —— 环境变量 {@code YUMOAI_DEBUG_UIRECTS=1}、
     * JVM 参数 {@code -Dyumoai.debugUirects=true}、或游戏目录（run/）里放个空文件
     * {@code yumoai-debug-uirects.on}。
     *
     * <p>为什么要有这条：聊天页的文档只在面板开着时存在，门禁抓矩形得趁面板没关；
     * 文件开关只要在 run/ 里 touch 一下，重启客户端就生效，比在开着面板时敲指令稳。</p>
     */
    static boolean autoOn() {
        String flag = System.getenv("YUMOAI_DEBUG_UIRECTS");
        if (flag != null && !flag.isEmpty() && !"0".equals(flag) && !"false".equalsIgnoreCase(flag)) {
            return true;
        }
        if (Boolean.getBoolean("yumoai.debugUirects")) {
            return true;
        }
        return new java.io.File("yumoai-debug-uirects.on").isFile();
    }

    private static void dumpNow(Minecraft mc) {
        int guiScale = Math.max(1, (int) Math.round(mc.getWindow().getGuiScale()));
        int guiWidth = mc.getWindow().getGuiScaledWidth();
        int guiHeight = mc.getWindow().getGuiScaledHeight();
        YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                "%s window=%dx%d guiScale=%d gui=%dx%d",
                PREFIX,
                mc.getWindow().getScreenWidth(),
                mc.getWindow().getScreenHeight(),
                guiScale,
                guiWidth,
                guiHeight));

        dumpPage(YumoAiUi.HUD_PATH, HUD_SELECTORS, ".ya-hud-panel", guiWidth, guiHeight);
        dumpPage(YumoAiUi.SCREEN_PATH, CHAT_SELECTORS, ".ya-panel", guiWidth, guiHeight);
        dumpPage(YumoAiUi.CONFIG_PATH, CONFIG_SELECTORS, ".ya-config-panel", guiWidth, guiHeight);
        dumpPageButtons(YumoAiUi.CONFIG_PATH, ".ya-config-panel", guiWidth, guiHeight);
        dumpPage(YumoAiUi.SCREEN_PATH, PLAN_SELECTORS, ".ya-panel", guiWidth, guiHeight);
        dumpPage(PlanDetailScreen.PATH, DETAIL_SELECTORS, ".ya-detail-panel", guiWidth, guiHeight);
        for (Document doc : Document.get(YumoAiUi.SCREEN_PATH)) {
            if (doc != null && !doc.isDisposed()) {
                emitChatStack(doc, YumoAiUi.SCREEN_PATH);
                emitChatBubbleCounts(doc, YumoAiUi.SCREEN_PATH);
                emitChatFocus(doc, YumoAiUi.SCREEN_PATH);
            }
        }
    }

    /**
     * 输入条焦点态的实测读数（Item 187 绿框取证，G-AICORE-67）。
     *
     * <p>为什么要在探针里读：主题 {@code .ore-theme .form-input:focus}（ore.css:462-467）会给
     * 输入框自己画一圈 2px 直角 outline；我们在 chat.css 里改成「输入框 outline:none + 焦点圈画在
     * 胶囊 .ya-input-row:focus-within 上」。改完到底生不生效、圈是不是真的跟着 16px 圆角走，
     * 只有读运行时算出来的样式才算数——CSS 文本断言证明不了伪类命中，也证明不了 outline 的半径。</p>
     *
     * <p>数值全部取自 AUI 自己的绘制口径：{@code Box.outline}（Rect.drawOutline 就是按它画的）、
     * {@code Box.getBorderTopSide()}（边框色）与 {@code Box.getCalculatedRadii}（圆角，[左上H,左上V,
     * 右上H,右上V,右下H,右下V,左下H,左下V]）。{@code focused} 是文档当前焦点元素 id，
     * 门禁靠它确认「这次读数是在输入框真的获得焦点时取的」，没焦点时红得有道理。</p>
     */
    private static void emitChatFocus(Document doc, String path) {
        Element input = doc.querySelector("#ya-input");
        Element row = doc.querySelector(".ya-input-row");
        if (input == null || row == null) {
            YumoAiMod.LOGGER.info(PREFIX + " uifocus doc=" + path + " state=incomplete");
            return;
        }
        Element focused = doc.getFocusedElement();
        String focusedId = focused == null ? "none"
                : (focused.id == null || focused.id.isEmpty() ? focused.tagName : focused.id);
        Box.Outline inputOutline = Box.of(input).outline;
        Box rowBox = Box.of(row);
        Box.Outline rowOutline = rowBox.outline;
        Box.SideBorder rowBorder = rowBox.getBorderTopSide();
        Element.DOMRect rowRect = row.getBoundingClientRect();
        float[] radii = rowRect == null ? new float[8]
                : rowBox.getCalculatedRadii((float) rowRect.width, (float) rowRect.height);

        YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                "%s uifocus doc=%s focused=%s "
                        + "inputOutlineW=%.1f inputOutlineColor=%s "
                        + "rowOutlineW=%.1f rowOutlineColor=%s rowOutlineOffset=%.1f "
                        + "rowBorderW=%.1f rowBorderColor=%s "
                        + "rowRadius=%.1f,%.1f,%.1f,%.1f rowRect=%s",
                PREFIX, path, focusedId,
                inputOutline.width(), inputOutline.isVisible() ? hex(inputOutline.color()) : "none",
                rowOutline.width(), rowOutline.isVisible() ? hex(rowOutline.color()) : "none",
                rowOutline.offset(),
                rowBorder.size(), rowBorder.color().toHexString(),
                radii[0], radii[2], radii[4], radii[6],
                rectText(row)));
    }

    /**
     * 气泡 / 工具块计数与代表性矩形（G-AICORE-61 取证），外加「文字有没有出框」（G-AICORE-65）。
     *
     * <p>为什么要单独一行：{@link #dumpPage} 每个选择器只取第一个元素，数不出「几条消息几个气泡」，
     * 也看不出 AI 气泡到底有没有。这里一次数全，并挑玩家气泡、AI 气泡、第一个工具块各量一份矩形，
     * 门禁可以判「气泡数 = 消息数」「AI 气泡有正尺寸」「气泡没越出日志区」。</p>
     *
     * <p>光量元素矩形不够：Item 187 的毛病是气泡盒子在界内、<b>文字</b>却按整行宽折到盒子外面去了，
     * 元素矩形永远 insideLog=true。所以这里再按 AUI 自己的折行结果（{@code Text.wrap}）逐行量宽，
     * 跟气泡内容宽比：{@code textInside} 判「每行文字都没超出气泡内边界」，
     * {@code noClip} 判「折出来的行数没被气泡高度截掉」（截掉 = 文字写不全）。</p>
     */
    private static void emitChatBubbleCounts(Document doc, String path) {
        List<Element> rows = doc.querySelectorAll("#ya-log .ya-row");
        List<Element> selfRows = doc.querySelectorAll("#ya-log .ya-self");
        List<Element> otherRows = doc.querySelectorAll("#ya-log .ya-other");
        List<Element> bubbles = doc.querySelectorAll("#ya-log .ya-bubble");
        List<Element> tools = doc.querySelectorAll("#ya-log .ya-tool");
        Element log = doc.querySelector("#ya-log");
        Element logRectOwner = log;
        Element.DOMRect logRect = logRectOwner == null ? null : logRectOwner.getBoundingClientRect();
        Element aiBubble = doc.querySelector("#ya-log .ya-row.ya-other .ya-bubble");
        Element playerBubble = doc.querySelector("#ya-log .ya-row.ya-self .ya-bubble");
        Element toolBlock = doc.querySelector("#ya-log .ya-tool");

        boolean insideLog = true;
        if (logRect != null) {
            for (Element bubble : bubbles) {
                Element.DOMRect r = bubble.getBoundingClientRect();
                if (r == null) {
                    continue;
                }
                if (r.x < logRect.x - 0.5d || r.right > logRect.right + 0.5d) {
                    insideLog = false;
                    break;
                }
            }
        }
        boolean toolInside = true;
        if (logRect != null) {
            for (Element block : tools) {
                Element.DOMRect r = block.getBoundingClientRect();
                if (r != null && (r.x < logRect.x - 0.5d || r.right > logRect.right + 0.5d)) {
                    toolInside = false;
                    break;
                }
            }
        }

        // 文字自己有没有出框：照片气泡里的字在 caption 上，别拿 <img> 量。
        boolean textInside = true;
        boolean noClip = true;
        String worst = "none";
        double worstOverhang = 0;
        for (Element bubble : bubbles) {
            TextFit fit = textFit(bubble);
            if (fit == null) {
                continue;
            }
            if (fit.overhang() > 0.5d) {
                textInside = false;
                if (fit.overhang() > worstOverhang) {
                    worstOverhang = fit.overhang();
                    worst = "bubble@" + rectText(bubble) + ":" + Math.round(fit.overhang());
                }
            }
            if (fit.clipped()) {
                noClip = false;
            }
        }
        boolean toolTextInside = true;
        boolean toolNoClip = true;
        for (Element block : tools) {
            for (String sel : List.of(".ya-tool-label", ".ya-tool-result")) {
                List<Element> parts = block.querySelectorAll(sel);
                for (Element part : parts) {
                    TextFit fit = textFit(part);
                    if (fit != null && fit.overhang() > 0.5d) {
                        toolTextInside = false;
                    }
                    if (fit != null && fit.clipped()) {
                        toolNoClip = false;
                    }
                }
            }
        }

        YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                "%s uibubbles doc=%s rows=%d self=%d other=%d bubbles=%d tools=%d "
                        + "playerBubble=%s aiBubble=%s toolBlock=%s insideLog=%b toolInside=%b "
                        + "textInside=%b noClip=%b toolTextInside=%b toolNoClip=%b worstText=%s",
                PREFIX, path, rows.size(), selfRows.size(), otherRows.size(), bubbles.size(), tools.size(),
                rectText(playerBubble), rectText(aiBubble), rectText(toolBlock), insideLog, toolInside,
                textInside, noClip, toolTextInside, toolNoClip, worst));
    }

    /** 一个元素里文字折行后的实测结果：最宽一行超出内容框多少、行数有没有被高度截掉。 */
    private record TextFit(double overhang, boolean clipped, int wrappedLines, int visibleLines) {
    }

    /** ARGB 整数读成 {@code #AARRGGBB}（{@code Box.Outline.color()} / {@code SideBorder.color()} 的原始值）。 */
    private static String hex(int argb) {
        return String.format(Locale.ROOT, "#%08X", argb);
    }

    /**
     * 按 AUI 自己的折行结果算「文字出没出框」。
     *
     * <p>{@code Text.wrap(element)} 跟渲染时走同一个 {@code Text.resolveWrapWidth}，
     * 所以它折出来的行就是画到屏幕上的行；逐行量宽跟 {@code Box.innerSize().width()} 比即可。
     * 反过来，如果折行宽取错了（比如只给了 max-width），这里的 overhang 会直接变成正数。</p>
     *
     * <p>{@code visibleLines} 来自 {@code resolveRenderedLines}，它按元素内容高截断行数；
     * 比 {@code wrappedLines} 少就说明有字被裁掉了。</p>
     */
    private static TextFit textFit(Element element) {
        if (element == null) {
            return null;
        }
        Text text = Text.of(element);
        if (text == null || text.content == null || text.content.isEmpty()) {
            return null;
        }
        Box box = Box.of(element);
        double contentWidth = box.innerSize().width();
        double contentHeight = box.innerSize().height();
        if (contentWidth <= 0) {
            return null;
        }
        Text.WrappedText wrapped = Text.wrap(element, text);
        double widest = 0;
        for (String line : wrapped.lines()) {
            widest = Math.max(widest, Text.measureLine(text, line));
        }
        int wrappedLines = wrapped.lines().size();
        List<String> visible = element.resolveRenderedLines(text, contentWidth, contentHeight);
        return new TextFit(widest - contentWidth, visible.size() < wrappedLines, wrappedLines, visible.size());
    }

    /** 矩形读成 {@code x,y,w,h}；元素不在场就写 {@code none}。 */
    private static String rectText(Element element) {
        if (element == null) {
            return "none";
        }
        Element.DOMRect r = element.getBoundingClientRect();
        if (r == null) {
            return "none";
        }
        return Math.round(r.x) + "," + Math.round(r.y) + "," + Math.round(r.width) + "," + Math.round(r.height);
    }

    /**
     * 聊天页的纵向叠放自检（item 117 复核缺陷的运行时判据，117-G25）。
     *
     * <p>为什么要在探针里算这一行：状态行和日志最后一行「叠在一起」的截图肉眼分不清是
     * 布局真的重叠，还是别的图层透上来的。矩形本身能算清楚——日志底 ≤ 卡片顶 ≤ 卡片底 ≤
     * 状态行顶 ≤ 状态行底 ≤ 输入行顶，并且四块都在面板里、都在视口里。这一行只做加减法，
     * 不碰 DOM，门禁 grep {@code noOverlap=true}。</p>
     *
     * <p>形态类会把某些块 {@code display:none}（{@code form-modal-tiny} 收状态行与计划卡），
     * 这时它们的矩形是零高零宽的假矩形，直接参与比较会把 {@code noOverlap} 算成 false。
     * 所以先按「零面积 = 不在场」过滤，只把真在场的块串起来比较。</p>
     */
    private static void emitChatStack(Document doc, String path) {
        Element.DOMRect log = shown(rectOf(doc, "#ya-log"));
        Element.DOMRect plan = shown(rectOf(doc, "#ya-plan"));
        Element.DOMRect status = shown(rectOf(doc, "#ya-status"));
        Element.DOMRect input = shown(rectOf(doc, ".ya-input-row"));
        Element.DOMRect outer = shown(rectOf(doc, ".ya-panel"));
        if (log == null) {
            YumoAiMod.LOGGER.info(PREFIX + " uistack doc=" + path + " state=incomplete");
            return;
        }
        boolean planShown = plan != null;
        // 在场块按纵向顺序排：日志 → 计划卡 → 状态行 → 输入行；缺的跳过。
        java.util.List<Element.DOMRect> stack = new java.util.ArrayList<>();
        stack.add(log);
        if (plan != null) {
            stack.add(plan);
        }
        if (status != null) {
            stack.add(status);
        }
        if (input != null) {
            stack.add(input);
        }
        boolean noOverlap = true;
        for (int i = 1; i < stack.size(); i++) {
            if (stack.get(i - 1).bottom > stack.get(i).y + 0.5d) {
                noOverlap = false;
                break;
            }
        }
        boolean insidePanel = true;
        if (outer != null) {
            Element.DOMRect last = stack.get(stack.size() - 1);
            insidePanel = log.y >= outer.y - 0.5d && last.bottom <= outer.bottom + 0.5d;
        }
        YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                "%s uistack doc=%s planShown=%b log=%s plan=%s status=%s input=%s noOverlap=%b insidePanel=%b",
                PREFIX,
                path,
                planShown,
                band(log),
                band(plan),
                band(status),
                band(input),
                noOverlap,
                insidePanel));
    }

    /** 零面积矩形（元素 {@code display:none} 时的产物）按「不在场」处理，返回 null。 */
    private static Element.DOMRect shown(Element.DOMRect rect) {
        if (rect == null || rect.width <= 0.5d || rect.height <= 0.5d) {
            return null;
        }
        return rect;
    }

    private static Element.DOMRect rectOf(Document doc, String selector) {
        Element element = doc.querySelector(selector);
        return element == null ? null : element.getBoundingClientRect();
    }

    /** 矩形的纵向区间 `[y..bottom]`；拿不到就写 {@code none}。 */
    private static String band(Element.DOMRect rect) {
        if (rect == null) {
            return "none";
        }
        return "[" + Math.round(rect.y) + ".." + Math.round(rect.bottom) + "]";
    }

    private static void dumpPage(String path, List<String> selectors, String panelSelector,
                                 int guiWidth, int guiHeight) {
        List<Document> docs = Document.get(path);
        if (docs.isEmpty()) {
            YumoAiMod.LOGGER.info(PREFIX + " doc=" + path + " state=absent");
            return;
        }
        for (Document doc : docs) {
            if (doc == null || doc.isDisposed()) {
                YumoAiMod.LOGGER.info(PREFIX + " doc=" + path + " state=disposed");
                continue;
            }
            Size size = doc.getViewportSize();
            ApricityViewport viewport = doc.getViewport();
            int width = size == null ? -1 : (int) Math.round(size.width());
            int height = size == null ? -1 : (int) Math.round(size.height());
            // 覆盖层形态与下发值（G-WIRE-07 要求日志里能看出「哪个 form、宽高多少」）。
            // 正常路径读 AuiViewportCompensation 真正下发过的那份；还没 tick 到就按当前视口现算。
            AuiViewportCompensation.Plan plan = AuiViewportCompensation.appliedPlan(doc);
            if (plan == null && width > 0 && height > 0) {
                plan = AuiViewportCompensation.plan(path, width, height);
            }
            YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                    "%s doc=%s viewport=%dx%d gui=%dx%d zoom=%.2f sizeOk=%b form=%s ov=%s bodyClass=%s fits=%b",
                    PREFIX,
                    path,
                    width,
                    height,
                    guiWidth,
                    guiHeight,
                    viewport == null ? -1.0d : viewport.zoom(),
                    viewport != null && Math.abs(width * viewport.renderScale() - guiWidth) <= 2
                            && Math.abs(height * viewport.renderScale() - guiHeight) <= 2,
                    plan == null ? "-" : plan.form(),
                    plan == null ? "-" : plan.width() + "x" + plan.height(),
                    plan == null ? "-" : plan.bodyClass(),
                    plan != null && plan.fits()));

            Element panel = doc.querySelector(panelSelector);
            emitRect(path, panelSelector, panel, guiWidth, guiHeight, null);
            for (String selector : selectors) {
                if (selector.equals(panelSelector)) {
                    continue;
                }
                emitRect(path, selector, doc.querySelector(selector), guiWidth, guiHeight, panel);
            }
        }
    }

    /**
     * 设置页里每个按钮单独量一份（G-TINY-06 判据：小形态下按钮高 ≤ 20、右下缘不出面板）。
     *
     * <p>为什么不能只靠选择器列表：`.button` 会命中十一二个元素，dumpPage 的循环只取第一个；
     * 而「哪个按钮被折成两行」正是这次要量的问题，所以逐个打，一行一个按钮。</p>
     *
     * <p>行格式：{@code btn doc=... id=<id 或 -> text=<按钮文案> x/y/w/h/right/bottom insidePanel=}。</p>
     */
    private static void dumpPageButtons(String path, String panelSelector, int guiWidth, int guiHeight) {
        List<Document> docs = Document.get(path);
        if (docs.isEmpty()) {
            return;
        }
        for (Document doc : docs) {
            if (doc == null || doc.isDisposed()) {
                continue;
            }
            Element panel = doc.querySelector(panelSelector);
            Element.DOMRect outer = panel == null ? null : panel.getBoundingClientRect();
            List<Element> buttons = doc.querySelectorAll(panelSelector + " .button");
            for (Element button : buttons) {
                Element.DOMRect rect = button.getBoundingClientRect();
                String id = button.id;
                String text = button.getTextContent();
                if (id == null || id.isEmpty()) {
                    id = "-";
                }
                if (text != null) {
                    text = text.trim().replaceAll("\\s+", " ");
                }
                if (rect == null) {
                    YumoAiMod.LOGGER.info(PREFIX + " btn doc=" + path + " id=" + id + " state=no-rect");
                    continue;
                }
                String insidePanel = "n/a";
                if (outer != null) {
                    insidePanel = rect.x >= outer.x - 0.5d && rect.y >= outer.y - 0.5d
                            && rect.right <= outer.right + 0.5d && rect.bottom <= outer.bottom + 0.5d
                            ? "true" : "false";
                }
                YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                        "%s btn doc=%s id=%s x=%d y=%d w=%d h=%d right=%d bottom=%d insidePanel=%s text=%s",
                        PREFIX,
                        path,
                        id,
                        Math.round(rect.x),
                        Math.round(rect.y),
                        Math.round(rect.width),
                        Math.round(rect.height),
                        Math.round(rect.right),
                        Math.round(rect.bottom),
                        insidePanel,
                        text == null ? "" : text));
            }
        }
    }

    private static void emitRect(String path, String selector, Element element,
                                 int guiWidth, int guiHeight, Element panel) {
        if (element == null) {
            YumoAiMod.LOGGER.info(PREFIX + " rect doc=" + path + " sel=" + selector + " state=absent");
            return;
        }
        Element.DOMRect rect = element.getBoundingClientRect();
        if (rect == null) {
            YumoAiMod.LOGGER.info(PREFIX + " rect doc=" + path + " sel=" + selector + " state=no-rect");
            return;
        }
        boolean insideViewport = rect.x >= -0.5d && rect.y >= -0.5d
                && rect.right <= guiWidth + 0.5d && rect.bottom <= guiHeight + 0.5d
                && rect.width > 0 && rect.height > 0;
        String insidePanel = "n/a";
        if (panel != null && panel != element) {
            Element.DOMRect outer = panel.getBoundingClientRect();
            insidePanel = outer != null && rect.x >= outer.x - 0.5d && rect.y >= outer.y - 0.5d
                    && rect.right <= outer.right + 0.5d && rect.bottom <= outer.bottom + 0.5d
                    ? "true" : "false";
        }
        YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                "%s rect doc=%s sel=%s x=%d y=%d w=%d h=%d right=%d bottom=%d insideViewport=%b insidePanel=%s",
                PREFIX,
                path,
                selector,
                Math.round(rect.x),
                Math.round(rect.y),
                Math.round(rect.width),
                Math.round(rect.height),
                Math.round(rect.right),
                Math.round(rect.bottom),
                insideViewport,
                insidePanel));
    }
}
