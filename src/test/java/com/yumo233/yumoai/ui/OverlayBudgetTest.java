package com.yumo233.yumoai.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 覆盖层尺寸预算（{@link OverlayBudget}）纯函数单测。
 *
 * <p>守三件事：①每档 GUI 档位（1/2/3/4/5）下预算都装得下，且随档位正确退化；
 * ②任何视口下算出的尺寸都不超自己形态的占屏比上限，且随视口变大单调不减；
 * ③分区图里硬冲突（压快捷栏、双侧栏互撞）在合法视口下必须为空。
 *
 * <p>不变式（改预算表就得同步改这里）：GUI 视口 = 窗口像素 ÷ 档位，
 * 1 CSS px = 1 GUI px，原版地板 320×240。
 */
class OverlayBudgetTest {

    /** 门禁矩阵：窗口像素 × 档位（含 320×240 地板与两个纯算高档）。 */
    private static final int[][] MATRIX = {
            {1536, 864, 1},
            {1536, 864, 2},
            {1536, 864, 3},
            {854, 480, 2},
            {1024, 768, 2},
            {1280, 548, 2},
            {1920, 1080, 4},
            {2560, 1440, 5},
            {320, 240, 1},
    };

    @Test
    @DisplayName("视口换算：窗口像素 ÷ 档位，且不小于 1")
    void guiViewportConversion() {
        assertEquals(1536, OverlayBudget.guiViewportWidth(1536, 1));
        assertEquals(512, OverlayBudget.guiViewportWidth(1536, 3));
        assertEquals(288, OverlayBudget.guiViewportHeight(864, 3));
        assertEquals(768, OverlayBudget.guiViewportWidth(1536, 2));
        assertEquals(432, OverlayBudget.guiViewportHeight(864, 2));
        assertEquals(1, OverlayBudget.guiViewportWidth(1, 5));
        assertEquals(1, OverlayBudget.guiViewportHeight(0, 0));
    }

    @Test
    @DisplayName("原版锚点常量：改一个都算改契约")
    void vanillaAnchors() {
        assertEquals(320, OverlayBudget.MIN_GUI_VIEWPORT_WIDTH);
        assertEquals(240, OverlayBudget.MIN_GUI_VIEWPORT_HEIGHT);
        assertEquals(182, OverlayBudget.VANILLA_HOTBAR_WIDTH);
        assertEquals(22, OverlayBudget.VANILLA_HOTBAR_HEIGHT);
        assertEquals(40, OverlayBudget.VANILLA_BOTTOM_MARGIN);
        assertEquals(320, OverlayBudget.VANILLA_CHAT_WIDTH);
        assertEquals(180, OverlayBudget.VANILLA_CHAT_HEIGHT);
        assertEquals(0.4375d, OverlayBudget.VANILLA_UNFOCUSED_PCT, 1.0e-9);
        assertEquals(176, OverlayBudget.VANILLA_INVENTORY_WIDTH);
    }

    @Test
    @DisplayName("门禁矩阵 9 行 × 3 类：全部装得下")
    void matrixAllFit() {
        for (int[] row : MATRIX) {
            int vw = OverlayBudget.guiViewportWidth(row[0], row[2]);
            int vh = OverlayBudget.guiViewportHeight(row[1], row[2]);
            for (OverlayBudget.Kind kind : OverlayBudget.Kind.values()) {
                OverlayBudget.Budget budget = OverlayBudget.budget(kind, vw, vh);
                assertTrue(budget.fits(), () -> row[0] + "x" + row[1] + "@" + row[2]
                        + " " + kind + " 装不下：" + budget.form());
                assertTrue(budget.width() > 0 && budget.height() > 0);
            }
        }
    }

    @Test
    @DisplayName("档位越高（视口越小）形态越退化，且不越预算上限")
    void degradesWithGuiScale() {
        String[] expected = {
                "persistent-full", "persistent-full", "persistent-compact", "persistent-micro", "persistent-micro",
        };
        for (int scale = 1; scale <= 5; scale++) {
            final int fs = scale;
            int vw = OverlayBudget.guiViewportWidth(1536, scale);
            int vh = OverlayBudget.guiViewportHeight(864, scale);
            OverlayBudget.Budget budget = OverlayBudget.budget(OverlayBudget.Kind.PERSISTENT, vw, vh);
            assertEquals(expected[scale - 1], budget.form(), () -> "1536x864@" + fs + " 形态不符");
            assertTrue(budget.shareWidth() <= budget.capWidth() + 1.0e-9);
            assertTrue(budget.shareHeight() <= budget.capHeight() + 1.0e-9);
        }
    }

    @Test
    @DisplayName("极端窄视口 320×240 仍可用，200×120 判装不下")
    void extremeViewports() {
        for (OverlayBudget.Kind kind : OverlayBudget.Kind.values()) {
            OverlayBudget.Budget floor = OverlayBudget.budget(kind, 320, 240);
            assertTrue(floor.fits(), () -> "320x240 " + kind + " 应可用");
        }
        assertFalse(OverlayBudget.budget(OverlayBudget.Kind.PERSISTENT, 200, 120).fits());
        assertFalse(OverlayBudget.budget(OverlayBudget.Kind.RAIL, 180, 120).fits());
    }

