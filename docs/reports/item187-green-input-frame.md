# Item 187 · 输入栏那个绿框框是哪来的

## 结论

**是遗留样式，不是这次加的。** 绿框是 Ore 主题给「表单类控件拿到焦点」时画的焦点环，
挂在输入框 `<input id="ya-input" class="form-input">` 上；面板一打开 Java 就把焦点塞进输入框，
所以框一直亮着。本仓库的样式从来没写过 `outline`，只是过去暗色改造前后的观感把它盖住了，
Item 186 把输入行改成暗底胶囊 + 蓝色发送键之后，这个绿环反而更扎眼。

主人拍板「走 A」后已改：**只覆盖我们自己的页面样式，主题文件一个字没动**，做法与读数见文末两节。

## 出处

| 项 | 位置 |
|---|---|
| 规则本体 | ApricityUI 1.3.2 jar 内 `assets/apricityui/apricity/apricityui/theme/ore/ore.css:462-467` |
| 颜色 token | 同文件 `:30` `--green: #3c8527`（= RGB `(60,133,39)`） |
| 谁挂的类 | `src/main/resources/yumoai-ai/pages/chat-screen.html:31` `<input id="ya-input" class="form-input" type="text" …>` |
| 谁抢的焦点 | `src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java:277-281`（`focusPending` → `input.focus()`），`YumoAiUi.java:1014`、`:1045-1048`（mousedown 也 focus）、`:1086`、`src/main/java/com/yumo233/yumoai/ui/YumoAiInjection.java:93` |

规则原文（`ore.css:462-467`）：

```css
.ore-theme .form-input:focus,
.ore-theme .form-select:focus,
.ore-theme .form-textarea:focus {
  border-color: var(--focus);
  outline: 2px solid var(--green);
  outline-offset: 0;
}
```

## 怎么确认的

1. **像素层面**：Item 186 的云端截图里，绿色像素 4724 个，颜色**全部**是 `(60,133,39)`，
   与 `--green: #3c8527` 逐位吻合；bbox `x 320..879 / y 543..582`，沿 `y=560` 一行只有
   `x=320..323` 与 `x=876..879` 两条竖边，`y=580..582` 有 560/556 个绿 —— 是**矩形描边**，不是色块。
   同一区域里输入行底色是 `#1a1f27`（占 `x≈300..979`）、发送键是 `--ya-accent` 的蓝 `#5aa9ff`
   （`x 888..971`），说明绿框只套在输入框上、不含发送键。
2. **代码层面**：`git log -S outline -- src/main/resources/yumoai-ai/pages/` **零命中** ——
   本仓库的页面样式从没写过一个 `outline`。
3. **焦点来源**：`git log -S focusPending` 与 `git log -S "input.focus()" -- src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java`
   都只命中 `e4ff691`「AI 对话核心 v1」—— 抢焦点是第一天就有的老行为。
4. **为什么现在才看见**：`#ya-input` 这条规则（`chat.css:469-482`）只覆盖了 `border` / `background` /
   `box-shadow`（后者是专门为了盖掉主题给 `.form-input` 垫的顶部凹槽），**没覆盖 `outline`**。
   `outline` 不在 `border` 的覆盖范围内，主题的焦点环因此一直画在框外 2px。

## 最终做法（主人拍板「走 A」：只改我们自己的页面，不动主题文件）

主题里那条规则一个字没动（`ore.css` 属于 ApricityUI jar，改它会把别的页面一起带歪）。
我们只在 `src/main/resources/yumoai-ai/pages/chat.css` 里覆盖：

```css
#ya-input {
    …
    outline: none;            /* id 权重 (1,0,0) 压过主题 .ore-theme .form-input:focus 的 (0,3,0) */
}

/* 焦点表达改画在有 16px 圆角的胶囊上，而不是无边框无圆角的输入框自己身上；圈宽 1px */
.ya-screen .ya-input-row:focus-within {
    border-color: var(--ya-accent);
    outline: 1px solid var(--ya-accent);
    outline-offset: 0;
}
```

为什么这样写才真的生效（AUI 1.3.2 解包源码核过）：

- **`outline` 会跟着圆角走**：`render/Rect.java:310 drawOutline` 复用边框那套圆角带绘制，
  外边缘半径 = 边框盒半径 + `outline-offset` + 线宽。原来那圈是方的，是因为 `#ya-input` 自己
  没有 `border-radius`（圆角只长在父胶囊 `.ya-input-row` 上），不是 AUI 不会画圆。
- **`:focus-within` 原生支持**：`parser/Selector.java:58-67` 从 `document.getFocusedElement()`
  沿 `parentElement` 上溯比对；`init/Element.java:940 setFocus` 改完自己的 `isFocus` 后会给每个
  祖先派发一次 `focus-within` 重算。所以焦点一进输入框胶囊就亮、一失焦就灭，不需要 Java 再挂类。
- **没用 `box-shadow` 画圈**：`render/Graph.java:748 addOuterShadowVertices` 开头
  `if (blur <= 0.001f) return;`，`box-shadow: 0 0 0 1px` 这种零模糊圈在 AUI 里一个像素都不画。

颜色取 `--ya-accent: #5aa9ff`（`chat.css:87`，发送键同色）：它是这面板里唯一的强调色，
深底 `#1a1f27` 上对比度足够，和主题绿 `#3c8527` 那句「游戏化绿」彻底分开。

## 运行时读数（云端 GitHub Actions，run `48397302394`，artifact `visual-yumoai-94`）

探针 `uifocus` 行（`/yumoai uirects`，GUI 640x360、guiScale=2）：

```
uifocus doc=yumoai/ai/chat-screen.html focused=ya-input
  inputOutlineW=0.0 inputOutlineColor=none
  rowOutlineW=2.0 rowOutlineColor=#FF5AA9FF rowOutlineOffset=0.0
  rowBorderW=1.0 rowBorderColor=#5AA9FF
  rowRadius=14.5,14.5,14.5,14.5 rowRect=149,267,342,29
```

- 输入框自己的 outline 宽度 0：主题的直角绿框已经关掉。
- 胶囊的 outline 宽 2.0、偏移 0、颜色 `#FF5AA9FF`：圈画在胶囊上并外贴。
- `rowRadius` 读 14.5 不是 16：AUI 按 CSS 规则等比收缩（上下两个 16px 垂直半径合计 32 大于
  胶囊高 29，缩放 29/32，16 × 0.90625 = 14.5），与浏览器口径一致，不是画歪了。

判据脚本 `ci/visual/scenario/yumoai/chat-panel-gate.sh` 的断言 7 六条全 PASS，`verdict=0`。
改前基线用的是 Item 186 的云端图（run `48382844164`，产物 `visual-yumoai-91`），
输入条上那圈直角绿框就是那条主题规则。

## 防回退

`src/test/java/com/yumo233/yumoai/ui/InputFocusStyleTest.java`（5 条）：输入框永久
`outline: none`、焦点圈挂在带 16px 圆角的胶囊上、颜色来自 `--ya-accent`、样式表里不再出现
`3c8527` / `var(--green)`、焦点态不改几何、输入框仍挂着 `form-input` 类。
