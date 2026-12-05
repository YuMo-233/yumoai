# Item 换行 / Item 70 交付报告

**提交**：`89b280b`（代码 + 证据），本报告单独一个提交。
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
| `src/main/resources/yumoai-ai/pages/version.txt` | 4。页面资源变了必须升版本，否则 `core/YumoAiRuntime.java:536 extractPages()` 按版本号跳过重解压，客户端看到的还是旧 CSS |
| `docs/debug_md/yumoai_debug.md` | 新增 §5-P10（折行宽根因与正确写法、`<strong>` 无默认粗体）、§5-P11（busy 残留导致「点发送没反应」）；§6 加一条判定；§7 缺口清单更新 |
| `docs/evidence-chat-wrap/` | 实机证据（见下） |

## 4. Item 70

**A. Esc 只关面板，不弹原版暂停菜单** —— 已修、已实测。

`ChatScreen.keyPressed` 里 `if (keyCode == GLFW.GLFW_KEY_ESCAPE) { YumoAiUi.closeChat(); return true; }`。必须 `return true` 吃掉这次按键：否则 `KeyboardHandler` 继续走到 `this.minecraft.pauseGame(flag)`（`.tmp-wrap/mcsrc/net/minecraft/client/KeyboardHandler.java:409-462`，其中 `if (aboolean[0]) return;` 在 `pauseGame` 之前），这时面板已经关掉、`mc.screen == null`，`Minecraft.pauseGame` 第一行就顺手弹暂停菜单。

实测（最终 jar）：面板开着时 `GET /api/screen/state` 的 `screen.name` = `com.yumo233.yumoai.ui.YumoAiUi$ChatScreen`，`POST /api/input/key {"key":"ESCAPE"}` 之后变成 `null` —— 没有出现 `PauseScreen`。截图 `04-esc-after.png`、`08-esc-nopausescreen.png`；修之前的对照 `before-fix-pausescreen.png` + `before-fix-pausescreen-state.json`。

**B. 设置页加「重启引擎」按钮 + 状态显示** —— 按钮和绑定已有、截图已有，**点击没做实测**。

- 状态行 `#ya-engine-status` 本来就会显示 `YumoAiRuntime.stateText()` 的结果（未启动 / 启动中 / 就绪 / 启动失败 / 已停止）并带端口与运行秒数，失败时附 `lastError()`。这部分没改，本轮确认可显示。
- 新增按钮 `#ya-engine-restart`（直接 `restartEngine`），并把原「立即启动」拆成「启动」（`startEngineIfNeeded`：就绪时不再重复起引擎，只提示）。
- 没做点击实测的原因：AUI 页面没有 DOM dump 接口（`GET /api/screen/ui` 只回 `{"screen":…,"width":427,"height":240,"widgets":[]}`，控件树是空的），按钮是页面自绘元素，取不到坐标；用像素找按钮在这种深色小按钮上不可靠，连续点可能误触相邻的保存。这一项留给人工点一下确认，截图 `05-config.png`。

## 5. 门禁

```
$ ./gradlew build --console=plain
BUILD SUCCESSFUL
build/libs/yumoai-1.0.2.jar  54,708,100 字节
$ unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/"
26
$ ./gradlew test --rerun-tasks --console=plain
BUILD SUCCESSFUL in 4s  (6 actionable tasks: 6 executed；InlineMarkupTest 10 例全 PASSED)
```

实机链路（脚手架端口 25612，`POST /api/game/enter {"world":"Item57Gate"}` → `POST /api/input/key {"key":"V"}` 开面板）：

```
POST /api/input/text  {"text":"第一段：…\n第二段：…"}
→ {"ok":true,"length":90,"openedChat":false,"mode":"hook","consumed":90,"dispatched":0}
POST /api/input/tap   {"x":295,"y":180}
→ {"ok":true,"x":295,"y":180,"button":0,"mode":"hook"}
```

客户端已退出（MC 进程与 `llama-server` 全部结束，25612 端口不再响应）。

## 6. 没做完 / 需要知道

1. **Item 70-B 的点击没实测**（见 §4-B），按钮与绑定在代码里，截图有，实际点一下要人工确认。
2. 调试期间加的临时日志（发送入口、气泡 HTML、最后一轮文本、布局矩形 dump）已全部删除，最终 jar 与拍图那版只差这些日志。
3. 客户端上一轮失败后会残留 `YumoAiUi.busy`，表现为「点发送没反应」，要重启客户端 —— 已记进调试地图 §5-P11，本轮没改这个逻辑（不在工单范围）。
4. `docs/evidence-chat-wrap/` 里的 `01-long-reply.png`、`02-long-reply-final.png` 是修之前/中间方案拍的，留作对照；最终结论看 `03`、`06`、`07`。
