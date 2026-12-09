package com.yumo233.yumoai.client.photo;

/**
 * 拍照模式的开关状态机。
 *
 * <p>只有两态：{@link Mode#OFF} 和 {@link Mode#PHOTO}。worldbox 那边还有第三态 {@code PIN}
 * （标点），yumoai 是公用库，标点属于玩法模组自己的事，不往这里带。</p>
 *
 * <p>状态机本身不碰 Minecraft 任何类型：输入事件进来问一句「这个键要干什么」，
 * 拿到 {@link Step} 之后由 {@link PhotoModeClient} 去真干活。这样单测能直接构造它。</p>
 */
public final class PhotoModeMachine {

    /** 鼠标左键在 GLFW 里的编号。 */
    public static final int LEFT = 0;
    /** 鼠标右键在 GLFW 里的编号。 */
    public static final int RIGHT = 1;

    /** 当前模式。 */
    public enum Mode {
        /** 没在拍照。 */
        OFF,
        /** 取景中：画取景框，左键拍、右键退。 */
        PHOTO
    }

    /**
     * 一个输入键的处置结果。
     *
     * @param mode     处理完之后的状态
     * @param capture  这一下要按快门
     * @param exit     这一下要退出拍照模式、回聊天面板
     */
    public record Step(Mode mode, boolean capture, boolean exit) {
    }

    private Mode mode = Mode.OFF;

    /** 当前模式。 */
    public Mode mode() {
        return mode;
    }

    /** 是否正处在拍照模式。 */
    public boolean active() {
        return mode != Mode.OFF;
    }

    /**
     * 切到目标模式。传 {@code null} 或 {@link Mode#OFF} 等同于 {@link #exit()}。
     *
     * @return 状态有没有真的变
     */
    public boolean enter(Mode target) {
        if (target == null || target == Mode.OFF) {
            return exit();
        }
        if (mode == target) {
            return false;
        }
        mode = target;
        return true;
    }

    /**
     * 退出拍照模式。
     *
     * @return 状态有没有真的变（本来就在 OFF 就是 {@code false}，调用方据此避免重复回面板）
     */
    public boolean exit() {
        if (mode == Mode.OFF) {
            return false;
        }
        mode = Mode.OFF;
        return true;
    }

    /**
     * 按下一个鼠标键，问它要干什么。
     *
     * <p>没在拍照时什么都不吃；拍照时左键拍、右键退。其它键（中键、侧键）原样返回，
     * 让调用方决定要不要放行。</p>
     */
    public Step button(int glfwButton) {
        if (mode == Mode.OFF) {
            return new Step(mode, false, false);
        }
        if (glfwButton == RIGHT) {
            mode = Mode.OFF;
            return new Step(mode, false, true);
        }
        if (glfwButton == LEFT) {
            return new Step(mode, true, false);
        }
        return new Step(mode, false, false);
    }
}
