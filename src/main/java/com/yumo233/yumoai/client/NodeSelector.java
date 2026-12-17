package com.yumo233.yumoai.client;

/**
 * 兼容壳：选点逻辑已下沉到 {@link com.yumo233.yumoai.model.NodeSelector}。
 *
 * <p>存在的唯一原因是门面 {@code YumoAi} 里有一处按全限定名引用了本类
 * （{@code YumoAi.pickXxx()} 那一行的 {@code get().current().hudText()}），而
 * {@code YumoAi} 属于对外契约、这一轮不许改，所以留一个返回 core 单例的
 * {@code get()} 让它继续能编译。</p>
 *
 * <p>新代码一律用 {@code com.yumo233.yumoai.model.NodeSelector}；
 * 门面哪天允许改动时，这个类可以整份删掉。</p>
 *
 * @deprecated 用 {@link com.yumo233.yumoai.model.NodeSelector}
 */
@Deprecated
public final class NodeSelector {

    private NodeSelector() {
    }

    public static com.yumo233.yumoai.model.NodeSelector get() {
        return com.yumo233.yumoai.model.NodeSelector.get();
    }
}
