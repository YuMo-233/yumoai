# 脚手架合成输入直通 AUI 面板 交付报告（Item #57）

> 仓库：`D:/app/yumoai`（worktree `C:/Users/Administrator/orca/workspaces/yumoai/aui-inject`）
> 分支：`YuMo-233/aui-inject`　起点提交：`2e14336`
> 采样日期：2026-12-05
> 环境：Windows 11 / Java 21 / NeoForge 21.1.268 / Minecraft 1.21.1 / GUI 缩放 2（854×480 物理 = 427×240 GUI）
> 依赖方：ApricityUI 1.3.2（`com.sighs:ApricityUI-neoforge-1.21.1:1.3.2`）、脚手架 `aiscaffold` 1.0.0（`D:/app/mc-ai-scaffold/build/libs/aiscaffold-1.0.0.jar`）
> 提交：**`ab90632`**（`接上脚手架合成输入`）

## 1. 现象与根因

现象（修前，`docs/debug_md/yumoai_debug.md` §5-P7）：脚手架的 `POST /api/input/text` 打不进 AUI 面板的输入框，`POST /api/input/tap` 点「发送」按钮没反应；按键（<kbd>V</kbd> / <kbd>Esc</kbd> / <kbd>Enter</kbd>）却都能到。

根因是三条注入路径全都不在 AUI 的链路上：

1. **原版界面事件层**：`Screen#charTyped` / `Screen#mouseClicked`。`ApricityScreen` 没有重写这两个方法，页面元素也不在 `Screen` 的控件树里，走这条路等于什么都没发生。
2. **真人路径层**（`HumanPathInjector`，发 `ScreenEvent.*` / `InputEvent.*`）：AUI 的 `Operation.onMouseDown` 用 `getMousePositionDirectly()` 读**真实 OS 光标**，没有坐标入参；`Operation.onCharTyped` 只认 `Document` 里的焦点元素。合成的 GUI 坐标根本进不去这两个函数。
3. **`InjectionHooks.Handler` 层**：脚手架预留了这层（`InputInjector.textInternal` / `tapInternal` 第一句就问它），但 yumoai 从来没注册过 Handler，所以每次都返回默认 `false`，继续往下落到 1、2 两条死路。

另外两个必须小心的坑：

- **光标越界崩客户端**：AUI `AbstractText.insertText` 内部是 `String before = value.substring(0, cursor);`。1.3.2 里 `setValue("")` 不会把 `cursor` 归零，`sendFromInput()` 发完一条消息后 `cursor` 还停在旧长度上，下一轮 `insertText` 直接 `StringIndexOutOfBoundsException`。
- **接管胶囊**：`TakeoverOverlay` 画在 AI 截图之上、页面 DOM 之外，只接真实鼠标事件。合成点击如果落到它上面，`AiControl.tryTakeover()` 会把控制权交给人类，AI 直接失去面板。它不在页面 DOM 里，`hitTest` 永远命中不到，必须单独判矩形。

## 2. 实现路线

三层分工，全部在 yumoai 侧，**没有改 `D:/app/mc-ai-scaffold` 一行**。

### 2.1 `src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java`（新增，260 行）

软依赖桥。负责挂上脚手架的钩子、拦掉胶囊。

- `arm()`：`ModList.get().isLoaded("aiscaffold")` 为假就直接返回（连 `Class.forName` 都不执行）；为真则 `Class.forName("com.yumo233.aiscaffold.client.InjectionHooks")` + `Class.forName("...$Handler")`，用 `java.lang.reflect.Proxy` 现造一个 Handler 实例，`register` 进去。整段包在 `catch (Throwable)` 里。
- `HookHandler.invoke`：`text` → `YumoAiInjection.injectText`；`click` → 先 `isTakeoverCapsule(guiX, guiY)`，命中就 **`return Boolean.TRUE` 吞掉**（既不派发给页面，也不让脚手架回落到真人路径 —— 回落会触发 `tryTakeover`），否则 `YumoAiInjection.injectClick`。
- `resolveOverlayGeometry()`：反射读 `TakeoverOverlay.WIDTH / HEIGHT / TOP_MARGIN / isInside(double,double,int)` 和 `AiControl.overlayVisible()`，读不到就回落硬编码 180 / 20 / 6（与 1.0.0 的常量一致）。
- `disarm()` + JVM shutdown hook，卸载时 `unregister`。

