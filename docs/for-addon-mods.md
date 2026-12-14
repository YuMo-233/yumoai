# 给玩法模组：怎么用 yumoai

yumoai 是「AI 能力核心」：别的模组只要加一行依赖，就能拿到一个本地大模型对话能力，
不用自己碰界面库、协议客户端、引擎进程这些麻烦事。

面向调用方只暴露 `String` 和本模组自己的接口 —— AUI、anthropic-java 的类型一个都不外泄，
以后换界面库、换协议，你的代码不用改。

## 1. 加依赖

yumoai 的**对话能力**是纯客户端模组（`Dist.CLIENT`）。专用服务器上也会加载它，但只加载
一个不启动引擎、没有界面的「节点表协调器」（多人共享推理用），不注册任何对话入口。
所以你的代码里凡是调用 `YumoAi.*` 的地方，都要用 `FMLEnvironment.dist.isClient()` 守一道。

```groovy
repositories {
    mavenLocal()   // 先 publishToMavenLocal 过
    // 或者用 yumoai 仓库里 publishing.repositories 配的那个本地 repo 目录
}

dependencies {
    implementation "com.yumo233:yumoai:1.1.1"
}
```

发布坐标（`build.gradle` 的 `publishing` 块）：

| 项 | 值 |
|---|---|
| groupId | `com.yumo233` |
| artifactId | `yumoai` |
| version | `1.1.1`（跟 `gradle.properties` 的 `mod_version` 走） |

`mods.toml` 里不需要声明对 yumoai 的依赖（它不是运行期硬依赖，缺了也不炸）：
你的模组在客户端没装 yumoai 时，`YumoAi.chat(...)` 之类的调用会走不到 —— 所以
**你的 mods.toml 里应该把 yumoai 标成 optional/required 由你自己定**，
建议客户端模组标 `type="optional"`。服务端模组别标：yumoai 在服务端只是个节点表协调器，
不提供你要的对话 API，标了等于逼服务器管理员多装一个没用的模组。

## 2. 最简用法

```java
import com.yumo233.yumoai.YumoAi;
import com.yumo233.yumoai.ChatCallbacks;

// 客户端线程上随便哪个地方（按键、tick、GUI 按钮）都能调
YumoAi.chat("帮我规划这一关怎么过", new ChatCallbacks() {
    @Override public void onDelta(String chunk) { /* 增量，直接往显示里追加 */ }
    @Override public void onDone(String full) { /* 完整回复 */ }
    @Override public void onError(String humanMessage) { /* 中文人话，不是异常栈 */ }
});
```

`onDelta` 给的是**增量**（每次只有新到的那几个字，不重叠），所以你 `text += chunk` 就行。
`onDone` 里的 `full` 是整段完整文本，和逐个 `onDelta` 拼出来的完全一样 —— 想省事就直接用 `full` 覆盖显示。

三个回调**都在客户端线程上被调用**，可以直接碰 GUI / 世界状态。

还有第四个可选回调 `onTruncated(String partial)`：回复被 `max_tokens` 截断时，会在 `onDone`
**之前**额外触发一次。不覆写就什么都不做。

一次请求保证只以 `onDone` 或 `onError` 之一收尾，不会两个都来；`cancel()` 之后两个都不会再来。

## 3. 回调句柄

`chat()` 返回一个 `ChatHandle`，可以取消：

```java
ChatHandle h = YumoAi.chat(...);
if (wantToStop) {
    h.cancel();          // 客户端线程上调，立刻停
    h.isCancelled();     // true 表示已经取消或已经结束
}
```

## 4. 会话 / 人设 / 上下文

```java
// 人设。后设覆盖先设；传 null/空白 = 恢复默认（"你是游戏内的聊天助手，用简体中文简短回答"）
YumoAi.setSystemPrompt("你是《我的世界》里的铁匠，说话带点江湖气。");

// 上下文注入钩子。每轮请求前调用一次，返回值拼到系统提示词末尾；返回 null/空白 = 不注入。
// 全局只有一个，后设覆盖先设。别在这里做重活（同步 HTTP、读大文件），会拖慢那一轮请求。
YumoAi.setContextProvider(userMessage -> {
    if (world == null) return null;
    return "玩家当前在第 " + world.getLevel().getHeight() + " 个区块。";
});

// 清空历史（默认面板也会跟着清干净）
YumoAi.clearHistory();
YumoAi.historyTurns();   // 历史里有几轮
YumoAi.isBusy();         // 有没有一轮正在跑
```

