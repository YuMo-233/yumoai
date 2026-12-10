#!/usr/bin/env bash
# =============================================================================
# 场景：引擎与模型路径可配置（scene = yumoai/engine-path）
#
# 验 Item 73 在云端的两条真机取证（本机不许起 JVM，只能在这里跑）：
#   E1a 相对路径 + 非默认目录名 + 目录联接：engine.dir = "ai-link"（run/ai-link -> run/ai-home），
#       modelFile 留空（取 models/ 里第一个 .gguf），面板里真发一句话、拿到非空回复；
#   E1b 绝对路径 + modelFile 写纯文件名：engine.dir = <run>/ai-home，
#       modelFile = "qwen2.5-0.5b-instruct-q4_k_m.gguf"，其余同 E1a；
#   E2  engine.dir 指到不存在的目录：/yumoai on 必须报中文原因、不许起进程、客户端不许崩
#       （面板还能开、/api/health 还在）；关掉面板再拍一张，HUD 上的「未找到引擎」才真的画出来；
#   E3  引擎在、模型缺（dir = "nomodel"：bin 有、models 空）：同上，中文原因必须是「未找到模型」。
#
# 为什么四段挤一个场景、不拆四个：引擎与模型只下一次（23 MB 引擎 + 491 MB 模型），
# Xvfb 只起一次；四段「stop → 改 config → start」的自管重启就是 hardware.sh 已验证的写法。
# 拆开每条都要重新 build + 起客户端 + 重新下载，更贵也更脆。
#
# 关于 HUD：缺引擎/缺模型的提示只画在 HUD 那一条（YumoAiUi.hudHint() -> YumoAiRuntime.missingText()），
# 面板里没有；而且 HUD 在 ChatScreen 开着时看不见。所以 E2/E3 各拍两张：面板开着的 + Esc 关掉面板后的。
# 提示行 #ya-hud-hint 在 micro 形态下按设计 display:none（chat.css），本场景要在非 micro 窗口跑
# （dispatch 时给 window_width=1536 window_height=864 gui_scale=2），判据才拿得到它的尺寸。
#
# 判据全在 engine-path-gate.sh 里读日志 / 读 scene.txt 的 kv；本脚本只负责把状态做出来、
# 把证据留下来（每段停客户端前把当段日志快照一份，避免收尾杀进程的行混进判据）。
#
# 客户端由本脚本自管：workflow 在场景前已经起好一个，这里先把它停掉（VB_XVFB_PID= 传空保 Xvfb），
# 之后每段 stop → 改 config → start，每次 start 换一个 VB_RUN_LOG 名字（client.sh start 会清空日志）。
# 配置只能拿客户端自己生成的 yumoai-client.toml 再 sed 改值：手写的 TOML 会被加载器判
# “is not correct” 并覆盖（hardware.sh 踩过这个坑）。
#
# 环境变量（云端由 reusable workflow 注入，本地跑自己给）：
#   VB_LIB_DIR / VB_OUT_DIR / VB_RUN_DIR / VB_RUN_LOG / VB_WORLD_SEED
# =============================================================================
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

# EnginePaths 的解析优先级是「环境变量 YUMOAI_AI_HOME > 配置 engine.dir > 默认 yumoai-ai」。
# 本场景验的是配置，逃生口必须先清掉，否则配置改了也看不出来。
unset YUMOAI_AI_HOME

SEED="${VB_WORLD_SEED:-20261208}"
SHOT_DIR="${VB_SHOT_DIR:-${VB_OUT_DIR}/shots}"
STATS_PY="${VB_LIB_DIR}/png_stats.py"
RESAMPLE="${VB_OUT_DIR}/resample.tsv"
SCENE_TXT="${VB_OUT_DIR}/scene.txt"
PHASE_TXT="${VB_OUT_DIR}/phase-timing.tsv"
LOG=""                       # 每段 begin_phase 里设置
PHASE_NO=0

# 引擎与模型：与 chat-panel-e2e.sh 同一套版本（云端已实证可用），只下一次、三段共用。
LLAMA_VER="b12972"
LLAMA_TGZ_URL="https://github.com/ggml-org/llama.cpp/releases/download/${LLAMA_VER}/llama-${LLAMA_VER}-bin-ubuntu-x64.tar.gz"
MODEL_NAME="qwen2.5-0.5b-instruct-q4_k_m.gguf"
MODEL_URL="https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/${MODEL_NAME}"

