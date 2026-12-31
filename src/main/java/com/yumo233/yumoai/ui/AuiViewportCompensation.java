package com.yumo233.yumoai.ui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.viewport.ApricityViewport;
import com.yumo233.yumoai.YumoAiMod;

import net.minecraft.client.Minecraft;

/**
 * 把 {@link AuiGuiScale#compensatingZoom(int)} 落到三个 AUI 文档上，并按
 * {@link OverlayBudget} 的形态预算给页面下发尺寸与形态类。
 *
 * <p>AUI 的 gui 模式文档档位封顶 5 档，实际档位更高时页面会偏小；
 * 这里在文档创建 / 资源重载 / 运行期改档位之后，统一给文档设一次
 * {@code Document.setViewportZoom(...)}（{@code Document.java} 里会立刻 relayout），
 * 普通页面让 1 CSS px 等于 1 个 GUI px：{@code min(档位,5) × zoom = 档位}，
 * 化简即 {@code CSS 视口 = round(窗口像素 / 实际档位)}。宿主可为聊天与计划启用阅读比例，按实际布局视口分配空间。</p>
 *
 * <p>尺寸侧：每 tick 按「窗口像素 ÷ 实际档位」算 GUI 视口，按页面 Kind 调
 * {@link OverlayBudget#budget}，把形态宽高<b>裸 px</b>（不带 calc/min/clamp ——
 * AUI 1.3.2 的 max-width/max-height 解析遇到函数会静默跳过）写进
 * {@code <body>} 内联样式的 {@code --ya-ov-w / --ya-ov-h}，同时给 body 换
 * {@code form-<形态>} 类。只在「形态或尺寸变了」才写，避免每 tick 重排
 * （{@code Element.setInlineStyleProperty} 同值不触发 invalidate，这里再省一层）。</p>
 *
 * <p>为什么变量写在 {@code body} 而不是 {@code documentElement}：AUI 的
 * {@code VarResolver.lookupVar} 从元素自己开始沿 {@code parentElement} 往上找，
 * 样式表在 {@code body.ya-*} 上定义的同名 token 会先被命中；只有 body 上的
 * <b>内联</b>声明能压过它（层叠顺序：样式表普通 → 内联普通 → 样式表 !important）。</p>
 *
 * <p>调用点在 {@link YumoAiUi#onClientTick} 每 tick 走一遍：文档数固定，
 * 查表 + 比几个整数的开销可以忽略，换来的是「打开面板 / 页面重载 / 玩家改界面缩放」
 * 三种时机都不用单独挂钩子。</p>
 */
final class AuiViewportCompensation {

    /** 运行期预算变量名。值一律是裸 px，CSS 侧直接 min() 吃。 */
    static final String VAR_WIDTH = "--ya-ov-w";
    static final String VAR_HEIGHT = "--ya-ov-h";

    /** 页面 → 覆盖层类别；不在表里的页面（例如计划详情）只补缩放，不参与预算。 */
    private static final Map<String, OverlayBudget.Kind> KINDS = Map.of(
            YumoAiUi.HUD_PATH, OverlayBudget.Kind.PERSISTENT,
            YumoAiUi.SCREEN_PATH, OverlayBudget.Kind.MODAL,
            YumoAiUi.CONFIG_PATH, OverlayBudget.Kind.MODAL);

    /** 要补偿的页面；路径和 {@link YumoAiUi} 里的常量保持一致。 */
    private static final List<String> PAGES = List.of(
            YumoAiUi.HUD_PATH, YumoAiUi.SCREEN_PATH, YumoAiUi.CONFIG_PATH, PlanDetailScreen.PATH);

    /**
     * 每个文档上一次打日志的 zoom：只在「第一次见到」和「zoom 变了」时打，
     * 免得每 tick 刷屏。key 用弱引用，页面关掉后自然回收。
     */
    private static final Map<Document, Double> LOGGED_ZOOM = new WeakHashMap<>();

    /** 每个文档上一次真正下发的形态；形态与尺寸都没变就完全不碰 DOM。 */
    private static final Map<Document, Plan> APPLIED = new WeakHashMap<>();

    static boolean readingPanes;
    static java.util.function.BooleanSupplier inHost = () -> false;

