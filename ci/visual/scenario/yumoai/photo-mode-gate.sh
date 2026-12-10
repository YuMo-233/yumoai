#!/usr/bin/env bash
# 判据：拍照模式（gate_script = ci/visual/scenario/yumoai/photo-mode-gate.sh）
#
# 判据来源四类：
#   1) 客户端日志里的拍照流程日志（进入模式 / 取景框画出 / 照片已发送 / 拍照失败）；
#   2) `/yumoai uirects` 写进日志的「拍照」按钮矩形（按钮在不在、有没有尺寸、和发送按钮同排同高）；
#   3) 场景留下的现场读数（scene.txt 里点完按钮那一刻的界面名、截完后的界面名）与实拍 PNG 的
#      **文件头宽高**（只读 IHDR，不打开图看）；
#   4) **照片本体的像素**（断言 7）：照片是这功能的唯一产物，光看文件头不算数。数法与阈值在
#      photo_frame_bands.py 顶部写清（四角折线带 + 中心十字；证据帧当对照，证明判据抓得到框）。
#
# 退出码：0 = 全绿；1 = 至少一条硬判据挂（`conclusion=success` 不能当门禁绿，看这里的 verdict）。
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

RESULT="${VB_OUT_DIR}/gate-photo-mode.txt"
CHAT_DOC="doc=yumoai/ai/chat-screen.html"
LOG="${VB_RUN_LOG:-${VB_OUT_DIR}/client.log}"
if [ ! -f "$LOG" ] && [ -n "${VB_RUN_DIR:-}" ] && [ -f "${VB_RUN_DIR}/logs/latest.log" ]; then
    LOG="${VB_RUN_DIR}/logs/latest.log"
fi
SCENE_TXT="${VB_OUT_DIR}/scene.txt"

mkdir -p "$VB_OUT_DIR"
: >"$RESULT"
VERDICT=0

say() { printf '%s\n' "$*" | tee -a "$RESULT"; }
ok() { say "PASS  ${1}｜实得=${2}｜期望=${3}"; }
bad() { say "FAIL  ${1}｜实得=${2}｜期望=${3}"; VERDICT=1; }
info() { say "INFO  ${1}｜实得=${2}"; }
soft() { say "SOFT  ${1}｜实得=${2}｜（只记录，不判红）"; }
eq() { if [ "$2" = "$3" ]; then ok "$1" "$2" "$3"; else bad "$1" "$2" "$3"; fi; }
num() {
    if [ -n "$2" ] && [ "$2" -gt "$3" ] 2>/dev/null; then
        ok "$1" "$2" "> $3"
    else
        bad "$1" "${2:-（空）}" "> $3"
    fi
}

say "== 拍照模式门禁（读日志 / 探针 / PNG 头 / 照片像素）=="
say "日志：$LOG"
say "场景读数：$SCENE_TXT"

