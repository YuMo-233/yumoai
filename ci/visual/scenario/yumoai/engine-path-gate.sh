#!/usr/bin/env bash
# 判据：引擎与模型路径可配置（gate_script = ci/visual/scenario/yumoai/engine-path-gate.sh）
#
# 读 engine-path.sh 留下的证据（每段客户端日志快照 + scene.txt 的 kv），三条硬判据：
#   E1a 相对路径 ai-link + modelFile 留空：启动行里是 .../run/ai-link/bin/llama-server.exe，
#       -m 落在 .../ai-link/models/*.gguf；引擎就绪端口 >1024；本轮回复 N>0；无启动失败/服务端错误；
#       面板矩形在视口内。
#   E1b 绝对路径 + modelFile 纯文件名：启动行里是 <run>/ai-home/bin/llama-server.exe（绝对），
#       -m 是 <run>/ai-home/models/qwen2.5-0.5b-instruct-q4_k_m.gguf（证明纯文件名也拼对）；其余同 E1a。
#   E2  不存在的目录：日志里一条「启动引擎：」都没有；有中文原因且含配置里那个目录名；
#       /api/health 仍 ok、/api/state 200、面板还能开、拍完图后客户端还活着、没有崩溃标记。
#       「未找到引擎」这段中文只进日志（探针不打印文本）：日志判据看完整原因行，
#       上屏效果交给截图人眼复核。云端 854x480 / guiScale=2 时 HUD 落 micro 形态，
#       提示行 #ya-hud-hint 按设计不画（chat.css:920），文字落在面板状态行 #ya-status 上。
#
# 退出码：0 = 全绿；1 = 至少一条硬判据挂。`conclusion=success` 不算绿，看这里的 verdict。
# 软判据（截图非黑比例）只打印，不参与 verdict。
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
: "${VB_RUN_DIR:?VB_RUN_DIR 未设置（应由 visual-shot.yml 注入）}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

RESULT="${VB_OUT_DIR}/gate-engine-path.txt"
SCENE_TXT="${VB_OUT_DIR}/scene.txt"
PHASE_TXT="${VB_OUT_DIR}/phase-timing.tsv"
STATS_TXT="${VB_OUT_DIR}/png-stats.txt"
CHAT_DOC="doc=yumoai/ai/chat-screen.html"

mkdir -p "$VB_OUT_DIR"
: >"$RESULT"
VERDICT=0

say() { printf '%s\n' "$*" | tee -a "$RESULT"; }
ok() { say "PASS  ${1}｜实得=${2}｜期望=${3}"; }
bad() { say "FAIL  ${1}｜实得=${2}｜期望=${3}"; VERDICT=1; }
info() { say "INFO  ${1}｜实得=${2}"; }
soft() { say "SOFT  ${1}｜实得=${2}｜（只记录，不判红）"; }
eq() { if [ "$2" = "$3" ]; then ok "$1" "$2" "$3"; else bad "$1" "$2" "$3"; fi; }
# 要求「实得 > 阈值」
num() {
    if [ -n "$2" ] && [ "$2" -gt "$3" ] 2>/dev/null; then
        ok "$1" "$2" "> $3"
    else
        bad "$1" "${2:-（空）}" "> $3"
    fi
}
# 要求「实得包含某子串」
has() {
    if [ -n "$2" ] && printf '%s' "$2" | grep -aqF -- "$3"; then
        ok "$1" "$2" "含 $3"
    else
        bad "$1" "${2:-（空）}" "含 $3"
    fi
}

say "== 引擎与模型路径可配置门禁（读日志 + scene.txt，不读像素判红）=="
say "场景 kv：$SCENE_TXT"

if [ ! -f "$SCENE_TXT" ]; then
    bad "scene.txt 存在" "缺失" "$SCENE_TXT"
    say ""
    say "verdict=$VERDICT"
    [ -n "${GITHUB_STEP_SUMMARY:-}" ] && cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
    exit "$VERDICT"
fi

scene_kv() { sed -n "s/^$1=//p" "$SCENE_TXT" 2>/dev/null | tail -1; }

log_text() {
    local f="$1"
    if iconv -f UTF-8 -t UTF-8 "$f" >/dev/null 2>&1; then
        iconv -f UTF-8 -t UTF-8 "$f"
    else
        iconv -f GBK -t UTF-8 "$f"
    fi
}

