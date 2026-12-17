package com.yumo233.yumoai.net.protocol;

/**
 * 节点表的协议标识：命名空间 + 协议版本。
 *
 * <p>版本不一致时 NeoForge 直接把两侧连接拒掉，所以字段布局一改就要 +1。
 * 纯常量，不依赖任何内部包。
 */
public final class Protocol {

    private Protocol() {
    }

    public static final String NAMESPACE = "yumoai";

    /** 协议版本。1 → 2 是加入节点表。 */
    public static final int VERSION = 2;
}
