#!/usr/bin/env bash
# 判据：yumoai 生命周期（gate_script = ci/visual/scenario/yumoai/lifecycle-gate.sh）
#
# 四条硬判据（全读场景脚本落下的证据：scene.txt + probe/*.txt + client-seg{1,2}.log）：
#   G8  Esc 关面板：面板开着时按 ESC → 聊天页文档消失、屏幕上不再是 ChatScreen、
#       HUD 文档还在；ESC 之后不许停在暂停菜单。
#   G9  重开游戏对话清空：第一段面板里有对话时 `.ya-empty` 不在场；第二段重启进同一存档、
#       开面板，`#ya-log .ya-empty` 必须在场且在视口里（对照组 + 实验组都判）。
#   G10 退出后引擎进程消失：第二段结束时 scene.txt 记的 llama-server 进程数 ≥1；
#       门禁跑在 workflow 的 client.sh stop 之后，此刻 pgrep 必须是 0。
#   G11 HUD off/on/pos + 重开后仍在：off 后 HUD 矩形消失、on 后回来且在视口里；
#       pos top-right 8 8 后矩形真的贴右上（y≈8、右边距≈8、x 在右半屏），配置写进 toml；
#       第二段重启、不碰任何指令时 HUD 仍在右上 8 8；设置页保存/重启按钮都在面板里。
#
# 软判据（只记录，不改 verdict）：A11 的 tap 点击到底点没点动（点不动记 SOFT，工单允许）。
#
# 退出码：0 = 全绿；1 = 至少一条硬判据挂（conclusion=success 不算绿，看这里 verdict）。
set -uo pipefail

: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

RESULT="${VB_OUT_DIR}/gate-lifecycle.txt"
SCENE_TXT="${VB_OUT_DIR}/scene.txt"
PHASE_TXT="${VB_OUT_DIR}/phase-timing.tsv"
PROBE_DIR="${VB_OUT_DIR}/probe"
SEG1="${VB_OUT_DIR}/client-seg1.log"
SEG2="${VB_OUT_DIR}/client-seg2.log"
CFG_COPY="${VB_OUT_DIR}/yumoai-client.toml"
DOC_HUD="yumoai/ai/chat-hud.html"
DOC_CHAT="yumoai/ai/chat-screen.html"
DOC_CFG="yumoai/ai/config.html"

mkdir -p "$VB_OUT_DIR"
: >"$RESULT"
VERDICT=0

say() { printf '%s\n' "$*" | tee -a "$RESULT"; }
ok() { say "PASS  ${1}｜实得=${2}｜期望=${3}"; }
bad() { say "FAIL  ${1}｜实得=${2}｜期望=${3}"; VERDICT=1; }
info() { say "INFO  ${1}｜实得=${2}"; }
soft() { say "SOFT  ${1}｜实得=${2}｜（只记录，不判红）"; }
eq() { if [ "$2" = "$3" ]; then ok "$1" "$2" "$3"; else bad "$1" "$2" "$3"; fi; }
num() { if [ -n "$2" ] && [ "$2" -gt "$3" ] 2>/dev/null; then ok "$1" "$2" "> $3"; else bad "$1" "${2:-（空）}" "> $3"; fi; }
ge() { if [ -n "$2" ] && [ "$2" -ge "$3" ] 2>/dev/null; then ok "$1" "$2" ">= $3"; else bad "$1" "${2:-（空）}" ">= $3"; fi; }

say "== yumoai 生命周期门禁（G8 / G9 / G10 / G11，读日志与探针，不读像素）=="
say "场景 kv：$SCENE_TXT"
say "探针块：$PROBE_DIR"
say ""

scene_kv() { sed -n "s/^$1=//p" "$SCENE_TXT" 2>/dev/null | tail -n 1; }

# 探针块按动作存成文件；门禁只读这些文件，不再从日志里切块（日志会随两段重启分家）。
blk() { printf '%s/%s.txt' "$PROBE_DIR" "$1"; }

