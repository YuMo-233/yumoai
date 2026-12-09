#!/usr/bin/env bash
# 场景：yumoai 生命周期（scene = yumoai/lifecycle）——一个客户端进程里从头用到尾，
# 重启一次，验证「关得掉、留得住、退得干净」。
#
# 覆盖四条验收（判红全在 lifecycle-gate.sh 里读日志与 scene.txt）：
#   G8  Esc 关面板：面板开着按 ESC → 屏幕不再停在 ChatScreen，聊天页文档消失，HUD 还在。
#   G9  重开游戏对话清空：第一段聊完天，第二段重启客户端进同一存档，面板日志区只剩空引导语。
#   G10 退出后 llama-server 进程消失：第二段结束时引擎还在跑（本脚本记进程数），
#      workflow 收尾停掉客户端后由门禁数进程，必须是 0。
#   G11 hud off/on/pos 且重开后仍在：off 后 HUD 矩形消失、on 后回来、pos top-right 8 8
#      后矩形真到右上角并写进配置；第二段重启后 HUD 还在右上角。
#
# 为什么要场景自己起客户端（而不是复用 workflow 起好的那个）：
#   自动探针（YumoAiUiProbe）的开关只在客户端启动时读一次环境变量，而 workflow 起客户端
#   那一步我们插不进环境变量；prep.sh 又是所有场景共用的，改它会污染别的门禁。
#   所以这里自己 stop → 设环境变量 → start，两段各一个客户端进程：
#     段 A（client-a.log）：探针开着，跑 A1–A11。
#     段 B（client-b.log）：重启后的客户端，跑 B1–B7，同时验 G9 与 G10/G11 的「重开后仍在」。
#   每段停客户端时把 VB_XVFB_PID 传空：client.sh stop 只在它非空时杀 Xvfb，
#   杀了段 B 就没显示器了。
#
# 引擎与模型摆位与 chat-panel-e2e.sh 同一套（LOCAL 分支：模组把「本机引擎」固定解析成
#   <gameDir>/yumoai-ai/bin/llama-server.exe，模型取 <gameDir>/yumoai-ai/models/ 下第一个 .gguf）。
#   云端 runner 没有 CUDA，HardwarePreset 把 autoStart 判成 false，必须显式 /yumoai on。
#
# 环境变量（云端由 reusable workflow 注入，本地跑自己给）：
#   VB_LIB_DIR      mc-ai-scaffold 的 .github/visual 目录（lib.sh / client.sh / png_stats.py）
#   VB_OUT_DIR      产物目录，默认 $GITHUB_WORKSPACE/ci-visual-out/$VB_SCENE
#   VB_RUN_DIR      客户端运行目录，默认 $GITHUB_WORKSPACE/run
#   VB_RUN_LOG      workflow 注入的第一段日志路径（本脚本只用它的目录，两段各写各的）
#   VB_WORLD_SEED   世界种子，默认 20261208（固定种子，基线可比）
set -uo pipefail

: "${VB_LIB_DIR:?VB_LIB_DIR 未设置：云端由 reusable workflow 注入，本地跑请指向 mc-ai-scaffold 的 .github/visual 目录}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SEED="${VB_WORLD_SEED:-20261208}"
WORLD="${VB_WORLD_NAME:-visual-yumoai-lifecycle}"
SHOT_DIR="${VB_SHOT_DIR:-${VB_OUT_DIR}/shots}"
STATS_PY="${VB_LIB_DIR}/png_stats.py"
RESAMPLE="${VB_OUT_DIR}/resample.tsv"
SCENE_TXT="${VB_OUT_DIR}/scene.txt"
PHASE_TXT="${VB_OUT_DIR}/phase-timing.tsv"
PROBE_DIR="${VB_OUT_DIR}/probe"
LOG_A="${VB_OUT_DIR}/client-a.log"
LOG_B="${VB_OUT_DIR}/client-b.log"
# 门禁读的是这两个副本：VB_RUN_LOG 会被 client.sh start 清空，直接指着它读会把上一段读没。
SEG1_TXT="${VB_OUT_DIR}/client-seg1.log"
SEG2_TXT="${VB_OUT_DIR}/client-seg2.log"

CFG_TOML="${VB_RUN_DIR}/config/yumoai-client.toml"
DOC_HUD="yumoai/ai/chat-hud.html"
DOC_CHAT="yumoai/ai/chat-screen.html"
DOC_CFG="yumoai/ai/config.html"

