# Item 201 · 聊天面板「拍照」按钮白底近白字

## 结论

- `#ya-photo` 的白底是刻意保留的次要操作样式，问题只在字色：原为 `var(--ya-bubble-ink)`（`#e4e7ec`，气泡用的近白字），落在 `#ffffff` 上几乎不可见。
- 修复只改一行：`src/main/resources/yumoai-ai/pages/chat.css:548` 的 `color` 从 `var(--ya-bubble-ink)` 换成 `#08111d`，与 `#ya-send` 同款深色。白底、圆角、内边距、按钮尺寸均未动。
- 未加描边。白底按钮压在深色输入胶囊 `.ya-input-row` 上，实拍中边界已经清楚；加 `border` 会改变当前 `border: 0` 的视觉，没有必要。
- `#ya-send`、气泡、`--ya-bubble-ink`（气泡仍用近白字）、`chat-screen.html`、拍照模式/取景框/PNG 发送链路均未改。

## 实现要点

### 样式（只改这一行）

`src/main/resources/yumoai-ai/pages/chat.css:540-551`：

```css
#ya-photo {
    width: auto;
    min-width: 0;
    flex: 0 0 auto;
    padding: 4px 10px;
    border: 0;
    border-radius: 12px;
    background: #ffffff;
    color: #08111d;
    white-space: nowrap;
    box-shadow: none;
}
```

- 第 548 行：`color: var(--ya-bubble-ink);` → `color: #08111d;`
- `#ya-send`（`chat.css:524-535`）保持 `background: var(--ya-accent); color: #08111d;`。
- `--ya-bubble-ink` 仍是 `#e4e7ec`（`chat.css:74`），没有改主题变量，气泡里的近白字不受影响。
- HTML 第 33 行仍是 `<button id="ya-photo" class="button button-small">拍照</button>`，第 34 行发送按钮一字未动。

### hover / focus

- `#ya-photo` 没有自己的 `:hover` / `:focus` 规则。它是 id 选择器，普通态和 hover 态都压过 ApricityUI 主题的 `.ore-theme .button` / `.ore-theme .button:hover`，所以 hover 时仍是白底 + `#08111d`，不会再出现白字组合。
- 焦点只在输入胶囊上：`chat.css:518-522` 的 `.ya-screen .ya-input-row:focus-within` 给胶囊加 `border` 与 1px `outline`，不改变 `#ya-photo` 的字色；`:focus` 的 outline 规则未动。
- 结论：没有遗留的看不清组合。

### 测试（G-BTN-04）

`src/test/java/com/yumo233/yumoai/ui/AuiPageCssTest.java:231-245` 新增：

```java
@Test
@DisplayName("Item 201：拍照按钮白底深字，发送按钮配色不变")
void photoButtonUsesDarkTextOnWhiteBackground() throws IOException {
    ...
    assertEquals("#ffffff", backgroundOf(photo, "#ya-photo"), "拍照按钮保留白底");
    assertEquals("#08111d", declarationOf(photo, "color", "#ya-photo"),
            "白底上的拍照按钮文字必须使用与发送按钮相同的深色");
    ...
    assertEquals("var(--ya-accent)", backgroundOf(send, "#ya-send"), "发送按钮底色不变");
    assertEquals("#08111d", declarationOf(send, "color", "#ya-send"), "发送按钮字色不变");
}
```

同文件 `:313-320` 新增 `declarationOf`：按完整属性名匹配普通声明，避免把 `background-color` 误当成 `background`。

## 验证

### G-BTN-01 单测 / 构建

```text
./gradlew build test --rerun-tasks --console=plain
BUILD SUCCESSFUL in 1m 7s
suites=41 tests=346 failures=0 errors=0 skipped=4
```

`AuiPageCssTest` 单独复跑：`tests=9 skipped=0 failures=0 errors=0`，Item 201 新断言通过。HTML 的 `#ya-photo` 与 `#ya-send` 仍在（见上方行号），测试同时锁定了 `#ya-send` 的 `var(--ya-accent)` / `#08111d` 未变。