# 引擎摆在 ai-home（不是默认的 yumoai-ai），再在 run/ 下放一个指向它的目录联接。
ENGINE_HOME="${VB_RUN_DIR}/ai-home"
ENGINE_BIN="${ENGINE_HOME}/bin"
ENGINE_MODELS="${ENGINE_HOME}/models"
ENGINE_LINK="${VB_RUN_DIR}/ai-link"
# E3 用：有引擎、没模型的目录（bin/ 复制过来，models/ 空着）。
NOMODEL_HOME="${VB_RUN_DIR}/nomodel"
# 下载目录留在 run/ 下不进 artifact（VB_OUT_DIR 整个会被上传）。
DL_DIR="${VB_RUN_DIR}/engine-dl"

CONFIG_DIR="${VB_RUN_DIR}/config"
CONFIG="${CONFIG_DIR}/yumoai-client.toml"

mkdir -p "$SHOT_DIR" "$VB_OUT_DIR" "$ENGINE_BIN" "$ENGINE_MODELS" "$DL_DIR" "$CONFIG_DIR"
: >"$RESAMPLE"
: >"$SCENE_TXT"
: >"$PHASE_TXT"
kv() { printf '%s=%s\n' "$1" "$2" >>"$SCENE_TXT"; }

say() { printf '[scene] %s\n' "$*"; }

# 分段计时：每步一行「名字 <绝对毫秒> <场景开始后毫秒>」。
T0=$(date +%s%3N)
mark() {
    local now
    now=$(date +%s%3N)
    printf '%s\t%s\t%s\n' "$1" "$now" "$((now - T0))" >>"$PHASE_TXT"
    say "计时 $1 = $((now - T0)) ms"
}

# 画面非黑像素比例；量不到返回空串（统计脚本失效不该把场景判死）。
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

# 拍一张非黑≥0.99 的帧：偏黑等 3 秒重拍，最多 3 次；逐次记 resample.tsv。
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

# 等某个界面出现（最多 $2 × 0.5 秒）。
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

# 带重试的下载（runner 上偶发网络抖动不该让整轮判红）。
dl() {
    local url="$1" out="$2" i
    for i in 1 2 3; do
        rm -f "$out"
        if curl -fsSL --retry 3 --retry-delay 2 --max-time 600 -o "$out" "$url"; then
            return 0
        fi
        say "下载失败（第 $i 次）：$url"
        sleep 3
    done
    return 1
}

# ---- 客户端生命周期 ----------------------------------------------------------
client_alive_probe() {
    if vb_get /api/health 2>/dev/null | grep -q '"client":true'; then echo yes; else echo no; fi
}

# 停当前客户端但保 Xvfb（VB_XVFB_PID= 传空，client.sh stop 就不杀 Xvfb）。
stop_client() {
    say "── 停当前客户端（保 Xvfb）──"
    VB_XVFB_PID= bash "$VB_LIB_DIR/client.sh" stop 2>&1 | tail -3 || true
}

# 设置本段日志名并 export 给 client.sh start（start 会清空它）。
begin_phase() {
    local tag="$1"
    PHASE_NO=$((PHASE_NO + 1))
    LOG="${VB_OUT_DIR}/client-${tag}.log"
    export VB_RUN_LOG="$LOG"
    kv "${tag}.log" "$LOG"
    mark "${tag}.begin"
}

start_client() {
    say "── 起客户端，日志 $LOG ──"
    if ! bash "$VB_LIB_DIR/client.sh" start; then
        say "【失败】客户端没起来，日志尾 60 行："
        tail -n 60 "$LOG" 2>&1 || true
        return 1
    fi
    sleep 2
    return 0
}

# 停客户端之前把当段日志快照一份：收尾时杀进程的行（SIGTERM / BUILD FAILED）不该混进判据。
snapshot_log() {
    local tag="$1"
    if [ -f "$LOG" ]; then
        cp "$LOG" "${VB_OUT_DIR}/client-${tag}-snapshot.log" 2>/dev/null \
            && kv "${tag}.snapshot" "${VB_OUT_DIR}/client-${tag}-snapshot.log"
    fi
}

# ---- 配置读写 ---------------------------------------------------------------
# 读 [engine] 段某个键的当前值（去引号）。键在这份文件里都只出现一次。
engine_cfg_value() {
    local key="$1"
    sed -nE "s/^[[:space:]]*${key}[[:space:]]*=[[:space:]]*\"?([^\"]*)\"?[[:space:]]*$/\1/p" "$CONFIG" 2>/dev/null | tail -1
}

# sed 替换值时的转义（路径里可能有 & 或 |）。
sed_escape() { printf '%s' "$1" | sed -e 's/[\\&|]/\\&/g'; }