# 引擎与模型（与 chat-panel-e2e.sh / build.yml 的 e2e job 同一套版本，cloud 侧已实证可用）
LLAMA_VER="b12972"
LLAMA_TGZ_URL="https://github.com/ggml-org/llama.cpp/releases/download/${LLAMA_VER}/llama-${LLAMA_VER}-bin-ubuntu-x64.tar.gz"
MODEL_NAME="qwen2.5-0.5b-instruct-q4_k_m.gguf"
MODEL_URL="https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/${MODEL_NAME}"
ENGINE_HOME="${VB_RUN_DIR}/yumoai-ai"
ENGINE_BIN="${ENGINE_HOME}/bin"
ENGINE_MODELS="${ENGINE_HOME}/models"
ENGINE_LOG="${ENGINE_HOME}/logs/llama-server.log"
# 下载目录必须放 run 下，不能放 VB_OUT_DIR：后者整块上传成 artifact，
# 23 MB 压缩包 + 解压出来的发行目录会把产物撑爆（chat-panel-e2e 踩过，57 MB）。
DL_DIR="${VB_RUN_DIR}/engine-dl"

mkdir -p "$SHOT_DIR" "$VB_OUT_DIR" "$PROBE_DIR" "$ENGINE_BIN" "$ENGINE_MODELS" "$DL_DIR"
: >"$RESAMPLE"
: >"$SCENE_TXT"
: >"$PHASE_TXT"
: >"$SEG1_TXT"
: >"$SEG2_TXT"

say() { printf '[scene] %s\n' "$*"; }
# scene.txt 是行式 kv：值里的换行会把它拆成两行、把后面的判据读歪，一律压成一行。
kv() { printf '%s=%s\n' "$1" "$(printf '%s' "$2" | tr '\n\r\t' '   ')" >>"$SCENE_TXT"; }

T0=$(date +%s%3N)
mark() {
    local now
    now=$(date +%s%3N)
    printf '%s\t%s\t%s\n' "$1" "$now" "$((now - T0))" >>"$PHASE_TXT"
    say "计时 $1 = $((now - T0)) ms"
}

# ---------------------------------------------------------------- 探针块抽取
# 自动探针（YumoAiUiProbe.autoOn 读环境变量 YUMOAI_DEBUG_UIRECTS）每 40 tick 打一份 dump：
#   头一行 `[yumoai-ai] uirects window=WxH guiScale=N gui=GxG`，之后是每个页面一组
#   doc/rect/btn 行。一个 dump = 一个块，块边界就是下一行头。
# 抽「动作之后的第一个完整块」：先睡 settle 秒让界面稳定，再数头行数 h0，
# 等到 h0+2（新块已写完），取第 h0+1 个块。取 h0+1 而不是刚出现的那行，
# 是为了躲开「动作瞬间正在写的那半块」。
# grep -c 没命中时会打印 0 且退出码非 0，`|| echo 0` 会多带一个 0 进来把算术搞崩，
# 所以先把输出收进变量再兜空。
# 日志里某个固定串出现了几行（同 probe_headers 的兜空理由）。
log_count() {
    local n
    n=$(grep -acF "$2" "$1" 2>/dev/null)
    printf '%s' "${n:-0}"
}

probe_headers() {
    local n
    n=$(grep -ac '\[yumoai-ai\] uirects window=' "$1" 2>/dev/null)
    printf '%s' "${n:-0}"
}

probe_block() {
    local log="$1" name="$2" settle="${3:-2.5}" h0 h i tries=30
    sleep "$settle"
    h0=$(probe_headers "$log")
    for ((i = 1; i <= tries; i++)); do
        h=$(probe_headers "$log")
        if [ "$h" -ge $((h0 + 2)) ]; then break; fi
        sleep 0.5
    done
    h=$(probe_headers "$log")
    if [ "$h" -le "$h0" ]; then
        : >"$PROBE_DIR/$name.txt"
        say "探针块 $name：$log 里没有新 dump（头行 $h0 → $h）"
        kv "probe_${name}_blocks" "$h0"
        return 1
    fi
    # 只切第 h0+1 个块：到下一个头行就停，免得把后面几块混进来（门禁取 tail -1 会拿错）。
    awk -v want=$((h0 + 1)) '
        /\[yumoai-ai\] uirects window=/ {
            n++
            if (n == want) { cur = 1; print; next }
            if (n > want) { cur = 0 }
        }
        cur { print}' "$log" >"$PROBE_DIR/$name.txt"
    say "探针块 $name：取自 $log 第 $((h0 + 1)) 个 dump（$(wc -l <"$PROBE_DIR/$name.txt") 行）"
    return 0
}

# 从探针块里取一行：`probe_line <块文件> <grep 固定串>`，取最后一条命中。
probe_line() { grep -aF "$2" "$1" 2>/dev/null | tail -n 1; }

