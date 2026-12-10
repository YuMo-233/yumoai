package com.yumo233.yumoai.client;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.BooleanSupplier;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.client.photo.PhotoModeClient;
import com.yumo233.yumoai.ui.YumoAiInjection;
import com.yumo233.yumoai.ui.YumoAiUi;

import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;

/**
 * 和「脚手架」（{@code aiscaffold}）之间的<b>软依赖桥</b>。
 *
 * <h2>为什么是纯反射，而不是 {@code compileOnly}</h2>
 * <p>工单原来设想用 {@code compileOnly} + 懒加载。实际不行：脚手架没有 maven 发布点
 * （{@code build.gradle} 里虽有 {@code maven-publish} 插件但没有 publish 仓库），
 * 唯一产物是它自己机器上的 {@code build/libs/aiscaffold-1.0.0.jar}；一旦把绝对路径写进
 * {@code build.gradle}，别人的机器和 CI（{@code .github/workflows/build.yml}）就直接编不过。
 * 所以这里用更彻底的一档：<b>全反射 + {@link Proxy}</b>，源码里不出现任何脚手架的
 * 类型引用，只有几个字符串常量。</p>
 *
 * <h2>缺席时怎么保证不炸</h2>
 * <ul>
 *   <li>{@link #arm()} 是唯一入口，整段包在 {@code try/catch (Throwable)} 里，
 *       任何一步失败只打一行日志然后安静退出；</li>
 *   <li>{@code Handler} 用 {@link Proxy} 现造，不会触发 {@code InjectionHooks} 的静态初始化
 *       之外的任何链接；{@code Class.forName} 找不到类就抛 {@code ClassNotFoundException}，
 *       被同一个 catch 吃掉；</li>
 *   <li>本类没有任何字段类型来自脚手架，所以本模组自己被加载时不会产生
 *       {@code NoClassDefFoundError}。</li>
 * </ul>
 *
 * <p>脚手架那边（{@code InputInjector}）注入前会先问
 * {@code InjectionHooks.handleText/handleClick}：返回 {@code true} 表示我们吃掉了这次注入，
 * 它就不再往下走原版 {@code Screen} 和 {@code HumanPathInjector} 那条路。</p>
 */
public final class ScaffoldInputBridge {

    private static final String MOD_ID = "aiscaffold";
    private static final String HOOKS_CLASS = "com.yumo233.aiscaffold.client.InjectionHooks";
    private static final String CONTROL_CLASS = "com.yumo233.aiscaffold.client.AiControl";
    private static final String OVERLAY_CLASS = "com.yumo233.aiscaffold.client.TakeoverOverlay";

    /** 脚手架不在场时的兜底：接管胶囊的几何（GUI 坐标，镜像 TakeoverOverlay 的常量）。 */
    private static final int FALLBACK_OVERLAY_WIDTH = 180;
    private static final int FALLBACK_OVERLAY_HEIGHT = 20;
    private static final int FALLBACK_OVERLAY_TOP = 6;

    private static boolean armed;
    private static Object handler;
    private static Method registerMethod;
    private static Method unregisterMethod;

    /** 脚手架那侧的「现在谁占着槽位」取值方法（{@code handler()}）；没有它自愈做不了，缺了就不做。 */
    private static Method handlerGetter;

    /**
     * 自愈节流：面板一直开着时，每这么多 tick 查一次槽位。
     *
     * <p>面板<b>刚进前台</b>的那个 tick 不节流，直接查——玩家/自动化一开面板就想点，
     * 等满一个节流周期会出现「面板开了但按钮还是点不动」的空档。</p>
     */
    static final int SELFHEAL_INTERVAL_TICKS = 20;

    private static boolean tickInForeground;
    private static int ticksSinceCheck;

    /** 「聊天面板在前台」的判定；单测里注入假实现，免得为了自愈去拉起 Minecraft。 */
    static BooleanSupplier chatForegroundProbe;

    /** 运行期从脚手架反射拿到的胶囊判定；拿不到就用兜底常量自己算。 */
    private static Method overlayIsInside;
    private static Method overlayVisible;
    private static int overlayWidth = FALLBACK_OVERLAY_WIDTH;
    private static int overlayHeight = FALLBACK_OVERLAY_HEIGHT;
    private static int overlayTop = FALLBACK_OVERLAY_TOP;

    private ScaffoldInputBridge() {
    }

