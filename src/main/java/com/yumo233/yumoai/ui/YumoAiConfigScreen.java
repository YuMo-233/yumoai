package com.yumo233.yumoai.ui;

import java.util.List;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.config.YumoAiHardwareConfig;
import com.yumo233.yumoai.core.YumoAiClient;
import com.yumo233.yumoai.core.YumoAiRuntime;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;

/**
 * 设置页。
 *
 * <p>两个入口开的是同一个页面：{@code /yumoai config}，以及模组列表里点 Config
 * （通过 {@code IConfigScreenFactory} 注册到 {@code ModContainer}）。</p>
 *
 * <p>保存流程：读页面里的控件 → {@code ConfigValue#set} 写进配置对象 →
 * {@code ModConfigSpec#save()} 落盘 → 立刻把受影响的东西重排（HUD 位置等）。
 * NeoForge 的 {@code set} 会同步更新内存缓存，所以 {@code get()} 马上就是新值，
 * 不需要重启游戏。</p>
 */
public final class YumoAiConfigScreen extends ApricityScreen {

    /** 状态行多久刷新一次（tick）：引擎状态是异步的，得隔一会儿看一次。 */
    private static final int STATUS_REFRESH_INTERVAL_TICKS = 10;

    private final Screen parent;
    private Document boundDoc;
    private int tickCounter;