if [ ! -f "$LOG" ]; then
    bad "客户端日志存在" "缺失" "$LOG"
    say ""
    say "verdict=$VERDICT"
    [ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
    exit "$VERDICT"
fi

log_text() {
    if iconv -f UTF-8 -t UTF-8 "$LOG" >/dev/null 2>&1; then
        iconv -f UTF-8 -t UTF-8 "$LOG"
    else
        iconv -f GBK -t UTF-8 "$LOG"
    fi
}
LOG_TEXT="$(log_text)"

BLOCK="$(printf '%s\n' "$LOG_TEXT" | awk '/\[yumoai-ai\] uirects window=/{buf=""} {buf=buf $0 "\n"} END{printf "%s", buf}')"
HEADER="$(printf '%s' "$BLOCK" | grep -a 'uirects window=' | tail -1)"

rect_line() {
    printf '%s\n' "$BLOCK" | awk -v d="$CHAT_DOC" -v s="sel=$1" '
        {
            okdoc = 0
            for (i = 1; i <= NF; i++) if ($i == d) okdoc = 1
            for (i = 1; i < NF; i++) {
                if ($i == s && $(i + 1) ~ /^(x|state)=/) {
                    if (okdoc) last = $0
                }
            }
        }
        END { if (last != "") print last }'
}
field() {
    printf '%s' "$1" | grep -oE "[ ]$2=[^ ]+" | head -1 | cut -d= -f2-
}

say ""
say "---- 探针原文（最后一次 uirects 里聊天页面的矩形）----"
printf '%s\n' "$BLOCK" | grep -a "${CHAT_DOC}" | sed 's/^/    /' | tee -a "$RESULT"
say ""

WIN="$(printf '%s' "$HEADER" | grep -oE 'window=[0-9]+x[0-9]+' | head -1 | cut -d= -f2)"
SCALE="$(printf '%s' "$HEADER" | grep -oE 'guiScale=[0-9]+' | head -1 | cut -d= -f2)"
GUI="$(printf '%s' "$HEADER" | grep -oE ' gui=[0-9]+x[0-9]+' | head -1 | sed 's/^ gui=//')"
GUI_W="${GUI%%x*}"
GUI_H="${GUI##*x}"

say "---- 环境（探针头实测）----"
eq "窗口尺寸" "${WIN:-（空）}" "854x480"
eq "界面缩放" "${SCALE:-（空）}" "2"
eq "GUI 视口" "${GUI:-（空）}" "427x240"
say ""

# ---------------------------------------------------------------- 1. 「拍照」按钮在场
line="$(rect_line '#ya-photo')"
if [ -z "$line" ]; then
    bad "按钮 #ya-photo" "无 rect 行" "state=present"
else
    say "    #ya-photo rect：$line"
    case "$line" in
        *state=absent*) bad "按钮 #ya-photo" "state=absent" "state=present" ;;
        *state=no-rect*) bad "按钮 #ya-photo" "state=no-rect" "state=present" ;;
        *) ok "按钮 #ya-photo" "present" "state=present" ;;
    esac
fi
PH_X="$(field "$line" x)"
PH_Y="$(field "$line" y)"
PH_W="$(field "$line" w)"
PH_H="$(field "$line" h)"
PH_R="$(field "$line" right)"
PH_B="$(field "$line" bottom)"

say ""
say "---- 断言 1：#ya-photo 有尺寸、在视口与面板内 ----"
num "尺寸 #ya-photo（w）" "$PH_W" 0
num "尺寸 #ya-photo（h）" "$PH_H" 0
eq "insideViewport #ya-photo" "$(field "$line" insideViewport)" "true"
eq "insidePanel #ya-photo" "$(field "$line" insidePanel)" "true"
say ""

# ---------------------------------------------------------------- 2. 与发送按钮同排：宽度够、不折行
sline="$(rect_line '#ya-send')"
SX="$(field "$sline" x)"; SY="$(field "$sline" y)"; SW="$(field "$sline" w)"; SH="$(field "$sline" h)"
say "---- 断言 2：#ya-photo 与 #ya-send 同排同高，且在它左边（不折行、不被压成两行）----"
say "    #ya-photo rect：x=${PH_X:-?} y=${PH_Y:-?} w=${PH_W:-?} h=${PH_H:-?}"
say "    #ya-send rect：x=${SX:-?} y=${SY:-?} w=${SW:-?} h=${SH:-?}"
eq "同排（y 一致）" "$PH_Y" "$SY"
eq "同高（h 一致，折行会分高）" "$PH_H" "$SH"
if [ -n "$PH_R" ] && [ -n "$SX" ] && [ "$((PH_R))" -le "$((SX))" ] 2>/dev/null; then
    ok "在发送左边且不重叠" "photo.right=${PH_R} ≤ send.x=${SX}" "photo 完整落在 send 左侧"
else
    bad "在发送左边且不重叠" "photo.right=${PH_R:-?} send.x=${SX:-?}" "photo.right ≤ send.x"
fi
say ""

