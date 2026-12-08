#!/usr/bin/env bash
# 场景：覆盖层尺寸预算接线 —— 中间尺寸 2 档（GUI 视口 512×384）
#
# 只做一件事：把「宽 高 档位」透传给共用镜头脚本。窗口与档位由 prep.sh 按同一份
# overlay-wire-spec.sh 在客户端启动前写进 run/，改尺寸只加一个新场景名即可。
set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec bash "$HERE/overlay-wire.sh" 1024 768 2
