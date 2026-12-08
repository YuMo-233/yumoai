#!/usr/bin/env bash
# 覆盖层接线场景的共用镜头脚本（scene = yumoai/overlay-<宽>x<高>-<档位>）
#
# 一次跑出一组「窗口尺寸 × 界面档位」的三份证据，全在同一台客户端里完成：
#   1) 进世界后不按任何键 —— HUD 常驻条在屏上（screen=null 才画），拍 hud.png
#   2) 按 V 开对话面板 —— 拍 chat.png
#   3) /yumoai config 开设置页 —— 拍 config.png
# 每换一次画面前后各打一次 /yumoai uirects，把「形态 / 下发值 / 矩形」写进客户端日志；
# 判红全在 overlay-wire-gate.sh 里读日志断言，本脚本只负责「把状态做出来、把证据留下来」。
#
# 窗口尺寸与档位来自 run/options.txt（guiScale）与 run/config/fml.toml
# （earlyWindowWidth/Height），由 prep.sh 在客户端启动**之前**写好——客户端起来之后
# 没有任何接口能改窗口尺寸（脚手架只有 screen/shot、input/key、clientcommand）。
#
# 参数：$1 宽 $2 高 $3 档位（四个薄壳场景脚本从 overlay-wire-spec.sh 取来后透传）
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=/dev/null
. "$HERE/overlay-wire-spec.sh"

WANT_W="${1:-}"
WANT_H="${2:-}"
WANT_SCALE="${3:-}"
if [ -z "$WANT_W" ] || [ -z "$WANT_H" ] || [ -z "$WANT_SCALE" ]; then
    echo "【失败】用法：overlay-wire.sh <宽> <高> <界面档位>" >&2
    exit 2
fi

: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

SEED="${VB_WORLD_SEED:-20261208}"
WORLD="${VB_WORLD_NAME:-visual-overlay-${WANT_W}x${WANT_H}-${WANT_SCALE}}"
SHOT_DIR="${VB_SHOT_DIR:-${VB_OUT_DIR}/shots}"
STATS_PY="${VB_LIB_DIR}/png_stats.py"
RESAMPLE="${VB_OUT_DIR}/resample.tsv"
SCENE_TXT="${VB_OUT_DIR}/scene.txt"
LOG="${VB_RUN_LOG:-${VB_OUT_DIR}/client.log}"

mkdir -p "$SHOT_DIR" "$VB_OUT_DIR"
: >"$RESAMPLE"
: >"$SCENE_TXT"

say() { printf '[scene] %s\n' "$*"; }
kv() { printf '%s=%s\n' "$1" "$2" >>"$SCENE_TXT"; }

# 画面非黑像素比例。量不到就返回空串（统计脚本失效时不该把场景判死）。
frame_nonblack() {
    local png="$1" py path ratio
    for py in python3 python; do
        command -v "$py" >/dev/null 2>&1 || continue
        path="$png"
        if command -v cygpath >/dev/null 2>&1; then path="$(cygpath -w "$png")"; fi
        ratio=$("$py" "$STATS_PY" "$path" 2>/dev/null \
            | sed -n 's/.*nonblack=\([0-9.]*\).*/\1/p' | head -1)
        if [ -n "$ratio" ]; then printf '%s' "$ratio"; return 0; fi
    done
    return 1
}

# 拍一张非黑≥0.99 的帧：偏黑就等 3 秒重拍，最多 3 次；记到 resample.tsv 供报告引用。
shot() {
    local name="$1" file="${SHOT_DIR%/}/$1.png" i ratio
    for i in 1 2 3; do
        rm -f "$file"
        vb_shot "$file"
        if [ ! -s "$file" ]; then
            say "第 $i 次拍图 $name.png：接口没回 PNG，3 秒后重试"
            sleep 3
            continue
        fi
        ratio=$(frame_nonblack "$file" || true)
        printf '%s\t%s\t%s\n' "$(basename "$file")" "$i" "${ratio:-na}" >>"$RESAMPLE"
        if [ -z "$ratio" ]; then
            say "第 $i 次拍图 $name.png：没量到 nonblack_ratio（统计脚本没跑起来），按可用处理"
            return 0
        fi
        say "第 $i 次拍图 $name.png：nonblack_ratio=$ratio"
        if awk -v r="$ratio" 'BEGIN{exit !(r+0 >= 0.99)}'; then
            return 0
        fi
        say "画面偏黑，3 秒后重拍"
        sleep 3
    done
    say "【注意】$name.png 三次都不是非黑≥0.99；图已存盘，门禁里只作软判据记一笔"
    return 0
}

