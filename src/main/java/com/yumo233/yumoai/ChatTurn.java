package com.yumo233.yumoai;

/**
 * 这一轮请求是什么类型 —— 给 {@link ContextSource#textFor(ChatTurn)} 判断用。
 *
 * <p>两种：{@link Kind#CHAT}（玩家敲字发出来的普通过话）和
 * {@link Kind#PHOTO}（玩家刚拍了一张截图，{@link #aim()} 是那一刻的取景坐标）。
 * 来源可以按类型给不一样的上下文：拍照轮可以多说点「画面里是什么」，
 * 普通过话轮就别提截图。</p>
 *
 * <p>这是个不可变的值，构造用 {@link #chat(String)} / {@link #photo(PhotoAim, String)}。</p>
 *
 * @param kind        这一轮的类型，不会是 {@code null}
 * @param aim         拍照轮的取景坐标；普通过话轮恒为 {@link PhotoAim#none()}
 * @param userMessage 玩家这一轮自己写的话（已经 trim，可能是空串）
 */
public record ChatTurn(Kind kind, PhotoAim aim, String userMessage) {

    /** 这一轮是哪种。 */
    public enum Kind {
        /** 普通过话：玩家在输入框里敲了一句话。 */
        CHAT,
        /** 拍照轮：玩家按左键拍了一张截图。 */
        PHOTO
    }

    public ChatTurn {
        kind = kind == null ? Kind.CHAT : kind;
        aim = aim == null ? PhotoAim.none() : aim;
        userMessage = userMessage == null ? "" : userMessage;
    }

    /** 普通过话轮。 */
    public static ChatTurn chat(String userMessage) {
        return new ChatTurn(Kind.CHAT, PhotoAim.none(), userMessage);
    }

    /** 拍照轮；{@code aim} 传 {@code null} 当「没打到地面」。 */
    public static ChatTurn photo(PhotoAim aim, String userMessage) {
        return new ChatTurn(Kind.PHOTO, aim, userMessage);
    }

    /** 是不是拍照轮。 */
    public boolean isPhoto() {
        return kind == Kind.PHOTO;
    }
}