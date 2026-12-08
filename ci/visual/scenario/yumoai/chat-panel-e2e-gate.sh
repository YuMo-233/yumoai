#!/usr/bin/env bash
# 判据：对话面板 + 真 LLM 引擎（gate_script = ci/visual/scenario/yumoai/chat-panel-e2e-gate.sh）
#
# 三条硬判据（都不写死模型文案，0.5B 小模型回复不稳定，写死必红）：
#   1. 真引擎起来过：客户端日志有 `[yumoai-ai] 引擎就绪，端口 N`，且启动行里带着产品自己拼的
#      命令行（-m 模型 -a 别名 --api-key …）；
#   2. 面板里发了 3 句话，每句都拿到非空回复：日志里 3 条 `[yumoai-ai] 本轮回复 N 字（截断=…）`，
#      且每条 N > 0（这条日志只在回复真写进历史时打，空回复不会打）。
#   3. 面板没崩、布局没超视口：/yumoai uirects 的矩形断言（结构判据与 chat-panel-gate.sh 同一套）。
#
# 退出码：0 = 全绿；1 = 至少一条硬判据挂（`conclusion=success` 不能当门禁绿，看这里的 verdict）。
# 软判据（截图非黑比例）只打印，不参与 verdict。
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

RESULT="${VB_OUT_DIR}/gate-chat-panel-e2e.txt"
CHAT_DOC="doc=yumoai/ai/chat-screen.html"
SCENE_TXT="${VB_OUT_DIR}/scene.txt"
PHASE_TXT="${VB_OUT_DIR}/phase-timing.tsv"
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
# 要求「实得 > 阈值」：num <名字> <实得> <阈值>
num() {
    if [ -n "$2" ] && [ "$2" -gt "$3" ] 2>/dev/null; then
        ok "$1" "$2" "> $3"
    else
        bad "$1" "${2:-（空）}" "> $3"
    fi
}

say "== 真引擎对话面板门禁（读日志断言，不写死文案、不读像素）=="
say "日志：$LOG"
say "场景：$SCENE_TXT"

# 读场景脚本留下的 kv。
scene_kv() {
    sed -n "s/^$1=//p" "$SCENE_TXT" 2>/dev/null | tail -1
}

# 客户端日志在云端是 UTF-8；本机 Windows 上 log4j 可能写 GBK，读不出来再按 GBK 解一次。
log_text() {
    if iconv -f UTF-8 -t UTF-8 "$LOG" >/dev/null 2>&1; then
        iconv -f UTF-8 -t UTF-8 "$LOG"
    else
        iconv -f GBK -t UTF-8 "$LOG"
    fi
}

