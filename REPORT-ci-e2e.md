# CI E2E（llama-server）验收报告

工单：`specs/yumoai-ci-e2e-llama.md`。
分支：`YuMo-233/e2e-ci-llama`（自 `origin/main` 465025e 切出）。
改动：`.github/workflows/build.yml`（新增 `e2e` job、`on:` 加 `workflow_dispatch`）、`GATES.md` 末尾新增「CI E2E（llama-server）」一节、本报告。

## 结论

`e2e` job 在 `ubuntu-24.04` 上真的起了 llama-server，`ManualNodeE2ETest` 的 N8–N11 四条全部 PASSED，
JUnit XML 断言 `tests="4" skipped="0" failures="0" errors="0"` 通过，job 绿。

## 运行记录

- Run：#47621464616（`workflow_dispatch`，ref `YuMo-233/e2e-ci-llama`）
- 链接：<https://github.com/YuMo-233/yumoai/actions/runs/47621464616>
- Run 触发：2026-12-06 15:09:46 UTC，结束时间 15:10:41 UTC，整个 run 约 **55 秒**
- `e2e` job：15:09:49 → 15:10:39，**约 50 秒**（下载 + 起服务 + 四条测试全在这 50 秒里）
- `build` job 同时跑（Unit tests 步骤里 4 条 E2E 照常 SKIPPED，其余 64 条 PASSED），说明默认路径不回退

## 4 条测试（job 日志里的原文）

```text
ManualNodeE2ETest > N8：share.manualNodes 指向真节点，选点成功并且真拿到回复 PASSED
ManualNodeE2ETest > N9：modelId 改错一个字符，就不再连它，状态回到暂无可用算力 PASSED
ManualNodeE2ETest > N10：api-key 错了只报错不崩，且任何文案里都没有明文密钥 PASSED
ManualNodeE2ETest > N11：手动节点没起，选点立刻落到暂无可用算力，不会卡住 PASSED
```

JUnit XML（断言步骤打印到日志）：

```xml
<testsuite name="com.yumo233.yumoai.client.ManualNodeE2ETest" tests="4" skipped="0" failures="0" errors="0"
           timestamp="2026-12-06T07:10:33.105Z" hostname="runnervmdxvd2" time="0.645">
```

## llama-server 启动参数（CI 日志原文）

```bash
./llama-b12972/llama-server \
  -m models/qwen2.5-0.5b-instruct-q4_k_m.gguf \
  --alias qwen3.5-4b \
  --host 127.0.0.1 --port 11437 \
  --api-key testkey \
  --jinja \
  -c 2048 -t 4 -ngl 0 \
  > llama-server.log 2>&1 &
```

`/health` 就绪那行（`curl -fsS http://127.0.0.1:11437/health`，第 2 秒返回）：

```text
llama-server /health 就绪（第 2 秒）：{"status":"ok"}
```

`llama-server.log` 里对应的启动行（artifact `llama-server-log`）：

```text
0.00.486.495 I srv  server_run_i: model loaded
0.00.486.620 I srv  server_on_li: listening on http://127.0.0.1:11437
0.20.419.267 W srv    operator(): unauthorized: Invalid API Key   # N10 用错 key，被 401 拒绝
0.21.277.857 I srv    operator(): cleaning up before exit...      # 收尾 kill 后干净退出
```

## 环境数据

| 项 | 值 |
|---|---|
| llama.cpp | build **b12972**（commit 8c9895f1b），`llama-b12972-bin-ubuntu-x64.tar.gz`，23.8 MB |
| 模型 | `Qwen/Qwen2.5-0.5B-Instruct-GGUF` 的 `qwen2.5-0.5b-instruct-q4_k_m.gguf`，**491,400,032 B（约 468.6 MiB）**，HF 直连 200，约 3 秒下完 |
| 引擎路径 | `/home/runner/work/yumoai/yumoai/llama-b12972/llama-server`（与 lib*.so 同层扁平布局） |
| 模型加载耗时 | 0.486 秒；N8 单次请求总耗时 0.29 秒 |
| runner | ubuntu-24.04（GitHub-hosted，runner image 20261111.635） |

## 踩到的坑

1. **资产布局不是工单写的 `bin/` + `lib/`。** `b12972` 的 `llama-b12972-bin-ubuntu-x64.tar.gz`
   解压出来是扁平的 `llama-b12972/`：`llama-server` 和所有 `lib*.so` 同层，没有子目录。
   第一次 run 红在「没有 llama-b12972/bin/llama-server」。改成 `find llama-b12972 -name llama-server`
   定位，把同层目录写进 `LD_LIBRARY_PATH`（若另有 `lib/` 子目录也一并带上），兼容两种布局。
2. **工单里「默认分支上没有 workflow_dispatch 就不能 dispatch 其他分支」这条不成立。** 实测：
   `main` 上的 `build.yml` 只有 `on: [push, pull_request]`，`gh workflow run build.yml --ref YuMo-233/e2e-ci-llama`
   直接成功（run #47621464616）。所以不需要为了触发而先改 main。
3. **`--no-build-cache` 不影响 Gradle 依赖下载。** 第二次 run 的 `e2e` job 只花 50 秒，包含
   491 MB 模型下载；`gradle/actions/setup-gradle@v4` 的依赖缓存与配置缓存都命中了，
   编译产物也复用。首次 run（#47621129169）只走到解压就失败，没有污染缓存。
4. **模型实际是 491 MB，不是工单说的 398 MB。** 工单写「约 398 MB」，HF 返回的 `Content-Length` 是
   491,400,032 B，报告以实际值为准。
5. **`pkill -f "llama-server"` 不会误杀收尾脚本本身**（pkill 排除自身），但要放在 `kill` 主 pid
   之后做兜底，否则万一 pid 文件丢失就留下僵尸。

## 复跑命令

```bash
gh workflow run build.yml --ref YuMo-233/e2e-ci-llama
gh run watch <run-id> --exit-status
gh run view <run-id> --log | grep -E "PASSED|ManualNodeE2ETest: tests="
gh run download <run-id> -n llama-server-log -D llama-log && cat llama-log/llama-server.log
```

本地跑法不变（一行命令，不依赖 CI，前提是 11437 上有 llama-server）：

```bash
YUMOAI_E2E_MODEL=<模型路径> ./gradlew test --tests '*ManualNodeE2ETest'
```