# 从一行里取字段值：`probe_field <行> <字段名>`（字段值不含空格）
probe_field() { printf '%s' "$1" | grep -oE "[[:space:]]$2=[^[:space:]]+" | head -n 1 | cut -d= -f2-; }

# 取矩形行的 w/h/y/x/right/bottom；元素不在场时对应行是 `state=absent`，字段取不到。
rect_num() { probe_field "$1" "$2"; }

# HUD 面板矩形在不在场（在场 = 有 rect 行且 w>0）
hud_rect_line() { probe_line "$1" "rect doc=$DOC_HUD sel=.ya-hud-panel "; }

# ---------------------------------------------------------------- 拍图 / 等界面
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
        if awk -v r="$ratio" 'BEGIN{exit !(r+0 >= 0.99)}'; then return 0; fi
        say "画面偏黑，3 秒后重拍"
        sleep 3
    done
    say "【注意】$name.png 三次都不是非黑≥0.99；图已存盘，门禁里只作软判据记一笔"
    return 0
}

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

# 等某个界面**不再**出现（Esc 关面板后用）
wait_screen_gone() {
    local pattern="$1" tries="$2" i st
    for ((i = 1; i <= tries; i++)); do
        st=$(vb_get /api/screen/state)
        case "$st" in
            *"$pattern"*) sleep 0.5; continue ;;
        esac
        printf '  第 %d 次轮询确认已离开：%s\n' "$i" "$st"
        return 0
    done
    return 1
}

dl() {
    local url="$1" out="$2" i
    for i in 1 2 3; do
        rm -f "$out"
        if curl -fsSL --retry 3 --retry-delay 2 --max-time 600 -o "$out" "$url"; then return 0; fi
        say "下载失败（第 $i 次）：$url"
        sleep 3
    done
    return 1
}

llama_count() { pgrep -f 'llama-server' 2>/dev/null | wc -l | tr -d ' '; }

