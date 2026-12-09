#!/usr/bin/env bash
# 判据：对话面板结构（gate_script = ci/visual/scenario/yumoai/chat-panel-gate.sh）
#
# 除断言 8 外，全部断言读 `/yumoai uirects` 写进客户端日志的实时矩形，不读像素：
# AUI 在 llvmpipe 下（云端只有软件渲染）与真 GPU 的合成结果不一样，观感一律留本机终验。
# 结构判据只问「元素在不在、有没有尺寸、在不在视口/面板里、两个按钮有没有叠」。
# 断言 8 是唯一一处数像素：焦点圈的四条边在运行时几何里读不出差异（四边共用一个宽度），
# 只有图上逐边数强调色像素才能发现「某条边被舍掉」。它数的是「有没有」，不是色调/明暗。
#
# 退出码：0 = 全绿；1 = 至少一条硬判据挂（`conclusion=success` 不能当门禁绿，看这里的 verdict）。
# 软判据（截图非黑比例、面板占屏比例）只打印，不参与 verdict。
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

RESULT="${VB_OUT_DIR}/gate-chat-panel.txt"
CHAT_DOC="doc=yumoai/ai/chat-screen.html"
LOG="${VB_RUN_LOG:-${VB_OUT_DIR}/client.log}"
if [ ! -f "$LOG" ] && [ -n "${VB_RUN_DIR:-}" ] && [ -f "${VB_RUN_DIR}/logs/latest.log" ]; then
    LOG="${VB_RUN_DIR}/logs/latest.log"
fi

mkdir -p "$VB_OUT_DIR"
: >"$RESULT"
VERDICT=0

# 输出同时落盘 + 上 stdout（客户端日志里那份是给 gh run view --log 看的，这份是给 artifact 和报告引用）。
say() { printf '%s\n' "$*" | tee -a "$RESULT"; }
ok() { say "PASS  ${1}｜实得=${2}｜期望=${3}"; }
bad() { say "FAIL  ${1}｜实得=${2}｜期望=${3}"; VERDICT=1; }
info() { say "INFO  ${1}｜实得=${2}"; }
soft() { say "SOFT  ${1}｜实得=${2}｜（只记录，不判红）"; }
eq() { if [ "$2" = "$3" ]; then ok "$1" "$2" "$3"; else bad "$1" "$2" "$3"; fi; }
# 要求「实得 > 阈值」：num <名字> <实得> <阈值>
num() {
    if [ -n "$2" ] && [ "$2" -gt "$3" ] 2>/dev/null; then
        ok "$1" "$2" "> $3"
    else
        bad "$1" "${2:-（空）}" "> $3"
    fi
}

say "== 对话面板结构门禁（读探针日志，不读像素）=="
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

# 一次 uirects 会依次 dump 五个页面（HUD / SCREEN / CONFIG / PLAN / DETAIL），头部那行
# `uirects window=` 只在该次 dump 开头打一条。所以「最后一条头部之后」就是最后一次 dump 的全部内容，
# 里面既有头（window/guiScale/gui），也有各页面的 rect 行。取它，避开早期 dump 与旧状态的残留。
BLOCK="$(printf '%s\n' "$LOG_TEXT" | awk '/\[yumoai-ai\] uirects window=/{buf=""} {buf=buf $0 "\n"} END{printf "%s", buf}')"
HEADER="$(printf '%s' "$BLOCK" | grep -a 'uirects window=' | tail -1)"

# 取某个选择器在聊天页面上的 rect 行。
# 两个坑：① 只按 doc= 前缀过滤会串到别的页面；② 只按 `sel=` 整词比会串到
# `sel=#ya-log .ya-tool` 那一行（复合选择器的第一个词同样是 `sel=#ya-log`）。
# 所以要求 sel= 后面紧跟 `x=` 或 `state=`，才算是这个选择器自己的那行。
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
# 从一行里取字段值：field <行> <字段名>
field() {
    printf '%s' "$1" | grep -oE "[ ]$2=[^ ]+" | head -1 | cut -d= -f2-
}

say ""
say "---- 探针原文（最后一次 uirects 里聊天页面的矩形）----"
printf '%s\n' "$BLOCK" | grep -a "${CHAT_DOC}" | sed 's/^/    /' | tee -a "$RESULT"
say ""

# ---------------------------------------------------------------- 1. 探针在场
if [ -n "$HEADER" ]; then
    ok "探针块存在" "$HEADER" "至少一条 uirects window="
else
    bad "探针块存在" "日志里没有 uirects 行" "至少一条 uirects window="
fi

