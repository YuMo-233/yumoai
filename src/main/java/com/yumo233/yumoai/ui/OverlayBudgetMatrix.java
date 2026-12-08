package com.yumo233.yumoai.ui;

import java.util.List;
import java.util.Locale;

/**
 * 覆盖层尺寸预算校验工具（门禁用）。
 *
 * <p>跑固定矩阵（窗口像素 × GUI 档位 → GUI 视口），对三类覆盖层算形态、尺寸、物理尺寸与占屏比，
 * 并按屏幕分区检查冲突。装不下（{@code fits=false}）或出现硬冲突即打印 {@code verdict=FAIL} 并以 1 退出。
 *
 * <p>输出分「小视口段」与「普通视口段」两段，每行带 {@code small=} 标记；
 * 视口到达或低于原版 GUI 地板（{@link OverlayBudget#MIN_GUI_VIEWPORT_WIDTH}×{@link OverlayBudget#MIN_GUI_VIEWPORT_HEIGHT}）
 * 的行标 {@code FLOOR}：收窄档在那里本来就会降级，不计失败、跳过分区检查。
 *
 * <p>用法：
 * <pre>
 *   java -cp build/classes/java/main com.yumo233.yumoai.ui.OverlayBudgetMatrix
 *   java -cp build/classes/java/main com.yumo233.yumoai.ui.OverlayBudgetMatrix --cap-scale=0.5
 *   java -cp build/classes/java/main com.yumo233.yumoai.ui.OverlayBudgetMatrix --declared
 * </pre>
 *
 * <p>{@code --cap-scale=0.5} 是把所有上限腰斩的变异自检，应当整片报 FAIL（必须带等号，裸参数按未知参数退出 2）；
 * {@code --declared} 是拿现有页面声明的尺寸（token）逐档体检，只报数不改判定。
 */
public final class OverlayBudgetMatrix {

    private OverlayBudgetMatrix() {
    }

    /** 矩阵一行：窗口像素 + GUI 档位。 */
    public record Row(String label, int windowWidth, int windowHeight, int guiScale) {

        int viewportWidth() {
            return OverlayBudget.guiViewportWidth(windowWidth, guiScale);
        }

        int viewportHeight() {
            return OverlayBudget.guiViewportHeight(windowHeight, guiScale);
        }

        boolean small() {
            return OverlayBudget.isSmallViewport(viewportWidth(), viewportHeight());
        }
    }

    /** 现有页面声明的尺寸（只读，用来体检，不改页面）。 */
    public record Declared(String name, OverlayBudget.Kind kind, int width, int height) {
    }

    private static final List<Row> MATRIX = List.of(
            new Row("1537x864@1", 1537, 864, 1),
            new Row("1536x864@1", 1536, 864, 1),
            new Row("1536x864@2", 1536, 864, 2),
            new Row("1536x864@3", 1536, 864, 3),
            new Row("854x480@2", 854, 480, 2),
            new Row("1920x991@3", 1920, 991, 3),
            new Row("1024x768@2", 1024, 768, 2),
            new Row("1280x548@2", 1280, 548, 2),
            new Row("1920x1080@4", 1920, 1080, 4),
            new Row("2560x1440@5", 2560, 1440, 5),
            new Row("1536x864@4", 1536, 864, 4),
            new Row("1536x864@5", 1536, 864, 5),
            new Row("320x240@1", 320, 240, 1));

    /** 现有 token：chat.css / config.css 里写的标称尺寸（含 detail 与 HUD）。 */
    private static final List<Declared> DECLARED = List.of(
            new Declared("chat-screen", OverlayBudget.Kind.MODAL, 360, 250),
            new Declared("config", OverlayBudget.Kind.MODAL, 320, 220),
            new Declared("plan-detail", OverlayBudget.Kind.MODAL, 420, 300),
            new Declared("chat-hud", OverlayBudget.Kind.PERSISTENT, 320, 104),
            new Declared("hud-log", OverlayBudget.Kind.PERSISTENT, 320, 76));

    /** 入口。 */
    public static void main(String[] args) {
        double capScale = 1.0d;
        boolean declared = false;
        for (String arg : args) {
            if (arg.startsWith("--cap-scale=")) {
                capScale = Double.parseDouble(arg.substring("--cap-scale=".length()));
            } else if ("--declared".equals(arg)) {
                declared = true;
            } else {
                System.out.println("unknown arg: " + arg);
                System.exit(2);
            }
        }

        printForms();
        printSmallViewportCaps();

        int failures = 0;
        failures += runSegment(true, capScale);
        failures += runSegment(false, capScale);

        if (declared) {
            failures += printDeclared(capScale);
        }

        System.out.println();
        System.out.println("verdict=" + (failures == 0 ? "PASS" : "FAIL")
                + " (failures=" + failures + ", cap-scale=" + capScale + ")");
        if (failures != 0) {
            System.exit(1);
        }
    }

