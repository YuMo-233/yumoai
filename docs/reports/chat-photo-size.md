# 聊天照片按原图比例显示（1.1.8）

## 病根

`.ya-photo` 靠 `max-width:100%` + `height:auto` 撑比例，而 AUI 1.3.2 不给 `<img>` 按固有宽高解
`height:auto`：盒高等于 CSS 的 `min-height`，1.1.7 真机上 1.6:1 的源图被画成 **173×36 GUI** 的扁条。
宽对、高错，等于换个姿势难看。

结论：**不指望样式表，生成 HTML 时把盒尺寸算成显式内联 `width/height`。**

## 规则

- 原图宽高只读 PNG 头（IHDR 前 24 字节），不 `ImageIO.read` 整图，不开图像解码。
- 可用空间：宽 = 日志区**内容**宽的 68%（与 `.ya-bubble` 的 `max-width:68%` 同源），
  高 = 日志区可视高的 60%。
- `scale = min(1, 可用宽/原宽, 可用高/原高)`：两个上限一起夹，比例不变；上限 1 保证小图不放大。
- 读不到原图尺寸（文件被 prune / 不是 PNG）就**不写**内联尺寸，不编比例；量不到可用空间
  （面板刚开、还没排版）也不写，靠内容指纹在几 tick 后自己重画。

## 改动

| 文件 | 改动 |
| --- | --- |
| `src/main/java/com/yumo233/yumoai/core/PngSize.java`（新增） | 只读 PNG 头取 `Size(width,height)`；非 PNG / 截断 / 宽高 ≤0 → `null` |
| `src/main/java/com/yumo233/yumoai/core/PhotoStore.java` | `sizeOf(gameDir, relativePath)`：`photos/` 下的文件 → 固有尺寸 |
| `src/main/java/com/yumo233/yumoai/ui/PhotoSizing.java`（新增） | 纯函数：可用空间 + 原图尺寸 → `Box(width,height)`；`key()` 进内容指纹；`NONE` = 不写尺寸 |
| `src/main/java/com/yumo233/yumoai/ui/ChatLogHtml.java` | 输出 `<img … alt="照片加载失败" style="width:Wpx;height:Hpx">`；`BUBBLE_WIDTH_RATIO=0.68`、`LOG_HEIGHT_RATIO=0.60`；7 参 `build`/5 参 `key` 转调 `PhotoSizing.NONE` |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java` | `photoSizing(log)` 量日志区 `getClientWidth/getClientHeight` 扣内边距；可用空间进 `logKey`；没量到时 `photoSizeRetry` 催 10 tick |
| `src/main/resources/yumoai-ai/pages/chat.css` | `.ya-photo` 删 `height:auto`、`min-width/min-height` 48/36→16/16、加 `object-fit:contain`；其余布局一字未动 |
| `src/test/java/com/yumo233/yumoai/ui/ChatPhotoSizeTest.java`（新增） | G-AICORE-57 ~ 60 共 12 条 |
| `src/test/java/com/yumo233/yumoai/ui/ChatWechatLayoutTest.java` | G53 改成「文字气泡不带 style」口径（照片的内联尺寸是 G57）；G54 断言改「没有 `height:auto`、没有 `max-height`、没有 `object-fit:cover`」，比对前先剥 CSS 注释 |
| `docs/preview/chat-layout/index.html`、`preview.png`、`preview-photo.png` | 示例照片带上与 Java 同构的内联尺寸，重拍预览 |
| `gradle.properties`、两个 `version.txt` | `mod_version=1.1.8`；`version.txt` 16 → 17（页面缓存戳） |

`PhotoBubbleTest` 一个字没改：那三处精确串走 7 参 `build`，等价于 `PhotoSizing.NONE`，输出仍是不带尺寸的 `<img>`。

## 为什么是「量容器、不量图片」

- 容器（日志区）宽高是**输入**，跟窗口、覆盖层预算形态走，写死 360×250 在小窗里就错得离谱。
- 图片盒是我们自己写进 HTML 的**产物**，反查它就变成「按渲染结果反推高度」：要等排版、
  晚一帧、还和内容指纹互相打架。主人明确不要这条路。
- `Element.getClientWidth/getClientHeight` 是 CSSOM 的 padding box（`Element.java:2444/2453`），
  扣掉 `Box.of(log)` 的四边内边距就是 `68%` 的百分比基数。

AUI 侧确认过的三件事：内联 `style` 会 merge 进 computed style（`Style.mergeCascade`，末尾缺分号也认，
`InlineStyleDeclaration.parse` 会补一个）；`width/height` 是 `CssLength` 正经解析进布局的
（`Size.computeSize`）；`object-fit` 有 `resolveObjectFitRect` 实现。

## 预览怎么重拍

工作目录 `docs/preview/chat-layout`（Edge headless，`--window-size` 是 CSS px，dpr 2 → 出图 1560×2560）：

```
msedge --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=2 \
  --window-size=780,1280 --virtual-time-budget=2500 \
  --screenshot=<绝对路径>/.shot-full.png file:///<绝对路径>/index.html