# 等「当前没有任何界面」（screen=null）。JSON 的冒号后面可能带空格，用正则别用固定串。
wait_no_screen() {
    local tries="$1" i st
    for ((i = 1; i <= tries; i++)); do
        st=$(vb_get /api/screen/state)
        if printf '%s' "$st" | grep -qE '"screen":[[:space:]]*null'; then
            printf '  第 %d 次轮询命中没有界面\n' "$i"
            return 0
        fi
        sleep 0.5
    done
    return 1
}

# 等某个界面出现（最多 $2 × 0.5 秒）。非 0 返回表示没等到。
wait_screen() {
    local pattern="$1" tries="$2" i st
    for ((i = 1; i <= tries; i++)); do
        st=$(vb_get /api/screen/state)
        case "$st" in
            *"$pattern"*) printf '  第 %d 次轮询命中：%s\n' "$i" "$st"; return 0 ;;
        esac
        sleep 0.5
    done
    return 1
}

# 等某条探针行落地。$1 = 用 grep -F 匹配的固定串，$2 = 轮询次数（每次 0.2 秒）。
# 用「第几次 uirects」带来的新增行做判据：block1 只有 window=，block2 才出现 chat-screen 的 viewport=，
# block3 才出现 config.html 的 viewport= —— 三条都是单调只增的，不怕和上一 block 混。
wait_probe() {
    local needle="$1" tries="$2" i
    for ((i = 1; i <= tries; i++)); do
        if [ -f "$LOG" ] && grep -aqF "$needle" "$LOG"; then
            printf '  探针行已落地（第 %d 次轮询）：%s\n' "$i" "$needle"
            return 0
        fi
        sleep 0.2
    done
    return 1
}

# 等某个 AUI 文档走完 READY_PAINT（CSS/字体落定、布局已提交）再量矩形。
# 坑：面板一 open 就发 /yumoai uirects，AUI 可能才到 FIRST_PAINT —— 那时样式还没套上，
# 量到的是「未套样式的布局」（面板占满整屏、输入框宽 0），门禁会假红。$1 = 文档路径，$2 = 轮询次数。
wait_paint() {
    local path="$1" tries="$2" i
    for ((i = 1; i <= tries; i++)); do
        if [ -f "$LOG" ] && grep -aq "path=${path} .*stage=READY_PAINT" "$LOG"; then
            printf '  文档已落定（第 %d 次轮询）：%s READY_PAINT
' "$i" "$path"
            return 0
        fi
        sleep 0.2
    done
    return 1
}

# 打一次探针并把「等它落地」包在一起：$1 标签 $2 期望出现的固定串
probe() {
    local tag="$1" needle="$2" resp seen
    echo "== 探针（$tag）=="
    resp=$(vb_cmd '/yumoai uirects')
    echo "> /yumoai uirects => $resp"
    seen=0
    if wait_probe "$needle" 50; then seen=1; fi
    kv "probe_${tag}" "$seen"
    if [ "$seen" -ne 1 ]; then
        say "【注意】$tag 的探针行没等到（$needle）；照常拍图，门禁会读日志判红"
    fi
}

echo "== 0. 接口自检 =="
vb_get /api/health
echo
kv want_window "${WANT_W}x${WANT_H}"
kv want_gui_scale "$WANT_SCALE"

echo "== 1. 进世界（单人存档，固定种子 $SEED）=="
VB_HTTP_TIMEOUT=300
resp=$(vb_post /api/game/create "{\"name\":\"$WORLD\",\"seed\":\"$SEED\",\"gamemode\":\"creative\",\"worldType\":\"normal\"}")
echo "> /api/game/create => $resp"
kv create_world "$resp"
case "$resp" in
    *'"ok":true'*) ;;
    *)
        say "【失败】建世界没成功，后面没法拍面板"
        kv scene abort_create_world
        exit 1
        ;;
