# YumoAI

郁子酱 AI 核心模组 —— Minecraft NeoForge 1.21.1 的**本地大模型对话底座**。

这个模组自己**不做任何玩法**，只提供一套可以复用的 AI 对话能力：起停本机 `llama-server` 进程、维护对话上下文、流式吐字、带一个默认聊天界面（别的模组可以不用它、自己画）。

## 谁用它

- `worldbox`（WorldBox 模拟战争模组）是第一个使用方：世界盒子里玩家说人话，AI 转成动作。
- 以后任何「需要 AI 支撑玩法」的模组，加一行依赖就能有对话能力。

## 给别的模组用

```groovy
repositories {
    maven { url = 'https://github.com/YuMo-233/yumoai/raw/main/maven' } // 发版后可用
}
dependencies {
    implementation "com.yumo233:yumoai:1.0.0"
}
```

```java
// 发一句话，逐段收流式回复
YumoAi.chat("你好").onDelta(chunk -> { /* 主线程回调 */ }).onDone(full -> {}).start();
```

详细 API 见 `docs/api.md`（工人补齐）。

## 构建

```bash
./gradlew build --console=plain
```

产物：`build/libs/yumoai-<version>.jar`。

## 环境

- Minecraft 1.21.1 / NeoForge 21.1.268 / Java 21
- 本地推理引擎 `llama-server`（随整合包分发，不放仓库里）

## 许可

All Rights Reserved © 郁子酱社区 (YuMo233)