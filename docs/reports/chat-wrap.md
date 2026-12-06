# Item 换行 / Item 70 交付报告

**提交**（已 rebase 到 `origin/main` = `c9c952c` 之上）：`d4c9d00`（换行 / Esc / 加粗的代码 + 证据）、`09b2325`（本报告初版）、`373f16d`（设置页按钮点击实测 + 端口行修复 + `YumoAiLayoutDump` + 本报告更新）、`19873ad`（补提交哈希）。分支 `YuMo-233/aui-inject`。

rebase 前的原始三笔是 `89b280b` / `a182529` / `b544ece` / `f644de7`；冲突与主干重叠的只有 `YumoAiUi.java`，按「主干的新实现（hudHint / 引擎状态 / 节点切换）全保留，只叠本人三处修复」解，最终差异就是上表那几行。
**分支**：`YuMo-233/aui-inject`（worktree `C:/Users/Administrator/orca/workspaces/yumoai/aui-inject`）。未 push、未开 PR。
**jar**：`build/libs/yumoai-1.0.2.jar`，54,708,100 字节；`META-INF/jarjar/` 26 个条目（基线未变）。

---

## 1. 四条要求的结果

| 要求 | 结果 | 证据 |
| --- | --- | --- |
| 长中文按气泡宽度换行，不冲出灰底 | 过 | `docs/evidence-chat-wrap/03-width-fix.png`、`07-final-reply.png` |
| 原文里的换行仍然分段 | 过 | `06-user-wrap.png` / `07-final-reply.png` 里两段话排成 3 行（第一段 2 行、第二段 1 行） |
| 用户气泡同样不溢出 | 过 | 同上两张，用户气泡文字墨迹零越出 |
| `**加粗**` 不原样露出 | 过 | 日志证据 + `InlineMarkupTest` 10 例；实机 `07-final-reply.png` 之前的一轮回复里模型真的吐了 `**加粗**`，日志记下的气泡 HTML 是 `<strong>加粗</strong>` |

像素检查（`07-final-reply.png`，854×480 物理像素）：

- 用户气泡底 `(324,136)-(614,182)`，文字墨迹 x 330–603 / y 141–174，**在气泡内**；近白墨迹在气泡外的计数 = 0。
- 该气泡三行墨迹宽度：行1 333–603、行2 330–602、行3 330–494 —— 前两行排满（第一段 44 字折成两行），第三行短（第二段 33 字），说明原文的换行被保留成新的一段。
- AI 气泡底 `(240,193)-(531,225)`，文字墨迹 x 246–520，同样全在内、外面 0。
- 长回复那张（`03-width-fix.png`）：AI 气泡 `(240,125)-(524,311)` 285×187，灰底随文字长到 187 px，墨迹 `(246,129)-(516,304)` 全在灰底内。

## 2. 根因（AUI 1.3.2）

折行宽度不是取自元素自己的盒子，而是取「最近一层祖先的已用内宽」：`style/Text.java:1021 resolveWrapWidth` 回落到 `layout/Size.java:640 getScaleWidth(element)`，后者从根沿父链往下（`for (index = route.length-1; index > 0; index--)`）逐层 `clampScaleWidth`（`Size.java:707` 应用 max-width/min-width），最后取到的是父节点的内宽。

所以原来写在 `.ya-msg` 上的 `max-width` 只把灰底盒子收窄，**折行仍然按父节点整行宽算**，背景窄、字宽，两边对不上 —— 视觉上就是文字冲出灰底再被 `#ya-log` 裁掉。

中途试过的错误修法（已回滚）：在 `.ya-msg` 里再套一层 `.ya-text`，让折行宽取到外层内宽、宽度写在内层。横向确实收进灰底，但内层文字高 395（doc 单位）、外层灰底只有 185，文字从灰底下方漏出去再被裁掉 —— AUI 里文字只有作为元素自身的直接文本节点时，元素高度才跟着折行行数长，套子元素就不同步。

## 3. 改动清单