# 读 [hud] 段里的键值（配置文件由 FML 写，键名固定：enabled / anchor / offsetX / offsetY）。
cfg_get() {
    awk -v key="$1" '
        /^[[:space:]]*\[/ { sec=$0; gsub(/[][[:space:]]/, "", sec); next }
        sec == "hud" {
            line=$0
            if (line ~ ("^[[:space:]]*" key "[[:space:]]*=")) {
                sub(/^[^=]*=[[:space:]]*/, "", line)
                gsub(/^"|"[[:space:]]*$/, "", line)
                print line; exit
            }
        }' "$CFG_TOML" 2>/dev/null
}

# ---------------------------------------------------------------- 起 / 停客户端
# VB_XVFB_PID 传空：client.sh stop 只在它非空时杀 Xvfb，杀了下一段就没显示器。
stop_client() {
    local tag="$1"
    say "停客户端（$tag，保留 Xvfb）"
    VB_XVFB_PID= bash "$VB_LIB_DIR/client.sh" stop || say "【注意】client.sh stop 返回非 0（$tag）"
    # 等接口真的关掉，否则下一段 start 会撞上还没退干净的游戏 JVM。
    local i
    for ((i = 1; i <= 30; i++)); do
        if vb_get /api/health 2>/dev/null | grep -q '"client":true'; then
            sleep 1
        else
            say "客户端接口已关闭（$tag）"
            return 0
        fi
    done
    say "【注意】等 30 秒接口还在（$tag），继续往下走，门禁会照实判"
    return 0
}

start_client() {
    local log="$1" tag="$2"
    say "起客户端（$tag，日志 $log）"
    export VB_RUN_LOG="$log"
    bash "$VB_LIB_DIR/client.sh" start || {
        say "【失败】client.sh start 没起来（$tag）"
        return 1
    }
    say "客户端就绪（$tag）：$(vb_get /api/health)"
    return 0
}

echo "== 0. 接口自检（workflow 起好的那个客户端，只确认接口活着）=="
vb_get /api/health
echo

echo "== 1. 摆引擎：下载 llama.cpp ${LLAMA_VER} + Qwen2.5-0.5B 模型，按模组认的目录摆好 =="
say "下载目录：${DL_DIR}（不进产物）"
mark engine_dl_start
dl "$LLAMA_TGZ_URL" "$DL_DIR/llama.tgz" || {
    say "【失败】llama.cpp 压缩包下不下来"
    kv scene fail_dl_engine
    exit 1
}
mark engine_dl_end
say "llama.cpp 包大小：$(wc -c <"$DL_DIR/llama.tgz") 字节"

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
say "llama-server 在 $SRC_SERVER"
cp -a "$SRC_DIR"/. "$ENGINE_BIN"/ || {
    say "【失败】拷贝 llama.cpp 发行目录失败"
    kv scene fail_extract_engine
    exit 1
}
chmod +x "$ENGINE_BIN/llama-server"
mv "$ENGINE_BIN/llama-server" "$ENGINE_BIN/llama-server.real"
# 模组硬编码找 bin/llama-server.exe；放一个同名包装脚本补 LD_LIBRARY_PATH 再 exec 真身。
{
    printf '#!/bin/sh\n'
    printf 'set -e\n'
    printf 'DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)\n'
    printf 'export LD_LIBRARY_PATH="$DIR${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"\n'
    printf 'exec "$DIR/llama-server.real" "$@"\n'
} >"$ENGINE_BIN/llama-server.exe"
chmod +x "$ENGINE_BIN/llama-server.exe"
kv engine_exe "$ENGINE_BIN/llama-server.exe"
kv engine_pkg_bytes "$(wc -c <"$DL_DIR/llama.tgz")"
rm -rf "$DL_DIR" 2>/dev/null || true
say "引擎已摆好：$ENGINE_BIN/llama-server.exe -> llama-server.real"

mark model_dl_start
dl "$MODEL_URL" "$ENGINE_MODELS/$MODEL_NAME" || {
    say "【失败】模型下不下来"
    kv scene fail_dl_model
    exit 1
}
mark model_dl_end
say "模型大小：$(wc -c <"$ENGINE_MODELS/$MODEL_NAME") 字节（$MODEL_NAME）"
kv model_file "$ENGINE_MODELS/$MODEL_NAME"
kv model_bytes "$(wc -c <"$ENGINE_MODELS/$MODEL_NAME")"
mark engine_setup_end

echo "== 2. 停掉 workflow 起的客户端，换成带探针开关的客户端（段 A）=="
stop_client seg0
# 探针开关：环境变量这一路在客户端启动时读一次，所以必须在 start 之前 export。
export YUMOAI_DEBUG_UIRECTS=1
say "探针开关：YUMOAI_DEBUG_UIRECTS=$YUMOAI_DEBUG_UIRECTS（client.sh start 会清空 \$VB_RUN_LOG，段 A 写 $LOG_A）"
start_client "$LOG_A" seg-a || {
    kv scene fail_start_seg_a
    exit 1
}
mark seg_a_start

echo "== 3. 建世界（单人存档，固定种子 $SEED）=="
VB_HTTP_TIMEOUT=300
resp=$(vb_post /api/game/create "{\"name\":\"$WORLD\",\"seed\":\"$SEED\",\"gamemode\":\"creative\",\"worldType\":\"normal\"}")
echo "> /api/game/create => $resp"
kv create_world_a "$resp"
case "$resp" in
    *'"ok":true'*) ;;
    *)
        say "【失败】建世界没成功，后面没法验"
        kv scene abort_create_world
        exit 1
        ;;
esac
kv world "$WORLD"
kv seed "$SEED"
sleep 2
echo "> /api/screen/state（进世界后）=> $(vb_get /api/screen/state)"
mark world_ready_a

echo "== A1. /yumoai on 拉起本机引擎 =="
resp=$(vb_cmd '/yumoai on')
echo "> /yumoai on => $resp"
kv cmd_on_a "$resp"
engine_ready=0
for ((i = 1; i <= 240; i++)); do
    if grep -aqF '[yumoai-ai] 引擎就绪，端口' "$LOG_A" 2>/dev/null; then
        engine_ready=1
        say "引擎就绪日志已出现（第 $i 次轮询，约 $((i - 1)) 秒）"
        break
    fi
    if grep -aqF '[yumoai-ai] 启动引擎失败' "$LOG_A" 2>/dev/null; then
        say "【失败】客户端日志出现「启动引擎失败」（第 $i 次轮询）"
        break
    fi
    sleep 1
done
kv engine_ready_a "$engine_ready"
kv engine_ready_line "$(grep -aF '[yumoai-ai] 引擎就绪，端口' "$LOG_A" 2>/dev/null | tail -n 1)"
if [ -f "$ENGINE_LOG" ]; then tail -n 60 "$ENGINE_LOG" >"$VB_OUT_DIR/engine-server-tail-a.txt" || true; fi
if [ "$engine_ready" -ne 1 ]; then
    say "【失败】模组没能把引擎拉起来——把相关日志抄进产物目录"
    grep -a '\[yumoai-ai\]' "$LOG_A" 2>/dev/null | tail -80 >"$VB_OUT_DIR/engine-fail-client.log" || true
    [ -f "$ENGINE_LOG" ] && cp "$ENGINE_LOG" "$VB_OUT_DIR/engine-fail-server.log" 2>/dev/null || true
    kv engine_procs_before_stop "$(llama_count)"
    kv scene fail_engine_a
    cp "$LOG_A" "$SEG1_TXT" 2>/dev/null || true
    exit 1