### 2.2 `src/main/java/com/yumo233/yumoai/ui/YumoAiInjection.java`（新增，198 行）

真正干活的 AUI 侧实现，同包直接用 `YumoAiUi.currentChatDocument()`。

- `injectText(String)`：`mc.isSameThread()` 断言（不在客户端线程就 warn 并 `false`）→ `getElementById("ya-input")` → `AbstractText && canEditText()` → `focus()` → **`setSelectionRange(Integer.MAX_VALUE, Integer.MAX_VALUE, "none")` 先把光标顶到末尾**（AUI 内部 `clamp` 会把它收敛成 `value.length()`，这是防 `substring` 越界的唯一保险）→ `Event.runTrustedAction(() -> editable.insertText(text))` → 再顶一次光标。
- `injectClick(double guiX, double guiY, int button)`：button 限 0..2 → 线程断言 → `doc.hitTest(doc.guiToDocumentPosition(new Position(guiX, guiY)))` 自己命中 → `isInteractive(target)` 沿 `parentElement` 上溯 32 层判（标签 ∈ INPUT/TEXTAREA/BUTTON/SELECT/OPTION/A/LABEL/SUMMARY，或挂了非 internal 的 click/mousedown/mouseup/pointerdown/pointerup/touchstart 监听，或是可编辑的 `AbstractText`）→ **同步连续**派发 `mousedown` + `mouseup`（`new MouseEvent(type, guiPos, button, false)`，`readEnvironmentState=false` 避免读到玩家当前修饰键；中间不能插 tick，否则 `getPressedElement()` 被清掉，`click` 就发不出来）。
- 判不中任何可交互元素返回 `false`（工单 §3 要求）。

### 2.3 `src/main/java/com/yumo233/yumoai/client/YumoAiClientSetup.java`（改，+6 行）

在 shutdown hook 之后、`客户端初始化完成` 日志之前：

```java
try {
    ScaffoldInputBridge.arm();
} catch (Throwable t) {
    YumoAiMod.LOGGER.warn("[yumoai] 合成输入桥接挂接失败，忽略：{}", t.toString());
}
```

### 2.4 与工单的两处偏差（必须说明）

**偏差一：没用 `compileOnly`，改用纯反射 + 动态代理。**

工单 §1 写「用 `compileOnly` + 反射/懒加载桥接（照 `docs/adr/` 里软依赖的做法，本仓库已有先例）」。实测**本仓库没有这个先例**：

- `docs/adr/` 只有 `0001-distributed-inference.md`，没有软依赖 ADR；
- `build.gradle:253-258` 是 JEI `compileOnly` 的**纯注释示例**，全仓库零真实 `compileOnly` 用法；
- `grep -rn "Class.forName"` 在改动前零命中。

而且 `compileOnly` 在本例不可行：脚手架没有 maven 发布点（`build.gradle` 有 `maven-publish` 插件但没有任何 `publish {}` 发布目标），只能写 `D:/app/mc-ai-scaffold/build/libs/aiscaffold-1.0.0.jar` 这种仓库外绝对路径，`.github/workflows/build.yml` 在没这个文件的机器上会直接编不过；用 `if (file.exists()) compileOnly ...` 兜，则无 jar 时 typed 类编不过、等于没写。

选择代理方案的理由：零链接期依赖，比 `compileOnly` 更彻底地满足「脚手架不在场时彻底不生效」；同时 `build.gradle` 一字未动，CI 与别人的机器照常能编。

**偏差二：`#wb-send` 在 yumoai 里不存在。**

工单 §3 说「至少保证点 `#wb-send` 能发消息」。`#wb-*` 是小游戏 mod 的 id 契约（`#wb-panel / #wb-close / #wb-log / #wb-status / #wb-input / #wb-send`）；yumoai 面板是 `#ya-*`（`src/main/resources/yumoai-ai/pages/chat-screen.html`：`#ya-close / #ya-log / #ya-status / #ya-input / #ya-send`）。