WIN="$(printf '%s' "$HEADER" | grep -oE 'window=[0-9]+x[0-9]+' | head -1 | cut -d= -f2)"
SCALE="$(printf '%s' "$HEADER" | grep -oE 'guiScale=[0-9]+' | head -1 | cut -d= -f2)"
GUI="$(printf '%s' "$HEADER" | grep -oE ' gui=[0-9]+x[0-9]+' | head -1 | sed 's/^ gui=//')"
GUI_W="${GUI%%x*}"
GUI_H="${GUI##*x}"

say ""
say "---- 环境（探针头实测）----"
# 两套合法几何：默认 854×480（modal-tiny，只留最近 1 轮、看不到工具块）；
# 1280×720（modal-full，4 条消息 + 工具块都进画面，暗色气泡门禁走这套）。
EXPECT_GUI=""
case "$WIN" in
    854x480) EXPECT_GUI="427x240" ;;
    1280x720) EXPECT_GUI="640x360" ;;
esac
if [ -n "$EXPECT_GUI" ]; then
    ok "窗口尺寸" "$WIN" "854x480 或 1280x720"
else
    bad "窗口尺寸" "${WIN:-（空）}" "854x480 或 1280x720"
fi
eq "界面缩放" "${SCALE:-（空）}" "2"
eq "GUI 视口" "${GUI:-（空）}" "${EXPECT_GUI:-（未知窗口）}"
say ""

# ---------------------------------------------------------------- 2. 七条选择器 present
SELS=(".ya-panel" "#ya-log" "#ya-status" ".ya-input-row" "#ya-input" "#ya-send" "#ya-close")
say "---- 断言 1：七条选择器 state=present ----"
for sel in "${SELS[@]}"; do
    line="$(rect_line "$sel")"
    if [ -z "$line" ]; then
        bad "选择器 $sel" "无 rect 行" "state=present"
    else
        case "$line" in
            *state=absent*) bad "选择器 $sel" "state=absent" "state=present" ;;
            *state=no-rect*) bad "选择器 $sel" "state=no-rect" "state=present" ;;
            *) ok "选择器 $sel" "present" "state=present" ;;
        esac
    fi
done
say ""

# ---------------------------------------------------------------- 3. 关键元素有尺寸
SIZED=(".ya-panel" "#ya-log" "#ya-input" "#ya-send" "#ya-close")
say "---- 断言 2：关键元素宽高 > 0 ----"
for sel in "${SIZED[@]}"; do
    line="$(rect_line "$sel")"
    num "尺寸 $sel（w）" "$(field "$line" w)" 0
    num "尺寸 $sel（h）" "$(field "$line" h)" 0
done
say ""

# ---------------------------------------------------------------- 4. 在视口内、在面板内
say "---- 断言 3：insideViewport=true，insidePanel=true ----"
for sel in "${SIZED[@]}"; do
    line="$(rect_line "$sel")"
    eq "insideViewport $sel" "$(field "$line" insideViewport)" "true"
    if [ "$sel" = ".ya-panel" ]; then
        # 面板自己就是参照系，探针对它恒写 n/a；这里只把原文记下来，不当失败。
        info "insidePanel .ya-panel（自身为参照系）" "$(field "$line" insidePanel)（期望 n/a）"
    else
        eq "insidePanel $sel" "$(field "$line" insidePanel)" "true"
    fi
done
say ""

# ---------------------------------------------------------------- 5. 面板完整落在 GUI 画面内
say "---- 断言 4：面板矩形完整落在 GUI 画面内 ----"
pline="$(rect_line ".ya-panel")"
px="$(field "$pline" x)"
py="$(field "$pline" y)"
pr="$(field "$pline" right)"
pb="$(field "$pline" bottom)"
say "    面板 rect：x=${px:-?} y=${py:-?} right=${pr:-?} bottom=${pb:-?}，GUI=${GUI:-?}"
if [ -n "$GUI_W" ] && [ -n "$px" ] && [ "$px" -eq "$px" ] 2>/dev/null \
        && [ "$px" -ge 0 ] && [ "$py" -ge 0 ] \
        && [ "$pr" -le "$GUI_W" ] && [ "$pb" -le "$GUI_H" ]; then
    ok "面板在 GUI 画面内" "x=$px y=$py right=$pr bottom=$pb ∈ [0,0]-[$GUI_W,$GUI_H]" "整条 rect 不出界"
else
    bad "面板在 GUI 画面内" "x=${px:-?} y=${py:-?} right=${pr:-?} bottom=${pb:-?}" "0<=x,y 且 right<=$GUI_W、bottom<=$GUI_H"
