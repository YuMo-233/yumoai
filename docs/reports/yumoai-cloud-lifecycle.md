# yumoai 云端生命周期门禁（G8 / G9 / G10 / G11）交付报告

## 结论

云端场景 `yumoai/lifecycle` + 门禁 `ci/visual/scenario/yumoai/lifecycle-gate.sh` 已跑绿：
run **48353407000**（`completed/success`），`gate-lifecycle.txt` 末尾 `verdict=0`，全文零 FAIL。
复跑命令与场景清单见 `docs/reports/yumoai-visual-shell.md`。

| 验收 | 怎么判的 | 这轮的读数 |
|---|---|---|
| G8 Esc 关面板 | Esc 后聊天页文档 `state=absent`、`.ya-panel` 矩形消失、HUD 文档仍在、屏幕不是 `ChatScreen` 也不是 `PauseScreen` | 全 PASS，`esc_closed=1` |
| G9 重开游戏对话清空 | 第一段聊完时 `#ya-log .ya-empty` **不在场**（对照组），第二段重开进同一存档后 **在场**且有矩形 | 对照 `state=absent` → 重启后 `x=126 y=92 w=176 h=26 insideViewport=true` |
| G10 退出后引擎进程消失 | 场景结束时 `pgrep -f llama-server` ≥ 1（段 A、段 B 各一次），门禁在 `client.sh stop` 之后数一次 == 0 | `engine_procs_seg1_end=1`、`engine_procs_seg2_end=1`、门禁时 `0` |
| G11 hud off/on/pos 且重启后仍在 | off 后矩形消失 → on 后回来 → `hud pos top-right 8 8` 后 y≈8、右边距≈8、x>guiW/2 → 配置文件三项 → 重启后仍在右上 | 全 PASS：`cfg_hud_anchor=TOP_RIGHT`、`offsetX=8`、`offsetY=8`；HUD `x=243 y=8 right=419`（GUI 427×240） |

## 两条已知偏差（都记 SOFT，不判红）

1. **A10 `#ya-engine-restart` 的 `insidePanel`**：设置页是滚动列表，`.ya-config-scroll` 可视区只到
   y=157，而「重启引擎」在 y=198、四个贴角按钮在 y=348，都在折叠线以下，探针按面板可视矩形算
   就是 `insidePanel=false`。AUI 的滚动只认真滚轮，脚手架没有滚轮注入接口
   （`docs/reports/config-page.md` §5 已记过），云端没法把它滚进可视区。
   → 门禁改成：`#ya-save`（在 footer，永远可见）仍硬判 `insidePanel=true`；
   `#ya-engine-restart` 硬判「按钮在场、有矩形」，`insidePanel` 记 SOFT。
2. **A11 点贴角按钮**：同上，`/api/input/tap` 点不到折叠线以下的控件。点击照发、结果照记
   （`a11_tap_result=failed`，锚点回包 `mode=screen-event`、保存回包 `mode=hook`），
   点完用 `/yumoai hud pos top-right 8 8` 复位，`a11_restored_by_command=1`。
   想让这条真点动，得在 mc-ai-scaffold 侧加滚轮注入接口——那是另一个仓库的事。

## 复跑

```bash
gh workflow run visual.yml -R YuMo-233/yumoai --ref YuMo-233/cloud-lifecycle \
  -f scene=yumoai/lifecycle \
  -f gate_script=ci/visual/scenario/yumoai/lifecycle-gate.sh
```

一轮约 7 分钟（这轮：建世界 40s → 引擎就绪 43s → 段 A 结束 151s → 段 B 结束 205s → 停客户端 208s）。
**门禁绿不绿只看 `gate-lifecycle.txt` 末尾的 `verdict=`，不看 workflow 的 `conclusion`。**

产物在 run 的 artifact 里（保留 7 天），关键几份：`gate-lifecycle.txt`、`scene.txt`、
`client-seg1.log` / `client-seg2.log`（两段客户端日志，各 3~4 千行）、
`probe/*.txt`（11 个探针块）、`yumoai-client.toml`（配置副本）、`shots/*.png`。

## 附录 A：gate-lifecycle.txt 全文（run 48353407000）