所以实现按「命中最上层可交互元素 + 成对派发 mousedown/mouseup」通用处理，**不硬编码任何 id**（`injectText` 里 `ya-input` 是唯一硬编码，因为工单要求灌进「当前输入框」）。实测点击 GUI (294, 180) 命中的就是 `#ya-send`，消息正常发出。

## 3. 门禁结果（全部实测）

| 门禁 | 内容 | 结果 |
| --- | --- | --- |
| A1 | `./gradlew build --console=plain` | ✅ `BUILD SUCCESSFUL in 2s`，产物 `build/libs/yumoai-1.0.2.jar`，54706676 字节，sha256 `df137d29182e190656f56bd9325b10214e27327588caf9b26dbd053f9090db66` |
| A2 | `grep -rn "InjectionHooks\|aiscaffold" src/main/java/` | ✅ 9 处命中，**全部在 `ScaffoldInputBridge.java`**：5 处 javadoc（:14/:19/:28/:36/:187）、4 个字符串常量（:41/:42/:43/:44）。无任何链接期脚手架类型 |
| A3 | 不装脚手架 `./gradlew runClient` | ✅ `NoClassDefFoundError` 0 次；`aiscaffold` 全日志只出现 1 次（就是那句跳过日志）；无崩溃 |
| A4 | 装脚手架后 `/api/input/text` 打进面板 | ✅ `mode:"hook"`、`openedChat:false`，输入框出现文字且可顺序追加，客户端不崩 |
| A5 | 合成点击 `#ya-send` 发消息 | ✅ `mode:"hook"`，用户气泡出现、输入框清空、助手回复气泡出现 |
| A6 | 面板全屏扫点击后 `AiControl` 仍为 AI | ✅ 全屏 132 点 + 胶囊矩形 66 点 + 纵向边界 21 点，`state` 恒为 `ai`（无一次被接管） |
| A7 | `./gradlew test --rerun-tasks` | ✅ `BUILD SUCCESSFUL in 4s`，`HardwarePresetTest` 4 条全 PASSED；jarjar 计数 **26**（与基线一致） |

### A1

```
$ ./gradlew build --console=plain
BUILD SUCCESSFUL in 2s
8 actionable tasks: 2 executed, 6 up-to-date

$ ls -l build/libs/*.jar
-rw-r--r-- 1 Administrator 197108 54706676 Dec  5 03:08 build/libs/yumoai-1.0.2.jar

$ sha256sum build/libs/yumoai-1.0.2.jar
df137d29182e190656f56bd9325b10214e27327588caf9b26dbd053f9090db66 *build/libs/yumoai-1.0.2.jar
```

### A2

```
$ grep -rn "InjectionHooks\|aiscaffold" src/main/java/
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:14: * 和「脚手架」（{@code aiscaffold}）之间的<b>软依赖桥</b>。
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:19: * 唯一产物是它自己机器上的 {@code build/libs/aiscaffold-1.0.0.jar}；一旦把绝对路径写进
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:28: *   <li>{@code Handler} 用 {@link Proxy} 现造，不会触发 {@code InjectionHooks} 的静态初始化
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:36: * {@code InjectionHooks.handleText/handleClick}：返回 {@code true} 表示我们吃掉了这次注入，
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:41:    private static final String MOD_ID = "aiscaffold";
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:42:    private static final String HOOKS_CLASS = "com.yumo233.aiscaffold.client.InjectionHooks";
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:43:    private static final String CONTROL_CLASS = "com.yumo233.aiscaffold.client.AiControl";
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:44:    private static final String OVERLAY_CLASS = "com.yumo233.aiscaffold.client.TakeoverOverlay";
src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java:187:    /** 我们交给脚手架的 {@code InjectionHooks.Handler} 实现，全靠 {@link Proxy} 顶着。 */
```

