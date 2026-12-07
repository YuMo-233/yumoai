# 计划正文再清洗（1.1.4）

> 仓库：`YuMo-233/yumoai` ／ 分支 `YuMo-233/plantext-114` ／ 基线 `origin/main` = `309026e`（1.1.3）
> 环境：Windows 11 + Git Bash + JDK 21（`gradle.properties` 本机 `org.gradle.java.home`）
> 范围：只动 `plan/PlanText` 及其单测；`AiPlan` 结构、工具注册、worldbox 仓都没碰

## 一句话

`PlanText` 从「只洗工具名 + 固定字段词」扩到「参数级垃圾全洗」：camelCase / snake_case 的 `key=value`、JSON 残片（含 `{" ":" "," ":2}` 这种空键空值）、反引号包的名字、裸引号键值对，展示前统统一刀。值里带中文的**留值不留键**；纯人话（含数字）逐字不动 —— `派 1 号军队去打 2 号城` 原样出现。25 条单测（新增 16 条）全绿，全量 200 条 0 失败，`yumoai-1.1.4.jar` 已发本地 Maven。

## 漏的是什么

1.1.3 的流水线只有四类规则：中文字典（字段词）、「使用 X」句式、`X 为 Y 的`、snake_case。worldbox 联调漏出来的样本都不在这四类里：

| 漏出样本 | 1.1.3 为什么没兜住 |
|---|---|
| `toPolityId=2`、`cityId=3` | 没有 camelCase 规则；也没有「任意 ASCII 键 + `=`」的规则 |
| `polityId=2`（全小写） | 同上，只有带下划线的标识符才删 |
| `step=3` | `step` 在字段词表里，但「词 + `=` + 数字」这个组合没人处理 |
| `{" ":" "," ":2}` | 完全没有 JSON / 引号键值对的规则，花括号和引号原样漏出 |
| `"target":"city_2"` | 同上 |
| `` `send_mail` `` 带反引号 | 「调用 X」句式要求名字紧跟在动词后，反引号和空格把匹配打断 |

## 清洗流水线

顺序即代码顺序（`PlanText.clean`），后一步吃前一步的残渣：

| # | 规则 | 例 |
|---|---|---|
| 1 | 换行/连续空白 → 一个空格 | `先攒粮\n再  征兵` → `先攒粮 再 征兵` |
| 2 | `使用/调用/通过/借助/经由` + 名字 + `工具` 整段删（名字可被反引号包） | `调用 \`send_mail\` ` → 空 |
| 3 | 反引号段：内容只由 ASCII 标识符/参数语法组成则整段删，否则脱引号留内容 | `` `toPolityId=2` `` → 空；`` `赤岩城` `` → `赤岩城` |
| 4 | 名字删掉后剩的「使用 工具」空壳 | `使用 工具给…` → `给…` |
| 5 | JSON 结构符号 `{ } [ ]` 删 | `{"kind":…}` → 内容进下一步 |
| 6 | 带引号键值对 `"key":"value"` / `'key':2` / `" ":" "`；值带中文留值，否则整段删 | `{" ":" "," ":2}` → 空 |
| 7 | ASCII 键 + 中文值：留值不留键 | `cityName=赤岩城` → `赤岩城` |
| 8 | 裸 `key=value` / `key: value` / `key：value`；值带中文留值 | `toPolityId=2` → 空 |
| 9 | `X 为/是/等于 Y 的` 字段赋值 | `kind 为 declare_war 的` → 空 |
| 10 | snake_case 标识符 | `declare_war` → 空 |
| 11 | camelCase 标识符（首字母小写才认，全大写专有名词不碰） | `toPolityId`、`submitPlan` → 空 |
| 12 | 裸字段词 `kind/type/detail/risk/step/target/...` | 删 |
| 13 | 兜底：走到这里还有 `=`，换成空格 | 保证任何路径都不输出等号 |
| 14 | 收尾：空括号、空 `{}`、连排标点、（「，。」→「，」）、标点两侧空格、首尾垃圾 | `攒兵（），。出兵` → `攒兵，出兵` |

## 不能砍的东西

| 保护对象 | 例子 | 结果 |
|---|---|---|
| 数字、编号、数量 | `派 1 号军队去打 2 号城，带上 300 石粮` | 整句逐字不变（单测 `neverEatsHumanNumbers` 是等值断言） |
| 中文值 | `攻打 cityName=赤岩城` | `攻打 赤岩城` |
| 纯中文句子 | `把主城改成征兵` | 只过标点收尾，等于原样 |
| 全大写专有名词 | `NATO`、`API` | camelCase 规则要求首字母小写，不碰 |

## 单测清单（25 条，16 条新增）

