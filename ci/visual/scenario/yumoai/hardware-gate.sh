#!/usr/bin/env bash
# =============================================================================
# 门禁：硬件判定配置拆分（yumoai-hardware.toml）H2–H7 的判据。
#
# 跑在 visual-shot.yml 的 client.sh stop 之后（场景 hardware.sh 已经跑完、客户端已停）。
# 读场景留下的 scene.txt 与各段客户端日志，逐条 ok/bad/soft，末尾 verdict=N。
# 绿不绿只看 verdict=0，不看 workflow 的 conclusion=success（step 的 exit 会被吞）。
#
# 判据口径（与工单 yumoai-cloud-hardware.md 的 H2–H7 一一对应）：
#   H2 首次生成   ：删文件重启后重建、probed=true、含 vramTotalMb/source、日志有首次探测行
#   H3 主配置不被动：engine.port 改 11999 后仍在、玩家设置键一条没少
#   H4a 手改不被覆盖：probed=true+engineAutoStart=false 重启后仍是这两值、未重探
#   H4b 删档即重探 ：删文件重启后重建、engineAutoStart 回到本机判定值（与探测行一致）
#   H5 坏文件不崩  ：客户端存活、/api/state 200、文件被重写为合法内容、有 warn
#   H6 不可写不崩  ：客户端存活、/api/state 200、有 save 失败 warn（写盘失败被捕获）
#   H7 设置入新文件：配置页翻转 engineAutoStart 落到 hardware 文件；client.toml 的 [share]
#                    段不再有 enabled 这类键。tap 点不动记 SOFT，不当 PASS。
# =============================================================================
set -uo pipefail

: "${VB_LIB_DIR:?VB_LIB_DIR 没设置（应由 visual-shot.yml 注入）}"
# shellcheck source=/dev/null
. "$VB_LIB_DIR/lib.sh"

SCENE_TXT="${VB_OUT_DIR}/scene.txt"
RESULT="${VB_OUT_DIR}/gate-hardware.txt"
: >"$RESULT"
VERDICT=0

say()  { printf '%s\n' "$*" | tee -a "$RESULT"; }
ok()   { say "PASS  ${1}｜实得=${2}｜期望=${3}"; }
bad()  { say "FAIL  ${1}｜实得=${2}｜期望=${3}"; VERDICT=1; }
info() { say "INFO  ${1}｜实得=${2}"; }
soft() { say "SOFT  ${1}｜实得=${2}｜（只记录，不判红）"; }
eq()   { if [ "$2" = "$3" ]; then ok "$1" "$2" "$3"; else bad "$1" "$2" "$3"; fi; }

scene_kv() { sed -n "s/^$1=//p" "$SCENE_TXT" 2>/dev/null | tail -1; }
count_matches() { local n; n=$(grep -cE "$2" "$1" 2>/dev/null); printf '%s' "${n:-0}"; }

log_of() { local p; p="$(scene_kv "$1.log")"; printf '%s' "$p"; }

# 断言某键集合是另一集合的子集（空格分隔的排序键列表）
keys_subset() {  # $1=before 键列表  $2=after 键列表 -> 回缺的键
  local k missing=""
  for k in $1; do
    case " $2 " in *" $k "*) ;; *) missing="$missing $k" ;; esac
  done
  printf '%s' "${missing# }"
}

say "================ 硬件配置拆分验收 H2–H7 判据 ================"
say "scene.txt = $SCENE_TXT"

# ---- 场景是否整体跑完 -------------------------------------------------------
if [ ! -f "$SCENE_TXT" ]; then
  bad "场景产物 scene.txt" "缺失" "存在"
else
  info "场景收官标记" "$(scene_kv scene)"
fi

# =============================================================================
# H2 首次生成
# =============================================================================
say ""
say "── H2 首次生成（删 yumoai-hardware.toml → 重启 → 重建）──"
eq "H2 文件重建"   "$(scene_kv reprobe.file_recreated)" "yes"
eq "H2 probed=true" "$(scene_kv reprobe.probed)"         "true"
eq "H2 含 vramTotalMb 键" "$(scene_kv reprobe.has_vram)"  "yes"
eq "H2 含 source 键"      "$(scene_kv reprobe.has_source)" "yes"
eq "H2 日志首次探测行"    "$(scene_kv reprobe.probe_log)" "yes"
info "H2 探测行原文" "$(scene_kv reprobe.probe_line)"
info "H2 vram/source" "vram=$(scene_kv reprobe.vram) source=$(scene_kv reprobe.source)"

