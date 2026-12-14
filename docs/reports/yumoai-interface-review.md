# yumoai 接口评审报告

## 结论

本次共评出 **P1 先修 3 条 / P2 该修 3 条 / P3 可缓 4 条**。

对 owner 的两个问题直接回答：

- **加功能会不会逼着频繁改老接口——会。** 全部公开面 7 个文件 45 个 public 方法里，`YumoAi.java` 一个文件就占 36 个；近 200 次提交里它被改 43 次、其中 9 次动了 public 声明行、被 21 处引用点名，是全仓最热的一处。更麻烦的是它的公开签名里已经出现 `tool`、`plan` 包的类型（第 285/419/429/441 行），而 `api/package-info.java:15` 明确把这两个包列为内部实现——addon 想注册工具或监听计划，必须 import 内部包，内部改一版 addon 就得跟一版。
- **耦合是不是过重——是。** 包级依赖图里 8 个包（client / client.photo / command / config / core / net / server / ui）互相 import 成一个环，把根门面排除掉环依然存在；`core` 被 7 个包 import、`<root>` 被 7 个、`config` 被 6 个。再叠加 3 个 ≥600 行的巨型类（最大 1600 行），一次跨包改动会沿环扩散到全模组。

好消息：**外部库没有漏进公开面**。公开面文件里只有 1 处非本模组 import（`YumoAi.java:20` 的 NeoForge `FMLEnvironment`），ApricityUI 与 anthropic-java 一个都没出现，`ChatCallbacks` 的 6 个方法全是 default——这两点说明"公开面被 UI/SDK 绑架"的顾虑目前不成立。

## 评审口径

四个角度，全部由脚本静态推导，读源码 + `git log`，不编译、不起 JVM、不联网：

1. 公开面边界：`api/package-info.java` 声明的公开面 vs 该文件里出现的自身包/外部库类型。
2. 接口稳定性：公开面文件近 200 次提交的触碰次数、动到 public 声明行的提交数、被引用文件数。
3. 耦合：import 推导的包级依赖图 + Tarjan 找环；单类行数；每个接口的实现数（顺带数抽象/default 方法数）。
4. 消费端：`gh search code` 统计 worldbox 侧的 import 站点（本节跳过，见文末）。

复跑一条命令即可重现下列全部数字，报告里没有任何手算读数：

```
python scripts/interface-audit/audit.py --commits 200
```

## P1 先修

| 位置 | 问题 | 加什么功能会踩到 | 建议方向 |
| --- | --- | --- | --- |
| `src/main/java/com/yumo233/yumoai/YumoAi.java:285` `registerTool(AiTool)`；`:419` `setPlanListener(PlanListener)`；`:429` `setPlanConfirmHandler(Consumer<AiPlan>)`；`:441` `setToolObserver(ToolObserver)` | 公开面方法的参数类型来自 `tool`/`plan` 包，而 `api/package-info.java:15` 声明这两个包是内部实现——公开面自己打自己的脸 | 加一个带 schema 的工具类型、加一种计划事件，都要改 `AiTool`/`PlanListener`；这两个接口的实现分别在 `core/YumoAiTools.java` 和 `ui/ToolCallLog.java`，改一处连带改内部调用点，addon 侧还要同步改 | 把工具与计划的契约整体上提到 `api` 包（形如 `api.Tool`、`api.PlanEvents`），内部包只留实现；公开签名里只允许出现 `api` 类型 |
| `src/main/java/com/yumo233/yumoai/YumoAi.java:6-18`（13 条内部包 import） | 门面把所有能力收在一处，成为全模组耦合中心：520 行 / 36 个 public 成员 / 近 200 次提交被改 43 次、9 次改 public 行、被 21 处引用 | 每加一项能力（截图、计划、工具、历史、引擎状态）就往门面加一个静态方法，门面随功能线性变胖；任一内部类改名或改签名，都得改门面这一处 | 门面只保留转发；按能力拆成几个稳定的 api 接口（聊天 / 计划 / 图片 / 工具各一个），内部实现去实现它们，别继续在单一静态类上叠方法 |
| `src/main/java/com/yumo233/yumoai/config/YumoAiServerConfig.java:3`（config→server）与 `src/main/java/com/yumo233/yumoai/server/NodeRegistry.java:3`（server→core）等 | 8 个包构成一个 import 环：client / client.photo / command / config / core / net / server / ui；把根门面排除后环仍然存在，`core` 扇入 7、`config` 扇入 6 | 任何跨包特性都要在环内动两处以上；改动方向无法从依赖图判断，容易顺手引入反向依赖，环越缠越紧 | 在环外新增一个无出边的共享层（纯数据 + 纯函数 + api 契约），让环内各包只向下依赖它；先搬 `NodeEntry`、配置快照、计划结果这类纯数据 |