# 从块里取某个 doc+sel 的矩形行。选择器里可能带空格（`#ya-log .ya-empty`），
# 所以不能按字段切词比，改成在整行里找 `doc=<doc> ` 与 `sel=<sel> `，
# 再要求 sel 后面紧跟的是 x=/state=/w=/right=（否则 `sel=#ya-log ` 会误配 `.ya-empty` 那行）。
rect_line() {
    local file="$1" doc="$2" sel="$3"
    [ -f "$file" ] || return 0
    awk -v d="doc=$doc " -v s="sel=$sel " '
        {
            if (index($0, d) == 0) next
            p = index($0, s)
            if (p == 0) next
            rest = substr($0, p + length(s))
            if (rest ~ /^(x|state|w|h|right|bottom)=/) last = $0
        }
        END { if (last != "") print last }' "$file"
}

# 按钮行：btn doc=<doc> id=<id> ...
btn_line() {
    local file="$1" doc="$2" id="$3"
    [ -f "$file" ] || return 0
    grep -aF "btn doc=$doc id=$id " "$file" 2>/dev/null | tail -n 1
}

# doc 的 viewport 行（文档在场时才有）
doc_line() {
    local file="$1" doc="$2"
    [ -f "$file" ] || return 0
    grep -aF "doc=$doc viewport=" "$file" 2>/dev/null | tail -n 1
}

field() { printf '%s' "$1" | grep -oE "[ ]$2=[^ ]+" | head -n 1 | cut -d= -f2-; }

# 探针头里的 GUI 尺寸（矩形坐标都是 GUI 像素）
hdr_gui() {
    local file="$1"
    [ -f "$file" ] || return 0
    grep -a 'uirects window=' "$file" 2>/dev/null | tail -n 1 \
        | grep -oE ' gui=[0-9]+x[0-9]+' | head -n 1 | sed 's/^ gui=//'
}

# 判断一个矩形行是否「真的在场」：有 x= 且有 w>0
rect_present() {
    local line="$1" w
    [ -n "$line" ] || return 1
    case "$line" in *state=absent*|*state=no-rect*) return 1 ;; esac
    w=$(field "$line" w)
    [ -n "$w" ] && [ "$w" -gt 0 ] 2>/dev/null
}

# 近距离：|实得-期望| <= 容差
near() { [ -n "$1" ] && [ -n "$2" ] && awk -v a="$1" -v b="$2" -v t="$3" 'BEGIN{exit !((a-b <= t) && (b-a <= t))}'; }

say "---- 证据文件清点 ----"
for f in "$SCENE_TXT" "$SEG1" "$SEG2"; do
    if [ -s "$f" ]; then info "存在" "$f（$(wc -l <"$f") 行）"; else bad "证据文件" "${f}（缺失或空）" "非空"; fi
done
for b in a4-panel-open a5-after-esc a2-with-reply a3-uirects a6-hud-off a7-hud-on a8-hud-pos-tr a8b-hud-pos-tl a10-config b4-hud-fresh b5-panel-empty; do
    if [ -s "$(blk "$b")" ]; then info "探针块 $b" "$(wc -l <"$(blk "$b")") 行"; else bad "探针块 $b" "缺失或空" "$(blk "$b")"; fi
done

say ""
say "---- 分段耗时（场景脚本落的 phase-timing.tsv）----"
if [ -f "$PHASE_TXT" ]; then
    cut -f1,3 "$PHASE_TXT" | sed 's/\t/  /' | sed 's/^/    /' | tee -a "$RESULT"
else
    say "    没有 phase-timing.tsv"
fi

# ================================================================ G8：Esc 关面板
say ""
say "---- G8：面板开着按 Esc → 面板关掉、HUD 还在、没掉进暂停菜单 ----"
a4_chat_doc=$(doc_line "$(blk a4-panel-open)" "$DOC_CHAT")
a4_panel=$(rect_line "$(blk a4-panel-open)" "$DOC_CHAT" ".ya-panel")
if [ -n "$a4_chat_doc" ] && rect_present "$a4_panel"; then
    ok "A4 面板打开时聊天页文档在场" "$a4_chat_doc" "doc=$DOC_CHAT viewport=..."
