#!/usr/bin/env bash
# 判据：覆盖层尺寸预算接线（gate_script = ci/visual/scenario/yumoai/overlay-wire-gate.sh）
#
# 只读 `/yumoai uirects` 写进客户端日志的**实时矩形与形态**，不做像素级断言
# （云端只有 llvmpipe 软件渲染，观感一律留本机终验）。三类硬判据：
#
#   1) 环境：探针头实测的窗口尺寸与档位必须是本组预期的那个 —— 不匹配就是
#      prep.sh 铺的 options.txt / fml.toml 没生效，后面的断言全都没意义，直接判红。
#   2) 形态：三页下发的 form 必须等于预算表里那一档该给的名字，且 fits=true。
#      form 对了但尺寸没跟着变，说明 CSS 没吃变量 —— 所以再断一次尺寸。
#   3) 尺寸：面板实得 = min(设计 token, 下发值)，容差 1px；占屏比不超过该形态的
#      cap（cap 表与 OverlayBudget 同值，Java 侧 AuiOverlayWireTest 已钉死同一组数）；
#      矩形不出屏；不压快捷栏（原版 182×22 居中，底边贴 GUI 视口底）。
#
# 退出码：0 = 全绿；1 = 至少一条硬判据挂。`conclusion=success` 不能当门禁绿，看 verdict。
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

RESULT="${VB_OUT_DIR}/gate-overlay-wire.txt"
LOG="${VB_RUN_LOG:-${VB_OUT_DIR}/client.log}"
if [ ! -f "$LOG" ] && [ -n "${VB_RUN_DIR:-}" ] && [ -f "${VB_RUN_DIR}/logs/latest.log" ]; then
    LOG="${VB_RUN_DIR}/logs/latest.log"
fi
mkdir -p "$VB_OUT_DIR"
: >"$RESULT"
VERDICT=0

say() { printf '%s\n' "$*" | tee -a "$RESULT"; }
ok() { say "PASS  ${1}｜实得=${2}｜期望=${3}"; }
bad() { say "FAIL  ${1}｜实得=${2}｜期望=${3}"; VERDICT=1; }
info() { say "INFO  ${1}｜实得=${2}"; }
soft() { say "SOFT  ${1}｜实得=${2}｜（只记录，不判红）"; }
eq() { if [ "$2" = "$3" ]; then ok "$1" "$2" "$3"; else bad "$1" "$2" "$3"; fi; }
# 整数近似相等：near <名字> <实得> <期望> <容差>
near() {
    if [ -n "$2" ] && awk -v a="$2" -v b="$3" -v t="$4" 'BEGIN{exit !((a-b <= t) && (b-a <= t))}'; then
        ok "$1" "$2" "$3±$4"
    else
        bad "$1" "${2:-（空）}" "$3±$4"
    fi
}
# 比例不超过上限：shareOk <名字> <分子> <分母> <上限>
shareOk() {
    if [ -n "$2" ] && [ -n "$3" ] && awk -v n="$2" -v d="$3" -v c="$4" 'BEGIN{exit !(d > 0 && n/d <= c + 1e-9)}'; then
        ok "$1" "$(awk -v n="$2" -v d="$3" -v c="$4" 'BEGIN{printf "%.1f%%", 100.0*n/d}')（$2/$3）" "≤ $(awk -v c="$4" 'BEGIN{printf "%.0f%%", 100*c}')"
    else
        bad "$1" "$(awk -v n="${2:-0}" -v d="${3:-1}" 'BEGIN{printf "%.1f%%", 100.0*n/(d==0?1:d)}')（${2:-?}/${3:-?}）" "≤ $(awk -v c="$4" 'BEGIN{printf "%.0f%%", 100*c}')"
    fi
}

say "== 覆盖层尺寸预算接线门禁（读探针日志，不读像素）=="
say "日志：$LOG"

