#!/usr/bin/env bash
# 场景：对话面板结构（scene = yumoai/chat-panel）
#
# 序列：进一个世界 → 按 V 开对话面板 → /yumoai uirects 把视口与矩形写进客户端日志 → 拍一张干净帧。
# 本脚本只负责「把状态做出来、把证据留下来」，判红全在 chat-panel-gate.sh 里读日志断言。
#
# 故意的两件事：
#   1) 不起真 LLM 引擎。云端没有引擎二进制也没有模型；本场景要验证的正是「没连引擎时面板也能开」。
#      进世界不会自动拉引擎（YumoAiClientSetup 只在 tick/登入登出挂钩子，没有进世界起引擎的逻辑），
#      所以这里什么都不用关。
#   2) 不用 /yumoai plandemo 当开面板的正路。它会先往面板里塞一份 demo 计划，画面里有计划卡，
#      拍出来的不是干净面板。只有当 V 键开不出来时才拿它当诊断：区分「按键这条路断了」还是
#      「面板本身打不开」——后者才是产品缺陷。
#
# 环境变量（云端由 reusable workflow 注入，本地跑自己给）：
#   VB_LIB_DIR      mc-ai-scaffold 的 .github/visual 目录（lib.sh / png_stats.py 所在）
#   VB_OUT_DIR      产物目录，默认 $GITHUB_WORKSPACE/ci-visual-out/$VB_SCENE
#   VB_RUN_LOG      客户端 stdout 落盘位置
#   VB_WORLD_SEED   世界种子，默认 20261208（固定种子，基线可比）
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

SEED="${VB_WORLD_SEED:-20261208}"
WORLD="${VB_WORLD_NAME:-visual-chat-panel}"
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

panel_open() {
    case "$1" in
        *ChatScreen*) return 0 ;;
        *) return 1 ;;
    esac
}

# 最后一次 uirects dump 里某个选择器的完整 rect 行（读不到输出空）。
last_rect_line() {
    grep -a "uirects rect doc=yumoai/ai/chat-screen.html sel=$1 " "$LOG" 2>/dev/null | tail -1
}

# 从 rect 行里取 w 和 h（空格分隔）。
rect_wh() {
    sed -n 's/.* w=\([0-9-]*\) h=\([0-9-]*\).*/\1 \2/p'
}

# 等 AUI 自己报「样式/字体/布局都结算完」——这是 ApricityUI 的确定性就绪信号，不是猜时间。
# 它晚于最后一次 layout commit 且带 quietMs=150；在这之前读矩形会读到「首帧未上样式」的中间态。
# 注意 status 有 ready 与 ready-no-paint 两种，前缀都算就绪。
wait_aui_ready() {
    local limit="${1:-10}" i
    for ((i = 1; i <= limit * 5; i++)); do
        if [ -f "$LOG" ] && grep -aqE '\[AUI Open\].*path=yumoai/ai/chat-screen\.html .*stage=SUMMARY status=ready' "$LOG"; then
            return 0
        fi
        sleep 0.2
    done
    return 1
}

# 客户端日志里已发生的 uirects dump 次数（每次 dump 打一行 window 头）。
count_dumps() {
    local n
    n=$(grep -ac 'uirects window=' "$LOG" 2>/dev/null)
    printf '%s' "${n:-0}"
}