    /** 跑一段（小视口 / 普通视口）：预算表 + 分区检查，返回失败点数。 */
    private static int runSegment(boolean small, double capScale) {
        List<Row> rows = MATRIX.stream().filter(row -> row.small() == small).toList();
        System.out.println();
        System.out.printf(Locale.ROOT, "== %s ==（视口%s）%n",
                small ? "小视口段" : "普通视口段",
                small
                        ? "宽<" + OverlayBudget.SMALL_VIEWPORT_WIDTH + " 或 高<" + OverlayBudget.SMALL_VIEWPORT_HEIGHT
                        : "宽>=" + OverlayBudget.SMALL_VIEWPORT_WIDTH + " 且 高>=" + OverlayBudget.SMALL_VIEWPORT_HEIGHT);
        if (rows.isEmpty()) {
            System.out.println("  （矩阵无此行）");
            return 0;
        }
        System.out.printf(Locale.ROOT, "%-12s %-10s %-6s %-5s %-18s %-11s %-13s %-15s %s%n",
                "row", "viewport", "small", "kind", "form", "gui px", "physical px", "share", "verdict");
        int failures = 0;
        for (Row row : rows) {
            int vw = row.viewportWidth();
            int vh = row.viewportHeight();
            boolean floor = atOrBelowFloor(vw, vh);
            for (OverlayBudget.Kind kind : OverlayBudget.Kind.values()) {
                OverlayBudget.Budget budget = OverlayBudget.budget(kind, vw, vh, capScale);
                String verdict;
                if (budget.fits()) {
                    verdict = "PASS";
                } else if (floor) {
                    verdict = "FLOOR";
                } else {
                    verdict = "FAIL";
                    failures++;
                }
                System.out.printf(Locale.ROOT, "%-12s %-10s %-6s %-5s %-18s %-11s %-13s %-15s %s%n",
                        row.label(),
                        vw + "x" + vh,
                        budget.smallViewport(),
                        kind,
                        budget.form(),
                        budget.width() + "x" + budget.height(),
                        (budget.width() * row.guiScale()) + "x" + (budget.height() * row.guiScale()),
                        pct(budget.shareWidth()) + "x" + pct(budget.shareHeight()),
                        verdict);
            }
            if (floor) {
                System.out.printf(Locale.ROOT,
                        "        FLOOR %s：视口到达或低于原版 GUI 地板 %dx%d，收窄档在这里降级属预期（不计失败、跳过分区检查）%n",
                        vw + "x" + vh,
                        OverlayBudget.MIN_GUI_VIEWPORT_WIDTH, OverlayBudget.MIN_GUI_VIEWPORT_HEIGHT);
            }
        }

        System.out.println();
        System.out.println("分区检查：A=HUD+左侧栏+弹窗；B=HUD+左右侧栏+弹窗（只在该视口允许双侧栏时跑）；"
                + "C=窄视口强塞双侧栏，应当报 HARD。");
        for (Row row : rows) {
            int vw = row.viewportWidth();
            int vh = row.viewportHeight();
            if (atOrBelowFloor(vw, vh)) {
                System.out.printf(Locale.ROOT,
                        "  %-12s %-10s FLOOR 跳过分区检查（原版 GUI 地板及以下，降级属预期）%n",
                        row.label(), vw + "x" + vh);
                continue;
            }
            OverlayBudget.Budget hud = OverlayBudget.budget(OverlayBudget.Kind.PERSISTENT, vw, vh, capScale);
            OverlayBudget.Budget rail = OverlayBudget.budget(OverlayBudget.Kind.RAIL, vw, vh, capScale);
            OverlayBudget.Budget modal = OverlayBudget.budget(OverlayBudget.Kind.MODAL, vw, vh, capScale);
            int slots = OverlayBudget.railSlots(vw, rail.width());
            System.out.printf(Locale.ROOT, "  %-12s %-10s railSlots=%d%n", row.label(), vw + "x" + vh, slots);
            failures += checkPartition(row, "A", OverlayBudget.partition(vw, vh, hud, rail, modal));
            if (slots == 2) {
                failures += checkPartition(row, "B",
                        OverlayBudget.partition(vw, vh, hud, rail, modal, true));
            } else {
                OverlayBudget.Partition both = OverlayBudget.partition(vw, vh, hud, rail, modal, true);
                if (both.valid()) {
                    System.out.printf(Locale.ROOT, "    %-16s %s 应当报 HARD 却通过了%n", "C", row.label());
                    failures++;
                } else {
                    System.out.printf(Locale.ROOT, "    %-16s %s 强塞双侧栏被正确拒绝：%s%n", "C",
                            row.label(), String.join("；", both.hard()));
                }
            }
        }
        return failures;
    }

