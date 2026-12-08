# 对话面板布局就绪判定（2026-12-08）

## 结论

「面板偶发塌成 97 高 / `#ya-input` 宽 0」是**判据读太早**，不是产品 bug：AUI 打开面板要经历
首帧（无样式）→ CSS 结算 → 字体结算 → 重排；探针在 `CSS_SETTLED` 之前读了一次矩形，读到
`427x97`、`#ya-input w=0` 的中间态；同一时刻的截图里，面板已经是最终的 360×224、输入框有宽度。

证据（同一轮，run 47991422693 / 48012959020 同型）：

- 探针读数：`.ya-panel x=0 y=0 w=427 h=97`、`#ya-input x=0 y=77 w=0 h=20`
- 截图实测：面板边框色 `(30,30,31)` 的 bbox 为 `(67,16)-(786,463)`，即物理 720×448 = GUI **360×224**；
  头部、日志区、状态条、输入行齐全，与正常轮截图逐像素统计一致
- 日志顺序：`FIRST_PAINT` → `指令 /yumoai uirects 收到` → `uirects ... sel=.ya-panel w=427 h=97`
  → `stage=CSS_SETTLED` → `FONTS_SETTLED` → `READY_PAINT` → `SUMMARY status=ready`

## 改动（只改 `ci/visual/scenario/yumoai/chat-panel.sh`）

- **按 V 前**：固定 `sleep 2` 改为轮询 `/api/screen/state` 直到 `"name":null`（`ReceivingLevelScreen`
  还在时 V 会被吃掉，慢机器上 2 秒不够）。
- **探针前**：先等 AUI 打 `stage=SUMMARY status=ready`（ApricityUI 自己的就绪信号，晚于最后一次
  layout commit 且带 `quietMs=150`），再连发 `/yumoai uirects`，要求连续两轮读数一致且
  `.ya-panel` w/h > 0、`#ya-input` w > 0 才拍图。
- **超时**：10 秒未就绪记 `layout_ready=0`，把最后一组 rect 原文写进 `scene.txt`，照常拍图，不凑绿。
- `chat-panel-gate.sh` 一条断言未动。
- 说明：工单建议轮询 `/api/screen/ui`，但 scaffold 的 `ScreenDump` 只遍历 Minecraft `Screen` 的控件树，
  AUI 文档元素不在其中（`YumoAiLayoutDump` 注释亦说明）；AUI 的矩形只能从 `/yumoai uirects` 探针拿，
  所以轮询的是探针日志里的读数。

## 统计

改前（main `4e40152`）：连跑两批各 8 轮，共 16 轮。B 类 1 次，A 类（V 被加载界面吃掉）3 次，绿 12 次。

| run | 结果 | 类别 | 关键原文 |
| --- | --- | --- | --- |
| 48005973109 | red | A | `key_v ... mode=screen` `panel_v=0 scene=fail_panel` |
| 48005986324 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48005993980 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48006002186 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48006009914 | red | A | `key_v ... mode=screen` `panel_v=0 scene=fail_panel` |
| 48006028737 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48006035428 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48006044757 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48012935976 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48012942034 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48012947592 | red | A | `key_v ... mode=screen` `panel_v=0 scene=fail_panel` |
| 48012953067 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48012959020 | red | **B** | `.ya-panel w=427 h=97` `#ya-input w=0` `verdict=1` |
| 48012964134 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48012969768 | green | - | `panel_v=1 scene=ok` `verdict=0` |
| 48012975970 | green | - | `panel_v=1 scene=ok` `verdict=0` |

改后（`YuMo-233/fix-panel` `552b1a3`）：连跑 8 轮，8 绿，B 类 0 次，A 类 0 次；每轮
`aui_ready=1`、`layout_ready=1`、`layout_polls=2`，探针读数统一为 `.ya-panel 360x224`、
`#ya-input 308x17`。

| run | 结果 | layout_ready | verdict |
| --- | --- | --- | --- |
| 48012067963 | green | 1 | 0 |
| 48012074117 | green | 1 | 0 |
| 48012079626 | green | 1 | 0 |
| 48012085370 | green | 1 | 0 |
| 48012091272 | green | 1 | 0 |
| 48012096416 | green | 1 | 0 |
| 48012101025 | green | 1 | 0 |
| 48012106834 | green | 1 | 0 |

（试点轮 48011358778 也绿。）

## 复跑

```sh
gh workflow run visual.yml -R YuMo-233/yumoai --ref <分支> -f scene=yumoai/chat-panel -f scaffold_ref=visual-v3
```

判据只认 `gate-chat-panel.txt` 里的 `verdict=`；`conclusion=success` 不算绿。