# ---------------------------------------------------------------- 3. 流程日志
say "---- 断言 3：拍照流程日志（进入模式 / 取景框画出 / 照片已发送 / 无失败）----"
CNT_ENTER=$(printf '%s' "$LOG_TEXT" | grep -acE '\[yumoai-ai\] 进入拍照模式。')
num "日志「进入拍照模式」次数" "${CNT_ENTER:-0}" 0

# 取景框这条日志只在界面为 null、模式激活时才打，它出现 = 面板已经关了 + 框真的画出来了。
FRAME="$(printf '%s' "$LOG_TEXT" | grep -aE '\[yumoai-ai\] 取景框已画出：gui=[0-9]+x[0-9]+' | tail -1)"
if [ -n "$FRAME" ]; then
    ok "日志「取景框已画出」" "$FRAME" "至少一条，且 gui 尺寸=$GUI"
else
    bad "日志「取景框已画出」" "日志里没有这条" "至少一条，且 gui 尺寸=$GUI"
fi
eq "取景框日志的 gui 尺寸" "$(printf '%s' "$FRAME" | grep -oE 'gui=[0-9]+x[0-9]+' | head -1 | cut -d= -f2)" "$GUI"

CNT_SENT=$(printf '%s' "$LOG_TEXT" | grep -acE '\[yumoai-ai\] 照片已发送：PNG [0-9]+')
num "日志「照片已发送」次数" "${CNT_SENT:-0}" 0

CNT_FAIL=$(printf '%s' "$LOG_TEXT" | grep -acE '\[yumoai-ai\] 拍照失败：')
eq "日志「拍照失败」次数" "${CNT_FAIL:-0}" "0"
say ""

# ---------------------------------------------------------------- 4. 现场读数：面板先关、后回
say "---- 断言 4：点完按钮界面清空、截完后界面回来（读场景现场读数）----"
scene_get() {
    grep -a "^$1=" "$SCENE_TXT" 2>/dev/null | head -1 | cut -d= -f2-
}
AFTER_TAP="$(scene_get screen_after_tap)"
AFTER_CAP="$(scene_get screen_after_capture)"
say "    点完「拍照」：$AFTER_TAP"
say "    左键拍完：$AFTER_CAP"
if [ -n "$AFTER_TAP" ] && ! printf '%s' "$AFTER_TAP" | grep -qF 'ChatScreen'; then
    ok "点完按钮面板关闭" "界面名不含 ChatScreen" "面板已经关了"
else
    bad "点完按钮面板关闭" "${AFTER_TAP:-（scene.txt 里没这条）}" "界面名不含 ChatScreen"
fi
if [ -n "$AFTER_CAP" ] && printf '%s' "$AFTER_CAP" | grep -qF 'ChatScreen'; then
    ok "截完后面板回来" "界面名含 ChatScreen" "ChatScreen"
else
    bad "截完后面板回来" "${AFTER_CAP:-（scene.txt 里没这条）}" "界面名含 ChatScreen"
fi
say ""

# ---------------------------------------------------------------- 5. 实拍照片落盘
say "---- 断言 5：实拍照片落盘（路径存在、尺寸 854x480、字节 > 0）----"
# 只读 PNG 头（IHDR 里 16/20 字节起各 4 字节，大端），不打开图看。
png_dims() {
    local f="$1" w h
    [ -f "$f" ] || return 1
    w=$(od -An -tu1 -j16 -N4 "$f" | awk '{printf "%d", $1*16777216+$2*65536+$3*256+$4}')
    h=$(od -An -tu1 -j20 -N4 "$f" | awk '{printf "%d", $1*16777216+$2*65536+$3*256+$4}')
    if [ -n "$w" ] && [ -n "$h" ] && [ "$w" -gt 0 ] && [ "$h" -gt 0 ] 2>/dev/null; then
        printf '%sx%s' "$w" "$h"
        return 0
    fi
    return 1
}
PHOTO_FILE="$(scene_get photo_file)"
PHOTO_DIMS="$(scene_get photo_dims)"
PHOTO_BYTES="$(scene_get photo_bytes)"
if [ -n "$PHOTO_FILE" ] && [ -f "$PHOTO_FILE" ]; then
    ok "照片文件存在" "$PHOTO_FILE" "场景报的路径"
    actual_dims="$(png_dims "$PHOTO_FILE" || true)"
    eq "照片尺寸（读 PNG 头）" "${actual_dims:-（读不到）}" "854x480"
    num "照片字节数" "$(wc -c <"$PHOTO_FILE" | tr -d ' ')" 1024
    eq "场景记的尺寸与文件头一致" "$PHOTO_DIMS" "$actual_dims"
