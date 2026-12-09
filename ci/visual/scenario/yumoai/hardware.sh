#!/usr/bin/env bash
# =============================================================================
# 场景：硬件判定配置拆分（config/yumoai-hardware.toml）的真机验收 H2–H7。
#
# 背景：PR #6 把「首次按本机硬件探测出来的结论」从主配置 yumoai-client.toml 拆到
# 独立的 yumoai-hardware.toml。代码与单测都绿了，但 H2–H7 六条真机验收没跑过。
# 本场景在云端 runner 上用「多次重启客户端 + 直接读写 config/ 下的 toml」来验这六条，
# 不开本机窗口、不下载引擎、全程不 /yumoai on（不碰引擎，只验配置文件）。
#
# 客户端由本脚本自管：workflow 在场景前已经起好一个客户端，这里先把它停掉
# （VB_XVFB_PID= 传空，保 Xvfb 活着，只杀游戏 JVM），之后每个检查阶段
# stop → 按需改文件 → start → 等就绪。每次 start 换一个 VB_RUN_LOG 名字，
# 因为 client.sh start 会 `: >"$VB_RUN_LOG"` 把它清空。
#
# 读数写进 scene.txt（门禁按 kv 名读）；各段客户端日志留在
# ci-visual-out/<scene>/client-<阶段>.log（门禁读它们查 warn / 探测行）。
#
# 配置目录是 $VB_RUN_DIR/config（runner 上就是真实游戏目录），直接 cat/sed 读写，
# 不走 HTTP。六条验收的细节见工单 yumoai-cloud-hardware.md，别简化。
# =============================================================================
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${VB_LIB_DIR:?VB_LIB_DIR 没设置（应由 visual-shot.yml 注入）}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

mkdir -p "$VB_OUT_DIR" "$VB_SHOT_DIR" 2>/dev/null || true

SCENE_TXT="${VB_OUT_DIR}/scene.txt"
: >"$SCENE_TXT"

CONFIG_DIR="$VB_RUN_DIR/config"
HW="$CONFIG_DIR/yumoai-hardware.toml"
CLIENT="$CONFIG_DIR/yumoai-client.toml"
LAYOUT_FLAG="$VB_RUN_DIR/yumoai-debug-layout.on"   # 开 YumoAiLayoutDump（H7 用）
TAP_RESP_F="$VB_OUT_DIR/.tap-resp"                 # tap_by_probe 的旁路输出（子在 shell 里跑，不能再回写调用方变量）
TAP_HIT_F="$VB_OUT_DIR/.tap-hit"
SEED="${VB_WORLD_SEED:-20261208}"

PHASE_NO=0
LOG=""                                              # 当前阶段客户端日志
T0=$(date +%s%3N)

say() { printf '[scene] %s\n' "$*"; }
kv()  { printf '%s=%s\n' "$1" "$2" >>"$SCENE_TXT"; }
mark() {
  local now; now=$(date +%s%3N)
  printf '%s\t%s\t%s\n' "$1" "$now" "$((now - T0))" >>"${VB_OUT_DIR}/phase-timing.tsv"
}

# ---- toml 读取小工具 -------------------------------------------------------
# 取 hardware 文件里某个键的值（顶层扁平键，形如 `key = value`）
hw_field() {
  sed -nE "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*(.*)[[:space:]]*$/\1/p" "$HW" 2>/dev/null | tail -1
}
hw_has() { grep -qE "^[[:space:]]*$1[[:space:]]*=" "$HW" 2>/dev/null; }

# 把一份 toml 的「键名」抽成排序去重的一行（忽略注释与空行），给 H3 对比用
toml_keys() {
  grep -vE '^[[:space:]]*(#|$)' "$1" 2>/dev/null \
    | sed -nE 's/^[[:space:]]*([A-Za-z0-9_]+)[[:space:]]*=.*/\1/p' | sort -u | tr '\n' ' '
}

# 数某文件里匹配某正则的行数（文件缺失/无匹配都回 "0"）
count_matches() {
  local n
  n=$(grep -cE "$2" "$1" 2>/dev/null)
  printf '%s' "${n:-0}"
}

# 日志里 WARN/ERROR 行数，以及其中跟配置/硬件相关的行数
warn_lines()        { count_matches "$1" 'WARN|ERROR'; }
config_warn_lines() { local m; m=$(grep -E 'WARN|ERROR' "$1" 2>/dev/null | grep -ciE 'config|hardware|toml|parse|night|纠正|保存|探测|加载|配置'); printf '%s' "${m:-0}"; }

