package com.yumo233.yumoai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 主题覆盖层（Item 372）：静态 + 纯逻辑自检，不需要起客户端。
 *
 * <p>钉死四件事：</p>
 * <ul>
 *   <li>四个页面都在基础样式之后加载 {@code theme.css}；</li>
 *   <li>jar 里默认 {@code theme.css} 只含注释（不产生规则，默认外观不变）；</li>
 *   <li>没设覆盖时读回空串，设了覆盖读回 == 写入内容，清回默认模板后读回又是空串；</li>
 *   <li>同步清单 {@code PAGE_FILES} 带上 {@code theme.css}。</li>
 * </ul>
 */
class YumoAiThemeTest {

    private static final List<String> PAGES = List.of(
            "/yumoai-ai/pages/chat-hud.html",
            "/yumoai-ai/pages/chat-screen.html",
            "/yumoai-ai/pages/config.html",
            "/yumoai-ai/pages/plan-detail.html");

    @Test
    @DisplayName("四个页面都在基础样式之后加载 theme.css")
    void everyPageLinksThemeAfterBaseStyles() throws IOException {
        for (String page : PAGES) {
            String html = read(page);
            int theme = html.indexOf("href=\"theme.css\"");
            assertTrue(theme > 0, page + " 里应有 <link rel=\"stylesheet\" href=\"theme.css\">");
            int chat = html.indexOf("href=\"chat.css\"");
            assertTrue(chat > 0 && chat < theme, page + " 里 theme.css 必须排在 chat.css 之后");
            int config = html.indexOf("href=\"config.css\"");
            if (config > 0) {
                assertTrue(config < theme, page + " 里 theme.css 必须排在 config.css 之后");
            }
        }
    }

    @Test
    @DisplayName("默认 theme.css 只含注释，没有任何会改外观的样式")
    void defaultThemeIsCommentOnly() throws IOException {
        String css = read("/yumoai-ai/pages/theme.css");
        assertTrue(css.contains("/*") && css.contains("*/"), "默认模板应是一段注释");
        String withoutComments = css.replaceAll("(?s)/\\*.*?\\*/", "").trim();
        assertEquals("", withoutComments, "默认模板注释之外不该有样式规则：" + withoutComments);
        assertEquals(css, YumoAiTheme.defaultThemeCss(), "默认模板应来自 jar 资源");
    }

    @Test
    @DisplayName("同步清单里有 theme.css")
    void pageFilesIncludeTheme() throws Exception {
        Class<?> extractor = Class.forName("com.yumo233.yumoai.core.PagesExtractor");
        java.lang.reflect.Field field = extractor.getDeclaredField("PAGE_FILES");
        field.setAccessible(true);
        String[] files = (String[]) field.get(null);
        assertNotNull(files);
        assertTrue(List.of(files).contains("theme.css"),
                "同步清单应包含 theme.css，实际：" + List.of(files));
    }

    @Test
    @DisplayName("未设置时读出空串；set 后读出 == 写入内容；clear 后回到空串")
    void overrideRoundTrip(@TempDir Path dir) throws IOException {
        // 1) 未设置：目录里还没有 theme.css，读回空串（默认外观）
        assertEquals("", YumoAiTheme.currentOverride(YumoAiTheme.readTheme(dir)), "未设置时应是无覆盖");

        // 2) setOverride 之后读出内容 == 写入内容
        String css = ":root { --ya-surface: #0b0e14; --ya-accent: #39c5cf; }\n.ya-panel { border-radius: 2px; }\n";
        YumoAiTheme.writeTheme(dir, css);
        assertEquals(css, YumoAiTheme.readTheme(dir), "写进 theme.css 的应是原样内容");
        assertEquals(css, YumoAiTheme.currentOverride(YumoAiTheme.readTheme(dir)), "override() 应读回写入内容");

        // 3) clearOverride 等价于写回默认模板：读出回到空串，文件里只剩注释
        YumoAiTheme.writeTheme(dir, YumoAiTheme.defaultThemeCss());
        assertEquals("", YumoAiTheme.currentOverride(YumoAiTheme.readTheme(dir)), "清回默认模板后应读出空串");
        String onDisk = Files.readString(dir.resolve("theme.css"), StandardCharsets.UTF_8);
        assertEquals(YumoAiTheme.defaultThemeCss(), onDisk, "清回后磁盘上应是默认注释模板");
    }

    @Test
    @DisplayName("公开 API 形状：setOverride(String) / clearOverride() / override()")
    void publicApiShape() throws Exception {
        assertTrue(Modifier.isPublic(YumoAiTheme.class.getModifiers()), "YumoAiTheme 应公开");
        assertTrue(Modifier.isStatic(YumoAiTheme.class.getMethod("setOverride", String.class).getModifiers()));
        assertTrue(Modifier.isStatic(YumoAiTheme.class.getMethod("clearOverride").getModifiers()));
        assertTrue(Modifier.isStatic(YumoAiTheme.class.getMethod("override").getModifiers()));
        assertEquals(String.class, YumoAiTheme.class.getMethod("override").getReturnType());
        assertEquals(void.class, YumoAiTheme.class.getMethod("setOverride", String.class).getReturnType());
        assertEquals(void.class, YumoAiTheme.class.getMethod("clearOverride").getReturnType());
    }

    private static String read(String resource) throws IOException {
        try (InputStream in = YumoAiThemeTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "缺少资源 " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
