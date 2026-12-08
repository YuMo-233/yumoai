# 聊天栏照片气泡（2026-12-08，1.1.5）

## 一句话

拍照之后聊天栏里出现的是**那张照片的缩略图**（加上玩家自己写的话），
「第几天 / 已暂停 / 坐标」这类后台注入信息彻底不进聊天栏；照片落在面板目录下，
重开面板、滚动重建日志、历史还在，图就还在。

## 改了哪些文件

| 文件 | 改动 |
| --- | --- |
| `src/main/java/com/yumo233/yumoai/core/PhotoStore.java`（新增） | PNG 落盘、唯一文件名、上限清理 |
| `src/main/java/com/yumo233/yumoai/core/YumoAiHistory.java` | `Entry` 加可空 `imagePath`；`addUser(text, imagePath)`；`modelText()` 空文本补占位；`toParams()/estimate()` 用 `modelText()` |
| `src/main/java/com/yumo233/yumoai/core/YumoAiClient.java` | `UserTurn` 加 `imagePath`，本地 / 借节点两条历史写入都带上；`photoHistoryText(...)` 单独决定历史文字 |
| `src/main/java/com/yumo233/yumoai/YumoAi.java` | `sendPhoto` 先落盘再把路径传给 UI / Client（签名不变） |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java` | `pendingImage` 待发图；`noteUserSent(text, imagePath)`；指纹带上图；HUD 纯图条目显示「[照片]」 |
| `src/main/java/com/yumo233/yumoai/ui/ChatLogHtml.java` | 7 参 `build(...)`（多 `pendingImage`）、`key(...)` 带全部图片路径、`appendUserBubbleHtml` |
| `src/main/resources/yumoai-ai/pages/chat.css` | `.ya-photo-msg` / `.ya-photo` / `.ya-photo-caption` |
| `src/main/resources/yumoai-ai/version.txt`、`pages/version.txt` | `13` → `14`（页面资源变了） |
| `gradle.properties` | `mod_version=1.1.5` |
| `src/test/java/com/yumo233/yumoai/core/PhotoStoreTest.java`（新增） | G-47：唯一文件名、清理保护、退化成文字 |
| `src/test/java/com/yumo233/yumoai/core/PhotoBubbleTest.java`（新增） | G-45 / 46 / 48 |

发给模型的内容完全没动：`buildPhotoMessage` 依旧把 `text + "\n" + extraContext`
拼进 text 块、PNG 走 base64 image 块。变的只是**聊天栏和历史里留下什么**。

## 气泡长什么样

带 caption：

```html
<div class="ya-msg ya-user ya-photo-msg"><img class="ya-photo" src="photos/shot-3-1723100000000.png" alt="照片加载失败"><div class="ya-photo-caption">帮我看看这是哪儿</div></div>
```

caption 为空（只有照片，没有空文字节点）：

```html
<div class="ya-msg ya-user ya-photo-msg"><img class="ya-photo" src="photos/shot-3-1723100000000.png" alt="照片加载失败"></div>
```

样式：`max-width:100%; max-height:160px; object-fit:contain; border-radius:6px;`
外加 1px 边框和半透明底；`min-width/min-height` 让加载失败时也有带边框的占位，
`alt="照片加载失败"` 兜底文案。气泡内留白比文字泡略紧（`padding:3px`），圆角与现有气泡一致。

## 落盘与清理规则

- 目录：`<gameDir>/apricity/yumoai/ai/photos/`（与 `chat-screen.html` 同属 AUI 可读的 `apricity/` 根）。
- 文件名：`shot-<自增序号>-<System.nanoTime()>.png`，气泡里写相对路径 `photos/<名字>`。
  AUI 的 `Img#getCurrentSrc()` → `Loader.resolve(document.getPath(), src)` → 读
  `gameDir/apricity/yumoai/ai/photos/...`；异步图片缓存按路径 key，所以文件名必须唯一，
  否则第二张会命中第一张的缓存。
- 写盘失败（目录建不了、磁盘满、权限）：`save` 返回空串，聊天栏退化成原来的文字气泡，
  这次对话照常发出去，不因为落盘失败整个拍照失败。
- 清理：每次落盘后跑一遍。先把**历史里还引用的路径**全部列入保护名单，再按最后修改时间
  从老到新删未引用的，直到剩 `MAX_KEPT = 20` 张。保护名单优先于上限——历史里有 21 张就留 21 张。
  只匹配 `shot-*.png`，目录里别的文件一律不碰；删除失败只记日志。

## 对外语义（worldbox 侧）

`YumoAi.sendPhoto(String caption, byte[] png, String extraContext, ChatCallbacks callbacks)`
签名不变，但语义变了：

- `caption` = **玩家自己写的话**，空着就只显示照片。
- `extraContext` = 只给模型看的世界信息（天数 / 坐标 / 视角 / 暂停状态），**绝不进聊天栏和历史**。
- worldbox 现在传的 `receipt()` 应当并入 `extraContext`；yumoai 这边对 caption 内容不做假设，
  传任意字符串都能正常显示。

## 门禁读数（2026-12-08，worktree `gannet`，分支 `YuMo-233/chat-photo-bubble`）

| 门禁 | 读数 |
| --- | --- |
| G-AICORE-45 | `PhotoBubbleTest`：6 条全过；`photoSurvivesRebuild` 断言重建 HTML 里 `src="photos/shot-1-999.png"`；`keyChangesWhenThePhotoChanges` 断言同 caption 不同图路径指纹不同 |
| G-AICORE-46 | `extraContextNeverReachesTheUi`：探针 `第 7 天 · 已暂停 · 坐标 512, 41, 512` 只在 `buildRequest` 的 JSON 里出现，历史条目 `text`/`modelText()`、三份气泡 HTML 全都没有 |
| G-AICORE-47 | `PhotoStoreTest`：6 条全过；三连发三个不同路径；25 张里保护最老 1 张 + 最新 1 张，删 5 张剩 20；21 张全被引用时删掉 4 张未引用的、21 张全保 |
| G-AICORE-48 | `emptyCaptionShowsPhotoOnly`（无 `ya-photo-caption`，img 紧跟气泡开头）、`captionShowsPhotoAndWords`（img + caption div 都在） |
| G-AICORE-49 | `./gradlew test --console=plain` → `BUILD SUCCESSFUL`；聚合 `build/test-results/test/*.xml`：**27 个类 / tests=212 failures=0 errors=0 skipped=4**（4 条 skip 全是 `ManualNodeE2ETest`，需真引擎） |
| G-AICORE-50 | `mod_version=1.1.5`；`publishToMavenLocal` 后 `~/.m2/.../yumoai/1.1.5/yumoai-1.1.5.jar` 存在（`54863978` 字节，与 `build/libs/yumoai-1.1.5.jar` 同 `sha256 76b5a562134399cc1c57ae55e780b8a1929cf26c873470a151ac494a1cc352dc`，rebase 到 main `60b1205` 后重发）；jar 内 `META-INF/neoforge.mods.toml` `version="1.1.5"`，153 个条目，含 `yumoai-ai/version.txt` = `14` |

## 没做 / 不在本线

- 真机截图：本机单 visual 槽被占、内存不足，按调度安排由合入 worldbox 后统一拍。
  本报告只含结构判据（HTML / 单测），没有像素读数。
- worldbox 侧把 `receipt()` 挪进 `extraContext` 是另一条线，本仓库只保证对 caption 内容宽容。