if [ ! -f "$LOG" ]; then
    bad "客户端日志存在" "缺失" "$LOG"
    say ""
    say "verdict=$VERDICT"
    [ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
    exit "$VERDICT"
fi
LOG_TEXT="$(log_text)"

say ""
say "---- 分段耗时（场景脚本落的 phase-timing.tsv）----"
if [ -f "$PHASE_TXT" ]; then
    # 打印「阶段名 + 距场景开始的毫秒数」，段与段的差值就是该段耗时。
    cut -f1,3 "$PHASE_TXT" | sed 's/\t/  /' | sed 's/^/    /' | tee -a "$RESULT"
else
    say "    没有 phase-timing.tsv"
fi

# ---------------------------------------------------------------- 1. 真引擎起来过
say ""
say "---- 断言 1：真 LLM 引擎在云端起过（LOCAL 分支，走模组自己的 waitHealthy + selfCheck）----"
ENGINE_READY_LINE="$(printf '%s\n' "$LOG_TEXT" | grep -aF '[yumoai-ai] 引擎就绪，端口' | tail -1)"
ENGINE_START_LINE="$(printf '%s\n' "$LOG_TEXT" | grep -aF '[yumoai-ai] 启动引擎：' | tail -1)"
ENGINE_PORT="$(printf '%s' "$ENGINE_READY_LINE" | grep -oE '端口 [0-9]+' | cut -d' ' -f2)"
if [ -n "$ENGINE_READY_LINE" ]; then
    ok "引擎就绪日志" "$ENGINE_READY_LINE" "至少一条 [yumoai-ai] 引擎就绪，端口 N"
else
    bad "引擎就绪日志" "日志里没有 [yumoai-ai] 引擎就绪，端口" "至少一条 [yumoai-ai] 引擎就绪，端口 N"
fi
# 注意：模式以 - 开头，必须用 -e 交过去，否则 grep 会把 "-m " 当成自己的选项。
if [ -n "$ENGINE_START_LINE" ] && printf '%s' "$ENGINE_START_LINE" | grep -aqF -e '-m ' \
        && printf '%s' "$ENGINE_START_LINE" | grep -aqF -e '--api-key'; then
    ok "启动命令行带模型与密钥" "$ENGINE_START_LINE" "含 -m 模型与 --api-key"
else
    bad "启动命令行带模型与密钥" "${ENGINE_START_LINE:-（没有启动行）}" "含 -m 模型与 --api-key"
fi
if [ -n "$ENGINE_PORT" ]; then
    num "引擎端口可解析" "$ENGINE_PORT" 1024
else
    bad "引擎端口可解析" "（端口读不到）" "> 1024"
fi
# 引擎就绪之后不许再出现启动失败与服务端错误——出现了说明引擎实际上没撑住对话。
engine_bad="$(printf '%s\n' "$LOG_TEXT" | grep -aF '[yumoai-ai] 启动引擎失败' | tail -1)"
srv_bad="$(printf '%s\n' "$LOG_TEXT" | grep -aF '[yumoai-ai] 服务端返回错误' | tail -1)"
if [ -n "$engine_bad" ]; then
    bad "无启动失败日志" "$engine_bad" "没有 [yumoai-ai] 启动引擎失败"
else
    ok "无启动失败日志" "（无）" "没有 [yumoai-ai] 启动引擎失败"
fi
if [ -n "$srv_bad" ]; then
    bad "无服务端错误日志" "$srv_bad" "没有 [yumoai-ai] 服务端返回错误"
else
    ok "无服务端错误日志" "（无）" "没有 [yumoai-ai] 服务端返回错误"
fi
# 场景脚本自己的产物：引擎文件与模型确实摆到位了。
if [ -n "$(scene_kv engine_exe)" ] && [ -n "$(scene_kv model_bytes)" ] \
        && [ "$(scene_kv model_bytes)" -gt 100000000 ] 2>/dev/null; then
    ok "引擎与模型摆位" "$(scene_kv engine_exe)（模型 $(scene_kv model_bytes) 字节）" "摆好 llama-server + >100MB gguf"
else
    bad "引擎与模型摆位" "engine_exe=$(scene_kv engine_exe) model_bytes=$(scene_kv model_bytes)" "摆好 llama-server + >100MB gguf"
fi

# ---------------------------------------------------------------- 2. 非空回复
say ""
say "---- 断言 2：3 轮对话各拿到一条非空回复（不写死文案）----"
REPLY_LINES="$(printf '%s\n' "$LOG_TEXT" | grep -aF '[yumoai-ai] 本轮回复' )"
REPLY_COUNT="$(printf '%s\n' "$REPLY_LINES" | grep -c . )"
say "    回复完成日志原文（$REPLY_COUNT 条）："
printf '%s\n' "$REPLY_LINES" | sed 's/^/      /' | tee -a "$RESULT"
if [ "${REPLY_COUNT:-0}" -ge 3 ] 2>/dev/null; then
    ok "回复完成日志条数" "$REPLY_COUNT" ">= 3"
else
    bad "回复完成日志条数" "${REPLY_COUNT:-0}" ">= 3"
fi
ZERO_COUNT=0
while IFS= read -r line; do
    [ -z "$line" ] && continue
    chars="$(printf '%s' "$line" | sed -n 's/.*本轮回复 \([0-9][0-9]*\) 字.*/\1/p')"
    if [ -n "$chars" ] && [ "$chars" -gt 0 ] 2>/dev/null; then
        :
    else
        ZERO_COUNT=$((ZERO_COUNT + 1))
    fi
done <<EOF
$REPLY_LINES
EOF
if [ "$ZERO_COUNT" -eq 0 ]; then
    ok "每条回复非空（字长>0）" "全部 $REPLY_COUNT 条都 >0 字" "每条 > 0"
else
    bad "每条回复非空（字长>0）" "$ZERO_COUNT 条为空或读不到" "每条 > 0"
fi
for n in 1 2 3; do
    chars="$(scene_kv "reply_chars_$n")"
    if [ -n "$chars" ] && [ "$chars" -gt 0 ] 2>/dev/null; then
        ok "第 $n 轮回复字数" "$chars 字" "> 0"
    else
        bad "第 $n 轮回复字数" "${chars:-timeout}" "> 0"
    fi
done

# ---------------------------------------------------------------- 3. 面板没崩、布局没超视口
say ""
say "---- 断言 3：面板没崩、布局没超视口（同 chat-panel-gate.sh 的结构判据）----"
# 一次 uirects 会依次 dump 五个页面，头部那行 `uirects window=` 只在该次 dump 开头打一条。
# 「最后一条头部之后」就是最后一次 dump 的全部内容，避开早期 dump 与旧状态的残留。
BLOCK="$(printf '%s\n' "$LOG_TEXT" | awk '/\[yumoai-ai\] uirects window=/{buf=""} {buf=buf $0 "\n"} END{printf "%s", buf}')"
HEADER="$(printf '%s' "$BLOCK" | grep -a 'uirects window=' | tail -1)"

say "    探针原文（最后一次 uirects 里聊天页面的矩形）："
printf '%s\n' "$BLOCK" | grep -a "${CHAT_DOC}" | sed 's/^/      /' | tee -a "$RESULT"

if [ -n "$HEADER" ]; then
    ok "探针块存在" "$HEADER" "至少一条 uirects window="
else
    bad "探针块存在" "日志里没有 uirects 行" "至少一条 uirects window="
fi

# 面板还在打开状态：场景脚本在三轮对话之后又读了一次 screen/state。
screen_after="$(scene_kv screen_after)"
if [ -n "$screen_after" ] && printf '%s' "$screen_after" | grep -aq 'ChatScreen'; then
    ok "三轮对话后面板仍开着" "$screen_after" "含 ChatScreen"
else
    bad "三轮对话后面板仍开着" "${screen_after:-（没有这条读数）}" "含 ChatScreen"
fi

# 取某个选择器在聊天页面上的 rect 行（要求 sel= 后面紧跟 x=/state=，避免串到复合选择器行）。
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

WIN="$(printf '%s' "$HEADER" | grep -oE 'window=[0-9]+x[0-9]+' | head -1 | cut -d= -f2)"
SCALE="$(printf '%s' "$HEADER" | grep -oE 'guiScale=[0-9]+' | head -1 | cut -d= -f2)"
GUI="$(printf '%s' "$HEADER" | grep -oE ' gui=[0-9]+x[0-9]+' | head -1 | sed 's/^ gui=//')"
GUI_W="${GUI%%x*}"
GUI_H="${GUI##*x}"
info "探针头" "window=${WIN:-?} guiScale=${SCALE:-?} gui=${GUI:-?}"

SELS=(".ya-panel" "#ya-log" "#ya-status" ".ya-input-row" "#ya-input" "#ya-send" "#ya-close")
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

SIZED=(".ya-panel" "#ya-log" "#ya-input" "#ya-send" "#ya-close")
for sel in "${SIZED[@]}"; do
    line="$(rect_line "$sel")"
    num "尺寸 $sel（w）" "$(field "$line" w)" 0
    num "尺寸 $sel（h）" "$(field "$line" h)" 0
done

for sel in "${SIZED[@]}"; do
    line="$(rect_line "$sel")"
    eq "insideViewport $sel" "$(field "$line" insideViewport)" "true"
    if [ "$sel" = ".ya-panel" ]; then
        info "insidePanel .ya-panel（自身为参照系）" "$(field "$line" insidePanel)（期望 n/a）"
    else
        eq "insidePanel $sel" "$(field "$line" insidePanel)" "true"
    fi
done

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

# ---------------------------------------------------------------- 软判据（只记录）
say ""
say "---- 软判据（只记录，不改 verdict）----"
STATS="${VB_OUT_DIR}/png-stats.txt"
if [ -f "$STATS" ]; then
    nb="$(grep -a 'chat-panel-e2e.png' "$STATS" | sed -n 's/.*nonblack=\([0-9.]*\).*/\1/p' | head -1)"
    soft "截图非黑比例 nonblack_ratio" "${nb:-（统计里没有 chat-panel-e2e.png）}"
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

# ---------------------------------------------------------------- 判红时贴上下文
if [ "$VERDICT" -ne 0 ]; then
    say ""
    say "==== 判红，附客户端日志尾部 40 行（找引擎/对话/界面异常）===="
    printf '%s\n' "$LOG_TEXT" | tail -40 | sed 's/^/    /' | tee -a "$RESULT"
    say ""
    if [ -f "${VB_OUT_DIR}/engine-server-tail.txt" ]; then
        say "==== 引擎日志尾部（engine-server-tail.txt）===="
        cat "${VB_OUT_DIR}/engine-server-tail.txt" | sed 's/^/    /' | tee -a "$RESULT"
    fi
fi

say ""
say "verdict=$VERDICT"
[ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
exit "$VERDICT"
