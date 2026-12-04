# 设置页崩溃修复交付报告（Item #58）

> 仓库：`D:\app\yumoai`（worktree：`C:\Users\Administrator\orca\workspaces\yumoai\YumoAI-HUD-修复`）
> 分支：`YuMo-233/YumoAI-HUD-修复`（不合并 main、不 push）
> 采样日期：2026-12-04　环境：Minecraft 1.21.1 / NeoForge 21.1.268 / ApricityUI 1.3.2 / yumoai 1.0.2 / aiscaffold 1.0.0

## 1. 现象与根因

现象（就是 HUD 报告里如实登记的 G12）：通过脚手架的命令通道执行 `/yumoai config`，客户端直接崩；人手在游戏里敲同一条指令没事。

崩溃栈原文（`run/logs/latest.log`，15:35:15 段，GBK 读出后转 UTF-8）：

```
[aiscaffold-client-flow-1/ERROR] [net.neoforged.neoforge.client.ClientCommandHandler/]: Error executing client command "yumoai config"
java.lang.IllegalStateException: Rendersystem called from wrong thread
    at com.mojang.blaze3d.systems.RenderSystem.constructThreadException(RenderSystem.java:124)
    at com.mojang.blaze3d.systems.RenderSystem.assertOnRenderThreadOrInit(RenderSystem.java:113)
    at com.mojang.blaze3d.platform.GlStateManager._glBindVertexArray(GlStateManager.java:291)
    at com.mojang.blaze3d.vertex.VertexBuffer.unbind(VertexBuffer.java:158)
    at com.mojang.blaze3d.vertex.BufferUploader.reset(BufferUploader.java:16)
    at net.minecraft.client.Minecraft.setScreen(Minecraft.java:1059)
    at com.yumo233.yumoai.ui.YumoAiUi.openConfigScreen(YumoAiUi.java:320)
    at com.yumo233.yumoai.ui.YumoAiUi.openConfig(YumoAiUi.java:325)
    at com.yumo233.yumoai.command.YumoAiCommands.config(YumoAiCommands.java:180)
    ... brigadier ContextChain / CommandDispatcher ...
    at net.neoforged.neoforge.client.ClientCommandHandler.runCommand(ClientCommandHandler.java:150)
    at com.yumo233.aiscaffold.client.ClientCommands.run(ClientCommands.java:78)
    ... FunctionRegistry.invoke / ScaffoldApi.invoke / ScaffoldServer ...
    at com.yumo233.aiscaffold.client.ClientThread.lambda$callLong$3(ClientThread.java:139)
```

紧接着的致命一击（同一份日志）：

```
java.lang.NullPointerException: Cannot invoke "net.minecraft.client.Minecraft.getNarrator()" because "this.minecraft" is null
    at net.minecraft.client.gui.screens.Screen.shouldRunNarration(Screen.java:536)
    at net.minecraft.client.gui.screens.Screen.handleDelayedNarration(Screen.java:540)
    at net.minecraft.client.renderer.GameRenderer.render(GameRenderer.java:1131)
```

两条连起来看就清楚了：

1. `/api/clientcommand` 在 aiscaffold 的线程池线程（`aiscaffold-client-flow-N`）里执行客户端指令，`YumoAiCommands.config` 的回调里直接 `mc.setScreen(...)`，`setScreen` 内部要动 GL 状态（`BufferUploader.reset`），不在渲染线程 → `IllegalStateException: Rendersystem called from wrong thread`。
2. 这次异常发生在 `setScreen` 中途，`mc.screen` 上已经挂了一个构造没跑完的 `YumoAiConfigScreen`，它的 `minecraft` 字段还是 null；下一帧 `GameRenderer.render` 的叙述回调 `Screen.shouldRunNarration` 读 `this.minecraft.getNarrator()` → NPE → FATAL。

人手敲指令不崩，是因为聊天栏那条路本来就在渲染线程上。所以这不是设置页自己的问题，是**「任何界面入口都必须回渲染线程开」**这条规矩被命令通道打破了。

## 2. 实现路线

改动只在一处：`src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java`。

1. 新增一个调度小工具：

   ```java
   private static void runOnClientThread(Minecraft mc, Runnable action) {
       if (mc.isSameThread()) {
           action.run();
       } else {
           mc.execute(action);
       }
   }
   ```

   `mc.isSameThread()` 为真就地跑（V 键 / 聊天栏 / 模组列表这些渲染线程入口行为完全不变，不多一帧延迟）；否则 `mc.execute` 丢回客户端主线程队列，下一帧在主线程执行。

2. 把三个界面入口全部经它调度：`openChat()`、`closeChat()`、`openConfigScreen(Screen parent)`。回调里重新取一次 `Minecraft.getInstance()` 再判空，避免延迟执行期间客户端状态变了。