    /**
     * 如果脚手架在场，就把我们的 {@code Handler} 注册进去。不在场什么都不做。
     *
     * <p>可以重复调用，第二次直接返回。任何时候都不抛异常。</p>
     */
    public static void arm() {
        if (armed) {
            return;
        }
        armed = true;
        try {
            if (!ModList.get().isLoaded(MOD_ID)) {
                logDebug("[yumoai] 没装脚手架（{}），跳过合成输入桥接。", MOD_ID);
                return;
            }
            if (!install(ScaffoldInputBridge.class.getClassLoader())) {
                return;
            }

            // 关游戏时把自己的 Handler 摘掉，别留个悬空引用（脚手架自己也可能在退出流程里跑）。
            try {
                Runtime.getRuntime().addShutdownHook(
                        new Thread(ScaffoldInputBridge::disarm, "yumoai-scaffold-bridge-exit"));
            } catch (Throwable ignored) {
                // 关不掉就算了，不影响功能。
            }

            logInfo("[yumoai] 已接上脚手架的合成输入钩子，面板输入框与按钮走 AUI 直通。");
        } catch (Throwable t) {
            // 版本对不上、接口改了、类没找到……一律当「没有脚手架」处理。
            logDebug("[yumoai] 挂接脚手架合成输入钩子失败，走原生路径：{}", t.toString());
        }
    }

    /**
     * 真正的挂接动作：只认类名，全部走反射，拿不到就当「没有脚手架」。
     *
     * <p>包内可见是为了让单测直接驱动这段反射路径：{@link #arm()} 会先问 {@code ModList}
     * 装没装脚手架，单测环境里没有 FML，绕过去才测得到下面这段。</p>
     *
     * @return 处理器已经注册进槽位返回 {@code true}；任何一步失败返回 {@code false}，不抛异常
     */
    static boolean install(ClassLoader loader) {
        try {
            Class<?> hooksClass = Class.forName(HOOKS_CLASS, true, loader);
            Class<?> handlerClass = Class.forName(HOOKS_CLASS + "$Handler", true, loader);

            Method register = hooksClass.getMethod("register", handlerClass);
            Method unregister;
            try {
                unregister = hooksClass.getMethod("unregister", handlerClass);
            } catch (NoSuchMethodException ignored) {
                unregister = null;
            }
            Method getter;
            try {
                getter = hooksClass.getMethod("handler");
            } catch (NoSuchMethodException ignored) {
                // 老版本脚手架没有这个 getter：照常挂接，只是没了自愈能力。
                getter = null;
            }

            Object proxy = Proxy.newProxyInstance(loader, new Class<?>[] { handlerClass }, new HookHandler());
            register.invoke(null, proxy);

            registerMethod = register;
            unregisterMethod = unregister;
            handlerGetter = getter;
            handler = proxy;
            resolveOverlayGeometry(loader);
            return true;
        } catch (Throwable t) {
            logDebug("[yumoai] 挂接脚手架合成输入钩子失败，走原生路径：{}", t.toString());
            return false;
        }
    }

    /** 退出时把 Handler 摘掉。幂等，不抛异常。 */
    public static void disarm() {
        Object current = handler;
        if (current == null || unregisterMethod == null) {
            return;
        }
        try {
            unregisterMethod.invoke(null, current);
        } catch (Throwable ignored) {
            // 退出阶段，失败了也没什么可做的。
        }
    }