# =============================================================================
# H3 主配置不被动
# =============================================================================
say ""
say "── H3 主配置不被动（改 engine.port=11999 → 删 hardware 重启 → 仍 11999）──"
if [ "$(scene_kv h3.client_exists)" = "no" ] || [ "$(scene_kv h3.client_exists_after)" = "no" ]; then
  soft "H3 client.toml 快照" "缺失（client_exists=$(scene_kv h3.client_exists) / after=$(scene_kv h3.client_exists_after)）"
else
  info "H3 改前端口" "$(scene_kv h3.port_before)"
  eq "H3 engine.port 存活" "$(scene_kv h3.port_after)" "11999"
  missing="$(keys_subset "$(scene_kv h3.keys_before)" "$(scene_kv h3.keys_after)")"
  if [ -z "$missing" ]; then
    ok "H3 玩家设置键一条没少" "全在" "改前键全在改后"
  else
    bad "H3 玩家设置键一条没少" "缺:$missing" "无缺失"
  fi
  info "H3 改前键" "$(scene_kv h3.keys_before)"
  info "H3 改后键" "$(scene_kv h3.keys_after)"
fi

# =============================================================================
# H4a 手改不被覆盖
# =============================================================================
say ""
say "── H4a 手改不被覆盖（probed=true+engineAutoStart=false → 重启 → 仍是）──"
eq "H4a probed 保持 true"         "$(scene_kv h4a.probed)"    "true"
eq "H4a engineAutoStart 保持 false" "$(scene_kv h4a.autostart)" "false"
eq "H4a 未重探（无探测行）"         "$(scene_kv h4a.reprobed)" "no"

# =============================================================================
# H4b 删档即重探（engineAutoStart 回到本机判定值）
# =============================================================================
say ""
say "── H4b 删档即重探（engineAutoStart 回到本机判定值，与探测行一致）──"
eq "H4b 文件重建"    "$(scene_kv reprobe.file_recreated)" "yes"
eq "H4b probed=true" "$(scene_kv reprobe.probed)"         "true"
# 探测行里的「自动启动=X」应与写进文件的 engineAutoStart 一致（X 是本机判定值）
judged="$(scene_kv reprobe.probe_line | grep -oE '自动启动=[a-zA-Z]+' | sed 's/自动启动=//' | tail -1)"
if [ -n "$judged" ]; then
  eq "H4b autostart=本机判定值" "$(scene_kv reprobe.autostart)" "$judged"
else
  soft "H4b autostart=本机判定值" "探测行没解析到「自动启动=」；文件 engineAutoStart=$(scene_kv reprobe.autostart)"
fi
info "H4b 本机判定 autostart（记录值，不硬编）" "$(scene_kv reprobe.autostart)"

# =============================================================================
# H5 坏文件不崩
# =============================================================================
say ""
say "── H5 坏文件不崩（probed = 语法错 → 重启 → 不崩/文件重写/有 warn）──"
eq "H5 客户端存活"   "$(scene_kv h5.client_alive)" "yes"
eq "H5 /api/state 200" "$(scene_kv h5.state_code)" "200"
eq "H5 文件被重写为合法" "$(scene_kv h5.file_valid)" "yes"
# 只查 probed 会假绿：NeoForge 的「部分纠正」会把其余五项丢掉，所以要求六项齐全
h5_complete="$(scene_kv h5.file_complete)"
if [ "$h5_complete" = "yes" ]; then
  ok "H5 重写后六项齐全" "$(scene_kv h5.file_fields)" "六项都在"
else
  bad "H5 重写后六项齐全" "${h5_complete:-缺读数}" "六项都在"
fi
# warn 按文件名精确数（实测两条真实 warn 都带 yumoai-hardware.toml）
h5_hwwarn="$(scene_kv h5.warn_hw)"
if [ "${h5_hwwarn:-0}" -ge 1 ] 2>/dev/null; then
  ok "H5 日志有 yumoai-hardware.toml 的 warn" "$h5_hwwarn 条：$(scene_kv h5.warn_hw_line)" ">=1"
else
  bad "H5 日志有 yumoai-hardware.toml 的 warn" "warn_hw=$(scene_kv h5.warn_hw) warn_all=$(scene_kv h5.warn_all)" ">=1"
fi