else
    bad "照片文件存在" "${PHOTO_FILE:-（没找到）}" "PhotoStore 目录里有新的 PNG"
fi
say ""

# ---------------------------------------------------------------- 6. 证据帧
say "---- 断言 6：场景落盘的帧证据（至少一张 854x480）----"
SHOT_DIR="${VB_SHOT_DIR:-${VB_OUT_DIR}/shots}"
shot_ok=0
if [ -d "$SHOT_DIR" ]; then
    for f in "$SHOT_DIR"/photo-mode-*.png; do
        [ -f "$f" ] || continue
        d="$(png_dims "$f" || true)"
        bytes=$(wc -c <"$f" | tr -d ' ')
        say "    $(basename "$f")：${d:-（读不到尺寸）} $bytes 字节"
        if [ "$d" = "854x480" ]; then shot_ok=$((shot_ok + 1)); fi
    done
else
    say "    没有 $SHOT_DIR"
fi
num "854x480 的落盘帧张数" "$shot_ok" 0
say ""

# ---------------------------------------------------------------- 7. 照片本体的像素
say "---- 断言 7：照片本身读像素 —— 四角折线带与中心十字都没进照片（对照=取景证据帧有）----"
# 断言 5/6 只看文件头和证据帧，照片本身从没被当成像素看过，而它是这功能的唯一产物。
# 判据在 photo_frame_bands.py 顶部写清：8 条 60x6 设备像素的折线带（MARGIN=16/CORNER=30/THICK=3，
# guiScale=2）里「接近纯白」占比 < 0.5，中心 ±10 设备像素内 < 0.05；证据帧同几条带要 > 0.9。
BAND_PY="${HERE}/photo_frame_bands.py"
# python3/python 都试，但**必须是真能跑起来的那种**：Windows 上 `python3` 常是应用商店的桩，
# `command -v` 找得到、真跑就静默退出 49 —— 不试跑一遍，断言 7 会因为找不到解释器假红。
PY_BIN=""
for c in python3 python; do
    command -v "$c" >/dev/null 2>&1 || continue
    if "$c" -c 'import zlib' >/dev/null 2>&1; then PY_BIN="$c"; break; fi
done
PHOTO_COPY="$(scene_get photo_copy)"
[ -n "$PHOTO_COPY" ] && [ -f "$PHOTO_COPY" ] || PHOTO_COPY="${SHOT_DIR}/photo-mode-taken.png"
VIEW_EV="${SHOT_DIR}/photo-mode-viewfinder.png"
if [ -z "$PY_BIN" ]; then
    bad "照片像素判定" "本机没有 python3/python" "能跑 ${BAND_PY##*/}"
elif [ ! -f "$PHOTO_COPY" ]; then
    bad "照片副本存在" "没找到 ${PHOTO_COPY:-$SHOT_DIR/photo-mode-taken.png}" "文件在"
elif [ ! -f "$VIEW_EV" ]; then
    bad "取景证据帧存在" "没找到 $VIEW_EV" "取景框在场时落盘的那一帧"