if [ ! -f "$LOG" ]; then
    bad "客户端日志存在" "缺失" "$LOG"
    say ""
    say "verdict=$VERDICT"
    [ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
    exit "$VERDICT"
fi

# 客户端日志在云端是 UTF-8；本机 Windows 上 log4j 可能写 GBK，读不出来再按 GBK 解一次。
log_text() {
    if iconv -f UTF-8 -t UTF-8 "$LOG" >/dev/null 2>&1; then
        iconv -f UTF-8 -t UTF-8 "$LOG"
    else
        iconv -f GBK -t UTF-8 "$LOG"
    fi
}
LOG_TEXT="$(log_text)"

# ---------------------------------------------------------------- 探针头
# 一次 uirects 打一条 `uirects window=`，取最后一条。
HEADER="$(printf '%s\n' "$LOG_TEXT" | grep -a 'uirects window=' | tail -1)"
WIN="$(printf '%s' "$HEADER" | grep -oE 'window=[0-9]+x[0-9]+' | head -1 | cut -d= -f2)"
SCALE="$(printf '%s' "$HEADER" | grep -oE 'guiScale=[0-9]+' | head -1 | cut -d= -f2)"
GUI="$(printf '%s' "$HEADER" | grep -oE ' gui=[0-9]+x[0-9]+' | head -1 | sed 's/^ gui=//')"
GUI_W="${GUI%%x*}"
GUI_H="${GUI##*x}"

# 本组预期：环境（窗口×档位 → GUI 视口）、三页形态、三页面板设计 token。
# cap 表与 OverlayBudget 的 Form 一一对应；Java 侧的 AuiOverlayWireTest 断的是同一组数，
# 两边同时改才叫改预算，只改一边必红。
case "${WIN}/${SCALE}" in
    1536x864/1)
        WANT_W="1536"; WANT_H="864"; WANT_S="1"; WANT_GUI="1536x864"; SMALL=0
        WANT_MODAL="modal-full"; WANT_PERSISTENT="persistent-full" ;;
    1536x864/3)
        # 512×288 高 <300 → 小视口收窄档：modal-tiny（小视口上限 0.50/0.55 让 compact 轮不到）
        WANT_W="1536"; WANT_H="864"; WANT_S="3"; WANT_GUI="512x288"; SMALL=1
        WANT_MODAL="modal-tiny"; WANT_PERSISTENT="persistent-micro" ;;
    854x480/2)
        WANT_W="854"; WANT_H="480"; WANT_S="2"; WANT_GUI="427x240"; SMALL=1
        WANT_MODAL="modal-tiny"; WANT_PERSISTENT="persistent-micro" ;;
    1024x768/2)
        WANT_W="1024"; WANT_H="768"; WANT_S="2"; WANT_GUI="512x384"; SMALL=0
        WANT_MODAL="modal-compact"; WANT_PERSISTENT="persistent-compact" ;;
    *)
        WANT_W=""; WANT_H=""; WANT_S=""; WANT_GUI=""; WANT_MODAL=""; WANT_PERSISTENT=""; SMALL=0 ;;
esac

say ""
say "---- 环境（探针头实测）----"
if [ -z "$WANT_W" ]; then
    bad "窗口 × 档位在预期表里" "${WIN:-（空）}/${SCALE:-（空）}" "1536x864/1｜1536x864/3｜854x480/2｜1024x768/2"
    say "    说明：窗口尺寸只能由 prep.sh 在客户端启动前写 run/options.txt（guiScale）与"
    say "    run/config/fml.toml（earlyWindowWidth/Height）来定。对不上就是这两处没生效，"
    say "    下面所有形态断言都没意义，先查 prep 的日志。"
else
    WIN_W="${WIN%%x*}"
WIN_H="${WIN##*x}"
eq "窗口宽" "${WIN_W:-（空）}" "$WANT_W"
    eq "窗口高" "${WIN##*x}" "$WANT_H"
    eq "界面档位" "${SCALE:-（空）}" "$WANT_S"
    eq "GUI 视口" "${GUI:-（空）}" "$WANT_GUI"
