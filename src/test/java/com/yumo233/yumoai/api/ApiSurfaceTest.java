package com.yumo233.yumoai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 门面的对外形状：只认 api 类型，每种签名只有一个重载。 */
class ApiSurfaceTest {

    @Test
    @DisplayName("门面只剩一套 api 签名，每种只有一个重载")
    void facadeOnlyExposesApiTypes() throws Exception {
        Class<?> y = com.yumo233.yumoai.YumoAi.class;
        assertNotNull(y.getMethod("registerTool", ApiTool.class));
        assertNotNull(y.getMethod("setPlanListener", ApiPlanListener.class));
        assertNotNull(y.getMethod("setPlanConfirmHandler", Consumer.class));
        assertTrue(Modifier.isStatic(y.getMethod("setPlanCancelHandler", Consumer.class).getModifiers()));
        assertNotNull(y.getMethod("setToolObserver", ApiToolObserver.class));

        String[] names = {"registerTool", "setPlanListener", "setPlanConfirmHandler", "setPlanCancelHandler", "setToolObserver"};
        for (String name : names) {
            assertEquals(1, Arrays.stream(y.getMethods()).filter(m -> m.getName().equals(name)).count(), name);
        }
    }
}
