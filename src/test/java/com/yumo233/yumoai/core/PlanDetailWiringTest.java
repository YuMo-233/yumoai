package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.Arrays;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.api.ApiPlan;

/**
 * 计划详情面板的接线：页面登记、系统提示里的「用人话写计划」、改计划时计划原文的去向。
 *
 * <p>三件事都在「不进玩家眼睛、但模型必须看到」这条线上，最容易漏的是页面没登记进
 * {@code PAGE_FILES} —— 那样 jar 里没这个文件，客户端一开详情页就空。</p>
 */
class PlanDetailWiringTest {

    @AfterEach
    void tearDown() {
        YumoAiTools.setPlanConfirmHandler(null);
        YumoAiTools.setPlanCardListener(null);
        YumoAiTools.setPlanListener(null);
        YumoAiSession.history().clear();
    }

    @Test
    @DisplayName("详情页登记进 PAGE_FILES，且 jar 里真的有这个文件")
    void detailPageIsRegisteredAndPackaged() {
        assertTrue(Arrays.asList(YumoAiRuntime.PAGE_FILES).contains("plan-detail.html"),
                "PAGE_FILES 里没有 plan-detail.html：" + Arrays.toString(YumoAiRuntime.PAGE_FILES));
        try (InputStream in = PlanDetailWiringTest.class.getResourceAsStream("/yumoai-ai/pages/plan-detail.html")) {
            assertNotNull(in, "jar 里没有 /yumoai-ai/pages/plan-detail.html");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    @DisplayName("有计划接收方时系统提示里带「用人话写计划」，没有时一个字都不加")
    void planRuleOnlyWhenPlansAreUsable() {
        String plain = YumoAiSession.resolveSystemPrompt("随便说说");
        assertFalse(plain.contains("交计划时怎么写"), "没计划接收方不该多这段：" + plain);

        YumoAiTools.setPlanListener(plan -> { });
        String withRule = YumoAiSession.resolveSystemPrompt("随便说说");
        assertTrue(withRule.contains("交计划时怎么写"), withRule);
        assertTrue(withRule.contains("人话"), withRule);
        assertTrue(withRule.startsWith(plain), "基础提示要在最前面，别被这段顶掉：" + withRule);
    }

    @Test
    @DisplayName("submit_plan 的工具描述里也写了这条人话规则（模型看工具时也躲不掉）")
    void planToolDescriptionCarriesTheRule() {
        YumoAiTools.setPlanListener(plan -> { });
        String desc = YumoAiTools.find("submit_plan").description();
        assertTrue(desc.contains("人话"), desc);
        assertTrue(desc.contains("工具名"), desc);
        assertTrue(desc.contains("等工具返回成功"), desc);
        assertTrue(desc.contains("提交会结束本轮"), desc);
    }

    @Test
    @DisplayName("改计划：计划原文在附加系统段落里，拼在基础提示后面")
    void revisionExtraCarriesPlanText() {
        ApiPlan plan = new ApiPlan();
        plan.summary = "先攒粮再征兵";
        plan.steps.add(new ApiPlan.Step("攒粮", "把粮仓补满"));
        String json = plan.toJson();

        String extra = YumoAiClient.revisionExtra(json);
        assertTrue(extra.contains(json), "计划原文得原样带过去：" + extra);
        assertTrue(extra.contains("重新准备动作"), extra);
        assertTrue(extra.contains("等动作工具返回成功后再用 submit_plan"), extra);

        String composed = YumoAiClient.composeSystemPrompt("基础提示", extra);
        assertTrue(composed.startsWith("基础提示"), composed);
        assertTrue(composed.contains(json), composed);
        assertEquals("基础提示", YumoAiClient.composeSystemPrompt("基础提示", null));
        assertEquals("基础提示", YumoAiClient.composeSystemPrompt("基础提示", "  "));
    }

    @Test
    @DisplayName("改计划的指令进历史当用户话，计划原文不进历史（下次请求不会把它当聊天记录带回去）")
    void revisionInstructionIsHistoryTextButPlanIsNot() {
        String json = new ApiPlan().toJson();
        YumoAiSession.history().addUser("别打仗，先攒粮");
        String params = String.valueOf(YumoAiSession.history().toParams());
        assertTrue(params.contains("别打仗，先攒粮"), params);
        assertFalse(params.contains("submit_plan"), "计划改法的系统指令不该混进消息：" + params);
        assertFalse(params.contains(json), "计划原文不该混进消息：" + params);
    }
}
