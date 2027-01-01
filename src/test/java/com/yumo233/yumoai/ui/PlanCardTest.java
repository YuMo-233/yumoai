package com.yumo233.yumoai.ui;

import static java.lang.invoke.MethodType.methodType;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import com.yumo233.yumoai.YumoAi;
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.core.YumoAiTools;

/**
 * 计划卡与计划详情面板：结构、文字、状态机。
 *
 * <p>这一版把「就这么干 / 算了」从卡片搬进了独立详情面板，卡片只留摘要 / 节点链预览 / 状态行，
 * 整张卡可点开。所以老的「卡片上有两个按钮」断言全部换成「卡片没有按钮、详情页才有」。</p>
 */
class PlanCardTest {

    private static final String SCREEN_PAGE = "/yumoai-ai/pages/chat-screen.html";
    private static final String DETAIL_PAGE = "/yumoai-ai/pages/plan-detail.html";
    private static final String CSS = "/yumoai-ai/pages/chat.css";

    @Test void trialActionsHaveSeparateStatusAndEntry() {
        String page = resource(SCREEN_PAGE);
        assertTrue(page.contains("id=\"ya-trial-open\""));
        assertTrue(page.contains("id=\"ya-trial-status\""));
        YumoAiUi.setTrialActions(() -> "模型待核验", () -> {});
        YumoAiUi.setTrialActions(null, null);
    }

    @Test void trialTabMovesBetweenComposerAndEntry() {
        Object entry = new Object();
        Object input = new Object();
        assertSame(entry, YumoAiUi.nextTrialChatFocus(input, entry, input, false));
        assertSame(input, YumoAiUi.nextTrialChatFocus(entry, entry, input, true));
        assertSame(entry, YumoAiUi.nextTrialChatFocus(null, entry, input, false));
        assertSame(input, YumoAiUi.nextTrialChatFocus(null, entry, input, true));
    }

    @Test void trialEntryAcceptsBothEnterKeysAndSpace() {
        assertTrue(YumoAiUi.isTrialActivationKey(GLFW.GLFW_KEY_ENTER));
        assertTrue(YumoAiUi.isTrialActivationKey(GLFW.GLFW_KEY_KP_ENTER));
        assertTrue(YumoAiUi.isTrialActivationKey(GLFW.GLFW_KEY_SPACE));
        assertFalse(YumoAiUi.isTrialActivationKey(GLFW.GLFW_KEY_TAB));
    }

    @Test
    void localOrderKeepsOrdinaryChatAndCanBeRemoved() {
        assertNull(YumoAiUi.handleLocalText("就地扎营"));
        try {
            YumoAiUi.setLocalTextHandler(text -> "就地扎营".equals(text) ? "待确认" : null);
            assertNull(YumoAiUi.handleLocalText("这里能扎营吗"));
            assertNull(YumoAiUi.handleLocalText("  "));
            assertEquals("待确认", YumoAiUi.handleLocalText("就地扎营"));
        } finally {
            YumoAiUi.setLocalTextHandler(null);
        }
        assertNull(YumoAiUi.handleLocalText("就地扎营"));
    }

    @AfterEach
    void tearDown() {
        YumoAi.setPlanCancelHandler(null);
        YumoAiTools.setPlanConfirmHandler(null);
        YumoAiTools.setPlanCardListener(null);
        YumoAiTools.setPlanListener(null);
        PlanCard.clear();
    }

    // ------------------------------------------------------------------ 读资源