    static double previewZoom(double base, boolean host) {
        return Math.min(AuiGuiScale.MAX_COMPENSATION_ZOOM, host ? base : base * 1.5);
    }

    static int expandedDimension(int base, int viewport) {
        return Math.max(1, Math.min(viewport - 16, (int) Math.round(base * Math.sqrt(2.0))));
    }

    private AuiViewportCompensation() {
    }

    /** 某一页这一次算出来的完整下发计划（纯数据，单测直接断言，不碰 Minecraft / DOM）。 */
    record Plan(String path,
                OverlayBudget.Kind kind,
                String form,
                String bodyClass,
                int width,
                int height,
                int viewportWidth,
                int viewportHeight,
                boolean fits,
                Map<String, String> vars) {
    }

    /**
     * 纯函数：给定页面与 GUI 视口，算这次要下发的形态。
     *
     * @return 页面不在预算表里时返回 {@code null}
     */
    static Plan plan(String path, int viewportWidth, int viewportHeight) {
        OverlayBudget.Kind kind = KINDS.get(path);
        if (kind == null) {
            return null;
        }
        OverlayBudget.Budget budget = OverlayBudget.budget(kind, viewportWidth, viewportHeight);
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put(VAR_WIDTH, budget.width() + "px");
        vars.put(VAR_HEIGHT, budget.height() + "px");
        return new Plan(path, kind, budget.form(), "form-" + budget.form(),
                budget.width(), budget.height(), viewportWidth, viewportHeight, budget.fits(), vars);
    }