全部命中都在同一个类的注释与字符串常量里，没有任何 `import com.yumo233.aiscaffold.*`、没有字段/参数/返回值用到脚手架类型 → 类加载期不会解析任何脚手架符号，命中处天然处在懒加载守卫（`Class.forName` 前有 `ModList.get().isLoaded` 早退）与 `try/catch(Throwable)` 之内。

### A3（不装脚手架）

`run/mods/` 清空后 `./gradlew runClient --console=plain`，日志归档 `docs/evidence-item57/a3-nofacade-runclient.log`（GBK 原文）+ `a3-nofacade-runclient.utf8.log`。

```
$ grep -c "NoClassDefFoundError" docs/evidence-item57/a3-nofacade-runclient.utf8.log
0
$ grep -c "InjectionHooks" docs/evidence-item57/a3-nofacade-runclient.utf8.log
0
$ grep -n "aiscaffold\|客户端初始化完成" docs/evidence-item57/a3-nofacade-runclient.utf8.log
[02:37:02] [modloading-worker-0/DEBUG] [co.yu.yu.YumoAiMod/]: [yumoai] 没装脚手架（aiscaffold），跳过合成输入桥接。
[02:37:02] [modloading-worker-0/INFO] [co.yu.yu.YumoAiMod/]: [yumoai] 客户端初始化完成。
```

日志里另有 6 条 `ClassNotFoundException`，全部是 mixin 可选目标探测（`ca/spottedleaf/starlight/...`、`me/jellysquid/mods/sodium/...`、`net/caffeinemc/sodium/...`、`net/vulkanmod/...`），与本单无关，属正常噪声。

### A4（装脚手架 · 文本注入 + 光标末尾）

脚手架装在 `run/mods/aiscaffold-1.0.0.jar`，端口配置 `run/config/aiscaffold-common.toml` 的 `[http] port = 25611`（**没有用 25602**）。

启动日志（`run/logs/latest.log`）：

```
[02:42:25] [modloading-worker-0/INFO] [com.yumo233.yumoai.YumoAiMod/]: [yumoai] 已接上脚手架的合成输入钩子，面板输入框与按钮走 AUI 直通。
[02:42:25] [modloading-worker-0/INFO] [com.yumo233.yumoai.YumoAiMod/]: [yumoai] 客户端初始化完成。
```

`GET /api/health` → `{"ok":true,"mod":"aiscaffold","version":"1.0.0","port":25611,"side":"client","world":true,"client":true,"instance":"Dev","functions":28}`

打字的请求/响应（**必须 UTF-8 请求体**，用 `-d` 内联中文会被 GBK 误差成乱码，实测过）：

```
POST /api/input/text
{"text":"你好，帮我算一下 1+1"}
→ {"ok":true,"text":"你好，帮我算一下 1+1","length":12,"openedChat":false,"mode":"hook","consumed":12,"dispatched":0}

POST /api/input/text
{"text":"，第二段追加"}
→ {"ok":true,"text":"，第二段追加","length":6,"openedChat":false,"mode":"hook","consumed":6,"dispatched":0}
```

`mode:"hook"` + `openedChat:false` 证明 `InjectionHooks.handleText` 返回了 `true` —— 既没有回落到「先按 T 开原版聊天栏」，也没有回落逐字符 `charTyped` / `HumanPathInjector`。原始 JSON 见 `docs/evidence-item57/a4_responses.json`。

截图 `docs/debug_shots/item57/a4-cursor-append.png` 里输入框内容为「你好，帮我算一下 1+1，第二段追加」：**两段顺序追加在末尾**，没有覆盖、没有插到中间、客户端未崩 → 光标末尾要求达成。同轮先发「第一段」再发「，第二段」也验过一次（截图 `docs/debug_shots/item57/a4-cursor-append.png` 历史消息里能看到那轮的助手回复）。

**面板关着时返回 false**（工单 §2 要求）：

```
POST /api/input/text  {"text":"面板关着的时候灌字"}
→ {"ok":true,"text":"面板关着的时候灌字","length":9,"openedChat":true,"mode":"screen","consumed":9,"dispatched":0}
```

