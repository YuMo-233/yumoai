package com.yumo233.yumoai.ui;

import java.util.List;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import com.yumo233.yumoai.api.ApiPlan;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;

/**
 * 计划详情面板：把计划完整摊开给玩家看（摘要、竖排节点链、风险、状态），
 * 三个决定按钮「取消计划 / 继续规划 / 执行计划」只在这里。
 *
 * <p>为什么单开一页：聊天面板高度只有 250 GUI px，计划卡还要跟消息区抢地方；
 * 详情单独一页就能给每步一行、给风险一整段，还不用在卡片里塞滚动条。</p>
 *
 * <p>同一时间只开一份（{@link #open(Screen)} 里判重），关掉后计划状态留着，
 * 直到被「执行计划 / 取消计划」或者下一份计划替换。</p>
 */
public final class PlanDetailScreen extends ApricityScreen {

    /** 页面路径（{@code YumoAiRuntime.PAGE_FILES} 里要同步登记）。 */
    static final String PATH = "yumoai/ai/plan-detail.html";

    /** 布局导出的元素：G37a / G37b 靠这几个 id 拿读数。 */
    static final List<String> DETAIL_IDS = List.of(
            "ya-detail-status", "ya-detail-summary", "ya-detail-chain",
            "ya-detail-risk", "ya-detail-exec", "ya-detail-revise", "ya-detail-cancel");

    private final Screen parent;
    private Document boundDoc;

    private PlanDetailScreen(Screen parent) {
        super(PATH);
        this.parent = parent;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    /**
     * 打开详情面板（只开一份）。
     *
     * <p>必须在客户端渲染线程上调：{@code setScreen} 在别的线程跑会把半初始化的界面挂到
     * {@code mc.screen} 上，下一帧直接 NPE 崩客户端。这里再兜一次线程判断。</p>
     *
     * @param parent 关掉后要回去的界面（一般是聊天面板）
     */
    public static void open(Screen parent) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        if (!mc.isSameThread()) {
            mc.execute(() -> open(parent));
            return;
        }
        if (PlanCard.current() == null) {
            return;
        }
        if (mc.screen instanceof PlanDetailScreen existing) {
            // 已经开着：重复点只刷新内容（同一份计划详情不叠第二份）。
            existing.refresh();
            return;
        }
        mc.setScreen(new PlanDetailScreen(parent));
    }

    /** 详情面板是不是开着。 */
    static boolean isOpen() {
        Minecraft mc = Minecraft.getInstance();
        return mc != null && mc.screen instanceof PlanDetailScreen;
    }

    static void refreshOpen() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.screen instanceof PlanDetailScreen existing) {
            existing.refresh();
        }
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
        Document doc = getLinkedDocument();
        if (doc != null && doc.isActive()) {
            // 只在 YUMOAI_DEBUG_LAYOUT 打开时打；G37a/G37b 的布局读数就从这行来。
            YumoAiLayoutDump.dump("plan-detail", doc, DETAIL_IDS);
        }
    }

    /** 关页面：先让 AUI 把文档销毁，再回到来的那个界面（聊天面板）。 */
    @Override
    public void onClose() {
        super.onClose();
        if (parent instanceof YumoAiUi.ChatScreen) {
            // 换屏时旧聊天文档已移除。新建页面以重新绑定输入框、草稿和计划卡。
            UiPages.openChat();
        } else if (parent != null) {
            Minecraft.getInstance().setScreen(parent);
        }
    }

    // ------------------------------------------------------------------ 绑事件

    private void bind(Document doc) {
        if (doc == null) {
            return;
        }
        AuiViewportCompensation.applyTo(doc, PATH);
        if (boundDoc == doc) {
            refresh();
            return;
        }
        boundDoc = doc;

        Element close = doc.getElementById("ya-detail-close");
        if (close != null) {
            close.addEventListener("click", e -> onClose());
        }
        Element cancel = doc.getElementById("ya-detail-cancel");
        if (cancel != null) {
            // 作废这份计划：状态变「已取消」，留在卡片上给玩家看个回执。
            cancel.addEventListener("click", e -> {
                YumoAiUi.cancelCurrentPlan();
                refresh();
            });
        }
        Element revise = doc.getElementById("ya-detail-revise");
        if (revise != null) {
            // 继续规划：把输入框里那句话发出去改这份计划，改完回聊天面板看新卡。
            revise.addEventListener("click", e -> {
                YumoAiUi.submitPlanRevision();
                onClose();
            });
        }
        Element exec = doc.getElementById("ya-detail-exec");
        if (exec != null) {
            // 执行计划：走原来「就这么干」的确认路径（交给注册的处理方）。
            exec.addEventListener("click", e -> {
                e.preventDefault();
                if (PlanPanelController.confirmCurrentPlan()) {
                    onClose();
                } else {
                    refresh();
                }
            });
        }
        refresh();
    }

    /** 按当前计划重画面板；计划没了就关掉。 */
    private void refresh() {
        Document doc = getLinkedDocument();
        if (doc == null || !doc.isActive()) {
            return;
        }
        ApiPlan plan = PlanCard.current();
        if (plan == null) {
            onClose();
            return;
        }
        Element status = doc.getElementById("ya-detail-status");
        if (status != null) {
            status.setTextContent("当前状态：" + PlanCard.detailStatusText());
        }
        setHtml(doc, "ya-detail-summary", PlanCard.summaryText(plan));
        setHtml(doc, "ya-detail-chain", PlanCard.chainHtml(plan));
        setHtml(doc, "ya-detail-risk", PlanCard.riskHtml(plan));

        setDisabled(doc, "ya-detail-exec", !PlanCard.canConfirm());
        setDisabled(doc, "ya-detail-cancel", !PlanCard.canDecide());
        setDisabled(doc, "ya-detail-revise", !PlanCard.canDecide());
    }

    private static void setHtml(Document doc, String id, String html) {
        Element el = doc.getElementById(id);
        if (el != null) {
            el.setInnerHTML(html == null ? "" : html);
        }
    }

    private static void setDisabled(Document doc, String id, boolean disabled) {
        Element el = doc.getElementById(id);
        if (el == null) {
            return;
        }
        if (disabled) {
            el.setAttribute("disabled", "true");
        } else {
            el.removeAttribute("disabled");
        }
    }
}
