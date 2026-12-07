#!/usr/bin/env bash
# 场景级准备：把仓库改到「云端能构建」的状态。通用层已经做过的事这里再做一次也无副作用
# （reusable workflow 会对两个 checkout 各跑一遍同样的 sed），留着这份是为了在仓库内
# 一眼能看出「本仓库为什么需要这一步」。
set -euo pipefail

# 仓库的 gradle.properties 里写死了本机路径 org.gradle.java.home=C:/Program Files/Java/jdk-21.0.11
# （本地构建专用，禁止改），那路径在 runner 上不存在，Gradle 会直接报
# "Java home supplied is invalid" 退出。CI 上删掉这一行，用 setup-java 给的 JDK 21 即可。
sed -i '/^org\.gradle\.java\.home=/d' gradle.properties
echo "[prep] gradle.properties 里剩余的 java.home 行：$(grep -c '^org\.gradle\.java\.home=' gradle.properties || true)"
echo "[prep] 用 setup-java 的 JDK：$(java -version 2>&1 | head -1)"

# ApricityUI 经 gradle 依赖进入 runClient 的运行时 classpath（见 CLAUDE.md「验证与调试入口」），
# 这里不手工构造任何发布件。