# 改 [engine].dir / [engine].modelFile。写完回读两份值，调用方自己看。
set_engine_cfg() {
    local dir="$1" model="$2" n
    local esc_dir esc_model
    esc_dir="$(sed_escape "$dir")"
    esc_model="$(sed_escape "$model")"
    n=$(grep -cE '^[[:space:]]*dir[[:space:]]*=' "$CONFIG" 2>/dev/null || true)
    if [ "${n:-0}" != "1" ]; then
        say "【失败】${CONFIG} 里 [engine] dir 行匹配到 ${n:-0} 条（期望 1 条），不敢盲改"
        kv scene fail_config_shape
        return 1
    fi
    n=$(grep -cE '^[[:space:]]*modelFile[[:space:]]*=' "$CONFIG" 2>/dev/null || true)
    if [ "${n:-0}" != "1" ]; then
        say "【失败】${CONFIG} 里 [engine] modelFile 行匹配到 ${n:-0} 条（期望 1 条），不敢盲改"
        kv scene fail_config_shape
        return 1
    fi
    sed -i -E "s|^([[:space:]]*)dir[[:space:]]*=.*$|\1dir = \"${esc_dir}\"|" "$CONFIG"
    sed -i -E "s|^([[:space:]]*)modelFile[[:space:]]*=.*$|\1modelFile = \"${esc_model}\"|" "$CONFIG"
    kv "config.engine_dir" "$(engine_cfg_value dir)"
    kv "config.engine_modelFile" "$(engine_cfg_value modelFile)"
    say "已改配置：dir=$(engine_cfg_value dir) modelFile=$(engine_cfg_value modelFile)"
    return 0
}

# ---- 游戏内动作 -------------------------------------------------------------
create_world() {
    local name="$1" resp old="${VB_HTTP_TIMEOUT:-60}"
    VB_HTTP_TIMEOUT=300
    resp=$(vb_post /api/game/create "{\"name\":\"$name\",\"seed\":\"$SEED\",\"gamemode\":\"creative\",\"worldType\":\"normal\"}")
    VB_HTTP_TIMEOUT="$old"
    echo "> /api/game/create($name) => $resp"
    kv "$2.create_world" "$resp"
    case "$resp" in
        *'"ok":true'*) sleep 2; echo "> /api/screen/state（进世界后）=> $(vb_get /api/screen/state)"; return 0 ;;
        *) return 1 ;;
    esac
}

open_panel() {
    local tag="$1" resp ok
    resp=$(vb_post /api/input/key '{"key":"V"}')
    echo "> /api/input/key V => $resp"
    ok=0
    if wait_screen 'ChatScreen' 20; then ok=1; fi
    kv "${tag}.panel_v" "$ok"
    if [ "$ok" -ne 1 ]; then
        echo "> /api/screen/state（V 没开出来）=> $(vb_get /api/screen/state)"
    fi
    [ "$ok" -eq 1 ]
}

# 面板里发一句，等一条「本轮回复 N 字」；结果落在 REPLY_CHARS / REPLY_LINE。
REPLY_CHARS=""
REPLY_LINE=""
send_and_wait_reply() {
    local tag="$1" prompt="$2" body resp cnt_before cnt_now i
    body=$(printf '{"text":"%s"}' "$(vb_json_str "$prompt")")
    cnt_before=$(grep -acF '[yumoai-ai] 本轮回复' "$LOG" 2>/dev/null)
    cnt_before=${cnt_before:-0}
    resp=$(vb_post /api/input/text "$body")
    echo "> /api/input/text => $resp"
    kv "${tag}.input" "$resp"
    resp=$(vb_post /api/input/key '{"key":"ENTER"}')
    echo "> /api/input/key ENTER => $resp"
    kv "${tag}.enter" "$resp"
    REPLY_CHARS=""
    REPLY_LINE=""
    for ((i = 1; i <= 240; i++)); do
        cnt_now=$(grep -acF '[yumoai-ai] 本轮回复' "$LOG" 2>/dev/null)
        cnt_now=${cnt_now:-0}
        if [ "$cnt_now" -gt "$cnt_before" ]; then
            REPLY_LINE=$(grep -aF '[yumoai-ai] 本轮回复' "$LOG" | tail -1)
            REPLY_CHARS=$(printf '%s' "$REPLY_LINE" | sed -n 's/.*本轮回复 \([0-9][0-9]*\) 字.*/\1/p')
            break
        fi
        sleep 1
    done
    kv "${tag}.reply_chars" "${REPLY_CHARS:-timeout}"
    kv "${tag}.reply_line" "$REPLY_LINE"
    if [ -n "$REPLY_CHARS" ] && [ "$REPLY_CHARS" -gt 0 ] 2>/dev/null; then
        say "收到回复 $REPLY_CHARS 字（等 $((i - 1)) 秒）"
        return 0
    fi
    say "【失败】没等到非空回复（最后一行：${REPLY_LINE:-<空>}）"
    return 1
}