# 优先读快照（场景脚本停客户端之前复制的），没有就退回当段原日志。
phase_log() {
    local tag="$1"
    local snap="${VB_OUT_DIR}/client-${tag}-snapshot.log"
    local raw="${VB_OUT_DIR}/client-${tag}.log"
    if [ -f "$snap" ]; then printf '%s' "$snap"; return 0; fi
    if [ -f "$raw" ]; then printf '%s' "$raw"; return 0; fi
    printf '%s' ""
}

say ""
say "---- 分段耗时（phase-timing.tsv）----"
if [ -f "$PHASE_TXT" ]; then
    cut -f1,3 "$PHASE_TXT" | sed 's/\t/  /' | sed 's/^/    /' | tee -a "$RESULT"
else
    say "    没有 phase-timing.tsv"
fi

# 启动行里的第一个 token（= 引擎可执行文件）与 -m 后面的模型路径。
start_exe() {
    printf '%s' "$1" | sed -n 's/.*启动引擎：\([^ ]*\).*/\1/p'
}
start_model() {
    printf '%s' "$1" | sed -n 's/.* -m \([^ ]*\) .*/\1/p'
}
# 只从字符串里取出「启动引擎：」那一行
start_line_of() {
    printf '%s\n' "$1" | grep -aF '[yumoai-ai] 启动引擎：' | tail -1
}
ready_line_of() {
    printf '%s\n' "$1" | grep -aF '[yumoai-ai] 引擎就绪，端口' | tail -1
}
reply_line_of() {
    printf '%s\n' "$1" | grep -aF '[yumoai-ai] 本轮回复' | tail -1
}