# 配置加载器/mod 自己就 yumoai-hardware.toml 发的 warn（按文件名精确匹配，别数满屏的 mixin/字体 warn）。
# 实测两种形态各一次：
#   语法错 + 可写 → `Failed to load config yumoai-hardware.toml: ...ParsingException... Attempting to recreate`
#   合法但缺键/不可写 → `Configuration file .../yumoai-hardware.toml is not correct. Correcting`
hw_warn_lines() { local m; m=$(grep -E 'WARN|ERROR' "$1" 2>/dev/null | grep -cF 'yumoai-hardware.toml'); printf '%s' "${m:-0}"; }

# 客户端是否还活着（/api/health 里 client:true）
client_alive_probe() {
  if vb_get /api/health 2>/dev/null | grep -q '"client":true'; then echo yes; else echo no; fi
}

# ---- 客户端生命周期 --------------------------------------------------------
# 停掉当前客户端，但保 Xvfb（VB_XVFB_PID= 传空，client.sh stop 就不杀 Xvfb）。
stop_client() {
  say "── 停当前客户端（保 Xvfb）──"
  VB_XVFB_PID= bash "$VB_LIB_DIR/client.sh" stop 2>&1 | tail -3 || true
}

# 设置本阶段的日志名并 export 给 client.sh start（start 会清空它）。
# 调用前必须先 stop_client 并改好文件。
begin_phase() {
  local tag="$1"
  PHASE_NO=$((PHASE_NO + 1))
  LOG="${VB_OUT_DIR}/client-${tag}.log"
  export VB_RUN_LOG="$LOG"
  kv "${tag}.log" "$LOG"
  mark "${tag}.begin"
}

# 起客户端并等 HTTP 就绪（client.sh start 内部轮询 /api/health 的 client:true）。
start_client() {
  say "── 起客户端，日志 $LOG ──"
  if ! bash "$VB_LIB_DIR/client.sh" start; then
    say "【失败】客户端没起来，日志尾 60 行："
    tail -n 60 "$LOG" 2>&1 || true
    return 1
  fi
  # 给 mod 一点时间把配置处理完（探测/重建发生在 FML 加载期，HTTP 就绪时基本已完成）
  sleep 2
  return 0
}

# 等 hardware 文件出现（删档阶段的具体证据），最多 ~120s
wait_hw_file() {
  local i
  for ((i = 0; i < 120; i++)); do
    [ -f "$HW" ] && return 0
    sleep 1
  done
  return 1
}

# 等日志里出现某行（定长匹配），最多 $3 秒
wait_log() {
  local i
  for ((i = 0; i < $3; i++)); do
    grep -aqF "$2" "$1" 2>/dev/null && return 0
    sleep 1
  done
  return 1
}

# /api/state 的 HTTP 状态码（scaffold 对 /api/state 永远回 200，这里只是确认服务活着）
state_code() {
  curl -s -o /dev/null -w '%{http_code}' --max-time 20 "$VB_BASE/api/state" 2>/dev/null || echo 000
}

# 某行日志出现的次数（tail 用；grep -c 没命中时只打 0，不要接 || echo 0，否则拿到 "0\n0"）
line_count() {
  local n
  n="$(grep -acF "$1" "$2" 2>/dev/null)"
  printf '%s' "${n:-0}"
}