fi
mark engine_ready_a

echo "== A4. 按 V 开对话面板（此刻必须没有界面，V 才会走 KeyMapping）=="
resp=$(vb_post /api/input/key '{"key":"V"}')
echo "> /api/input/key V => $resp"
kv key_v_a "$resp"
panel_v_a=0
if wait_screen 'ChatScreen' 20; then panel_v_a=1; fi
kv panel_v_a "$panel_v_a"
echo "> /api/screen/state（V 之后）=> $(vb_get /api/screen/state)"
if [ "$panel_v_a" -ne 1 ]; then
    shot "lifecycle-a-panel-open-failed"
    kv scene fail_panel_a
    cp "$LOG_A" "$SEG1_TXT" 2>/dev/null || true
    exit 1
fi
probe_block "$LOG_A" a4-panel-open 3 || true
kv a4_panel_probe_blocks "$(probe_headers "$LOG_A")"
shot "lifecycle-a4-panel-open"
mark a4_panel_open

echo "== A2. 面板里发一句话，等一条非空回复（G9 的对照组：此时日志区不该有空引导语）=="
PROMPT1="你好，用一句话介绍你自己。"
body=$(printf '{"text":"%s"}' "$(vb_json_str "$PROMPT1")")
cnt_before=$(log_count "$LOG_A" '[yumoai-ai] 本轮回复')
mark round1_send
resp=$(vb_post /api/input/text "$body")
echo "> /api/input/text（第 1 轮）=> $resp"
kv input_1 "$resp"
resp=$(vb_post /api/input/key '{"key":"ENTER"}')
echo "> /api/input/key ENTER（第 1 轮）=> $resp"
kv enter_1 "$resp"
chars=""; line=""
for ((i = 1; i <= 240; i++)); do
    cnt_now=$(log_count "$LOG_A" '[yumoai-ai] 本轮回复')
    if [ "${cnt_now:-0}" -gt "${cnt_before:-0}" ]; then
        line=$(grep -aF '[yumoai-ai] 本轮回复' "$LOG_A" | tail -n 1)
        chars=$(printf '%s' "$line" | sed -n 's/.*本轮回复 \([0-9][0-9]*\) 字.*/\1/p')
        break
    fi
    sleep 1
done
mark round1_done
kv reply_chars_1 "${chars:-timeout}"
kv reply_line_1 "$line"
if [ -n "$chars" ] && [ "$chars" -gt 0 ] 2>/dev/null; then
    say "第 1 轮：收到回复 $chars 字（等 $((i - 1)) 秒）"
else
    say "【注意】第 1 轮没等到非空回复（最后一行：${line:-<空>}）"
fi
shot "lifecycle-a2-after-reply"
# G9 对照组：面板开着、日志区有内容时，`.ya-empty` 必须不在场。
probe_block "$LOG_A" a2-with-reply 3 || true
echo "  A2 块里的空引导语行：$(probe_line "$PROBE_DIR/a2-with-reply.txt" "rect doc=$DOC_CHAT sel=#ya-log .ya-empty ")||<无>"
kv a2_empty_line "$(probe_line "$PROBE_DIR/a2-with-reply.txt" "rect doc=$DOC_CHAT sel=#ya-log .ya-empty " || true)"
mark a2_done

echo "== A5. 按 ESC 关面板（G8）=="
resp=$(vb_post /api/input/key '{"key":"ESC"}')
echo "> /api/input/key ESC => $resp"
kv key_esc_a "$resp"
esc_closed=0
if wait_screen_gone 'ChatScreen' 30; then esc_closed=1; fi
kv esc_closed "$esc_closed"
st_esc=$(vb_get /api/screen/state)
kv screen_after_esc "$st_esc"
case "$st_esc" in
    *PauseScreen*) say "【注意】Esc 之后停在暂停菜单（G8 要的是直接回世界）" ;;
esac
probe_block "$LOG_A" a5-after-esc 3 || true
shot "lifecycle-a5-after-esc"
mark a5_esc

echo "== A3. 探针 dump 一次：HUD 该在右上角或左下角，矩形在视口里 =="
resp=$(vb_cmd '/yumoai uirects')
echo "> /yumoai uirects => $resp"
kv cmd_uirects_a "$resp"
probe_block "$LOG_A" a3-uirects 3 || true
kv a3_probe_blocks "$(probe_headers "$LOG_A")"
mark a3_uirects