```

面板 360×600 在 780×1280 里居中 → 设备像素 (420,680) 起 720×1200，四周各留 20 → 裁
`(400, 660, 1160, 1900)` 得 **760×1240**，存 `preview-photo.png`（`preview.png` 同图）。

`index.html` 里写死的内联尺寸不是随手编的：这个取景下日志区 padding box 是 356×520、
内边距 10，内容 336×500 → 可用 **228×300**，854×480 的示例图按 0.267 缩放 = **228×128**；
小图那条按「原图本身 160×90」写 160×90，用来演示气泡宽度跟着图片收。

## 坑

- headless `--dump-dom` 量到的视口是 750×1185，出图却是 1560×2560（对应 780×1280）。
  两套数不一致，裁剪坐标**别照探针的算**，按 `--window-size` ÷ 面板居中推，或直接从图上找面板边框盒。
- `--screenshot=` 给相对路径不落地（工作目录不在进程 cwd），一律给绝对路径。
- CSS 注释里写「不用 `height:auto`」会被 G54 的全文扫顶红 —— 断言前先剥注释（`stripComments`）。
- `PhotoSizing` 的 lambda 只在重建 DOM 时读盘，`photoSizing(log)` 每帧只量容器不读文件。

## 门禁读数（2026-12-09，`YuMo-233/chat-photo-2`）

| 门禁 | 命令 | 实测 |
| --- | --- | --- |
| G-AICORE-57 | `./gradlew test --tests com.yumo233.yumoai.ui.ChatPhotoSizeTest --rerun-tasks --console=plain` | `BUILD SUCCESSFUL in 9s`，exit 0；该类 `tests="12" skipped="0" failures="0" errors="0"`；比例三条：1600×1000@228×143 → **228×143**（比例 1.594，1.6±0.01）、1000×1000@228×500 → 228×228、800×1200@228×143 → 高 143 且宽 95 ≤228 |
| G-AICORE-58 | 同上 | 两条：200×120 → **200×120**（不放大）、228×143 → 228×143（正好铺满也不放大） |
| G-AICORE-59 | 同上 | 两条：1600×2000@228×143 → 114×143（两上限一起夹、比例不变）、可用宽 228→150 时尺寸跟着变 |
| G-AICORE-60 | 同上 + `--tests …ChatWechatLayoutTest` | 五条全绿：`PhotoStore` 从 PNG 头读 1600×1000、截断/非 PNG/文件不在 → 不写 `style`、未量到空间不写、可用空间进指纹、Java 0.68 == chat.css `max-width: 68%`；全量 `./gradlew test --rerun-tasks` → 33 类 `tests=274 skipped=4 failures=0 errors=0`（4 条 skip 是 `ManualNodeE2ETest`，需真引擎） |

构建：`./gradlew build --console=plain` → `BUILD SUCCESSFUL`，产物 `build/libs/yumoai-1.1.8.jar`；
`./gradlew publishToMavenLocal` → `BUILD SUCCESSFUL`，`~/.m2/…/yumoai/1.1.8/` 三件套就位（API 只加了重载，worldbox 不用改）。

真机终验（对照 1.1.7 的 `03-photo-reply.png`）留在本机做：真机面板 360×250，日志区比预览矮得多，
1.6:1 的源图会先被 60% 高度上限夹住（宽随之等比缩），比例仍是 1.6 —— 读数以真机截图为准，不在这里编。