    @Test
    @DisplayName("变异自检：上限腰斩后必须报装不下")
    void capScaleMutationMustFail() {
        int failures = 0;
        for (int[] row : MATRIX) {
            int vw = OverlayBudget.guiViewportWidth(row[0], row[2]);
            int vh = row[1] / row[2];
            for (OverlayBudget.Kind kind : OverlayBudget.Kind.values()) {
                if (!OverlayBudget.budget(kind, vw, vh, 0.5d).fits()) {
                    failures++;
                }
            }
        }
        assertTrue(failures >= 3, "cap-scale=0.5 应当大面积报红，实际 failures=" + failures);
    }

    @Test
    @DisplayName("网格穷举：任何视口都不超上限，且随视口变大单调不减")
    void gridNeverExceedsCapAndIsMonotonic() {
        for (int vw = OverlayBudget.MIN_GUI_VIEWPORT_WIDTH; vw <= 2560; vw += 16) {
            for (int vh = OverlayBudget.MIN_GUI_VIEWPORT_HEIGHT; vh <= 1440; vh += 64) {
                final int fw = vw;
                final int fh = vh;
                for (OverlayBudget.Kind kind : OverlayBudget.Kind.values()) {
                    OverlayBudget.Budget budget = OverlayBudget.budget(kind, fw, fh);
                    if (!budget.fits()) {
                        continue;
                    }
                    assertTrue(budget.shareWidth() <= budget.capWidth() + 1.0e-9,
                            () -> fw + "x" + fh + " " + kind + " 宽超上限");
                    assertTrue(budget.shareHeight() <= budget.capHeight() + 1.0e-9,
                            () -> fw + "x" + fh + " " + kind + " 高超上限");
                    OverlayBudget.Budget wider = OverlayBudget.budget(kind, fw + 16, fh);
                    assertTrue(wider.width() >= budget.width(),
                            () -> fw + "x" + fh + " " + kind + " 变宽后预算反而变小");
                }
            }
        }
    }

    @Test
    @DisplayName("最小可用形态存在，且是形态表最后一个")
    void minFormIsLastForm() {
        for (OverlayBudget.Kind kind : OverlayBudget.Kind.values()) {
            List<OverlayBudget.Form> forms = OverlayBudget.forms(kind);
            assertFalse(forms.isEmpty());
            assertNotNull(OverlayBudget.minForm(kind));
            assertEquals(forms.get(forms.size() - 1), OverlayBudget.minForm(kind));
            assertTrue(OverlayBudget.minForm(kind).resolveWidth(320) > 0);
            assertTrue(OverlayBudget.minForm(kind).resolveHeight(240) > 0);
        }
    }

    @Test
    @DisplayName("分区：合法视口无硬冲突，窄视口只许单侧栏")
    void partitionHasNoHardConflict() {
        for (int[] row : MATRIX) {
            int vw = OverlayBudget.guiViewportWidth(row[0], row[2]);
            int vh = row[1] / row[2];
            OverlayBudget.Budget hud = OverlayBudget.budget(OverlayBudget.Kind.PERSISTENT, vw, vh);
            OverlayBudget.Budget rail = OverlayBudget.budget(OverlayBudget.Kind.RAIL, vw, vh);
            OverlayBudget.Budget modal = OverlayBudget.budget(OverlayBudget.Kind.MODAL, vw, vh);

            OverlayBudget.Partition single = OverlayBudget.partition(vw, vh, hud, rail, modal);
            assertTrue(single.valid(), () -> vw + "x" + vh + " 单侧栏分区有硬冲突：" + single.hard());
            assertNotNull(single.hud());
            assertNotNull(single.modal());

            if (OverlayBudget.railSlots(vw, rail.width()) == 2) {
                OverlayBudget.Partition both = OverlayBudget.partition(vw, vh, hud, rail, modal, true);
                assertTrue(both.valid(), () -> vw + "x" + vh + " 双侧栏分区有硬冲突：" + both.hard());
                assertNotNull(both.railLeft());
                assertNotNull(both.railRight());
            } else {
                OverlayBudget.Partition both = OverlayBudget.partition(vw, vh, hud, rail, modal, true);
                assertFalse(both.valid(), () -> vw + "x" + vh + " 窄视口强塞双侧栏应报硬冲突");
            }
        }
    }

    @Test
    @DisplayName("分区：常驻 HUD 条贴底不压快捷栏，弹窗居中")
    void partitionPlacement() {
        int vw = 768;
        int vh = 432;
        OverlayBudget.Budget hud = OverlayBudget.budget(OverlayBudget.Kind.PERSISTENT, vw, vh);
        OverlayBudget.Budget modal = OverlayBudget.budget(OverlayBudget.Kind.MODAL, vw, vh);
        OverlayBudget.Partition partition = OverlayBudget.partition(vw, vh, hud, null, modal);

        assertEquals(OverlayBudget.AUI_HUD_LEFT, partition.hud().x());
        assertEquals(vh - OverlayBudget.AUI_HUD_BOTTOM - hud.height(), partition.hud().y());
        assertTrue(partition.hud().bottom() <= vh - OverlayBudget.VANILLA_HOTBAR_HEIGHT,
                "HUD 底边必须留在快捷栏上方");
        assertEquals((vw - modal.width()) / 2, partition.modal().x());
        assertEquals((vh - modal.height()) / 2, partition.modal().y());
    }

    @Test
    @DisplayName("分区：空输入不崩（三类都可为 null）")
    void partitionToleratesNulls() {
        OverlayBudget.Partition partition = OverlayBudget.partition(320, 240, null, null, null);
        assertTrue(partition.valid());
        assertEquals(3, partition.reserved().size());
    }
}