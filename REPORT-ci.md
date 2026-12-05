# CI 非图形化测试迁移报告（yumoai + mc-ai-scaffold）

> 仓库：`YuMo-233/yumoai`、`YuMo-233/mc-ai-scaffold`（均为私有仓库）
> 分支：两仓库均为 `YuMo-233/ci-cloud`
> 日期：2026-12-05
> 验收运行：yumoai `47456016220`（success）、mc-ai-scaffold `47456022613`（success）

## 1. 结论

- 两个仓库的 `.github/workflows/build.yml` 都已拆成 **Unit tests / Datagen / Build jar** 三个独立步骤，任何一步红都能直接看出是哪一步。
- GameTest：**两仓库均确认无 GameTest**，未添加 `runGameTestServer` 步骤（排查过程见 §4）。
- 单次总耗时：**yumoai 约 1 分钟、mc-ai-scaffold 约 2 分钟**；两仓库合计约 3 分钟/次。
- 两个仓库各推送分支后，GitHub Actions 均为 **success**，所有 step 全绿。

## 2. 改动内容

### 2.1 `YuMo-233/yumoai`

文件：`.github/workflows/build.yml`

步骤顺序：

1. `Checkout repository`（`actions/checkout@v4`，`fetch-depth: 0`、`fetch-tags: true`）
2. `Setup JDK 21`（`actions/setup-java@v4`，temurin 21）
3. `Setup Gradle`（`gradle/actions/setup-gradle@v4`）
4. `去掉本机专用的 org.gradle.java.home`：`sed -i '/^org\.gradle\.java\.home=/d' gradle.properties`
   - 原因：本仓库 `gradle.properties` 写死了本机 JDK 路径 `C:/Program Files/Java/jdk-21.0.11`，runner 上不存在，Gradle 会报 `Java home supplied is invalid` 直接退出；`gradle.properties` 本身未改动。
5. `Unit tests`：`./gradlew test --no-build-cache --console=plain`
   - `--no-build-cache` 的原因：首次 CI 运行出现 `> Task :test FROM-CACHE`，用例没有真跑、直接从 Gradle build cache 复用了上次结果；加该参数后强制每次真正执行。
6. `Datagen`：`./gradlew runData --console=plain`
7. `Build jar`：`./gradlew build --console=plain`（保留原有构建）

### 2.2 `YuMo-233/mc-ai-scaffold`

文件：`.github/workflows/build.yml`

步骤与 yumoai 相同，另有两处本仓库特有处理：

1. **`修复 gradlew 可执行权限`**：`chmod +x gradlew`
   - 根因：本仓库 git 中 `gradlew` 的权限位是 `100644`（yumoai 是 `100755`），runner 上直接执行会报 `./gradlew: Permission denied`（exit code 126）。此前 main 分支的所有 CI 运行都因此失败（例：run `47455440557`），并非“近期全部 success”。
   - 本步骤只修改 runner 上的文件权限，不改仓库内容，属于 `.github/**` 范围内的修复。
2. **Unit tests 说明**：本仓库当前没有 `src/test` 测试源码，`./gradlew test` 输出 `> Task :test NO-SOURCE`；该步骤保留，作为以后加单测的入口。

## 3. 耗时表

### 3.1 最终验收运行（逐步耗时）

| 步骤 | yumoai `47456016220` | mc-ai-scaffold `47456022613` |
|---|---:|---:|
| Set up job | 2s | 2s |
| Checkout repository | 1s | 1s |
| Setup JDK 21 | 1s | <1s |
| Setup Gradle | 5s | 2s |
| 修复 gradlew 可执行权限 | — | <1s |
| 去掉本机专用的 org.gradle.java.home | <1s | <1s |
| Unit tests | 13s | 73s |
| Datagen | 24s | 22s |
| Build jar | 2s | 1s |
| 收尾（Post Setup / Complete） | 3s | 2s |
| **整 job 总耗时** | **51s（约 1 分钟）** | **104s（约 2 分钟）** |

### 3.2 首跑与二跑对比