```text
== yumoai 生命周期门禁（G8 / G9 / G10 / G11，读日志与探针，不读像素）==
场景 kv：/home/runner/work/yumoai/yumoai/ci-visual-out/yumoai/lifecycle/scene.txt
探针块：/home/runner/work/yumoai/yumoai/ci-visual-out/yumoai/lifecycle/probe

---- 证据文件清点 ----
INFO  存在｜实得=/home/runner/work/yumoai/yumoai/ci-visual-out/yumoai/lifecycle/scene.txt（64 行）
INFO  存在｜实得=/home/runner/work/yumoai/yumoai/ci-visual-out/yumoai/lifecycle/client-seg1.log（4098 行）
INFO  存在｜实得=/home/runner/work/yumoai/yumoai/ci-visual-out/yumoai/lifecycle/client-seg2.log（3193 行）
INFO  探针块 a4-panel-open｜实得=25 行
INFO  探针块 a5-after-esc｜实得=9 行
INFO  探针块 a2-with-reply｜实得=25 行
INFO  探针块 a3-uirects｜实得=9 行
INFO  探针块 a6-hud-off｜实得=6 行
INFO  探针块 a7-hud-on｜实得=9 行
INFO  探针块 a8-hud-pos-tr｜实得=9 行
INFO  探针块 a8b-hud-pos-tl｜实得=9 行
INFO  探针块 a10-config｜实得=26 行
INFO  探针块 b4-hud-fresh｜实得=9 行
INFO  探针块 b5-panel-empty｜实得=25 行

---- 分段耗时（场景脚本落的 phase-timing.tsv）----
    engine_dl_start  12
    engine_dl_end  933
    model_dl_start  1161
    model_dl_end  3451
    engine_setup_end  3494
    seg_a_start  21066
    world_ready_a  39560
    engine_ready_a  42741
    a4_panel_open  61680
    round1_send  61695
    round1_done  65052
    a2_done  73263
    a5_esc  80028
    a3_uirects  86736
    a6_hud_off  92929
    a7_hud_on  99081
    a8_hud_pos  105192
    a9_cfg  106256
    a8b_hud_pos_tl  113912
    a10_config  132929
    a11_tap  143071
    seg_a_end  151189
    seg_a_stop  155392
    seg_b_start  172367
    seg_b_world  183963
    b4_hud_fresh  192632
    b5_panel_empty  200561
    b6_engine_ready  202651
    seg_b_end  204646
    seg_b_stop  207962

---- G8：面板开着按 Esc → 面板关掉、HUD 还在、没掉进暂停菜单 ----
PASS  A4 面板打开时聊天页文档在场｜实得=[16:49:04] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects doc=yumoai/ai/chat-screen.html viewport=427x240 gui=427x240 zoom=1.00 sizeOk=true form=modal-tiny ov=200x128 bodyClass=form-modal-tiny fits=true｜期望=doc=yumoai/ai/chat-screen.html viewport=...
PASS  A4 .ya-panel 在视口内｜实得=true｜期望=true
PASS  A5 Esc 后聊天页面板矩形消失｜实得=（没有 rect 行）｜期望=state=absent
PASS  A5 Esc 后聊天页文档缺席｜实得=没有 doc=yumoai/ai/chat-screen.html 行｜期望=无 viewport 行
PASS  A5 Esc 后 HUD 文档仍在｜实得=[16:49:34] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects doc=yumoai/ai/chat-hud.html viewport=427x240 gui=427x240 zoom=1.00 sizeOk=true form=persistent-micro ov=176x22 bodyClass=form-persistent-micro fits=true｜期望=doc=yumoai/ai/chat-hud.html viewport=...
PASS  A5 Esc 后不再停在 ChatScreen｜实得={"ok":true,"result":{"name":null,"width":427,"height":240,"scale":2.0,"mouseX":0.0,"mouseY":0.0,"clientPingCount":0,"mouseGrabbed":true,"selfDrawn":{"open":false,"typed":"","clicks":0},"inputReady":true,"loadingScreen":false}}｜期望=不含 ChatScreen
PASS  A5 Esc 后没有弹暂停菜单｜实得={"ok":true,"result":{"name":null,"width":427,"height":240,"scale":2.0,"mouseX":0.0,"mouseY":0.0,"clientPingCount":0,"mouseGrabbed":true,"selfDrawn":{"open":false,"typed":"","clicks":0},"inputReady":true,"loadingScreen":false}}｜期望=不含 PauseScreen
PASS  A5 esc_closed 读数｜实得=1｜期望=1

---- G9：重开客户端进同一存档，对话日志只剩空引导语 ----
PASS  A2 对照组：有对话时 .ya-empty 不在场｜实得=[16:49:28] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-screen.html sel=#ya-log .ya-empty state=absent｜期望=state=absent
PASS  A2 第一段收到非空回复｜实得=32｜期望=> 0
PASS  B5 重启后 .ya-empty 在场｜实得=[16:51:35] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-screen.html sel=#ya-log .ya-empty x=126 y=92 w=176 h=26 right=302 bottom=118 insideViewport=true insidePanel=true｜期望=有矩形且 w>0
PASS  B5 .ya-empty 在视口内｜实得=true｜期望=true
PASS  B5 面板确实打开过｜实得=1｜期望=1
SOFT  段 B 进存档回包｜实得={"ok":true,"joined":true,"world":"visual-yumoai-lifecycle","inputReady":true}｜（只记录，不判红）

---- G10：客户端退出后 llama-server 进程消失 ----
PASS  段 A 引擎就绪｜实得=1｜期望=1
PASS  段 B 引擎就绪｜实得=1｜期望=1
PASS  段 B 结束时引擎进程数｜实得=1｜期望=>= 1
PASS  客户端停掉后 llama-server 进程数｜实得=0｜期望=0

---- G11：hud off / on / pos top-right 8 8，且重启后仍在 ----
PASS  A3 /yumoai uirects 时 HUD 矩形在场｜实得=[16:49:42] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-hud.html sel=.ya-hud-panel x=10 y=192 w=176 h=22 right=186 bottom=214 insideViewport=true insidePanel=n/a｜期望=有矩形且 w>0
PASS  A3 HUD 在视口内｜实得=true｜期望=true
PASS  A6 hud off 后 HUD 矩形消失｜实得=（没有 rect 行）｜期望=state=absent
PASS  A7 hud on 后 HUD 矩形回来｜实得=[16:49:54] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-hud.html sel=.ya-hud-panel x=10 y=192 w=176 h=22 right=186 bottom=214 insideViewport=true insidePanel=n/a｜期望=有矩形且 w>0
PASS  A7 HUD 在视口内｜实得=true｜期望=true
    A8 HUD rect：x=243 y=8 right=419（GUI=427x240）
PASS  A8 HUD 顶边 y≈8｜实得=8｜期望=8±2
PASS  A8 HUD 右边距≈8｜实得=8｜期望=8±2
PASS  A8 HUD 在右半屏｜实得=x=243 > guiW/2=213｜期望=x > guiW/2
PASS  A9 配置文件 anchor｜实得=TOP_RIGHT｜期望=TOP_RIGHT
PASS  A9 配置文件 offsetX｜实得=8｜期望=8
PASS  A9 配置文件 offsetY｜实得=8｜期望=8
PASS  A9 配置副本存在｜实得=/home/runner/work/yumoai/yumoai/ci-visual-out/yumoai/lifecycle/yumoai-client.toml（72 行）｜期望=非空
    B4 HUD rect：x=243 y=8 right=419（GUI=427x240）
PASS  B4 重启后 HUD 仍在场｜实得=[16:51:27] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-hud.html sel=.ya-hud-panel x=243 y=8 w=176 h=22 right=419 bottom=30 insideViewport=true insidePanel=n/a｜期望=有矩形且 w>0
PASS  B4 重启后 HUD 顶边 y≈8｜实得=8｜期望=8±2
PASS  B4 重启后 HUD 右边距≈8｜实得=8｜期望=8±2
PASS  B4 重启后 HUD 在右半屏｜实得=x=243｜期望=x > guiW/2
PASS  A10 设置页文档与面板在场｜实得=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects doc=yumoai/ai/config.html viewport=427x240 gui=427x240 zoom=1.00 sizeOk=true form=modal-tiny ov=200x128 bodyClass=form-modal-tiny fits=true｜期望=doc=yumoai/ai/config.html viewport=...
PASS  A10 #ya-save 按钮在场｜实得=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects btn doc=yumoai/ai/config.html id=ya-save x=279 y=160 w=32 h=19 right=312 bottom=179 insidePanel=true text=保存｜期望=btn ... 有矩形
PASS  A10 #ya-engine-restart 按钮在场｜实得=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects btn doc=yumoai/ai/config.html id=ya-engine-restart x=127 y=198 w=170 h=19 right=297 bottom=217 insidePanel=false text=重启引擎｜期望=btn ... 有矩形
PASS  A10 #ya-save 在面板内｜实得=true｜期望=true
SOFT  A10 #ya-engine-restart 在面板内（滚动区折叠线以下，只记录）｜实得=false｜（只记录，不判红）

---- 软判据：A11 点设置页锚点 + 保存（只记录，不改 verdict）----
SOFT  A11 锚点按钮 rect｜实得=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects btn doc=yumoai/ai/config.html id=ya-anchor-top-right x=162 y=348 w=32 h=19 right=194 bottom=367 insidePanel=false text=右上｜（只记录，不判红）
SOFT  A11 保存按钮 rect｜实得=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects btn doc=yumoai/ai/config.html id=ya-save x=279 y=160 w=32 h=19 right=312 bottom=179 insidePanel=true text=保存｜（只记录，不判红）
SOFT  A11 点击坐标｜实得=178/357 -> 295/169｜（只记录，不判红）
SOFT  A11 锚点点击回包 mode｜实得=screen-event｜（只记录，不判红）
SOFT  A11 保存点击回包 mode｜实得=hook｜（只记录，不判红）
SOFT  A11 点击结果｜实得=failed｜（只记录，不判红）
SOFT  A11 设置页滚动区矩形｜实得=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/config.html sel=.ya-config-scroll x=116 y=82 w=196 h=75 right=312 bottom=157 insideViewport=true insidePanel=true｜（只记录，不判红）
SOFT  A11 点不动的原因｜实得=设置页是滚动列表，四个贴角按钮默认滚到顶时在折叠线以下（见 a11_scroll_rect）；脚手架没有滚轮注入接口，/api/input/tap 点不到被 .ya-config-scroll 滚出可视区的控件（docs/reports/config-page.md §5）｜（只记录，不判红）
SOFT  A11 点击后配置 anchor｜实得=TOP_LEFT｜（只记录，不判红）
SOFT  A11 点击后 HUD rect｜实得=[16:50:38] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-hud.html sel=.ya-hud-panel x=8 y=8 w=176 h=22 right=184 bottom=30 insideViewport=true insidePanel=n/a｜（只记录，不判红）
SOFT  A11 兜底复位｜实得=点击没成，已用 /yumoai hud pos top-right 8 8 复位（日志：{"ok":true,"executed":"client","command":"yumoai hud pos top-right 8 8"}）｜（只记录，不判红）

---- 截图非黑比例（软判据，来自 png-stats.txt）----
SOFT  lifecycle-a4-panel-open.png nonblack｜实得=0.9899｜（只记录，不判红）
SOFT  lifecycle-a5-after-esc.png nonblack｜实得=0.9900｜（只记录，不判红）
SOFT  lifecycle-a2-after-reply.png nonblack｜实得=0.9900｜（只记录，不判红）
SOFT  lifecycle-a10-config.png nonblack｜实得=0.9880｜（只记录，不判红）
SOFT  lifecycle-b4-hud-fresh.png nonblack｜实得=0.9900｜（只记录，不判红）
SOFT  lifecycle-b5-panel-empty.png nonblack｜实得=0.9900｜（只记录，不判红）

verdict=0
```