echo "== A6. /yumoai hud off（G11：HUD 矩形该消失）=="
resp=$(vb_cmd '/yumoai hud off')
echo "> /yumoai hud off => $resp"
kv cmd_hud_off_a "$resp"
probe_block "$LOG_A" a6-hud-off 3 || true
kv hud_off_cmd_line "$(grep -aF '[yumoai-ai] 指令 /yumoai hud off 收到' "$LOG_A" 2>/dev/null | tail -n 1)"
mark a6_hud_off

echo "== A7. /yumoai hud on（G11：HUD 矩形该回来）=="
resp=$(vb_cmd '/yumoai hud on')
echo "> /yumoai hud on => $resp"
kv cmd_hud_on_a "$resp"
probe_block "$LOG_A" a7-hud-on 3 || true
kv hud_on_cmd_line "$(grep -aF '[yumoai-ai] 指令 /yumoai hud on 收到' "$LOG_A" 2>/dev/null | tail -n 1)"
mark a7_hud_on

echo "== A8. /yumoai hud pos top-right 8 8（G11：矩形真到右上角）=="
resp=$(vb_cmd '/yumoai hud pos top-right 8 8')
echo "> /yumoai hud pos top-right 8 8 => $resp"
kv cmd_hud_pos_a "$resp"
probe_block "$LOG_A" a8-hud-pos-tr 3 || true
mark a8_hud_pos

echo "== A9. 配置文件里该是 anchor=TOP_RIGHT offsetX=8 offsetY=8 =="
sleep 1
kv cfg_toml_path "$CFG_TOML"
if [ -f "$CFG_TOML" ]; then
    kv cfg_hud_anchor "$(cfg_get anchor)"
    kv cfg_hud_offsetx "$(cfg_get offsetX)"
    kv cfg_hud_offsety "$(cfg_get offsetY)"
    kv cfg_hud_enabled "$(cfg_get enabled)"
    cp "$CFG_TOML" "$VB_OUT_DIR/yumoai-client.toml" || true
else
    say "【注意】配置文件还没落地：$CFG_TOML"
    kv cfg_toml_missing 1
fi
mark a9_cfg

echo "== A8b. 挪回 top-left 8 8（给 A11 的点击制造一个「点对了才会变」的可观测变化）=="
resp=$(vb_cmd '/yumoai hud pos top-left 8 8')
echo "> /yumoai hud pos top-left 8 8 => $resp"
kv cmd_hud_pos_tl_a "$resp"
probe_block "$LOG_A" a8b-hud-pos-tl 3 || true
sleep 1
kv cfg_hud_anchor_before_tap "$(cfg_get anchor)"
kv cfg_toml_mtime_before_tap "$(stat -c %Y "$CFG_TOML" 2>/dev/null || echo na)"
mark a8b_hud_pos_tl

echo "== A10. /yumoai config 开设置页（G11：保存按钮、重启按钮都在面板里）=="
resp=$(vb_cmd '/yumoai config')
echo "> /yumoai config => $resp"
kv cmd_config_a "$resp"
cfg_panel=0
if wait_screen 'YumoAiConfigScreen' 20; then cfg_panel=1; fi
kv cfg_panel_a "$cfg_panel"
echo "> /api/screen/state（设置页）=> $(vb_get /api/screen/state)"
probe_block "$LOG_A" a10-config 3 || true
shot "lifecycle-a10-config"
mark a10_config

echo "== A11. 点设置页里的右上角锚点 + 保存（SOFT：点不动就照实记，不当绿也不当红）=="
# InputInjector.tap 走 LogicalCursor.moveToGui 后交给当前 screen，收的是 **GUI 坐标**
# （探针打的矩形也是 GUI 像素），所以直接点矩形中心，不乘 guiScale。
anchor_btn=$(probe_line "$PROBE_DIR/a10-config.txt" "btn doc=$DOC_CFG id=ya-anchor-top-right ")
save_btn=$(probe_line "$PROBE_DIR/a10-config.txt" "btn doc=$DOC_CFG id=ya-save ")
kv a11_anchor_btn_line "$anchor_btn"
kv a11_save_btn_line "$save_btn"
# 设置页是滚动列表：把可视滚动区与锚点按钮的位置都记下来，点不动时能一眼看出是「折叠线以下」。
kv a11_scroll_rect "$(probe_line "$PROBE_DIR/a10-config.txt" "rect doc=$DOC_CFG sel=.ya-config-scroll ")"
tap_mode=""
if [ -z "$anchor_btn" ] || [ -z "$save_btn" ]; then
    say "【注意】设置页里没量到锚点/保存按钮的矩形，A11 记 SOFT（不判红）"
    kv a11_tap_result "skipped_no_buttons"
