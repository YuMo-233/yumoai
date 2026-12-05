#!/usr/bin/env python3
"""开/关思考模式对 Anthropic /v1/messages 工具调用成功率的对比。

复现：
    python probe/thinking_compare.py --base http://127.0.0.1:25700 --runs 3
    python probe/thinking_compare.py --base http://127.0.0.1:25701 --runs 3 --label engine-rea-off

用法：每次请求带 tools，要求模型查城市数据；统计是否返回 tool_use、stop_reason、
输出 token 数（thinking 占比）、耗时。结果写 .tmp-toolcalling/thinking-compare-<label>.json。
"""
import argparse
import json
import os
import sys
import time
import urllib.request

sys.stdout.reconfigure(encoding="utf-8")
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), ".tmp-toolcalling")

TOOLS = [
    {
        "name": "get_city_info",
        "description": "查询某个城市的人口和粮食储备",
        "input_schema": {
            "type": "object",
            "properties": {"city": {"type": "string", "description": "城市名"}},
            "required": ["city"],
        },
    },
    {
        "name": "send_diplomatic_message",
        "description": "向另一个王国发送外交辞令",
        "input_schema": {
            "type": "object",
            "properties": {"target_kingdom": {"type": "string"}, "message": {"type": "string"}},
            "required": ["target_kingdom", "message"],
        },
    },
]

SYSTEM = "你是一个策略游戏里的参谋。需要世界信息时必须调用工具，不要凭空编造。"

PROMPTS = [
    "帮我看看铁脊城现在有多少人口、粮食够不够。",
    "查一下铁脊城的人口和粮仓情况。",
    "铁脊城什么情况？人口多少，粮食还够吗？",
]


def call(base, thinking_mode, prompt, idx):
    body = {
        "model": "qwen3.5-4b",
        "max_tokens": 512,
        "system": SYSTEM,
        "tools": TOOLS,
        "messages": [{"role": "user", "content": prompt}],
    }
    if thinking_mode is not None:
        body["chat_template_kwargs"] = {"enable_thinking": thinking_mode}
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        base + "/v1/messages",
        data=data,
        headers={"Content-Type": "application/json", "x-api-key": os.environ.get("LLAMA_API_KEY", "dummy")},
        method="POST",
    )
    t0 = time.time()
    with urllib.request.urlopen(req, timeout=300) as r:
        raw = r.read().decode("utf-8")
    dt = time.time() - t0
    resp = json.loads(raw)
    with open(os.path.join(OUT, f"think-{idx}.json"), "w", encoding="utf-8") as f:
        f.write(raw)
    tuses = [b for b in resp.get("content", []) if b.get("type") == "tool_use"]
    think = "".join(b.get("thinking", "") for b in resp.get("content", []) if b.get("type") == "thinking")
    text = "".join(b.get("text", "") for b in resp.get("content", []) if b.get("type") == "text")
    usage = resp.get("usage", {})
    return {
        "prompt": prompt,
        "seconds": round(dt, 2),
        "stop_reason": resp.get("stop_reason"),
        "tool_names": [t["name"] for t in tuses],
        "tool_input": [t["input"] for t in tuses],
        "thinking_chars": len(think),
        "text_chars": len(text),
        "output_tokens": usage.get("output_tokens"),
        "input_tokens": usage.get("input_tokens"),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:25700")
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--label", default="engine-auto")
    args = ap.parse_args()
    os.makedirs(OUT, exist_ok=True)

    results = {}
    idx = 0
    for mode, name in [(True, "thinking-on"), (False, "thinking-off"), (None, "unset")]:
        rows = []
        for i in range(args.runs):
            idx += 1
            prompt = PROMPTS[i % len(PROMPTS)]
            try:
                row = call(args.base, mode, prompt, f"{args.label}-{name}-{i}")
            except Exception as e:  # noqa: BLE001
                row = {"prompt": prompt, "error": repr(e)}
            rows.append(row)
            print(f"[{name}] run{i + 1}: stop={row.get('stop_reason')} tools={row.get('tool_names')} "
                  f"out_tok={row.get('output_tokens')} think_chars={row.get('thinking_chars')} {row.get('seconds')}s"
                  + (f" ERROR={row.get('error')}" if "error" in row else ""))
        results[name] = rows

    # 汇总
    print("\n=== 汇总 ===")
    for name, rows in results.items():
        ok = [r for r in rows if r.get("tool_names")]
        toks = [r["output_tokens"] for r in ok if r.get("output_tokens")]
        secs = [r["seconds"] for r in rows if "seconds" in r]
        th = [r.get("thinking_chars", 0) for r in ok]
        print(f"{name}: 工具调用 {len(ok)}/{len(rows)}  "
              f"平均输出 tokens={sum(toks) / len(toks) if toks else '-'}  "
              f"平均耗时={sum(secs) / len(secs) if secs else '-'}s  "
              f"thinking 字符数={th}")

    with open(os.path.join(OUT, f"thinking-compare-{args.label}.json"), "w", encoding="utf-8") as f:
        json.dump(results, f, ensure_ascii=False, indent=2)
    print("写出:", os.path.join(OUT, f"thinking-compare-{args.label}.json"))


if __name__ == "__main__":
    main()