## 附录 B：scene.txt 全文（run 48353407000）

```text
engine_exe=/home/runner/work/yumoai/yumoai/run/yumoai-ai/bin/llama-server.exe
engine_pkg_bytes=23771043
model_file=/home/runner/work/yumoai/yumoai/run/yumoai-ai/models/qwen2.5-0.5b-instruct-q4_k_m.gguf
model_bytes=491400032
create_world_a={"ok":true,"world":"visual-yumoai-lifecycle","requested":"visual-yumoai-lifecycle","gamemode":"creative","seed":20261208,"worldType":"normal","inputReady":true}
world=visual-yumoai-lifecycle
seed=20261208
cmd_on_a={"ok":true,"executed":"client","command":"yumoai on"}
engine_ready_a=1
engine_ready_line=[16:49:00] [yumoai-ai-runtime/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 引擎就绪，端口 11434
key_v_a={"ok":true,"key":"V","code":86,"mode":"keyboard","inputReady":true}
panel_v_a=1
a4_panel_probe_blocks=5
input_1={"ok":true,"text":"你好，用一句话介绍你自己。","length":13,"openedChat":false,"mode":"hook","consumed":13,"dispatched":0}
enter_1={"ok":true,"key":"ENTER","code":257,"mode":"screen","inputReady":false}
reply_chars_1=32
reply_line_1=[16:49:22] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 本轮回复 32 字（截断=false）
a2_empty_line=[16:49:28] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-screen.html sel=#ya-log .ya-empty state=absent
key_esc_a={"ok":true,"key":"ESC","code":256,"mode":"screen","inputReady":false}
esc_closed=1
screen_after_esc={"ok":true,"result":{"name":null,"width":427,"height":240,"scale":2.0,"mouseX":0.0,"mouseY":0.0,"clientPingCount":0,"mouseGrabbed":true,"selfDrawn":{"open":false,"typed":"","clicks":0},"inputReady":true,"loadingScreen":false}}
cmd_uirects_a={"ok":true,"executed":"client","command":"yumoai uirects"}
a3_probe_blocks=25
cmd_hud_off_a={"ok":true,"executed":"client","command":"yumoai hud off"}
hud_off_cmd_line=[16:49:44] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 指令 /yumoai hud off 收到
cmd_hud_on_a={"ok":true,"executed":"client","command":"yumoai hud on"}
hud_on_cmd_line=[16:49:51] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 指令 /yumoai hud on 收到
cmd_hud_pos_a={"ok":true,"executed":"client","command":"yumoai hud pos top-right 8 8"}
cfg_toml_path=/home/runner/work/yumoai/yumoai/run/config/yumoai-client.toml
cfg_hud_anchor=TOP_RIGHT
cfg_hud_offsetx=8
cfg_hud_offsety=8
cfg_hud_enabled=true
cmd_hud_pos_tl_a={"ok":true,"executed":"client","command":"yumoai hud pos top-left 8 8"}
cfg_hud_anchor_before_tap=TOP_LEFT
cfg_toml_mtime_before_tap=1796835004
cmd_config_a={"ok":true,"executed":"client","command":"yumoai config"}
cfg_panel_a=1
a11_anchor_btn_line=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects btn doc=yumoai/ai/config.html id=ya-anchor-top-right x=162 y=348 w=32 h=19 right=194 bottom=367 insidePanel=false text=右上
a11_save_btn_line=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects btn doc=yumoai/ai/config.html id=ya-save x=279 y=160 w=32 h=19 right=312 bottom=179 insidePanel=true text=保存
a11_scroll_rect=[16:50:16] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/config.html sel=.ya-config-scroll x=116 y=82 w=196 h=75 right=312 bottom=157 insideViewport=true insidePanel=true
a11_tap_xy=178/357 -> 295/169
a11_anchor_tap_resp={"ok":true,"x":178,"y":357,"button":0,"mode":"screen-event","eventPress":true,"eventRelease":true}
a11_anchor_tap_mode=screen-event
a11_save_tap_resp={"ok":true,"x":295,"y":169,"button":0,"mode":"hook"}
a11_save_tap_mode=hook
cfg_toml_mtime_after_tap=1796835032
cfg_hud_anchor_after_tap=TOP_LEFT
a11_hud_rect_after_tap=[16:50:38] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-hud.html sel=.ya-hud-panel x=8 y=8 w=176 h=22 right=184 bottom=30 insideViewport=true insidePanel=n/a
a11_tap_result=failed
a11_tap_blocked_reason=设置页是滚动列表，四个贴角按钮默认滚到顶时在折叠线以下（见 a11_scroll_rect）；脚手架没有滚轮注入接口，/api/input/tap 点不到被 .ya-config-scroll 滚出可视区的控件（docs/reports/config-page.md §5）
cmd_hud_restore_a={"ok":true,"executed":"client","command":"yumoai hud pos top-right 8 8"}
a11_restored_by_command=1
engine_procs_seg1_end=1
enter_world_b={"ok":true,"joined":true,"world":"visual-yumoai-lifecycle","inputReady":true}
b4_probe_blocks=4
key_v_b={"ok":true,"key":"V","code":86,"mode":"keyboard","inputReady":true}
panel_v_b=1
b5_empty_line=[16:51:35] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] uirects rect doc=yumoai/ai/chat-screen.html sel=#ya-log .ya-empty x=126 y=92 w=176 h=26 right=302 bottom=118 insideViewport=true insidePanel=true
cmd_on_b={"ok":true,"executed":"client","command":"yumoai on"}
engine_ready_b=1
engine_ready_line_b=[16:51:40] [yumoai-ai-runtime/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 引擎就绪，端口 11434
engine_procs_seg2_end=1
scene=ok
```