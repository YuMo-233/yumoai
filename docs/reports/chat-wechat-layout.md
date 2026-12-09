# 聊天栏改成对话式布局（2026-12-09，1.1.7）

## 一句话

聊天栏从「一条条通栏色块」改成桌面端 AI 聊天窗口的样子：**玩家的话靠右绿气泡、AI 的话靠左无气泡**，
气泡宽度按内容自适应（上限 68%），照片按真实比例填满气泡宽度、图在上字在下，
两组消息之间隔了 5 分钟以上就插一条居中的灰色时间。**不加头像。**

## 布局规则

| 项 | 规则 |
| --- | --- |
| 分侧 | 一行一条消息，行容器 `justify-content` 决定靠哪边：`ya-self` 靠右、`ya-other` 靠左 |
| 玩家气泡 | 底色 `#95EC69`、圆角 6px、内边距 8px 10px、行高 1.35，宽 `max-width: 68%` 自适应 |
| AI 文字 | **不画背景**，可用宽度 88%（豆包/千问那种通栏正文），文字色 `#1A1A1A` |
| 照片 | `<img class="ya-photo">` 宽 `100%` 填满气泡、高 `auto` 保真实比例；气泡本身 `padding: 0` 让图贴边 |
| 图片 + 文字 | 同一个气泡内图在上、字在下，中间 6px；只有图时气泡紧凑贴合图片 |
| 时间 | 相邻两条消息间隔**超过** 5 分钟才插一条 `.ya-time`（居中灰字 `HH:mm`）；第一条不画；同一分钟内只一条 |
| 消息区 | 底色 `#EDEDED`、行距 10px、首尾内边距 10px，滚动条半透明 |
| 输入条 | 白色胶囊 + 右侧绿色发送键，贴着面板底边 |

**AI 不加气泡**是这轮的刻意选择：网页版里 AI 正文就是落在灰底上的通栏文字，
只有玩家的话需要「我」的那层底色。气泡只在玩家一侧。

左右分侧靠**行容器**的 `justify-content`，不靠 `margin-left: auto` 之类的手写偏移 ——
AUI 的 flex 实现按 CSS Flexible Box §9.2.3 算 hypothetical main size，
`flex: 0 1 auto` + `max-width` 收缩型宽度是原生支持的路径。

## 时间戳从哪来

`YumoAiHistory.Entry` 多一个 `timeMillis`；`addUser` / `addAssistant` 写入时打 `System.currentTimeMillis()`，
另开 `addUser(text, imagePath, long)` / `addAssistant(text, long)` 两个重载给测试钉死时刻。
`timeMillis == 0` 表示「不知道时间」，这种条目既不画时间行也不参与间隔判定。

判定取**历史里相邻两条**（不含工具记录、不含待发那条）：间隔 > 5 分钟才画，
时间行画在「后一条」前面。

## 改到的文件

| 文件 | 改动 |
| --- | --- |
| `src/main/java/com/yumo233/yumoai/ui/ChatLogHtml.java` | 输出 `<div class="ya-row ya-self\|ya-other"><div class="ya-bubble">…</div></div>`；`ya-time` 时间行；`TIME_GAP_MILLIS` |
| `src/main/java/com/yumo233/yumoai/core/YumoAiHistory.java` | `Entry.timeMillis`、两个带时间戳的重载 |
| `src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java` | 删掉已无人调用的 `appendBubble`（旧通栏结构） |
| `src/main/resources/yumoai-ai/pages/chat.css` | token、行/气泡/时间/输入条全部重写；旧的 `.ya-msg` / `.ya-user` / `.ya-ai` / `.ya-photo-msg` 规则删光 |
| `src/main/resources/yumoai-ai/version.txt`、`pages/version.txt` | `15` → `16` |
| `gradle.properties` | `mod_version=1.1.7` |
| `src/test/java/com/yumo233/yumoai/core/PhotoBubbleTest.java` | 结构断言换新标记（`ya-photo-msg` → `ya-photo-bubble`），`extraContext` 那条没动 |
| `src/test/java/com/yumo233/yumoai/ui/ChatWechatLayoutTest.java`（新增） | G-53 ~ G-56 共 14 条 |
| `docs/preview/chat-layout/`（新增） | 静态预览：`index.html` + 预览壳 CSS + `preview.png` |

