#!/usr/bin/env bash
# 场景：对话面板 + 真 LLM 引擎（scene = yumoai/chat-panel-e2e）
#
# 与 chat-panel 的区别：这一条真的在云端拉起 llama-server（CPU 推理），在面板里发 3 句话、
# 等 3 条非空回复，再把面板连回复一起拍下来。判红全在 chat-panel-e2e-gate.sh 里读日志断言；
# 本脚本只负责「把状态做出来、把证据留下来」。
#
# 引擎怎么接（LOCAL 分支，走产品自己的路径解析）：
#   模组 EnginePaths 把「本机引擎」固定解析成 <gameDir>/yumoai-ai/bin/llama-server.exe，
#   模型取 <gameDir>/yumoai-ai/models/ 里按名字排序第一个 .gguf。这里把 llama.cpp 官方
#   Linux 构建解压进去、把 llama-server 改名成客户端硬编码的 llama-server.exe（ELF 靠 magic
#   跑，跟扩展名无关），再 /yumoai on 让模组自己起进程（它自己的 waitHealthy + selfCheck）。
#   为什么不走 share.manualNodes（MANUAL 分支）：MANUAL 要求模型标识（文件名|字节数|短哈希）
#   与客户端算出来的完全一致，模型还得在客户端启动前摆好并被配置认识，绕路更多；LOCAL 链路
#   更短，而且验证的正是产品在 Linux 上真能拉起引擎这条主路径。
#   云端 runner 没有 CUDA，HardwarePreset 会把 autoStart 判成 false，所以必须显式 /yumoai on。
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
WORLD="${VB_WORLD_NAME:-visual-chat-panel-e2e}"
SHOT_DIR="${VB_SHOT_DIR:-${VB_OUT_DIR}/shots}"
STATS_PY="${VB_LIB_DIR}/png_stats.py"
RESAMPLE="${VB_OUT_DIR}/resample.tsv"
SCENE_TXT="${VB_OUT_DIR}/scene.txt"
PHASE_TXT="${VB_OUT_DIR}/phase-timing.tsv"
LOG="${VB_RUN_LOG:-${VB_OUT_DIR}/client.log}"

# 引擎与模型（与 .github/workflows/build.yml 的 e2e job 同一套版本，cloud 侧已实证可用）
LLAMA_VER="b12972"
LLAMA_TGZ_URL="https://github.com/ggml-org/llama.cpp/releases/download/${LLAMA_VER}/llama-${LLAMA_VER}-bin-ubuntu-x64.tar.gz"
MODEL_NAME="qwen2.5-0.5b-instruct-q4_k_m.gguf"
MODEL_URL="https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/${MODEL_NAME}"
ENGINE_HOME="${VB_RUN_DIR}/yumoai-ai"
ENGINE_BIN="${ENGINE_HOME}/bin"
ENGINE_MODELS="${ENGINE_HOME}/models"
ENGINE_LOG="${ENGINE_HOME}/logs/llama-server.log"
# 下载目录必须放在客户端运行目录（VB_RUN_DIR，云端 = <workspace>/run）下，不能放 VB_OUT_DIR：
# VB_OUT_DIR 会被 reusable workflow 整块上传成 artifact（57 MB 就是这么来的：23 MB 的
# llama.cpp 压缩包 + 解压出来的整个发行目录），而 run 目录不进 artifact。别挪回去。
DL_DIR="${VB_RUN_DIR}/engine-dl"

mkdir -p "$SHOT_DIR" "$VB_OUT_DIR" "$ENGINE_BIN" "$ENGINE_MODELS" "$DL_DIR"
: >"$RESAMPLE"
: >"$SCENE_TXT"
: >"$PHASE_TXT"

say() { printf '[scene] %s\n' "$*"; }
kv() { printf '%s=%s\n' "$1" "$2" >>"$SCENE_TXT"; }

# 分段计时：每一步落一行「名字 <绝对毫秒> <场景开始后毫秒>」，报告里算各段耗时用。
T0=$(date +%s%3N)
mark() {
    local now
    now=$(date +%s%3N)
    printf '%s\t%s\t%s\n' "$1" "$now" "$((now - T0))" >>"$PHASE_TXT"
    say "计时 $1 = $((now - T0)) ms"
}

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

# 带重试的下载：失败重来，最多 3 次（runner 上偶发网络抖动不该让整轮判红）。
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

