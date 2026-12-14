package com.yumo233.yumoai.tool;

/**
 * 工具执行完之后的回话句柄。
 *
 * @deprecated 已迁到 {@link com.yumo233.yumoai.api.ApiToolReply}，新代码请用后者；
 *             本接口只是它的子接口，为兼容老 addon 原样保留。
 */
@Deprecated
public interface ToolReply extends com.yumo233.yumoai.api.ApiToolReply {
}