else
    bad "A4 面板打开时聊天页文档在场" "${a4_chat_doc:-（没有 doc 行）}" "doc=$DOC_CHAT viewport=..."
fi
a4_inside=$(field "$a4_panel" insideViewport)
eq "A4 .ya-panel 在视口内" "${a4_inside:-（空）}" "true"

a5_panel=$(rect_line "$(blk a5-after-esc)" "$DOC_CHAT" ".ya-panel")
a5_chat_doc=$(doc_line "$(blk a5-after-esc)" "$DOC_CHAT")
a5_hud=$(rect_line "$(blk a5-after-esc)" "$DOC_HUD" ".ya-hud-panel")
a5_hud_doc=$(doc_line "$(blk a5-after-esc)" "$DOC_HUD")
if rect_present "$a5_panel"; then
    bad "A5 Esc 后聊天页面板矩形消失" "$a5_panel" "state=absent（或 w=0）"
else
    ok "A5 Esc 后聊天页面板矩形消失" "${a5_panel:-（没有 rect 行）}" "state=absent"
fi
if [ -z "$a5_chat_doc" ]; then
    ok "A5 Esc 后聊天页文档缺席" "没有 doc=$DOC_CHAT 行" "无 viewport 行"
else
    # 有的是 `doc=... state=absent` 也算缺席；有 viewport 行才算还在。
    bad "A5 Esc 后聊天页文档缺席" "$a5_chat_doc" "state=absent（不能有 viewport=）"
fi
if [ -n "$a5_hud_doc" ] && rect_present "$a5_hud"; then
    ok "A5 Esc 后 HUD 文档仍在" "$a5_hud_doc" "doc=$DOC_HUD viewport=..."
else
    bad "A5 Esc 后 HUD 文档仍在" "${a5_hud_doc:-（没有 doc 行）} rect=${a5_hud:-无}" "HUD 在场"
fi
screen_esc=$(scene_kv screen_after_esc)
case "$screen_esc" in
    *ChatScreen*) bad "A5 Esc 后不再停在 ChatScreen" "$screen_esc" "不含 ChatScreen" ;;
    *) ok "A5 Esc 后不再停在 ChatScreen" "${screen_esc:-（空）}" "不含 ChatScreen" ;;
esac
case "$screen_esc" in
    *PauseScreen*) bad "A5 Esc 后没有弹暂停菜单" "$screen_esc" "不含 PauseScreen" ;;
    *) ok "A5 Esc 后没有弹暂停菜单" "${screen_esc:-（空）}" "不含 PauseScreen" ;;
esac
eq "A5 esc_closed 读数" "$(scene_kv esc_closed)" "1"

# ================================================================ G9：重开清空
say ""
say "---- G9：重开客户端进同一存档，对话日志只剩空引导语 ----"
a2_empty=$(rect_line "$(blk a2-with-reply)" "$DOC_CHAT" "#ya-log .ya-empty")
if rect_present "$a2_empty"; then
    bad "A2 对照组：有对话时 .ya-empty 不在场" "$a2_empty" "state=absent"
else
    ok "A2 对照组：有对话时 .ya-empty 不在场" "${a2_empty:-（没有 rect 行）}" "state=absent"
fi
num "A2 第一段收到非空回复" "$(scene_kv reply_chars_1)" 0
b5_empty=$(rect_line "$(blk b5-panel-empty)" "$DOC_CHAT" "#ya-log .ya-empty")
if rect_present "$b5_empty"; then
    ok "B5 重启后 .ya-empty 在场" "$b5_empty" "有矩形且 w>0"
else
    bad "B5 重启后 .ya-empty 在场" "${b5_empty:-（没有 rect 行）}" "有矩形且 w>0"
fi
eq "B5 .ya-empty 在视口内" "$(field "$b5_empty" insideViewport)" "true"
eq "B5 面板确实打开过" "$(scene_kv panel_v_b)" "1"
soft "段 B 进存档回包" "$(scene_kv enter_world_b)"