else
    ax=$(rect_num "$anchor_btn" x); aw=$(rect_num "$anchor_btn" w)
    ay=$(rect_num "$anchor_btn" y); ah=$(rect_num "$anchor_btn" h)
    sx=$(rect_num "$save_btn" x); sw=$(rect_num "$save_btn" w)
    sy=$(rect_num "$save_btn" y); sh=$(rect_num "$save_btn" h)
    # 字段取不到时按 0 处理，别让算术报错（门禁会看到 a11_tap_result=failed 的 SOFT 记录）。
    ax=${ax:-0}; aw=${aw:-0}; ay=${ay:-0}; ah=${ah:-0}
    sx=${sx:-0}; sw=${sw:-0}; sy=${sy:-0}; sh=${sh:-0}
    ax=$(( ax + aw / 2 ))
    ay=$(( ay + ah / 2 ))
    sx=$(( sx + sw / 2 ))
    sy=$(( sy + sh / 2 ))
    kv a11_tap_xy "$ax/$ay -> $sx/$sy"
    resp=$(vb_post /api/input/tap "{\"x\":$ax,\"y\":$ay}")
    echo "> /api/input/tap 锚点 => $resp"
    tap_mode=$(printf '%s' "$resp" | sed -n 's/.*"mode":"\([^"]*\)".*/\1/p')
    kv a11_anchor_tap_resp "$resp"
    kv a11_anchor_tap_mode "${tap_mode:-na}"
    sleep 1
    resp=$(vb_post /api/input/tap "{\"x\":$sx,\"y\":$sy}")
    echo "> /api/input/tap 保存 => $resp"
    kv a11_save_tap_resp "$resp"
    kv a11_save_tap_mode "$(printf '%s' "$resp" | sed -n 's/.*"mode":"\([^"]*\)".*/\1/p')"
    sleep 2
    kv cfg_toml_mtime_after_tap "$(stat -c %Y "$CFG_TOML" 2>/dev/null || echo na)"
    anchor_after=$(cfg_get anchor)
    kv cfg_hud_anchor_after_tap "$anchor_after"
    probe_block "$LOG_A" a11-after-tap 3 || true
    hud_after=$(hud_rect_line "$PROBE_DIR/a11-after-tap.txt")
    kv a11_hud_rect_after_tap "$hud_after"
    if [ "$anchor_after" = "TOP_RIGHT" ]; then
        kv a11_tap_result "worked"
        say "A11：点动配置页保存，HUD 回到右上角"
    else
        kv a11_tap_result "failed"
        kv a11_tap_blocked_reason "设置页是滚动列表，四个贴角按钮默认滚到顶时在折叠线以下（见 a11_scroll_rect）；脚手架没有滚轮注入接口，/api/input/tap 点不到被 .ya-config-scroll 滚出可视区的控件（docs/reports/config-page.md §5）"
        say "【注意】A11 点完配置还是 ${anchor_after:-<读不到>}，记 SOFT（原因见 a11_tap_blocked_reason）"
    fi
fi
mark a11_tap

# 点不动就把锚点用指令复位，别让 G11 的「重开后仍在」被 A11 的失败带崩（A11 只记 SOFT）。
after_anchor=$(cfg_get anchor)
if [ "$after_anchor" != "TOP_RIGHT" ]; then
    say "A11 没成，用指令把锚点复位成 top-right 8 8（保证 G11 判的是「重开后仍在」而不是 A11 的点击）"
    resp=$(vb_cmd '/yumoai hud pos top-right 8 8')
    kv cmd_hud_restore_a "$resp"
    kv a11_restored_by_command 1
    sleep 1
fi
# 关掉设置页（Esc 回世界），段 A 收尾前再拍一张带 HUD 的帧。
vb_post /api/input/key '{"key":"ESC"}' >/dev/null 2>&1 || true
wait_screen_gone 'YumoAiConfigScreen' 20 || true
shot "lifecycle-a-seg1-end"
probe_block "$LOG_A" a11-seg1-end 3 || true
mark seg_a_end

echo "== 段 A 收尾：停客户端，日志另存（client.sh start 会清空 VB_RUN_LOG）=="
cp "$LOG_A" "$SEG1_TXT" 2>/dev/null || true
# G10 的对照：段 A 结束时引擎该还在跑（第二段还会再数一次）。
kv engine_procs_seg1_end "$(llama_count)"
pgrep -af 'llama-server' >"$VB_OUT_DIR/llama-procs-seg1-end.txt" 2>/dev/null || true
stop_client seg-a
mark seg_a_stop

echo "== 4. 段 B：重启客户端，验「对话清空 / HUD 还在 / 退出后引擎消失」=="
export YUMOAI_DEBUG_UIRECTS=1
start_client "$LOG_B" seg-b || {
    kv scene fail_start_seg_b
    cp "$LOG_A" "$SEG1_TXT" 2>/dev/null || true
    exit 1
}
mark seg_b_start

echo "== B3. 进同一个存档（不建新的，验的就是「重开游戏」这条）=="
resp=$(vb_post /api/game/enter "{\"world\":\"$WORLD\"}")
echo "> /api/game/enter => $resp"
kv enter_world_b "$resp"
case "$resp" in
    *'"ok":true'*) ;;
    *) say "【注意】进存档没成功，照实记，门禁会判红" ;;
