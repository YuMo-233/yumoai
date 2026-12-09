# 升 yumoai 1.1.7（对话式聊天栏）交付报告

## 顶部

> 范围：worldbox 依赖升到 yumoai 1.1.7（yumoai merge `08e13c5621fc1a5022ec9148daecca1f19b9af3f`），聊天栏改成对话式布局
> （AI 靠左无气泡、玩家靠右 `#95EC69` 气泡 `max-width:68%` 自适应、图片在气泡内、间隔 >5 分钟插时间行）。
> 业务代码一行不动；同时把「照片是否真的铺满气泡」从人眼观感变成云端可跑的像素判据（G270）。
> 分支：`YuMo-233/yumoai-1`

## 改动清单

| 文件 | 改动 |
|---|---|
| `build.gradle:198` | `com.yumo233:yumoai:1.1.6` → `1.1.7` |
| `.github/workflows/build.yml:34` | `YUMOAI_REF: 6667f093…` → `08e13c5621fc1a5022ec9148daecca1f19b9af3f`（同提交 `gradle.properties mod_version=1.1.7`），env 块注释同步 |
| `.github/workflows/build.yml:88,135` | 「确认 yumoai 制品就位」的 `ls -l ~/.m2/…/yumoai/1.1.6/` → `1.1.7/`。**不改必红**：目录不存在时 `ls` 退出码 2，build / game-test 两个 job 直接失败 |
| `.github/workflows/visual-spike.yml:47,136` | spike 存档照抄 `build.yml` 的 ref 与制品路径，跟着换 1.1.7。它自己 build worldbox，钉 1.1.6 会解不出依赖 |
| `ci/visual/scenario/worldbox/prep-photo.sh` | 拍照场景换视口：`run/options.txt` 写 `guiScale:2 / overrideWidth:1280 / overrideHeight:800`，`run/config/fml.toml` 写 `earlyWindowWidth/Height = 1280/800`（两个文件必须一起改，只改 options 会被 NeoForge 早期窗盖掉） |
| `ci/visual/scenario/worldbox/photo-pin.sh` | 03 多记两行 DOM：`.ya-photo-bubble`、`.ya-panel` |
| `ci/visual/scenario/worldbox/photo-pin-gate.sh` | 新增 G270（照片气泡像素判据）；G264 输入框判据改口径（见下） |
| `ci/visual/bubble_fill.py` | 新增：纯标准库量「气泡框里还有多少平涂底色」，输出一行 `RESULT {json}` |
| `docs/reports/yumoai-117.md` | 本报告 |

`ci/visual` 的其余部分、`visual.yml`、`prep-yumoai.sh` 未改：版本由脚本从 `build.gradle` 抠、ref 由脚本从 `build.yml` 读，两边对不上脚本会自己失败。

## G270：照片填满气泡怎么量

主人抱怨的「照片缩在宽气泡中间大片空白」是 **1.1.6 布局**造成的：旧 CSS 是 `.ya-msg width:78%` 定宽 + `.ya-photo` `max-height:160px` + `object-fit:contain`，
照片被 contain 成中间一条，两侧和上下全是 `#3c8527` 绿底。新布局 `.ya-bubble` 是 `flex:0 1 auto; max-width:68%`、`.ya-photo` 是 `max-width:100%`，照片横向顶满气泡。

云端不让人眼看图，所以用像素量（`ci/visual/bubble_fill.py`，只用 `zlib` 解 PNG）：

1. 取玩家气泡底色 `#95EC69`（旧布局是 `#3c8527`）的最大连通域当种子 —— 新布局里它是气泡底下那条**整宽**说明条，左右边界即气泡左右边界；
2. 从种子逐行往上扩：同一 x 范围内「非面板底色」像素 ≥30% 就继续，直到整行都是面板底色 —— 把被照片盖住的 `img` 区补进气泡框；
3. 在气泡框里数「平涂」（同色连通域 ≥300 px、容差 6）像素占比 = `flat_ratio`。旧布局那片绿就是主人抱怨的空白，新布局只剩说明条。

| 图 | 布局 | bubble_fill 读数 |
|---|---|---|
| run 48202344926（分支 `YuMo-233/photo-shots`，1.1.6）`03-photo-reply.png`，`--target 60,133,39` | 旧 | `bubble={240,80,527,112}`、`flat_ratio=0.8191`、`greenish_ratio=0.9147`、`ring_green_ratio=1.00` |
| run 48222461795（本分支，1.1.7）`03-photo-reply.png` | 新 | `bubble={630,222,346,124}`、`flat_ratio=0.3615`、`greenish_ratio=0.7328`、`ring_green_ratio=0.743` |

**阈值 `FLAT_MAX = 0.55`**：两版实测中点 0.59 往新布局一侧收一点 —— 老图 0.82 照样判红，新图 0.36 留 0.19 余量（说明条换行数变多也不误伤）。
`greenish_ratio` / `ring_green_ratio` 只记数不断言（照片内容本身偏绿，旧图 0.91/1.00 与新图 0.73/0.74 拉不开区分度）。

