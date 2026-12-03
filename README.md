# Yumo AI

Minecraft 1.21.1 / NeoForge 的**可复用 AI 对话核心模组**。

它把「本地大模型对话」这件事做成一件事：起引擎、走协议、流式收字、显示界面、保存配置，
别的模组只要加一行依赖就能用，不用自己碰界面库、协议客户端和进程管理。

- 引擎：本地 `llama-server`（llama.cpp），Anthropic 兼容端点 `POST /v1/messages`
- 界面：ApricityUI（HTML/CSS 画的 HUD 和聊天面板）
- 协议客户端：anthropic-java 3.16.0（jarJar 内嵌，不额外装）
- 配置：`config/yumoai-client.toml`

## 给玩家

- 进世界后左下角有只读 HUD，显示最近几条对话和引擎状态
- 按 **V** 打开聊天面板（居中 720×520），Enter 发送，Esc 关闭
- `/yumoai on|off|status|model <名>` 管引擎
- `/yumoai hud on|off`、`/yumoai hud pos <top-left|top-right|bottom-left|bottom-right> <x> <y>` 管 HUD
- `/yumoai config` 打开配置页（模组列表里点 Config 是同一页）

需要自己准备 `llama-server.exe` 和一个 `.gguf` 模型文件；找不到模型会给中文提示。

## 给模组作者

一行依赖 + 三个回调就能用：

```java
YumoAi.chat("帮我规划这一关", new ChatCallbacks() {
    public void onDelta(String chunk) { /* 增量 */ }
    public void onDone(String full) { }
    public void onError(String humanMessage) { }
});
```

完整说明见 [`docs/for-addon-mods.md`](docs/for-addon-mods.md)。

## 构建

```bash
./gradlew build                 # 出 build/libs/yumoai-1.0.0.jar
./gradlew publishToMavenLocal   # 装到 ~/.m2，别的模组 implementation "com.yumo233:yumoai:1.0.0"
./gradlew runClient             # 开发环境直接起客户端
```

验收清单和实测记录见 [`GATES.md`](GATES.md)。

## 许可

All Rights Reserved。作者：郁子酱社区 (YuMo233)。