## P2 该修

| 位置 | 问题 | 加什么功能会踩到 | 建议方向 |
| --- | --- | --- | --- |
| `src/main/java/com/yumo233/yumoai/core/YumoAiClient.java:58`（1600 行）、`src/main/java/com/yumo233/yumoai/ui/YumoAiUi.java:61`（1460 行）、`src/main/java/com/yumo233/yumoai/core/YumoAiRuntime.java:45`（1011 行） | 三个巨型类，单个文件承载一整条链路；对外只暴露门面，所以属于"能靠门面绕开局部路径"的一档 | 加一个工具轮次、改一次重试策略、加一个面板区块，都落在同一个文件上；改动面大、回归面也大 | 按职责切分（网络与重试 / 历史与上下文 / 工具循环 / 渲染与交互），优先切出纯函数与数据结构，界面侧只留薄壳 |
| `src/main/java/com/yumo233/yumoai/tool/AiTool.java:26`（4 个抽象方法 + 1 个 default，模组内仅 1 个实现） | addon 按 `docs/for-addon-mods.md:129-133` 直接实现这个内部包接口；接口一加抽象方法，addon 全部编译不过 | 给工具加"取消""超时""并发声明"这类能力时，最自然的做法就是往接口加抽象方法，一加就破 addon | 新能力一律给 default 实现；更彻底的做法是注册时传一个描述对象（名字 + 参数 schema + 回调函数），接口本身不再长 |
| `src/main/java/com/yumo233/yumoai/ContextSource.java:26`（2 个抽象方法 + 1 个 default，模组内 0 实现） | 公开面上唯一"由 addon 自己写实现"的扩展点；同时 `docs/for-addon-mods.md:129` 教的扩展入口是内部包的 `AiTool`，与 `api` 契约墙不一致 | 上下文来源要加"优先级""裁剪预算"这类字段，加抽象方法即破 addon；文档与契约不一致，新 addon 会照错的写法接入 | 该接口保持可扩展形状（新方法给 default），并把 addon 文档的扩展入口统一改成 `api` 类型 |

## P3 可缓

| 位置 | 问题 | 加什么功能会踩到 | 建议方向 |
| --- | --- | --- | --- |
| `core/YumoAiClient.java` 内 `Listener`(74)、`server/NodeRegistry.java` 内 `Policy`(22)、`core/NodeSelector.java` 内 `Health`(24)、`ui/ToolCallLog.java` 内 `AnchorSource`(22)、`core/YumoAiHistory.java` 内 `TokenCounter`(18)、`core/VisionCapability.java` 内 `Fetcher`(13)、`ui/BubbleSizing.java` 内 `Measurer`(10)、`ui/PhotoSizing.java` 内 `Source`(10)、`client/photo/PhotoCapture.java` 内 `Shooter`(3)、`tool/ToolReply.java`(2) | 都是包内单点接口，模组外 0 实现、方法数还多（最多 74 个） | 影响面只在本包，改签名只需改本包内的匿名实现，成本可控 | 留在原处即可；真要动，顺手把它们从"方法很多的匿名接口"收成"少量方法与一个数据类" |
| `src/main/java/com/yumo233/yumoai/ChatHandle.java`（3 个抽象方法，2 个实现） | 实现只有 `YumoAi.java` 与 `core/YumoAiClient.java` 两处 | 加一个"取当前轮次/进度"的方法要改 2 处 | 加方法时先想清楚是不是 addon 真需要；需要就同时改 2 个实现，成本低 |
| `src/main/java/com/yumo233/yumoai/ChatCallbacks.java`（6 个方法、0 抽象、全 default） | 已经是"加方法不破实现"的形状 | 加回调不会破任何现有实现 | 保持现状，别把 default 去掉 |
| `src/main/java/com/yumo233/yumoai/api/AuiPaths.java`（15 行、0 个 public 方法） | `api` 包里只有一个常量壳，没有把 ApricityUI 类型带进公开面（外部库泄漏全局仅 1 处，见脚本第 [3] 节） | 目前不踩坑 | 不用动；如果将来它要暴露 AUI 类型，先确认是否在公开面 |

## 脚本输出（原文照抄）