G270 一共 5 条断言，实跑全过：

- 找得到 `#95EC69` 气泡框（找不到 = 对话式布局没生效或底色换了色）；
- 气泡宽 `346 px ≤ 504 px`（`cap_px = (min(360, gui_w-16) - 24) × gui_scale × 0.75`；68% 自适应上限，旧布局定宽 78% 会超）；
- `flat_ratio 0.3615 ≤ 0.55`；
- DOM 交叉验证 `img 宽 / 气泡框宽 = 173/173 = 1.00 ≥ 0.95`（照片横向顶满气泡）；
- `气泡框宽 / 面板宽 = 173/356 = 0.49 ≤ 0.75`。

`04-pin.png` 里同一个气泡的 `flat_ratio` 只记数（0.8705，那张图聊天区只剩一行发言，说明条占比高，不断言）。

## 读数

### 本机

```
$ ./gradlew build --console=plain
BUILD SUCCESSFUL in 1s（7 actionable tasks: 7 up-to-date，HEAD 5eabc1c 上复跑）
聚合 build/test-results/test/TEST-*.xml：XML=82 tests=553 skipped=0 failures=0 errors=0
build/libs/worldbox-1.0.0.jar（1317570 字节）
```

1.1.6 → 1.1.7 的公开 API 只增不减（`javap` 全量比对：`YumoAiHistory.addUser/addAssistant/Entry.timeMillis`、
`AuiViewportCompensation$Plan`、`ChatLogHtml.TIME_GAP_MILLIS/showsTime/formatTime` 等都是新增），
`YumoAi.sendPhoto(java.lang.String, byte[], java.lang.String, ChatCallbacks)` 签名两版一字不差，
`src/main/java/com/yumo233/worldbox/client/photo/PhotoPinClient.java:253` 的调用点原样编译通过
（`sendPhoto(caption, result.png(), shot.modelContext(), new ChatCallbacks() {})`）。
`injectChatButtons` 依赖的 `#ya-send` / `#ya-input` / `.ya-input-row` 在 1.1.7 的 `chat-screen.html` 里全保留 ⇒ **无兼容性问题，不需要报停**。

### 云端