**每轮刷新世界状态**（1.1.2 起）：如果想让模型每轮都看到当前局势，用无参的
`Supplier<String>` 版本，它会作为独立段落拼在系统提示词后面：

```java
import java.util.function.Supplier;

YumoAi.setContextProvider((Supplier<String>) () -> {
    if (world == null) return "";
    return "第 " + turns + " 回合；玩家金币 " + gold + "；和木国关系紧张。";
});
```

和上一节那个老钩子的区别：

- 老钩子（`userMessage -> ...`）的文本直接拼在系统提示词末尾，没有标题，**行为与旧版一致**；
- 新钩子（`Supplier<String>`）会多一行标题「## 当前世界状态（每轮刷新，不是历史）」，
  适合让模型分清「这是现在的状态」和「这是聊天历史」；
- 两者都**不进对话历史**：`historyTurns()` 不变，下一轮重新取；抛异常或返回空文本时
  这一段静默跳过，对话照常发。

两个钩子同签名不同参，取消时写清楚类型：
`YumoAi.setContextProvider((Supplier<String>) null)`。

历史是**全局共享**的：任何一次成功的 `chat()` 都会写进历史，并显示在默认面板上
（所以别的模组调 `chat()`，玩家在自己的面板里也能看到）。想彻底隔开会话，v1 做不到 ——
目前只能靠 `clearHistory()` 分段。

## 5. 工具调用

注册一个工具后，模型在聊天里就能「调用」它：模型给出工具名和参数 JSON，yumoai 自动执行、
把结果回给模型，再让模型接着回答。一轮对话最多来回 4 次工具；第 5 次还要调就会收到
`onError("AI 一直在调工具，先停下来了")`。

```java
import com.yumo233.yumoai.api.ApiTool;
import com.yumo233.yumoai.api.ApiApiToolReply;
import net.minecraft.client.Minecraft;

YumoAi.registerTool(new ApiTool() {
    @Override
    public String name() {
        return "get_player_pos";             // snake_case，全局唯一
    }

    @Override
    public String description() {
        return "查玩家当前坐标。玩家问位置、距离、方向时用。";
    }

    @Override
    public String inputSchemaJson() {
        // JSON Schema 原文。没有参数就给空 properties。
        return "{\"type\":\"object\",\"properties\":{},\"required\":[]}";
    }

    @Override
    public void execute(String inputJson, ApiToolReply reply) {
        // execute 在后台工作线程上跑，别直接碰世界 / 界面；
        // reply.ok / reply.fail 可以从任何线程调，只有第一次调用生效。
        Minecraft.getInstance().execute(() -> {
            var player = Minecraft.getInstance().player;
            if (player == null) {
                reply.fail("玩家还没进世界，查不了坐标");
                return;
            }
            reply.ok("{\"x\":" + player.getBlockX()
                    + ",\"y\":" + player.getBlockY()
                    + ",\"z\":" + player.getBlockZ() + "}");
        });
    }
});
```

调用方还会收到两个可选回调（都在客户端线程）：

```java
YumoAi.chat("我现在的坐标是多少？", new ChatCallbacks() {
    @Override public void onToolCall(String name, String inputJson) {
        // 模型要调工具了，可以显示「正在查坐标…」
    }

    @Override public void onToolDone(String name, boolean ok, String detail) {
        // 工具执行完了；detail 是结果或失败原因的人话摘要
    }
});
```

规矩：

- 工具最多等 **15 秒**。超时会自动回给模型「工具超时，没在规定时间内回话」。
- `execute` 抛异常时自动按失败处理，模型只会看到「工具执行出错：异常类名」，不会看到堆栈。
- 工具名重复注册会抛 `IllegalArgumentException`；`YumoAi.unregisterTool("name")` 注销，
  `YumoAi.clearTools()` 清空。`submit_plan` 是内置保留名，不能注册。
- 一个工具都没注册时，请求里不会带 `tools` 字段，和旧版本行为完全一样。
- 工具结果太长会被截断（约 6000 字）再回给模型，别把整本日志塞进去。

### 把工具执行过程摊给玩家看（1.1.2）

