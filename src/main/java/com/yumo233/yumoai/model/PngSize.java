package com.yumo233.yumoai.model;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * PNG 固有尺寸（宽 × 高），只读文件头 {@code IHDR}，不解码像素。
 *
 * <p>聊天里的照片就是截图落盘的 PNG（{@link PhotoStore}）。界面要按原图比例画，
 * 就必须先知道原图多大：AUI 1.3.2 不会替 {@code height:auto} 解固有比例，
 * 拿到宽高才能在 HTML 里写确定的 {@code width}/{@code height}。</p>
 *
 * <p>读头只要 24 字节，比 {@code ImageIO.read} 快一个数量级，也不占解码内存；
 * 截图最大边 1024（{@link YumoAiScreenshot#MAX_EDGE}）虽不算大，但每帧都可能重建
 * 聊天 HTML，能省的解码还是省掉。</p>
 */
public final class PngSize {

    /** PNG 文件签名，8 字节。 */
    private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    /** 签名(8) + 长度(4) + 类型(4) + 宽(4) + 高(4)。 */
    private static final int HEADER_BYTES = 24;

    /**
     * 像素尺寸。
     *
     * @param width  宽（像素，1 起）
     * @param height 高（像素，1 起）
     */
    public record Size(int width, int height) {

        /** 宽高比（宽 / 高）；尺寸非法时返回 0。 */
        public double aspect() {
            return height > 0 ? (double) width / height : 0.0;
        }
    }

    private PngSize() {}

    /**
     * 读 PNG 头里的固有尺寸。
     *
     * @param file PNG 文件
     * @return 尺寸；文件不存在、读不动、不是 PNG、或宽高为 0 时返回 {@code null}
     */
    public static Size read(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        byte[] head = new byte[HEADER_BYTES];
        int filled = 0;
        try (InputStream in = Files.newInputStream(file)) {
            while (filled < HEADER_BYTES) {
                int read = in.read(head, filled, HEADER_BYTES - filled);
                if (read < 0) {
                    return null;
                }
                filled += read;
            }
        } catch (IOException e) {
            return null;
        }
        for (int i = 0; i < SIGNATURE.length; i++) {
            if (head[i] != SIGNATURE[i]) {
                return null;
            }
        }
        if (head[12] != 'I' || head[13] != 'H' || head[14] != 'D' || head[15] != 'R') {
            return null;
        }
        int width = bigEndianInt(head, 16);
        int height = bigEndianInt(head, 20);
        if (width <= 0 || height <= 0) {
            return null;
        }
        return new Size(width, height);
    }

    private static int bigEndianInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }
}