#!/usr/bin/env bash
# 场景：拍照模式（scene = yumoai/photo-mode）
#
# 序列：进世界 → 按 V 开面板 → 点「拍照」→ 等面板真的关了 + 取景框画出来 →
#       左键拍 → 等面板回来 + 日志报「照片已发送」→ 把实拍照片落盘的位置和尺寸记下来。
#
# 和 chat-panel.sh 一样，本脚本只负责「把状态做出来、把证据留下来」，判红全在
# photo-mode-gate.sh 里读日志 / 探针断言。**本脚本不读像素**；照片本体的像素在门禁那边数
# （断言 7），这里只干一件事：把照片复制成 `photo-mode-taken.png`，让门禁不用翻游戏存档目录。
#
# 三处刻意的安排：
#   1) 不起真 LLM 引擎。云端没有引擎二进制也没有模型；这场景验的是「拍照这条链路」而不是模型回答。
#      引擎没连时 VisionCapability 判定为 NO/UNKNOWN，走的是降级那条路：照片照样落盘、
#      面板照样亮气泡，日志里的「照片已发送」是拍照流程自己打的。
#   2) 左键拍走 `/api/input/tap` 而不是真实鼠标。拍照模式下界面已关，脚手架那条路会直接调
#      原版 worldClick（无界面点击 = 破坏方块），压根不发 InputEvent.MouseButton.Pre ——
#      所以 yumoai 在 ScaffoldInputBridge 的钩子里接住了合成键。这个场景同时也是它的验收。
#   3) 探针只读「面板开着时」的那一帧布局。拍照模式没有界面，uirects 读不到 #ya-photo，
#      所以按钮的矩形在点它之前就先读好。
#
# 环境变量（云端由 reusable workflow 注入，本地跑自己给）：
#   VB_LIB_DIR      mc-ai-scaffold 的 .github/visual 目录（lib.sh / png_stats.py 所在）
#   VB_OUT_DIR      产物目录，默认 $GITHUB_WORKSPACE/ci-visual-out/$VB_SCENE
#   VB_RUN_LOG      客户端 stdout 落盘位置
#   VB_RUN_DIR      gradle 的 run 目录（照片落盘在这下面），默认 $PWD/run
#   VB_WORLD_SEED   世界种子，默认 20261208（固定种子，基线可比）
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

SEED="${VB_WORLD_SEED:-20261208}"
WORLD="${VB_WORLD_NAME:-visual-photo-mode}"
SHOT_DIR="${VB_SHOT_DIR:-${VB_OUT_DIR}/shots}"
STATS_PY="${VB_LIB_DIR}/png_stats.py"
RESAMPLE="${VB_OUT_DIR}/resample.tsv"
SCENE_TXT="${VB_OUT_DIR}/scene.txt"
LOG="${VB_RUN_LOG:-${VB_OUT_DIR}/client.log}"
RUN_DIR="${VB_RUN_DIR:-$PWD/run}"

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

# 等客户端日志里出现某句话。log4j 写的是 UTF-8，中文日志用 grep -F 直接找。
# wait_log <正则> <最多轮数>
wait_log() {
    local pattern="$1" tries="${2:-25}" i
    for ((i = 1; i <= tries; i++)); do
        if [ -f "$LOG" ] && grep -aqE "$pattern" "$LOG"; then
            printf '  第 %d 次轮询命中日志：%s\n' "$i" "$pattern"
            return 0
        fi
        sleep 0.2
    done
    return 1
}

# 日志里某句话出现几次（没有输出 0）。
log_count() {
    local n
    n=$(grep -acE "$1" "$LOG" 2>/dev/null)
    printf '%s' "${n:-0}"
}

# 等 AUI 自己报「样式/字体/布局都结算完」——这是 ApricityUI 的确定性就绪信号，不是猜时间。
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

# 从 uirects 的头部行里读 GUI 视口（` gui=WxH`），缺了就回退 427x240。
gui_size() {
    local hdr gui
    hdr=$(grep -a 'uirects window=' "$LOG" 2>/dev/null | tail -1)
    gui=$(printf '%s' "$hdr" | grep -oE ' gui=[0-9]+x[0-9]+' | head -1 | sed 's/^ gui=//')
    printf '%s' "${gui:-427x240}"
}

