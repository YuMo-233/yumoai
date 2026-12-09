# Item 186 · 聊天栏暗色磨砂 + AI 气泡 + 工具块

## 结论

- 聊天面板背景与配色回到暗色磨砂：面板近黑实底 `#101216`，消息区 `#0e1117`（`rgba(6,8,12,0.55)` 垫在不透明面板底上），玩家/AI/工具文字近白。
- AI 消息不再裸文本：玩家右侧深蓝灰气泡、AI 左侧中性深灰气泡，两侧都有 1px 亮边 + 说话人一角的收小圆角。
- 工具调用不再是一行灰字：头行（工具名 + 状态、浅一档底色）+ 正文标签 + 结果区（深底、左边框），成功/进行中/失败三色。
- 长中文换行规则未动（`white-space: pre-wrap` + `word-break: break-all` + `overflow-wrap: break-word`，Item 70）；照片比例未动（PR #27）。
- 未碰计划卡、设置页、HUD、输入行。

## 参考口径

本机已无 Claude 官方桌面版（安装目录只剩 `Update.exe` / `squirrel.exe`，`resources/app.asar` 不在），且按协调者口径不再解包任何本地程序。参考材料只有两类：

1. 主人口述设计值：暗色、近黑、微冷；气泡分两侧；工具块「头一行 + 内容区」。
2. 公开截图原图（官方桌面版教程/发布图文 + 部分第三方 Claude Code UI 截图，只取形状，不取色值）。原图与来源 URL 存在 `docs/reference/claude-desktop-bubbles/`（两份 manifest）。

因此色值/圆角是照主人口述 + 截图观感定值，不是从官方 CSS 抠出来的原值；形状与层级（气泡分侧、工具块三段）按截图形态。

## 实现要点（代码可读，只列结论）

### 颜色与形状（`src/main/resources/yumoai-ai/pages/chat.css`）

| token | 值 | 用途 |
|---|---|---|
| `--ya-surface` | `#101216` | 面板底（不透明，AUI 无 backdrop-filter） |
| `--ya-chat-bg` | `rgba(6,8,12,0.55)` | 消息区 |
| `--ya-bubble-self` / edge | `#2a3240` / `#3d4a5e` | 玩家气泡 |
| `--ya-bubble-other` / edge | `#1a1e24` / `#2c333c` | AI 气泡 |
| `--ya-bubble-ink` | `#e4e7ec` | 气泡文字 |
| `--ya-bubble-radius` / tail | `10px` / `4px` | 圆角 / 说话人一角收小 |
| `--ya-tool-bg` / head-bg | `#171b21` / `#1e242c` | 工具块底 / 头行 |
| `--ya-tool-edge` / code-bg | `#2f3742` / `#0e1218` | 工具块边 / 结果区底 |
| `--ya-tool-ink` / result-ink | `#c7ced8` / `#9fb0c0` | 工具名+标签 / 结果 |
| `--ya-ok` / `--ya-fail` | `#63b981` / `#e27a72` | 状态色 |

- 玩家气泡 `flex-end`，尾巴在右下；AI 气泡 `flex-start`、可用宽 86%，尾巴在左下。
- 玩家气泡宽上限仍 68%（`ChatLogHtml.BUBBLE_WIDTH_RATIO`，照片比例契约），AI 86% 只为长文/多段。
- 工具块 `width:100%` + `border-box`，头行 `nowrap+ellipsis`（全文在 `title`），标签与结果区各自 `pre-wrap + break-all`。
- 面板用 1px 亮边 + 上下内阴影模拟磨砂（AUI 1.3.2 没有 `backdrop-filter`，不写不支持属性）。

### 工具调用 HTML（`ToolCallLog.Entry.html()`）

```
<div class="ya-tool ya-tool-{ok|running|fail}" title="全文">
  <div class="ya-tool-head">
    <span class="ya-tool-icon">⚙</span>
    <span class="ya-tool-name">工具名</span>
    <span class="ya-tool-state"> · 成功/进行中/失败</span>
  </div>
  <div class="ya-tool-body">
    <div class="ya-tool-label">在干什么</div>
    <div class="ya-tool-result">结果摘要（仅失败时显示）</div>
  </div>
</div>
```

结果区放 `brief`（成功摘要或失败原因），与「在干什么」分开；没有 brief 时才省略结果区。

### 取证探针

