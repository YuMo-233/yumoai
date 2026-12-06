#!/usr/bin/env python3
"""Probe vision input on llama-server: Anthropic /v1/messages image block vs OpenAI /v1/chat/completions image_url.

Usage:
  LLAMA_API_KEY=dummy-key python probe/image_probe.py --base http://127.0.0.1:25700 --image .tmp-toolcalling/test512-scene.png
"""
import argparse
import base64
import json
import os
import time
import urllib.request

KEY = os.environ.get("LLAMA_API_KEY", "dummy")


def post(url, body, timeout=180):
    data = json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, headers={
        "Content-Type": "application/json", "x-api-key": KEY})
    t0 = time.time()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            raw = r.read().decode("utf-8", "replace")
            return r.status, json.loads(raw), time.time() - t0
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace"), time.time() - t0


def b64(path):
    with open(path, "rb") as f:
        return base64.b64encode(f.read()).decode()


def anthropic_image(base, img, prompt, max_tokens=300):
    body = {
        "model": "qwen3.5-4b",
        "max_tokens": max_tokens,
        "messages": [{"role": "user", "content": [
            {"type": "image", "source": {"type": "base64", "media_type": "image/png", "data": b64(img)}},
            {"type": "text", "text": prompt},
        ]}],
    }
    return post(base + "/v1/messages", body)


def openai_image(base, img, prompt, max_tokens=300):
    body = {
        "model": "qwen3.5-4b",
        "max_tokens": max_tokens,
        "messages": [{"role": "user", "content": [
            {"type": "image_url", "image_url": {"url": "data:image/png;base64," + b64(img)}},
            {"type": "text", "text": prompt},
        ]}],
    }
    return post(base + "/v1/chat/completions", body)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:25700")
    ap.add_argument("--image", default=".tmp-toolcalling/test512-scene.png")
    ap.add_argument("--prompt", default="这张图片里有什么？请按画面内容依次描述你看到的主要物体和颜色。")
    ap.add_argument("--out", default=".tmp-toolcalling/image-probe.json")
    args = ap.parse_args()

    results = {}
    for name, fn in (("anthropic", anthropic_image), ("openai", openai_image)):
        status, resp, dt = fn(args.base, args.image, args.prompt)
        results[name] = {"status": status, "seconds": round(dt, 2), "response": resp}
        print(f"=== {name} HTTP {status} in {dt:.2f}s")
        if isinstance(resp, dict):
            if name == "anthropic":
                for blk in resp.get("content", []):
                    print("   ", blk)
                print("    stop_reason:", resp.get("stop_reason"), "usage:", resp.get("usage"))
            else:
                ch = resp.get("choices", [{}])[0]
                print("    content:", ch.get("message", {}).get("content"))
                print("    usage:", resp.get("usage"))
        else:
            print("   ", str(resp)[:500])
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(results, f, ensure_ascii=False, indent=1)
    print("saved", args.out)


if __name__ == "__main__":
    main()