    private static String resource(String name) {
        try (InputStream in = PlanCardTest.class.getResourceAsStream(name)) {
            assertNotNull(in, "找不到资源 " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("读不到资源 " + name, e);
        }
    }

    private static String cssBlock(String css, String selector) {
        int at = css.indexOf(selector);
        assertTrue(at >= 0, "css 里没有 " + selector);
        int open = css.indexOf('{', at);
        int close = css.indexOf('}', open);
        return css.substring(open + 1, close);
    }

    private static ApiPlan plan(String summary, String risk, String... steps) {
        ApiPlan plan = new ApiPlan();
        plan.summary = summary;
        plan.risk = risk;
        for (int i = 0; i < steps.length; i += 2) {
            plan.steps.add(new ApiPlan.Step(steps[i], i + 1 < steps.length ? steps[i + 1] : ""));
        }
        return plan;
    }

    // ------------------------------------------------------------------ 卡片骨架

    @Test
    @DisplayName("卡片只剩摘要 / 节点链 / 状态 / 风险四行，决定按钮不在卡片里")
    void cardHasNoDecisionButtons() {
        String page = resource(SCREEN_PAGE);
        for (String id : new String[] { "ya-plan", "ya-plan-summary", "ya-plan-steps", "ya-plan-state", "ya-plan-risk" }) {
            assertTrue(page.contains("id=\"" + id + "\""), "页面缺 " + id);
        }
        assertFalse(page.contains("ya-plan-confirm"), "「就这么干」不该还在卡片里");
        assertFalse(page.contains("ya-plan-cancel"), "「算了」不该还在卡片里");
        // 顺序：日志 → 计划卡 → 状态行（老门禁 G20 的纵向叠放前提）
        assertTrue(page.indexOf("id=\"ya-log\"") < page.indexOf("id=\"ya-plan\""));
        assertTrue(page.indexOf("id=\"ya-plan\"") < page.indexOf("id=\"ya-status\""));
    }

    @Test
    @DisplayName("详情页骨架：状态 / 摘要 / 节点链 / 风险 + 三个决定按钮")
    void detailPageSkeleton() {
        String page = resource(DETAIL_PAGE);
        for (String id : new String[] {
                "ya-detail-close", "ya-detail-status", "ya-detail-summary", "ya-detail-chain",
                "ya-detail-risk", "ya-detail-cancel", "ya-detail-revise", "ya-detail-exec" }) {
            assertTrue(page.contains("id=\"" + id + "\""), "详情页缺 " + id);
        }
        assertTrue(page.contains("取消计划"), "缺「取消计划」按钮文案");
        assertTrue(page.contains("继续规划"), "缺「继续规划」按钮文案");
        assertTrue(page.contains("执行计划"), "缺「执行计划」按钮文案");
        assertTrue(page.contains("mode=gui"), "详情页也要走 gui 视口，否则 GUI 缩放下会错位");
    }

    @Test
    @DisplayName("样式：卡片不再内部滚动，详情页的节点链才是唯一滚动区")
    void stylesKeepCardFlatAndDetailScrollable() {
        String css = resource(CSS);
        String steps = cssBlock(css, "#ya-plan-steps");
        assertFalse(steps.contains("overflow-y: auto"), "卡片里的步骤区不该自己滚（细节去详情页看）");
        assertTrue(steps.contains("overflow: hidden"), steps);

        String plan = cssBlock(css, "#ya-plan");
        assertTrue(plan.contains("max-height"), plan);
        assertTrue(plan.contains("cursor: pointer"), "整卡可点开，光标要变成手型：" + plan);

        String chain = cssBlock(css, ".ya-detail-chain");
        assertTrue(chain.contains("overflow-y: auto"), "详情页的节点链要能滚：" + chain);

        String panel = cssBlock(css, ".ya-detail-panel");
        assertTrue(panel.contains("position: fixed"), panel);
        assertTrue(panel.contains("100vw") || panel.contains("100vh"), "面板要按视口收窄/限高：" + panel);
    }

    // ------------------------------------------------------------------ 节点链

    @Test
    @DisplayName("节点链：每步一行、中间单独一行箭头、连接词是「先 / 然后 / 最后」")
    void chainIsVerticalWithPlainConnectors() {
        ApiPlan p = plan("先攒兵再打仗", "", "攒粮", "把粮仓补满", "征兵", "补到五千", "出兵", "打西边");
        String html = PlanCard.chainHtml(p);
        assertTrue(html.contains("ya-plan-chain"), html);
        assertTrue(html.contains(">先<"), "第一步用「先」：" + html);
        assertTrue(html.contains(">然后<"), "第二步用「然后」：" + html);
        assertTrue(html.contains(">最后<"), "最后一步用「最后」：" + html);
        assertEquals(2, count(html, "class=\"ya-plan-arrow\""), "三步之间两个箭头：" + html);
        assertEquals(3, count(html, "class=\"ya-plan-node\""), html);
        // 箭头在节点之间，不在同一行里（每步独占一行）
        assertTrue(html.indexOf("ya-plan-arrow") > html.indexOf("攒粮"), "箭头在第一步之后：" + html);
        assertTrue(html.indexOf("ya-plan-arrow") < html.indexOf("征兵"), "箭头在第二步之前：" + html);
    }

    @Test
    @DisplayName("卡片预览只画前两步 + 一句「还有 N 步」")
    void previewStopsAfterTwoSteps() {
        ApiPlan p = plan("五步计划", "", "一", "a", "二", "b", "三", "c", "四", "d", "五", "e");
        String preview = PlanCard.previewChainHtml(p);
        assertEquals(2, count(preview, "class=\"ya-plan-node\""), preview);
        assertTrue(preview.contains("还有 3 步"), preview);
        assertTrue(preview.contains("点开看全的"), preview);

        String full = PlanCard.chainHtml(p);
        assertEquals(5, count(full, "class=\"ya-plan-node\""), full);
        assertFalse(full.contains("还有"), full);
    }

    @Test
    @DisplayName("详情页最多画 6 步（模型给二十步也不撑爆界面）")
    void chainCapsAtSixSteps() {
        String[] steps = new String[20];
        for (int i = 0; i < steps.length; i++) {
            steps[i] = "第 " + i + " 步";
        }
        ApiPlan p = plan("很多步", "", steps);
        assertEquals(PlanCard.MAX_STEPS, count(PlanCard.chainHtml(p), "class=\"ya-plan-node\""));
    }

    @Test
    @DisplayName("摘要和步骤文字都转义（计划里有 < 也不会把页面搞坏）")
    void textIsEscaped() {
        ApiPlan p = plan("<b>造反</b>", "有 <风险>", "打 <城>", "带 & 兵");
        String summary = PlanCard.summaryHtml(p);
        assertFalse(summary.contains("<b>造反"), summary);
        assertTrue(summary.contains("&lt;b&gt;造反"), summary);
        assertTrue(summary.contains("展开"), "卡片摘要后面要挂行内「展开」：" + summary);

        String chain = PlanCard.chainHtml(p);
        assertFalse(chain.contains("<城>"), chain);
        assertTrue(chain.contains("&lt;城&gt;"), chain);

        String risk = PlanCard.riskHtml(p);
        assertTrue(risk.contains("&lt;风险&gt;"), risk);
    }

    @Test
    @DisplayName("没风险就不出风险行")
    void riskRowAppearsOnlyWhenPresent() {
        assertTrue(PlanCard.riskHtml(plan("攒兵", "", "一", "a")).isEmpty());
        assertFalse(PlanCard.riskHtml(plan("攒兵", "粮价会涨", "一", "a")).isEmpty());
    }

    // ------------------------------------------------------------------ 状态机

    @Test
    @DisplayName("新计划：待确认，可以决定")
    void freshPlanIsPending() {
        PlanCard.show(plan("攒兵", "", "一", "a"));
        assertNotNull(PlanCard.current());
        assertEquals("待确认", PlanCard.statusText());
        assertTrue(PlanCard.canDecide());
        assertEquals("<span class=\"ya-plan-state\">待确认</span>", PlanCard.statusHtml());
    }

    @Test
    @DisplayName("执行计划：只调一次处理器，状态变「已确认」，之后不能再点")
    void confirmCallsHandlerOnceAndLocksThePlan() {
        AtomicInteger calls = new AtomicInteger();
        ApiPlan p = plan("攒兵", "", "一", "a");
        YumoAiTools.setPlanConfirmHandler(received -> {
            assertSame(p, received);
            assertSame(PlanCard.ConfirmOutcome.NO_PLAN, PlanCard.confirm());
            calls.incrementAndGet();
        });
        PlanCard.show(p);

        assertSame(PlanCard.ConfirmOutcome.ACCEPTED, PlanCard.confirm());
        assertEquals(1, calls.get());
        assertEquals("已确认", PlanCard.statusText());
        assertFalse(PlanCard.canDecide(), "确认过就不能再确认一次");
        assertSame(PlanCard.ConfirmOutcome.NO_PLAN, PlanCard.confirm());
        assertEquals(1, calls.get(), "第二次点不该再调处理器");
        assertNotNull(PlanCard.current(), "计划留着给玩家看回执");
    }

    @Test
    void progressTracksOnlyTheConfirmedCard() {
        ApiPlan first = plan("开拓", "", "出发", "东边");
        PlanCard.show(first);
        assertFalse(PlanCard.updateProgress(first, "命令已受理"));
        YumoAiTools.setPlanConfirmHandler(p -> {});
        assertSame(PlanCard.ConfirmOutcome.ACCEPTED, PlanCard.confirm());
        String key = PlanCard.key(first);
        assertTrue(PlanCard.updateProgress(first, "等待回执"));
        assertFalse(key.equals(PlanCard.key(first)));
        assertEquals("等待回执", PlanCard.detailStatusText());
        assertFalse(PlanCard.canConfirm());
        ApiPlan next = plan("开拓", "", "出发", "东边");
        PlanCard.show(next);
        PlanCard.confirm();
        assertFalse(PlanCard.updateProgress(first, "未执行"));
        assertEquals("已确认", PlanCard.statusText());
        PlanCard.clear();
        assertFalse(PlanCard.updateProgress(next, "已受理"));
    }

    @Test
    @DisplayName("取消计划：状态变「已取消」，计划不消失，也不能再执行")
    void cancelKeepsPlanButLocksIt() {
        AtomicInteger calls = new AtomicInteger();
        YumoAiTools.setPlanConfirmHandler(p -> calls.incrementAndGet());
        PlanCard.show(plan("攒兵", "", "一", "a"));

        assertTrue(PlanCard.cancel());
        assertEquals("已取消", PlanCard.statusText());
        assertFalse(PlanCard.canDecide());
        assertNotNull(PlanCard.current());
        assertSame(PlanCard.ConfirmOutcome.NO_PLAN, PlanCard.confirm());
        assertEquals(0, calls.get(), "取消过的计划不该还能被执行");
        assertFalse(PlanCard.cancel(), "已经取消的不再重复取消");
    }

    @Test
    void playerCancellationNotifiesOnceWithTheOriginalPlanAfterStateChanges() {
        ApiPlan pending = plan("攒粮", "", "运粮", "送到粮仓");
        List<ApiPlan> notifiedPlans = new ArrayList<>();
        List<PlanCard.Status> notifiedStatuses = new ArrayList<>();
        YumoAi.setPlanCancelHandler(cancelled -> {
            notifiedPlans.add(cancelled);
            notifiedStatuses.add(PlanCard.status());
        });
        PlanCard.show(pending);

        YumoAiUi.cancelCurrentPlan();
        YumoAiUi.cancelCurrentPlan();

        assertEquals(1, notifiedPlans.size());
        assertSame(pending, notifiedPlans.getFirst());
        assertEquals(List.of(PlanCard.Status.CANCELLED), notifiedStatuses);
        assertSame(pending, PlanCard.current());
    }

    @Test
    void discardedAndConfirmedCardsDoNotNotifyCancellation() {
        List<ApiPlan> notifiedPlans = new ArrayList<>();
        YumoAi.setPlanCancelHandler(notifiedPlans::add);
        ApiPlan discarded = plan("攒粮", "");
        PlanCard.show(discarded);
        YumoAiUi.discardPendingPlan(discarded);
        assertNull(PlanCard.current());
        YumoAiUi.cancelCurrentPlan();

        PlanCard.show(plan("种田", ""));
        YumoAi.setPlanConfirmHandler(confirmed -> { });
        assertSame(PlanCard.ConfirmOutcome.ACCEPTED, PlanCard.confirm());
        YumoAiUi.cancelCurrentPlan();

        assertEquals(PlanCard.Status.CONFIRMED, PlanCard.status());
        assertTrue(notifiedPlans.isEmpty());
    }

    @Test
    @DisplayName("没人接手执行：状态「处理失败」，计划留着")
    void confirmWithoutHandlerMarksFailed() {
        PlanCard.show(plan("攒兵", "", "一", "a"));
        assertSame(PlanCard.ConfirmOutcome.FAILED, PlanCard.confirm());
        assertEquals("处理失败", PlanCard.statusText());
        assertNotNull(PlanCard.current());
        assertFalse(PlanCard.canDecide());
    }

    @Test
    void submittedAdvisoryPlanCanBeRevisedButCannotCallTheHandler() {
        String reason = "这轮没有准备可提交的动作。";
        AtomicInteger calls = new AtomicInteger();
        YumoAiTools.setPlanListener(p -> p.blockConfirmation(reason));
        YumoAiTools.setPlanCardListener(PlanCard::show);
        YumoAiTools.setPlanConfirmHandler(p -> calls.incrementAndGet());

        assertTrue(YumoAiTools.submitPlan(plan("发展科技", "", "增产", "先查看粮仓").toJson()).ok);
        assertEquals("仅供参考", PlanCard.statusText());
        assertTrue(PlanCard.detailStatusText().contains(reason));
        assertTrue(PlanCard.canDecide(), "参考计划仍可取消或修改");
        assertFalse(PlanCard.canConfirm());
        assertSame(PlanCard.ConfirmOutcome.BLOCKED, PlanCard.confirm());
        assertEquals(0, calls.get());
        assertEquals("", ApiPlan.parse(PlanCard.current().toJson()).confirmationProblem());
    }

    @Test
    void handlerCanRefuseAPlanAndGiveTheCardAReason() {
        String reason = "军队的目标城已经易主。";
        YumoAiTools.setPlanConfirmHandler(p -> p.blockConfirmation(reason));
        PlanCard.show(plan("出兵", "", "核对目的地", "再下令"));

        assertTrue(PlanCard.canConfirm());
        assertSame(PlanCard.ConfirmOutcome.BLOCKED, PlanCard.confirm());
        assertEquals("处理失败。" + reason, PlanCard.detailStatusText());
        assertFalse(PlanCard.canConfirm());
    }

    @Test
    @DisplayName("没有计划时的几个入口都不炸")
    void noPlanIsSafe() {
        assertNull(PlanCard.current());
        assertNull(PlanCard.status());
        assertEquals("", PlanCard.statusText());
        assertFalse(PlanCard.canDecide());
        assertSame(PlanCard.ConfirmOutcome.NO_PLAN, PlanCard.confirm());
        assertFalse(PlanCard.cancel());
        assertEquals("", PlanCard.statusHtml());
        assertEquals("", PlanCard.summaryHtml(null));
        assertEquals("", PlanCard.chainHtml(null));
        assertEquals("", PlanCard.riskHtml(null));
        assertEquals("", PlanCard.key(null));
    }

    @Test
    @DisplayName("新计划替换旧的：状态回到「待确认」")
    void newPlanReplacesOldAndResetsStatus() {
        PlanCard.show(plan("攒兵", "", "一", "a"));
        PlanCard.cancel();
        assertEquals("已取消", PlanCard.statusText());

        PlanCard.show(plan("改去种田", "", "一", "a"));
        assertEquals("待确认", PlanCard.statusText());
        assertTrue(PlanCard.canDecide());
        assertEquals("改去种田", PlanCard.current().summary);
    }

    @Test
    @DisplayName("指纹：内容变了、只是状态变了，都要换指纹")
    void keyTracksContentAndStatus() {
        ApiPlan p = plan("攒兵", "", "一", "a");
        PlanCard.show(p);
        String pending = PlanCard.key(p);
        PlanCard.cancel();
        String cancelled = PlanCard.key(p);
        assertFalse(pending.equals(cancelled), "状态变了指纹必须变，否则卡片停在「待确认」");
        assertTrue(cancelled.endsWith("已取消"), cancelled);
    }

    @Test
    @DisplayName("状态枚举缺失：保留首次加载错误，后续渲染看不到半初始化的计划")
    void missingStatusDoesNotPublishUninitializedCard() throws Throwable {
        String cardName = PlanCard.class.getName();
        class MissingStatusLoader extends ClassLoader {
            MissingStatusLoader() {
                super(PlanCard.class.getClassLoader());
            }

            Class<?> defineCard(byte[] bytecode) {
                return defineClass(cardName, bytecode, 0, bytecode.length);
            }

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(cardName + "$Status")) {
                    throw new ClassNotFoundException(name);
                }
                return super.loadClass(name, resolve);
            }
        }

