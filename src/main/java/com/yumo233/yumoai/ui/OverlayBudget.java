package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * 覆盖层尺寸预算（纯函数，零依赖，可直接单测）。
 *
 * <p>解决的病根：页面尺寸全是<b>固定 GUI px 锚定</b>（{@code --ya-panel-w: 360px}），
 * 只在外圈套了一层 {@code min(标称值, 100vw - 16px)} 的下限保护，没有「相对视口太大」的上限。
 * GUI 档位一拉高，GUI 视口按档位缩小，同样 360 个 GUI px 就从 23% 宽变成 70% 宽，
 * 一个弹窗盖掉半个屏幕（实测见 {@code docs/reports/aui-overlay-budget.md}）。
 *
 * <p>规则：每类覆盖层给若干「形态」，每个形态有<b>标称尺寸</b>（GUI px）与<b>占屏比上限</b>；
 * 预算取「能装下的最大形态」，装不下就报 {@code fits=false}，<b>不压缩</b> ——
 * 压缩会把「已经超预算」这件事藏起来。
 *
 * <p>小视口（{@link #isSmallViewport}）另有一套更紧的上限（{@link #smallCapWidth} /
 * {@link #smallCapHeight}），忽略形态自带 cap：小窗口下同一块面板的固定 GUI 像素会占掉半屏，
 * 必须按视口比例收窄。非小视口仍按形态自带 cap，行为与加这一档之前逐字节一致。
 *
 * <p>三类覆盖层：
 * <ul>
 *   <li>{@link Kind#PERSISTENT} 常驻 HUD 条（yumoai 对话 HUD、worldbox 顶部状态条）：左下角，
 *       贴原版快捷栏上方；高度必须压住，宽度可以等原版聊天框（320 GUI px）。</li>
 *   <li>{@link Kind#MODAL} 模态弹窗（LLM 聊天窗、设置页、计划详情）：居中，打开时优先级最高。</li>
 *   <li>{@link Kind#RAIL} 信息侧栏（事件日志、王国/选中信息）：左上或右上，原版背包尺寸 176。</li>
 * </ul>
 *
 * <p>本类只用 {@code java.lang} / {@code java.util}，不 import 任何本仓库或 MC 的类，
 * 需要时可以整文件复制到别的仓库（worldbox）直接用。
 */
public final class OverlayBudget {

    private OverlayBudget() {
    }

    /** 覆盖层类别。 */
    public enum Kind {
        /** 常驻 HUD 条。 */
        PERSISTENT,
        /** 模态弹窗。 */
        MODAL,
        /** 信息侧栏。 */
        RAIL
    }

    /**
     * 一种形态：标称宽高（GUI px，0 表示「铺满视口扣掉留白」）+ 占屏比上限。
     *
     * <p>{@link #fixed} 是固定标称尺寸，{@link #fill} 是随视口退化的兜底形态
     * （实际尺寸 = 视口 − 留白，只受占屏比上限约束，仍要留出底边给原版）。
     */
    public record Form(String name, int width, int height, int insetX, int insetY,
                       double capWidth, double capHeight) {

        static Form fixed(String name, int width, int height, double capWidth, double capHeight) {
            return new Form(name, width, height, 0, 0, capWidth, capHeight);
        }

        static Form fill(String name, int insetX, int insetY, double capWidth, double capHeight) {
            return new Form(name, 0, 0, insetX, insetY, capWidth, capHeight);
        }

        /** 实际宽度（GUI px）。 */
        public int resolveWidth(int viewportWidth) {
            return width > 0 ? width : Math.max(1, viewportWidth - insetX);
        }

        /** 实际高度（GUI px）。 */
        public int resolveHeight(int viewportHeight) {
            return height > 0 ? height : Math.max(1, viewportHeight - insetY);
        }

        /** 本形态在给定视口下是否装得下。 */
        public boolean fits(int viewportWidth, int viewportHeight, double capScale) {
            return resolveWidth(viewportWidth) <= capWidth * capScale * viewportWidth
                    && resolveHeight(viewportHeight) <= capHeight * capScale * viewportHeight;
        }
    }

    /**
     * 预算结果。
     *
     * <p>{@link #shareWidth()} / {@link #shareHeight()} 是占屏比（物理像素与 GUI 像素同值，因为 GUI 视口 = 窗口像素 ÷ 档位）。
     * {@link #capWidth()} / {@link #capHeight()} 是<b>实际生效</b>的上限：小视口时来自小视口表，否则来自形态自身。
     * {@link #smallViewport()} 标明本次是不是走了小视口收窄档。
     */
    public record Budget(Kind kind, String form, int viewportWidth, int viewportHeight,
                         int width, int height, double capWidth, double capHeight,
                         boolean smallViewport, boolean fits) {

        /** 宽占屏比。 */
        public double shareWidth() {
            return width / (double) viewportWidth;
        }

        /** 高占屏比。 */
        public double shareHeight() {
            return height / (double) viewportHeight;
        }

        /** 装不下 = 需要换形态（含退化形态装不下）。 */
        public boolean degraded() {
            return !fits;
        }
    }

    /** 一格分区：左上角 + 宽高（GUI px）。 */
    public record Zone(String name, int x, int y, int width, int height) {

        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        /** 外扩 {@code pad} 后是否相交。 */
        public boolean intersects(Zone other, int pad) {
            return x - pad < other.right() && other.x - pad < right()
                    && y - pad < other.bottom() && other.y - pad < bottom();
        }
    }

    /**
     * 屏幕分区结果：原版固定区 + 各覆盖层落位 + 冲突清单。
     *
     * @param reserved     原版固定区
     * @param hud         常驻 HUD 条落位（未请求时为 null）
     * @param railLeft    左侧栏落位（未请求时为 null）
     * @param railRight   右侧栏落位（未请求时为 null）
     * @param modal       模态弹窗落位（未请求时为 null）
     * @param hard        必须修的冲突（压住快捷栏、侧栏互撞）
     * @param conditional 有解但要靠产品规则排除的冲突（弹窗盖侧栏、HUD 压聊天框角）
     */
    public record Partition(List<Zone> reserved, Zone hud, Zone railLeft, Zone railRight, Zone modal,
                            List<String> hard, List<String> conditional) {

        /** 硬冲突为空才算排布合法。 */
        public boolean valid() {
            return hard.isEmpty();
        }
    }

    // ===== 原版锚点常量（出处见 docs/reports/aui-overlay-budget.md 第 2 节） =====

    /** 原版自动档位的地板：GUI 视口最小 320×240（{@code Window.calculateScale}）。 */
    public static final int MIN_GUI_VIEWPORT_WIDTH = 320;
    /** 原版自动档位的地板。 */
    public static final int MIN_GUI_VIEWPORT_HEIGHT = 240;

    /**
     * 小视口阈值：视口宽 &lt; 此值 或 高 &lt; 此值，就进「小视口收窄」档。
     *
     * <p>覆盖 427×240（854×480@2）与 512×288（1536×864@3）；640×330、640×480、1537×864 不进。
     */
    public static final int SMALL_VIEWPORT_WIDTH = 512;
    /** 小视口阈值（高）。 */
    public static final int SMALL_VIEWPORT_HEIGHT = 300;

    /** 是否进小视口收窄档（宽或高任一低于阈值即为小视口）。 */
    public static boolean isSmallViewport(int viewportWidth, int viewportHeight) {
        return viewportWidth < SMALL_VIEWPORT_WIDTH || viewportHeight < SMALL_VIEWPORT_HEIGHT;
    }

    // 降级下限：收窄档允许降级的最低视口就是原版 GUI 地板 320×240 ——
    // 0.42×320 = 134.4 已小于最小形态 persistent-micro 的 176，那里 degraded=true 属预期；
    // 地板以下（如 1536×864@4 = 384×216、@5 = 307×172）只存在于纯算高档位，同样允许降级。
    // 427×240 与 512×288 必须守住 fits=true（见 OverlayBudgetTest）。
    /** 原版快捷栏：182×22，水平居中贴底（{@code Gui.renderItemHotbar}）。 */
    public static final int VANILLA_HOTBAR_WIDTH = 182;
    /** 原版快捷栏高。 */
    public static final int VANILLA_HOTBAR_HEIGHT = 22;
    /** 原版聊天框底边留白（{@code ChatComponent.BOTTOM_MARGIN}）。 */
    public static final int VANILLA_BOTTOM_MARGIN = 40;
    /** 原版聊天框标称宽（{@code ChatComponent.getWidth(1)}）。 */
    public static final int VANILLA_CHAT_WIDTH = 320;
    /** 原版聊天框标称高（{@code ChatComponent.getHeight(1)}）。 */
    public static final int VANILLA_CHAT_HEIGHT = 180;
    /** 原版聊天框未聚焦时显示高度占比（{@code ChatComponent.defaultUnfocusedPct()} = 70/160）。 */
    public static final double VANILLA_UNFOCUSED_PCT = 0.4375d;
    /** 原版背包宽（{@code AbstractContainerScreen.imageWidth}）。 */
    public static final int VANILLA_INVENTORY_WIDTH = 176;

    // ===== AUI 落位常量 =====

    /** 覆盖层离视口边的留白。 */
    public static final int AUI_MARGIN = 8;
    /** 常驻 HUD 条左边距。 */
    public static final int AUI_HUD_LEFT = 4;
    /** 常驻 HUD 条底边到视口底的距离（原版快捷栏上方留 4 px）。 */
    public static final int AUI_HUD_BOTTOM = 26;
    /** 信息侧栏顶边（顶部状态带 22 之下留 4）。 */
    public static final int AUI_RAIL_TOP = 26;
    /** 顶部状态带高（worldbox {@code .wb-status} 22 + 4 缝）。 */
    public static final int AUI_TOP_STRIP = 26;
    /** 判相交时的外扩缝。 */
    public static final int AUI_GAP = 4;

    /** 各类覆盖层的形态，从大到小；最后一个就是「最小可用」形态。 */
    private static final List<Form> PERSISTENT_FORMS = List.of(
            Form.fixed("persistent-full", 320, 104, 0.45d, 0.25d),
            Form.fixed("persistent-compact", 240, 52, 0.55d, 0.20d),
            Form.fixed("persistent-micro", 176, 22, 0.75d, 0.15d));

    private static final List<Form> MODAL_FORMS = List.of(
            Form.fixed("modal-full", 360, 250, 0.60d, 0.70d),
            Form.fixed("modal-compact", 300, 180, 0.75d, 0.70d),
            Form.fixed("modal-small", 240, 160, 0.90d, 0.80d),
            // modal-tiny：小视口档的落点。自带 cap 填小视口表（0.50/0.55），
            // 非小视口下永远轮不到它 —— 大视口里 modal-small 必然先 fits。
            Form.fixed("modal-tiny", 200, 128, 0.50d, 0.55d),
            Form.fill("modal-sheet", 16, 16, 0.98d, 0.92d));

    private static final List<Form> RAIL_FORMS = List.of(
            Form.fixed("rail-full", 176, 106, 0.45d, 0.45d),
            Form.fixed("rail-compact", 176, 73, 0.55d, 0.40d),
            Form.fixed("rail-narrow", 140, 44, 0.75d, 0.45d));

    /** 该类覆盖层的全部形态（从大到小）。 */
    public static List<Form> forms(Kind kind) {
        return switch (kind) {
            case PERSISTENT -> PERSISTENT_FORMS;
            case MODAL -> MODAL_FORMS;
            case RAIL -> RAIL_FORMS;
        };
    }

    /** 该类覆盖层的最小可用形态（退化形态），用来判「有没有可用下限」。 */
    public static Form minForm(Kind kind) {
        List<Form> list = forms(kind);
        return list.get(list.size() - 1);
    }

    /**
     * 小视口收窄档的宽占屏比上限：小视口时忽略形态自带 cap，全部改用这张更紧的表。
     *
     * <p>选数理由：427×240 下把三块面板的占宽分别压到 41%（HUD）/ 47%（弹窗）/ 33%（侧栏），
     * 都低于一半；再紧就会掉出可用下限（形态表最末一档都装不下）。
     */
    public static double smallCapWidth(Kind kind) {
        return switch (kind) {
            case PERSISTENT -> 0.42d;
            case MODAL -> 0.50d;
            case RAIL -> 0.38d;
        };
    }

    /** 小视口收窄档的高占屏比上限（HUD 只留一条，弹窗与侧栏按可用高度给）。 */
    public static double smallCapHeight(Kind kind) {
        return switch (kind) {
            case PERSISTENT -> 0.10d;
            case MODAL -> 0.55d;
            case RAIL -> 0.30d;
        };
    }

    /** 窗口像素 → GUI 视口宽（GUI 档位下 1 CSS px = 1 GUI px）。 */
    public static int guiViewportWidth(int windowWidth, int guiScale) {
        return Math.max(1, windowWidth / Math.max(1, guiScale));
    }

    /** 窗口像素 → GUI 视口高。 */
    public static int guiViewportHeight(int windowHeight, int guiScale) {
        return Math.max(1, windowHeight / Math.max(1, guiScale));
    }

    /**
     * 算覆盖层尺寸：取能装下的最大形态。
     *
     * <p>上限来源：小视口用 {@link #smallCapWidth} / {@link #smallCapHeight}，
     * 否则用形态自带的 {@link Form#capWidth()} / {@link Form#capHeight()}。
     *
     * @param kind       覆盖层类别
     * @param viewportWidth GUI 视口宽
     * @param viewportHeight GUI 视口高
     * @param capScale   上限缩放，1.0 是正常使用，< 1.0 用来做变异自检
     */
    public static Budget budget(Kind kind, int viewportWidth, int viewportHeight, double capScale) {
        boolean small = isSmallViewport(viewportWidth, viewportHeight);
        List<Form> list = forms(kind);
        for (Form form : list) {
            double capWidth = small ? smallCapWidth(kind) : form.capWidth();
            double capHeight = small ? smallCapHeight(kind) : form.capHeight();
            if (fits(form, viewportWidth, viewportHeight, capWidth, capHeight, capScale)) {
                return new Budget(kind, form.name(), viewportWidth, viewportHeight,
                        form.resolveWidth(viewportWidth), form.resolveHeight(viewportHeight),
                        capWidth, capHeight, small, true);
            }
        }
        Form last = list.get(list.size() - 1);
        double capWidth = small ? smallCapWidth(kind) : last.capWidth();
        double capHeight = small ? smallCapHeight(kind) : last.capHeight();
        return new Budget(kind, last.name(), viewportWidth, viewportHeight,
                last.resolveWidth(viewportWidth), last.resolveHeight(viewportHeight),
                capWidth, capHeight, small, false);
    }

    /** 形态在给定上限下是否装得下（上限由调用方给，含 capScale）。 */
    private static boolean fits(Form form, int viewportWidth, int viewportHeight,
                                double capWidth, double capHeight, double capScale) {
        return form.resolveWidth(viewportWidth) <= capWidth * capScale * viewportWidth
                && form.resolveHeight(viewportHeight) <= capHeight * capScale * viewportHeight;
    }

    /** 同 {@link #budget}，上限按 1.0。 */
    public static Budget budget(Kind kind, int viewportWidth, int viewportHeight) {
        return budget(kind, viewportWidth, viewportHeight, 1.0d);
    }

    /** 同 {@link #budget}，输入窗口像素 + GUI 档位。 */
    public static Budget budgetFromWindow(Kind kind, int windowWidth, int windowHeight, int guiScale) {
        return budget(kind, guiViewportWidth(windowWidth, guiScale), guiViewportHeight(windowHeight, guiScale));
    }

    /**
     * 左右两条侧栏能否同时放下。窄视口下只允许单侧栏（这也是分区图的一条硬规则）。
     *
     * @param viewportWidth GUI 视口宽
     * @param railWidth     侧栏宽
     */
    public static boolean bothRailsFit(int viewportWidth, int railWidth) {
        Zone left = new Zone("left", AUI_MARGIN, 0, railWidth, 1);
        Zone right = new Zone("right", viewportWidth - AUI_MARGIN - railWidth, 0, railWidth, 1);
        return !left.intersects(right, AUI_GAP);
    }

    /** 该视口允许的侧栏条数：2 或 1。 */
    public static int railSlots(int viewportWidth, int railWidth) {
        return bothRailsFit(viewportWidth, railWidth) ? 2 : 1;
    }

    /**
     * 屏幕分区：把各类覆盖层按分区图落位，并算出冲突。
     *
     * <p>落位规则（分区图见 {@code docs/reports/aui-overlay-budget.md}）：
     * 常驻 HUD 条左下贴快捷栏上方，信息侧栏左上/右上，模态居中；
     * 任何覆盖层不许压住原版快捷栏，侧栏之间不许互撞。</p>
     */
    public static Partition partition(int viewportWidth, int viewportHeight,
                                      Budget hud, Budget rail, Budget modal) {
        return partition(viewportWidth, viewportHeight, hud, rail, modal, false);
    }

    /**
     * 同 {@link #partition(int, int, Budget, Budget, Budget)}，
     * {@code bothRails=true} 时同时落左右两条侧栏；窄视口下这会得到硬冲突，
     * 调用方应先用 {@link #railSlots} 判断允许几条。
     */
    public static Partition partition(int viewportWidth, int viewportHeight,
                                      Budget hud, Budget rail, Budget modal, boolean bothRails) {
        Zone hotbar = new Zone("vanilla-hotbar",
                viewportWidth / 2 - VANILLA_HOTBAR_WIDTH / 2,
                viewportHeight - VANILLA_HOTBAR_HEIGHT,
                VANILLA_HOTBAR_WIDTH, VANILLA_HOTBAR_HEIGHT);
        // 原版聊天框：底边固定离视口底 40（BOTTOM_MARGIN），高度按展开态 180 算（最坏情况）
        int chatBottom = viewportHeight - VANILLA_BOTTOM_MARGIN;
        int chatTop = Math.max(0, chatBottom - VANILLA_CHAT_HEIGHT);
        Zone chatCorner = new Zone("vanilla-chat-corner", 0, chatTop,
                VANILLA_CHAT_WIDTH + 4, Math.max(1, chatBottom - chatTop));
        Zone topStrip = new Zone("aui-top-strip", 0, 0, viewportWidth, AUI_TOP_STRIP);
        List<Zone> reserved = List.of(hotbar, chatCorner, topStrip);

        Zone hudZone = hud == null ? null : new Zone("aui-hud", AUI_HUD_LEFT,
                viewportHeight - AUI_HUD_BOTTOM - hud.height(), hud.width(), hud.height());
        Zone left = rail == null ? null : new Zone("aui-rail-left", AUI_MARGIN, AUI_RAIL_TOP,
                rail.width(), rail.height());
        Zone right = rail == null || !bothRails ? null : new Zone("aui-rail-right",
                viewportWidth - AUI_MARGIN - rail.width(), AUI_RAIL_TOP, rail.width(), rail.height());
        Zone center = modal == null ? null : new Zone("aui-modal",
                (viewportWidth - modal.width()) / 2, (viewportHeight - modal.height()) / 2,
                modal.width(), modal.height());

        List<String> hard = new ArrayList<>();
        List<String> conditional = new ArrayList<>();

        List<Zone> auiZones = new ArrayList<>();
        for (Zone zone : new Zone[] {hudZone, left, right, center}) {
            if (zone != null) {
                auiZones.add(zone);
            }
        }
        for (Zone zone : auiZones) {
            if (zone.intersects(hotbar, AUI_GAP)) {
                hard.add(zone.name() + " 压住原版快捷栏");
            }
        }
        if (left != null && right != null && left.intersects(right, AUI_GAP)) {
            hard.add("左右两侧栏互撞（" + left.right() + " > " + right.x() + "）");
        }
        if (left != null && left.intersects(chatCorner, AUI_GAP)) {
            conditional.add("左侧栏压住原版聊天框（聊天有内容时挡住，需靠收栏/半隐共存）");
        }
        if (hudZone != null && hudZone.intersects(chatCorner, AUI_GAP)) {
            conditional.add("常驻 HUD 条与原版聊天框同角重叠（左下同区，靠开关/透明度共存）");
        }
        boolean modalOverRail = center != null
                && ((left != null && center.intersects(left, AUI_GAP))
                || (right != null && center.intersects(right, AUI_GAP)));
        if (modalOverRail) {
            conditional.add("模态弹窗盖住侧栏：模态优先级更高，打开时侧栏必须收起");
        }
        if (center != null && center.intersects(chatCorner, AUI_GAP)) {
            conditional.add("模态弹窗压住原版聊天框（打开模态时原版聊天半隐，可接受）");
        }
        return new Partition(reserved, hudZone, left, right, center, hard, conditional);
    }
}
