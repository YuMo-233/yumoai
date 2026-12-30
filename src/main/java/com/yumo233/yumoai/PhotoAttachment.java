package com.yumo233.yumoai;

/** 一张待发送的 PNG、它在面板目录下的相对路径和取景坐标。 */
public record PhotoAttachment(byte[] png, String imagePath, PhotoAim aim) {
    public static final int MAX_PER_MESSAGE = 4;
}