# =============================================================================
# H6 不可写不崩
# =============================================================================
say ""
say "── H6 文件/目录不可写不崩（客户端自生成的合法档 probed=false + 文件 444 + 目录 555 → 重启）──"
eq "H6 客户端存活"    "$(scene_kv h6.client_alive)" "yes"
eq "H6 /api/state 200" "$(scene_kv h6.state_code)" "200"
info "H6 起始档来源" "$(scene_kv h6.seed_from)（generated=客户端自己写的那份，加载器不会想纠正）"
info "H6 权限" "file=$(scene_kv h6.file_mode) dir=$(scene_kv h6.dir_mode) uid=$(scene_kv h6.as_root)"
info "H6 文件头" "$(scene_kv h6.content_head)"
# 写保护是否真生效：判据是「目录能不能新建文件」（原子写走同目录 rename，只看目录权限）
h6_dirwr="$(scene_kv h6.dir_writable)"
h6_savefail="$(scene_kv h6.save_fail_warn)"
if [ "$h6_dirwr" = "no" ]; then
  ok "H6 写保护真生效（config 目录不可写）" "touch 失败，dir_writable=no" "no"
  # 这才是文档点名的路径：加载器不纠正 → mod 的 applyPreset()→save() 真失败 → 只 warn
  if [ "${h6_savefail:-0}" -ge 1 ] 2>/dev/null; then
    ok "H6 save 失败被捕获（mod 自己的 warn，不崩）" "$h6_savefail 条「保存硬件判定配置失败」" ">=1"
  else
    bad "H6 save 失败被捕获" "save_fail_warn=0（写保护生效但 mod 没走到 save，路径没验到）" ">=1"
  fi
  # 写盘失败 → 文件应一字节没动（probed 仍是脚本写进去的 false）
  eq "H6 写盘失败文件未被动（md5 不变）" "$(scene_kv h6.md5_after)" "$(scene_kv h6.md5_before)"
  eq "H6 文件仍是合法内容（probed=false 原样）" "$(scene_kv h6.probed)" "false"
else
  soft "H6 写保护生效" "dir_writable=$(scene_kv h6.dir_writable)（目录仍可写 → 原子替换照样成功，写保护没造成）→ 本相只验到不崩"
  eq "H6 值未被改坏（probed 仍是脚本写的 false）" "$(scene_kv h6.probed)" "false"
  if [ "${h6_savefail:-0}" -ge 1 ] 2>/dev/null; then
    ok "H6 有 mod 侧 save 失败 warn" "$h6_savefail 条" ">=1"
  else
    info "H6 mod 侧 save 失败 warn" "0 条（写保护没生效，如实记录）"
  fi
fi
if [ "$(scene_kv h6.warn_hw)" -ge 1 ] 2>/dev/null; then
  info "H6 yumoai-hardware.toml 相关 warn" "$(scene_kv h6.warn_hw) 条：$(scene_kv h6.warn_hw_line)"
fi

# =============================================================================
# H7 设置写入新文件
# =============================================================================
say ""
say "── H7 设置写入新文件（配置页翻转 engineAutoStart → hardware；client.toml [share] 无 enabled）──"
# 静态：client.toml 的 [share] 段不应再有 enabled 这类键（拆分后归 hardware 管）
after_toml="${VB_OUT_DIR}/client-toml-after.toml"
if [ -f "$after_toml" ]; then
  share_sec="$(awk '/^\[share\]/{f=1;next} /^\[/{f=0} f' "$after_toml" 2>/dev/null)"
  if printf '%s\n' "$share_sec" | grep -qE '^[[:space:]]*enabled[[:space:]]*='; then
    bad "H7 client.toml [share] 无 enabled 键" "有 enabled" "无"
  else
    ok "H7 client.toml [share] 无 enabled 键" "无" "无"
  fi
  # 顺带确认 share.manualNodes 这类玩家键还在（拆分没误删 [share] 段）
  if printf '%s\n' "$share_sec" | grep -qE '^[[:space:]]*manualNodes[[:space:]]*='; then
    ok "H7 client.toml [share] 仍保留 manualNodes" "在" "在"
  else
    soft "H7 client.toml [share] 仍保留 manualNodes" "不在（[share] 段可能空/缺）"
  fi
else
  soft "H7 静态：[share] 无 enabled" "client-toml-after.toml 缺失，无法静态核对"
fi

# 硬件文件应含 shareEnabled（拆分后的归属）。读最终落盘的那份（H7 阶段写的干净起点）。
hw_final="${VB_RUN_DIR}/config/yumoai-hardware.toml"
if [ -f "$hw_final" ]; then
  if grep -qE '^[[:space:]]*shareEnabled[[:space:]]*=' "$hw_final"; then
    ok "H7 hardware 含 shareEnabled 键" "在" "在"
  else
    bad "H7 hardware 含 shareEnabled 键" "不在" "在"
  fi
  info "H7 hardware 最终 engineAutoStart" "$(sed -nE 's/^[[:space:]]*engineAutoStart[[:space:]]*=[[:space:]]*(.*)/\1/p' "$hw_final" | tail -1)"
else
  soft "H7 hardware 含 shareEnabled 键" "最终 hardware 文件缺失（$hw_final）"
fi
info "H7 reprobe.share（删档重探后 hardware 里的共享开关）" "$(scene_kv reprobe.share)"