    public YumoAiConfigScreen(Screen parent) {
        super(YumoAiUi.CONFIG_PATH);
        this.parent = parent;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    @Override
    protected void init() {
        super.init();
        bind(getLinkedDocument());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        if (++tickCounter >= STATUS_REFRESH_INTERVAL_TICKS) {
            tickCounter = 0;
            Document doc = getLinkedDocument();
            if (doc != null && doc.isActive()) {
                refreshEngineStatus(doc);
                // 只在 YUMOAI_DEBUG_LAYOUT 打开时打；自动化点击要靠它拿按钮的 GUI 坐标。
                YumoAiLayoutDump.dump("config", doc, YumoAiLayoutDump.CONFIG_IDS);
            }
        }
    }

    /**
     * 关页面：先让 AUI 把文档销毁，再回到来的那个界面。
     *
     * <p>{@code ApricityScreen.onClose()} 内部会调到 {@code mc.setScreen(null)}，
     * 所以想回上级界面必须自己补这一步。</p>
     */
    @Override
    public void onClose() {
        super.onClose();
        if (parent != null) {
            net.minecraft.client.Minecraft.getInstance().setScreen(parent);
        }
    }

    // ------------------------------------------------------------------ 绑事件

    private void bind(Document doc) {
        if (doc == null) {
            return;
        }
        // 页面是 mode=gui：5 档以上给文档补 zoom（见 AuiGuiScale）。
        AuiViewportCompensation.applyTo(doc, YumoAiUi.CONFIG_PATH);
        if (boundDoc == doc) {
            fillForm(doc);
            return;
        }
        boundDoc = doc;

        Element close = doc.getElementById("ya-config-close");
        if (close != null) {
            close.addEventListener("click", e -> {
                e.preventDefault();
                onClose();
            });
        }

        Element save = doc.getElementById("ya-save");
        if (save != null) {
            save.addEventListener("click", e -> {
                e.preventDefault();
                saveAll(doc);
            });
        }

        // 开关类按钮：点了就翻转显示，真正落盘要按「保存」。
        bindToggle(doc, "ya-autostart", YumoAiHardwareConfig.engineAutoStart());
        bindToggle(doc, "ya-hud-enabled", YumoAiConfig.hudEnabled());

        // 四个角：选中的那个高亮。
        for (YumoAiConfig.HudAnchor anchor : YumoAiConfig.HudAnchor.values()) {
            Element button = doc.getElementById(anchorElementId(anchor));
            if (button == null) {
                continue;
            }
            button.addEventListener("click", e -> {
                e.preventDefault();
                selectAnchor(doc, anchor);
            });
        }

        Element start = doc.getElementById("ya-engine-start");
        if (start != null) {
            start.addEventListener("click", e -> {
                e.preventDefault();
                startEngineIfNeeded(doc);
            });
        }

        Element restart = doc.getElementById("ya-engine-restart");
        if (restart != null) {
            restart.addEventListener("click", e -> {
                e.preventDefault();
                restartEngine(doc);
            });
        }

        fillForm(doc);
        refreshEngineStatus(doc);
        setStatus(doc, "");
    }

    /** 点一下在开 / 关之间翻转，并把文字改掉。 */
    private void bindToggle(Document doc, String id, boolean initial) {
        Element button = doc.getElementById(id);
        if (button == null) {
            return;
        }
        button.setAttribute("data-on", Boolean.toString(initial));
        button.setTextContent(initial ? "开" : "关");
        button.getClassList().toggle("is-on", initial);
        button.addEventListener("click", e -> {
            e.preventDefault();
            boolean now = !"true".equals(button.getAttribute("data-on"));
            button.setAttribute("data-on", Boolean.toString(now));
            button.setTextContent(now ? "开" : "关");
            button.getClassList().toggle("is-on", now);
        });
    }

    private static boolean toggleState(Document doc, String id, boolean fallback) {
        Element button = doc.getElementById(id);
        if (button == null) {
            return fallback;
        }
        return "true".equals(button.getAttribute("data-on"));
    }

    private static void selectAnchor(Document doc, YumoAiConfig.HudAnchor anchor) {
        for (YumoAiConfig.HudAnchor a : YumoAiConfig.HudAnchor.values()) {
            Element button = doc.getElementById(anchorElementId(a));
            if (button != null) {
                button.getClassList().toggle("is-on", a == anchor);
            }
        }
        Element marker = doc.getElementById("ya-config-anchor-value");
        if (marker != null) {
            marker.setTextContent(anchor.label());
        }
    }

    private static String anchorElementId(YumoAiConfig.HudAnchor anchor) {
        return switch (anchor) {
            case TOP_LEFT -> "ya-anchor-top-left";
            case TOP_RIGHT -> "ya-anchor-top-right";
            case BOTTOM_LEFT -> "ya-anchor-bottom-left";
            case BOTTOM_RIGHT -> "ya-anchor-bottom-right";
        };
    }

    /** 页面当前选中的角：看哪个按钮带 {@code is-on}，都没有就按配置。 */
    private static YumoAiConfig.HudAnchor selectedAnchor(Document doc) {
        for (YumoAiConfig.HudAnchor a : YumoAiConfig.HudAnchor.values()) {
            Element button = doc.getElementById(anchorElementId(a));
            if (button != null && button.getClassList().contains("is-on")) {
                return a;
            }
        }
        return YumoAiConfig.hudAnchor();
    }

    // ------------------------------------------------------------------ 填表

    private void fillForm(Document doc) {
        setInput(doc, "ya-port", Integer.toString(YumoAiConfig.enginePort()));
        setInput(doc, "ya-model", YumoAiConfig.engineModelFile());
        setInput(doc, "ya-offset-x", Integer.toString(YumoAiConfig.hudOffsetX()));
        setInput(doc, "ya-offset-y", Integer.toString(YumoAiConfig.hudOffsetY()));

        setToggle(doc, "ya-autostart", YumoAiHardwareConfig.engineAutoStart());
        setToggle(doc, "ya-hud-enabled", YumoAiConfig.hudEnabled());
        selectAnchor(doc, YumoAiConfig.hudAnchor());
        rebuildModelList(doc);
    }

    private static void setToggle(Document doc, String id, boolean on) {
        Element button = doc.getElementById(id);
        if (button == null) {
            return;
        }
        button.setAttribute("data-on", Boolean.toString(on));
        button.setTextContent(on ? "开" : "关");
        button.getClassList().toggle("is-on", on);
    }

    private static void setInput(Document doc, String id, String value) {
        Element input = doc.getElementById(id);
        if (input != null) {
            input.setValue(value == null ? "" : value);
        }
    }

    /** 把 {@code models/} 里的模型列成一排小按钮，点一下就填进「模型文件」输入框。 */
    private void rebuildModelList(Document doc) {
        Element box = doc.getElementById("ya-models");
        if (box == null) {
            return;
        }
        box.setInnerHTML("");
        List<String> models = YumoAiRuntime.listModels();
        if (models.isEmpty()) {
            Element tip = doc.createElement("div");
            tip.setAttribute("class", "ya-models-empty");
            tip.setTextContent("models 目录里还没有 .gguf，放一个进去再回来。");
            box.appendChild(tip);
            return;
        }
        for (String name : models) {
            Element button = doc.createElement("button");
            button.setAttribute("class", "button button-small");
            button.setTextContent(name);
            button.addEventListener("click", e -> {
                e.preventDefault();
                setInput(doc, "ya-model", name);
                setStatus(doc, "选了 " + name + "，按「保存」生效。");
            });
            box.appendChild(button);
        }
    }

    // ------------------------------------------------------------------ 保存 / 操作

    private void saveAll(Document doc) {
        String portText = value(doc, "ya-port");
        String modelText = value(doc, "ya-model");
        String offsetXText = value(doc, "ya-offset-x");
        String offsetYText = value(doc, "ya-offset-y");

        int oldPort = YumoAiConfig.enginePort();
        String oldModel = YumoAiConfig.engineModelFile();

        YumoAiHardwareConfig.setEngineAutoStart(toggleState(doc, "ya-autostart", YumoAiHardwareConfig.engineAutoStart()));
        YumoAiConfig.setEnginePort(parseInt(portText, oldPort));
        YumoAiConfig.setEngineModelFile(modelText);
        YumoAiConfig.setHudEnabled(toggleState(doc, "ya-hud-enabled", YumoAiConfig.hudEnabled()));
        YumoAiConfig.setHudAnchor(selectedAnchor(doc));
        YumoAiConfig.setHudOffset(
                parseInt(offsetXText, YumoAiConfig.hudOffsetX()),
                parseInt(offsetYText, YumoAiConfig.hudOffsetY()));

        // 立刻生效：HUD 位置 / 开关重排一次。
        YumoAiUi.applyHudConfig();

        boolean needRestart = oldPort != YumoAiConfig.enginePort()
                || !oldModel.equals(YumoAiConfig.engineModelFile());
        if (needRestart) {
            YumoAiClient.invalidateClient();
            setStatus(doc, "已保存。端口或模型变了，点「立即启动」重启引擎后生效。");
        } else {
            setStatus(doc, "已保存，立刻生效。");
        }
        fillForm(doc);
    }

    /**
     * 「启动」：只在引擎没在跑的时候拉起；已经在跑 / 正在起就只更新一句状态，
     * 不会把能用的引擎踹掉——要踹掉重来点「重启引擎」。
     */
    private void startEngineIfNeeded(Document doc) {
        YumoAiRuntime.State state = YumoAiRuntime.state();
        if (state == YumoAiRuntime.State.READY) {
            setStatus(doc, "引擎已经在跑了（端口 " + YumoAiRuntime.port() + "）。");
            refreshEngineStatus(doc);
            return;
        }
        if (state == YumoAiRuntime.State.STARTING) {
            setStatus(doc, "引擎正在启动，模型大的话要等一两分钟…");
            refreshEngineStatus(doc);
            return;
        }
        restartEngine(doc);
    }

    private void restartEngine(Document doc) {
        // 先把页面上的端口 / 模型存下来，再重启，不然改完点启动会用旧值。
        String portText = value(doc, "ya-port");
        if (portText != null && !portText.isBlank()) {
            YumoAiConfig.setEnginePort(parseInt(portText, YumoAiConfig.enginePort()));
        }
        String modelText = value(doc, "ya-model");
        if (modelText != null) {
            YumoAiConfig.setEngineModelFile(modelText);
        }
        YumoAiClient.invalidateClient();
        YumoAiRuntime.restart();
        YumoAiRuntime.ensureStarted(
                () -> setStatus(doc, "引擎起来了（端口 " + YumoAiRuntime.port() + "）。"),
                err -> setStatus(doc, err));
        setStatus(doc, "正在启动引擎，模型大的话要等一两分钟…");
        refreshEngineStatus(doc);
    }

    private void refreshEngineStatus(Document doc) {
        Element status = doc.getElementById("ya-engine-status");
        if (status == null) {
            return;
        }
        String state = YumoAiRuntime.stateText();
        if (YumoAiRuntime.state() == YumoAiRuntime.State.READY) {
            long up = YumoAiRuntime.uptimeSeconds();
            status.setTextContent(state + " · 端口 " + YumoAiRuntime.port()
                    + (up >= 0 ? " · 已运行 " + up + " 秒" : ""));
        } else if (YumoAiRuntime.state() == YumoAiRuntime.State.FAILED) {
            status.setTextContent(state + "：" + YumoAiRuntime.lastError());
        } else {
            status.setTextContent(state);
        }
    }

    private static void setStatus(Document doc, String text) {
        Element status = doc.getElementById("ya-config-status");
        if (status != null) {
            status.setTextContent(text == null ? "" : text);
        }
    }

    private static String value(Document doc, String id) {
        Element input = doc.getElementById(id);
        if (input == null) {
            return null;
        }
        String v = input.getValue();
        return v == null ? "" : v.trim();
    }

    private static int parseInt(String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}