    /**
     * 每客户端 tick 调一次：聊天面板在前台、而脚手架的槽位被别的模组顶掉时，
     * 把自己的处理器重新注册回去。不抛异常。
     *
     * <h2>为什么需要这个</h2>
     * <p>{@code InjectionHooks} 只有<b>一个</b>槽位：{@code register} 无条件覆盖，
     * {@code unregister} 只在「当前就是它」时才清空。worldbox 的对局设置页开页注册自己的处理器、
     * 关页撤自己的处理器——撤的那一刻槽位直接被清成 null，而我们那份早在开页时就被覆盖掉了，
     * 没人替我们收回去。于是「开关一次设置页」之后，槽位永远是空的，面板上的拍照 / 标点 / 发送
     * 按钮就被脚手架的默认路线接管，合成点击再也不经我们手。</p>
     *
     * <h2>两条边界</h2>
     * <ul>
     *   <li><b>面板不在前台时绝不抢槽位。</b>别的界面正在用这个钩子时抢过来，等于把我们的
     *       输入接管逻辑塞进人家的界面，后果比点不动更糟。</li>
     *   <li><b>面板刚进前台的当拍就查</b>（见 {@link #SELFHEAL_INTERVAL_TICKS}），
     *       平时则按节流周期查，避免每 tick 都反射调用。</li>
     * </ul>
     */
    public static void tick() {
        Method getter = handlerGetter;
        Object mine = handler;
        if (getter == null || mine == null) {
            // 没装脚手架 / 挂接没成 / 脚手架没有 handler() 取值方法：没得自愈，直接走。
            return;
        }
        try {
            if (!chatPanelInForeground()) {
                // 不在前台：别人（设置页等）可能在用这个槽位，让路，并记住「没在前台」这件事。
                tickInForeground = false;
                return;
            }
            boolean justOpened = !tickInForeground;
            tickInForeground = true;
            if (!justOpened && ++ticksSinceCheck < SELFHEAL_INTERVAL_TICKS) {
                return;
            }
            ticksSinceCheck = 0;

            Object current = getter.invoke(null);
            if (current == mine) {
                return;
            }
            logDebug("[yumoai] 脚手架输入槽位被顶掉了（当前={}），面板在前台，重新注册我们的处理器。",
                    current == null ? "空" : current.getClass().getName());
            registerMethod.invoke(null, mine);
        } catch (Throwable t) {
            // 自愈只是兜底，出任何问题都不能影响正常 tick。
            logDebug("[yumoai] 输入槽位自愈检查失败，忽略：{}", t.toString());
        }
    }

    /** 聊天面板是不是在前台。拿不准就当不在，宁可不抢槽位。 */
    private static boolean chatPanelInForeground() {
        BooleanSupplier probe = chatForegroundProbe;
        if (probe != null) {
            return probe.getAsBoolean();
        }
        try {
            if (YumoAiUi.isChatOpen()) {
                return true;
            }
        } catch (Throwable t) {
            // 界面层还没起来（加载阶段）：当它不在前台。
            return false;
        }
        // 拍照模式下没有界面，但合成点击还得经我们这个钩子（见 HookHandler 的 click 分支），
        // 所以这时候也算「前台」，自愈照样要把槽位抢回来。
        try {
            return PhotoModeClient.active();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 单测用：把所有静态状态清回初始值，免得上一个用例的挂接状态串到下一个。 */
    static void resetForTest() {
        armed = false;
        handler = null;
        registerMethod = null;
        unregisterMethod = null;
        handlerGetter = null;
        tickInForeground = false;
        ticksSinceCheck = 0;
        chatForegroundProbe = null;
        overlayIsInside = null;
        overlayVisible = null;
        overlayWidth = FALLBACK_OVERLAY_WIDTH;
        overlayHeight = FALLBACK_OVERLAY_HEIGHT;
        overlayTop = FALLBACK_OVERLAY_TOP;
    }

    // ------------------------------------------------------------------
    // 日志：单测里 YumoAiMod 加载不了（Minecraft 不在测试 classpath），
    // 所以这里把 YumoAiMod.LOGGER 的访问包进吞异常的辅助方法——
    // 自愈代码必须做到「任何异常都出不去」。
    // ------------------------------------------------------------------
    private static void logInfo(String format, Object... args) {
        try {
            YumoAiMod.LOGGER.info(format, args);
        } catch (Throwable ignored) {
            // 日志失败不是错误。
        }
    }

    private static void logDebug(String format, Object... args) {
        try {
            YumoAiMod.LOGGER.debug(format, args);
        } catch (Throwable ignored) {
            // 日志失败不是错误。
        }
    }

    private static void logWarn(String format, Object... args) {
        try {
            YumoAiMod.LOGGER.warn(format, args);
        } catch (Throwable ignored) {
            // 日志失败不是错误。
        }
    }

    /**
     * 从脚手架反射读胶囊几何。
     *
     * <p>直接读它的常量和方法，而不是在本地抄一份：万一那边改了宽高，我们跟着变，
     * 不会出现「它画在 A 处、我们以为在 B 处」从而点穿胶囊的惨案。</p>
     */
    private static void resolveOverlayGeometry(ClassLoader loader) {
        try {
            Class<?> overlay = Class.forName(OVERLAY_CLASS, true, loader);
            overlayIsInside = overlay.getMethod("isInside", double.class, double.class, int.class);
            overlayWidth = overlay.getField("WIDTH").getInt(null);
            overlayHeight = overlay.getField("HEIGHT").getInt(null);
            overlayTop = overlay.getField("TOP_MARGIN").getInt(null);
        } catch (Throwable t) {
            overlayIsInside = null;
            overlayWidth = FALLBACK_OVERLAY_WIDTH;
            overlayHeight = FALLBACK_OVERLAY_HEIGHT;
            overlayTop = FALLBACK_OVERLAY_TOP;
            logDebug("[yumoai] 读不到接管胶囊几何，改用兜底常量：{}", t.toString());
        }
        try {
            overlayVisible = Class.forName(CONTROL_CLASS, true, loader).getMethod("overlayVisible");
        } catch (Throwable t) {
            overlayVisible = null;
        }
    }

    /**
     * 这个 GUI 坐标是不是落在「AI 操作中 · 点击接管」那颗胶囊上。
     *
     * <p>点它的后果是把控制权交给人类、AI 的整条注入链当场断掉，所以必须识别出来并吞掉。
     * 胶囊只画在 AI 态，非 AI 态一律不算命中。</p>
     */
    private static boolean isTakeoverCapsule(double guiX, double guiY) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null) {
            return false;
        }
        int guiWidth = mc.getWindow().getGuiScaledWidth();

        if (overlayVisible != null) {
            try {
                Object visible = overlayVisible.invoke(null);
                if (Boolean.FALSE.equals(visible)) {
                    return false;
                }
            } catch (Throwable ignored) {
                // 读不到状态就当它可见，宁可少点一次。
            }
        }
        if (overlayIsInside != null) {
            try {
                return Boolean.TRUE.equals(overlayIsInside.invoke(null, guiX, guiY, guiWidth));
            } catch (Throwable ignored) {
                // 掉到下面用常量算。
            }
        }
        double left = (guiWidth - overlayWidth) / 2.0d;
        return guiX >= left && guiX <= left + overlayWidth
                && guiY >= overlayTop && guiY <= overlayTop + overlayHeight;
    }