| 文件 | 作用 |
| --- | --- |
| `src/main/resources/yumoai-ai/pages/chat.css` | `.ya-msg` 改 `width: 78%; max-width: 78%`（百分比宽度会参与折行计算）；`white-space: pre-wrap` / `word-break: break-all` / `overflow-wrap: break-word` 放回 `.ya-msg`；新增 `.ya-msg strong { font-weight: 700 }`；流式光标规则挂回 `.ya-msg.ya-live::after` |
| `src/main/java/com/yumo233/yumoai/core/YumoAiInlineHtml.java` | 新增。`toHtml(String)`：先整体转义 `& < > " '`，再把成对 `**…**` 还原成 `<strong>`；落单 `**`、`****` 原样保留。放在 `core` 且不 import 任何 Minecraft 类，单测才能直接跑 |
| `src/test/java/com/yumo233/yumoai/core/InlineMarkupTest.java` | 新增。10 个用例：成对 / 多处 / 加粗内含待转义字符 / 落单两种 / 空对 / 五字符转义 / 换行保留 / null 与空串 / 纯文本不变 / 加粗+换行 |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java` | 气泡统一走 `toHtml`（历史与流式都 `<div class="ya-msg …">` 直接装 HTML 文本）；`ChatScreen.keyPressed` 加 Esc 分支并 `return true` |
| `src/main/resources/yumoai-ai/pages/config.html` | 端口行加「重启引擎」按钮 `#ya-engine-restart`，原「立即启动」文案改「启动」 |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiConfigScreen.java` | `#ya-engine-start` 改走 `startEngineIfNeeded`（READY 只提示已在跑、STARTING 提示启动中、其余状态才拉起）；`#ya-engine-restart` 直接 `restartEngine` |
| `src/main/resources/yumoai-ai/pages/config.css` | 加 `#ya-port { width: 88px; flex: 0 0 88px; }`：主题的 `.form-input { width: 100% }` 把端口框撑满整行，同行的两个按钮被挤出可视区、点不到（详见 §4-B） |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiInjection.java` | 文字/点击注入改为 `activeDocument()`：先认当前 `ApricityScreen` 的文档（设置页也能用），退回聊天面板；`injectText` 取不到 `#ya-input` 时用 `doc.getFocusedElement()`；`injectClick` 加调试开关下的「点击探测」日志 |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiLayoutDump.java` | 新增。页面元素矩形 + GUI 坐标 dump（`YUMOAI_DEBUG_LAYOUT` / `-Dyumoai.debugLayout=true` / 游戏目录 `yumoai-debug-layout.on` 三选一开启，默认关），聊天页与设置页各自一份 id 清单 |
| `src/main/resources/yumoai-ai/pages/version.txt` | 5。页面资源变了必须升版本，否则 `core/YumoAiRuntime.java:536 extractPages()` 按版本号跳过重解压，客户端看到的还是旧 CSS |
| `docs/debug_md/yumoai_debug.md` | 新增 §5-P10（折行宽根因与正确写法、`<strong>` 无默认粗体）、§5-P11（busy 残留导致「点发送没反应」）；§6 加一条判定；§7 缺口清单更新 |
| `docs/evidence-chat-wrap/` | 实机证据（见下） |

## 4. Item 70

**A. Esc 只关面板，不弹原版暂停菜单** —— 已修、已实测。

`ChatScreen.keyPressed` 里 `if (keyCode == GLFW.GLFW_KEY_ESCAPE) { YumoAiUi.closeChat(); return true; }`。必须 `return true` 吃掉这次按键：否则 `KeyboardHandler` 继续走到 `this.minecraft.pauseGame(flag)`（`.tmp-wrap/mcsrc/net/minecraft/client/KeyboardHandler.java:409-462`，其中 `if (aboolean[0]) return;` 在 `pauseGame` 之前），这时面板已经关掉、`mc.screen == null`，`Minecraft.pauseGame` 第一行就顺手弹暂停菜单。

实测（最终 jar）：面板开着时 `GET /api/screen/state` 的 `screen.name` = `com.yumo233.yumoai.ui.YumoAiUi$ChatScreen`，`POST /api/input/key {"key":"ESCAPE"}` 之后变成 `null` —— 没有出现 `PauseScreen`。截图 `04-esc-after.png`、`08-esc-nopausescreen.png`；修之前的对照 `before-fix-pausescreen.png` + `before-fix-pausescreen-state.json`。

**B. 设置页加「重启引擎」按钮 + 状态显示** —— 已修、已点通、已实测。

