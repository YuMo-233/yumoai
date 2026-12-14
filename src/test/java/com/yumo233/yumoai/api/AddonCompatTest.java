package com.yumo233.yumoai.api;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.Consumer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 老 addon 的编译期契约：老的 tool / plan 类型、老的写法，一行不改仍要编过。
 *
 * <p>这里有两块证据。第一块是一个<b>永远不会被执行</b>的 private 方法，它存在的唯一目的
 * 就是让 javac 去编译那些老写法——只要哪天有人手滑改了老类型的成员、或加了会让调用产生歧义的
 * 重载，这个文件就编不过，CI 的 build 直接红。第二块是一个会真跑的反射测试，钉住老签名还在。</p>
 */
class AddonCompatTest {

    /**
     * 老 addon 的典型写法，全部原样照抄。此方法从不被调用：
     * 里面 {@code YumoAi.xxx} 的调用不会真的执行，所以单测跑起来不会碰 Minecraft 启动。
     */
    @SuppressWarnings("unused")
    private static void oldAddonWritingStyleMustStillCompile() {
        // 1. 老接口原样实现
        com.yumo233.yumoai.tool.AiTool oldTool = new com.yumo233.yumoai.tool.AiTool() {
            public String name() {
                return "compat_probe";
            }

            public String description() {
                return "compat";
            }

            public String inputSchemaJson() {
                return "{}";
            }

            public void execute(String inputJson, com.yumo233.yumoai.tool.ToolReply reply) {
                reply.ok("{}");
            }
        };
        com.yumo233.yumoai.YumoAi.registerTool(oldTool);

        // 2. 老的计划类型：字段、嵌套类、parse 的返回类型
        com.yumo233.yumoai.plan.AiPlan plan = com.yumo233.yumoai.plan.AiPlan.parse("{}");
        String s = plan.summary + plan.risk + plan.toJson();
        for (com.yumo233.yumoai.plan.AiPlan.Step step : plan.steps) {
            s += step.title + step.detail;
        }

        // 3. 老回调接口，含文档里那句「传 null 取消」
        com.yumo233.yumoai.plan.PlanListener listener = p -> {
        };
        com.yumo233.yumoai.YumoAi.setPlanListener(listener);
        com.yumo233.yumoai.YumoAi.setPlanListener(null);

        // 4. Consumer<AiPlan> 这种老写法仍能传进老方法（AiPlan 是 ApiPlan 的子类型，
        //    所以不能靠 Consumer<? super ApiPlan> 兼容，只能保留老方法本身的签名）
        Consumer<com.yumo233.yumoai.plan.AiPlan> handler = p -> {
        };
        com.yumo233.yumoai.YumoAi.setPlanConfirmHandler(handler);
        com.yumo233.yumoai.YumoAi.setPlanConfirmHandler(null);

        // 5. 新写法也能用，新旧类型互认
        ApiTool newTool = new ApiTool() {
            public String name() {
                return "compat_new";
            }

            public String description() {
                return "compat";
            }

            public String inputSchemaJson() {
                return "{}";
            }

            public void execute(String inputJson, ApiToolReply reply) {
                reply.ok("{}");
            }
        };
        com.yumo233.yumoai.YumoAi.registerTool(newTool);
        com.yumo233.yumoai.YumoAi.setApiPlanListener(p -> {
        });
        com.yumo233.yumoai.YumoAi.setApiPlanListener(null);
        Consumer<ApiPlan> newHandler = p -> {
        };
        com.yumo233.yumoai.YumoAi.setApiPlanConfirmHandler(newHandler);
        com.yumo233.yumoai.YumoAi.setApiPlanConfirmHandler(null);

        ApiPlan np = com.yumo233.yumoai.api.ApiPlan.parse("{}");
        String ns = np.summary + np.risk + np.toJson();
        for (ApiPlan.Step step : np.steps) {
            ns += step.title + step.detail;
        }

        if (oldTool == null || s == null || newTool == null || ns == null || listener == null) {
            throw new AssertionError();
        }
    }

    @Test
    @DisplayName("老签名与新旧类型的继承关系都还在")
    void oldBinarySignaturesStillExist() throws Exception {
        Class<?> y = com.yumo233.yumoai.YumoAi.class;
        assertNotNull(y.getMethod("registerTool", com.yumo233.yumoai.tool.AiTool.class));
        assertNotNull(y.getMethod("setPlanListener", com.yumo233.yumoai.plan.PlanListener.class));
        assertNotNull(y.getMethod("setPlanConfirmHandler", Consumer.class));
        assertNotNull(y.getMethod("registerTool", ApiTool.class));
        assertNotNull(y.getMethod("setApiPlanListener", ApiPlanListener.class));
        assertNotNull(y.getMethod("setApiPlanConfirmHandler", Consumer.class));
        assertTrue(com.yumo233.yumoai.api.ApiToolReply.class
                .isAssignableFrom(com.yumo233.yumoai.tool.ToolReply.class));
        assertTrue(ApiPlan.class.isAssignableFrom(com.yumo233.yumoai.plan.AiPlan.class));
    }
}