fi
say ""

# ---------------------------------------------------------------- 6. 发送与关闭不重叠
say "---- 断言 5：#ya-send 与 #ya-close 互不重叠 ----"
sline="$(rect_line "#ya-send")"
cline="$(rect_line "#ya-close")"
sx="$(field "$sline" x)"; sy="$(field "$sline" y)"; sw="$(field "$sline" w)"; sh="$(field "$sline" h)"
cx="$(field "$cline" x)"; cy="$(field "$cline" y)"; cw="$(field "$cline" w)"; ch="$(field "$cline" h)"
say "    #ya-send rect：x=${sx:-?} y=${sy:-?} w=${sw:-?} h=${sh:-?}"
say "    #ya-close rect：x=${cx:-?} y=${cy:-?} w=${cw:-?} h=${ch:-?}"
if [ -n "$sx" ] && [ -n "$cx" ] \
        && [ "$((sx + sw))" -gt "$cx" ] && [ "$((cx + cw))" -gt "$sx" ] \
        && [ "$((sy + sh))" -gt "$cy" ] && [ "$((cy + ch))" -gt "$sy" ]; then
    bad "send/close 不重叠" "两个矩形相交" "并集不交叠"
else
    ok "send/close 不重叠" "x 区间 [$sx,$((sx + sw))] vs [$cx,$((cx + cw))]" "并集不交叠"
fi
say ""

# ---------------------------------------------------------------- 7. 气泡与工具块
say "---- 断言 6：玩家/AI 双侧气泡与工具块（uibubbles）----"
BLINE="$(printf '%s' "$BLOCK" | grep -a 'uibubbles doc=yumoai/ai/chat-screen.html' | tail -1)"
if [ -z "$BLINE" ]; then
    bad "气泡探针在场" "最后一次 uirects 里没有 uibubbles 行" "uibubbles doc=yumoai/ai/chat-screen.html"
else
    say "    探针原文：$BLINE"
    bnum() {
        printf '%s' "$BLINE" | grep -oE "[ ]$1=[0-9]+" | head -1 | cut -d= -f2
    }
    rows="$(bnum rows)"; self="$(bnum self)"; other="$(bnum other)"
    bubbles="$(bnum bubbles)"; tools="$(bnum tools)"
    num "消息行数 rows" "${rows:-0}" 3
    num "玩家消息行 self" "${self:-0}" 0
    num "AI 消息行 other" "${other:-0}" 0
    num "工具块 tools" "${tools:-0}" 0
    # 示例对话固定两条玩家 + 两条 AI：AI 也必须有气泡，不能再是裸文本。
    eq "气泡数 = 消息行数（两侧都有气泡）" "${bubbles:-（空）}" "${rows:-（空）}"

    bfield() {
        printf '%s' "$BLINE" | grep -oE "[ ]$1=[^ ]+" | head -1 | cut -d= -f2-
    }
    # 矩形字段是 x,y,w,h；none 表示元素不在场，cut 出来是 none，下面 num 会判红。
    ai="$(bfield aiBubble)"; pl="$(bfield playerBubble)"; tb="$(bfield toolBlock)"
    say "    玩家气泡 rect：${pl}（x,y,w,h）"
    say "    AI 气泡 rect：${ai}（x,y,w,h）"
    say "    工具块 rect：${tb}（x,y,w,h）"
    num "玩家气泡宽" "$(printf '%s' "$pl" | cut -d, -f3)" 0
    num "玩家气泡高" "$(printf '%s' "$pl" | cut -d, -f4)" 0
    num "AI 气泡宽" "$(printf '%s' "$ai" | cut -d, -f3)" 0
    num "AI 气泡高" "$(printf '%s' "$ai" | cut -d, -f4)" 0
    num "工具块宽" "$(printf '%s' "$tb" | cut -d, -f3)" 0
    num "工具块高" "$(printf '%s' "$tb" | cut -d, -f4)" 0
    eq "气泡都在日志区内（无横向裁切）" "$(bfield insideLog)" "true"
    eq "工具块都在日志区内" "$(bfield toolInside)" "true"

    # G-AICORE-65：上面两条只量「元素矩形」没出日志区，量不到「气泡里的字有没有跑出气泡」。
    # 文字出界时气泡盒子是被 max-width 收住的，矩形照样 insideLog=true，所以必须单独判文字行宽。
    eq "气泡内文字没出界（文字行宽 ≤ 气泡内容宽）" "$(bfield textInside)" "true"
    eq "气泡内文字没被高度裁掉（折出来的行都画得下）" "$(bfield noClip)" "true"
    eq "工具块文字没出界" "$(bfield toolTextInside)" "true"
    say "    最宽处读数 worstText：$(bfield worstText)"