- `/yumoai chatdemo`（`YumoAiCommands`）：清历史 + 清工具记录，塞 2 条玩家 + 2 条 AI（含一条长中文）和 2 条工具记录（set_recruit 成功、set_gate 失败），开面板、重画、dump 矩形。
- `YumoAiUi.refreshChat()`：`runOnClientThread` 里重画消息区（指令通道不保证在渲染线程）。
- `YumoAiUiProbe.emitChatBubbleCounts`：输出一行 `uibubbles doc=... rows= self= other= bubbles= tools= playerBubble= aiBubble= toolBlock= insideLog= toolInside=`（rect 为 `x,y,w,h` 或 `none`）。
- `ci/visual/scenario/yumoai/chat-panel.sh`：V 键开面板后跑 `/yumoai chatdemo`，再走原探针/拍图流程。
- `ci/visual/scenario/yumoai/chat-panel-gate.sh`：新增断言 6（气泡数=消息行数、玩家/AI 气泡与工具块有正尺寸、都在日志区不越界）；环境断言同时认 854×480 与 1280×720 两套几何（后者的 modal-full 才能显示 4 条消息 + 工具块）。

## 验证

### 单测

`./gradlew build test --rerun-tasks`：`suites=33 tests=274 failures=0 errors=0 skipped=4`。

同步断言：ChatWechatLayoutTest（暗色 token + AI 气泡）、ToolRecordLayoutTest（工具块三段 + 失败色）、ToolCallLogTest（成功结果带 `ya-tool-result`）。

### 云端

- before 参照：main 分支 run `48323936446`（scene=`yumoai/chat-panel-e2e`，854×480 / guiScale 2 / modal-tiny），artifact `visual-yumoai-79`。
- after：run `48344592919`（`visual.yml`，scene=`yumoai/chat-panel`，1280×720 / guiScale 2 / modal-full，head `d5a1ac5`），`verdict=0`。
- gate 探针：`chatdemo={"ok":true,"executed":"client"}`、`panel_v=1`、`scene=ok`；一轮总耗时 414.3s（环境准备 324.1s 是云端 runner 慢，非本改动）。
- 截图：artifact `visual-yumoai-82`，路径 `.tmp-visual/after/yumoai/chat-panel/shots/chat-panel.png`（1280×720，未 Read，只存盘）。

### 量化读数

- 面板平均亮度：before `153.39`（main，modal-tiny）→ after `33.58`（modal-full），暗了约 78%；消息区 `#ya-log` after `31.76`。裁区用探针 rect `.ya-panel`（CSS px ×2：x=140 y=55 w=360 h=250 → PNG 280,110,720,500），亮度 0.299R+0.587G+0.114B 均值；before n=102400、after n=360000。
- 整屏亮度（png-stats）：after `99.86`，meanRGB=(92.03,100.22,119.36)，nonblack=0.9984。
- 气泡计数：before `rows=2 self=1 other=1 bubbles=2 tools=0`（modal-tiny 只留 2 条、AI 无气泡）；after `rows=4 self=2 other=2 bubbles=4 tools=2`，气泡数 = 消息行数 4=4。
- after 矩形：面板 `.ya-panel x=140 y=55 w=360 h=250 right=500 bottom=305`；日志 `#ya-log x=141 y=80 w=358 h=172`；玩家气泡 `257,-53,230,28`；AI 气泡 `149,51,231,28`；工具块 `149,-17,338,60`；`insideLog=true`、`toolInside=true`。
- 长中文：玩家长中文气泡右边界 257+230=487 ≤ 日志区右边界 499，未越界；`word-break: break-all` 未动，行盒不超出气泡内宽。

## 参考图清单

原图落盘在 `docs/reference/claude-desktop-bubbles/`；完整字段（字节数、contentType）见同目录 `manifest.json` / `manifest-toolcall.json`。下表是任务要求的来源指针。

