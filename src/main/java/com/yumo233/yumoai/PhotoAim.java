package com.yumo233.yumoai;

/**
 * 这一张截图对着哪儿 —— 给上下文来源用的一小包坐标。
 *
 * <p>按下快门那一刻（客户端线程）定下来：优先取玩法模组注册的
 * {@link ContextSource#aimForPhoto()}，其次取玩家准星打到的方块，
 * 都拿不到就是 {@link #none()}。</p>
 *
 * <p>坐标本身的含义由玩法模组决定：原版方块坐标用 {@link #block(int, int, int)}，
 * 沙盘那类没有「方块高」的世界用 {@link #flat(int, int, int)}，
 * 只把 {@code x}/{@code z} 当地面格子、{@code surfaceY} 当地表高度。</p>
 *
 * @param hasPoint         有没有打到/选到点；{@code false} 时其余字段无意义
 * @param x                点的 x
 * @param y                点的 y（平面格里是地表高度）
 * @param z                点的 z
 * @param blockCoordinates {@code true} = xyz 都是方块坐标；{@code false} = 只有 x/z 是格子号
 */
public record PhotoAim(boolean hasPoint, int x, int y, int z, boolean blockCoordinates) {

    /** 什么都没打到。 */
    public static PhotoAim none() {
        return new PhotoAim(false, 0, 0, 0, true);
    }

    /** 原版方块坐标：xyz 都是方块号。 */
    public static PhotoAim block(int x, int y, int z) {
        return new PhotoAim(true, x, y, z, true);
    }

    /**
     * 平面格：{@code (x, z)} 是格子号，{@code surfaceY} 是那个格子的地表高度。
     *
     * <p>给没有「一堆方块」的世界用（沙盘俯视图那种），{@code y} 只是附加信息。</p>
     */
    public static PhotoAim flat(int x, int surfaceY, int z) {
        return new PhotoAim(true, x, surfaceY, z, false);
    }

    /** 给模型和日志看的一句话；没有点时是「没打到地面」。 */
    public String text() {
        if (!hasPoint) {
            return "没打到地面";
        }
        if (blockCoordinates) {
            return "方块坐标 (" + x + ", " + y + ", " + z + ")";
        }
        return "沙盘平面格 (" + x + ", " + z + ")，地表 y=" + y;
    }
}