esac
kv world "$WORLD"
kv seed "$SEED"

# 世界进去后还有几帧地形构建与出生点定位。HUD 平面文档只在 screen=null 时画，
# 这里先等「确实没有界面了」再拍——否则拍到的是地形加载遮罩。
echo "== 2. 等没有界面（HUD 才会画）+ 拍 HUD 常驻条 =="
no_screen=0
if wait_no_screen 40; then no_screen=1; fi
kv no_screen "$no_screen"
if [ "$no_screen" -ne 1 ]; then
    say "【注意】40×0.5 秒后界面还不为空：$(vb_get /api/screen/state)"
fi
# HUD 文档可能还没建（要等 tick 里 ensureHud），探针的 doc 行等不到就是没建。
# 同样的道理，文档建好与样式落定是两拍；等到 READY_PAINT 才量，免得量到没套样式的布局。
if ! wait_paint 'yumoai/ai/chat-hud.html' 50; then
    say "【注意】chat-hud 文档 10 秒内没到 READY_PAINT（可能 HUD 没开）；照常探针"
fi
probe hud 'uirects window='
sleep 1
shot "hud"

echo "== 3. 按 V 开对话面板（KeyMapping → YumoAiUi.openChat）=="
resp=$(vb_post /api/input/key '{"key":"V"}')
echo "> /api/input/key V => $resp"
kv key_v "$resp"
panel_v=0
if wait_screen 'ChatScreen' 20; then panel_v=1; fi
if [ "$panel_v" -ne 1 ]; then
    say "【失败】V 键没把对话面板打开；用 /yumoai plandemo 再试一次，只为区分是哪条路坏了"
    shot "chat-failed"
    resp=$(vb_cmd '/yumoai plandemo')
    echo "> /yumoai plandemo => $resp"
    diag=0
    if wait_screen 'ChatScreen' 20; then diag=1; fi
    kv panel_v 0
    kv panel_via_command "$diag"
    kv scene fail_panel
    say "【失败】面板打不开，这是产品缺陷，不在这里凑绿"
    exit 1
fi
kv panel_v 1
# AUI 文档 open 与「样式落定」是两拍：等到 READY_PAINT 再探，否则量到未套样式的布局。
if ! wait_paint 'yumoai/ai/chat-screen.html' 50; then
    say "【注意】chat-screen 文档 10 秒内没到 READY_PAINT；照常探针，门禁会判红"
fi
probe chat 'uirects doc=yumoai/ai/chat-screen.html viewport='
# 面板一开，原版 HUD 与 yumoai 的 HUD 平面文档都不画了，帧里只有世界 + 面板。
sleep 1
shot "chat"

echo "== 4. /yumoai config 开设置页 =="
resp=$(vb_cmd '/yumoai config')
echo "> /yumoai config => $resp"
kv config_cmd "$resp"
cfg_ok=0
if wait_screen 'ConfigScreen' 20; then cfg_ok=1; fi
kv config_open "$cfg_ok"
if [ "$cfg_ok" -ne 1 ]; then
    say "【失败】设置页没开出来：$(vb_get /api/screen/state)"
    shot "config-failed"
    kv scene fail_config
    exit 1
fi
if ! wait_paint 'yumoai/ai/config.html' 50; then
    say "【注意】config 文档 10 秒内没到 READY_PAINT；照常探针，门禁会判红"
fi
probe config 'uirects doc=yumoai/ai/config.html viewport='
sleep 1
shot "config"

hdr=$(grep -a 'uirects window=' "$LOG" 2>/dev/null | tail -1)
kv probe_header "$hdr"
kv shot_hud "${SHOT_DIR%/}/hud.png"
kv shot_chat "${SHOT_DIR%/}/chat.png"
kv shot_config "${SHOT_DIR%/}/config.png"
kv scene ok
say "完成。scene.txt："
sed 's/^/  /' "$SCENE_TXT"