else
    say "    照片副本：$PHOTO_COPY（$(wc -c <"$PHOTO_COPY" | tr -d ' ') 字节）"
    say "    对照帧：$VIEW_EV"
    # Windows 上 git-bash 的 /c/... 路径 Python 不认，过一道 cygpath（与场景里 frame_nonblack 同法）。
    band_path() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s' "$1"; fi; }
    BAND_PY_P="$(band_path "$BAND_PY")"
    P_SIZE="$(scene_get photo_dims)"
    [ -n "$P_SIZE" ] || P_SIZE="854x480"
    P_OUT="$("$PY_BIN" "$BAND_PY_P" "$(band_path "$PHOTO_COPY")" --size "$P_SIZE" --scale "$SCALE" --expect absent 2>&1)"
    P_RC=$?
    printf '%s\n' "$P_OUT" | sed 's/^/    /' | tee -a "$RESULT"
    V_OUT="$("$PY_BIN" "$BAND_PY_P" "$(band_path "$VIEW_EV")" --size "$WIN" --scale "$SCALE" --expect present 2>&1)"
    V_RC=$?
    printf '%s\n' "$V_OUT" | sed 's/^/    /' | tee -a "$RESULT"
    P_SUM="$(printf '%s\n' "$P_OUT" | grep -a '^photo_bands max240=' | tail -1)"
    V_SUM="$(printf '%s\n' "$V_OUT" | grep -a '^photo_bands max240=' | tail -1)"
    P_MAX="$(field "$P_SUM" max240)"
    P_CEN="$(field "$P_SUM" center240)"
    P_WORST="$(field "$P_SUM" worst240)"
    V_MIN="$(field "$V_SUM" min230)"
    V_R240="$(field "$V_SUM" max240)"
    say "    照片：最白的一条带 ${P_WORST:-?}=${P_MAX:-?}（判据 < 0.5），中心 ${P_CEN:-?}（判据 < 0.05）"
    say "    对照：证据帧四条边 r230 最低 ${V_MIN:-?}（r240 最高 ${V_R240:-?}，见脚本顶部说明）"
    if [ "$P_RC" -eq 0 ] && [ -n "$P_MAX" ] && [ -n "$P_CEN" ]; then
        ok "照片里没有取景框带" "最白带=${P_MAX}" "< 0.5"
        ok "照片中心没有十字" "中心=${P_CEN}" "< 0.05"
    else
        bad "照片里没有取景框带" "最白带=${P_MAX:-（rc=$P_RC）}" "8 条带都 < 0.5"
        bad "照片中心没有十字" "中心=${P_CEN:-（rc=$P_RC）}" "< 0.05"
    fi
    if [ "$V_RC" -eq 0 ]; then
        ok "对照：证据帧四条边确实有框" "每带 r230 最低=${V_MIN}" "每带 r230 > 0.9"
    else
        bad "对照：证据帧四条边确实有框" "rc=$V_RC，每带 r230 最低=${V_MIN:-?}" "每带 r230 > 0.9（判据抓不到框就没法判照片）"
    fi
fi
say ""

# ---------------------------------------------------------------- 8. 快门帧藏原版 HUD
say "---- 断言 8：快门帧没有原版快捷栏，拍完 HUD 恢复（取景证据帧不受影响）----"
HUD_BAND_PY="${HERE}/photo_hud_bands.py"
HUD_AFTER_PNG="${SHOT_DIR}/photo-mode-after.png"
HUD_DURING="$(printf '%s\n' "$LOG_TEXT" | grep -ac '\[yumoai-ai\] 快门 HUD：.*during=true' || true)"
HUD_BEFORE_LINE="$(printf '%s\n' "$LOG_TEXT" | grep -a '\[yumoai-ai\] 快门 HUD：.*during=true' | tail -1)"
HUD_AFTER_LINE="$(printf '%s\n' "$LOG_TEXT" | grep -a '\[yumoai-ai\] 快门 HUD：.*after=' | tail -1)"
HUD_BEFORE="$(printf '%s' "$HUD_BEFORE_LINE" | sed -n 's/.*before=\([^ ]*\).*/\1/p')"
HUD_AFTER="$(printf '%s' "$HUD_AFTER_LINE" | sed -n 's/.* after=\([^ ]*\).*/\1/p')"
eq "快门日志记录一次隐藏" "$HUD_DURING" "1"
eq "快门前 HUD 原本显示" "${HUD_BEFORE:-（空）}" "false"
eq "拍完 HUD 恢复原值" "${HUD_AFTER:-（空）}" "${HUD_BEFORE:-（空，同一行读不到）}"
if [ -z "$PY_BIN" ]; then
    bad "快捷栏像素判定" "本机没有 python3/python" "能跑 ${HUD_BAND_PY##*/}"