- 状态行 `#ya-engine-status` 本来就会显示 `YumoAiRuntime.stateText()` 的结果（未启动 / 启动中 / 就绪 / 启动失败 / 已停止）并带端口与运行秒数，失败时附 `lastError()`。这部分没改，本轮确认可显示。
- 新增按钮 `#ya-engine-restart`（直接 `restartEngine`），并把原「立即启动」拆成「启动」（`startEngineIfNeeded`：就绪时不再重复起引擎，只提示）。
- **点不通的真因不是按钮，是同一行被撑爆**：ore 主题里 `.form-input` 是 `width: 100%`，页面 `.ya-number { width: 88px }` 只是同权重类选择器、被主题盖掉，于是 `#ya-port` 实际宽 582 文档像素（应为 88），把「启动 / 重启引擎」两个按钮挤到行外；行有裁剪，按钮的布局矩形还在（`(1085,278)-(1111,311)`），但既不绘制也命中不到 —— 像素扫描确认那片只有面板底色 `05050b`，`doc.hitTest` 在该点恒返回 `BODY`。
- 修法：`config.css` 加 id 选择器 `#ya-port { width: 88px; flex: 0 0 88px; }`。修后布局 `ya-port=(457,273)-(545,316) gui=(167,98)`、`ya-engine-start=(555,278)-(607,311) gui=(194,98)`、`ya-engine-restart=(617,278)-(695,311) gui=(219,98)`，两个按钮都回到行内并可见（`70b-config.png`：gui 98 那一行扫到绿色按钮块 `3c8527` 与灰底按钮块 `d0d1d4`）。
- 实测：`POST /api/input/tap {"x":219,"y":98}` → `mode:"hook"`，探测日志 `命中=BUTTON#ya-engine-restart (617,278)-(695,311) 可交互=true`，紧接着日志出现 `引擎已关闭` 与新的 `启动引擎：…--port 11435…` / `监听端口 11435` —— 引擎确实被重启（换端口是因为旧进程还没完全放开 11434）。
- 顺带改进：`YumoAiInjection` 的文字/点击注入从「只认聊天面板」改为「先认当前 `ApricityScreen` 的文档、退回聊天面板」（`activeDocument()`），设置页的输入框也能用注入填字（实测 `tap {"x":250,"y":98}` + `text {"text":"9"}` 都 `mode:"hook"`、`consumed:1`）；`injectText` 取不到 `#ya-input` 时退 `doc.getFocusedElement()`。
- 排查工具：新增 `YumoAiLayoutDump`（页面元素矩形 + GUI 坐标 dump，开关是环境变量 `YUMOAI_DEBUG_LAYOUT`、`-Dyumoai.debugLayout=true` 或游戏目录放 `yumoai-debug-layout.on` 文件），以及 `injectClick` 里同开关的「点击探测」日志（打印换算后的文档坐标、命中的元素、是否可交互）。两者默认关闭，交出前已删掉 `run/yumoai-debug-layout.on`。


## 5. 门禁

```
$ ./gradlew build --console=plain
BUILD SUCCESSFUL
build/libs/yumoai-1.0.2.jar  54,782,542 字节
$ unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/"
26
$ ./gradlew test --rerun-tasks --console=plain
BUILD SUCCESSFUL  (8 actionable tasks: 8 executed)
共 101 个用例、0 失败、0 错误、4 跳过（其中 InlineMarkupTest 10 例全 PASSED）
```

实机链路（脚手架端口 25612，`POST /api/game/enter {"world":"Item57Gate"}` → `POST /api/input/key {"key":"V"}` 开面板）：

```
POST /api/input/text  {"text":"第一段：…\n第二段：…"}
→ {"ok":true,"length":90,"openedChat":false,"mode":"hook","consumed":90,"dispatched":0}
POST /api/input/tap   {"x":295,"y":180}
→ {"ok":true,"x":295,"y":180,"button":0,"mode":"hook"}

# 设置页（/yumoai config，走原版聊天栏敲命令进去）
GET  /api/screen/state → screen.name = com.yumo233.yumoai.ui.YumoAiConfigScreen
POST /api/input/tap  {"x":250,"y":98} → {"ok":true,…,"mode":"hook"}          # 端口输入框
POST /api/input/text {"text":"9"}     → {"ok":true,"length":1,"mode":"hook","consumed":1}
POST /api/input/tap  {"x":219,"y":98} → {"ok":true,…,"mode":"hook"}          # 重启引擎
日志：引擎已关闭 → 启动引擎：…--port 11435… → 监听端口 11435
```

客户端已退出（MC 进程与 `llama-server` 全部结束，25612 端口不再响应）。

## 6. 没做完 / 需要知道

1. 调试期间加的临时日志（发送入口、气泡 HTML、最后一轮文本）已删除；**留下来的只有开关控制的 `YumoAiLayoutDump` 与 `injectClick` 的点击探测**，默认不开，不开时零输出（这是排查 AUI 页面控件坐标唯一可行的手段，`GET /api/screen/ui` 的 `widgets` 恒为空）。
2. 设置页「端口行被 `.form-input { width: 100% }` 撑爆」这个坑是 AUI 主题 + 页面样式优先级共同造成的，别的行如果再加控件也会踩，已记进调试地图。
3. 客户端上一轮失败后会残留 `YumoAiUi.busy`，表现为「点发送没反应」，要重启客户端 —— 已记进调试地图 §5-P11，本轮没改这个逻辑（不在工单范围）。
4. `docs/evidence-chat-wrap/` 里的 `01-long-reply.png`、`02-long-reply-final.png` 是修之前/中间方案拍的，留作对照；最终结论看 `03`、`06`、`07`。