# 按「点击探测」日志找真正能点中按钮的点并 tap 一枪。
# 为什么要扫：按钮外面套了 .ya-row DIV，tap 打矩形中心会先命中外层 DIV（不可交互），
# YumoAiInjection 于是不吃这次点击（scaffold 回 mode=screen-event），开关不翻。
# 实测 ya-autostart 矩形 (127,147)-(297,166)，而 .ya-row DIV 从 y=157 起盖住下半截，
# 所以从中心往上竖扫几步，每枪后读 injectClick 的探测行，看到「可交互=true」且命中期望元素才算成。
# 命中那一枪本身已完成点击（mousedown+mouseup），不要再补一枪。
# $1=guiX $2=guiY $3=期望命中的 id 片段（如 ya-autostart），回显 "x,y"（成功）或空串（全没命中）。
# 命中即停：再补枪会把开关又翻回去。第三参数只用来标注「命中的是不是期望元素」。
# 函数在 $(...) 子 shell 里跑，所以回包/探测行写文件（$TAP_RESP_F/$TAP_HIT_F）给调用方取。
tap_by_probe() {
  local gx="$1" gy="$2" want="$3" n0 out line dy i=0
  : >"$TAP_RESP_F"; : >"$TAP_HIT_F"
  for dy in 0 3 6 10 14; do
    i=$((i + 1))
    n0="$(line_count '[yumoai-ai] 点击探测' "$LOG")"
    out="$(vb_post /api/input/tap '{"x":'"$gx"',"y":'"$((gy - dy))"'}' 2>/dev/null || true)"
    printf '%s' "$out" >"$TAP_RESP_F"
    sleep 1
    if [ "$(line_count '[yumoai-ai] 点击探测' "$LOG")" -gt "$n0" ]; then
      line="$(grep -aF '[yumoai-ai] 点击探测' "$LOG" 2>/dev/null | tail -1)"
      printf '%s' "$line" >"$TAP_HIT_F"
      kv "h7.try$i" "y=$((gy - dy)) $(printf '%s' "$line" | head -c 180)"
      case "$line" in
        *可交互=true*)
          # 命中就停：继续补枪会把开关再翻回去，宁可记一次「命中的不是期望元素」让门禁 SOFT
          case "$line" in
            *"$want"*) kv "h7.hit_match$i" yes ;;
            *) kv "h7.hit_match$i" "other:$(printf '%s' "$line" | head -c 120)" ;;
          esac
          printf '%s,%s' "$gx" "$((gy - dy))"
          return 0
          ;;
      esac
    else
      kv "h7.try$i" "y=$((gy - dy)) 无探测行 out=$(printf '%s' "$out" | head -c 120)"
    fi
  done
  return 1
}

# =============================================================================
say "================ 硬件配置拆分验收 H2–H7 开始 ================"
kv scene hardware
kv config_dir "$CONFIG_DIR"
kv hw_path "$HW"
kv client_path "$CLIENT"
kv env_uid "$(id -u 2>/dev/null || echo '?')"
kv env_os "$(uname -s 2>/dev/null || echo '?')"
kv env_run_dir "$VB_RUN_DIR"

# 开布局 dump（H7 要点配置页拿按钮 GUI 坐标）；文件最省事，客户端工作目录就是 run/
touch "$LAYOUT_FLAG" 2>/dev/null || true

# -----------------------------------------------------------------------------
# 阶段 1：H2（首次生成）+ H3（主配置不被动）+ H4b（删档即重探）
#   一次「改 client.toml + 删 hardware + 重启」同时验三条：
#     H2 ：hardware 重建、probed=true、有 vramTotalMb/source、日志有首次探测行
#     H3 ：engine.port 改 11999 后重启仍在、玩家设置键一条没少
#     H4b：删档重探后 engineAutoStart 回到本机判定值（记录实际值，不硬编）
# -----------------------------------------------------------------------------
say "=== 阶段1：H2 首次生成 + H3 主配置不被动 + H4b 删档重探 ==="
stop_client

# H3 前置：快照改前的 client.toml，把 engine.port 手改成 11999
if [ -f "$CLIENT" ]; then
  cp "$CLIENT" "$VB_OUT_DIR/client-toml-before.toml"
  kv h3.client_exists yes
  kv h3.keys_before "$(toml_keys "$CLIENT")"
  kv h3.port_before "$(sed -nE 's/^[[:space:]]*port[[:space:]]*=[[:space:]]*([0-9]+).*/\1/p' "$CLIENT" | tail -1)"
  # 只改 [engine] 下的 port（client.toml 里 port 作为键只出现一次）
  sed -i -E 's/^([[:space:]]*)port[[:space:]]*=.*/\1port = 11999/' "$CLIENT"
  say "已把 engine.port 改成 11999"
else
  kv h3.client_exists no
  say "【警告】client.toml 不存在，H3 跳过端口对比"
fi

# H2/H4b 前置：删掉 hardware 文件，逼下次启动重新探测
rm -f "$HW"
say "已删除 $HW"