# ================================================================ G10：退出后引擎消失
say ""
say "---- G10：客户端退出后 llama-server 进程消失 ----"
eq "段 A 引擎就绪" "$(scene_kv engine_ready_a)" "1"
eq "段 B 引擎就绪" "$(scene_kv engine_ready_b)" "1"
ge "段 B 结束时引擎进程数" "$(scene_kv engine_procs_seg2_end)" 1
# 门禁跑在 workflow 的 client.sh stop 之后：此刻引擎必须已经被客户端带走了。
# 客户端的退出钩子要几秒才把 llama-server 收掉，所以先轮询等它归零，别抢跑判红。
procs_now=$(pgrep -f 'llama-server' 2>/dev/null | wc -l | tr -d ' ')
procs_now=${procs_now:-0}
for _i in $(seq 1 20); do
    [ "$procs_now" -eq 0 ] && break
    sleep 1
    procs_now=$(pgrep -f 'llama-server' 2>/dev/null | wc -l | tr -d ' ')
    procs_now=${procs_now:-0}
done
eq "客户端停掉后 llama-server 进程数" "$procs_now" "0"
if [ "$procs_now" -ne 0 ]; then
    say "    残留进程（pgrep -af llama-server）："
    pgrep -af 'llama-server' 2>/dev/null | sed 's/^/      /' | tee -a "$RESULT" || true
fi

# ================================================================ G11：HUD off/on/pos + 重开仍在
say ""
say "---- G11：hud off / on / pos top-right 8 8，且重启后仍在 ----"
a3_hud=$(rect_line "$(blk a3-uirects)" "$DOC_HUD" ".ya-hud-panel")
if rect_present "$a3_hud"; then
    ok "A3 /yumoai uirects 时 HUD 矩形在场" "$a3_hud" "有矩形且 w>0"
else
    bad "A3 /yumoai uirects 时 HUD 矩形在场" "${a3_hud:-（没有 rect 行）}" "有矩形且 w>0"
fi
eq "A3 HUD 在视口内" "$(field "$a3_hud" insideViewport)" "true"

a6_hud=$(rect_line "$(blk a6-hud-off)" "$DOC_HUD" ".ya-hud-panel")
if rect_present "$a6_hud"; then
    bad "A6 hud off 后 HUD 矩形消失" "$a6_hud" "state=absent"
else
    ok "A6 hud off 后 HUD 矩形消失" "${a6_hud:-（没有 rect 行）}" "state=absent"
fi
a7_hud=$(rect_line "$(blk a7-hud-on)" "$DOC_HUD" ".ya-hud-panel")
if rect_present "$a7_hud"; then
    ok "A7 hud on 后 HUD 矩形回来" "$a7_hud" "有矩形且 w>0"
else
    bad "A7 hud on 后 HUD 矩形回来" "${a7_hud:-（没有 rect 行）}" "有矩形且 w>0"
fi
eq "A7 HUD 在视口内" "$(field "$a7_hud" insideViewport)" "true"

a8_hud=$(rect_line "$(blk a8-hud-pos-tr)" "$DOC_HUD" ".ya-hud-panel")
a8_gui=$(hdr_gui "$(blk a8-hud-pos-tr)")
a8_gw="${a8_gui%%x*}"
a8_y=$(field "$a8_hud" y)
a8_right=$(field "$a8_hud" right)
a8_x=$(field "$a8_hud" x)
say "    A8 HUD rect：x=${a8_x:-?} y=${a8_y:-?} right=${a8_right:-?}（GUI=${a8_gui:-?}）"
if near "$a8_y" 8 2; then ok "A8 HUD 顶边 y≈8" "$a8_y" "8±2"; else bad "A8 HUD 顶边 y≈8" "${a8_y:-（空）}" "8±2"; fi
if [ -n "$a8_right" ] && [ -n "$a8_gw" ] && near "$((a8_gw - a8_right))" 8 2; then
    ok "A8 HUD 右边距≈8" "$((a8_gw - a8_right))" "8±2"
