#!/usr/bin/env python3
"""Explicit B3 SDK gate against a running service with a qualified chat and streaming engine."""
import argparse
from importlib.metadata import version
import json
import os
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("alias")
args = parser.parse_args()
from openai import OpenAI

home = Path(os.environ.get("BARISTA_HOME", Path.home() / ".barista"))
port = json.loads((home / "discovery.json").read_text())["port"]
with OpenAI(base_url=f"http://127.0.0.1:{port}/v1", api_key=(home / "inference.token").read_text(),
            max_retries=0, timeout=180) as client:
    if args.alias not in [m.id for m in client.models.list().data]:
        raise RuntimeError("Model missing from application-visible listing")
    settings = dict(model=args.alias, messages=[dict(role="user", content="The largest planet is")],
                    max_tokens=32, temperature=0.7, seed=401)
    complete = client.chat.completions.create(**settings)
    chunks = list(client.chat.completions.create(**settings, stream=True))
    assembled = "".join(chunk.choices[0].delta.content or "" for chunk in chunks)
    if complete.choices[0].message.content != assembled:
        raise RuntimeError("SDK streaming and complete text differ")
    final = chunks[-1]
    if complete.choices[0].finish_reason != final.choices[0].finish_reason or complete.usage != final.usage:
        raise RuntimeError("Finish reason or token usage differs")
    print(f"openai-python {version('openai')}: list, complete chat and streaming parity passed")