begin_phase reprobe
if start_client; then
  kv reprobe.start ok
  if wait_hw_file; then
    kv reprobe.file_recreated yes
    # 客户端自己生成的那份（NeoForge 写盘、注释齐全、加载器认为 isCorrect）留一份存档：
    # H6 要用它造「能读、内容合法、但真写不进去」的文件（手写的没有注释，必被判「要纠正」）。
    if cp "$HW" "$VB_OUT_DIR/hw-generated.toml" 2>/dev/null; then
      kv reprobe.generated_copy yes
    else
      kv reprobe.generated_copy no
    fi
  else
    kv reprobe.file_recreated no
    kv reprobe.generated_copy no
  fi
  kv reprobe.probed   "$(hw_field probed)"
  kv reprobe.vram     "$(hw_field vramTotalMb)"
  kv reprobe.source   "$(hw_field source)"
  kv reprobe.has_vram   "$(hw_has vramTotalMb && echo yes || echo no)"
  kv reprobe.has_source "$(hw_has source && echo yes || echo no)"
  kv reprobe.autostart "$(hw_field engineAutoStart)"
  kv reprobe.share     "$(hw_field shareEnabled)"
  kv reprobe.slots     "$(hw_field shareMaxSlots)"
  # 首次探测日志行
  if grep -aqF '[yumoai-ai] 首次硬件探测：' "$LOG" 2>/dev/null; then
    kv reprobe.probe_log yes
    kv reprobe.probe_line "$(grep -aF '[yumoai-ai] 首次硬件探测：' "$LOG" | tail -1)"
  else
    kv reprobe.probe_log no
  fi
  # H3 改后快照
  if [ -f "$CLIENT" ]; then
    cp "$CLIENT" "$VB_OUT_DIR/client-toml-after.toml"
    kv h3.client_exists_after yes
    kv h3.keys_after "$(toml_keys "$CLIENT")"
    kv h3.port_after "$(sed -nE 's/^[[:space:]]*port[[:space:]]*=[[:space:]]*([0-9]+).*/\1/p' "$CLIENT" | tail -1)"
  else
    kv h3.client_exists_after no
  fi
else
  kv reprobe.start fail
fi
mark reprobe.end

# -----------------------------------------------------------------------------
# 阶段 2：H4a（手改不被覆盖）
#   hardware 写成 probed=true 且 engineAutoStart=false → 重启 → 仍是这两值
#   （probed=true 时 applyHardwarePresetOnce 直接 return，不会重探覆盖）
# -----------------------------------------------------------------------------
say "=== 阶段2：H4a 手改不被覆盖 ==="
stop_client
cat >"$HW" <<'TOML'
# H4a：人为写成「已探测 + 关掉自动启动」，重启后不应被覆盖
probed = true
vramTotalMb = 4096
source = "h4a-test"
engineAutoStart = false
shareEnabled = false
shareMaxSlots = 1
TOML
chmod 644 "$HW" 2>/dev/null || true
say "已写入 probed=true / engineAutoStart=false"

begin_phase h4a
if start_client; then
  kv h4a.start ok
  kv h4a.probed    "$(hw_field probed)"
  kv h4a.autostart "$(hw_field engineAutoStart)"
  kv h4a.vram      "$(hw_field vramTotalMb)"
  kv h4a.source    "$(hw_field source)"
  # probed=true 时不应再出现首次探测行
  if grep -aqF '[yumoai-ai] 首次硬件探测：' "$LOG" 2>/dev/null; then
    kv h4a.reprobed yes   # 不该发生：出现了说明被覆盖重探
  else
    kv h4a.reprobed no
  fi
else
  kv h4a.start fail
fi
mark h4a.end

# -----------------------------------------------------------------------------
# 阶段 3：H5（坏文件不崩）
#   hardware 写成语法错的 `probed = `（文件可写）→ 重启 →
#   客户端正常（HTTP 通、/api/state 200）、日志一条 warn、文件被重写为合法内容
# -----------------------------------------------------------------------------
say "=== 阶段3：H5 坏文件不崩 ==="
stop_client
printf 'probed = \n' >"$HW"          # 赋值缺右值 = TOML 语法错
chmod 644 "$HW" 2>/dev/null || true  # 可写，NeoForge 纠正时能写盘
say "已写入语法错的 hardware 文件"

begin_phase h5
if start_client; then
  kv h5.start ok
  kv h5.client_alive "$(client_alive_probe)"
  kv h5.state_code   "$(state_code)"
  kv h5.warn_all     "$(warn_lines "$LOG")"
  kv h5.warn_config  "$(config_warn_lines "$LOG")"
  kv h5.warn_hw      "$(hw_warn_lines "$LOG")"
  kv h5.warn_hw_line "$(grep -E 'WARN|ERROR' "$LOG" | grep -F 'yumoai-hardware.toml' | head -1 | cut -c1-300)"
  # 文件是否被重写为合法内容（probed 能被解析出来）
  if hw_has probed; then
    kv h5.file_valid yes
    kv h5.probed "$(hw_field probed)"
  else
    kv h5.file_valid no
  fi
  # 重写后的文件必须六项齐全：只查 probed 会被 NeoForge 的「部分纠正」骗过去
  # （实测跑出来 probed 有值，其余五项全丢）
  kv h5.file_fields "$(toml_keys "$HW")"
  hw_missing=""
  for k in probed vramTotalMb source engineAutoStart shareEnabled shareMaxSlots; do
    hw_has "$k" || hw_missing="$hw_missing $k"
  done
  kv h5.file_complete "$([ -z "$hw_missing" ] && echo yes || echo "no:$hw_missing")"