# 再补一次「读数稳定」确认：连发两次 /yumoai uirects，连续两轮读数完全相同，
# 且 .ya-panel 的 w/h > 0、#ya-input 的 w > 0，才认为布局就绪。
# 最多轮询 VB_LAYOUT_TIMEOUT 秒（默认 10）。超时不算绿：layout_ready=0 并把最后一组读数写进 scene.txt。
wait_layout_ready() {
    local deadline prev="" cur pw ph iw ih dumps n=0 ok=0 i
    dumps=$(count_dumps)
    deadline=$(( $(date +%s) + VB_LAYOUT_TIMEOUT ))
    while [ "$(date +%s)" -lt "$deadline" ]; do
        vb_cmd '/yumoai uirects' >/dev/null || true
        n=$((n + 1))
        for ((i = 0; i < 25; i++)); do
            if [ "$(count_dumps)" -gt "$dumps" ]; then
                dumps=$((dumps + 1)); break
            fi
            sleep 0.2
        done
        pw=$(last_rect_line '.ya-panel' | rect_wh)
        iw=$(last_rect_line '#ya-input' | rect_wh)
        ph=${pw#* }; pw=${pw%% *}
        ih=${iw#* }; iw=${iw%% *}
        cur="panel=${pw}x${ph} input_w=${iw}"
        if [ -n "$prev" ] && [ "$cur" = "$prev" ] \
            && [ "${pw:-0}" -gt 0 ] && [ "${ph:-0}" -gt 0 ] && [ "${iw:-0}" -gt 0 ]; then
            ok=1
            break
        fi
        prev="$cur"
        sleep 0.2
    done
    LAYOUT_POLLS=$n
    LAYOUT_OK=$ok
    LAYOUT_LAST_PANEL=$(last_rect_line '.ya-panel')
    LAYOUT_LAST_INPUT=$(last_rect_line '#ya-input')
    LAYOUT_LAST_PLAN=$(last_rect_line '#ya-plan')
    return 0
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

# 等加载界面彻底退场（screen/state 的 name 为 null）。
# ReceivingLevelScreen 还在时按 V 会被它吃掉（Item 149 的根因），固定 sleep 2 秒在慢机器上不够。
wait_no_screen() {
    local limit="${1:-30}" i st
    for ((i = 1; i <= limit * 2; i++)); do
        st=$(vb_get /api/screen/state)
        case "$st" in
            *'"name":null'*) printf '  第 %d 次轮询：屏幕已清空\n' "$i"; return 0 ;;
        esac
        sleep 0.5
    done
    return 1
}

echo "== 0. 接口自检 =="
vb_get /api/health
echo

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
# 世界进去后还有加载界面（ReceivingLevelScreen）与出生点定位，等它彻底退场再按 V：
# 有界面时按键被界面吃掉，V 压根到不了 KeyMapping。
if ! wait_no_screen 30; then
    say "【注意】30 秒内加载界面没退场，仍按 V；若失败会走 fail_panel 记录"
fi
sleep 0.5
echo "> /api/screen/state（按 V 前）=> $(vb_get /api/screen/state)"

echo "== 2. 按 V 开对话面板（KeyMapping open_chat → YumoAiUi.openChat）=="
resp=$(vb_post /api/input/key '{"key":"V"}')
echo "> /api/input/key V => $resp"
kv key_v "$resp"

panel_v=0
if wait_screen 'ChatScreen' 20; then
    panel_v=1
else
    echo "> /api/screen/state（V 没开出来）=> $(vb_get /api/screen/state)"
fi

if [ "$panel_v" -ne 1 ]; then
    say "【失败】V 键没把对话面板打开——先拍一张现场帧留证据"
    shot "chat-panel-v-failed"
    say "诊断：用 /yumoai plandemo 再试一次（它内部会 openChat），只为区分是哪条路坏了"
    resp=$(vb_cmd '/yumoai plandemo')
    echo "> /yumoai plandemo => $resp"
    diag=0
    if wait_screen 'ChatScreen' 20; then diag=1; fi
    say "诊断结论：命令开面板=$diag（1=面板本身能开，坏的是 V 键注入这条路；0=面板本身打不开）"
    kv panel_v 0
    kv panel_via_command "$diag"
    kv scene fail_panel
    say "【失败】不拍「干净面板帧」，也不在这里凑绿——这是产品缺陷，写进报告。"
    exit 1
fi

kv panel_v 1

echo "== 2b. 塞一段示例对话（玩家/AI 气泡 + 两条工具记录）=="
# 面板空着拍不出「AI 有没有气泡」「工具调用长什么样」，真发消息又得拖引擎和模型上云。
# /yumoai chatdemo 只是往历史和工具记录里塞固定内容再重画，本场景的结构判据才有东西可量。
resp=$(vb_cmd '/yumoai chatdemo')
echo "> /yumoai chatdemo => $resp"
kv chatdemo "$resp"
sleep 0.5

echo "== 3. 探针：把三个页面的视口与元素矩形写进客户端日志 =="
# 探针读到的是「当下这一帧」的布局。AUI 打开面板要经历 首帧(无样式) → 样式结算 → 字体结算 →
# 重排 三次 layout commit，早读会把 427x97 这种中间态写进日志，判据于是假红（Item 151）。
# 所以先等 AUI 自己报 READY（确定性信号），再连读到读数稳定，最后才拍图；不靠加长 sleep 碰运气。
resp=$(vb_cmd '/yumoai uirects')
echo "> /yumoai uirects => $resp"
probe_seen=0
for i in $(seq 1 50); do
    if [ -f "$LOG" ] && grep -aqF 'uirects rect doc=yumoai/ai/chat-screen.html sel=.ya-panel ' "$LOG"; then
        say "探针日志已落地（第 $i 次轮询）"
        probe_seen=1
        break
    fi
    sleep 0.2
done
kv probe_written "$probe_seen"
if [ "$probe_seen" -ne 1 ]; then
    say "【注意】没在 $LOG 里等到 uirects 的矩形行；照常拍图，门禁会读日志判红"
fi

echo "== 3b. 等布局就绪（AUI READY + 读数稳定）=="
aui_ready=0
if wait_aui_ready 10; then aui_ready=1; fi
kv aui_ready "$aui_ready"
if [ "$aui_ready" -ne 1 ]; then
    say "【注意】10 秒内没等到 AUI 的 stage=SUMMARY status=ready；仍按读数稳定判，超时就记 layout_ready=0"
fi
VB_LAYOUT_TIMEOUT="${VB_LAYOUT_TIMEOUT:-10}"
wait_layout_ready
kv layout_ready "$LAYOUT_OK"
kv layout_polls "$LAYOUT_POLLS"
kv layout_last_panel "$LAYOUT_LAST_PANEL"
kv layout_last_input "$LAYOUT_LAST_INPUT"
kv layout_last_plan "$LAYOUT_LAST_PLAN"
if [ "$LAYOUT_OK" -ne 1 ]; then
    say "【注意】${VB_LAYOUT_TIMEOUT} 秒内布局读数没稳定/没到位，layout_ready=0；最后一组读数已写进 scene.txt，门禁照常判红（不凑绿）"
fi

echo "== 4. 拍干净帧 =="
# 面板一开，原版 HUD 与 yumoai 的 HUD 平面文档都不画了（screen != null），帧里只有世界 + 面板。
# 就绪判定在上面（3b），这里只留半秒让这一帧真正提交给 GPU，别拍到布局算完但还没上屏的那帧。
sleep 0.5
shot "chat-panel"

hdr=$(grep -a 'uirects window=' "$LOG" 2>/dev/null | tail -1)
kv probe_header "$hdr"
kv shot "${SHOT_DIR%/}/chat-panel.png"
kv scene ok
say "完成。scene.txt："
sed 's/^/  /' "$SCENE_TXT"