| 仓库 | 运行 ID | 提交 | 结论 | Unit tests | Datagen | Build jar | 整 job |
|---|---|---|---:|---:|---:|---:|---:|
| yumoai | 47455436773 | `2562d8a` | success | 22s | 32s | 4s | 1m24s |
| yumoai | 47456016220 | `fbbdf54` | success | 13s | 24s | 2s | 51s |
| mc-ai-scaffold | 47455443254 | `246e38e` | success | 90s | 31s | 2s | 2m12s |
| mc-ai-scaffold | 47456022613 | `0c25b79` | success | 73s | 22s | 1s | 1m44s |

说明：上表只统计 `build` job；GitHub 排队/分配 runner 的等待时间不计入。

## 4. GameTest 排查结论

排查命令与结果：

- `./gradlew tasks --all | grep -i gametest`：两仓库都存在 `runGameTestServer` 任务（NeoForge ModDevGradle 的固定运行配置，只代表任务存在，不代表有测试）。
- `src/main/java/**/gametest/`：两仓库均无该目录。
- `grep -rn "@GameTest" src --include=*.java`：两仓库均无命中。
- `src/test`：yumoai 只有 7 个 JUnit 测试文件；mc-ai-scaffold 没有 `src/test` 目录。

**结论：两仓库均确认无 GameTest**，因此不添加 `./gradlew runGameTestServer` 步骤（不为凑数硬造测试）。

## 5. 测试用例数与通过数

| 仓库 | 测试文件 | 用例总数 | 通过 | 跳过 | 失败 |
|---|---:|---:|---:|---:|---:|
| yumoai | 7 个测试类 | 56 | 52 PASSED | 4 SKIPPED | 0 FAILED |
| mc-ai-scaffold | 无 `src/test` | 0 | — | — | — |

yumoai 跳过的 4 条是 `ManualNodeE2ETest` 的 N8–N11：需要环境变量 `YUMOAI_E2E_MODEL`，未设置时由 `Assumptions.assumeTrue` 正常跳过，不算失败。其余 52 条 JUnit 全部通过。

## 6. Gradle 缓存观察

- `gradle/actions/setup-gradle@v4` 的缓存已生效：
  - yumoai 分支运行从缓存恢复了约 **220 MB** 的 Gradle Home（`GRADLE_BUILD_ACTION_CACHE_RESTORED: true`），另恢复约 229 MB instrumented jars、129 MB transforms。缓存来源于 main 分支 run `47455432883`（`13c766b`）成功保存的条目（`Saved cache entry ... gradle-home-v1|Linux-X64|build[...]-13c766b...`，约 220 MB）。
  - 二次运行明显变快：整 job **1m24s → 51s**（Unit tests 22s → 13s，Datagen 32s → 24s，Setup Gradle 12s → 5s）。
- 按照 `setup-gradle` 默认策略，**只有默认分支（main）写缓存**，其他分支只读。因此分支运行日志会出现 `Cache is read-only: will not save state for use in subsequent builds.`；合回 main 后正常保存。
- mc-ai-scaffold：此前 main 所有运行都因 `gradlew` 权限失败，从未成功保存过缓存；两次分支运行只恢复约 688 B 空缓存（`Cache Size: ~0 MB`），所以每次都要重新下载/解析 NeoForge/MC 依赖。耗时分布：Unit tests 73–90s（依赖解析与编译占主要部分）、Datagen 22–31s、Build jar 1–2s。合回 main 的首次运行会生成缓存，之后可进一步提升速度。

## 7. 验收命令与结果

yumoai：

```
gh run list -R YuMo-233/yumoai -L 3
gh run view 47456016220 -R YuMo-233/yumoai --json conclusion,jobs
```

结果：`conclusion: success`；`jobs[].conclusion: success`；各 step 全部 success（Unit tests 52 PASSED / 4 SKIPPED / 0 FAILED）。

mc-ai-scaffold：

```
gh run list -R YuMo-233/mc-ai-scaffold -L 3
gh run view 47456022613 -R YuMo-233/mc-ai-scaffold --json conclusion,jobs
```

结果：`conclusion: success`；`jobs[].conclusion: success`；各 step 全部 success（`:test NO-SOURCE`，0 条测试）。

## 8. 提交

- `YuMo-233/yumoai`：`fbbdf54`（CI 拆分测试步骤 + 强制真跑单测；后续 `cd29b39` 仅修正工作流里的单测条数注释）
- `YuMo-233/mc-ai-scaffold`：`0c25b79`（CI 拆分并修权限 + 强制真跑单测）