3. `openConfigScreen` 里再加一层兜底：

   ```java
   try {
       YumoAiConfigScreen screen = new YumoAiConfigScreen(parent);
       client.setScreen(screen);
   } catch (Throwable t) {
       YumoAiMod.LOGGER.error("[yumoai-ai] 打开设置页失败", t);
       if (client.screen instanceof YumoAiConfigScreen) {
           client.setScreen(parent);
       }
   }
   ```

   万一 AUI 建页面还是失败，也要把 `mc.screen` 清回 parent —— 那种半初始化界面是本崩溃真正的致命点（下一帧叙述回调 NPE），不能用「界面都坏了」来搪塞。

4. `openConfig()` 仍转调 `openConfigScreen(null)`，指令树、文案、页面 HTML/CSS、元素 id 全部没动。

`onClose()` 里的 `setScreen(parent)` 在 `YumoAiClientSetup.java:51` 的模组列表入口也在渲染线程上，无需改动。

## 3. 门禁结果（C1–C5）

逐条原文在 [`GATES.md`](GATES.md) 的「设置页门禁（Item #58）」，这里只列关键数：

- 改动前 jar（HUD 那轮定稿）：**54,683,339 B**，`META-INF/jarjar/` **26** 条
- 本次改动后 jar：**54,683,818 B**，sha256 `db9651be129efb5680feac64bbd771c6e70a1860ced99b8d9443a2fb27eeb123`，zip 条目 78，`META-INF/jarjar/` **26** 条（与改动前一致）
- `mods.toml`：`modId="yumoai"`、`version="1.0.2"`、`authors="郁子酱社区 (YuMo233)"`
- `runData`：退出码 **0**，末行 `[minecraft/DataGenerator]: All providers took: 0 ms`
- 崩溃复现路径（`/api/clientcommand` 打 `/yumoai config`）：`{"ok":true,"executed":"client","command":"yumoai config"}`，`screen.name` = `com.yumo233.yumoai.ui.YumoAiConfigScreen`，`grep -ac "wrong thread" run/logs/latest.log` = **0**，`run/crash-reports/` 无新增（仍是 14:38、15:35 两个老文件）

## 4. 实测

### 4.1 原来必崩的那条路，现在开得出来（C3）

- `POST /api/clientcommand {"command":"/yumoai config"}` → `{"ok":true,"executed":"client","command":"yumoai config"}`
- 2 秒后 `GET /api/screen/state` → `"name":"com.yumo233.yumoai.ui.YumoAiConfigScreen"`
- 截图 `docs/debug_shots/c-ready.png`（210,871 B）：面板完整 —— 标题 `YUMO AI 设置`、「关闭」按钮、引擎组（状态「未启动」/自动启动「开」/端口 11439/模型文件 + `QWEN3.5-4B-Q4_K_M.GGUF`）、HUD 组（显示 HUD「开」/四个贴角按钮）、「保存」按钮。
- AUI 侧日志：`[AUI Open] id=16 path=yumoai/ai/config.html source=screen … stage=SUMMARY status=ready totalMs=230.959 createdMs=19.491 paints=25 skippedPaints=0 layoutCommits=2 maxRenderMs=5.929`，全部在 `Render thread` 上执行。
- 先做的是**先复现再修**：把探针挂在 `YumoAiConfigScreen.mouseClicked` 与 `InputEvent.MouseButton.Pre` 上时，未修版本的崩溃可稳定复现（`crash-2026-12-04_15.35.16-client.txt` 是历史文件，本轮没再加）；修完后同样的调用不再崩。

### 4.2 页内能改能保存（C4）

输入通道说明：脚手架 jar 用 11:58 构建的 `run/mods/aiscaffold-1.0.0.jar`（197,136 B，含 `HumanPathInjector`），点 AUI 元素走 `run/hudtest/atap.sh <guiX> <guiY>`（先把真光标挪到位再 `POST /api/input/tap`，AUI 靠 `GLFW.glfwGetCursorPos` 读真光标位置派发事件）。物理客户区 854×480，GUI 427×240（scale 2）。

