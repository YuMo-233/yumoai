package com.yumo233.yumoai.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.yumo233.yumoai.api.ApiPlan;

/** 严格校验宿主提供的待确认动作，只有识别到确认状态时才加载。 */
final class ConfirmationReceipt {
    static final String STATUS = "confirmation_required";

    private static final ObjectReader JSON = new ObjectMapper().reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private ConfirmationReceipt() {
    }

    static ApiPlan parse(String text) {
        JsonNode receipt;
        try {
            receipt = JSON.readTree(text);
        } catch (JsonProcessingException e) {
            return null;
        }
        if (!STATUS.equals(receipt.path("status").textValue())) {
            return null;
        }
        JsonNode plan = receipt.path("plan");
        JsonNode steps = plan.path("steps");
        if (!plan.path("summary").isTextual() || !plan.path("risk").isTextual()
                || !steps.isArray() || steps.size() != 1) {
            throw new IllegalArgumentException("确认卡需要一句说明、一个动作步骤和一条风险提示。");
        }
        JsonNode step = steps.get(0);
        if (!step.path("title").isTextual() || !step.path("detail").isTextual()) {
            throw new IllegalArgumentException("确认卡的动作步骤需要标题和说明。");
        }
        return ApiPlan.parse(plan.toString());
    }
}
