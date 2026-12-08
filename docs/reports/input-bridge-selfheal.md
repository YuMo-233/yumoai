# 输入桥自愈（2026-12-09，1.1.6）

## 一句话

脚手架（`aiscaffold`）的合成输入钩子是**单槽位**：worldbox 对局设置页开页注册自己的处理器、
关页撤掉它，撤的那一刻槽位直接清空，yumoai 那份没人替它收回去——于是开关一次设置页后，
聊天面板的拍照 / 标点 / 发送按钮全部失灵。**客户端 tick 里做自愈**：聊天面板在前台而槽位被
别人占了，就重新注册自己的处理器；面板不在前台绝不抢槽位。

## 真机手点是否受影响

**不受影响。** 脚手架只有 `InputInjector`（HTTP 驱动的合成点击 / 输入）会问
`InjectionHooks.handleText/handleClick`（见 `InputInjector.java:67`、`:276`）；
玩家真手的鼠标键盘走原版 `Screen` 输入路径，压根不经过这个钩子。
所以症状只出现在「AI / 脚本注入的合成点击」上——工单里脚本注入点不动，是真手点不会坏。

## 改了什么

| 文件 | 改动 |
| --- | --- |
| `client/ScaffoldInputBridge.java` | 反射多解析一个 `handler()` 取值方法；新增 `tick()`（前台 + 槽位被顶掉 → 重新注册）；前台判定走 `YumoAiUi.isChatOpen()`，单测可注入假实现；日志全部包进吞异常的辅助方法；`install()` 拆出供单测驱动；新增 `resetForTest()` |
| `client/YumoAiClientSetup.java` | `onClientTick` 里加 `ScaffoldInputBridge.tick()` |
| `gradle.properties` | `mod_version=1.1.5` → `1.1.6` |
| `src/test/java/com/yumo233/aiscaffold/client/InjectionHooks.java`（新增） | 同 FQN 假脚手架，带单槽位语义（`register` 无条件覆盖 / `unregister` 只在当前就是它时清空 / `handler()` 返回当前） |
| `src/test/java/com/yumo233/yumoai/client/ScaffoldInputBridgeSelfHealTest.java`（新增） | 3 条用例 |

## 触发点的选择

选了**客户端 tick**，不是面板开页事件：面板由脚本注入的 HTML/CSS 渲染（ApricityUI），
没有一个干净、可靠的「面板刚打开」事件可挂；tick 是每拍都确定会走的。节流规则：

- **面板刚进前台的那个 tick 就查一次**——避免「面板开了但还要等满一个节流周期才自愈」的空档。
- 之后每 `SELFHEAL_INTERVAL_TICKS = 20` tick 查一次。
- **面板不在前台直接 return，绝不注册**——别的界面（设置页）在用这个钩子时抢过来，
  等于把 yumoai 的输入接管逻辑塞进人家的界面，比点不动更糟。

## 反射与失败语义

- 全程反射，零编译期依赖；`handler()` 取不到的老版本脚手架照常挂接，只是没有自愈能力。
- `tick()` 整段包在 `try/catch (Throwable)` 里，任何异常只打 debug 日志。
- 本类所有日志走 `logDebug/logInfo/logWarn` 三个辅助方法，内部再吞一层异常——
  单测里 `YumoAiMod` 加载不了（Minecraft 不在测试 classpath），不能让日志访问把异常漏出去。
- 没装脚手架时行为完全不变（`handler` 为空 → `tick()` 第一拍就返回）。

## 单测

`ScaffoldInputBridgeSelfHealTest`：3 条，全过。

| 用例 | 断言 |
| --- | --- |
| 被顶掉后聊天面板在前台 → 自动重新注册 | 槽位从别人的处理器变回 `YumoAiScaffoldBridgeHandler`；注册记录 = 3 次（我们 → 设置页 → 我们） |
| 聊天面板不在前台 → 别人的处理器保持不动 | 连跑 40 tick 槽位不变；注册记录只有 2 次 |
| 没装脚手架（类找不到）→ 挂接和自愈都不抛异常 | 空类加载器下 `install` 安静返回 `false`；`tick()` / `arm()` 都不抛 |

全量单测：**230 条，0 失败，0 错误，4 条 E2E 跳过**（`./gradlew test`）。

## 产物

- `build/libs/yumoai-1.1.6.jar`，54884908 字节。
- `~/.m2/repository/com/yumo233/yumoai/1.1.6/yumoai-1.1.6.jar`，同样 54884908 字节。