else
  kv h5.start fail
fi
mark h5.end

# -----------------------------------------------------------------------------
# 阶段 4：H6（文件/目录不可写不崩）
#   hardware 改成「能读、内容合法、但真写不进去」→ 重启 → 仍能进游戏、
#   mod 自己的 save() 失败只打一条 warn、文件没被改坏、不崩。
#
#   两个坑（都是上一轮实测踩出来的）：
#   1) 手写 TOML 没有 spec 注释，NeoForge 的 isCorrect 一律判 false，加载器会自己
#      「纠正」并写盘——那样验的是加载器的纠正路径，不是 mod 的写盘失败路径。
#      所以内容取客户端自己生成的那份存档（注释齐全），只把 probed 改成 false，
#      逼 mod 走 applyPreset() → save()。
#   2) 只 chmod 444 文件根本拦不住：TomlWriter 是 REPLACE_ATOMIC（同目录写临时
#      文件再 rename），改名只看目录权限。必须连 config 目录一起 chmod 555。
# -----------------------------------------------------------------------------
say "=== 阶段4：H6 文件/目录不可写不崩 ==="
stop_client
if [ -s "$VB_OUT_DIR/hw-generated.toml" ]; then
  cp "$VB_OUT_DIR/hw-generated.toml" "$HW"
  kv h6.seed_from generated
else
  cat >"$HW" <<'TOML'
# H6 兜底（拿不到客户端生成的存档）：内容合法但注释不全，加载器会先纠正再写
probed = true
vramTotalMb = 8192
source = "h6-test"
engineAutoStart = true
shareEnabled = false
shareMaxSlots = 1
TOML
  kv h6.seed_from handwrite
fi
sed -i -E 's/^([[:space:]]*)probed[[:space:]]*=.*/\1probed = false/' "$HW"
kv h6.content_head "$(head -c 200 "$HW" | tr '\n' '|')"
kv h6.md5_before "$(md5sum "$HW" 2>/dev/null | awk '{print $1}')"
kv h6.keys "$(toml_keys "$HW")"
chmod 444 "$HW" 2>/dev/null || true
chmod 555 "$CONFIG_DIR" 2>/dev/null || true
kv h6.file_mode "$(stat -c %a "$HW" 2>/dev/null || echo '?')"
kv h6.dir_mode  "$(stat -c %a "$CONFIG_DIR" 2>/dev/null || echo '?')"
# 真写探测：往目录里建文件（原子写同样需要目录写权限，touch 失败才是真的写不进去）
if touch "$CONFIG_DIR/.h6-probe" 2>/dev/null; then
  kv h6.dir_writable yes
  rm -f "$CONFIG_DIR/.h6-probe" 2>/dev/null || true
else
  kv h6.dir_writable no
fi
say "已写合法 hardware（probed=false）+ chmod 444 文件 + chmod 555 config 目录"

begin_phase h6
if start_client; then
  kv h6.start ok
  kv h6.client_alive "$(client_alive_probe)"
  kv h6.state_code   "$(state_code)"
  kv h6.warn_all     "$(warn_lines "$LOG")"
  kv h6.warn_config  "$(config_warn_lines "$LOG")"
  kv h6.warn_hw      "$(hw_warn_lines "$LOG")"
  kv h6.warn_hw_line "$(grep -E 'WARN|ERROR' "$LOG" | grep -F 'yumoai-hardware.toml' | head -1 | cut -c1-300)"
  kv h6.save_fail_warn "$(grep -acF '[yumoai-ai] 保存硬件判定配置失败' "$LOG" 2>/dev/null)"
  # 没崩且没被写坏：文件应原样（save 真失败时 probed 保持 false，文件一字节没动）
  kv h6.probed "$(hw_field probed)"
  kv h6.autostart "$(hw_field engineAutoStart)"
  kv h6.md5_after "$(md5sum "$HW" 2>/dev/null | awk '{print $1}')"
  kv h6.as_root "$(id -u 2>/dev/null || echo '?')"
  kv h6.dir_writable_after "$([ -w "$CONFIG_DIR" ] && echo yes || echo no)"