# 一次 uirects 会依次 dump 多个页面，头部 `uirects window=` 只在该次 dump 开头打一条；
# 「最后一条头部之后」就是最后一次 dump 的全部内容。
probe_block() {
    printf '%s\n' "$1" | awk '/\[yumoai-ai\] uirects window=/{buf=""} {buf=buf $0 "\n"} END{printf "%s", buf}'
}
probe_header_of() {
    printf '%s' "$1" | grep -a 'uirects window=' | tail -1
}
# 取某个选择器在聊天页面上的 rect 行（sel= 后面紧跟 x=/state=，避免串到复合选择器行）。
rect_line() {
    local block="$1" sel="$2"
    printf '%s\n' "$block" | awk -v d="$CHAT_DOC" -v s="sel=$sel" '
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

# 三段共用的「对话真的通了」断言：就绪端口、非空回复、无失败、面板矩形、屏幕状态。
assert_chat_phase() {
    local tag="$1" text="$2"

    local ready port
    ready="$(ready_line_of "$text")"
    if [ -n "$ready" ]; then
        ok "${tag}：引擎就绪日志" "$ready" "至少一条 [yumoai-ai] 引擎就绪，端口 N"
    else
        bad "${tag}：引擎就绪日志" "日志里没有 引擎就绪" "至少一条 [yumoai-ai] 引擎就绪，端口 N"
    fi
    port="$(printf '%s' "$ready" | grep -oE '端口 [0-9]+' | cut -d' ' -f2)"
    if [ -n "$port" ]; then
        num "${tag}：引擎端口 >1024" "$port" 1024
    else
        bad "${tag}：引擎端口 >1024" "（端口读不到）" "> 1024"
    fi

    local reply chars
    reply="$(reply_line_of "$text")"
    if [ -n "$reply" ]; then
        ok "${tag}：回复完成日志" "$reply" "至少一条 [yumoai-ai] 本轮回复 N 字"
    else
        bad "${tag}：回复完成日志" "日志里没有 本轮回复" "至少一条 [yumoai-ai] 本轮回复 N 字"
    fi
    chars="$(printf '%s' "$reply" | sed -n 's/.*本轮回复 \([0-9][0-9]*\) 字.*/\1/p')"
    num "${tag}：回复字数" "$chars" 0
    info "${tag}：场景记录的回复字数" "$(scene_kv "${tag}.reply_chars")"

    local fail srv
    fail="$(printf '%s\n' "$text" | grep -aF '[yumoai-ai] 启动引擎失败' | tail -1)"
    if [ -n "$fail" ]; then
        bad "${tag}：无启动失败" "$fail" "没有 [yumoai-ai] 启动引擎失败"
    else
        ok "${tag}：无启动失败" "（无）" "没有 [yumoai-ai] 启动引擎失败"
    fi
    srv="$(printf '%s\n' "$text" | grep -aF '[yumoai-ai] 服务端返回错误' | tail -1)"
    if [ -n "$srv" ]; then
        bad "${tag}：无服务端错误" "$srv" "没有 [yumoai-ai] 服务端返回错误"
    else
        ok "${tag}：无服务端错误" "（无）" "没有 [yumoai-ai] 服务端返回错误"
    fi

    local block header panel_line
    block="$(probe_block "$text")"
    header="$(probe_header_of "$block")"
    if [ -n "$header" ]; then
        ok "${tag}：uirects 探针块" "$header" "至少一条 uirects window="
    else
        bad "${tag}：uirects 探针块" "日志里没有 uirects 行" "至少一条 uirects window="
    fi
    panel_line="$(rect_line "$block" ".ya-panel")"
    if [ -n "$panel_line" ]; then
        ok "${tag}：面板 .ya-panel 有矩形" "present" "state=present"
    else
        bad "${tag}：面板 .ya-panel 有矩形" "无 rect 行" "state=present"
    fi
    num "${tag}：面板宽 w" "$(field "$panel_line" w)" 0
    num "${tag}：面板高 h" "$(field "$panel_line" h)" 0
    eq "${tag}：面板在视口内" "$(field "$panel_line" insideViewport)" "true"

    has "${tag}：对话后面板仍开着" "$(scene_kv "${tag}.screen_after")" "ChatScreen"
    local alive
    alive="$(scene_kv "${tag}.client_alive")"
    eq "${tag}：对话后客户端还活着" "${alive:-（没有这条读数）}" "yes"
}

# ============================================================ E1a
say ""
say "---- E1a：相对路径 ai-link + modelFile 留空（目录联接）----"
LOG_A="$(phase_log e1a)"
if [ ! -f "$LOG_A" ]; then
    bad "E1a 客户端日志存在" "缺失" "${VB_OUT_DIR}/client-e1a.log"
else
    TEXT_A="$(log_text "$LOG_A")"
    info "E1a 日志" "$LOG_A"
    START_A="$(start_line_of "$TEXT_A")"
    if [ -n "$START_A" ]; then
        ok "E1a 启动引擎行" "$START_A" "至少一条 [yumoai-ai] 启动引擎："
    else
        bad "E1a 启动引擎行" "（没有）" "至少一条 [yumoai-ai] 启动引擎："
    fi
    EXE_A="$(start_exe "$START_A")"
    has "E1a 引擎从 ai-link 起（相对名 + 联接）" "$EXE_A" "/ai-link/bin/llama-server.exe"
    case "$EXE_A" in
        /*) ok "E1a 启动行是绝对路径" "$EXE_A" "以 / 开头" ;;
        *) bad "E1a 启动行是绝对路径" "${EXE_A:-（空）}" "以 / 开头" ;;
    esac
    MODEL_A="$(start_model "$START_A")"
    has "E1a 模型落在 ai-link/models" "$MODEL_A" "/ai-link/models/"
    has "E1a 模型是 .gguf" "$MODEL_A" ".gguf"
    assert_chat_phase e1a "$TEXT_A"
fi

# ============================================================ E1b
say ""
say "---- E1b：绝对路径 <run>/ai-home + modelFile 纯文件名 ----"
LOG_B="$(phase_log e1b)"
if [ ! -f "$LOG_B" ]; then
    bad "E1b 客户端日志存在" "缺失" "${VB_OUT_DIR}/client-e1b.log"
else
    TEXT_B="$(log_text "$LOG_B")"
    info "E1b 日志" "$LOG_B"
    START_B="$(start_line_of "$TEXT_B")"
    if [ -n "$START_B" ]; then
        ok "E1b 启动引擎行" "$START_B" "至少一条 [yumoai-ai] 启动引擎："
    else
        bad "E1b 启动引擎行" "（没有）" "至少一条 [yumoai-ai] 启动引擎："
    fi
    EXE_B="$(start_exe "$START_B")"
    eq "E1b 引擎是绝对路径 ai-home" "${EXE_B:-（空）}" "${VB_RUN_DIR}/ai-home/bin/llama-server.exe"
    MODEL_B="$(start_model "$START_B")"
    eq "E1b -m 拼出 ai-home/models 下的纯文件名" "${MODEL_B:-（空）}" \
        "${VB_RUN_DIR}/ai-home/models/qwen2.5-0.5b-instruct-q4_k_m.gguf"
    assert_chat_phase e1b "$TEXT_B"
fi

# ============================================================ E2
say ""
say "---- E2：engine.dir 指到不存在的目录（no-such-dir-xyz）----"
LOG_C="$(phase_log e2)"
if [ ! -f "$LOG_C" ]; then
    bad "E2 客户端日志存在" "缺失" "${VB_OUT_DIR}/client-e2.log"
else
    TEXT_C="$(log_text "$LOG_C")"
    info "E2 日志" "$LOG_C"
    START_N="$(printf '%s\n' "$TEXT_C" | grep -acF '[yumoai-ai] 启动引擎：' || true)"
    eq "E2 没起引擎进程（无启动引擎行）" "${START_N:-0}" "0"
    info "E2 场景记录的启动行计数" "$(scene_kv e2.engine_start_count)"

    # 中文原因有两行：doStart 自己那行带完整原因和「当前解析到 <目录>」，回调用那行只是
    # 「启动引擎失败：没找到本地模型引擎」。目录名只在完整那行里，所以分开取。
    MISS_LINE="$(printf '%s\n' "$TEXT_C" | grep -aF '没找到本地模型引擎' | tail -1)"
    if [ -n "$MISS_LINE" ]; then
        ok "E2 有中文原因日志" "$MISS_LINE" "含 没找到本地模型引擎"
    else
        bad "E2 有中文原因日志" "（没有）" "含 没找到本地模型引擎"
    fi
    DIR_LINE="$(printf '%s\n' "$TEXT_C" | grep -aF '没找到本地模型引擎' | grep -aF 'no-such-dir-xyz' | tail -1)"
    has "E2 中文原因里带着配置的目录名" "$DIR_LINE" "no-such-dir-xyz"
    eq "E2 场景等到中文原因" "$(scene_kv e2.missing_log)" "1"

    has "E2 /api/health 仍 ok" "$(scene_kv e2.health_after)" '"client":true'
    eq "E2 /api/state 仍 200" "$(scene_kv e2.state_code)" "200"
    has "E2 面板能打开" "$(scene_kv e2.screen_after)" "ChatScreen"
    eq "E2 拍图前客户端还活着" "$(scene_kv e2.client_alive)" "yes"
    eq "E2 拍图后客户端还活着" "$(scene_kv e2.client_alive_after_shot)" "yes"

    CRASH="$(printf '%s\n' "$TEXT_C" | grep -aE 'Minecraft has crashed|crash-reports/crash|OutOfMemoryError|A fatal error has been detected by the Java Runtime Environment' | tail -1)"
    if [ -n "$CRASH" ]; then
        bad "E2 无崩溃标记" "$CRASH" "没有崩溃/致命错误行"
    else
        ok "E2 无崩溃标记" "（无）" "没有崩溃/致命错误行"
    fi

    BLOCK_C="$(probe_block "$TEXT_C")"
    PANEL_C="$(rect_line "$BLOCK_C" ".ya-panel")"
    if [ -n "$PANEL_C" ]; then
        ok "E2 面板打开后有矩形" "present" "state=present"
    else
        bad "E2 面板打开后有矩形" "无 rect 行" "state=present"
    fi
    eq "E2 面板在视口内" "$(field "$PANEL_C" insideViewport)" "true"
    info "E2 HUD 面板矩形（chat-hud.html 页面在）" "$(scene_kv e2.hud_rect)"
    info "E2 HUD 提示行矩形（微形态按设计不画，0x0 属正常）" "$(scene_kv e2.hud_hint_rect)"
    info "E2 面板状态行矩形（这个尺寸下「未找到引擎」的落点）" "$(scene_kv e2.panel_status_rect)"
    info "E2 中文原因（截图人眼复核这段文字是否上屏）" "$(scene_kv e2.missing_line)"
fi

# ============================================================ 软判据：截图
say ""
say "---- 软判据：截图非黑比例（不参与 verdict）----"
say "    E1a/E1b 的非空回复除了日志，还会在面板里显示成正文；截图为人工复核留证。"
for name in engine-path-link engine-path-abs engine-path-missing; do
    line=""
    if [ -f "$STATS_TXT" ]; then
        line="$(awk -v n="== ${name}.png" '$0==n{getline; print; exit}' "$STATS_TXT")"
    fi
    if [ -n "$line" ]; then
        soft "截图 $name.png" "$line"
    else
        soft "截图 $name.png" "png-stats.txt 里没有这一张（场景没走到 / 没拍成）"
    fi
done

say ""
say "verdict=$VERDICT"
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
fi
if [ "$VERDICT" -ne 0 ]; then
    say ""
    say "---- 判红时附日志尾（各段最后 30 行）----"
    for tag in e1a e1b e2; do
        l="$(phase_log "$tag")"
        [ -f "$l" ] || continue
        say "[$tag] $l"
        tail -n 30 "$l" | sed 's/^/    /' | tee -a "$RESULT"
    done
fi
exit "$VERDICT"
