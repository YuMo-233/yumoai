#!/usr/bin/env python3
"""llama-server Anthropic /v1/messages 工具调用多轮链式探测。

复现：
    python probe/tool_calling_probe.py --base http://127.0.0.1:25700

只用标准库，不装依赖。所有请求/响应原文落到 .tmp-toolcalling/。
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
            "properties": {
                "target_kingdom": {"type": "string"},
                "message": {"type": "string"},
            },
            "required": ["target_kingdom", "message"],
        },
    },
    {
        "name": "issue_city_command",
        "description": "给城市下达生产命令",
        "input_schema": {
            "type": "object",
            "properties": {
                "city": {"type": "string"},
                "command": {"type": "string", "enum": ["build_farm", "train_soldiers", "hold_festival"]},
            },
            "required": ["city", "command"],
        },
    },
]

SYSTEM = (
    "你是一个策略游戏里的参谋。需要世界信息时必须调用工具，不要凭空编造。"
    "调完工具拿到结果后，再根据结果决定下一步；如果还需要别的动作，继续调用工具。"
)


def post(base, path, body, tag):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        base + path,
        data=data,
        headers={"Content-Type": "application/json", "x-api-key": os.environ.get("LLAMA_API_KEY", "dummy")},
        method="POST",
    )
    t0 = time.time()
    with urllib.request.urlopen(req, timeout=300) as r:
        raw = r.read().decode("utf-8")
    dt = time.time() - t0
    with open(os.path.join(OUT, f"chain-{tag}.json"), "w", encoding="utf-8") as f:
        f.write(raw)
    print(f"[{tag}] HTTP 200 in {dt:.2f}s")
    return json.loads(raw), dt


def blocks(resp, typ):
    return [b for b in resp.get("content", []) if b.get("type") == typ]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:25700")
    ap.add_argument("--prompt", default=None,
                    help="用户任务文本；默认是「查人口粮食→必要时发外交消息」两工具场景")
    ap.add_argument("--tag", default="chain", help="输出文件前缀，默认 chain")
    args = ap.parse_args()
    os.makedirs(OUT, exist_ok=True)

    user_text = args.prompt or (
        "帮我查一下铁脊城现在有多少人口、粮食够不够。"
        "如果粮食低于 5000，就以我的名义向铁砧王国发一条措辞客气的外交消息，请他们支援粮食。"
    )
    messages = [{"role": "user", "content": user_text}]
    history = []

    # 模拟工具结果（第一轮先给城市数据）
    fake = {
        "get_city_info": {"city": "铁脊城", "population": 12000, "food": 3200, "food_trend": "down"},
        "send_diplomatic_message": {"status": "sent", "target": "铁砧王国"},
        "issue_city_command": {"status": "queued"},
    }

    for turn in range(1, 5):
        body = {
            "model": "qwen3.5-4b",
            "max_tokens": 500,
            "system": SYSTEM,
            "tools": TOOLS,
            "messages": messages,
        }
        resp, dt = post(args.base, "/v1/messages", body, f"{args.tag}-turn{turn}")
        text = "".join(b.get("text", "") for b in blocks(resp, "text"))
        thinking = "".join(b.get("thinking", "") for b in blocks(resp, "thinking"))
        tool_uses = blocks(resp, "tool_use")
        print(f"  stop_reason={resp.get('stop_reason')}  tools={[t['name'] for t in tool_uses]}")
        print(f"  thinking={thinking[:80]!r}")
        print(f"  text={text[:200]!r}")
        for t in tool_uses:
            print(f"  tool_use {t['name']} input={json.dumps(t['input'], ensure_ascii=False)}")
        history.append(
            {
                "turn": turn,
                "seconds": round(dt, 2),
                "stop_reason": resp.get("stop_reason"),
                "tool_uses": [{"name": t["name"], "input": t["input"], "id": t["id"]} for t in tool_uses],
                "text": text,
            }
        )
        if not tool_uses:
            print("  -> 无工具调用，链结束")
            break

        # 把 assistant 的完整内容块原样塞回，再给工具结果
        messages.append({"role": "assistant", "content": resp["content"]})
        result_blocks = []
        for t in tool_uses:
            result = fake.get(t["name"], {"error": "unknown tool"})
            result_blocks.append(
                {
                    "type": "tool_result",
                    "tool_use_id": t["id"],
                    "content": json.dumps(result, ensure_ascii=False),
                }
            )
        messages.append({"role": "user", "content": result_blocks})

    with open(os.path.join(OUT, f"{args.tag}-summary.json"), "w", encoding="utf-8") as f:
        json.dump(history, f, ensure_ascii=False, indent=2)
    print("\n轮数:", len(history), " 工具调用总数:", sum(len(h["tool_uses"]) for h in history))


if __name__ == "__main__":
    main()