| 改什么 | 操作 | `run/config/yumoai-client.toml` 变化 |
|---|---|---|
| HUD 开关 | `atap.sh 159 175`（`#ya-hud-enabled`）+ `atap.sh 298 198`（`#ya-save`） | `enabled = true` → **`enabled = false`**（mtime 15:34:48 → 17:19:00） |
| 贴角 | 滚轮把 HUD 组滚进可视区 → `atap.sh 157 156`（「左下」）+ 保存 | `anchor = "TOP_LEFT"` → **`"BOTTOM_LEFT"`**；再点「左上」保存复原 |
| 偏移 | `atap.sh 172 172` 聚焦 `#ya-offset-x` → 真键盘清空 → 打字 `60` + 保存 | `offsetX = 10` → **`60`**（mtime 17:57:00）；ESC 回世界截图 `c-hud-offset60.png`(232,947 B) 里面板明显左移；同套路改回 10 |
| 端口 | `atap.sh 240 100` 聚焦 `#ya-port` → 真键盘清空 → 打字 `11439` + 保存 | `port` 恢复基线 **11439** |

保存后页面状态栏显示「已保存，立刻生效。」（端口/模型改动时显示「已保存。端口或模型变了，点『立即启动』重启引擎后生效。」），HUD 位置当场跟着变。收工时配置与开工前一致：`enabled = true` / `anchor = "TOP_LEFT"` / `offsetX = 10` / `offsetY = 10` / `port = 11439` / `autoStart = false` / `modelFile = ""`。

### 4.3 关掉回游戏不崩（C5）

客户端 java pid 29100，同一会话内：

- **ESC 路**：开页 → `POST /api/input/key {"key":"ESC"}`（`{"ok":true,"key":"ESC","code":256,"mode":"screen"}`）→ `screen.name` 变 `null`。连做 5 轮全正常。
- **「关闭」按钮路**：开页 → `atap.sh 310 40`（`#ya-config-close`，返回 `"mode":"screen-event","eventPress":true`）→ `screen.name` 变 `null`。连做 3 轮，逐轮回显 `open -> YumoAiConfigScreen` / `close-btn -> null`。
- 全程进程存活；`run/crash-reports/*.txt` 计数仍为 **2**（无新增）；`grep -ac "wrong thread" run/logs/latest.log` = **0**。
- 截图：关页回世界 `c-closed-world.png`(194,189 B)，HUD 面板照常出现在左上，显示「引擎：未启动」。

### 4.4 HUD 那次的平面文档改动有没有加重它（本单附带确认）

**没有加重，两者互不相干。** 理由分三层：

1. **代码层面**：HUD 那轮只把 `ApricityUI.createInWorldDocument` 换成 `Document.create`（平面文档），不碰任何 `setScreen`、不碰线程；本崩溃 100% 由「命令通道非渲染线程调 `setScreen`」引起。
2. **运行时层面**：`enabled = true`（HUD 开着）的情况下开设置页，截图 `c-cfg-with-hud.png`(208,966 B) 里设置页完整显示，**HUD 面板不叠在页面上** —— 平面文档只在 `mc.screen == null` 时由 `Client.drawOverlay` 画（`apricityui/client/Client.java:222-249` 的 `if (screen == null)` 分支），界面一开就自动让位。所以设置页里的点击不会被 HUD 截走，HUD 也不会盖住页面控件。
3. **退出层面**：ESC 回世界的 `c-closed-world.png` 里 HUD 正常回到画面，锚点/偏移与关页前一致（贴左下角验证图 `c-hud-bottom-left.png`（179,693 B））。

## 5. 已知还没修的

- **AUI 文本框只能「追加」不能方便地「替换」**：`/api/input/text` 往 AUI 输入框塞字符是追加；清空得靠真键盘 Backspace（且必须先 `/api/control {"state":"human"}`，因为 AI 接管状态下 `AiControl` 会把 ScreenEvent 全掐掉）。这是脚手架侧的输入通道限制，不是本模组的缺陷，本单没绕（工单也说了通道缺陷归 mc-ai-scaffold）。
- **设置页在小窗口下横向溢出**（`yumoai_debug.md` §5-P6，老问题未动）：整页按 660×540 设计，窗口 854×480 + GUI 缩放 2 时「端口」行右侧的「立即启动」会被挤出可视区，需要滚轮或放大窗口。本单只保证「能开、能改、能存、能关」，没做响应式改版。
- **AUI 页面的滚动只能靠真滚轮**：脚手架没有滚动注入接口，`/api/input/tap` 也点不到被 `.ya-config-scroll` 滚出可视区的控件（四个贴角按钮、`#ya-offset-y`）。本单用 `run/hudtest/wheel.ps1`（SendInput 滚轮）解决，属自动化工具侧的事。
- **`/yumoai config` 之外的界面入口没有逐个跑一遍自动化**：`openChat` / `closeChat` 也一并加了 `runOnClientThread`，但本轮只实测了设置页这条路（V 键开面板在 HUD 那轮验过，走的是渲染线程原路径，行为不变）。
- **框贴角的四个按钮在默认滚动位不可见**，要滚下去才能点；这是 §5-P6 的同源问题，没修。