# 读 PNG 头里的宽高（IHDR 在第 16/20 字节，大端 4 字节）。只读头，不读像素。
png_dims() {
    local f="$1" w h
    [ -f "$f" ] || return 1
    w=$(od -An -tu1 -j16 -N4 "$f" | awk '{printf "%d", $1*16777216+$2*65536+$3*256+$4}')
    h=$(od -An -tu1 -j20 -N4 "$f" | awk '{printf "%d", $1*16777216+$2*65536+$3*256+$4}')
    if [ -n "$w" ] && [ -n "$h" ] && [ "$w" -gt 0 ] && [ "$h" -gt 0 ]; then
        printf '%sx%s' "$w" "$h"
        return 0
    fi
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

# 等加载界面彻底退场（screen/state 的 name 为 null）。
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

# 找一张「场景开始之后」新落盘的截图（PhotoStore 的目录在 run 下）。
# 用文件时间戳卡边界，不用「取最新一张」—— 万一之前跑过别的场景，取最新会拿到旧的。
MARK="${VB_OUT_DIR}/.photo-mark"
: >"$MARK"
sleep 0.2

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
        say "【失败】建世界没成功，后面没法拍照片"
        kv scene abort_create_world
        exit 1
        ;;
esac
kv world "$WORLD"
kv seed "$SEED"
if ! wait_no_screen 30; then
    say "【注意】30 秒内加载界面没退场，仍按 V；若失败会走 fail_photo 记录"
fi
sleep 0.5

echo "== 2. 按 V 开对话面板 =="
resp=$(vb_post /api/input/key '{"key":"V"}')
echo "> /api/input/key V => $resp"
kv key_v "$resp"
panel_v=0
if wait_screen 'ChatScreen' 20; then panel_v=1; fi
kv panel_v "$panel_v"
if [ "$panel_v" -ne 1 ]; then
    say "【失败】V 键没把面板打开，没法点拍照按钮"
    shot "photo-mode-panel-failed"
    kv scene fail_panel
    exit 1
fi

echo "== 3. 探针 + 等布局就绪，读「拍照」按钮的矩形 =="
resp=$(vb_cmd '/yumoai uirects')
echo "> /yumoai uirects => $resp"
if wait_aui_ready 10; then
    say "AUI 已报 stage=SUMMARY status=ready"
    kv aui_ready 1
else
    say "【注意】10 秒内没等到 AUI 的 ready 信号；仍去读按钮矩形，读不到会判红"
    kv aui_ready 0
fi
# 两个时序坑叠在一起：
#  ① 上面那次 uirects 发在 AUI 就绪之前，dump 到的是**没算布局的占位矩形**
#    （#ya-photo x=0 w=32，正常是 x=213 w=38）；
#  ② 「读得到一行」不等于「可以点」。
# 所以：等 AUI ready 之后**重新 dump**，读到的还是 x=0 就再 dump 一次（最多 10 次）。
# 一直 x=0 就明确判失败，不去点没就位的位置 —— 点了也不会进拍照模式，只会让断言 3 更难过，
# 还看不出真正坏在哪。
photo_rect=""
for i in $(seq 1 10); do
    cur=$(last_rect_line '#ya-photo')
    if [ -n "$cur" ]; then
        rx=$(printf '%s' "$cur" | grep -oE 'x=[0-9-]+' | head -1 | cut -d= -f2)
        if [ -n "$rx" ] && [ "$rx" -gt 0 ]; then
            photo_rect="$cur"
            say "第 $i 次读矩形：#ya-photo 布局已结算"
            printf '    %s\n' "$photo_rect"
            break
        fi
        say "第 $i 次读到的还是占位矩形，重新 dump：$cur"
    fi
    vb_cmd '/yumoai uirects' >/dev/null 2>&1
    sleep 0.4
done
[ -z "$photo_rect" ] && photo_rect=$(last_rect_line '#ya-photo')
rx=$(printf '%s' "$photo_rect" | grep -oE 'x=[0-9-]+' | head -1 | cut -d= -f2)
ph_x=${rx:-0}
kv photo_rect "$photo_rect"
if [ -z "$photo_rect" ]; then
    say "【失败】探针里没有 #ya-photo 的矩形——按钮没加进页面，或探针没跑到那一行"
    kv scene fail_no_button
    exit 1
fi
if [ "$ph_x" -le 0 ]; then
    say "【失败】读到的还是没结算布局的占位矩形：$photo_rect"
    kv scene fail_collapsed_rect
    exit 1
fi
ph_wh=$(printf '%s' "$photo_rect" | rect_wh)
ph_x=$(printf '%s' "$photo_rect" | grep -oE 'x=[^ ]+' | head -1 | cut -d= -f2)
ph_y=$(printf '%s' "$photo_rect" | grep -oE 'y=[^ ]+' | head -1 | cut -d= -f2)
ph_w=${ph_wh%% *}; ph_h=${ph_wh##* }
if [ -z "${ph_x:-}" ] || [ -z "${ph_y:-}" ] || [ "${ph_w:-0}" -le 0 ] || [ "${ph_h:-0}" -le 0 ]; then
    say "【失败】按钮矩形读不全：$photo_rect"
    kv scene fail_bad_rect
    exit 1
fi
# 给点内边距：取矩形左上角偏内一点，避开边缘半透明区
ax=$(( ph_x + ph_w / 2 ))
ay=$(( ph_y + ph_h / 2 ))
GUI=$(gui_size)
GUI_W="${GUI%%x*}"; GUI_H="${GUI##*x}"
kv gui "$GUI"
say "按钮中心 GUI 坐标：(${ax}, ${ay})；GUI 视口 $GUI"

echo "== 4. 点「拍照」=="
resp=$(vb_post /api/input/tap "{\"x\":$ax,\"y\":$ay}")
echo "> /api/input/tap #ya-photo => $resp"
kv tap_photo "$resp"
kv screen_after_tap "$(vb_get /api/screen/state)"

# 面板要等一个 tick 才关；取景框要等下一帧才画。这里都按日志/探针等，不按固定 sleep 猜。
echo "== 4b. 等面板关闭 + 进入拍照模式 =="
panel_closed=0
for i in $(seq 1 40); do
    if ! panel_open "$(vb_get /api/screen/state)"; then
        printf '  第 %d 次轮询：界面已清空\n' "$i"
        panel_closed=1
        break
    fi
    sleep 0.2
done
kv panel_closed "$panel_closed"

enter_seen=0
if wait_log '\[yumoai-ai\] 进入拍照模式。' 25; then enter_seen=1; fi
kv enter_logged "$enter_seen"

# 取景框画在 HUD 最上层之后，并且只在界面为 null 时才画 —— 这行日志本身就是「面板已经关了」的证据。
frame_seen=0
if wait_log '\[yumoai-ai\] 取景框已画出：gui=[0-9]+x[0-9]+' 25; then frame_seen=1; fi
kv frame_logged "$frame_seen"

if [ "$frame_seen" -ne 1 ]; then
    say "【失败】没等到「取景框已画出」——要么模式没进来，要么渲染监听没挂上"
    shot "photo-mode-no-frame"
    kv scene fail_no_frame
    exit 1
fi

echo "== 5. 取景框在场时拍一张证据帧 =="
shot "photo-mode-viewfinder"

echo "== 6. 左键拍（点在 GUI 中心，现场有取景框，取景框自己不挡这一下）=="
cx=$(( GUI_W / 2 ))
cy=$(( GUI_H / 2 ))
resp=$(vb_post /api/input/tap "{\"x\":$cx,\"y\":$cy}")
echo "> /api/input/tap 中心 (${cx},${cy}) => $resp"
kv tap_shoot "$resp"

sent_seen=0
if wait_log '\[yumoai-ai\] 照片已发送：PNG [0-9]+' 40; then sent_seen=1; fi
kv sent_logged "$sent_seen"
shot_failed=$(log_count '\[yumoai-ai\] 拍照失败：')
kv shot_failed "$shot_failed"

echo "== 6b. 等面板回到前台 =="
panel_back=0
if wait_screen 'ChatScreen' 20; then panel_back=1; fi
kv screen_after_capture "$(vb_get /api/screen/state)"
kv panel_back "$panel_back"

echo "== 7. 拍一张回面板帧 =="
shot "photo-mode-after"

echo "== 8. 找实拍照片落盘的位置与尺寸 =="
PHOTO_FILE=""
PHOTO_DIR="${RUN_DIR%/}/apricity/yumoai/ai/photos"
PHOTO_FILE=$(find "$RUN_DIR" -path '*yumoai/ai/photos/*.png' -newer "$MARK" -print 2>/dev/null | sort | tail -1)
if [ -n "$PHOTO_FILE" ] && [ -f "$PHOTO_FILE" ]; then
    PHOTO_DIMS=$(png_dims "$PHOTO_FILE" || echo "")
    PHOTO_BYTES=$(wc -c <"$PHOTO_FILE" | tr -d ' ')
else
    PHOTO_FILE=""
    PHOTO_DIMS=""
    PHOTO_BYTES="0"
fi
kv photo_dir "$PHOTO_DIR"
kv photo_file "$PHOTO_FILE"
kv photo_dims "$PHOTO_DIMS"
kv photo_bytes "$PHOTO_BYTES"
say "实拍照片：${PHOTO_FILE:-（没找到）} ${PHOTO_DIMS:-尺寸未知} ${PHOTO_BYTES} 字节"

# 照片是这个功能的唯一产物，门禁要读它的像素（断言 7：取景框带有没有被拍进去）。
# 统一复制到截图目录里存一个固定名字，门禁和人都能直接用，不用翻游戏存档。
PHOTO_COPY="${SHOT_DIR%/}/photo-mode-taken.png"
PHOTO_COPY_DONE=0
if [ -n "$PHOTO_FILE" ] && [ -f "$PHOTO_FILE" ] && cp "$PHOTO_FILE" "$PHOTO_COPY" 2>/dev/null; then
    PHOTO_COPY_DONE=1
fi
kv photo_copy "$PHOTO_COPY"
kv photo_copy_done "$PHOTO_COPY_DONE"
say "照片副本：${PHOTO_COPY}（$PHOTO_COPY_DONE）"

echo "== 9. 场景自检 =="
scene=ok
[ "$panel_closed" -eq 1 ] || scene=fail_panel_not_closed
[ "$enter_seen" -eq 1 ] || scene=fail_no_enter
[ "$frame_seen" -eq 1 ] || scene=fail_no_frame
[ "$sent_seen" -eq 1 ] || scene=fail_no_sent
[ "${shot_failed:-0}" -eq 0 ] || scene=fail_shot_failed
[ -n "$PHOTO_FILE" ] || scene=fail_no_photo
kv scene "$scene"

say "完成。scene.txt："
sed 's/^/  /' "$SCENE_TXT"
if [ "$scene" != "ok" ]; then
    say "【失败】场景自检不是 ok，门禁照样会判红；不在这里凑绿。"
    exit 1
fi