fi
say ""

# ---------------------------------------------------------------- 取每页最后一份「在场」
# 一次 uirects 会 dump 五段（HUD / SCREEN / CONFIG / PLAN / DETAIL）。场景跑了三次 uirects：
# 先只有 HUD，再开对话面板，最后开设置页（对话面板被关掉 → 后一次 dump 里它是 state=disposed）。
# 所以取「最后一次带 viewport= 的那行」：disposed / absent 那两行没有 viewport=，天然被跳过。
doc_line() {
    printf '%s\n' "$LOG_TEXT" | grep -aF "uirects doc=$1 viewport=" | tail -1
}
rect_line() {
    printf '%s\n' "$LOG_TEXT" | grep -aE "uirects rect doc=${1//\//\\/} sel=${2//./\\.} " | tail -1
}
field() {
    printf '%s' "$1" | grep -oE "[ ]$2=[^ ]+" | head -1 | cut -d= -f2-
}

HUD_DOC="yumoai/ai/chat-hud.html"
CHAT_DOC="yumoai/ai/chat-screen.html"
CONFIG_DOC="yumoai/ai/config.html"

say "---- 探针原文（每页最后一份在场记录）----"
for d in "$HUD_DOC" "$CHAT_DOC" "$CONFIG_DOC"; do
    printf '%s\n' "$(doc_line "$d")" | sed 's/^/    /' | tee -a "$RESULT"
done
say ""

