#!/usr/bin/env bash
# 覆盖层接线场景的「窗口尺寸 × 界面档位」唯一出处。
#
# prep.sh（改 run/ 配置）与四个场景脚本（摆镜头）都从这里取参数：
# 两边各写一份的话，prep 铺了 1536×864 而场景按 854×480 的期望去断言，就会跑出「门禁红但代码没错」的假红。
#
# 用法：overlay_spec <scene> → 打印「<宽> <高> <档位>」；不是覆盖层场景返回 1。
# 这个文件只提供函数，别在顶层写会执行的语句。

overlay_spec() {
    case "${1:-}" in
        # 大屏 1 档 / 3 档：验证「@1、@2 与现在一致」与「@3 收成 compact」
        yumoai/overlay-1536x864-1) printf '1536 864 1\n' ;;
        yumoai/overlay-1536x864-3) printf '1536 864 3\n' ;;
        # 主流动画尺寸 2 档：历史上被抄得最多的「854×480@2 弹窗占 83%×81%」那一档
        yumoai/overlay-854x480-2) printf '854 480 2\n' ;;
        # 中间档：预算落到 compact，且视口不算矮，验证非矮视口路径
        yumoai/overlay-1024x768-2) printf '1024 768 2\n' ;;
        *) return 1 ;;
    esac
}
