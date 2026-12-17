package com.yumo233.yumoai.client.photo;

import com.mojang.blaze3d.platform.InputConstants;
import com.yumo233.yumoai.ChatCallbacks;
import com.yumo233.yumoai.PhotoAim;
import com.yumo233.yumoai.YumoAi;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.core.YumoAiSession;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

import org.lwjgl.glfw.GLFW;

/**
 * 拍照模式的客户端总控：把「点按钮 → 关面板 → 取景 → 左键拍 → 回面板 → 发图」串起来。
 *
 * <p>这是 yumoai 自己的默认能力，任何装了本模组的玩法模组都能直接用，不需要自己写界面。
 * 事件由 {@code YumoAiClientSetup} 在客户端初始化时挂上（见 {@code init}）。</p>
 *
 * <p>一帧的时序（这是本类最容易踩的地方）：</p>
 * <ol>
 *   <li>{@link #onClientTick}：处理「该进模式了」「该回面板了」，以及玩家自己开了别的界面时的兜底退出；</li>
 *   <li>{@link #onMouseButton}：左键＝拍、右键＝退，按下和松开全部吃掉，免得原版把左键当攻击；
 *       左键这一下同时置 {@code hideGui}，让**这一帧**就不画原版快捷栏和手臂（截图读的是已画好的帧，
 *       等截图函数里再改就晚了一帧，照片里仍然带着 HUD）；</li>
 *   <li>{@link #onGuiLayer}：画取景框；<b>只在 HUD 最后一层 {@code saving_indicator} 之后画一次</b>
 *       ——{@code RenderGuiLayerEvent.Post} 是每个命名层各发一次，不挑层一帧会画好几遍；</li>
 *   <li>{@link #onRenderFrame}：这一帧画完了才真截图。左键那一下先把 {@link #hidingOverlay} 置真，
 *       本帧的取景框就不画，所以照片里不会有框和自己；</li>
 *   <li>截完立刻把原版 HUD 恢复成快门前的值、退出模式、把聊天面板重新叫出来，再 {@code YumoAi.sendPhoto}。</li>
 * </ol>
 *
 * <p>Esc 的处理分两半：原版在没界面时按 Esc 会 {@code pauseGame} 弹暂停菜单，而
 * {@code InputEvent.Key} 是在那之后才发的、还不能取消。所以先在
 * {@link #onScreenOpening} 里把这次开屏掐掉（{@link ScreenEvent.Opening} 可取消），
 * 再在 {@link #onKeyInput} 里按正常路径退出拍照、回面板。</p>
 */
@OnlyIn(Dist.CLIENT)
public final class PhotoModeClient {

    private static final PhotoModeMachine MODES = new PhotoModeMachine();

    /** 本帧要拍照片：取景框让路，{@link #onRenderFrame} 里真截。 */
    private static boolean hidingOverlay;
    /** 快门这一帧隐藏原版 HUD；截图读完马上恢复，玩家原来是什么态就还原什么态。 */
    private static final ShutterHud SHUTTER_HUD =
            new ShutterHud(hidden -> Minecraft.getInstance().options.hideGui = hidden);
    /** 本段拍照模式里取景框还没记过日志（记一次，云端场景靠这行判断框真的画出来了）。 */
    private static boolean overlayLogged;
    /** 进模式前 HUD 是开着的，退出时得还原。 */
    private static boolean hudWasVisible;
    /** 玩家点了「拍照」，等下一个 tick 去关面板、进模式。 */
    private static boolean pendingEnter;
    /** 该把聊天面板叫回来了（截图完 / 右键退 / Esc 退）。 */
    private static boolean reopenChat;
    /** 点「拍照」那一刻输入框里的字，随照片一起发。 */
    private static String pendingCaption = "";
    /** 按下快门那一刻定下来的取景坐标。 */
    private static PhotoAim pendingAim;
    /** 这次拍照流程绑定的回调（失败时用它把原因交给发起点）；没绑定就是空实现。 */
    private static ChatCallbacks pendingCallbacks = new ChatCallbacks() { };

    private PhotoModeClient() {
    }

    /** 当前是不是在取景。给别的代码/调试用。 */
    public static boolean active() {
        return MODES.active();
    }

    /** 当前模式。 */
    public static PhotoModeMachine.Mode mode() {
        return MODES.mode();
    }

    // ================================================================== 对外入口

    /**
     * 玩家点了聊天面板上的「拍照」。
     *
     * <p>只在有世界时生效：没有世界就没画面可拍，这里直接不理（按钮照样画着，
     * 免得面板布局跳来跳去）。真正的切屏留到下一个 tick 做 —— 现在是 AUI 的点击回调里，
     * 当场换界面容易撞上半初始化的文档。</p>
     *
     * @param caption 输入框里已经打好的字，随照片一起发；可以是空串
     */
    public static void requestPhoto(String caption) {
        requestPhoto(caption, new ChatCallbacks() { });
    }