    /** 我们交给脚手架的 {@code InjectionHooks.Handler} 实现，全靠 {@link Proxy} 顶着。 */
    private static final class HookHandler implements InvocationHandler {

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            try {
                switch (name) {
                    case "text" -> {
                        String text = args != null && args.length > 0 && args[0] instanceof String s ? s : null;
                        return YumoAiInjection.injectText(text);
                    }
                    case "click" -> {
                        double guiX = args != null && args.length > 0 && args[0] instanceof Double d ? d : 0.0d;
                        double guiY = args != null && args.length > 1 && args[1] instanceof Double d ? d : 0.0d;
                        int button = args != null && args.length > 2 && args[2] instanceof Integer i ? i : 0;
                        if (isTakeoverCapsule(guiX, guiY)) {
                            // 吞掉：既不派发给页面，也不让脚手架回落到真实鼠标路线。
                            logDebug("[yumoai] 合成点击落在接管胶囊上，已拦截（{}, {}）。", guiX, guiY);
                            return Boolean.TRUE;
                        }
                        if (PhotoModeClient.active()) {
                            // 拍照模式没有界面：脚手架那条路此时直接调原版 worldClick（无界面点击 =
                            // 攻击/破坏方块），压根不发 InputEvent.MouseButton.Pre，左键拍就没人接。
                            // 在这个钩子里吃下来，直接驱动拍照模式机。
                            PhotoModeClient.onSyntheticButton(button);
                            return Boolean.TRUE;
                        }
                        return YumoAiInjection.injectClick(guiX, guiY, button);
                    }
                    case "toString" -> {
                        return "YumoAiScaffoldBridgeHandler";
                    }
                    case "hashCode" -> {
                        return System.identityHashCode(proxy);
                    }
                    case "equals" -> {
                        return args != null && args.length > 0 && proxy == args[0];
                    }
                    default -> {
                        // 接口以后加了新的 default 方法：按「不接管」返回，
                        // 让脚手架自己走原路，同时留一行痕。
                        logDebug("[yumoai] 脚手架钩子出现未实现的方法：{}", name);
                        return defaultValue(method.getReturnType());
                    }
                }
            } catch (Throwable t) {
                // 注入过程中出任何问题都不能把异常抛回脚手架（它那边是 http 线程等结果）。
                logWarn("[yumoai] 合成输入处理失败：{}", t.toString());
                return defaultValue(method.getReturnType());
            }
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return Boolean.FALSE;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == double.class) {
                return 0.0d;
            }
            if (type == float.class) {
                return 0.0f;
            }
            if (type == short.class) {
                return (short) 0;
            }
            if (type == byte.class) {
                return (byte) 0;
            }
            if (type == char.class) {
                return (char) 0;
            }
            return null;
        }
    }
}