`mode:"screen"` + `openedChat:true` = 我们的 Handler 返回 `false`，脚手架自己按 T 打开原版 `ChatScreen` 并逐字符灌进去。归档 `docs/evidence-item57/a4_panel_closed.json`。

### A5（合成点击发消息）

```
POST /api/input/tap  {"x":294,"y":180}
→ {"ok":true,"x":294,"y":180,"button":0,"mode":"hook"}
```

`mode:"hook"` = `InjectionHooks.handleClick` 返回 `true`，我们派发的 `mousedown`+`mouseup` 让 `#ya-send` 的 `click` 监听响了。

证据：

- `docs/debug_shots/item57/a4-text-injected.png` — 面板开着、输入框有字（点击前）
- `docs/debug_shots/item57/a5-after-send-tap.png` — 点完发送：用户气泡出现、输入框已清空
- `docs/debug_shots/item57/a5-reply.png` — **用户消息与助手回复同屏**：绿色用户气泡「你好，帮我算一下 1+1，第二段追加」+ 助手气泡「3」，另有一轮「Please reply with exactly OK」→「OK」、「第一段，第二段」→「两段内容未提供具体信息，无法计算。」

助手回复由 yumoai 自己的引擎产生（`run/yumoai-ai/logs/llama-server.log`，端口 11434，模型 `Qwen3.5-4B-Q4_K_M.gguf`）。首轮加载约 2 分半，面板先显示红框「本地模型启动超时（等了 180 秒）」，`/health` 转绿后回复正常 —— 这是引擎冷启动，不是注入链路问题。

### A6（全屏扫点击 · AiControl 保持 AI）

面板开着、`AiControl` 处于 `ai` 态，网格扫描（x 5..425 步长 40，y 4..240 步长 20）：

```
points: 132   states: {"ai": 132}   modes: {"screen-event": 122, "hook": 10}
screen after sweep: com.yumo233.yumoai.ui.YumoAiUi$ChatScreen
```

**132 次点击，132 次 `state` 都是 `ai`，一次都没被接管**；10 个 `hook` 点是面板内的输入框行与按钮行（我们吃掉），122 个 `screen-event` 是面板空白处（交给原版路径，AUI 里无元素 → 无副作用）。明细 `docs/evidence-item57/a6_sweep.json`。

胶囊矩形密集扫（x 123..303 步长 20，y 6..26 步长 4，外加四个界外点）：

```
points: 66   states: {"ai": 66}   modes: {"hook": 62, "screen-event": 4}
非 hook 点: (122,6) (304,6) (213,5) (213,27)
```

4 个非 hook 点正好落在矩形**外**一像素 —— 说明吞掉的区域精确等于 `x∈[123,303], y∈[6,26]`（427 宽时 `(427-180)/2 = 123`），没有多吞也没有少吞。明细 `docs/evidence-item57/a6_capsule.json`。

纵向边界扫（x=213，y 0..40 步长 2）：

```
y=0,2,4 → screen-event ； y=6..26 → hook ； y=28 起 → screen-event
```

与 `TakeoverOverlay.TOP_MARGIN=6`、`HEIGHT=20` 完全吻合。明细 `docs/evidence-item57/a6_boundary_v.json`。

**判别性实验（世界态，`screen == null`）**——证明我们只吞胶囊那一小块、不误伤世界点击：

```
ai 态 (213,16) 胶囊中心      → mode=hook    state=ai
ai 态 (213,60) 胶囊下方      → mode=world
ai 态 (120,16) 胶囊左界外    → mode=world
ai 态 (306,16) 胶囊右界外    → mode=world
idle 态 (213,16) 胶囊中心    → mode=hook    state=idle（非 AI 态不画胶囊，不吃也不接管）
```

明细 `docs/evidence-item57/a6_world_state.json`。idle 那条是刻意的：胶囊只在 `AiControl.overlayVisible()`（= AI 态）时存在，所以 idle 下点同一坐标**吞掉但不接管**，`state` 保持 `idle` 不被改成 `human`。

### A7