    /**
     * 同 {@link #requestPhoto(String)}，额外带一个回调：取景 / 截图失败时调它的
     * {@link ChatCallbacks#onPhotoFailed(String)}。发起点（默认界面）靠它拿到失败原因。
     *
     * @param caption   输入框里已经打好的字，随照片一起发；可以是空串
     * @param callbacks 失败通知回调；传 {@code null} 当空实现
     */
    public static void requestPhoto(String caption, ChatCallbacks callbacks) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            YumoAiMod.LOGGER.info("[yumoai-ai] 没有世界，拍照按钮这次不响应。");
            return;
        }
        pendingCaption = caption == null ? "" : caption;
        pendingCallbacks = callbacks == null ? new ChatCallbacks() { } : callbacks;
        overlayLogged = false;
        pendingEnter = true;
    }

    /** 进世界/退世界时把状态清干净（由 {@code YumoAiClientSetup} 在退世界时调）。 */
    public static void reset() {
        pendingEnter = false;
        reopenChat = false;
        pendingCaption = "";
        pendingAim = null;
        pendingCallbacks = new ChatCallbacks() { };
        MODES.exit();
        SHUTTER_HUD.restore();
        restoreHud();
        hidingOverlay = false;
        overlayLogged = false;
    }

    // ================================================================== 事件

    /** 每 tick：进模式 / 兜底退出 / 回面板。 */
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            reset();
            return;
        }
        if (pendingEnter) {
            pendingEnter = false;
            // 先关聊天屏（AUI 的文档跟着 Screen 一起收），再确保没有别的界面挡着
            YumoAi.closeChatScreen();
            if (minecraft.screen != null) {
                minecraft.setScreen(null);
            }
            hudWasVisible = YumoAi.isHudVisible();
            if (hudWasVisible) {
                YumoAi.setHudVisible(false);
            }
            MODES.enter(PhotoModeMachine.Mode.PHOTO);
            YumoAiMod.LOGGER.info("[yumoai-ai] 进入拍照模式。");
        }
        // 玩家自己按 V/背包键把别的界面叫出来时，退出模式，别让取景框和界面叠着
        if (MODES.active() && minecraft.screen != null) {
            exitToChat("界面被打开");
        }
        if (reopenChat && minecraft.screen == null) {
            reopenChat = false;
            YumoAi.openChatScreen();
        }
    }

    /**
     * 鼠标：拍照模式下左键拍、右键退，其它键也吃掉（不让原版当攻击/使用）。
     */
    public static void onMouseButton(InputEvent.MouseButton.Pre event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!MODES.active() || minecraft.screen != null || minecraft.level == null) {
            return;
        }
        if (event.getAction() == InputConstants.PRESS) {
            PhotoModeMachine.Step step = MODES.button(event.getButton());
            if (step.capture()) {
                beginShot();
            } else if (step.exit()) {
                exitToChat("右键");
            }
        }
        event.setCanceled(true);
    }

    /**
     * 合成点击（脚手架的鼠标键注入）喂进来。
     *
     * <p>和 {@link #onMouseButton} 是同一件事，区别只在来源：界面在前台时合成点击由 AUI 直通，
     * 而拍照模式下界面已经关了 —— 脚手架那条路此时会直接调原版
     * {@code gameMode.startDestroyBlock}，<b>根本不发 {@code InputEvent.MouseButton.Pre}</b>，
     * 玩家/自动化点的那一下「左键拍」就没人接。所以合成键在这一层直接驱动模式机。</p>
     *
     * <p>只认按下、不认松开：调用方（{@link com.yumo233.yumoai.client.ScaffoldInputBridge}）
     * 一次注入只报一下。</p>
     */
    public static void onSyntheticButton(int glfwButton) {
        if (!MODES.active()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen != null || minecraft.level == null) {
            return;
        }
        PhotoModeMachine.Step step = MODES.button(glfwButton);
        if (step.capture()) {
            beginShot();
        } else if (step.exit()) {
            exitToChat("右键");
        }
    }

    /**
     * 键盘：拍照模式下 Esc 退出。
     *
     * <p>这个事件不可取消，也发在原版 Esc 处理之后 —— 暂停菜单那一下已经在
     * {@link #onScreenOpening} 被掐掉了，这里只管退出。</p>
     */
    public static void onKeyInput(InputEvent.Key event) {
        if (!MODES.active()) {
            return;
        }
        if (event.getKey() != GLFW.GLFW_KEY_ESCAPE || event.getAction() != InputConstants.PRESS) {
            return;
        }
        exitToChat("Esc");
    }

    /**
     * 拍照模式下任何界面都不该开出来（典型是 Esc 触发的暂停菜单）。
     *
     * <p>取消之后 {@code Minecraft.setScreen} 直接 return，{@code this.screen} 保持为 null，
     * 随后 {@link #onKeyInput} 再把模式退掉、正常回面板。</p>
     */
    public static void onScreenOpening(ScreenEvent.Opening event) {
        if (!MODES.active()) {
            return;
        }
        event.setCanceled(true);
    }

    /**
     * 画取景框。
     *
     * <p>{@code RenderGuiLayerEvent.Post} 对每个已注册的命名层各发一次，必须只认一层，
     * 否则一帧会画 N 遍（半透明的框叠起来颜色会变）。这里挑 HUD 的最后一张
     * {@link VanillaGuiLayers#SAVING_INDICATOR}，画在最上面。</p>
     */
    public static void onGuiLayer(RenderGuiLayerEvent.Post event) {
        if (!VanillaGuiLayers.SAVING_INDICATOR.equals(event.getName())) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (!MODES.active() || minecraft.screen != null || minecraft.level == null) {
            return;
        }
        if (!overlayLogged) {
            overlayLogged = true;
            YumoAiMod.LOGGER.info("[yumoai-ai] 取景框已画出：gui={}x{}。",
                    event.getGuiGraphics().guiWidth(), event.getGuiGraphics().guiHeight());
        }
        PhotoOverlay.render(event.getGuiGraphics(), minecraft, hidingOverlay);
    }

    /** 这一帧画完了才截图：此时取景框已经被 {@link #hidingOverlay} 藏掉。 */
    public static void onRenderFrame(RenderFrameEvent.Post event) {
        if (!hidingOverlay) {
            return;
        }
        hidingOverlay = false;
        PhotoCapture.Result result;
        try {
            result = new PhotoCapture(YumoAi::captureScreenshotPng).shoot();
        } finally {
            // 读取画面失败（包括运行时异常）也必须把原版 HUD 和界面状态还回去。
            if (SHUTTER_HUD.restore()) {
                YumoAiMod.LOGGER.info("[yumoai-ai] 快门 HUD：hideGui after={}",
                        Minecraft.getInstance().options.hideGui);
            }
            restoreHud();
            MODES.exit();
            reopenChat = true;
        }
        String caption = pendingCaption == null ? "" : pendingCaption;
        PhotoAim aim = pendingAim == null ? PhotoAim.none() : pendingAim;
        ChatCallbacks callbacks = pendingCallbacks;
        pendingCaption = "";
        pendingAim = null;
        pendingCallbacks = new ChatCallbacks() { };
        if (!result.ok()) {
            YumoAiMod.LOGGER.info("[yumoai-ai] 拍照失败：{}", result.problem());
            callbacks.onPhotoFailed(result.problem());
            return;
        }
        YumoAiMod.LOGGER.info("[yumoai-ai] 照片已发送：PNG {} 字节，取景 {}。",
                result.png().length, aim.text());
        // 聊天栏只放玩家自己写的话；取景坐标走 PhotoAim → ChatTurn → 各上下文来源，
        // 不进气泡（照片本身由 yumoai 落盘并在气泡里画成图）。
        YumoAi.sendPhoto(caption, result.png(), null, aim, new ChatCallbacks() { });
    }

    // ================================================================== 内部

    /** 左键按下：定坐标、藏取景框和原版 HUD，等这一帧画完再截。 */
    private static void beginShot() {
        Minecraft minecraft = Minecraft.getInstance();
        pendingAim = resolveAim(minecraft);
        boolean hideGuiBefore = minecraft.options.hideGui;
        YumoAiMod.LOGGER.info("[yumoai-ai] 快门 HUD：hideGui before={} during=true", hideGuiBefore);
        SHUTTER_HUD.hideForShutter(hideGuiBefore);
        hidingOverlay = true;
        hudWasVisible = YumoAi.isHudVisible();
        if (hudWasVisible) {
            YumoAi.setHudVisible(false);
        }
    }

    /**
     * 这张照片拍的是哪儿。
     *
     * <p>顺序：① 已注册的上下文来源谁能给出坐标（玩法模组自己算，yumoai 不做任何地形射线）；
     * ② 玩家准星正对着方块就拿那个方块；③ 都没有就是「没打到地面」。</p>
     */
    private static PhotoAim resolveAim(Minecraft minecraft) {
        PhotoAim fromSource = YumoAiSession.aimFromSources();
        if (fromSource != null) {
            return fromSource;
        }
        HitResult hit = minecraft.hitResult;
        if (hit instanceof BlockHitResult block) {
            BlockPos pos = block.getBlockPos();
            return PhotoAim.block(pos.getX(), pos.getY(), pos.getZ());
        }
        return PhotoAim.none();
    }

    /** 退出拍照模式并回聊天面板。 */
    private static void exitToChat(String why) {
        pendingCaption = "";
        pendingAim = null;
        pendingCallbacks = new ChatCallbacks() { };
        hidingOverlay = false;
        overlayLogged = false;
        SHUTTER_HUD.restore();
        restoreHud();
        if (MODES.exit()) {
            YumoAiMod.LOGGER.info("[yumoai-ai] 退出拍照模式（{}）。", why);
        }
        reopenChat = true;
    }

    private static void restoreHud() {
        if (hudWasVisible) {
            hudWasVisible = false;
            YumoAi.setHudVisible(true);
        }
    }
}