`gh workflow run visual.yml --ref YuMo-233/yumoai-1 -f scene=worldbox/photo-pin -f prep_script=ci/visual/scenario/worldbox/prep-photo.sh -f gate_script=ci/visual/scenario/worldbox/photo-pin-gate.sh -f seed=20261206`
→ run [48222461795](https://github.com/YuMo-233/worldbox/actions/runs/48222461795)（head `3d8c548`）**success**，artifact `visual-worldbox-124`，
判据汇总 `PASS 37 / FAIL 0`，「结论：云端可判部分全过」。

三张图（artifact 内 `worldbox/photo-pin/shots/`）：

| 图 | 字节 | 关键读数 |
|---|---|---|
| `01-chat-buttons.png` | 92863 | `01 screen=…ChatScreen 640x400 scale=2.0`；`#wb-pin-button x=420 y=293 w=18 h=11`、`#wb-photo-button x=458 y=293 w=18 h=11`、`#ya-send x=377 y=294 w=18 h=11`、`#ya-input x=164 y=291 w=195 h=16` |
| `02-photo-mode.png` | 180666 | `size=1280x800 gui=640x400 scale=2.00`；corners TL/TR/BL/BR=1.00；`crosshair h_run=43 v_run=45`；`topline_white_px=2957`（对照无覆盖层 767） |
| `03-photo-reply.png` | 185574 | 拍照日志 `PNG 901994 字节`；`src=photos/shot-1-527474972434.png`（落盘 901994 字节）；`气泡 DOM 314 111 173 36`、`照片气泡框 DOM 314 111 173 62`、`面板 DOM 142 77 356 246`；回复 `你给的是坐标 480,768、第 40 天、「无」`；G270 见上 |
| `04-pin.png` | 203248 | 落点 `（坐标 480, 768，在「银杉堡4」附近）（owner=1, city=1）`；发言带预填「我想说的是这里」；引擎侧 `pin coord=480,768 day=- speed=- city=银杉堡4` |

回归项（G264/G265/G266/G267/G268/G269）全 PASS：两个注入按钮还在且仍是 18×11 GUI、取景框四角 1.00、
标点回执仍能引坐标、连发三张 `status=200 images=1 body_bytes=1205888`（后两次没把旧图带上）、
`/worldbox ui hud off|on`、`/worldbox log off`、`/worldbox ui panel off` 的文档增删与 1.1.6 时代一致、点「关闭」后 screen 为空。

## 1.1.7 在界面上的三个新事实（都不改 yumoai，留口径）

1. **小视口会把聊天面板压小**：1.1.7 的覆盖层预算（`OverlayBudget`）以 `GUI < 512×300` 为「小视口」，
   此时 `MODAL` 的面板一路降到 `modal-tiny 200×128`。云端默认窗口 854×480（GUI 427×240）正好踩中，
   面板压到 200×128 后日志区只剩 ~32 GUI 高，**照片那一行整个被裁出可视区**（03 里只看到一条绿色说明条）。
   ⇒ 拍照场景的 `prep-photo.sh` 改钉 **1280×800 @ guiScale 2（GUI 640×400）**，面板回 `modal-full 360×250`（DOM 356×246），照片才拍得到。
   其它沿用 854×480 的界面场景（three-cities / g167 / ui-*）的基线会因这次面板尺寸变化而变，**尚未重拍**。
2. **照片横向填满、纵向压扁**：`.ya-photo` 的 CSS 是 `max-width:100% + height:auto`，但 AUI 1.3.2 不按图片固有比例解 `height:auto`
   （`03 缩略图样式` 里 `height: auto` 仍在，但 DOM 盒高恒等于 `min-height: 36px`），且 `ChatLogHtml` 的 `<img class="ya-photo">` 不带 `width/height` 属性。
   实测 img 盒 173×36 GUI（4.8:1）、照片带 346×67 px（5.2:1），源图 1280×800（1.6:1）——照片被压成宽扁条。
   主人抱怨的「两侧大片空白」已经没了（横向 1.00 顶满），但**「按真实比例」这条做不到**，要 yumoai 侧给显式高度（或在 AUI 支持按图片比例算高度）才能修。
   气泡框内没有 letterbox 平涂区（`flat_pixels` 恰好等于说明条面积），所以是拉伸/裁切而不是留白。
3. **输入框宽度跟着面板走**：`#ya-input` 是 `flex:1 1 auto; min-width:0`，宽 = 面板内宽减去三个按钮与间隙的余量 ——
   640×400 视口下 195 GUI（1.1.6 同视口 223），小视口 200 面板时只剩 35 GUI。
   旧判据「`#ya-input` content.width > gui_w/4」按窗口 GUI 宽算，量的是面板大小、不是 worldbox 注入的两个按钮有没有把输入框挤掉，**换窗口尺寸就误红**
   （首跑 run 48216342544 的唯一 FAIL 就是它），已改成「还在、没被挤成 0（≥24 GUI）」。

## 本机可复现

把 run 的 artifact 拷到本地，用同一个 `photo-pin-gate.sh` 复跑得 **`PASS 37 / FAIL 0`**，判据逐条与云端输出一致（只差路径前缀）——
G394 的读数不是一次性快照，本地能重放。两个前提：① 本机没有 `python3` 这个名字，先做个指向 `python` 的 shim 放 PATH 前面，否则 `png_stats.py` / `frame_probe.py` 量不到、假红 6 条；
② 读数里的中文串会被 Windows 控制台码页截断（只影响观感，不影响计数）。

## 门禁条目

写在主检出 `D:/app/小游戏mod/GATES.md`（该文件不入库）的 **G392 ~ G395**：
G392 构建与 API 兼容、G393 云端四图无回归（含 G264 口径变更说明）、G394 G270 像素判据、G395 版本钉全链一致。
原排 G386 ~ G389 —— 落笔时 item177（外交面板自适应）先占了 G386 ~ G391，按「编号取现有最大 +1」顺延，条目内容与读数不变。

## 交付

- PR：<https://github.com/YuMo-233/worldbox/pull/59>（base `master`，head `YuMo-233/yumoai-1`），变更面 8 个文件 `564+/16-`（`git diff --stat origin/master...HEAD`）。
- 云端验证 run：[48222461795](https://github.com/YuMo-233/worldbox/actions/runs/48222461795)（`scene=worldbox/photo-pin`，head `3d8c548`，判据 `PASS 37 / FAIL 0`），artifact `visual-worldbox-124`，四张图在 `worldbox/photo-pin/shots/`。
- PR CI：[48224141825](https://github.com/YuMo-233/worldbox/actions/runs/48224141825)（head `9e8e5c7`）：`build` job `pass 1m15s`、`game-test` job `success`（sandbox 512 / 1024 都过）。

## 没做 / 注意事项

- 图只存盘未回看（按纪律）；照片比例、气泡观感这些只能人眼判的部分没有结论，真机终验仍要做。
- 拍照场景现在钉 1280×800：Xvfb 屏正好是 1280×800，云端实测能开；`ci/visual/client.sh` 不能传 `--width/--height`（会报 `Could not find main class or main method. Given main class: --width`），所以只能走 options + `fml.toml`。
- `G268` 的 token 真值仍缺：桩模型回固定 `input_tokens=8 / output_tokens=24`，真引擎要走 `tools/g268_engine_tap.py`，本机禁起客户端期间留空。
- 1.1.7 的 `sendPhoto` 行为与 worldbox 调用点兼容，因此没有触发「先报停」；上面第 1、2 条属界面口径问题，不在 worldbox 侧修。
