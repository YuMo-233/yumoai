package com.yumo233.yumoai.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.yumo233.yumoai.api.ApiPlan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 计划文字清洗：模型照抄工具定义时，展示前要剃成人话。
 *
 * <p>1.1.4 起连带参数级垃圾（{@code key=value}、JSON 残片、反引号名字）一起洗。
 * 只断言「内部垃圾没了、人话还在」，不断言标点级别的逐字结果 ——
 * 清洗规则还会调，钉死整句反而天天误报。</p>
 */
class PlanTextTest {

    /** 1.1.4 的硬要求：清洗结果里不许再出现参数/JSON 符号。 */
    private static void assertNoParamGarbage(String clean) {
        assertFalse(clean.contains("="), "不该留等号：" + clean);
        assertFalse(clean.contains("{"), "不该留左花括号：" + clean);
        assertFalse(clean.contains("}"), "不该留右花括号：" + clean);
        assertFalse(clean.contains("\":"), "不该留引号冒号：" + clean);
    }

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

    // ------------------------------------------------------------------ 1.1.4 参数 / JSON 残片

    @Test
    @DisplayName("camelCase 参数赋值 toPolityId=2：整段剃掉，国名人话留")
    void stripsCamelCaseKeyValue() {
        String clean = PlanText.clean("先派信使去 toPolityId=2 的赤岩王国，再回来报信");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("toPolityId"), clean);
        assertTrue(clean.contains("赤岩王国"), clean);
        assertTrue(clean.contains("报信"), clean);
    }

    @Test
    @DisplayName("polityId=2：键值一起没了，动作还在")
    void stripsBarePolityId() {
        String clean = PlanText.clean("把 polityId=2 的城改成征兵");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("polityId"), clean);
        assertTrue(clean.contains("改成征兵"), clean);
    }

    @Test
    @DisplayName("cityId=3：整段剃掉，别把后面的城也吃了")
    void stripsCityId() {
        String clean = PlanText.clean("cityId=3 的城先攒粮");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("cityId"), clean);
        assertTrue(clean.contains("攒粮"), clean);
    }

    @Test
    @DisplayName("step=3：参数没了，纯人话的「派 1 号军队去打 2 号城」逐字保留")
    void stripsStepButKeepsHumanNumbers() {
        String clean = PlanText.clean("step=3：派 1 号军队去打 2 号城");
        assertNoParamGarbage(clean);
        assertEquals("派 1 号军队去打 2 号城", clean);
    }

    @Test
    @DisplayName("空键空值 JSON 残片 {\" \":\" \",\" \":2}：删干净，后面的句子照旧")
    void stripsQuotedSpaceJsonFragment() {
        String clean = PlanText.clean("计划是 {\" \":\" \",\" \":2} 然后出兵");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("\""), clean);
        assertEquals("计划是 然后出兵", clean);
    }

    @Test
    @DisplayName("JSON 键值对 \"target\":\"city_2\"：不留给玩家看")
    void stripsQuotedKeyValue() {
        String clean = PlanText.clean("把 \"target\":\"city_2\" 的城打下来");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("\""), clean);
        assertFalse(clean.contains(":"), clean);
        assertFalse(clean.contains("target"), clean);
        assertFalse(clean.contains("city_2"), clean);
        assertTrue(clean.contains("打下来"), clean);
    }

    @Test
    @DisplayName("JSON 数字值 \"toPolityId\": 2：键和值一起没")
    void stripsQuotedKeyNumberValue() {
        String clean = PlanText.clean("攻打 \"toPolityId\": 2 号国");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("toPolityId"), clean);
        assertFalse(clean.contains("\""), clean);
        assertTrue(clean.contains("攻打"), clean);
    }

    @Test
    @DisplayName("整段漂亮打印的 JSON（带换行）也剃干净")
    void stripsPrettyPrintedJson() {
        String raw = "{\n  \"kind\": \"declare_war\",\n  \"toPolityId\": 2\n} 然后出兵";
        String clean = PlanText.clean(raw);
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("kind"), clean);
        assertFalse(clean.contains("toPolityId"), clean);
        assertEquals("然后出兵", clean);
    }

    @Test
    @DisplayName("反引号包的工具名：名字和句式一起没，人话留")
    void stripsBacktickedToolName() {
        String clean = PlanText.clean("调用 `send_mail` 给赤岩王国送信");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("`"), clean);
        assertFalse(clean.contains("send_mail"), clean);
        assertFalse(clean.contains("调用"), clean);
        assertEquals("给赤岩王国送信", clean);
    }

    @Test
    @DisplayName("反引号包的参数片段 `toPolityId=2`：整段删")
    void stripsBacktickedParamFragment() {
        String clean = PlanText.clean("把 `toPolityId=2` 的城打下来");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("`"), clean);
        assertFalse(clean.contains("toPolityId"), clean);
        assertTrue(clean.contains("打下来"), clean);
    }

    @Test
    @DisplayName("裸的 camelCase 工具名 submitPlan 也认")
    void stripsBareCamelCaseToolName() {
        String clean = PlanText.clean("submitPlan 一下再出兵");
        assertNoParamGarbage(clean);
        assertFalse(clean.contains("submitPlan"), clean);
        assertEquals("一下再出兵", clean);
    }

    @Test
    @DisplayName("键是内部名、值是中文：留值不留键")
    void keepsChineseValueInKeyValue() {
        assertEquals("攻打 赤岩城", PlanText.clean("攻打 cityName=赤岩城"));
    }

    @Test
    @DisplayName("连续空白压成一个空格")
    void squeezesWhitespace() {
        assertEquals("先攒粮 再 征兵", PlanText.clean("先攒粮    再   征兵"));
    }

    @Test
    @DisplayName("「，。」这类连排标点只留一个")
    void collapsesPunctuationRuns() {
        assertEquals("先攒粮，再出兵", PlanText.clean("先攒粮，。再出兵"));
    }

    @Test
    @DisplayName("纯人话的保护线：数字、城名、数量一个不动")
    void neverEatsHumanNumbers() {
        String raw = "派 1 号军队去打 2 号城，带上 300 石粮";
        assertEquals(raw, PlanText.clean(raw));
    }

    // ------------------------------------------------------------------ ApiPlan.parse 接线

    @Test
    @DisplayName("parse 出来的计划已经清洗过：玩家看到的是人话")
    void parseCleansSteps() {
        String json = "{\"summary\":\"把赤岩王国的城都改成征兵\","
                + "\"steps\":[{\"title\":\"使用 set_city_policy 工具\",\"detail\":\"把主城改成征兵\"},"
                + "{\"title\":\"攒粮\",\"detail\":\"把粮仓补满\"}],"
                + "\"risk\":\"kind 为 warning 的提示\"}";
        ApiPlan plan = ApiPlan.parse(json);
        assertEquals(2, plan.steps.size(), plan.toJson());
        for (ApiPlan.Step step : plan.steps) {
            assertFalse(step.title.contains("set_city_policy"), step.title);
            assertFalse(step.detail.toLowerCase().contains("kind"), step.detail);
        }
        assertFalse(plan.risk.toLowerCase().contains("kind"), plan.risk);
        assertTrue(plan.steps.get(1).title.contains("攒粮"));
    }

    @Test
    @DisplayName("parse 出来的计划不带参数级垃圾：摘要 / 详情 / 风险都干净")
    void parseCleansParameterLevelGarbage() {
        String json = "{\"summary\":\"把 toPolityId=2 的城改成征兵\","
                + "\"steps\":[{\"title\":\"先派信使\",\"detail\":\"去 {\\\"target\\\":\\\"city_2\\\"} 的赤岩王国送信\"},"
                + "{\"title\":\"攒粮\",\"detail\":\"把粮仓补满\"}],"
                + "\"risk\":\"{\\\"kind\\\":\\\"warning\\\"}\"}";
        ApiPlan plan = ApiPlan.parse(json);
        assertNoParamGarbage(plan.summary);
        assertFalse(plan.summary.contains("toPolityId"), plan.summary);
        assertEquals(2, plan.steps.size(), plan.toJson());
        for (ApiPlan.Step step : plan.steps) {
            assertNoParamGarbage(step.title);
            assertNoParamGarbage(step.detail);
            assertFalse(step.title.contains("target"), step.title);
            assertFalse(step.detail.contains("target"), step.detail);
        }
        assertTrue(plan.steps.get(0).detail.contains("赤岩王国"), plan.steps.get(0).detail);
        assertTrue(plan.steps.get(0).detail.contains("送信"), plan.steps.get(0).detail);
        assertFalse(plan.risk.contains("kind"), plan.risk);
    }

    @Test
    @DisplayName("整步全是内部名字的那一步直接丢掉，别的步照常留")
    void dropsFullyInternalStep() {
        String json = "{\"summary\":\"攒兵\",\"steps\":["
                + "{\"title\":\"send_mail\",\"detail\":\"declare_war\"},"
                + "{\"title\":\"攒粮\",\"detail\":\"把粮仓补满\"}],\"risk\":\"\"}";
        ApiPlan plan = ApiPlan.parse(json);
        assertEquals(1, plan.steps.size(), plan.toJson());
        assertEquals("攒粮", plan.steps.get(0).title);
    }

    @Test
    @DisplayName("整份计划全是内部名字：报一句人话让模型重写")
    void allInternalPlanIsRejected() {
        String json = "{\"summary\":\"send_mail\",\"steps\":["
                + "{\"title\":\"send_mail\",\"detail\":\"declare_war\"}],\"risk\":\"\"}";
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ApiPlan.parse(json));
        assertTrue(e.getMessage().contains("人话"), e.getMessage());
    }

    @Test
    @DisplayName("摘要剃空时退化成第一步标题，不给玩家一张没标题的卡")
    void blankSummaryFallsBackToFirstStep() {
        ApiPlan plan = ApiPlan.parse("{\"summary\":\"kind\",\"steps\":["
                + "{\"title\":\"攒粮\",\"detail\":\"把粮仓补满\"}],\"risk\":\"\"}");
        assertEquals("攒粮", plan.summary);
    }
}