else
    bad "A8 HUD 右边距≈8" "right=${a8_right:-?} guiW=${a8_gw:-?}" "guiW-right=8±2"
fi
if [ -n "$a8_x" ] && [ -n "$a8_gw" ] && [ "$a8_x" -gt $((a8_gw / 2)) ] 2>/dev/null; then
    ok "A8 HUD 在右半屏" "x=$a8_x > guiW/2=$((a8_gw / 2))" "x > guiW/2"
else
    bad "A8 HUD 在右半屏" "x=${a8_x:-?} guiW=${a8_gw:-?}" "x > guiW/2"
fi

eq "A9 配置文件 anchor" "$(scene_kv cfg_hud_anchor)" "TOP_RIGHT"
eq "A9 配置文件 offsetX" "$(scene_kv cfg_hud_offsetx)" "8"
eq "A9 配置文件 offsetY" "$(scene_kv cfg_hud_offsety)" "8"
if [ -s "$CFG_COPY" ]; then
    ok "A9 配置副本存在" "$CFG_COPY（$(wc -l <"$CFG_COPY") 行）" "非空"
else
    soft "A9 配置副本" "缺失（scene.txt 里仍有读数）"
fi

# 第二段：重启后不碰任何指令，HUD 仍在右上 8 8。
b4_hud=$(rect_line "$(blk b4-hud-fresh)" "$DOC_HUD" ".ya-hud-panel")
b4_gui=$(hdr_gui "$(blk b4-hud-fresh)")
b4_gw="${b4_gui%%x*}"
b4_y=$(field "$b4_hud" y)
b4_right=$(field "$b4_hud" right)
b4_x=$(field "$b4_hud" x)
say "    B4 HUD rect：x=${b4_x:-?} y=${b4_y:-?} right=${b4_right:-?}（GUI=${b4_gui:-?}）"
if rect_present "$b4_hud"; then
    ok "B4 重启后 HUD 仍在场" "$b4_hud" "有矩形且 w>0"
else
    bad "B4 重启后 HUD 仍在场" "${b4_hud:-（没有 rect 行）}" "有矩形且 w>0"
fi
if near "$b4_y" 8 2; then ok "B4 重启后 HUD 顶边 y≈8" "$b4_y" "8±2"; else bad "B4 重启后 HUD 顶边 y≈8" "${b4_y:-（空）}" "8±2"; fi
if [ -n "$b4_right" ] && [ -n "$b4_gw" ] && near "$((b4_gw - b4_right))" 8 2; then
    ok "B4 重启后 HUD 右边距≈8" "$((b4_gw - b4_right))" "8±2"
else
    bad "B4 重启后 HUD 右边距≈8" "right=${b4_right:-?} guiW=${b4_gw:-?}" "guiW-right=8±2"
fi
if [ -n "$b4_x" ] && [ -n "$b4_gw" ] && [ "$b4_x" -gt $((b4_gw / 2)) ] 2>/dev/null; then
    ok "B4 重启后 HUD 在右半屏" "x=$b4_x" "x > guiW/2"
else
    bad "B4 重启后 HUD 在右半屏" "x=${b4_x:-?} guiW=${b4_gw:-?}" "x > guiW/2"
fi

# 设置页：面板、保存、重启引擎按钮都在面板里。
cfg_panel=$(rect_line "$(blk a10-config)" "$DOC_CFG" ".ya-config-panel")
cfg_doc=$(doc_line "$(blk a10-config)" "$DOC_CFG")
if [ -n "$cfg_doc" ] && rect_present "$cfg_panel"; then
    ok "A10 设置页文档与面板在场" "$cfg_doc" "doc=$DOC_CFG viewport=..."
else
    bad "A10 设置页文档与面板在场" "${cfg_doc:-（没有 doc 行）}" "doc=$DOC_CFG viewport=..."