**参数级（新增 5）**
1. `stripsCamelCaseKeyValue` — `toPolityId=2` 整段去，国名和「报信」留
2. `stripsBarePolityId` — `polityId=2` 去，动作留
3. `stripsCityId` — `cityId=3` 去，不吃后面的「城」
4. `stripsStepButKeepsHumanNumbers` — `step=3：派 1 号军队去打 2 号城` → 等值 `派 1 号军队去打 2 号城`
5. `keepsChineseValueInKeyValue` — `cityName=赤岩城` → 等值 `攻打 赤岩城`

**JSON（新增 5）**
6. `stripsQuotedSpaceJsonFragment` — `{" ":" "," ":2}` 真样本，等值 `计划是 然后出兵`
7. `stripsQuotedKeyValue` — `"target":"city_2"`
8. `stripsQuotedKeyNumberValue` — `"toPolityId": 2`
9. `stripsPrettyPrintedJson` — 带换行缩进的整段 JSON，等值 `然后出兵`
10. `parseCleansParameterLevelGarbage` — 走 `AiPlan.parse`，摘要/详情/风险三处同时验

**反引号 / 工具名（新增 3）**
11. `stripsBacktickedToolName` — `` 调用 `send_mail` `` → 等值 `给赤岩王国送信`
12. `stripsBacktickedParamFragment` — `` `toPolityId=2` ``
13. `stripsBareCamelCaseToolName` — `submitPlan` → 等值 `一下再出兵`

**空白标点（新增 2）**
14. `squeezesWhitespace` — 多空格 → 一个
15. `collapsesPunctuationRuns` — `，。` → `，`

**人话保护（新增 1）**
16. `neverEatsHumanNumbers` — 整句等值

**1.1.3 原有 9 条照留**
17. `stripsToolAndFieldNames` 18. `allInternalsBecomeEmpty` 19. `keepsPlainChinese` 20. `flattensNewlines`
21. `dropsEmptyBracketsAndDuplicatePunctuation` 22. `parseCleansSteps` 23. `dropsFullyInternalStep`
24. `allInternalPlanIsRejected` 25. `blankSummaryFallsBackToFirstStep`

前 16 条里的参数/JSON 类全部经过 `assertNoParamGarbage`：清洗结果不含 `=`、`{`、`}`、`":`，且各自断言人话片段仍在。

## 门禁读数

门禁账本 `GATES.md` 未入库（主检出 `D:/app/yumoai/GATES.md`），本轮追加 G-AICORE-41 ~ 44，编号接 1.1.3 的 40。

| 门禁 | 命令 | 实测 |
|---|---|---|
| G-AICORE-41 | `./gradlew test --tests '*PlanTextTest' --console=plain` | `tests=25 failures=0`（XML 读回） |
| G-AICORE-42 | 定向跑三条真样本用例 | `tests=3 failures=0`：`parseCleansParameterLevelGarbage` / `stripsQuotedSpaceJsonFragment` / `stripsStepButKeepsHumanNumbers` |
| G-AICORE-43 | `./gradlew build --console=plain` + 聚合 `build/test-results/test/*.xml` | `BUILD SUCCESSFUL`；25 个测试类 `tests=200 failures=0 errors=0 skipped=4`（4 条 skip 全是 `ManualNodeE2ETest`） |
| G-AICORE-44 | `grep '^mod_version' gradle.properties`；`./gradlew publishToMavenLocal`；`unzip -p …/1.1.4/yumoai-1.1.4.jar META-INF/neoforge.mods.toml \| grep '^version='` | `mod_version=1.1.4`；`yumoai-1.1.4.jar` = `54857703` 字节；jar 内 `version="1.1.4"`，152 个条目 |

## 制品

```
$HOME/.m2/repository/com/yumo233/yumoai/1.1.4/yumoai-1.1.4.jar
54857703 字节（与 build/libs/yumoai-1.1.4.jar 逐字节相同）
sha256 a63d0f63215f4fab0b2ddbb2982e917d3a0c5e001685f41204702d6b1402f826
jar 内 META-INF/neoforge.mods.toml: version="1.1.4"，152 条目
```

## 已知限制

- **英文普通词会一起没**：`a=b` 里的 `b` 无法和参数值区分，一并删。计划正文本来就该是中文，可接受。
- **中文键**（`城名=赤岩城`）不走第 7 条，靠第 13 条兜底把 `=` 变空格，结果是 `城名 赤岩城` —— 仍带一个字段名式的词，但没有参数符号。
- **反引号里带中文**：只脱引号留内容，不会当内部名字删。
- 界面终验没做：本轮不起 MC 客户端，worldbox 计划面板的实际观感留本机终验。
