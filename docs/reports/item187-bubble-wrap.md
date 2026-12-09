# Item 187 · 气泡中文不换行的修复

## 结论

AUI 1.3.2 折行只认显式 `width`，**不认 `max-width`**：气泡过去只写 `max-width: 68%`，
盒子被 flex 收到 68%，折行宽却取成整行宽（≈100%），文字在整行宽处折行 → 画到气泡圆角外面；
而可绘制行数又按窄盒子的内容高截断，于是「气泡下方还有空高、后半句却没画出来」同时成立。

修法两条腿一起：宽度由 Java 每帧下发内联 `width`（按面板宽度的百分比算成裸 px），
行高改成整数 `px`（倍数行高会让 AUI 少算一行）。

## 根因（AUI 1.3.2 源码）

| 现象 | 源码位置 | 机制 |
|---|---|---|
| 文字画到圆角外 | `style/Text.java:1376 resolveWrapWidth(Element, Text)` | 折行宽只认显式 `width` / 表格分配 / 包含块宽；`max-width` 完全不参与。气泡写 `max-width: 68%` 时折行宽 ≈ 100% |
| `max-width: calc()/min()` 静默失效 | `layout/CssLength.numberValue()` 为 null 时当 +∞ | Flex 里不生效；内联 style 走 `style/InlineStyleDeclaration.parse` 吃裸长度最稳 |
| 折出来的行画不出来 | `init/Element.java:3214 resolveRenderedLines` | `int heightLineCount = max(1, floor(contentHeight / max(1, text.lineHeight)))`；行高是 `Text.java:629 calculateLineHeight` 的 `9px × 1.35 = 12.15px`，2 行内容高 24.3 / 12.15 在浮点里是 `1.9999999999999998`，floor 成 1 |
| 硬换行被折成空格 | `normalizeWhiteSpaceContent`（`Text.java`） | `white-space: normal` 会把 `\n` 折成空格；改用 `normal` 后由 Java 把 `\n` 转 `<br>`（AUI 自己 `dom/InnerText.java:50` 也这么干） |

## 改了什么

**宽度下发（新代码）**

- `src/main/java/com/yumo233/yumoai/ui/BubbleSizing.java`（新）
  - `BUBBLE_INSET = 20`：与 `chat.css` 里 `#ya-log .ya-bubble` 的 `padding: 7px 9px`（左右各 9）
    + `border: 1px`（左右各 1）对账，`9 × 2 + 1 × 2 = 20`。
  - `WIDTH_SLACK = 2`：AUI 用 `ceil(font.width(text))`，Java 侧同一套字体取整顺序不同，留 1~2px 余量。
  - `maxWidthFor(double ratio, int logContentWidth) = floor(ratio × logContentWidth)`（气泡外框宽）。
  - `widthPx(text, self) = min(上限, 自然宽 + 22)`：短句按内容收缩，超长句才顶到上限折行。
- `src/main/java/com/yumo233/yumoai/ui/ChatLogHtml.java`：`OTHER_BUBBLE_WIDTH_RATIO = 0.86`、
  `BUBBLE_WIDTH_RATIO = 0.68`；气泡与照片 caption 下发同图宽内联 `width`；`key(...)` 指纹追加
  `bubbles.key()`，宽度口径一变文档指纹跟着变。
- `src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java`：`bubbleSizing(Element log)`（照 `photoSizing`
  范式，面板内宽算两次）、`measureTextWidth(String)`（`Minecraft.getInstance().font.width` 逐行
  ceil 取最大）、`applyLiveWidth(...)`（流式每帧 `setInlineStyleProperty("width", ...)`）。

**样式**

- `src/main/resources/yumoai-ai/pages/chat.css`：气泡与工具块文字 `white-space: normal`
  + `word-break: break-all` + `overflow-wrap: break-word`（CJK 在 `normal` 下就能断行，
  `break-all` 只对西文生效、保留无害）；`line-height: 1.35` → **`12px`**；
  `.ya-tool-head` 保持 `nowrap + ellipsis`（工具名那行只给一行，加长用 tooltip）；
  `.ya-photo-caption` 补 `box-sizing: border-box`，照片比例规则没动。
- 两个 `version.txt` → `20`（气泡、焦点圈、工具块各动过，版本号按改 CSS 的次数走）。

**单测**

- `src/test/java/com/yumo233/yumoai/ui/BubbleWrapTest.java`（新，12 条）：比例换算、长文顶上限
  /短文收缩、多行取最长、两侧不越界、量不到回退 CSS、CSS 折行开关、68%/86% 对账、
  `BUBBLE_INSET` 对账、硬换行转 `<br>`、照片 caption 宽度、宽度进指纹、
  **行高必须是整数 `px`**（正则断言单位是 `px`，并拿 9×1.35 当反例复现「少算一行」）。