else
  kv h6.start fail
fi
mark h6.end
# 恢复可写，免得影响后面阶段
chmod 755 "$CONFIG_DIR" 2>/dev/null || true
chmod 644 "$HW" 2>/dev/null || true

# -----------------------------------------------------------------------------
# 阶段 5：H7（设置写入新文件）
#   干净 hardware（probed=true, engineAutoStart=true）→ 重启 → 建世界 →
#   /yumoai config 开配置页 → 布局 dump 拿 ya-autostart / ya-save 的 GUI 坐标 →
#   /api/input/tap 点 autostart（翻转）再点 save（落盘）→ hardware 里 engineAutoStart 翻成 false。
#   静态断言：client.toml 的 [share] 段不再有 enabled 这类键（拆分后归 hardware 管）。
#   tap 点不动就记 SOFT + 诊断，不当 PASS。
# -----------------------------------------------------------------------------
say "=== 阶段5：H7 配置页写入新文件 ==="
stop_client
cat >"$HW" <<'TOML'
# H7：干净起点，engineAutoStart=true，待会儿用配置页翻成 false
probed = true
vramTotalMb = 4096
source = "h7-test"
engineAutoStart = true
shareEnabled = false
shareMaxSlots = 1
TOML
chmod 644 "$HW" 2>/dev/null || true
touch "$LAYOUT_FLAG" 2>/dev/null || true
kv h7.autostart_before "$(hw_field engineAutoStart)"

