package com.yumo233.yumoai.client;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.ui.YumoAiInjection;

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
                YumoAiMod.LOGGER.debug("[yumoai] 没装脚手架（{}），跳过合成输入桥接。", MOD_ID);
                return;
            }

            ClassLoader loader = ScaffoldInputBridge.class.getClassLoader();
            Class<?> hooksClass = Class.forName(HOOKS_CLASS, true, loader);
            Class<?> handlerClass = Class.forName(HOOKS_CLASS + "$Handler", true, loader);

            registerMethod = hooksClass.getMethod("register", handlerClass);
            try {
                unregisterMethod = hooksClass.getMethod("unregister", handlerClass);
            } catch (NoSuchMethodException ignored) {
                unregisterMethod = null;
            }

            handler = Proxy.newProxyInstance(loader, new Class<?>[] { handlerClass }, new HookHandler());
            registerMethod.invoke(null, handler);
            resolveOverlayGeometry(loader);

            // 关游戏时把自己的 Handler 摘掉，别留个悬空引用（脚手架自己也可能在退出流程里跑）。
            try {
                Runtime.getRuntime().addShutdownHook(
                        new Thread(ScaffoldInputBridge::disarm, "yumoai-scaffold-bridge-exit"));
            } catch (Throwable ignored) {
                // 关不掉就算了，不影响功能。
            }

            YumoAiMod.LOGGER.info("[yumoai] 已接上脚手架的合成输入钩子，面板输入框与按钮走 AUI 直通。");
        } catch (Throwable t) {
            // 版本对不上、接口改了、类没找到……一律当「没有脚手架」处理。
            YumoAiMod.LOGGER.debug("[yumoai] 挂接脚手架合成输入钩子失败，走原生路径：{}", t.toString());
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
            YumoAiMod.LOGGER.debug("[yumoai] 读不到接管胶囊几何，改用兜底常量：{}", t.toString());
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
                            YumoAiMod.LOGGER.debug("[yumoai] 合成点击落在接管胶囊上，已拦截（{}, {}）。", guiX, guiY);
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
                        YumoAiMod.LOGGER.debug("[yumoai] 脚手架钩子出现未实现的方法：{}", name);
                        return defaultValue(method.getReturnType());
                    }
                }
            } catch (Throwable t) {
                // 注入过程中出任何问题都不能把异常抛回脚手架（它那边是 http 线程等结果）。
                YumoAiMod.LOGGER.warn("[yumoai] 合成输入处理失败：{}", t.toString());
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