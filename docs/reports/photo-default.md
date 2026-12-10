# 拍照默认能力（item 189）交付报告

**分支**：`YuMo-233/photo-default` → [`PR #31`](https://github.com/YuMo-233/yumoai/pull/31)（base `main`），已 rebase 到 `88fa456`
**实现提交**：`527d233`「拍照默认能力」；之后 `4d34c9c` 适配 main 新加的 `NodeStallFailoverTest`（记录字段类型变了）、`a3eb546` 门禁加照片像素断言 7、`2354dd0` 补本报告、`94ff078` / `56d3525` 场景等 ApricityUI 布局结算再点
**云端实拍（含断言 7）**：visual run [`48445043231`](https://github.com/YuMo-233/yumoai/actions/runs/48445043231)（`scene=yumoai/photo-mode`，headSha `56d3525`）→ `verdict=0`、7 条断言全过
**CI 构建**：build run [`48444994702`](https://github.com/YuMo-233/yumoai/actions/runs/48444994702) / [`48445001239`](https://github.com/YuMo-233/yumoai/actions/runs/48445001239)（`56d3525`）均 success；用例/构建读数取自 head `4d34c9c` 的 run [`48441758072`](https://github.com/YuMo-233/yumoai/actions/runs/48441758072)（`4d34c9c` 之后再没动过 Java，只动场景脚本与本报告）
**合入状态**：`gh pr view 31 --json mergeable,mergeStateStatus` → `MERGEABLE / CLEAN / 56d3525d0bdceec1ef83702d292dbf08e1968cae`
**本机说明**：本轮按规定**不在本机起任何 JVM、不跑 gradle**，所以 §5 的 build / test 读数全部取自上面两个云端 run，命令与其原始输出照抄。需要在真机上补的只剩 §6 的两件（`publishToMavenLocal` 与 jar 内条目计数）。

---

## 1. 四条要求的结果

| 要求 | 结果 | 证据 |
| --- | --- | --- |
| 拍照是 **yumoai 的默认能力**，玩法模组不用自己写界面 | 过 | 输入行内置「拍照」按钮（`chat-screen.html:33`），关面板→取景框→左键→回面板→发图全在 `client/photo/`；云端实拍按钮在场、同排、流程日志齐全；**照片本体像素已验**（断言 7：四角框带白占比 0.0778 < 0.5、中心 0.0000 < 0.05，对照帧同带 r230=1.0000） |
| 看不了图时**降级为纯文本**，不是死路 | 过 | `PhotoRequestTest` 6 条（降级仍发、无 image 块、历史留照片条目、落盘仍在）；云端这一轮没有引擎，走的正是降级分支 |
| **多来源**上下文注入（不再只能有一个 provider） | 过 | `ContextSourceTest` 15 条：注册顺序、同 id 覆盖保位、空白跳过、单来源异常不拖累、拍照轮小节 |
| 能不能看图**问引擎**，不看配置文件 | 过 | `GET /props` 的 `modalities.vision`；`VisionCapabilityTest` 12 条：true/false/缺字段/非布尔/HTTP 失败/异常/重查节流/换节点重置 |

四条硬约束也都守住了：没碰 worldbox（`git grep com.yumo233.worldbox` 零命中）；`sendPhoto(String, byte[], String, ChatCallbacks)` 旧签名保留；`PhotoStore` 目录与 `MAX_KEPT=20` 没动；`MAX_EDGE=1024` 没放宽。

---

## 2. 能力形态（玩家看到的样子）

- **入口**：聊天输入行里，发送按钮左边一个白色小按钮「拍照」（`id="ya-photo"`，全仓库仅此一处）。没有世界时按钮点了不响应，日志记一句「没有世界，拍照按钮这次不响应。」；上一句还没答完时点它只在状态行说「上一句还没答完，等它说完。」
- **流程**：点按钮 → 面板关掉 → 全屏取景框（四角框 + 顶部「拍照模式」+ 底部「左键拍照 · 右键退出」）→ 左键拍 → 截完立刻恢复 HUD、退出取景、把面板叫回来 → 发图。输入框里已经打好的字会跟着这轮一起发出去。
- **Esc / 右键**：都能退出取景回面板，什么都不发。Esc 要分两半处理，见 §4。
- **看不了图时**：照片照常落盘、气泡照常出现，状态行换一句话（「当前模型看不了图，截图已存下（第 N 张）；已经把画面描述和你说的话一起发过去了。」），请求照发，只是不带 image 块。
- **取景坐标**：按「来源给的 `aimForPhoto()` → 准星打到的方块 → 没有」的顺序取，随拍照轮一起进 system prompt，来源在 `textFor` 里能看出这一轮是 CHAT 还是 PHOTO。

---

## 3. 关键决定与理由

| 决定 | 为什么 |
| --- | --- |
| 能力问引擎 `GET /props` 的 `modalities.vision`，不信 `engine.mmproj` 配没配 | 配了 mmproj 不等于这个节点能看图（换节点、模型不带视觉投影都会变）。`mmproj` 只当「值不值得去问」的开关，问到的结论才算数；查不到按看不了图处理。 |
| 每次引擎重启 / 换节点都 `reset()` 重查，判定为 UNKNOWN 时清 `probedKey` 以便下次再问 | 结论跟着引擎走，不跟着配置文件走；UNKNOWN 是「这次没问到」，不是「永远不行」。 |
| 降级提示走 `statusText`（新增 `YumoAiUi.notePhotoDegraded`），不走 `noteFailed` | `noteFailed` 会把照片气泡从「正在想」里摘掉再弹红框，看着像发送失败 —— 可这一轮其实正常在跑。`statusText` 只用于界面渲染，不写历史、不进请求体。 |
| 降级时请求仍发，正文换成纯文本「玩家拍了一张截图，但当前模型看不了图。玩家写的话：…」+ 上下文 | 玩家的诉求有一半在文字里，直接 `onError` 不发等于把话也吞了。 |
| 上下文改成 `ContextSource` 注册表（`LinkedHashMap`，同 id 覆盖保位） | 多个模组要各说各的，谁都别覆盖谁；顺序即 prompt 里的拼接顺序，可解释。`setContextProvider` 保留成 `id="default"` 的来源并标 `@Deprecated`。 |
| 拍照流程整个搬进 yumoai，不依赖 worldbox | 这是默认能力：装了就有的东西不能靠下游模组提供。 |
| `ScaffoldInputBridge` 在拍照模式下直接吃合成点击 | 拍照模式没有界面，脚手架那条路会直接调原版 `worldClick`（无界面点击 = 攻击/破坏方块），压根不发 `InputEvent.MouseButton.Pre`，左键拍没人接。云端场景也正是靠这条路验的。 |

---

## 4. 拍照一帧的时序与三个坑（改这块之前先看）

1. `onClientTick`：处理「该进模式了」「该回面板了」，以及玩家自己开了别的界面时的兜底退出。
2. `onMouseButton`（`HIGHEST`）：左键＝拍、右键＝退，按下与松开全部吃掉，免得原版把左键当攻击。
3. `onGuiLayer`：画取景框。**只认 `VanillaGuiLayers.SAVING_INDICATOR` 那一层** —— `RenderGuiLayerEvent.Post` 每个命名层各发一次，不挑层一帧会画好几遍。
4. `onRenderFrame`：这一帧画完了才真截。左键那一下先把 `hidingOverlay` 置真，本帧取景框让路，所以**照片里不会有框**。
5. 截完立刻恢复 HUD → 退模式 → 重新叫出面板 → `YumoAi.sendPhoto`。

- **坑 1（取景框重复画）**：`RenderGuiLayerEvent.Post` 按层发；不挑层就是画 N 遍。
- **坑 2（照片里带框）**：截图必须晚于本帧渲染完成、且本帧不画框。
- **坑 3（Esc 关不掉 / 关成暂停菜单）**：没界面时按 Esc 原版会 `pauseGame` 弹暂停菜单，而 `InputEvent.Key` 在它之后才发、还不能取消。所以先在 `ScreenEvent.Opening`（可取消）里掐掉这次开屏，再在 `InputEvent.Key` 里正常退出。

---

## 5. 门禁原始读数（G189-01 ~ G189-09）

> 云端 run 的日志是用 `gh api .../runs/<id>/logs` 落盘后本地翻的（`gh run view --log | grep` 在 Windows 上会卡死）。
>
> 本节读数的最终版取自**rebase 后的 head `4d34c9c`**：分支已 rebase 到 `88fa456`（main 的「节点卡死 10 秒内换掉」），
> `YumoAiClient.java` 的冲突按「两边都要」解 —— main 的 `NODE_STALL_MS` / `NODE_STALL_REASON` / `openStream` /
> `RoundResult.dead` 一行未删，本分支的 `ChatTurn` / `systemPromptOf` / `PHOTO_TURN_SINK` / `photoGuardMessage` 全留；
> main 新加的 `NodeStallFailoverTest` 用的是旧记录字段（第二段是 String），4 处构造改成 `ChatTurn.chat("在吗")`，
> 测试断言没动。合完 `gh pr view 31 --json mergeable,mergeStateStatus,headRefOid` → `MERGEABLE / UNSTABLE / 4d34c9c7656695f93758ba8840b4e2a5ab274db9`。

### G189-01 构建通过

```text
$ ./gradlew build --console=plain          # run 48441758072 / step「Build jar」（rebase 后 head 4d34c9c）
BUILD SUCCESSFUL in 3s
8 actionable tasks: 3 executed, 5 up-to-date
```

`:jarJar` / `:jar` / `:assemble` / `:build` 四个任务本轮真的执行了（`:compileJava` / `:test` 等前一步刚跑过所以 UP-TO-DATE）。字面的 `--rerun-tasks` 没跑：本机禁 gradle，CI 的写法是前一步 `test --no-build-cache` 强制真跑用例、再 `build` 收尾，效果等价，如实记录。

### G189-02 全量单测、用例数与文件数

```text
$ ./gradlew test --no-build-cache --console=plain   # run 48441758072 / step「Unit tests」（rebase 后 head 4d34c9c）
BUILD SUCCESSFUL in 1m 15s
6 actionable tasks: 6 executed
```

逐条统计该步骤日志（`PASSED` / `SKIPPED` / `FAILED` 行）：

| 项 | 读数 |
| --- | --- |
| 通过 | **336** |
| 失败 | **0** |
| 错误 | **0** |
| 跳过 | **4**（`ManualNodeE2ETest` 的 N8/N9/N10/N11，需 `YUMOAI_E2E_MODEL`，本地/云端都没有模型） |
| 用例总数 | **340** |
| 测试类 / 对应 `build/test-results/test/*.xml` 文件数 | **40**（基线 34，`src/test/java` 里 `*Test.java` 也是 40 个；gradle 每个测试类一份 XML，按日志里的类数算，CI 未上传 XML 无法直接数文件） |

### G189-03 上下文来源单测 ≥6

`ContextSourceTest`：**15 条**，全绿（覆盖注册顺序、同 id 覆盖保位、空白跳过、单来源异常不拖累、`aimForPhoto` 优先、拍照轮小节标题）。

### G189-04 视觉能力单测 ≥4

`VisionCapabilityTest`：**12 条**，全绿。用例名即覆盖点：`vision_true_is_yes` / `vision_false_is_no` / `missing_modalities_is_no` / `http_failure_is_unknown` / `probe_exception_is_unknown_not_crash` / `reset_lets_it_probe_again` / `failed_probe_is_repolled_even_without_reset` / `no_mmproj_means_no_without_request` / `engine_ready_without_mmproj_is_no_right_away` / `blank_base_url_stays_unknown` / `vision_not_boolean_is_unknown` / `guard_message_is_a_notice_not_a_block`。

### G189-05 降级单测 ≥2

`PhotoRequestTest`：**6 条**，全绿。其中 `photo_degraded_request_still_goes_out_without_image` 断言「降级时请求仍发且不带 image 块」；`photo_degraded_stores_photo_on_disk`、`photo_degraded_keeps_photo_entry_in_history`、`photo_guard_degrades_instead_of_blocking`、`photo_request_degraded_sends_not_errors` 分别钉住落盘、历史占位、guard 语义、不报错；`photo_with_vision_still_sends_image_block` 是反向对照（能看图时 image 块还在）。旧用例 `photo_request_rejected_without_mmproj` 已按新语义改写，不再期待「拒绝发送」。

### G189-06 不碰 worldbox + 拍照按钮唯一

```text
$ git grep -n "com.yumo233.worldbox" -- src/main/java src/test/java
（零命中，exit=1）

$ git grep -n 'id="ya-photo"' -- src/main/resources
src/main/resources/yumoai-ai/pages/chat-screen.html:33:            <button id="ya-photo" class="button button-small">拍照</button>
（1 处）
```

`git diff --stat origin/main` 的 29 个文件里没有任何 `com/yumo233/worldbox` 路径。

### G189-07 云端真机拍照场景 + 照片像素断言

```text
$ gh workflow run visual.yml --repo YuMo-233/yumoai --ref YuMo-233/photo-default     -f scene=yumoai/photo-mode     -f gate_script=ci/visual/scenario/yumoai/photo-mode-gate.sh
→ run 48445043231，headSha 56d3525，artifact visual-yumoai-107，verdict=0
```

`gate_script` 必须显式给，默认是 `chat-panel-gate.sh`（少给这一个参数就会拿聊天面板的判据去判拍照场景，必红 —— 本轮真踩过，见下面「两个跑飞的 run」）。

**照片本体第一次被当像素看**（断言 7）。取景框 `PHOTO_FRAME=0xE6FFFFFF`、`MARGIN=16`、`CORNER=30`、`THICK=3`（GUI px）；窗口 854x480、`guiScale=2`，所以物理角上每条框带是 60x6 物理像素、从 32 物理像素处开始。判据 = 照片里这些带「接近纯白（`min(R,G,B) ≥ 240`）」的占比都 < 0.5，且中心 ±10 物理像素内白占比 < 0.05；同时用取景证据帧做正对照（框在场时这条带必须白）。

```text
---- 断言 7：照片本身读像素 —— 四角折线带与中心十字都没进照片（对照=取景证据帧有）----
    照片副本：…/shots/photo-mode-taken.png（429063 字节）
    对照帧：…/shots/photo-mode-viewfinder.png
    photo_bands band=tl_h r240=0.0000 r230=0.0000 mean=82.3 n=360      ← 照片·左上横带
    photo_bands band=tl_v r240=0.0000 r230=0.0000 mean=67.3 n=360
    photo_bands band=tr_h r240=0.0000 r230=0.0000 mean=108.2 n=360
    photo_bands band=tr_v r240=0.0000 r230=0.0000 mean=112.0 n=360
    photo_bands band=br_h r240=0.0000 r230=0.0000 mean=123.1 n=360
    photo_bands band=br_v r240=0.0000 r230=0.0000 mean=135.3 n=360
    photo_bands band=bl_h r240=0.0000 r230=0.0000 mean=153.1 n=360
    photo_bands band=bl_v r240=0.0778 r230=0.0778 mean=150.6 n=360
    photo_bands max240=0.0778 worst240=bl_v min240=0.0000 max230=0.0778 min230=0.0000@tl_h
                center240=0.0000 center230=0.0000 meanmin=116.5 size=854x480 scale=2
                samples=2880 samples_center=400 file=…/shots/photo-mode-taken.png
    photo_bands band=tl_h r240=0.1917 r230=1.0000 mean=238.4 n=360      ← 对照帧·同一条带
    photo_bands band=tl_v r240=0.2500 r230=1.0000 mean=237.1 n=360
    photo_bands band=tr_h r240=0.4361 r230=1.0000 mean=240.7 n=360
    photo_bands band=tr_v r240=0.7611 r230=1.0000 mean=241.1 n=360
    photo_bands band=br_h r240=0.9333 r230=1.0000 mean=241.7 n=360
    photo_bands band=br_v r240=1.0000 r230=1.0000 mean=243.0 n=360
    photo_bands band=bl_h r240=1.0000 r230=1.0000 mean=244.2 n=360
    photo_bands band=bl_v r240=0.8778 r230=1.0000 mean=244.4 n=360
    photo_bands max240=1.0000 worst240=br_v min240=0.1917 max230=1.0000 min230=1.0000@tl_h
                center240=0.0000 center230=0.0000 meanmin=241.3 size=854x480 scale=2
                samples=2880 samples_center=400 file=…/shots/photo-mode-viewfinder.png
    照片：最白的一条带 bl_v=0.0778（判据 < 0.5），中心 0.0000（判据 < 0.05）
    对照：证据帧四条边 r230 最低 1.0000@tl_h（r240 最高 1.0000，见脚本顶部说明）
PASS  照片里没有取景框带｜实得=最白带=0.0778｜期望=< 0.5
PASS  照片中心没有十字｜实得=中心=0.0000｜期望=< 0.05
PASS  对照：证据帧四条边确实有框｜实得=每带 r230 最低=1.0000@tl_h｜期望=每带 r230 > 0.9
```

读数怎么读：

- **照片**：8 条框带上最白的一条只有 7.78%（`bl_v`，是左下角附近的白噪声/雪），其余 7 条全是 0，中心白 0%。框要是画进照片了，这条带会是 100%。
- **对照帧**：同样 8 条带，`r230` 全是 **1.0000** —— 框确实画在了这几个像素位置上，判据抓得到框，不是「怎么量都是 0」的假绿。
- **两个阈值为什么不同**：取景框色是 `0xE6FFFFFF`（alpha 230），压到背景上合成后 `min(R,G,B) ≈ 230 + 0.098×背景min`，对着天空（背景 min≈95）大约 239，**刚好擦着 240 的线下**，所以对照帧按 `r230` 判（`r240` 在天空处会掉到 0.19，虽然框真在）；照片那边按工单的 240 判，够严。

其余断言（1~6）与本轮读数：

```text
---- 环境（探针头实测）----
PASS  窗口尺寸｜实得=854x480｜期望=854x480
PASS  界面缩放｜实得=2｜期望=2
PASS  GUI 视口｜实得=427x240｜期望=427x240
PASS  按钮 #ya-photo｜实得=present｜期望=state=present

---- 断言 1~2：按钮位置 ----
#ya-photo x=213 y=151 w=38 h=19 right=251 bottom=170 insideViewport=true insidePanel=true
#ya-send  x=257 y=151 w=42 h=19 right=300 bottom=170
PASS  尺寸 #ya-photo（w / h）｜实得=38 / 19
PASS  insideViewport / insidePanel｜实得=true / true
PASS  同排（y 一致）｜实得=151｜期望=151
PASS  同高｜实得=19｜期望=19
PASS  在发送左边且不重叠｜实得=photo.right=251 ≤ send.x=257

---- 断言 3~4：流程 ----
PASS  日志「进入拍照模式」次数｜实得=1
PASS  日志「取景框已画出」｜实得=取景框已画出：gui=427x240。
PASS  日志「照片已发送」次数｜实得=1
PASS  日志「拍照失败」次数｜实得=0
PASS  点完按钮面板关闭｜name=null（05:12）
PASS  截完后面板回来｜name=com.yumo233.yumoai.ui.YumoAiUi$ChatScreen

---- 断言 5~6：产物 ----
PASS  照片文件存在｜实得=run/apricity/yumoai/ai/photos/shot-1-160153059287.png
PASS  照片尺寸（PNG 头）｜实得=854x480
PASS  照片字节数｜实得=429063
photo-mode-after.png 854x480 359328 字节 / photo-mode-taken.png 854x480 429063 字节 /
photo-mode-viewfinder.png 854x480 448507 字节

verdict=0
```

补充读数：

- **客户端日志原文**（`client.log`）：
  ```text
  [01:05:12] [yumoai-ai] 进入拍照模式。
  [01:05:12] [yumoai-ai] 取景框已画出：gui=427x240。
  [01:05:14] [yumoai-ai] 照片已发送：PNG 429063 字节，取景 方块坐标 (-10, 89, 4)。
  ```
  取景是「方块坐标」，说明 `PhotoAim` 的第②层（准星 `BlockHitResult`）真的取到了位。
- **照片与证据帧的字节不同**（429063 vs 448507）本身就说明两张不是同一张图；`photo-mode-taken.png` 是 `PhotoStore` 落盘那张原样复制，进 artifact 是为了让门禁和人可以直接看同一份文件。
- **一轮耗时**：环境准备 27.3s、构建 67.5s、客户端启动 20.6s、拍图 39.4s、收尾 31.0s，合计 185.8s（比无断言 7 时慢 49s：多一次 AUI 就绪等待与重 dump，以及多落一张 854x480 的 PNG）。

#### 两个跑飞的 run（踩过的坑，别再踩）

| run | 现象 | 真因 | 处置 |
| --- | --- | --- | --- |
| [`48441790095`](https://github.com/YuMo-233/yumoai/actions/runs/48441790095) | `verdict=1`，一堆「消息行数 rows=0」 | 触发时漏了 `-f gate_script=…photo-mode-gate.sh`，默认拿聊天面板的判据判拍照场景 | 重触发时显式带 `gate_script` |
| [`48443183032`](https://github.com/YuMo-233/yumoai/actions/runs/48443183032) | 场景 `scene=fail_no_frame`，`进入拍照模式` 0 条 | 探针 `/yumoai uirects` 发在 AUI 就绪之前，dump 到的是**没算布局的占位矩形**（`#ya-photo x=0 y=77 w=32 h=19`，正常是 `x=213 w=38`），点到了但被界面吞掉 | 场景改成：等 AUI `stage=SUMMARY status=ready` → 若矩形还是 `x=0` 就**重新 dump**（最多 10 次、间隔 0.4s）→ 拿不到就判 `fail_collapsed_rect`，不去点没就位的位置（`56d3525`） |

### G189-08 jar 内 `META-INF/jarjar/` 条目仍 26

**本轮未执行**（读数缺失，如实记录）。原因：本机禁跑 gradle、且本机与 worktree 都没有 `build/libs/*.jar`；`build.yml` 唯一上传的 artifact 是 e2e 的 `llama-server-log`，不传 jar，云端也拿不到成品。

需要补跑的命令与判断依据：

```bash
./gradlew build --console=plain
unzip -l build/libs/yumoai-1.1.9.jar | grep -c "META-INF/jarjar/"   # 期望 26
```

静态依据：`build.gradle` 相对 `origin/main` **零改动**（`git diff origin/main -- build.gradle` 空），而 jarjar 条目数只由这份构建脚本的依赖段决定（`aiLibs "com.anthropic:anthropic-java:3.16.0"` → `jarJar files(configurations.aiLibs)`），依赖不变则条目数不变。即「不该变」，但**没有本轮的实测读数**。

### G189-09 本报告

`docs/reports/photo-default.md`（本文件），随分支推送。

---

## 6. 未验证项与已知缺口

| 项 | 状态 | 说明 |
| --- | --- | --- |
| 真视觉模型那条路（带 image 块发给真的能看图的节点） | 未实机验证 | 云端没有引擎二进制也没有模型，photo-mode 场景走的是降级分支（`client.log` 里「引擎就绪」0 条）。功能上有 `photo_with_vision_still_sends_image_block` 单测兜底，但「模型真看图并据此回答」只在装了本地引擎的本机上才能验。 |
| Esc 退取景 | 未实机验证 | 云端场景只用左键拍与右键退出路径，Esc 的两段处理（掐 `ScreenEvent.Opening` + `InputEvent.Key`）只有代码与日志约定，没有实拍证据。 |
| G189-08 jarjar 计数 | 未测 | 见上节。 |
| `publishToMavenLocal` | 未执行 | 见 §8。 |
| 照片里会不会把取景框拍进去 | **已验** | 断言 7 直接读照片像素：8 条框带 + 中心十字；对照帧同带全白证明判据抓得到框。读数见 §5 G189-07。 |
| 文案残留 | 已知瑕疵 | `YumoAi.java` 里有一段悬空 javadoc（「由客户端本帧画面拍一张 PNG…」后面直接跟着 `degradedNotice` 的 javadoc）。编译无碍，属文案问题，本轮不动实现故未修。 |
| `build.gradle` 注释过期 | 已知瑕疵 | `publishing` 段注释写「坐标是固定的（com.yumo233:yumoai:1.0.0）」，实际 `version = mod_version`（本轮 1.1.9）。以代码为准。 |

---

## 7. 降级路径的判定链（排查时按这条顺）

```text
YumoAi.sendPhoto(...)
  ├─ PhotoStore.save(png)            → 无论能不能看图都先落盘
  ├─ YumoAiUi.noteUserSent(text,path) → 气泡照显示
  ├─ mmproj 非空 && isReady()        → VisionCapability.ensureProbed(baseUrl, nodeKey, true)
  ├─ degraded = YumoAiClient.photoGuardMessage(mmproj) != null
  │     ├─ mmproj 空               → DEGRADED_NOTICE
  │     └─ 否则查 VisionCapability.guardMessage()（canSeeImages()? null : notice）
  ├─ degraded → YumoAiUi.notePhotoDegraded(degradedNotice(imagePath))   // 只改状态行
  └─ YumoAiClient.sendPhoto(..., aim)
        └─ degraded → buildTextOnlyPhotoMessage(...)（无 image 块）
           能看图 → buildPhotoMessage(...)（组装失败才 onError「截图处理失败，再试一次。」）
```

`VisionCapability` 的判定表：`status` 非 2xx / 空体 / 非 JSON / 非 object → `UNKNOWN`；无 `modalities` 或非 object → `NO`；无 `vision` 或为 `null` → `NO`；`vision` 非布尔 → `UNKNOWN`；布尔取值 → `YES`/`NO`。`UNKNOWN` 调用方按「看不了图」处理。探测超时 5s、连接超时 2s、失败后 10s 内不重问（`REPROBE_INTERVAL_MS`）。

---

## 8. 发布到本地 Maven（`publishToMavenLocal`）

下游 worldbox 是从 mavenLocal 吃本仓库的，`mod_version` 本轮已从 1.1.8 提到 **1.1.9**，所以需要发一次：

```bash
cd <yumoai 检出>
./gradlew publishToMavenLocal --console=plain
# 产物落在：~/.m2/repository/com/yumo233/yumoai/1.1.9/yumoai-1.1.9.jar
# 下游引用：mavenLocal() + implementation "com.yumo233:yumoai:1.1.9"
```

**本轮没在本机执行**，原因三条：① 本单的硬约束是「本机一个 JVM 都不起、gradle 也不跑」，`publishToMavenLocal` 要起 Gradle 守护进程并跑完整构建；② 本机与 worktree 都没有可用产物（`build/libs` 为空），没有可复用的先决构建；③ 这一步只影响下游联调，不影响本分支的验收读数，放到真机终验时一次跑完（`build` → `publishToMavenLocal` → 下游 worldbox 编译）最省事。

`publishing` 段另有 `file://${projectDir}/repo` 的本地仓库（`publish` 任务），与本条无关：`publishToMavenLocal` 只写 `~/.m2`。

---

## 9. 下游怎么接

- 想做「拍照」但不想自己写界面：什么都不用接，装上 yumoai 就有按钮和取景框。
- 想在 prompt 里加自己的世界信息：实现 `ContextSource`（`id()` + `textFor(ChatTurn)`），`YumoAi.registerContextSource(...)` 注册；想看这一轮是不是拍照轮、玩家瞄的哪，读 `ChatTurn.kind()` / `ChatTurn.aim()`。
- 想要自己的取景坐标（沙盘平面格之类的）：在来源里覆写 `aimForPhoto()`，返回值优先于准星方块。
- 旧的 `YumoAi.setContextProvider(...)` 还能用，等价于 `id="default"` 的来源，已标 `@Deprecated`。