```
$ ./gradlew test --rerun-tasks --console=plain
HardwarePresetTest > ... 刚好够用档位就猜 ... PASSED
HardwarePresetTest > 内存 4096 MB ... PASSED
HardwarePresetTest > null 输入回落到最低档 PASSED
HardwarePresetTest > 内存 8192 MB ... PASSED
BUILD SUCCESSFUL in 4s

$ unzip -l build/libs/yumoai-1.0.2.jar | grep -c "META-INF/jarjar/"
26
```

jarjar 计数 26，与改动前基线一致。

## 4. 改动清单

| 文件 | 状态 | 作用 |
| --- | --- | --- |
| `src/main/java/com/yumo233/yumoai/client/ScaffoldInputBridge.java` | 新增 260 行 | 软依赖桥：反射 + `Proxy` 挂 `InjectionHooks.Handler`；接管胶囊矩形拦截（命中返回 `true` 吞掉）；`arm()` / `disarm()` |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiInjection.java` | 新增 198 行 | AUI 侧实现：`injectText`（先顶光标到末尾再 `insertText`）、`injectClick`（`hitTest` + 成对派发 mousedown/mouseup）、`isInteractive` 沿父链判可交互性 |
| `src/main/java/com/yumo233/yumoai/client/YumoAiClientSetup.java` | 改 +6 行 | 客户端初始化末尾 `try { ScaffoldInputBridge.arm(); } catch (Throwable)` |
| `docs/debug_md/yumoai_debug.md` | 改 | P7 改为「已修」并写清新根因/现做法/判定方法；§6 卡住判定两条改为先看 `mode`；§7 缺口「干净端口跑一整轮对话」打勾 |

## 5. 已知限制 / 没做的

- 只覆盖 `#ya-input` 这一个输入框。以后面板里出现第二个输入框（比如设置页的端口框），`injectText` 仍然只灌 `ya-input`；要通用化得改成「灌当前焦点元素，没焦点再回落 id」。
- `injectText` 受 AUI `AbstractText.maxLength`（默认 256，页面没写 `maxlength`）限制，超长会被静默截断（打 debug 日志）。实测 12 字与 6 字都没触顶。
- 没验脚手架 HTTP 带 `token` 鉴权的情形（本仓库一直是空 token）。
- 没验多显示器 / 非 GUI 缩放 2 的情况；胶囊判定用的是 `getGuiScaledWidth()`，理论上与缩放无关，但只在这一档实测过。

## 6. 原始证据索引

| 文件 | 说明 |
| --- | --- |
| `docs/evidence-item57/a3-nofacade-runclient.log` | A3 不装脚手架的完整 runClient 日志（GBK 原文，352213 B） |
| `docs/evidence-item57/a3-nofacade-runclient.utf8.log` | 同上转 UTF-8（354247 B） |
| `docs/evidence-item57/a4_responses.json` | A4 开面板 + 两段灌字的原始响应 |
| `docs/evidence-item57/a4_panel_closed.json` | A4 面板关闭时 `mode:"screen"` 的响应 |
| `docs/evidence-item57/a5_responses.json` | A5 点击响应与截图字节数 |
| `docs/evidence-item57/a6_sweep.json` | A6 全屏 132 点明细 + states/modes 计数 + final_control |
| `docs/evidence-item57/a6_capsule.json` | A6 胶囊矩形 66 点明细 |
| `docs/evidence-item57/a6_boundary_v.json` | A6 胶囊纵向边界 21 点明细 |
| `docs/evidence-item57/a6_world_state.json` | A6 世界态判别实验（钩住胶囊 / 不误伤世界） |
| `docs/debug_shots/item57/a4-panel-open.png` | 面板刚打开 |
| `docs/debug_shots/item57/a4-text-injected.png` | 输入框里有注入的文字 |
| `docs/debug_shots/item57/a4-cursor-append.png` | 两段文本顺序追加，光标在末尾 |
| `docs/debug_shots/item57/a5-after-send-tap.png` | 合成点击发送后：用户气泡出现、输入框清空 |
| `docs/debug_shots/item57/a5-reply.png` | 用户消息 + 助手回复同屏 |

（`docs/debug_shots/` 与 `run/` 都在 `.gitignore` 里，截图不入库，按上面路径在本机取。）
