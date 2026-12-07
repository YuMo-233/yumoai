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
        kv scene=abort_create_world
        exit 1
        ;;
esac
kv world "$WORLD"
kv seed "$SEED"
# 世界进去后还有几帧地形构建与出生点定位，等它稳下来再按 V：
# 此刻 screen 必须是 null，V 才会走 KeyMapping 那条路（有界面时按键被界面吃掉）。
sleep 2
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
    kv scene=fail_panel
    say "【失败】不拍「干净面板帧」，也不在这里凑绿——这是产品缺陷，写进报告。"
    exit 1
fi

kv panel_v 1

echo "== 3. 探针：把三个页面的视口与元素矩形写进客户端日志 =="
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

echo "== 4. 拍干净帧 =="
# 面板一开，原版 HUD 与 yumoai 的 HUD 平面文档都不画了（screen != null），帧里只有世界 + 面板。
# 留 1 秒让 AUI 完成一次布局/字体上传，别拍到第一帧的空白画布。
sleep 1
shot "chat-panel"

hdr=$(grep -a 'uirects window=' "$LOG" 2>/dev/null | tail -1)
kv probe_header "$hdr"
kv shot "${SHOT_DIR%/}/chat-panel.png"
kv scene=ok
say "完成。scene.txt："
sed 's/^/  /' "$SCENE_TXT"