# 跑一次 uirects 探针，等这次探针的矩形行落地。
# 按「uirects window=」头部的条数增量判断：一个场景里会探好几次（面板开着的、关掉面板的），
# 只认旧行会把上一次的当成本次的。
run_uirects() {
    local tag="$1" resp seen i before now
    before=$(grep -acF '[yumoai-ai] uirects window=' "$LOG" 2>/dev/null)
    before=${before:-0}
    resp=$(vb_cmd '/yumoai uirects')
    echo "> /yumoai uirects => $resp"
    kv "${tag}.uirects_cmd" "$resp"
    seen=0
    for ((i = 1; i <= 50; i++)); do
        now=$(grep -acF '[yumoai-ai] uirects window=' "$LOG" 2>/dev/null)
        now=${now:-0}
        if [ "$now" -gt "$before" ] && grep -aqF 'uirects rect doc=' "$LOG"; then
            seen=1
            break
        fi
        sleep 0.2
    done
    kv "${tag}.probe_written" "$seen"
    grep -a 'uirects window=' "$LOG" 2>/dev/null | tail -1 >"${VB_OUT_DIR}/.hdr"
    kv "${tag}.probe_header" "$(cat "${VB_OUT_DIR}/.hdr")"
    [ "$seen" -eq 1 ]
}

# 取日志里最后一条「页面 + 选择器」的 rect 行。选择器前带空格，避免复合选择器行
# （sel=.ya-panel .ya-panel-head）串到 sel=.ya-panel 上。
rect_kv() {
    local tag="$1" key="$2" doc="$3" sel="$4"
    kv "${tag}.${key}" "$(grep -aF "doc=${doc} sel=${sel} " "$LOG" 2>/dev/null | tail -1)"
}

# 关掉面板：发 Esc，等 ChatScreen 从 /api/screen/state 消失（HUD 才是玩家平时看到的那层）。
close_panel() {
    local tag="$1" resp st ok i
    resp=$(vb_post /api/input/key '{"key":"ESC"}')
    echo "> /api/input/key ESC => $resp"
    kv "${tag}.panel_closed_cmd" "$resp"
    ok=0
    st=""
    for ((i = 1; i <= 40; i++)); do
        st=$(vb_get /api/screen/state)
        case "$st" in
            *ChatScreen*) sleep 0.5 ;;
            *) ok=1; break ;;
        esac
    done
    kv "${tag}.panel_closed" "$ok"
    kv "${tag}.screen_closed" "$st"
    if [ "$ok" -ne 1 ]; then
        echo "> /api/screen/state（Esc 没关掉面板）=> $st"
    fi
    [ "$ok" -eq 1 ]
}

# 面板开着的画面 + 面板关掉的 HUD 画面：各探一次矩形、各拍一张。
# $1=tag $2=面板那张图名 $3=HUD 那张图名 $4=缺什么（engine / model，只用来拼文案）
shoot_missing_pair() {
    local tag="$1" panel_shot="$2" hud_shot="$3" what="$4"
    # —— 面板开着：探针 + 矩形 + 拍图（证明客户端还能开面板、UI 没死）。 ——
    run_uirects "${tag}" || say "【注意】${tag} 面板开着时没等到 uirects 的矩形行"
    rect_kv "${tag}" panel_rect "yumoai/ai/chat-screen.html" ".ya-panel"
    rect_kv "${tag}" panel_status_rect "yumoai/ai/chat-screen.html" "#ya-status"
    rect_kv "${tag}" hud_rect_open "yumoai/ai/chat-hud.html" ".ya-hud-panel"
    rect_kv "${tag}" hud_hint_open "yumoai/ai/chat-hud.html" "#ya-hud-hint"
    kv "${tag}.screen_after" "$(vb_get /api/screen/state)"
    kv "${tag}.health_after" "$(vb_get /api/health)"
    kv "${tag}.state_code" "$(curl -s -o /dev/null -w '%{http_code}' --max-time 30 "${VB_BASE}/api/state")"
    kv "${tag}.client_alive" "$(client_alive_probe)"
    sleep 1
    shot "$panel_shot"
    kv "${tag}.shot_panel" "${SHOT_DIR%/}/${panel_shot}.png"
    # 拍完再确认一次还活着（崩溃往往发生在失败路径之后的下一帧）。
    kv "${tag}.client_alive_after_shot" "$(client_alive_probe)"

    # —— Esc 关掉面板：HUD 这一层才看得到缺件的提示，等它画稳再探、再拍。 ——
    if close_panel "${tag}"; then
        sleep 3
        run_uirects "${tag}.hud" || say "【注意】${tag} 关面板后没等到 uirects 的矩形行"
        rect_kv "${tag}" hud_rect_closed "yumoai/ai/chat-hud.html" ".ya-hud-panel"
        rect_kv "${tag}" hud_hint_closed "yumoai/ai/chat-hud.html" "#ya-hud-hint"
        kv "${tag}.probe_header_closed" "$(grep -a 'uirects window=' "$LOG" 2>/dev/null | tail -1)"
        kv "${tag}.screen_closed" "$(vb_get /api/screen/state)"
        kv "${tag}.client_alive_hud" "$(client_alive_probe)"
        shot "$hud_shot"
        kv "${tag}.shot_hud" "${SHOT_DIR%/}/${hud_shot}.png"
        kv "${tag}.client_alive_after_hud_shot" "$(client_alive_probe)"
    else
        kv "${tag}.hud_rect_closed" ""
        kv "${tag}.hud_hint_closed" ""
        kv "${tag}.client_alive_after_hud_shot" ""
        say "【失败】${tag}（缺 ${what}）关不掉面板，HUD 那张图没拍"
    fi
}

