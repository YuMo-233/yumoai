package com.yumo233.aiscaffold.client;

import java.util.ArrayList;
import java.util.List;

/**
 * 测试替身：和真实脚手架<b>同一个全限定名</b>的 {@code InjectionHooks}。
 *
 * <p>{@code ScaffoldInputBridge} 全程走 {@code Class.forName} 反射找这个类，
 * 所以测试 classpath 上放一份同 FQN 的假货，就能把真实反射路径整条跑起来，
 * 不需要真的装脚手架、也不需要 Minecraft。</p>
 *
 * <p>语义照抄真实实现：<b>单槽位</b>，{@code register} 无条件覆盖，
 * {@code unregister} 只在「当前就是它」时清空。这是自愈逻辑存在的全部理由。</p>
 */
public final class InjectionHooks {

    /** 和真实脚手架同名的处理器接口；方法都是 default，测试里只关心是不是同一个对象。 */
    public interface Handler {
        default boolean text(String text) {
            return false;
        }

        default boolean click(double guiX, double guiY, int button) {
            return false;
        }
    }

    private static Handler handler;

    /** 记录注册动作，便于断言「没有乱注册」。 */
    public static final List<Handler> REGISTERED = new ArrayList<>();

    private InjectionHooks() {
    }

    public static void register(Handler h) {
        handler = h;
        REGISTERED.add(h);
    }

    public static void unregister(Handler oldHandler) {
        if (handler == oldHandler) {
            handler = null;
        }
    }

    public static Handler handler() {
        return handler;
    }

    /** 模拟别的模组（比如 worldbox 的对局设置页）把自己的处理器塞进槽位。 */
    public static Handler registerForeign() {
        Handler foreign = new Handler() {
            @Override
            public String toString() {
                return "ForeignHandler";
            }
        };
        register(foreign);
        return foreign;
    }

    /** 每个用例前清干净，别让槽位和日志串场。 */
    public static void reset() {
        handler = null;
        REGISTERED.clear();
    }
}
