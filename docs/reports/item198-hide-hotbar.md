# 拍照快门藏掉原版 HUD（Item 198）交付报告

**分支**：`YuMo-233/item198-hidegui`（工作分支 `YuMo-233/burrfish`；[PR #37](https://github.com/YuMo-233/yumoai/pull/37)，起点 `e0ea3bd`）
**实现提交**：`10b509a`「快门藏原版界面」
**云端构建**：build run [`48563931549`](https://github.com/YuMo-233/yumoai/actions/runs/48563931549)，success，2m8s
**云端实拍**：visual run [`48563983129`](https://github.com/YuMo-233/yumoai/actions/runs/48563983129)，`verdict=0`，artifact `visual-yumoai-116`（id `16414716398`）
**本机说明**：本轮本机零 MC JVM、零 gradle；build / 单测 / 实拍读数全部出自上面两个云端 run。PNG 只读字节做数值统计，不回看画面。

---

## 1. 验收结论

| 要求 | 结果 | 证据 |
| --- | --- | --- |
| 实拍照片不含原版快捷栏 / 手臂 | 过 | 断言 8：照片底部 44 物理像素、居中 182 GUI 像素带，中性色占比 `0.0000`（旧版 `0.3571`），判据 `< 0.12`；手臂由同一 `Options.hideGui` 开关覆盖，见 §4。 |
| 取景证据帧里取景框仍在（正对照） | 过 | 断言 7：证据帧四条边白带 `r230=1.0000@tl_h`（要求 `> 0.9`）；场景日志「取景框已画出：gui=427x240」1 条；取景阶段不调用隐藏夹具。 |
| 截图 / 退出后 HUD 正常恢复 | 过 | 云端日志 `hideGui before=false during=true` → `after=false`；拍完帧同一区域 `0.3571`（要求 `>= 0.15`）；`ShutterHudTest` 四条覆盖显示态、隐藏态、空恢复、连续快门。 |
| build + game-test 绿 | build 过；game-test 无用例可跑 | 云端 Unit tests / Datagen / Build jar 全绿，JUnit 345 PASSED / 4 SKIPPED / 0 FAILED；仓库 `@GameTest` 零命中，build.yml 也没有 `runGameTestServer` 步骤，见 §4。 |

## 2. 改点与时序决定

| 文件 | 作用 |
| --- | --- |
| `src/main/java/com/yumo233/yumoai/client/photo/ShutterHud.java` | 跨帧状态夹具：`hideForShutter(originallyHidden)` 记住原值并置 `hideGui=true`；`restore()` 幂等写回原值，返回本次是否真的恢复；未进入快门时一次都不写 setter。 |
| `src/main/java/com/yumo233/yumoai/client/photo/PhotoModeClient.java` | `beginShot()` 在左键按下时隐藏；`onRenderFrame()` 的 `RenderFrameEvent.Post` 在 `finally` 里恢复；`reset()` 与 `exitToChat()` 也调 `restore()`，中途退出不留隐藏态。日志记 `before/during/after`。 |
| `src/test/java/com/yumo233/yumoai/client/photo/ShutterHudTest.java` | 四条状态恢复测试。 |
| `ci/visual/scenario/yumoai/photo_hud_bands.py` | 底部快捷栏色带计数；区域 = 水平居中 `182 * scale` 物理像素 × 底部 44 物理行；中性色 = RGB 差 ≤2 且（亮度 ≤4 或 86..150）；`absent < 0.12`、`present >= 0.15`。 |
| `ci/visual/scenario/yumoai/photo-mode-gate.sh` | 断言 8：日志隐藏次数 =1、`before=false`、`after=before`；照片帧跑 `absent`、拍完帧跑 `present` 作判据正对照。 |

**为什么不改 `YumoAi.captureScreenshotPng()`**：截图发生在 `RenderFrameEvent.Post`，读的是已经画完的那一帧。到截图函数里才写 `hideGui`，快捷栏和手臂的像素早就进了渲染目标，只会藏掉下一帧。所以隐藏点放在左键按下、本帧 GUI 尚未绘制时；恢复点放在截图读完的 `finally`，成功和失败都覆盖。取景阶段的帧不经过夹具，取景框照常画。

**判据标定**：判据在旧版 artifact（run `48445043231`，artifact `visual-yumoai-107`）上验过：旧照片与旧拍完帧都是 `0.3571`，所以 `< 0.12` 能抓到回归，`>= 0.15` 的正对照不会假绿。

## 3. 云端原始读数

### 3.1 构建与单测

```
$ gh run view 48563931549 -R YuMo-233/yumoai --log
build  Unit tests   ShutterHudTest > 原本已隐藏 HUD：拍完仍保持隐藏，不强行打开 PASSED
build  Unit tests   ShutterHudTest > 原本显示 HUD：快门时隐藏，拍完恢复显示 PASSED
build  Unit tests   ShutterHudTest > 连续两次快门：每次都从当次的原值恢复 PASSED
build  Unit tests   ShutterHudTest > 没进入快门就退出模式：不能动玩家的 HUD 设置 PASSED
build  Unit tests   BUILD SUCCESSFUL in 1m 30s
build  Datagen      BUILD SUCCESSFUL in 14s
build  Build jar    BUILD SUCCESSFUL in 3s
PASSED=345 SKIPPED=4 FAILED=0 TOTAL=349
```

### 3.2 实拍门禁

```
$ gh api repos/YuMo-233/yumoai/actions/runs/48563983129/artifacts
16414716398  visual-yumoai-116  908702

$ grep -a '快门 HUD' client.log
[14:11:55] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 快门 HUD：hideGui before=false during=true
[14:11:55] [Render thread/INFO] [co.yu.yu.YumoAiMod/]: [yumoai-ai] 快门 HUD：hideGui after=false
```

```
---- 断言 7：照片本身读像素 —— 四角折线带与中心十字都没进照片（对照=取景证据帧有）----
PASS  照片里没有取景框带｜实得=最白带=0.0000｜期望=< 0.5
PASS  照片中心没有十字｜实得=中心=0.0000｜期望=< 0.05
PASS  对照：证据帧四条边确实有框｜实得=每带 r230 最低=1.0000@tl_h｜期望=每带 r230 > 0.9
---- 断言 8：快门帧没有原版快捷栏，拍完 HUD 恢复（取景证据帧不受影响）----
PASS  快门日志记录一次隐藏｜实得=1｜期望=1
PASS  快门前 HUD 原本显示｜实得=false｜期望=false
PASS  拍完 HUD 恢复原值｜实得=false｜期望=false
    photo_hud hotbar_neutral=0.0000 ratio=0.0000 hits=0 total=16016 x=245..609 bottom=44 scale=2 file=.../photo-mode-taken.png
    photo_hud hotbar_neutral=0.3571 ratio=0.3571 hits=5720 total=16016 x=245..609 bottom=44 scale=2 file=.../photo-mode-after.png
PASS  照片底部没有快捷栏色带｜实得=0.0000｜期望=< 0.12
PASS  对照：拍完帧快捷栏已恢复｜实得=0.3571｜期望=>= 0.15
verdict=0
```

其它场景读数：`scene=ok`、`photo_dims=854x480`、`photo_bytes=234628`、`gui=427x240`、`scale=2`、`frame_logged=1`、`sent_logged=1`、`shot_failed=0`。一轮总耗时 317.8 秒（环境 27.0 / 构建 187.9 / 客户端启动 34.9 / 拍图 38.1 / 收尾 29.9）。

## 4. 范围、验证边界与缺口

- 只改 yumoai：`git diff --name-only origin/main` 只有 §2 的 5 个文件；worldbox 零改动；yumoai 自家 AUI 面板的绘制逻辑未动。
- 手臂没有单独像素判据，靠原版开关语义覆盖。字节码核对（Minecraft 1.21.1 / NeoForge 21.1.228 合并 jar，`javap -c -p net.minecraft.client.renderer.GameRenderer`）显示 `renderItemInHand` 内 `getfield Options.hideGui; ifne 248` 会跳过整个 `ItemInHandRenderer` 绘制块；快捷栏则由上面的像素实测直接证明。
- 仓库没有 GameTest 用例：`git grep '@GameTest' -- src` 零命中；`build.gradle` 有 `runGameTestServer` 任务，但云端 build.yml 没跑它。状态恢复由 JUnit 夹具 + 云端真实 HUD 读数覆盖。
- 当前 HEAD 与 `origin/main` 都没有 `GATES.md`（`git ls-files | grep -i GATES.md` 零命中），门禁只能追加在场景脚本 `photo-mode-gate.sh` 末尾；如果主分支后来出现 `GATES.md`，需要把断言 8 同步过去。
- 复跑一条：`gh workflow run visual.yml -R YuMo-233/yumoai --ref YuMo-233/item198-hidegui -f scene=yumoai/photo-mode -f gate_script=ci/visual/scenario/yumoai/photo-mode-gate.sh -f scaffold_ref=visual-v4`。门禁只认判据脚本打印的 `verdict=`。
