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
# 也没有 resize 的 HTTP 路由）。窗口像素只能走 NeoForge 的 fml.toml：
# 客户端启动早期（早期进度窗）开这个窗，之后 Minecraft 复用它当主窗。
#   earlyWindowWidth/Height = 窗口像素；earlyWindowControl = true 让 NeoForge 接管窗口，
#     否则 MC 按原版 854×480 重开，铺的尺寸等于没铺（这条是踩过的坑）。
# 界面缩放走 run/options.txt 的 guiScale：GUI 视口 = 窗口像素 ÷ 档位，预算按视口算。
# 窗口尺寸与档位的单一出处是 overlay-wire-spec.sh，四个薄壳场景脚本与本文件读同一份，
# 免得铺了 A 组、场景按 B 组的期望去断言。非覆盖层场景（chat-panel 等）这里完全不碰。
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_RUN_DIR:=$PWD/run}"
if [ -f "$HERE/overlay-wire-spec.sh" ]; then
    # shellcheck source=/dev/null
    . "$HERE/overlay-wire-spec.sh"
    if scene_spec="$(overlay_spec "${VB_SCENE:-}")"; then
        read -r OV_W OV_H OV_SCALE <<<"$scene_spec"
        mkdir -p "$VB_RUN_DIR/config"
        cat >"$VB_RUN_DIR/config/fml.toml" <<EOF
# 由 ci/visual/scenario/yumoai/prep.sh 写：覆盖层接线场景（$VB_SCENE）的窗口尺寸。
# 客户端起来后没有接口能改窗口，只能靠这份配置 + run/options.txt 的 guiScale。
earlyWindowWidth = $OV_W
earlyWindowHeight = $OV_H
earlyWindowMinWidth = 320
earlyWindowMinHeight = 240
earlyWindowProvider = "fml:empty"
earlyWindowControl = true
EOF
        printf 'guiScale:%s\n' "$OV_SCALE" >"$VB_RUN_DIR/options.txt"
        echo "[prep] 覆盖层场景 $VB_SCENE：窗口 ${OV_W}x${OV_H} 档位 ${OV_SCALE}"
        echo "[prep]   fml.toml earlyWindowWidth/Height + earlyWindowControl=true 已写 $VB_RUN_DIR/config/fml.toml"
        echo "[prep]   options.txt guiScale=$OV_SCALE 已写 $VB_RUN_DIR/options.txt"
    fi
fi

# ApricityUI 经 gradle 依赖进入 runClient 的运行时 classpath（见 CLAUDE.md「验证与调试入口」），
# 这里不手工构造任何发布件。