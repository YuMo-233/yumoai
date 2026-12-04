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
./gradlew build                 # 出 build/libs/yumoai-1.0.2.jar
./gradlew publishToMavenLocal   # 装到 ~/.m2，别的模组 implementation "com.yumo233:yumoai:1.0.2"
./gradlew runClient             # 开发环境直接起客户端
```

验收清单和实测记录见 [`GATES.md`](GATES.md)。

### 开发环境的性能模组档

`run*` 任务默认加载 Sodium / FerriteCore / C2ME（NeoForge 1.21.1 构建），
模拟玩家实际环境；`-PnoPerfMods` 一键全部关掉，回到纯净环境：

```bash
./gradlew runClient                    # Sodium + FerriteCore + C2ME
./gradlew runClient -PnoPerfMods       # 一个都不加载
```

- 只影响 `run*` 任务，**对 `build` 出来的 jar 零影响**（两档产物逐字节相同）
- 不写 `implementation`、不进 `jarJar`，发布 jar 里没有任何性能模组
- Sodium 仅客户端，`runServer` / `runGameTestServer` / `runData` 只带 FerriteCore + C2ME
- 版本号在 `gradle.properties` 的 `perf_*_version` 里；细节与实测见
  [`REPORT-perfmods.md`](REPORT-perfmods.md)

## 许可

本项目采用 **Business Source License 1.1**（BSL 1.1），作者：郁子酱社区 (YuMo233)。
完整条款见仓库根目录的 [`LICENSE`](LICENSE)。

- **源码可见，但不是开源许可证**：可以阅读、修改、自建，非生产性使用不受限制。
- **允许的生产性使用**（Additional Use Grant）：免费游玩（单人任意服务器）；把本模组原样或改过的版本放进整合包、模组发布平台或公共服务器分发，包括靠广告、捐赠、订阅、平台分成获利的场景；以及为上述目的开发、测试、构建、运行。
- **需要单独商业授权**：把本模组本身或其修改版当独立付费商品出售，或做成以本模组为核心价值的付费托管服务。
- **四年后自动转开源**：每个版本自首次公开发布起满四年（或 Change Date 到期），自动转为 **GPL-3.0-or-later**。
- 若你的使用不符合本许可证，须向授权方购买商业授权，否则请停止使用。