# 一页一组断言：$1 标签 $2 doc $3 面板选择器 $4 期望形态 $5 设计 token 宽 $6 设计 token 高
checkPage() {
    local label="$1" doc="$2" sel="$3" wantForm="$4" tokenW="$5" tokenH="$6"
    local dline rline form ovw ovh fits gw gh x y w h right bottom inside ovwNum ovhNum
    dline="$(doc_line "$doc")"
    rline="$(rect_line "$doc" "$sel")"
    say "---- ${label}：$doc ----"
    if [ -z "$dline" ]; then
        bad "$label 探针 doc 行" "日志里没有 $doc 的 viewport= 行" "至少一份在场记录"
        say ""
        return
    fi
    if [ -z "$rline" ]; then
        bad "$label 探针 rect 行" "日志里没有 $sel 的矩形行" "state=present"
        say ""
        return
    fi
    form="$(field "$dline" form)"
    fits="$(field "$dline" fits)"
    ovw="$(field "$dline" ov | cut -dx -f1)"
    ovh="$(field "$dline" ov | cut -dx -f2)"
    gw="$(field "$dline" gui | cut -dx -f1)"
    gh="$(field "$dline" gui | cut -dx -f2)"
    x="$(field "$rline" x)"; y="$(field "$rline" y)"
    w="$(field "$rline" w)"; h="$(field "$rline" h)"
    right="$(field "$rline" right)"; bottom="$(field "$rline" bottom)"
    inside="$(field "$rline" insideViewport)"

    eq "$label 形态" "${form:-（空）}" "$wantForm"
    eq "$label fits" "${fits:-（空）}" "true"
    # 面板实得 = min(设计 token, 下发值)：CSS 里是三层 min()，视口兜底那一层在这几组尺寸下不会更小。
    if [ -n "$ovw" ] && [ -n "$w" ]; then
        near "$label 宽 = min(token $tokenW, 下发 $ovw)" "$w" "$(awk -v a="$tokenW" -v b="$ovw" 'BEGIN{print (a<b?a:b)}')" 1
    else
        bad "$label 宽" "ov 或 rect 读不到" "min($tokenW, 下发值)±1"
    fi
    if [ -n "$ovh" ] && [ -n "$h" ]; then
        near "$label 高 = min(token $tokenH, 下发 $ovh)" "$h" "$(awk -v a="$tokenH" -v b="$ovh" 'BEGIN{print (a<b?a:b)}')" 1
    else
        bad "$label 高" "ov 或 rect 读不到" "min($tokenH, 下发值)±1"
    fi
    # cap：跟 OverlayBudget 的 Form 同值
    case "$wantForm" in
        modal-full)        capW=0.60; capH=0.70 ;;
        modal-compact)     capW=0.75; capH=0.70 ;;
        modal-small)       capW=0.90; capH=0.80 ;;
        modal-tiny)        capW=0.50; capH=0.55 ;;
        modal-sheet)       capW=0.98; capH=0.92 ;;
        persistent-full)   capW=0.45; capH=0.25 ;;
        persistent-compact) capW=0.55; capH=0.20 ;;
        persistent-micro)  capW=0.75; capH=0.15 ;;
        *)                 capW=1.00; capH=1.00 ;;
    esac
    # 小视口收窄档（宽<512 或 高<300）：上限改走 OverlayBudget.smallCapWidth/Height，忽略形态自带 cap。
    if [ "${SMALL:-0}" = 1 ]; then
        case "$wantForm" in
            modal-*)      capW=0.50; capH=0.55 ;;
            persistent-*) capW=0.42; capH=0.10 ;;
        esac
    fi
    shareOk "$label 占屏宽（cap ${capW}）" "$w" "$gw" "$capW"
    shareOk "$label 占屏高（cap ${capH}）" "$h" "$gh" "$capH"
    eq "$label insideViewport" "${inside:-（空）}" "true"
    # 矩形完整落在 GUI 画面里
    if [ -n "$x" ] && [ -n "$y" ] && [ -n "$right" ] && [ -n "$bottom" ] && [ -n "$gw" ] && [ -n "$gh" ] \
        && [ "$x" -ge 0 ] && [ "$y" -ge 0 ] && [ "$right" -le "$gw" ] && [ "$bottom" -le "$gh" ]; then
        ok "$label 不出屏" "x=$x y=$y right=$right bottom=$bottom ∈ [0,0]-[$gw,$gh]" "整条 rect 不出界"
    else
        bad "$label 不出屏" "x=${x:-?} y=${y:-?} right=${right:-?} bottom=${bottom:-?} gui=${gw:-?}x${gh:-?}" "0≤x,y 且 right≤宽、bottom≤高"
    fi
    # 快捷栏：原版 182×22 居中、底边贴 GUI 视口底 → 竖向 [gh-22, gh]、横向 [gw/2-91, gw/2+91]
    if [ -n "$gw" ] && [ -n "$gh" ] && [ -n "$x" ] && [ -n "$right" ] && [ -n "$y" ] && [ -n "$bottom" ]; then
        hotx1="$(awk -v g="$gw" 'BEGIN{print int(g/2 - 91)}')"
        hotx2="$(awk -v g="$gw" 'BEGIN{print int(g/2 + 91)}')"
        hoty1="$(awk -v g="$gh" 'BEGIN{print g - 22}')"
        if [ "$right" -gt "$hotx1" ] && [ "$x" -lt "$hotx2" ] && [ "$bottom" -gt "$hoty1" ] && [ "$y" -lt "$gh" ]; then
            bad "$label 不压快捷栏" "面板 [$x,$right]×[$y,$bottom] 与快捷栏 [$hotx1,$hotx2]×[$hoty1,$gh] 相交" "两者不相交"
        else
            ok "$label 不压快捷栏" "面板底 $bottom ≤ 快捷栏顶 $hoty1 或横向错开" "两者不相交"
        fi
    fi
    say ""
}

checkPage "HUD 常驻条" "$HUD_DOC" ".ya-hud-panel" "$WANT_PERSISTENT" 320 104
checkPage "对话面板"   "$CHAT_DOC" ".ya-panel"     "$WANT_MODAL"    360 250
checkPage "设置页"     "$CONFIG_DOC" ".ya-config-panel" "$WANT_MODAL" 320 220

