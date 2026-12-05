#!/usr/bin/env python3
"""验证 Anthropic 兼容层流式响应里的 tool_use 分块是否可完整重组。

复现：
    LLAMA_API_KEY=dummy-key python probe/stream_tool_probe.py --base http://127.0.0.1:25700

解析 SSE：content_block_start 里的 tool_use（id/name）→ input_json_delta 的
partial_json 按 index 拼接 → content_block_stop → message_delta.stop_reason。
输出每个 tool_use 的完整 input 和 JSON 合法性。
"""
import argparse
import json
import os
import sys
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


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:25700")
    ap.add_argument("--prompt", default="帮我查一下铁脊城现在有多少人口，粮食还够不够。")
    args = ap.parse_args()
    os.makedirs(OUT, exist_ok=True)

    body = {
        "model": "qwen3.5-4b",
        "max_tokens": 512,
        "stream": True,
        "system": "你是一个策略游戏里的参谋。需要世界信息时必须调用工具，不要凭空编造。",
        "tools": TOOLS,
        "messages": [{"role": "user", "content": args.prompt}],
    }
    req = urllib.request.Request(
        args.base + "/v1/messages",
        data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json", "x-api-key": os.environ.get("LLAMA_API_KEY", "dummy")},
        method="POST",
    )

    blocks = {}       # index -> {"type","id","name","partial","text","thinking"}
    stop_reason = None
    raw_lines = []
    with urllib.request.urlopen(req, timeout=300) as r:
        for raw in r:
            line = raw.decode("utf-8").strip()
            raw_lines.append(line)
            if not line.startswith("data:"):
                continue
            payload = line[5:].strip()
            if payload == "[DONE]":
                break
            try:
                ev = json.loads(payload)
            except json.JSONDecodeError:
                continue
            t = ev.get("type")
            if t == "content_block_start":
                i = ev["index"]
                cb = ev["content_block"]
                blocks[i] = {"type": cb.get("type"), "id": cb.get("id"), "name": cb.get("name"),
                             "partial": "", "text": "", "thinking": ""}
            elif t == "content_block_delta":
                i = ev["index"]
                d = ev["delta"]
                if d.get("type") == "input_json_delta":
                    blocks[i]["partial"] += d.get("partial_json", "")
                elif d.get("type") == "text_delta":
                    blocks[i]["text"] += d.get("text", "")
                elif d.get("type") == "thinking_delta":
                    blocks[i]["thinking"] += d.get("thinking", "")
            elif t == "message_delta":
                stop_reason = ev.get("delta", {}).get("stop_reason", stop_reason)

    open(os.path.join(OUT, "stream-tool.sse"), "w", encoding="utf-8").write("\n".join(raw_lines))
    print("stop_reason:", stop_reason)
    for i in sorted(blocks):
        b = blocks[i]
        print(f"block[{i}] type={b['type']} id={b['id']} name={b['name']}")
        if b["type"] == "tool_use":
            print("  partial_json 片段拼接:", b["partial"])
            try:
                print("  解析结果:", json.loads(b["partial"]))
            except Exception as e:  # noqa: BLE001
                print("  !! JSON 解析失败:", repr(e))
        if b["text"]:
            print("  text:", b["text"][:150])
        if b["thinking"]:
            print("  thinking:", b["thinking"][:100])
    print("事件块数:", len(blocks))


if __name__ == "__main__":
    main()
