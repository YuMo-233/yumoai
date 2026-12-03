package com.yumo233.yumoai;

/**
 * 一次对话请求的句柄。
 *
 * <p>调用方随时可以取消，已经发出去的请求会立刻作废，回复不会再进历史。</p>
 */
public interface ChatHandle {

    /**
     * 取消这次对话。
     *
     * <p>幂等：重复调用、或请求早已结束再调用，都没有任何效果，
     * 不会抛异常。</p>
     */
    void cancel();

    /**
     * 这次对话是否已经被取消。
     */
    boolean isCancelled();

    /**
     * 这次对话是否已经走完（成功或失败都算）。
     */
    boolean isDone();
}
