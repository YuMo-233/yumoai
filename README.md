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
- 按住 **B** 说话（可按键位设置里改）：松开后本地识别并纠错，文字填进聊天输入框，确认或修改后按 Enter 发送。录音与识别都在本机完成，不上传音频
  - 模型：SenseVoiceSmall int8（CPU 推理，2–4 线程，不占显存）。下载 [sherpa-onnx 预导出的 `sensevoice-small-int8`](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2)，解压后把 `model.onnx`（或 `model.int8.onnx`）和 `tokens.txt` 放进 `<游戏目录>/yumoai-ai/models/asr/sensevoice-small-int8/`。模型不进仓库
  - 本地词库：首次开语音会在 `config/yumoai-ai/voice-lexicon/` 释放内置词库（MC 物品/方块/实体名 + 本模组指令/工具名）。同名文件改它=覆盖内置，另加 `*.txt` = 追加；`#` 开头是注释，`错词=>正确词` 是强制替换规则
  - 开关与线程数：`config/yumoai-client.toml` 的 `[voice]`（enabled / modelDir / threads）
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
./gradlew build                 # 出 build/libs/yumoai-1.1.1.jar
./gradlew publishToMavenLocal   # 装到 ~/.m2，别的模组 implementation "com.yumo233:yumoai:1.1.1"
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
  [`docs/reports/perf-mods.md`](docs/reports/perf-mods.md)

## 许可

本项目采用 **Apache License 2.0**，作者：郁子酱 (YuMo233)。完整条款见仓库根目录的 [`LICENSE`](LICENSE)。

- 可以自由使用、修改、再分发，包括商用，无需另行申请授权。
- 分发修改后的版本时，须保留许可证与版权声明，并注明你做了哪些改动（Apache 2.0 第 4 条）。
- 许可证不授予商标使用权，模组名称与标识不随代码一起授权。