`YumoAi.sendPhoto` 签名与语义、发给模型的请求体都没动 —— 这轮只改「画成什么样」。

## 静态预览怎么看

`docs/preview/chat-layout/index.html` 直接链**真的** `src/main/resources/yumoai-ai/pages/chat.css`（没有副本），
外面套一层 `preview-theme.css` 顶替游戏里的 Ore 主题、`preview-frame.css` 负责取景。
用浏览器打开就是一张静态对话，不需要起客户端。

重拍（Edge headless，工作目录 `docs/preview/chat-layout`）：

```
msedge --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=2 \
  --window-size=780,760 --virtual-time-budget=2500 \
  --screenshot=preview.png file:///<绝对路径>/index.html
```

`preview.png` 是 2x 渲染后裁掉四周空白的 760×1240 图。取景钉在左上角而不是居中：
headless Chromium 的视口有最小尺寸（约 478×171），居中的面板会被截掉半边。

## 坑

- 主题的 `.ore-theme .form-input` 给输入框垫了 `box-shadow: inset 0 5px #242425`（深色输入框顶部的凹槽）。
  在这个白色胶囊里它会变成一条横贯的黑杠，`#ya-input` 必须显式 `box-shadow: none`。
- 主题的 `.ore-theme .input-group { width: 100% }` 权重是 `(0,2,0)`，压过 `(0,1,0)` 的 `.ya-input-row`。
  输入条选择器要写成 `.ya-screen .ya-input-row` 才拿得回 `width: auto`，否则整行顶出面板、发送键被裁。
- `ya-self` / `ya-other` **只挂在行容器上**，气泡上再挂一遍会让「数出现次数」的门禁翻倍。
- 注释里也别留 `.ya-msg` 字样：G-54 的「旧类名扫干净」是全文搜，扫到注释一样红。

## 门禁读数（2026-12-09，`YuMo-233/chat-wechat-layout`）

| 门禁 | 命令 | 实测 |
| --- | --- | --- |
| G-AICORE-51 | `./gradlew build --console=plain` | `BUILD SUCCESSFUL in 7s`，exit 0 |
| G-AICORE-52 | `./gradlew test --rerun-tasks --console=plain` | `BUILD SUCCESSFUL in 12s`，exit 0；聚合 `build/test-results/test/*.xml` → `tests=262 failures=0 errors=0 skipped=4`（4 条 skip 是 `ManualNodeE2ETest`，需真引擎） |
| G-AICORE-53 | `ChatWechatLayoutTest` | 14 条全绿：`<div class="ya-row ya-self"><div class="ya-bubble">` 精确串、行容器 flex + `width: 100%`、分侧靠 `justify-content`（CSS 里不写死宽度、不写死 margin） |
| G-AICORE-54 | 同上 | `<img class="ya-photo">` 存在；`max-width: 68%` 落在气泡上、图片 `max-width: 100%` + `height: auto`；旧的 `.ya-msg` / `ya-user` / `ya-ai` / `ya-photo-msg` 在 `chat.css` 里只剩 0 处 |
| G-AICORE-55 | 同上 | 4 分钟不画、正好 5 分钟不画、6 分钟画一条 `14:06` 且在两条消息中间、同一分钟连发只一条、第二组组头画 `10:00`、`timeMillis=0` 不画 |
| G-AICORE-56 | 同上 | 41 条（21 user / 20 assistant）→ `ya-self` 21 次、`ya-other` 20 次；待发 / 流式 / 出错不偏计数 |

G-AICORE-51 ~ 56 的条目正文（CHECK / EXPECT）在工单
`.orca/bots/bot/specs/yumoai-chat-wechat-layout.md`；读数以本表为准。