- `src/test/java/com/yumo233/yumoai/ui/ChatWechatLayoutTest.java`、`ToolRecordLayoutTest.java`：
  折行/行高断言同步更新。

**判据脚本**

- `ci/visual/scenario/yumoai/chat-panel-gate.sh` 断言 6 追加：`textInside`（文字行宽 ≤ 气泡内容宽）、
  `noClip`（折出来的行都画得下）、`toolTextInside`（工具块文字没出界）、`worstText`（最宽处读数）。
  场景里的对话与工具 label/result 全改成超一行宽的长中文（玩家 ≤ 232px ≈ 25 字、AI ≤ 294px ≈ 32 字），
  否则量不到折行。

## 配置/计算口径

```
玩家气泡外框宽上限 = floor(0.68 × 日志内容宽)     # BUBBLE_WIDTH_RATIO
AI 气泡外框宽上限  = floor(0.86 × 日志内容宽)     # OTHER_BUBBLE_WIDTH_RATIO
实际下发宽度        = min(上限, 文本最宽行像素宽 + 22)
日志内容宽         = #ya-log 的 x/w 减掉 padding（与 PhotoSizing 同一口径）
行高               = 12px（必须整数，见根因第三行）
```

G-AICORE-66 对账：`0.68` / `0.86` 这两个常量与 CSS 里的 `max-width: 68%` 同值；
CSS 那条只作视觉兜底，**真正生效的是内联 `width`**。

## 云端读数

命令（本机不起 MC 客户端）：

```
gh workflow run visual.yml -R YuMo-233/yumoai --ref YuMo-233/item187-bubble-wrap \
  -f scene=yumoai/chat-panel -f window_width=1280 -f window_height=720 -f gui_scale=2
```

窗口 1280x720 → GUI 640x360，guiScale=2，chat 面板 360x250。

| 项 | 改前（run `48382844164`，`visual-yumoai-91`） | 改后（run `48397302394`，`visual-yumoai-94`，head `849f8fe`） |
|---|---|---|
| `verdict` | `1` | **`0`** |
| 探针 `uibubbles` | `playerBubble=257,-87,230,28 aiBubble=149,17,291,40 toolBlock=149,-51,338,60 insideLog=true toolInside=true **textInside=false noClip=false** toolTextInside=true worstText=bubble@257,-87,230,28:105` | `playerBubble=258,-101,229,40 aiBubble=149,16,290,40 toolBlock=149,-53,338,60 insideLog=true toolInside=true **textInside=true noClip=true** toolTextInside=true **toolNoClip=true** worstText=none` |
| 气泡高 | 28 / 40（行数被截） | 40 / 40（折出来的行都画得下） |
| 焦点圈宽（同一轮产物里的 `uifocus`） | — | 2px 版 `rowOutlineW=2.0`；主人要求改细后，1px 版 run `48405761624`（`visual-yumoai-96`，head `2d3150e`）读 `rowOutlineW=1.0`，`rowOutlineColor`/`rowOutlineOffset`/`rowRadius`/`rowRect` 全不变，`verdict=0`；气泡读数与 2px 版一致（`textInside=true noClip=true toolTextInside=true toolNoClip=true worstText=none`），圈宽没动到布局 |

判据里量的是「文字行宽 ≤ 气泡内容宽」「折出来的行都在内容高内」——是探针用 AUI 的
`Text.wrap` + `Text.measureLine` 在运行时逐行量出来的，不是面板亮度那种间接数字。
截图只存盘，看图归主人。

## 门禁

`D:/app/yumoai/GATES.md` 追加三条（编号接仓库内代码注释的 AICORE 序号，61 之后）：

- **G-AICORE-65** 气泡与工具块长中文折行、文字不出界、不被裁行（单测 + 云端 `verdict=0`）。
- **G-AICORE-66** 两侧气泡最大宽度比例与 CSS 对账（68% / 86%）。
- **G-AICORE-67** 输入条焦点圈（见 `item187-green-input-frame.md`）。
- **G-AICORE-68** 焦点圈收细到 1px 后四条边都还在：除上面的单测与 `rowOutlineW` 读数，
  门禁新增断言 8，用 `ci/visual/scenario/yumoai/outline_edges.py` 在截图上逐边数强调色像素，
  四边命中数各自 > 0 才算过（这是本条门禁唯一读像素的地方，只判「有没有边」，不判色调）。

## 没做的事

- **没有合并任何 PR**：PR #28（Item 186）按工单先不合，绿框 + 换行两件事做完一起报主人验收。
- 照片/图片比例规则、发送键与面板几何都没动。
