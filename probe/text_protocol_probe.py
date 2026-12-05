#!/usr/bin/env python3
"""备选路线实测：不用 tools 字段，让模型输出约定 JSON 代码块当工具调用。

复现：LLAMA_API_KEY=dummy-key python probe/text_protocol_probe.py --runs 3
"""
import argparse, json, os, re, sys, urllib.request

sys.stdout.reconfigure(encoding="utf-8")
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), ".tmp-toolcalling")
SYSTEM = """你是一个策略游戏里的参谋。你可以使用这些工具：
1. get_city_info(city) - 查询城市人口和粮食储备
2. send_diplomatic_message(target_kingdom, message) - 发送外交辞令

需要调用工具时，只输出一个 ```json 代码块，格式：
```json
{"tool": "工具名", "args": {"参数": "值"}}
```
不要输出别的文字。拿到工具结果后，再决定继续调用还是给结论。"""
PROMPT = "帮我看看铁脊城现在有多少人口、粮食够不够。"

def run(i):
    body = {"model": "qwen3.5-4b", "max_tokens": 500, "system": SYSTEM,
            "messages": [{"role": "user", "content": PROMPT}]}
    req = urllib.request.Request("http://127.0.0.1:25700/v1/messages",
        data=json.dumps(body, ensure_ascii=False).encode(),
        headers={"Content-Type": "application/json", "x-api-key": os.environ.get("LLAMA_API_KEY", "dummy")},
        method="POST")
    with urllib.request.urlopen(req, timeout=120) as r:
        resp = json.loads(r.read())
    text = "".join(b.get("text", "") for b in resp["content"] if b.get("type") == "text")
    open(os.path.join(OUT, f"textproto-{i}.json"), "w", encoding="utf-8").write(json.dumps(resp, ensure_ascii=False, indent=2))
    m = re.search(r"```json\s*(.*?)```", text, re.S)
    parsed = None
    if m:
        try:
            parsed = json.loads(m.group(1))
        except json.JSONDecodeError:
            pass
    print(f"run{i}: 输出 {len(text)} 字符, 有json块={'是' if m else '否'}, 可解析={'是' if parsed else '否'}")
    print("  原文前 200 字:", text[:200].replace("\n", "\n"))
    return bool(parsed)

if __name__ == "__main__":
    ok = sum(run(i) for i in range(3))
    print(f"\n格式合规 {ok}/3")