# ---------------------------------------------------------------- 小形态文字几何（G-TINY-06）
# 矩形容器对了不等于文字放得下：modal-tiny 200×128 这一档，面板/按钮的外框可以全部合规，
# 但按钮里的「启动」被压成两行、「保存」下缘被面板边框裁掉、空态提示被日志区 overflow 裁掉。
# 这一节专量「文字那层」：按钮单行高、页脚完整在面板内、按钮右缘不出面板、空态宽度 ≤ 面板宽-12。
say "---- 小形态文字几何（G-TINY-06）----"
CONFIG_FORM="$(field "$(doc_line "$CONFIG_DOC")" form)"
case "$CONFIG_FORM" in
    modal-tiny|modal-small) TINY=1 ;;
    *) TINY=0 ;;
esac
if [ "$TINY" = 0 ]; then
    info "小形态文字几何" "本组形态是 ${CONFIG_FORM:-（空）}（非 tiny/small），跳过按钮单行断言；页脚与空态仍量"
fi

# 面板与页脚
CFG_PANEL_LINE="$(rect_line "$CONFIG_DOC" ".ya-config-panel")"
CFG_FOOT_LINE="$(rect_line "$CONFIG_DOC" ".ya-config-footer")"
pw="$(field "$CFG_PANEL_LINE" x)"; py="$(field "$CFG_PANEL_LINE" y)"
pww="$(field "$CFG_PANEL_LINE" w)"; ph="$(field "$CFG_PANEL_LINE" h)"
pright="$(field "$CFG_PANEL_LINE" right)"; pbottom="$(field "$CFG_PANEL_LINE" bottom)"
fy="$(field "$CFG_FOOT_LINE" y)"; fh="$(field "$CFG_FOOT_LINE" h)"
fbottom="$(field "$CFG_FOOT_LINE" bottom)"
if [ -z "$pw" ] || [ -z "$pww" ]; then
    bad "G-TINY-06 设置页面板矩形" "读不到" "要有 rect 行"
elif [ -z "$fy" ] || [ -z "$fh" ]; then
    bad "G-TINY-06 设置页页脚矩形" "读不到" "要有 .ya-config-footer rect 行"
else
    # 页脚 y+h ≤ 面板 y+h - 2：页脚完整落在面板边框内（面板 border 2px），不许贴边或出框。
    if [ -n "$pbottom" ] && [ "$fbottom" -le $((pbottom - 2)) ]; then
        ok "G-TINY-06 页脚完整在面板内" "footer bottom=$fbottom" "≤ panel bottom-2=$((pbottom - 2))"
    else
        bad "G-TINY-06 页脚完整在面板内" "footer bottom=${fbottom:-?}" "≤ panel bottom-2=$((pbottom - 2))"
    fi
fi

# 每个按钮：tiny/small 下 h ≤ 20（单行 = 9px 字 + 1/3 padding + 2px 边框 ≈ 19），右缘 ≤ 面板右缘-2
BTN_LINES="$(printf '%s\n' "$LOG_TEXT" | grep -a "uirects btn doc=${CONFIG_DOC} " || true)"
if [ -z "$BTN_LINES" ]; then
    bad "G-TINY-06 设置页按钮探针" "日志里没有 btn 行" "至少 10 个按钮逐个打点"
