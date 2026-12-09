# Item 187 · 输入栏那个绿框框是哪来的

## 结论

**是遗留样式，不是这次加的。** 绿框是 Ore 主题给「表单类控件拿到焦点」时画的焦点环，
挂在输入框 `<input id="ya-input" class="form-input">` 上；面板一打开 Java 就把焦点塞进输入框，
所以框一直亮着。本仓库的样式从来没写过 `outline`，只是过去暗色改造前后的观感把它盖住了，
Item 186 把输入行改成暗底胶囊 + 蓝色发送键之后，这个绿环反而更扎眼。

按工单要求**没有动它**，等主人点头再改。改法见最后一节。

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

## 要不要改，怎么改（等授权）

改成「不显示这个焦点环」，一行：

```css
#ya-input {
    …
    outline: none;
}
```

也可以只在拿到焦点的样式里去掉，写成 `#ya-input:focus { outline: none; }`（不依赖 AUI 的伪类支持，
前一种更稳）。两点提醒：

- 去掉之后键盘焦点就没有任何视觉提示了。可接受的理由是：这个面板里**只有一个能打字的控件**，
  不需要靠焦点环区分「现在在哪」。如果希望留一点提示，可以改成和胶囊同色的
  `outline: 2px solid var(--ya-accent)`，跟发送键同色。
- 改这条会动 `src/main/resources/yumoai-ai/pages/chat.css`，按 `AuiPageCssTest.pageVersionFilesAgree`
  的要求，`src/main/resources/yumoai-ai/version.txt` 与 `.../pages/version.txt` 要一起加一，
  并且要补一条单测断言（`#ya-input` 块含 `outline`），否则下次改回去没人拦得住。