# E3 的目录：复制引擎（bin/），models/ 留空。
prepare_nomodel_home() {
    rm -rf "$NOMODEL_HOME"
    mkdir -p "$NOMODEL_HOME" || return 1
    if ! cp -a "$ENGINE_BIN" "$NOMODEL_HOME/bin"; then
        say "【失败】复制引擎到 ${NOMODEL_HOME}/bin 失败"
        return 1
    fi
    mkdir -p "$NOMODEL_HOME/models" || return 1
    kv e3.nomodel_bin "${NOMODEL_HOME}/bin/llama-server.exe"
    kv e3.nomodel_bin_exists "$(test -f "${NOMODEL_HOME}/bin/llama-server.exe" && echo yes || echo no)"
    kv e3.nomodel_gguf_count "$(find "$NOMODEL_HOME/models" -maxdepth 1 -name '*.gguf' | wc -l | tr -d ' ')"
    kv e3.nomodel_link_like "$(test -L "$NOMODEL_HOME" && echo yes || echo no)"
    say "E3 目录：${NOMODEL_HOME}（bin 有、models 里 .gguf 数量=$(find "$NOMODEL_HOME/models" -maxdepth 1 -name '*.gguf' | wc -l | tr -d ' ')）"
}


# 等模组自己报「引擎就绪，端口 N」。
wait_engine_ready() {
    local i
    for ((i = 1; i <= 240; i++)); do
        if grep -aqF '[yumoai-ai] 引擎就绪，端口' "$LOG"; then
            say "引擎就绪日志已出现（第 $i 次轮询，约 $((i - 1)) 秒）"
            return 0
        fi
        if grep -aqF '[yumoai-ai] 启动引擎失败' "$LOG"; then
            say "【失败】出现「启动引擎失败」（第 $i 次轮询）"
            return 1
        fi
        sleep 1
    done
    say "【失败】240 秒内没等到「引擎就绪」"
    return 1
}

# =============================================================================
echo "== 0. 接口自检（workflow 起好的客户端）=="
initial_health=$(vb_get /api/health)
echo "> /api/health => $initial_health"
kv initial_health "$initial_health"
kv env.no_yumoai_ai_home "yes"

echo "== 1. 停掉 workflow 起好的客户端，摆引擎到 ${ENGINE_HOME} =="
mark stop_initial
stop_client

mark engine_dl_start
say "下载目录：${DL_DIR}（不进产物）"
dl "$LLAMA_TGZ_URL" "$DL_DIR/llama.tgz" || {
    say "【失败】llama.cpp 压缩包下不下来"
    kv scene fail_dl_engine
    exit 1
}
mark engine_dl_end
mark engine_extract_start
tar -xzf "$DL_DIR/llama.tgz" -C "$DL_DIR" || {
    say "【失败】llama.cpp 解压失败"
    kv scene fail_extract_engine
    exit 1
}
SRC_SERVER="$(find "$DL_DIR" -type f -name llama-server | head -n 1)"
if [ -z "$SRC_SERVER" ]; then
    say "【失败】解压后没找到 llama-server"
    kv scene fail_extract_engine
    exit 1
