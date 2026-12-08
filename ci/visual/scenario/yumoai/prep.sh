#!/usr/bin/env bash
# 场景级准备：把仓库改到「云端能构建」的状态。通用层已经做过的事这里再做一次也无副作用
# （reusable workflow 会对两个 checkout 各跑一遍同样的 sed），留着这份是为了在仓库内
# 一眼能看出「本仓库为什么需要这一步」。
set -euo pipefail

# 仓库的 gradle.properties 里写死了本机路径 org.gradle.java.home=C:/Program Files/Java/jdk-21.0.11
# （本地构建专用，禁止改），那路径在 runner 上不存在，Gradle 会直接报
# "Java home supplied is invalid" 退出。CI 上删掉这一行，用 setup-java 给的 JDK 21 即可。
sed -i '/^org\.gradle\.java\.home=/d' gradle.properties
echo "[prep] gradle.properties 里剩余的 java.home 行：$(grep -c '^org\.gradle\.java\.home=' gradle.properties || true)"
echo "[prep] 用 setup-java 的 JDK：$(java -version 2>&1 | head -1)"

# ---- 覆盖层接线场景的窗口尺寸与界面档位（G-WIRE-07 四组取证）------------------
# 客户端起来之后没有任何接口能改窗口尺寸（脚手架只有 screen/shot、input/key、clientcommand，
# 也没有 resize 的 HTTP 路由），尺寸只能在启动前定：
#   run/config/fml.toml 的 earlyWindowWidth/Height —— NeoForge 在早期进度窗阶段就把主窗
#     开成这么大。earlyWindowProvider 不写（用默认的早期显示实现）；写成 "fml:empty"
#     等于关掉早期窗口，MC 会退回自己按原版 854×480 开窗，日志里是：
#     `Failed to find ImmediateWindowProvider fml:empty, disabling`。
#   run/options.txt 的 guiScale —— GUI 视口 = 窗口像素 ÷ 档位，预算按视口算。
# 取值优先级：本次 workflow_dispatch 的 inputs（从 $GITHUB_EVENT_PATH 读）> 场景名映射 > 跳过。
# 窗口尺寸与档位的兜底映射单一出处是 overlay-wire-spec.sh；非覆盖层场景这里完全不碰。
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_RUN_DIR:=$PWD/run}"

dispatch_input() {
    # $1 = inputs 里的键名；没有 jq / 没有事件文件 / 键为空都返回空串。
    local key="$1" val=""
    command -v jq >/dev/null 2>&1 || return 0
    { [ -n "${GITHUB_EVENT_PATH:-}" ] && [ -f "${GITHUB_EVENT_PATH:-}" ]; } || return 0
    val="$(jq -r --arg k "$key" '.inputs[$k] // empty' "$GITHUB_EVENT_PATH" 2>/dev/null || true)"
    printf '%s' "$val"
}

OV_W="$(dispatch_input window_width)"
OV_H="$(dispatch_input window_height)"
OV_SCALE="$(dispatch_input gui_scale)"
if [ -z "$OV_W" ] || [ -z "$OV_H" ] || [ -z "$OV_SCALE" ]; then
    if [ -f "$HERE/overlay-wire-spec.sh" ]; then
        # shellcheck source=/dev/null
        . "$HERE/overlay-wire-spec.sh"
        if scene_spec="$(overlay_spec "${VB_SCENE:-}")"; then
            read -r s_w s_h s_scale <<<"$scene_spec"
            OV_W="${OV_W:-$s_w}"
            OV_H="${OV_H:-$s_h}"
            OV_SCALE="${OV_SCALE:-$s_scale}"
        fi
    fi
fi

if [ -n "$OV_W" ] && [ -n "$OV_H" ] && [ -n "$OV_SCALE" ]; then
    mkdir -p "$VB_RUN_DIR/config"
    cat >"$VB_RUN_DIR/config/fml.toml" <<EOF
# 由 ci/visual/scenario/yumoai/prep.sh 写：覆盖层接线场景（${VB_SCENE:-未知}）的窗口尺寸。
# 客户端起来后没有接口能改窗口，只能靠这份配置 + run/options.txt 的 guiScale。
earlyWindowWidth = $OV_W
earlyWindowHeight = $OV_H
earlyWindowMinWidth = 320
earlyWindowMinHeight = 240
earlyWindowControl = true
EOF
    # options.txt：保留其它键，只换 guiScale 这一行。
    opts="$VB_RUN_DIR/options.txt"
    if [ -f "$opts" ]; then
        grep -v '^guiScale:' "$opts" >"$opts.tmp" || true
        printf 'guiScale:%s\n' "$OV_SCALE" >>"$opts.tmp"
        mv "$opts.tmp" "$opts"
    else
        printf 'guiScale:%s\n' "$OV_SCALE" >"$opts"
    fi
    echo "[prep] 覆盖层场景 ${VB_SCENE:-（未指定）}：窗口 ${OV_W}x${OV_H} 档位 ${OV_SCALE}"
    echo "[prep]   fml.toml（$VB_RUN_DIR/config/fml.toml）："
    sed 's/^/    /' "$VB_RUN_DIR/config/fml.toml"
    echo "[prep]   options.txt guiScale 行：$(grep '^guiScale:' "$opts" || true)"
fi

# ApricityUI 经 gradle 依赖进入 runClient 的运行时 classpath（见 CLAUDE.md「验证与调试入口」），
# 这里不手工构造任何发布件。
