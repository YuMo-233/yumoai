package com.yumo233.yumoai.api;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.ui.YumoAiUi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 面板主题覆盖层。
 *
 * <p>yumoai 的聊天面板 / HUD / 设置页把「清新马卡龙」这套基础样式写死在 jar 里的
 * {@code chat.css} / {@code config.css} 里，别的模组要做自己的皮肤时不该去改核心模组的样式表。
 * 于是留一个<b>只追加</b>的覆盖层：每个页面在基础样式表之后加载
 * {@code yumoai-ai/pages/theme.css}，这里写的内容只加样式或覆盖 CSS 变量，删不动基础样式。
 *
 * <pre>{@code
 * // worldbox 自己的画风：面板底色与强调色全换成暗色科技风
 * YumoAiTheme.setOverride(""
 *         + ":root { --ya-surface: #0b0e14; --ya-accent: #39c5cf; }\n"
 *         + ".ya-panel { border-radius: 2px; }\n");
 * ...
 * YumoAiTheme.clearOverride(); // 恢复默认
 * }</pre>
 *
 * <p>约定：</p>
 * <ul>
 *   <li>覆盖内容写进 {@code <gameDir>/apricity/yumoai/ai/theme.css}，然后按现有的页面重载机制
 *       让已打开的 HUD 与面板立刻按新样式重建；</li>
 *   <li>默认（没设过）时这份文件是 jar 里那份只有注释的空模板，{@link #override()} 返回空串，
 *       默认外观和改之前完全一样；</li>
 *   <li>页面资源同步<b>不覆盖</b>已有的 theme.css，所以覆盖在重启之后依然生效。</li>
 * </ul>
 *
 * <p>线程：任意线程可直接调，写盘与重载内部自己切客户端线程。</p>
 *
 * <p>契约说明见 {@link #setOverride(String)} / {@link #clearOverride()} / {@link #override()}。
 * 只写 CSS 文本，不出现 ApricityUI 这类界面库的类型。</p>
 */
public final class YumoAiTheme {

    private static final Logger LOGGER = LoggerFactory.getLogger(YumoAiTheme.class);

    /** 主题覆盖层文件名（jar 里默认模板、运行目录里被改写的那一份都是它）。 */
    static final String THEME_FILE = "theme.css";
    /** jar 里默认模板的资源路径。 */
    static final String DEFAULT_RESOURCE = "yumoai-ai/pages/theme.css";

    private YumoAiTheme() {
    }

    /**
     * 设置面板主题覆盖层：写进 {@code <gameDir>/apricity/yumoai/ai/theme.css}，
     * 然后让已打开的 HUD 与面板按新样式重建。
     *
     * <p>传入的 CSS 只追加样式 / 覆盖 CSS 变量；它删不掉 {@code chat.css} / {@code config.css}
     * 里的基础样式（后加载，同特异性时赢，但不能移除已有规则）。传 {@code null} 等价于清空覆盖。
     *
     * @param css 覆盖样式表内容；空白也照写（等于把面板恢复成默认外观，但文件里不再是模板注释）
     */
    public static void setOverride(String css) {
        String content = css == null ? "" : css;
        writeTheme(YumoAiRuntime.pagesDir(), content);
        YumoAiUi.reloadPages();
    }

    /**
     * 恢复默认外观：把 theme.css 还原成 jar 里那份只含注释的空模板。
     */
    public static void clearOverride() {
        writeTheme(YumoAiRuntime.pagesDir(), defaultThemeCss());
        YumoAiUi.reloadPages();
    }

    /**
     * 读回当前覆盖内容。
     *
     * <p>没设过覆盖（文件就是默认空模板）时返回<b>空串</b>；
     * 设过覆盖就返回写入时的那一份（原样，不 trim）。</p>
     */
    public static String override() {
        return currentOverride(readTheme(YumoAiRuntime.pagesDir()));
    }

    // ------------------------------------------------------------------ 纯逻辑（单测直接跑，不碰 Minecraft）

    /** 读运行目录里的 theme.css 内容；文件缺失时返回默认模板文本。 */
    static String readTheme(Path pagesDir) {
        Path file = pagesDir.resolve(THEME_FILE);
        try {
            if (Files.isRegularFile(file)) {
                return Files.readString(file, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            LOGGER.warn("[yumoai-ai] 读取主题覆盖层失败：{}", e.toString());
        }
        return defaultThemeCss();
    }

    /** 写主题覆盖层（原子替换，先写 .tmp 再 move）。 */
    static void writeTheme(Path pagesDir, String css) {
        Path file = pagesDir.resolve(THEME_FILE);
        try {
            Files.createDirectories(pagesDir);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, css == null ? "" : css, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOGGER.warn("[yumoai-ai] 写入主题覆盖层失败：{}", e.toString());
        }
    }

    /**
     * 把文件内容解释成「覆盖内容」：默认空模板（只有注释，没有任何样式规则）视作没有覆盖，返回空串。
     *
     * <p>判据是<b>内容是否等于 jar 里的默认模板</b>：默认模板只含注释，CSS 里注释不产生任何规则，
     * 所以它和空文件对页面外观的影响完全相同，读回来就归一成空串。</p>
     */
    static String currentOverride(String fileContent) {
        if (fileContent == null) {
            return "";
        }
        if (fileContent.trim().equals(defaultThemeCss().trim())) {
            return "";
        }
        return fileContent;
    }

    /** jar 里的默认模板内容；资源缺失时兜底成空串。 */
    static String defaultThemeCss() {
        try (InputStream in = YumoAiTheme.class.getClassLoader().getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                return "";
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("[yumoai-ai] 读默认主题模板失败：{}", e.toString());
            return "";
        }
    }
}