fi
SRC_DIR="$(dirname "$SRC_SERVER")"
# 整个发行目录拷进 bin/（llama-server 依赖同目录的 .so，LD_LIBRARY_PATH 由包装脚本兜住）。
cp -a "$SRC_DIR"/. "$ENGINE_BIN"/ || {
    say "【失败】拷贝 llama.cpp 发行目录失败"
    kv scene fail_extract_engine
    exit 1
}
chmod +x "$ENGINE_BIN/llama-server"
mv "$ENGINE_BIN/llama-server" "$ENGINE_BIN/llama-server.real"
# 模组固定找 bin/llama-server.exe；放一个同名包装脚本补 LD_LIBRARY_PATH 再 exec 真身。
{
    printf '#!/bin/sh\n'
    printf 'set -e\n'
    printf 'DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)\n'
    printf 'export LD_LIBRARY_PATH="$DIR${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"\n'
    printf 'exec "$DIR/llama-server.real" "$@"\n'
} >"$ENGINE_BIN/llama-server.exe"
chmod +x "$ENGINE_BIN/llama-server.exe"
kv engine_exe "${ENGINE_BIN}/llama-server.exe"
kv engine_pkg_bytes "$(wc -c <"$DL_DIR/llama.tgz")"
rm -rf "$DL_DIR" 2>/dev/null || true
mark engine_extract_end

mark model_dl_start
dl "$MODEL_URL" "$ENGINE_MODELS/$MODEL_NAME" || {
    say "【失败】模型下不下来"
    kv scene fail_dl_model
    exit 1
}
mark model_dl_end
kv model_file "${ENGINE_MODELS}/${MODEL_NAME}"
kv model_bytes "$(wc -c <"$ENGINE_MODELS/$MODEL_NAME")"
say "引擎已摆好：${ENGINE_BIN}/llama-server.exe；模型 $(wc -c <"$ENGINE_MODELS/$MODEL_NAME") 字节"

# 目录联接：Linux 上等价于 Windows 的目录联接（模组只按路径拼，不解析真身）。
rm -f "$ENGINE_LINK"
ln -s ai-home "$ENGINE_LINK" || {
    say "【失败】建不了目录联接 ${ENGINE_LINK}"
    kv scene fail_symlink
    exit 1
}
kv link_path "$ENGINE_LINK"
kv link_target "$(readlink "$ENGINE_LINK")"
kv link_engine_exe_resolves "$(test -x "${ENGINE_LINK}/bin/llama-server.exe" && echo yes || echo no)"
say "目录联接：${ENGINE_LINK} -> $(readlink "$ENGINE_LINK")"

echo "== 2. 让客户端自己生成 ${CONFIG}（workflow 那次启动通常已经生成，缺了才补一次）=="
if [ ! -f "$CONFIG" ]; then
    say "配置不存在，起一次客户端让它生成"
    begin_phase genconfig
    if start_client; then stop_client; else kv scene fail_start_genconfig; exit 1; fi
fi
if [ ! -f "$CONFIG" ]; then
    say "【失败】客户端没生成 ${CONFIG}"
    kv scene fail_no_config
    exit 1
fi
kv config_path "$CONFIG"
cp "$CONFIG" "${VB_OUT_DIR}/client-toml-generated.toml" 2>/dev/null || true
kv config.generated_dir "$(engine_cfg_value dir)"
kv config.generated_modelFile "$(engine_cfg_value modelFile)"
say "生成的配置里：dir=$(engine_cfg_value dir) modelFile=$(engine_cfg_value modelFile)"

# =============================================================================
# 段 1：E1a —— 相对路径 ai-link + modelFile 留空
# =============================================================================
echo ""
echo "== 段 1 / E1a：engine.dir = \"ai-link\"（相对路径 + 非默认目录名 + 目录联接）=="
set_engine_cfg "ai-link" "" || exit 1
begin_phase e1a
if ! start_client; then kv scene fail_start_e1a; exit 1; fi
if ! create_world "visual-engine-path-a" e1a; then kv scene fail_world_e1a; exit 1; fi

on_resp=$(vb_cmd '/yumoai on')
echo "> /yumoai on => $on_resp"
kv e1a.cmd_on "$on_resp"
mark e1a_cmd_on
if ! wait_engine_ready; then
    kv scene fail_engine_e1a
    grep -a '\[yumoai-ai\]' "$LOG" 2>/dev/null | tail -60 >"${VB_OUT_DIR}/engine-fail-client-e1a.log" || true
    snapshot_log e1a
    exit 1