    /** 每 tick 兜一遍：创建 / 重载 / 改档位都由它收口。 */
    static void tick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        int guiScale = currentGuiScale(mc);
        double zoom = AuiGuiScale.compensatingZoom(guiScale);
        for (String path : PAGES) {
            for (Document doc : Document.get(path)) {
                apply(mc, doc, path, guiScale, zoom);
            }
        }
    }

    /** 文档刚建好 / 刚绑定时立刻补偿一次，别等下一 tick（第一帧就可能被截图 / 量矩形）。 */
    static void applyTo(Document doc, String path) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        int guiScale = currentGuiScale(mc);
        apply(mc, doc, path, guiScale, AuiGuiScale.compensatingZoom(guiScale));
    }

    /** 该文档最近一次实际下发的形态；探针与内容折叠读它。没下发过返回 {@code null}。 */
    static Plan appliedPlan(Document doc) {
        return doc == null ? null : APPLIED.get(doc);
    }

    /** 该文档最近一次实际下发的形态名；没下发过返回 {@code null}。 */
    static String appliedForm(Document doc) {
        Plan plan = appliedPlan(doc);
        return plan == null ? null : plan.form();
    }

    private static void apply(Minecraft mc, Document doc, String path, int guiScale, double zoom) {
        if (doc == null || doc.isDisposed()) {
            return;
        }
        boolean reading = readingPanes && (YumoAiUi.SCREEN_PATH.equals(path) || PlanDetailScreen.PATH.equals(path));
        boolean hud = YumoAiUi.HUD_PATH.equals(path);
        if (hud) {
            double base = readingPanes ? AuiGuiScale.hudZoom(guiScale, mc.getWindow().getScreenHeight()) : zoom;
            zoom = previewZoom(base, inHost.getAsBoolean());
        }
        if (reading) zoom = AuiGuiScale.readingZoom(guiScale, mc.getWindow().getScreenHeight());
        ApricityViewport viewportState = doc.getViewport();
        double current = viewportState == null ? 1.0d : viewportState.zoom();
        if (Math.abs(current - zoom) > 0.000001d) {
            doc.setViewportZoom(zoom);
            viewportState = doc.getViewport();
        }
        Double logged = LOGGED_ZOOM.get(doc);
        if (logged == null || Math.abs(logged - zoom) > 0.000001d) {
            LOGGED_ZOOM.put(doc, zoom);
            log(path, guiScale, zoom, viewportState);
        }
        if (hud && viewportState != null && !inHost.getAsBoolean()) {
            // 按放大前的视口选档，避免放大后降档抵消预览增幅。
            double ratio = zoom / (readingPanes ? AuiGuiScale.hudZoom(guiScale, mc.getWindow().getScreenHeight())
                    : AuiGuiScale.compensatingZoom(guiScale));
            applyBudget(doc, path, (int) Math.round(viewportState.layoutWidth() * ratio),
                    (int) Math.round(viewportState.layoutHeight() * ratio));
        } else if ((reading || hud) && viewportState != null) {
            applyBudget(doc, path, viewportState.layoutWidth(), viewportState.layoutHeight());
        } else {
            int[] viewport = viewportOf(mc, doc, guiScale);
            applyBudget(doc, path, viewport[0], viewport[1]);
        }
    }

    /** 形态或尺寸变了才写变量 / 换形态类。 */
    private static void applyBudget(Document doc, String path, int viewportWidth, int viewportHeight) {
        Plan plan = plan(path, viewportWidth, viewportHeight);
        if (plan == null) return;
        if (YumoAiUi.SCREEN_PATH.equals(path) && !inHost.getAsBoolean()) {
            int w = expandedDimension(plan.width(), viewportWidth);
            int h = expandedDimension(plan.height(), viewportHeight);
            plan = new Plan(path, plan.kind(), plan.form(), plan.bodyClass(), w, h, viewportWidth, viewportHeight,
                    true, Map.of(VAR_WIDTH, w + "px", VAR_HEIGHT, h + "px"));
        }
        Plan previous = APPLIED.get(doc);
        if (previous != null
                && previous.form().equals(plan.form())
                && previous.width() == plan.width()
                && previous.height() == plan.height()) {
            return;
        }
        Element body = doc.body;
        if (body == null) {
            return;
        }
        // 先摘同类旧形态，再挂新形态；classList 内部只在 token 真变了才改 class 串。
        for (OverlayBudget.Form form : OverlayBudget.forms(plan.kind())) {
            if (!form.name().equals(plan.form())) {
                body.getClassList().remove("form-" + form.name());
            }
        }
        if (!body.getClassList().contains(plan.bodyClass())) {
            body.getClassList().add(plan.bodyClass());
        }
        for (Map.Entry<String, String> entry : plan.vars().entrySet()) {
            body.setInlineStyleProperty(entry.getKey(), entry.getValue());
        }
        APPLIED.put(doc, plan);
        YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                "[yumoai-ai] overlay doc=%s form=%s size=%dx%d viewport=%dx%d fits=%b vars=%s",
                path, plan.form(), plan.width(), plan.height(),
                plan.viewportWidth(), plan.viewportHeight(), plan.fits(), plan.vars()));
    }

    /**
     * GUI 视口：窗口像素 ÷ 实际档位。窗口还没建好时退到文档自己量到的视口
     * （AUI 的 CSS px 与 GUI px 在补偿后同值），最后才用原版地板 320×240。
     */
    private static int[] viewportOf(Minecraft mc, Document doc, int guiScale) {
        try {
            return new int[]{
                    OverlayBudget.guiViewportWidth(mc.getWindow().getScreenWidth(), guiScale),
                    OverlayBudget.guiViewportHeight(mc.getWindow().getScreenHeight(), guiScale)};
        } catch (Throwable noWindowYet) {
            Size size = doc == null ? null : doc.getViewportSize();
            if (size != null && size.width() > 0 && size.height() > 0) {
                return new int[]{(int) Math.round(size.width()), (int) Math.round(size.height())};
            }
            return new int[]{OverlayBudget.MIN_GUI_VIEWPORT_WIDTH, OverlayBudget.MIN_GUI_VIEWPORT_HEIGHT};
        }
    }

    private static void log(String path, int guiScale, double zoom, ApricityViewport viewport) {
        YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                "[yumoai-ai] viewport doc=%s guiScale=%d zoom=%.2f physical=%.2f viewport=%dx%d",
                path,
                guiScale,
                zoom,
                Math.min(guiScale, AuiGuiScale.AUI_MAX_DOCUMENT_GUI_SCALE) * zoom,
                viewport == null ? -1 : viewport.layoutWidth(),
                viewport == null ? -1 : viewport.layoutHeight()));
    }

    private static int currentGuiScale(Minecraft mc) {
        try {
            return Math.max(1, (int) Math.round(mc.getWindow().getGuiScale()));
        } catch (Throwable noWindowYet) {
            return 1;
        }
    }
}
