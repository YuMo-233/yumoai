#!/usr/bin/env python3
"""yumoai 接口审计：一条命令输出全部读数。

只做静态分析，不跑 JVM、不碰 git 工作区。CI 可直接跑：
    python3 scripts/interface-audit/audit.py
    python3 scripts/interface-audit/audit.py --commits 400

输出分 9 段，报告里原样粘贴，不做二次汇总。
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from collections import defaultdict

SRC = os.path.join("src", "main", "java")
BASE_PKG = "com.yumo233.yumoai"

# api/package-info.java 里声明的公开面
PUBLIC_ROOT_TYPES = [
    "YumoAi", "ChatTurn", "ChatCallbacks", "ContextSource", "PhotoAim",
]
PUBLIC_API_PKG = BASE_PKG + ".api"
# 公开面允许出现的外部命名空间（本模组之外的）
EXTERNAL_BANNED = [
    ("com.sighs.apricityui", "AUI/界面库"),
    ("com.anthropic", "anthropic-java 协议库"),
    ("net.minecraft", "Minecraft 类型"),
    ("net.neoforged", "NeoForge 类型"),
]
# 公开面允许引用的自身包（其余算内部包泄漏）
ALLOWED_SELF_PKGS = {BASE_PKG, BASE_PKG + ".api"}


def run(*args: str) -> str:
    return subprocess.run(args, capture_output=True, text=True, encoding="utf-8", errors="replace").stdout


def java_files() -> list[str]:
    out = []
    for root, _dirs, files in os.walk(SRC):
        for f in files:
            if f.endswith(".java"):
                out.append(os.path.join(root, f).replace("\\", "/"))
    return sorted(out)


def pkg_of(path: str) -> str:
    rel = path[len(SRC) + 1:]
    return os.path.dirname(rel).replace("/", ".")


def read(path: str) -> str:
    with open(path, encoding="utf-8", errors="replace") as fh:
        return fh.read()


DECL = re.compile(
    r"^\s*(?:public|protected|private|static|final|abstract|sealed|non-sealed|strictfp|default|\s)*"
    r"(class|interface|record|enum|@interface)\s+(\w+)"
)
PUBLIC_TYPE = re.compile(r"^\s*public\s+(?:final\s+|abstract\s+|sealed\s+|non-sealed\s+)*(class|interface|record|enum|@interface)\s+(\w+)", re.M)
IFACE_DECL = re.compile(r"^\s*public\s+(?:sealed\s+|non-sealed\s+)*interface\s+(\w+)", re.M)
PUBLIC_METHOD = re.compile(r"^\s{0,8}public\s+(?:static\s+|final\s+|synchronized\s+|abstract\s+|default\s+)*"
                           r"(?:<[^>]+>\s+)?([\w.$]+(?:<[^>]*>)?(?:\[\])?)\s+(\w+)\s*\(", re.M)


def build_index(files):
    """simpleName -> (pkg, path)"""
    idx = {}
    for p in files:
        for m in DECL.finditer(read(p)):
            idx.setdefault(m.group(2), (pkg_of(p), p))
    return idx


def header(n, title):
    print()
    print("=" * 72)
    print(f"[{n}] {title}")
    print("=" * 72)
def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"//.*$", "", ln) for ln in text.splitlines())


IFACE_MODS = r"^(?:public|private|protected|static|final|abstract|sealed|non-sealed|synchronized|strictfp)\s+"


def iface_methods(path: str):
    """近似值：接口文件里的抽象方法数 / default 方法数。"""
    abstract = defaults = 0
    for ln in strip_comments(read(path)).splitlines():
        s = ln.strip()
        if "(" not in s:
            continue
        is_default = s.startswith("default ")
        prev = None
        while prev != s:
            prev = s
            s = re.sub(IFACE_MODS, "", s)
        if is_default:
            defaults += 1
            continue
        if re.match(r"^[\w.<>\[\], ?$]+\s+\w+\s*\(", s) and not re.match(
                r"^(class|interface|record|enum|if|for|while|return|throw|new|switch)\b", s):
            abstract += 1
    return abstract, defaults
def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--commits", type=int, default=200, help="统计 git 改动频率的窗口（提交数）")
    args = ap.parse_args()
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except Exception:
        pass

    files = java_files()
    idx = build_index(files)
    api_files = [p for p in files if pkg_of(p) == PUBLIC_API_PKG] + [
        p for p in files if pkg_of(p) == BASE_PKG and
        os.path.basename(p)[:-5] in PUBLIC_ROOT_TYPES
    ]
    api_files = sorted(set(api_files))

    print(f"yumoai interface audit | java files={len(files)} | public api files={len(api_files)} | git window={args.commits} commits")

    # ---------------------------------------------------------------- 1
    header(1, "公开类型按包分布（public class/interface/record/enum 计数）")
    per_pkg = defaultdict(lambda: [0, 0])
    for p in files:
        text = read(p)
        per_pkg[pkg_of(p)][0] += 1
        per_pkg[pkg_of(p)][1] += len(PUBLIC_TYPE.findall(text))
    print(f"{'package':<44}{'files':>7}{'public types':>14}")
    for pkg in sorted(per_pkg):
        f, t = per_pkg[pkg]
        print(f"{(pkg[len(BASE_PKG)+1:] or '<root>'):<44}{f:>7}{t:>14}")

    # ---------------------------------------------------------------- 2
    header(2, "公开面类型清单（api/package-info.java 声明的公开面）")
    print(f"{'file':<52}{'lines':>7}{'pub methods':>13}")
    total_m = 0
    for p in api_files:
        text = read(p)
        methods = PUBLIC_METHOD.findall(text)
        total_m += len(methods)
        print(f"{p[len(SRC)+1:]:<52}{len(text.splitlines()):>7}{len(methods):>13}")
    print(f"{'TOTAL':<52}{'':>7}{total_m:>13}")

    # ---------------------------------------------------------------- 3
    header(3, "外部库类型泄漏扫描：公开面文件里出现的非本模组 import")
    hits = 0
    for p in api_files:
        for i, ln in enumerate(read(p).splitlines(), 1):
            m = re.match(r"^import\s+(?:static\s+)?([\w.]+);", ln.strip())
            if not m:
                continue
            imp = m.group(1)
            if imp.startswith("java.") or imp.startswith(BASE_PKG):
                continue
            for prefix, label in EXTERNAL_BANNED:
                if imp.startswith(prefix):
                    print(f"LEAK  {p[len(SRC)+1:]}:{i}  {label}  {imp}")
                    hits += 1
                    break
            else:
                print(f"OTHER {p[len(SRC)+1:]}:{i}  {imp}")
    print(f"external-leak-count={hits}")

    # ---------------------------------------------------------------- 4
    header(4, "内部包泄漏到公开面：公开面文件中 import 的自身包 + public 声明行引用")
    internal_hits = 0
    for p in api_files:
        lines = read(p).splitlines()
        imported = {}
        for i, ln in enumerate(lines, 1):
            m = re.match(r"^import\s+(?:static\s+)?([\w.]+);", ln.strip())
            if m and m.group(1).startswith(BASE_PKG):
                ipkg = m.group(1)
                simple = ipkg.split(".")[-1]
                owner = idx.get(simple, (ipkg.rsplit(".", 1)[0], None))[0]
                if owner not in ALLOWED_SELF_PKGS:
                    imported[simple] = (i, owner)
                    print(f"IMPORT {p[len(SRC)+1:]}:{i}  internal pkg {owner}  <- {ipkg}")
                    internal_hits += 1
        for simple, (imp_line, owner) in sorted(imported.items()):
            for i, ln in enumerate(lines, 1):
                if re.match(r"^\s*public\s", ln) and re.search(r"\b" + re.escape(simple) + r"\b", ln):
                    print(f"USES   {p[len(SRC)+1:]}:{i}  {owner}.{simple}  | {ln.strip()[:96]}")
    print(f"internal-pkg-leak-count={internal_hits}")

    # ---------------------------------------------------------------- 5
    header(5, f"接口稳定性：公开面文件近 {args.commits} 次提交的改动频率")
    print(f"{'file':<46}{'touched':>9}{'sig-changed':>13}{'refs':>7}")
    rows = []
    for p in api_files:
        rel = p[len(SRC) + 1:]
        log = run("git", "log", "--no-merges", f"-n{args.commits}", "--format=@@%H", "-p", "--", p)
        commits = [c for c in log.split("@@") if c.strip()]
        touched = len(commits)
        sig = 0
        for c in commits:
            body = c.split("\n", 2)
            diff = body[2] if len(body) > 2 else ""
            for ln in diff.splitlines():
                if (ln.startswith("+") or ln.startswith("-")) and not ln.startswith(("+++", "---")):
                    if re.match(r"^[+-]\s*public\s", ln):
                        sig += 1
                        break
        simple = os.path.basename(p)[:-5]
        refs = 0
        if simple in PUBLIC_ROOT_TYPES:
            out = run("git", "grep", "-l", "-w", simple, "--", "src/main/java", "src/test/java")
            refs = len([x for x in out.splitlines() if x.strip() and not x.endswith("/" + rel)])
        rows.append((rel, touched, sig, refs, p))
    for rel, touched, sig, refs, _p in sorted(rows, key=lambda r: (-r[1], -r[2], r[0])):
        print(f"{rel:<46}{touched:>9}{sig:>13}{refs:>7}")

    hot = max(rows, key=lambda r: r[1], default=None)
    if hot:
        log = run("git", "log", "--no-merges", f"-n{args.commits}", "--unified=0", "-p", "--", hot[4])
        added = defaultdict(int)
        for ln in log.splitlines():
            if not ln.startswith("+") or ln.startswith("+++"):
                continue
            s = ln[1:].strip()
            if re.match(r"^(?:public|protected)\s", s):
                added[s] += 1
        print()
        print(f"{hot[0]} 近 {args.commits} 次提交里新增的 public 成员行（按提交次数倒序，最多 14 条）:")
        if not added:
            print("  (none)")
        for ln, c in sorted(added.items(), key=lambda kv: (-kv[1], kv[0]))[:14]:
            print(f"  x{c}  {ln[:112]}")
    # ---------------------------------------------------------------- 6
    header(6, "包级依赖图（import 推导）与循环依赖")
    edges = defaultdict(set)
    for p in files:
        sp = pkg_of(p)
        edges[sp]  # 零出边的叶子包（L0，如 model）也要占到一行，否则会从表里消失
        for ln in read(p).splitlines():
            m = re.match(r"^import\s+(?:static\s+)?(" + re.escape(BASE_PKG) + r"\.[\w.]+);", ln.strip())
            if not m:
                continue
            full = m.group(1)
            simple = full.split(".")[-1]
            target = idx.get(simple, (full.rsplit(".", 1)[0], None))[0]
            if target != sp:
                edges[sp].add(target)
    pkg_short = lambda s: s[len(BASE_PKG) + 1:] or "<root>"
    fan_in = defaultdict(int)
    for s, ts in edges.items():
        for t in ts:
            fan_in[t] += 1
    print(f"{'package':<24}{'out':>5}{'in':>5}  depends on")
    for s in sorted(edges, key=lambda x: (-fan_in[x], pkg_short(x))):
        tg = " ".join(sorted(pkg_short(t) for t in edges[s]))
        print(f"{pkg_short(s):<24}{len(edges[s]):>5}{fan_in[s]:>5}  {tg}")
    cyc = find_sccs(edges)
    print(f"cycle-groups={len(cyc)}")
    for group in cyc:
        print("CYCLE  " + " <-> ".join(sorted(pkg_short(x) for x in group)))
    inner = {s: ts for s, ts in edges.items() if pkg_short(s) != "<root>"}
    for s in list(inner):
        inner[s] = {t for t in inner[s] if pkg_short(t) != "<root>"}
    cyc2 = find_sccs(inner)
    print(f"cycle-groups-without-root-facade={len(cyc2)}")
    for group in cyc2:
        print("CYCLE  " + " <-> ".join(sorted(pkg_short(x) for x in group)))
    # ---------------------------------------------------------------- 7
    header(7, "超大单类（>=600 行）")
    big = []
    for p in files:
        n = len(read(p).splitlines())
        if n >= 600:
            big.append((n, p))
    for n, p in sorted(big, reverse=True):
        print(f"{n:>6} lines  {p[len(SRC)+1:]}")
    print(f"god-class-count(>=600)={len(big)}")

    # ---------------------------------------------------------------- 8
    header(8, "接口实现数（加一个抽象方法要改几处）")
    ifaces = {}
    for p in files:
        for m in IFACE_DECL.finditer(read(p)):
            ifaces.setdefault(m.group(1), []).append(p)
    bodies = {p: read(p) for p in files}
    print(f"{'interface':<26}{'declared in':<46}{'abstract':>9}{'default':>8}{'impls':>6}")
    impl_rows = []
    for name, decls in ifaces.items():
        impls = 0
        where = []
        pat = re.compile(r"\b(?:implements|extends)\s+[^{;]*\b" + re.escape(name) + r"\b")
        for p, text in bodies.items():
            if re.search(r"\b(?:class|interface|record|enum)\s+" + re.escape(name) + r"\b", text):
                continue
            if pat.search(text):
                impls += 1
                where.append(p)
        ab, df = iface_methods(decls[0])
        impl_rows.append((name, decls[0], ab, df, impls, where))
    for name, decl, ab, df, impls, where in sorted(impl_rows, key=lambda r: (-r[4], -r[2], r[0])):
        print(f"{name:<26}{decl[len(SRC)+1:]:<46}{ab:>9}{df:>8}{impls:>6}")
        if impls and impls <= 12:
            for w in where:
                print(f"{'':<26}  - {w[len(SRC)+1:]}")

    # ---------------------------------------------------------------- 9
    header(9, "消费端：worldbox 里 import com.yumo233.yumoai 的地方")
    gh = run("gh", "search", "code", "com.yumo233.yumoai", "--owner", "YuMo-233", "--limit", "100")
    if not gh.strip():
        print("SKIPPED: gh search code 无结果（本机 token scopes: gist/read:org/repo/workflow，")
        print("         代码搜索索引未覆盖私有仓库），按任务约定跳过消费端计数")
    else:
        lines = [l for l in gh.splitlines() if l.strip()]
        for l in lines:
            print(l)
        print(f"gh-hit-lines={len(lines)}")
    return 0


def find_sccs(edges):
    """Tarjan，只返回节点数 >=2 的环（含自环已排除）。"""
    index = {}
    low = {}
    on = {}
    stack = []
    result = []
    counter = [0]
    nodes = set(edges) | {t for ts in edges.values() for t in ts}

    def strong(v):
        index[v] = low[v] = counter[0]
        counter[0] += 1
        stack.append(v)
        on[v] = True
        for w in edges.get(v, ()):
            if w not in index:
                strong(w)
                low[v] = min(low[v], low[w])
            elif on.get(w):
                low[v] = min(low[v], index[w])
        if low[v] == index[v]:
            comp = []
            while True:
                w = stack.pop()
                on[w] = False
                comp.append(w)
                if w == v:
                    break
            if len(comp) > 1:
                result.append(comp)

    for v in sorted(nodes):
        if v not in index:
            strong(v)
    return result


if __name__ == "__main__":
    sys.exit(main())