```
yumoai interface audit | java files=74 | public api files=7 | git window=200 commits

========================================================================
[1] 公开类型按包分布（public class/interface/record/enum 计数）
========================================================================
package                                       files  public types
<root>                                            8             9
api                                               2             1
client                                            4             4
client.photo                                      5             9
command                                           2             2
config                                            3             4
core                                             20            34
net                                               6             5
plan                                              3             3
server                                            2             3
tool                                              3             3
ui                                               16            24

========================================================================
[2] 公开面类型清单（api/package-info.java 声明的公开面）
========================================================================
file                                                  lines  pub methods
com/yumo233/yumoai/ChatCallbacks.java                    80            0
com/yumo233/yumoai/ChatTurn.java                         47            4
com/yumo233/yumoai/ContextSource.java                    57            0
com/yumo233/yumoai/PhotoAim.java                         51            5
com/yumo233/yumoai/YumoAi.java                          520           36
com/yumo233/yumoai/api/AuiPaths.java                     15            0
com/yumo233/yumoai/api/package-info.java                 18            0
TOTAL                                                                 45

========================================================================
[3] 外部库类型泄漏扫描：公开面文件里出现的非本模组 import
========================================================================
LEAK  com/yumo233/yumoai/YumoAi.java:20  NeoForge 类型  net.neoforged.fml.loading.FMLEnvironment
external-leak-count=1

========================================================================
[4] 内部包泄漏到公开面：公开面文件中 import 的自身包 + public 声明行引用
========================================================================
IMPORT com/yumo233/yumoai/YumoAi.java:6  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.PhotoStore
IMPORT com/yumo233/yumoai/YumoAi.java:7  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiClient
IMPORT com/yumo233/yumoai/YumoAi.java:8  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiRuntime
IMPORT com/yumo233/yumoai/YumoAi.java:9  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiScreenshot
IMPORT com/yumo233/yumoai/YumoAi.java:10  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiSession
IMPORT com/yumo233/yumoai/YumoAi.java:11  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.YumoAiTools
IMPORT com/yumo233/yumoai/YumoAi.java:12  internal pkg com.yumo233.yumoai.core  <- com.yumo233.yumoai.core.VisionCapability
IMPORT com/yumo233/yumoai/YumoAi.java:13  internal pkg com.yumo233.yumoai.config  <- com.yumo233.yumoai.config.YumoAiConfig
IMPORT com/yumo233/yumoai/YumoAi.java:14  internal pkg com.yumo233.yumoai.plan  <- com.yumo233.yumoai.plan.AiPlan
IMPORT com/yumo233/yumoai/YumoAi.java:15  internal pkg com.yumo233.yumoai.plan  <- com.yumo233.yumoai.plan.PlanListener
IMPORT com/yumo233/yumoai/YumoAi.java:16  internal pkg com.yumo233.yumoai.tool  <- com.yumo233.yumoai.tool.AiTool
IMPORT com/yumo233/yumoai/YumoAi.java:17  internal pkg com.yumo233.yumoai.tool  <- com.yumo233.yumoai.tool.ToolObserver
IMPORT com/yumo233/yumoai/YumoAi.java:18  internal pkg com.yumo233.yumoai.ui  <- com.yumo233.yumoai.ui.YumoAiUi
USES   com/yumo233/yumoai/YumoAi.java:429  com.yumo233.yumoai.plan.AiPlan  | public static void setPlanConfirmHandler(Consumer<AiPlan> handler) {
USES   com/yumo233/yumoai/YumoAi.java:285  com.yumo233.yumoai.tool.AiTool  | public static void registerTool(AiTool tool) {
USES   com/yumo233/yumoai/YumoAi.java:419  com.yumo233.yumoai.plan.PlanListener  | public static void setPlanListener(PlanListener listener) {
USES   com/yumo233/yumoai/YumoAi.java:441  com.yumo233.yumoai.tool.ToolObserver  | public static void setToolObserver(ToolObserver observer) {
internal-pkg-leak-count=13

========================================================================
[5] 接口稳定性：公开面文件近 200 次提交的改动频率
========================================================================
file                                            touched  sig-changed   refs
com/yumo233/yumoai/YumoAi.java                       43            9     21
com/yumo233/yumoai/ChatCallbacks.java                 6            1      4
com/yumo233/yumoai/ChatTurn.java                      3            1      9
com/yumo233/yumoai/ContextSource.java                 3            1      7
com/yumo233/yumoai/PhotoAim.java                      3            1      9
com/yumo233/yumoai/api/AuiPaths.java                  3            1      0
com/yumo233/yumoai/api/package-info.java              3            0      0

com/yumo233/yumoai/YumoAi.java 近 200 次提交里新增的 public 成员行（按提交次数倒序，最多 14 条）:
  x1  public boolean isCancelled() {
  x1  public boolean isDone() {
  x1  public final class YumoAi {
  x1  public static ChatHandle chat(String userMessage, ChatCallbacks callbacks) {
  x1  public static ChatHandle revisePlan(String instruction, String planJson) {
  x1  public static ChatHandle sendPhoto(String text, byte[] png, String extraContext, ChatCallbacks callbacks) {
  x1  public static ChatHandle sendPhoto(String text, byte[] png, String extraContext, PhotoAim aim,
  x1  public static String currentNodeText() {
  x1  public static String engineError() {
  x1  public static String engineStateText() {
  x1  public static boolean canSeeImages() {
  x1  public static boolean isBusy() {
  x1  public static boolean isHudVisible() {
  x1  public static boolean isReady() {

========================================================================
[6] 包级依赖图（import 推导）与循环依赖
========================================================================
package                   out   in  depends on
<root>                      6    7  client config core plan tool ui
core                        5    7  <root> config core.NodeStatus plan tool
config                      1    6  server
ui                          7    4  <root> api client.photo config core plan tool
client                      7    3  <root> client.photo command config core net ui
client.photo                3    2  <root> core ui
net                         4    2  <root> client core server
server                      4    2  <root> config core net
command                     6    1  <root> client config core plan ui
cycle-groups=1
CYCLE  <root> <-> client <-> client.photo <-> command <-> config <-> core <-> net <-> server <-> ui
cycle-groups-without-root-facade=1
CYCLE  client <-> client.photo <-> command <-> config <-> core <-> net <-> server <-> ui

========================================================================
[7] 超大单类（>=600 行）
========================================================================
  1600 lines  com/yumo233/yumoai/core/YumoAiClient.java
  1460 lines  com/yumo233/yumoai/ui/YumoAiUi.java
  1011 lines  com/yumo233/yumoai/core/YumoAiRuntime.java
god-class-count(>=600)=3

========================================================================
[8] 接口实现数（加一个抽象方法要改几处）
========================================================================
interface                 declared in                                    abstract default impls
ChatHandle                com/yumo233/yumoai/ChatHandle.java                    3       0     2
                            - com/yumo233/yumoai/YumoAi.java
                            - com/yumo233/yumoai/core/YumoAiClient.java
AiTool                    com/yumo233/yumoai/tool/AiTool.java                   4       1     1
                            - com/yumo233/yumoai/core/YumoAiTools.java
ToolObserver              com/yumo233/yumoai/tool/ToolObserver.java             2       0     1
                            - com/yumo233/yumoai/ui/ToolCallLog.java
Listener                  com/yumo233/yumoai/core/YumoAiClient.java            74       3     0
Health                    com/yumo233/yumoai/core/NodeSelector.java            24       0     0
AnchorSource              com/yumo233/yumoai/ui/ToolCallLog.java               22       1     0
Policy                    com/yumo233/yumoai/server/NodeRegistry.java          22       0     0
TokenCounter              com/yumo233/yumoai/core/YumoAiHistory.java           18       0     0
Fetcher                   com/yumo233/yumoai/core/VisionCapability.java        13       0     0
Measurer                  com/yumo233/yumoai/ui/BubbleSizing.java              10       0     0
Source                    com/yumo233/yumoai/ui/PhotoSizing.java               10       0     0
Shooter                   com/yumo233/yumoai/client/photo/PhotoCapture.java        3       0     0
ContextSource             com/yumo233/yumoai/ContextSource.java                 2       1     0
ToolReply                 com/yumo233/yumoai/tool/ToolReply.java                2       0     0
ContextProvider           com/yumo233/yumoai/ContextProvider.java               1       0     0
PlanListener              com/yumo233/yumoai/plan/PlanListener.java             1       0     0
ChatCallbacks             com/yumo233/yumoai/ChatCallbacks.java                 0       6     0

========================================================================
[9] 消费端：worldbox 里 import com.yumo233.yumoai 的地方
========================================================================
SKIPPED: gh search code 无结果（本机 token scopes: gist/read:org/repo/workflow，
         代码搜索索引未覆盖私有仓库），按任务约定跳过消费端计数
```

## 消费端统计

消费端统计跳过：`gh search code com.yumo233.yumoai` 在本机返回空（当前 token scopes 为 gist / read:org / repo / workflow，代码搜索索引未覆盖该私有仓库），按任务约定不计入下面的数字，也不据此下结论。脚本第 [9] 节会打印同样的 SKIPPED 行。

## 待核

- 包级环的每条边方向由 `import` 推导，全限定名写法（如 `com.yumo233.yumoai.YumoAiMod.LOGGER`）可能被记成同包内的边，具体某条边需要人眼复核。
- P1 前两条的拆分会动到 addon 现有写法，是否一次性做、要不要保留旧签名兼容，属于版本策略，不在本次评审范围内。

## 复跑方式

```
python scripts/interface-audit/audit.py            # 默认窗口 200 次提交
python scripts/interface-audit/audit.py --commits 400
```

脚本只读源码与 `git log`，不需要 Gradle、不需要启动客户端、不访问网络（第 [9] 节无结果时自动跳过）。