else
    BTN_TOTAL=0
    BTN_FAIL=0
    while IFS= read -r line; do
        [ -z "$line" ] && continue
        bid="$(field "$line" id)"
        bh="$(field "$line" h)"
        bright="$(field "$line" right)"
        BTN_TOTAL=$((BTN_TOTAL + 1))
        if [ "$TINY" = 1 ]; then
            if [ -n "$bh" ] && [ "$bh" -le 20 ]; then
                ok "G-TINY-06 按钮单行 $bid" "h=$bh" "≤20"
            else
                bad "G-TINY-06 按钮单行 $bid" "h=${bh:-?}" "≤20（超过即文字折行了）"
                BTN_FAIL=$((BTN_FAIL + 1))
            fi
        fi
        if [ -n "$pright" ] && [ -n "$bright" ]; then
            if [ "$bright" -le $((pright - 2)) ]; then
                ok "G-TINY-06 按钮不出面板右缘 $bid" "right=$bright" "≤$((pright - 2))"
            else
                bad "G-TINY-06 按钮不出面板右缘 $bid" "right=${bright:-?}" "≤$((pright - 2))"
            fi
        fi
    done <<< "$BTN_LINES"
    info "G-TINY-06 按钮数量" "$BTN_TOTAL"
fi

# 空态提示：w ≤ 面板 w - 12（面板 200 宽时 = 188；空态若按内容自然宽 260 会被日志区裁掉右半）
EMPTY_LINE="$(rect_line "$CHAT_DOC" "#ya-log .ya-empty")"
CHAT_PANEL_LINE="$(rect_line "$CHAT_DOC" ".ya-panel")"
cwrap="$(field "$CHAT_PANEL_LINE" w)"
if printf '%s' "$EMPTY_LINE" | grep -q "state=absent"; then
    info "G-TINY-06 空态提示" "日志里 state=absent（本组对话有历史消息，空态不画）"
elif [ -z "$EMPTY_LINE" ]; then
    bad "G-TINY-06 空态提示探针" "读不到" "要有 #ya-log .ya-empty rect 行"
else
    ew="$(field "$EMPTY_LINE" w)"
    if [ -n "$ew" ] && [ -n "$cwrap" ] && [ "$ew" -le $((cwrap - 12)) ]; then
        ok "G-TINY-06 空态不超面板宽-12" "w=$ew（panel w=$cwrap）" "≤$((cwrap - 12))"
    else
        bad "G-TINY-06 空态不超面板宽-12" "w=${ew:-?}（panel w=${cwrap:-?}）" "≤$((cwrap - 12))"
    fi
fi
say ""

# ---------------------------------------------------------------- 折叠规则（G-WIRE-03 的运行时旁证）
# 形态类挂在 body 上，这里从探针的 bodyClass 字段核一遍：类名对不对得上，比看截图可靠。
say "---- 形态类（body 上挂的 form-*）----"
for d in "$HUD_DOC" "$CHAT_DOC" "$CONFIG_DOC"; do
    dline="$(doc_line "$d")"
    form="$(field "$dline" form)"
    bodyClass="$(field "$dline" bodyClass)"
    if [ -z "$form" ] || [ "$form" = "-" ]; then
        bad "形态类 $d" "没有 form 字段" "form-<形态>"
    else
        eq "形态类 $d" "${bodyClass:-（空）}" "form-$form"
    fi
done
say ""

# ---------------------------------------------------------------- 软判据（只记录）
say "---- 软判据（只记录，不改 verdict）----"
STATS="${VB_OUT_DIR}/png-stats.txt"
if [ -f "$STATS" ]; then
    for n in hud chat config; do
        nb="$(grep -a "${n}.png" "$STATS" | sed -n 's/.*nonblack=\([0-9.]*\).*/\1/p' | head -1)"
        soft "截图非黑比例 ${n}.png" "${nb:-（统计里没有 ${n}.png）}"
    done
else
    soft "截图非黑比例" "没有 png-stats.txt"
fi
say ""

if [ "$VERDICT" -ne 0 ]; then
    say "==== 判红，附客户端日志尾部 60 行（找 uirects / overlay / 异常）===="
    printf '%s\n' "$LOG_TEXT" | tail -60 | sed 's/^/    /' | tee -a "$RESULT"
    say ""
fi

say "verdict=$VERDICT"
[ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
exit "$VERDICT"