fi
say ""

# ---------------------------------------------------------------- 8. 输入条焦点态
say "---- 断言 7：输入条焦点圈（uifocus，G-AICORE-67 / 圈宽 1px，G-AICORE-68）----"
# 绿框是 Ore 主题 `.ore-theme .form-input:focus`（ore.css:462-467）画在输入框自己身上的 2px 直角
# outline。改法是输入框 outline:none + 焦点圈改画在有 16px 圆角的胶囊 .ya-input-row:focus-within 上。
# 这几条判的是**运行时算出来的样式**（Box.Outline / Box.SideBorder / Box.getCalculatedRadii），
# 不是 CSS 文本：伪类到底命中没有、圈有没有跟着圆角，只有探针读得到。
FLINE="$(printf '%s' "$BLOCK" | grep -a 'uifocus doc=yumoai/ai/chat-screen.html' | tail -1)"
gtf() { if awk -v a="$2" -v b="$3" 'BEGIN{exit !(a+0 > b+0)}'; then ok "$1" "$2" "> $3"; else bad "$1" "${2:-（空）}" "> $3"; fi; }
if [ -z "$FLINE" ]; then
    bad "焦点探针在场" "最后一次 uirects 里没有 uifocus 行" "uifocus doc=yumoai/ai/chat-screen.html"
else
    say "    探针原文：$FLINE"
    ffield() {
        printf '%s' "$FLINE" | grep -oE "[ ]$1=[^ ]+" | head -1 | cut -d= -f2-
    }
    # 取样前提：拍图那一刻焦点就在输入框上（不然量到的是失焦态，红得有道理）。
    eq "取样时焦点在输入框上" "$(ffield focused)" "ya-input"
    # 主题的直角绿框：宽度必须是 0。
    eq "输入框自己不画 outline（主题直角绿框已关）" "$(ffield inputOutlineW)" "0.0"
    # 新焦点圈：宽度 > 0 才说明 :focus-within 真的命中了；颜色是强调色 #5aa9ff（ARGB #FF5AA9FF）。
    gtf "胶囊上的焦点圈有宽度（:focus-within 命中）" "$(ffield rowOutlineW)" 0
    # 圈宽的历史读数一起打出来：2px 那版探针读 2.0（run 48397302394），收细到 1px 后读 1.0。
    # 阈值没动（>0），这条只是把「到底多宽」留在产物里，避免下次翻不到改前值。
    say "    焦点圈宽度：2px 版 rowOutlineW=2.0 → 1px 版应 1.0，本行实得=$(ffield rowOutlineW)"
    eq "焦点圈颜色是我们的强调色" "$(ffield rowOutlineColor)" "#FF5AA9FF"
    eq "焦点圈不偏移（贴着胶囊外缘）" "$(ffield rowOutlineOffset)" "0.0"
    # 圈画在胶囊上、胶囊有 16px 圆角：矩形圆角读出来必须明显大于 0，直角（0）说明圈还是方的。
    # 实测是 14.5 不是 16 —— AUI 按 CSS 的规则对圆角做了等比收缩（Box.calculateRadii 里
    # 上下两个 16px 垂直半径加起来 32 > 胶囊高 29，缩放系数 29/32，16×0.90625=14.5），
    # 与浏览器口径一致，所以判据取「> 10」而不是精确 16；胶囊高度一变这个值也会跟着变。
    gtf "焦点圈跟着胶囊圆角（左上半径 > 10）" "$(ffield rowRadius | cut -d, -f1)" 10
fi
say ""

# ---------------------------------------------------------------- 9. 焦点圈四条边逐边数像素
say "---- 断言 8：焦点圈四条边都在（截图逐边数像素，G-AICORE-67）----"
# 唯一一处读像素的断言，理由：圈宽从 2px 收到 1px 之后，「某条边被浮点舍掉」这种缺陷
# 运行时几何里看不出来（Box.Outline 四边共用同一个宽度，读出来永远是 1.0），只能到图上数。
# 生成 outline 的网格是「四条直边 + 四个圆角」（Graph.addComplexRoundedBorder），1px 在
# guiScale=2 下占 2 个设备像素，理论上丢不了；这里是把「理论上」变成读数。
# 数法与取样窗口在 outline_edges.py 顶部写清；胶囊是药丸形，左右两条直边长度为 0，
# 所以左右两边按整条边（含圆角弧）数，不然左右恒为 0、判不出东西。
EDGE_PY="${HERE}/outline_edges.py"
EDGE_SHOT="${VB_SHOT_DIR}/chat-panel.png"
# python3 优先（ubuntu runner 自带），本机 Git Bash 上 python3 常是商店占位符（能 --version 失败），
# 要真的能跑一段代码才算数，退到 python。
PY_BIN=""
for cand in python3 python; do
    if command -v "$cand" >/dev/null 2>&1 && "$cand" -c 'import sys' >/dev/null 2>&1; then
        PY_BIN="$cand"
        break
    fi
