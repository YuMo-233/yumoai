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
    implementation "com.yumo233:yumoai:1.0.0"
}
```

发布坐标（`build.gradle` 的 `publishing` 块）：

| 项 | 值 |
|---|---|
| groupId | `com.yumo233` |
| artifactId | `yumoai` |
| version | `1.0.0`（跟 `gradle.properties` 的 `mod_version` 走） |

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

历史是**全局共享**的：任何一次成功的 `chat()` 都会写进历史，并显示在默认面板上
（所以别的模组调 `chat()`，玩家在自己的面板里也能看到）。想彻底隔开会话，v1 做不到 ——
目前只能靠 `clearHistory()` 分段。

## 5. 引擎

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

## 6. 默认界面

不需要默认界面的模组**一个界面方法都不用调**，只用 `chat()` 就够。

```java
YumoAi.openChatScreen();      // 打开默认面板（和按 V 同一个）
YumoAi.closeChatScreen();
YumoAi.setHudVisible(false);  // 这一局隐藏左下角 HUD
YumoAi.isHudVisible();
```

## 7. 纪律（调用方必须守的）

- 所有 public 方法都能在客户端线程安全调用，内部自己切线程。
- **别阻塞客户端线程等回复** —— 没有同步 API，设计上就没有。
- 回调里不要再调 `chat()`，也别在里面改历史；`chat()` 同时只跑一轮，新一轮会顶掉旧的。
- 空消息会立刻收到 `onError("先说点什么吧。")`，不会去碰引擎。
- 出错只给中文人话：`onError(String)`，永远不会把异常栈甩给玩家。
- 不要缓存 `Element` / SDK 的 client 对象这类内部类型；它们会随页面 refresh 重建。
- `ContextProvider.contextFor()` 是在**请求线程**（那一轮的发送线程）上调的，不是客户端线程。
  返回的内容要短；别在里面同步调 Minecraft 的单线程 API，也别做网络请求 —— 会拖慢那一轮。