### G-BTN-02 云端实拍

本轮修复后的云端 run：

- run id：`48562198529`
- URL：https://github.com/YuMo-233/yumoai/actions/runs/48562198529
- dispatch：`scene=yumoai/chat-panel`、`window_width=1280`、`window_height=720`、`gui_scale=2`
- 实测：`window=1280x720 guiScale=2 gui=640x360`、`form=modal-full`、`scene=ok`、`panel_v=1`、`aui_ready=1`
- 判据：`gate-chat-panel.txt` 末尾 `verdict=0`，8 组断言全 PASS（含焦点圈四条边像素）
- 产物：`visual-yumoai-115/yumoai/chat-panel/shots/chat-panel.png`，1280×720，`450934 bytes`

实拍图（完整聊天面板，输入行右侧「拍照」可读）：

![修复后聊天面板 1280×720](../evidence-item201/chat-panel-after-1280x720.png)

按钮局部 4 倍放大对比（左 = 修复前，右 = 修复后）：

![拍照按钮前后对比](../evidence-item201/photo-button-before-after-4x.png)

### G-BTN-03 改动与前后读数

改动文件只有两个：

- `src/main/resources/yumoai-ai/pages/chat.css`：第 548 行字色，一行替换。
- `src/test/java/com/yumo233/yumoai/ui/AuiPageCssTest.java`：新增 Item 201 断言与 `declarationOf` 辅助方法。

| 项 | 修复前 | 修复后 |
|---|---|---|
| 云端 run | `48486931079`（854×480） | `48562198529`（1280×720） |
| artifact | `visual-yumoai-114` | `visual-yumoai-115` |
| 截图尺寸 / 字节数 | 854×480 / `367160` | 1280×720 / `450934` |
| `#ya-photo` rect（CSS px） | `x=213 y=151 w=38 h=19 right=251 bottom=170` | `x=400 y=272 w=38 h=19 right=438 bottom=291` |
| `#ya-photo` 内部亮度 min / mean | `230` / `251.07` | `15` / `218.02` |
| 内部 `luma<80` 像素 | `0` | `146` |
| 内部 `luma<120` 像素 | `0` | `178` |

读数口径：

- 探针矩形是 GUI 坐标；截图是 2 倍缩放，裁区按 `rect × 2` 映射到 PNG。
- 为避免圆角背景干扰，只统计按钮内部：设备像素 `x+12 … x+w-12`、`y+6 … y+h-6`，两次裁区均为 1352 像素。
- 亮度 `0.299R + 0.587G + 0.114B`。修复前按钮内部最暗也有 230，说明「拍照」两个字与白底几乎没有反差；修复后出现 146 个 `luma<80` 的深色文字像素，最暗 15。
- 两张整屏截图分辨率不同，字节数只作记录，不用来横向比较画质；可横向比较的是按钮局部亮度。

修复前那次 run 的 `verdict=1` 是 854×480 下 `modal-tiny` 的已知几何问题（`.ya-panel 200x128`、`#ya-status` 0×0），不是字色问题；它只用于取 before 的矩形和截图，未当作绿色门禁。

### G-BTN-04 CSS 断言

仓库已有 `AuiPageCssTest`，已补断言（见上）。没有另造新测试框架。

## 门禁文件说明

项目 `CLAUDE.md` 指向 `GATES.md`，但当前 worktree 中 `GATES.md` 不存在（检查结果为 `MISSING`）。因此本报告按任务书的 `G-BTN-01` ~ `G-BTN-04` 记录真实验收读数，未修改不存在的门禁台账，也没有拿 `conclusion=success` 冒充 `verdict=0`。

## 范围确认

- 拍照行为零改动：按钮仍进入拍照模式、取景框、发送 PNG 的原链路。
- 未动 `#ya-send`、气泡、`--ya-bubble-ink`、`chat-screen.html`、主题变量。
- 未新增依赖、未改构建脚本、未改 CI 场景或门禁脚本。