esac
sleep 2
echo "> /api/screen/state（段 B 进世界后）=> $(vb_get /api/screen/state)"
mark seg_b_world

echo "== B4. 不碰任何指令，先看 HUD 还在不在右上角 8 8（G11 的重开部分）=="
probe_block "$LOG_B" b4-hud-fresh 4 || true
kv b4_probe_blocks "$(probe_headers "$LOG_B")"
shot "lifecycle-b4-hud-fresh"
mark b4_hud_fresh

echo "== B5. 按 V 开面板：日志区该只剩空引导语（G9）=="
resp=$(vb_post /api/input/key '{"key":"V"}')
echo "> /api/input/key V => $resp"
kv key_v_b "$resp"
panel_v_b=0
if wait_screen 'ChatScreen' 20; then panel_v_b=1; fi
kv panel_v_b "$panel_v_b"
echo "> /api/screen/state（段 B V 之后）=> $(vb_get /api/screen/state)"
if [ "$panel_v_b" -ne 1 ]; then
    shot "lifecycle-b-panel-open-failed"
    kv scene fail_panel_b
    cp "$LOG_B" "$SEG2_TXT" 2>/dev/null || true
    exit 1
fi
probe_block "$LOG_B" b5-panel-empty 3 || true
shot "lifecycle-b5-panel-empty"
kv b5_empty_line "$(probe_line "$PROBE_DIR/b5-panel-empty.txt" "rect doc=$DOC_CHAT sel=#ya-log .ya-empty " || true)"
mark b5_panel_empty

echo "== B6. /yumoai on 起引擎（第二段的新进程，等它就绪）=="
resp=$(vb_cmd '/yumoai on')
echo "> /yumoai on => $resp"
kv cmd_on_b "$resp"
engine_ready_b=0
for ((i = 1; i <= 240; i++)); do
    if grep -aqF '[yumoai-ai] 引擎就绪，端口' "$LOG_B" 2>/dev/null; then
        engine_ready_b=1
        say "段 B 引擎就绪（第 $i 次轮询，约 $((i - 1)) 秒）"
        break
    fi
    if grep -aqF '[yumoai-ai] 启动引擎失败' "$LOG_B" 2>/dev/null; then
        say "【失败】段 B 客户端日志出现「启动引擎失败」"
        break
    fi
    sleep 1
done
kv engine_ready_b "$engine_ready_b"
kv engine_ready_line_b "$(grep -aF '[yumoai-ai] 引擎就绪，端口' "$LOG_B" 2>/dev/null | tail -n 1)"
if [ -f "$ENGINE_LOG" ]; then tail -n 60 "$ENGINE_LOG" >"$VB_OUT_DIR/engine-server-tail-b.txt" || true; fi
mark b6_engine_ready

echo "== B7. 场景结束时引擎进程数（G10 的对照：此刻必须 ≥1，门禁在客户端停掉后再数一次）=="
sleep 1
procs_b=$(llama_count)
kv engine_procs_seg2_end "$procs_b"
pgrep -af 'llama-server' >"$VB_OUT_DIR/llama-procs-seg2-end.txt" 2>/dev/null || true
say "段 B 结束时 llama-server 进程数：$procs_b"
shot "lifecycle-b7-seg2-end"
mark seg_b_end

echo "== 段 B 收尾：停客户端，日志另存 =="
cp "$LOG_B" "$SEG2_TXT" 2>/dev/null || true
stop_client seg-b
mark seg_b_stop

if [ "$panel_v_a" -ne 1 ] || [ "$panel_v_b" -ne 1 ] || [ "$engine_ready" -ne 1 ] || [ "$engine_ready_b" -ne 1 ]; then
    kv scene fail_stage
    say "【失败】有阶段没做成；图与日志已留，照实报，门禁会判红"
    exit 1
fi
kv scene ok
say "完成。scene.txt："
sed 's/^/  /' "$SCENE_TXT"
say "分段计时："
sed 's/^/  /' "$PHASE_TXT"