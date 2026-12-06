package com.yumo233.yumoai.ui;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.viewport.ApricityViewport;
import com.yumo233.yumoai.YumoAiMod;

import net.minecraft.client.Minecraft;

/**
 * 把 {@link AuiGuiScale#compensatingZoom(int)} 落到三个 AUI 文档上。
 *
 * <p>AUI 的 gui 模式文档档位封顶 5 档，实际档位更高时页面会偏小；
 * 这里在文档创建 / 资源重载 / 运行期改档位之后，统一给文档设一次
 * {@code Document.setViewportZoom(...)}（{@code Document.java} 里会立刻 relayout），
 * 让 1 CSS px 恒等于 1 个 GUI px：{@code min(档位,5) × zoom = 档位}，
 * 化简即 {@code CSS 视口 = round(窗口像素 / 实际档位)}。</p>
 *
 * <p>调用点在 {@link YumoAiUi#onClientTick} 每 tick 走一遍：文档只有 3 个，
 * 查表 + 比一个 double 的开销可以忽略，换来的是「打开面板 / 页面重载 / 玩家改界面缩放」
 * 三种时机都不用单独挂钩子。zoom 没变时 {@code setViewportZoom} 返回 false，不触发重排。</p>
 */
final class AuiViewportCompensation {

    /** 要补偿的三个页面；路径和 {@link YumoAiUi} 里的常量保持一致。 */
    private static final List<String> PAGES = List.of(
            YumoAiUi.HUD_PATH, YumoAiUi.SCREEN_PATH, YumoAiUi.CONFIG_PATH);

    /**
     * 每个文档上一次打日志的 zoom：只在「第一次见到」和「zoom 变了」时打，
     * 免得每 tick 刷屏。key 用弱引用，页面关掉后自然回收。
     */
    private static final Map<Document, Double> LOGGED_ZOOM = new WeakHashMap<>();

    private AuiViewportCompensation() {
    }

    /** 每 tick 兜一遍：创建 / 重载 / 改档位都由它收口。 */
    static void tick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        int guiScale = currentGuiScale(mc);
        double zoom = AuiGuiScale.compensatingZoom(guiScale);
        for (String path : PAGES) {
            for (Document doc : Document.get(path)) {
                apply(doc, path, guiScale, zoom);
            }
        }
    }

    /** 文档刚建好 / 刚绑定时立刻补偿一次，别等下一 tick（第一帧就可能被截图 / 量矩形）。 */
    static void applyTo(Document doc, String path) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        int guiScale = currentGuiScale(mc);
        apply(doc, path, guiScale, AuiGuiScale.compensatingZoom(guiScale));
    }

    private static void apply(Document doc, String path, int guiScale, double zoom) {
        if (doc == null || doc.isDisposed()) {
            return;
        }
        ApricityViewport viewport = doc.getViewport();
        double current = viewport == null ? 1.0d : viewport.zoom();
        if (Math.abs(current - zoom) > 0.000001d) {
            doc.setViewportZoom(zoom);
            viewport = doc.getViewport();
        }
        Double logged = LOGGED_ZOOM.get(doc);
        if (logged == null || Math.abs(logged - zoom) > 0.000001d) {
            LOGGED_ZOOM.put(doc, zoom);
            log(path, guiScale, zoom, viewport);
        }
    }

    private static void log(String path, int guiScale, double zoom, ApricityViewport viewport) {
        YumoAiMod.LOGGER.info(String.format(Locale.ROOT,
                "[yumoai-ai] viewport doc=%s guiScale=%d zoom=%.2f physical=%.2f viewport=%dx%d",
                path,
                guiScale,
                zoom,
                AuiGuiScale.guiPixelsPerCssPixel(guiScale),
                viewport == null ? -1 : viewport.layoutWidth(),
                viewport == null ? -1 : viewport.layoutHeight()));
    }

    private static int currentGuiScale(Minecraft mc) {
        try {
            return Math.max(1, (int) Math.round(mc.getWindow().getGuiScale()));
        } catch (Throwable noWindowYet) {
            return 1;
        }
    }
}