| 文件 | 原图 URL | 来源页 |
|---|---|---|
| claude-code-desktop-guide-01.png | https://i-blog.csdnimg.cn/img_convert/424b90900f880b5db9f0bd037fafdbb2.png | https://blog.csdn.net/oscar999/article/details/159770700 |
| claude-code-desktop-cn-01.png | https://i-blog.csdnimg.cn/direct/0b241934f51b4103a083eddc9baae663.png | https://blog.csdn.net/GHY2016/article/details/160635552 |
| claude-code-desktop-release-01.webp | https://oss.xyyzone.com/jishuzhan/article/2067419361714991105/51461f5d3fad9d0c55f50a1d6c93f8a3.webp | https://jishuzhan.net/article/2067419361714991105 |
| claude-code-desktop-tutorial-01.png | https://i-blog.csdnimg.cn/direct/e9df2cc2e9104e4c9cbd62bc39ec98ff.png | https://blog.csdn.net/lxttzlove/article/details/162407707 |
| claude-code-desktop-tutorial-02.png | https://i-blog.csdnimg.cn/direct/b7d03359331b423583b4dbafc12ccf94.png | https://blog.csdn.net/lxttzlove/article/details/162407707 |
| claude-code-desktop-tutorial-03.png | https://i-blog.csdnimg.cn/direct/6778d66a336a43af98571cda70467a38.png | https://blog.csdn.net/lxttzlove/article/details/162407707 |
| claude-code-ui-01.png | https://i-blog.csdnimg.cn/direct/d0ab19638b8d46e4839a6555961b021b.png | https://blog.csdn.net/weixin_53237920/article/details/157292528 |
| claude-code-cn-windows-01.png | https://i-blog.csdnimg.cn/img_convert/f3809b399e2c067a228b9f36ab278089.png | https://blog.csdn.net/jarvisuni/article/details/161138151 |
| claude-code-desktop-oschina-01.png | https://oscimg.oschina.net/oscnet/up-6a9b23ec9936bc66443f572021e3286ebf8.png | https://www.oschina.net/news/394703 |
| claude-code-desktop-guide-02.webp | https://www.aitntnews.com/pictures/2025/12/29/c9893525-e45a-11f0-b209-fa163e47d677.webp | https://www.aitntnews.com/newDetail.html?newId=21082 |
| claude-code-visual-01.png（403，未落盘） | https://i-blog.csdnimg.cn/img_convert/6bbc82d94df14c5a974adc903c1d6511.png | https://jishuzhan.net/article/1955424143326883841 |
| claude-code-desktop-app-guide-01.png（403，未落盘） | https://i-blog.csdnimg.cn/direct/a7fc1b3c7c35484bb0d0be8274426f65.png | https://jishuzhan.net/article/2042777609835184130 |
| toolcall-ref-01.png | https://www.xmsumi.com/storage/picture/20250826/154333b1116bc2930965adda54004452.png | https://www.xmsumi.com/detail/1483 |
| toolcall-ref-02.png | https://www.xmsumi.com/storage/picture/20250630/1145064707a2d7028b958a8be1a08292.png | https://www.xmsumi.com/detail/1146 |
| toolcall-ref-04.png | https://i-blog.csdnimg.cn/direct/6fb43e908fef4af2b2f0a4847ea57edc.png | https://blog.csdn.net/Little_Carter/article/details/155130127 |
| toolcall-ref-05.png | https://i-blog.csdnimg.cn/direct/d0ab19638b8d46e4839a6555961b021b.png | https://blog.csdn.net/weixin_53237920/article/details/157292528 |
| toolcall-ref-06.jpg | https://ai-bio.cn/wp-content/uploads/2026/02/claude-code-official-homepage.jpg | https://ai-bio.cn/sites/4822.html |
| toolcall-ref-07.png | https://www.xmsumi.com/storage/picture/20250826/154336dc1dc2848f7008dde1efd02550.png | https://www.xmsumi.com/detail/1483 |
| toolcall-ref-08.png | https://www.kdjingpai.com/wp-content/uploads/2025/07/bfd9732b37da1cf.png | https://www.kdjingpai.com/claude-code-ui/ |
| toolcall-ref-09.png | https://i-blog.csdnimg.cn/direct/e2bb5891194d4fb983e4a8b483570936.png | https://blog.csdn.net/weixin_53237920/article/details/157292528 |
| toolcall-ref-10.png | https://ai-bot.cn/wp-content/uploads/2025/02/Claude-Code-website.png | https://ai-bot.cn/learn-about/ |
| toolcall-ref-11.webp | https://oss.xyyzone.com/jishuzhan/article/2029017069187039234/5869da934605b398c67583e324cece9e.webp | https://jishuzhan.net/article/2029017069187039234 |
| toolcall-ref-12.png | https://www.novatools.cn/_next/image?url=https:%2F%2Fassets.novatools.cn%2Fimages%2F2025%2F03%2F8fe4da327770.png&w=1080&q=75 | https://www.novatools.cn/tools/claude |
| toolcall-ref-03.png（403，未落盘） | https://i-blog.csdnimg.cn/img_convert/6bbc82d94df14c5a974adc903c1d6511.png | https://jishuzhan.net/article/1955424143326883841 |

## 已知限制

- 工具记录目前只有 `label`（在干什么）与 `brief`（结果摘要，成功/失败都压成一行、最多 60 字），拿不到完整入参/输出；块里的结果区只能显示这行摘要。
- modal-tiny（GUI 高 < 140）只留最近 2 条消息、工具记录整组不显示——这是既有预算策略（`trimForForm`），本轮没动；看工具块要 modal-compact 及以上。
- AUI 1.3.2 无 `backdrop-filter`，磨砂观感用「不透明近黑底 + 1px 亮边 + 内阴影 + 半透明消息区」替代，不是真正的背景模糊。
- modal-full（360×250）日志区高 172px，4 条消息 + 2 个工具块装不下，面板滚到底：截图里可见的是底部内容，前两条消息与第一个工具块在视口上方（探针 rect y 为负：玩家气泡 `-53`、工具块 `-17`），属纵向滚动不是裁切；`insideLog`/`toolInside` 只判横向越界，仍为 true。