fi
kv e1a.engine_ready_line "$(grep -aF '[yumoai-ai] 引擎就绪，端口' "$LOG" | tail -1)"
kv e1a.engine_start_line "$(grep -aF '[yumoai-ai] 启动引擎：' "$LOG" | tail -1)"
kv e1a.engine_start_count "$(grep -acF '[yumoai-ai] 启动引擎：' "$LOG" 2>/dev/null || true)"
mark e1a_engine_ready

if ! open_panel e1a; then
    kv scene fail_panel_e1a
    shot "engine-path-link-v-failed"
    snapshot_log e1a
    exit 1
fi
mark e1a_panel_open

if ! send_and_wait_reply e1a "In one short English sentence, what can you do?"; then
    kv scene fail_reply_e1a
    shot "engine-path-link-no-reply"
    snapshot_log e1a
    exit 1
fi
mark e1a_reply

run_uirects e1a || say "【注意】没等到 uirects 的矩形行，照常拍图，门禁会读日志判红"
kv e1a.screen_after "$(vb_get /api/screen/state)"
kv e1a.health_after "$(vb_get /api/health)"
kv e1a.client_alive "$(client_alive_probe)"
sleep 1
shot "engine-path-link"
kv shot_link "${SHOT_DIR%/}/engine-path-link.png"
if [ -f "${ENGINE_LINK}/logs/llama-server.log" ]; then
    tail -n 60 "${ENGINE_LINK}/logs/llama-server.log" >"${VB_OUT_DIR}/engine-server-tail-e1a.txt" || true
fi

# 收尾：先正经关引擎（别留孤儿 llama-server），再快照日志、停客户端。
echo "> /yumoai off => $(vb_cmd '/yumoai off')"
mark e1a_done
snapshot_log e1a
stop_client

# =============================================================================
# 段 2：E1b —— 绝对路径 + modelFile 写纯文件名
# =============================================================================
echo ""
echo "== 段 2 / E1b：engine.dir = \"${ENGINE_HOME}\"（绝对路径）+ modelFile 写纯文件名 =="
set_engine_cfg "${ENGINE_HOME}" "$MODEL_NAME" || exit 1
begin_phase e1b
if ! start_client; then kv scene fail_start_e1b; exit 1; fi
if ! create_world "visual-engine-path-b" e1b; then kv scene fail_world_e1b; exit 1; fi

on_resp=$(vb_cmd '/yumoai on')
echo "> /yumoai on => $on_resp"
kv e1b.cmd_on "$on_resp"
mark e1b_cmd_on
if ! wait_engine_ready; then
    kv scene fail_engine_e1b
    grep -a '\[yumoai-ai\]' "$LOG" 2>/dev/null | tail -60 >"${VB_OUT_DIR}/engine-fail-client-e1b.log" || true
    snapshot_log e1b
    exit 1
fi
kv e1b.engine_ready_line "$(grep -aF '[yumoai-ai] 引擎就绪，端口' "$LOG" | tail -1)"
kv e1b.engine_start_line "$(grep -aF '[yumoai-ai] 启动引擎：' "$LOG" | tail -1)"
kv e1b.engine_start_count "$(grep -acF '[yumoai-ai] 启动引擎：' "$LOG" 2>/dev/null || true)"
mark e1b_engine_ready

if ! open_panel e1b; then
    kv scene fail_panel_e1b
    shot "engine-path-abs-v-failed"
    snapshot_log e1b
    exit 1
fi
mark e1b_panel_open

if ! send_and_wait_reply e1b "In one short English sentence, what can you do?"; then
    kv scene fail_reply_e1b
    shot "engine-path-abs-no-reply"
    snapshot_log e1b
    exit 1
fi
mark e1b_reply

run_uirects e1b || say "【注意】没等到 uirects 的矩形行，照常拍图，门禁会读日志判红"
kv e1b.screen_after "$(vb_get /api/screen/state)"
kv e1b.health_after "$(vb_get /api/health)"
kv e1b.client_alive "$(client_alive_probe)"
sleep 1
shot "engine-path-abs"
kv shot_abs "${SHOT_DIR%/}/engine-path-abs.png"
if [ -f "${ENGINE_HOME}/logs/llama-server.log" ]; then
    tail -n 60 "${ENGINE_HOME}/logs/llama-server.log" >"${VB_OUT_DIR}/engine-server-tail-e1b.txt" || true
fi

echo "> /yumoai off => $(vb_cmd '/yumoai off')"
mark e1b_done
snapshot_log e1b
stop_client

# =============================================================================
# 段 3：E2 —— 不存在的目录
# =============================================================================
echo ""
echo "== 段 3 / E2：engine.dir = \"no-such-dir-xyz\"（不存在）=="
set_engine_cfg "no-such-dir-xyz" "" || exit 1
begin_phase e2
if ! start_client; then kv scene fail_start_e2; exit 1; fi
if ! create_world "visual-engine-path-c" e2; then kv scene fail_world_e2; exit 1; fi