done
if [ -z "${FLINE:-}" ]; then
    bad "焦点圈逐边像素" "没有 uifocus 行，取不到胶囊 rect" "uifocus 行在场"
elif [ ! -f "$EDGE_PY" ]; then
    bad "焦点圈逐边像素" "缺 $EDGE_PY" "脚本随场景一起进仓库"
elif [ ! -f "$EDGE_SHOT" ]; then
    bad "焦点圈逐边像素" "缺 $EDGE_SHOT" "截图在场"
elif [ -z "$PY_BIN" ]; then
    bad "焦点圈逐边像素" "找不到能用的 python3/python" "环境带 python3（ubuntu runner 自带）"
else
    # Windows 上（本机复跑）$HERE 是 /c/... 形式，原生 python.exe 认不出来，转成 C:\...；
    # CI 的 Linux 没有 cygpath，保持原样。
    EDGE_PY_ARG="$EDGE_PY"
    EDGE_SHOT_ARG="$EDGE_SHOT"
    if command -v cygpath >/dev/null 2>&1; then
        EDGE_PY_ARG="$(cygpath -w "$EDGE_PY")"
        EDGE_SHOT_ARG="$(cygpath -w "$EDGE_SHOT")"
    fi
    EDGE_OUT="$("$PY_BIN" "$EDGE_PY_ARG" "$EDGE_SHOT_ARG" --rect "$(ffield rowRect)" --scale "${SCALE:-2}" --color '#5aa9ff' 2>&1)"
    EDGE_RC=$?
    say "    读数：${EDGE_OUT}"
    if [ "$EDGE_RC" -ne 0 ] && ! printf '%s' "$EDGE_OUT" | grep -q '^outline_edges '; then
        bad "焦点圈逐边像素" "脚本跑挂（rc=$EDGE_RC）：${EDGE_OUT}" "打印 outline_edges 行"
    else
        num "焦点圈上边有像素" "$(field "$EDGE_OUT" top)" 0
        num "焦点圈下边有像素" "$(field "$EDGE_OUT" bottom)" 0
        num "焦点圈左边有像素" "$(field "$EDGE_OUT" left)" 0
        num "焦点圈右边有像素" "$(field "$EDGE_OUT" right)" 0
    fi
fi
say ""

# ---------------------------------------------------------------- 软判据（只记录）
say "---- 软判据（只记录，不改 verdict）----"
STATS="${VB_OUT_DIR}/png-stats.txt"
if [ -f "$STATS" ]; then
    nb="$(grep -a 'chat-panel.png' "$STATS" | sed -n 's/.*nonblack=\([0-9.]*\).*/\1/p' | head -1)"
    soft "截图非黑比例 nonblack_ratio" "${nb:-（统计里没有 chat-panel.png）}"
else
    soft "截图非黑比例 nonblack_ratio" "没有 png-stats.txt"
fi
pw="$(field "$pline" w)"
ph="$(field "$pline" h)"
if [ -n "$pw" ] && [ -n "$GUI_W" ] && [ "$pw" -gt 0 ] 2>/dev/null && [ "$((GUI_W * GUI_H))" -gt 0 ] 2>/dev/null; then
    pct="$(awk -v a="$pw" -v b="$ph" -v w="$GUI_W" -v h="$GUI_H" 'BEGIN{printf "%.1f%%", 100.0*a*b/(w*h)}')"
    soft "面板占屏比例" "$pct（${pw}x${ph} / ${GUI_W}x${GUI_H}）"
else
    soft "面板占屏比例" "面板 rect 读不到"
fi
say ""

# ---------------------------------------------------------------- 判红时贴上下文
if [ "$VERDICT" -ne 0 ]; then
    say "==== 判红，附客户端日志尾部 40 行（找 uirects / 界面 / 异常）===="
    printf '%s\n' "$LOG_TEXT" | tail -40 | sed 's/^/    /' | tee -a "$RESULT"
    say ""
fi

say "verdict=$VERDICT"
[ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
exit "$VERDICT"
