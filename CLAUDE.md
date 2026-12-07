# CLAUDE.md（yumoai 项目级）

## 硬规则（错了会出事）

- **门禁以 `GATES.md` 为准**：每条门禁都要写真实命令与真实输出；不许编读数，不许"应该通过"。
  新增门禁追加在末尾，编号取现有最大号 +1；不改已有条目与勾选。
- **本机同时只允许一个 MC 客户端实例**：起客户端前先取机器槽位（槽位工具在 mc-ai-scaffold 仓库），
  完事立刻释放；纯静态检查不占槽位。
- **提交**：每轮任务完成提交 git；标题 ≤10 字，正文写详细。
- **临时产物不入库**，判据 = **能否从源码或构建重现**（能重现则不入库：构建日志、生成的 jar、临时脚本）。
- **禁止流水账**：写文档/记忆/规则一律只写**结论、规则、指针**，不写"某轮干了啥"的过程叙事。

## 知识入口（查着用）

- **调试地图**：入口 `docs/debug_md/INDEX.md`（打开面板的入口、锚点、专属坑、已知缺口）。动界面前先读。
- **门禁与准入**：`GATES.md`；领域术语在根 `CONTEXT.md`。
- **交付报告**：`docs/reports/`（一份任务一份）。
- **云端拍图能力**：在 mc-ai-scaffold 仓库（reusable workflow `visual-shot.yml`），本仓库只放薄壳调用方与自己的场景脚本。

## 验证与调试入口

- 构建：`./gradlew build` → `build/libs/yumoai-<版本>.jar`。
- **下游 worldbox 用 `publishToMavenLocal` 消费本仓库**，改完 API 记得跑一次。
- 本地构建依赖 `gradle.properties` 里的 `org.gradle.java.home`，CI 上要删掉这一行。
- ApricityUI 经 gradle 依赖进入开发客户端（`runClient` 的运行时 classpath 自带），**不要手工构造发布件**；
  若哪天要独立分发，再单独做发布件。
- 界面变更的验收顺序：云端起客户端 → V 键打开对话面板 → 截图拍 PNG → 统计/基线 → 真机终验留本机。
- 一轮云端约 7 分钟；失败时 `gh run download` 拉 artifact 看 `client.log` 与统计数字，**图只存盘不回看**。
- **本仓库已有薄壳**：`.github/workflows/visual.yml`（只有 `workflow_dispatch`，不挂 push 触发——私有库分钟数有限）
  + 场景三件套在 `ci/visual/scenario/yumoai/`（`prep.sh` / `<scene>.sh` / `<scene>-gate.sh`）。
  复跑一条：`gh workflow run visual.yml -R YuMo-233/yumoai --ref <分支> -f scene=yumoai/chat-panel`。
  **门禁只认判据脚本自己打印的 `verdict=`**，`conclusion=success` 不算绿（step 的 exit 会被吞）。
  别的项目/别的加载器接入，另做一次 spike，别改这里的场景。
- **边开发边接入**：每加一个画面特性，同一个 PR 里加一条场景跑一次出基线。

## 文档与记忆同步规则

- **代码能读到的，一律不写文档**（类名、配置键、常量、注册名）。
- **文档只记代码之外的信息**：怎么进面板、哪里会踩坑、哪类检查会假红、云端流水线怎么调。
- **写记忆只存三类**：①用户偏好与协作方式 ②跨任务可复用的通用坑 ③指向文档/门禁的薄指针。
- 文档与代码冲突 → 以代码为准，更新文档；门禁与实际行为冲突 → 以 `GATES.md` 为准，改实现。
- **云端独有渲染差异 30 分钟排查上限**：超时记「云端已知差异」，改结构判据或留本机终验，
  **不为软件渲染改产品渲染**。