elif [ ! -f "$PHOTO_COPY" ] || [ ! -f "$HUD_AFTER_PNG" ]; then
    bad "快捷栏像素判定取图" "photo=${PHOTO_COPY:-缺} after=${HUD_AFTER_PNG:-缺}" "两张 PNG 都在"
else
    HUD_OUT="$("$PY_BIN" "$(band_path "$HUD_BAND_PY")" "$(band_path "$PHOTO_COPY")" \
        --scale "$SCALE" --expect absent 2>&1)"
    HUD_RC=$?
    printf '%s\n' "$HUD_OUT" | sed 's/^/    /' | tee -a "$RESULT"
    HUD_SUM="$(printf '%s\n' "$HUD_OUT" | grep -a '^photo_hud hotbar_neutral=' | tail -1)"
    HUD_RATIO="$(field "$HUD_SUM" hotbar_neutral)"
    HUD_AFTER_OUT="$("$PY_BIN" "$(band_path "$HUD_BAND_PY")" "$(band_path "$HUD_AFTER_PNG")" \
        --scale "$SCALE" --expect present 2>&1)"
    HUD_AFTER_RC=$?
    printf '%s\n' "$HUD_AFTER_OUT" | sed 's/^/    /' | tee -a "$RESULT"
    HUD_AFTER_SUM="$(printf '%s\n' "$HUD_AFTER_OUT" | grep -a '^photo_hud hotbar_neutral=' | tail -1)"
    HUD_AFTER_RATIO="$(field "$HUD_AFTER_SUM" hotbar_neutral)"
    say "    照片快捷栏中性色占比 ${HUD_RATIO:-?}（判据 < 0.12），拍完帧 ${HUD_AFTER_RATIO:-?}（对照 >= 0.15）"
    if [ "$HUD_RC" -eq 0 ] && [ -n "$HUD_RATIO" ]; then
        ok "照片底部没有快捷栏色带" "$HUD_RATIO" "< 0.12"
    else
        bad "照片底部没有快捷栏色带" "${HUD_RATIO:-（rc=$HUD_RC）}" "< 0.12"
    fi
    if [ "$HUD_AFTER_RC" -eq 0 ] && [ -n "$HUD_AFTER_RATIO" ]; then
        ok "对照：拍完帧快捷栏已恢复" "$HUD_AFTER_RATIO" ">= 0.15"
    else
        bad "对照：拍完帧快捷栏已恢复" "${HUD_AFTER_RATIO:-（rc=$HUD_AFTER_RC）}" ">= 0.15（判据抓不到快捷栏就没法判照片）"
    fi
fi
say ""

say "---- 软判据（只记录，不改 verdict）----"
CNT_VUL="$(printf '%s' "$LOG_TEXT" | grep -acE '\[yumoai-ai\] 进入拍照模式。')"
say "    进入模式日志次数=$CNT_VUL"
info "场景自检 scene" "$(scene_get scene)"
info "按钮宽高" "w=${PH_W:-?} h=${PH_H:-?}"
say ""

if [ "$VERDICT" -ne 0 ]; then
    say "==== 判红，附客户端日志尾部 40 行（找拍照流程 / 异常）===="
    printf '%s\n' "$LOG_TEXT" | tail -40 | sed 's/^/    /' | tee -a "$RESULT"
    say ""
fi

say "verdict=$VERDICT"
[ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
exit "$VERDICT"