    /**
     * 视口是否到达或低于原版 GUI 地板 320×240。
     *
     * <p>低于地板只出现在纯算高档位（如 1536×864@5 = 307×172），等于地板是 MC 的硬下限；
     * 这两处收窄档允许降级。宽高于地板、只有高等于地板的窄视口（如 427×240）不豁免 ——
     * 那是真实窗口（854×480@2），必须守住 fits=true。
     */
    private static boolean atOrBelowFloor(int viewportWidth, int viewportHeight) {
        return viewportWidth < OverlayBudget.MIN_GUI_VIEWPORT_WIDTH
                || viewportHeight < OverlayBudget.MIN_GUI_VIEWPORT_HEIGHT
                || (viewportWidth == OverlayBudget.MIN_GUI_VIEWPORT_WIDTH
                        && viewportHeight == OverlayBudget.MIN_GUI_VIEWPORT_HEIGHT);
    }

    private static int checkPartition(Row row, String scenario, OverlayBudget.Partition partition) {
        System.out.printf(Locale.ROOT, "    %-16s %s hard=%d conditional=%d%n", scenario,
                row.label(), partition.hard().size(), partition.conditional().size());
        for (String message : partition.hard()) {
            System.out.println("        HARD " + message);
        }
        for (String message : partition.conditional()) {
            System.out.println("        COND " + message);
        }
        return partition.hard().size();
    }

    private static void printForms() {
        System.out.println("预算表（形态标称尺寸 GUI px + 占屏比上限）：");
        System.out.printf(Locale.ROOT, "  %-6s %-18s %-11s %-9s %s%n", "kind", "form", "size", "capW", "capH");
        for (OverlayBudget.Kind kind : OverlayBudget.Kind.values()) {
            for (OverlayBudget.Form form : OverlayBudget.forms(kind)) {
                String size = form.width() > 0 && form.height() > 0
                        ? form.width() + "x" + form.height()
                        : "viewport-" + form.insetX() + "-" + form.insetY();
                System.out.printf(Locale.ROOT, "  %-6s %-18s %-11s %-9s %s%n",
                        kind, form.name(), size, pct(form.capWidth()), pct(form.capHeight()));
            }
        }
    }

    private static void printSmallViewportCaps() {
        System.out.println();
        System.out.println("小视口收窄上限（视口宽<" + OverlayBudget.SMALL_VIEWPORT_WIDTH
                + " 或 高<" + OverlayBudget.SMALL_VIEWPORT_HEIGHT + " 时忽略形态自带 cap）：");
        System.out.printf(Locale.ROOT, "  %-6s %-9s %s%n", "kind", "capW", "capH");
        for (OverlayBudget.Kind kind : OverlayBudget.Kind.values()) {
            System.out.printf(Locale.ROOT, "  %-6s %-9s %s%n", kind,
                    pct(OverlayBudget.smallCapWidth(kind)), pct(OverlayBudget.smallCapHeight(kind)));
        }
    }

    private static int printDeclared(double capScale) {
        System.out.println();
        System.out.println("现有页面声明尺寸体检（不改页面，只报数）：");
        int over = 0;
        for (Row row : MATRIX) {
            int vw = row.viewportWidth();
            int vh = row.viewportHeight();
            StringBuilder line = new StringBuilder();
            for (Declared panel : DECLARED) {
                List<OverlayBudget.Form> forms = OverlayBudget.forms(panel.kind());
                double capWidth = forms.get(0).capWidth() * capScale * vw;
                double capHeight = forms.get(0).capHeight() * capScale * vh;
                boolean ok = panel.width() <= capWidth && panel.height() <= capHeight;
                if (!ok) {
                    over++;
                }
                line.append(String.format(Locale.ROOT, " %s=%dx%d %sx%s %s", panel.name(),
                        panel.width(), panel.height(),
                        pct(panel.width() / (double) vw), pct(panel.height() / (double) vh),
                        ok ? "ok" : "OVER"));
            }
            System.out.printf(Locale.ROOT, "  %-12s %-10s%s%n", row.label(), vw + "x" + vh, line);
        }
        System.out.println("  over-budget declarations=" + over);
        return 0;
    }

    private static String pct(double ratio) {
        return String.format(Locale.ROOT, "%.1f%%", ratio * 100.0d);
    }
}