echo "== 0. 接口自检 =="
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
say "llama-server 在 $SRC_SERVER（同目录文件 $(find "$SRC_DIR" -maxdepth 1 -type f | wc -l) 个）"
# 整个发行目录拷进 bin/：llama-server 依赖同目录的 .so，LD_LIBRARY_PATH 由包装脚本兜住。
cp -a "$SRC_DIR"/. "$ENGINE_BIN"/ || {
    say "【失败】拷贝 llama.cpp 发行目录失败"
    kv scene fail_extract_engine
    exit 1
}
chmod +x "$ENGINE_BIN/llama-server"
mv "$ENGINE_BIN/llama-server" "$ENGINE_BIN/llama-server.real"
# 模组硬编码找 bin/llama-server.exe；这里放一个同名包装脚本，补 LD_LIBRARY_PATH 再 exec 真身，
# 免得 .so 依赖在某些 runner 上因为动态链接器缓存缺失而找不到。
{
    printf '#!/bin/sh\n'
    printf 'set -e\n'
    printf 'DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)\n'
    printf 'export LD_LIBRARY_PATH="$DIR${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"\n'
    printf 'exec "$DIR/llama-server.real" "$@"\n'
} >"$ENGINE_BIN/llama-server.exe"
chmod +x "$ENGINE_BIN/llama-server.exe"
say "引擎已摆好：$ENGINE_BIN/llama-server.exe -> llama-server.real（$(wc -c <"$ENGINE_BIN/llama-server.real") 字节，$(file -b "$ENGINE_BIN/llama-server.real" 2>/dev/null || echo 'file 命令不可用')）"
kv engine_exe "$ENGINE_BIN/llama-server.exe"
kv engine_pkg_bytes "$(wc -c <"$DL_DIR/llama.tgz")"
if command -v readelf >/dev/null 2>&1; then
    kv engine_rpath "$(readelf -d "$ENGINE_BIN/llama-server.real" 2>/dev/null | grep -iE 'RPATH|RUNPATH' | head -3 | tr '\n' ';')"
fi
# 发行目录已整体拷进 $ENGINE_BIN，压缩包 + 解压副本留着只白占 runner 磁盘（模型随后还要下 491 MB）。
# 清理失败不许把整轮判红，所以兜一层 || true。
rm -rf "$DL_DIR" 2>/dev/null || true
say "已清理下载目录 ${DL_DIR}（引擎文件已拷进 ${ENGINE_BIN}）"
mark engine_extract_end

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

echo "== 2. 进世界（单人存档，固定种子 $SEED）=="
VB_HTTP_TIMEOUT=300
resp=$(vb_post /api/game/create "{\"name\":\"$WORLD\",\"seed\":\"$SEED\",\"gamemode\":\"creative\",\"worldType\":\"normal\"}")
echo "> /api/game/create => $resp"
kv create_world "$resp"
case "$resp" in
    *'"ok":true'*) ;;
    *)
        say "【失败】建世界没成功，后面没法拍面板"
        kv scene abort_create_world
        exit 1
        ;;
esac
kv world "$WORLD"
kv seed "$SEED"
# 世界进去后还有几帧地形构建与出生点定位，等它稳下来再操作：
sleep 2
echo "> /api/screen/state（进世界后）=> $(vb_get /api/screen/state)"
mark world_ready

echo "== 3. /yumoai on 拉起本机引擎（LOCAL 分支）+ 等模组自己报就绪 =="
resp=$(vb_cmd '/yumoai on')
echo "> /yumoai on => $resp"
kv cmd_on "$resp"
mark cmd_on_sent

engine_ready=0
for ((i = 1; i <= 240; i++)); do
    if [ -f "$LOG" ] && grep -aqF '[yumoai-ai] 引擎就绪，端口' "$LOG"; then
        engine_ready=1
        say "引擎就绪日志已出现（第 $i 次轮询，约 $((i - 1)) 秒）"
        break
    fi
    if [ -f "$LOG" ] && grep -aqF '[yumoai-ai] 启动引擎失败' "$LOG"; then
        say "【失败】客户端日志出现「启动引擎失败」（第 $i 次轮询）"
        break
    fi
    sleep 1
done
kv engine_ready "$engine_ready"
mark engine_ready_seen

# 引擎自己的启动日志尾部永远是第一手证据，先抄进产物目录（artifact 只收 VB_OUT_DIR）。
if [ -f "$ENGINE_LOG" ]; then
    tail -n 60 "$ENGINE_LOG" >"$VB_OUT_DIR/engine-server-tail.txt"
    say "引擎日志尾部已抄到 engine-server-tail.txt（$(wc -l <"$VB_OUT_DIR/engine-server-tail.txt") 行）"
fi
if [ "$engine_ready" -ne 1 ]; then
    say "【失败】模组没能把引擎拉起来——把相关日志抄进产物目录给报告用"
    grep -a '\[yumoai-ai\]' "$LOG" 2>/dev/null | tail -80 >"$VB_OUT_DIR/engine-fail-client.log" || true
    [ -f "$ENGINE_LOG" ] && cp "$ENGINE_LOG" "$VB_OUT_DIR/engine-fail-server.log" 2>/dev/null || true
    kv scene fail_engine
    exit 1