`ChatCallbacks.onToolCall / onToolDone` 只覆盖你发起的那一轮；想让**任何**来源
（面板里聊的、别的模组调的）都显示「正在查局势 / 查完了」，挂一个全局观察者：

```java
import com.yumo233.yumoai.tool.ToolObserver;

YumoAi.setToolObserver(new ToolObserver() {
    @Override
    public void onToolStart(String toolName, String humanLabel) {
        // 客户端线程；humanLabel 是工具自己给的大白话，比如「正在查局势」
        hud.show(humanLabel);
    }

    @Override
    public void onToolResult(String toolName, boolean ok, String brief) {
        // 客户端线程；brief 已经压成一行、最多 60 字，可以直接显示
        hud.flash(ok ? brief : "没办成：" + brief);
    }
});

YumoAi.setToolObserver(null);   // 取消；不挂时执行路径和旧版一字不差
```

工具想自定义 `humanLabel`，在 `ApiTool` 里覆写 `default String humanLabel()` 即可
（默认是「正在调用 <工具名>」）。

## 6. 拍照（让模型看图）

```java
// 1) 拍一张：必须在客户端渲染线程上调；失败返回 null。
byte[] png = YumoAi.captureScreenshotPng();
if (png == null) {
    // 截图失败（比如不在渲染线程），给玩家提示
    return;
}

// 2) 连同一句话发出去。extraContext 可以塞坐标、天数、选中实体，也可以传 null / ""。
YumoAi.sendPhoto("看看我面前是什么，值不值得挖", png, "坐标 12 34 56，第 3 天，主手拿铁镐", new ChatCallbacks() {
    @Override public void onDelta(String chunk) { /* 增量 */ }
    @Override public void onDone(String full) { /* 完整回复 */ }
    @Override public void onError(String humanMessage) { /* 中文人话 */ }
});
```

`sendPhoto` 组的是标准的 `image` 块（base64 PNG）+ `text` 块，`text` 块会把你这句话和
`extraContext` 用换行拼起来。截图长边最多 1024 像素，够模型看又不至于太吃 token。

**要先配视觉投影文件（mmproj）**，在 `config/yumoai-client.toml` 的引擎段加：

```toml
[engine]
mmproj = "mmproj-F16.gguf"   # models/ 下的文件名；也可以写相对引擎目录的路径或绝对路径
```

mmproj 要去**主权重同一个 HuggingFace / ModelScope 仓库**里找 `mmproj-*.gguf`（文件名必须带
`mmproj`，Qwen3.5-4B 的 F16 约 0.64 GB），下下来和主权重放同一目录。Ollama 不支持外挂 mmproj，
只能用 llama.cpp 的 `llama-server`。配好之后引擎命令行会同时带 `--mmproj <绝对路径>` 和
`--image-min-tokens 1024`（Qwen-VL 动态分辨率下每图至少要 1024 tokens，引擎加载时也会这么提示）。

没配 mmproj 时 `sendPhoto` 会直接 `onError("当前模型看不了图（没有视觉投影文件），先在设置里配上再拍")`，
不会把请求发出去。配好或改了 mmproj，下次对话前引擎会自动用 `--mmproj <绝对路径>` 重启
（引擎启动指纹里带了 mmproj 路径，换文件一定会重启）。

## 7. 计划（结构化交付）

设了计划监听器后，模型会多一个内置工具 `submit_plan`。模型觉得该先做计划时，会把
「一句话目标 + 3~6 步 + 风险」作为结构化数据交出来，本轮对话就结束：

```java
import com.yumo233.yumoai.api.ApiPlan;
import com.yumo233.yumoai.api.ApiApiPlanListener;

YumoAi.setApiPlanListener(new ApiPlanListener() {
    @Override
    public void onPlan(ApiPlan plan) {
        System.out.println("目标：" + plan.summary);
        for (ApiPlan.Step step : plan.steps) {
            System.out.println("- " + step.title + "：" + step.detail);
        }
        System.out.println("风险：" + plan.risk);
    }
});

// 不要了就摘掉；摘掉后 submit_plan 工具也随之消失。
YumoAi.setApiPlanListener(null);
```

`ApiPlan` 的字段都是 public：`summary`（一句话）、`steps`（`Step.title` + `Step.detail`）、
`risk`（一行风险提示）。可以自己存起来：

```java
String json = plan.toJson();
ApiPlan back = ApiPlan.parse(json);   // 坏 JSON 会抛 IllegalArgumentException，消息是中文人话
```