begin_phase h7
if start_client; then
  kv h7.start ok
  # 建世界（/yumoai 指令要在世界里才能跑：ClientCommands.run 要 getConnection!=null）
  say "建世界（H7 要跑 /yumoai config）"
  VB_HTTP_TIMEOUT=300
  create_body="{\"name\":\"hw7\",\"seed\":\"$SEED\",\"gamemode\":\"creative\",\"worldType\":\"normal\"}"
  create_resp="$(vb_post /api/game/create "$create_body" 2>/dev/null || true)"
  kv h7.create_resp "$(printf '%s' "$create_resp" | head -c 200)"
  case "$create_resp" in
    *'"ok":true'*) kv h7.world ok ;;
    *) kv h7.world "check:${create_resp:0:80}" ;;
  esac
  sleep 3

  # 轮询跑 /yumoai config，直到不再是 not_in_game（世界加载需要时间）
  say "跑 /yumoai config 开配置页"
  cfg_ok=no                      # 必须先初始化：set -u 下未赋值直接炸，还会连累后面的读数
  resp=""
  for ((i = 0; i < 40; i++)); do
    resp="$(vb_cmd '/yumoai config' 2>/dev/null || echo '')"
    case "$resp" in
      *not_in_game*) sleep 3 ;;
      *'"exited":true'*) sleep 3 ;;          # 世界已建但指令表还没同步下来，下一轮再来
      *) cfg_ok=yes; kv h7.config_resp "$(printf '%s' "$resp" | head -c 160)"; break ;;
    esac
  done
  kv h7.config_resp_final "$(printf '%s' "$resp" | head -c 160)"
  kv h7.config_open "$cfg_ok"
  if grep -aqF '[yumoai-ai] 指令 /yumoai config 收到' "$LOG" 2>/dev/null; then
    kv h7.config_cmd_log yes
  else
    kv h7.config_cmd_log no
  fi

  # 等布局 dump 行。注意 dump 打在 YumoAiConfigScreen.render() 里（每 10 tick 一次），
  # 只有配置页真的在画才会出；实测开页面后一度几乎没有新日志，所以先等渲染帧恢复。
  say "等配置页开始绘制（dump 挂在 render 里）"
  frames_before="$(grep -ac 'AUI Screen\] render' "$LOG" 2>/dev/null || echo 0)"
  for ((i = 0; i < 30; i++)); do
    frames_now="$(grep -ac 'AUI Screen\] render' "$LOG" 2>/dev/null || echo 0)"
    grep -aqF '[yumoai-ai] 布局(config)：' "$LOG" 2>/dev/null && break
    [ "$frames_now" -gt "$frames_before" ] && break
    sleep 1
  done
  kv h7.render_frames_before "$frames_before"
  kv h7.render_frames_after  "$(grep -ac 'AUI Screen\] render' "$LOG" 2>/dev/null || echo 0)"
  # 多等几秒给 dump（10 tick 一跳）机会
  wait_log "$LOG" '[yumoai-ai] 布局(config)：' 20 || true
  if grep -aqF '[yumoai-ai] 布局(config)：' "$LOG" 2>/dev/null; then
    kv h7.layout_dump yes
    layout_line="$(grep -aF '[yumoai-ai] 布局(config)：' "$LOG" | tail -1)"
    kv h7.layout_line "$(printf '%s' "$layout_line" | head -c 400)"
    # 从 dump 行里抠 ya-autostart / ya-save 的 gui=(x,y)（gui 坐标即 tap 口径）
    au="$(printf '%s' "$layout_line" | grep -oE 'ya-autostart\[[^]]*\]=\([^)]*\)-\([^)]*\) gui=\([-0-9]+,[-0-9]+\)' | tail -1)"
    sv="$(printf '%s' "$layout_line" | grep -oE 'ya-save\[[^]]*\]=\([^)]*\)-\([^)]*\) gui=\([-0-9]+,[-0-9]+\)' | tail -1)"
    kv h7.rect_autostart "${au:-未解析到}"
    kv h7.rect_save      "${sv:-未解析到}"
    # 只取 gui=(x,y) 里的数字：grep -oE 拿整段再用 sed 剥壳，别用 tr -d 'gui=()'
    # （tr 会把坐标里的数字字符一起删掉，等于坐标全丢）
    au_xy="$(printf '%s' "$au" | grep -oE 'gui=\([-0-9]+,[-0-9]+\)' | sed -E 's/gui=\(//; s/\)//' | tail -1)"
    sv_xy="$(printf '%s' "$sv" | grep -oE 'gui=\([-0-9]+,[-0-9]+\)' | sed -E 's/gui=\(//; s/\)//' | tail -1)"
    kv h7.gui_autostart_raw "${au_xy:-未解析到}"
    kv h7.gui_save_raw "${sv_xy:-未解析到}"
    if [ -n "$au_xy" ] && [ -n "$sv_xy" ]; then
      ax="${au_xy%%,*}"; ay="${au_xy##*,}"
      sx="${sv_xy%%,*}"; sy="${sv_xy##*,}"
      kv h7.tap_via layout
      # 点 ya-autostart：矩形中心会落到外层 .ya-row DIV 上，用探测行找真正命中按钮的那一点。
      say "点 ya-autostart（矩形中心 gui=$ax,$ay，按点击探测自适应竖向偏移）"
      hit="$(tap_by_probe "$ax" "$ay" ya-autostart || true)"
      if [ -n "$hit" ]; then
        kv h7.tap_autostart_xy "$hit"
        kv h7.autostart_hit yes
      else
        kv h7.tap_autostart_xy "$ax,$ay"
        kv h7.autostart_hit no
      fi
      kv h7.tap1_resp "$(head -c 200 "$TAP_RESP_F" 2>/dev/null)"
      kv h7.tap1_mode "$(sed -nE 's/.*"mode":"([^"]*)".*/\1/p' "$TAP_RESP_F" 2>/dev/null)"
      sleep 1
      # 点 ya-save 落盘（它在 footer 里，中心点直接命中 BUTTON，但也走同一套探测，稳一点）
      say "点 ya-save（gui=$sx,$sy）"
      save_hit="$(tap_by_probe "$sx" "$sy" ya-save || true)"
      if [ -n "$save_hit" ]; then
        kv h7.tap_save_xy "$save_hit"
        kv h7.save_hit yes
      else
        kv h7.tap_save_xy "$sx,$sy"
        kv h7.save_hit no
      fi
      kv h7.tap2_resp "$(head -c 200 "$TAP_RESP_F" 2>/dev/null)"
      kv h7.tap2_mode "$(sed -nE 's/.*"mode":"([^"]*)".*/\1/p' "$TAP_RESP_F" 2>/dev/null)"
      sleep 2
      # 诊断：injectClick 命中的元素（LayoutDump 开时才有），看是「没命中按钮」还是「命中了但没落盘」
      kv h7.click_probe_count "$(line_count '[yumoai-ai] 点击探测' "$LOG")"
      kv h7.click_probe_line "$(grep -aF '[yumoai-ai] 点击探测' "$LOG" 2>/dev/null | tail -1 | head -c 300)"
      kv h7.autostart_after "$(hw_field engineAutoStart)"
    else
      kv h7.tap "未解析到坐标，跳过 tap"
      kv h7.autostart_after "$(hw_field engineAutoStart)"
      kv h7.tap_via layout
    fi
  else
    kv h7.layout_dump no
    kv h7.autostart_after "$(hw_field engineAutoStart)"
    # 兜底：用 uirects（同一套 GUI 口径）再敲一次门，能拿到按钮矩形就照样点
    say "布局 dump 没出来，改试 /yumoai uirects 拿按钮矩形"
    env_flag="$VB_RUN_DIR/yumoai-debug-uirects.on"
    touch "$env_flag" 2>/dev/null || true
    uri_resp="$(vb_cmd '/yumoai uirects' 2>/dev/null || echo '')"
    kv h7.uirects_resp "$(printf '%s' "$uri_resp" | head -c 160)"
    sleep 2
    ua="$(grep -aF 'uirects btn' "$LOG" 2>/dev/null | grep -aF 'id=ya-autostart' | tail -1)"
    us="$(grep -aF 'uirects btn' "$LOG" 2>/dev/null | grep -aF 'id=ya-save' | tail -1)"
    kv h7.uirects_autostart "$(printf '%s' "$ua" | head -c 200)"
    kv h7.uirects_save "$(printf '%s' "$us" | head -c 200)"
    rm -f "$env_flag" 2>/dev/null || true
    uax="$(printf '%s' "$ua" | sed -nE 's/.* x=([0-9.-]+) .*/\1/p')"
    uay="$(printf '%s' "$ua" | sed -nE 's/.* y=([0-9.-]+) .*/\1/p')"
    uaw="$(printf '%s' "$ua" | sed -nE 's/.* w=([0-9.-]+) .*/\1/p')"
    uah="$(printf '%s' "$ua" | sed -nE 's/.* h=([0-9.-]+) .*/\1/p')"
    if [ -n "$uax" ] && [ -n "$uaw" ]; then
      ax=$(( ${uax%.*} + ${uaw%.*} / 2 )); ay=$(( ${uay%.*} + ${uah%.*} / 2 ))
      hit="$(tap_by_probe "$ax" "$ay" ya-autostart || true)"
      if [ -n "$hit" ]; then kv h7.tap_autostart_xy "$hit"; kv h7.autostart_hit yes
      else kv h7.tap_autostart_xy "$ax,$ay"; kv h7.autostart_hit no; fi
      kv h7.tap1_resp "$(head -c 200 "$TAP_RESP_F" 2>/dev/null)"
      kv h7.tap1_mode "$(sed -nE 's/.*"mode":"([^"]*)".*/\1/p' "$TAP_RESP_F" 2>/dev/null)"
      sleep 1
      usx="$(printf '%s' "$us" | sed -nE 's/.* x=([0-9.-]+) .*/\1/p')"
      usy="$(printf '%s' "$us" | sed -nE 's/.* y=([0-9.-]+) .*/\1/p')"
      usw="$(printf '%s' "$us" | sed -nE 's/.* w=([0-9.-]+) .*/\1/p')"
      ush="$(printf '%s' "$us" | sed -nE 's/.* h=([0-9.-]+) .*/\1/p')"
      if [ -n "$usx" ] && [ -n "$usw" ]; then
        sx=$(( ${usx%.*} + ${usw%.*} / 2 )); sy=$(( ${usy%.*} + ${ush%.*} / 2 ))
        save_hit="$(tap_by_probe "$sx" "$sy" ya-save || true)"
        if [ -n "$save_hit" ]; then kv h7.tap_save_xy "$save_hit"; kv h7.save_hit yes
        else kv h7.tap_save_xy "$sx,$sy"; kv h7.save_hit no; fi
        kv h7.tap2_resp "$(head -c 200 "$TAP_RESP_F" 2>/dev/null)"
        kv h7.tap2_mode "$(sed -nE 's/.*"mode":"([^"]*)".*/\1/p' "$TAP_RESP_F" 2>/dev/null)"
      fi
      sleep 2
      kv h7.click_probe_count "$(line_count '[yumoai-ai] 点击探测' "$LOG")"
      kv h7.click_probe_line "$(grep -aF '[yumoai-ai] 点击探测' "$LOG" 2>/dev/null | tail -1 | head -c 300)"
      kv h7.autostart_after "$(hw_field engineAutoStart)"
      kv h7.tap_via uirects
    else
      kv h7.tap_via none
    fi
  fi
else
  kv h7.start fail
fi
mark h7.end

say "================ 验收场景跑完 ================"
kv scene done
sed 's/^/  /' "$SCENE_TXT"
exit 0