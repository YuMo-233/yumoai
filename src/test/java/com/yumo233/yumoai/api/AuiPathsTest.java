package com.yumo233.yumoai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.InputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yumo233.yumoai.ui.YumoAiUi;

/**
 * {@link AuiPaths} 的对外契约自检。
 *
 * <p>钉两件事：</p>
 * <ul>
 *   <li>页面路径字面量只有 {@code AuiPaths} 一份，{@code YumoAiUi} 的旧常量只是它的引用；</li>
 *   <li>{@code AuiPaths.HUD_PATH} 指向的页面资源确实在 classpath 里，路径写错当场红。</li>
 * </ul>
 *
 * <p>说明：{@code AuiPaths.HUD_PATH} 是相对 {@code <gameDir>/apricity/} 的运行期逻辑路径，
 * 在 jar 里的对应资源是 {@code yumoai-ai/pages/<文件名>}（见 {@code YumoAiRuntime.extractPages()}）。
 * 所以这边核对「目录段是 yumoai/ai」+「同名资源在 classpath 存在」两半，任一段写错都能炸。</p>
 */
class AuiPathsTest {

    /** 运行期逻辑路径相对 {@code <gameDir>/apricity/} 的固定目录段。 */
    private static final String PAGES_GAME_DIR = "yumoai/ai";
    /** jar 内页面资源前缀（与 {@code YumoAiRuntime} 的 PAGES_RES_PREFIX 一致）。 */
    private static final String PAGES_RES_PREFIX = "/yumoai-ai/pages/";

    @Test
    @DisplayName("YumoAiUi 的三个页面常量与 AuiPaths 逐个相等（字面量只有一份）")
    void legacyConstantsDelegateToApi() {
        assertEquals(AuiPaths.HUD_PATH, YumoAiUi.HUD_PATH, "YumoAiUi.HUD_PATH 必须等于 AuiPaths.HUD_PATH");
        assertEquals(AuiPaths.SCREEN_PATH, YumoAiUi.SCREEN_PATH, "YumoAiUi.SCREEN_PATH 必须等于 AuiPaths.SCREEN_PATH");
        assertEquals(AuiPaths.CONFIG_PATH, YumoAiUi.CONFIG_PATH, "YumoAiUi.CONFIG_PATH 必须等于 AuiPaths.CONFIG_PATH");
    }

    @Test
    @DisplayName("AuiPaths.HUD_PATH 指向的页面资源在 classpath 里真实存在")
    void hudPathResolvesToRealResource() {
        assertEquals(PAGES_GAME_DIR, parentDir(AuiPaths.HUD_PATH), "HUD 逻辑路径的目录段写错了");
        String resource = PAGES_RES_PREFIX + fileName(AuiPaths.HUD_PATH);
        try (InputStream in = AuiPathsTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "classpath 里找不到 HUD 页面资源：" + resource);
        } catch (Exception e) {
            throw new AssertionError("读取 HUD 页面资源失败：" + resource, e);
        }
    }

    private static String fileName(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private static String parentDir(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }
}
