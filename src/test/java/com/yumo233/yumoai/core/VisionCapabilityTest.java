package com.yumo233.yumoai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.core.VisionCapability.Props;
import com.yumo233.yumoai.core.VisionCapability.State;

/**
 * 视觉能力判定（G189-04）。
 *
 * <p>验的是「问引擎要答案」这一整套：{@code /props} 四种响应各落哪个状态、
 * 没配视觉投影文件时不白问一次、重置之后能重查。</p>
 */
class VisionCapabilityTest {

    private static final String BASE = "http://127.0.0.1:9";

    @AfterEach
    void cleanup() {
        VisionCapability.setFetcher(null);
        VisionCapability.reset();
    }

    /** 让引擎「就那样回答」，然后同步查一次。 */
    private static State probeWith(Props props) {
        VisionCapability.setFetcher((base, key) -> props);
        return VisionCapability.probeNow(BASE, "", true);
    }

    // ------------------------------------------------------------------ 四种响应

    @Test
    void vision_true_is_yes() {
        assertEquals(State.YES, probeWith(new Props(200, "{\"modalities\":{\"vision\":true}}")));
        assertTrue(VisionCapability.canSeeImages(), "YES 之后才允许发图");
        assertNull(VisionCapability.guardMessage(), "能看图就不该有降级说明");
    }

    @Test
    void vision_false_is_no() {
        assertEquals(State.NO, probeWith(new Props(200, "{\"modalities\":{\"vision\":false}}")));
        assertFalse(VisionCapability.canSeeImages(), "NO 按看不了图处理");
        assertNotNull(VisionCapability.guardMessage(), "NO 要给降级说明");
    }

    @Test
    void missing_modalities_is_no() {
        // 老引擎只报模型名之类，不报 modalities：没说支持就是不支持。
        assertEquals(State.NO, probeWith(new Props(200, "{\"model\":\"qwen3\"}")));
        assertEquals(State.NO, probeWith(new Props(200, "{\"modalities\":{}}")), "有 modalities 没 vision 也是 NO");
        assertEquals(State.NO, probeWith(new Props(200, "{\"modalities\":{\"vision\":null}}")), "null 也算没报");
    }

    @Test
    void http_failure_is_unknown() {
        // 连不上（status=-1）不是「没有」，是「没问到」：留着 UNKNOWN，下次还能重查。
        assertEquals(State.UNKNOWN, probeWith(new Props(-1, "java.net.ConnectException")));
        assertEquals(State.UNKNOWN, probeWith(new Props(500, "{\"modalities\":{\"vision\":true}}")),
                "非 2xx 也算没问到");
        assertEquals(State.UNKNOWN, probeWith(new Props(200, "这不是 JSON")));
        assertFalse(VisionCapability.canSeeImages(), "UNKNOWN 一律按看不了图走");
    }

    @Test
    void probe_exception_is_unknown_not_crash() {
        VisionCapability.setFetcher((base, key) -> {
            throw new IllegalStateException("模拟探针炸了");
        });
        assertEquals(State.UNKNOWN, VisionCapability.probeNow(BASE, "", true), "探针抛异常不能把调用方带崩");
    }

    // ------------------------------------------------------------------ 重查

    @Test
    void reset_lets_it_probe_again() {
        AtomicInteger calls = new AtomicInteger();
        VisionCapability.setFetcher((base, key) -> {
            // 第一次回答「没有」，重置之后回答「有」——模拟换了个视觉模型。
            return calls.incrementAndGet() == 1
                    ? new Props(200, "{\"modalities\":{\"vision\":false}}")
                    : new Props(200, "{\"modalities\":{\"vision\":true}}");
        });
        assertEquals(State.NO, VisionCapability.probeNow(BASE, "", true));

        VisionCapability.reset();
        assertEquals(State.UNKNOWN, VisionCapability.state(), "重置之后回到不知道");
        assertEquals(State.YES, VisionCapability.probeNow(BASE, "", true), "重置之后要能问出新答案");
        assertEquals(2, calls.get(), "重置之后真的又发了一次请求");
    }

    @Test
    void failed_probe_is_repolled_even_without_reset() {
        AtomicInteger calls = new AtomicInteger();
        VisionCapability.setFetcher((base, key) -> {
            // 第一次超时，第二次正常 —— 网络抖动不该变成永久结论。
            return calls.incrementAndGet() == 1
                    ? new Props(-1, "timeout")
                    : new Props(200, "{\"modalities\":{\"vision\":true}}");
        });
        assertEquals(State.UNKNOWN, VisionCapability.probeNow(BASE, "", true));
        assertEquals(State.YES, VisionCapability.probeNow(BASE, "", true), "查失败了下次还要能问");
    }

    // ------------------------------------------------------------------ mmproj 开关

    @Test
    void no_mmproj_means_no_without_request() {
        AtomicInteger calls = new AtomicInteger();
        VisionCapability.setFetcher((base, key) -> {
            calls.incrementAndGet();
            return new Props(200, "{\"modalities\":{\"vision\":true}}");
        });
        assertEquals(State.NO, VisionCapability.probeNow(BASE, "", false), "没配视觉投影文件就直接判 NO");
        assertEquals(0, calls.get(), "没配就不该白打一次 /props");

        VisionCapability.ensureProbed(BASE, "", false);
        assertEquals(State.NO, VisionCapability.state(), "顺路问一下也是 NO");
        assertEquals(0, calls.get(), "ensureProbed 也不该发请求");
    }

    @Test
    void engine_ready_without_mmproj_is_no_right_away() {
        VisionCapability.noteEngineReady(BASE, "", false);
        assertEquals(State.NO, VisionCapability.state(), "引擎就绪但没配视觉投影文件，直接 NO");
    }

    @Test
    void blank_base_url_stays_unknown() {
        assertEquals(State.UNKNOWN, VisionCapability.probeNow("", "", true), "连地址都没有就是没问到");
        assertEquals(State.UNKNOWN, VisionCapability.probeNow(null, "", true));
    }

    // ------------------------------------------------------------------ 解析细节

    @Test
    void vision_not_boolean_is_unknown() {
        assertEquals(State.UNKNOWN, VisionCapability.parseProps(200, "{\"modalities\":{\"vision\":\"true\"}}"),
                "字符串 \"true\" 不能当成 true —— 看不懂就当没问到");
        assertEquals(State.UNKNOWN, VisionCapability.parseProps(200, "[1,2,3]"), "顶层不是对象也算没问到");
        assertEquals(State.UNKNOWN, VisionCapability.parseProps(0, null));
    }

    @Test
    void guard_message_is_a_notice_not_a_block() {
        VisionCapability.reset();
        assertEquals(VisionCapability.DEGRADED_NOTICE, VisionCapability.guardMessage(), "UNKNOWN 也给降级说明");
        assertEquals(State.UNKNOWN, VisionCapability.state(), "但状态仍然是 UNKNOWN，不是 NO");
    }
}