### 计划卡片与「就这么干」（1.1.2）

内置聊天界面会把收到的计划画成卡片（摘要 + 最多 6 步 + 风险 + 两个按钮）。
玩家点「就这么干」时，yumoai 把那份 `ApiPlan` 原样交给你注册的处理方：

```java
YumoAi.setApiPlanConfirmHandler(plan -> {
    // 客户端线程，同步调用；这里真正执行计划（发命令、改世界都行）
    // 抛异常会被记日志吞掉，不影响界面。
    for (ApiPlan.Step step : plan.steps) {
        runStep(step);
    }
});

YumoAi.setApiPlanConfirmHandler(null);   // 取消；取消后点「就这么干」不会有任何动作
```

新写法用 `setApiPlanConfirmHandler`（吃 `ApiPlan`）。老写法 `YumoAi.setPlanConfirmHandler((Consumer<AiPlan>) plan -> {...})` 也照旧能编过，
只是那个方法名没有对应 api 类型的版本——同名的两个重载在泛型擦除后签名相同，javac 不允许。

点「算了」不会触发这个处理方，卡片收起并在聊天里留一条「已取消」。
没注册处理方时卡片不会消失，玩家仍能看到计划内容。

`setApiPlanListener` 只管「收到计划」（数据流），`setApiPlanConfirmHandler` 只管「玩家点了确认」
（动作流）；两者可以只挂一个。

上面这四个类型的老版本（`AiTool`、`ToolReply`、`AiPlan`、`PlanListener`）已经标了
`@Deprecated`，只为兼容保留：老代码一行不改照样编译，编译时多一条弃用提醒而已。
新写的代码和本文档里的示例，一律用 `com.yumo233.yumoai.api` 里的那四个。

## 8. 引擎

引擎（`llama-server`）默认会在进世界时自动拉起（`config/yumoai-client.toml` 的
`engine.autoStart = true`），不用你管。手动控制：

```java
YumoAi.isReady();        // 进程活着 + /health 通过
YumoAi.startEngine();    // 手动拉起（幂等）
YumoAi.stopEngine();     // 停掉（游戏退出时也会自动收）
```

引擎找不到模型时会用中文人话告诉你（在 HUD / 面板 / `onError` 里），不会抛异常栈。
排查看 `logs/llama-server.log`。

### 算力不一定在本机

本机引擎起不来（没显卡 / 没放模型）时，请求会自动借服务器里别的玩家共享的算力，
再不行借 `share.manualNodes` 里配的节点。对调用方**完全透明** —— 还是同一个
`YumoAi.chat(...)`，只是 `onError` 多了两种文案：`暂无可用算力：…`（借不到）和
`节点排队超时，换一个节点或稍后再试`（对方槽满 60 秒没响应）。借不到不会拿小模型兜底。

想显示「这句话是谁的算力在跑」，读 `YumoAi.currentNodeText()`；服务端要不要参与共享
由 `config/yumoai-server.toml` 的 `net.*` 决定，跟你的模组无关。

## 9. 默认界面

不需要默认界面的模组**一个界面方法都不用调**，只用 `chat()` 就够。

```java
YumoAi.openChatScreen();      // 打开默认面板（和按 V 同一个）
YumoAi.closeChatScreen();
YumoAi.setHudVisible(false);  // 这一局隐藏左下角 HUD
YumoAi.isHudVisible();
```

## 10. 纪律（调用方必须守的）

- 所有 public 方法都能在客户端线程安全调用，内部自己切线程。
- **别阻塞客户端线程等回复** —— 没有同步 API，设计上就没有。
- 回调里不要再调 `chat()`，也别在里面改历史；`chat()` 同时只跑一轮，新一轮会顶掉旧的。
- 空消息会立刻收到 `onError("先说点什么吧。")`，不会去碰引擎。
- 出错只给中文人话：`onError(String)`，永远不会把异常栈甩给玩家。
- 不要缓存 `Element` / SDK 的 client 对象这类内部类型；它们会随页面 refresh 重建。
- `ContextProvider.contextFor()` 是在**请求线程**（那一轮的发送线程）上调的，不是客户端线程。
  返回的内容要短；别在里面同步调 Minecraft 的单线程 API，也别做网络请求 —— 会拖慢那一轮。