on_resp=$(vb_cmd '/yumoai on')
echo "> /yumoai on => $on_resp"
kv e2.cmd_on "$on_resp"
mark e2_cmd_on

# 失败是预期行为：等模组把中文原因 WARN 出来（不 /yumoai on 也行，跑了只是为了拿到这条日志）。
miss_seen=0
for ((i = 1; i <= 60; i++)); do
    if grep -aqF '没找到本地模型引擎' "$LOG"; then miss_seen=1; break; fi
    sleep 1
done
kv e2.missing_log "$miss_seen"
kv e2.engine_start_count "$(grep -acF '[yumoai-ai] 启动引擎：' "$LOG" 2>/dev/null || true)"
kv e2.missing_line "$(grep -aF '没找到本地模型引擎' "$LOG" 2>/dev/null | tail -1)"
kv e2.fail_line "$(grep -aF '[yumoai-ai] 启动引擎失败' "$LOG" 2>/dev/null | tail -1)"
kv e2.configured_dir "$(engine_cfg_value dir)"
mark e2_missing_seen
say "缺引擎的中文原因：$(grep -aF '没找到本地模型引擎' "$LOG" | tail -1)"

if ! open_panel e2; then
    kv scene fail_panel_e2
    shot "engine-path-missing-v-failed"
    snapshot_log e2
    exit 1
fi
mark e2_panel_open
# 面板开着拍一张（证明客户端还能开面板、界面没死），再 Esc 关掉拍 HUD 那张：
# 缺引擎的提示只画在 HUD 那一条（YumoAiUi.hudHint()），面板里没有；HUD 在 ChatScreen 开着时又看不见。
# 两张图分工不同，判据只看矩形与日志，文字对不对交给人眼。
shoot_missing_pair e2 "engine-path-missing" "engine-path-missing-hud" engine
mark e2_done
snapshot_log e2
stop_client

# =============================================================================
# 段 4：E3 —— 引擎在、模型缺
# =============================================================================
echo ""
echo "== 段 4 / E3：engine.dir = \"nomodel\"（bin 有、models 空）=="
prepare_nomodel_home || { kv scene fail_copy_nomodel; exit 1; }
set_engine_cfg "nomodel" "" || exit 1
begin_phase e3
if ! start_client; then kv scene fail_start_e3; exit 1; fi
if ! create_world "visual-engine-path-d" e3; then kv scene fail_world_e3; exit 1; fi

on_resp=$(vb_cmd '/yumoai on')
echo "> /yumoai on => $on_resp"
kv e3.cmd_on "$on_resp"
mark e3_cmd_on

# 同样的失败是预期行为：等「没找到模型文件」；要是引擎反而起来了（走了别的分支）也立刻退出等待。
miss_seen=0
for ((i = 1; i <= 60; i++)); do
    if grep -aqF '没找到模型文件' "$LOG"; then miss_seen=1; break; fi
    if grep -aqF '引擎就绪，端口' "$LOG"; then break; fi
    sleep 1
done
kv e3.missing_log "$miss_seen"
kv e3.engine_start_count "$(grep -acF '[yumoai-ai] 启动引擎：' "$LOG" 2>/dev/null || true)"
kv e3.ready_count "$(grep -acF '[yumoai-ai] 引擎就绪，端口' "$LOG" 2>/dev/null || true)"
kv e3.missing_line "$(grep -aF '没找到模型文件' "$LOG" 2>/dev/null | tail -1)"
kv e3.engine_missing_line "$(grep -aF '没找到本地模型引擎' "$LOG" 2>/dev/null | tail -1)"
kv e3.fail_line "$(grep -aF '[yumoai-ai] 启动引擎失败' "$LOG" 2>/dev/null | tail -1)"
kv e3.configured_dir "$(engine_cfg_value dir)"
mark e3_missing_seen
say "缺模型的中文原因：$(grep -aF '没找到模型文件' "$LOG" | tail -1)"

if ! open_panel e3; then
    kv scene fail_panel_e3
    shot "engine-path-nomodel-v-failed"
    snapshot_log e3
    exit 1
fi
mark e3_panel_open
shoot_missing_pair e3 "engine-path-nomodel" "engine-path-nomodel-hud" model
mark e3_done
snapshot_log e3
stop_client

kv scene ok
say "完成。scene.txt："
sed 's/^/  /' "$SCENE_TXT"
say "分段计时："
sed 's/^/  /' "$PHASE_TXT"