        Class<?> isolatedCard;
        try (InputStream in = PlanCard.class.getResourceAsStream("PlanCard.class")) {
            assertNotNull(in);
            isolatedCard = new MissingStatusLoader().defineCard(in.readAllBytes());
        }
        var lookup = MethodHandles.privateLookupIn(isolatedCard, MethodHandles.lookup());
        var show = lookup.findStatic(isolatedCard, "show", methodType(void.class, ApiPlan.class));
        var current = lookup.findStatic(isolatedCard, "current", methodType(ApiPlan.class));
        var statusText = lookup.findStatic(isolatedCard, "statusText", methodType(String.class));
        var key = lookup.findStatic(isolatedCard, "key", methodType(String.class, ApiPlan.class));
        ApiPlan p = plan("攒兵", "", "一", "a");

        var error = assertThrows(NoClassDefFoundError.class, () -> {
            show.invokeExact(p);
        });
        assertEquals(cardName.replace('.', '/') + "$Status", error.getMessage());
        assertNull((ApiPlan) current.invokeExact());
        assertEquals("", (String) statusText.invokeExact());
        assertTrue(((String) key.invokeExact(p)).endsWith("\u0001"));
    }

    @Test
    @DisplayName("清空后什么都不剩")
    void clearResetsEverything() {
        PlanCard.show(plan("攒兵", "", "一", "a"));
        PlanCard.clear();
        assertNull(PlanCard.current());
        assertNull(PlanCard.status());
        assertFalse(PlanCard.canDecide());
    }

    // ------------------------------------------------------------------ 版本与注册

    @Test
    @DisplayName("页面版本号两个文件同号，且不回到旧号（详情页是这一版新增的）")
    void pageVersionsAgree() throws IOException {
        Path root = Path.of("src/main/resources/yumoai-ai");
        String a = Files.readString(root.resolve("pages/version.txt")).trim();
        String b = Files.readString(root.resolve("version.txt")).trim();
        assertEquals(a, b);
        assertTrue(Integer.parseInt(a) >= 13, "加了详情页，版本号要 >= 13：" + a);
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        int at = 0;
        while ((at = haystack.indexOf(needle, at)) >= 0) {
            n++;
            at += needle.length();
        }
        return n;
    }
}