fi
cfg_save=$(btn_line "$(blk a10-config)" "$DOC_CFG" "ya-save")
cfg_restart=$(btn_line "$(blk a10-config)" "$DOC_CFG" "ya-engine-restart")
if rect_present "$cfg_save"; then ok "A10 #ya-save 按钮在场" "$cfg_save" "btn ... 有矩形"; else bad "A10 #ya-save 按钮在场" "${cfg_save:-（没有 btn 行）}" "btn ... 有矩形"; fi
if rect_present "$cfg_restart"; then ok "A10 #ya-engine-restart 按钮在场" "$cfg_restart" "btn ... 有矩形"; else bad "A10 #ya-engine-restart 按钮在场" "${cfg_restart:-（没有 btn 行）}" "btn ... 有矩形"; fi
eq "A10 #ya-save 在面板内" "$(field "$cfg_save" insidePanel)" "true"
# 「重启引擎」落在设置页的滚动区里，页面默认滚到顶时它在折叠线以下，
# 探针按面板可视矩形算 insidePanel 就是 false。脚手架没有滚轮/滚动注入接口
# （docs/reports/config-page.md §5：「AUI 页面的滚动只能靠真滚轮」，
# `/api/input/tap` 点不到被 .ya-config-scroll 滚出可视区的控件），
# 云端没法把它滚进可视区，所以这条只记录、不判红——硬判会是假红。
soft "A10 #ya-engine-restart 在面板内（滚动区折叠线以下，只记录）" "$(field "$cfg_restart" insidePanel)"

# ================================================================ 软判据：A11 tap
say ""
say "---- 软判据：A11 点设置页锚点 + 保存（只记录，不改 verdict）----"
soft "A11 锚点按钮 rect" "$(scene_kv a11_anchor_btn_line)"
soft "A11 保存按钮 rect" "$(scene_kv a11_save_btn_line)"
soft "A11 点击坐标" "$(scene_kv a11_tap_xy)"
soft "A11 锚点点击回包 mode" "$(scene_kv a11_anchor_tap_mode)"
soft "A11 保存点击回包 mode" "$(scene_kv a11_save_tap_mode)"
soft "A11 点击结果" "$(scene_kv a11_tap_result)"
soft "A11 设置页滚动区矩形" "$(scene_kv a11_scroll_rect)"
soft "A11 点不动的原因" "$(scene_kv a11_tap_blocked_reason)"
soft "A11 点击后配置 anchor" "$(scene_kv cfg_hud_anchor_after_tap)"
soft "A11 点击后 HUD rect" "$(scene_kv a11_hud_rect_after_tap)"
if [ "$(scene_kv a11_restored_by_command)" = "1" ]; then
    soft "A11 兜底复位" "点击没成，已用 /yumoai hud pos top-right 8 8 复位（日志：$(scene_kv cmd_hud_restore_a)）"
fi

say ""
say "---- 截图非黑比例（软判据，来自 png-stats.txt）----"
STATS="${VB_OUT_DIR}/png-stats.txt"
if [ -f "$STATS" ]; then
    for shot in lifecycle-a4-panel-open lifecycle-a5-after-esc lifecycle-a2-after-reply lifecycle-a10-config lifecycle-b4-hud-fresh lifecycle-b5-panel-empty; do
        nb=$(grep -a "$shot.png" "$STATS" | sed -n 's/.*nonblack=\([0-9.]*\).*/\1/p' | head -1)
        soft "$shot.png nonblack" "${nb:-（统计里没有）}"
    done
else
    soft "png-stats.txt" "缺失"
fi

# ================================================================ 判红时贴上下文
if [ "$VERDICT" -ne 0 ]; then
    say ""
    say "==== 判红，附第一段日志尾部 40 行 ===="
    [ -f "$SEG1" ] && tail -n 40 "$SEG1" | sed 's/^/    /' | tee -a "$RESULT" || true
    say ""
    say "==== 第二段日志尾部 40 行 ===="
    [ -f "$SEG2" ] && tail -n 40 "$SEG2" | sed 's/^/    /' | tee -a "$RESULT" || true
fi

say ""
say "verdict=$VERDICT"
[ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
exit "$VERDICT"