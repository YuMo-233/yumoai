package com.yumo233.yumoai.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 计划文字清洗：模型照抄工具定义时，展示前要剃成人话。
 *
 * <p>只断言「内部名字没了、人话还在」，不断言标点级别的逐字结果 ——
 * 清洗规则还会调，钉死整句反而天天误报。</p>
 */
class PlanTextTest {

    @Test
    @DisplayName("「使用 send_mail 工具…kind 为 declare_war」剃完只剩人话")
    void stripsToolAndFieldNames() {
        String raw = "使用 send_mail 工具给 #2 号国（赤岩王国）发送 kind 为 declare_war 的信件";
        String clean = PlanText.clean(raw);
        assertFalse(clean.contains("send_mail"), clean);
        assertFalse(clean.contains("declare_war"), clean);
        assertFalse(clean.toLowerCase().contains("kind"), clean);
        assertFalse(clean.contains("使用"), clean);
        assertTrue(clean.contains("赤岩王国"), clean);
        assertTrue(clean.contains("信件"), clean);
    }

    @Test
    @DisplayName("纯内部名字的句子剃完是空串（调用方据此判「这句没法给玩家看」）")
    void allInternalsBecomeEmpty() {
        assertEquals("", PlanText.clean("send_mail"));
        assertEquals("", PlanText.clean("set_city_policy"));
        assertEquals("", PlanText.clean("  "));
        assertEquals("", PlanText.clean(null));
        assertEquals("", PlanText.clean("{}"));
    }

    @Test
    @DisplayName("人话原样保留：中文、数字、专有名词都不动")
    void keepsPlainChinese() {
        assertEquals("把主城改成征兵", PlanText.clean("把主城改成征兵"));
        assertEquals("向赤岩王国发出宣战书", PlanText.clean("向赤岩王国发出宣战书"));
        assertTrue(PlanText.clean("先攒粮，再征兵").contains("先攒粮"));
    }

    @Test
    @DisplayName("换行压成空格，不把一步变成两行")
    void flattensNewlines() {
        String clean = PlanText.clean("先攒粮\n再征兵\r\n最后出兵");
        assertFalse(clean.contains("\n"));
        assertFalse(clean.contains("\r"));
        assertTrue(clean.contains("先攒粮"));
        assertTrue(clean.contains("出兵"));
    }

    @Test
    @DisplayName("空括号和重复标点不留给玩家看")
    void dropsEmptyBracketsAndDuplicatePunctuation() {
        assertFalse(PlanText.clean("攒兵（）").contains("（"));
        assertFalse(PlanText.clean("攒兵，，出兵").contains("，，"));
    }

    // ------------------------------------------------------------------ AiPlan.parse 接线

    @Test
    @DisplayName("parse 出来的计划已经清洗过：玩家看到的是人话")
    void parseCleansSteps() {
        String json = "{\"summary\":\"把赤岩王国的城都改成征兵\","
                + "\"steps\":[{\"title\":\"使用 set_city_policy 工具\",\"detail\":\"把主城改成征兵\"},"
                + "{\"title\":\"攒粮\",\"detail\":\"把粮仓补满\"}],"
                + "\"risk\":\"kind 为 warning 的提示\"}";
        AiPlan plan = AiPlan.parse(json);
        assertEquals(2, plan.steps.size(), plan.toJson());
        for (AiPlan.Step step : plan.steps) {
            assertFalse(step.title.contains("set_city_policy"), step.title);
            assertFalse(step.detail.toLowerCase().contains("kind"), step.detail);
        }
        assertFalse(plan.risk.toLowerCase().contains("kind"), plan.risk);
        assertTrue(plan.steps.get(1).title.contains("攒粮"));
    }

    @Test
    @DisplayName("整步全是内部名字的那一步直接丢掉，别的步照常留")
    void dropsFullyInternalStep() {
        String json = "{\"summary\":\"攒兵\",\"steps\":["
                + "{\"title\":\"send_mail\",\"detail\":\"declare_war\"},"
                + "{\"title\":\"攒粮\",\"detail\":\"把粮仓补满\"}],\"risk\":\"\"}";
        AiPlan plan = AiPlan.parse(json);
        assertEquals(1, plan.steps.size(), plan.toJson());
        assertEquals("攒粮", plan.steps.get(0).title);
    }

    @Test
    @DisplayName("整份计划全是内部名字：报一句人话让模型重写")
    void allInternalPlanIsRejected() {
        String json = "{\"summary\":\"send_mail\",\"steps\":["
                + "{\"title\":\"send_mail\",\"detail\":\"declare_war\"}],\"risk\":\"\"}";
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> AiPlan.parse(json));
        assertTrue(e.getMessage().contains("人话"), e.getMessage());
    }

    @Test
    @DisplayName("摘要剃空时退化成第一步标题，不给玩家一张没标题的卡")
    void blankSummaryFallsBackToFirstStep() {
        AiPlan plan = AiPlan.parse("{\"summary\":\"kind\",\"steps\":["
                + "{\"title\":\"攒粮\",\"detail\":\"把粮仓补满\"}],\"risk\":\"\"}");
        assertEquals("攒粮", plan.summary);
    }
}