fi
kv engine_ready_line "$(grep -aF '[yumoai-ai] 引擎就绪，端口' "$LOG" | tail -1)"
kv engine_start_line "$(grep -aF '[yumoai-ai] 启动引擎：' "$LOG" | tail -1)"

echo "== 4. 按 V 开对话面板（KeyMapping open_chat → YumoAiUi.openChat）=="
# 此刻 screen 必须是 null，V 才会走 KeyMapping 那条路（有界面时按键被界面吃掉）。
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
    shot "chat-panel-e2e-v-failed"
    say "诊断：用 /yumoai plandemo 再试一次（它内部会 openChat），只为区分是哪条路坏了"
    resp=$(vb_cmd '/yumoai plandemo')
    echo "> /yumoai plandemo => $resp"
    diag=0
    if wait_screen 'ChatScreen' 20; then diag=1; fi
    say "诊断结论：命令开面板=$diag（1=面板本身能开，坏的是 V 键注入这条路；0=面板本身打不开）"
    kv panel_v 0
    kv panel_via_command "$diag"
    kv scene fail_panel
    exit 1
fi
kv panel_v 1
mark panel_open

echo "== 5. 面板里发 3 句话，每句等一条非空回复 =="
# 回复完成没有专门日志，产品里补了一条「[yumoai-ai] 本轮回复 N 字（截断=…）」，
# 只在回复真的写进历史时打，正好拿来判「有没有非空回复」。
reply_round() {
    local n="$1" prompt="$2" body cnt_before cnt_now line chars i
    body=$(printf '{"text":"%s"}' "$(vb_json_str "$prompt")")
    cnt_before=$(grep -acF '[yumoai-ai] 本轮回复' "$LOG" 2>/dev/null)
    cnt_before=${cnt_before:-0}
    mark "round${n}_send"
    resp=$(vb_post /api/input/text "$body")
    echo "> /api/input/text（第 $n 轮）=> $resp"
    kv "input_$n" "$resp"
    resp=$(vb_post /api/input/key '{"key":"ENTER"}')
    echo "> /api/input/key ENTER（第 $n 轮）=> $resp"
    kv "enter_$n" "$resp"
    chars=""
    line=""
    for ((i = 1; i <= 240; i++)); do
        cnt_now=$(grep -acF '[yumoai-ai] 本轮回复' "$LOG" 2>/dev/null)
        cnt_now=${cnt_now:-0}
        if [ "$cnt_now" -gt "$cnt_before" ]; then
            line=$(grep -aF '[yumoai-ai] 本轮回复' "$LOG" | tail -1)
            chars=$(printf '%s' "$line" | sed -n 's/.*本轮回复 \([0-9][0-9]*\) 字.*/\1/p')
            break
        fi
        sleep 1
    done
    mark "round${n}_done"
    kv "reply_chars_$n" "${chars:-timeout}"
    kv "reply_line_$n" "$line"
    if [ -n "$chars" ] && [ "$chars" -gt 0 ] 2>/dev/null; then
        say "第 $n 轮：收到回复 $chars 字（等 $((i - 1)) 秒）"
        return 0
    fi
    say "【注意】第 $n 轮没等到非空回复（最后一行：${line:-<空>}）"
    return 1
}

round_ok=0
# 第 1 轮仍用中文：顺带证明中文链路通。云端客户端没装中文字体，截图里中文是方块，
# 所以第 2、3 轮改用英文提问，好在截图里看到模型真的吐出可读的正文。
reply_round 1 "你好，用一句话介绍你自己。" && round_ok=$((round_ok + 1))
reply_round 2 "1+1=? Answer with the digit only." && round_ok=$((round_ok + 1))
reply_round 3 "In one short English sentence, what can you do?" && round_ok=$((round_ok + 1))
kv reply_rounds_ok "$round_ok"
kv screen_after "$(vb_get /api/screen/state)"

echo "== 6. 探针：把视口与元素矩形写进客户端日志（证明面板没崩、布局没超视口）=="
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

echo "== 7. 拍一张带回复的面板帧 =="
sleep 1
shot "chat-panel-e2e"

hdr=$(grep -a 'uirects window=' "$LOG" 2>/dev/null | tail -1)
kv probe_header "$hdr"
kv shot "${SHOT_DIR%/}/chat-panel-e2e.png"

# 收尾前再抄一次引擎日志尾部（含本轮请求记录）。
if [ -f "$ENGINE_LOG" ]; then
    tail -n 120 "$ENGINE_LOG" >"$VB_OUT_DIR/engine-server-tail.txt" || true
fi

if [ "$round_ok" -ne 3 ]; then
    kv scene fail_reply
    say "【失败】3 轮里有 $((3 - round_ok)) 轮没拿到非空回复；图与日志已留，照实报。"
    exit 1
fi
kv scene ok
say "完成。scene.txt："
sed 's/^/  /' "$SCENE_TXT"
say "分段计时："
sed 's/^/  /' "$PHASE_TXT"