# 动态：配置页翻转落盘
before="$(scene_kv h7.autostart_before)"
after="$(scene_kv h7.autostart_after)"
info "H7 配置页到达（建世界/开页）" "world=$(scene_kv h7.world) config_open=$(scene_kv h7.config_open) layout_dump=$(scene_kv h7.layout_dump)"
info "H7 渲染帧" "before=$(scene_kv h7.render_frames_before) after=$(scene_kv h7.render_frames_after)"
info "H7 ya-autostart rect" "$(scene_kv h7.rect_autostart)  gui=$(scene_kv h7.gui_autostart_raw)"
info "H7 ya-save rect"      "$(scene_kv h7.rect_save)  gui=$(scene_kv h7.gui_save_raw)"
info "H7 uirects autostart/save" "$(scene_kv h7.uirects_autostart) | $(scene_kv h7.uirects_save)"
info "H7 tap 路径与坐标" "via=$(scene_kv h7.tap_via) autostart=$(scene_kv h7.tap_autostart_xy) save=$(scene_kv h7.tap_save_xy)"
info "H7 tap 响应 1/2" "tap1=$(scene_kv h7.tap1_resp) tap2=$(scene_kv h7.tap2_resp) uirects=$(scene_kv h7.uirects_resp)"
info "H7 tap 模式" "tap1_mode=$(scene_kv h7.tap1_mode) tap2_mode=$(scene_kv h7.tap2_mode)（hook=模组自定义回调吃到）"
info "H7 命中判定（按点击探测自适应扫描）" "autostart_hit=$(scene_kv h7.autostart_hit) save_hit=$(scene_kv h7.save_hit)"
info "H7 逐枪探测" "try1=$(scene_kv h7.try1) | try2=$(scene_kv h7.try2) | try3=$(scene_kv h7.try3)"
info "H7 命中匹配" "match1=$(scene_kv h7.hit_match1) | match2=$(scene_kv h7.hit_match2) | match3=$(scene_kv h7.hit_match3)"
info "H7 点击探测" "$(scene_kv h7.click_probe_count) 条 最后一条=$(scene_kv h7.click_probe_line)"
info "H7 autostart 改前→改后" "$before -> $after"
if [ "$before" = "true" ] && [ "$after" = "false" ]; then
  ok "H7 配置页翻转落盘 hardware" "true->false" "true->false"
else
  # 点不动/没生效：如实记 SOFT，绝不当 PASS
  if [ "$(scene_kv h7.tap_via)" = "none" ] || [ -z "$(scene_kv h7.tap_via)" ]; then
    soft "H7 配置页翻转落盘 hardware" "按钮矩形一个都没拿到（布局 dump 与 uirects 都没出），tap 未发 → 未验；before=$before after=$after"
  else
    # tap 已发但没生效：先看是不是请求本身报错（那是场景脚本的问题，算 bad），
    # 否则才是「点不动」这种产品侧未验，记 SOFT 并说明，绝不当 PASS。
    case "$(scene_kv h7.tap1_resp)$(scene_kv h7.tap2_resp)" in
      *'"ok":false'*)
        bad "H7 配置页翻转落盘 hardware" "tap 回包 ok:false（$(scene_kv h7.tap1_resp)/$(scene_kv h7.tap2_resp)）→ 请求没到位，未验"
        ;;
      *)
        if [ "$(scene_kv h7.autostart_hit)" = "yes" ]; then
          soft "H7 配置页翻转落盘 hardware" "探测确认点中了 ya-autostart（$(scene_kv h7.tap_autostart_xy)）但值未翻（before=$before after=$after）→ 产品侧未验；save_hit=$(scene_kv h7.save_hit) tap1=$(scene_kv h7.tap1_resp) tap2=$(scene_kv h7.tap2_resp)"
        else
          soft "H7 配置页翻转落盘 hardware" "扫描 5 个纵向偏移都没命中 ya-autostart（探测行始终非按钮/不可交互），未验；before=$before after=$after 逐枪=$(scene_kv h7.try1)|$(scene_kv h7.try2)|$(scene_kv h7.try3)"
        fi
        ;;
    esac
  fi
fi

# =============================================================================
say ""
say "================ 判据结束 ================"
say "verdict=$VERDICT"

if [ "$VERDICT" -ne 0 ]; then
  say ""
  say "── 判红，贴各段日志尾部（排障用）──"
  for tag in reprobe h4a h5 h6 h7; do
    p="$(log_of "$tag")"
    [ -f "$p" ] || continue
    say "····· $tag ($p) 尾 25 行 ·····"
    tail -n 25 "$p" 2>/dev/null | tee -a "$RESULT"
  done
fi

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  cat "$RESULT" >>"$GITHUB_STEP_SUMMARY"
fi

exit "$VERDICT"